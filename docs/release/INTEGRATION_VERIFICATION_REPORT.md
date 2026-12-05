# Integration verification report — Windows + Android

Date: 2026-12-05. Baseline: `28b1491` (`WORK_REPORT_2026-12-05B.md`), plus the changes listed in §9.
Every result below was produced on this machine (Windows 11, Git Bash) unless it is explicitly marked
as blocked. **Nothing in this report claims Android runtime behaviour**: the phone is not installed and
no emulator image exists here (evidence in §4.1).

---

## 0. Environment

| Item | Value |
| --- | --- |
| Host | Windows 11, `GARV`, Chromium/Edge 158 (WebView2 158.0.4370.45) |
| Rust | cargo 1.98.0, release build with `--features custom-protocol` |
| Node | v24.19.0 (built-in `WebSocket`, no added dependency) |
| JDK | OpenJDK 17.0.20 (Gradle 8.14.3, offline) |
| Android SDK | platform-tools + platforms installed; **no `emulator` package, no system images, no AVD** |
| Attached device | none (`adb devices` → empty) |
| Scratch data | `out/packaged/data` (real app DB, isolated from `%APPDATA%\DocWorkspace`) |
| Scratch workspace | `out/packaged/workspace` (3 real files on disk) |

The packaged app was launched as the shipped binary:

```
DOCWORKSPACE_DATA_DIR=…/out/packaged/data \
WEBVIEW2_ADDITIONAL_BROWSER_ARGUMENTS=--remote-debugging-port=9334 \
./apps/windows/src-tauri/target/release/app.exe
```

Its own page reports `http://tauri.localhost/`, i.e. **embedded assets**, not the dev server. (An earlier
attempt without `--features custom-protocol` silently loaded `http://127.0.0.1:5173` — a dev shell. That
run was discarded, not counted.)

---

## 1. Windows packaged application

| # | Test | Steps | Expected | Actual | Verdict | Evidence |
| --- | --- | --- | --- | --- | --- | --- |
| W1 | Install / first launch | Launch `app.exe` with an empty data dir | Window opens, DB and identity created, server listening | Window opened on `#/overview`; `docworkspace.db`, `host_identity.json` created; `[server] listening on https://192.168.71.34:47821` | **PASS** | `out/packaged/app.log`, `out/packaged/first-launch/*.png` |
| W2 | First-run content | Same launch, read the five sections | Empty workspace explains itself | Browse: "Your documents stay on this PC."; Activity/Devices/Settings render | **PASS** | `out/packaged/first-launch/` |
| W3 | Navigation + deep links | Set `location.hash` for all five routes in the packaged window | Each route settles on its heading | overview→`GARV` (host name), browse→`Files`, activity→`Activity`, devices→`Devices`, settings→`Settings` | **PASS** | `out/packaged/seeded/`, `restart/` |
| W4 | File browsing | Seed a real folder with 3 files, relaunch | Files lists them with type/size/date | 5 rows (3 files + `notes` folder + header), no console errors | **PASS** | `out/packaged/seeded/browse.png` |
| W5 | Open document | Double-click `notes` → `field-notes.md` | Editor shows the file's exact bytes | `"# Field notes\n\nline one\n"`, heading `field-notes.md` | **PASS** | `scripts/packaged_edit_journey.mjs` output |
| W6 | Edit + save | Type two lines with real key events, Ctrl+S | Dirty indicator, then a save; file on disk changes | dirty=`true` → sha256 `097bf34b…` → `17a092cf…`; typed line present in the file; indicator "Saved on PC 5 Dec, 05:39 pm" | **PASS** | same; `out/packaged/workspace/notes/field-notes.md` |
| W7 | History recorded | Open History after saving | A version exists for the save | UI shows version markers; DB `versions` = 4 rows for the file (`min_rev 1`, `max_rev 2`), `files.rev = 2, size = 56` | **PASS** | sqlite query in §9.3 |
| W8 | Activity | Open Activity | The save is recorded host-side | Activity text mentions `field-notes` | **PASS** | probe output |
| W9 | Restart + recovery | Kill the process, relaunch, reopen the document | Saved content survives; state is consistent | Reopened with `"…line two from the packaged app\n"`; `rev 2, size 56`; ops `COMMITTED ×2`; 0 conflicts | **PASS** | `out/packaged/restart/`, `app.log` |
| W10 | Accessibility sanity | DOM sweep on the packaged window | No unnamed controls; no overflow | 24 buttons, **0 unnamed**, 0 exceptions | **PASS** | probe output |
| W11 | Tray / close-to-background | — | Host keeps serving after the window closes | **NOT TESTED** (needs GUI interaction with the tray) | — | — |
| W12 | Signed MSI install / upgrade | — | Signed installer, upgrade preserves data | **NOT TESTED** (no certificate; `bundle.targets=msi` never produced) | — | — |

