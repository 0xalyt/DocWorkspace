# DocWorkspace — Product Architecture (as built)

**Status:** current-state description, written 3 December 2026 for Phase 1 of the
completion programme.
**Rule of evidence:** every statement below was read from source in this
workspace during the audit, not carried over from an earlier report. Where a
claim comes from a previous document rather than the code, that is said
explicitly.

---

## 1. Shape of the system

DocWorkspace is two applications and no server in the middle.

- **Windows** is the *host and the source of truth*. It owns the files, the
  index, the version history, the trust anchors and the device list.
- **Android** is a *client with a durable local journal*. It may hold incomplete
  information (cache, drafts, queued operations) but it never claims something
  reached the PC until the PC said so.

There is no account, no cloud, no relay. The only channel is HTTPS from the
phone to the PC on the local network, authenticated by a pinned certificate and
a per-device bearer token.

```
                         ┌──────────────────────── Windows PC ───────────────────────┐
                         │                                                            │
  ┌──────────────┐       │  ┌──────────────┐   invoke    ┌─────────────────────────┐  │
  │  Android     │       │  │ React UI     │────────────▶│ Tauri commands (Rust)   │  │
  │  Compose UI  │       │  │ (webview)    │◀────────────│ commands.rs             │  │
  └──────┬───────┘       │  └──────────────┘   events    └───────────┬─────────────┘  │
         │               │                                            │                │
         │               │                                 ┌──────────▼─────────────┐  │
         │               │                                 │ index.rs (grants,      │  │
         │               │                                 │ tree, capabilities)    │  │
         │               │                                 └──────────┬─────────────┘  │
         │  HTTPS + pinned cert + Bearer token                        │                │
         │  /v1/health /pair /roots /tree /files /file/:id             │                │
         │  /file/:id/content /ops /ops/query /conflicts               │                │
         ├──────────────────────────────────────────────▶┌────────────▼───────────┐    │
         │                                               │ server.rs (axum, TLS)  │    │
         │                                               └────────────┬───────────┘    │
         │                                                            │                │
         │                                               ┌────────────▼───────────┐    │
         │                                               │ ops.rs (idempotent     │    │
         │                                               │ writes, conflicts)     │    │
         │                                               └──────┬──────────┬──────┘    │
         │                                                      │          │           │
         │                                          ┌───────────▼──┐  ┌────▼─────────┐ │
         │                                          │ filesystem   │  │ db.rs SQLite │ │
         │                                          │ (approved    │  │ roots/files/ │ │
         │                                          │  roots only) │  │ versions/ops │ │
         │                                          └──────────────┘  └──────────────┘ │
         └────────────────────────────────────────────────────────────────────────────-┘
```

### Android internal shape

```
 MainActivity → App() ─ AppController (app state: host, tab, editing, sync status)
                        │
                        ├── OnboardingScreen ── Repository.pair() ── HostApi.pair()
                        ├── HomeScreen     ─┐
                        ├── BrowseScreen   ├─ Repository ── Room (v5) ── FileStore (app files dir)
                        ├── EditorScreen   │                 └── HostApi (OkHttp + PinnedTrustManager)
                        ├── OfflineScreen  │                        └── SyncEngine  (edits, creates, pull)
                        ├── ConflictsScreen│                        └── MirrorEngine (whole-share keep)
                        ├── StorageScreen  │
                        └── SettingsScreen ┘
                                           SyncWorker (WorkManager, periodic + one-shot)
                                           SecureStore (Keystore-wrapped token)
```

---

## 2. Components and responsibilities

### Windows

