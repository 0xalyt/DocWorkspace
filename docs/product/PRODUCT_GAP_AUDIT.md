# DocWorkspace — Product Gap Audit

**Date:** 4 December 2026
**Supersedes:** the 3 December 2026 gap audit in this path.
**Method:** source inspection plus six executed check suites (see §1). Prior reports — including the 3 December Combined Change Report, `KNOWN_ISSUES.md`, `LAUNCH_READINESS_REPORT.md` and `INDEPENDENT_REVIEW_C/D` — were treated as claims to verify, never as proof.

---

## 1. What was executed on this date

| Check | Result |
|---|---|
| `cargo test --release` (host) | 11 passed, 0 failed, 2 ignored; 1 dead-code warning (`roots_body`) |
| `perf_host_baseline -- --ignored --test-threads=1` | passed (numbers in §6) |
| `npm run typecheck` | exit 0 |
| `npx vitest run` | **25 / 25 passed** |
| `npm run build` | exit 0 |
| `gradlew testDebugUnitTest --rerun` | BUILD SUCCESSFUL, **134 tests, 0 failures** |

No Android device run, no packaged-window run, no instrumentation, no accessibility tooling, no profiling beyond the project's own probe. Every status below reflects that boundary.

---

## 2. What changed since 3 December (and what did not)

| Claim on 3 December | Reality on 4 December | Verdict |
|---|---|---|
| "24/25 UI tests; context-menu Rename not found — P0" | **25/25 pass**, including the rename interaction | **Closed.** No action beyond keeping it green |
| "Android install blocked by MIUI" | Still no device run in this audit | **Unchanged** — the verification ceiling has not moved |
| "Failure injection has no automated gate" | Still `#[ignore]`, still must run alone | **Unchanged** |
| "Room migration unverified" | `exportSchema = false`, v5 — a migration test is still impossible to write | **Unchanged, and now release-blocking** (Play requirement forces an SDK upgrade in the same release as a schema change) |
| "Host is foreground-only" | `tauri.conf.json` still has no tray, autostart or updater | **Unchanged** |
| "No discovery" | No mDNS anywhere | **Unchanged** |
| "Keystore in tree" | Present, with `storePassword` and `keyPassword` in plaintext | **Unchanged — Critical** |
| Design uplift "verified by build + browser" | Consistent with source; phone visual quality still unobserved | **Unverified** |

New in this audit: the engineering findings of Independent Review D are folded in below (§7), because they change what "commercially launchable" means. A product that re-hashes every document every minute and fails saves while scanning is not a premium product regardless of its interface.

---

## 3. Status vocabulary

**1** Verified · **2** Built, unrun · **3** Partial · **4** Poor UX · **5** Missing · **6** Broken · **7** Limited by design · **8** Decision needed.

---

## 4. Gap table — product surface

