# A. System Architecture and Component Boundaries

## Goals
- Windows = authoritative source of truth for files.
- Android = thin client with minimal local storage (on-demand + bounded cache).
- Offline editing, durable journaling, safe sync with conflicts.
- Authenticated pairing, encrypted transport, strict access control.
- Recoverable from crashes/shutdowns/network failures/disk full.

## High-level topology
```
[Windows Host (Tauri+Rust)] <---(mTLS/Noise, authenticated)--> [Android App (Kotlin/Compose)]
                |                                                              |
           File System (NTFS)                                         Local DB + Content Store (Room/SQLDelight/SQLite)
                |                                                              |
           Index/Version DB                                                Cache + Edit Journal
```

## Component boundaries

### Windows (Tauri)
| Component | Responsibility | Notes |
|---|---|---|
| `fs-watcher` | Monitor selected roots for create/update/delete/rename | Use `notify`/ReadDirectoryChangesW; handle moves/atomic writes. |
| `file-index` | Track file identity, size, mtime, content hash (blake3/sha256), revision (monotonic + UUID), parent/root, permissions | Persists to SQLite; supports incremental scans. |
| `access-control` | Enforce approved paths only; path canonicalization; deny traversal/symlink escapes | Must normalize and validate against allowlist. |
| `content-store` | Read file bytes safely; chunking; support range reads; integrity checks | Never trust paths from network. |
| `sync-engine` | Versioned protocol, op log, ACKs, retries/idempotency, reconciliation | Source of truth for revisions/ops. |
| `pairing/auth` | Device pairing (e.g. QR + short code), key exchange (Noise/X25519), cert/pinning, rotation/revocation | Keys in OS keystore/TPM where possible. |
| `transport` | Encrypted channel (mTLS or Noise), discovery filtered post-auth, backpressure | Local network first; no cloud required. |
| `backup/txlog` | WAL/transactional updates; atomic rename; crash-safety | Critical for "committed only after durable write". |

### Android (Kotlin/Compose)
| Component | Responsibility | Notes |
|---|---|---|
| `ui` | Document workspace, status chips (remote/offline/pending/conflict/storage), conflict UI | Apple-inspired, info-dense without clutter. |
| `pairing` | Pairing flow, trust device, key storage (Android Keystore/StrongBox) | Biometric/secure hardware preferred. |
| `sync-client` | Protocol client, op queue, retries, reconciliation, conflict detection | Must work when host offline. |
| `edit-journal` | Durable log of pending edits/ops with base revision, opId, integrity | Survives restarts/reboots; protected from eviction. |
| `content-cache` | Bounded cache by size/age/type; LRU with pinned/locked items (pending edits) | Eviction never drops only copy of pending edit. |
| `offline-prep` | Explicit download for offline use; estimate space; warn for large files | Blocks claiming "offline editable" until prepared. |
| `db` | SQLite/Room for metadata, revisions, op queue, conflicts, cache index | Transactional. |
| `file-handlers` | Type-specific editors/viewers; external apps optional; handle partial content | Must enforce "never edit uncached arbitrary content offline". |
| `crypto` | Encrypt at-rest for cached blobs/journal if needed; verify integrity | Keys from Keystore. |

### Shared
| Component | Responsibility |
|---|---|
| `protocol` | Protobuf/Cap'n Proto/flatbuffers; versioned messages, compatibility rules, error codes |
| `ids` | Stable fileId (content+path+device-scoped or server-generated), opId (ULID/UUIDv7), revisionId |
| `crypto-prims` | Hashing (Blake3), AEAD, key exchange, signatures |
| `logging/diag` | Structured, redaction-aware logs; no PII in plaintext logs |

## Design principles
- Correctness > polish. "Committed" requires fsync/durable write + verification.
- Least privilege: allowlist paths, no arbitrary network FS.
- Offline-first: host down is normal case.
- Explicit over implicit: no auto-download-all.
- Fail safe: conflicts preserved, never overwrite unexpected revision.
- Deterministic recovery: idempotent ops, replay journal.

## Known constraints/risks
- NTFS atomicity/moves/short names/symlinks; ReadDirectoryChangesW edge cases.
- Android scoped storage, doze/app standby, background restrictions.
- Large files: memory pressure, partial transfer, disk full.
- Delta patches not universal (binary/DB formats); must support full-content fallback.
- Keystore availability varies (StrongBox not universal).
- Network discovery spoofing (must require auth).

