# DocWorkspace — Surface inventory and severity ledger

Updated 2026-11-30. Two pages, both kept current by hand: the inventory says what
exists, the ledger says what is wrong with it. Anything already fixed lives in
`docs/EXECUTION_LOG.md`; unverified areas live in `KNOWN_ISSUES.md`.

Severity: **P0** data loss / security / cannot start · **P1** a promise the UI
makes that the app cannot keep · **P2** friction, accessibility or correctness
gap with a workaround · **P3** polish.

## 01 · Inventory

### Windows host — one window, five sections, one editor

| Surface | Component | Source | States rendered |
| --- | --- | --- | --- |
| Shell | rail, brand, host card, toast, leave-guard dialog | `apps/windows/src/App.tsx` | 5 sections, collapsed icon rail < 1100 px, toast tones, modal |
| Overview | status hero, four facts, setup checklist, attention banners, recents | `apps/windows/src/views/Home.tsx` | loading, empty, setup incomplete, calm, conflict, pending |
| Browse | root list / root strip, breadcrumbs, Up, search, type filters, sort, multi-select, context menu, rename/move/delete dialogs, table, details | `apps/windows/src/views/Browse.tsx` | onboarding (0 roots), loading, empty, filtered-empty, rows (folder / editable / view-only / external / missing / not indexed), single and multi selection, details on/off, view-only actions disabled |
| Editor | toolbar, read-only banner, conflict banner, textarea, version history | `apps/windows/src/views/Editor.tsx` | clean, dirty, saving, saved, conflict, view-only, restore |
| Devices | pairing code, device identity/connection/last contact/access, revoke dialog, connection details | `apps/windows/src/views/Devices.tsx` | no server, empty, paired, active, revoked, expired code, confirm revoke |
| Settings | server, appearance, storage, recovery | `apps/windows/src/views/Settings.tsx` | light / dark / system |
| Activity | conflicts, in-flight ops (document/device/time), recent results, recovery report | `apps/windows/src/views/Activity.tsx` | empty, pending, conflict, unknown outcome, completed history |
| Primitives | button, icon button, badge, banner, empty, skeleton, spinner | `apps/windows/src/components.tsx` | — |

### Android companion — one activity, five destinations

| Surface | Component | Source | States rendered |
| --- | --- | --- | --- |
| Shell | rail (≥ 600 dp) / bottom bar, badges, tab transition | `apps/android/app/src/main/java/com/docworkspace/app/ui/App.kt` | 5 visible tabs, both shells; Storage hidden |
| Home | status, needs-you rows, setup card, recents, offline/workspace rows | `.../ui/HomeScreen.kt` | loading, empty, calm, pending, unreachable, conflict, failed sync |
| Browse | filters, search, sort, two-pane ≥ 1000 dp, details | `.../ui/BrowseScreen.kt` | loading, empty, rows by capability |
| Editor | header (name, folder/PC, editability, save badge), buffer, debounced autosave, find/replace, undo/redo, format tools, footer status | `.../ui/EditorScreen.kt` | loading, empty, clean, dirty, saving, saved here, waiting, syncing, confirming, saved to Windows, conflict, needs attention, read-only with reason |
| Editor tools | find/replace, counts, Markdown edits, JSON parser/formatter, undo history | `.../core/EditorTools.kt` | TXT, Markdown write/preview, JSON valid/invalid, XML read-only |
| Offline | prepared copies, promote | `.../ui/OfflineScreen.kt` | empty, prepared |
| Conflicts | conflict list, keep both | `.../ui/ConflictsScreen.kt` | empty, open conflict |
| Storage | usage, data directory | `.../ui/StorageScreen.kt` | — |
| Settings | host, sync details, diagnostics | `.../ui/SettingsScreen.kt` | paired, unpaired |
| Primitives | `pressable`, pill, card, buttons, banner, dialog | `.../ui/Components.kt` | — |
| Tokens | palette, type, motion, touch target | `.../ui/Theme.kt`, `.../ui/Adaptive.kt` | light, dark, reduced motion |

