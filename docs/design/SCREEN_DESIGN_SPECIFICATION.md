# DocWorkspace — Screen Design Specification

**Version:** 1.0 · 4 December 2026
**Scope:** the product journey, the information architecture of both apps, the interaction rules that apply to every screen, and screen-level acceptance criteria that can be checked by looking rather than by opinion.
**Companions:** `BRAND_GUIDELINES.md`, `DESIGN_SYSTEM.md`, and the earlier `docs/product/USER_JOURNEY_MAP.md` (journeys) and `docs/product/SCREEN_AND_INTERACTION_INVENTORY.md` (inventory). Where this document disagrees with the inventory, this document wins — it reflects the screens as built on 4 December 2026.

---

## 1. Five rules that decide every screen

These are not slogans; each one has a test in §6.

1. **One question per screen.** A screen answers exactly one question. Overview: *is the workspace healthy?* Files: *where is the document?* Devices: *which phones may read my files?* Activity: *does anything need me?* Settings: *what did I change?*
2. **The next action is visible without scrolling, and there is at most one of it.** If a screen has two equally weighted primary buttons, it has no primary action.
3. **State before statistics.** "Ready" outranks "48 documents". Numbers that do not change a decision are not shown.
4. **Nothing important is only in a toast.** A toast confirms; the page informs. If losing the toast loses information, the information belongs on the page.
5. **Every error names the consequence and the exit.** Not "Sync failed" but "The phone could not reach this PC. Files on the phone are unchanged. Retry, or check that this computer is awake."

---

## 2. Information architecture

### 2.1 Windows — five destinations, no more

| # | Destination | Job | Why it is not merged |
|---|---|---|---|
| 1 | **Overview** | is it healthy, what needs me | the only screen that can say "nothing needs you" |
| 2 | **Files** | find and open a document | the only screen with a tree, search, and destructive actions |
| 3 | **Activity** | what changed, what is unresolved | the record; deliberately not a notification list |
| 4 | **Devices** | who may read, revoke, pair | security surface must be findable by name, not behind Settings |
| 5 | **Settings** | shares, appearance, availability, about | configuration that is read rarely |

**Rejected:** a separate screen for pairing (it is one action with one dialog, inside Devices); a separate "Sync" screen (sync is a state of a document, not a place); a separate "Conflicts" screen (a conflict is an Activity item, and Activity already filters); a "Home/Dashboard" split (a dashboard of statistics with no decision in it is decoration).

Order is frequency-descending and matches `Ctrl+1…5` exactly, so the shortcut and the visible position cannot drift (`navigation.ts::TABS`, `tabForShortcut`).

**Why not a hamburger or a top bar:** the rail stays visible because the five destinations are few and stable, and a rail costs no vertical space in a window that is 1320 × 860 by default.

### 2.2 Android — one hierarchy, two shells

| Destination | Phone | Tablet / wide |
|---|---|---|
| Home (workspace summary, offline copies, recent) | bottom bar 1 | rail 1 |
| Files (browse, search) | bottom bar 2 | rail 2 |
| Offline (what works without the PC) | bottom bar 3 | rail 3 |
| Review (conflicts needing a decision) | bottom bar 4 | rail 4 |
| Settings | bottom bar 5 | rail 5 |
| Editor, Storage, Pairing, Create, Mirror | pushed screen or sheet | same, as a sheet where width allows |


**Why Review is a peer on Android although it is not one on Windows:** Windows already has Activity as the record of unresolved work. Android has no separate Activity destination, and a conflict is the place data loss is prevented; hiding it behind Settings would make the safety workflow depend on remembering where to look.

Implemented as an adaptive shell in `ui/App.kt` (`NavigationRail` above the width breakpoint), with screens in `ui/`: `HomeScreen`, `BrowseScreen`, `EditorScreen`, `OfflineScreen`, `StorageScreen`, `SettingsScreen`, `ConflictsScreen`, `OnboardingScreen`, plus `CreateSheet` and `MirrorSheet`.

**Rules that hold on both shells:**

- Back always goes one level up, never to a random tab. From the editor, back returns to the file's folder with the file still selected.
- The pairing screen is reachable from Home's first-run card and from Settings → Devices, never from a modal the user cannot dismiss.
- A sheet is used when the choice is short and reversible (create, mirror); a full screen when the user must type with a keyboard (editor, rename).

---

## 3. The journey, as one continuous thing

