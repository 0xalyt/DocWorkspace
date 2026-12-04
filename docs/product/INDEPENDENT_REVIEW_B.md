# Independent Review B — Synchronization and Data-Loss Audit

**Date:** 2026-12-03
**Scope:** Android client (Compose, Room v5, WorkManager, OkHttp) ↔ Windows Tauri/Rust host (axum, rusqlite, BLAKE3).
**Mode:** report only. No source file was modified.
**Rule applied:** a 200 response is treated as *a claim*, not as evidence. Every "safely synchronized" statement below is traced to a durable record (op row, fsynced file, hash read back).

---

## 0. What was executed

| Check | Command | Result |
|---|---|---|
| Host unit + protocol suite | `cargo test --release` | 11 passed, 2 ignored, exit 0 |
| Host failure-injection suite (normally skipped) | `cargo test --release -- --ignored --test-threads=1` | **`failure_injection_suite` passed** (17 scenarios); `perf_host_baseline` **failed**: `no such table: roots` |
| Android unit tests (sync/state/retry) | `:app:testDebugUnitTest` | 134 tests, 0 failures |
| Static trace | full read of `SyncEngine`, `MirrorEngine`, `Repository`, `FileStore`, editor save path, `ops::apply`, `ops::create`, `recovery`, `util::atomic_replace` | see evidence refs below |

The 17 host scenarios that **do pass** are real executable evidence and are cited where relevant: duplicate delivery, lost reply, delayed reply, out-of-order, two devices, external modification, terminal rejection replay, UNKNOWN_RECOVERY replay, crash after replace, crash before replace, unprovable crash, index interruption, file held open, disk exhaustion, expired credentials, 120-day reconnection, malformed payloads.

The `perf_host_baseline` failure is not a product defect, but it proves the point that matters: the two `#[ignore]`d suites are outside every green run, and one of them has silently rotted.

---

## 1. The guarantee chain, as actually implemented

**Phone → PC**
1. `saveDraft` writes `journal/<fileId>.md` with `fsync`, *then* the Room `drafts` row (`Repository.kt` `writeDraftLocked`).
2. `enqueueDraftLocked` freezes the draft text into an `outbox` row with a UUID `opId` and a `baseRev`.
3. `SyncEngine` pushes; the host records durable intent (`INTENT_RECEIVED`) before touching disk, rejects on payload hash mismatch, checks `base_rev` under an optimistic lock, re-hashes the file immediately before the swap, writes through temp + `fsync` + `ReplaceFileW`, flushes the directory, then commits the ledger.
4. APPLIED replay is idempotent on `op_id`; `finalize_if_disk_proves` settles a crash window from the bytes themselves.
5. The phone marks `ACKNOWLEDGED` before touching local state, then reconciles the local copy; only then is the outbox row deleted.

**PC → Phone**
1. `pullChanges` skips any file with a draft, an active op, or an open conflict.
2. Download goes to a sibling `.part`, is checked for size *and* SHA-256, `fsync`ed, then promoted by atomic rename.
3. The cache row's `rev`/`contentHash` are taken from the response, so a later "unchanged" decision depends on the host's own hash.

This design is unusually good: the dangerous ordering (durable intent before bytes, bytes before ledger, ledger before local claim) is respected nearly everywhere. **The defects below are concentrated in the Android client's local-state transitions and in two concurrency edges, not in the host write path.**

---

## 2. Findings

### A1 — Two downloads of the same file can share one staging file and corrupt it (S2, silent data corruption)

**Evidence**
- `FileStore.tempFor(target)` is deterministic: `.<target.name>.part` (`FileStore.kt`).
- Three writers use it with **independent** locks:
  - `SyncEngine.pullChanges → refreshEntry` (guarded by `SyncEngine.gate`),
  - `MirrorEngine.runLocked` (guarded by `MirrorEngine.gate`),
  - `Repository.download` (guarded by nothing).
- `SyncEngine.gate` and `MirrorEngine.gate` are different `Mutex` instances; `Repository.download` has none.

