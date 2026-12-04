"""DocWorkspace brand artwork generator.

One source of geometry, several masters:

  icon-tile.svg  rounded squircle, the master used for Windows .ico/.png
  icon.svg       full-bleed square (opaque), the adaptive-icon background art
  icon-fg.svg    transparent, mark scaled into Android's 66/108 safe zone
  mark.svg       the glyph alone, for in-app brand marks
  lockup.svg     mark plus wordmark, for design and documentation use

Run: python brand/generate.py
"""
from pathlib import Path

OUT = Path(__file__).parent

# ---- geometry (1024 grid) -------------------------------------------------
# The mark is a stack of two sheets: the back sheet is the workspace, the front
# sheet is the document being worked on, and its oversized amber fold is the one
# memorable feature. Proportions are tuned so the silhouette still reads at 16px.
PAGE_W, PAGE_H = 650.0, 790.0
PAGE_X, PAGE_Y = (1024 - PAGE_W) / 2 + 10, (1024 - PAGE_H) / 2 + 26
RADIUS = 86.0
FOLD = 178.0

INK_1, INK_2, INK_3 = "#0A1124", "#152340", "#20345C"
PAPER_1, PAPER_2 = "#FFFFFF", "#E3ECFC"
AMBER_1, AMBER_2 = "#FFD9A0", "#F0962E"


def page_path(x: float, y: float, w: float, h: float, r: float, fold: float) -> str:
    """A page with its top-right corner cut away for the fold."""
    return (
        f"M{x + r:.1f} {y:.1f} "
        f"H{x + w - fold:.1f} "
        f"L{x + w:.1f} {y + fold:.1f} "
        f"V{y + h - r:.1f} "
        f"A{r:.1f} {r:.1f} 0 0 1 {x + w - r:.1f} {y + h:.1f} "
        f"H{x + r:.1f} "
        f"A{r:.1f} {r:.1f} 0 0 1 {x:.1f} {y + h - r:.1f} "
        f"V{y + r:.1f} "
        f"A{r:.1f} {r:.1f} 0 0 1 {x + r:.1f} {y:.1f} Z"
    )


def defs() -> str:
    return f"""
  <defs>
    <linearGradient id="field" x1="0.08" y1="0" x2="0.62" y2="1">
      <stop offset="0" stop-color="{INK_1}"/>
      <stop offset="0.54" stop-color="{INK_2}"/>
      <stop offset="1" stop-color="{INK_3}"/>
    </linearGradient>
    <radialGradient id="glow" cx="0.12" cy="0.02" r="0.86">
      <stop offset="0" stop-color="#8FB2FF" stop-opacity="0.22"/>
      <stop offset="0.55" stop-color="#8FB2FF" stop-opacity="0.04"/>
      <stop offset="1" stop-color="#8FB2FF" stop-opacity="0"/>
    </radialGradient>
    <radialGradient id="warm" cx="0.88" cy="0.86" r="0.5">
      <stop offset="0" stop-color="{AMBER_2}" stop-opacity="0.16"/>
      <stop offset="1" stop-color="{AMBER_2}" stop-opacity="0"/>
    </radialGradient>
    <linearGradient id="paper" x1="0.08" y1="0" x2="0.92" y2="1">
      <stop offset="0" stop-color="{PAPER_1}"/>
      <stop offset="0.6" stop-color="#F6F9FF"/>
      <stop offset="1" stop-color="{PAPER_2}"/>
    </linearGradient>
    <linearGradient id="back" x1="0" y1="0" x2="0.8" y2="1">
      <stop offset="0" stop-color="#E9F1FF"/>
      <stop offset="0.55" stop-color="#CFDDF4"/>
      <stop offset="1" stop-color="#AEC4E7"/>
    </linearGradient>
    <linearGradient id="fold" x1="0" y1="0" x2="0.72" y2="1">
      <stop offset="0" stop-color="{AMBER_1}"/>
      <stop offset="0.56" stop-color="#FFB65A"/>
      <stop offset="1" stop-color="{AMBER_2}"/>
    </linearGradient>

    <filter id="lift" x="-32%" y="-32%" width="164%" height="164%">
      <feDropShadow dx="0" dy="18" stdDeviation="22" flood-color="#03060F" flood-opacity="0.5"/>
    </filter>
  </defs>"""


