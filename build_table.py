#!/usr/bin/env python3
"""生成 APK 用的离线中天数据表（与 moon_transit.py 同一求解器、同一精度）。

输出 assets/transits.json：
{
  "startDate": "2020-01-01",        # 北京时间起始日期
  "endDate":   "2050-12-31",
  "longitude": 113.938166,
  "fields": ["lower","lowerStart","lowerEnd","upper","upperStart","upperEnd"],
  "days": [ [t,t,t,t,t,t], ... ]    # 每天一条；UTC epoch 秒；-1 表示该日无此事件
}
时段边界用相对钟面中点（见 moon_transit.py），可落在相邻日，按实际时刻存 epoch。
"""

from __future__ import annotations

import json
import sys
import time
from datetime import date as Date, datetime, timedelta, timezone
from pathlib import Path

from moon_transit import BJT, Solver, load_config

ROOT = Path(__file__).resolve().parent
START = Date(2020, 1, 1)
END = Date(2050, 12, 31)
MISSING = -1


def solve_newton(solver: Solver, t, lon: float, upper: bool, tol: float = 1e-7):
    """从良好初值出发牛顿迭代求根；t 为 Skyfield Time，返回 Skyfield Time。"""
    dt = 0.01 / 24.0  # 0.01 小时，单位为天
    for _ in range(10):
        f = solver.signed_distance(t, lon, upper)
        if abs(f) < tol:
            break
        fp = (solver.signed_distance(t + dt, lon, upper) - f) / dt  # 小时/天
        if abs(fp) < 1e-6:
            break
        t = t - f / fp
    return t


def gen_series(solver: Solver, first: Date, last: Date, lon: float, upper: bool):
    """顺序生成 [first-2d, last+2d] 内全部同类中天，返回 Skyfield Time 列表。"""
    from_dt = datetime(first.year, first.month, first.day, tzinfo=BJT) - timedelta(days=2)
    to_dt = datetime(last.year, last.month, last.day, tzinfo=BJT) + timedelta(days=2)
    # 种子只在起始日附近的小窗口里找，避免用 31 年大窗口做粗扫（会极慢）。
    seed_from = solver.ts.from_datetime(from_dt.astimezone(timezone.utc))
    seed_to = solver.ts.from_datetime((from_dt + timedelta(days=4)).astimezone(timezone.utc))
    t1 = solver.ts.from_datetime(to_dt.astimezone(timezone.utc))

    seed = solver.find_transit_between(seed_from, seed_to, lon, upper)
    if seed is None:
        raise RuntimeError(f"无法找到起始中天 upper={upper}")
    events = [seed]
    t = seed
    LIMIT = 40.0 / 24.0  # 安全上限，防止迭代跑飞
    while True:
        guess = t + 24.84 / 24.0  # 平均太阴日
        nxt = solve_newton(solver, guess, lon, upper)
        if nxt.tt <= t.tt:
            nxt = solve_newton(solver, t + 25.2 / 24.0, lon, upper)
        if nxt.tt - t.tt > LIMIT:
            raise RuntimeError(f"中天间隔异常 {nxt.utc_datetime()} - {t.utc_datetime()}")
        t = nxt
        if t.utc_datetime() > to_dt.astimezone(timezone.utc):
            break
        events.append(t)
    return events


def epoch_seconds(t) -> int:
    # utc_datetime() 是无时区的 UTC 钟面值，必须显式标注 UTC 再取时间戳；
    # 否则会按本机时区（GMT+8）解释，整体偏移 8 小时。
    return int(round(t.utc_datetime().replace(tzinfo=timezone.utc).timestamp()))


def verify(solver: Solver, lon: float, table: list, sample_dates):
    """抽样与 CLI 的二分求解器逐秒比对。"""
    idx0 = (sample_dates[0] - START).days
    for day in sample_dates:
        row = table[(day - START).days]
        for pos, upper in ((0, False), (3, True)):
            exact = solver.find_transit(day, lon, upper)
            if exact is None:
                assert row[pos] == MISSING, (day, pos, "应为无事件")
                continue
            diff = abs(epoch_seconds(exact) - row[pos])
            assert diff <= 1, (day, pos, f"偏差 {diff} 秒")
    print(f"抽样 {len(sample_dates)} 天与二分求解器一致（误差 ≤1 秒）")


def main() -> int:
    cfg = load_config()
    lon = cfg["longitude_deg"]
    t_start = time.time()
    solver = Solver(cfg["ephemeris"])

    n_days = (END - START).days + 1
    table = [[MISSING] * 6 for _ in range(n_days)]

    for upper, base in ((False, 0), (True, 3)):
        events = gen_series(solver, START, END, lon, upper)
        print(f"{'上' if upper else '下'}中天事件 {len(events)} 个，耗时 {time.time()-t_start:.1f}s")
        for i, t in enumerate(events):
            prev_t = events[i - 1] if i > 0 else None
            next_t = events[i + 1] if i < len(events) - 1 else None
            # Skyfield Time 不能用真值判断（会触发 __len__ 报 single Time 错），必须显式 is not None
            start = t + solver.relative_mid_start(t, prev_t) if prev_t is not None else t - 0.01 / 24
            end = t + solver.relative_mid_end(t, next_t) if next_t is not None else t + 0.01 / 24
            bjt = t.astimezone(BJT).date()
            if START <= bjt <= END:
                table[(bjt - START).days][base] = epoch_seconds(t)
                table[(bjt - START).days][base + 1] = epoch_seconds(start)
                table[(bjt - START).days][base + 2] = epoch_seconds(end)

    # 抽样验证：跨月、跨年、跳过日附近
    samples = [
        Date(2020, 1, 1), Date(2020, 2, 29), Date(2026, 11, 8),
        Date(2026, 11, 9), Date(2026, 11, 10), Date(2026, 11, 26),
        Date(2030, 7, 15), Date(2040, 3, 1), Date(2050, 12, 30),
    ]
    verify(solver, lon, table, samples)

    out = ROOT / "app" / "assets"
    out.mkdir(parents=True, exist_ok=True)
    payload = {
        "startDate": START.isoformat(),
        "endDate": END.isoformat(),
        "longitude": lon,
        "fields": ["lower", "lowerStart", "lowerEnd", "upper", "upperStart", "upperEnd"],
        "days": table,
    }
    dest = out / "transits.json"
    with dest.open("w", encoding="utf-8") as fh:
        json.dump(payload, fh, ensure_ascii=False, separators=(",", ":"))

    size = dest.stat().st_size
    print(f"写出 {dest.name}: {n_days} 天, {size/1024/1024:.2f} MB, 总耗时 {time.time()-t_start:.1f}s")
    return 0


if __name__ == "__main__":
    sys.exit(main())
