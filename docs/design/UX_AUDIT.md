# DocWorkspace — UX and Design Audit

> **Superseded — 4 December 2026.** This interface document was written before the
> interface was rebuilt. The current authority is `docs/design/SCREEN_DESIGN_SPECIFICATION.md`. This file is kept
> for history: it is not wrong about the plan, but it no longer describes the build.
> See `docs/INDEX.md` for what is authoritative.

Scope: the implementation on 2026-11-28. Sources read: `App.tsx`,
`views/*.tsx`, `index.css`, `components.tsx`, `ui/App.kt`, `ui/Components.kt`,
`ui/*Screen.kt`, `Theme.kt`, `Adaptive.kt`, plus the 2026-11-27 captures in
`brand/render/`. No new screenshots were taken for this audit, and no Android
screen has ever been rendered on this machine.

Severity: **P0** data loss / cannot proceed · **P1** a promise the UI cannot keep
· **P2** friction with a workaround · **P3** polish.

> **Phase 3 status (2026-11-29).** This audit is the pre-redesign baseline. The
> navigation and first-run findings below were addressed in
> `UX_REDESIGN.md`: Android now opens on Home, Storage is nested under Settings,
> onboarding is one product page plus pairing plus a verified next-step page with
> persisted progress, Windows opens on a setup/health Overview, and creation from
> the phone shipped in the earlier Phase 3 pass. Remaining items include no mDNS
> discovery, no conflict diff, no rename/move/delete, and the unchanged fact that
> no Android screen has been rendered on this machine.

## 1. What is genuinely good

1. **State honesty is designed in, not painted on.** `Saved on device` versus
   `Saved on PC` comes from a state machine (`DocumentStateResolver`), and the
   Windows editor derives its label from the host's actual result. This is the
   hardest thing to get right in an offline product and it is right in code.
2. **The error vocabulary is specific.** `HostFailure` distinguishes network,
   timeout, TLS identity, unauthorized, revoked, permission, contract mismatch,
   server error and file access. Copy is written for a person, not a log.
3. **The Windows information architecture is deliberate.** Four rail
   destinations plus a document workspace with a parent, not a fifth
   "Editor" destination. The rationale is documented in
   `INFORMATION_ARCHITECTURE.md` and the captures match it.
4. **Restraint in the visual system.** One accent, semantic tones, a small type
   scale, container queries instead of breakpoint-specific layouts, a real
   reduced-motion guard.
5. **The Android component set is coherent.** `CardSurface(elevated)`,
   `PrimaryButton(icon)`, `Banner(detail)`, `BrandLockup`, `EmptyState`,
   `ScreenHeader`, a shared `pressable` with a real touch target.

## 2. Global problems

| ID | Sev | Problem | Where | Why it matters |
| --- | --- | --- | --- | --- |
| UX-01 | P1 | The product cannot create anything. Every empty folder is a dead end on the phone, and the only way to add a document is to walk to the PC. | `BrowseScreen.kt` | The core requested workflow has no entry point at all |
| UX-02 | P2 | Two different navigation models: Windows has 4 destinations, Android has 5 including Storage. "Where do I manage space?" has two different answers. | `App.tsx`, `App.kt` | Users switch devices; the mental model should not |
| UX-03 | P2 | Status words differ slightly between platforms (`In sync with disk` vs `Saved on PC`, `Cached` vs `On PC only`) | `Editor.tsx`, `DocumentState.kt` | The honesty promise depends on a single vocabulary |
| UX-04 | P2 | The Android product is unrendered. Typography, truncation and touch spacing are designed but unobserved; the tab bar truncates at 320 dp (DW-207). | `App.kt`, `BrowseScreen.kt` | Highest-risk area of the product has zero visual evidence |
| UX-05 | P2 | Errors are actionable but sometimes still diagnostic. Some branches surface Rust/exception text through `errorText`/`HostFailure` fallbacks. | `api.ts::errorText`, `HostFailure.from` | A raw string breaks the trust the rest of the copy earns |
| UX-06 | P3 | `index.css` is 3,273 lines with duplicate `:root` and layout overrides (DW-205) | `src/index.css` | Visual regressions are hard to reason about; tokens drift |
| UX-07 | P3 | Toasts do not pause on hover/focus (DW-206) | `App.tsx` | Long recovery messages disappear mid-read |
| UX-08 | P2 | Windows has no Markdown preview while Android does (DW-202) | `Editor.tsx` | The same `.md` file behaves differently on the two devices |
| UX-09 | P2 | Pairing copy explains the failure well but does not offer "use the VPN address" or any remote path, because none exists. | `OnboardingScreen.kt`, `Devices.tsx` | The remote requirement has no honest UI to point at |

