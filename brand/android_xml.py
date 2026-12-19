"""Android vector assets derived from the same geometry as the masters."""
from pathlib import Path

import generate as g

ROOT = Path(__file__).resolve().parent.parent
RES = ROOT / "apps" / "android" / "app" / "src" / "main" / "res"
TILE = "M24 0h60c13.25 0 24 10.75 24 24v60c0 13.25-10.75 24-24 24H24C10.75 108 0 97.25 0 84V24C0 10.75 10.75 0 24 0z"


def vector(width: int, viewport: int, body: str) -> str:
    return (
        '<?xml version="1.0" encoding="utf-8"?>\n'
        '<vector xmlns:android="http://schemas.android.com/apk/res/android"\n'
        f'    android:width="{width}dp" android:height="{width}dp"\n'
        f'    android:viewportWidth="{viewport}" android:viewportHeight="{viewport}">\n'
        f"{body}</vector>\n"
    )


def fill(data: str, color: str, alpha: float = 1.0) -> str:
    alpha_attr = "" if alpha >= 1 else f' android:fillAlpha="{alpha:.2f}"'
    return f'    <path android:fillColor="{color}"{alpha_attr} android:pathData="{data}"/>\n'


def mark_body(scale: float = 1.0, tile: bool = False, mono: bool = False) -> str:
    body = fill(TILE, "#FF17202E") if tile else ""
    body += f'    <group android:scaleX="{scale}" android:scaleY="{scale}" android:pivotX="54" android:pivotY="54">\n'
    if mono:
        body += fill(g.FRAME, "#FF000000")
        body += fill(g.PANE_PATH, "#FF000000")
    else:
        body += fill(g.FRAME, "#FFFFFEFA")
        body += fill(g.PANE_PATH, "#FF2F5D8A")
    body += "    </group>\n"
    return body


(RES / "drawable").mkdir(parents=True, exist_ok=True)
(RES / "drawable" / "ic_brand_mark.xml").write_text(vector(48, 108, mark_body(tile=True)), encoding="utf-8")
(RES / "drawable" / "ic_launcher_foreground.xml").write_text(vector(108, 108, mark_body(scale=0.62)), encoding="utf-8")
(RES / "drawable" / "ic_launcher_monochrome.xml").write_text(vector(108, 108, mark_body(scale=0.82, mono=True)), encoding="utf-8")

# The adaptive background stays a vector too; raster mipmaps are deliberately
# absent because minSdk is 26 and every supported launcher can use adaptive icons.
(RES / "drawable" / "ic_launcher_background.xml").write_text(
    '<?xml version="1.0" encoding="utf-8"?>\n'
    '<vector xmlns:android="http://schemas.android.com/apk/res/android"\n'
    '    android:width="108dp" android:height="108dp"\n'
    '    android:viewportWidth="108" android:viewportHeight="108">\n'
    '    <path android:fillColor="#17202E" android:pathData="M0 0h108v108h-108z"/>\n'
    '</vector>\n',
    encoding="utf-8",
)

adaptive = (
    '<?xml version="1.0" encoding="utf-8"?>\n'
    '<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">\n'
    '    <background android:drawable="@drawable/ic_launcher_background"/>\n'
    '    <foreground android:drawable="@drawable/ic_launcher_foreground"/>\n'
    '    <monochrome android:drawable="@drawable/ic_launcher_monochrome"/>\n'
    "</adaptive-icon>\n"
)
anydpi = RES / "mipmap-anydpi-v26"
anydpi.mkdir(parents=True, exist_ok=True)
(anydpi / "ic_launcher.xml").write_text(adaptive, encoding="utf-8")
(anydpi / "ic_launcher_round.xml").write_text(adaptive, encoding="utf-8")
print("wrote Android vector brand assets")
