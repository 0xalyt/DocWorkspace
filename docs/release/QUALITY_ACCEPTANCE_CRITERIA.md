# DocWorkspace — Quality Acceptance Criteria

**Date:** 4 December 2026
**Purpose:** define, in checkable terms, when a phase is done and when a release may ship. Every criterion names the evidence that satisfies it, so "verified" means a captured output rather than an opinion.

---

## 1. Rules of evidence

1. A criterion is met only when its **evidence artefact** exists: a command output, a screenshot from a real device, a log file, or a test that fails when the behaviour regresses.
2. "It compiles" is not evidence of behaviour. "It is unit-tested" is not evidence of rendering.
3. Any claim in a report must cite either a run or a file path and line. Where neither exists, the report says **unverified** in the same sentence.
4. A criterion whose evidence requires hardware that is unavailable is **blocked**, not passed. Blocked items are listed in the release record with the reason.
5. No phase closes with a vacuous test (skipped, ignored, or asserting nothing).

---

## 2. Release gates

A build may be given to a user when all applicable gates below pass. Gates are cumulative: v1.1 must satisfy the v1.0 gates too.

### G0 — Repository and secrets (blocks all builds)

| # | Criterion | Evidence |
|---|---|---|
| G0.1 | `git log` exists; every source file is tracked | `git log --oneline` |
| G0.2 | No `*.jks`, `*.keystore`, `keystore.properties`, `local.properties`, `*.db`, `*.log` tracked | `git ls-files` filtered |
| G0.3 | No scratch scripts, `*.broken`, `*.new`, `__pycache__`, `recovered/`, `fns/` in the tree | repo listing |
| G0.4 | Secret scan passes (private keys, tokens, passwords) | CI step output |
| G0.5 | Release signing reads from environment; build fails without it | two build runs |

### G1 — Automated checks (blocks all builds)

| # | Criterion | Threshold | Evidence |
|---|---|---|---|
| G1.1 | Host tests | all pass, 0 ignored in the default suite | `cargo test --release` |
| G1.2 | Failure-injection tests | run in the default suite, isolated per test | `cargo test` output |
| G1.3 | Typecheck | exit 0 | `npm run typecheck` |
| G1.4 | Frontend tests | all pass | `npx vitest run` |
| G1.5 | Production build | exit 0, no chunk > 300 kB gzip | build output |
| G1.6 | Android unit tests | all pass | `gradlew testDebugUnitTest` |
| G1.7 | Android instrumentation smoke | launch, pair, open, edit, save, kill, relaunch | on-device run |
| G1.8 | Room migration tests | every migration from the shipped version | test report |
| G1.9 | Dependency audit | no high/critical CVE | `cargo audit`, `npm audit`, OSV |
| G1.10 | Dead code | zero compiler warnings in release | `cargo build --release` |

### G2 — Host performance and correctness

| # | Criterion | Threshold | Evidence |
|---|---|---|---|
| G2.1 | Cold scan, 1,500 files | < 5 s | `perf_host_baseline` |
| G2.2 | **Warm scan, unchanged tree** | **< 100 ms and zero content reads** | probe + `warm_hash_calls == 0` |
| G2.3 | `list_dir`, 1,500 entries | median < 25 ms, p95 < 40 ms | probe |
| G2.4 | Save during a concurrent scan | p95 < 1 s, no failures | new concurrency test |
| G2.5 | `workspace_stats` with 1,200 backups | < 10 ms median | probe |
| G2.6 | No filesystem call while the DB connection is held | guard test asserts | test-only panic flag |
| G2.7 | One version policy: same inputs ⇒ same rows on every path | table-driven test | test report |

### G3 — Sync correctness