| # | Requirement | Class | Evidence | Problem | Phase |
|---|---|---|---|---|---|
| G-01 | Host survives the window closing | 5 | `tauri.conf.json` has no tray/autostart | The product ends when the user closes a window | P2 |
| G-02 | Phone rediscovers a changed address | 5 | no mDNS | A router reboot forces re-pairing | P2 |
| G-03 | Rename / move / delete from the phone | 5 | `ops.rs` kinds | A filename typo needs a PC | P3 |
| G-04 | Room migration testable and tested | 6 | `exportSchema = false` | A crash loop on update is possible and undetectable today | P1 |
| G-05 | Play-publishable Android build | 6 | `targetSdk 34` vs required 36 | Cannot be submitted at all | P1 |
| G-06 | Signing material out of the tree | 6 | `.jks` + passwords | Any copy of the tree is a signing identity | P0 |
| G-07 | CSP enforced | 6 | `"csp": null` | No defence in depth in the webview | P6 |
| G-08 | Mirror survives a PC rename | 6 | `plan()` keyed on `fileId` | Duplicate pinned copies; a lying Offline list | P3 |
| G-09 | Windows Markdown preview | 5 | `Editor.tsx` is a textarea | The desktop editor is worse than the phone's | P5 |
| G-10 | Conflict screen explains the conflict | 4 | body repeats the title | The most anxious moment says nothing | P3 |
| G-11 | Every skipped file has a reason | 5 | counts only | "12 skipped" is un-actionable | P3 |
| G-12 | One "what is on this phone" model | 6 | pinned + kept surfaces disagree | Users cannot tell what is local | P3 |
| G-13 | Sync cost independent of library size | 6 | one `meta` per cached file | O(n) network every 15 min | P4 |
| G-14 | Honest "Computer app is closed" state | 4 | no such state exists | The user is told "no network" when the PC is fine | P2 |
| G-15 | State-aware onboarding | 4 | "share a folder" shown when shared | First impression contradicts reality | P2 |
| G-16 | Windows material / frame decision | 8 | native decorations, no effects | Reads as a web page in a frame | P5 |
| G-17 | One token source | 5 | two hand-maintained sets | Visual drift is guaranteed | P5 |
| G-18 | WCAG 2.2 AA measured in the UI | 3 | never measured | A legal exposure in the EU, and a quality gap anywhere | P5 |
| G-19 | 200 % text verified | 5 | never exercised | The most common accessibility failure | P5 |
| G-20 | Localisation-ready strings | 5 | strings inline | Cannot ship in any market but English | P5 |
| G-21 | Update channel | 5 | none | Every fix requires a manual reinstall | P7 |
| G-22 | Licence, EULA, privacy policy | 5 | none | Cannot be sold | P7 |
| G-23 | Diagnostics export | 5 | `eprintln!` only | Field bugs are unreportable | P6 |
| G-24 | Typed error codes | 5 | regex over Rust strings | Technical text reaches users; no translation possible | P6 |
| G-25 | Transfer above 64 MiB | 7 | hard ceiling | A kept share with one video never completes | P4 |
| G-26 | Destination picker for create | 3 | current folder only | Navigate first, then create | P3 |

---

## 5. Gap table — engineering (from Independent Review D, re-verified)

| # | Finding | Severity | Evidence |
|---|---|---|---|
| E-01 | Every shared file is re-hashed every 60 s with no `(size, mtime)` short-circuit | **Critical** | `index.rs::scan_root`; measured `warm_scan_ms 1127.76` with `warm_scan_changed: 0` |
| E-02 | The DB write lock is held across filesystem I/O (scan snapshots, whole save path) | High | `unchecked_transaction` + `std::fs::copy`; `ops::apply` guard span |
| E-03 | Three divergent version-capture policies; the save path is uncapped and dedupes nothing | High | `backup_version` vs `store_version_file` vs `record_safety_snapshot` |
| E-04 | One HTTP request per cached file per sync | High | `SyncEngine.pullChanges` → `refreshEntry` → `client.meta()` |
| E-05 | A new `OkHttpClient` (pool + TLS handshake) per API call | High | `Repository.requireApi()` → `api()` → `HostApi.init` |
| E-06 | Startup recovery walks every approved root before the window exists | High | `lib.rs::run` calls `recovery::run_startup_recovery()` synchronously |
| E-07 | `SyncEngine` (680 lines) and `MirrorEngine` (408) have no tests | High | `grep -rln "SyncEngine\|MirrorEngine" app/src/test` → no output |
| E-08 | A connection is opened per lookup; `device_name` in a per-row loop | Medium | `db.rs::read()`, `identity::device_name` callers |
| E-09 | `register_new_file` writes through the read connection | Medium | `index.rs`, the only INSERT via `read()` |
| E-10 | Tailwind wired into PostCSS, used nowhere | Medium | no `@tailwind`/`@apply` anywhere |
| E-11 | Pairing lockout is global | Medium | `PAIR_FAILURES`, `PAIR_MAX_FAILURES` |
| E-12 | `/v1/health` discloses name, id, fingerprint unauthenticated | Medium | `server.rs::health` |
| E-13 | Rename is not atomic across NTFS and SQLite | Medium | `std::fs::rename` then `remap_index_paths` |
| E-14 | `keepMine` makes a discarded `client.health()` call that can fail the resolution | Medium | `SyncEngine.keepMine` |
| E-15 | The failure-injection suite is one ignored 1,142-line test that cannot run beside the perf probe | Medium | `#[ignore]` + `no such table: roots` when combined |
| E-16 | No persistent log file | Medium | `eprintln!` throughout |
| E-17 | ~90 scratch scripts, logs and `.broken` files at the repo root; no VCS | Medium | repo listing; `git rev-parse` fails |
| E-18 | Dead code `roots_body`; a media listener never removed | Low | compiler warning; `theme.ts` |
| E-19 | `minifyEnabled false`; `versionCode 1` | Low | `build.gradle` |
| E-20 | Two monolith screens per platform | Medium | `Browse.tsx` 1,814; `BrowseScreen.kt` 1,547; `EditorScreen.kt` 1,512 |

