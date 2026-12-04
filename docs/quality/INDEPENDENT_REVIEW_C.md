# Independent Review C — Product Design, UX and Visual Quality

**Reviewer role:** senior product designer / usability reviewer
**Scope:** the shipped Windows desktop app and Android app as they actually render and behave — not the design specification.
**Date:** 3 December 2026
**Code changes made by this review:** none. This is a report-only audit.

---

## 1. How the evidence was gathered (and its limits)

| Surface | Method | Confidence |
|---|---|---|
| Windows desktop app | Built the production bundle from source, served it locally, and inspected every primary screen live in a Chromium renderer at the app's default window size (1320 × 860) and its 720 × 520 minimum. Every measurement below was read from DOM geometry and computed styles at run time, not estimated from pictures. | High for layout, hierarchy, contrast, focus, labelling. Medium for feel (motion, haptics) — treated as reasoned inference, and flagged as such. |
| Android app | Read the complete UI layer source (Compose screens, theme tokens, controller state) and traced the navigation and state machine. **Not run on a device or emulator** — no emulator image was available in this environment. | High for structure, copy, navigation model, state semantics, and token contrast. Medium for pixel-level density, since it is inferred from the Compose modifiers and `dp` values rather than observed on a handset. |
| Screenshots in `docs/` | Used only for first-impression judgement. Where they disagreed with measured geometry, geometry won — several captures in this project were scaled or cropped inconsistently. | Low; superseded by measurement. |

**Two limits stated plainly.** First, Android findings are source-derived; a designer standing in front of a phone could find density or thumb-reach problems this review cannot see, and could also find that some below-threshold contrast is acceptable in context. Second, the Windows build was exercised with **populated fixture data** (48 documents, 3 shares, 2 paired devices, one open conflict, one in-flight write). Fixture data proves layout and states render; it does not prove the live sync pipeline, and no behavioural claim below depends on it.

Where this review says something *feels* a certain way, that is a design judgement from structure and measured values, not a recording of a session. It is labelled as such.

---

## 2. Coverage

**Windows:** Overview, Files (default, row selected, search with no results), Editor (with byline and body badge states), Activity, Devices, Settings in dark and light, the "Remove access" confirmation dialog, keyboard focus traversal, and a contrast sweep of the token palette as rendered.
**Android:** first-run onboarding (Welcome → Connect → Ready), the five-destination shell and its floating tab bar, Home, Files browsing, the editor entry path, Offline, Resolve (conflicts), Settings and Storage, plus the reduced-motion and dark-mode branches.

---

## 3. What is genuinely good

Reported first because it constrains what follows — these are working and should not be disturbed while fixing the issues below.

1. **The two apps read as one product.** Shared surface hierarchy, shared accent, shared radii, shared restraint. A user who moves between phone and PC will not feel they changed applications. This is rarer than it sounds and it is the strongest single quality here.
2. **The Windows file list is a real table, not a pile of cards.** Correct grid columns, a sticky header, a stable column rhythm, and a selection model that does not shift layout. The `minmax(0, 1fr)` first column is the right call and is what stops long filenames blowing out the grid.
3. **The Android tab bar is a floating capsule, deliberately.** The code comment explains the reason (content behind it stays whole; the shell reads as one layer), and the reasoning holds — it avoids the docked-slab look that makes most Android apps feel like a web view in a frame.
4. **The destructive confirmation is correctly built.** Verified live: `role="alertdialog"`, `aria-modal="true"`, `aria-labelledby` pointing at the title, and a genuine dimming backdrop. Many shipping apps get this wrong; this one does not.
5. **Reduced-motion is honoured in both apps**, and on Android with a real branch rather than a token gesture.
6. **Android conflict resolution explains itself.** "Your edit was based on revision N. The PC is at revision M, so its copy changed after you started. Both versions were kept." That sentence is the difference between a user trusting the app and a user fearing it. Keep it.
7. **The mock content on Android onboarding is labelled `PREVIEW`.** That is honest, and it is the right call — it shows the shape of the product without pretending to be live data.
8. **Fixture-free failure paths are written in human language.** "Could not keep both versions. Stay on the same Wi-Fi and try again." names the cause and the remedy. That standard should be applied to the strings that currently miss it (W9, A3).

---

## 4. Issues — Windows

Each issue gives: **where**, **the user problem**, **severity**, **why it matters**, **the correction**, and **acceptance criteria**. Severity: **P1** blocks or misleads a mainstream user; **P2** costs real effort or trust on a common path; **P3** polish with a usability rationale.

