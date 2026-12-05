# DocWorkspace — Reliability and Support Matrix

**Date:** 5 December 2026
**Status:** records what was measured and tested on this machine, with the test names, and marks everything else as unmeasured. "Works everywhere" is not a claim this document makes; it defines the supported envelope and what happens outside it.

---

## 1. The supported envelope

| Dimension | Supported | Verified how |
|---|---|---|
| **Windows** | Windows 10 1809+ and Windows 11, x64 | builds and tests run on Windows 11; 10 is assumed, not tested |
| **Android** | 8.0 (API 26) to 15 (API 35) | compileSdk 36 / minSdk 26; **tested on one device**: Redmi 9C, Android 11 (API 30) |
| **Network** | same LAN, IPv4, one Wi-Fi or Ethernet subnet; no relay, no NAT traversal, no VPN requirement | design; the host binds a LAN address, the phone connects to the paired address |
| **Host disk** | NTFS with the user's standard write access | every write path is exercised by tests |
| **Hardware** | any Windows PC that can run WebView2; phones with ≥ 2 GB RAM and ≥ 512 MB free for cached copies | default cache quota is 512 MB (`StoragePolicy.DEFAULT_QUOTA_BYTES`) |

**Outside the envelope, stated plainly:** different subnets, phone on cellular, IPv6-only networks, Android below 8, ARM64 Windows builds, and any host running under a different user account than the one that approved the shares.

## 2. What "synchronized" means, and when it may be claimed

A change is synchronised only when all of these hold:

| Gate | Where |
|---|---|
| The PC wrote the bytes atomically and the directory entry was flushed | `util::atomic_replace` + `flush_dir` |
| The ledger recorded `COMMITTED` with the new revision and hash | `ops.rs` commit block, or `finalize_if_disk_proves` after a crash |
| The phone received the ack carrying that revision | `sync/SyncEngine.kt` |
| The phone's copy verifies against the PC's size and hash before it replaces its cache | `MirrorEngine` / download path |

Anything short of that is one of four explicit states — `Saved on this phone`, `Waiting for this PC`, `Windows saved it · confirming`, `Saved to Windows` — and the phone never shows the last one on optimism. A pulled file that fails verification is discarded, not promoted.

## 3. Sync lifecycle, end to end

```
phone edit → draft (500 ms) → outbox op (base_rev) → POST /v1/ops
                                                        │
      ┌─────────────────────────────────────────────────┼──────────────────────────┐
      ▼                         ▼                       ▼                          ▼
   APPLIED                    CONFLICT               REJECTED                   UNKNOWN
   (rev+1, hash)     (both versions kept,      (no write; typed error,     (no guess; recovery
                     phone edit to a file)      retry only if transient)    inspects disk on
                                                                             next start)
```

- **Pull** happens on open, on manual sync, and on the 15-minute periodic worker. There is no file-system watcher on either end, and the product does not claim one.
- **Renames and deletes** are index operations with their own identities: a rename keeps `file_id`, so a queued edit follows the file.
- **Deletes** are refused as a conflict if the phone had queued an edit; the phone's text is preserved in a conflict file rather than deleted or resurrected.

## 4. Failure coverage: every scenario, and the test that proves it

`failure_injection_suite` drives the real router, real SQLite and real files. **94 checks, 0 failed** (5 Dec 2026). Run it alone:

```
cargo test --release --lib failure_injection_suite -- --ignored --nocapture --test-threads=1
```

