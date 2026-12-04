# DocWorkspace — Execution Log

Newest entry first. This log records what was actually run, not what was
intended. It exists so a later session does not repeat finished work.

## 2026-12-01 — Phase 8: performance, accessibility and end-to-end QA

A measurement-first pass over the Windows host/renderer and the Android data
paths, with four quality reports under `docs/quality/`. Baselines were recorded
before optimization. The largest measured problem was the 6-second stats poll:
`workspace_stats` walked the whole backup tree and took **420.92 ms median /
526.01 ms p95** with 1,200 revisions. Folder listing issued one SQLite query per
file and took **107.51 ms median** for 1,501 files.

### Measured results

| Area | Before | After |
| --- | --- | --- |
| Host `workspace_stats` | 420.92 / 526.01 ms | **10.69 / 18.61 ms** |
| Host `list_dir` (1,501 files) | 107.51 / 148.30 ms | **40.02 / 56.42 ms** |
| Initial renderer JS | 350.63 kB (105.73 gzip) | **254.21 kB (80.01 gzip)** |
| 200k editor input dispatch | 4.3 ms median | **2.2 ms median** |
| 200k editor input to paint | 44.9 ms median | 43.5 ms median |
| Android folder states, 40 files | 160 data queries | **4 data queries** |

Startup paint was measured but is **not claimed as improved**: the controlled
eager-vs-lazy runs had wide variance and warm runs were slower after the change.
The bundle reduction is the defensible startup result. See
`docs/quality/PERFORMANCE_REPORT.md`.

### Changed

- Windows host: `workspace_stats` is one SQL statement, no recursive backup
  walk; `list_dir` loads the folder in one query; App polls every 15 s, never
  while hidden, and refreshes on visibility.
- Windows renderer: lazy Browse/Editor/Devices/Activity/Settings chunks;
  deferred allocation-free editor counts; `content-visibility` on rows; polite
  filter-count status.
- Android: four-query `statesFor`; one-pass sync guards; pinned-only queries;
  2%-step download progress; remembered filters; coalesced Home reloads;
  polite home status live region; heading semantics on section labels.
- Test/tooling: deterministic Rust perf probe, headless startup/flow/a11y
  probes, a production-shaped fixture build flag, and a real Room/Repository
test.

### Checks run

| Check | Result |
| --- | --- |
| `cargo fmt --check` | exit 0 |
| `cargo test --lib` | 11 passed, 1 ignored |
| `cargo build --release` | exit 0 |
| `npx tsc --noEmit` | exit 0 |
| `npx vitest run` | 25 passed |
| `npm run build` | exit 0, 254.21 kB initial JS |
| `python _e2e_host.py` | **57/57 checks** |
| Android `testDebugUnitTest` | **123 passed** |
| Android `assembleDebug` | BUILD SUCCESSFUL |
| Headless a11y probe | 0 unnamed AX controls, 0 contrast failures, no small targets, dialog/Escape/focus-return pass, no 640 px overflow |

### Not covered

- No Android device/emulator/adb: no recomposition, frame, battery, WorkManager
  execution, Keystore, Compose UI or instrumentation execution. No phone-in-the-loop E2E
  scenario was completed. See `END_TO_END_TEST_RESULTS.md`.
- No native Tauri window/MSI run; renderer numbers come from headless Chrome and
  do not include WebView2 startup.
- No Narrator/TalkBack, OS text scaling, or contrast scan of screens other than
  Files.
- No two-device concurrent edit; the conflict path was exercised with one client
  sending a stale revision.

## 2026-12-01 — Phase 7: security, privacy, background and recovery

A host-boundary security pass over the Windows server and Android client, plus
the five Phase 7 documents. The main finding was that several controls existed
in the UI but not on the host: a second paired phone could see shares denied to
it, query another device's op result, and reuse an op id through the apply
default. All three are now enforced in Rust and covered by the end-to-end
protocol test.

### Fixed

| Finding | Fix |
| --- | --- |
| `/v1/roots` listed every approved share to any valid token | Filters through `index::device_can_access`; denied and paused shares disappear |
| `/v1/ops/query` returned another device's result | `ops::query_for_device`; foreign ids return `NOT_FOUND` |
| `/v1/conflicts` returned conflicts for inaccessible roots | `recovery::list_conflicts_for_device` filters device + still-accessible root |
| An op id was a cross-device capability | `apply` and `create` compare `device_id` and return `REJECTED / OP_ID_REUSED` |
| A huge approved file was read whole into memory | 64 MiB indexed/on-disk ceiling on `GET /v1/file/:id/content`; 413 `FILE_TOO_LARGE`; Android streams with the same ceiling and deletes the `.part` |
| TLS handshakes had no timeout | 10-second handshake timeout per accepted connection |
| Corrupt host identity had no safe recovery | Archive `host_identity.corrupt-<ms>.json`, regenerate cert/key, require re-pairing; never use ciphertext as a key |
| Corrupt host DB panicked at startup | Quarantine `docworkspace.db*` only on recognised SQLite corruption, create a fresh index; permissions/locks/disk-full still fail loudly |
| Unpair left cached documents and partial files | `FileStore.clearAll()` deletes cache/offline/journal/copies/`.part`; `Repository.unpair()` calls it |
| Android had no explicit backup/transfer exclusion | `backup_rules.xml` + `data_extraction_rules.xml`, referenced by the manifest; `allowBackup=false` retained |
| Revoked devices kept a token hash | `revoke_device` sets `token_hash = ''`; auth rejects the device |
| Internal errors returned host paths to the phone | Log locally; stable codes and generic details for roots/create/apply/query/write/conflict-copy failures |
| WorkManager woke the radio to fail on cellular | Periodic work is now `UNMETERED`, policy `UPDATE`; retry only when the PC is genuinely unavailable |
| Server startup gave up after one bind failure | Retries 1 s → 30 s indefinitely |

Also: pairing-session creation deletes used/expired rows; `paths::validate_rel`
rejects NUL; the recovery temp-cleanup comment now matches its behaviour.

### Added tests

- `protocol_tests`: second device pairing, foreign op query → `NOT_FOUND`,
  foreign op-id reuse → `OP_ID_REUSED`, denied root absent from roots and 403
  from tree, per-device conflict lists.
- `db::tests::corrupt_database_is_quarantined_and_recreated`.
- Existing crash-boundary, lost-ACK, external-modification and terminal-I/O
  cases still pass.

### Documents

`docs/security/THREAT_MODEL.md`, `SECURITY_AUDIT.md`, `DATA_PRIVACY.md`,
`docs/engineering/BACKGROUND_EXECUTION.md`, `RECOVERY_STRATEGY.md`.

### Verified

| Check | Result |
| --- | --- |
| `cargo fmt` | exit 0 |
| `cargo test --lib` | **11 passed, 0 failed** |
| `:app:compileDebugKotlin :app:testDebugUnitTest` | **BUILD SUCCESSFUL**, **119 tests, 0 failures, 0 errors** |
| Manifest/resource processing | succeeded in the Gradle task |

### Not verified

- No Android device, emulator or `adb`: WorkManager scheduling, force-stop,
  reboot, Doze, Keystore, camera/QR, certificate mismatch and real TLS pairing
  were not executed.