## 3. Windows, screen by screen

### Files (`Browse.tsx`)

- **Hierarchy.** Hero onboarding → share cards → folder list → details pane.
  The hero only exists with zero roots, which keeps daily use dense.
- **Density.** Table with container-query columns: size/updated disappear before
  names truncate. Good.
- **Selection.** Single click selects, double click opens, arrows/Home/End move,
  Enter opens. A focused row is visible in the capture.
- **Details pane.** Path, size, revision, updated, state, hash, capability, plus
  *Show in folder* / *Open in default app*. Missing: *Copy path*, *Rename*,
  *Move*, *Delete*, *New file here*. **P1/P2.**
- **Empty states.** "This folder is empty" explains that PC-side additions
  appear after a scan and offers *Scan again*. Search-empty offers *Clear*.
  Honest, but both are terminal: there is no create action in either.
- **Problem.** The share management surface (Settings → Access) and the file
  surface are separated by a destination switch; a user who wants to add a
  subfolder has to leave the workspace. Acceptable today because there is no
  subfolder creation at all.

### Document workspace (`Editor.tsx`)

- Title, path, save state, read-only/conflict banners, textarea, version history.
- Save state is derived from the real host result; conflict shows both revisions
  and *Load latest* / *Keep mine*.
- **Problem.** No dirty-diff indicator, no line numbers, no preview, no
  keyboard shortcut discoverability beyond `Ctrl+S`. Long documents have no
  find. **P2.**
- **Strength.** Read-only mode keeps a View-only text file inside the app
  instead of handing it to Notepad — a security decision expressed as UX.

### Devices (`Devices.tsx`)

- Paired device rows with time, connection details, revoke with inline confirm.
- Pairing panel: QR, six-digit code with countdown, address, fingerprint, and a
  "Typing it on the phone instead" block with copy buttons.
- **Problem.** The panel explains *what* to type but not *which network*; a
  phone on cellular will scan a QR and fail with a TLS/timeout error that the
  copy attributes to identity. **P1** once remote is attempted.

### Activity (`Activity.tsx`)

- Needs review (conflicts), Waiting to finish (pending ops), Startup check
  (recovery report), acknowledge action.
- **Problem.** "Waiting to finish" is diagnostic (op id, base rev) rather than
  reassuring; no single *Resolve* entry point from a row into the document.
  **P2.**

### Settings (`Settings.tsx`)

- Appearance, Access (approved content, per-share View/Edit, pause, per-device
  grants), Space on this PC, Security, About. Dialogs for folder, remove, access
  switch, per-device list.
- **Problem.** Access and Files both list shares with different affordances;
  the same folder appears twice with different verbs. **P2.**
- **Problem.** "Space on this PC" reports backups and DB size but offers no
  cleanup action. **P3.**

### Shell (`App.tsx`)

- Icon rail below 1,100 px, labels retained via `aria-label`/`title`; toast;
  leave-guard modal with focus trap and Escape = keep editing.
- **Problem.** The guard exists only for rail navigation; closing the window
  with unsaved edits is not covered by the same dialog. **P2** (needs
  verification of `beforeunload`/Tauri close behaviour).

## 4. Android, screen by screen

### Onboarding (`OnboardingScreen.kt`)

- Purpose screen ("One system, two devices"), scan card with brand lockup,
  manual entry (address, six-digit code, fingerprint with hex-only counter and
  Paste), trust footer, problem banner with cause + next step + Try again.