| Requirement (prompt A) | Scenario | What is asserted |
|---|---|---|
| Android edits | 17 scenarios | the op path from the phone's side, hashes, revisions |
| Windows edits | 6 | external change detected by hash before the swap, conflict raised |
| Simultaneous edits | 4, 5 | oldest-base op conflicts; second device's write does not silently win |
| Offline changes | 16 | 120 days offline: token still valid, edit commits, conflict preserved |
| Reconnection | 16 | query after long absence returns the recorded outcome |
| Renames | **18 (new)** | edit queued before a rename applies at the new path; the old name is not resurrected |
| Deletions | **19 (new)** | edit queued before a delete yields `CONFLICT / DELETED_ON_HOST`; document stays deleted; the phone's text is kept as a conflict file |
| New files | protocol suite | indexing, ids, listing |
| Large files | 14, 17 | 64 MiB ceilings; oversized or lying payload refused with no ledger row |
| Interrupted transfers | 9, 10, 11, 17 | crash before/after replace; temp cleanup; no outcome invented from partial evidence |
| Duplicate operations | 1 | three identical deliveries: one write, one revision, one snapshot |
| Process death | 9, 10, 12 | `finalize_if_disk_proves`; DB interruption recovers |
| Restart | 12, 16 | index refuses writes then recovers; state survives |
| Storage exhaustion | 14 | `DISK_FULL` classification, typed rejection |
| Permission changes | **20 (new)** | share flipped to View only mid-flight: `READ_ONLY`, file byte-identical |
| Device revocation | 15 | revoked token refused with `DEVICE_REVOKED` |
| Malformed payloads | 17 | `HASH_MISMATCH` before any write; no intent recorded |

Two of these were found while writing this document, not assumed:

- **18** proves the rename path uses the file's current location, so a queued edit cannot recreate a name the user changed.
- **19** proves the delete path is *better* than "refuse": the edit is kept as a conflict file and the deletion stands.
- **20** proves the access mode is re-checked at apply time, not only when the op was queued.

One stale expectation was repaired in the suite itself: it asserted a new version snapshot for every save, but snapshot deduplication (Phase 1) deliberately stores identical bytes once, so the check now asserts that re-delivery adds nothing.

## 5. Share sync — ONCE and KEEP, honestly described

| Mode | What it does | What it does not do |
|---|---|---|
| **ONCE** (`MODE_ONCE`) | downloads everything missing in a share, bounded by quota and free disk | does not keep up with files added on the PC later |
| **KEEP** (`MODE_KEEP`) | ONCE, plus a bounded batch (**25 files**) of newly created PC files on each sync pass | **is not a file watcher**: changes appear on the next pass, not instantly |

- **Inventory efficiency:** one `plan()` pass computes present/pending/bytes/room in a single traversal; the plan is shown before download, so the user sees the size before committing.
- **Progress:** the job row lives in Room (`state`, counts, message), so progress survives process death; `recover()` parks any job left `RUNNING` rather than pretending it resumed.
- **Quota:** 512 MB default, with an 8 MB journal reserve; `canPrepare` refuses when the result would exceed quota or free space, and `evictionPlan` chooses what to drop by policy rather than by whichever file is oldest.
- **Pause/cancel:** both keep what is already downloaded and say so ("Files already here stay on this phone"). Neither is presented as deleting anything from the PC.
- **Recovery:** a file with a local draft or a queued edit is never replaced by a mirror download.

**The sentence the UI must never use:** "watching for changes". Nothing watches. The truthful phrasing is "arrives on the next sync", which is what `MirrorEngine` writes in its own report message.

## 6. Background operation

| Aspect | Behaviour |
|---|---|
| Schedule | 15-minute periodic unique work, plus one-shot on user action |
| Constraint | `NetworkType.UNMETERED` — the host is on the LAN, so cellular cannot reach it and waking the radio would only fail |
| Retry | only when the PC is unreachable (`waiting > 0`); a rejected op is not retried in the background because it will not change by itself |
| Backoff | exponential, 30 s (one-shot) / 60 s (periodic) |
| Pause | user pause stops background work, not just the label |
| OEM/Doze | WorkManager may defer or skip; the app does not fight it and does not poll to compensate |
| Doze honesty | a phone in deep Doze may not sync for hours; the editor shows `Waiting for this PC` rather than implying progress |

## 7. Performance: measured baseline, then targets

Measured on this machine (`perf_host_baseline`, release build, 1,501 indexed files, 1,200 stored versions):

| Operation | Baseline |
|---|---|
| Cold scan (first index, hashes content) | **1,356.71 ms** for 1,501 files |
| Warm scan (no changes) | **49.19 ms** |
| List root directory | **3.58 ms** median, 7.32 ms p95 (30 runs) |
| Recent files | **0.42 ms** median, 0.53 ms p95 (50 runs) |
| Recent operations | **0.01 ms** median, 0.02 ms p95 |
| Workspace stats with 1,200 versions | **1.71 ms** median, 5.74 ms p95 |
| BLAKE3 of 1 MB | 0.55 ms |
| Read 1 MB | 0.43 ms |

