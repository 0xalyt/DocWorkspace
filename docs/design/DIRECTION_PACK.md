# DocWorkspace — Visual Direction Pack

**Status: approved 5 December 2026 and partly implemented — see §10 for the per-decision state.** The gate in §8 is closed; what shipped, what was rejected on evidence, and what is blocked are recorded there rather than here, so this section keeps describing the direction and §10 describes the work.

Reference images are in `evidence/references/` (copied from the pack, so they survive the chat). Concepts are in [`concepts/index.html`](concepts/index.html), captured at [`evidence/concepts-sheet.png`](evidence/concepts-sheet.png).

---

## 0. Where each deliverable already lives

The brief asks for seven artefacts. Six exist as reviewed documents; this pack is the index over them plus the two things that were missing — a moodboard with the references in-repo, and high-fidelity concepts for screens the product does not have yet.

| Asked for | Authoritative document | State |
|---|---|---|
| 1. Moodboard with reference screenshots | **this file, §1** | New |
| 2. Design direction document | `DESIGN_RESEARCH.md` ("Quiet Paper"), summarised and extended in **§2** | Exists |
| 3. Unified design system, both platforms | `DESIGN_SYSTEM.md` (tokens), `COMPONENT_INVENTORY.md`; parity gaps listed in **§2.5** | Exists, one drift |
| 4. Screen inventory and navigation architecture | `SCREEN_DESIGN_SPECIFICATION.md` (canonical), `INFORMATION_ARCHITECTURE.md`; gaps in **§4** | Exists, gaps named |
| 5. High-fidelity screen concepts | **`concepts/index.html`** | New |
| 6. Motion and micro-interaction specification | `MOTION_AND_INTERACTION.md`, `MOTION_SPEC.md`; approvals in **§6** | Exists |
| 7. Responsive and accessibility specification | `RESPONSIVE_SPEC.md`; parity contract in **§7** | Exists |
| Brand and logo | `BRAND_GUIDELINES.md`; concept comparison in **§3** | Needs a decision |

No existing document is superseded by this one. Where this pack disagrees with a document, the disagreement is written down as a decision, not silently applied.

---

## 1. Moodboard

Six products, studied for one thing each. The point of a moodboard is to name what is stolen and what is refused; the refusals matter more.

### 1.1 Apple Files — `evidence/references/apple-files.webp`

![Apple Files](evidence/references/apple-files.webp)

**Take:** one level of hierarchy per screen (Favourites → folder), a locations list that never becomes a tree, search as a field pinned above the content rather than a mode, and a title that is simply the place you are ("Browse").
**Refuse:** the iOS chrome itself — grouped inset lists, the tab bar capsules, the grey field behind everything. On Android we keep the platform's sheet and ripple, not Apple's grouped cards.

### 1.2 Dropbox — `evidence/references/dropbox.webp`

![Dropbox](evidence/references/dropbox.webp)

**Take:** a type or thumbnail glyph on every row so a mixed list scans by shape; recents as a horizontal band of the *same* objects the table shows; "what is where" made visible without a folder tree.
**Refuse:** the dashboard. Three large action tiles, a recent strip, a second recent strip and a storage meter is four places to look before a file. Our equivalent is one status line and one list (§2.4).

### 1.3 Craft — `evidence/references/craft.webp`

![Craft](evidence/references/craft.webp)

**Take:** the document *is* the interface — a single measure, generous leading, the toolbar quiet and out of the reading line. The coloured document cards show how far a product can go with colour; we take the restraint, not the palette.
**Refuse:** the coloured card grid as the primary file view. It scales badly past forty documents and makes a text file and a spreadsheet look like different species.

### 1.4 Things 3 — `evidence/references/things.webp`

![Things 3](evidence/references/things.webp)

**Take:** the strongest idea in the set — **the same order on every device**. Phone, desktop and watch show the same sections in the same sequence, at different densities. Also: one accent colour, section headers that are labels rather than banners, and a footer line that reports state in plain words.
**Refuse:** task-management grammar (checkboxes, "Today", "Someday"). A document is not a task.

### 1.5 Raycast — `evidence/references/raycast.webp`

![Raycast](evidence/references/raycast.webp)