**Failure scenario.** A KEEP share is downloading `report.docx` while a periodic sync pulls the same file, or the user taps Download twice, or taps Download while the mirror runs. Two `FileOutputStream`s open the same `.part` path. Both write, both `fsync`, both call `promote`. The promoted file is an interleaving of two streams, while the cache row stores the *declared* hash from the headers.

**Worst part:** the next sync compares `meta.contentHash == entry.contentHash` (both are the host's true hash) and answers **UNCHANGED forever**. The corruption is invisible indefinitely.

**Expected:** one writer per target file (a per-file lock or unique temp names).
**Actual:** interleaved writes promoted as verified.
**Status:** static analysis; not reproduced (would require a new test, excluded by the no-code-change rule).

### A2 — "Keep mine" / "Keep the PC copy" can discard text typed *after* the conflict appeared (S2, user-work loss)

**Evidence**
- The editor stays editable in `DocState.CONFLICT`: `editable = permissionEditable && isText && !oversized && state != DELETED` (`EditorScreen.kt`). CONFLICT is not excluded.
- Autosave therefore keeps writing the **newest** text into `drafts`.
- `SyncEngine.keepMine` then does `db.draftDao().upsert(DraftEntity(..., content = conflict.localContent ...))` — the conflict's *older* snapshot replaces the newer draft.
- `SyncEngine.keepHost` calls `db.draftDao().delete(fileId)` — the newer draft is deleted outright. The UI message says "Your edit was discarded", which describes the conflict text, not the newer typing.

**Reproduce:** create a conflict; type another paragraph; open Conflicts; choose "Keep mine". The paragraph typed after the conflict is gone, and the PC receives the pre-conflict text only.

**Expected:** the newest local text is what "mine" means, or editing is locked while a conflict is open.
**Actual:** the newest text is silently replaced by the conflict snapshot.

### A3 — A file deleted on the PC can never be resolved from the phone (S2, dead-end loop)

**Evidence**
- `ops::apply`: `if file.deleted || file.rev != op.base_rev { reason = "DELETED_ON_HOST" ... }` — the `deleted` test ignores `base_rev`, so **every** replay conflicts, no matter what revision the client sends.
- `keepHost` (`SyncEngine.kt`) downloads the file; `file_content`/`file_meta` are 404 for a deleted row, so it returns `false` and the conflict stays.
- `keepBoth` writes the local copy and then calls `keepHost`, so it also returns `false`.
- Each attempt still writes a fresh conflict copy on the PC (`write_conflict_copy`), so retries multiply files.

**Reproduce:** delete a document on the PC; edit its cached copy on the phone; sync (conflict); tap "Keep mine", then "Keep both", then "Keep the PC copy".

**Expected:** one of the three choices reaches a terminal state.
**Actual:** all three fail; the conflict cannot be dismissed; the PC collects `… (conflict from …)` files.

### A4 — Orphan-draft recovery can silently overwrite a PC edit (S2, the only true silent-overwrite path found)

**Evidence**
- `Repository.recoverOrphanDrafts()` runs on every `start()` and rebuilds a missing draft row with `baseRev = cache?.rev ?: 0`.
- The journal file carries no revision of its own.

**Scenario.** The user edits at rev 5; the process dies after the `fsync` of the journal but before the Room upsert; the PC edits the document to rev 6 while the app is dead (another PC app, or the phone stays closed for a day); the app starts, recovery adopts `baseRev = 6`, and the next send passes the host's optimistic lock. The PC's rev-6 edit is overwritten with **no conflict and no copy**.

Every other conflict path preserves both sides; this one does not.
**Expected:** the journal records the base revision, or recovery treats the draft as conflicting when `cache.rev` changed.
**Actual:** the newest host revision is adopted as the draft's base.

### A5 — A full disk crashes the app in the save path (S3, loss of the tail of an edit)

**Evidence**
- `Repository.saveDraft`/`writeDraftLocked` calls `FileStore.writeSynced`, which lets `IOException` escape.
- The editor's autosave calls it inside `LaunchedEffect(field.text, …)` with no `try/catch` (`EditorScreen.kt` ~258-275); `send()` likewise (`scope.launch`).
- `StoragePolicy` is consulted by `download`, `MirrorEngine` and `canPrepare` — **never** by the journal/draft write.

**Scenario.** Free space runs out while typing. The 500 ms autosave throws `ENOSPC` out of a composition coroutine → uncaught exception → process crash. The journal was not written; anything typed since the last successful save is gone.

**Expected:** a failed journal write is surfaced ("not enough space"), and typing continues in memory.
**Actual:** crash; text at risk.

### A6 — Repeated Send while a conflict is open creates a new conflict copy per attempt (S3, duplication)

**Evidence:** `enqueueDraftLocked` checks only `outboxDao().activeFor(fileId)`; a conflicted op is stored as `FAILED`, so `activeFor` returns null and a fresh op is queued. That op carries the stale `draft.baseRev`, so the host answers CONFLICT again and writes another copy of the phone's text into the share. `retryFailed()` deliberately skips conflicted files, but the *editor* does not.

**Expected:** at most one outstanding op per conflicted file.
**Actual:** one new PC file per Send, and `recordConflict` overwrites the stored `localContent` each time.

### A7 — Mirror job state survives a kill as "RUNNING"; recovery code is unreachable (S3)

**Evidence:** `MirrorEngine.recover()` is defined but **called nowhere** (only `keepUp` calls `parkRunning`, and `keepUp` is never invoked by `SyncWorker` — see Review A P0-1). A `MirrorEntity` left in `RUNNING` by process death is shown as running indefinitely on a build where the background path never fires.

**Expected:** the Offline screen parks interrupted passes on launch.
**Actual:** stale RUNNING row until a manual share action.

Related, smaller: Android never sweeps abandoned `.part` files (Windows sweeps `.dw-*.tmp` on startup), so interrupted downloads count against the quota forever.

### A8 — `keepMine` can report failure after succeeding (S4)

`SyncEngine.keepMine` applies the op, resolves the conflict, then calls `client.health()`. A Wi-Fi blip on that final call throws, so `ConflictsScreen` shows "Still unresolved" for a conflict that is already gone from the DB. The user is told the opposite of the truth.

### A9 — PC deletions are never noticed by the background keeper (S4)

`markRemoved` runs only when `limit == Int.MAX_VALUE && plan.pending.isEmpty()` — i.e. only on a full manual pass, never on the 25-file KEEP batch. Files deleted on the PC keep their "current" appearance on the phone.

### A10 — The ignored test suites are not in any gate (S4, process)

`failure_tests.rs:229` and `perf_tests.rs:41` are `#[ignore]`d. The failure suite is the only executable proof of crash atomicity; the perf suite is now broken (`no such table: roots`) and nobody noticed. Any claim of durability coverage should name this gap.

---

## 3. Scenario matrix

| # | Scenario | Expected | Actual | Evidence | Severity |
|---|---|---|---|---|---|
| 1 | Android edit, then PC edit, both while connected | Second writer conflicts; both versions preserved | Correct: `base_rev` mismatch → CONFLICT + phone bytes written beside the file | `ops.rs` 238-283, failure suite #5/#6 | None |
| 2 | PC edit, then Android edit from a stale cache | Conflict, no overwrite | Correct: `file.rev != base_rev` → conflict copy; phone draft kept | `ops.rs` 238 | None |
| 3 | Both devices write the same file at once | Serialised; loser conflicts | Correct: single `ops` ledger, owner check per `op_id` | failure suite #5, `ops.rs` 61-73 | None |
| 4 | App killed during a save | Nothing after the last journal write is lost | Journal is `fsync`ed before the Room row; orphan recovery rebuilds. **Gap:** the rebuilt `baseRev` is the current cache rev, so a PC edit made while dead is overwritten silently | `Repository` `writeDraftLocked`, `recoverOrphanDrafts` | **S2 (A4)** |
| 5 | Network drops mid-transfer (download) | No partial file becomes current | Correct: size + SHA-256 verified, temp deleted, `fsync` before rename | `HostApi.downloadTo`, `FileStore.promote` | None (except A1 concurrency) |
| 6 | Network drops after the host commits (push) | No duplicate write, no lost edit | Correct: op id idempotent; `AMBIGUOUS` → `/v1/ops/query`; `NOT_SENT` → requeue | `SyncEngine` 100-200, `SyncOutcome`, failure suite #1-3 | None |
| 7 | Windows restart/power cut during a write | Either old or new bytes, never a mix; ledger agrees | Correct: temp+fsync, `ReplaceFileW`, dir flush, `finalize_if_disk_proves`, `UNKNOWN_RECOVERY` when unprovable | `util.rs`, `recovery.rs`, ops.rs 1407 | None |
| 8 | Android killed during a mirror pass | Progress preserved; pass resumable; no false "running" | Bytes already promoted are valid; **job row stays RUNNING** because `recover()` has no caller | `MirrorEngine.kt:209` | S3 (A7) |
| 9 | Duplicate sync requests (UI + WorkManager) | One push per op; no double download | Push: correct (static `gate`, unique work `KEEP`). Download: **two writers share one `.part`** | `SyncEngine.gate`, `MirrorEngine.gate`, `FileStore.tempFor` | **S2 (A1)** |
| 10 | File deleted on the PC | Phone keeps bytes, marks removed; edit becomes resolvable | Marks `hostDeleted` correctly, but any edit dead-ends: all three resolutions fail | `apply` deleted branch; `keepHost`/`keepBoth` | **S2 (A3)** |
| 11 | File renamed/moved on the PC | Same document keeps its identity | Correct: `remap_index_paths` keeps the id and updates `rel_path`; phone's copy stays valid (stale `relPath` display only). Earlier suspicion of duplication via rename is **withdrawn** | `index.rs:625-760` | None |
| 12 | Storage exhaustion (PC) | Refuse before touching the document | Correct: `SQLITE_FULL`/permission classified, `REJECTED` with a reason, nothing written | `ops.rs` 187-215, failure suite #14 | None |
| 13 | Storage exhaustion (phone) | Editions still land in the journal; no crash | Downloads pause honestly. **Journal write crashes** the app; nothing reserves space for drafts | `writeDraftLocked`, `StoragePolicy` usage | S3 (A5) |
| 14 | Two queued edits to one file | At most one active op, newest content wins | Correct while an op is active; **broken after a conflict** (new op per Send) | `enqueueDraftLocked` | S3 (A6) |
| 15 | Conflict resolution with later typing | Newest local text preserved or explicit choice | **Discarded silently** by `keepMine`/`keepHost` | `SyncEngine.keepMine/keepHost` | **S2 (A2)** |

---

## 4. What is genuinely solid (stated so the risk list is not misread)

- Durable intent precedes every host write; the ledger, not the response, is the source of truth.
- Payload corruption in transit is caught twice (declared vs computed hash; temp file re-hash after write).
- External modification of a PC file is detected by re-hashing immediately before the swap, adopted into the index, and never clobbered.
- Creates cannot overwrite: `NAME_TAKEN`, hard-link install, `create_new`.
- Download verification is real: size, SHA-256 from the header, `fsync`, atomic promote, temp deleted on any failure.
- Room migrations 1→5 are additive `ALTER`/`CREATE` only; nothing drops user data (but they remain untested — Review A P0-3).

## 5. Ranked remediation order

1. **A1** — per-file download lock (or unique temp names) across all three downloaders. Silent corruption is the worst outcome in this list.
2. **A4** — persist `baseRev` in the journal filename/header; on recovery, if `cache.rev` moved, treat the draft as conflicting.
3. **A2** — make "Keep mine" use the newest draft, or lock editing while a conflict is open.
4. **A3** — let `keepMine` target a deleted file explicitly (recreate at a new revision, or refuse with a "Save as new file" path) instead of looping.
5. **A5** — wrap journal writes; reserve space and surface "not enough space" without crashing.
6. **A6** — refuse to enqueue a new op for a file with an open conflict.
7. **A7/A9** — call `parkRunning()` on launch; sweep `.part`; run `markRemoved` on background passes too.
8. **A8/A10** — drop the trailing `health()`; gate or fix the ignored suites.

## 6. Limits of this audit

No new tests were written (the brief forbids code changes), so A1, A2, A4, A5 and A6 are established by source trace plus the existing suites' coverage, not by an executed reproduction. A1 in particular is a concurrency argument: it is provable from the shared temp path and the separate mutexes, but the interleaving was not forced at runtime. The host-side scenarios were executed.