## 02 · Ledger

### Added in the 2026-11-30 Phase 5 Windows workspace pass

| ID | Sev | Platform | Issue | Source | Fix | Verification | Status |
| --- | --- | --- | --- | --- | --- | --- | --- |
| DW-153 | P1 | Windows | The host could not rename, move or delete anything: only reads and phone-originated writes existed, so the window was not a file manager | `src-tauri/src/index.rs`, `commands.rs`, `lib.rs` | `rename_entry`, `move_entry`, `delete_entry` commands over canonical, contained paths with View/edit and name checks | `cargo test`: real files renamed, moved and deleted | Implemented and host-tested; UI not driven |
| DW-154 | P1 | Windows | Renaming through a rescan would have created a new file id, orphaning revisions, versions and pending ops | `index.rs::remap_index_paths` | rows move under the same id; deleted rows at the destination are cleared; live collisions refused | `cargo test` asserts id and revision survive rename and move | Fixed |
| DW-155 | P1 | Windows | Delete had no recovery, unlike every write path in the product | `index.rs::delete_entry`, `store_version_file` | bytes up to 8 MB copied into version history before removal; row marked missing; existing restore path brings it back; folders only when empty | `cargo test` deletes, finds the version, restores and compares bytes | Fixed and host-tested |
| DW-156 | P1 | Windows | A caller-supplied path could have escaped the share or mutated a View-only resource | `index.rs` | canonical containment, root/paused/edit checks, Windows name validation, no rename/move of single-file shares | `cargo test`: View-only rename refused; traversal tests already cover containment | Fixed |
| DW-157 | P2 | Windows | Files offered only one selected row, so there was no bulk action | `views/Browse.tsx` | Ctrl/Cmd-click, Shift-click ranges, Ctrl+A, selection bar, bulk delete | typecheck; 24 Vitest tests incl. 3 jsdom interaction tests; Tauri window not driven | Implemented; not rendered |
| DW-158 | P2 | Windows | No right-click menu and no keyboard route to file actions | `views/Browse.tsx` | context menu (right-click, Shift+F10, Menu key) with focus/arrow/Escape; F2 rename, Del delete, Ctrl+R refresh | typecheck; handlers reviewed | Implemented; not pressed |
| DW-159 | P2 | Windows | Activity could not say which document or device a queued change belonged to | `recovery.rs`, `commands.rs` | in-flight query joins files, roots and devices; device name resolved; UI shows document, path, share, device and plain-language state | `cargo test` asserts a committed op names its document and device | Fixed in code; not viewed |
| DW-160 | P2 | Windows | A completed change left no visible proof that it committed | `recovery.rs::recent_ops`, `views/Activity.tsx` | last 20 terminal ops with result, document, device and time | `cargo test` payload assertion | Fixed in code |
| DW-161 | P2 | Windows | Devices showed a name and a timestamp but not identity, connection state or what the phone could reach | `commands.rs::list_devices`, `views/Devices.tsx` | device id, derived connection state, last successful contact, authorized share chips, revoked rows kept | `cargo test` asserts `access_roots`; UI compiled | Fixed in code; not viewed |
| DW-162 | P2 | Windows | Revoking was an inline “Yes” with no statement of consequences | `views/Devices.tsx`, `ui/components.tsx` | explicit dialog: requests refused, phone copies stay, re-pair with a new code | typecheck | Implemented; not rendered |
| DW-163 | P2 | Windows | Files could not be filtered by type, only searched | `src/fileFilters.ts`, `views/Browse.tsx` | five filters that always keep folders visible, with a result count | `fileFilters.test.ts` 4 tests | Fixed and unit-tested |
| DW-164 | P3 | Windows | A long toast disappeared while being read (DW-206) | `App.tsx` | dismissal pauses on hover/focus and resumes with 2.6 s | typecheck | Fixed |
| DW-165 | P3 | Windows | A folder changed outside the app could not be re-read without a full rescan | `views/Browse.tsx` | Refresh button and Ctrl+R re-read the listing; Rescan still updates the index | typecheck | Implemented |
| DW-166 | P2 | Windows | File-operation failures surfaced internal codes | `commands.rs::friendly`, `views/Activity.tsx` | `NAME_TAKEN:`/`PATH_NOT_ALLOWED:` stripped; known activity codes mapped to sentences; unknown ones keep the safe fallback | code review; tests pass | Fixed |
| DW-167 | P2 | Windows | The new Files interactions had no automated exercise without a window | `src/__tests__/browse.test.tsx` | jsdom tests for Ctrl-click selection, context-menu rename, folder-preserving filters and the delete confirmation | 3 tests pass | Passing |