**Verdict for §1:** install, launch, navigation, browsing, editing, saving, history, activity and restart
recovery are **verified in the packaged binary**. Tray behaviour and the signed MSI path are not.

---

## 2. The synchronization journey

Two new Rust tests drive the **real listener over real TLS** with a client that pins the host certificate
exactly as `PinnedTrustManager` does on Android
(`apps/windows/src-tauri/src/integration_journey.rs`):

```
cargo test integration_journey -- --test-threads=1
  tls_journey_pair_read_write_and_collide ... ok
  tls_journey_limits_and_dropped_clients  ... ok
```

| # | Journey item | How it was exercised | Result |
| --- | --- | --- | --- |
| S1 | Phone edit → Windows original | TLS `POST /v1/ops` with `blake3` hash; then read the file **from disk** | **PASS** — file bytes equal the pushed bytes; no stray siblings created |
| S2 | Windows edit → phone | Windows side verified (W6, file changed on disk). Phone fetch path cannot be run without a device | **PARTIAL** — host side verified, client side blocked |
| S3 | Simultaneous changes | Second push with a stale `base_rev` | **PASS** — `CONFLICT` / `BASE_REV_MISMATCH`; host copy untouched; losing bytes preserved and listed on `/v1/conflicts` for the device that lost |
| S4 | Offline edits → reconnection | Same stale-rev path (an offline edit is a stale rev by definition); Android outbox/retry logic is covered by 134 JVM tests | **PARTIAL** — protocol verified, Android runtime blocked |
| S5 | Interrupted transfers | TLS client sent `GET`, read 64 bytes, destroyed the socket | **PASS** — host still answers `/v1/health`; the token still works; the dropped socket is not a logout |
| S6 | Duplicate operations | Retried the same `op_id` (existing `protocol_tests`) | **PASS** — `APPLIED`, `new_rev` unchanged; `/v1/ops/query` reports the committed result |
| S7 | Rename and deletion | Host exposes rename/delete only as **Windows commands**; the phone protocol has no rename/delete op | **NOT APPLICABLE on the phone**; Windows-side rename/delete not exercised in the packaged window |
| S8 | Termination during sync | Host crash boundaries: op rows in `APPLYING` with the file already replaced; recovery run at startup (existing suite) | **PASS** (existing `host_protocol_end_to_end` crash scenarios) |
| S9 | Restart and recovery | W9, plus `db::tests::corrupt_database_is_quarantined_and_recreated`, migration tests | **PASS** |
| S10 | Large files and quota | 64 MiB + 1 byte file requested over TLS | **PASS** — `413 FILE_TOO_LARGE`, `limit=67108864`; phone's `StoragePolicy` quota is JVM-tested |
| S11 | Conflicting edits | S3 + external-modification path (`EXTERNAL_MODIFIED`, existing suite) | **PASS** |
| S12 | Content hashes | `x-content-hash` (blake3) and `x-content-sha256` checked against bytes read from disk | **PASS** |

### What is *not* verified

- The **Android client was never run**. Every statement about Android in this report is from source,
  from JVM unit tests, or from the protocol contract — not from a device.
- **PQ/TLS on the phone** is unverified at runtime. On the host, `server::pq_tests` proves the hybrid
  group `X25519MLKEM768` is the preferred group and that a classical-only client still connects.
- S2/S7 need a device or emulator; there is no honest substitute.

### New defect found while writing these tests

The test first ran against `%APPDATA%\DocWorkspace` because the data directory was resolved **before**
`DOCWORKSPACE_DATA_DIR` was set. That is a harness bug, not an app bug, but it added 5 root rows to the
developer's real database. They were removed and the directories deleted (§9.4) — the real workspace now
has exactly its original single root.

---

## 3. The remaining CLS

Instrument: `scripts/shift_probe.mjs` (Slow 4G, cache off, 390 and 1440, cold document per route, plus an
interaction pass) and a new `scripts/cls_trace.mjs` that samples the DOM every 100 ms to attribute the
shift to a cause rather than a selector.

