# DocWorkspace — Phase 8 performance report

Date: 2026-12-01. Scope: Windows host and renderer, Android data paths, and the
repeatable probes added for this phase. Measurements are from this computer;
they are not a substitute for a profiled release build on target hardware.

## What was measured, and how

| Area | Method | Reproducible command |
|---|---|---|
| Windows renderer startup | Headless Chrome (installed Chromium), 1280×900, DPR 1, fresh profile, cache disabled for cold; same profile reloaded for warm | `node scripts/perf_probe.mjs http://127.0.0.1:4173/ after --warm` |
| Renderer navigation/typing | Same headless browser against a production build with dev fixtures; DOM click, folder open, document open, then a 200,000-character controlled textarea update. Build the fixture bundle with `VITE_FIXTURES=1 npx vite build --outDir dist-fixtures` and serve it as a static directory. | `node scripts/flow_probe.mjs http://127.0.0.1:5202/ after` |
| Host database/filesystem | Ignored Rust probe: 1,501 files, 1,200 revision rows and backup files, 30 folder listings, 20 stats calls, 50 recent-file and recent-op calls | `cargo test --lib perf_host_baseline -- --ignored --nocapture` |
| Android folder state | In-memory Room + real DAO/Repository, query callback counts; 40 files | `:app:testDebugUnitTest --tests com.docworkspace.app.RepositoryStatesTest` |
| Android runtime | **Not measured.** No phone, emulator or `adb` on this machine. | — |
| Native Tauri window | **Not measured.** The rebuilt window/MSI was not opened; browser measurements do not include WebView2/Tauri startup. | — |
| Battery / process CPU / GPU | **Not measured.** No battery telemetry, per-process profiler or GPU trace was available. | — |

The renderer numbers are main-thread timings from the browser. They exclude the
Tauri shell, WebView2 initialization, DPAPI work and the host’s first scan.

## Baseline before changes

The production frontend before Phase 8 changes:

| Metric | Baseline |
|---|---|
| Initial JS | 350.63 kB (105.73 kB gzip) |
| CSS | 61.76 kB (12.68 kB gzip) |
| Modules / `dist` | 50 / 453 kB |
| Cold DOMContentLoaded (single run) | 151 ms |
| Cold first contentful paint (single run) | 296 ms |
| Renderer task duration (single run) | 198 ms |
| JS heap used after shell | 1.97 MB |

Fixture interaction baseline on the Vite dev server (not comparable to a
production build, recorded because it was the only pre-change interaction run):

| Interaction | Baseline |
|---|---|
| Files navigation | 119 ms |
| Open Projects folder | 56 ms |
| Open a document | 68 ms |
| 200k-character input dispatch | 8.5 ms |
| 200k-character input to paint | 76.8 ms |
| Long tasks during the flow | 73, 58, 53 ms |

Host baseline (`perf_host_baseline`, 1,501 files, 1,200 backup files):

| Path | Median | p95 |
|---|---|---|
| `list_dir` root (1,501 entries) | **107.51 ms** | **148.30 ms** |
| `workspace_stats` with 1,200 revisions | **420.92 ms** | **526.01 ms** |
| `recent_files(6)` | 4.43 ms | 6.73 ms |
| `recent_ops` | 0.14 ms | 0.22 ms |
| Cold `scan_roots` | 7,459.65 ms | — |
| Warm `scan_roots` (no changes) | 2,439.81 ms | — |
| Read 1 MB | 2.02 ms | — |
| BLAKE3 1 MB | 4.30 ms | — |

At the time, the App polled `hostInfo`, `workspace_stats` and `listDevices`
every 6 seconds. `workspace_stats` walked the entire backup tree on every poll,
so the 420.92 ms figure was paid about ten times a minute even while the window
was idle.

## Changes made

### Windows host

1. `workspace_stats` now executes one SQL statement and derives revision bytes
   from the sizes recorded on version rows. It no longer walks the backup
   directory. The value is a logical size of recorded revisions; orphaned files
   in `backups/` are not counted (see remaining issues).
2. `list_dir` loads the indexed rows for the whole displayed folder in one
   query and resolves each filesystem entry from a hash map. It previously ran
   one SQLite query per file.
3. `App` polls every 15 seconds instead of 6, skips the poll while the document
   is hidden, and refreshes immediately when the window becomes visible.

### Windows renderer