### Added in the 2026-11-30 Phase 4 editor pass

| ID | Sev | Platform | Issue | Source | Fix | Verification | Status |
| --- | --- | --- | --- | --- | --- | --- | --- |
| DW-143 | P0 | Android | A slow autosave finishing after a newer save could write older text over the newer draft | `data/Repository.kt` | per-file monotonic draft version; `writeDraftLocked` skips an older version; `draftLock` serialises journal write and outbox enqueue | compile; 119 unit tests; not device-tested | Fixed in code |
| DW-144 | P1 | Android | A sync/remote update could replace the text in the editor | `Repository.DocSnapshot.hasDraft`, `ui/EditorScreen.kt` | remote pull skipped while a draft exists; disk/PC content adopted only when the buffer is clean; caret carried when still valid | compile; logic reviewed | Fixed in code; not driven |
| DW-145 | P1 | Android | Rotation, backgrounding or process death could lose the open document or the caret | `ui/App.kt`, `ui/AppController.kt`, `ui/EditorScreen.kt` | nullable `EditTarget` saver restored once after recreation; per-file caret/selection in preferences; `ON_STOP` and dispose flush under `NonCancellable` | compile; journal path reviewed | Implemented; no process-kill test |
| DW-146 | P1 | Android | The badge could imply the PC had saved before the commit was confirmed | `ui/EditorScreen.kt` | distinct Sending / Waiting / Confirming / Windows saved it · confirming / Saved to Windows / Saved on this phone states driven by `DocState` | compile; state mapping reviewed | Fixed in code; not rendered |
| DW-147 | P1 | Android | TXT documents had no find/replace, undo/redo, select all or counts | `core/EditorTools.kt`, `ui/EditorScreen.kt` | match-case search with previous/next/replace/replace all and counts; bounded undo/redo; select all; word/char counts, line:column | `EditorToolsTest` 19 tests | Fixed and unit-tested |
| DW-148 | P1 | Android | Markdown had no authoring tools and no clear source/preview distinction | `core/EditorTools.kt`, `ui/MarkdownPreview.kt`, `ui/EditorScreen.kt` | Write/Preview switch with the mode named; H1, list, link, code block; selection bold/italic/code/link | `EditorToolsTest` formatting cases; `MarkdownTest` | Fixed and unit-tested |
| DW-149 | P1 | Android | JSON could not be validated or formatted, and invalid text had no stated line or column | `core/EditorTools.kt`, `ui/EditorScreen.kt` | strict internal parser: validation with line/column, Format action, background token highlighting; typing is never blocked or discarded | `EditorToolsTest` valid/invalid/format cases | Fixed and unit-tested |
| DW-150 | P2 | Android | Formats the app cannot edit still looked editable, and replace was offered on read-only files | `ui/EditorScreen.kt`, `core/Capabilities.kt` | capability-driven read-only field with the reason named (non-text, missing, deleted, oversized, no permission); replace row hidden when read-only | compile; branch review | Fixed in code |
| DW-151 | P2 | Android | The keyboard covered the caret and the bottom actions, and there were no shortcuts | `ui/EditorScreen.kt` | IME padding, caret scrolled into view from `TextLayoutResult`, bottom row hidden while the IME is open, `Ctrl+S/F/Z/Y/A`, `Shift+Ctrl+Z`, `Escape` | compile; handlers reviewed | Implemented; no IME or hardware key pressed |
| DW-152 | P3 | Android | No tactile confirmation for consequential editor actions, and typing must stay silent | `ui/EditorScreen.kt` | haptics only on open, save, undo/redo, preview toggle, close and conflict | compile | Implemented; not felt |

