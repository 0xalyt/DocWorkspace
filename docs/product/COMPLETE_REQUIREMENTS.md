# DocWorkspace — Complete Requirements

**Date:** 4 December 2026
**Scope:** every requirement this product has ever been asked for, every requirement it implies, and the state of each. This is the single source of truth for "what should this do", so that no later change is justified by memory.

**Class codes** (inherited from `PRODUCT_REQUIREMENTS.md` so older reports stay comparable):

| Class | Meaning |
|---|---|
| **1** | Verified — executed with captured evidence |
| **2** | Built, unrun — compiles and is unit-tested, never executed on hardware |
| **3** | Partial — some of the requirement is real, the rest absent |
| **4** | Poor UX — works, but costs the user effort or confidence |
| **5** | Missing — no implementation |
| **6** | Broken — implemented and does not work |
| **7** | Limited by design — deliberately bounded, documented |
| **8** | Decision needed — feasible, direction not chosen |

**Evidence abbreviations:** `SRC` = source inspection; `T` = this session's test runs (see `MASTER_TRANSFORMATION_PLAN.md` §3.1); `E2E` = the project's host harness; `DOC` = prior documentation, treated as a claim.

---

## 1. Connection, trust, reachability (R-1xx)

| ID | Requirement | Win | And | Class | Evidence | Gap / next step |
|---|---|---|---|---|---|---|
| R-101 | The workspace stays reachable when the Windows window is closed | — | — | **5** | SRC: `tauri.conf.json` has no tray, autostart or updater | Phase 2: tray, close-to-tray, autostart, explicit Quit |
| R-102 | The phone finds the Computer again after its address changes | — | — | **5** | SRC: no mDNS/NSD anywhere; stored address only | Phase 2: publish `_docworkspace._tcp`; editable address |
| R-103 | Pairing by QR code | issue | scan | 2 | SRC + E2E (host half) | Phase 2: drive the camera path on a device |
| R-104 | Pairing by typing address, code and fingerprint | show | accept | 2 | SRC; fingerprint grouping fixed | Keep; add a "paste the whole block" path |
| R-105 | Identity pinned, not trusted by CA | cert + DPAPI key | pin compare | 1 (host) / 2 (phone) | SRC, `PinnedTrustManager` correct | Keep exactly as built |
| R-106 | Revoke a device; the next request is refused | full | shows revoked | 1 (host) | E2E: refused after restart | Keep |
| R-107 | Per-device grants per share | full | read-only view | 1 (host) | SRC + E2E | Keep |
| R-108 | Honest connection states a person can name | "Sharing over Wi-Fi" / "Server starting" | Live / Checking / Away | **4** | SRC: no "the Computer app is closed" state exists | Phase 2: three named states, shared copy |
| R-109 | Reach the PC from outside the LAN | — | works over VPN if routed | **8** | `COMPLETE` docs claim VPN-first | Decision: publish VPN-first as the supported answer; no relay |
| R-110 | Survive a Computer reboot without user action | — | — | **5** | SRC | Phase 2: autostart + resume re-bind |
| R-111 | Single instance | — | — | **5** | SRC: no guard; two instances fight for ports | Phase 2 |
| R-112 | Certificate rotation without re-pairing every phone | — | — | **7** | Documented: rotation forces re-pair | Phase 6: overlapping validity window |
| R-113 | Session survives sleep/wake of the PC | — | — | **5** | SRC | Phase 2: re-bind + advertise |

## 2. Browse and organise (R-2xx)