- The Windows Tauri window/MSI was not rebuilt or driven this phase; host changes
  are crate-test verified.
- No PC shutdown, disk-full, permission-change or symlink-race fault injection.
- No dependency CVE audit or penetration test.

## 2026-11-30 — Phase 6 review follow-up: pairing, Settings, dark fills

A second pass over the surfaces that Phase 6 had only checked structurally.
Screens were driven in the browser review build at 1280×900 and 468×800;
screenshots could not be captured because the Freebuff window was covered, so
all measurements are DOM geometry and computed styles.

### Found and fixed

| Finding | Fix |
| --- | --- |
| Settings and the Browse boundary used a raw `✓` character as a functional icon. | Replaced all seven with the shared `check` icon at 11px/2.4 stroke. |
| Settings said “TLS 1.3” after Phase 5 added TLS 1.2. | Copy now says “TLS 1.3 or 1.2”. The stale Android `HostApi` header comment was corrected too. |
| An expired pairing code was still presented as typeable, with the QR gone but the code and hand-entry values unchanged. | Expired state now replaces the column with “Code expired”, one explanation and Hide; New code remains the single CTA in the QR frame. |
| The dev pairing fixture set expiry from bundle load, so a session generated later was born expired and the QR could not be reviewed. | `expires_at` is computed when the session is requested. |
| Numbered pairing steps reused the success-green check token, implying they were completed. | New `.tick-step` uses accent-soft/accent and weight 600. |
| Solid toast fills hard-coded white labels; in dark mode the fills are light, so white text failed contrast. | Added `--on-danger`, `--on-warning`, `--on-success`; dark labels are `#21100E`, `#241605`, `#06130E`. Measured 5.42–11.56:1 across both themes. |
| Settings’ six filter chips were clipped at 468px (`main` scrolled 416 against 389). | Below 760px the segmented control wraps and is capped at 100%; now 331px wide over two rows with no offenders. |
| Two jsdom browse tests occasionally timed out on a cold run after `tsc`. | Async queries use an explicit 4s bound; three consecutive full runs pass. |

### Verified

| Check | Result |
| --- | --- |
| `npx tsc --noEmit` | exit 0 |
| `npx vitest run` | 24 passed, repeated 3× without a failure |
| Production build | exit 0; no fixture data in `dist` |
| Live pairing QR | 171×171 SVG in a 202px frame, “Expires in 299s” |
| Delete sheet at 468px | 468×175 at x=0, safe Cancel focus |
| Move sheet at 468px | 468×283, destinations 433px, no page overflow |
| Toast at 468px | 444px wide, 12px margins, inside the viewport, `role=status` |
| Settings checks | 4 icon SVGs, no `✓` text; TLS copy updated |
| Narrow screens | Overview, Files, Activity, Devices and Settings have no element outside the viewport; the Files chip strip scrolls by design |

### Still unverified

- Android has not been run since these edits far beyond one corrected comment;
  its 119 tests and debug APK remain from the earlier Phase 6 build.
- No screenshot exists for Settings, pairing, dark Files or the narrow dialogs.
  The covered preview window is the blocker, not the application.

## 2026-11-30 — Phase 6: one design language across Windows and Android

### What changed

- **Windows tokens.** `design-system.css` is a later-loaded layer over the
  legacy sheet, so old aliases keep working while one canonical set of colour,
  type, spacing, radius, elevation, icon, control and motion tokens takes over.
  `--text-3` was darkened for 4.5:1 metadata contrast in both themes.
- **Windows components.** Added `IconButton`, `Toolbar`, `SearchField`, `Tabs`,
  `StatusIndicator`, `SyncStatus`, `ProgressBar`, `DocumentCard`, `ErrorState`,
  `SkeletonText`; the icon set gained sync, chevrons, external, download,
  grid/list, shield, copy, folder-plus, sun/moon/monitor, filter and sort at one
  1.6px stroke. Overview, Browse, Activity, Devices, Settings and Editor now use
  them instead of one-off markup.
- **Overlay containment.** `Dialog` and the Browse context menu are portalled
  to `document.body`. The page’s entry transform made `position: fixed` resolve
  against the page, so at 375px the backdrop missed the rail and the sheet was
  296px wide inside a 307px main column. Both now cover the viewport; the
  dialog becomes a true-width bottom sheet below 640px with 16px padding.
- **Narrow layout.** The selection bar wraps below 760px (count on one row,
  actions on the next) instead of clipping Clear/Delete. The Files toolbar
  keeps its three short rows and the details card moves below the list; no
  horizontal page overflow at 468px.
- **Android tokens.** `DocSpacing`, `DocRadii`, `DocSizes`, `DocElevation` and
  `DocMotion` now mirror Windows: the same palette (light `#F5F6F8`, border
  `#E3E6EC`, faint `#66707E`; dark faint `#8E9AAD`), the same 6/8/12/16/20dp
  radii, 48dp touch targets, 26sp display, shared page easing. Components, the
  app shell, Browse search and the editor use them; Android search is now a
  public `SearchField`.
- **Copy fixes from review.** Settings h1 says “Settings”; Devices resolves
  `access_roots` to share names and no longer duplicates the Revoked badge or
  the header Pair button; Activity no longer repeats the filename or shows an
  operation id in flight.
- **Documentation.** Added `DESIGN_SYSTEM.md`, `COMPONENT_INVENTORY.md`,
  `MOTION_SPECIFICATION.md`, `BRAND_GUIDELINES.md`; the older Windows-only
  `MOTION_SPEC.md` and `BRAND.md` now point at the canonical files, and
  `SCREEN_INVENTORY.md` records the Phase 6 review.

### Verified

| Check | Result |
| --- | --- |
| `npx tsc --noEmit` | exit 0 |
| `npx vitest run` | see final Phase 6 report |
| Vite review build | exit 0 |
| Android `:app:compileDebugKotlin` | BUILD SUCCESSFUL |
| Dialog at 1024px | backdrop 1024×768, dialog 460px centred, focus in input |
| Sheet at 468px | 468px wide at x=0, 20px top radii, 16px padding, bottom aligned |

### Not verified

- Android was compiled, not rendered: no device, emulator or `adb` here.
- The full Tauri window was not driven; the review used the browser build with
  dev-only fixtures. Production never imports the fixture module.
- Windows at 720px (the Tauri minimum) was checked by metrics and the narrower
  468px layout, not by a screenshot of the native window.

---

## 2026-11-30 — Phase 5: Windows workspace, file management, device and sync visibility

Turns the Windows window from a browser for shared files into a desktop file
workspace: real rename/move/delete on disk, multi-selection with context menus,
a device page that explains identity and access, and an Activity page that names
the document, the device and the result. No protocol change; the phone-facing
HTTP API and ledger are untouched.

### Changed

- Host file management: `index::rename_entry`, `move_entry` and `delete_entry`,
  registered as Tauri commands. Every call re-resolves the path, checks it is
  inside the approved root, requires View and edit, applies the same Windows
  name rules as phone creation, and flushes the affected directories.
- History survives a path change: `remap_index_paths` moves the index rows under
  the existing file id, so a rename or move keeps its revision, versions and
  pending ops instead of looking like a new file.