| Run | Conditions | phone/files | desktop/files | total |
| --- | --- | --- | --- | --- |
| `before` (baseline) | fresh profile | 0.0113 | 0.0080 | 0.0296 |
| `warm-fix` | **same profile as a prior run** (counts remembered) | 0.0113 | **0.0014** | 0.0335\* |

\* total includes the interaction pass (0.0207) which varies between runs; the per-route numbers are the
stable ones.

### Exact elements and root cause

| Shift | Element | Movement | Cause (measured) |
| --- | --- | --- | --- |
| Desktop Files, cold | `p.page-foot` | y 415 → 710 (**+295 px**) | The loading skeleton rendered **4 rows** while the listing has 8; the footer is below the list and moves down when the real rows replace it |
| Desktop Files, after | `p.page-foot` | y 710 → 648 (−62 px) | One row's height changes once its state/type resolves — residual, still open |
| Phone Files | `p.page-foot` | (82,662) → clipped out of view | Same growth; at 390 px the footer starts inside the viewport, so its exit scores higher (0.0113) |
| Every desktop route | one `svg` 13×13 at y=860 | x 122 → 139 (**17 px**) | An icon whose box follows available width; **value 0.0000**, cosmetic; cause narrowed but not proven |

The decisive finding: `rememberRowCount` wrote to a **module-level `Map`**, which dies with the reload that
creates the shift — so the "remembered count" could never help. Two further facts mattered:

1. The skeleton that actually shifts is the *roots-loading* branch (`Browse.tsx`, `SkeletonRows rows={4}`),
   which had **no `countKey` at all**. Adding the key is what changed desktop/files 0.0080 → **0.0014**.
2. Scoping the key per layout (`…@wide`/`…@narrow`) was tried and measured **worse** (warm returned to
   0.0080), so it was reverted and is recorded as a failed hypothesis.

### What remains, honestly

- **Cold first visit** still shifts: a list's length genuinely cannot be known before it is read, and the
  brief forbids inflating skeleton dimensions to fake it. The measured ceiling is: first visit 0.0113
  (phone) / 0.0080 (desktop), every later visit 0.0014 on desktop.
- The 62 px row reflow and the 17 px icon move are documented, not fixed.
- **Phone/first-visit improvement requires a product decision**, not a CSS tweak: either move the footnote
  out of the list's flow, or accept that a first scan reflows the page once.

---

## 4. Android

### 4.1 Why there is no runtime evidence

```
$ adb devices
List of devices attached        (empty)
$ ls $LOCALAPPDATA/Android/Sdk
build  build-tools  cmdline-tools  licenses  platform-tools  platforms
                                   # no emulator/, no system-images/
```

The Redmi 9C that was attached earlier refuses `adb install` with
`INSTALL_FAILED_USER_RESTRICTED` (device needs "Install via USB" + a physical confirmation tap), and it
is no longer attached. No emulator package or image is installed. Runtime Android claims are therefore
**blocked**, and are recorded as such in `IMPOSSIBLE.md`.

### 4.2 What *was* verified

| # | Test | Result |
| --- | --- | --- |
| A1 | Debug build compiles offline | `./gradlew.bat assembleDebug --offline` → `GRADLE_EXIT=0`, APK 11,325,885 bytes |
| A2 | JVM unit + contract tests | `testDebugUnitTest` → **134 tests, 0 failures, 0 errors, 0 skipped** across 10 classes (navigation, capabilities, conflict naming, sync outcome/retry, storage policy, markdown, host payload contract) |
| A3 | UI surface inventory | 18 Compose files: Onboarding, Home, Browse, Editor, Offline, Conflicts, Storage, Settings, Mirror sheet, Create sheet, plus components/icons/theme |
| A4 | Accessibility primitives | `contentDescription` in 4 of 18 UI files; 29 `semantics`/`testTag`/`heading()` uses; onboarding announces state with `liveRegion`; haptics wired in the editor |
| A5 | Large-file ceiling | Client enforces the same `MAX_TRANSFER_BYTES = 64 MiB` as the host, and aborts while streaming (`HostApi` line 120/137) |
| A6 | Rename/delete on phone | **Not offered**: the protocol has no rename/delete op; the only delete is of a local cached copy |

### 4.3 Static observations (not defects proven at runtime)

