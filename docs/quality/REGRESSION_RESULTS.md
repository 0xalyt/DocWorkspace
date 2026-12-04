# DocWorkspace — Phase 8 regression results

Date: 2026-12-01.

## Final check matrix

| Check | Command | Result |
|---|---|---|
| Rust format | `cargo fmt --check` | **pass**, exit 0 |
| Rust unit/API/DB/recovery tests | `cargo test --lib` | **11 passed, 0 failed, 1 ignored** (the ignored item is the wall-clock performance probe) |
| Rust release build | `cargo build --release` | **pass**, exit 0 |
| Windows typecheck | `npx tsc --noEmit` | **pass**, exit 0 |
| Windows unit/component tests | `npx vitest run` | **25 passed, 0 failed** (5 files) |
| Windows production build | `npm run build` | **pass**, 51 modules; initial JS 254.21 kB (80.01 kB gzip) |
| Windows live host E2E | `python _e2e_host.py` | **57/57 checks passed** |
| Android compile + unit tests | `:app:assembleDebug :app:testDebugUnitTest` | **123 passed, 0 failed, 0 errors** |
| Android debug APK | `:app:assembleDebug` | **BUILD SUCCESSFUL** |

These are execution results. Compilation alone is not treated as behavioural
assurance; the sections below say what was actually driven.

## Test-count changes

| Suite | Before Phase 8 | After | Explanation |
|---|---|---|---|
| Rust | 11 passed | **11 passed + 1 ignored** | New `perf_host_baseline` is intentionally ignored in normal runs |
| Windows Vitest | 24 tests; 23 passed, 1 timed out | **25 passed** | Added `textStats` coverage; the Browse test now passes in 1.05 s |
| Android JVM | 119 passed | **123 passed** | Two Room/Repository tests and two WorkManager request tests added |
| Host E2E | 51 checks (Phase 7) | **57 checks** | Current run includes the Phase 8 release build |

### The previous Vitest timeout

At the start of Phase 8, `browse.test.tsx > selects with Ctrl-click and opens the
rename dialog` timed out at 5,000 ms while the rest passed. It is not a product
assertion failure: the same test completes in 1.05 s in the final suite, and the
whole file takes 1.8 s. Vitest now has a 15 s per-test ceiling (the assertion is
unchanged) so a cold jsdom worker cannot fail the suite spuriously. No assertion
was removed, skipped or weakened.

## What changed and what was re-checked

| Change | Regression evidence |
|---|---|
| `workspace_stats` one SQL statement, no backup walk | Rust tests pass; performance probe asserts `backups_bytes ≥ 1.2 MB` and medians 10.69 ms; Settings still consumes the same fields |
| `list_dir` one query per folder | Rust tests pass; performance probe asserts >1,000 entries and every file id resolves; Browse tests and live E2E tree checks pass |
| App poll 6 s → 15 s, hidden skipped | `tsc` and 25 UI tests pass; no test depended on 6 s |
| Lazy view chunks | `tsc`, 25 tests and production build pass; Files/folder/document flows re-driven in headless production fixture |
| Deferred editor counts + `textStats` | New unit test covers empty, whitespace, tabs and newlines; editor A/B render and input executed |
| `content-visibility` on rows | Browse tests and rendered Files/Projects flows pass |
| Filter count live region | Rendered AX audit; no unnamed controls |
| Android `statesFor` batch | Room test compares batch and single-file states; 4 data statements for 40 files; all 123 tests pass |
| Android `pullChanges` guard sets | Compiles; 123 tests pass. No live sync was run, so only structure is verified |
| Android pinned queries | Room test asserts count and list; Home/Browse compile |
| Android progress throttling | Compiles; no device run. The 2% quantisation may make the bar visibly stepped |
| Android home reload delay | Compiles; 123 tests pass. Adds up to 120 ms before a reloaded Home |
| Android live region/headings | Compiles; TalkBack not run |

## Functional checks actually driven

### Windows host (real release binary)

- Fresh temp data → first launch created schema and listened.
- Health over TLS 1.3 and TLS 1.2 with the same certificate and identity.
- Pin/fingerprint match; unauthenticated roots `401`; wrong code `400`; valid
  pairing; single-use code; unknown token `401`.
