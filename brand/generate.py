"""DocWorkspace brand artwork generator.

The mark is one D made from two separated parts: a paper-white vertical sheet
or handset on the left and a slate workspace arc on the right. The small gap is
the point — two devices, one workspace. One ink, one paper, one slate accent;
no decorative gradient.

Run: python3 brand/generate.py
"""
from pathlib import Path

OUT = Path(__file__).parent

INK = "#17202E"
PAPER = "#FFFEFA"
SLATE = "#2F5D8A"

SHEET = "M36 17h6a7 7 0 0 1 7 7v60a7 7 0 0 1-7 7h-6a7 7 0 0 1-7-7V24a7 7 0 0 1 7-7z"
ARC = "M53 17h7c17 0 29 15 29 37s-12 37-29 37h-7V75h7c8 0 13-8 13-21s-5-21-13-21h-7z"


def mark(scale: float = 1.0) -> str:
    offset = 54 * (1 - scale)
    return f'''<g transform="translate({offset:.3f} {offset:.3f}) scale({scale})">
  <path d="{SHEET}" fill="{PAPER}"/>
  <path d="{ARC}" fill="{SLATE}"/>
</g>'''


def svg(body: str, width: int = 1024, height: int = 1024) -> str:
    return (
        f'<svg xmlns="http://www.w3.org/2000/svg" width="{width}" height="{height}" '
        f'viewBox="0 0 108 108">{body}</svg>\n'
    )


def field(rounded: bool) -> str:
    rx = ' rx="24"' if rounded else ""
    return f'<rect width="108" height="108"{rx} fill="{INK}"/>'


(OUT / "icon-tile.svg").write_text(svg(field(rounded=True) + mark()), encoding="utf-8")
(OUT / "icon.svg").write_text(svg(field(rounded=False) + mark()), encoding="utf-8")
(OUT / "icon-bg.svg").write_text(svg(field(rounded=False)), encoding="utf-8")
(OUT / "icon-fg.svg").write_text(svg(mark(scale=0.82)), encoding="utf-8")
(OUT / "mark.svg").write_text(svg(mark()), encoding="utf-8")
(OUT / "mark-16.svg").write_text(
    '<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 16 16" width="16" height="16" role="img" aria-label="DocWorkspace">'
    '<rect x="1" y="1" width="14" height="14" rx="3" fill="#17202E"/>'
    '<rect x="4" y="3" width="3" height="10" rx="1.5" fill="#FFFEFA"/>'
    '<path d="M8 3h1.3c2.8 0 4.7 2 4.7 5s-1.9 5-4.7 5H8v-2h1.3c1.7 0 2.4-1 2.4-3s-.7-3-2.4-3H8z" fill="#2F5D8A"/>'
    '</svg>\n',
    encoding="utf-8",
)

lockup = f'''<svg xmlns="http://www.w3.org/2000/svg" width="1024" height="256" viewBox="0 0 1024 256">
  <svg x="18" y="18" width="220" height="220" viewBox="0 0 108 108">{field(rounded=True)}{mark()}</svg>
  <text x="278" y="138" font-family="Segoe UI Variable Display, Segoe UI, system-ui, sans-serif"
        font-size="92" font-weight="650" letter-spacing="-3" fill="{INK}">DocWorkspace</text>
  <text x="282" y="184" font-family="Segoe UI Variable Text, Segoe UI, system-ui, sans-serif"
        font-size="28" font-weight="500" letter-spacing="0.2" fill="#5A6473">Your PC, within reach</text>
</svg>
'''
(OUT / "lockup.svg").write_text(lockup, encoding="utf-8")

for name, source in (("preview.html", "icon-tile.svg"), ("preview-full.html", "icon.svg")):
    data = (OUT / source).read_text(encoding="utf-8")
    (OUT / name).write_text(
        "<!doctype html><html><head><meta charset='utf-8'>"
        "<style>html,body{margin:0;padding:0;background:#E7E2D8;overflow:hidden}"
        "svg{display:block;width:1024px;height:1024px}</style></head><body>"
        + data
        + "</body></html>",
        encoding="utf-8",
    )

print("wrote icon.svg, icon-tile.svg, icon-bg.svg, icon-fg.svg, mark.svg, lockup.svg")
