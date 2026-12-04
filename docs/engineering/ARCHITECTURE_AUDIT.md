# DocWorkspace — Architecture Audit

Read from source on 2026-11-28. Every claim below names the file it came from.
This document describes the implementation, not the aspirational diagrams in
`ARCHITECTURE.md` (that file was written before the code and still says
"workspace empty" in its verification note).

## 1. Verified stack and topology

```
Windows PC                                          Android phone
┌──────────────────────────────────────┐            ┌───────────────────────────┐
│ Tauri 2 shell (React 19 + Vite 7)    │            │ Compose (Material 3)      │
│   api.ts → invoke() → #[command]     │            │ AppController (state)     │
│ Rust core                            │            │ Repository                │
│   index.rs   files + capabilities    │            │   Room v2 (5 tables)      │
│   ops.rs     one write verb          │            │   FileStore (cache/       │
│   server.rs  axum + rustls HTTPS     │◄──HTTPS────►│   offline/journal/copies) │
│   db.rs      SQLite WAL, synchronous │  TLS1.2/1.3│   SyncEngine + WorkManager│
│   identity.rs self-signed cert, pin  │  Bearer    │   OkHttp + pinned trust   │
└──────────────────────────────────────┘            └───────────────────────────┘
```

- Host listens on `0.0.0.0`, first free port in **47821–47840**
  (`server.rs::bind`), advertises `https://<lan-ip>:<port>`.
- TLS 1.2 and 1.3, self-signed certificate generated once, key sealed with the
  platform store when available (`identity.rs`, `secure_store.rs`).
- Certificate SANs are captured **at creation** (`identity.rs::sans`), which is
  why the phone's hostname check was removed: the pin is the identity.
- Protocol is JSON over HTTPS, `PROTO_VERSION = "1.0.0"`, body limit 64 MiB.
- Android `minSdk 26` / `targetSdk 34`; Windows app version 0.1.0.

## 2. Windows module map

| Module | Lines | Responsibility | Coupling |
| --- | --- | --- | --- |
| `server.rs` | 659 | 9 axum routes, TLS, pairing, auth, op push/query | Calls `index`, `ops`, `recovery` directly |
| `index.rs` | 1126 | roots, grants, scanning, listing, capability/MIME, versions | Owns most SQL |
| `ops.rs` | 736 | `apply`, `restore_content`, `query`, conflict copy, atomic commit | Owns op and version SQL |
| `db.rs` | 212 | schema, additive migrations, WAL/FULL, data dir | Global `OnceLock<Db>` |
| `recovery.rs` | 214 | startup sweep, pending ops, conflicts, unknown resolution | Reads ops/files/conflicts |
| `paths.rs` | 155 | `validate_rel`, read/write/dir resolution, containment | Used by every file operation |
| `identity.rs` | 181 | host id/name/cert/key/fingerprint, token auth | Reads devices table |
| `util.rs` | 143 | Blake3/SHA-256, random code/token, atomic write & replace | — |
| `commands.rs` | 463 | 24 Tauri commands for the renderer | Thin wrappers over the above |
| `lib.rs` | 71 | startup order, command registration, server spawn | — |

Startup order is deliberate: open DB → run recovery → load identity → spawn
server → create window. The server is started before the UI can issue commands,
and `SERVER_PORT` is a `OnceLock` read by `host_info`.

## 3. Host HTTP surface (complete)

| Method | Path | Auth | Behaviour |
| --- | --- | --- | --- |
| GET | `/v1/health` | none | app, host id/name, fingerprint, port, proto version |
| POST | `/v1/pair` | code | single-use 6-digit code, 5-minute expiry, 8 failures / 5 min lockout |
| GET | `/v1/roots` | Bearer | `{ "roots": [...] }` envelope |
| GET | `/v1/tree` | Bearer | `{ root_id, dir, entries }`; folder rows derived from disk |
| GET | `/v1/file/:id` | Bearer | metadata, capability, MIME, `editable`, `access_mode` |
| GET | `/v1/file/:id/content` | Bearer | bytes, `x-file-rev`, `x-content-hash`, `x-content-sha256`, `x-content-size` |
| POST | `/v1/ops` | Bearer | one verb: `replace_content`; `base_rev` optimistic lock |
| POST | `/v1/ops/query` | Bearer | `APPLIED` / `CONFLICT` / `REJECTED` / `IN_PROGRESS` / `UNKNOWN` |
| GET | `/v1/conflicts` | Bearer | open conflicts with both names |