- Delete is recoverable for files: current bytes are copied into version history
  (up to 8 MB) before the file is removed, the row is marked missing, and the
  existing restore path brings it back. Folders are only removed when empty; a
  single-file share cannot be renamed, moved or deleted from Files.
- Files UI rewritten around a selection set: Ctrl/Cmd-click toggles, Shift-click
  selects a range, Ctrl+A selects the visible list, and a selection bar offers
  rename, move, delete and clear. Right-click and Shift+F10/Menu open a context
  menu with roving focus and Escape. Rename (F2) selects the stem, not the
  extension; Move browses destination folders and blocks moving a folder inside
  itself; Delete lists what will go and reports how many items are restorable.
- Files toolbar: a type filter row (All, Text, PDF & Office, Media, Other) that
  never hides folders, a Refresh action (Ctrl+R) distinct from Rescan, and a
  result count when a filter is active. Details now show file type and expose
  rename/delete; multi-selection shows a summary instead of a misleading single
  file.
- Devices: identity, connection state derived from the last successful contact,
  paired time, authorized share names and a copyable device id. Revocation is a
  focus-trapped dialog that states what stops, what stays on the phone and how
  to restore access.
- Activity: in-flight operations now name the document, path, share and device;
  known rejection codes become actionable sentences; a Recent changes section
  lists the last 20 completed writes with their result (saved, conflict kept,
  refused) and device. `pending_ops` and a new `recent_ops` join files, roots and
devices; `list_devices` adds `access_roots` and `revoked_at`.
- Shared `Dialog` component with Escape, focus start/trap/restore; toast pauses
  while hovered or focused (DW-206).
- Docs: screen inventory, acceptance matrix, ledger (DW-153…DW-166) and
  `KNOWN_ISSUES.md` updated.

### Verified

- `cargo test`: **10 passed, 0 failed**, including new real-file assertions in
  `host_protocol_end_to_end`: rename keeps id/rev and refuses collisions, move
  keeps id, folder-into-itself is refused, non-empty folder is refused, delete
  records a version and restores the bytes, device access roots and a committed
  op with document/device names are present.
- `npx tsc --noEmit`: exit 0.
- `npx vitest run`: **24 passed, 0 failed** (5 files; `fileFilters.test.ts` 4,
  `browse.test.tsx` 3 interaction tests for Ctrl-click selection, context-menu
  rename, type filtering and the delete confirmation).
- `python _e2e_host.py` against the rebuilt release binary: **57/57 checks**,
  exit 0, real TLS, pairing, indexed reads, ops, conflicts, creation and
  revocation across restart.
- `npx tauri build`: exit 0; MSI 8,015,872 bytes, `app.exe` 15,846,400 bytes;
  copied to `release/DocWorkspace-Setup.msi` and
  `release/portable/DocWorkspace.exe`.

### Not verified

- The rebuilt Tauri window was not rendered or driven and no screenshot was
  taken. Selection, context-menu rename, filtering and delete confirmation are
  exercised in jsdom; the device page and the real window are not. The host
  commands behind the actions are exercised with real files.
- High-DPI scaling, 200 % text and Narrator were not measured. No drag-and-drop,
  bulk rename or undo was built.
- Delete is not the Windows Recycle Bin; recovery depends on the in-app version
  history (8 MB limit) and folders must be empty.

---

## 2026-11-30 — Phase 4: the Android editor as a document workspace

Rebuilds the phone editor around lossless capture of typed text and honest save
language. No protocol change: drafts still travel as ordinary replace ops. The
behaviour spec is `docs/design/EDITOR_WORKSPACE.md`.

### Changed

- New `core/EditorTools.kt`: find/replace with match case and overlap-free
  offsets, Unicode-aware word and character counts, line/column, Markdown
  inline/line/heading/link/code edits, bounded `EditorHistory`, and a strict JSON
  parser used for validation, formatting and highlighting. It does not use
  `org.json`, so the same logic runs in JVM unit tests.
- `ui/EditorScreen.kt` rewritten: header with document name, folder and PC
  location, editability, dirty mark and a single save badge; footer with the same
  state in one sentence; overflow actions for save/send/revert/conflict.
- Draft safety: `Repository` gained a per-file monotonic draft version, a
  `draftLock` serialising journal write and outbox enqueue, `saveDraftAndQueue`,
  and `DocSnapshot.hasDraft`. A slow autosave can no longer overwrite a newer
  save, and an incoming PC revision does not reset the buffer.
- Persistence: autosave debounced at 500 ms capturing text and base revision;
  `NonCancellable` journal writes on stop and dispose; close flushes; the open
  target is restored once after process recreation through a nullable
  `EditTarget` saver; caret and selection are remembered per file.
- Tools by format: TXT gets find/replace, undo/redo, select all and counts;
  Markdown gets a Write/Preview switch, H1, list, link, code block and selection
  formatting; JSON gets highlighting, **Format** and line/column validation that
  tolerates temporarily invalid text; non-text, oversized and unpermitted files
  open read-only with the reason named and read-only replace hidden.
- Keyboard: IME padding, caret scrolling from `TextLayoutResult`, bottom actions
  hidden while the keyboard is open, `Ctrl+S/F/Z/Y/A`, `Shift+Ctrl+Z` and
  `Escape`; selective haptics for open, save, undo, preview, close and conflict.
- Large documents: saved-state text capped at 200,000 characters with journal
  restore above it, undo depth reduced to 6, JSON highlighting skipped, and
  `MAX_EDITABLE_BYTES` still opens read-only.
- Docs: new `docs/design/EDITOR_WORKSPACE.md`; inventory, ledger (DW-143…DW-152)
  and `KNOWN_ISSUES.md` updated.

### Verified

- `gradlew.bat :app:testDebugUnitTest`: **BUILD SUCCESSFUL**, **119 tests, 0
  failures, 0 errors, 0 skipped** across 14 result files. New coverage:
  `EditorToolsTest` 19.
- `gradlew.bat :app:assembleRelease`: exit 0 (2m 2s this pass); APK 8,411,133
  bytes, copied to `release/DocWorkspace.apk`.
- No Kotlin warnings in the compile output.

### Not verified

- No Android device, emulator or `adb`: no IME was driven, no rotation or process
  death was performed, no keyboard shortcuts were pressed on hardware, no haptic
  was felt and no large document was typed into. This is the whole runtime gap.
- The rebuilt editor screen has not been rendered, captured or walked through.
- Windows and the host were not changed in this pass and were not rebuilt.

---

## 2026-11-29 — Phase 3: status-first Home, resumable onboarding, Overview on Windows

Redesigns the product flow on top of the existing protocol and state machine.
No authentication was weakened and no new sync path was invented. The spec is
`docs/design/UX_REDESIGN.md`.

### Changed

- Android IA: `Home` is the first/default tab with one priority-ordered status
  sentence, needs-you rows, a no-share setup card, recent documents by
  `lastAccess`, offline/workspace rows and one next action. `Review` now names
  the conflict destination; `Storage` is hidden from both bars and reached from
  Settings with a `Done` action and system-back handling.
- Android onboarding: three persisted steps — Welcome (drawn product picture),
  Connect (real QR/manual handshake, camera rationale only on demand), Ready
  (PC name, verified key prefix, three next steps). The old two-page intro and
  HOW page were removed. `OnboardingFlow` resumes a paired user at the shell,
  an interrupted pairer at Connect, and never repeats Welcome.