**Take:** a search field that states its scope, results that carry their type on the right, and the action shown next to the row before you commit to it ("Open Application ⌘↵"). Precision as a feeling comes from *predictability*, not speed.
**Refuse:** the palette as the whole product. It is an accelerator, not a front door — most people will use the table.

### 1.6 Linear — `evidence/references/linear.webp`

![Linear](evidence/references/linear.webp)

**Take:** hairlines instead of cards, tabular numbers, right-aligned metadata, a sidebar that is a list of places rather than a control panel, and the discipline to leave most of the window empty.
**Refuse:** developer-tool density — badge counts everywhere, keyboard-only affordances, grey-on-grey.

### 1.7 The four temptations this pack rejects

Glassmorphism, gradient meshes, dark-neon accents, and the "AI dashboard" arrangement of identical rounded stat cards. All four read as a template rather than a product, and none of them survive a 640 px window.

---

## 2. Direction

**One sentence:** a quiet desk for documents that live on your own PC, where the only colour you notice is the one thing that needs you.

### 2.1 The five rules

1. **The document outranks the chrome.** In the editor, nothing but the text is at reading weight; format, encoding, sync state and shortcuts move to a footer line.
2. **Sections, not cards.** One hairline between groups of rows. A card means "this is a separate object"; most of our surfaces are not.
3. **One warm colour, used once.** Amber marks a decision waiting for the user. If two things on a screen are amber, one of them is wrong.
4. **State is said in sentences.** "Saved to this PC", "1 change is waiting for this PC", "Missing from this PC · open to restore". No "syncing…", no cloud icons, no percentages.
5. **Same order, two devices.** Home → decisions → recents, on a 1440 px window and a 390 px phone. Density changes; sequence never does.

### 2.2 Surfaces and colour (existing tokens, unchanged)

| Role | Light | Dark |
|---|---|---|
| canvas | `#f6f7f9` | `#0a0d14` |
| surface | `#ffffff` | `#141823` |
| surface-2 (inset) | `#f1f3f7` | `#1b202c` |
| rail | `#fbfbfc` | `#0d1118` |
| rail-active / selection | `#eef1f8` | `#1c2540` |
| accent (structure) | `#1e44a8` | `#9fb8ff` |
| amber (attention) | `#b8791a` | `#e2b064` |
| hairline | `#e7eaf0` | `#242a37` |

The accent is deliberately **a pair, not one hue**: deep indigo on paper, pale blue on ink. Both reach 4.5:1 against their own surface; the amber does not, so it is only ever used for a bar, a badge glyph or a 2 px edge, never for body text.

### 2.3 Type

Segoe UI Variable Display for titles (22–30 px, −0.015 to −0.028 em), Segoe UI Variable Text at 13.5 px / 1.55 for interface text, Cascadia Mono for paths, hashes and sizes. Document body 16.5 px / 1.72 within a 66-character measure. Tabular figures wherever numbers stack.

Android uses Roboto at the same sizes with platform leading; hierarchy is identical, metrics are not. This is the Things lesson applied literally.

### 2.4 What changes against today's screens

| Screen | Today | Direction |
|---|---|---|
| Windows Overview | four rounded cards in a grid; "Ready" sits in its own card | one status line, then two decisions, then the recent list; amber bar on decisions |
| Windows Files | three sort pills, "State" column, locations in a card | one sort menu naming direction, "Type" column, locations separated by a single rule |
| Windows Editor | format strip above the text, save chip beside the title | quiet footer; save state as one sentence bottom-right |
| Android | five destinations, settings as a tab | three destinations, Settings and Devices behind ⋯ |

The concepts show all four. They are opinions, drawn at real sizes, and they are the thing to approve or reject.

### 2.5 Token parity (D3) — investigated, no change needed

I wrote in the review draft that Android carried a single accent value and could not express the pale-blue accent. That was wrong: `Theme.kt`'s `DarkPalette` already sets `accent = Color(0xFF9FB8FF)` with `accentSoft = Color(0xFF1C2540)`, matching the CSS pair exactly. The drift was in my document, not in the code, so D3 closed as a correction rather than a change. Recorded here because a wrong finding in a design document is worse than no finding.

---

## 3. Brand