---

## 6. Measured performance (the product's own probe, this machine)

```
files: 1501
cold_scan_ms: 4274.65
warm_scan_ms: 1127.76          warm_scan_changed: 0
list_dir_root:   median 13.96 ms, p95 20.97 ms
workspace_stats_with_1200_backups: median 5.01 ms
recent_files: median 1.01 ms    recent_ops: median 0.06 ms
read_1mb_ms: 1.55               blake3_1mb_ms: 1.91
```

**Interpretation.** The batch query behind `list_dir` is genuinely good and should not be touched. The reconcile loop is the problem: 0.75 ms per file per pass on an unchanged tree, repeated every 60 seconds. At 50,000 files that is ~37 s of continuous reading per minute; on a 20 GB share it exceeds the interval, so scanning never stops. That is a fan, a battery and a disk that never rest and, on an SMB share, a Wi-Fi link that is never idle.

---

## 7. Broken or confusing workflows

1. **Closing the window ends the workspace.** Every phone action afterwards fails, and the phone reports a network problem.
2. **A changed PC address breaks pairing.** No discovery, no editable address.
3. **The phone cannot tidy.** Create exists; rename, move and delete do not.
4. **A PC rename duplicates a kept share.** Two pinned copies, one stale row.
5. **A corrupt DB silently discards shares, devices and version rows** with no message the user can see.
6. **"Keep it in sync" under-delivers** (25 files per pass, deferrable by Doze) with no visible reason.
7. **Onboarding describes a state that may not exist.**
8. **The conflict dialog repeats its own title.**
9. **Mirrored files appear in a flat Offline list** with no grouping.
10. **Skips are counted, never explained.**
11. **Errors are classified by regex** over human strings, so unmatched failures show raw technical text.
12. **Saves can fail while the host scans**, with a generic outcome.

---

## 8. Technical debt that blocks quality work

| # | Debt | Why it blocks |
|---|---|---|
| T-01 | `exportSchema = false` with four hand-written migrations | No migration test is possible; the highest-consequence unverified path |
| T-02 | `index.css` 3,918 lines + a 1,461-line "winning values" layer | Effective style cannot be read from one place; every new rule is a global bet |
| T-03 | Two token systems, no shared source | Any visual pass must be done twice and will drift |
| T-04 | Monolith screens (E-20) | Change cost and review risk concentrate in the two files users touch most |
| T-05 | `Mutex<Connection>` held across I/O | Every availability fix runs through this |
| T-06 | No VCS | Every change is unrecoverable; no bisect; no checkpoint |
| T-07 | Two download implementations (`Repository.download`, `MirrorEngine.runLocked`) | Divergent verify/promote rules are an integrity bug waiting to happen |
| T-08 | No protocol negotiation | Every new endpoint becomes a breaking change |
| T-09 | Ignored-only failure suite | The guarantees the product sells have no gate |
| T-10 | Strings inline everywhere | Blocks localisation, and error copy cannot be reviewed as copy |

---

## 9. Security posture

| # | Concern | Severity | State |
|---|---|---|---|
| S1 | Release keystore + plaintext passwords in the tree | Critical | **Open** |
| S2 | `csp: null` | High | Open |
| S3 | Unsigned Windows binaries; Android not Play-signed | High | Open |
| S4 | Global pairing lockout | Medium | Open |
| S5 | Unauthenticated `/v1/health` disclosure | Medium | Open |
| S6 | No per-source rate limiting | Medium | Open |
| S7 | No token expiry | Medium | Decision |
| S8 | Plaintext databases and cache | Medium | Decision |
| S9 | No dependency CVE gate; alpha `security-crypto` | Medium | Open |
| S10 | Classical key exchange only (PQ available, not preferred) | Medium | Open |
| S11 | Rotation forces re-pairing | Low | Documented |
| S12 | Symlink race at create | Low | Documented residual |
| S13 | No persisted diagnostics | Low | Open |