| Module | Lines | Responsibility | Notes from source |
|---|---:|---|---|
| `src-tauri/src/server.rs` | 875 | axum router, TLS, auth middleware, all HTTP handlers | 10 routes; `MAX_LISTED_FILES = 5000`; binds a port in 47821–47840 |
| `src-tauri/src/ops.rs` | 1666 | idempotent apply of remote writes, conflict copies, creation | op kinds: `replace_content`, `create_file`, `create_folder` only |
| `src-tauri/src/index.rs` | 1687 | grants, traversal-safe resolution, tree, flat inventory, capabilities, version snapshots | `list_files_flat` walks the share in one request |
| `src-tauri/src/commands.rs` | 553 | Tauri commands for the desktop UI | includes `rename_entry`, `move_entry`, `delete_entry` — desktop-only |
| `src-tauri/src/recovery.rs` | 337 | startup sweep of temp files, rolled-back ops | referenced by prior reports as 1 verified path |
| `src-tauri/src/identity.rs` | 227 | self-signed cert + DPAPI-sealed private key, token hashing | token revocation survives restart |
| `src-tauri/src/db.rs` | 331 | SQLite schema + migrations | 8 tables: roots, files, versions, ops, devices, pairing_sessions, conflicts, resource_devices |
| `src-tauri/src/paths.rs` | 161 | containment checks | traversal refusal is a verified host behaviour |
| `src/views/*.tsx` | ~4.4k | desktop workspace UI | Home, Browse, Editor, Devices, Activity, Settings |
| `src/design-system.css` | 1461 | token/component layer | refinements appended after `index.css` (3918 lines) |

### Android

| Module | Lines | Responsibility | Notes from source |
|---|---:|---|---|
| `ui/AppController.kt` | 316 | app-level state: host, connection, tab, edit target, sync status, notices | `Tab`: Home, Files, Offline, Resolve, Settings, Storage(hidden) |
| `data/Repository.kt` | 758 | the single façade over Room, filesystem and network | drafts, outbox, ports, conflicts, storage, mirror wrappers |
| `sync/SyncEngine.kt` | 680 | push queued ops, pull host changes, reconcile creates, conflicts | `KIND_CREATE_FILE`, `KIND_CREATE_FOLDER`, `replace_content` |
| `sync/MirrorEngine.kt` | 408 | whole-share download; ONCE / KEEP | a process-wide `Mutex` serialises every mirror pass |
| `sync/SyncWorker.kt` | 82 | WorkManager scheduling | periodic; no foreground service |
| `data/AppDatabase.kt` | 108 | Room v5 + four explicit migrations | `exportSchema = false` — no schema JSON exists |
| `net/HostApi.kt` | 209 | HTTP calls | OkHttp + pinned trust |
| `net/PinnedTrustManager.kt` | 45 | certificate pin | hostname verification deliberately disabled (SAN cannot track DHCP) |
| `ui/EditorScreen.kt` | 1512 | text editor, find, undo, autosave, states | ≤1.5 MB editable (`Capabilities.MAX_EDITABLE_BYTES`) |

---

## 3. Wire protocol (as implemented)

All routes except `/v1/health` and `/v1/pair` require `Authorization: Bearer
<device token>` and are scoped to the roots granted to that device.

| Method + path | Purpose | Auth |
|---|---|---|
| `GET /v1/health` | liveness + `proto_version` | none |
| `POST /v1/pair` | six-digit code → device token | pairing code |
| `GET /v1/roots` | granted roots | token |
| `GET /v1/tree` | one folder level | token |
| `GET /v1/files` | flat recursive inventory, capped at 5,000 | token |
| `GET /v1/file/:id` | metadata (rev, hash, size, capability) | token |
| `GET /v1/file/:id/content` | bytes | token |
| `POST /v1/ops` | one idempotent operation | token |
| `POST /v1/ops/query` | "did my op apply?" | token |
| `GET /v1/conflicts` | open conflicts | token |

**Missing from the wire on purpose of history:** there is no route for rename,
move, delete or folder management. Those exist only as desktop Tauri commands
(`commands.rs`), so the phone cannot perform them at all. This is the single
largest capability asymmetry in the product.

---

## 4. Persistence

### Windows (`db.rs`)

`roots` (grant, recursive/flat, access mode, paused) · `files` (file_id, root,
rel_path, size, rev, hash, missing) · `versions` (bounded snapshots) · `ops`
(op_id, device, file, base_rev, state, intent_hash, base_hash — the ledger) ·
`devices` (token hash, last seen, revocation) · `pairing_sessions` ·
`conflicts` · `resource_devices` (per-device grants).

### Android (Room v5)