The current mark is two stacked folios — the far one ink-blue, the near one amber — i.e. *the same page, in two places*. That is the product's whole claim, and it survives at 24 px. The pack asks for concepts and a rationale before finalising, so here are three, with the honest trade.

| | Construction | Strength | Weakness |
|---|---|---|---|
| **A · Two sheets** (current) | 24 × 24 base grid, 32-unit artboard; near sheet at (10,4) 18×24 r3, far sheet at (4,6) 17×21 r3 at 50 % | Says the product in one form; distinguishable at 16 px because the offset is 6/32 of the width | Two overlapping shapes can mush under 20 px without the 50 % step |
| **B · Fold** | One 24 × 24 rounded square, split 50/50 at the vertical centre: left indigo, right amber | Simplest silhouette; prints and stamps well | At 16 px it is a two-tone square — no story, no recognition |
| **C · Threshold** | Rounded square with the lower-right corner cut at 45° — a page turned, a doorway | Strongest at 16 px and in a taskbar | Generic; could be any document app |

**Recommendation:** keep **A**. It is the only one of the three that means something, it is already built into `brand/*.svg` and the Android adaptive icon, and rotating it would cost a week for a weaker mark. What A needs is not replacement but a small-size pass: at 16 px drop the far sheet to a solid fill (no 50 % step) and thicken the near sheet's radius by 1 unit. That is a two-file change in `brand/build_assets.py` — after approval.

Wordmark: "DocWorkspace" in Segoe UI Variable Display 600, −0.02 em, set on the baseline of the mark's lower third; no separate wordmark glyphs, no letter-spacing tricks. Colour: the mark keeps both hues on light and dark backgrounds; the wordmark is always `--text` so it never competes with the sheets.

---

## 4. Screen architecture, and what is missing

Navigation is documented in `INFORMATION_ARCHITECTURE.md` and the per-screen specification in `SCREEN_DESIGN_SPECIFICATION.md` (`SCREEN_INVENTORY.md` is retained but superseded there). The brief names thirteen areas. I checked the Compose sources rather than assuming, and it is worth correcting the record: **most of them already exist on both platforms** — Android has `OnboardingScreen` (welcome → pair → ready, persisted), `OfflineScreen`, `ConflictsScreen`, `StorageScreen` and `SettingsScreen`, so the "Android is a viewer with two pages" picture is out of date.

| Area (from the brief) | Windows | Android |
|---|---|---|
| Onboarding | first-run setup step | `OnboardingScreen`, three steps |
| Pairing | Devices pane | `PairPage` inside onboarding |
| Home | exists | exists |
| File browsing | exists | exists |
| Search | Files only | Browse |
| Document editing | exists | exists |
| Sync | Activity + chips | Activity |
| Offline access | n/a | `OfflineScreen` + per-row state |
| Version history | exists | **no screen** — the editor has undo, the product has no revision list |
| Backups / restore | restore of missing files only | restore only; **no off-device backup on either platform** |
| Settings | exists | exists |
| Security | Devices pane shows the fingerprint | verification happens during pairing; whether it can be re-checked afterwards is not established by this review |
| Error recovery | dialogs + Activity | `ConflictsScreen` + inline errors |

**Two genuine holes, and one navigation question:**

- **History on Android.** The phone can send an edit but cannot see what the document was before it. That is a trust hole, not a missing convenience: the person who edits on a phone is the person most likely to want the previous revision. Proposed surface: the same four fields as Windows (revision, size, time, device), reached from the document's ⋯ menu; preview is a read-only sheet; restore requires the PC, and says so.
- **Off-device backup.** The one screen the product still cannot honestly draw, because the feature does not exist. `docs/product/DATA_LIFECYCLE_AND_RECOVERY.md` §B describes it: a copy of the index and the revision history written to a folder the user chooses, with a "last copy" line in Settings. Until it exists, the design is a promise, and I will not draw a promise.
- **Five destinations or three (D6).** `App.kt` documents five destinations that become a rail at 600 dp. The concept argues for three plus ⋯. This is a decision about density, not a missing screen — and it is the one place where the concepts and the shipped app disagree about structure rather than style.

---

## 5. Concepts

`concepts/index.html` — one self-contained board, drawn at true size (1440 × 900 and 390 × 844) and shown at 88 % so the whole sheet fits a reviewer's window. It uses the product's real tokens, so a concept that looks wrong here is wrong in the product too.

