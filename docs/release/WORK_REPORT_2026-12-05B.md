# Work report — 2026-12-05 (second pass)

Everything after `df32998`, in the order it happened, including the parts that broke. This is the
engineering log, not the product summary: the product-facing verdicts live in
`LAUNCH_READINESS_REPORT.md` §13–§14, the design direction in `design/DIRECTION_PACK.md`, and the
quality targets in `product/QUALITY_PROGRAM.md`.

**Range:** `df32998 → a93870f`, six commits, **73 files, +7,243 / −84**.
**Working tree at the time of writing:** clean. Dev server on `127.0.0.1:5173` (live preview, PID 32512).

---

## 0. Method

Three kinds of work, kept separate because conflating them is how work gets claimed without evidence:

1. **Looked at the product.** Compiled fixture build, driven through Chromium/Edge by CDP scripts,
   measured in the renderer (heights, positions, contrast, accessible names, CLS).
2. **Read the product.** Compose and React sources, Rust host, the design documents that claim to
   govern them.
3. **Wrote down what could not be looked at.** Android runtime and the packaged Windows shell are
   still unobserved; every such gap is labelled rather than smoothed over.

---

## 1. Commit-by-commit

| Commit | Files | Diff | What it was for |
| --- | --- | --- | --- |
| `0411f84` | 19 | +423 / −11 | PROMPT 9: renderer-driven review; three P1 defects fixed |
| `a35a117` | 5 | +16 / −2 | Proving the deep-link fix instead of assuming it |
| `42e6f8e` | 10 | +817 / −0 | Reference pack, moodboard, hi-fi concepts, brand comparison |
| `e2631a5` | 19 | +377 / −63 | Building the approved direction on Windows |
| `4521228` | 10 | +36 / −4 | Carrying the same subtraction to Activity, Devices, Settings |
| `a93870f` | 42 | +5,584 / −14 | Seven skills installed, then used; audit, plans, taste canvas, shift probe |

The last commit is large because vendored skill files (`canvas.js`, `measure.mjs`, `shifts.cjs`,
`CATALOG.md`) are counted in it. Product code across all six commits is roughly 800 lines.

---

## 2. Phase A — the rendered review (`0411f84`, `a35a117`)

### What was done

- Wrote `scripts/review_capture.mjs`: a CDP driver that opens the fixture build at 1440×900 and 640 px,
  walks all five sections, opens a document, opens history, opens a version preview, writes twelve PNGs
  to `docs/design/evidence/review/`, and prints layout diagnostics as JSON.
- Three P1 defects found by looking rather than reading:

| Defect | Cause (verified) | Fix |
| --- | --- | --- |
| `#/settings` deep link only worked on a fresh launch | `App.tsx` read the hash once in `initialTab()`; navigation used `replaceState` | `hashchange` listener |
| Header 340 px tall at ≤900 px, primary action stranded at y≈318 | `flex: 1 1 280px` on the title block is a **height** basis once the header becomes a column; measured title block 280 px, header 340 px | Narrow-width override in `design-system.css`; after: header **137 px**, button top **115 px** |
| Version Preview crashed with `Cannot read properties of null (reading 'text')` | `readVersion` reply dereferenced without a check; the fixture API had no `read_version` command at all | Guard that refuses a non-text reply; fixture returns the host's shape |

- P2/P3 fixed in the same pass: version rows with an unknown device rendered a dangling `·`; the table's
  "State" column listed formats (now Type/Text); sort pills did not state direction.

### The mistake in this phase

I verified the deep-link fix with `document.title` **while the editor was open** — and the editor owns
the title, so the check proved nothing either way. `a35a117` moved the probe to a screen with no open
document and asserted on the `<h1>`: `Files → Settings → Files`. The lesson is in the commit message so
the next person does not repeat it.

---

## 3. Phase B — direction pack (`42e6f8e`)

- Copied the six reference images from the chat into `docs/design/evidence/references/` (attachments are
  not durable sources).
