# Independent Review A — DocWorkspace

**Review date:** 2026-12-03
**Reviewer stance:** adversarial. Nothing from prior reports was accepted without reading source.
**Scope:** Windows Tauri/Rust host + Android Compose/Room client + shared docs. Full tree.
**Code changes made:** none. Only this document was added.
**Baseline checks run during this review:**

| Check | Command | Result |
|---|---|---|
| Rust unit/integration | `cargo test --release` | 11 passed, 2 ignored, exit 0 |
| Android unit tests | `./gradlew.bat :app:testDebugUnitTest` | BUILD SUCCESSFUL, 134 tests, 0 failures |
| TypeScript | `npx tsc --noEmit` | clean |
| Frontend unit tests | `npx vitest run` | 25 passed / 5 files |

A single earlier vitest run timed out under machine load; it passed on re-run with the same code. That was a harness flake, **not a regression** — see "Corrections to earlier audits" below.

---

## 1. P0 — release blockers

These break the headline promise ("your PC's folders on your phone, kept current") or make a shipped build unsafe/unverifiable.

### P0-1. Background "keep files current" mirroring never runs

`MirrorEngine.keepUp()` exists, is documented, and has a Room keep-alive query behind it (`MirrorDao.keepers()`), but the only caller in the entire Android app is the manual path:

- `apps/android/app/src/main/java/com/docworkspace/app/data/Repository.kt:521` — `mirror.keepUp()` inside `syncNow(...)`.
- `apps/android/app/src/main/java/com/docworkspace/app/sync/SyncWorker.kt:35` — `val report = engine.syncAll()`, and nothing else.

**User-visible consequence:** a file marked "Keep up to date" is refreshed only when the user manually pulls to refresh or taps Sync with the app in the foreground. The 15-minute `WorkManager` job keeps the *listing* fresh but silently ignores every keeper. The UI presents a persistent guarantee the background path does not honour.

**Reproduce:** mark a large file Keep up to date on Android → edit it on the PC → leave the phone idle 30+ minutes on Wi-Fi → open the phone, do not pull to refresh. The keeper's copy is stale; only a manual sync updates it.

**Why it is P0:** this is the product's stated differentiator, and the failure is invisible (no error, no pending badge).

### P0-2. Opening the app does not sync

`AppController.start()` (`ui/AppController.kt:96-104`) runs `repo.recoverOrphanDrafts()`, then `refreshHost()`, then `SyncWorker.schedulePeriodic(context)`. There is no `syncNow`.

**Consequence:** after a night away, the first screen the user sees is the previous session's cached listing. Nothing is fetched until the periodic worker fires, or the user pulls to refresh, or taps Sync. The product reads as "offline copy of stale data" at exactly the moment trust is formed.

**Note:** the only `force = true` sync on this path is inside `setSyncPause(false)` (line 116), i.e. resuming from pause — not from app start.

### P0-3. The Room migration path is untestable as shipped

- `data/AppDatabase.kt:20` — `exportSchema = false`.
- `data/AppDatabase.kt` — `version = 5`, with migrations 1→2, 2→3, 3→4, 4→5.
- No schema JSON artifacts exist in `app/schemas/`, so `MigrationTestHelper` cannot be used at all.
- Of the 134 Android tests, none exercises a real SQLite upgrade.

**Consequence:** the upgrade that will run on every existing install (4→5, the mirror tables) is verified only by reading the SQL. A malformed `ALTER`/`CREATE` crashes the app on launch for exactly the users who have data, and the 134 green tests say nothing about it.

**Fix direction:** enable `exportSchema = true`, commit `app/schemas/**`, add a `MigrationTestHelper` test per step with a seeded row.

### P0-4. The phone cannot rename, move, or delete anything on the PC

The host accepts exactly three operation kinds:

- `src-tauri/src/ops.rs:1012` — kind must be `create_file` or `create_folder` beyond content replacement; `:1437` repeats the same closed set.
- No `rename`, `move`, or `delete` handler exists anywhere in `server.rs` (10 routes, lines 152-161) or `ops.rs`.

On Android there is likewise no producer: `grep -rn "queueRename|queueMove|queueDelete"` over the Kotlin tree returns nothing.

**Consequence:** the "one workspace on two devices" story is asymmetric. A user who creates a document on the phone can never tidy it, rename a typo, or discard it from the phone — they must walk to the PC. This is not a missing nicety; it is a hole in the core loop, and the absence is not communicated in the UI.

### P0-5. Release signing material is committed inside the app tree

