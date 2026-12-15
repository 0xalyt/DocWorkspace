# DocWorkspace — Master Transformation Plan

**Status:** planning phase. No application code has been changed.
**Date:** 4 December 2026
**Author:** independent product engineering review
**Baseline:** the repository as it exists in this workspace on this date, verified by running its own checks (see §3.1). Prior reports were used as claims to verify, never as proof.

---

## 1. Product vision

**DocWorkspace is one document workspace with two ends: the PC where the originals live, and the phone in your hand.**

The product's idea is not "sync files". It is that **the absence of a cloud is a feature**: your documents never leave two devices you already own, and the connection between them is a pinned certificate rather than an account. Everything the product does should make that idea feel like an advantage instead of an absence.

Therefore the product must hold three promises, in this priority:

1. **Nothing is lost.** A keystroke, a save, a rename, a conflict — one of them is never silently discarded. This is already the strongest part of the codebase; it must not be traded away for polish.
2. **The workspace is there.** Opening the phone and finding the PC absent is the single most damaging everyday experience in a local-first product. If the PC app must be open, sleeping on battery, and on the same subnet, the product is a demo, not a tool.
3. **It feels made.** A mature product is legible in five seconds: what this is, whether it is working, where the document is, whether it is saved. Craft is not decoration; it is the reduction of decisions.

**Positioning statement (for later marketing, recorded here so the interface stays consistent with it):**
> Your documents, on your PC and your phone. No account, no cloud, no subscription to read your own files.

**Who this is for.** Someone with a folder of documents on a Windows PC who wants to read and fix them from a phone — writers, consultants, engineers, small practices, people whose "document management" is a folder on the Desktop. Not a team tool. Not a replacement for OneDrive or Drive; the product wins precisely where people distrust them.

**What the product is not.** Not a collaborative editor. Not a binary-format editor. Not a cloud service. Every plan item below is judged against that boundary.

---

## 2. Existing architecture (as built, verified)

### 2.1 Shapes and sizes

| Surface | Technology | Size | Notes |
|---|---|---|---|
| Windows host | Tauri 2 + Rust 1.77+ | 6,178 lines impl. / 2,739 test | `axum` + `hyper` + `rustls` HTTPS server over the LAN |
| Windows UI | React 19 + Vite 7 + TypeScript 7 | 7,168 lines (608 fixtures) | 5 destinations, one lazy chunk per destination |
| Android | Kotlin + Compose (BOM 2024.06) + Room v5 | 14,213 lines main / 1,602 test | 5 visible destinations + 1 sub-page, 134 JVM tests |
| Storage (host) | SQLite via `rusqlite` (bundled), WAL, `synchronous=FULL` | 1 connection behind `Mutex` | plus `backups/` on disk, DPAPI-sealed key |
| Storage (phone) | Room 2.6.1, `EncryptedSharedPreferences` | 8 entities | `exportSchema = false` |
| Transport | HTTPS with a self-signed pinned leaf | `X25519MLKEM768` available but not preferred | §9.3 |

### 2.2 The parts that are genuinely well built

Written down first, because §6's changes must not damage them:

1. **A durable operation ledger.** `ops` rows are written as `INTENT_RECEIVED` before bytes move; `op_id` is the primary key, so a retry cannot apply twice; rejections are replayed from the ledger rather than re-executed.
2. **`finalize_if_disk_proves`.** Unable to decide after a crash, the host refuses to guess and requires the on-disk hash to equal the intent hash *and* the revision to agree with `base_rev` / `base_hash`.
3. **A correctly ordered write path.** temp file → `sync_all` → verify temp → re-verify target hash → `ReplaceFileW` → flush directory → then update `files` / `versions`. Every step earns its place.
4. **Path containment in depth.** `validate_rel` rejects traversal, drive prefixes and NUL; the resolve helpers canonicalize and re-check containment; tested.
5. **Pinned TLS that is actually correct.** SHA-256 of the DER leaf, plus `checkValidity()`, and the deliberate `hostnameVerifier` bypass is documented and sound because identity is the key, not the SAN.
6. **Journal-first Android editing** with a monotonic draft version, so a slow autosave cannot clobber a newer explicit save.
7. **Honest capability labels.** The product tells the user which formats it can actually edit, rather than failing at save time.

These are the reasons this can become a commercial product. The plan is a completion, not a rescue.

### 2.3 The parts that will not scale

| # | Structure | Why it blocks the product |
|---|---|---|
| A1 | A single `Mutex<Connection>` held across filesystem I/O (`scan_root` snapshots, `ops::apply`) | Phone saves fail while the PC scans; measured, not theoretical |
| A2 | Full re-hash of every file every 60 s | 1,128 ms for 1,501 unchanged files; linear in corpus, forever |
| A3 | No host lifetime beyond the window (`tauri.conf.json` has no tray, no autostart, no updater) | Closing the window ends the product |
| A4 | No discovery; stored address only | A DHCP change requires re-pairing — the most common real-world failure |
| A5 | `pullChanges` = one HTTP request per cached file | O(n) network per sync, every 15 minutes |
| A6 | A new `OkHttpClient` per API call | TLS handshake per tap; no connection reuse |
| A7 | Two hand-maintained token systems (1,461-line CSS layer + 339-line Compose file) | Visual drift is inevitable and unmeasurable |
| A8 | `Browse.tsx` 1,814 lines, `BrowseScreen.kt` 1,547, `EditorScreen.kt` 1,512 | Change cost and review risk concentrate here |
| A9 | `index.css` 3,918 lines whose cascade order is load-bearing | Every new rule is a global bet |
| A10 | No protocol version negotiation beyond a constant | Every new endpoint is a compatibility problem |