- Android recents: opening a document touches `cache_entries.lastAccess`;
  `recentDocuments` filters to files still present and sorts by that value.
- Windows IA: `Overview` is the default destination, defined with the other four
  in `src/navigation.ts`; `Ctrl+1…5` is generated from the same array. Overview
  shows server readiness, real counts, conflict/pending banners, a three-step
  setup checklist and recent documents; `recent_files` is a new registered
  Tauri command over live roots.
- Windows startup: the first index reconciliation now runs two seconds after
  launch and then every 60 seconds. Previously the first pass waited a full
  minute, so files changed while the host was closed looked stale on return and
  the host E2E had to race the timer.
- Docs: new `docs/design/UX_REDESIGN.md`; screen inventory, UX audit status,
  ledger (DW-132…DW-142) and this log updated.

### Verified

- `gradlew.bat :app:testDebugUnitTest`: **BUILD SUCCESSFUL**, **100 tests, 0
  failures, 0 errors** across 13 result files. New coverage: `OnboardingFlowTest`
  6, `HomeSummaryTest` 6, `NavigationTest` 3.
- `npm run typecheck`: exit 0.
- `npx vitest run`: **17 passed, 0 failed** (3 files). `navigation.test.ts` adds
  9 checks for tab order, shortcuts, setup truth and the unknown-device case.
- `cargo test`: **10 passed, 0 failed**.
- `python _e2e_host.py` against the rebuilt release host: **57/57 checks**, exit
  0, real TLS 1.2/1.3, pairing, indexed downloads, ops, creation, revocation and
  restart.
- `gradlew.bat :app:assembleRelease`: exit 0 (1m 22s cold for this pass, 19s
  after the final nested-tab highlight fix); APK 8,362,517 bytes.
- `npx tauri build`: exit 0; MSI 7,979,008 bytes, portable exe 15,759,872 bytes.
- Artifacts copied at 10:47: `release/DocWorkspace.apk`,
  `release/DocWorkspace-Setup.msi`, `release/portable/DocWorkspace.exe`.

### Not verified

- No Android device/emulator/`adb`: every new Compose surface (Welcome, Ready,
  Home, moved Storage) compiled and its pure state logic is tested, but layout,
  TalkBack, gestures and large-font behaviour were not rendered. This is the
  largest remaining gap (DW-209).
- Windows Overview and the changed Devices copy were typechecked and built, not
  visually inspected. No click-through of the daily loop was performed.
- No install-from-MSI or APK-install test; the shipped binaries were rebuilt and
  the host was exercised directly, not through the installers.
- Pairing discovery is still QR/manual only; mDNS remains open (DW-208).

---

## 2026-11-28 — Creation from Android: files and folders on the PC, offline-first

Adds the create/organise capability the Phase 1 audit found entirely absent.
The edit ledger is reused, not bypassed: a creation is an op with a destination
instead of a file id.

### Changed

- Host: `ops::create` with durable intent (kind/root/dir/name), idempotent
  replay, `OP_ID_REUSED`, no-overwrite install (temp + fsync + hash + hard link
  or exclusive create), directory flush, name validation, access checks before
  payload decode, create-aware recovery proof and `/v1/ops/query` fields.
  `db.rs` adds the four op columns additively.
- Android: Room v4 (`outbox.kind/rootId/dirPath/fileName` + `MIGRATION_3_4`);
  create requests; `reconcileCreate` re-keys the placeholder to the host file id
  on `APPLIED`; pending-create list; **New on your PC** sheet with file/folder,
  name, preset or custom extension, optional starting text, and the destination
  named in words; Retry/Discard in the pending list; `NewItemName` shared rules
  and `NewItemNameTest`.

### Verified

- `cargo test`: **10 passed, 0 failed**. New assertions: create folder + `.pdf`
  inside it, replay returns the same file id, a name collision is `NAME_TAKEN`
  with the original bytes intact, `../escape.txt` is `INVALID_NAME`, a missing
  folder is `DIRECTORY_NOT_FOUND`, a View-only share is `READ_ONLY`, and the
  created file is listed with capability `pdf`.
- `_e2e_host.py` against the rebuilt host: **57/57 checks** (6 new creation
  checks over real TLS), exit 0.
- `gradlew.bat :app:testDebugUnitTest`: **BUILD SUCCESSFUL**, 85 tests, 0
  failures (incl. 5 `NewItemNameTest`).
- `npx tauri build`: exit 0, MSI 7.61 MiB.
- `gradlew.bat :app:assembleRelease`: **BUILD SUCCESSFUL** in 17m 41s (cold
  R8; the previous incremental release was 1m 37s), APK 8,333,181 bytes.
- Artifacts copied: `release/DocWorkspace-Setup.msi`,
  `release/DocWorkspace.apk`, `release/portable/DocWorkspace.exe`.

### Not verified

- No Android device/emulator: the create sheet, pending rows and dark/light
  rendering were compiled, never displayed. No process-kill test of a queued
  creation.
- Binary formats are created empty (any extension); the queue still carries
  UTF-8 text only.
- Remote access is whatever network path the user provides (VPN/tailnet or a
  secured forward); no relay or discovery was added.

---

## 2026-11-28 — Phase 2: durable operations, unknown outcomes, conflict preservation

Engineering pass on the existing sync architecture. No redesign, no UI phase.
The architecture (one indexed write verb, base revision + hash, durable op row,
query-by-op-id) was kept; the defects below were fixed inside it.

### Inspected

- Host: `ops.rs` (commit path, recovery proof, query), `db.rs` (migrations),
  `index.rs` (scan locking), `lib.rs` (startup and background tasks),
  `recovery.rs`, `util.rs`, `paths.rs`, `protocol_tests.rs`.
- Android: `core/DocumentState.kt`, `sync/SyncEngine.kt`, `sync/SyncWorker.kt`,
  `data/{Entities,Daos,AppDatabase,Repository}.kt`, `ui/AppController.kt`,
  `ui/SettingsScreen.kt`, `DocumentStateResolverTest.kt`.

### Changed

- Host: terminal rejection ledger (`reject_op`, classified codes, `ops.detail`);
  `ops.base_hash` and a stricter recovery proof; directory flush after replace;
  re-hash immediately before the swap; external modification preserved as a
  conflict with a refreshed revision; `error`/`detail`/`current_size` in
  `/v1/ops/query`; lock-free hashing during scan; 60-second reconciliation.
- Android: Room v3 with `outbox.lastAttemptAt` + `MIGRATION_2_3`; bounded,
  persisted backoff (`SyncRetry`); one sync gate; pause preference enforced by
  engine, worker and resolver; orphan journal recovery; connection state no
  longer driven by rejections; new `PAUSED`/`RECOVERY_REQUIRED`/`ATTENTION_REQUIRED`
  states; Settings pause switch; Retry requeues exhausted ops.
- Docs: `docs/engineering/SYNC_STATE_MACHINE.md` (new), `SYNC_ARCHITECTURE.md`
  (Phase 2 section + limitations), `API_CONTRACT.md`, `KNOWN_ISSUES.md`,
  `TEST_GAP_ANALYSIS.md`, `INVENTORY_AND_LEDGER.md` (DW-116…DW-125).