# B. File Identity and Revision Model

## File identity
- `file_id` (stable): derive from (root_id, rel_path_canonical) at index time OR assign on first approval; must survive rename if tracked. Prefer stable ID independent of display name where possible; track path history.
- `root_id`: identifies approved Windows root/folder.
- `rel_path`: canonicalized, no `.`/`..`, no absolute paths from peer, no symlink targets outside root.
- `device_id`: pairing identity.
- `inode/volume` (Windows) as hints only, not sole identity.

## Revisions
- `rev` (monotonic per file, host-assigned): increment on committed host changes.
- `base_rev`: revision the edit was based on.
- `content_hash`: Blake3 of full content at that revision (for integrity; may be sampled for large files, but full verification on commit).
- `size`: bytes.
- `mtime`: observed time (untrusted alone).
- `op_log_head`: points to last applied op.

## Versioning rules
- Every committed state has (file_id, rev, content_hash, size).
- Edit ops must carry `expected_base_rev == current_rev` at apply time or be rejected as conflict.
- Host is authority for rev numbers on its files; client tracks its own view + pending base.
- History: retain recent revisions/ops for recovery/conflict forensics (bounded).

## Identity invariants
- Renames/moves: detect via (content_hash+size) heuristics + index continuity; require confirmation or tracked mapping.
- Duplicates: treat as different files unless explicitly linked.
- Deletion: tombstone with `rev`, `deleted_at`, `deleted_by`.
- Cross-device IDs never assumed equal without mapping.

# C. Synchronization Protocol and State Machine

## Protocol principles
- Versioned: `proto_version` in every message; compatibility matrix.
- Authenticated: only post-pairing messages processed.
- Idempotent: `opId` globally unique; server tracks applied set.
- Exactly-once effect where possible via idempotency keys + transactional commit.
- At-least-once transport with dedup.
- No implicit trust of discovery.

## Message types (sketch)
| Msg | Purpose |
|---|---|
| `PairHello/Challenge/Response` | Authenticated pairing, key exchange |
| `IndexSyncRequest/Response` | Diff index (by file_id/rev/mtime/hash) |
| `FetchRequest/Response(chunk)` | On-demand content/range/chunked |
| `OpPush` | Push edit op (with base_rev, content/patch, hash) |
| `OpAck/Nack` | Result, new_rev or conflict reason |
| `Reconcile` | Find divergent states after disconnect |
| `Heartbeat` | Liveness, backpressure |
| `Tombstone/Notify` | Deletions/conflicts/updates |

## State machine (file-level)
**Host and client states are separate.** See PROTOCOL_SPEC.md for full definitions.

Client states: `REMOTE` | `CACHED` | `OFFLINE_PREPARED` | `SAVED_LOCALLY` | `WAITING_TO_SYNC` | `SYNCING` | `HOST_COMMITTED_LOCAL_RECONCILE_PENDING` | `RECONCILED_WITH_HOST` | `CONFLICT_REQUIRING_RESOLUTION` | `UNKNOWN_OUTCOME` | `DELETED` | `ERROR`

Transitions (key):
- REMOTE -> CACHED: on-demand fetch partial/full into cache (evictable unless pinned)
- CACHED/OFFLINE_PREPARED -> SAVED_LOCALLY: local edit (journal write first) - UI may claim "Saved on device"
- SAVED_LOCALLY -> WAITING_TO_SYNC: queued for transport
- WAITING_TO_SYNC -> SYNCING: in flight
- SYNCING -> HOST_COMMITTED_LOCAL_RECONCILE_PENDING: host reports COMMITTED
- HOST_COMMITTED_LOCAL_RECONCILE_PENDING -> RECONCILED_WITH_HOST: reconciliation complete - UI may claim "Saved on PC"
- SYNCING -> CONFLICT_REQUIRING_RESOLUTION: conflict
- Any -> CONFLICT_REQUIRING_RESOLUTION: base_rev mismatch / hash mismatch / host modified
- -> DELETED: tombstoned on either side
- ERROR/UNKNOWN_OUTCOME: recoverable via retry/reconcile. UNKNOWN_OUTCOME never guessed.

**Never use SYNCED and COMMITTED interchangeably.**

