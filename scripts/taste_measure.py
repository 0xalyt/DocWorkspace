"""Measure the six visual references: size, palette with shares, ink and ground.

The extract-taste skill normally measures an image through Chromium
(`measure.mjs image`), but that path hangs on this machine (Edge's
`--remote-debugging-pipe` never settles). The skill's "Without Chrome" section
allows doing the job anyway, marking how the values were obtained. These are
measured exactly from the pixels with Pillow, not read by eye.

    python scripts/taste_measure.py docs/design/evidence/references
"""
from __future__ import annotations

import sys
from pathlib import Path

from PIL import Image


def srgb(v: float) -> float:
    v /= 255.0
    return v / 12.92 if v <= 0.04045 else ((v + 0.055) / 1.055) ** 2.4


def luminance(rgb: tuple[int, int, int]) -> float:
    r, g, b = (srgb(c) for c in rgb)
    return 0.2126 * r + 0.7152 * g + 0.0722 * b


def contrast(a: tuple[int, int, int], b: tuple[int, int, int]) -> float:
    la, lb = luminance(a), luminance(b)
    hi, lo = max(la, lb), min(la, lb)
    return (hi + 0.05) / (lo + 0.05)


def measure(path: Path) -> None:
    img = Image.open(path).convert("RGB")
    w, h = img.size
    total = w * h

    # Median cut keeps large flat areas exact, which is what a UI screenshot is.
    quant = img.quantize(colors=12, method=Image.Quantize.MEDIANCUT).convert("RGB")
    counts: dict[tuple[int, int, int], int] = {}
    for rgb in quant.getdata():
        counts[rgb] = counts.get(rgb, 0) + 1

    ranked = sorted(counts.items(), key=lambda kv: kv[1], reverse=True)
    print(f"\n## {path.name} — {w}x{h}")
    for rgb, n in ranked[:10]:
        share = 100 * n / total
        if share < 0.4:
            continue
        hexv = "#" + "".join(f"{c:02x}" for c in rgb)
        print(f"  {hexv}  {share:5.1f}%  lum {luminance(rgb):.3f}")

    ground = ranked[0][0]
    inked = [c for c, n in ranked if n / total > 0.004 and contrast(c, ground) >= 4.5]
    if inked:
        # The most-used colour that is legible on the ground is the likely ink.
        ink = max(inked, key=lambda c: counts[c])
        print(f"  ground {ground}  ink {ink}  contrast {contrast(ink, ground):.2f}:1")


def main() -> int:
    root = Path(sys.argv[1] if len(sys.argv) > 1 else "docs/design/evidence/references")
    files = sorted(p for p in root.iterdir() if p.suffix.lower() in {".webp", ".png", ".jpg"})
    if not files:
        print(f"No images in {root}")
        return 1
    for path in files:
        measure(path)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