def mark(scale: float = 1.0) -> str:
    """The glyph: a workspace sheet behind, a document with an amber fold in front."""
    x, y, w, h, r, fold = PAGE_X, PAGE_Y, PAGE_W, PAGE_H, RADIUS, FOLD
    body = page_path(x, y, w, h, r, fold)
    crease = f"M{x + w - fold:.1f} {y:.1f} L{x + w:.1f} {y + fold:.1f}"
    flap = f"M{x + w - fold:.1f} {y:.1f} L{x + w:.1f} {y + fold:.1f} H{x + w - fold:.1f} Z"
    # Scale about the canvas centre: p -> 512 + scale * (p - 512).
    offset = 512 * (1 - scale)

    # The back sheet is rotated about the same centre so the two edges read as a
    # deliberate stack rather than a misplaced duplicate.
    back_w, back_h = w * 0.94, h * 0.94
    back_x = x + (w - back_w) / 2 - 46
    back_y = y + (h - back_h) / 2 - 44
    back = page_path(back_x, back_y, back_w, back_h, r * 0.93, fold * 0.93)

    return f"""
  <g transform="translate({offset:.2f} {offset:.2f}) scale({scale})">
    <g transform="rotate(-8 512 512)">
      <path d="{back}" fill="url(#back)"/>
    </g>
    <g filter="url(#lift)">
      <path d="{body}" fill="url(#paper)"/>
    </g>
    <path d="{body}" fill="none" stroke="#FFFFFF" stroke-opacity="0.55" stroke-width="2.5"/>
    <!-- The flap, separated from the page by one crisp crease. -->
    <path d="{flap}" fill="url(#fold)"/>
    <path d="{crease}" stroke="#B96A0C" stroke-opacity="0.5" stroke-width="4.5"
          stroke-linecap="round"/>
    <path d="M{x + w - fold + 22:.1f} {y + 22:.1f} L{x + w - 24:.1f} {y + fold - 20:.1f}"
          stroke="#FFFFFF" stroke-opacity="0.34" stroke-width="3" stroke-linecap="round"/>
  </g>"""


def svg(body: str, width: int = 1024, height: int = 1024) -> str:
    return (
        f'<svg xmlns="http://www.w3.org/2000/svg" width="{width}" height="{height}" '
        f'viewBox="0 0 1024 1024">{defs()}{body}</svg>'
    )


tile_radius = 232
field_with_rounding = (
    f'<rect x="0" y="0" width="1024" height="1024" rx="{tile_radius}" fill="url(#field)"/>'
    f'<rect x="0" y="0" width="1024" height="1024" rx="{tile_radius}" fill="url(#glow)"/>'
    f'<rect x="0" y="0" width="1024" height="1024" rx="{tile_radius}" fill="url(#warm)"/>'
    f'<rect x="3" y="3" width="1018" height="1018" rx="{tile_radius - 3}" fill="none" '
    f'stroke="#FFFFFF" stroke-opacity="0.12" stroke-width="5"/>'
)
full_bleed_field = (
    '<rect width="1024" height="1024" fill="url(#field)"/>'
    '<rect width="1024" height="1024" fill="url(#glow)"/>'
    '<rect width="1024" height="1024" fill="url(#warm)"/>'
)

(OUT / "icon-tile.svg").write_text(svg(field_with_rounding + mark()), encoding="utf-8")
(OUT / "icon.svg").write_text(svg(full_bleed_field + mark()), encoding="utf-8")
(OUT / "icon-bg.svg").write_text(svg(full_bleed_field), encoding="utf-8")
# Android adaptive icons only guarantee the middle 72/108 dp; the mark is drawn
# at 62% so nothing important is ever clipped by a launcher mask.
(OUT / "icon-fg.svg").write_text(svg(mark(scale=0.62)), encoding="utf-8")
(OUT / "mark.svg").write_text(svg(mark()), encoding="utf-8")

# Design lockup: mark plus wordmark. Text is live so this master stays editable;
# production surfaces use the raster exports, not this file.
lockup = f"""<svg xmlns="http://www.w3.org/2000/svg" width="1024" height="256" viewBox="0 0 1024 256">
  {defs()}
  <g transform="scale(0.25)">{mark()}</g>
  <text x="300" y="150" font-family="Segoe UI Variable Display, Segoe UI, system-ui, sans-serif"
        font-size="104" font-weight="600" letter-spacing="-3" fill="#0E1626">DocWorkspace</text>
  <text x="304" y="196" font-family="Segoe UI Variable Text, Segoe UI, system-ui, sans-serif"
        font-size="30" font-weight="500" letter-spacing="0.4" fill="#5A6473">Your documents, on every screen</text>
</svg>"""
(OUT / "lockup.svg").write_text(lockup, encoding="utf-8")

# Preview pages for the headless renderer.
for name, source in (("preview.html", "icon-tile.svg"), ("preview-full.html", "icon.svg")):
    data = (OUT / source).read_text(encoding="utf-8")
    (OUT / name).write_text(
        "<!doctype html><html><head><meta charset='utf-8'>"
        "<style>html,body{margin:0;padding:0;background:#0A1128;overflow:hidden}"
        "svg{display:block;width:1024px;height:1024px}</style></head><body>"
        + data
        + "</body></html>",
        encoding="utf-8",
    )

print("wrote icon.svg, icon-tile.svg, icon-bg.svg, icon-fg.svg, mark.svg, lockup.svg")