**Verified holding** (E2E, prior captured runs): anonymous requests rejected; traversal refused; revocation effective across restart; stale writes never overwrite; pinning enforced client-side; no cleartext fallback; `allowBackup="false"`, `usesCleartextTraffic="false"`, only the launcher activity exported, FileProvider not exported; `EncryptedSharedPreferences` with AES-256-GCM.

---

## 10. UI/UX problem inventory, by screen

| Screen | Problems |
|---|---|
| Android Welcome | Depicts a paired, saved state before pairing; not labelled as illustration |
| Android Ready | Instructs "share a folder" unconditionally |
| Android Home | At-a-glance strip is good; a zero "to review" count is unexplained |
| Android Files | Create is the only organise action; no rename/move/delete affordance |
| Android Editor | State ladder is strong; no per-document retry from the editor; 1.5 MB cap unexplained until it bites |
| Android Offline | Flat list; mirrored indistinguishable from pinned |
| Android Mirror sheet | Cost is stated well; skips are a count |
| Android Conflicts | Dialog copy tautological; the Review screen beneath it is the real UI |
| Android Settings | Dense; "Sync details" is a diagnostic surface shown to a normal user |
| Windows Overview | Setup checklist marks "Add documents" complete when documents are *indexed*, not opened |
| Windows Files | One 1,814-line screen; no drag-and-drop; no bulk rename; no Markdown preview |
| Windows Editor | Textarea; no preview; 43 ms to paint 200k characters |
| Windows Devices | Connection state inferred from last request; an idle phone reads "not seen recently" |
| Windows Activity | Capped at 20; unfilterable; unexportable |
| Windows Settings | 920 lines of surface; no version string; no diagnostics export |
| Both | No in-app privacy or security page; no version/update surface |

---

## 11. Documentation reconciliation

The document set is large and **contradicts itself**, which is why this audit re-verified source.

| Document | Claim | Reality |
|---|---|---|
| `FEATURE_COMPLETENESS_MATRIX.md` (28 Nov) | create "missing"; rename/move/delete "missing"; Room v4 | Creation **is** implemented; Room is **v5**; Windows rename/move/delete exist |
| `KNOWN_ISSUES.md` (1 Dec) | rename/move/delete "implemented and host-tested" | True for **Windows only**; the phone still cannot |
| `KNOWN_ISSUES.md` | "no device, emulator or adb" | A device was attached during the 3 December session; install was blocked by MIUI |
| `LAUNCH_READINESS_REPORT.md` (2 Dec) | 9/21 phone scenarios completed | Plausible, evidenced by screenshots; not reproducible here |
| 3 Dec Combined Change Report | UI test suite 24/25 | **Now 25/25** |
| `docs/design/MOTION_SPEC.md` **and** `MOTION_SPECIFICATION.md` | two motion specs | Two files, one authority question — consolidate |
| `docs/product/PRODUCT_GAP_AUDIT.md` (3 Dec) | rename test failing | Now passing; this document supersedes it |

**Rule going forward:** a document that describes behaviour must cite the run or the file that proves it, or say "unverified" in the same sentence.

---

## 12. Dependencies between unfinished items

```
Phase 0 VCS ──▶ every change (rollback, bisect, review)
SDK 36 + schema export ──▶ Play submission ──▶ any revenue
DB/I-O split ──▶ scan short-circuit ──▶ large-library usability
Tray + discovery ──▶ "the workspace is there" ──▶ trust in KEEP mode
Path identity ──▶ rename ops ──▶ mirror rename fix ──▶ one offline model
Protocol v2 (negotiation) ──▶ changes endpoint ──▶ O(1) sync
Host interface (fake) ──▶ SyncEngine tests ──▶ safe Phase 3
Token codegen ──▶ visual pass ──▶ a11y contrast fixes
Typed errors ──▶ localisation ──▶ honest copy
Signing ──▶ store submission ──▶ licensing decision ──▶ pricing
```

---

## 13. What this audit could not establish

- Whether the Android interface renders correctly at real scale: no device run in this audit.
- Whether `MIGRATION_4_5` succeeds on a real v4 database: no schema, no device.
- Whether the packaged Tauri window behaves as the browser build does: not driven.
- Real network behaviour: Wi-Fi transitions, Doze, throughput, battery — unmeasured.
- Narrator/TalkBack, 200 % text, high contrast — unexercised on both platforms.
- Frame times, memory and battery on a low-end phone — unmeasured.

Every class in §4 that is not **1** reflects exactly that boundary.
