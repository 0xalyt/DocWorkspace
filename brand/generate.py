"""DocWorkspace brand artwork generator.

The mark is Threshold: a solid workspace with its corner open, and a smaller
pane crossing through the opening — half inside, half outside. The workspace
is the PC; the pane is the device in your hand; the opening is the reach.
Built on a 48-unit grid scaled to 108. One ink, one paper, one accent.

Run: python3 brand/generate.py
"""
from pathlib import Path

OUT = Path(__file__).parent

INK = "#17202E"
PAPER = "#FFFEFA"
ACCENT = "#2F5D8A"

# The frame's L-shape: a rounded rect 6.75..87.75 (radius 18) with the region
# past 56.25 on both axes removed. Inner corner crisp, outer corners round.
FRAME = (
    "M24.75 6.75h45"
    "a18 18 0 0 1 18 18v31.5"
    "H56.25v31.5"
    "H24.75"
    "a18 18 0 0 1-18-18V24.75"
    "a18 18 0 0 1 18-18z"
)
# The pane: rounded square crossing the opening, straddling where the wall was.
PANE = '<rect x="60.75" y="60.75" width="40.5" height="40.5" rx="9"/>'



# Path form of the pane for Android vector drawables (which take pathData only).
PANE_PATH = "M69.75 60.75h22.5a9 9 0 0 1 9 9v22.5a9 9 0 0 1-9 9H69.75a9 9 0 0 1-9-9V69.75a9 9 0 0 1 9-9z"

def mark(frame_fill: str = INK, pane_fill: str = ACCENT) -> str:
    return (
        f'<path d="{FRAME}" fill="{frame_fill}"/>'
        + PANE.replace("/>", f' fill="{pane_fill}"/>')
    )


def svg(body: str) -> str:
    return (
        '<svg xmlns="http://www.w3.org/2000/svg" width="1024" height="1024" '
        f'viewBox="0 0 108 108">{body}</svg>\n'
    )


def field(rounded: bool) -> str:
    rx = ' rx="24"' if rounded else ""
    return f'<rect width="108" height="108"{rx} fill="{INK}"/>'


(OUT / "icon-tile.svg").write_text(svg(field(rounded=True) + mark(PAPER, ACCENT)), encoding="utf-8")
(OUT / "icon.svg").write_text(svg(field(rounded=False) + mark(PAPER, ACCENT)), encoding="utf-8")
(OUT / "icon-bg.svg").write_text(svg(field(rounded=False)), encoding="utf-8")
(OUT / "icon-fg.svg").write_text(svg(mark(PAPER, ACCENT)), encoding="utf-8")
(OUT / "mark.svg").write_text(svg(mark()), encoding="utf-8")
(OUT / "mark-16.svg").write_text(
    '<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 16 16" width="16" height="16" role="img" aria-label="DocWorkspace">'
    '<rect x="1" y="1" width="14" height="14" rx="3" fill="#17202E"/>'
    '<path d="M4.5 4h6.5a1.6 1.6 0 0 1 1.6 1.6V9H9.4v3H4.5a1.6 1.6 0 0 1-1.6-1.6V5.6A1.6 1.6 0 0 1 4.5 4z" fill="#FFFEFA"/>'
    '<rect x="10" y="10" width="3.4" height="3.4" rx="0.9" fill="#2F5D8A"/>'
    '</svg>\n',
    encoding="utf-8",
)

lockup = f'''<svg xmlns="http://www.w3.org/2000/svg" width="1024" height="256" viewBox="0 0 1024 256">
  <svg x="18" y="18" width="220" height="220" viewBox="0 0 108 108">{field(rounded=True)}{mark(PAPER, ACCENT)}</svg>
  <text x="278" y="138" font-family="Segoe UI Variable Display, Segoe UI, system-ui, sans-serif"
        font-size="92" font-weight="650" letter-spacing="-3" fill="{INK}">DocWorkspace</text>
  <text x="282" y="184" font-family="Segoe UI Variable Text, Segoe UI, system-ui, sans-serif"
        font-size="34" letter-spacing="1" fill="#5C6470">Your files, within reach</text>
</svg>
'''
(OUT / "lockup.svg").write_text(lockup, encoding="utf-8")
print("brand svg written")