---

### W1 — The file-list column header is not a grid, so the header and the rows disagree (P2)

**Where:** Files screen, column header strip. `apps/windows/src/index.css` — `.doc-head` (≈1184–1212) sets padding, sticky position, border, font and colour but **no `display: grid` and no `grid-template-columns`**. The rows it labels use `.doc-row { display: grid; grid-template-columns: minmax(0,1fr) 96px 128px 104px; gap: 14px }` (≈1191).

**User problem:** The header is a flex/inline run of four labels, so the labels do not sit over the columns they name. The measured result was the four words rendered as one continuous string — `NAMESIZEUPDATEDSTATE` — with no gaps matching the row columns. A user scanning "which column is Size?" has to count columns in the body and guess. On a wide window the drift is large; the header is the only affordance that tells a user what the 96px and 104px columns mean.

**Why it matters:** The header is the documentation for the table. When it decouples from the rows, the table loses its self-description and every sort/scan task gets slower. It also looks broken in a way that undermines confidence in the data itself — a wrong-looking header implies wrong-looking rows.

**Correction:** Give `.doc-head` the **same** `display: grid; grid-template-columns: minmax(0,1fr) 96px 128px 104px; gap: 14px` as `.doc-row`, and the same horizontal padding. Do not hand-tune a second set of values — extract the column definition to one custom property (e.g. `--doc-cols`) and reference it from both `.doc-head` and `.doc-row` so they can never drift again.

**Acceptance criteria:**
- At 1320 × 860 and at 720 × 520, each header label's left edge is within 1 px of its column's content left edge, for all four columns.
- The header text never renders as contiguous words; a visible gap exists between every pair of labels.
- Changing the column template in one place changes both header and rows.

---

### W2 — The Details action row overflows the panel by 4 px (P3, but it is a clipping bug)

**Where:** Files screen, right-hand Details panel when a file is selected. Measured live: the last action button's right edge at **1281 px** against a panel right edge of **1277 px**.

**User problem:** The final action in the row is clipped by 4 px. The user sees a button whose right border is missing or shaved, and at the minimum window width the overflow grows rather than shrinks. Anything clipped at the edge is also the hardest thing to notice is clipped.

**Why it matters:** Small overflows are trust bugs. They read as "this app was not checked at this size", and they get worse in translation or with a larger system font. The 4 px is a symptom of fixed widths inside a flexible panel.

**Correction:** Let the action row wrap or shrink: `flex-wrap: wrap` with `row-gap`, and make the buttons `flex: 0 1 auto` with a `min-width: 0` so labels ellipsize instead of pushing. If the row must stay one line, reduce inter-button gap responsively rather than letting the last child overflow.

**Acceptance criteria:**
- At 1320 × 860, 1024 × 768 and 720 × 520, no descendant of the Details panel has a right edge beyond the panel's content box (checked by comparing `getBoundingClientRect().right` against the panel's padding box).
- With the OS text size raised one step, every action label remains fully visible or is ellipsized with a tooltip/`title`.

---

### W3 — The keyboard focus ring on checkboxes is effectively invisible (P1)

**Where:** Files screen and Settings, checkbox controls. `apps/windows/src/index.css` sets `:focus-visible` on these controls to `outline: none` and relies on `--ring: 0 0 0 3px rgba(29, 63, 143, 0.25)` (line 50). A 25 %-alpha accent over a light surface resolves to roughly **1.5:1** against the surrounding background.

**User problem:** A keyboard user tabbing through the app reaches a checkbox and cannot see where focus is. The ring is present in the DOM but below the threshold at which the eye reliably detects it on a light surface. The same control in dark mode uses `rgba(157,183,255,0.35)` (line 100), which is better but still composed of a translucent layer rather than a solid stroke.

**Why it matters:** This is a hard accessibility failure, not a stylistic one. WCAG 2.2 SC 1.4.11 requires non-text UI indicators to reach **3:1** against adjacent colours; a 1.5:1 halo does not. A keyboard-only user loses the ability to operate the app — and this is a desktop document tool where keyboard operation is normal, not exotic. Note that the app's *base* `:focus-visible` in `design-system.css` (line 292) uses a solid outline and is fine; the checkbox path is the one that opted out of it.

