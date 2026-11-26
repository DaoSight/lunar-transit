#!/usr/bin/env python3
"""查询指定日期月球的上/下中天时刻，以及"同符时段"与"反符时段"（北京时间）。

几何定义：
    下中天 H = 12h，即 LST - α_m ≡ 12h (mod 24h)
    上中天 H = 0h ，即 LST - α_m ≡ 0h  (mod 24h)
中天是子午线事件，发生时刻只依赖经度，不依赖纬度，因此本程序只需经度。

时段（相对中点）：设当前中天 T0，同类的前一个 T-1，后一个 T+1。
    先把三次中天都读成钟面时刻（小时数），取 24 小时环绕的"向前推进量"：
        Δ_prev = (clock(T0) - clock(T-1)) mod 24
        Δ_next = (clock(T+1) - clock(T0)) mod 24
    再以 T0 为锚点，分别回退 / 前进半个推进量：
        时段 = [T0 - Δ_prev/2, T0 + Δ_next/2]
    即钟面时刻的中点，而不是绝对时刻（儒略日）的中点。下中天对应"同符时段"，
    上中天对应"反符时段"。
    例：T0=今天 23:30，T+1=明天 00:20 → Δ_next=50min → 时段结束=今天 23:55。

星历：JPL DE440s（本地 data/de440s.bsp，首次联网下载后完全离线运行）。
"""

from __future__ import annotations

import argparse
import json
import sys
from datetime import date as Date, datetime, timedelta, timezone
from pathlib import Path

from skyfield.api import Loader

ROOT = Path(__file__).resolve().parent
BJT = timezone(timedelta(hours=8))


def load_config() -> dict:
    path = ROOT / "config.json"
    if path.exists():
        with path.open("r", encoding="utf-8") as fh:
            return json.load(fh)
    return {"longitude_deg": 113.938166, "timezone_hours": 8, "ephemeris": "data/de440s.bsp"}