| ID | Requirement | Win | And | Class | Evidence | Gap |
|---|---|---|---|---|---|---|
| R-201 | Rename, move and delete from the phone | full | **none** | **5** | SRC: `ops.rs` accepts only `replace_content` + create kinds | Phase 3 — largest capability gap |
| R-202 | A PC-side rename does not duplicate a kept share | n/a | — | **6** | SRC: `plan()` keys on `fileId` | Phase 3: path identity |
| R-203 | Markdown preview on Windows | **none** | full | **5** | SRC | Phase 5: parity with the phone |
| R-204 | Choose the destination folder when creating | n/a | current folder only | 3 | SRC: `CreateSheet.kt` | Phase 3: folder picker |
| R-205 | Multiple shares, folder or single file | full | lists grants | 1 | E2E | Keep |
| R-206 | Breadcrumbs, Up, folder tree | full | full | 1 / 2 | SRC | Keep |
| R-207 | Search, type filter, sort | full, Ctrl+F | full | 1 / 2 | T: 4 filter + 9 navigation tests | Phase 5: make search scoped, not just local |
| R-208 | Details: name, path, size, revision, hash, capability | full | full | 1 / 2 | SRC | Keep; add "why is this read-only" |
| R-209 | Honest capability badges | yes | yes | 2 | `CapabilitiesTest` | Phase 5: name the format, not the class |
| R-210 | Multi-select and bulk actions | Ctrl/Shift + menu | — | 1 | T: the previously failing test now passes | Phase 5: bulk rename, drag-and-drop |
| R-211 | Open in the default app / reveal in Explorer | both | `FileProvider` | 2 | SRC | Phase 1: drive once on a device |
| R-212 | Missing / host-deleted rows are shown, not hidden | yes | yes | 2 | SRC | Keep |
| R-213 | Create a file with any name and extension | — | sheet | 2 | `NewItemNameTest` | Phase 3: destination + binary honesty |
| R-214 | Create a folder | — | sheet | 2 | SRC | Phase 3: nested creation in one action |
| R-215 | Navigate a 5,000-entry share | cap + `truncated` | subfolders | 3 | SRC: `MAX_LISTED_FILES` | Phase 4: paged inventory |
| R-216 | Understand why a file is not shown | — | — | **5** | SRC | Phase 4: per-file reason surface |

## 3. Read and edit (R-3xx)

| ID | Requirement | Class | Evidence | Gap |
|---|---|---|---|---|
| R-301 | Edit text formats on both platforms | 1 / 2 | T + SRC | Keep |
| R-302 | Find and replace | 1 | SRC | Phase 5: regex and whole-word option |
| R-303 | Undo/redo that survives leaving the document | 3 | SRC: in-memory, 6 steps >200k | Phase 5: bounded history persisted per document |
| R-304 | Autosave that cannot lose a keystroke | **3** | SRC: 0.9 s debounce | Phase 1: flush on every lifecycle event; shrink the window |
| R-305 | Journal the edit before any network call | 1 (design) | SRC: `FileStore.writeSynced` | Keep |
| R-306 | Save-state ladder visible in the editor | 2 | SRC | Phase 5: one shared five-state vocabulary |
| R-307 | Unsaved-changes guard on Windows | 1 | SRC + T | Keep |
| R-308 | Edit a 1.5 MB+ document | **7** | SRC: read-only above the cap | Phase 5: windowed editing or an honest limit note |
| R-309 | Edit binary formats structurally | **7** | Documented | Keep out of scope; say so in the UI |
| R-310 | Markdown parity between platforms | **5** | See R-203 | Phase 5 |
| R-311 | Caret, selection and target restored after process death | 2 | SRC | Phase 1: instrument it on a device |

## 4. Synchronisation (R-4xx)

| ID | Requirement | Class | Evidence | Gap |
|---|---|---|---|---|
| R-401 | An op is never applied twice | 1 | E2E replay | Keep |
| R-402 | A failed write never overwrites a newer file | 1 | E2E stale revision | Keep |
| R-403 | Ambiguous outcomes are resolved, not guessed | 1 | Rust crash-boundary tests | Keep |
| R-404 | Every queued edit survives process death | 2 | SRC + JVM tests | Phase 1: kill/relaunch on device |
| R-405 | Conflict keeps both versions | 1 | E2E | Keep |
| R-406 | Conflict screen explains the conflict | **4** | SRC: body repeats the title | Phase 3: what changed, when, on which device |
| R-407 | Sync cost is independent of library size | **6** | SRC: one `meta` per cached file | Phase 4: changes endpoint |
| R-408 | Background sync is bounded and visible | 3 | SRC: 25 files/sync, deferrable | Phase 4: visible job, stated cadence |
| R-409 | Every skipped document has a reason | **5** | SRC: counts only | Phase 3 |
| R-410 | Rename/move/delete as synced operations | **5** | See R-201 | Phase 3 |
| R-411 | Transfer files above 64 MiB | **7** | SRC: hard ceiling | Phase 4: chunked transfer |
| R-412 | Protocol compatibility across app versions | **5** | SRC: no negotiation | Phase 3: `proto_version` handshake |
| R-413 | "Keep in sync" is truthful about what it does | **4** | SRC: 25 per pass | Phase 4: rename the promise or meet it |