---

## 3. Complete feature inventory

### 3.1 What was proven by running the product's own checks on 4 December 2026

| Check | Command | Result |
|---|---|---|
| Rust | `cargo test --release` | **11 passed, 0 failed, 2 ignored**; 1 dead-code warning |
| Rust perf probe | `perf_host_baseline -- --ignored` | passed; numbers in §7.3 |
| Typecheck | `npm run typecheck` | exit 0 |
| Frontend tests | `npx vitest run` | **25 / 25 passed** (the previously failing context-menu rename test now passes — this closes a P0 from the 3 December audit) |
| Frontend build | `npm run build` | exit 0 |
| Android tests | `gradlew testDebugUnitTest --rerun` | **BUILD SUCCESSFUL, 134 tests, 0 failures** |

These six runs are the entire automated evidence base. Everything else below is source-derived and marked accordingly.

### 3.2 Inventory by area

Status vocabulary: **Verified** (executed, evidence captured) · **Built, unrun** (compiles, unit-tested, never executed on hardware) · **Partial** · **Missing** · **Broken** · **Decision needed**.

**Connection and trust**

| Feature | Windows | Android | Status |
|---|---|---|---|
| QR + six-digit pairing | issues code | scans / types | Built, unrun (phone half) |
| Manual pairing (address + code + fingerprint) | shows block | accepts grouped pastes | Built, unrun |
| Certificate pinning | generates + seals key | enforces pin | Verified (host) / unrun (phone) |
| Device list, per-device grants, revocation | full UI | shows revoked state | Verified (host) |
| Auto-reconnect after address change | — | — | **Missing** |
| Discovery (mDNS/NSD) | — | — | **Missing** |
| Host survives window close | — | — | **Missing** |
| Reach PC from outside the LAN | LAN bind only | works over VPN/tailnet if routed | **Decision needed** |

**Browsing and organising**

| Feature | Windows | Android | Status |
|---|---|---|---|
| Multiple shares, folder or single file | full | lists what is granted | Verified (Win) / unrun (phone) |
| Breadcrumbs, Up, folder tree | full | full | Verified (Win) / unrun |
| Search, type filter, sort | full, Ctrl+F | full, local | Verified (Win) / unrun |
| Details pane | name, path, size, rev, hash, capability | same | Verified (Win) |
| Multi-select + context menu | Ctrl/Shift, portal menu | — | Verified (test now passes) |
| Create file / folder | not exposed | sheet, any extension | Built, unrun |
| Rename / move / delete | full, with containment + View checks | **none** | Windows only |
| Open in default app / reveal | both | `FileProvider` | Built, unrun |
| Missing / host-deleted rows | shown | `hostDeleted` | Built, unrun |

**Reading and editing**

| Feature | Windows | Android | Status |
|---|---|---|---|
| Text editing (TXT/MD/JSON/XML/code) | full | full, ≤1.5 MB | Verified (Win) / unrun |
| Markdown preview | **none** | full | Missing (Win) / unrun |
| Find / replace | find + replace | find, undo/redo | Built, unrun |
| Undo / redo | native textarea | custom, 6 steps >200k chars | unrun |
| Autosave, journal-first | save-on-demand + guard | 0.9 s debounce + journal | Verified (host) / unrun |
| Unsaved-changes guard | dialog + native close hook | autosave | Verified (Win) |
| Version history + restore | 20 revisions ≤8 MiB | reads host | Verified (host) |

**Synchronisation**

| Feature | Status |
|---|---|
| Durable outbox, stable op ids, replay | Verified (host), unrun (phone) |
| Optimistic locking with `base_rev` + `base_hash` | Verified |
| Conflict copy preserves both versions | Verified |
| Unknown-outcome query and recovery | Verified (host) |
| Pull host changes into cache | Built, unrun — O(n) requests |
| Conflict decisions (mine / PC / both) | Built, unrun |
| Background sync (WorkManager, 15 min, UNMETERED) | Built, unrun |
| Rename / move / delete as sync ops | **Missing** |

**Storage and recovery**

| Feature | Status |
|---|---|
| On-demand download, verify, atomic promote | Built, unrun |
| Pin / LRU eviction that protects pending work | Built, unrun |
| Whole-share mirror ONCE / KEEP | Built, unrun; KEEP = 25 files per sync |
| Quota + free-space policy | Verified (logic), 6 tests |
| Startup recovery report | Verified (host) |
| Process-death replay | Built, unrun |
| Room migration 4→5 | **Unverified and untestable** (`exportSchema = false`) |
| 64 MiB transfer ceiling, no chunking | Partial by design |

**Platform, design, accessibility**

| Feature | Status |
|---|---|
| Light / dark / system | Verified (Win) / unrun |
| Adaptive layout (rail ≥600 dp; bottom bar below) | Built, unrun |
| Responsive Windows layout 720–1520 px | Verified |
| Reduced motion | Implemented both, platform honours it |
| Keyboard access, focus traps, Ctrl+1…5 | Implemented; not driven with a reader |
| Contrast tokens | Computed, not measured in a rendered UI |
| 200 % text, high contrast, TalkBack/Narrator | **Never exercised** |
| Localisation, RTL | **Missing entirely** — all strings inline |

**Distribution**

| Feature | Status |
|---|---|
| MSI + portable EXE, **unsigned** | Built |
| Signed APK (local key, **key in tree**) | Built |
| Play submission | **Blocked**: `targetSdk 34`, Play requires 36 since 31 Aug 2026 |
| Auto-update | **Missing** on both |
| Licensing, EULA, privacy policy | **Missing** |