- **Font scaling** is untested. Compose text uses `sp`, but several dense rows combine fixed `dp` heights
  with single-line text, and the 200 % case was never rendered — this is the most likely place for
  clipping, and it cannot be judged from source.
- **Accessibility** descriptions exist on icon-only controls (4 files) but the remaining screens have no
  explicit `contentDescription`; whether every icon is labelled is a render-time question, unanswered.
- **Motion**: haptic feedback and animated state exist; frame timing at 60 Hz was never measured.

**No Compose file was modified in this pass** — so nothing there can have regressed, and nothing there
was proven either.

---

## 5. Data protection and recovery — research only, nothing implemented

### 5.1 What exists today (verified in code)

| Concern | Present | Detail |
| --- | --- | --- |
| Data model | **Yes** | `files(id, root_id, rel_path, rev, content_hash, size, mtime, deleted)`, `versions(id, file_id, rev, content_hash, size, path, created_at, device)`, `ops(op_id, device_id, file_id, base_rev, state, …)`, `conflicts(...)` |
| Storage | **Yes** | Snapshots as plain files under `data/backups/<file_id>/…`; DB in SQLite with WAL |
| Retention | **Yes** | `prune_versions(file_id, 20)` — newest 20 per file, oldest deleted |
| Integrity | **Yes** | blake3 per revision; `restore` refuses a snapshot whose hash no longer matches; `x-content-sha256` on transfer |
| Restore | **Yes** (Windows) | `ops::restore` writes a chosen revision back through the same atomic path; UI: History → Restore |
| Failure recovery | **Yes** | Startup recovery completes provably-applied ops, preserves ambiguous bytes, quarantines a corrupt DB |
| Encryption | **Partial, and must not be overstated** | Only the **host identity key** is sealed with DPAPI. **Document snapshots are plaintext on the host disk**, protected by OS file permissions, not by app-level encryption |
| Migration | **Yes** | Versioned migrations, proven by `a_legacy_database_upgrades_without_losing_rows`, `migrating_twice_is_a_no_op` |

### 5.2 What Android lacks

- No revision-history surface and no request path for `/v1/file/{id}/versions` (the endpoint does not exist).
- No off-device backup: the PC is the only copy, so a lost PC loses the workspace (the phone holds only
  cached copies it may evict).

### 5.3 Design constraints any implementation must satisfy

1. **A history screen may only promise what the protocol can deliver.** Today that means either adding a
   `GET /v1/file/:id/versions` + `POST /v1/ops {kind:"restore"}` pair, or not shipping the screen.
2. **Restore is a write**, so it must travel through the op ledger (id, base_rev, hash, idempotency) and
   respect View-only shares and pause state — otherwise it bypasses the product's central guarantee.
3. **Retention is a host policy** (20 revisions). A phone UI must display what the host reports, never its
   own counter.
4. **Encryption**: either snapshots get sealed at rest (a new failure mode: an unreadable snapshot must be
   detected and reported, not silently dropped), or the documents must stop implying encryption they do
   not have. The current wording must not change before the mechanism does.
5. **Backup** needs a destination and an integrity check (`sha256` per object, verified on restore) and a
   restore drill that is tested, not a settings toggle.

**Recommendation:** ship the protocol pair (versions list + restore op) first, because it reuses the
existing ledger, retention and integrity checks and needs no new storage. Off-device backup is a larger
decision (destination, key management, restore drill) and should not be designed until the history path
is real.

---

## 6. Release verification

| Suite | Command | Result |
| --- | --- | --- |
| Rust host (all modules, single process) | `cargo test -- --test-threads=1` | 20 passed, **2 failed**, 2 ignored — the failures are cross-module interference through the process-wide DB |
| Rust host, per module | `cargo test protocol_tests` / `integration_journey` | 4/4 and 2/2 passed |
| Rust host, release build | `cargo build --release --features custom-protocol` | `Finished` in 3m 24s |
| Front end types | `npx tsc --noEmit` | 0 errors |
| Front end tests | `npx vitest run` | 25/25 passed (5 consecutive green runs; one earlier run showed 2 failures that did not reproduce) |
| Front end build | `VITE_FIXTURES=1 npm run build` | built, 281 KB / 87 KB gzip |
| Accessibility (renderer) | `scripts/a11y_probe.mjs` | 0 unnamed, 0 contrast, 0 undersized, no overflow at 640 |
| Android build | `gradlew assembleDebug --offline` | success |
| Android tests | `gradlew testDebugUnitTest --offline` | 134/134 |
| Packaged app | §1 | 10 pass, 2 not tested |

