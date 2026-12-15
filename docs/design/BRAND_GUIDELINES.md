# DocWorkspace — Brand Guidelines

**Version:** 1.0 · 4 December 2026
**Status:** the mark is implemented; the wordmark, icon set and splash rules are implemented where named. Anything specified but not implemented is marked **specified**.

---

## 1. What the brand has to say

DocWorkspace is not a notes app and not a cloud drive. It is a small, local piece of infrastructure that makes one computer's documents reachable from a phone, with the computer still holding the originals. The brand therefore has a narrow, unglamorous job: **be trusted with the only copy**.

Six attributes, each with a consequence in design:

| Attribute | What it rules out |
|---|---|
| **Trust** | No playful mascots, no illustrated "delight", no gradient that suggests vapour |
| **Clarity** | No ornament that does not carry information; no icon whose meaning needs a tooltip |
| **Precision** | Optical alignment matters; a misaligned column header is a trust defect, not a style preference |
| **Simplicity** | One mark, one accent, no secondary decorative colour |
| **Connected work** | Two objects in the mark, never one; connection is shown by overlap, not by a link glyph |
| **Reliability** | Motion is short and dull on purpose; nothing bounces |

**Personality:** a well-made instrument. Closer to a dictionary than to a dashboard.

---

## 2. The mark

### 2.1 Concept

Two sheets of paper, the second slightly rotated behind the first, one corner held up in amber. The front sheet is the document; the ghost behind it is the copy on the other device. The amber corner is the only coloured element, and it is the *part that changes* — the edit that travels. Nothing is added to explain it: no arrows, no clouds, no phones.

This concept already existed and it works, so it is preserved rather than replaced. What changed in this pass is how it is specified, scaled and protected.

### 2.2 Geometry

Implemented in `apps/android/app/src/main/res/drawable/ic_brand_mark.xml` (1024 × 1024 viewport):

| Element | Value |
|---|---|
| Plate | rounded square, 1024 × 1024, corner radius 232 (`--brand-plate`) |
| Plate colour | `#0C1633` |
| Ghost sheet | `#DCE8FC` at 45 % opacity, rotated −7° about the centre |
| Front sheet | `#FFFFFF`, 86 px corner radius, 650 × 790 at (197, 143) |
| Fold | `#FFB65A`, a 178 × 178 right triangle at the top-right corner |
| Optical centre | the fold pulls weight to the top right, so the plate is used as drawn; never re-centre the sheet |

Rules:

- The fold is **always** the top-right corner. A fold anywhere else reads as a dog-ear and means damage.
- The ghost is **never** above 50 % opacity, or it competes with the front sheet at 16 px.
- On a light plate the ghost becomes ink at 8 % and the plate becomes `#0C1633` only when a plate is required; on paper the mark can drop the plate entirely (§2.4).

### 2.3 Sizes and clear space

| Use | Size | Variant |
|---|---|---|
| Rail header (Windows) | 32 px | plated, full |
| Window / taskbar icon | 16, 24, 32, 48, 256 | plated, simplified (§2.5) |
| Android launcher | 108 dp with 72 dp safe zone | adaptive, plated background + vector foreground |
| Android monochrome | system-themed | `ic_launcher_monochrome.xml`, single path, no fold colour |
| Documentation | 24 px and above | full |

**Clear space:** one fold-width (0.17 × plate) on all sides, minimum 4 px at small sizes.

**Minimum size:** 16 px plated, 20 px unplated. Below 16 px, use the simplified glyph.

### 2.4 Variants

| Variant | When | Implementation |
|---|---|---|
| **Primary** — white sheet on deep plate, amber fold | app icon, rail, splash | `ic_brand_mark.xml`, `src-tauri/icons/*` |
| **Monochrome** — single ink path, fold cut out | places that forbid colour, Android themed icons | `ic_launcher_monochrome.xml` |
| **Inverse** — plate omitted, sheet in `--text` with amber fold | inside a document or print header | specified |
| **Disabled / greyscale** — plate `--line-2`, sheet `--surface-3` | not used; an unavailable app is not a thing | — |

Never recolour the fold. It is the one signal the identity owns, and the product already spends amber on attention (§4).

### 2.5 Small-size treatment

At 16–24 px the ghost disappears into noise and the fold turns to mud. The small variant therefore:

1. drops the ghost sheet entirely,
2. keeps the fold but squares its hypotenuse (no diagonal antialiasing at 16 px),
3. increases the front sheet's corner radius from 86 to 120 so the silhouette does not read as a square.

This is what the current `icons/32x32.png` and `16`-sized entries approximate; regenerating them from the vector with these rules is **specified**, not done.

### 2.6 Misuse

Never: rotate the whole mark, add a second accent colour, put the mark on a photograph, outline the plate, apply a drop shadow, stretch, place the wordmark inside the plate, or use the fold as a standalone "logo".

---

## 3. Wordmark

**Type:** Newsreader Medium for the wordmark/display voice and Figtree for interface text, bundled in both apps under the SIL Open Font License. No custom lettering and no network font service.