- `docs/design/DIRECTION_PACK.md`: moodboard with take/refuse per reference, the direction in one place,
  brand comparison, the two genuine holes, nine gated decisions.
- `docs/design/concepts/index.html`: a static board at true sizes — Windows 1440×900 (Overview dark,
  Files light, Editor dark), Android 390×844 (Home light, Files dark, Editor light), painted with the
  shipped tokens, rendered to `docs/design/evidence/concepts-sheet.png`.
- Corrected a claim I had written from memory: Android already had `OnboardingScreen`, `OfflineScreen`,
  `ConflictsScreen`, `StorageScreen`, `SettingsScreen`. The real holes are **Android version history**
  and **off-device backup**.

### What went wrong here

`preview_screenshot` on the concept board produced a cropped, rescaled image that made me chase a
layout overflow that did not exist (`scrollWidth === clientWidth`). The preview panel's capture is not a
faithful 1:1 render. Resolution: render evidence with `msedge --headless=old --screenshot` instead, which
is pixel-exact. That is now the method for any full-page evidence.

---

## 4. Phase C — building the direction (`e2631a5`)

| Decision | Result | Where |
| --- | --- | --- |
| D1 sections over cards | Overview: decisions are hairline rows with a 2 px amber edge; visible "Needs you / N decisions"; column labels; format chip instead of a generic file icon | `Home.tsx`, `design-system.css` |
| D2 accent pair, amber for decisions | No token changed; audit found amber on one thing per screen | — |
| D3 Android accent drift | **Closed as a non-issue.** `Theme.kt` already had `accent #9FB8FF`, `accentSoft #1C2540`. The drift was in my document | `DIRECTION_PACK.md` §2.5 corrected |
| D4 editor chrome to the footer | Format badge, counts, encoding, save sentence, Ctrl+S hint moved under the document; header is title, History, Save | `Editor.tsx` |
| D5 one sort menu | Three pills → labelled `<select>`: "Name A–Z / Recent first / Largest first" | `Browse.tsx` |
| D6 Android 5 tabs → 3 | **Not built** (see §7) | — |
| D7 16 px mark | `brand/mark-16.svg` (solid far sheet, whole-pixel offset, tighter radius); icon set not regenerated | `brand/` |
| D8 draw missing screens | Android history drawn in the concepts board | `concepts/index.html` |
| D9 no backup promise | Honoured; no backup screen drawn | — |

Two defects found while implementing: `.xlsx` rendered as "File" (the host reports spreadsheets as a
MIME type the capability map does not name → `externalLabel()` now falls back to the extension), and the
dangling device separator from Phase A.

### Build failures in this phase, and how they happened

1. **`TS2657: JSX expressions must have one parent element`.** I inserted the column-label `<div>` next to
   `<ul>` inside a ternary that owed a single child. Fixed with a fragment.
2. **`Multiple exports with the same name "fileKind"` (esbuild), then `TS2323/TS2393/TS2552`.** `format.ts`
   already exported `fileKind`; I added a second one, then my cleanup deleted only part of it, leaving a
   half-function referencing a map that no longer existed. Net effect: two failed builds and a mangled
   doc comment above `textStats`. Fixed properly by keeping the existing `fileKind` and adding
   `fileChip()` on top of it.
3. **Unused `Tabs` import** after replacing the sort control — would have failed a stricter lint.

None of these reached a commit: `tsc` and `vitest` were re-run after each repair, and only green states
were committed.

---

## 5. Phase D — consistency pass (`4521228`)

Activity, Devices and Settings were still card-on-card, the exact thing D1 rejected. Added
`flat-sections` on the three page roots.

**First attempt only reached Activity.** The three views group their sections behind *different*
wrappers (`div`, `fragment`, `split`), so `.flat-sections > .card` matched one screen out of three.
Fixed by allowing exactly one wrapper layer (`.flat-sections > * > .card`) and stopping there — anything
deeper is a card inside a card and must stay.

