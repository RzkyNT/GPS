#!/usr/bin/env python3
"""Generate ikon launcher GPS Changer (target crosshair/radar) untuk semua densitas."""
from PIL import Image, ImageDraw
import os

RES = "/home/z/android-build/GPSChanger/app/src/main/res"
SIZES = {
    "mipmap-mdpi": 48,
    "mipmap-hdpi": 72,
    "mipmap-xhdpi": 96,
    "mipmap-xxhdpi": 144,
    "mipmap-xxxhdpi": 192,
}

BG = (10, 14, 20, 255)        # #0A0E14
ACC = (34, 229, 132, 255)     # #22E584
DIM = (24, 42, 34, 255)

def make_icon(size: int) -> Image.Image:
    img = Image.new("RGBA", (size, size), BG)
    d = ImageDraw.Draw(img)
    s = size
    pad = s * 0.16

    # rounded square background
    r = s * 0.22
    d.rounded_rectangle([0, 0, s - 1, s - 1], radius=r, fill=BG)

    cx, cy = s / 2, s / 2

    # radar rings
    ring_r = (s - 2 * pad) / 2
    d.ellipse([cx - ring_r, cy - ring_r, cx + ring_r, cy + ring_r], outline=DIM, width=max(2, int(s * 0.03)))
    mid_r = ring_r * 0.62
    d.ellipse([cx - mid_r, cy - mid_r, cx + mid_r, cy + mid_r], outline=(34, 229, 132, 120), width=max(2, int(s * 0.025)))

    # crosshair ticks
    tw = max(2, int(s * 0.035))
    tick = s * 0.10
    d.line([cx, pad, cx, pad + tick], fill=ACC, width=tw)
    d.line([cx, s - pad - tick, cx, s - pad], fill=ACC, width=tw)
    d.line([pad, cy, pad + tick, cy], fill=ACC, width=tw)
    d.line([s - pad - tick, cy, s - pad, cy], fill=ACC, width=tw)

    # center pin: circle + pointer triangle below
    pin_r = ring_r * 0.30
    pin_cy = cy - s * 0.04
    d.ellipse([cx - pin_r, pin_cy - pin_r, cx + pin_r, pin_cy + pin_r], fill=ACC)
    inner = pin_r * 0.42
    d.ellipse([cx - inner, pin_cy - inner, cx + inner, pin_cy + inner], fill=BG)

    # pointer triangle
    tri_h = s * 0.13
    tri_w = pin_r * 0.9
    top_y = pin_cy + pin_r * 0.85
    d.polygon([
        (cx - tri_w, top_y),
        (cx + tri_w, top_y),
        (cx, top_y + tri_h),
    ], fill=ACC)

    return img

for folder, size in SIZES.items():
    path = os.path.join(RES, folder)
    os.makedirs(path, exist_ok=True)
    img = make_icon(size)
    img.save(os.path.join(path, "ic_launcher.png"))
    print(f"{folder}/ic_launcher.png  {size}x{size}")

print("done")
