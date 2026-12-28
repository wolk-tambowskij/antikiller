#!/usr/bin/env python3
"""Builds the launcher icon from art/icon-source.png (artwork on a magenta background).

Usage: python3 tools/make_icon.py     (needs Pillow and numpy)

The launcher icon is a plain transparent bitmap per density, not an <adaptive-icon>, on purpose:
see "Launcher icon" in docs/architecture.md.
"""
from pathlib import Path

import numpy as np
from PIL import Image

ROOT = Path(__file__).resolve().parent.parent
RES = ROOT / "app/src/main/res"
LAUNCHER_PX = {"mdpi": 48, "hdpi": 72, "xhdpi": 96, "xxhdpi": 144, "xxxhdpi": 192}
EMBLEM_PX = 512  # splash screen and README
FILL = 0.96  # share of the canvas taken by the longer side of the artwork


def cut_out_magenta(image: Image.Image) -> Image.Image:
    """Magenta becomes transparency; edge pixels get partial alpha and lose the magenta tint."""
    rgb = np.asarray(image.convert("RGB")).astype(float)
    background = np.median(rgb[:20, :20].reshape(-1, 3), axis=0)

    def magenta(pixels):  # how much red and blue exceed green; the artwork itself has none of that
        return np.minimum(pixels[..., 0], pixels[..., 2]) - pixels[..., 1]

    # The background is slightly noisy, so everything above 90 % magenta is fully transparent.
    alpha = 1 - np.clip(magenta(rgb) / (0.9 * magenta(background)), 0, 1)
    safe = np.maximum(alpha, 1e-3)[..., None]
    colour = np.clip((rgb - (1 - alpha[..., None]) * background) / safe, 0, 255)
    colour[alpha == 0] = 0
    # What is still pinkish after the subtraction is residual spill.
    limit = colour[..., 1]
    spill = np.minimum(colour[..., 0], colour[..., 2]) > limit
    for channel in (0, 2):
        colour[..., channel] = np.where(spill, np.minimum(colour[..., channel], limit), colour[..., channel])
    return Image.fromarray(np.dstack([colour, alpha * 255]).round().astype(np.uint8), "RGBA")


def square(art: Image.Image) -> Image.Image:
    art = art.crop(art.getchannel("A").point(lambda a: 255 if a > 8 else 0).getbbox())
    side = round(max(art.size) / FILL)
    canvas = Image.new("RGBA", (side, side))
    canvas.paste(art, ((side - art.width) // 2, (side - art.height) // 2))
    return canvas


def save(art: Image.Image, px: int, path: Path) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    art.resize((px, px), Image.Resampling.LANCZOS).save(path, lossless=True, quality=100, method=6)
    print(f"{path.relative_to(ROOT)}: {px}x{px}, {path.stat().st_size} bytes")


def main() -> None:
    art = square(cut_out_magenta(Image.open(ROOT / "art/icon-source.png")))
    for density, px in LAUNCHER_PX.items():
        save(art, px, RES / f"mipmap-{density}/ic_launcher.webp")
    save(art, EMBLEM_PX, RES / "drawable-nodpi/emblem.webp")


if __name__ == "__main__":
    main()