Verified visually afterwards, in the renderer, at 1440 and 640. The Appearance choice cards keep their
surfaces deliberately: a control that is clickable may look like a control; a section may not.

---

## 6. Phase E — skills (`a93870f`)

### Installation

`npx skills@latest add …` three times, project scope, into `.agents/skills/` with `skills-lock.json`.
Seven skills, all read in full. No global install, no duplicates, existing configuration untouched.
`.claude/skills` is a generated link farm and is git-ignored.

### Use, per skill

- **extract-taste.** Its `measure.mjs` cannot run here: it spawns Edge with `--remote-debugging-pipe` and
  the handshake never settles (`unsettled top-level await`). Tried once with a POSIX `CHROME_PATH`, once
  with a Windows path — same hang. Used the skill's documented "Without Chrome" path instead, and wrote
  `scripts/taste_measure.py` (Pillow) so the values are **measured**, not eyeballed: per-image palette
  with pixel shares, plus ground/ink contrast. Output: `taste/docworkspace-references/` (six pieces +
  source), rendered to `docs/design/evidence/taste-canvas.png`.
  **Finding that changed a belief:** five of six references are light-ground (measured grounds
  `#fdfdfd`–`#fafafa`, shares 43.7 %–72.2 %) with soft-black ink (`#282b2c`–`#454445`), so DocWorkspace's
  dark-first presentation is a choice against its own references.