**There is no route for:** create file, create folder, rename, move, delete,
copy, or any directory mutation. `push_op` rejects `kind != "replace_content"`
with `UNSUPPORTED_OP` before decoding the payload (`server.rs`). `ops::apply`
returns `UNKNOWN_FILE` when the `file_id` is not already indexed.

## 4. Tauri command surface (24)

`host_info`, `server_status`, `create_pairing_session`, `list_devices`,
`revoke_device`, `list_roots`, `add_root`, `add_files`, `add_folder`,
`remove_root`, `remove_roots`, `set_root_access`, `set_root_paused`,
`list_resource_devices`, `set_resource_device`, `index_roots`, `list_dir`,
`read_document`, `save_document`, `list_versions`, `restore_version`,
`workspace_stats`, `activity`, `acknowledge_conflict`, `resolve_unknown_op`,
`open_external`, `reveal_document`.

`remove_root(s)` removes a *grant*, not files. No command creates or deletes a
document on disk.

## 5. Identity and trust

- Pairing session: random 6-digit code, one live row per code, expiry enforced
  server-side; QR payload carries `url`, `code`, `fp`, `host`, `host_id`.
- `/v1/pair` compares the code, registers `device_id`, stores a **hashed**
  token, returns the plaintext token once.
- Every authenticated request resolves `Authorization: Bearer` through
  `identity::authenticate_token`; revoked devices are distinguished so the
  phone can stop retrying.
- Per-resource device grants (`resource_devices`) and a `paused` flag are
  checked before any file row is returned (`device_can_access`).
- Body limit 64 MiB; pairing rate limit is in-process, reset by restart.

## 6. Path containment

`paths::validate_rel` rejects absolute paths, drive prefixes and `..`;
`resolve_read` canonicalises and requires `starts_with(root_canonical)`;
`resolve_write` canonicalises the **parent** and does the same. Symlinks are
not followed during scans (`follow_links(false)`), dotfiles and `node_modules`
are skipped, and `target` is skipped at scan time only.

Gap relevant to creation: there is **no Windows filename validation** (illegal
characters, reserved device names, trailing dot/space, length). `validate_rel`
accepts a component such as `CON` or `a:b`; `resolve_write` would then fail at
the filesystem with a raw OS error. A create endpoint must add a dedicated
`validate_new_name` before touching disk.

## 7. Data model (SQLite, host)

| Table | Key columns | Notes |
| --- | --- | --- |
| `roots` | id, path UNIQUE, kind, access_mode, recursive, paused | grant, not content |
| `files` | id, root_id, rel_path, name, size, rev, content_hash, deleted | unique (root_id, rel_path) |
| `versions` | id, file_id, rev, hash, size, path | ≤20 per file, ≤8 MiB snapshots |
| `ops` | op_id PK, device_id, file_id, base_rev, state, intent_hash, new_rev, new_hash, conflict_file_id | durable idempotency ledger |
| `devices` | device_id, name, token_hash, revoked_at | never stores plaintext token |
| `pairing_sessions` | id, code, expires_at, used_at | single use |
| `conflicts` | id, op_id, file_id, conflict_file_id, reason | acknowledged, never auto-deleted |
| `resource_devices` | (root_id, device_id) → allowed | per-device read gate |

**Folders are not rows.** `index::list_dir` reads the directory from disk and
emits folder entries with `file_id: null`. Consequences for the new feature:

1. Creating a folder needs no schema change — but it also gets no identity, so
   it cannot be renamed or moved by id without inventing one.
2. A file created on disk but not yet indexed appears with `file_id: null`
   (the "not indexed yet" branch), so it can be listed but not opened. A create
   operation must insert the `files` row in the same transaction as the write.

## 8. Android module map