| Stage | What the user must understand | Where the product says it | Failure it prevents |
|---|---|---|---|
| **Install** | this app makes *this* computer's files reachable | window subtitle: "Phones you approve open these documents over your local network" | thinking it is a cloud drive |
| **First run** | three steps, in order, and I can leave and come back | Overview checklist, derived from real counts | a setup wizard that lies about progress |
| **Share a folder** | the phone sees only what I add | Files → Add folder, and the checklist's first step | accidental exposure of the whole disk |
| **Pair** | a code expires in five minutes and works once | Devices → Pair a phone | a screenshot of a QR code pairing a stranger's phone |
| **Trust** | I can revoke, and revocation is immediate | Devices row → Revoke; "Revoking takes effect on that device's next request" | a security control that only works after a restart |
| **Daily** | where my files are, which PC, what is offline, what is syncing | Overview status line + Files | the "is it working?" anxiety |
| **Edit** | my edit is on the phone until the PC confirms it | editor subtitle + Activity "waiting for this PC" | believing an edit is on the PC when it is not |
| **Conflict** | both versions are safe; I choose | Activity attention row, then the conflict | silent data loss, or panic |
| **Return** | setup is not repeated | Overview shows the checklist only while incomplete | being treated as a new user forever |

**Progressive disclosure points** (the only places a concept is explained, and only when it applies): the five-minute pairing code (at pairing), "nothing leaves your network" (on Overview), the conflict explanation (only when a conflict exists), "closing the window keeps this PC available" (in Settings, and in the save dialog when closing with unsaved work).

---

## 4. Navigation and interaction rules

### 4.1 Keyboard (Windows)

| Key | Action |
|---|---|
| `Ctrl+1…5` | switch destination |
| `Ctrl+F` | focus search, in Files |
| `F2` | rename selection |
| `Del` | delete selection (with confirmation) |
| `Ctrl+R` | rescan |
| `F10`, `Shift+F10`, `ContextMenu` | open the row context menu |
| `Esc` | close menu, dialog, or search |
| `Enter` | open the selected row |
| Arrows / `Home` / `End` | move within a list |

Focus is never trapped except in a modal dialog, where Tab cycles and Escape returns focus to the element that opened it.

### 4.2 Deep links and restoration

`#/overview`, `#/browse`, `#/activity`, `#/devices`, `#/settings` are valid addresses (`App.tsx::initialTab`). On launch the order is: the hash, then the last destination the user was on (`localStorage['docworkspace.tab']`), then Overview. Unknown or stale values fall back to Overview instead of rendering an empty shell.

**Not implemented:** opening a specific document by link (`#/browse?file=…`). Specified, because a "recent document" shortcut on the desktop taskbar is the obvious next step.

### 4.3 Feedback

- An action that takes under 200 ms gets no spinner; the change is the feedback.
- An action that takes longer shows a determinate progress where progress is knowable (scan counts) and an indeterminate bar where it is not (connecting), never a fake percentage.
- Destructive actions confirm, and the confirm button names the act ("Delete 3 items"), not "OK".
- After a failure the control that failed is still there, filled in, with the error next to it. Forms never clear on error.

### 4.4 Empty, loading, error — the three states every list owes

| State | Requirement |
|---|---|
| Loading | skeleton rows at the same height as real rows, so nothing jumps |
| Empty | what this place is for, and the one action that fills it; never "No data" |
| Error | what failed, what is unaffected, and a retry that retries *that* thing |

---

## 5. Screen specifications

Each screen states its structure, its primary action, and acceptance criteria. **Implemented** means this pass changed it; **reviewed** means it was inspected in the evidence screenshots and left as is; **specified** means the design exists only on paper.

### 5.1 Overview (Windows) — implemented

**Job:** is the workspace healthy, and what needs me?

Structure, top to bottom:

1. Eyebrow `WORKSPACE`, title = the machine's own name, one sentence of consequence.
2. Status line: dot, `Ready` / `Starting`, then `3 folders · 48 documents · 2 phones` right-aligned, between two hairlines. No card.
3. Attention list — present only when a conflict or an unconfirmed change exists. Rows: title, one line of consequence, one action.
4. Setup checklist — present only while incomplete.
5. Recently changed — 8 rows, name / path / size / time, newest first.
6. One footnote: who holds the originals.

**Removed in this pass:** two stacked banners, four statistic tiles that repeated them, a card containing a card containing six document cards, and the address shown twice.

**Acceptance criteria**

- [ ] The page shows one and only one primary button ("Open files").
- [ ] The status line contains no address; the address appears only in the rail's connection card.
- [ ] With no conflicts and no pending changes, the attention region is absent entirely (no empty container, no "All good" card).
- [ ] With `roots = 0`, the checklist's first step is actionable and the recent list shows the "No folder shared yet" empty state.
- [ ] Every recent row navigates to the document on click, and the whole row is the target.
- [ ] Sizes and times are right-aligned and use tabular figures, so a column of numbers has a straight edge.
- [ ] At 880 px width the status facts wrap to a second line and the time column drops, leaving name, path, size.
- [ ] No element on the page is a card inside a card.