Boards: Windows Overview (dark), Windows Files (light), Windows Editor (dark), Android Home (light), Android Files (dark), Android Editor (light) — light and dark considered on both platforms, not one theme plus an afterthought — plus the mark strip.

![Direction concepts](evidence/concepts-sheet.png)

What each board is arguing, in one line, is in its caption. The short version: sections instead of cards, one amber decision per screen, the document alone in the editor, and the same sequence on both platforms.

---

## 6. Motion — the six decisions to approve

`MOTION_AND_INTERACTION.md` holds the catalogue. The values below already exist as tokens (`--motion-fast 110ms`, `--motion-base 170ms`, `--motion-slow 260ms`, `--motion-ease cubic-bezier(0.22, 1, 0.36, 1)`); they are listed here because the visuals cannot be reviewed without them.

1. **File opens** — the row's name cross-fades into the editor title (170 ms), the content fades up 4 px. No zoom, no card expand.
2. **Save** — the chip's dot and sentence change in place, 110 ms; no toast on success. A toast that says "saved" every time is noise; the sentence is always there.
3. **Waiting for the PC** — amber bar grows 2 → 3 px, once, 260 ms. It does not pulse. Motion that repeats is an anxiety generator.
4. **Android screens** — forward 220 ms slide + fade, back 220 ms reverse; predictive back where the platform provides it.
5. **Sheets** — 260 ms, drag-following, dismissible at 30 % or 400 px/s.
6. **Reduced motion** — all of the above become opacity-only at 90 ms, and the row animation is removed entirely (already verified: `rowAnimation: none` under `prefers-reduced-motion`).

Everything is interruptible: a second navigation starts from the current visual position, never from the start.

---

## 7. Responsive and accessibility contract

| | Windows | Android |
|---|---|---|
| Design widths | 1440, 1280, 1024, 900, 640 | 360, 412, 615 (tablet) |
| Under 900 px | rail collapses to icons; header stacks; one column | n/a |
| Type scaling | 100 / 125 / 150 % Windows text size | font scale 1.0 / 1.3 / 2.0 |
| Minimum target | 24 px, 32 px for primary | 48 dp |
| Focus | 2 px accent ring, 2 px offset, never removed | TalkBack order = visual order |
| Contrast | 4.5:1 body, 3:1 large and borders | same |
| Motion | respects `prefers-reduced-motion` | respects "Remove animations" |

Measured today (Windows, `scripts/a11y_probe.mjs`): 0 unnamed controls, 0 contrast failures, 0 targets under 24 px, no horizontal overflow at 640 px. **Android has never been measured** — the current build could not be installed on the attached device, so the right-hand column above is a specification, not an observation.

---

## 8. Approval gate — nine decisions

Answer these and the implementation can begin. Each has a recommendation; a "no" is as useful as a "yes".

| # | Decision | Recommendation |
|---|---|---|
| D1 | Sections instead of cards on Overview | **Yes** — the cards are the main reason it reads as a dashboard |
| D2 | One accent pair (indigo/ink, pale-blue/ink) with amber reserved for decisions | **Yes** |
| D3 | Add `accentOnInk` to `Theme.kt` to close the token drift | **Yes** — one field |
| D4 | Editor chrome moves to a footer line | **Yes** — Craft's lesson, and it removes the save chip competing with the title |
| D5 | Files: three sort pills → one menu that names direction | **Yes** |
| D6 | Android: five destinations → three, Settings and Devices under ⋯ | **Yes**, if pairing stays reachable in two taps |
| D7 | Brand: keep mark A, add a 16 px variant | **Yes** |
| D8 | Draw the five missing screens (§4) before implementing any of them | **Yes** — offline and history are the trust screens |
| D9 | Backups: do not draw the screen until the feature exists | **Yes** — a designed promise is still a promise |

---

## 9. What will not happen before approval

No change to `apps/windows/src` or `apps/android` for this brief. No new dependency, no font added, no icon set replaced, no motion added. The existing tests stay green because nothing they cover was touched: `tsc` 0, vitest 25/25, build OK, a11y probe 0/0/0 at 1440 and 640.

