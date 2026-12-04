# DocWorkspace — Architecture Review

**Date:** 4 December 2026
**Basis:** full read of the Windows Rust backend, the Windows React frontend, the Android Kotlin application, and six executed check suites. Findings marked *measured* come from the project's own probe on this machine.

---

## 1. Current architecture

### 1.1 Windows host (Rust)

```
Tauri window (React)  ──invoke──▶  commands.rs  ──▶  index.rs / ops.rs / settings
                                        │                  │
                                   identity.rs        db.rs  (Mutex<Connection>)
                                   secure_store.rs         │
                                        │             SQLite (WAL, FULL)
                                   server.rs               │
                            axum + hyper + rustls     backups/<file_id>/<rev>.blob
                                        │
                                    Android over HTTPS (LAN)
```

**Layers as built**

| Module | Responsibility | Size signal |
|---|---|---|
| `lib.rs` | startup ordering, background reconcile loop, command registration | — |
| `db.rs` | one `Mutex<Connection>`, `read()` opens a fresh connection per call | small |
| `index.rs` | roots, scan, path→row mapping, versions, tombstones | largest |
| `ops.rs` | the write state machine: intent → apply → finalize, conflicts | large |
| `server.rs` | HTTP routes, auth, pairing, rate limiting | large |
| `recovery.rs` | startup sweep, rolled-back ops, unknown list | medium |
| `identity.rs` | certificate generation/storage, device tokens, `device_name` | medium |
| `paths.rs` | containment rules | small, high value |
| `util.rs` | hash, atomic write, `ReplaceFileW`, dir flush | small, high value |
| `commands.rs` | the Tauri surface (desktop-only actions) | large |

**Wire contract** (`proto_version` constant, no negotiation): `GET /v1/health`, `POST /v1/pair`, `GET /v1/roots`, `GET /v1/tree`, `GET /v1/files` (5,000 cap), `GET /v1/file/:id`, `GET /v1/file/:id/content`, `POST /v1/ops`, `GET /v1/ops/query`, `GET /v1/conflicts`.

### 1.2 Android

```
MainActivity ─▶ AppController (application-scoped)
                    ├─ Repository  ──▶ Room (8 entities, v5)
                    │      ├─ FileStore (journal, cache, drafts)
                    │      ├─ SecureStore (EncryptedSharedPreferences)
                    │      └─ HostApi (own OkHttpClient per instance!)
                    ├─ SyncEngine  (outbox, pull, conflicts)
                    ├─ MirrorEngine (whole-share ONCE / KEEP)
                    └─ SyncWorker  (WorkManager, 15 min, UNMETERED)
```

### 1.3 Data model (the parts that matter)

- **Host:** `roots`, `files` (with `deleted` tombstones and `rev`), `versions`, `ops` (ledger with terminal states), `devices` (hashed tokens), `conflicts`, `pairing_sessions`.
- **Phone:** `CacheEntry` (rev, hash, pinned, hostDeleted), `Draft` (text + base rev + version), `Outbox` (op id, kind, payload, attempts), `Conflict`, `MirrorEntity`, `MirrorFile`.

### 1.4 The write path (the crown jewel)

```
phone: journal draft (fsync) → enqueue op(op_id) → POST /v1/ops
host:  INSERT ops(INTENT_RECEIVED)  ──▶ backup version ──▶ temp write ──▶ fsync
       ──▶ verify temp hash ──▶ re-verify target hash ──▶ ReplaceFileW
       ──▶ flush dir ──▶ UPDATE files(rev) ──▶ UPDATE ops(APPLIED)
crash: finalize_if_disk_proves() — apply only if disk hash == intent hash
       AND rev/base_rev consistent; otherwise leave undecided and answer the
       phone's query honestly
```

This is correct and must be preserved. Every proposal below avoids touching it except to shorten the *time* the database lock is held.

---

## 2. Assessment by quality attribute

| Attribute | Rating | Basis |
|---|---|---|
| Data integrity | **Excellent** | Ledger, `base_hash` proof, atomic replace, conflict copies, honest unknown-outcome |
| Path safety | **Excellent** | Five containment implementations, all correct; tested |
| Transport identity | **Good** | Pinning correct; hostname bypass justified; PQ not negotiated |
| Concurrency design | **Weak** | One connection behind one mutex, held across I/O |
| Scalability with corpus | **Weak** | Full re-hash per pass; O(n) metadata pulls |
| Lifecycle / availability | **Missing** | No tray, autostart, discovery, or single-instance guard |
| Testability | **Mixed** | Strong pure-helper tests; no seam for `SyncEngine`/`MirrorEngine`; ignored failure suite |
| Maintainability of UI | **Weak** | 1.5–1.8 kloc screens; 5.4 kloc of CSS with order-dependent overrides |
| Observability | **Missing** | `eprintln!` only; no log file, no version string, no export |
| Platform integration | **Basic** | Native frame, no material, no updater, no tray |

---

## 3. Problems, with evidence and consequence