| # | Criterion | Evidence |
|---|---|---|
| G3.1 | An op applied twice yields one write | E2E replay |
| G3.2 | A stale write is refused and both versions survive | E2E |
| G3.3 | A kill during apply resolves on next start | failure-injection test |
| G3.4 | A kill during a phone draft loses nothing typed ≥ 500 ms earlier | on-device test |
| G3.5 | 1,000 cached documents with no changes ⇒ 1 request | instrumented count |
| G3.6 | A PC rename in a kept share ⇒ no duplicate download | mirror test + on-device |
| G3.7 | Every skipped file has a reason visible in the UI | screenshot + list |
| G3.8 | Offline edits replay after reconnect, with a count | on-device |

### G4 — Availability and lifecycle

| # | Criterion | Evidence |
|---|---|---|
| G4.1 | Closing the window leaves the host serving | phone opens a document after close |
| G4.2 | Tray state reflects Live / Away / Needs you | screenshot |
| G4.3 | Explicit Quit stops the host and the phone says so | phone copy + tray |
| G4.4 | Second launch focuses the first; no port conflict | two launches |
| G4.5 | Autostart survives reboot when enabled | reboot |
| G4.6 | Resume from sleep re-binds and re-advertises | sleep/resume |
| G4.7 | Router/address change ⇒ reconnect < 10 s, no re-pair | manual test |
| G4.8 | Bounded restart after a port failure; the phone is told why | fault injection |

### G5 — Interface quality

| # | Criterion | Threshold | Evidence |
|---|---|---|---|
| G5.1 | Contrast, measured in the rendered UI, both themes | body ≥ 4.5:1, non-text ≥ 3:1 | automated scan output |
| G5.2 | 200 % text, Windows and Android | no clipping, no loss of function | screenshots at 200 % |
| G5.3 | Keyboard only (Windows) | every action reachable, focus visible, order logical | recorded traversal |
| G5.4 | TalkBack (Android) | every control named, states announced | recorded traversal |
| G5.5 | Windows High Contrast | borders and focus visible | screenshot |
| G5.6 | 320 dp Android, 720 px Windows | no horizontal scroll, no overlap | screenshots |
| G5.7 | Reduced motion | no transitions, nothing hidden | settings run |
| G5.8 | No layout shift when a list crosses the fold | recorded interaction |
| G5.9 | One primary action per view | design review against the screen inventory |
| G5.10 | Vocabulary parity: Live/Away/Needs you, five save states, the Computer, the Phone, Share | grep both codebases + screenshots |
| G5.11 | No metadata text below 12.5 px | CSS/Compose audit |
| G5.12 | Empty, loading, error and offline states exist on every screen | inventory cross-check |

### G6 — Security

| # | Criterion | Evidence |
|---|---|---|
| G6.1 | CSP enforced; injected script does not execute | packaged window + devtools |
| G6.2 | `/v1/health` returns `{ok, proto_version, pin}` only | wire test |
| G6.3 | Per-source pairing limits; third party cannot deny pairing | two-source test |
| G6.4 | Per-device authenticated rate limit | load test |
| G6.5 | Hybrid group negotiated when offered; classical fallback connects | `openssl s_client` twice |
| G6.6 | Pin rotation accepts the previous pin until expiry | protocol test |
| G6.7 | Revocation effective immediately and after restart | E2E |
| G6.8 | Diagnostics bundle contains no document names by default | inspect export |
| G6.9 | At-rest decision implemented and documented | design + test |

### G7 — Distribution and commercial

| # | Criterion | Evidence |
|---|---|---|
| G7.1 | MSI and EXE Authenticode-signed and timestamped | `signtool verify /pa` |
| G7.2 | AAB signed via Play App Signing; `targetSdk 36` | `apkanalyzer manifest target-sdk` |
| G7.3 | Update path from the previous release, both platforms | staged update test |
| G7.4 | Version string visible in both apps | screenshot |
| G7.5 | `versionCode`/`versionName`/MSI version agree | artifact inspection |
| G7.6 | EULA, privacy policy, licence validation work offline | air-gapped run |
| G7.7 | Store listing screenshots captured on a real device | assets |
| G7.8 | Clean machine installs and pairs unaided | fresh VM + fresh phone |

---

## 3. Phase exit criteria

