# C4 architecture — context, containers, components, deployment

Diagrams are ASCII so they survive in a terminal and a diff. Personnel = the single user (owner of the
PC and the phone). The product is single-tenant by design.

## 1. System context

```
                ┌──────────────────────────────┐
                │  Owner (one person)          │
                │  PC + phone                  │
                └───────────┬──────────────────┘
                            │ uses
                ┌───────────▼──────────────────┐
                │  DocWorkspace                │
                │  remote workspace            │
                └───┬───────────────┬──────────┘
        reads/writes│               │ carries bytes
        the real FS │               │ (future) over
                    ▼               ▼
     ┌────────────────────┐   ┌────────────────────────┐
     │ Windows filesystem │   │ Reach providers        │
     │ (source of truth)  │   │ LAN, mesh VPN, relay   │
     └────────────────────┘   └────────────────────────┘
                    ▲
                    │ optional (future)
     ┌──────────────┴─────────────┐
     │ Android apps (Word, PDF…)  │  via open-with handoff
     └────────────────────────────┘
```

External dependencies today: the LAN itself. Future: a mesh VPN the user installs, or a relay service.

## 2. Containers

| Container | Technology | Responsibility | Trust |
| --- | --- | --- | --- |
| Windows shell | Tauri 2 + React/TS | settings, sharing, devices, activity, local editor | full trust |
| Host core | Rust, axum, rusqlite | index, ops, revisions, HTTPS API, recovery | full trust |
| Host database | SQLite (WAL) | index, ledger, devices, conflicts | full trust, local |
| Snapshot store | files under `data/backups/` | revision bytes | full trust, **plaintext** |
| Android app | Kotlin, Compose, Room | UI, outbox, cache, mirror, editor | trusts host identity only |
| Phone database | Room/SQLite | host, cache, drafts, outbox, conflicts, mirrors | device trust |
| Relay *(future)* | stateless WSS forwarder | opaque frame routing, presence | **untrusted for content** |
| Mesh VPN *(user-supplied)* | Tailscale/WireGuard | IP reachability | trusted for routing only |

## 3. Components — host core

```
server.rs (axum router, TLS, auth, size caps)
 ├── auth middleware        token → device_id (SHA-256 compare)
 ├── pairing              pairing_sessions, lockout
 ├── tree/files/file      index.rs queries → JSON (bounded)
 ├── push_op              ops.rs: validate → intend → apply → commit
 ├── ops/query            ledger read-back (idempotency witness)
 └── conflicts            conflict rows + preserved file ids
index.rs   (roots, scan, path policy, revision writes, rename/move/delete)
ops.rs     (op kind dispatch, atomic apply, conflict copies, prune_versions)
recovery.rs(startup: finish provable ops, keep ambiguous, quarantine corrupt DB)
db.rs      (migrations, WAL, single connection pool)
identity.rs(host key + cert, fingerprint)  secure_store.rs (DPAPI seal)
```

Boundary rule to preserve: **`server.rs` never touches the filesystem directly**; it calls `ops`/`index`.
That is what makes the same operations testable over a TCP socket in `integration_journey.rs`.

## 4. Components — Android

```
ui (Compose)  ──> AppController (app state, notices, connection)
                    │
                    ├─> Repository ─> HostApi (OkHttp + pinning) ─> host
                    │      ├─> Room DAOs (cache, drafts, outbox)
                    │      ├─> SyncEngine (outbox loop, query-back, conflicts)
                    │      └─> MirrorEngine (whole-share download, plan/start/pause)
                    └─> SyncWorker (periodic background work)
```

Boundary rule to preserve: **the UI never calls the network**. It observes Room and controller state,
so a killed process cannot leave a screen claiming a save that never happened.

## 5. Deployment

```
PC (Windows 11)                            Phone (Android 8+)
├─ app.exe (Tauri, MSI target)             ├─ APK  com.docworkspace.app
├─ HTTPS listener 47821–47840              ├─ Room DB (app-private)
├─ %APPDATA%\DocWorkspace\                 ├─ cache dir (evictable, quota 512 MiB)
│   ├─ docworkspace.db (+wal/shm)          └─ token in app-private storage
│   ├─ host_identity.json (sealed key)
│   └─ backups/<file_id>/<rev>
└─ authorized folders anywhere on disk
```

Multi-homed PC today: the phone sees `192.168.71.34` because the PC is on the phone's hotspot. Any
address that routes to the listening port works — that is the entire basis of the editable address.

## 6. Dynamic view 1 — pairing

```
Phone                          PC
  │ GET /v1/health (pin check)   │
  │─────────────────────────────>│  returns host_id, fingerprint
  │ verify fingerprint == scanned│
  │ POST /v1/pair {code, name}   │
  │─────────────────────────────>│  code valid? not expired? not locked?
  │                              │  insert device(token_hash)
  │<──── {token, host, folders}──│
  │ store token (app-private)    │
  │ keep host id + fingerprint   │
```

## 7. Dynamic view 2 — browse a folder

```
Phone                                  PC
  │ GET /v1/tree?root_id&dir           │
  │───────────────────────────────────>│ authorize(root, device) → index query
  │<──── entries[{name,size,rev,type}]─│  no contents transferred
  │ render rows                        │
```
No bytes cross the wire until a file is opened; this is the "remote view, not mass download" property.

## 8. Dynamic view 3 — edit and save

```
Phone                                   PC
  │ GET /v1/file/:id/content            │  bytes + blake3 + rev
  │────────────────────────────────────>│
  │<────────────────────────────────────│
  │ user edits (draft persisted locally)│
  │ POST /v1/ops {kind:replace_content, │
  │   op_id, base_rev, content, hash}   │
  │────────────────────────────────────>│ checks: access, base_rev, hash
  │                                     │ atomic write → new rev → version row
  │<──── APPLIED {new_rev, hash}────────│
  │ verify local hash == new hash       │
  │ reconcile cache row, delete outbox  │
```
If `base_rev` is stale: host returns `CONFLICT`, keeps both versions, and the phone records a conflict —
never a silent overwrite.

## 9. Dynamic view 4 — offline, reconnect, ambiguity

```
Phone                          PC
  │ (no network) queue op, state=QUEUED
  │ ... process death, restart ...
  │ on reconnect: POST /v1/ops (same op_id)
  │─────────────────────────────>│ already exists?
  │                              │  COMMITTED → replay result
  │                              │  REJECTED  → replay reason
  │<─────────────────────────────│
  │ if the reply is lost: POST /v1/ops/query {op_id} → settle, never guess
```

## 10. What C4 shows about the future relay

The relay adds **one container** and **zero new application components**: it carries the same HTTP
verbs over WSS, and the host still governs every operation. If a relay ever needs to parse our JSON to
work, the architecture has been violated — it should forward frames it cannot decrypt.