### A1 — One connection, one lock, filesystem I/O inside it

`db.rs` holds `Mutex<Connection>`. `index.rs::scan_root` opens `unchecked_transaction()`, then calls `record_safety_snapshot`, which does `std::fs::copy` + `sync_all` **per file**, inside the transaction. `ops::apply` takes the guard at the top and performs three hashes, a full-file backup copy, a temp write, an fsync and an atomic replace before releasing it. `busy_timeout` is 5 s.

**Consequence:** a phone save during a scan or during another save waits 5 s and then fails. Measured basis: a 1,501-file scan takes 4.3 s cold; a 10,000-file first scan therefore holds the writer for ~30 s while copying.

**Change:** hash and copy outside any lock; take the connection only for statements; never call `blake3_file`, `std::fs::copy`, `ReplaceFileW` or `sync_all` while holding it. Add a test-only flag that panics if the guard is held across I/O.

### A2 — Re-hash everything, every 60 s

`scan_root` calls `util::blake3_file` for every candidate with no `(size, mtime)` comparison. Measured: `warm_scan_ms 1127.76` with `warm_scan_changed: 0`.

**Consequence:** continuous full read of the workspace forever; linear in corpus, so a real folder makes the app the busiest process on the machine.

**Change:** compare `(size, mtime)` against the index first; hash only on mismatch; keep the existing re-stat-inside-the-lock guard; lengthen the interval adaptively when passes find nothing; consider `ReadDirectoryChangesW` later.

### A3 — No lifecycle

`tauri.conf.json`: no `trayIcon`, no autostart plugin, no updater, `decorations: true`, `security.csp: null`. `lib.rs::run` starts the server then the window; closing the window ends the process.

**Consequence:** the product's premise ("the workspace is there") is false.

**Change:** a `lifecycle` module owning server start, tray, close-to-tray, autostart, resume-from-sleep re-bind, single-instance, and bounded restart. The window becomes a *view* of a running workspace, not the workspace itself.

### A4 — No discovery, no protocol negotiation

No mDNS/NSD; the phone stores an address. `proto_version` is a constant compared for equality in places, not negotiated.

**Consequence:** a DHCP change requires re-pairing; and every future endpoint is a breaking change.

**Change:** publish `_docworkspace._tcp` (host id + fingerprint); accept `X-Proto-Version` and answer with the highest common; all new endpoints additive.

### A5 — O(n) sync and O(n) connections

`pullChanges` calls `client.meta()` per cached file. `Repository.requireApi()` → `api()` → `new HostApi(...)` → `new OkHttpClient(...)` per request. `device_name()` opens a connection per row; `device_can_access` per root.

**Consequence:** 1,000 cached documents = 1,000 requests per sync; every UI tap pays a TLS handshake; Activity construction opens dozens of connections.

**Change:** one `Transport` with one client per host fingerprint; a `changes` endpoint with a cursor; joins instead of per-row lookups; a small read pool instead of a connection per call.

### A6 — Three version stores, one policy

`backup_version` (uncapped, no dedupe) vs `store_version_file` (8 MiB cap, dedupe) vs `record_safety_snapshot` (same, transaction-scoped). Two prune functions.

**Consequence:** a 200 MB document saved three times costs 600 MB while a scan would never snapshot it at all — the disk cost and the safety come from different code paths.

**Change:** `versions::capture` and `versions::capture_in`, one policy, one cap, one keep count, one prune, made a setting.

### A7 — Two design systems

1,461-line CSS token layer over a 3,918-line base sheet, with an explicit "these are the winning values" override block; and a 339-line Compose palette. No shared source, no drift detection.

**Consequence:** an interface cannot be reviewed or changed once; visual parity is a hope.

**Change:** `design/tokens.json` generating both outputs, with a staleness test.

### A8 — Monolith UI modules

`Browse.tsx` 1,814; `BrowseScreen.kt` 1,547; `EditorScreen.kt` 1,512; `OnboardingScreen.kt` 830; `Settings.tsx` 920; all ten Kotlin screens plus `Components.kt` (955).

**Consequence:** every change is a high-risk review; the two most-used screens are the two hardest to change safely.

**Change:** split by responsibility (no behaviour change in the split commit), with the pure logic extracted first so it can be tested.

### A9 — No test seam around the engines

`SyncEngine` and `MirrorEngine` take concrete `AppDatabase`, `FileStore`, `HostApi`. `grep -rln "SyncEngine\|MirrorEngine" app/src/test` returns nothing.

**Consequence:** 1,088 lines of the riskiest logic (outbox, conflict, quota) are untested; Review B's guarantees have no gate.

**Change:** a `Host` interface, an injectable `FileStore` root, Room in-memory; then one test per rule in the class documentation.

### A10 — Observability

`eprintln!` throughout; no log file; no version string in either UI; no diagnostics export.

**Consequence:** a field bug is unreportable; a quarantined database is invisible.

**Change:** rotating file log, a status payload that carries the last destructive self-heal, version + build in Settings, one-button diagnostics export.