- **improve-ui.** Read-only audit. Two findings survived the proof gate (formats in a `Badge` against
  DESIGN_SYSTEM ¶207; Home's `aria-hidden` column labels against ¶185). Android: **no supported
  findings**, because there is no rendered evidence and the skill forbids hierarchy claims without it.
  Plans: `PLAN-001-type-labels.md`, `PLAN-002-recent-table-semantics.md`.
- **fix-layout-shift.** Built `scripts/shift_probe.mjs` (CDP + Node's built-in WebSocket, no new
  dependency): Slow 4G, cache disabled, 390 and 1440, cold load per route, plus an interaction pass.
  Before: **CLS 0.0296**, worst route 0.0113.
- **be-superintelligent / be-delusional / be-ambitious / move-37.** Output consolidated into
  `product/QUALITY_PROGRAM.md` (baseline table, ÷30 triage, five targets with invariants and proof bars,
  anti-slop harness, verification matrix) and `IMPOSSIBLE.md` (two logs). `move-37`'s answer for the write
  path was to *not* change it, and to say so.

### Four failures inside this phase

| Symptom | Cause | Resolution |
| --- | --- | --- |
| `probe failed: No Chromium-based browser found` | `require('node:fs')` inside an ES module | switched to `import { existsSync }` |
| Probe reported **0.0000 CLS on all 11 loads** | observer installed 300 ms *after* navigation, so it was wiped when the document committed | `Page.addScriptToEvaluateOnNewDocument` |
| Still zeros, headings `—` | fixture **dev** server: ~200 unbundled modules at 400 kbit/s never finished loading in 7 s | built the production bundle, served with `vite preview` on :4173 |
| `a11y_probe` output file missing | redirect to `/tmp` from a different shell context; ran the probe twice before diagnosing | read the JSON from stdout instead |

### The layout-shift fix that did not move the number

Cause 1: five skeleton rows (34 px icon, two lines) replaced by nine real rows (22 px chip, two lines)
→ the `.page-foot` paragraph slides 295 px, then back 62 px. Fixed the *geometry* (`.skeleton-row`,
`.skeleton-chip`, `.skeleton-line/sub/meta`, count remembered per list key from the last visit).

Cause 2: one rail `svg` moves x 122 → 139 (**17 px**) at ≈3.1 s on every desktop route. Hypothesis is a
scrollbar appearing/disappearing in a scrollable region despite `main { scrollbar-gutter: stable }`;
**not proven**, therefore not "fixed".

After: **CLS 0.0296 — identical.** Reason, stated plainly: each probe run gets a fresh browser profile, so
"last visit" never exists, and the remaining shift is the *count* mismatch on a cold first visit. The
bigger skeleton did not help because it was not the count. The honest fix is persisted row counts
(`localStorage`) plus a decision about where the footnote lives — logged as T1 in the quality programme,
not faked with a `min-height`.

---

## 7. What I deliberately did not do

| Not done | Why |
| --- | --- |
| **D6 — Android 5 tabs → 3** | The five tabs are Home, Files, Offline, Resolve, Settings; there is no "Activity" peer, so an overflow surface would have to be invented. Writing a new front door blind, on a build that cannot be installed, risks stranding pairing with no way back. |
| **Android version history implementation** | Drawn (D8) but not built: it needs device runtime evidence to claim anything. |
| **Backup screen** | The feature does not exist. A designed promise is still a promise (D9). |
| **T1–T5 targets** | The brief gates broad implementation on plan approval; the plan is written, not approved. |
| **Playwright / `shifts.cjs`** | Would add a dependency for a capability the CDP probe already has. `docs/agent-skills.md` records the substitution. |
| **Committing `.claude/skills`** | Generated links, not sources; ignored. |
| **Visual-regression baselines** | Named as missing in the harness; not built in this pass. |
| **Any Android change at all** | No Compose file was touched — so nothing there can have regressed, but nothing there was verified either. |

---

## 8. Verification ledger (latest run, after all changes)

| Check | Command | Result |
| --- | --- | --- |
| Types | `npx tsc --noEmit` (in `apps/windows`) | **0 errors** |
| Front-end tests | `npx vitest run` | **25 passed / 25**, 5 files |
| Production bundle | `VITE_FIXTURES=1 npm run build` | **built in 4.16 s** |
| Accessibility | `node scripts/a11y_probe.mjs …` | **0 unnamed, 0 contrast, 0 undersized**, no overflow at 640, dialog focus/Escape intact |
| Renderer captures | `node scripts/review_capture.mjs` | 13 PNGs, no console errors |
| Layout shift | `node scripts/shift_probe.mjs … before/after` | 0.0296 total, unchanged (cause documented) |
| Deep links | capture script assertion | `Files → Settings → Files` |
| Rust host | `cargo test --release` | not re-run this pass — no Rust file changed |
| Android build | — | **not run this pass** — no Kotlin file changed |

Deliberate omissions, and why they are defensible: the Rust suite and the Gradle build were last green on
the same inputs they have now (`git diff` shows no `.rs` or `.kt` change in this range), so re-running
them would have produced the same output. That is an inference from the diff, not a measurement — it is
recorded as such.

---

## 9. Where the product actually stands

- **Windows shell:** one coherent visual language across five destinations, the editor and the dialogs.
  Measured defects from the review are fixed; the remaining known layout shift is quantified and attributed.
- **Android:** unchanged for two passes. Designs exist for a history surface; runtime evidence does not.
- **Release posture: unchanged — NO-GO for unrestricted sale, GO for a 10-person pilot.** The blockers are
  the same three: off-device recovery, code signing, independent review. This pass improved quality and
  the ability to *prove* quality; it did not change the blockers.
- **The one number worth watching:** 5,826 lines of CSS for ten screens (3,813 + 2,013), half of which exists to override
  the other half. T3 (≤3,000 lines with pixel parity) is the largest maintainability win on the table.

---

## 10. Ordered next steps

1. **Approve or reject `design-plans/PLAN-001` and `PLAN-002`** — both are one-cell / one-file changes with
   `tsc` + `vitest` + a11y as the check. Cheapest real improvement available.
2. **T1 properly:** persist per-list row counts, then re-measure; the metric is the pass criterion, and if
   the footnote still moves, change where it lives rather than hiding it.
3. **Identify the 17 px rail move** with a targeted DOM probe (which element, which container's scrollbar),
   then fix the container, not the symptom.
4. **D6 with a device in hand:** build the overflow surface, install, prove pairing is two taps away.
5. **T3 subtraction** only after 1–3, because it touches every screen and wants a visual baseline first.