### Verified

- `cargo test` (from `apps/windows/src-tauri`): **10 passed, 0 failed**, in
  1.02 min. The end-to-end test now also asserts: external edit survives with a
  conflict copy and a usable new revision; a post-intent I/O failure answers
  `REJECTED` with a reason; a replay with different bytes keeps the original
  outcome; two concurrent writers produce exactly one `APPLIED` and one
  `CONFLICT`; an unprovable interrupted op stays `UNKNOWN_RECOVERY`.
- `gradlew.bat :app:testDebugUnitTest`: **BUILD SUCCESSFUL**, 80 tests,
  0 failures/errors, 9 result files.
- `python _e2e_host.py` against the rebuilt `app.exe`: **51/51 checks passed**,
  exit 0, over real TLS with pairing, content, ops, revocation and restart.
- `gradlew.bat :app:assembleRelease`: **BUILD SUCCESSFUL** in 1m 37s;
  `app-release.apk` 8,311,429 bytes.
- `npx tauri build`: **TAURI_EXIT=0**; `DocWorkspace_0.1.0_x64_en-US.msi`
  7,938,048 bytes. Both artifacts copied to `release/` (`DocWorkspace.apk`,
  `DocWorkspace-Setup.msi`, `portable/DocWorkspace.exe`).
- No renderer change, so `npm run typecheck` and vitest were not re-run for this
  pass; the bundled renderer is the same one those checks covered.

### Not verified

- No Android device/emulator: pause switch, new labels, WorkManager timing and
  process-death recovery were compiled and unit-tested, not observed.
- No power-cut, real ENOSPC or ACL injection: those paths were exercised through
  constructed OS errors and a directory in place of a file.
- No OS-level lock against a third program writing during the final replace.

---

## 2026-11-28 — Phase 1 audit: requirements recovered, creation gap identified

Investigation and documentation only. No production code was modified.

### Inspected

- Host: `server.rs` (9 routes), `commands.rs` (24 commands), `index.rs`,
  `ops.rs`, `db.rs`, `paths.rs`, `identity.rs`, `recovery.rs`, `lib.rs`.
- Android: `net/*`, `data/*`, `sync/*`, `core/*`, `ui/App.kt`,
  `AppController.kt`, `BrowseScreen.kt`, `EditorScreen.kt`, the secondary
  screens and all 8 unit-test files.
- Windows renderer: `api.ts`, `types.ts`, `App.tsx`, `views/*`, `components.tsx`.
- Existing product, engineering, design and quality docs; `_e2e_host.py`.

### Produced

- `docs/product/PRODUCT_VISION.md`, `PRODUCT_REQUIREMENTS.md`,
  `FEATURE_COMPLETENESS_MATRIX.md`, `USER_JOURNEYS.md`
- `docs/engineering/ARCHITECTURE_AUDIT.md`, `SYNC_ARCHITECTURE.md`
- `docs/design/UX_AUDIT.md`, `SCREEN_INVENTORY.md`
- `docs/quality/TEST_GAP_ANALYSIS.md`

### Found

- The host has exactly one write verb (`replace_content`) and requires an
  indexed `file_id`; there is no route or command to create a file, create a
  folder, rename, move or delete. The phone has no creation UI. The requested
  create/organise feature is absent end to end, not merely unfinished.
- The Android outbox stores a `String`, so it cannot queue binary bytes; any
  "create a real PDF" path needs a queue/schema change first.
- Folders are derived from the filesystem listing and have no identity or
  `file_id`, which blocks rename/move of folders as designed.
- The host is LAN-only on a dynamic port (47821–47840) with a certificate whose
  SANs are frozen at creation; long-distance use needs a VPN or an approved
  relay, not port forwarding.

### Verified

Nothing was executed for this audit beyond reading and counting files; the test
counts quoted in `TEST_GAP_ANALYSIS.md` are the recorded 2026-11-28 runs
(10 Rust, 73 Android, 8 renderer, 51 host E2E).

### Not done

- No Android device, emulator or `adb`: every Android design finding is a source
  reading, not an observation.
- No production change, no rebuild, no new captures.

---

## 2026-11-27 — Opening other formats, keyboard recovery, honest counts

### Inspected

- Windows `App.tsx`, `views/Browse.tsx`, `api.ts`, `src-tauri/src/commands.rs`,
  `index.rs`, `db.rs`, `lib.rs`, `index.css` (scroll container).
- Android `ui/App.kt` (shell and `AnimatedContent`).
- `release/` timestamps, which showed the shipped binaries predated the sync
  pass, and the sample profile database at `%TEMP%\dw-brandshot`.

### Changed

- `commands.rs`: new `open_external(file_id)` and `reveal_document(file_id)`.
  Both resolve the path from the index through `index::resolve_read_target`, so
  only a file inside an approved share reaches Explorer. Opening uses
  `explorer.exe <path>`; revealing uses `raw_arg("/select,\"path\"")` because a
  normal argument would have the quotes escaped. No shell is involved, so a file
  name can never be read as a command. Registered both in `lib.rs`.
- `api.ts`: `openExternal` / `revealDocument` wrappers.
- `views/Browse.tsx`: non-text formats now really open in their registered app
  instead of showing a warning; text families (`text`, `markdown`, `json`,
  `xml`) keep opening in the built-in editor, read-only on a View-only share, so
  a View-only grant is not quietly turned into an editable file in Notepad. The
  State column shows what the row is (`PDF`, `Word`, `Image`…) and the details
  pane has "Open in default app" / "Show in folder".
- `views/Browse.tsx`: Ctrl+F focuses the folder search, Escape clears and blurs
  it, Backspace goes up a folder when the search is empty and focus is not in a
  field, and the scroll container returns to the top when the folder changes.
- `App.tsx`: the leave-guard dialog now closes on Escape (as "Keep editing"),
  starts focus on that button, traps Tab, and restores focus on close.
- `commands.rs` / `index.rs`: `workspace_stats` counts only files, bytes, ops,
  conflicts and versions that still belong to an existing share, and
  `remove_roots` now deletes the ops and conflicts for the files it removes.
  Reason: the sample profile held 19 file rows for a share that no longer
  existed, so the Files header claimed "26 documents" for a folder holding 7.
- Android `ui/App.kt`: tab changes slide in the direction of travel (a tab's
  order) with the existing `DocMotion` timings instead of a plain cross-fade;
  reduced motion uses zero-length transitions.

### Verified

- `npm run typecheck`: clean (exit 0).
- `cargo test`: 10 passed, 0 failed, after removing two stale `app-*.exe` test
  binaries that a stopped build had left locked (`LNK1104`).
- `:app:testDebugUnitTest`: 73 tests, 0 failures, 0 errors, 0 skipped.
- `:app:assembleRelease`: BUILD SUCCESSFUL (16m 56s); APK signed with the same
  `CN=DocWorkspace` certificate (`apksigner verify` shows SHA-256 `f69bca0b…`).
- `npx tauri build`: exit 0, MSI produced.
- The built portable app was launched twice by `_shot_theme.ps1`, which drives
  the real Settings → Appearance control: `brand/render/ledger-light-*.png` and
  `ledger-dark-*.png` are captures of this build.