- Roots/tree/unicode/empty/nested/traversal.
- Meta, hash-verified download and byte-identical body.
- Push wrote the real file, revision incremented, replay idempotent.
- Stale write produced a conflict without overwriting host content; phone bytes
  preserved in a separate conflict file.
- External modification returned `409`.
- Folder/file create, duplicate name rejection, op-id recovery.
- Second root appears without restart.
- Revocation survives restart; content is denied; health remains up.

### Windows renderer (headless production fixture)

- Files navigation, Projects folder, document open.
- 200,000-character input through a controlled textarea.
- Unsaved-changes dialog opens, traps focus, closes with Escape and restores
  focus.
- Files screen accessibility tree, target sizes, contrast, reduced motion and
  640-pixel reflow.
- No native Tauri window was opened.

### Android

- 123 JVM tests, including the new real in-memory Room test and WorkManager
  request-builder tests.
- No Activity, Compose UI, real WorkManager execution, network or Keystore run.

## Database and data safety

- **No schema migration** was added; Room stays at version 4 and the host schema
  is unchanged. New Android DAO methods are read-only (`pinned`, `pinnedCount`);
  bulk state uses existing tables.
- The Room test uses a separate in-memory database and does not touch a device
  database.
- The host E2E uses `%TEMP%\dw-e2e-data` and `%TEMP%\dw-e2e-docs`, not the user’s
  real DocWorkspace data.
- `workspace_stats.backups_bytes` now reports recorded version sizes, not a
  recursive disk walk. This is a semantic change: orphaned files under
  `backups/` are no longer included. Settings' storage bar may under-report
  actual disk use. No data is deleted.

## Logs and warnings reviewed

| Source | Finding |
|---|---|
| Rust release build | One pre-existing dead-code warning: `server::roots_body` is unused. No new warnings from the changed paths. |
| Rust tests | All pass; the ignored probe prints JSON only when explicitly run. |
| Windows build | No Vite warnings; six JS chunks emitted as expected. |
| Vitest | No unhandled errors or act warnings in the final run. |
| Android Gradle | Build successful; no new Kotlin warnings shown in the final tail. |
| Host E2E | All 57 checks passed; no retries or unexpected statuses. |
| Node probe scripts | Chrome DevTools exits cleanly; temp profiles removed in the scripts’ `finally` blocks. |
| Python 5203 attempt | Bind failed because another local listener already used the port; switched to 5211. No project impact, recorded here for honesty. |

## Existing functionality preserved

- Host authorization, pairing lockout, TLS 1.2/1.3, device tokens and revocation
  still pass the live suite.
- Browse selection, rename dialog, delete confirmation and type filtering still
  pass the 25 UI tests.
- Android capability policy, conflict naming, state resolution, editor tools,
  home summary, navigation, onboarding, storage policy and sync outcomes/retries
  still pass their 119 pre-existing tests.
- Bundle startup still renders Overview; lazy views render on demand.
- No dependency was removed; Windows dependencies are unchanged. Android gained
  test-only Robolectric and AndroidX Test dependencies.

## Known regressions and risks introduced by this phase

1. **First Files navigation now waits for a chunk.** 378 ms in the production
   fixture run, versus no chunk load before. Startup payload is 27.5% smaller;
   the trade is a first-use delay.
2. **Backup storage figure is logical, not physical.** See above.
3. **Stats are at most 15 s stale** while visible, and do not update while
   hidden until the window is shown again.
4. **Home can take 120 ms longer to refresh** after a burst of sync state
   changes; this is intentional coalescing.
5. **Download progress is coarser** (2% steps), so the bar may jump.
6. **Live-region status may be verbose** with TalkBack; unverified.
7. **Test-only build changes**: Android's `includeAndroidResources` is enabled
   and Robolectric plus `work-testing` were added. This increases test setup
   time (the first run downloaded the Robolectric runtime and took ~6 minutes;
   later runs are seconds). No production dependency changed.

## Remaining verification debt

- No Android device/emulator: no instrumentation, Compose UI, real WorkManager
  execution, process-death, network-change, storage-full, Keystore or battery test.
- No native Windows window/MSI run this phase: no WebView2 startup, OS text
  scaling or Narrator test.
- No two-device concurrent edit; only a simulated stale revision against one
  client.
- No failure injection during an actual disk write or host shutdown.
- No automated accessibility regression gate.
- No CVE/dependency audit for the new test dependencies (test scope only).