- **Problem.** No explanation of *same Wi-Fi* before the scan, and no path for
  remote use. **P2.**
- **Problem.** Camera permission denial is handled, but the screen cannot fall
  back to a system photo picker for a QR image. **P3.**

### Browse (`BrowseScreen.kt`)

- Header with host name and live/offline subtitle, sync action, view-only banner,
  search/filter/sort toolbar, root chips, breadcrumb + Back, list or two-pane
  details at ≥1000 dp, empty/disconnected/skeleton states.
- **Strength.** Offline browsing of the last known listing is explicit ("Last
  known listing from …"), not disguised as live.
- **Problem.** No create action, no row overflow, no selection mode, no folder
  management. A folder is only a place you enter. **P1.**
- **Problem.** The empty state tells the user to go to the PC. That is the
  product's biggest UX failure in one sentence. **P1.**

### Editor (`EditorScreen.kt`)

- Format-aware typography, autosave status, undo/redo, find, Markdown
  Write/Preview, read-only/too-large/not-on-phone/removed-on-PC banners,
  discard-draft dialog, background journal flush.
- **Problem.** Only text-family; a created `.pdf` would land on "Not a text
  document" and need an external viewer. Correct, but must be signposted at
  creation time. **P2** (new).
- **Problem.** No explicit "Save to PC" primary action; sync is implicit. Users
  who want certainty must go to Settings or the rail sync. **P2.**

### Offline (`OfflineScreen.kt`)

- Pinned copies, drafts/unsent edits, unconfirmed result banner, empty state.
- **Problem.** "Ruled-out versions" and storage concepts leak into a tab whose
  job is "what can I read on a plane". **P3.**

### Review (`ConflictsScreen.kt`)

- Conflict cards with both sides and three explicit decisions.
- **Strength.** No auto-resolve, no dismiss-without-choice.
- **Problem.** No diff; for text conflicts the user chooses between two blobs.
  **P2.**

### Storage (`StorageScreen.kt`)

- Kept offline / drafts / cached / local versions, quota, cleanup dialogs.
- **Problem.** A whole destination for a settings concern; in a five-tab bar it
  costs 20 % of the primary navigation. **P2** (UX-02).

### Settings (`SettingsScreen.kt`)

- Host identity, connection, sync details (issues with stage/attempts), storage
  quota, unpair.
- **Problem.** Sync details expose op ids; useful for support, intimidating for
  a person. **P3.**

## 5. Cross-platform consistency

| Concept | Windows | Android | Verdict |
| --- | --- | --- | --- |
| Saved locally | `Saved on device` (editor banner) | `Saved on device` | Consistent |
| Saved on PC | `Saved on PC · revision N` | `Saved on PC` | Minor drift (revision missing) |
| Remote-only file | `On PC` badge | `On PC only` | Drift |
| Conflict | Activity + editor banner | Review tab | Different homes for the same decision |
| Destinations | 4 + document | 5 (Storage separate) | Structural drift |
| Create/manage | absent | absent | Consistent, but consistently missing |

## 6. Accessibility

- Windows: named controls, visible focus rings, focus-trapped guard, `aria-label`
  on the icon rail, keyboard routes for search/up/open/save. Narrator, high
  contrast and 200 % text are **unverified**.
- Android: `semantics { role; selected; contentDescription }` on tabs, 48 dp
  targets via `pressable`, adaptive type scale, reduced-motion flag. TalkBack and
  font scaling are **unverified**.
- Colour: semantic tones are not icon-only; every badge has text. Contrast
  ratios were computed for tokens, not tool-audited.
- Motion: durations centralised (`DocMotion`, CSS variables), reduced motion
  disables both. No recording exists.

## 7. Design for create and organise (specification for the next phase)

### 7.1 Entry points

1. **Browse header:** a single primary `+` next to Sync. It opens a sheet with
   two large choices: *New file* and *New folder*.
2. **Folder row overflow:** *New file here*, *New folder here*, *Rename*,
   *Move…*, *Delete*. The header action always targets the folder currently
   open; the row action targets that folder.
3. **Empty folder state:** replaces "documents added on the PC appear here" with
   *Create the first file here* plus a secondary line about PC-side additions.

### 7.2 New file sheet (top-aligned, full-width, keyboard-aware)

```
New file
[ name……………………………… ] . [ txt ▾ ]   ← extension field is editable
Where:  Documents / Projects / 2026      [Change]
○ Blank        ○ Starter text
[ Create ]                                ← disabled until valid
```

- **Name.** Trimmed; illegal characters rejected inline with the exact reason
  ("Windows does not allow : in a file name"). Empty name → placeholder
  `untitled`.
- **Extension.** Free text, with six presets (txt, md, json, csv, pdf, docx) and
  *Other…*. Lower-cased on create. No extension is allowed but warns: "This file
  will have no extension; Windows may not know how to open it."
- **Destination.** Defaults to the open folder; *Change* opens a folder picker
  that is Browse itself in pick mode (same rows, breadcrumb, no file rows).
  Single-file shares never appear.
- **Content.** Blank (0 bytes) or a starter template for text formats only. For
  binary presets (pdf/docx/png) the sheet says: "Created empty; open it on the
  PC or in another app to fill it." This is the honest alternative to pretending
  the phone can author a PDF.
- **Result.** The sheet closes, the new row appears immediately with
  `Pending sync` (offline) or `Saving on PC…` then `Saved on PC`, and the row is
  selected so the state is visible without a scroll.

### 7.3 New folder sheet

Name only, same validation, destination fixed to the open folder. Created
optimistically offline with a `local:` id; the row is tappable immediately and
can receive a file before the PC confirms.

### 7.4 Rename / move / delete

- **Rename:** inline sheet, current name pre-selected without the extension
  (extension stays fixed unless the user edits it), collision → "That name is
  already used here" with *Keep both* generating `name (2).ext`.
- **Move:** folder picker, disabled for the current folder and its descendants;
  moving a file with a pending draft is allowed and the draft follows the file.
- **Delete:** destructive sheet that names the file, says what happens to
  versions ("20 previous versions stay on the PC"), and offers *Move to Recycle*
  (default) versus *Delete permanently* (secondary, requires typing nothing but
  is visually quieter). Pending-only creations delete locally with no host call.

### 7.5 States and copy

| State | Label | Tone |
| --- | --- | --- |
| Created offline | `On device only · pending sync` | warning |
| Sending | `Saving on PC…` | warning |
| Confirmed | `Saved on PC` | success |
| Name taken | `Name already used here` | danger + action |
| Parent gone | `That folder is no longer on the PC` | danger + *Choose another* |
| PC full | `The PC is out of space — nothing was created` | danger |
| View-only | `This share is view only` | muted, action disabled |

### 7.6 What not to build

- No drag-and-drop as the only way to move (unreachable with a screen reader and
  unreliable on small phones); overflow actions are primary.
- No automatic overwrite, ever.
- No "create" that silently writes an empty file with a binary extension and
  then claims it is a PDF.
- No new tab for creation; it is an action in Browse, consistent with the
  existing "editor is not a destination" decision.

## 8. Prioritised UX work

**P0** — none open on Windows; the Android pairing failure was P0 and is fixed
at the host.

**P1**
1. Create file/folder from the phone, including destination and extension
   (UX-01).
2. Make "Saved on PC" reachable without hunting: a save/sync affordance in the
   editor footer.
3. Do not advertise remote use until a transport exists; if it is added, explain
   the network prerequisite at pairing time.

**P2**
4. Unify status vocabulary and the conflict home across platforms (UX-02/03).
5. Windows Markdown preview (UX-08).
6. Conflict diff for text (Review).
7. Inline reasons for every rejected name/extension.
8. Row overflow for rename/move/delete on both platforms.

**P3**
9. `index.css` consolidation, toast pause, Activity wording, Storage tab
   reconsideration, camera-roll QR import.