| Layer | Files | Responsibility |
| --- | --- | --- |
| Shell | `MainActivity.kt`, `ui/App.kt`, `ui/AppController.kt` | one activity, 5 tabs, editor overlay, connection state |
| Screens | `BrowseScreen.kt` (1299), `EditorScreen.kt` (718), `OfflineScreen.kt`, `ConflictsScreen.kt`, `StorageScreen.kt`, `SettingsScreen.kt`, `OnboardingScreen.kt` | all UI |
| Domain | `core/Capabilities.kt`, `core/DocumentState.kt`, `core/StoragePolicy.kt`, `core/SyncOutcome.kt`, `core/ConflictNaming.kt` | pure logic, unit-tested |
| Data | `data/Repository.kt`, `data/FileStore.kt`, `data/SecureStore.kt`, Room (`Entities`, `Daos`, `AppDatabase`) | persistence + orchestration |
| Net | `net/HostApi.kt`, `net/Models.kt`, `net/PinnedTrustManager.kt`, `net/HostFailure.kt`, `net/ApiJson.kt` | HTTPS client, DTOs, error taxonomy |
| Sync | `sync/SyncEngine.kt`, `sync/SyncWorker.kt` | push/pull, conflicts, WorkManager |

Room v2 tables: `hosts`, `cache_entries` (pinned, acknowledged, hostDeleted),
`drafts` (baseRev + text), `outbox` (text payload + state), `conflicts`.
Migration 1→2 is explicit and non-destructive.

Local storage layout (`FileStore`): `cache/`, `offline/`, `journal/`,
`local-copies/`. A draft is `<fileId>.md` in `journal/`, written with
`FileOutputStream.flush()` + `fd.sync()` before the DB row.

**The outbox is text-only.** `OutboxEntity.content` is a `String`, and
`SyncEngine` sends `content.toByteArray(Charsets.UTF_8)` base64. The host
accepts arbitrary bytes, but the phone cannot currently queue a binary payload —
a hard blocker for "create a real PDF".

## 9. Risk register

| ID | Sev | Risk | Evidence | Mitigation |
| --- | --- | --- | --- | --- |
| AR-01 | P0 | Creating a file without indexing it leaves `file_id: null`; the phone can list but never open it | `index.rs` not-indexed branch | Insert the `files` row in the create transaction, rev 1 |
| AR-02 | P0 | A create op retried after a lost ACK could create a duplicate or overwrite an existing file | no create verb exists yet | Idempotency keyed on `op_id` + deterministic collision policy |
| AR-03 | P1 | The outbox cannot carry bytes, so any binary extension is a lie | `OutboxEntity.content: String` | Add `payload: ByteArray`/`content_b64` + `kind` to the queue (Room v3 migration) |
| AR-04 | P1 | Windows filename rules are unenforced on the network boundary | `paths::validate_rel` | `validate_new_name` + tests for `CON`, `a:b`, trailing dot, 260-char paths |
| AR-05 | P1 | A created file larger than 8 MiB (host) / 1.5 MB (phone) becomes non-editable immediately | `is_text_editable`, `MAX_EDITABLE_BYTES` | Cap creation in the editor, or state the limit in the create sheet |
| AR-06 | P1 | Long-distance access requires exposing a self-signed service on a dynamic port | `server.rs::bind`, `identity.rs::sans` | Do not port-forward; require VPN or an approved relay |
| AR-07 | P1 | Closing the PC window stops the host, so remote/offline collaboration silently fails | `lib.rs` lifetime | Tray mode before advertising remote access |
| AR-08 | P2 | Folders have no identity, so rename/move cannot address them stably | `list_dir` folder branch | Introduce `folder` roots or a `nodes` table with ids |
| AR-09 | P2 | `resource_devices` defaults to "every paired device" when no row exists | `db.rs` comment | Fine for one phone; revisit for multi-device sharing |
| AR-10 | P2 | Pairing rate limit is in memory and resets on restart | `server.rs::PAIR_FAILURES` | Persist failures if the threat model requires it |
| AR-11 | P2 | Version snapshots are skipped above 8 MiB, so large files have no history | `record_safety_snapshot` | Documented limit; state it where versions are shown |

## 10. Design for create/organise (proposal, not implemented)

### 10.1 Host API additions

| Method | Path | Body | Result |
| --- | --- | --- | --- |
| POST | `/v1/nodes` | `op_id`, `parent_rel`, `name`, `kind: file\|folder`, `content_b64?` | `APPLIED` + `file_id`, `rev`, `rel_path` |
| POST | `/v1/nodes/rename` | `op_id`, `file_id`, `new_name` | `APPLIED` + new `rel_path`, `rev+1` |
| POST | `/v1/nodes/move` | `op_id`, `file_id`, `new_parent_rel` | `APPLIED` + new `rel_path`, `rev+1` |
| POST | `/v1/nodes/delete` | `op_id`, `file_id`, `mode: recycle\|permanent` | `APPLIED` + tombstone |