### Added in the 2026-11-29 Phase 3 UX pass

| ID | Sev | Platform | Issue | Source | Fix | Verification | Status |
| --- | --- | --- | --- | --- | --- | --- | --- |
| DW-132 | P1 | Android | First run spent two pages explaining the product before pairing, had no resume, and did not state what happens after connection | `ui/OnboardingScreen.kt` | one Welcome page with a drawn product picture, real Connect step, and a verified Ready step; old HOW page removed | `OnboardingFlowTest` 6 tests; compile | Implemented; not rendered |
| DW-133 | P1 | Android | An interrupted first run restarted at the introduction, and `ready` could be shown without a host | `core/OnboardingFlow.kt`, `AppController.kt` | persisted `onboarding_step`; pure resume rule: host → done, ready without host → connect, no repeated welcome | `OnboardingFlowTest` covers fresh, interrupted, paired and false-ready | Fixed and unit-tested |
| DW-134 | P1 | Android | The app opened on a folder listing, so connection, sync and recent work had no single home | `ui/HomeScreen.kt`, `ui/App.kt`, `AppController.kt` | Home is the first/default tab; status, needs-you, setup, recents, offline and workspace rows; sync issues and counts reload on change | `HomeSummaryTest` 6 tests; compile | Implemented; not rendered |
| DW-135 | P2 | Android | Storage occupied a primary tab even though it is a settings concern | `ui/App.kt`, `ui/SettingsScreen.kt`, `ui/StorageScreen.kt` | `Tab.STORAGE.visible = false`; both bars filter; Settings has a Storage row; Storage has a `Done` back action | `NavigationTest` asserts hidden and visible order | Fixed in code |
| DW-136 | P1 | Windows | A new install opened on an empty Files table with no statement of what to do first | `src/views/Home.tsx`, `src/App.tsx`, `src/navigation.ts` | Overview is the default: server state, real counts, three-step setup checklist, attention banners, recents | typecheck; 17 Vitest tests; `cargo check` | Implemented; not viewed |
| DW-137 | P2 | Windows | Overview had no recent-document data source | `src-tauri/src/commands.rs`, `lib.rs`, `src/api.ts` | `recent_files(limit)` joins live roots, orders by index update, registered command; row opens the normal editor | `cargo check` clean | Implemented; command not invoked in a running window |
| DW-138 | P2 | Both | Status priority was implicit, so a conflict could coexist with a calm success sentence | `core/HomeSummary.kt`, `views/Home.tsx` | explicit priority conflict → failure → pause → checking → unreachable → pending → calm; Windows attention banners sit above setup/recents | `HomeSummaryTest` priority cases | Fixed and unit-tested |
| DW-139 | P3 | Android | Opening a document did not update recency, so a Continue list would have been wrong | `data/Repository.kt` | `openDocument` touches `cache_entries.lastAccess`; `recentDocuments` filters to files still present and sorts by it | compile; logic read | Fixed in code |
| DW-140 | P3 | Android | The pairing screen did not state code expiry or show the key that was actually pinned | `ui/OnboardingScreen.kt` | QR copy says five minutes; Ready shows the verified key prefix and revocation copy | compile | Implemented; not rendered |
| DW-141 | P2 | Both | Navigation order and onboarding resume had no automated tests | `NavigationTest.kt`, `OnboardingFlowTest.kt`, `HomeSummaryTest.kt`, `src/__tests__/navigation.test.ts` | pure tab/setup/resume/status helpers tested without a renderer | Android 100/100; Vitest 17/17 | Passing |
| DW-142 | P2 | Windows | The first index reconciliation after launch waited 60 seconds, so files changed while the host was closed looked stale on return | `lib.rs` | first pass two seconds after startup, then every 60 seconds; still skips if a scan is running | `cargo test` 10/10; `_e2e_host.py` 57/57 against the rebuilt binary | Fixed |