## Sync rules
- **Optimistic locking**: `expected_base_rev`. Reject if != current host rev -> conflict.
- **Idempotency**: dedup by opId; if already applied, return previous result.
- **Transactional commit**: write to temp file, fsync dir+file, atomic rename, update rev+hash, commit journal entry, then ACK.
- **Retries**: exponential backoff + jitter; respect network state; idempotent.
- **Reconciliation**: after reconnect, exchange index diffs, detect gaps, re-push unacked ops, fetch missing.
- **Interruption recovery**: partial chunks tracked; resume by offset; verify checksums.
- **Deletion**: if host deleted file with later rev than local base, handle per policy; never resurrect without explicit action; conflicts preserved.

# D. Offline Editing and Local-Storage Design

## Principles
- Edit journal is **pinned** (never evictable). It is the only copy of pending intent until committed/synced or explicitly aborted by user with recovery path.
- "Saved locally" = journal entry + content snapshot/working copy written durably (fsync) before UI reports success.
- Offline editable only if `OFFLINE_PREPARED` with complete needed content for the editor/type, or if already fully cached and pinned for edit.
- Arbitrary uncached content: cannot claim offline editable.

## Storage layout (Android)
```
/data/data/<pkg>/files/
  cache/           # bounded, evictable (LRU), excludes pinned
  offline/         # explicitly prepared, may be pinned while in use
  journal/         # edit journal + op queue (WAL) - PINNED
  db/              # SQLite
  tmp/             # atomic writes
```
Windows similar under app data; use transactional files.

## Edit flow
1. **Prepare check**: verify content complete for type; if not -> require explicit offline-prep with space estimate.
2. **Journal first**: append op to journal (opId, fileId, base_rev, type, diff/snapshot, hash) in transaction + fsync.
3. **Working copy**: write to tmp/working copy, fsync.
4. **Mark dirty**: update state DIRTY_LOCAL, UI shows "saved locally".
5. **Queue sync**: add to pending queue (retryable).
6. **On commit**: apply ACK -> update rev/hash, trim journal for committed ops or move to history, may unpin.
7. **On reboot**: replay journal on startup before accepting new edits/sync.

## Durability requirements
- Journal: append-only, WAL mode, fsync on commit.
- Content writes: write to temp + rename + fsync directory.
- DB: transactions; migrations crash-safe.
- Never rely solely on in-memory state.
- Battery/kill: treat as crash.

## Storage management
- Quotas: user-configurable + soft/hard limits.
- Eviction policy: LRU by last access, skip pinned (journal/pending edits/in-use). 
- Protection: `pinned_reason in {PENDING_EDIT, IN_USE, CONFLICT_COPY, JOURNAL}` blocks eviction.
- Reporting: "storage used by cache/offline/journal/db"; warn at thresholds.
- Disk full: detect ENOSPC, prevent partial writes, surface recovery.

# E. File-type-specific Caching and Editing Strategy

## Principles
- Delta/patch not universal. Fallback to full content.
- Some formats need structure (text, markdown, JSON) vs binary blobs vs large media.
- Avoid loading entire huge files into memory unnecessarily.

## Strategies
| Type | Cache | Edit offline | Notes |
|---|---|---|---|
| Plain text/Markdown/JSON/XML | Full or chunked; can diff by lines | Full content needed; journal snapshot/diff | Line-based ops; easy merge/conflict. |
| Source code | Full if small; else prepare explicitly | Prepare required files | Watch for deps. |
| Office docs (docx/xlsx/pptx) | Often zip of XML; complex merges | Risky to merge structurally. Prefer full-content replacement with conflict on base_rev change. | Delta rarely safe; treat as opaque blob for merge. |
| PDFs | Usually opaque binary | View/read cached; edit rare; if edited as binary replacement -> conflict-prone. | Prefer view+annotate separately or full replace with strong locking. |
| Images/video/audio | Thumbnails + metadata cached; full on demand | View cached; editing usually external app; avoid full download by default. | Large, rarely mergeable. |
| Databases (sqlite) | Opaque; partial unsafe | Strongly discourage offline structural edits; require full sync/locking or explicit prep. | High corruption risk. |

## Rules
- **Opaque blob rule**: if no safe semantic merge exists, treat as blob: require exact base_rev, full content replacement, conflict on mismatch. Never guess patches.
- **Chunked transfer**: for large files use range requests + resume + checksum per chunk.
- **Streaming editors**: for huge text, stream/read ranges where possible.
- **Memory caps**: per-file and total; OOM protection.
- **Integrity**: verify hash on fetch and before commit.
- **Explicit prep UI**: show size, estimated time, free space before downloading large items for offline.

