#!/usr/bin/env python3
"""生成与经度无关的月球中天数据表，供 APK 按任意经度实时求根。

原理：中天条件是 LST(t) - α_m(t) ≡ target (mod 24h)，
其中 LST = GAST(t) + lon/15。把 g(t) = GAST(t) - α_m(t) 预先算好，
App 端只需对 g(t) 做三次插值，再解 g(t) + lon/15 ≡ target。
g 与经度无关，故一张表支持任意经度。

输出 assets/moon_ra.bin：
    头部 40 字节: magic(4) version(4) start_epoch_sec(8) step_sec(4) count(4) reserved(16)
    数据: count 个 little-endian float64，为解缠后的 g(t)（单位小时，连续不取模）

解缠：相邻采样点的 g 差必须落在 [-12,12)；每步 g[i] = g[i-1] + wrap(raw[i]-raw[i-1])。
必须用 float64：g 累积到约 26 万小时，float32 的 ULP 达 ~113 秒，精度不够。

App 端读表后，g(t) 用 4 点三次插值（等距牛顿形式），再解 g(t)+lon/15 ≡ target。
"""

from __future__ import annotations

import json
import struct
import sys
import time
from datetime import datetime, timedelta, timezone
from pathlib import Path

import numpy as np

from moon_transit import Solver, load_config

ROOT = Path(__file__).resolve().parent
OUT = ROOT / "app" / "assets" / "moon_ra.bin"
STEP_SEC = 2 * 3600                      # 2 小时采样
START = datetime(2019, 12, 30, 0, 0, tzinfo=timezone.utc)
END = datetime(2051, 1, 2, 0, 0, tzinfo=timezone.utc)

MAGIC = b"MRT2"
VERSION = 2


def wrap12(x: float) -> float:
    return (float(x) + 12.0) % 24.0 - 12.0


def main() -> int:
    t0 = time.time()
    cfg = load_config()
    solver = Solver(cfg["ephemeris"])

    total = int((END - START).total_seconds()) // STEP_SEC + 1
    print(f"采样 {total} 点, 每 {STEP_SEC//3600} 小时, {START.date()} ~ {END.date()}")

    t_start = solver.ts.from_datetime(START)
    grid = t_start + np.arange(total) * (STEP_SEC / 86400.0)

    # 分块计算，避免一次性占用过多内存；raw = (GAST - α_m) mod 24
    raw = np.empty(total, dtype=np.float64)
    chunk = 2000
    for i in range(0, total, chunk):
        sl = slice(i, min(i + chunk, total))
        sub = grid[sl]
        ra = np.array([solver.moon_ra_hours(t) for t in sub])
        gast = np.array([t.gast for t in sub])
        raw[sl] = np.mod(gast - ra, 24.0)
        if (i // chunk) % 10 == 0:
            print(f"  {i}/{total}  {time.time()-t0:.1f}s", flush=True)

    # 解缠成连续序列
    g = np.empty(total, dtype=np.float64)
    g[0] = raw[0]
    diffs = np.mod(raw[1:] - raw[:-1] + 12.0, 24.0) - 12.0
    g[1:] = np.cumsum(diffs) + raw[0]

    OUT.parent.mkdir(parents=True, exist_ok=True)
    with OUT.open("wb") as fh:
        fh.write(MAGIC)
        fh.write(struct.pack(">i", VERSION))
        fh.write(struct.pack(">q", int(START.timestamp())))
        fh.write(struct.pack(">i", STEP_SEC))
        fh.write(struct.pack(">i", total))
        fh.write(b"\x00" * 16)
        fh.write(g.astype("<f8").tobytes())  # little-endian float64，避免逐点 pack 开销

    size = OUT.stat().st_size
    print(f"写出 {OUT}: {size/1024/1024:.2f} MB, 耗时 {time.time()-t0:.1f}s")
    print(f"g 范围: {g[0]:.3f} ~ {g[-1]:.3f} 小时")

    # 元信息（供 App 端校验/日期范围提示）
    meta = {
        "magic": MAGIC.decode(),
        "version": VERSION,
        "startEpochSec": int(START.timestamp()),
        "stepSec": STEP_SEC,
        "count": total,
        "startDate": "2020-01-01",
        "endDate": "2050-12-31",
        "note": "g(t)=GAST-RA_moon, unwrapped hours; longitude independent",
    }
    (OUT.parent / "moon_ra_meta.json").write_text(
        json.dumps(meta, ensure_ascii=False, indent=2), encoding="utf-8"
    )
    return 0


if __name__ == "__main__":
    sys.exit(main())