### Release blocker status (unchanged)

| Blocker | Status |
| --- | --- |
| Off-device recovery | **Open** — single copy on the PC |
| Code signing / MSI | **Open** — no certificate, no installer built |
| Independent review | **Open** |
| Android runtime verification | **Blocked** — no device, no emulator |
| Upgrade path | DB migrations tested; **MSI upgrade not tested** |

**Verdict: not release-ready.** The Windows application is now verified end-to-end for its critical
workflow (open → edit → save → history → restart). Android is verified only as far as compilation,
JVM logic and protocol contract allow.

---

## 7. Verified vs assumed

**Verified by execution (this pass):** packaged launch, routes, browsing, open/edit/save, history rows,
activity, restart recovery, TLS pairing, byte-exact transfer with hashes, conflict preservation,
oversize refusal, dropped-client resilience, CLS per-route numbers, 134 Android JVM tests, builds.

**Assumed, not verified:** Android UI at any font scale; Android offline→online runtime behaviour; PQ
handshake on the phone; tray/background behaviour; MSI install/upgrade; the 62 px and 17 px residual
shifts being harmless; that `cargo test` interference is only harness ordering (not product state).

---

## 8. Limitations of this report

- The Android client is simulated by its protocol contract, never executed.
- The packaged app was driven through CDP, not a human; hover-only affordances and tray menus were not used.
- Screenshots are evidence of what was on screen at that instant, not of interaction quality.
- The two failure-injection suites are `#[ignore]`d by design (they own the process-wide database); they
  were not run in this pass beyond their module-scoped invocation.
- One vitest run failed twice and then passed five times; no cause was found and it is recorded rather
  than explained away.

---

## 9. Changes made by this pass

### 9.1 New verification code
- `apps/windows/src-tauri/src/integration_journey.rs` — real-socket TLS journeys (2 tests).
- `scripts/cls_trace.mjs` — DOM sampling that attributes a shift to a cause.
- `scripts/packaged_probe.mjs` — packaged-window route/probe/screenshot/restart check.
- `scripts/packaged_edit_journey.mjs` — packaged open/type/Ctrl+S/verify-bytes journey.
- `scripts/shift_probe.mjs` — gained `SHIFT_PROFILE_DIR` so a warm run is measurable.

### 9.2 Product change (one, verified)
- `apps/windows/src/components.tsx`: remembered row counts now persist in `localStorage` (a `Map` died
  with the reload that caused the shift).
- `apps/windows/src/views/Browse.tsx`: the roots-loading skeleton now carries `countKey="files"`.

Measured effect: desktop/files **0.0080 → 0.0014** on repeat visits. Cold first visit unchanged.

### 9.3 Evidence commands
```
cargo test integration_journey -- --test-threads=1
node scripts/shift_probe.mjs http://127.0.0.1:4173 <label>     # SHIFT_PROFILE_DIR=… for warm
node scripts/cls_trace.mjs 'http://127.0.0.1:4173/#/browse' 1440
node scripts/packaged_probe.mjs 9334 out/packaged/restart
node scripts/packaged_edit_journey.mjs 9334 <workspace> notes/field-notes.md
python -c "import sqlite3;c=sqlite3.connect('out/packaged/data/docworkspace.db');print(c.execute('select rev,size from files').fetchall())"
```

### 9.4 Cleanup performed
Five `journey-*` root rows and their directories, created in `%APPDATA%\DocWorkspace` by the first
(differently ordered) test run, were deleted; the real workspace was left with its single original root.

---

## 10. Ordered next steps

1. **Android runtime** — the single highest-value unblock: enable "Install via USB" on the phone, or
   install one system image (`sdkmanager "system-images;android-34;google_apis;x86_64"`). Every Android
   claim in §4 and §5 stays provisional until one of those exists.
2. **History protocol pair** (versions list + restore op) — reuses the ledger and integrity checks; makes
   the phone history surface honest.
3. **First-visit CLS decision** — move the footnote out of the list's flow, or accept one reflow per new
   list; measure again either way.
4. **MSI + signing** — build the installer, install over an existing version, confirm data survives.
5. **Fix the Rust suite's shared database** so one command can prove the whole host without per-module
   invocation.