## 5. Storage, backup, recovery (R-5xx)

| ID | Requirement | Class | Evidence | Gap |
|---|---|---|---|---|
| R-501 | Download with verify and atomic promote | 2 | SRC | Phase 1: device run |
| R-502 | Pin for offline; never evicted | 2 | SRC | Keep |
| R-503 | Quota and free-space respected | 1 | 6 tests | Keep |
| R-504 | Eviction never removes pending work | 2 | SRC | Keep |
| R-505 | Mirror a whole share, once or continuously | 2 | SRC | Phase 3/4 |
| R-506 | One "what is on this phone" model | **6** | SRC: two surfaces disagree | Phase 3 |
| R-507 | Restorable versions for every save | **3** | SRC: three divergent policies | Phase 1: one store |
| R-508 | Restore a deleted file | 3 | ≤8 MiB, text only | Phase 1: state the rules; folder delete as a set |
| R-509 | Disk use from versions is bounded and visible | **6** | SRC: uncapped on the save path | Phase 1 |
| R-510 | Survive a corrupt host database with a visible notice | **4** | SRC: quarantined silently | Phase 1 |
| R-511 | Phone can export its own drafts and copies | **5** | SRC | Phase 5 |
| R-512 | Workspace checkpoint export | **5** | SRC | Phase 5 |
| R-513 | Storage figures are accurate | 3 | SRC: `backups_bytes` sums recorded sizes | Phase 1: walk, or state the estimate |

## 6. Platform, design, accessibility (R-6xx)

| ID | Requirement | Class | Evidence | Gap |
|---|---|---|---|---|
| R-601 | One design-token source for both platforms | **5** | SRC: two hand-maintained sets | Phase 5: `tokens.json` + codegen + staleness test |
| R-602 | WCAG 2.2 AA, measured in the rendered UI | **3** | SRC: tokens chosen for it, never measured | Phase 5 |
| R-603 | Localisation-ready strings and RTL-safe layout | **5** | SRC: all strings inline | Phase 5: extract, do not translate |
| R-604 | One motion catalogue, implemented natively | **3** | SRC: CSS curves; Android single tween | Phase 5: springs per MD3 Expressive |
| R-605 | Windows material and frame decision | **8** | SRC: native decorations, no effects | Phase 5: Mica + fallback, or stay native deliberately |
| R-606 | Multiple documents open at once (Windows) | **8** | SRC: one document at a time | Phase 5 if approved |
| R-607 | Light / dark / system | 1 / 2 | T (theme tests) | Keep |
| R-608 | Adaptive layout across phone, foldable, tablet | 2 | SRC: rail ≥600 dp, two-pane ≥1000 dp | Phase 5: drive on a device |
| R-609 | Reduced motion honoured | 1 / 3 | SRC both; CSS complete | Phase 5: verify Android animator scale |
| R-610 | Keyboard access and focus containment | 3 | SRC + T | Phase 5: Narrator run |
| R-611 | 200 % text without clipping | **5** | Never exercised | Phase 5 |
| R-612 | Windows High Contrast / forced colours | 3 | CSS branches exist | Phase 5: render it |
| R-613 | Touch targets ≥48 dp | 3 | Tokens exist | Phase 5: measure |
| R-614 | In-app accessibility statement | **5** | — | Phase 5 |
| R-615 | Status conveyed by more than colour | 3 | Dot + word in most places | Phase 5: audit the exceptions |

