# DocWorkspace — Brand Guidelines

Status: the mark and its construction are approved and unchanged. This
document governs how the identity behaves in the product; the geometry masters
remain documented in `docs/design/BRAND.md` and generated from `brand/`.

## 1. What the brand is

**Two sheets, one workspace.** A back sheet sits slightly rotated behind the
page being worked on; the front sheet carries one oversized amber fold.

That is the whole idea. It says local-first, calm, editorial and human without
drawing a cloud, a lock, a folder or a robot. The fold is the only warm element
in the identity, so it survives a 16px taskbar icon and a themed launcher mask.

Personality: **quietly capable**. A colleague who keeps your drafts safe, not a
product that celebrates itself.

## 2. Mark rules

| Rule | Value |
| --- | --- |
| Minimum size, in-product | 20px (Windows), 22dp (Android) |
| Minimum size, launcher/favicon | 16px; use the tile master, never the bare glyph |
| Clear space | 25% of the tile width on every side |
| Approved colourways | full colour on ink, full colour on paper, monochrome system tint |
| Backgrounds | any canvas or card token; never over a photograph or a gradient |
| Rotation | only the −8° already built into the back sheet; never rotate the tile |
| Effects | the single built-in shadow; no glows, outlines, bevels or extra folds |

The mark is never redrawn, recoloured per-screen, cropped, stretched, used as a
letter “D”, or placed inside another shape. It is never animated: no bounce, no
fold opening, no shine.

### Wordmark

“DocWorkspace” is set as one word, capital D and capital W, in Segoe UI
Variable Display Semibold with −0.02em tracking. On Android the same lockup is
drawn in the system font at the same weight and optical size. The lockup is
used only where the product introduces itself — rail header, first run, About,
store listing. It is not repeated inside content headers or empty states.

Product name in prose: **DocWorkspace**, one word, no space, no hyphen.

## 3. Colour application

The brand is ink, paper and one amber fold. The interface applies that
hierarchy, not the palette literally.

| Surface | Share | What uses it |
| --- | --- | --- |
| Ink / near-black | ~60% of dark UI, headings and primary actions in light | rail, titles, primary buttons |
| Paper / white | ~30% | cards, editor, lists |
| Accent blue | <5% | focus, selection, current navigation, links |
| Amber | <2% | the mark, attention states, conflict review |
| Semantic red/green | <2% | only when the state is real |

- The accent is a working colour, not a decorative one. A screen with no
  selection or focus shows no accent.
- Amber is never a button colour and never a background wash larger than a
  banner. It marks the fold in the identity and attention in the product.
- Dark mode keeps the same shares. The tile gradient is not reused as a page
  background; the app canvas is `#0A0F1B`, quieter than the icon.
- The mark may sit on the rail’s paper or ink surface. It never sits on an
  accent or semantic fill.

## 4. App icon and launch

- Windows: the ICO/PNG set from `src-tauri/icons`; tile and mark are the
  approved masters. The taskbar and Start menu show the tile, not the glyph.
- Android: adaptive foreground uses the mark at 62% of the safe zone, with the
  ink gradient as the background layer and a monochrome layer for themed
  icons. Round, squircle and full-bleed masks all keep the fold visible.
- Splash/launch: ink background (`#0A1124`) with the mark centred at 96–120dp,
  no wordmark, no spinner, no tagline. The first real screen follows
  immediately; the launch screen is not a marketing surface.
- Windows window title is `DocWorkspace`; the first paint uses the app canvas,
  not a white flash. No custom chrome, no branded title bar.

## 5. Empty states and product art

Empty states are typographic, not illustrated scenes. One drawn glyph in a soft
token circle, a short title, one sentence that says what will appear and why,
and at most one action. No mascots, no isometric folders, no floating papers,
no gradients.

The single permitted “illustration” is the mark itself on first run and About.
Everything else uses the icon family at 20–22px.

## 6. Voice

- Plain, specific, calm. “Nothing leaves your network.” not “Bank-grade
  security.”
- Name the object and the consequence: “Delete *Field notes.md*? The file moves
  to the Recycle Bin on this PC.”
- No exclamation marks, no “Oops!”, no robot humour, no “supercharge”.
- Numbers carry units and time: “8.2 KB”, “34 min ago”, “1 change in flight”.
- A failure states what happened, then the next step, in that order.
- Sentence case for headings, buttons and labels. Uppercase only for micro
  labels with letter-spacing.

## 7. Cross-platform consistency

| Element | Windows | Android | Must match |
| --- | --- | --- | --- |
| Mark geometry | same masters | same masters | yes |
| Tile colour | `#0A1124 → #20345C` | same | yes |
| Fold colour | `#FFD9A0 → #F0962E` | same | yes |
| Wordmark | Segoe UI Variable Display Semibold | system semibold, same tracking | optically |
| Accent | `#1D3F8F` / `#9DB7FF` | same | yes |
| Canvas | `#F5F6F8` / `#0A0F1B` | same | yes |
| Launch | window canvas, no splash art | ink splash, centred mark | intent |

Platform differences are input conventions, not identity: Material ripples on
Android, hover and keyboard focus on Windows; the mark, palette, type voice and
copy do not change.

## 8. Don’t

- Don’t place the mark in a coloured rounded square different from the approved
  tile.
- Don’t use the amber fold as a generic warning icon, a bullet or a progress
  colour.
- Don’t add a second accent, a gradient background, glass, neon or 3D.
- Don’t set the wordmark in another typeface, all caps, or with a space.
- Don’t put the logo in every card header; it belongs to the shell and the
  first-run moment.
- Don’t use emoji, stock photography or AI-generated art in product surfaces.
- Don’t celebrate routine success with confetti, sound or a full-screen modal.

## 9. Review

Any new surface is checked against three questions:

1. Would this still look like DocWorkspace with the logo removed?
2. Is the warm element earning attention, or decorating?
3. Does the copy sound like a careful colleague?

If the answer to the first is no, the surface is using the brand as wallpaper.