### Not verified

- "Open in default app", "Show in folder" and Ctrl+F / Escape / Backspace were
  not clicked or pressed in the built window. They compile and the commands are
  exercised only by code review, not by a launched Explorer.
- The Android tab transition has not been rendered: there is still no device,
  emulator or `adb` on this machine.
- A first capture of this build showed the old "View only" badges because the
  frontend had been bundled before the last `Browse.tsx` edit; the package was
  rebuilt and the capture repeated rather than reporting the stale one.

---

## 2026-11-25 — Responsive pass: Windows ladder, Android adaptive shell

### Inspected

- Windows `App.tsx`, `views/Browse.tsx`, `views/Editor.tsx`, `index.css`,
  `tauri.conf.json`, `_shot.ps1`.
- Android `ui/*.kt` (all screens), `MainActivity.kt`, `AppController.kt`,
  `app/build.gradle` (Compose BOM 2024.06.00, no adaptive dependency), manifest.
- Verified the environment still has no Android device (`adb` unavailable), so no
  Android screen can be called visually verified.

### Changed

- `apps/windows/src-tauri/tauri.conf.json`: default 1320×860, minimum 720×520.
- `apps/windows/src/index.css`: responsive ladder (1360 / 1180 / 1000 / 900 /
  720 px plus 640 px height), fluid `clamp()` type and padding, icon rail,
  root-strip fallback, container-query table density (700 / 560 / 460 px list
  width), wrapped headers/file bar/toolbar, scrollable onboarding wizard.
- `apps/windows/src/App.tsx`: `aria-label` on rail items and the host card so the
  icon-only rail stays named.
- `apps/windows/src/views/Browse.tsx`: `files-panel` container and the root-strip
  chips that replace the roots rail below 1360 px when more than one root exists.
- `apps/android/.../ui/Adaptive.kt` (new): `ProvideWindowLayout`, `WindowLayout`,
  compact/medium/expanded classes, two-pane threshold.
- `apps/android/.../ui/App.kt`: adaptive shell (bottom bar / navigation rail),
  per-screen max content width, weighted bottom items, one navigation-bar inset.
- `apps/android/.../ui/BrowseScreen.kt`: list + inspector two-pane above 1000 dp,
  details sheet only below it, remembered root/folder.
- `apps/android/.../ui/EditorScreen.kt`: saveable buffer, width-capped measure,
  background refresh no longer replaces unsaved text.
- `apps/android/.../ui/OnboardingScreen.kt`: 560 dp centred column.
- `apps/android/.../ui/AppController.kt`: remembered Browse location.
- `apps/android/MainActivity.kt`: application-scoped controller + scope so
  rotation/resize keeps the tab, editor and folder.
- `_shot.ps1`: `-Width` / `-Height` parameters for real multi-size captures.
- `docs/design/RESPONSIVE_SPEC.md` (new), `DELIVERY_REPORT.md` §E/§J,
  `docs/quality/ACCEPTANCE_MATRIX.md`.
- `release/`: new MSI, portable exe and signed APK under canonical names;
  `START-HERE.md` and `Install-Android.cmd` updated to those names.

### Verified

| Check | Command | Result |
| --- | --- | --- |
| Windows types | `cd apps/windows && npx tsc --noEmit` | exit 0 |
| Windows tests | `npx vitest run` | 5/5 |
| Windows package | `npx tauri build` | final MSI 7,897,088 B, exit 0; `cmp` matches `release/` |
| Windows 1520×940 | `_shot.ps1 -Prefix resp-wide -Tabs files,selected,document` | 3 captures inspected |
| Windows 1320×860 default | `_shot.ps1 -Prefix resp-default -Tabs files` | inspected (2 roots, 4 columns) |
| Windows 1100×760 | `_shot.ps1 -Prefix resp-mid -Tabs files` | inspected |
| Windows 760×600 | `_shot.ps1 -Prefix resp-narrow -Tabs files,document` | 2 captures inspected |
| Android compile | `:app:compileReleaseKotlin --offline` | exit 0 |
| Android tests | `testDebugUnitTest --offline` | 44 tests, 0 failures |
| Android package | `assembleRelease --offline` | 8,221,109 B |
| APK signature | `apksigner verify --print-certs` | verified, `CN=DocWorkspace` |
| Artifact hashes | `sha256sum release/...` | copied to `DELIVERY_REPORT.md` §E |

### Remaining

- No Android device/emulator: adaptive rail, two-pane Browse, rotation and font
  scaling are compiled and reviewed, not rendered. This remains the largest
  unverified area.
- Windows light theme, high contrast, Narrator, and motion recording are still
  unverified (the machine runs dark appearance).
- Android screen reader and process-death recovery for in-progress editor text
  are not exercised on hardware.

---

## 2026-11-25 — Design pass 3: desktop IA, onboarding sequence, selection details

### Inspected

- `docs/references/APPLE-DNA.md`, `DOCWORKSPACE_DESIGN_REFERENCE_INDEX.md`,
  `DOCWORKSPACE_VISUAL_IMAGE_REFERENCES.md`, and the eight supplied reference
  images (Phone Link wizard, floating tab bar, SF Symbols browser, Apple Notes
  iPad dark, Windows Notepad dark, Apple Notes iPhone light, multi-device Notes,
  tablet mail list).
- All Windows source: `App.tsx`, `components.tsx`, `index.css`, `views/*`,
  `api.ts`, `types.ts`.
- Current packaged captures `brand/render/final4-*.png`, `final3-*.png`.

### Implemented

1. **Information architecture.** `Editor` is no longer a rail destination. The
   rail is Files / Activity / Devices / Settings; a document opens as a workspace
   with `← Files`, its own breadcrumb and title. `Ctrl+1…4` renumbered.
2. **Document workspace.** Format-aware typography (prose at 15.5/1.8 with a 74ch
   measure; JSON/code on the mono grid), line + word counts, revision and content
   hash in the identity line, `Ctrl+S`, resize grip removed, editor fills the
   window (58vh).
3. **No silent text loss.** The editor reports dirty state; leaving by rail,
   opening another file, or `← Files` with unsaved edits shows an explicit guard
   (`Keep editing` / `Discard and leave`). Inline guard also available from the
   document header.
4. **Files workspace.** Single-click selection with a 268px details pane
   (location, size, revision, updated, state, hash prefix, `Open`, `Copy path`),
   double-click/Enter to open, Arrow/Home/End traversal, pane toggle, pairing
   reminder row driven by `list_devices`.
5. **Onboarding.** Three-stop sequence with hairline connector, numbered stops,
   a real "This PC" panel (host readiness, approved folders, paired devices,
   address) and a privacy boundary section. Panel disappears once a root exists.
6. **Docs.** `docs/references/*`, `docs/design/REFERENCE_MATRIX.md`,
   `DESIGN_SYSTEM.md`, `MOTION_SPEC.md`, `INFORMATION_ARCHITECTURE.md`,
   `docs/product/ONBOARDING_AND_USER_FLOWS.md`, this log, and
   `docs/quality/ACCEPTANCE_MATRIX.md`.