## 7. Security and privacy (R-7xx)

| ID | Requirement | Class | Evidence | Gap |
|---|---|---|---|---|
| R-701 | No signing material in the source tree | **6** | `.jks` + `keystore.properties` present | Phase 0: rotate and remove |
| R-702 | Content-Security-Policy enforced | **6** | `"csp": null` | Phase 6 |
| R-703 | Signed Windows binaries | **6** | Unsigned MSI/EXE | Phase 7 |
| R-704 | Play-signed Android release | **6** | Local key, in tree, `targetSdk 34` | Phase 0/7 |
| R-705 | Pairing cannot be denied by a third party | **3** | Global lockout | Phase 6: per-source buckets |
| R-706 | Unauthenticated endpoints disclose the minimum | **4** | `/v1/health` returns name, id, fingerprint, port | Phase 6 |
| R-707 | Rate limits per source on authenticated routes | **5** | SRC | Phase 6 |
| R-708 | Token expiry policy | **8** | Deliberately none | Phase 6: decide, document |
| R-709 | Data at rest protected | **8** | Plaintext DBs and cache | Phase 6: decide (SQLCipher) |
| R-710 | Post-quantum hybrid key exchange | **5** | `rustls 0.23` with PQ available, not preferred | Phase 6: `prefer-post-quantum` |
| R-711 | Pin scheme is future-proof | **5** | Pin is a bare hex digest | Phase 6: scheme-tagged pin |
| R-712 | Dependency vulnerability gate | **5** | No audit | Phase 6 |
| R-713 | Persistent diagnostics and export | **5** | `eprintln!` only | Phase 6 |
| R-714 | Typed error codes, not parsed strings | **5** | `errorText` regex-maps messages | Phase 6 |
| R-715 | No telemetry by default | 1 | SRC: none exists | Keep; state it in the policy |

## 8. Release and commercial (R-8xx)

| ID | Requirement | Class | Evidence | Gap |
|---|---|---|---|---|
| R-801 | `targetSdk 36` (Play, since 31 Aug 2026) | **6** | `targetSdk 34`, `compileSdk 34` | Phase 1 |
| R-802 | Room schema exported; migrations tested | **6** | `exportSchema = false`, v5 | Phase 1 |
| R-803 | Release build shrunk and probably obfuscated | **3** | `minifyEnabled false` | Phase 1 |
| R-804 | Update channel on both platforms | **5** | No updater config | Phase 7 |
| R-805 | Licence model, validated offline | **5** | None | Phase 7: signed licence file |
| R-806 | EULA and privacy policy | **5** | None | Phase 7 |
| R-807 | Crash reporting, opt-in, off by default | **5** | None | Phase 7 |
| R-808 | Diagnostics export and version string in-app | **5** | None | Phase 6 |
| R-809 | Version discipline (`versionCode`, MSI version) | **3** | `versionCode 1` | Phase 7 |
| R-810 | User documentation | **3** | Good engineering docs, no user docs | Phase 7 |
| R-811 | Store listing and screenshots from a real device | **5** | None | Phase 7 |
| R-812 | Reproducible builds / CI | **5** | No VCS, no CI | Phase 0 |

## 9. Requirement traceability

Requirement counts by class:

| Class | Count | Meaning for the plan |
|---|---|---|
| 1 | 14 | Verified; protect with regression tests, change only with evidence |
| 2 | 20 | Built and unrun; Phase 1 device/instrumentation runs promote these |
| 3 | 17 | Partial; each is a named phase item |
| 4 | 6 | Works but costs confidence; mostly copy and state modelling (Phases 2–4) |
| 5 | 27 | Missing; the bulk of Phases 2–7 |
| 6 | 8 | Broken or release-blocking; Phase 0–1 |
| 7 | 5 | Deliberate; must be stated in the UI, not only in docs |
| 8 | 4 | Decisions the plan requires before implementation |

Every item in `MASTER_TRANSFORMATION_PLAN.md` §16 maps to at least one ID above. No phase may add work that does not trace to an ID here without amending this document first.