### Added in the 2026-11-28 creation pass

| ID | Sev | Platform | Issue | Source | Fix | Verification | Status |
| --- | --- | --- | --- | --- | --- | --- | --- |
| DW-126 | P1 | Both | The phone could not create anything on the PC: no route, no command, no UI, and `/v1/ops` accepted only `replace_content` | `ops.rs`, `server.rs`, `CreateSheet.kt`, `BrowseScreen.kt` | `create_file` and `create_folder` op kinds on the existing durable ledger; any name/extension; destination is the open folder | `cargo test` 10/10 incl. create scenarios; `_e2e_host.py` 57/57 over TLS; APK built | Implemented and host-verified; sheet not rendered on a device |
| DW-127 | P1 | Windows | A created name could have replaced an existing file, and a crash between check and write could leave a half file | `ops.rs::create` | temp write + fsync + hash verify, then hard-link install (fails if the name appeared) or exclusive create; `NAME_TAKEN` otherwise; directory entry flushed | Rust test asserts a collision keeps the original bytes | Fixed |
| DW-128 | P1 | Android | The outbox had no kind, destination or file name, so a queued creation could not survive a restart or be retried correctly | `Entities.kt`, `AppDatabase.kt` (v4), `SyncEngine.kt` | Room v4 adds `kind/rootId/dirPath/fileName` with an explicit migration; request sends them | 85 unit tests; compile/release build; no process-kill device test | Fixed in code |
| DW-129 | P2 | Android | An offline create needs a local identity before the PC has an id; using the placeholder as a host id would poison the cache | `SyncEngine.reconcileCreate` | the outbox row is re-keyed to the host `file_id` only on `APPLIED`; replay-safe because the host returns the same id | host replay test; code review | Fixed |
| DW-130 | P2 | Android | A queued create was invisible, so the user could not tell whether anything happened or retry it | `BrowseScreen.kt`, `Repository.pendingCreates` | separate **Being created** section with real stage, Retry for `FAILED`, Discard only for a terminal refusal | compiled; not viewed | Implemented; not rendered |
| DW-131 | P2 | Both | Extension/name rules existed nowhere, so invalid Windows names would fail only after being queued | `NewItemName.kt`, `ops::validate_new_name` | shared UI rules (separators, `< > : " | ? *`, reserved devices, trailing dot/space) and an authoritative host check | `NewItemNameTest` 5 tests; host tests | Fixed |

### Fixed in the 2026-11-28 Phase 2 pass