`hosts` (address, pinned fingerprint) · `cache_entries` (file_id, rev, hash,
local path, pinned, acknowledged, hostDeleted) · `drafts` (content, baseRev) ·
`outbox` (opId, kind, frozen payload, state, attempts, lastAttemptAt,
rootId/dirPath/fileName for creates) · `conflicts` · `mirrors` (per-share job:
mode, state, counts, bytes, message).

Migrations 1→2, 2→3, 3→4, 4→5 are all additive `ALTER TABLE`/`CREATE TABLE`;
none drops data. `exportSchema = false` means no schema history is checked in,
so no migration can be validated against a generated schema and none is covered
by an automated migration test.

---

## 5. Data flows

### 5.1 Edit on Android → real Windows file

```
EditorScreen (debounced 0.9 s, or on stop/close)
  → Repository.saveDraftAndQueue
      → FileStore.writeSynced        (bytes + fsync to the journal file)
      → DraftEntity                  (durable even if the process dies)
      → OutboxEntity(state=QUEUED, kind=replace_content, baseRev, content)
  → SyncEngine.syncPending
      → HostApi.pushOp(opId, fileId, baseRev, baseHash, contentHash, content)
          → server.rs /v1/ops
              → authz: device live? root granted? edit allowed? not paused?
              → ops::apply
                  → ledger INSERT on op_id (idempotency key)
                  → stale base_rev/base_hash? → CONFLICT + write_conflict_copy
                  → temp file  .dw-<op>.tmp, write, sync_all, blake3 verify
                  → atomic_replace, then directory sync
                  → version snapshot (bounded)
                  → op state APPLIED
          → APPLIED
      → cache entry acknowledged, draft cleared, DocumentState RECONCILED_WITH_HOST
```

"Saved to Windows" is only reachable through the reconciled state
(`DocumentStateResolver`); no optimistic label exists.

### 5.2 Create on Android

`Repository.queueCreateFile/queueCreateFolder` → outbox row with
`kind=create_file|create_folder`, `rootId`, `dirPath`, `fileName` →
`ops::create` on the host (validates kind, Windows-safe name, collision,
`EDIT` grant) → host allocates `file_id` + rev → `SyncEngine.reconcileCreate`
replaces the local placeholder id. Offline creation is the same path with the op
sitting in `QUEUED`.

### 5.3 Pull PC-side change

`SyncEngine.pullChanges` asks `/v1/file/:id` per cached document (no batch
endpoint), skips any file with a draft or active outbox op, verifies size/hash,
writes temp → promote → updates the cache entry.

### 5.4 Whole-share mirror

`MirrorEngine.plan` = `/v1/files` + local cache/draft/outbox sets → pending list
by rev/hash/size/missing-bytes → `roomBytes` from quota and free disk.
`start` writes the job row *then* runs. `runLocked` per file:
`StoragePolicy.canPrepare` → whole download ≤64 MiB or ranged resumable download
above it → size check → promote → cache row
(pinned) → progress persisted per confirmed chunk/file. Three consecutive failures pause.
`keepUp(25)` runs on every sync for `KEEP` jobs; `PAUSED` is respected,
`CANCELLED` is excluded by `MirrorDao.keepers()`. Files the PC no longer lists
are flagged `hostDeleted` — never deleted locally.

### 5.5 Crash recovery

| Failure | Recovery | Where |
|---|---|---|
| Phone killed mid-push | `requeueStale()` returns `SYNCING` → `QUEUED`; same op id replays idempotently | `OutboxDao` |
| Phone killed mid-download | small `.part` deleted/overwritten; large `.part` resumes only from fsynced progress and unconfirmed bytes are truncated | `FileStore`/`HostApi`/`MirrorEngine` |
| Phone killed mid-mirror | `parkRunning()` marks `RUNNING` → `PAUSED` | `MirrorDao`, `MirrorEngine.recover` |
| Phone loses the Room draft row but the journal file survived | `recoverOrphanDrafts()` rebuilds it | `Repository` |
| Host dies mid-write | temp file unverified → discarded; ledger decides on restart | `ops.rs`, `recovery.rs` |
| Host dies after write, before reply | phone asks `/v1/ops/query`; `finalize_if_disk_proves` decides | `ops::query`, `Outcome::InProgress` |
| Simultaneous edit | conflict copy written beside the original, both preserved | `write_conflict_copy` |

---