# F. Conflict-resolution and Data-recovery Design

## Conflict detection
- `base_rev != current_host_rev` on OpPush -> `CONFLICT_BASE_MISMATCH`.
- Content hash mismatch after fetch/apply.
- Simultaneous edits detected via index.
- Tombstone vs edit conflict (deleted on other side).

## Preservation
- Never overwrite. Create `conflict copy`: e.g. `filename (conflict from device-<id> <timestamp>).ext` with full content.
- Record conflict metadata: file_id, local_opId, host_rev_at_conflict, local_base_rev, both hashes/sizes, device IDs, timestamps.
- Mark file state `CONFLICT`; block auto-sync until resolved.
- Keep both in history/journal for audit.

## Resolution workflow
Options: keep local, keep remote, merge manually (if text-mergeable), save both, or discard local (with confirmation). For blobs, only keep both/discard.
- Resolution produces new op based on chosen version with new base_rev? Or explicit replace op with verification.
- Log resolution in audit trail.
- Re-queue sync after resolution.

## Data recovery
- **Crash during write**: on startup scan tmp/, detect incomplete writes (partial checksums), discard or recover from journal.
- **Journal replay**: idempotent replay of uncommitted ops.
- **Corrupted cache**: validate hashes on read; if corrupt, evict and refetch or mark unavailable.
- **Interrupted transfer**: resume from last offset.
- **Disk full**: abort writes atomically, no partial committed state.
- **DB migration failure**: backup before migrate, transactional, rollback on failure.
- **Deleted files**: tombstones prevent resurrection; conflicts if edited locally then deleted remotely.

# G. Security Threat Model

## Assets
- Private keys/credentials, file contents, op journal, pairing state.

## Threats & mitigations
| Threat | Mitigation |
|---|---|
| Path traversal | Canonicalize, allowlist roots, reject `..`, symlink escape checks (realpath), no absolute paths from peer. |
| Unauthorized access | Authenticated pairing only; per-device access control; revoke devices; session tokens short-lived. |
| MITM | mTLS or Noise with forward secrecy, pin keys/certs, reject self-signed post-pairing without pin. |
| Key theft | Android Keystore/StrongBox, Windows DPAPI + TPM if available, no plaintext keys on disk. |
| Discovery spoofing | Ignore unauthenticated discovery; require pairing out-of-band (QR/code). |
| Replay | opId + nonces + sequence numbers. |
| Tampering | AEAD + content hashes + signatures where appropriate. |
| Symlink attacks | Resolve real paths, ensure under approved root. |
| Privilege escalation | Least privilege, sandboxing where possible. |
| Log leakage | Redact paths/contents/keys/tokens. |
| Downgrade | proto_version checks, refuse incompatible. |

## Security requirements
- No cloud dependency.
- Keys never logged/exported unnecessarily.
- Biometric unlock optional but recommended for sensitive operations.
- Remote wipe/revocation support.
- Clear security indicators in UI.

# H. UI/UX Information Architecture

## Principles (Apple-inspired)
- Restraint: minimal chrome, clear hierarchy.
- Translucent surfaces, soft shadows, SF-like typography scale.
- Motion purposeful and subtle.
- Information first: status always visible.
- Error recovery actionable.

## Core views
| View | Purpose |
|---|---|
| `Pairing` | QR/code, trust device, verification |
| `Workspace` | File tree of approved items with status badges |
| `Document` | Editor/viewer with save/sync status |
| `Sync Status` | Pending ops, conflicts, queue, retries |
| `Storage` | Usage by cache/offline/journal, quotas, evictable breakdown |
| `Conflicts` | List conflicts with side-by-side/keep-both options |
| `Settings` | Roots, devices, security, storage, diagnostics |
| `Recovery` | Disk full/crash/reconnect actions |

## Status indicators
- `Remote only` (cloud icon/outline)
- `Cached` (partial)
- `Offline available` (filled check/downloaded)
- `Saved locally` (dot/label)
- `Sync pending` (arrow/clock)
- `Syncing` (spinner)
- `Conflict` (warning, requires attention)
- `Error` (red, with action)
- `Storage` (bar + used/free)

