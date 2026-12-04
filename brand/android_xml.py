"""Android vector assets derived from the same geometry as the masters."""
from pathlib import Path

import generate as g

ROOT = Path(__file__).resolve().parent.parent
RES = ROOT / "apps" / "android" / "app" / "src" / "main" / "res"

PAGE = g.page_path(g.PAGE_X, g.PAGE_Y, g.PAGE_W, g.PAGE_H, g.RADIUS, g.FOLD)
BACK_W, BACK_H = g.PAGE_W * 0.93, g.PAGE_H * 0.93
BACK_X = g.PAGE_X + (g.PAGE_W - BACK_W) / 2 - 30
BACK_Y = g.PAGE_Y + (g.PAGE_H - BACK_H) / 2 - 38
BACK = g.page_path(BACK_X, BACK_Y, BACK_W, BACK_H, g.RADIUS * 0.93, g.FOLD * 0.93)
FLAP = (
    f"M{g.PAGE_X + g.PAGE_W - g.FOLD:.1f} {g.PAGE_Y:.1f} "
    f"L{g.PAGE_X + g.PAGE_W:.1f} {g.PAGE_Y + g.FOLD:.1f} "
    f"H{g.PAGE_X + g.PAGE_W - g.FOLD:.1f} Z"
)
TILE = (
    "M232 0 H792 A232 232 0 0 1 1024 232 V792 "
    "A232 232 0 0 1 792 1024 H232 A232 232 0 0 1 0 792 V232 A232 232 0 0 1 232 0 Z"
)


def vector(viewport: int, body: str) -> str:
    return (
        f'<?xml version="1.0" encoding="utf-8"?>\n'
        f'<vector xmlns:android="http://schemas.android.com/apk/res/android"\n'
        f'    android:width="{viewport}dp" android:height="{viewport}dp"\n'
        f'    android:viewportWidth="1024" android:viewportHeight="1024">\n'
        f"{body}</vector>\n"
    )


def path(data: str, color: str, alpha: float = 1.0) -> str:
    return (
        f'    <path android:fillColor="{color}" android:fillAlpha="{alpha:.2f}"\n'
        f'        android:pathData="{data}"/>\n'
    )


# In-app brand tile: ink field, paper page, amber fold.
mark_xml = vector(
    48,
    path(TILE, "#FF0C1633")
    + '    <group android:rotation="-7" android:pivotX="512" android:pivotY="512">\n'
    + path(BACK, "#FFDCE8FC", 0.45)
    + "    </group>\n"
    + path(PAGE, "#FFFFFFFF")
    + path(FLAP, "#FFFFB65A"),
)
(RES / "drawable").mkdir(parents=True, exist_ok=True)
(RES / "drawable" / "ic_brand_mark.xml").write_text(mark_xml, encoding="utf-8")

# Monochrome layer for Android 13 themed icons: the silhouette only.
mono = vector(
    108,
    path(BACK, "#FF000000", 0.55)
    + path(PAGE, "#FF000000")
    + path(FLAP, "#FF000000"),
)
(RES / "drawable" / "ic_launcher_monochrome.xml").write_text(mono, encoding="utf-8")

adaptive = (
    '<?xml version="1.0" encoding="utf-8"?>\n'
    '<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">\n'
    '    <background android:drawable="@mipmap/ic_launcher_background"/>\n'
    '    <foreground android:drawable="@mipmap/ic_launcher_foreground"/>\n'
    '    <monochrome android:drawable="@drawable/ic_launcher_monochrome"/>\n'
    "</adaptive-icon>\n"
)
anydpi = RES / "mipmap-anydpi-v26"
anydpi.mkdir(parents=True, exist_ok=True)
(anydpi / "ic_launcher.xml").write_text(adaptive, encoding="utf-8")
(anydpi / "ic_launcher_round.xml").write_text(adaptive, encoding="utf-8")
print("wrote ic_brand_mark.xml, ic_launcher_monochrome.xml, adaptive icon XML")