| Phase | Exit (all must hold) |
|---|---|
| **P0 Ground** | G0 complete; CI runs G1.1–G1.6 on every push |
| **P1 Correctness** | G1.8, G3.4, G2.4, G2.6, G2.7, G7.2 (`targetSdk`); corrupt-DB notice visible; save-state vocabulary defined |
| **P2 Availability** | G4.1–G4.8; onboarding copy state-aware; "Away" distinguishes closed app from no network |
| **P3 Organise** | Rename/move/delete/restore from the phone; G3.6, G3.7; one offline model; conflict screen explains |
| **P4 Scale** | G2.2, G3.5, G4.8; chunked transfer above 64 MiB; visible sync job |
| **P5 Interface** | G5.1–G5.12; tokens generated; monoliths split; motion catalogue implemented |
| **P6 Security** | G6.1–G6.9; typed error codes everywhere; log file + export |
| **P7 Commercial** | G7.1–G7.8; support path live; launch run on clean machines |

---

## 4. Definition of done for any user-visible change

A change is not done until all of the following are true:

1. It works in the **packaged** app (or on a **device**), not only in dev or jsdom.
2. It has an **empty, loading, error and offline** state designed, and each is reachable by a test or a documented manual step.
3. It is **keyboard operable** and **named** for assistive technology.
4. It uses **tokens**, not literals.
5. Its copy is **one sentence, in the user's terms**, with the next action if any.
6. It is **announced** if it changes state asynchronously.
7. It has a **regression test** at the cheapest layer that can catch its failure.
8. It appears in `SCREEN_AND_INTERACTION_INVENTORY.md` if it is a new surface.

---

## 5. Measurement methods (so numbers are comparable)

| Metric | Method | Where |
|---|---|---|
| Scan cost | `perf_host_baseline`, release build, same tree, 3 runs, report median | host |
| Content reads during a scan | test-only counter around the hasher | host test |
| Save latency under scan | loop of 50 saves against a running scan | host test |
| Sync requests | counting interceptor in the fake host | Android unit test |
| Cold start | `performance.now()` to first interactive frame; 5 runs | both |
| Paint of a 200k-character document | input latency to paint, 5 runs | both |
| Interaction latency | pointer-down to visual change | both |
| Contrast | automated scan of the rendered tree, both themes | both |
| Bundle size | gzip per chunk | Windows |
| APK size | release AAB/APK | Android |
| Memory | peak RSS during a 1,000-file mirror | Android |
| Battery | 8-hour idle drain with background sync on | Android |

Budgets, once baselines exist (v1.1): warm scan < 100 ms; cold start < 1.5 s (Windows) / < 800 ms (Android); sync of 1,000 unchanged documents < 1 s; tap-to-painted < 100 ms.

---

## 6. Device and environment matrix

| Environment | Why | Phase |
|---|---|---|
| Windows 11, 125 % and 200 % scaling, dark and light | The primary host | every release |
| Windows 10 (Mica fallback path) | The solid-colour fallback must not be broken | every release |
| Windows High Contrast theme | G5.5 | every release |
| Android 11, low-end device | The most constrained supported client | every release |
| Android 16, current device | Play target level behaviours | every release |
| Android at 320 dp and 200 % font | G5.2, G5.6 | every release |
| Android tablet / foldable (rail + two-pane) | R-608 | every release |
| Air-gapped network (no internet) | Local-first claim | each major |
| 1,000-document library, 20 GB share | Scale gates | each major |
| Fresh VM with no SDKs installed | G7.8 | each major |

---

## 7. Sign-off record (template)

| Gate | Result | Evidence path | Date | Blocked reason if any |
|---|---|---|---|---|
| G0 | | | | |
| G1 | | | | |
| G2 | | | | |
| G3 | | | | |
| G4 | | | | |
| G5 | | | | |
| G6 | | | | |
| G7 | | | | |

**Release rule:** no gate may be signed off with an empty evidence path. A gate that could not be run is recorded as **blocked** with the reason, and the release note states it plainly. "Untested" is an acceptable phrase in a release note; "working" is not, when it was not tested.