7. **Evidence tooling.** `_shot.ps1` now captures a real selected row and a real
   opened document by focusing the file row and sending Space / Enter (UIA
   `Invoke` is not available on `role=row` elements).

### Verified

| Check | Command | Result |
| --- | --- | --- |
| Types | `cd apps/windows && npm run typecheck` | exit 0 |
| Unit tests | `cd apps/windows && npm test` | 5 passed / 5 |
| Frontend + host build | `npm run build:app` | exit 0 |
| Rendered screens | `_shot.ps1 -Prefix final6 -Tabs files,selected,document,activity,devices,settings` | captured, inspected |
| First run | `_shot.ps1 -DataDir …dw-empty-3 -Prefix onboard2 -Tabs files` | captured, inspected |
| Rust tests | `cd apps/windows/src-tauri && cargo test --release` | 8 passed, 0 failed, exit 0 |
| Installer | `cd apps/windows && npx tauri build` | MSI 7,839,744 B produced |
| Shipped portable binary | `release/portable/DocWorkspace.exe` launched | `TITLE=[DocWorkspace] RESPONDING=True ALIVE=True` |

Not run in this pass: the host E2E harness (`_e2e_host.py`) and the Android build,
because no host protocol or Android source changed. Their last recorded results
stand in `DELIVERY_REPORT.md` (48/48 checks, 44 Android tests, APK hash unchanged).

### Remaining

- Android has no device/emulator on this machine; no Android screen can be
  claimed as verified. Its UI has not been restyled.
- Light appearance, high-contrast mode and Narrator are unverified.
- Motion is inspected from implementation and stills, not recorded.
- `docs/engineering/API_CONTRACT.md` and `CONNECTION_AND_PAIRING.md` are covered
  by the existing `PROTOCOL_SPEC.md` and `ARCHITECTURE.md`; they were not
  duplicated. The pairing state model is in `docs/design/INFORMATION_ARCHITECTURE.md`.

---

## 2026-11-26 — File grants, Android Browse and editor pass

### Changed

- **Windows host.** Resources are now either a folder grant or an individual-file
  grant. A file grant resolves only its exact path; the parent folder and sibling
  files are never listed. Overlapping grants are detected and reported, access is
  `VIEW` or `EDIT`, resources and devices can be paused independently, and every
  read/write endpoint enforces the grant before touching disk. A `resource_devices`
  table carries per-device access; schema changes are migrated in place.
- **Windows UI.** Browse can add several files or several folders at once through
  native dialogs with per-format filters; Settings is an approved-content manager
  (access, pause, per-device grants, revocation); the editor refuses to type into a
  view-only resource.
- **Android.** `Capabilities` maps host-provided families with a local fallback and
  never hides an unknown file. Browse adds search, type filter, sort, a "shared
  files" group and opens non-text formats through `FileProvider` in a system
  viewer. The editor was rewritten around `TextFieldValue` (cursor survives
  recomposition), debounced autosave with a visible saved state, undo/redo, find
  with match count, format-aware typography, a journal flush on background/close,
  and read-only handling above the editable-size limit.

### Verified

| Check | Command | Result |
| --- | --- | --- |
| Host tests | `cd apps/windows/src-tauri && cargo test` | 10 passed, 0 failed, exit 0 |
| Types | `cd apps/windows && npm run typecheck` | exit 0 |
| UI tests | `cd apps/windows && npx vitest run` | 5 passed / 5 |
| Android unit tests | `cd apps/android && ./gradlew.bat :app:testDebugUnitTest` | 52 passed, 0 failed |
| Android release | `./gradlew.bat :app:assembleRelease` | BUILD SUCCESSFUL |
| MSI + portable exe | `cd apps/windows && npx tauri build` | exit 0; MSI 7.54 MiB |
| APK signature | `apksigner verify --print-certs release/DocWorkspace.apk` | verified, `CN=DocWorkspace` |

### Remaining

- No Android device, emulator or `adb`: no Android screen, external-viewer hand-off
  or gesture was observed. Everything Android is compiled and unit-tested only.
- The new Windows pickers and approved-content flows were not driven inside a built
  window during this pass; host permission behaviour is covered by tests.
- Light appearance, high contrast, Narrator and motion recording remain unverified.

---

## 2026-11-26 — Brand, appearance and Android reading pass

### Changed

- **Brand.** New mark: a back workspace sheet behind a document with one
  oversized amber fold, drawn from a single geometry source. Regenerated Windows
  `.ico`/PNG set, Android adaptive + monochrome + in-app vectors, favicon and the
  in-app 256 px asset. `brand/render/size-check.png` verifies 16–128 px on light
  and dark; `docs/design/BRAND.md` records the construction.
- **Windows appearance.** `src/theme.ts` resolves System/Light/Dark, persists the
  choice and writes `data-theme` before the first paint. Settings gained a
  full-width Appearance card with real previews. Dark tokens now live on that
  attribute instead of a media query, so a pinned choice always wins.
- **Windows craft.** Consistent 28/34/40 px control heights, 9 px radii, a 52 px
  file row, aligned table headers (column labels now sit above file names, not
  above the row icon), tabular numerals, wrapped header actions that never
  overflow, a labelled Rescan control, a wider search field, higher light-mode
  metadata contrast, and `prefers-contrast` / `forced-colors` fallbacks.
- **Android reading.** New `MarkdownPreview.kt`: block parser (headings,
  paragraphs, bullets, numbered lists, quotes, fenced code, rules) and inline
  spans (bold, italic, strike, code, links), with a Write/Preview switch in the
  editor for Markdown. File rows now use format-specific glyphs (PDF, image,
  code) instead of one generic sheet.
- **Android system surfaces.** Window theme now declares light and night
  variants with matching backgrounds, and Android 12+ gets a brand splash on the
  ink field.

### Verified

| Check | Command | Result |
| --- | --- | --- |
| Windows types | `npm run typecheck` | exit 0 |
| Windows UI tests | `npx vitest run` | 8 passed / 8 |
| Windows host tests | `cargo test` | 10 passed, 0 failed |
| Windows package | `npx tauri build` | exit 0, MSI 7.54 MiB |
| Android unit tests | `:app:testDebugUnitTest` | 61 passed, 0 failed |
| Android release | `:app:assembleRelease` | BUILD SUCCESSFUL |
| Light theme on the built app | `_shot_theme.ps1 -Mode light` | captured, inspected |
| Dark theme restored | `_shot_theme.ps1 -Mode system` | captured, inspected |
| Icon legibility | `brand/render/size-check.png` | 16 px silhouette holds |

### Remaining

- Android still has no device or emulator here: the Markdown preview, new file
  glyphs, splash and night window are compiled and unit-tested, never rendered.
- Windows editor remains a text editor for TXT/MD/JSON; it has no Markdown
  preview pane (Android now does).
- Narrator, high contrast, 200 % display scaling and motion recording were not
  exercised.

---

## 2026-11-26 — Sync correctness pass (unknown outcome)

### The exact failure

`SyncEngine.syncPending()` counted `Handling.RETRY` as `unknown`. `RETRY` covers
`IN_PROGRESS` (the PC is still writing) and `NOT_FOUND` (the PC never received
the op, which is safe to resend). Both produced the user-facing sentence
"Outcome unknown — retry to confirm", and `AppController` turned that into
`Connection.OFFLINE`, so a normal slow or briefly unavailable PC looked like an
ambiguous write.