4. Overview stays in the initial bundle; Browse, Editor, Devices, Activity and
   Settings are lazy chunks behind one Suspense boundary.
5. Editor word/line counts use `useDeferredValue` and an allocation-free
   single pass (`textStats`) instead of splitting a 200k-character string on
   every keystroke.
6. Document rows use `content-visibility: auto` with an intrinsic size, so a
   very long folder does not lay out and paint every row.
7. The filtered-result count is a polite live region. The search field already
   has a visually hidden label inside its `<label>`; the AX tree confirms a name.

### Android

8. `Repository.statesFor` resolves a whole folder in four data queries
   (cache, drafts, active outbox, open conflicts) instead of four queries per
   file; `syncPaused()` is read once.
9. `SyncEngine.pullChanges` reads the draft, active-outbox and conflict sets once
   instead of three queries per cached document.
10. Home uses the same batch state path and a pinned-count query; Browse’s
    offline list uses a pinned-entry query. Neither calls `storageStats()` just
    to filter pinned rows.
11. Download progress updates are quantised to 2% steps (at most 50 state
    writes per download) instead of one per 64 KiB chunk.
12. Filtering/sorting is `remember`ed on folder, query, type and sort. Home
    reloads wait 120 ms so a burst of connection/sync state changes coalesces.
13. Status cards are polite live regions; section labels carry heading
    semantics.

## Results after changes

### Bundle and renderer startup

| Metric | Baseline | After | Change |
|---|---|---|---|
| Initial JS | 350.63 kB | **254.21 kB** | **−27.5%** |
| Initial JS gzip | 105.73 kB | **80.01 kB** | **−24.3%** |
| Initial JS transfer | 106,028 B | **80,312 B** | **−24.3%** |
| CSS | 61.76 kB | 61.88 kB | +0.2% |
| Code-split chunks | 1 JS | 6 JS (Browse 34.23, Devices 28.49, Settings 20.04, Activity 8.92, Editor 7.07) | — |
| `dist` directory | 453 kB | 465 kB | +2.6% (chunk overhead) |

Controlled startup A/B, three fresh profiles each, same machine and port type.
The eager build (`dist-startup-baseline`, 351.06 kB) is the pre-change import
shape; the lazy build is the current `dist` (254.21 kB).

| Run set | Cold DCL median | Cold FCP median | Warm DCL median | Warm FCP median |
|---|---|---|---|---|
| Eager (baseline shape) | 55 ms (28–1,977) | 160 ms (52–2,080) | 18 ms (14–32) | 44 ms (32–80) |
| Lazy (after) | 54 ms (38–106) | 72 ms (60–124) | 36 ms (22–40) | 64 ms (48–80) |

The payload reduction is real and repeatable. **The startup latency result is
not**: one baseline run was an extreme outlier, DCL medians are unchanged, and
warm runs were slower after the change. This report therefore claims the bundle
reduction and does **not** claim a startup-time improvement. A native Tauri
startup measurement is still required.

### Renderer interaction (production fixture)

Values are single runs on the production-shaped fixture build. They are
absolute observations, not a before/after pair with the dev-server baseline.

| Interaction | After |
|---|---|
| First Files navigation (loads Browse chunk) | 378 ms |
| Open Projects folder | 10 ms |
| Open a document | 336 ms |
| 200k-character input dispatch | 2.2 ms median |
| 200k-character keystroke dispatch | 1.9 ms median |
| 200k-character input to paint | 43.5 ms median |
| Long tasks | one 74 ms task |

First navigation includes a 34.23 kB lazy chunk request over the local static
server; subsequent folder/document work does not re-download code. The 336 ms
document open includes the fixture API promise and the first editor render.

### Editor A/B (same production fixture, only counting changed)

Three runs each, 200,000-character document, native setter plus `input` event:

| Metric | Split-on-every-keystroke | Deferred single pass | Change |
|---|---|---|---|
| Input dispatch (median) | 4.3 ms | **2.2 ms** | **−49%** |
| Subsequent keystroke (median) | 2.2 ms | **1.9 ms** | **−14%** |
| Input to paint (median) | 44.9 ms | 43.5 ms | −3% |

The JavaScript cost of counting halved, but the frame is dominated by textarea
layout/paint, which the counting change does not address. The editor is not
“instant” for a 200k document merely because this optimization landed.

### Host paths after changes