**Evidence:** `evidence/overview-dark.png`, `evidence/overview-light.png`, and before: `evidence/overview-before.png`.

### 5.2 Files (Windows) — implemented (defects fixed)

**Job:** find and open a document.

Structure: page header with rescan / add files / add folder → three columns: shared locations (240 px), document table, details (260 px, only while it describes something).

**Fixed in this pass**

1. The table's column header had no grid at all (it was grouped with `.view-loading` in the stylesheet), so `Name Size Updated State` rendered as a single run of text. The header now shares the row's grid.
2. The details pane defaulted to open and spent 260 px on "Select a document…" for the whole session. It now follows the selection and stays closed until the user pins it with the info button.
3. A shared location's name was squeezed to "B… Fin…" to make room for two badges. Badges moved beside the path, which is the part that can afford to truncate.

**Acceptance criteria**

- [ ] Column labels sit exactly above their columns at every window width where the table is visible.
- [ ] With nothing selected, the table uses the full width.
- [ ] Selecting a row opens the details pane; hiding it with the info button keeps it hidden, including after clearing the selection.
- [ ] A long share name is readable at full width, and its path truncates instead.
- [ ] `Missing` rows show an explanation and open to restore rather than opening an empty editor.
- [ ] Keyboard: `Ctrl+F`, arrows, `Enter`, `F2`, `Del`, `Shift+F10` all work without touching the mouse.

**Evidence:** `evidence/files-dark.png`.

### 5.3 Devices (Windows) — reviewed

**Job:** which phones may read my files, and how do I add or remove one?

Structure: pair card (code, five-minute rule, "Generate a code") → paired list with state badge, identity, paired date, last contact, authorised shares, and row actions (`Copy ID`, `Revoke`) → revoked row, kept for reference, stated as such → connection details (address, fingerprint, protocol).

**Acceptance criteria**

- [ ] Each row answers: which phone, is it active, when was it last seen, what may it read.
- [ ] Revoked devices remain visible and are labelled as revoked, so the user can see the action took effect.
- [ ] Revoke is a text action, not a red fill; the confirmation names the device.
- [ ] A pairing code is never shown outside the pairing card, never persisted, and states its expiry next to it.

**Evidence:** `evidence/devices-dark.png`.
**Open issue:** the metadata row renders as a run of uppercase labels and inline values ("IDENTITY DEV-PIXEL PAIRED 9 d ago…") which reads like a log line rather than three facts. Specified fix: three `label: value` pairs, 12.5 px, separated by hairlines.

### 5.4 Activity (Windows) — reviewed

**Job:** does anything need me, and what happened?

Two regions: things needing action (conflicts, unconfirmed changes) and the chronological record. The record is not a notification centre; it does not page, badge or interrupt.

**Acceptance criteria**

- [ ] A conflict row explains both versions and offers both choices without opening a separate screen.
- [ ] An unconfirmed change states that nothing has been discarded.
- [ ] Resolving a conflict removes it from the action region in the same interaction, without a page reload.
- [ ] Entries are ordered newest first and carry a real timestamp on hover or in the row.

**Evidence:** `evidence/activity-dark.png`.

### 5.5 Settings (Windows) — reviewed, one section added

**Job:** what did I change, and how do I make this PC available tomorrow?

Sections: shared locations (with per-share access and pause), appearance, **keeping the workspace available** (new: tray behaviour explained, "Start when I sign in" switch that reads the OS state back), space on this PC, advanced, about.

**Acceptance criteria**

- [ ] The autostart switch shows the state the operating system reports, not the last click.
- [ ] Disabling autostart is as easy as enabling it, and takes effect immediately.
- [ ] The tray explanation is stated once, where it applies, and not repeated on Overview.
- [ ] A paused share is labelled in both Settings and Files, in the same words.

**Evidence:** `evidence/settings-dark.png`.

### 5.6 Editor (Windows) — specified

**Job:** read and change one document, and know where the change is.

Requirements: the document's name, its folder and its sync state are visible while editing; unsaved state is visible without counting characters; closing with unsaved text asks once and the dialog explains that the app keeps running; a save that is waiting for the PC says so in the header, not only in Activity.

**Acceptance criteria**

- [ ] The header shows: name, folder, `Saved` / `Unsaved` / `Waiting for this PC` / `Saved on this PC`.
- [ ] `Ctrl+S` never silently fails: if the save cannot be queued, the dialog says why.
- [ ] Read-only shares render a read-only editor, with the reason in the header, not only on the disabled toolbar.

### 5.7 Pairing (both) — specified

