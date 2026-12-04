"""Build every icon asset from the brand masters.

Renders brand/*.svg with headless Chrome (exact 1024px, transparent where the
artwork is), then writes:

  apps/windows/src-tauri/icons/            32x32, 128x128, 128x128@2x, icon.png, icon.ico
  apps/android/app/src/main/res/mipmap-*/   legacy + round + adaptive layers
"""
import subprocess
import sys
from pathlib import Path

from PIL import Image, ImageDraw

ROOT = Path(__file__).resolve().parent.parent
BRAND = ROOT / "brand"
RENDER = BRAND / "render"
WIN_ICONS = ROOT / "apps" / "windows" / "src-tauri" / "icons"
ANDROID_RES = ROOT / "apps" / "android" / "app" / "src" / "main" / "res"

CHROME = r"C:\Program Files\Google\Chrome\Application\chrome.exe"

# Android density buckets: mdpi 1x .. xxxhdpi 4x
DENSITIES = {
    "mdpi": 1.0,
    "hdpi": 1.5,
    "xhdpi": 2.0,
    "xxhdpi": 3.0,
    "xxxhdpi": 4.0,
}


def render(svg_name: str, out: Path) -> Image.Image:
    """Render one SVG at 1024x1024 with a transparent backdrop."""
    page = BRAND / f"_render_{svg_name}.html"
    data = (BRAND / svg_name).read_text(encoding="utf-8")
    page.write_text(
        "<!doctype html><html><head><meta charset='utf-8'>"
        "<style>html,body{margin:0;padding:0;background:transparent;overflow:hidden}"
        "svg{display:block;width:1024px;height:1024px}</style></head><body>"
        + data
        + "</body></html>",
        encoding="utf-8",
    )
    subprocess.run(
        [
            CHROME,
            "--headless=new",
            "--disable-gpu",
            "--hide-scrollbars",
            "--force-device-scale-factor=1",
            "--default-background-color=00000000",
            "--window-size=1024,1024",
            f"--screenshot={out}",
            page.resolve().as_uri(),
        ],
        check=True,
        capture_output=True,
    )
    page.unlink()
    image = Image.open(out).convert("RGBA")
    if image.size != (1024, 1024):
        sys.exit(f"{svg_name}: unexpected render size {image.size}")
    return image


def resize(image: Image.Image, size: int) -> Image.Image:
    return image.resize((size, size), Image.LANCZOS)


def circle(image: Image.Image, size: int) -> Image.Image:
    """Round launcher icon: the mask is part of the legacy asset here."""
    big = resize(image, size * 4)
    mask = Image.new("L", (size * 4, size * 4), 0)
    ImageDraw.Draw(mask).ellipse((0, 0, size * 4 - 1, size * 4 - 1), fill=255)
    out = Image.new("RGBA", (size * 4, size * 4), (0, 0, 0, 0))
    out.paste(big, (0, 0), mask)
    return out.resize((size, size), Image.LANCZOS)


def main() -> None:
    RENDER.mkdir(parents=True, exist_ok=True)
    tile = render("icon-tile.svg", RENDER / "tile-1024.png")
    fg = render("icon-fg.svg", RENDER / "fg-1024.png")
    bg = render("icon-bg.svg", RENDER / "bg-1024.png")
    print("rendered tile, foreground and background masters")

    # ---- Windows ---------------------------------------------------------
    WIN_ICONS.mkdir(parents=True, exist_ok=True)
    for name, size in (
        ("32x32.png", 32),
        ("128x128.png", 128),
        ("128x128@2x.png", 256),
        ("icon.png", 512),
    ):
        resize(tile, size).save(WIN_ICONS / name, optimize=True)
    ico_sizes = [(16, 16), (24, 24), (32, 32), (48, 48), (64, 64), (128, 128), (256, 256)]
    tile.save(WIN_ICONS / "icon.ico", sizes=ico_sizes)
    print("wrote Windows icons:", ", ".join(p.name for p in sorted(WIN_ICONS.glob("*"))))

    # ---- Android ---------------------------------------------------------
    for bucket, scale in DENSITIES.items():
        folder = ANDROID_RES / f"mipmap-{bucket}"
        folder.mkdir(parents=True, exist_ok=True)
        legacy = int(48 * scale)
        adaptive = int(108 * scale)
        resize(tile, legacy).save(folder / "ic_launcher.png", optimize=True)
        circle(tile, legacy).save(folder / "ic_launcher_round.png", optimize=True)
        resize(fg, adaptive).save(folder / "ic_launcher_foreground.png", optimize=True)
        resize(bg, adaptive).save(folder / "ic_launcher_background.png", optimize=True)
    print("wrote Android launcher icons for", ", ".join(DENSITIES))


if __name__ == "__main__":
    main()
