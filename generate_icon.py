#!/usr/bin/env python3
"""生成 App 图标：月亮圆盘 + 太极阴阳鱼 + 外围八卦爻符。

用 1024px 超采样绘制后缩放到各密度 mipmap，PIL 抗锯齿。
配色沿用 App 主题：深蓝 #16324F，银白月盘，淡金卦爻。
"""

from pathlib import Path
import math
from PIL import Image, ImageDraw

ROOT = Path(__file__).resolve().parent
S = 1024

BG = (22, 50, 79, 255)          # #16324F 主题深蓝
MOON = (233, 239, 245, 255)     # 银白月盘
YANG = (244, 248, 252, 255)     # 阳鱼（略亮）
GOLD = (206, 186, 134, 255)     # 淡金卦爻/月环

# 自顶部顺时针的八卦，每位是从外到内读的三位二进制（高位→低位），1=阳爻 0=阴爻
TRIGRAMS = [
    [1, 1, 1],  # 乾 ☰
    [1, 1, 0],
    [0, 1, 0],
    [1, 0, 0],
    [0, 0, 0],  # 坤 ☷
    [0, 0, 1],
    [1, 0, 1],
    [0, 1, 1],
]


def build() -> Image.Image:
    img = Image.new("RGBA", (S, S), (0, 0, 0, 0))
    d = ImageDraw.Draw(img)

    # 背景：深蓝圆角方形
    d.rounded_rectangle([0, 0, S - 1, S - 1], radius=int(S * 0.22), fill=BG)

    cx = cy = S // 2
    rm = int(S * 0.35)          # 月盘半径
    rt = rm - 26                # 太极半径（月盘内留一圈边）

    # 月盘外圈淡金环 + 银白盘面
    d.ellipse([cx - rm - 13, cy - rm - 13, cx + rm + 13, cy + rm + 13], fill=GOLD)
    d.ellipse([cx - rm - 7, cy - rm - 7, cx + rm + 7, cy + rm + 7], fill=MOON)

    # 太极阴阳鱼：阳打底 → 上半阴 → 上半小圆挖阳 → 下半小圆补阴
    d.ellipse([cx - rt, cy - rt, cx + rt, cy + rt], fill=YANG)
    d.pieslice([cx - rt, cy - rt, cx + rt, cy + rt], 180, 360, fill=BG)  # 上部半圆为阴
    h = rt / 2
    d.ellipse([cx - h, cy - rt, cx + h, cy], fill=YANG)   # 上半小圆：挖阳
    d.ellipse([cx - h, cy, cx + h, cy + rt], fill=BG)     # 下半小圆：补阴
    # 鱼眼与上/下半小圆内切：圆心朝大圆中心偏移 (h - eye)
    eye = int(rt / 6)
    off = h - eye
    d.ellipse([cx - eye, cy - h + off - eye, cx + eye, cy - h + off + eye], fill=BG)
    d.ellipse([cx - eye, cy + h - off - eye, cx + eye, cy + h - off + eye], fill=YANG)

    # 外围八卦：每条爻垂直于半径、沿径向排布
    rg = rm + 64
    length = 82
    thick = 17
    gap = 27
    for k, tri in enumerate(TRIGRAMS):
        theta = math.radians(-90 + k * 45)
        ux, uy = math.cos(theta), math.sin(theta)
        tx, ty = -uy, ux
        for i, is_yang in enumerate(tri):   # i=0 外爻(高位) → i=2 内爻(低位)
            r = rg + (1 - i) * gap
            px, py = cx + ux * r, cy + uy * r
            if is_yang:
                d.line([(px - tx * length / 2, py - ty * length / 2),
                        (px + tx * length / 2, py + ty * length / 2)], fill=GOLD, width=thick)
            else:
                cut = length * 0.30
                d.line([(px - tx * length / 2, py - ty * length / 2),
                        (px - tx * cut / 2, py - ty * cut / 2)], fill=GOLD, width=thick)
                d.line([(px + tx * cut / 2, py + ty * cut / 2),
                        (px + tx * length / 2, py + ty * length / 2)], fill=GOLD, width=thick)
    return img


def main() -> None:
    icon = build()
    preview = ROOT / ".build" / "icon_preview.png"
    preview.parent.mkdir(parents=True, exist_ok=True)
    icon.resize((640, 640), Image.LANCZOS).save(preview)
    print("预览:", preview)

    sizes = {"mdpi": 48, "hdpi": 72, "xhdpi": 96, "xxhdpi": 144, "xxxhdpi": 192}
    for density, size in sizes.items():
        folder = ROOT / "app" / "res" / f"mipmap-{density}"
        folder.mkdir(parents=True, exist_ok=True)
        icon.resize((size, size), Image.LANCZOS).save(folder / "ic_launcher.png")
        print(f"  {density:9s} {size}px")


if __name__ == "__main__":
    main()