---

## 4. Missing requirements

These are requirements a commercially launchable product of this kind has, that this product does not yet meet. Each becomes an ID in `COMPLETE_REQUIREMENTS.md`.

**Blocking (the product cannot ship without these)**

1. **R-701** Release signing material out of the source tree; key rotated.
2. **R-801** Android `compileSdk`/`targetSdk` 36, AGP ≥ 8.9, verified with `apkanalyzer`.
3. **R-802** Room schema exported; a migration test that actually runs.
4. **R-201** Rename / move / delete on the phone.
5. **R-101** Host that survives the window closing (tray + autostart, explicit quit).
6. **R-102** Discovery so a DHCP change does not require re-pairing.
7. **R-803** Authenticode-signed Windows build, Play-signed Android build.
8. **R-804** Update channel on both platforms.
9. **R-805** Privacy policy, EULA, licence model, support path.

**High (the product is embarrassing without them)**

10. **R-103** State-aware onboarding (copy must reflect what is actually configured).
11. **R-104** Honest offline status: "the PC app is closed" is not "no network".
12. **R-202** Mirror reconciles a PC-side rename instead of re-downloading.
13. **R-401** One changes endpoint instead of per-document metadata.
14. **R-203** Windows Markdown preview (symmetry with the phone).
15. **R-601** One source of truth for design tokens.
16. **R-602** WCAG 2.2 AA: rendered contrast, focus order, 200 % text, screen readers.
17. **R-402** Sync status a user can understand (per-document state, reasons).
18. **R-403** Conflict screens that explain the conflict.

**Medium**

19. **R-204** Destination picker for create (a real folder tree).
20. **R-404** ~~Chunked/resumable transfer above 64 MiB~~ — implemented for large imports and downloads.
21. **R-405** Time-bounded, visible background sync; exact-time option while open.
22. **R-603** Localisation readiness (string extraction, RTL-safe layout) — not translation.
23. **R-604** A motion specification implemented once, on both platforms, with a spring model.
24. **R-605** Windows material and titlebar decision (Mica + custom titlebar, or native).
25. **R-806** Diagnostics: rotating log file and an exportable bundle.
26. **R-807** Crash reporting, opt-in, off by default.

**Low / decision**

27. **R-808** Remote access model (VPN-first, no relay) — decision, then documentation.
28. **R-809** Token expiry vs offline access — decision.
29. **R-810** At-rest encryption (SQLCipher) — decision.
30. **R-606** Multi-window / tabbed documents on Windows.
31. **R-811** Accessibility statement page in-app.

---

## 5. UX problems

Ordered by how much they cost a real user. Each is a journey-level problem, not a pixel.

| # | Problem | Where | Cost |
|---|---|---|---|
| U1 | **The workspace dies when the window closes.** No tray, no autostart; a sleeping PC looks identical to a deleted app. | host lifecycle | Trust collapse; the product's core promise |
| U2 | **A changed IP silently breaks the connection.** The phone keeps the old address; the user reads "can't reach your PC". | `Repository`, `HostApi` | Re-pairing for a router reboot |
| U3 | **Onboarding describes a state that may not exist.** "Share a folder" appears when one is shared; the welcome art shows a paired, saved document before pairing. | `OnboardingScreen.kt`, `Home.tsx` | First impression contradicts reality |
| U4 | **The phone cannot organise.** Create is the only action; a typo in a filename can only be fixed on the PC. | `ops.rs` kinds | Daily friction |
| U5 | **Conflicts explain nothing.** The dialog repeats its title as the body; the good screen is behind it. | `ConflictsScreen.kt` | The one moment a worried user needs clarity |
| U6 | **"Keep it in sync" is a promise the platform cannot keep.** 25 files per sync, Doze may defer for hours, no reason shown. | `MirrorEngine`, `SyncWorker` | Silent under-delivery |
| U7 | **A kept share duplicates itself after a PC rename.** Old row becomes `hostDeleted`, the new file downloads again. | `plan()` keys on `fileId` | Double storage, a lying Offline list |
| U8 | **Offline is one flat list.** A 5,000-file kept share becomes a 5,000-row list with no grouping. | `OfflineScreen.kt` | Unusable at scale |
| U9 | **Skips are counted, never explained.** "12 skipped" with no list. | `MirrorSheet.kt` | Un-actionable |
| U10 | **Two different "what is on this phone" surfaces.** Pinned files appear both on Offline and inside a kept share. | data model | Duplicate mental model |
| U11 | **Errors are regex-matched strings.** `errorText` classifies Rust messages with five patterns; anything unmatched is shown raw. | `api.ts` | Technical text reaching users; localisation impossible |
| U12 | **Activity is a 20-row dead end.** Capped, unfilterable, unexportable. | `Activity.tsx` | No way to answer "what happened to my file?" |
| U13 | **The Windows editor is a textarea.** No Markdown preview, no syntax affordance, 43 ms to paint 200k characters. | `Editor.tsx` | Reads as a prototype next to the phone |
| U14 | **Nothing says which document is open** when the editor and the Files list disagree after a rename. | both | Orientation loss |

---

## 6. Visual design problems

The visual system is far better than the average prototype — a real token layer, a real type scale, real focus handling, honest contrast work. The problems are structural, not cosmetic.