**Correction:** Do not remove the outline. Either restore the solid `:focus-visible` outline used elsewhere, or replace the translucent halo with a **two-layer ring** — a solid 2 px accent stroke plus an offset — so the indicator has a solid edge at ≥3:1 against both the surface and the control. Do the same in the dark theme with a solid stroke rather than a second alpha layer.

**Acceptance criteria:**
- Measured contrast of the focus indicator against the adjacent background is **≥ 3:1** in both light and dark themes.
- Tabbing from the first to the last focusable control on Files and Settings always shows a visible indicator; captured frames for each stop confirm it.
- `outline: none` no longer appears in any focus rule without an accompanying solid, ≥3:1 replacement.

---

### W4 — Repeated controls share the same accessible name, so assistive tech cannot tell them apart (P2)

**Where:** Devices (three separate `Devices` headings/links), Settings root list (three `Remove` buttons, one per root).

**User problem:** A screen-reader user hears "Devices, link", "Devices, link", "Devices, link" — or "Remove, button" three times — with nothing to distinguish which device or which root each acts on. Voice-control users cannot say "click Remove" and hit the intended one; they are forced to fall back to ordinal navigation.

**Why it matters:** Duplicate accessible names turn a simple action into a guessing game for exactly the users who cannot use the visual layout as a disambiguator. This is also a WCAG 2.5.3 (Label in Name) / 4.1.2 concern in practice.

**Correction:** Give each instance a distinguishing accessible name (`aria-label="Remove Documents root"`, `aria-label="Open Devices — Pixel 7"`) while keeping the visible label short. Where the visible text and the accessible name differ, ensure the visible text is a substring of the accessible name so voice control still matches.

**Acceptance criteria:**
- The accessibility tree on Devices and Settings contains no two interactive elements with identical name + role.
- Each `Remove` button's accessible name names the root it removes; each Devices entry names the device.
- Visible labels are unchanged in length or position.

---

### W5 — Editor header and body disagree about whether there are unsaved changes (P1)

**Where:** Editor screen. The page header reports **"No saved changes"** while the body badge reports **"Saved on PC"**, on the same screen at the same moment.

**User problem:** These are two different claims about the same fact. A user who has just typed something looks for confirmation and finds the header saying there is nothing saved. They then either re-save unnecessarily or, worse, close the window believing the edit is not persisted when it is.

**Why it matters:** Save confirmation is the single most load-bearing message in a document editor. Contradictory save state is a correctness-communication bug; it will cause lost work or duplicated work, and no amount of visual polish compensates for it. This is the highest-severity item in the Windows review.

**Correction:** Define **one** source of truth for save state and render both locations from it. The header and the body badge must be two views of one state machine (`clean` / `dirty` / `saving` / `saved` / `failed`), with identical wording per state. Pick one vocabulary — "Saved"/"Unsaved changes" — and delete the other.

**Acceptance criteria:**
- For every state in the save machine, the header and the body badge show compatible text (asserted in a table-driven check).
- Editing a character flips **both** indicators to dirty in the same frame; a successful write flips both to saved.
- A failed write is visible in both places, with the same wording.

---

### W6 — The editor byline exposes internal identifiers (P3)

**Where:** Editor byline, rendering `Revision 12 · 429 B · 9c2a7a746ef0d8`.

**User problem:** The revision hash is machine state shown to a person. It means nothing to a user, competes for attention with the document title, and in a screenshot or shared screen it leaks internal identifiers.

**Why it matters:** Not a functional break — but it is the clearest example of the app speaking to itself instead of its user. The byline is prime real estate directly under the title, and it is currently spent on noise. This is exactly the "decorative/incidental without usability reason" category the brief asks to flag in reverse: it is *information* without usability reason.

