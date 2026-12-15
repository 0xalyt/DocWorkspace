# DocWorkspace — Sync Architecture (as built)

Based on `ops.rs`, `server.rs`, `SyncEngine.kt`, `Repository.kt`, Room entities
and `DocumentState.kt`. This is the current mechanism, followed by the gaps that
block the requested create/organise feature.

## 1. Shape

```
   phone edit
      │  fsync journal  (journal/<fileId>.md)
      ▼
   DraftEntity ──save──► OutboxEntity (op_id, fileId, baseRev, content)
                              │  WorkManager / Sync now
                              ▼
                     POST /v1/ops  (base64 text)
                              │
                    ┌─────────┴──────────┐
                    ▼                    ▼
              ops::apply            conflict copy
        fsync temp → rename      <name> (conflict …).ext
        insert version, rev+1     ops.state = CONFLICT
        ops.state = COMMITTED     conflicts row
                    │                    │
                    ▼                    ▼
             APPLIED{new_rev}      CONFLICT{current_rev,…}
                    │                    │
       RECONCILED_WITH_HOST      CONFLICT (Review tab)
```

## 1a. What changed on 2026-11-28 (Phase 2)

These are fixes to defects found by reading `ops.rs`, not redesigns. The state
model and the one-write-verb protocol are unchanged.

1. **A post-intent I/O failure is now terminal.** `op_id`, base revision,
   intent hash and base hash are written before anything on disk changes; if
   the backup, temp write, fsync, temp verification or replace then fails, the
   op is marked `REJECTED` with a classified code (`DISK_FULL`,
   `PERMISSION_DENIED`, `WRITE_FAILED`, `REPLACE_FAILED`) and a human detail.
   Previously such a failure returned `INTERNAL` and left the row in
   `PREPARING`, so `/v1/ops/query` answered `IN_PROGRESS` forever and the phone
   retried a write that could never succeed.
2. **Recovery proof is stricter.** `ops.base_hash` records the index hash the
   edit was written against. Case 3 of `finalize_if_disk_proves` (replace landed,
   revision row did not) now also requires the index to still hold that base.
3. **The directory entry is flushed** after a successful replace, so `COMMITTED`
   really means the rename is durable, not only the bytes.
4. **The target is re-hashed immediately before the swap**, shrinking the
   window in which an external writer can be overwritten.
5. **An external modification is preserved, not rejected.** The host adopts the
   bytes on disk as revision + 1, writes the phone's version as a conflict copy,
   records `EXTERNAL_MODIFIED`, and returns a `CONFLICT` whose
   `current_rev`/`current_hash` are the refreshed values. The phone can then
   keep both or retry against a base the host will accept.
6. **`/v1/ops/query` carries `error` and `detail`** for `REJECTED` and
   `CONFLICT`, so a lost response is still explainable after a restart.
7. **Scanning no longer holds the database lock while hashing.** A large root
   used to block every HTTP request for the duration of the scan.
8. **The index is reconciled every 60 seconds** while the host runs
   (`lib.rs` → `index::scan_roots_if_idle`), so changes made in other Windows
   apps become visible without a manual Scan. The scan re-stats each file under
   the lock and re-hashes if it changed while sampled.
9. **Android retry is bounded and backed off** (`core/SyncRetry.kt`, Room v3
   `lastAttemptAt`): 8 attempts, 5 s → 5 min, then `FAILED`/Needs attention.
   Manual Retry requeues it without touching conflicts.
10. **One sync at a time** per process (`SyncEngine.gate`), and WorkManager's
    user-initiated work uses `KEEP` so a tap cannot cancel an in-flight push.
11. **Pause is real:** persisted preference, honoured by the engine, the
    worker and the state resolver; resuming syncs immediately.
12. **Orphan journals are recovered** on launch: a file in `journal/` without a
    Room draft row becomes a draft again, because the journal is written first.

## 2. Operation lifecycle on the host

`ops::apply` is the only write path for both the phone and the desktop editor.

1. **Idempotency read.** If `op_id` exists in `ops`, return the recorded
   outcome. `COMMITTED` returns `APPLIED`; `CONFLICT` returns the preserved
   copy; `INTENT_RECEIVED`/`PREPARING`/`APPLYING` first try
   `finalize_if_disk_proves` and otherwise return `IN_PROGRESS`.
2. **Payload integrity.** Blake3 of the received bytes must equal the declared
   hash (`HASH_MISMATCH` otherwise).
3. **Identity.** `file_id` must exist in `files`; otherwise `UNKNOWN_FILE`.
4. **Durable intent.** Insert the op row as `INTENT_RECEIVED` with
   `insert_at = db::now_ms()`, SQLite in WAL + `synchronous=FULL`.
5. **No-op shortcut.** Identical content returns `APPLIED` with the existing
   revision — no new revision is invented.