| # | Problem | Evidence |
|---|---|---|
| V1 | **Two token systems, no shared source.** CSS custom properties and Compose `DocPalette` are hand-maintained; nothing detects drift. | `design-system.css`, `Theme.kt` |
| V2 | **The CSS is a 3,918-line sheet plus a 1,461-line override layer whose order is load-bearing.** "Refinement layer — loaded last, so these are the winning values" is a design decision stated in a comment, which means the effective values cannot be read from one place. | `index.css`, `design-system.css` |
| V3 | **Radii and spacing disagree between platforms.** CSS `--radius-xs: 6 / sm: 8 / md: 12 / lg: 16 / xl: 20`; controls overridden to `10px`; Compose has its own `DocRadii`. | both |
| V4 | **Surfaces are flat where Windows expects material.** `decorations: true`, no `windowEffects`; the window is a browser rectangle in a native frame. | `tauri.conf.json` |
| V5 | **Android motion is a single tween curve.** `slideInHorizontally(tween(PAGE, EASE))` — no spring physics, so no spatial/effects distinction, which is what MD3 Expressive exists to express. | `App.kt` |
| V6 | **Density is desktop-only.** Windows rows are `--row-min: 40px` with a coarse-pointer bump to 48; the type floor is 11 px for metadata. Fine on a 27" screen, tight on a 12" laptop at 150 %. | `design-system.css` |
| V7 | **The brand is strong but underused.** The ink/amber mark is good; amber appears only as an attention colour, so in-product identity is one blue accent. | `BRAND.md` |
| V8 | **No empty, loading or error illustration language.** States lean on text and generic skeleton bars. | both |
| V9 | **Typography is native-only by choice, but has no mono story on Android.** Code and metadata have a face on Windows (`Cascadia Mono`) and the platform default on Android. | both |

---

## 7. Branding problems

The mark is genuinely good: two sheets, one amber fold, one shadow, no gloss. The problem is that the *identity* stops at the mark.

| # | Problem | Consequence |
|---|---|---|
| B1 | No wordmark usage rules beyond the lockup file; the UI sets "DocWorkspace" in Segoe UI beside a 30 px mark. | The name does not look designed anywhere in the product |
| B2 | Amber is the brand's only warm signal and is used as "attention", so brand and warning share a channel. | Status colour has no fixed meaning |
| B3 | No brand voice. Copy oscillates between precise ("Approved on this PC") and technical ("Server starting"). | The product has no consistent personality |
| B4 | No app icon variants for the places a commercial product needs them (store listing, installer art, tray, notification, monochrome). | Store listing and tray will look improvised |
| B5 | No naming for the two ends. "Windows host", "the PC", "your PC", "server", "host" all appear. | The user cannot learn what to call things |

**Proposed naming, used consistently everywhere from here on:** the **Computer** (the Windows app), the **Phone** (the Android app), the **Workspace** (the set of approved folders), a **Share** (one approved folder), and **Live / Away / Needs you** as the three connection states. Retire "host", "server", "daemon" from all user-visible copy.

---

## 8. Security risks

Full treatment in `docs/security/SECURITY_AND_PQC_PLAN.md`. Summary with severity:

| # | Risk | Severity | State |
|---|---|---|---|
| S1 | Release keystore + plaintext passwords in the delivery tree | **Critical** | Open; rotate now |
| S2 | `"csp": null` in the Tauri webview | High | Open |
| S3 | Windows binaries unsigned; Android not Play-signed | High | Open |
| S4 | Pairing lockout is global; one LAN peer locks everyone out | Medium | Open |
| S5 | `/v1/health` unauthenticated, leaks host name, id, fingerprint | Medium | Open |
| S6 | No per-source rate limit on authenticated routes | Medium | Open |
| S7 | No token expiry (deliberate, for offline) | Medium | Decision |
| S8 | Databases and cached documents plaintext at rest | Medium | Decision |
| S9 | No dependency CVE gate; `security-crypto:1.1.0-alpha06` in a release build | Medium | Open |
| S10 | Key exchange is classical; no PQ hybrid negotiated | Medium | Open — cheap to fix |
| S11 | Certificate rotation requires re-pairing every phone, by design | Low | Documented |
| S12 | Symlink race between create validation and creation | Low | Documented residual |
| S13 | No persisted security/crash diagnostics | Low | Open |

---

## 9. Reliability risks

| # | Risk | Why it matters | Mitigation phase |
|---|---|---|---|
| R1 | **Unexecuted 4→5 Room migration** with no exported schema | A crash loop on update is the worst possible first impression of a paid product | P1 |
| R2 | Kill inside the 0.9 s autosave debounce loses the last words | The exact failure local-first products are forgiven for once | P1 |
| R3 | Mirror + rename duplicate pinned copies | Storage grows twice; the Offline list lies | P3 |
| R4 | DB write lock held across file I/O | Saves fail during scans — reviewed and measured | P1 |
| R5 | 60 s full re-hash | Continuous disk/network load forever | P4 |
| R6 | `promote()` then `upsert()`: crash between leaves orphaned bytes | Leaks storage, re-downloads | P3 |
| R7 | Two download implementations (`Repository.download` vs `MirrorEngine`) | Divergent verify/promote rules = integrity bug | P3 |
| R8 | Corrupt host DB quarantined → shares, devices, versions lost, no message the user can see | Silent, unrecoverable-feeling data loss | P1 |
| R9 | No host process supervision; port range exhausted after repeated crashes | The phone cannot connect and cannot say why | P2 |
| R10 | 5,000-entry inventory cap with no sub-folder strategy | A big share is only usable by manual navigation | P4 |

---

## 10. Performance problems

Measured, from the product's own probe on 4 December 2026:

| Metric | Value | Judgement |
|---|---|---|
| `cold_scan_ms` (1,501 files) | **4,274.65** | Acceptable once |
| `warm_scan_ms` (same tree, **0 changed**) | **1,127.76** | **Unacceptable** — repeated every 60 s |
| `list_dir_root` median / p95 | 13.96 / 20.97 ms | Good; do not touch the batch query |
| `workspace_stats` (1,200 backups) | 5.01 ms median | Good |
| `recent_files` / `recent_ops` | 1.01 / 0.06 ms | Good |
| `read_1mb_ms` / `blake3_1mb_ms` | 1.55 / 1.91 ms | Fine |

**Derived:** 0.75 ms per file per pass, every pass, forever. 50,000 files ≈ 37 s per pass; a 20 GB share on a 200 MB/s disk ≈ 100 s per pass, longer than the interval, so scanning never stops.

Plus: a new `OkHttpClient` and TLS handshake per phone API call; one HTTP request per cached file per sync; `walkTopDown()` over four directories for every storage figure; React reconciling every row of a 2,000-row folder; 43 ms to paint a 200k-character textarea.

---

## 11. Backup and recovery requirements

The host has a real recovery story for *its own* crash. It has no story for the user's mistakes or the user's disk.

| Requirement | Current | Target |
|---|---|---|
| Every save leaves a restorable previous version | 20 revisions, but with **three divergent policies** (save path uncapped and undeduped; scan path capped at 8 MiB) | One policy, one code path, one cap, deduplicated by hash |
| Restore is possible for a deleted file | Only ≤8 MiB, only text; 0-byte files have no snapshot; no undo | Explicit, user-visible retention rules; folder deletion snapshotted as a set |
| Disk use from versions is bounded and visible | Unbounded per file on the save path | A stated budget, a visible figure, and pruning that matches it |
| Host database corruption is survivable | Quarantined, recreated; shares/devices/versions lost; nothing surfaced in the UI | Quarantine + a **visible** notice + a one-click export of what survived |
| Phone can export its own data | Nothing | Export drafts and offline copies to a folder or share sheet |
| User can restore a whole workspace state | Nothing | A dated "workspace checkpoint" (DB + manifest, not documents) that can be exported |
| Recovery is testable | `failure_injection_suite` is `#[ignore]` and must run alone | Split into isolated tests that run in the default suite |

---

## 12. Version-control requirements (in-product version history)

| Requirement | Current | Target |
|---|---|---|
| One capture policy used by every write path | Three implementations, different caps | `versions::capture` used by save, create, restore, delete, scan |
| Restore never rewinds history | Correct (restore creates a new revision) | Keep |
| Retention is a user setting, not a constant | Fixed 20 | Setting with a stated disk consequence |
| Versions are browsable and diffable | Listed; no diff, no preview | Restore preview with a textual diff for text formats |
| Binary formats are honest | View/replace only | State it in the version UI, not only in docs |
| History survives a rename/move | Correct (`file_id` is stable) | Keep, and test it |

---

## 13. Accessibility requirements

Commercial software sold in the EU since **28 June 2025** falls under the European Accessibility Act; **EN 301 549 v4.1.1** (published August 2026) adopts **WCAG 2.2** as the benchmark, while the currently cited legal reference remains v3.2.1 (WCAG 2.1 AA). Target **WCAG 2.2 AA** for headroom.

| ID | Requirement | Current state |
|---|---|---|
| A1 | Every interactive element reachable and operable by keyboard (Windows) / switch and TalkBack (Android) | Implemented, never driven |
| A2 | Visible focus on every surface, never removing focus styling | Implemented with care; unverified with a reader |
| A3 | Text contrast ≥ 4.5:1 and non-text ≥ 3:1, **measured in the rendered UI**, both themes | Tokens chosen for it; not measured |
| A4 | 200 % text scaling without clipping or loss of function | Never exercised |
| A5 | Windows High Contrast / forced colours | CSS branches exist; not rendered |
| A6 | All non-text content has an accessible name; status changes announced | Labels present; live-region verbosity unknown |
| A7 | Motion respects `prefers-reduced-motion` / Android animator scale | Implemented |
| A8 | No information conveyed by colour alone | Mostly true (status pairs dot + word); audit needed |
| A9 | Touch targets ≥ 48 dp | Coarse-pointer tokens exist; not measured |
| A10 | An accessibility statement in-app | Missing |

---

## 14. Commercial release requirements

Missing entirely today, and needed for "commercially launchable" to mean anything:

| ID | Requirement | Notes |
|---|---|---|
| C1 | **Licence model decision** | One-time purchase is the only model consistent with "no account, no cloud". Offline licence validation needs a signed licence file, not a phone-home. Decide before store listing. |
| C2 | **EULA + privacy policy** | Must state truthfully: no telemetry by default, documents never leave the two devices, what *is* stored locally |
| C3 | **Code signing** | Authenticode (OV minimum; EV for SmartScreen reputation), Play App Signing with the key rotated out of the tree |
| C4 | **Update channel** | Tauri updater with signed manifests; Play staged rollout |
| C5 | **Crash reporting, opt-in, off by default** | Otherwise every field bug is unreportable |
| C6 | **Support path** | A diagnostics export, a documented contact, a version string visible in Settings |
| C7 | **Store presence** | Play listing with screenshots from a real device; a Windows download page |
| C8 | **Version discipline** | `versionCode`/`versionName` and the MSI version must move together; today the Android `versionCode` is `1` |
| C9 | **Documentation for users** | Install, pair, what "Away" means, what is backed up |
| C10 | **Refund/trial posture** | A trial that does not require an account is a hard constraint of the positioning |

