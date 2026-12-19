# DocWorkspace — Synchronization State Machine

Status: implemented 2026-11-28. This is the state of record for what the phone
tells the user, what the PC records, and which stored fact produces each one.

Two rules govern everything below:

1. **No state is derived from a timer or a spinner.** Every document state is a
   function of rows in Room, bytes on disk, and one user preference.
2. **Only one state may claim the PC has the bytes.** That state is
   `RECONCILED_WITH_HOST`; it is reachable only after the host returned a
   revision that the phone then read back.

## 1. Document states (Android)

Implementation: `core/DocumentState.kt` (`DocSignals`, `DocumentStateResolver`).
Inputs: active outbox row + attempts, draft row, conflict row, cache row,
pinned flag, `hostDeleted`, and the persisted `sync_paused` preference.

| User-visible state | Enum | Real condition | Label |
| --- | --- | --- | --- |
| Available locally | `CACHED` | verified bytes exist in `cache/`, no draft, no outbox | `Cached` |
| Available offline | `OFFLINE_PREPARED` | complete cached bytes **and** `pinned = true` | `Offline ready` |
| Saving locally | — | the fsync+DB write is synchronous; there is no interval the UI could observe | (not shown) |
| Saved locally | `SAVED_LOCALLY` | `drafts` row exists, no active outbox, sync not paused | `Saved on device` |
| Waiting to synchronize | `WAITING_TO_SYNC` | outbox `QUEUED` | `Waiting to sync` |
| Synchronizing | `SYNCING` | outbox `SYNCING` | `Synchronizing…` |
| Saved to Windows (pending read-back) | `HOST_COMMITTED_PENDING_RECONCILE` | outbox `ACKNOWLEDGED` | `Saving on PC…` |
| Saved to Windows | `RECONCILED_WITH_HOST` | cache `acknowledged`, no draft, no outbox | `Saved on PC` |
| Offline (connection) | — | `Connection.OFFLINE`; a document keeps its own state | banner, not a document label |
| Synchronization paused | `PAUSED` | `sync_paused = true` and (draft exists or outbox `QUEUED`) | `Sync paused` |
| Conflict detected | `CONFLICT` | open `conflicts` row for the file | `Conflict` |
| Recovery required | `RECOVERY_REQUIRED` | outbox `UNKNOWN` with `attempts ≥ 8`, or the host answered `UNKNOWN_RECOVERY` | `Recovery required` |
| Attention required | `ATTENTION_REQUIRED` | outbox `FAILED` with no open conflict | `Needs attention` |
| Deleted on PC | `DELETED` | cache `hostDeleted` or host 404/410 | `Deleted on PC` |
| Remote only | `REMOTE` | no cached bytes | `On PC only` |
| Sync error (read/fetch) | `ERROR` | retained for non-queue failures | `Sync error` |

### Resolution order

The order is part of the contract; a conflict must never be hidden behind a
queued edit, and a paused sync must never look like saved work.

```
hostDeleted                                  → DELETED
open conflict                                → CONFLICT
outbox UNKNOWN, attempts < MAX               → UNKNOWN_OUTCOME
outbox UNKNOWN, attempts ≥ MAX               → RECOVERY_REQUIRED
outbox FAILED                                → ATTENTION_REQUIRED
outbox SYNCING                               → SYNCING
outbox ACKNOWLEDGED                          → HOST_COMMITTED_PENDING_RECONCILE
outbox QUEUED, paused                        → PAUSED
outbox QUEUED                                → WAITING_TO_SYNC
draft, paused                                → PAUSED
draft                                        → SAVED_LOCALLY
cache acknowledged, no draft/outbox           → RECONCILED_WITH_HOST
pinned                                       → OFFLINE_PREPARED
cached                                       → CACHED
otherwise                                    → REMOTE
```

### Legal transitions

| From | To | Trigger |
| --- | --- | --- |
| REMOTE | CACHED / OFFLINE_PREPARED | download verified, optionally pinned |
| CACHED | SAVED_LOCALLY | first keystroke journals a draft |
| SAVED_LOCALLY | WAITING_TO_SYNC | `queueAndSync` inserts an outbox row |
| WAITING_TO_SYNC | PAUSED | user pauses before the push |
| PAUSED | WAITING_TO_SYNC | user resumes |
| WAITING_TO_SYNC | SYNCING | push starts |
| SYNCING | ACKNOWLEDGED | host `APPLIED` |
| SYNCING | WAITING_TO_SYNC | `NOT_SENT`, attempts remain |
| SYNCING | UNKNOWN_OUTCOME | ambiguous transport, no query answer |
| SYNCING | FAILED | host rejected, or attempts exhausted |
| UNKNOWN_OUTCOME | RECOVERY_REQUIRED | attempts exhausted |
| UNKNOWN_OUTCOME | WAITING_TO_SYNC | query proves no intent (`NOT_FOUND`) |
| ACKNOWLEDGED | RECONCILED_WITH_HOST | local cache rewritten, draft cleared |
| any | CONFLICT | host `CONFLICT`, or local conflict row |
| any | ATTENTION_REQUIRED | rejection the user must read |
| any | DELETED | host 404/410 or tombstone |

Forbidden: `* → RECONCILED_WITH_HOST` without an `APPLIED` receipt or a
reconciled `OpQuery`; `FAILED → RECONCILED_WITH_HOST`; `PAUSED` claiming any
host state.

## 2. Operation states (Windows)

Implementation: `ops.rs` (`apply`, `finalize_if_disk_proves`, `query`), table
`ops`.