Second defect on the same path: a push that failed with `ConnectException`
(connection refused), `UnknownHostException` or `NoRouteToHostException` was
treated as a possible delivery. The follow-up `OpQuery` used the same unreachable
socket, failed, and the op was marked `UNKNOWN`. But those three failures mean the
TCP connection was never established, so the bytes never left the phone. That is
a wait, not an unknown outcome — and it is the case a paired user hits when the
PC is asleep or the Wi-Fi changed.

Third defect on the host: a crash after the file replace **and** after the
revision update but before `ops` reached `COMMITTED` was classified by startup
recovery as "rolled back" (it saw `on_disk == file.content_hash` and deleted the
ledger row). A later `OpQuery` then answered `NOT_FOUND` for a file the PC really
had written, and the phone re-sent the edit into a manufactured conflict.

### What changed — host (Rust)

- `ops::finalize_if_disk_proves()` proves a commit from the bytes: intent hash,
  file hash and the preceding revision must agree. It finalises `ops` to
  `COMMITTED` and the revision row when either crash window left them behind.
- `apply()` uses it instead of answering `IN_PROGRESS` for such an op, so a retry
  after a committed crash reads `APPLIED`.
- `query()` uses it before answering, so a lost acknowledgement after a real commit
  can never come back as `NOT_FOUND` or `UNKNOWN`.
- `recovery.rs` calls the same function first and only then falls back to
  rolled-back / `UNKNOWN_RECOVERY`. Genuinely undecidable states still preserve
  every copy and are never guessed.
- `protocol_tests.rs` drives all four boundaries through the real router, SQLite
  and filesystem: rev bumped but ledger unwritten, replace before rev bump,
  retry of the same op id after that crash, and bytes matching neither side.

### What changed — Android (Kotlin)

- `core/SyncOutcome.kt` classifies a failed push as `NOT_SENT` (refused, unknown
  host, no route, TLS refused) or `AMBIGUOUS` (timeout, dropped stream). Only
  `AMBIGUOUS` triggers an `OpQuery`; `NOT_SENT` keeps the op `QUEUED` and reports
  "Waiting for your PC".
- `SyncEngine` now tracks `waiting` separately from `unknown`; `RETRY` increments
  `waiting` and never `unknown`. Messages come from `SyncOutcome.message()` and
  never claim the PC has bytes it has not confirmed.
- A host `APPLIED` first persists `ACKNOWLEDGED` with the returned hash, then
  reconciles the local copy. If reconciliation itself fails, the op keeps its id
  and is retried idempotently.
- `pending()` includes `ACKNOWLEDGED`; a new `requeueStale()` returns rows stuck
  in `SYNCING` to `QUEUED` at the start of every run, so a process death mid-push
  can no longer strand an edit.
- `SyncEngine.issues()` and a "Sync details" card in Settings show each queued
  operation with its stage, base revision, attempts, op id prefix and the real
  reason, plus a Retry action.
- `AppController` no longer maps an unconfirmed result to `OFFLINE`; the notice
  says "Could not confirm with your PC yet" with warning tone.
- `SyncOutcomeTest` covers the classification and every message (12 tests).

### Verified

| Check | Result |
| --- | --- |
| `cargo test` (incl. four crash boundaries + lost-ack query) | 10 passed, 0 failed |
| `:app:testDebugUnitTest` | 73 passed, 0 failed |
| `:app:assembleRelease` | BUILD SUCCESSFUL |

### Not covered

- No physical Android device, so the end-to-end AT-006 journey (edit → sync →
  verify on Windows) has not been executed here.
- Fault injection is deterministic at the state level (rows and bytes written
  directly, then recovery), not a packet-level ACK drop on a live socket.
- The Windows UI itself did not change in this pass; the new diagnostics surface
  is on Android only.

## 2026-11-28 — pairing was impossible; the screen behind it was rebuilt

### What was wrong

Pairing never completed. The phone showed "The PC's identity could not be
verified" for every attempt, including a freshly generated code scanned straight
from the PC screen, so the code, the address and the server were all fine.

Two independent causes sat behind one message:

1. **The hostname check ran after the pin.** `HostApi` pinned the exact host
   certificate but left OkHttp's default hostname verification on. The PC's
   certificate carries the addresses it had when it was created; the PC's LAN
   address is assigned by the router and changes. When the two differ, the
   handshake is refused even though the certificate is the right one. Identity
   here is the pinned key, so that check can only produce false rejections.
2. **TLS 1.3 only.** `server.rs` and the Android client both restricted
   themselves to TLS 1.3. Android has no TLS 1.3 client before version 10, and
   the app supports Android 8. Both sides now also offer TLS 1.2, with the same
   certificate and the same pinning.

`HostFailure` also collapsed every handshake failure into one sentence, which is
why a certificate change, a bad clock and a protocol mismatch all read the same.
It now names the cause and the step that follows from it.

### What changed

- Windows: `server.rs` offers TLS 1.3 and 1.2; `Cargo.toml` enables the rustls
  `tls12` feature.
- Android: `HostApi` offers both versions and stops checking the hostname, with
  a comment explaining that the pin is the identity; `PinnedTrustManager`
  reports the two short fingerprints on a mismatch; `HostFailure` separates
  "different certificate", "certificate rejected" and "no shared protocol".
- Android pairing form: the code field takes six digits (the host never accepted
  `AB12-CD34`), the fingerprint keeps only hex digits so a grouped or pasted
  value works, with a character counter and a Paste action, and a bare
  `address:port` gets `https://` added.
- Android pairing screen: brand lockup, elevated scan card with a drawn scan
  glyph, quieter manual section, and a problem banner that shows the cause and
  the next step with Try again / Scan again instead of only the advice line.
- Windows Devices: a "Typing it on the phone instead" block now shows the
  address, code and fingerprint with Copy on each, because hand entry needs the
  fingerprint that used to be hidden in Connection details.
- Shared Android components: cards gained an optional lift, the primary button
  takes an icon, banners gained an icon, a hairline and a detail line.

### Verified

| Check | Result |
| --- | --- |
| `cargo check` after enabling rustls `tls12` | exit 0 |
| `cargo test` | 10 passed, 0 failed |
| `npm run typecheck` | exit 0 |
| `npx vitest run` | 8 passed (2 files) |
| `:app:testDebugUnitTest` | 73 passed, 0 failed, 0 errors |
| `:app:assembleRelease` | BUILD SUCCESSFUL |
| `npx tauri build` | exit 0, MSI produced |
| `python _e2e_host.py` | 51/51, incl. TLS 1.2 → same certificate and identity |
| `apksigner verify --print-certs` | `CN=DocWorkspace`, expected digest |
| APK dex string check | new pairing copy present |

### Not verified

- The phone half of the handshake fix is compiled and packaged but was **not
  executed**: there is no Android device, emulator or `adb` on this machine. The
  server half (TLS 1.2 offered, same certificate, pairing, revocation) is
  verified against the shipping binary.
- The redesigned pairing screen has not been rendered or driven here.
- No captures were refreshed for this build; the Windows pairing block was not
  viewed either.