---

## 15. Proposed architecture changes

Each is scoped to what the product needs; none is a rewrite. Ordered by dependency.

### 15.1 Host: separate "state" from "I/O" (enables P1, P4)

- Introduce `HostState` behind a short-lived lock; never hold `Mutex<Connection>` across a filesystem call or a hash.
- Scan pipeline: hash outside the lock → collect planned writes → one short transaction for statements.
- Replace the 60 s full re-hash with `(size, mtime)` comparison against the index, hashing only on mismatch. Keep the re-stat-inside-the-lock guard.
- Long term (not now): `ReadDirectoryChangesW` watcher, with the periodic pass demoted to a safety net every 10–15 minutes.

### 15.2 Host: a node model with path identity (enables P3)

- Add `files.path_id` (a stable identity that survives rename) alongside `file_id`. Renames update `path_id`'s path rather than creating a new identity.
- Mirror and cache key on `path_id`, so a PC rename becomes a move, not delete + download.
- Protocol version bump `proto_version` 1 → 2 with negotiation: the phone sends `X-Proto-Version`; the host replies with the highest common. Endpoints are additive so a v1 phone keeps working.

### 15.3 Host: one version store (enables P1, §11)

- `versions::capture(conn, …)` and `versions::capture_in(tx, …)` delegating to one policy (cap, dedupe by hash, keep N, prune). Delete `backup_version`, `store_version_file`, `record_safety_snapshot`, `prune_versions`, `prune_snapshot_files`.
- Add `KEEP` and `MAX_SNAPSHOT_BYTES` in exactly one place, and make the retention figure a setting.

### 15.4 Host: survive as an application (enables P2)

- Tray icon with real state (Live / Away / Needs you), **Close to tray** as the default, **Quit** as an explicit menu item, `Run at sign-in` as a setting.
- A single-instance guard so a second launch focuses the window instead of fighting for the port range.
- A `lifecycle` module that owns: server start, tray, resume-from-sleep re-bind, and a bounded restart on port failure.

### 15.5 Host: be findable (enables P2)

- Publish mDNS `_docworkspace._tcp` with the host id and fingerprint; the phone resolves the id it already trusts and updates its stored address without re-pairing.
- Editable address in the phone's Settings for networks that block multicast, and a working "Scan again" that does not require re-pairing.

### 15.6 Phone: one transport, one client (enables P4)

- One `OkHttpClient` per host fingerprint, owned by a `Transport` object, not per `HostApi`.
- `Host` interface over the transport, so `SyncEngine` and `MirrorEngine` are testable with a fake — the missing test seam from Review D.
- One changes endpoint (`GET /v1/changes?since=…`) as the outer loop; per-file `meta` becomes a fallback.

### 15.7 Phone: sync state that a person can read (enables P3, U5, U6)

- A single `DocumentSyncState` enum surfaced per document and per share: `Saved on the Computer`, `Sending…`, `Waiting for the Computer`, `Needs your decision`, `Saved on this Phone only`.
- Reasons, not counts: every skipped file gets a one-line reason in a list.
- `keepUp` becomes a visible, pausable job with progress and an explicit "syncing now / last checked / next check" line.

### 15.8 Both: one design-token source (enables P5)

- `design/tokens.json` as the only source; generated into `src/tokens.generated.css` and Kotlin `Tokens.kt`. A test fails the build when the generated files are stale.
- Retire the 1,461-line override layer by folding its winning values into the base sheet; index.css is then decomposed by component, not by "layer that wins".

### 15.9 Both: decompose the monoliths (enables P5, all UI work)

- `Browse.tsx` (1,814) → `browse/` with `useFolderContents`, `useSelection`, `useFileActions`, `FileTable`, `DetailsPane`, `ContextMenu`, `CreateDialog`.
- `BrowseScreen.kt` (1,547) → `browse/` with `BrowseState`, `FileList`, `FileRow`, `BrowseActions`, `DetailsSheet`.
- `EditorScreen.kt` (1,512) → `editor/` with `EditorState`, `EditorToolbar`, `FindReplace`, `MarkdownPane`, `SaveStateBar`.
- No behaviour change in the same commit as the split; tests before and after.

### 15.10 Platform integration (enables P5)

- **Windows:** decide material. Recommendation: keep native decorations for v1.1 (zero risk), add Mica via `windowEffects` on Windows 11 with a graceful solid fallback, and revisit a custom titlebar only if the native frame proves too confining. Ship `theme` + `mica` together so dark mode matches the frame.
- **Android:** move motion to springs (`spring(dampingRatio, stiffness)`) per MD3 Expressive: spatial springs for position/size, effects springs for colour/opacity. Adopt the expressive type scale for the three "emphasis" moments (save state, conflict, first-run) and keep the functional scale everywhere else.
- **Both:** one motion catalogue, one set of names, one set of numbers.

### 15.11 Security architecture (enables P6)

- CSP instead of `null`, with the exact Tauri asset origin and no `unsafe-eval`.
- Typed error codes over the wire (`ERROR_CODE` + `detail`) instead of regex-matching human strings; the UI maps codes to copy.
- Per-source rate-limit buckets for pairing and for authenticated routes.
- PQ hybrid key exchange enabled by preference (`rustls` feature `prefer-post-quantum`, `X25519MLKEM768`), with a pin-scheme field so a future ML-DSA pin can coexist with today's ECDSA pin.

---

## 16. Implementation phases

Each phase is shippable, testable, and independently valuable. Times are effort estimates for one experienced engineer, not calendar promises.

### Phase 0 — Ground truth (2–3 days)