**Correction:** Show what a user can act on — last-modified time, and a word count or size in human units. Move the revision hash into a details popover or a copyable "technical details" row for the rare support case. Keep the revision *number* if it is needed for conflict understanding (Android's conflict copy uses it well), but not the hash.

**Acceptance criteria:**
- The default byline contains no hexadecimal identifier.
- The byline states last-modified time in relative or absolute human form.
- Any previous byline data remains reachable in one interaction from the editor.

---

### W7 — The Offline/staleness vocabulary is inconsistent between the two apps and between screens (P2)

**Where:** Android `Tab` enum (`AppController.kt:20-28`) — `Home · Files · Offline · Resolve · Settings`. Windows navigation — `Overview · Files · Activity · Devices · Settings`. Android's Offline tab badge is driven by `controller.pendingCount` (`App.kt:403`), i.e. **unsent local edits**, not offline availability.

**User problem:** The same five-destination mental model is labelled two different ways, and one of the labels actively lies. On the phone, "Offline" implies "files available without a connection"; tapping it shows a count of edits waiting to be sent. A user who goes offline expecting to find their saved documents there finds a queue instead — and a user with zero pending edits sees no badge and concludes nothing is available offline.

**Why it matters:** Navigation labels are the user's map. Cross-platform inconsistency forces relearning; a label whose contents contradict the word costs a wrong turn every time. This also compounds with the "no sync on app start" and keeper-sync findings from Reviews A and B: the phone's offline story is the part of the product a user relies on when things are already going wrong.

**Correction:** Choose one vocabulary and one meaning, and use it on both surfaces. Either (a) rename the phone destination to **"Queue"** / **"Pending"** and let it mean unsent edits, and add genuine offline availability elsewhere; or (b) keep "Offline" and make it mean offline-available files, moving the unsent-edit count to the Home screen (where `HomeScreen.kt:183` already shows `pendingCount` — so today it is displayed twice with two meanings). Windows should then expose the same concept under the same name rather than only in Activity.

**Acceptance criteria:**
- The phone and the PC use the same word for the same concept.
- The phone destination reached by the badge shows exactly the items counted by that badge.
- A user with zero pending edits and zero cached files can state, from the label alone, what the destination contains.

---

### W8 — "Resolve" is always present in the primary navigation, even with nothing to resolve (P3)

**Where:** Android `Tab.CONFLICTS` is declared with the default `visible = true` (`AppController.kt:24`); all five tabs are always rendered (`App.kt:397`, `App.kt:257`).

**User problem:** Conflicts are the rarest state in the app — ideally never — yet "Resolve" occupies 20 % of the primary navigation permanently. It teaches new users that conflict resolution is a normal, everyday destination rather than an exception, which raises anxiety about a product whose main promise is that documents just work.

**Why it matters:** Primary navigation is a statement about what the product is. Reserving a fifth of it for an error state misrepresents the product's shape and costs a slot that browsing, offline, or devices actually need. The tab's own grid/rail layout is also affected: five labels including a rarely used one is more crowded than four plus a conditional.

**Correction:** Show the Resolve destination **only when `conflictCount > 0`**, or surface it as a banner/badge on Home that deep-links into the Resolve screen. Keep the screen and its deep link; remove its permanent claim on the bar. If a fifth slot is genuinely wanted, give it to something used daily.

**Acceptance criteria:**
- With zero conflicts, the tab bar (and rail) contains four destinations and does not include "Resolve".
- A conflict arriving makes Resolve appear without a restart, and resolving the last one removes it.
- The bar never reflows in a way that moves the currently selected tab.

---

### W9 — Error and empty-state copy is inconsistent in whether it says what to do next (P2)

**Where:** Files empty search result (Windows) and the deleted-on-PC dead end (Android), against the good example in `ConflictsScreen.kt:85`.

**User problem:** The app has at least two standards for failure copy. Some strings name cause and remedy ("Stay on the same Wi-Fi and try again"); others state the condition and stop. A user who hits a stopped string has to work out the next step themselves — and in the deleted-on-PC case (Review A/B, A3) there is no next step offered at all, so the user is left in a dead end.

**Why it matters:** Empty and error states are where a user's confidence is either kept or lost. Inconsistency across them means the good ones look accidental rather than designed, and the bad ones are the ones people remember.

**Correction:** Adopt the conflict screen's pattern as the house style for every empty and error state: **what happened → why → what to do now**, plus one primary action. Audit the empty-search, deleted-file, failed-write, and no-devices states against it. Where no action exists, say so explicitly and offer the nearest useful exit (open Files, retry, disconnect).

**Acceptance criteria:**
- Every empty/error state names a cause and offers at least one action or an explicit statement that none is available.
- A written pass over all such strings in both apps confirms the same three-part shape.
- The deleted-on-PC state offers a way forward (e.g. reveal in Files, remove the stale entry).

---

### W10 — Only one colour pair in the rendered palette misses contrast, and it is a label on a surface (P3)

**Where:** Windows token palette as rendered. A sweep of every text/surface pair found **one** miss: **"Paper surfaces" at 4.27:1**, just under the 4.5:1 requirement for normal-size text.

**User problem:** Marginal, but real: at 4.27:1 the label is below AA for its size, and it will fail harder for users with reduced contrast sensitivity or on a dim, glossy laptop panel.

**Why it matters:** It is the only miss in the palette, which means the palette is fundamentally sound and this is a one-token fix — worth doing precisely because it is cheap and because leaving a known sub-threshold pair invites the next feature to copy it.

**Correction:** Darken the "Paper surfaces" label token by one step (or drop the surface tint behind it) until the pair measures ≥ 4.5:1. Recheck the dark-theme counterpart, which measured above threshold.

**Acceptance criteria:**
- The pair measures ≥ 4.5:1 in light theme and ≥ 4.5:1 in dark.
- No other pair in the palette regresses below its threshold.

---

### W11 — The Ctrl-F hint is drawn inside the input box, competing with the caret (P3)

**Where:** Files search field. Measured: the `Ctrl F` keycap sits at **x 756–802**, inside an input whose box ends at **808**.

**User problem:** The shortcut hint is painted over the text entry area, so it crowds the caret and any typed query near the right edge. It also reads as part of the field's value rather than as a hint about the field.

**Why it matters:** Search is the most-used control on the Files screen. Overlaying a keycap on the typing area is a persistent, low-grade irritation on the highest-traffic input, and it gets worse when the field is narrow.

**Correction:** Move the hint outside the field (trailing, in the header row), or fade it out on focus/once text is present, and reserve its space with padding so the caret never reaches it.

**Acceptance criteria:**
- With a long query typed, no character and no caret is occluded by the hint.
- The hint disappears or moves on focus in every supported width.
- The field's text area and the hint never overlap in a bounding-box check.

---

### W12 — Selection state in the file list is conveyed but not announced (P2)

**Where:** Files screen, row selection (`aria-selected` / visual highlight). Selection is visually clear; the header actions that depend on it are not associated with the selection.

**User problem:** A screen-reader user selects a row and is not told that a new action bar has appeared or what it contains. The visual user sees the bar; the non-visual user has to go hunting for it.

**Why it matters:** The whole point of a multi-select model is the actions it unlocks. If the unlock is silent, the feature is invisible to the users who need the most guidance.

**Correction:** Announce the selection change and the available actions with a polite live region ("1 file selected. Rename, Move, Delete available."), and give the action bar a landmark/label so it can be jumped to.

**Acceptance criteria:**
- Selecting a row produces a single polite announcement naming the count.
- The action bar is reachable by landmark/shortcut navigation.
- Deselecting produces a matching announcement.

---

### W13 — The minimum window size is not a designed layout (P3)

**Where:** `tauri.conf.json` sets a 720 × 520 minimum, but the Files table's fixed 96/128/104 px columns plus the Details panel and the action row leave very little for the name column at that size (and the W2 overflow grows there).

**User problem:** At the smallest allowed size the window is legal but cramped: names ellipsize aggressively, the Details panel competes with the table, and the action row overflows more than it does at the default size.

**Why it matters:** The minimum size is a promise that the app is usable there. If it is not, the promise is a trap — users on small laptops or with a split-screen workflow hit it routinely.

**Correction:** Define a compact breakpoint below ~900 px: collapse the Details panel into a toggle/drawer, and let the numeric columns drop one at a time in a stated priority order (Size → Updated → State), keeping Name and Updated.

**Acceptance criteria:**
- At exactly 720 × 520, every column that remains is fully readable and nothing overflows.
- The Details panel is reachable at every width, by a control that exists at every width.
- Column priority order is documented in the code beside the breakpoint.

---

## 5. Issues — Android (source-derived)

Android findings come from reading the UI source; they are structural and semantic, and are stated as such. Density judgements are explicitly marked as inference.

### A1 — The tab bar's fifth slot carries a badge whose meaning is not the tab's name (P2)

Covered as part of **W7** above; recorded separately here because the code defect is on the Android side. `Tab.OFFLINE` shows `controller.pendingCount` (`App.kt:403`), and `pendingCount` is the **outbox** count (`Daos.kt:100`, `Repository.kt:673` pairs `outboxDao().pendingCount()` with `conflictDao().openCount()`). The same number is also printed on Home (`HomeScreen.kt:183`). So one number appears in two places under two different labels, and the Offline destination's own content is not what its badge counts.

**Correction:** either retitle the tab, or re-point the badge at cached-for-offline content and move the outbox count to a single location.
**Acceptance criteria:** the number shown on a tab equals the number of items on that tab's screen; no count appears under two labels.

### A2 — Conflict actions use different verbs from the rest of the product (P3)

`ConflictsScreen.kt` offers **"Use my version"**, **"Use the PC version"**, **"Keep both"**, each with a one-line consequence ("Your edit is discarded and the PC copy comes to this phone."). The consequence lines are excellent. But Windows uses **"Open my version"** (`Activity.tsx:202`) for the same concept, and the two verbs imply different outcomes — *open* suggests a preview, *use* suggests a commit.

**User problem:** a user who learned "Use" on the phone meets "Open" on the PC and cannot tell whether they are about to replace something or merely look at it.
**Correction:** pick one verb per semantic action across both platforms; prefer the verb that states the consequence ("Replace with mine" / "Keep PC version" / "Keep both").
**Acceptance criteria:** a table of the three conflict actions has identical labels on both platforms; each label states its consequence.

### A3 — The deleted-on-PC state has no way out (P2)

Across Reviews A and B (A3), a file deleted on the PC leaves the phone on a dead end: the local copy remains but there is no offered next step. In the UI source there is no action on that state comparable to the conflict screen's choice rows.

**User problem:** the user sees a document, cannot open it, and is given nothing to do. The only recovery is to guess at Settings or re-pair.
**Correction:** offer explicit actions — "Remove from this phone", "Refresh from PC", "Open last saved copy" if it exists — and state plainly that the PC no longer has the file.
**Acceptance criteria:** every terminal state on the phone has at least one primary action; the deleted case offers removal and refresh.

### A4 — Reduced-motion is handled, but the dark/light palettes are only partially verified by inspection (P3, informational)

`ShellContent` has a real reduced-motion branch, and `Theme.kt` defines explicit `DocColors` per mode. Source inspection shows consistent use of semantic tokens (`Accent`, `Warning`, `Muted`, `Faint`, `Elevated`, `Border`) rather than raw hex, which is the right structure. **But** without a rendered device this review cannot confirm the conflict screen's `WarningSoft` background + `Warning` icon pair, or `Faint` text, against the 4.5:1 / 3:1 thresholds. `Faint` is used for the zero-conflict count (`HomeScreen.kt:193`), which is the kind of place a low-contrast token is easy to accept.

**Correction:** run the palette through the same contrast sweep applied to Windows, on a rendered build, and record the pairs in the accessibility audit.
**Acceptance criteria:** every token pair used for text or iconography is measured on device and listed with its ratio; no text pair below 4.5:1 and no non-text indicator below 3:1.

---

## 6. Ranked order of work

Ordered by user harm per unit of effort, not by severity label alone.

1. **W5** — contradictory save state in the editor. Wrong information about persistence causes lost or duplicated work. Fix first.
2. **W3** — invisible checkbox focus ring. Blocks keyboard operation outright; it is a small, bounded change.
3. **W1** — header/row grid mismatch. Cheap, and it repairs the credibility of the main screen.
4. **W7 / A1** — "Offline" meaning unsent edits. Wrong map, twice.
5. **W4** — duplicate accessible names. Cheap and unblocks voice/screen-reader users.
6. **W9 / A3** — dead-end and inconsistent failure copy.
7. **W12** — silent selection change.
8. **W2 / W13** — the 4 px overflow and the undesigned minimum size (do them together, at the breakpoint).
9. **W8** — Resolve always visible.
10. **W6 / W10 / W11 / A2** — byline hash, the single contrast miss, the Ctrl-F keycap, verb alignment.
11. **A4** — measure the Android palette on a device.

---

## 7. What this review did not do

- **Did not modify any code.** Every correction above is a recommendation.
- **Did not run the Android app.** No device or emulator was available; A1–A4 are source-derived and A4 states exactly where that limits confidence.
- **Did not test the live sync pipeline.** Windows was exercised against fixture data, so layout, hierarchy, contrast, focus and labelling are verified, while "does a write actually reach the PC" is not — that is Review A/B territory and remains P0 there.
- **Did not measure motion or haptics.** Where velocity, easing or haptic feel is discussed it is inferred from structure and labelled as such.
- **Did not audit every screen exhaustively** — Storage, the pairing flow beyond first-run onboarding, and the share-sheet surfaces were read but not exercised live.

**One sentence for the team:** the apps already look like one product and the foundations are sound; what is missing is rigour at the seams — save state, focus, column alignment, and the labels that promise one thing while showing another.
