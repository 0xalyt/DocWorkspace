# DocWorkspace brand

> **Superseded — 4 December 2026.** This brand document was written before the
> interface was rebuilt. The current authority is `docs/design/BRAND_GUIDELINES.md`. This file is kept
> for history: it is not wrong about the plan, but it no longer describes the build.
> See `docs/INDEX.md` for what is authoritative.

> Canonical usage rules: `BRAND_GUIDELINES.md`. This file remains the record of
> the approved mark geometry and asset generation.

## The mark

Two sheets, one workspace. A back sheet sits slightly rotated behind the
document being worked on; the front sheet carries one oversized amber fold. The
fold is the only warm element, so it survives launcher masks, taskbar sizes and
themed icons, and it is the one feature people can recall a day later.

Construction, on a 1024 grid:

| Element | Geometry |
| --- | --- |
| Tile | 1024 squircle, radius 232, ink gradient `#0A1124 → #152340 → #20345C` |
| Back sheet | 94% of the page, offset −46/−44, rotated −8° about the tile centre |
| Front sheet | 650 × 790, radius 86, paper gradient `#FFFFFF → #E3ECFC` |
| Fold | 178, amber gradient `#FFD9A0 → #F0962E`, one crease at 50% ink |
| Shadow | one drop shadow, `dy 18`, `blur 22`, 50% — no stacked shadows |

Nothing is decorative beyond that: no gloss, no reflection, no second accent.

## Assets

All masters are generated from one geometry file, `brand/generate.py`:

| File | Use |
| --- | --- |
| `brand/icon-tile.svg` | primary app icon master (squircle) |
| `brand/icon.svg` | full-bleed square master |
| `brand/icon-bg.svg` | Android adaptive background layer |
| `brand/icon-fg.svg` | Android adaptive foreground, mark at 62% for the safe zone |
| `brand/mark.svg` | glyph alone, for in-app identity |
| `brand/lockup.svg` | mark plus wordmark, for design and documentation |
| `apps/windows/public/favicon.svg` | window/document favicon |

`brand/build_assets.py` renders the masters and writes:

- Windows: `32x32.png`, `128x128.png`, `128x128@2x.png`, `icon.png`, `icon.ico`
  (16/24/32/48/64/128/256 sizes inside the ICO).
- Android: `ic_launcher`, `ic_launcher_round`, adaptive foreground/background
  for mdpi…xxxhdpi, plus the monochrome layer and the in-app vector.

## Checks performed

- Rendered at 16, 24, 32, 48, 64 and 128 px on light (`#F5F6F8`) and dark
  (`#0A0F1B`) backgrounds: `brand/render/size-check.png`.
- The mark still has a readable silhouette at 16 px: the sheet fills the tile,
  the fold occupies the top-right corner, and the back sheet disappears cleanly
  rather than turning into noise.
- Light, dark, monochrome and adaptive layers are generated from the same
  geometry, so they cannot drift apart.
- Windows shell identity is taken from `src-tauri/icons`, which Tauri embeds in
  the executable and the MSI.