| State | Meaning | Terminal |
| --- | --- | --- |
| `INTENT_RECEIVED` | payload verified, durable intent written, nothing touched on disk | no |
| `PREPARING` | backup taken, temp file written and verified | no |
| `APPLYING` | atomic replace issued | no |
| `COMMITTED` | replace done, directory flushed, revision + version row + ledger written | yes |
| `CONFLICT` | stale base or external change; both versions preserved | yes |
| `REJECTED` | hash mismatch, unknown file, path refusal, permission, disk full, replace failure, conflict-copy failure | yes |
| `UNKNOWN_RECOVERY` | startup found bytes that prove neither outcome; manual review needed | yes (requires resolution) |

### Proof used by recovery and `OpQuery`

`finalize_if_disk_proves` refuses to guess. It commits an interrupted op only
when one of these holds:

1. index revision is `base_rev` and index hash is the intent hash — content was
   already identical, no new revision is justified;
2. index revision is `base_rev + 1` and index hash is the intent hash — the
   replace and the revision update both landed, only the ledger did not;
3. index revision is still `base_rev`, the disk holds the intent hash, **and**
   the index hash equals the recorded `base_hash` — the replace landed but the
   revision row did not.

`base_hash` was added in this pass precisely so case 3 cannot claim an unrelated
external change. Rows written by earlier builds have an empty `base_hash` and
keep the old, weaker proof; they are identifiable and bounded in number.

## 3. Host rejection codes the phone may show

| Code | Cause | Phone state | Next action |
| --- | --- | --- | --- |
| `HASH_MISMATCH` | payload corrupted in transit | ATTENTION | retry once, then inspect |
| `UNKNOWN_FILE` | file not in the host index | ATTENTION | rescan on the PC |
| `PATH_NOT_ALLOWED` | path escaped the grant | ATTENTION | none; blocked by design |
| `READ_ONLY` | share is View-only | ATTENTION | change access on the PC |
| `RESOURCE_UNAVAILABLE` | share paused or not granted to this device | ATTENTION | unpause / re-grant |
| `PERMISSION_DENIED` | file read-only, open elsewhere, ACL | ATTENTION | close the app holding it |
| `DISK_FULL` | volume full | ATTENTION | free space |
| `WRITE_FAILED` / `REPLACE_FAILED` | other I/O | ATTENTION | inspect detail |
| `CONFLICT_COPY_FAILED` | could not preserve the incoming bytes | ATTENTION | free space / permissions; nothing overwritten |
| `EXTERNAL_MODIFIED` | disk changed outside the app | CONFLICT | keep both, or retry against the new revision |
| `NAME_TAKEN` | a different file/folder already has that name | ATTENTION | choose another name; nothing was overwritten |
| `INVALID_NAME` | Windows-illegal, reserved, or traversal name | ATTENTION | edit the name |
| `DIRECTORY_NOT_FOUND` | destination folder vanished | ATTENTION | create the folder first |
| `NOT_A_FOLDER` | the share is a single file | ATTENTION | choose a folder share |
| `OP_ID_REUSED` | same op id, different payload or destination | ATTENTION | discard; a new op id is required |

Every one of these is written to `ops.error` + `ops.detail` before the response
is produced, so a lost response is still explainable through `/v1/ops/query`.

## 4. Retry and pause

- **Backoff** (`core/SyncRetry.kt`): 5 s, 10 s, 20 s … capped at 5 min, measured
  from `outbox.lastAttemptAt` (Room v3).
- **Bound:** 8 automatic attempts. After that the row is `FAILED`, surfaced as
  `ATTENTION_REQUIRED`; the bytes and op id are untouched.
- **Manual Retry** requeues `FAILED` rows with attempts reset, except rows owned
  by an open conflict (those require a resolution decision).
- **Pause** is a persisted preference read by the engine, the worker and the
  resolver. A paused app performs no automatic push, including WorkManager.
- **Waiting is not failure:** `NOT_SENT` stays `QUEUED` while attempts remain,
  and the UI says "Waiting for your PC", never "failed".

## 5. Invariants

1. An outbox row is deleted only after `APPLIED` (or a reconciled query).
2. A create/retry never changes `op_id`.
3. `Saved on PC` ⟺ `RECONCILED_WITH_HOST`.
4. A conflict, a rejection and an unknown outcome are three different states.
5. Pausing never deletes or rewrites local work.
6. An exhausted retry budget keeps the payload; it only stops the attempts.
7. The host never reports `IN_PROGRESS` for an op it can prove committed.
8. Every post-intent failure is terminal in the ledger.
9. A creation never overwrites an existing name, and is `COMMITTED` only after
   the target exists with the intent hash (file) or as a directory (folder).
10. A queued creation is never rendered as an existing file on the phone.

## 6. Evidence

- `cargo test`: 10 passed, including external modification, a terminal I/O
  rejection, replay with different bytes, two concurrent writers, and an
  unprovable recovery.
- Android unit tests: `gradlew.bat :app:testDebugUnitTest` — 85 tests, 0
  failures, including `DocumentStateResolverTest`, `SyncRetryTest` and
  `NewItemNameTest`.
- `python _e2e_host.py` against the rebuilt host — 57/57 checks over real TLS,
  including folder/file creation from the phone (see
  `CREATE_AND_ORGANISE.md`).
- Artifacts rebuilt: `release/DocWorkspace.apk`, `release/DocWorkspace-Setup.msi`,
  `release/portable/DocWorkspace.exe`.
- See `TEST_GAP_ANALYSIS.md` and `KNOWN_ISSUES.md` for what remains unverified
  on a device or without fault injection.