Put the repository under version control; remove ~90 scratch scripts and logs; rotate the Android key and move signing material out of the tree; add `.gitignore`; add CI that runs the four existing check suites. **No product behaviour changes.**

*Exit:* `git log` exists, CI is green, the tree contains no secrets, no scratch files.

### Phase 1 — Correctness and truth (2 weeks)

Room `exportSchema = true` + migration tests; Android `compileSdk`/`targetSdk` 36 with AGP upgrade and behaviour-change review; host DB/I-O decoupling; one version store; corrupt-DB notice in the UI; the autosave debounce window closed to a few hundred ms with a flush on every lifecycle event.

*Exit:* a v4→v5 database upgrades on a real device; a save succeeds while a scan runs; the failure-injection suite runs in CI.

### Phase 2 — The workspace is there (2 weeks)

Tray, close-to-tray, autostart, single instance, resume-from-sleep re-bind; mDNS discovery and editable address; honest connection states (Live / Away / Computer app closed); state-aware onboarding.

*Exit:* close the window, the phone still works; reboot the router, the phone reconnects without re-pairing.

### Phase 3 — Organise from the phone (2.5 weeks)

Rename/move/delete ops with a stale-path guard; path identity so a PC rename is a move; mirror reconciliation by path; conflict copy that explains; one "what is on this phone" model; skip reasons as a list.

*Exit:* create → rename → move → delete → restore a version, all from the phone, with no duplicate downloads.

### Phase 4 — Sync that scales (2 weeks)

Changes endpoint + cursor; scan mtime short-circuit; one OkHttp client; N+1 removal; startup sweep off the main thread; chunked transfer above 64 MiB; bounded, visible background sync.

*Exit:* 1,000 cached documents sync with a single request when nothing changed; warm scan does zero content reads; measured and asserted.

### Phase 5 — The interface system (4 weeks)

Token single source + generated outputs; monolith decomposition; Windows material decision; Android spring motion; the empty/loading/error language; typography pass; accessibility to WCAG 2.2 AA with Narrator and TalkBack; localisation readiness.

*Exit:* token drift impossible; every screen keyboard- and reader-tested; 200 % text verified; contrast measured.

### Phase 6 — Security and PQC (1.5 weeks)

CSP; typed error codes; per-source limits; PQ hybrid KEM; pin scheme versioning; dependency CVE gate; rotating log + diagnostics export; at-rest encryption decision executed.

*Exit:* no unauthenticated disclosure beyond the pin; PQ negotiated when both ends support it, gracefully degraded otherwise; `cargo audit`/`npm audit`/OSV gate in CI.

### Phase 7 — Commercial release (2 weeks)

Authenticode + Play signing; updater on both platforms; licence model and offline licence file; EULA and privacy policy; crash reporting opt-in; store listing; version discipline; user documentation; launch acceptance run.

*Exit:* every gate in `QUALITY_ACCEPTANCE_CRITERIA.md` passes on clean machines and a clean phone.

---

## 17. Dependencies

```
P0 VCS ──▶ every later phase (no diff, no bisect, no rollback)
P1 schema + SDK ──▶ Play submission (P7) and safe updates
P1 DB/I-O split ──▶ P4 scan short-circuit (same code path)
P2 tray ──▶ trust in KEEP mode (P4) and honest "Away" state
P2 discovery ──▶ one-pair-forever promise ──▶ commercial claim
P3 path identity ──▶ mirror rename fix (R-202) and P3 delete/restore
P3 protocol v2 ──▶ P4 changes endpoint (version negotiation must exist first)
P4 one client ──▶ P3 host-interface tests (the fake needs the seam)
P5 tokens ──▶ any visual work that must not drift; also P5 a11y contrast fixes
P6 typed errors ──▶ localisation (R-603) and honest copy (U11)
P6 signing ──▶ P7 store submission (both platforms)
P7 licensing ──▶ pricing decision ──▶ store listing
```

Two hard sequencing rules:
- **No visual polish before Phase 1.** Restyling a screen whose migration can crash on update is spending money on the wrong risk.
- **No new endpoint before protocol negotiation.** Otherwise every later change is a breaking one.

---

## 18. Risks

| # | Risk | Likelihood | Impact | Response |
|---|---|---|---|---|
| X1 | Android SDK 36/AGP upgrade breaks Compose 1.5.14-era tooling | High | High | Do it in Phase 1 alone; upgrade Compose BOM and Kotlin together; verify with `apkanalyzer` |
| X2 | Phone hardware/emulator unavailable for verification again | Medium | High | Make the fake-`Host` seam (15.6) first, so behaviour is testable without a device; record instrumentation runs as evidence |
| X3 | Snapshotging/version policy change loses a user's history | Low | Critical | Migration must copy, not move; verify counts before deletion; keep old directories one release |
| X4 | Tray mode hides the app from a user who expects a window | Medium | Medium | First close shows a one-time explanation with "Quit" beside "Keep running"; a tray tooltip names the state |
| X5 | mDNS blocked on corporate Wi-Fi | High | Medium | Editable address + a manual "find my computer" path; discovery is an optimisation, never a requirement |
| X6 | Token/tray work destabilises the server lifecycle | Medium | High | Add the single-instance guard and a bounded restart first; drive the transitions with the existing E2E harness |
| X7 | Design token generation drifts into a build-time dependency | Low | Medium | Generated files are committed and checked by a test; no runtime dependency |
| X8 | Commercial licensing conflicts with the "no account" promise | Medium | High | Offline signed licence file; publish the constraint before choosing a store |
| X9 | Scope creep from "premium" into features nobody asked for | High | High | Every item traces to an R-#### in `COMPLETE_REQUIREMENTS.md`; anything else is deferred |
| X10 | Polish lands before correctness and the product ships a crash loop | Medium | Critical | Phase order is a gate, not a preference |

