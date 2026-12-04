# Distributed-Systems Failure Injection — Report

**Scope:** Windows host (`apps/windows/src-tauri`) and Android client (`apps/android`)
**Method:** reproducible automated failure injection; no mocks on the host side
**Date:** 2026-12-02

## How to reproduce

```text
# Ledger, storage and crash semantics (real router, real SQLite, real files)
cargo test --lib failure_injection_suite -- --ignored --nocapture --test-threads=1

# Transport, TLS and process death (real binary, real sockets)
python _failure_wire.py

# Phone-side contract
cd apps/android && ./gradlew.bat :app:testDebugUnitTest :app:assembleDebug
```

The Rust suite is `#[ignore]`d because it owns the process-wide database handle
and points `DOCWORKSPACE_DATA_DIR` at its own temp folder; running it beside the
end-to-end protocol test would give each of them the other's index.

## Result

| Suite | Checks | Failed | Exit |
|---|---|---|---|
| `failure_tests.rs` (host ledger/storage/crash) | 87 | 0 | 0 |
| `_failure_wire.py` (TLS/socket/process) | 28 | 0 | 0 |
| Android `testDebugUnitTest` (134 tests) | 134 | 0 | 0 |
| `cargo test --lib` (regression) | 11 passed, 2 ignored | 0 | 0 |

## Defects found and fixed

### F-1 (critical) — An unresolved operation was reported as a definite failure

`ops::apply` matched only `COMMITTED`, `CONFLICT` and the in-flight states in its
idempotency branch. A durable row in `REJECTED` or `UNKNOWN_RECOVERY` fell through
to a *fresh* attempt, whose `INSERT INTO ops` collided with the primary key and
returned `INTERNAL`.

Observed before the fix (3 checks failing):

```text
=== 7. Terminal rejection replayed (storage failure, then a retry) ===
[server] apply failed: UNIQUE constraint failed: ops.op_id: Error code 1555: A PRIMARY KEY constraint failed
  [FAIL] a replay returns the recorded reason, not INTERNAL
         | {"detail":"the PC could not save this edit","error":"INTERNAL","status":"REJECTED"}
  [FAIL] the replayed reason matches the original | "INTERNAL" vs "WRITE_FAILED"

=== 8. UNKNOWN_RECOVERY replayed (the host must not guess) ===
  [FAIL] a replay is answered UNKNOWN_RECOVERY, never REJECTED or APPLIED
         | {"detail":"the PC could not save this edit","error":"INTERNAL","status":"REJECTED"}
```

The phone maps `REJECTED` to `FAILED` and shows that detail, so the user was told
the edit had failed while the host held evidence that it could not resolve — the
one thing the protocol forbids. `OpQuery` answered `UNKNOWN_RECOVERY` correctly,
so the two endpoints contradicted each other.

Fixed: replays now return the recorded rejection reason, and a new
`Outcome::Unknown` returns `{"status":"UNKNOWN_RECOVERY"}` — the status the
Android client already handles — without re-running the payload over the evidence.

After the fix: 87/87 checks pass, including
`a replay is answered UNKNOWN_RECOVERY, never REJECTED or APPLIED`.

### F-2 — A database write failure was reported as an internal fault

When the ledger write failed, the error propagated to the handler and the client
received `REJECTED / INTERNAL` — "the PC could not save this edit" — for a
condition it could act on. Fixed: `SQLITE_FULL` → `DISK_FULL`, `SQLITE_READONLY` →
`INDEX_UNAVAILABLE`, both with a detail that states the document was not changed.
Nothing is written before the intent row exists, so the retry is safe.

### F-3 — "Keep mine" cleared a conflict before the PC had the bytes

`SyncEngine.keepMine` resolved the conflict whenever the push produced zero
*conflicts*, which is also true when the PC was unreachable (`waiting > 0`) or the
outcome was unknown. The decision disappeared from the UI while the PC still held
the other version. Fixed: the conflict is resolved only when the outbox row for the
new operation is gone, which `reconcile` does after an `APPLIED` reply.

### F-4 — A newer autosave could be stranded on the phone

If an autosave landed while an operation was in flight, `reconcile` kept the newer
text as a draft but queued nothing, because `enqueueDraftLocked` skips a file that
already has an active operation. The PC stayed behind until the next keystroke.
Fixed: `reconcile` queues the newer draft under a fresh op id against the revision
the PC just confirmed. (A fresh id is required: the committed id would replay its
old result.)

### F-5 — A revoked device was described as never paired

The host answers `401` with `DEVICE_REVOKED`; the client mapped every `401` to
"No longer paired". Fixed: `HostFailure` reads the error code from the body and
uses the "Access was revoked on the PC" wording, which names the actual event.

## Scenario ledger

Legend for **Committed**: the host durably wrote bytes *and* a ledger row.
**Interface**: what the phone is told, verified against the client's state machine.