| ID | Sev | Platform | Issue | Source | Fix | Verification | Status |
| --- | --- | --- | --- | --- | --- | --- | --- |
| DW-116 | P0 | Windows | Any I/O failure after the durable intent row (backup, temp write, fsync, hash, replace) returned `INTERNAL` and left the op in `PREPARING`; `/v1/ops/query` answered `IN_PROGRESS` forever and the phone retried a write that could never succeed | `ops.rs` | `reject_op` writes `REJECTED` + classified code + detail; every failure branch calls it | `cargo test` 10/10, including a directory-in-place-of-file case that asserts `REJECTED` and a non-empty `detail` | Fixed |
| DW-117 | P0 | Windows | Crash recovery could claim a change it could not prove: the "replace landed, revision row did not" branch only compared the disk hash with the intent, so an external edit to identical bytes could be reported as the phone's commit | `ops.rs`, `db.rs` | `ops.base_hash` records the index hash the edit was written against; that branch now also requires the index to still hold it | `cargo test`: `op-guard` stays `UNKNOWN_RECOVERY` | Fixed; pre-`base_hash` rows keep the old proof |
| DW-118 | P1 | Windows | `COMMITTED` was reported after the rename but before the directory entry was flushed, so a power loss could lose a change the phone had already been told was saved | `ops.rs`, `util.rs` | `util::flush_dir` on the parent after a successful replace, before the DB update | code review; not power-cut tested | Fixed by construction |
| DW-119 | P1 | Windows | A file edited in another Windows program was rejected as `EXTERNAL_MODIFIED`, which the phone could only retry forever; the incoming bytes were deleted with the temp file and the index was never corrected | `ops.rs` | external change becomes a `CONFLICT`: conflict copy written, index advanced to disk, `current_rev`/`current_hash` returned, `EXTERNAL_MODIFIED` recorded | `cargo test` asserts disk bytes survive, phone bytes exist beside them, rev+1, query detail, and a retry on the new base applies | Fixed |
| DW-120 | P2 | Windows | `scan_roots` held the SQLite mutex while hashing every file, blocking all HTTP requests for the duration of a large scan | `index.rs` | hash outside the lock, re-stat/re-hash under the lock, `SCAN_LOCK` so scans do not overlap | `cargo test` 10/10 | Fixed |
| DW-121 | P2 | Windows | Changes made by other Windows programs were invisible until a manual Scan | `lib.rs`, `index.rs` | 60-second background reconciliation calling `scan_roots_if_idle` | code review; not observed over time | Fixed |
| DW-122 | P1 | Android | Retry was unbounded and in-memory; WorkManager retried rejected ops forever, and a user tap could cancel an in-flight push | `SyncEngine.kt`, `SyncWorker.kt`, `SyncRetry.kt`, `Entities.kt`, `AppDatabase.kt` | 8 attempts, 5 s → 5 min backoff from persisted `lastAttemptAt`, then `FAILED`; one in-process mutex; `KEEP` for one-shot work; retry only when waiting/unresolved | `:app:testDebugUnitTest` 80/80 incl. `SyncRetryTest`; not run on a device | Fixed in code and unit-tested |
| DW-123 | P1 | Android | "Synchronization paused" had no backend condition — nothing was persisted and background work ignored it | `AppController.kt`, `Repository.kt`, `SyncWorker.kt`, `DocumentState.kt`, `SettingsScreen.kt` | `sync_paused` preference, honoured by engine, worker and resolver, with a Switch in Settings; resuming syncs immediately | unit tests for the resolver; switch not rendered | Fixed in code; UI not viewed |
| DW-124 | P2 | Android | A process death between the fsynced journal file and the Room row silently lost the draft | `Repository.kt`, `AppController.kt` | `recoverOrphanDrafts()` on launch rebuilds rows from `journal/*.md` | code review; no process-kill harness | Fixed by construction |
| DW-125 | P2 | Android | A rejected op or an unconfirmed outcome switched the connection banner to "Offline", blaming the network for a document problem | `AppController.kt` | only `waiting > 0` sets offline; rejection and unknown leave the connection as it was | unit-testable condition; not rendered | Fixed |

### Fixed in the 2026-11-27 pass