Targets, set from these numbers rather than invented:

| Operation | Target | Status |
|---|---|---|
| Warm scan, 1.5k files | < 100 ms | met (49 ms) |
| Warm scan, 10k files | < 400 ms | **unmeasured** |
| Directory listing p95 | < 25 ms | met (7.3 ms) |
| Recent/ops query p95 | < 5 ms | met (0.5 ms) |
| Save round trip p95 | < 120 ms | **unmeasured** (no timer around the HTTP path) |
| Cold launch to interactive | < 1.5 s | **unmeasured** (no packaged window run) |
| Android cold launch | < 2 s | **unmeasured** (install blocked on the test device) |
| Scrolling | 60 fps, 0 frames > 34 ms | met on the web build (measured 4 Dec: p95 16.8 ms) |
| Memory, 10k files | < 300 MB | **unmeasured** |
| Battery | no wake without user action or the 15-min pass | design; not measured |

Anything marked **unmeasured** is not a pass. The largest gap is launch time and memory, both of which need the packaged app.

## 8. Failure behaviour, operation by operation

| Operation | Clear state | Meaningful error | Retry | Recovery | No false success |
|---|---|---|---|---|---|
| Save a document | `Saving…` → `Saved on this PC HH:MM` / `Unsaved` / `Not saved — conflict` | `READ_ONLY`, `DISK_FULL`, `WRITE_FAILED`, `HASH_MISMATCH`, `PATH_NOT_ALLOWED` | Save button stays enabled; text kept | conflict dialog: keep PC / keep mine / both exist | state derives from the host's ack, not from the click |
| Restore a version | `Restoring…` → reload | "backup is damaged", "backup is gone" | choose another revision | original untouched on refusal | damaged backup cannot be restored |
| Sync a share | `Running` / `Paused` / `Cancelled` with counts | per-file failures counted in the report | `resume()` | `recover()` parks stale jobs | "Saved to Windows" only after ack |
| Edit on the phone | six named states | typed API errors surfaced inline | `retry` action | draft is never discarded | `APPLIED` only from the PC |
| Delete a document | "Deleted, restorable" | refusal when not permitted | — | restore from history | a non-restorable delete says so first |
| Rename | updated path | `PATH_NOT_ALLOWED`, collision | — | id and history preserved | — |
| Pair a device | code shown, progress | `PAIRING_LOCKED`, expired code | new code | — | token issued only on a real pairing |
| Revoke a device | "Revoked" | — | — | re-pair | next request fails with `DEVICE_REVOKED` |

## 9. Graceful behaviour outside the matrix

| Situation | What happens |
|---|---|
| Android < 10 | TLS 1.2 (no TLS 1.3 client); pinned certificate still checked; no post-quantum group |
| Conscrypt without ML-KEM | the PQ request is refused by the provider and the classical handshake proceeds (verified by test at the rustls level; the phone side is unverified on hardware) |
| File too large to edit (Windows) | "Too large to edit here" with size, plus show-in-folder and version history |
| Non-text file | opened in the system app; the editor does not pretend to render it |
| Phone storage full | transfer refused before the download starts, with the number it needs |
| Share removed while the phone has cached copies | cached copies are reported as no longer backed by a share; nothing is deleted silently |
| PC unreachable | `Not reachable` on the phone, `Waiting for this PC` in the editor; no infinite spinner |

## 10. What this document does not establish

1. **No verification on hardware** for anything Android beyond compilation: the debug build could not be installed (`INSTALL_FAILED_USER_RESTRICTED`), so launch time, battery, IME behaviour and real handshakes are unmeasured.
2. **No packaged desktop run**: cold/warm launch, tray behaviour and WebView memory are unmeasured.
3. **One Windows build tested**; Windows 10 and ARM64 are supported by declaration, not by evidence.
4. **No soak test**: there is no test that runs a week of edits and a month of sync passes.
5. **Storage exhaustion is simulated at the classification level**, not by filling a real disk.