Requirements: the code is large enough to read across a desk, counts down visibly, and states that it works once; the phone's camera screen shows the same expiry; a failed scan explains the likely cause (wrong network, expired code, host asleep) rather than a generic failure; a returning user never sees pairing again unless a device was revoked.

**Acceptance criteria**

- [ ] The code is not copyable to the clipboard in a way that makes a screenshot look like a shared secret; it is bound to one device when used.
- [ ] Expiry is visible in both apps at the same time, from the same source.
- [ ] After a successful pair, the new device appears in Devices with its real name and the shares it was granted.
- [ ] An expired code offers one action: generate a new one.
- [ ] Reconnecting a known phone requires no code.

### 5.8 Onboarding (both) — specified

No carousel, no "welcome" page, no account. The first screen is the product: Overview with a three-step checklist on Windows, and a single explanatory card on Android that states what the app needs (a running PC on the same network) and one action (scan the code). Explanations appear when a step is reached, not before.

**Acceptance criteria**

- [ ] No permission is requested before it is needed, and the request is preceded by one sentence saying what it is for.
- [ ] The user can skip every step and still reach a usable screen.
- [ ] Nothing on the first run asks for an account, an email, or a subscription.

### 5.9 Remaining screens — specified

| Screen | Job | Key requirement |
|---|---|---|
| Offline (Android) | what works without the PC | every listed file opens; sync state per file is truthful |
| Storage (Android) | what these copies cost | the number matches what the OS reports, and clearing cache never deletes unsaved edits |
| Conflicts (Android) | choose a version | both versions previewable before choosing; the choice is not a one-way door until it syncs |
| Share Sync / Mirror (Android) | make a PC folder available on the phone | the folder choice is previewed with a file count before anything is downloaded |
| Version history | undo a bad change | each version shows when it was saved and from which device; restore is reversible |
| Backup / Restore | recover a deleted file | a deleted file states where it can be restored from, and what is lost if it cannot |
| About | version, fingerprint, licences | the fingerprint is shown in the same format the phone uses, because it is compared by eye |
| Errors / dialogs / notifications | — | follow §4.3 and §4.4 without exception |

---

## 6. How to check a screen without an opinion

For any screen, in order:

1. **Squint test.** At arm's length, can you see one title, one primary action, and the content? If everything is the same weight, there is no hierarchy.
2. **Card count.** Count surfaces with a border and a shadow. If one is inside another, remove one.
3. **Number test.** Are the numbers that matter tabular and aligned? Is any number shown that no decision depends on?
4. **Tab test.** Tab through the screen. Is focus always visible? Does it follow reading order? Does Escape get out?
5. **Empty test.** Delete the data. Does each region say what it is for and what to do?
6. **Error test.** Break the network. Does every screen name the consequence and offer an exit?
7. **Density test.** At 100 % and at 200 % text, does anything clip, overlap, or truncate a word that matters?

---

## 7. Status of this specification

| Area | State |
|---|---|
| Overview composition | implemented and visually verified (both themes) |
| Files table, details pane, share rows | implemented and visually verified |
| Settings availability section | implemented, not visually verified (no packaged window run) |
| Deep links + section restore | implemented, verified by loading `#/browse` etc. |
| Brand mark and wordmark | implemented; small-size refinement specified |
| Android information architecture | implemented in code, **not visually verified** — no device or emulator run in this pass |
| Pairing, onboarding, editor, offline, storage, conflicts | specified here; not redesigned in this pass |
| Contrast, naming, target sizes | **measured** on the fixture build with `scripts/a11y_probe.mjs`: 0 contrast violations, 0 interactive elements without an accessible name, 0 undersized targets, no horizontal overflow at the 200 %-equivalent 640 px width. One defect was found and fixed: the search input had only a placeholder, now also `aria-label`. Forced colours and a real Narrator/TalkBack pass remain untested. |

**Honest summary:** the two screens a user actually lives in — Overview and Files — were rebuilt and seen. The rest of the product is coherent and reviewed, but is still on the previous composition, and the Android app's visual layer was not touched.

---

## 8. Evidence index

All images are 1440 × 900, rendered from the built Vite app with fixtures (`VITE_FIXTURES=1`) in headless Edge.

| File | What it shows |
|---|---|
| `evidence/overview-before.png` | Overview before this pass: two banners, four tiles, nested cards |
| `evidence/overview-dark.png` | Overview after: status line, attention list, document list |
| `evidence/overview-light.png` | the same in light theme |
| `evidence/files-dark.png` | Files after the header-grid, details-pane and share-row fixes |
| `evidence/devices-dark.png` | Devices (reviewed, unchanged) |
| `evidence/activity-dark.png` | Activity (reviewed, unchanged) |
| `evidence/settings-dark.png` | Settings (reviewed; availability section added) |