class Solver:
    def __init__(self, ephemeris: str):
        load = Loader(str(ROOT / "data"))
        self.ts = load.timescale()
        self.eph = load(Path(ephemeris).name)
        self.earth = self.eph["earth"]
        self.moon = self.eph["moon"]
        self.sun = self.eph["sun"]

    def moon_ra_hours(self, t) -> float:
        """月球地心视赤经（小时）。中天瞬间地心与站心视赤经一阶相同，故无需纬度。"""
        ra, _, _ = self.earth.at(t).observe(self.moon).apparent().radec()
        return ra.hours

    def sun_ra_hours(self, t) -> float:
        ra, _, _ = self.earth.at(t).observe(self.sun).apparent().radec()
        return ra.hours

    def hour_angle_hours(self, t, lon_deg: float) -> float:
        """月球时角 H（小时），范围 [0,24)。LST 用视恒星时 GAST 加经度。"""
        lst = t.gast + lon_deg / 15.0
        return (lst - self.moon_ra_hours(t)) % 24.0

    def signed_distance(self, t, lon_deg: float, upper: bool = False) -> float:
        """到目标时角的带符号距离（小时），区间 [-12,12)。
        upper=False：下中天，在 H=12h 处过零；upper=True：上中天，在 H=0h 处过零。
        取模跳变分别落在 H=0/24（下）与 H=12（上），均远离过零点。
        """
        h = self.hour_angle_hours(t, lon_deg)
        if upper:
            return (h + 12.0) % 24.0 - 12.0
        return h - 12.0

    def find_transit_between(self, t0, t1, lon_deg: float, upper: bool = False):
        """在 UTC 窗口 [t0, t1] 内搜索中天；upper=False 下中天，True 上中天。"""
        span = t1.tt - t0.tt
        if span <= 0:
            return None
        # 10 分钟步长：相邻同类中天间隔约 24.7–25.2 小时，窗口内至多一个目标事件。
        steps = max(8, int(span * 144))
        grid = [t0 + span * i / steps for i in range(steps + 1)]
        values = [self.signed_distance(t, lon_deg, upper) for t in grid]

        bracket = None
        for i in range(steps):
            a, b = values[i], values[i + 1]
            if a == 0.0:
                return grid[i]
            # 真过零：两侧异号且绝对值都很小（避开取模跳变）
            if a * b < 0 and abs(a) < 1.0 and abs(b) < 1.0:
                bracket = (grid[i], grid[i + 1])
                break
        if bracket is None:
            return None

        lo, hi = bracket
        flo = self.signed_distance(lo, lon_deg, upper)
        for _ in range(45):
            mid = lo + (hi.tt - lo.tt) / 2.0
            fm = self.signed_distance(mid, lon_deg, upper)
            if fm == 0.0 or hi.tt - lo.tt < 1e-10:
                lo = mid
                break
            if (fm > 0) == (flo > 0):
                lo, flo = mid, fm
            else:
                hi = mid
        return lo + (hi.tt - lo.tt) / 2.0

    def find_lower_transit_between(self, t0, t1, lon_deg: float):
        """下中天兼容入口。"""
        return self.find_transit_between(t0, t1, lon_deg, upper=False)

    def find_upper_transit_between(self, t0, t1, lon_deg: float):
        """上中天兼容入口。"""
        return self.find_transit_between(t0, t1, lon_deg, upper=True)

    def find_transit(self, day: Date, lon_deg: float, upper: bool = False):
        """在北京时间 day 这一日内搜索指定类型的中天。"""
        start_bjt = datetime(day.year, day.month, day.day, tzinfo=BJT)
        end_bjt = start_bjt + timedelta(days=1)
        t0 = self.ts.from_datetime(start_bjt.astimezone(timezone.utc))
        t1 = self.ts.from_datetime(end_bjt.astimezone(timezone.utc))
        return self.find_transit_between(t0, t1, lon_deg, upper)

    def find_lower_transit(self, day: Date, lon_deg: float):
        return self.find_transit(day, lon_deg, upper=False)

    def find_upper_transit(self, day: Date, lon_deg: float):
        return self.find_transit(day, lon_deg, upper=True)

    def clock_hours(self, t) -> float:
        """钟面时刻（小时，[0,24)）——按北京时间读取，与查询日期无关。"""
        dt = t.astimezone(BJT)
        return dt.hour + dt.minute / 60.0 + dt.second / 3600.0

    def forward_clock_gap(self, t_from, t_to) -> float:
        """从 t_from 的钟面时刻推进到 t_to 的钟面时刻所需小时数，按 24h 环绕取正向最小值。"""
        return (self.clock_hours(t_to) - self.clock_hours(t_from)) % 24.0

    def relative_mid_start(self, t0, t_prev) -> float:
        """时段起点相对 T0 的偏移（天，负数）：回退前一次钟面推进量的一半。"""
        return -(self.forward_clock_gap(t_prev, t0) / 2.0) / 24.0

    def relative_mid_end(self, t0, t_next) -> float:
        """时段终点相对 T0 的偏移（天，正数）：前进后一次钟面推进量的一半。"""
        return (self.forward_clock_gap(t0, t_next) / 2.0) / 24.0

    def local_apparent_solar_time(self, t, lon_deg: float) -> float:
        """当地视太阳时（小时）：LAT = 12h + 太阳时角。"""
        lst = t.gast + lon_deg / 15.0
        return (12.0 + lst - self.sun_ra_hours(t)) % 24.0


def fmt_hours(hours: float) -> str:
    total = int(round(hours * 3600)) % 86400
    h, rem = divmod(total, 3600)
    m, s = divmod(rem, 60)
    return f"{h:02d}:{m:02d}:{s:02d}"


def fmt_duration(days: float) -> str:
    total = int(round(days * 86400))
    h, rem = divmod(total, 3600)
    m, s = divmod(rem, 60)
    return f"{h} 小时 {m:02d} 分 {s:02d} 秒"


def parse_date(text: str) -> Date:
    """接受 YYYY-MM-DD / YYYY-M-D，月日可省略前导零。"""
    parts = text.strip().split("-")
    if len(parts) == 3 and all(p.isdigit() for p in parts):
        return Date(int(parts[0]), int(parts[1]), int(parts[2]))
    raise ValueError(text)