6. **Optimistic lock.** `file.deleted` or `file.rev != base_rev` → conflict
   copy + `CONFLICT`; the phone's bytes are written beside the original.
7. **Commit.** Write a temp file in the same directory, `flush` + `fsync`,
   atomic replace, record a version snapshot (≤8 MiB, 20 kept), bump `rev`,
   update `mtime`/`size`/`hash`, mark the op `COMMITTED`, then answer.
8. **Crash boundary.** A crash after the rename but before the ledger update is
   resolved by comparing the bytes on disk with the op's intent hash — never by
   guessing.

The host never returns `UNKNOWN` for an op it can prove; `IN_PROGRESS` is used
only while the op is genuinely unfinished.

## 3. Operation lifecycle on the phone

| Outbox state | Meaning | Next |
| --- | --- | --- |
| `QUEUED` | durable, not sent | push |
| `SYNCING` | in flight | result, or requeued after process death |
| `ACKNOWLEDGED` | host confirmed; reconciliation pending | pull/refresh |
| `UNKNOWN` | request may have arrived; no readable result | `/v1/ops/query` |
| `FAILED` | host answered 4xx, or an unrecoverable error | user decides; never silently dropped |

`SyncOutcome.classify` separates **NOT_SENT** (socket never opened → back to
`QUEUED`, counted as *waiting*, no alarm) from **AMBIGUOUS** (request may have
arrived → query first, else `UNKNOWN`). This is the single most important
correctness rule in the client: it never converts an uncertain write into a
retry that could duplicate work, and never converts it into a success.

`requeueStale()` returns `SYNCING` rows to `QUEUED` on launch, because the op id
and frozen payload survived and the host is idempotent.

## 4. Client state machine

`DocumentStateResolver` maps signals, not hopes:

```
hostDeleted            → DELETED
open conflict          → CONFLICT
outbox UNKNOWN         → UNKNOWN_OUTCOME
outbox FAILED          → ERROR
outbox SYNCING         → SYNCING
outbox ACKNOWLEDGED    → HOST_COMMITTED_PENDING_RECONCILE
outbox QUEUED          → WAITING_TO_SYNC
draft, no outbox       → SAVED_LOCALLY
cache acknowledged     → RECONCILED_WITH_HOST
pinned                 → OFFLINE_PREPARED
cached bytes           → CACHED
otherwise              → REMOTE
```

Only `RECONCILED_WITH_HOST` renders "Saved on PC". The Windows editor applies
the same rule from the `/v1/ops` result.

## 5. Pull / reconciliation

`SyncEngine.syncAll` = push pending, then `pullChanges`:

- only files with a `cache_entries` row are considered;
- a file with a draft or a non-failed op is skipped — local intent wins until it
  is resolved;
- `meta` is compared by `rev`/`contentHash`; changed bytes are downloaded to a
  temp file, verified (SHA-256 header + size), promoted atomically, and the
  cache row is updated;
- `DELETED_ON_HOST` marks `hostDeleted` and keeps the local bytes rather than
  deleting them.

There is no index-diff protocol; pull is per cached file. That is fine for a
phone-sized cache and inadequate for a folder-scale mirror.

## 6. Conflicts

- Triggered by `base_rev` mismatch or a deleted file.
- Host writes the incoming bytes to a new file beside the original; the name is
  produced by the same naming rules the phone uses
  (`core/ConflictNaming.kt`), stored in `conflicts` with both ids.
- Phone stores `ConflictEntity` (local content, base rev, host rev/hash,
  reason) and offers Keep mine / Keep the PC copy / Keep both.
- Nothing is auto-resolved; unresolved conflicts are never pruned.

## 7. What the queue cannot express today

The requested feature needs five new intents:

| Intent | Missing piece |
| --- | --- |
| create file | no route; `ops::apply` requires an indexed id; queue row needs a parent path + name + bytes |
| create folder | no route; folders have no identity |
| rename | no route; would change `rel_path` and therefore identity mapping |
| move | as rename, across folders within one grant |
| delete | no route; needs tombstone + recycle policy + cache/outbox/conflict cleanup |

The single `kind` field already exists in `OpPushBody` but is rejected unless it
equals `replace_content`; this is the correct place to widen, with a versioned
protocol bump rather than an unversioned new endpoint.

## 8. Proposed create-op protocol (v1.1)

**Request** `POST /v1/nodes`

```json
{
  "op_id": "uuid-v7",
  "parent_rel": "Projects/2026",
  "name": "brief.pdf",
  "kind": "file",
  "content_b64": "…",
  "content_sha256": "…",
  "collision": "fail"
}
```

**Applied**

```json
{
  "status": "APPLIED",
  "op_id": "…",
  "file_id": "…",
  "rel_path": "Projects/2026/brief.pdf",
  "new_rev": 1,
  "content_hash": "…",
  "size": 12345
}
```

Rules:

1. `parent_rel` is resolved with `resolve_dir` (must exist, must be inside the
   grant, must be a directory).
2. `name` is checked by `validate_new_name` (see `ARCHITECTURE_AUDIT` §6) and
   must not contain a path separator.
3. `collision: fail` returns `409 NAME_TAKEN` with the existing `file_id`; the
   phone then offers *Keep both*, which retries with a deterministic suffix.
   `collision: keep_both` performs that suffixing host-side.
4. On success the host writes the temp file, fsyncs, creates the file (or
   `create_dir`), inserts the `files` row with `rev = 1`, records a version if
   the content is non-empty, commits the op ledger, returns.
5. A retry with the same `op_id` returns the same `file_id`, even if the
   original response was lost.
6. For a folder, `file_id` is a host-allocated folder id; listing continues to
   derive folders from disk, but the id is stored so rename/move can address it.
   Adding a `folders` table is the least invasive way to do this; renaming a
   folder implies rewriting `rel_path` for every indexed descendant in one
   transaction.

**Request** rename/move: `POST /v1/nodes/rename` and `/v1/nodes/move` with
`op_id`, `file_id`, target. Both update `rel_path`, keep `rev` monotonic (a
rename is a metadata revision), reject a target that already exists, and refuse
to move a folder into itself or its own descendant.

**Request** delete: `POST /v1/nodes/delete` with `op_id`, `file_id`,
`mode`. Recycle mode moves the file into the workspace's own recycle folder and
marks the row `deleted = 1`; permanent mode unlinks after writing a final
version snapshot where size permits.

## 9. Offline creation sequence (target behaviour)

1. User creates `notes/plan.txt` while the PC is unreachable.
2. Phone writes the draft to `journal/local:<uuid>.txt` with fsync.
3. `pending_nodes` row records parent, name, kind, local id.
4. Browse merges the pending row: label `On device only · pending sync`.
5. On reconnect, `SyncEngine` sends `POST /v1/nodes` with a stable `op_id`.
6. `APPLIED` → rewrite draft/cache/pending rows to the host `file_id` in one
   Room transaction; state `Saved on PC`.
7. `NAME_TAKEN` → conflict-style choice: rename locally, keep both, or discard.
   Nothing is overwritten, nothing is lost.
8. Process death anywhere in 2–6 is safe: the pending row and the outbox row
   are durable, and the host is idempotent.

## 10. Failure matrix

| Failure | Host | Phone | User sees |
| --- | --- | --- | --- |
| PC unreachable before send | — | `QUEUED`, waiting++ | Waiting for your PC |
| Socket dies after send | ledger decides | query, then `UNKNOWN` | Could not confirm with your PC yet |
| Stale base rev on edit | conflict copy | `CONFLICT` | Needs your decision |
| Name already exists on create | `NAME_TAKEN` | choice | That name is already used here |
| Parent folder gone | `PARENT_MISSING` | surfaces, no retry loop | That folder is no longer on the PC |
| Disk full on PC | `ENOSPC` → `REJECTED` | `FAILED` with detail | The PC is out of space — nothing was replaced |
| View-only grant | `READ_ONLY` before decode | `FAILED` | This share is view only |
| Process killed mid-push | idempotent replay | requeueStale | Pending sync |
| Two phones create the same name | second gets `NAME_TAKEN` | choice | That name is already used here |

## 10a. Limitations after this pass

- **No OS-level file lock.** The database mutex serialises DocWorkspace writers
  and the target is re-hashed just before the swap, but a program outside the
  app can still write in the final microseconds. On Windows a file held open by
  another process usually makes the replace fail, which is now reported as
  `PERMISSION_DENIED`; it is not prevented proactively.
- **Reconciliation is polling**, every 60 s, not a filesystem watcher. A change
  can be invisible for up to a minute. A large root makes each pass stat-heavy
  even though unchanged files are not re-hashed.
- **The weaker legacy proof remains for old rows.** Ops created before
  `base_hash` existed cannot use case 3's stricter check.
- **Directories still have no identity.** Rename/move of folders is out of scope
  until the create/organise phase introduces node ids.
- **Retry exhaustion is per operation, not per file.** A user who ignores
  "Needs attention" keeps the bytes but stops automatic progress.
- **Large-file transfer is chunked but not yet a persistent user-visible job.**
  Whole responses remain capped at 64 MiB; larger downloads use ranged chunks,
  fsynced partial files and end-to-end SHA-256 before promotion.

## 11. Invariants that must survive the change

1. No operation is deleted from the outbox before the host's result (or a
   query) proves its revision.
2. A create is never retried with a new `op_id`.
3. A file row and its bytes are committed together; a listing never shows a
   file that cannot be opened because it lacks an id.
4. `Saved on PC` remains exclusive to a reconciled host revision.
5. Eviction never removes a pending creation's only copy.
6. A conflict, a failed create and an unknown outcome are three different
   states with three different next actions.