## 6. Invariants the architecture intends to hold

| # | Invariant | Enforced by |
|---|---|---|
| I1 | No path from the network escapes an approved root | `paths.rs`, `index::resolve_target` |
| I2 | A write is refused on a paused or View-only grant before bytes are decoded | `push_op` early checks |
| I3 | An operation id applies at most once | `ops` ledger primary key |
| I4 | A stale base revision never overwrites; it becomes a conflict copy | `ops::apply` |
| I5 | Document bytes are fsynced and hash-verified before the target is replaced | temp + blake3 + `atomic_replace` |
| I6 | The phone never claims "Saved on PC" without host confirmation | `DocumentStateResolver` |
| I7 | Local drafts and queued ops are never replaced by a pull or a mirror | `pullChanges`, `MirrorEngine.plan` |
| I8 | Partial transfers are never presented as available files | `.part` + promote |
| I9 | A PC-deleted file is flagged, not deleted, on the phone | `hostDeleted` |
| I10 | Only one mirror pass touches the transfer path at a time | `MirrorEngine.gate` |
| I11 | Revocation takes effect on the next request and survives restart | `authorize` |
| I12 | No cleartext fallback | Android network security config + host TLS only |

These invariants are the product's actual value. Any future change must state
which invariant it preserves.

---

## 7. Trust boundary

```
untrusted network
      │  (1) TLS with the PC's self-signed cert, pinned by fingerprint at pairing
      ▼
server.rs ── (2) bearer token, hashed at rest, bound to a device row
      │      (3) per-root grant, per-device, with access mode and paused flag
      ▼
ops.rs / index.rs ── (4) containment resolver, Windows-safe naming
      ▼
filesystem inside the approved root
```

Deliberate properties: no hostname verification (DHCP addresses change), no
cloud broker, no token expiry. Known gaps are listed in
`docs/security/SECURITY_AUDIT.md` and re-confirmed in the gap audit:
`csp: null`, an in-tree release keystore, a global (not per-source) pairing
lockout, plaintext databases, no per-source rate limiting.

---

## 8. Structural weaknesses (architecture, not bugs)

1. **Capability asymmetry.** Rename/move/delete/organise exist on the desktop
   only; the protocol has no operation for them. Users who live on the phone
   cannot tidy a share at all.
2. **No discovery, no tray.** The host is foreground-only and advertises no
   mDNS name, so "pair once" is true only while the window stays open and the PC
   keeps its address.
3. **One metadata request per cached document** on pull. Fine for tens of
   documents, linear network cost for thousands — and the new whole-share
   mirror makes thousands reachable.
4. **Partial large downloads have no age-based cleanup.** Ranged transfer
   works and Storage exposes/deletes interrupted partials, but stale partials
   are not reclaimed automatically.
5. **Mirror keys on `file_id`, not on path.** A rename on the PC makes the old
   row `hostDeleted` and the new file a fresh download: correct bytes, duplicate
   pinned copies, confusing Offline list.
6. **No schema export, no migration test.** Room validates at runtime only; the
   first 4→5 upgrade on a real device is unexercised.
7. **Two independent sync schedulers in spirit, one in fact.** `keepUp()` is
   called from `syncNow`, which is right, but WorkManager's 15-minute floor plus
   Doze means "new files arrive on their own" is best-effort, not a promise.
8. **Design tokens now exist twice** (Compose and CSS) with no shared source;
   drift is a matter of time, not risk.

---

## 9. Extension points for planned work

- **Organise operations (rename/move/delete from the phone):** extend
  `ops.rs` kinds, add outbox kinds (the column already exists), and reuse the
  ledger for idempotency; `index::resolve_target` already gives containment.
- **Tray / auto-start:** Tauri tray icon owning the server lifetime; the server
  is already decoupled from a visible window.
- **Discovery:** mDNS advertisement of `_docworkspace._tcp` with the existing
  fingerprint as the identity, so pairing is not re-done after a DHCP change.
- **Batch metadata:** one `/v1/files` variant returning rev/hash/size for a list
  of ids, replacing the per-document pull loop.
- **Chunked transfer:** range requests on `/v1/file/:id/content`; the client's
  temp→verify→promote discipline already tolerates resumption.