---

## 19. Acceptance criteria

The transformation is complete when all of the following are true, each verified by a run whose output is kept.

**Correctness**

1. A v4 Room database upgrades to v5 on a real device without data loss, with a migration test in CI.
2. A save from the phone succeeds while the host is mid-scan (measured: p95 < 1 s under a concurrent scan).
3. Warm scan of an unchanged tree performs zero content reads and completes in < 100 ms for 1,500 files.
4. One version-capture policy: the same file produces identical version rows and disk files whether saved, scanned, restored or deleted.

**Availability**

5. Close the Windows window → the phone still opens a document (tray mode).
6. Reboot the router → the phone reconnects within 10 s without user action.
7. Launch the app twice → the second launch focuses the first; no port conflict.

**Organise**

8. Create, rename, move, delete and restore a version, all from the phone on a real device.
9. Rename a file on the PC that is in a kept share → no duplicate download, no stale row.

**Sync legibility**

10. Every document shows one of five states that a non-technical user can explain back.
11. Every skipped file in a mirror pass has a one-line reason visible in the UI.

**Craft**

12. Contrast measured in the rendered UI on both platforms, both themes: body ≥ 4.5:1, non-text ≥ 3:1.
13. Every screen operable with keyboard only (Windows) and TalkBack (Android); 200 % text with no clipping.
14. No layout shift when a list grows past the fold; no focus ring removed anywhere.
15. One motion catalogue, implemented with springs on Android and matching curves on Windows, and fully disabled under reduced motion.

**Security**

16. No signing material in the tree; `assembleRelease` fails loudly without it.
17. CSP present and enforced; a injected script cannot execute.
18. PQ hybrid key exchange negotiated when the client offers it; classical fallback otherwise; no connection failure on Android 11.
19. `cargo audit`, `npm audit` and an OSV scan gate CI.

**Commercial**

20. Signed MSI and Play-signed AAB; `targetSdk 36` verified from the artifact.
21. Update path works on both platforms from a previous version.
22. EULA, privacy policy and licence validation work fully offline.

---

## 20. Testing strategy

The current suite is respectable in unit coverage and empty where it matters: no UI test on Android, no device run, no migration test, no reachable failure-injection suite. The strategy adds the smallest set of tests that would have caught the defects this audit found.

| Layer | Add | Why |
|---|---|---|
| Host unit/integration | Split `failure_injection_suite` into isolated tests; add the migration/count invariants for versions; add a "no I/O under the lock" guard test | These are the data-integrity guarantees the product sells |
| Host performance | Turn `perf_host_baseline` into assertions (`warm_hash_calls == 0`, `warm_scan_ms < cold/4`) | Prevents the exact regression Review D measured |
| Host end-to-end | Keep `_e2e_host.py`; add tray/lifecycle transitions and the changes endpoint; run in CI against a temporary data dir | Only proof the wire contract holds |
| Android unit | The `Host` fake + `SyncEngine`/`MirrorEngine` tests (outbox, conflict, rename, quota, skip reasons) | The riskiest code is currently untested; Review D H6 |
| Android instrumentation | One smoke suite: launch, pair with a test host, open, edit, save, kill and relaunch | The only way to catch IME, insets, rotation, process death |
| Android migration | Room migration test over a real v4 database file | The highest-consequence unverified path |
| Android UI | Compose tests for the five destinations: state labels, conflict copy, skip reasons | Prevents copy regressions in the screens users read when worried |
| Frontend | Keep the 25; add keyboard/focus tests for the guard dialog and the command palette if one is added | Already good; protect it |
| Accessibility | A scripted contrast + name extraction run against both builds per release | Makes WCAG 2.2 AA a check, not a hope |
| Security | `cargo audit`, `npm audit`, OSV, and a "no secrets in tree" check | Cheap, catches the S1 class permanently |
| Performance budget | Frontend bundle and interaction budgets; host scan budgets | The product's responsiveness is a feature |
| Device matrix | One low-end Android (Android 11), one current Android (16), one 125 % and one 200 % Windows display | The matrix the audits repeatedly could not cover |

**Rule:** every phase adds its tests in the same phase. No phase is "done" with an untested acceptance criterion.

---

## 21. Prioritisation

**Severity order, with dependency constraints applied:**

1. **Secrets and signing (S1, C3)** — today. It is the only finding with an external blast radius.
2. **Phase 0** — version control. Everything else needs rollback.
3. **Phase 1 correctness** — migration, SDK 36, DB/I-O, one version store. A paid product that crashes on update is unsellable.
4. **Phase 2 availability** — tray, discovery, honest states. This is what makes it a product rather than a demo.
5. **Phase 3 organise + mirror identity** — the largest capability gap a user feels daily.
6. **Phase 5 craft and accessibility** — the difference between "works" and "premium"; must follow correctness so it is not spent twice.
7. **Phase 4 scale** — matters at 1,000+ documents; before then it is invisible.
8. **Phase 6 security depth and PQC** — cheap now, essential for enterprise buyers and a 2030 threat model.
9. **Phase 7 commercial** — last, because everything above is what the buyer is actually paying for.

**What is deliberately not in this plan:** accounts, cloud sync, real-time collaboration, binary-format editing, a mobile file manager beyond the workspace, telemetry-on by default, and any feature that requires the user to trust a server the product does not control.