- `apps/android/keystore.properties` (contains store/key passwords in plaintext)
- `apps/android/keystore/docworkspace-release.jks`

Together with `apps/windows/src-tauri/tauri.conf.json:25` — `"security": { "csp": null }` — the release surface is not defensible: anyone with the folder can sign a build that Android will treat as an update to the installed app, and the Windows webview runs with no content security policy.

**Reproduce:** `ls apps/android/keystore*` and `grep -n '"csp"' apps/windows/src-tauri/tauri.conf.json`.

### P0-6. There is no version control

The project folder is not a git repository. The only rollback artefact is `checkpoints/source-20261203-1905.tar.gz`. For a product at this stage this is the single largest process risk: no diffs, no bisect, no attribution, and a bad edit is unrecoverable beyond the last tarball. This needs an explicit decision from the owner, not a silent omission.

---

## 2. P1 — real defects and missing behaviour

### P1-1. The modal scrim is invisible (undefined CSS variable)

`apps/windows/src/design-system.css:1196`

```css
background: color-mix(in srgb, var(--bg) 78%, transparent);
```

`--bg` is **never defined**. The token block defines `--space-*`, `--font-*`, `--text-*`, `--surface`, `--surface-2`, etc.; `grep -- "--bg:"` over `src/` returns nothing.

**Consequence:** `color-mix()` with an invalid custom property is invalid at computed-value time, so the declaration is dropped. Dialogs open with no dimming; on a dense browse list the dialog visually merges with content behind it. A one-token fix (`var(--surface)` or the intended background token), but it is a visible quality failure in the shell of every modal.

### P1-2. Renaming a file on the PC duplicates its offline mirror

`MirrorEngine` keys mirrored rows on `fileId`. A PC-side rename keeps the same id but changes the name; the reconciliation therefore creates a new row for the new name while the old row keeps its content and keeper flag. The user sees two offline entries, one of which will never update again, and storage is consumed twice.

### P1-3. Search is folder-scoped only

`ui/BrowseScreen.kt:414-448` — `needle` filters the already-loaded `entries` of the current folder, plus shared roots when `path.isEmpty()`. There is no index, no recursive query, no server-side search route.

**Consequence:** the placeholder says "Search by file name", and users will read that as the whole share. On a real document tree, "where is the invoice?" cannot be answered from the phone.

### P1-4. The Windows host is foreground-bound

`src-tauri/src/lib.rs` registers 31 commands and no tray icon; there is no close-to-tray or background service. Closing the window ends the host, so the phone's share goes dark and every queued edit turns into a sync issue.

For a product whose promise is "your PC's files, from your phone", the host must survive window close (tray + explicit Quit). This is a behavioural requirement, not polish.

### P1-5. Two Rust suites are permanently skipped by the default test command

`cargo test --release` reports **2 ignored**:

- `failure_tests::failure_injection_suite` (needs `-- --ignored --test-threads=1`)
- `perf_tests::perf_host_baseline`

The failure-injection suite is the only automated evidence for the crash/power-cut recovery paths that `ops.rs` is built around (temp file + blake3 + `atomic_replace`). Green `cargo test` therefore overstates durability coverage. Either wire it into a documented CI target or state plainly that atomicity is inspection-verified only.

### P1-6. Dev fixtures can be switched on in a release-shaped build

`apps/windows/src/main.tsx:13`

```ts
if (import.meta.env.DEV || import.meta.env.VITE_FIXTURES === '1') installDevFixtures();
```

The guard is correct for `DEV`, but `VITE_FIXTURES=1` is honoured in any build, including a packaged one. A QA-shaped binary would show fabricated documents alongside real ones with no visual marker. Low probability, high confusion.

---

## 3. P2 — inconsistencies and doc drift

- **Stale MSI.** `apps/windows/src-tauri/target/release/app.exe` was rebuilt today (3 Dec), but `bundle/msi/` holds only `DocWorkspace_0.1.0_x64_en-US.msi` (30 Nov) and `DocWorkspace_1.0.0_x64_en-US.msi` (1 Dec). Anyone installing from the MSI gets older code, and the two versions sit side by side with no note on which is current.
- **`PRODUCT_GAP_AUDIT.md` contains two claims this review disproves.** It records a failing Windows frontend test and calls the browse context menu "partially implemented". The suite is 25/25 green on the current tree, and the context menu is fully wired (rename is `disabled` only when `!editable || count > 1`, which is intended). The audit should be corrected rather than left to contradict the code.
- **`--mono` is undefined but used with a fallback.** `src/index.css:3402` reads `font-family: var(--mono, ui-monospace, SFMono-Regular, Menlo, monospace)`, while the token block only defines `--font-mono`. The fallback masks it, so this is cosmetic — but it is the same class of bug as P1-1 and should be swept together.