| ID | Sev | Platform | Issue | Source | Fix | Verification | Status |
| --- | --- | --- | --- | --- | --- | --- | --- |
| DW-101 | P1 | Windows | Non-editable rows said "it opens in its own app", but no command existed to open anything | `views/Browse.tsx`, `src-tauri/src/commands.rs`, `src/api.ts` | `open_external` launches Explorer with the path re-resolved through `index::resolve_read_target`; registered in `lib.rs` | `cargo test` 10/10, `npm run typecheck` clean, MSI built | Implemented and compiled; the click itself was not driven |
| DW-102 | P2 | Windows | A View-only text document could not be opened at all, even though the editor supports read-only | `views/Browse.tsx` | Formats the app can display (`text`/`markdown`/`json`/`xml`) open in the editor read-only; only other formats leave the app | same as DW-101 | Implemented; not driven |
| DW-103 | P1 | Windows | View-only text files could have been handed to Notepad, turning a View-only grant into an editable file | `views/Browse.tsx` | the external path is only taken when the format is not text-family | code review of the branch | Guarded by construction |
| DW-104 | P2 | Windows | No way to reveal a file's location from the app | `commands.rs`, `views/Browse.tsx` | `reveal_document` uses `raw_arg("/select,\"path\"")`; details pane has "Show in folder" | as DW-101 | Implemented; not driven |
| DW-105 | P2 | Windows | No keyboard route to search, back out of a search, or go up a folder | `views/Browse.tsx` | Ctrl+F focuses search, Escape clears and blurs, Backspace goes up when the search is empty and focus is not in a field | typecheck; keys not pressed in the built window | Implemented; not pressed |
| DW-106 | P2 | Windows | Folder changes kept the previous scroll offset, so a short folder looked empty | `views/Browse.tsx` | scroll container returns to top on root/folder change | code review | Implemented; not driven |
| DW-107 | P2 | Windows | The leave-guard dialog ignored Escape, started focus nowhere and returned it nowhere | `App.tsx` | Escape = Keep editing, focus starts on that button, Tab is trapped, focus is restored on close | typecheck | Implemented; not driven |
| DW-108 | P2 | Windows | Rows showed "View only" for PDFs and images, which is not what the row does | `views/Browse.tsx` | capability badge (`PDF`, `Word`, `Image`…) plus "Open in default app" in the details pane | typecheck | Implemented; not viewed |
| DW-109 | P2 | Android | Switching tabs cross-faded, giving no sense of direction | `.../ui/App.kt` | tab order drives a short horizontal slide with the existing `DocMotion` timings; zero-length under reduced motion | `:app:testDebugUnitTest`, `:app:assembleRelease` | Implemented and compiled; not rendered |
| DW-110 | P1 | Windows | The Files header said "26 documents" for a folder holding 7: `workspace_stats` counted file rows left behind by a removed share | `src-tauri/src/commands.rs` | every count joins `roots`, so only live shares are counted | `cargo test` 10/10; built app capture shows 7 | Fixed and captured |
| DW-111 | P2 | Windows | Removing a share left pending ops and conflicts pointing at deleted files, which kept appearing in Activity | `src-tauri/src/index.rs` | `remove_roots` deletes conflicts and ops for the files it removes, then the rows themselves | `cargo test` 10/10 | Fixed; no UI walk-through |
| DW-112 | P0 | Both | Pairing always ended with "The PC's identity could not be verified": the phone refused the self-signed certificate before the pairing request was sent | `net/HostApi.kt`, `net/PinnedTrustManager.kt`, `net/HostFailure.kt`, `src-tauri/src/server.rs`, `src-tauri/Cargo.toml` | two real causes removed. (a) OkHttp still ran hostname verification after the pin, and the PC's certificate SAN list is fixed at creation while its LAN address is not — the pinned key is the identity, so the hostname check is now off with the pin doing the work. (b) Both sides offered TLS 1.3 only, which Android gains in version 10; the host and client now offer 1.2 as well. Failures now name which of the three handshake causes happened | e2e host harness 51/51 over real TLS, including new checks that TLS 1.2 serves the *same* certificate and identity; `cargo test` 10/10; APK dex carries the new strings | Server side verified end to end; the phone side is compiled and packaged but not executed (no device) |
| DW-113 | P2 | Android | The hand-entry form asked for "AB12-CD34" and kept 9 characters, but the host accepts exactly six digits; a fingerprint printed in groups or pasted with spaces was rejected as "not 64 characters" | `ui/OnboardingScreen.kt`, `data/Repository.kt` | code field is digits-only and six long; the fingerprint keeps only hex digits, so groups/spaces/dashes are ignored, with a character counter and Paste action; a bare `192.168.x.x:port` now gets `https://` added | `:app:compileDebugKotlin`, `:app:testDebugUnitTest` 73/73 | Implemented; screen not rendered here |
| DW-114 | P2 | Android | The pairing screen was a bare heading over a full-width button, and a failed attempt showed only the advice line, hiding the explanation it had already computed | `ui/OnboardingScreen.kt`, `ui/Components.kt` | brand lockup, elevated scan card with a drawn scan glyph, quieter manual section, and a problem banner that shows title, cause and next step with a Try again / Scan again action | compiled and packaged (strings present in `classes2.dex`) | Implemented; not viewed on a device |
| DW-115 | P2 | Windows | Typing the pairing details on the phone was impossible in practice: the panel showed the address and code but hid the fingerprint under Connection details | `views/Devices.tsx`, `src/index.css` | a "Typing it on the phone instead" block lists address, code and fingerprint with Copy on each, plus what to do when the phone reports a different certificate | `npm run typecheck`, `npx vitest run` 8/8 | Implemented; not viewed |