| # | Scenario | What happened | Persisted | Committed | Duplicate? | Data loss? | Recover? | Interface |
|---|---|---|---|---|---|---|---|---|
| 1 | Duplicate request (×3) | Same `op_id` served three times | 1 version row, 1 revision bump | Yes, once | No — replay of committed result | No | n/a | `APPLIED`, same `new_rev` |
| 2 | Lost response | Push committed, reply discarded | Ledger + bytes | Yes | No — replay idempotent | No | `OpQuery` → `APPLIED` | "Saved to Windows" only after query |
| 3 | Delayed response | Late duplicate after reconcile | Unchanged | Yes, once | No; no conflict row created | No | Immediate | No false "in progress" |
| 4 | Out-of-order ops | Newer edit arrives first, older second | Both kept | Newer only | No | **No** — loser preserved as a conflict copy and indexed | Conflict resolution | "Needs a decision" |
| 5 | Concurrent devices | Two phones, same base rev | Winner on disk, loser copied | One | No | **No** | Conflict resolution | Each device sees only its own conflict |
| 6 | External file change | Notepad wrote between index and push | External bytes adopted, phone bytes copied | No (refused) | No | **No** | Retry on the new rev commits | `EXTERNAL_MODIFIED` |
| 7 | Terminal state replay | Rejection retried | Recorded reason | No | No | No | Recovered storage → retry commits | Now the original reason (was `INTERNAL`) |
| 8 | `UNKNOWN_RECOVERY` replay | Evidence proves nothing | All copies kept | **Unknown** | Not attempted | No | Operator decision only | `UNKNOWN_RECOVERY` (was "failed") |
| 9 | Host crash after replace | Bytes + rev on disk, ledger stale | Ledger finalised from disk | Yes, proved | No | No | Automatic | `APPLIED` |
| 10 | Host crash before replace | Intent only, stray `.dw-*.tmp` | Intent deleted, temp removed | No | No | No | Same `op_id` commits once | Honest retry |
| 11 | Unprovable crash | Disk matches neither original nor intent | Everything kept | Unproven | No | No | Manual only | `UNKNOWN_RECOVERY` |
| 12 | Database interruption | Index refused writes | Nothing | No | No | No | Same `op_id` commits once | `INDEX_UNAVAILABLE` (was `INTERNAL`) |
| 13 | File held open | Windows sharing violation | Ledger rejection | No | No | No | Unlock → commits | `PERMISSION_DENIED` |
| 14 | Disk exhaustion | OS/DB full-volume codes | n/a | n/a | n/a | n/a | Named as storage | `DISK_FULL` |
| 15 | Expired credentials | Expired code refused; revoked token refused | Old pairing intact | No | No | No | Re-pair, then the same `op_id` | `DEVICE_REVOKED` → "revoked" |
| 16 | 120 days idle | Ledger, tokens and conflicts retained | All | Yes | No | No | Immediate | Correct on first call |
| 17 | Corrupt payload | Declared hash ≠ bytes | No intent | No | No | No | Retry with real bytes | `HASH_MISMATCH` |

Wire-level (`_failure_wire.py`), all 28 checks passing:

- Connection dies mid-exchange → `NOT_FOUND`, document unchanged, retry applies once.
- Request cut at 180 bytes → `SSLEOFError`, no committed op, same `op_id` then commits.
- 4 s delayed reply → accepted, applied once (`elapsed 4.0s`).
- Host killed with a request in flight → restart gives a definite verdict (`APPLIED`) that matches the bytes and revision on disk.
- Host identity regenerated → a client trusting the old certificate is refused at the handshake, before any request.
- Host stopped → `ConnectionRefusedError`; restarted → same pairing still authenticates.
- 120 days of backdated state → old ops still settle from the ledger, a new edit commits, the token still works.

## Not fixed — reported

1. **Orphan conflict copy after a crash in the conflict path.** A crash between
   writing the "conflict from …" copy and inserting the `conflicts` row leaves the
   copy on disk with no conflict record. The 60-second reconcile scan indexes it,
   so it becomes a visible file; the retry then produces a second copy. No data is
   lost (the safe direction), but the user sees a stray duplicate.
2. **OkHttp may retry a POST invisibly.** `retryOnConnectionFailure` defaults to
   true. For `/v1/ops` this is harmless — `op_id` makes it idempotent, and tests 1
   and 3 prove it. For `/v1/pair` the code is single-use, so a silently retried
   pairing request would answer `PAIRING_CODE_INVALID` after the PC had in fact
   paired. Low likelihood (small request, `HostApi` is built per call so
   connections are not reused), but it is unrecoverable from the phone.
3. **The retry budget can turn "the PC is off" into "Needs attention".** Eight
   attempts with a 5-minute cap exhausts in roughly 20 minutes of a switched-off
   PC. The state is honest and the bytes are safe, but a normal condition is
   presented as an error.
4. **Blocking database I/O inside async handlers.** `ops::apply` holds a
   `std::sync::Mutex` and performs file I/O on a Tokio worker thread. Injected
   latency would stall the runtime rather than apply back-pressure.
5. **No real full volume.** ENOSPC was verified by injecting OS error codes
   (112/39/28) and `SQLITE_FULL` by constructing the rusqlite error; the write path
   was exercised against a read-only index. A genuinely saturated volume was not
   reproduced on this machine.

## Unverified

- **Android on-device behaviour.** The JVM suite (134 tests) covers the state
  machine, retry policy and the new failure contract; no device or emulator was
  connected, so process death on a real phone and the on-screen text were not
  observed. `adb devices` returned empty.
- **The `keepMine` and stranded-draft fixes** (F-3, F-4) are compile- and
  logic-checked only: the outbox is Room-backed, and this project has no
  instrumentation test that runs it.
- **Real power loss.** Crashes were injected by writing the exact on-disk and
  ledger states the code documents as its crash windows, and by killing the
  process; the machine was not power-cycled.
