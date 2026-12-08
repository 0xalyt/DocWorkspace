# Proposed architecture — target shape, decisions, migration

This is a **proposal for approval**, not a description of what exists. Everything here is designed to be
reached by extending the current code, not by replacing it.

## 1. What must not change

The strongest assets are load-bearing and stay:

- host as sole authority; phone proposes, host commits;
- blake3 content identity and revision numbers (timestamps are never identity);
- op ledger with idempotency (`op_id`) and explicit ambiguity handling;
- atomic apply + preserved conflict copies + revision snapshots (20/file, restore verified);
- certificate pinning bound to host identity, not to an address;
- `server.rs` never touching the filesystem directly (keeps the socket-level tests honest).

## 2. Module boundaries (DDD-light, single process)

```
identity ── pairing ── reach(routes,tls) ── http api ── ops ── index/fs ── revisions/recovery
                                                   │
                                              sharing/permissions
```

Contracts to write down as code comments and tests:

| Contract | Producer | Consumer | Invariant |
| --- | --- | --- | --- |
| `OpRequest` | phone | ops | idempotent by `op_id`; carries `base_rev` + content hash |
| `OpResult` | ops | phone | one of APPLIED / REJECTED / CONFLICT/UNKNOWN, never "probably" |
| `Entry` | index | tree/list | name, size, rev, hash, type, mtime; no contents |
| `Route` *(new)* | phone | reach | ordered candidates, not one address |
| `Event` *(new)* | host | phone | change notification with rev, never contents |

## 3. New capabilities, in dependency order

### 3.1 Reach (phase 1)
- `routes`: ordered list stored on the phone; probe on launch, on network change, on failure.
- `Connection` state machine: `UNKNOWN → PROBING → ONLINE(route) | OFFLINE(reason)` with `RECONNECTING`.
- Host: bind all interfaces as today; add optional `bindAddresses` setting for mesh-only operation.
- No protocol change. Acceptance: mobile data → home PC via mesh name; edit; hash verified.

### 3.2 Filesystem management (phase 2)
New op kinds, same ledger, same conflict machinery:

| Op | Payload | Notes |
| --- | --- | --- |
| `rename` | `file_id, base_rev, new_name` | validates Windows names, case-only renames |
| `move` | `file_id, base_rev, dest_dir` | canonical path check, refuses symlink escape |
| `delete` | `file_id, base_rev` | **moves to a trash area inside the root** (`.docworkspace-trash/`), never unlink |
| `restore_trash` | `trash_id` | puts it back; refuses if the name is taken |

Host side: `index::rename_entry` and `delete_entry` already exist for the Windows UI — the ops layer
wraps them so both surfaces share one implementation and one audit trail.

### 3.3 Live (phase 3)
`GET /v1/events` (SSE for the LAN, WSS through a relay): `file.created|changed|deleted|conflict`. The
phone subscribes while foregrounded; the list updates without polling. Not collaborative editing.

### 3.4 History and recovery on the phone (phase 4)
`GET /v1/file/:id/versions`, `GET /v1/file/:id/versions/:rev/content`, and `restore` as a ledger op.
Phone shows origin device, time, size, and a diff for text.

### 3.5 Format-aware editing (phase 5)
A capability registry (extension → {preview, native edit, handoff, windows-app, read-only}) in shared
data, exposed by both apps. Handoff: `ContentProvider` + `ACTION_VIEW` with a write-back watcher;
returned bytes become a `replace_content` op with the revision read at handoff time.

### 3.6 Backup (phase 6, separate from sync)
- Local: snapshots already exist; add **encryption at rest** (DPAPI-sealed key per host, AES-GCM per
  snapshot, integrity tag) and a retention policy beyond "20 newest".
- Off-device: an export bundle (DB dump + snapshots + manifest with per-object sha256) to a user-chosen
  folder or drive, plus a **verified restore drill**. No screen ships before the drill passes.

## 4. Transport abstraction (for the relay, without rewriting the client)

```
interface HostTransport {
  suspend fun call(request): Response          // same HTTP semantics
  fun events(): Flow<Event>                    // phase 3
}
LanTransport(okhttp + pinning)   RelayTransport(wss + pinning)
```

The relay carries the same requests as opaque frames. If the relay can read a document, the design is
wrong.

## 5. Reliability rules

- Every op: bounded retries (existing `SyncRetry`), jitter, and a terminal state the user can see.
- Ambiguity is settled by `/v1/ops/query`, never by re-sending blindly.
- Transfers: add resumable chunks (`Range`-style) before raising the 64 MiB cap; keep the cap until then.
- Backpressure: host rejects with `429` + `retry-after` when an op queue exceeds a limit.
- Every new endpoint gets: auth, per-device rate limit, size cap, path validation, and a test.

## 6. Observability

- Host: structured ring buffer (10k events), fields: `ts, device, op_id, kind, path_hash, result, ms`.
  No paths in clear, no contents.
- Phone: "Connection diagnostics" screen showing the six states and the last failed layer.
- Export: one file, redacted, attachable to a bug report.

## 7. Decisions (ADRs to record in `DECISIONS.md`)

| # | Decision | Rationale | Cost if wrong |
| --- | --- | --- | --- |
| A1 | Reach via user-installed mesh first; own relay second | no server, no new protocol, preserves pinning | small: address UX only |
| A2 | Keep HTTP/1.1 + JSON; no gRPC | debugging with curl, tiny client, relay-friendly | none |
| A3 | Delete = trash move, not unlink | recoverability is a product promise | disk growth; needs retention |
| A4 | Versions served by host, restored through the ledger | one audit trail, one conflict model | slight latency vs direct write |
| A5 | Handoff-with-write-back instead of a universal editor | honesty; uses real apps | some formats remain read-only |
| A6 | Snapshots encrypted at rest before any off-device backup UI | backup that leaks is worse than none | CPU cost, key management |
| A7 | Relay must be content-blind | privacy claim we can defend | limits relay design (no transcoding) |

## 8. Explicitly rejected

- Microservices or a second database.
- Event sourcing the ledger.
- A universal in-app editor for binary formats.
- Port forwarding as the default path.
- Any "backup" feature that cannot restore and prove it.
- Claiming PQ protection on Android before a PQ-capable client is verified.

## 9. Migration and compatibility

- Protocol stays `1.x`: new endpoints are additive; new op kinds are additive; unknown kinds must be
  rejected with `UNSUPPORTED_OP` (already the behaviour).
- DB: additive migrations only; the migration suite must keep passing (`a_legacy_database_upgrades…`).
- Phone: Room migrations, never destructive; the outbox must survive upgrades.
- The Windows UI keeps its existing commands until the op layer covers them, then both call the ops layer.