def report_group(solver: Solver, day: Date, t0, lon_deg: float, upper: bool, verbose: bool) -> bool:
    """输出一类中天及其时段。upper=False 为下中天/同符时段，True 为上中天/反符时段。"""
    kind = "上" if upper else "下"
    period = "反符" if upper else "同符"

    if t0 is None:
        print(f"{day.isoformat()} 当天不过{kind}中天，请查询下一天的时刻。")
        return False

    # 太阴日约 24.8h；同类中天落在 ±18~30 小时窗口内，各恰好一次。
    prev_t = solver.find_transit_between(t0 - 30 / 24, t0 - 18 / 24, lon_deg, upper)
    next_t = solver.find_transit_between(t0 + 18 / 24, t0 + 30 / 24, lon_deg, upper)
    if prev_t is None or next_t is None:
        print(f"无法定位相邻{kind}中天，计算中止。", file=sys.stderr)
        return False

    # 相对中点：以 T0 为锚点，前后各退/进半个"钟面推进量"。
    start = t0 + solver.relative_mid_start(t0, prev_t)
    end = t0 + solver.relative_mid_end(t0, next_t)

    print(f"月球{kind}中天（北京时间）：{t0.astimezone(BJT):%Y-%m-%d %H:%M:%S}")
    print(f"对应世界时（UTC）　　：{t0.utc_datetime():%Y-%m-%d %H:%M:%S}")
    print(f"{period}时段开始（北京）　：{start.astimezone(BJT):%Y-%m-%d %H:%M:%S}")
    print(f"{period}时段结束（北京）　：{end.astimezone(BJT):%Y-%m-%d %H:%M:%S}")
    print(f"{period}时段长度　　　　　：{fmt_duration((end.tt - start.tt))}")

    if verbose:
        print(f"前一个{kind}中天（北京）　：{prev_t.astimezone(BJT):%Y-%m-%d %H:%M:%S}")
        print(f"后一个{kind}中天（北京）　：{next_t.astimezone(BJT):%Y-%m-%d %H:%M:%S}")
        gap_prev = solver.forward_clock_gap(prev_t, t0)
        gap_next = solver.forward_clock_gap(t0, next_t)
        print(f"钟面推进量 Δ_prev/Δ_next：{gap_prev*60:.2f} / {gap_next*60:.2f} 分钟")
        print(f"时段起点的月球时角 H　：{fmt_hours(solver.hour_angle_hours(start, lon_deg))}")
        print(f"时段终点的月球时角 H　：{fmt_hours(solver.hour_angle_hours(end, lon_deg))}")
        ra_m = solver.moon_ra_hours(t0)
        ra_s = solver.sun_ra_hours(t0)
        lat = solver.local_apparent_solar_time(t0, lon_deg)
        delta_alpha = (ra_m - ra_s) % 24.0
        expect = (delta_alpha + (12.0 if upper else 0.0)) % 24.0
        diff = ((lat - expect + 12.0) % 24.0) - 12.0
        tag = "+12h" if upper else ""
        print(f"月球视赤经 α_m　　　：{fmt_hours(ra_m)}")
        print(f"太阳视赤经 α_☉　　　：{fmt_hours(ra_s)}")
        print(f"当地视太阳时 LAT　　：{fmt_hours(lat)}")
        print(f"Δα = α_m - α_☉　　　：{fmt_hours(delta_alpha)}")
        print(f"校验 LAT ≡ Δα{tag}　：{'一致' if abs(diff) < 0.0003 else '偏差 ' + str(round(diff * 3600, 2)) + ' 秒'}")

    return True


def main() -> int:
    cfg = load_config()
    parser = argparse.ArgumentParser(
        description="查询某日月球上/下中天时刻及同符/反符时段（北京时间）。"
    )
    parser.add_argument(
        "date",
        nargs="?",
        default=datetime.now(BJT).date().isoformat(),
        help="北京时间日期，格式 YYYY-MM-DD（默认今天）",
    )
    parser.add_argument(
        "--lon",
        type=float,
        default=cfg["longitude_deg"],
        help=f"东经度数（默认 {cfg['longitude_deg']}）",
    )
    parser.add_argument(
        "--config",
        action="store_true",
        help="显示当前配置后退出",
    )
    parser.add_argument(
        "--verbose",
        action="store_true",
        help="显示前后中天时刻、钟面推进量、边界时角与 Δα 自检",
    )
    args = parser.parse_args()

    if args.config:
        print(json.dumps(cfg, ensure_ascii=False, indent=2))
        return 0

    try:
        day = parse_date(args.date)
    except ValueError:
        print(f"日期格式错误：{args.date}，应为 YYYY-MM-DD", file=sys.stderr)
        return 2

    if not 1850 <= day.year <= 2149:
        print("日期超出 DE440s 星历范围（1850-2149）", file=sys.stderr)
        return 2

    if not (-180.0 <= args.lon <= 180.0):
        print("经度应在 -180 到 180 之间（东经为正）", file=sys.stderr)
        return 2

    solver = Solver(cfg["ephemeris"])
    print(f"日期：{day.isoformat()}　东经：{args.lon:.6f}°　时区：UTC+8")

    lower = solver.find_lower_transit(day, args.lon)
    upper = solver.find_upper_transit(day, args.lon)
    ok_lower = report_group(solver, day, lower, args.lon, upper=False, verbose=args.verbose)
    ok_upper = report_group(solver, day, upper, args.lon, upper=True, verbose=args.verbose)

    return 0 if (ok_lower or ok_upper) else 1


if __name__ == "__main__":
    sys.exit(main())