---

## 4. Proposed architecture (target)

### 4.1 Host

```
                 ┌──────────────── lifecycle (tray, autostart, single instance) ───────────────┐
                 │                                                                             │
 window (React) ─┴─ invoke ─▶ commands ─▶ service layer ──▶ { index, ops, versions, identity }   │
                                              │                          │                      │
                                              │                     db::Pool (2 readers + writer)│
                                              │                          │                      │
                                              └──▶ scan (mtime-first) ───┴──▶ versions (one)    │
                                                                                                │
   server (axum) ─▶ auth ─▶ rate-limit ─▶ handlers ─▶ service layer ────────────────────────────┘
        │                                     │
        └── mDNS advertise ───────────────────┴── changes feed, protocol negotiation
```

Rules the target enforces:

1. **No filesystem or hash call while a connection is borrowed.** Period.
2. **Statements are the only reason to hold a connection.**
3. **Every write path uses one version store.**
4. **Every new endpoint is additive and version-negotiated.**
5. **The window is a client of the service layer, not the owner of the process.**

### 4.2 Phone

```
MainActivity ─▶ AppController ─▶ use cases ─▶ Repository ─▶ { Room, FileStore }
                                    │              │
                                    │              └─▶ Host (interface)
                                    │                     └─ Transport (1 client / fingerprint)
                                    ├─ SyncEngine
                                    └─ MirrorEngine
```

The `Host` interface is the single most valuable change on this side: it makes the engines testable, and it decouples "what to do" from "how to talk".

### 4.3 Shared protocol (v2, additive)

| Endpoint | Purpose | Compatibility |
|---|---|---|
| `GET /v1/changes?since=…&root=…` | one request per sync | new; old phones ignore it |
| `POST /v1/ops` with `kind: rename \| move \| delete` | organise from the phone | new kinds; old hosts reject with a typed code the phone shows honestly |
| `GET /v1/host` (authenticated) | name, id, port | new; `/v1/health` reduced to `{ok, proto_version, fingerprint}` |
| `X-Proto-Version` header | negotiation | additive |

`proto_version` becomes a **minimum-common** negotiation, not an equality check.

---

## 5. Migration strategy

1. **Additive first.** New endpoints and kinds ship behind negotiation; nothing is removed until a release has passed.
2. **Dual-path for the version store.** New `versions::capture` writes the same rows and layout as today, so an older host reading the same directory still works; the old functions are deleted only after a release.
3. **Schema.** Room: `exportSchema = true`, then a test per migration from 4→5 and 5→6. Host SQLite: additive `ALTER TABLE` only, with a `schema_version` row and a tested upgrade path.
4. **`path_id`.** Add nullable, backfill from `file_id`, keep both during one release, then make it the key for mirror and cache.
5. **Tray.** Ships off by default for one beta, then on by default with a one-time explanation. A user who expects a window must never be surprised.
6. **Tokens.** Generated files are committed; the build fails when they are stale. No runtime dependency.
7. **Monolith splits.** Pure extraction first, then behaviour. A split commit changes no strings, no styles and no tests.

---

## 6. Decisions recorded (ADR-style)

| # | Decision | Options | Recommendation | Why |
|---|---|---|---|---|
| D1 | Windows frame | native decorations / custom titlebar + Mica | **Native + Mica via `windowEffects`, solid fallback** | Zero risk on Windows 10; material without owning the frame |
| D2 | Android motion | tween / MD3 Expressive springs | **Springs, expressive subset** | The platform's own physics; cheaper than a custom curve |
| D3 | Sync transport | per-file / changes feed | **Changes feed + cursor, per-file as fallback** | O(1) instead of O(n); enables honest "up to date" |
| D4 | Discovery | none / mDNS / manual only | **mDNS with manual override** | Fixes the most common failure without a server |
| D5 | Organise from the phone | desktop-only / op kinds | **Op kinds with a stale-path guard** | The phone must be self-sufficient |
| D6 | Token lifetime | infinite / short + refresh | **Infinite, revocable — documented** | Offline access is the product; a refresh token needs the PC present |
| D7 | At-rest encryption | plaintext / SQLCipher | **Decide before Phase 6; recommend SQLCipher for the phone only** | The phone leaves the house; the PC is already user-locked |
| D8 | Localisation | none / extract now, translate later | **Extract now** | Cheap while the string count is ~600; expensive after |
| D9 | Tray default | off / on | **On, with a one-time explanation** | The product's premise requires it |
| D10 | Licence model | subscription / one-time | **One-time, offline signed file** | Consistent with "no account, no cloud" |

---

## 7. What must not change

Restating so no refactor damages the product's actual value: the operation ledger and its terminal states; `finalize_if_disk_proves`; the write-path ordering; `paths` containment; the pinned trust manager; WAL + `synchronous=FULL`; `hard_link` for create; Android's monotonic draft versioning; the honest capability labels.

Any proposal that requires weakening one of these is rejected on sight, regardless of how much simpler it looks.