The one thing worth saying plainly: the concept boards are drawn from the same tokens as the product, so approving this direction is not a rewrite. Most of it is a subtraction — fewer cards, fewer destinations, fewer controls next to the text.

---

## 10. Implementation status

Approved 5 December 2026. This section is the record of what actually shipped; the screenshots in `evidence/review/` were re-captured afterwards, so they show the result rather than the intent.

| # | Decision | State | What was done |
|---|---|---|---|
| D1 | Sections instead of cards | **Shipped** | `attention` lost its card: hairline-separated rows with a 2 px amber edge (grey for the neutral case), a visible "Needs you / N decisions" head, and a NAME · SIZE · UPDATED label row above the recent list. The row glyph became the file format (MD, DOC, JSON, PDF, IMG) so a mixed list scans by shape. |
| D2 | Accent pair, amber reserved for decisions | **Held** | No token changed. Amber now appears on exactly one thing per screen: the decision edge, or the "Starting" dot. Structure stays indigo. |
| D3 | Close the token drift | **Closed as a non-issue** | Android already had `accent #9FB8FF` / `accentSoft #1C2540` in `DarkPalette`. §2.5 corrected. |
| D4 | Editor chrome moves to the footer | **Shipped** | Format badge, line/word count, encoding, save state and the Ctrl+S hint now sit under the document. The header is the title, History and Save — nothing else. The save sentence is computed once (`saveLabel`/`saveTone`) instead of twice. |
| D5 | One sort menu that names direction | **Shipped** | Three pills replaced by a labelled select: "Name A–Z", "Recent first", "Largest first". Removed the now-unused `Tabs` import. |
| D6 | Android five destinations → three | **Blocked, not built** | The five tabs are Home, Files, Offline, Resolve, Settings — there is no "Activity" peer, so the concept's three-plus-overflow needs an overflow surface that does not exist yet. Writing one blind, on a build that cannot be installed on the attached phone, risks stranding pairing with no way back. Drawn and left for the device. |
| D7 | Keep mark A, fix it at 16 px | **Shipped (asset only)** | `brand/mark-16.svg`: solid mid-blue far sheet instead of the 50 % step, a whole-pixel offset, tighter radius. Adaptive-icon regeneration through `brand/build_assets.py` was not run — the 32-unit mark is unchanged, so nothing regressed, but the new variant is not yet in the Android icon set. |
| D8 | Draw the missing screens first | **Partly** | Android version history is drawn (`concepts/index.html`, last group) with the four fields Windows uses and an honest footer: restore is the PC's job. Off-device backup still has no screen, because the feature still does not exist (D9). |
| D9 | Do not draw the backup promise | **Honoured** | No backup screen was drawn. |

Two defects found while implementing, fixed rather than logged:

- **Excel showed as "File".** The host reports spreadsheets as a MIME type the capability map does not name, so `.xlsx` fell through to the generic badge. `externalLabel()` now falls back to the extension (Excel, PowerPoint, CSV, Archive) before "File".
- **A version with no device left a dangling separator** (fixed earlier the same day, recorded here for completeness).

### 10.1 What is verified, and what is not

Verified in a real renderer at 1440 × 900 and 640 px: the three Windows boards, the sort menu, the editor footer, the decision rows, the format chips. `tsc` 0, vitest 25/25, production build OK, accessibility probe **0 unnamed / 0 contrast / 0 undersized**, no horizontal overflow at 640, dialog focus and Escape intact.

**Not verified:** Android, entirely. No Compose change was made in this pass (D3 needed none, D6 was blocked), so nothing on the phone can have regressed — but the drawn history screen has never run, and the 16 px mark has been seen only as an SVG, not rendered into an icon.

### 10.2 The rest of the product, brought to the same rule

D1 said sections, not cards, and shipping it on Overview alone would have left the product inconsistent — the exact failure the brief warns about ("do not redesign only the home screen"). Activity, Devices and Settings now carry `flat-sections`: section surfaces are transparent, separated by one hairline, with the heading doing the grouping. Scoped to the page root so dialogs, the editor paper, the details pane and the Appearance choice cards keep their surfaces — a control that is clickable may still look like a control; a section may not.

Activity went from four stacked cards to a page with three hairline groups; Devices from three cards to two; Settings from four to four groups separated by rules. Screenshots re-captured after the change.