| Property | Value |
|---|---|
| Case | `DocWorkspace` — one word, camel case, never "Doc Workspace" |
| Weight | 600 |
| Tracking | −0.02em at 14–16 px, −0.03em above 24 px |
| Size pairing | wordmark cap height = 0.52 × plate height when locked up with the mark |
| Lockup gap | 0.44 × plate width |
| Baseline | wordmark baseline aligns with the bottom third of the plate |

**Tagline** (only where a second line is affordable, never in the app rail): *Your workspace, on your network.* Sentence case, `--text-2`, 0.86 × wordmark size, no tracking change.

The in-app rail implements the lockup: the small mark, a calm gap, and `brand-name` at 16 px in Newsreader. A machine-role sub-line may appear only when it carries state the person needs; it is product information, not branding.

---

## 4. Colour

The identity uses **one** accent surface (ink) and **one** signal colour (amber). Everything else is neutral. This is deliberate: a product with two accents cannot use either to mean anything.

| Role | Light | Dark | Meaning |
|---|---|---|---|
| Plate / ink | `#17202E` | `#ECEFF2` (as ink-on-dark) | the product's own voice, primary buttons |
| Amber | `#975707` (`#FFB65A` in the mark) | `#F2BC77` | attention, the fold, the one thing to look at |
| Canvas | `#F6F4EF` | `#101216` | the page |
| Surface | `#FFFEFA` | `#171A1F` | a raised thing |
| Text | `#17202E` | `#ECEFF2` | reading |
| Muted | `#525B68` | `#A7AEBA` | metadata |
| Danger | `#C0362B` | `#F6968D` | destructive, errors |

Amber is **never** used for decoration, hover, focus or "brand moments". If amber appears, something needs a human. Full values and contrast proofs: `DESIGN_SYSTEM.md` §2.

---

## 5. Typography

Two bundled families with limited weights. The UI is set at about 13 px because the product is dense with file names, sizes and times; a 16 px base at this density produces a page that scrolls for no reason.

- Display: `--font-display` (Newsreader) for screen titles, the wordmark, document titles and editorial reading surfaces.
- Text: `--font-ui` (Figtree) for navigation, tables, controls and dense metadata.
- Numerals: `font-variant-numeric: tabular-nums` wherever numbers stack in a column (sizes, times, counts). A proportional 1 next to a tabular 0 makes a list look broken.
- Monospace: `--font-mono` for addresses, fingerprints and identifiers only.

No letter-spaced lowercase. Letter-spacing is used in exactly two places: tightened (−0.01 to −0.03em) on headings, and widened (0.07–0.1em) on 11 px uppercase section eyebrows.

---

## 6. Voice

- State the fact, then the consequence. "1 document with two versions — both versions are safe."
- Never blame. "Missing from this PC · open to restore", not "File not found".
- Never promise. "Nothing leaves your network" is true; "bank-level security" is not a sentence we can defend.
- The computer is "this PC". The phone is "your phone". Never "the client" or "the device" in user-facing copy.
- Numbers are digits, not words, above one: "3 folders", not "three folders".
- No exclamation marks, no emoji, no "Oops".

---

## 7. Imagery and motion

There is no photography and no illustration. The interface is the brand. Where an empty state needs a picture, it uses an outline glyph at 2× the UI icon size in `--text-3`, never a cartoon.

Motion follows one rule: **explain, don't decorate**. Page changes slide 8 px in the direction the navigation implies; menus fade 6 px; nothing overshoots. Springs belong to Android only (MD3 Expressive), and even there the spring must settle, not wobble.

---

## 8. Implementation map

| Asset | File | State |
|---|---|---|
| Vector mark | `apps/android/app/src/main/res/drawable/ic_brand_mark.xml` | implemented |
| Monochrome mark | `.../drawable/ic_launcher_monochrome.xml` | implemented |
| Adaptive launcher | `.../mipmap-anydpi-v26/ic_launcher.xml` | implemented (background + foreground + monochrome) |
| Windows icons | `apps/windows/src-tauri/icons/{16,32,128,128@2x,icon}.png`, `icon.ico`, `icon.icns` | implemented; small-size refinement specified (§2.5) |
| Rail lockup | `apps/windows/src/App.tsx` `.rail-brand`, `.brand-mark`, `.brand-name`, `.brand-sub` | implemented |
| Wordmark type | `--font-display`, `--tracking-tighter` in `apps/windows/src/design-system.css` | implemented |
| Splash identity | `values/themes.xml` `windowBackground` = `@color/window_background` | implemented as a colour; a mark-on-canvas splash is **specified** |
| Brand raster | `apps/windows/src/assets/brand-256.png` | implemented |

---

## 9. Verification

- Mark rendered at 32 px in the rail: `docs/design/evidence/overview-light.png`, `overview-dark.png`.
- Launcher: adaptive icon defined in three layers; **not visually verified** — no device or emulator run was available in this pass.
- Contradiction resolved: the vector uses `#0C1633` for the plate while the CSS uses `#111C33` / `#0C1424`. These are within one step of each other but are not the same value, and the brand cannot have three inks. `#0C1633` is canonical; the CSS values are close enough that the difference is invisible at any size, but a single source is **specified** in `DESIGN_SYSTEM.md` §8.