| Path | Baseline median / p95 | After median / p95 | Change |
|---|---|---|---|
| `list_dir` root (1,501 entries) | 107.51 / 148.30 ms | **40.02 / 56.42 ms** | **−62.8% / −62.0%** |
| `workspace_stats` (1,200 revisions) | 420.92 / 526.01 ms | **10.69 / 18.61 ms** | **−97.5% / −96.5%** |
| Cold `scan_roots` | 7,459.65 ms | 5,235.37 ms | not claimed; scan code unchanged |
| Warm `scan_roots` | 2,439.81 ms | 2,394.62 ms | unchanged (within noise) |
| `recent_files(6)` | 4.43 ms | 3.09 ms | noise |
| Read 1 MB / BLAKE3 1 MB | 2.02 / 4.30 ms | 1.17 / 3.81 ms | noise |

Host work spent on stats polling falls from roughly
`10 × 420.92 ms ≈ 4.2 s` per visible minute to
`4 × 10.69 ms ≈ 0.04 s` per visible minute, a ~98.9% reduction in that one
recurring path. A hidden window now performs no polls. This is measured
execution time, not total process CPU.

### Android data paths

Measured by `RepositoryStatesTest` against real Room and real DAOs:

- 40 files: **4 data statements** (cache, drafts, outbox, conflicts) plus three
  Room internal invalidation/transaction callbacks, constant with file count.
  The previous shape was 4 statements × 40 files = 160, plus a preferences read
  per file.
- `statesFor` agrees with `stateFor` for normal, drafted, queued and conflicted
  documents.
- Pinned count/list return only pinned rows; no directory-size scan.

Not measured because there is no device: recomposition counts, frame times,
jank during sync, memory, CPU, battery, WorkManager execution, and progress
update cost. The changes are structural and test-backed, not device-verified.

## Memory

| Point | Baseline | After |
|---|---|---|
| Renderer JS heap, Overview shell | 1.97 MB | 2.17 MB |
| Renderer JS heap, editor fixture | not recorded | 2.63–3.83 MB across runs |

No memory improvement is claimed; the differences are within run-to-run
variation. Android process memory was not measured.

## Requested metrics that were not measured

| Requested metric | Status |
|---|---|
| Native cold/warm startup | Not measured. Browser shell only; Tauri/WebView2 and first host scan are absent. |
| First meaningful screen with real data | Only the shell/FCP was measured. The production preview has no host, so host-driven Home data is absent. |
| Local save latency | Not measured through the UI. The host E2E confirms the write contract and disk result, not end-to-end click-to-saved time. |
| Synchronization latency | Not measured over Wi-Fi/LAN. `_e2e_host.py` exercises correctness only. |
| Android startup, navigation, editor, save, sync | Not measured; no device/emulator/adb. |
| Battery consumption | Not measured on either platform. |
| Process CPU / GPU | Not measured. The renderer’s CDP `TaskDuration` is the only CPU-adjacent number. |
| Memory beyond JS heap | Not measured. No native/Android process memory or leak trace. |

The absence of these numbers is intentional, not an implied pass.

## Remaining performance issues

1. **Native startup is unmeasured.** Tauri/WebView2 startup, first host scan and
   window paint are not in any number here.
2. **First Files navigation pays for a lazy chunk.** 378 ms in the fixture run,
   including the 34.23 kB Browse chunk. Preloading on hover/idle could remove
   the stall; not implemented.
3. **Long folders still reconcile every row in React.** `content-visibility`
   reduces layout/paint, not element creation. A 2,000-row folder was not
   driven; virtualization remains the next step if a real folder janks.
4. **Large-document paint is still ~44 ms.** Counting is cheaper, but the
   controlled textarea paints the whole document. A windowed editor or a
   plain-text-only mode would be needed for very large files.
5. **Sync pull is still one metadata request per cached document.** The three
   per-file database lookups were removed, but the HTTP loop in
   `pullChanges` remains O(cached documents). No batch metadata endpoint exists.
6. **Backup size is now logical, not on-disk.** `backups_bytes` sums recorded
   version sizes. Orphaned files under `backups/` are omitted. Settings' storage
   bar may under-report actual disk use after a crash or quarantine.
7. **Host scans are still expensive.** A cold scan of 1,501 small files took
   7.5 s in the baseline probe and 5.2 s in the after run, both far above the
   window; the scan path was not changed. The 60-second scan can still compete
   with browsing on large shares.
8. **No battery or CPU profile.** Android and Windows battery claims cannot be
   made from this data.