## UX rules
- Never claim offline-editable without prep.
- Show space estimate before large downloads.
- Conflict UI cannot be dismissed without action or explicit defer with warning.
- "Committed" only after success confirmation.
- Failure states show next steps/retry.
- Preserve user intent: never auto-resolve conflicts.

# I. Testing and Fault-injection Strategy

## Automated tests
| Area | Tests |
|---|---|
| Protocol | Serialization/version compat, unknown fields, downgrade rejection |
| Transactions | Atomic rename, fsync, crash between steps (simulated) |
| Crash recovery | Kill during journal write/apply/transfer; replay correctness |
| Idempotency | Duplicate opId, replay, ACK redelivery |
| Concurrency | Two edits from devices, base_rev conflict |
| Offline editing | Edit with host down, reboot, reconnect sync |
| Conflicts | Preserve both, resolution paths |
| Cache eviction | Never evict pinned journal/pending; LRU correctness |
| Storage exhaustion | ENOSPC during write/journal/cache |
| Integrity | Hash mismatch detection, corrupted chunk rejection |
| Security | Path traversal, unauth discovery, key handling |
| Large files | Chunk resume, interruption, partial verification |

## Property-based testing
- Journal replay is idempotent and convergent.
- Op application is commutative where applicable or conflict-detected.
- Cache invariants (pinned never evicted).
- Path canonicalization properties.

## Deterministic fault injection
- Network: drop/reorder/duplicate/delay/partition
- FS: ENOSPC, EIO, read-only, rename fails mid-tx
- Process: kill/terminate/crash at checkpoints
- Time: clock skew
- DB: migration fail mid-way

## Proof criteria
- Compilation passing ≠ correct. Require crash tests + fault injection + integration on real FS/network.
- "Committed" verified by (1) durable write, (2) integrity check, (3) state update persisted.

# J. Phased Implementation Roadmap with Acceptance Criteria

## Phase 0: Foundations (Design validation)
- [ ] Protocol spec v0.1, schema
- [ ] Threat model review
- [ ] ID/revision model finalized
- **AC**: Reviewed docs, open questions tracked, approval needed items listed.

## Phase 1: Windows core (Tauri/Rust)
- [ ] FS index + watcher + allowlist
- [ ] Auth/pairing (Noise/mTLS)
- [ ] Sync engine skeleton + op log
- [ ] Transactional file ops + atomic rename
- **AC**: Can index approved files, pair device, exchange index securely.

## Phase 2: Android core (Kotlin/Compose)
- [ ] DB + journal + cache + keystore
- [ ] Pairing + transport
- [ ] On-demand fetch + offline-prep UI
- [ ] Durability tests (reboot kill)
- **AC**: Fetch on-demand, journal survives restart, no auto-download-all.

## Phase 3: Sync + editing
- [ ] OpPush/ACK, idempotency, base_rev checks
- [ ] Edit journal + local save durability
- [ ] Conflict detection + preservation UI
- [ ] Reconnection/reconciliation
- **AC**: Offline edit with host down, conflict created not overwritten.

## Phase 4: Hardening
- [ ] Eviction with pinned protection
- [ ] Chunked transfers + resume
- [ ] Disk full/crash recovery
- [ ] Fault injection suite
- [ ] Security audit of paths/keys
- **AC**: All failure cases handled per spec; tests pass deterministically.

## Phase 5: Polish & validation
- [ ] UI states/status indicators
- [ ] Storage reporting
- [ ] Diagnostics/log redaction
- [ ] E2E tests
- **AC**: Meets UX requirements without sacrificing correctness.

## Decisions requiring approval before implementation
1. **Transport**: Noise vs mTLS (local network focus). Prefer Noise (simpler, forward secrecy).
2. **Patch strategy**: When to support patches vs always-full for blobs? Recommend blob->full-replace only.
3. **Conflict copies naming/location**: User-visible naming.
4. **History retention**: Bounds (ops/revisions) to avoid unbounded growth.
5. **Keystore policy**: Fallback if StrongBox unavailable.
6. **Discovery**: LAN broadcast vs direct pairing only? Recommend pairing-only first (safer).
7. **Offline-prep enforcement**: Strict vs warn? Recommend strict for uncached arbitrary content.
8. **Eviction policy details**: LRU params, pinned categories.

**Verification note**: I inspected the workspace (empty). No existing code/tests/integrations found - all above is proposed design. Do not treat compilation/mocks as proof; require the fault-injection/crash tests.