Every one of them:

1. runs `device_can_access` and `root_edit_allowed` before reading bytes;
2. validates `parent_rel` with `resolve_dir` and the new name with a new
   `validate_new_name`;
3. checks for an existing path and returns `NAME_TAKEN` with the existing
   `file_id` instead of overwriting;
4. writes to a temp file, fsyncs, renames, inserts/updates `files`, records a
   version row for created content, commits the op ledger, then answers;
5. is idempotent on `op_id` exactly like `ops::apply`.

### 10.2 Android additions

| Concern | Work |
| --- | --- |
| Queue | Room v3: `outbox.kind`, `outbox.contentB64` (nullable), `outbox.parentRel`, `outbox.name`; keep existing columns for replace ops |
| Temp identity | New table `pending_nodes(localId, parentRel, name, kind, createdAt)`; Browse merges pending rows with host rows |
| Creation sheet | New `CreateSheet` composable: name, extension chips + free text, destination trail, "Create" with inline validation |
| Destination | Reuse Browse's `rootId` + `path` state; a folder row gains "New file here" in its overflow |
| Management | Row overflow: Rename, Move…, Delete; folder rows get the same; confirm dialogs use the existing dialog primitives |
| State words | `On device only` (pending create), `Pending sync`, `Saving on PC…`, `Saved on PC`, `Name already used` |

### 10.3 Identity mapping

`file_id` is host-allocated. The phone must not invent one that looks real, so
pending creations use `local:<uuid>`. On `APPLIED`, the engine rewrites the
draft, cache row and pending row to the returned `file_id`, then deletes the
pending row in the same Room transaction. A retry before mapping reuses the same
`op_id`, so the host returns the original result rather than creating twice.

## 11. Remote access analysis

The requirement ("kilometres away") cannot be met by the current host shape:

- Port is chosen from a 20-port range at each launch, so a router rule cannot
  reliably target it.
- The certificate's SANs are frozen at creation, and the phone deliberately
  ignores hostnames — safe only because the pin is checked.
- The host stops when the window closes.
- There is no rendezvous, relay, DNS name or NAT traversal.

Options, all requiring approval because they change the security model:

| Option | What it costs | Verdict |
| --- | --- | --- |
| User-managed VPN (WireGuard/Tailscale-style) | No new server code; the phone uses a stable private address; trust model unchanged | Lowest engineering risk; needs product copy and a stable-address story |
| Self-hosted relay | New service, its own auth, bandwidth and abuse handling | Large scope; contradicts "no cloud" unless self-hosted |
| Managed tunnel | Third-party in the data path; certificate pinning still applies end-to-end if it is a TCP tunnel | Requires vendor selection, secrets, cost |
| Port forwarding + DDNS | Exposes a self-signed service to the internet; dynamic port breaks it | Rejected as unsafe and unreliable |

Recommendation for the roadmap: implement VPN-compatible addressing first
(stable host name/address and tray mode), and treat a relay as a separate,
approved project. Do not fake "remote" with a retry loop.

## 12. Files most likely to change

**Host:** `server.rs` (routes), `ops.rs` (new op kinds or a sibling `nodes.rs`),
`index.rs` (create/index/rename/move/delete, `validate_new_name`, listing of
pending-ready files), `db.rs` (indexes for new queries; no destructive change),
`commands.rs` + `lib.rs` (Windows-side create for parity, optional),
`paths.rs` (name validation), `protocol_tests.rs`.

**Android:** `net/Models.kt`, `net/HostApi.kt`, `data/Entities.kt`,
`data/AppDatabase.kt` (v3 + migration), `data/Daos.kt`, `data/Repository.kt`,
`sync/SyncEngine.kt`, `ui/BrowseScreen.kt`, `ui/AppController.kt`,
`ui/Components.kt`, a new `ui/CreateSheet.kt`, `ui/Icons.kt`, tests.

**Docs/contracts:** `docs/engineering/API_CONTRACT.md`, `PROTOCOL_SPEC.md`,
`docs/quality/INVENTORY_AND_LEDGER.md`, `docs/quality/ACCEPTANCE_MATRIX.md`,
this file, `SYNC_ARCHITECTURE.md`.