---

## 4. Forgotten requirements

Requirements stated or strongly implied earlier that no code satisfies:

1. **Organise from the phone** (rename / move / delete) — see P0-4. Never implemented, never flagged as deferred in the UI or docs.
2. **Global search** — P1-3.
3. **Host availability when the window is closed** — P1-4.
4. **"Keep up to date" as a background guarantee** — P0-1.
5. **Crash-safe upgrade path for existing installs** — P0-3.

## 5. Partial features

| Feature | What exists | What is missing |
|---|---|---|
| Offline mirroring | plan/start/resume/pause/cancel/forget/recover; ONCE + KEEP modes; Room v5 | background keeper refresh (P0-1), rename stability (P1-2) |
| Sync status | per-op stages, `SyncIssue` list, resume-from-pause force sync | any trigger on app open (P0-2) |
| Conflict handling | `APPLIED`/`CONFLICT`/`REJECTED`/`IN_PROGRESS`/`UNKNOWN_RECOVERY` states + recovery | exercised only by an ignored test suite (P1-5) |
| Search | per-folder name filter, type filter, sort | recursive/global search (P1-3) |
| Host lifecycle | 2s/60s reconcile loop, 10 routes | tray / survive window close (P1-4) |

## 6. Features that compile but cannot work as advertised

| Surface | Evidence | Failure mode |
|---|---|---|
| Keeper background refresh | `SyncWorker.kt:35` vs `Repository.kt:521` | promise silently unmet (P0-1) |
| Modal scrim | `design-system.css:1196` `var(--bg)` undefined | no dimming behind dialogs (P1-1) |
| Migration 4→5 | `exportSchema = false`, no schema JSON | crashes on upgrade, undetectable in tests (P0-3) |
| Failure/durability guarantees | 2 ignored Rust suites | atomicity verified by reading, not running (P1-5) |

## 7. Confusing behaviour (not bugs, but trust-eroding)

- **Sync on resume but not on launch** (P0-2): the app *does* force a sync when you un-pause, which makes the absence on launch feel arbitrary.
- **"Search by file name"** implies the share, delivers one folder (P1-3).
- **Two sources of files with no provenance** when a keeper is renamed on the PC (P1-2).
- **No feedback when the host is closed** beyond the eventual sync-issue entry; the phone still looks connected because the last listing is cached.

## 8. Unresolved product decisions

1. **Version control** — adopt git or formally accept tarball-only checkpoints (P0-6). Owner decision required.
2. **Background host** — is DocWorkspace a foreground utility or an always-on share? The architecture implies the latter; the code implements the former (P1-4).
3. **Write scope from the phone** — is the phone a first-class editor (needs organise ops) or a read/review client? Today it is a third thing: it can create but not clean up.
4. **Signing hygiene** — rotate the committed keystore, move secrets out of tree, and set a real CSP before any distribution (P0-5).
5. **Search ambition** — folder filter vs. indexed share-wide search is a product call with real cost.

## 9. Corrections to earlier audits

- The previously reported Windows frontend test failure was a **timeout under machine load**, not a regression; the current tree passes 25/25. Any "broken test" item derived from that run should be withdrawn.
- The browse context menu is **fully implemented**; the earlier "partially implemented" note is wrong.
- Conversely, the earlier audits **understated** P0-1 and P0-2: both were described as gaps in passing while the UI continues to promise the behaviour.

## 10. Ranked action list

1. Call `keepUp()` from the periodic worker (P0-1).
2. Sync on app start, cheaply and non-blocking (P0-2).
3. `exportSchema = true` + committed schemas + migration tests (P0-3).
4. Add `rename` / `move` / `delete` to host ops and Android producers (P0-4).
5. Rotate and remove signing secrets from the tree; set a CSP (P0-5).
6. Decide on version control (P0-6).
7. Fix `var(--bg)` (P1-1).
8. Make mirror rows stable across PC renames (P1-2).
9. Tray + close-to-background host (P1-4).
10. Run the failure-injection suite in a documented target; add share-wide search; correct `PRODUCT_GAP_AUDIT.md` (P1-3, P1-5, §3).

---

*No source file was modified in this review.*