### Open

| ID | Sev | Platform | Issue | Source | Planned fix | Status |
| --- | --- | --- | --- | --- | --- | --- |
| DW-201 | P2 | Windows | Multi-select with bulk actions in Files | `views/Browse.tsx` | done in the 2026-11-30 pass (DW-157) | Fixed |
| DW-202 | P2 | Windows | Editor is text-only; no Markdown preview on the desktop side | `views/Editor.tsx` | reuse the Android parser | Open |
| DW-203 | P2 | Both | No mDNS discovery; a changed host address needs a new pairing | `server.rs`, `network/*` | NSD on Android, mDNS responder on the host | Open |
| DW-204 | P2 | Windows | Closing the window ends the host; no tray mode | `lib.rs`, `tauri.conf.json` | tray icon + hide-on-close | Open |
| DW-205 | P3 | Windows | `index.css` is 3273 lines of appended layers with duplicate `:root`/`.page`/`.workspace` overrides | `src/index.css` | consolidate into token + layer files in one pass | Open |
| DW-206 | P3 | Windows | Toast has no pause-on-hover, so a long message can disappear mid-read | `App.tsx` | pause the timer on hover/focus | Fixed in the 2026-11-30 pass (DW-164) |
| DW-207 | P3 | Android | Tab bar labels are truncated at 320 dp rather than shortened | `App.kt` | shorter labels at narrow widths | Open |
| DW-208 | P1 | Both | No local-network discovery: a changed host address still requires a new QR/manual pairing | `server.rs`, `net/*` | mDNS/NSD responder and browser while keeping the pinned handshake | Open; UI does not claim discovery |
| DW-209 | P2 | Android | Home, onboarding and Storage were compiled but not rendered; Compose layout at small widths and large font sizes is unobserved | `ui/HomeScreen.kt`, `OnboardingScreen.kt` | install on a device/emulator and capture light/dark, 320 dp and 200 % text | Open |
| DW-210 | P2 | Windows | Overview's recent ordering uses index `updated_at`, which a scan can refresh, so "recently changed" may include rescanned files | `commands.rs::recent_files` | order by file `mtime` when it is a reliable modification time | Open |

### Not verifiable here

Android has no device, emulator or `adb` on this machine; Narrator, Windows high
contrast, 200 % text scaling and motion recording have no harness. See
`KNOWN_ISSUES.md` for the full list — those are limits of the environment, not
claims that the code is correct.
