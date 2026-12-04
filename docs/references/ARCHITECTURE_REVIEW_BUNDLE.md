# === START: ARCHITECTURE.md ===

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
States: `REMOTE` | `CACHED` | `OFFLINE_PREPARED` | `DIRTY_LOCAL` | `PENDING_SYNC` | `SYNCING` | `CONFLICT` | `DELETED` | `ERROR`

Transitions (key):
- REMOTE -> CACHED: on-demand fetch partial/full into cache (evictable unless pinned)
- CACHED/OFFLINE_PREPARED -> DIRTY_LOCAL: local edit (journal write first)
- DIRTY_LOCAL -> PENDING_SYNC: queued for transport
- PENDING_SYNC/SYNCING -> SYNCED: OpAck with new_rev, update index, clear/reconcile journal
- Any -> CONFLICT: base_rev mismatch / hash mismatch / host modified
- -> DELETED: tombstoned on either side
- ERROR: recoverable via retry/reconcile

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


# === END: ARCHITECTURE.md ===


# === START: DECISIONS.md ===

# DECISIONS.md

**Project:** Offline-First Windows–Android Document Workspace  
**Phase:** 0.2 - Finalize Architecture, Protocol and Data-Loss Recovery  
**Status:** PROPOSED (Pending User Approval)  
**Last Updated:** 2026-10-27  

This document records the Architecture Decision Records (ADRs) for the critical decisions identified. All items are **proposed defaults** - user approval is required before implementation. 


---

## A-01 — Transport and Authentication

**Status:** PROPOSED - REQUIRES APPROVAL  
**Category:** Security/Networking  

### Decision
- Use **TLS 1.3** through established, maintained cross-platform libraries (e.g., `rustls` on Windows/Tauri, `Conscrypt`/platform TLS on Android).
- Pin the PC's server public key during trusted QR pairing (certificate/key pinning).
- Authenticate individual paired devices using per-device credentials (unique keys/identities per device).
- Support revocation, key rotation, and re-pairing.

### Rationale
- Avoids implementing custom cryptographic primitives (matches security best practice)
- TLS 1.3 provides modern security, broad compatibility, and well-audited implementations
- Key pinning prevents MITM even if CA infrastructure were compromised
- Per-device auth enables granular revocation without breaking all devices

### Alternatives Considered
| Alternative | Pros | Cons | Recommendation |
|-------------|------|------|---------------|
| **Noise Protocol Framework** | Simpler for peer-to-peer, forward secrecy by design, no cert complexity | Less commonly integrated in some stacks, requires careful implementation review, less "off-the-shelf" TLS tooling | Viable, but TLS 1.3 with pinning is more conservative and interoperable. If Noise is strongly preferred, require security review before adoption. |
| **mTLS with system CAs** | Standard PKI | Vulnerable to CA compromise, complex for LAN-only use | Not recommended for local-network only scenario |
| **Custom crypto** | Full control | High risk of implementation errors | **Explicitly rejected** per requirements |

### Trade-offs
- TLS 1.3 is slightly more complex than Noise but uses battle-tested libraries
- Key pinning adds operational complexity for key rotation/re-pairing
- Must ensure libraries are actively maintained

### Approval Required
**YES** - Must confirm TLS 1.3 + pinning approach before pairing implementation.


---


## A-02 — Update Strategy

**Status:** PROPOSED - REQUIRES APPROVAL  
**Category:** Data Integrity/File Formats  

### Decision
- **Default to complete-content replacement** for DOCX, PDF, images, and other opaque formats.
- **Patches/merges only** for explicitly supported formats with defined algorithms, validation, and tests.
- Always retain a safe fallback to full-content replacement.

### Rationale
- DOCX is a ZIP of XML - structural merges are complex and error-prone
- PDF is binary/opaque with complex internal structure - safe semantic merging is generally not feasible
- Images/binaries have no semantic merge that preserves intent
- Prevents corruption from incorrect patch application

### Alternatives Considered
| Alternative | Pros | Cons | Recommendation |
|-------------|------|------|---------------|
| **Always allow patches** | Bandwidth efficient | High corruption risk for opaque formats, unsafe | Rejected |
| **Format-specific delta algorithms** | Efficient for some formats | Complex, format-specific bugs, maintenance burden | Only for formats where safe algorithm exists AND tested |
| **Full replacement only** | Safe, simple, correct | More bandwidth for large files | **Recommended default** |

### Trade-offs
- Higher bandwidth usage for large opaque files
- Simpler and safer implementation
- Must clearly communicate to users

### Approval Required
**YES** - Lock this policy before implementing sync for any file type.


---


## A-03 — Commit and Unknown Outcomes

**Status:** PROPOSED - REQUIRES APPROVAL  
**Category:** Data Loss Prevention  

### Decision
Define `COMMITTED` precisely as:
> Host has durably written the new file state (write to temp in same volume, fsync file handle, fsync directory), incremented revision, recorded op in applied/idempotency ledger, verified content hash, and updated revision index. Client reaches COMMITTED only after receiving `OpAck{status: APPLIED, opId, fileId, new_rev, content_hash, size}` AND verifying it matches expectations.

Add:
- **Durable operation IDs** (client-generated, globally unique, e.g., ULID/UUIDv7)
- **Idempotency records** on host (persisted, survive restart)
- **Revision checking** with optimistic locking
- **`OpQuery` request** returning `APPLIED{new_rev, content_hash, size}`, `UNKNOWN`, or `IN_PROGRESS`

### Critical Rule
**Never return UNKNOWN for an operation that actually committed merely because an acknowledgment or secondary database update was lost.**  
If outcome cannot be proven, preserve available versions and enter explicit recovery state. Never guess success or failure.

### Rationale
Addresses the ACK-lost window - the highest data-loss risk. Host must be able to answer definitively based on its applied ledger.

### Trade-offs
- Requires persistent idempotency log on host
- More complex reconciliation
- Cannot eliminate all hardware failure scenarios

### Approval Required
**YES** - Must lock before sync engine implementation.


---


## A-04 — Discovery

**Status:** PROPOSED - REQUIRES APPROVAL  
**Category:** Security/Networking  

### Decision
- **Pair through QR code or short-lived pairing code** (out-of-band, trusted channel)
- **Local discovery may locate a host** (for convenience), but discovery messages **cannot** authenticate a device, grant permissions, or establish trust
- Support **manual connection information** (IP:port) as fallback
- Unauthenticated discovery traffic must be ignored for all sensitive operations

### Rationale
Prevents discovery spoofing while maintaining usability on local network.

### Alternatives Considered
| Alternative | Pros | Cons | Recommendation |
|-------------|------|------|---------------|
| **Unauthenticated broadcast auto-trust** | Very convenient | Major security risk (MITM/spoofing) | Rejected |
| **mDNS/Bonjour only** | Standard discovery | Can be spoofed on untrusted LANs | Discovery for location only, never for auth |
| **QR pairing only** | Most secure | Less convenient if QR scanning fails | Must have manual fallback |

### Trade-offs
- Slightly more steps for first connection
- Significantly more secure

### Approval Required
**YES**


---


## A-05 — Eviction

**Status:** PROPOSED - REQUIRES APPROVAL  
**Category:** Storage/Data Protection  

### Decision
**Never evict** the only recoverable copy of:
- Dirty working document
- Edit journal
- Pending operation
- Conflict version
- In-use editor document
- Active transfer (in progress)
- Conflict copy files

**Refuse new offline preparation** when there is insufficient reserved space for journal + requested content.

### Eviction Policy
- LRU for evictable items only
- Pinned items tracked by `pinned_reason` with multiple pin sources (journal, pending_sync, conflict, in_use, transfer)
- Always check if item is the only copy before eviction
- Reserved space = configurable minimum for journal + safety margin

### Rationale
Prevents data loss from aggressive cache eviction.

### Trade-offs
- Cache may fill up and prevent new downloads
- Must clearly communicate to user
- Requires accurate tracking of "only copy" status

### Approval Required
**YES**


---


## A-06 — Conflicts

**Status:** PROPOSED - REQUIRES APPROVAL  
**Category:** Data Loss Prevention/UX  

### Decision
- **Never silently auto-resolve conflicts in initial release**
- Preserve **both versions** with clear conflict copies
- Explain conflict clearly (base revision mismatch, concurrent edits, delete/edit race)
- Offer explicit user-controlled resolution including **Keep Both**
- Block auto-sync until resolved or explicitly handled per policy
- Log all resolution actions in audit trail

### Rationale
Conflicts indicate data divergence - user must make the final decision.

### Trade-offs
- More user friction
- Safer, prevents silent data loss
- Correct for document collaboration scenarios

### Approval Required
**YES**


---


## A-07 — Delete/Edit Races

**Status:** PROPOSED - REQUIRES APPROVAL  
**Category:** Data Loss Prevention  

### Decision
If the PC deletes a file while Android has pending edits:
- **Preserve local edits** (do not discard)
- Enter `CONFLICT(DELETED_ON_HOST)`
- **Do not automatically resurrect** the file
- **Do not automatically discard** local edits
- Require explicit user resolution: Keep Both (save local as new file), Discard Local (with confirmation), or other explicit actions
- Create conflict copy of local version if needed

### Rationale
User intent on offline edits must be preserved even if file was deleted on PC.

### Trade-offs
- May create orphaned local copies
- Prevents accidental data loss

### Approval Required
**YES**


---


## A-08 — Offline Preparation

**Status:** PROPOSED - REQUIRES APPROVAL  
**Category:** Storage/UX  

### Decision
- **Require sufficient local content and journal storage** before enabling offline editing
- Show estimated storage and check available space before download
- Clearly distinguish states: `REMOTE`, `CACHED`, `OFFLINE_PREPARED`, `DIRTY_LOCAL`, `PENDING_SYNC`, `COMMITTED`, `CONFLICT`, `DELETED`, `ERROR`
- **Strict enforcement**: Do not allow "edit offline" for uncached arbitrary content
- Provide space estimation including overhead (journal, working copy)

### Rationale
Matches requirement for minimal phone storage while ensuring edits are possible offline.

### Trade-offs
- More explicit steps for user
- Prevents false promises of offline editing

### Approval Required
**YES**


---


## A-09 — Retention

**Status:** PROPOSED - REQUIRES APPROVAL  
**Category:** Storage/Recovery  

### Decision
- **Pending operations and unresolved conflicts must never be silently pruned**
- Define safe compaction for settled revisions and operation records without breaking idempotency or recovery
- Do **not** adopt arbitrary deletion policy without documenting consequences
- Retain idempotency records for sufficient time to handle retries/reconciliation (bounded but safe)
- Compaction only allowed for operations with verified COMMITTED status and no pending dependencies

### Rationale
Recovery depends on ability to answer OpQuery and replay journal.

### Trade-offs
- Storage grows with pending operations/conflicts
- Must be managed explicitly
- Critical for correctness

### Approval Required
**YES**


---


## A-10 — Key Storage

**Status:** PROPOSED - REQUIRES APPROVAL  
**Category:** Security  

### Decision
- Use **Android Keystore** and **Windows-protected credential storage** (DPAPI/Credential Manager)
- Prefer **hardware-backed protection** when available (StrongBox on Android, TPM on Windows)
- Document secure fallbacks if hardware protection unavailable
- **Require re-pairing** if credentials become unrecoverable (no plaintext key recovery)
- Keys never logged, exported unnecessarily, or stored in plaintext

### Rationale
Platform-native secure storage is preferred over custom solutions.

### Trade-offs
- Behavior varies by device/hardware
- Re-pairing required if keystore cleared
- Must document reduced guarantees for fallback cases

### Approval Required
**YES**


---


## A-11 — File Identity

**Status:** PROPOSED - REQUIRES APPROVAL  
**Category:** Identity/Sync  

### Decision
- Use **stable host-issued file IDs**
- Maintain **path history** for tracking moves/renames
- Content hashes may help identify changes but **must not independently identify a rename when duplicates are possible**
- **Ambiguous cases require user confirmation**
- Track (root_id, rel_path_canonical) as primary mapping, with file_id as stable key
- inode/volume as hints only, not sole identity

### Rationale
Prevents incorrect file mapping on rename/duplicate scenarios.

### Trade-offs
- More complex identity tracking
- User confirmation needed in ambiguous cases
- Correctness over automation

### Approval Required
**YES**


---


## A-12 — Editing Model

**Status:** PROPOSED - REQUIRES APPROVAL  
**Category:** Architecture  

### Decision
- **All changes originate in a durable local working copy or journal** and enter the synchronization queue
- **Do not add a separate live-write API** that bypasses revision checks, journaling, and conflict handling
- Edits are queued and synced when connection available (not live remote writes)
- Terminology: use "queue local edits for sync" not "edit remotely"
- State machine must enforce journaling-first for all edits

### Rationale
Ensures all changes go through safety checks and are recoverable.

### Trade-offs
- Not "live collaborative editing" - it's offline-first with sync
- Correctness and recoverability prioritized

### Approval Required
**YES**


---


## Summary

All 12 decisions are **PROPOSED** and require explicit user approval before implementation. No decisions have been assumed approved. Trade-offs and alternatives are documented as requested.


# === END: DECISIONS.md ===


# === START: PROTOCOL_SPEC.md ===

# PROTOCOL_SPEC.md

**Project:** Offline-First Windows–Android Document Workspace  
**Phase:** 0.2 - Finalize Architecture, Protocol and Data-Loss Recovery  
**Status:** SPECIFICATION (Proposed)  
**Last Updated:** 2026-10-27  

This document defines the complete versioned protocol contracts, message schemas, and state machines.


---


## 1. Protocol Overview

### Principles
- **Versioned**: Every message includes `proto_version`. Incompatible versions rejected.
- **Authenticated**: Only post-pairing messages processed. Discovery never authenticates.
- **Idempotent**: All operations have client-generated `opId`. Host maintains deduplication ledger.
- **Host-authoritative**: Windows host assigns all `rev` numbers on committed changes.
- **TLS 1.3 + Pinning**: As per A-01
- **No cloud dependency**: Local network only

### Protocol Version
- Current: `1.0.0`
- Compatibility: MAJOR version must match; MINOR/PATCH for backward compatible changes


---


## 2. Message Schemas

All messages use length-delimited encoding (e.g., Protobuf/Cap'n Proto). Messages are sent over TLS 1.3 channel.

### Common Fields
```protobuf
message Message {
  uint32 proto_version = 1;
  string msg_id = 2;        // message-level ID for tracing
  int64 timestamp = 3;      // unix ms (for logging, not auth)
}
```


### 2.1 Pairing

#### PairHello
```protobuf
message PairHello {
  Message header = 1;
  string device_id = 2;     // Android device ID (generated once)
  string device_name = 3;
  bytes client_pubkey = 4;  // for verification
  string pairing_code = 5;  // short-lived code from QR/manual
}
```

#### PairChallenge
```protobuf
message PairChallenge {
  Message header = 1;
  bytes challenge = 2;      // random nonce
  bytes host_pubkey = 3;    // to pin
  string session_id = 4;
}
```

#### PairResponse
```protobuf
message PairResponse {
  Message header = 1;
  bytes signed_challenge = 2;
  string device_id = 3;
}
```

#### PairAck
```protobuf
message PairAck {
  Message header = 1;
  bool success = 2;
  string paired_device_id = 3;
  bytes host_pubkey_pinned = 4; // confirmation
  string error = 5;
}
```

**Rules:**
- Pairing codes expire (e.g., 60-300 seconds)
- Replay prevention on pairing attempts
- After success, host pubkey pinned on Android
- Failed attempts rate-limited


### 2.2 Authentication

All post-pairing messages must include valid session/auth. Revocation checked on every request.


### 2.3 File Index

#### IndexSyncRequest
```protobuf
message IndexSyncRequest {
  Message header = 1;
  string root_id = 2;
  map<string, FileIndexEntry> known_files = 3; // file_id -> entry client knows
  int64 last_sync = 4;
}
```

#### IndexSyncResponse
```protobuf
message IndexSyncResponse {
  Message header = 1;
  repeated FileIndexEntry added = 2;
  repeated FileIndexEntry updated = 3;
  repeated FileTombstone deleted = 4;
  int64 sync_time = 5;
}

message FileIndexEntry {
  string file_id = 1;       // host-issued, stable
  string root_id = 2;
  string rel_path = 3;      // canonicalized
  int64 rev = 4;            // host-authoritative
  int64 size = 5;
  bytes content_hash = 6;   // Blake3
  int64 mtime = 7;
  FileState state = 8;
}

message FileTombstone {
  string file_id = 1;
  int64 rev = 2;
  int64 deleted_at = 3;
}
```

### 2.4 File Content

#### FetchRequest
```protobuf
message FetchRequest {
  Message header = 1;
  string file_id = 2;
  int64 rev = 3;            // request specific revision or 0 for latest
  int64 offset = 4;         // for range/chunked
  int64 length = 5;         // 0 for full file
  bool want_checksum = 6;
}
```

#### FetchResponse
```protobuf
message FetchResponse {
  Message header = 1;
  string file_id = 2;
  int64 rev = 3;
  bytes content_chunk = 4;
  int64 offset = 5;
  bool is_last_chunk = 6;
  bytes chunk_checksum = 7; // Blake3 of chunk
  bytes full_file_hash = 8; // Blake3 of full file
  int64 total_size = 9;
  string error = 10;
}
```


### 2.5 File Operations (Write/Edit)

#### OpPush
```protobuf
message OpPush {
  Message header = 1;
  string op_id = 2;         // client-generated ULID/UUIDv7, unique
  string file_id = 3;
  int64 base_rev = 4;       // expected base revision (optimistic locking)
  OpType op_type = 5;
  OpPayload payload = 6;
  bytes content_hash = 7;   // hash of content being pushed
  int64 content_size = 8;
  int64 client_timestamp = 9;
}

enum OpType {
  OP_TYPE_UNKNOWN = 0;
  OP_TYPE_REPLACE_CONTENT = 1; // full replacement (default for opaque)
  OP_TYPE_PATCH = 2;           // only if explicitly supported
  OP_TYPE_RENAME = 3;
  OP_TYPE_MOVE = 4;
  OP_TYPE_DELETE = 5;
}

message OpPayload {
  oneof payload {
    ReplaceContent replace = 1;
    PatchContent patch = 2;
    RenameMove rename_move = 3;
    DeleteOp delete = 4;
  }
}

message ReplaceContent {
  bytes content = 1;        // full content (for small files) OR use chunked transfer
  bool use_chunked = 2;
  string transfer_id = 3;
}

message PatchContent {
  bytes patch_data = 1;
  string patch_format = 2;  // must be in supported list
}
```


### 2.6 Operation Status

#### OpAck
```protobuf
message OpAck {
  Message header = 1;
  string op_id = 2;
  OpStatus status = 3;
  string file_id = 4;
  int64 new_rev = 5;        // only if APPLIED
  bytes new_content_hash = 6;
  int64 new_size = 7;
  string conflict_reason = 8;
  ConflictInfo conflict_info = 9;
  string error_detail = 10;
}

enum OpStatus {
  OP_STATUS_UNKNOWN = 0;
  OP_STATUS_APPLIED = 1;    // committed on host
  OP_STATUS_CONFLICT = 2;   // base_rev mismatch or conflict
  OP_STATUS_REJECTED = 3;   // invalid (path, format, etc.)
  OP_STATUS_IN_PROGRESS = 4;
}

message ConflictInfo {
  string conflict_type = 1; // BASE_REV_MISMATCH, CONCURRENT_EDIT, DELETED_ON_HOST
  int64 host_current_rev = 2;
  bytes host_current_hash = 3;
}
```

#### OpQuery
```protobuf
message OpQuery {
  Message header = 1;
  string op_id = 2;
  string file_id = 3;
}

message OpQueryResponse {
  Message header = 1;
  string op_id = 2;
  OpStatus status = 3;      // APPLIED, UNKNOWN, IN_PROGRESS
  string file_id = 4;
  int64 new_rev = 5;
  bytes new_content_hash = 6;
  int64 new_size = 7;
  string note = 8;
}
```

**Critical:** Host must answer based on its **durable applied/idempotency ledger**. If op was applied and committed, status must be `APPLIED` even if ACK was lost and secondary updates failed. If cannot be proven, status is `UNKNOWN` and host must not guess.


### 2.7 Other Messages

#### Heartbeat
```protobuf
message Heartbeat {
  Message header = 1;
  int64 seq = 2;
}
```

#### RevokeDevice
```protobuf
message RevokeDevice {
  Message header = 1;
  string device_id = 2;
  string reason = 3;
}
```


---


## 3. State Machines

### 3.1 File-Level State Machine (Android)

States: `REMOTE` | `CACHED` | `OFFLINE_PREPARED` | `DIRTY_LOCAL` | `PENDING_SYNC` | `SYNCING` | `COMMITTED` | `CONFLICT` | `DELETED` | `ERROR`

```mermaid
stateDiagram-v2
    REMOTE --> CACHED: fetch on-demand
    CACHED --> OFFLINE_PREPARED: explicit offline prep (with space check)
    OFFLINE_PREPARED --> DIRTY_LOCAL: user edit (journal first)
    CACHED --> DIRTY_LOCAL: edit with full cached content (if allowed)
    DIRTY_LOCAL --> PENDING_SYNC: queued
    PENDING_SYNC --> SYNCING: start transfer
    SYNCING --> COMMITTED: OpAck APPLIED + verified
    SYNCING --> CONFLICT: OpAck CONFLICT or base_rev mismatch
    SYNCING --> PENDING_SYNC: retry (on transient error)
    CONFLICT --> PENDING_SYNC: after user resolution creates new op
    REMOTE --> DELETED: tombstone received
    ANY --> ERROR: unrecoverable without user action
```

**Rules:**
- `DIRTY_LOCAL`, `PENDING_SYNC`, `SYNCING`, `CONFLICT` are **PINNED** (never evicted)
- `COMMITTED` means synced to host and acknowledged
- Cannot transition to DIRTY_LOCAL from REMOTE without preparation/fetch
- All transitions logged


### 3.2 Operation Lifecycle (Host-Side)

States: `INTENT_RECEIVED` | `VALIDATING` | `PREPARING` | `APPLYING` | `COMMITTED` | `ACK_SENT` | `FAILED` | `CONFLICT` | `UNKNOWN_RECOVERY`

```mermaid
stateDiagram-v2
    INTENT_RECEIVED --> VALIDATING: receive OpPush
    VALIDATING --> PREPARING: validation passed
    VALIDATING --> CONFLICT: base_rev mismatch
    VALIDATING --> FAILED: invalid op
    PREPARING --> APPLYING: intent recorded durably
    APPLYING --> COMMITTED: replacement done + verified
    COMMITTED --> ACK_SENT: send OpAck APPLIED
    APPLYING --> FAILED: replacement failed
    CONFLICT --> ACK_SENT: send OpAck CONFLICT
    FAILED --> ACK_SENT: send OpAck REJECTED
```

**Critical:** `COMMITTED` is only reached after durable replacement + verification. If crash occurs after COMMITTED but before ACK_SENT, OpQuery must return APPLIED.


### 3.3 Pairing State Machine

States: `IDLE` | `AWAITING_PAIR` | `PAIRING` | `PINNED` | `REVOKED`

- `IDLE` -> `AWAITING_PAIR`: generate QR/short code
- `AWAITING_PAIR` -> `PAIRING`: receive PairHello
- `PAIRING` -> `PINNED`: PairAck success, pin host pubkey
- `PINNED` -> `REVOKED`: revoke received or credentials lost
- `REVOKED` -> `AWAITING_PAIR`: re-pair required


---


## 4. Protocol Rules

### 4.1 Ordering and Concurrency
- **Per-file ordering**: Operations on same file processed in order of client submission or serialized by host
- **Cross-file**: No global ordering required, but dependencies not assumed
- **Optimistic locking**: Every write op requires `base_rev`. Must match current host rev
- **Concurrent edits**: If base_rev mismatch -> CONFLICT, never overwrite

### 4.2 Idempotency
- Host maintains `applied_ops` table: `(op_id PRIMARY KEY, file_id, status, new_rev, new_hash, result_json, applied_at)`
- On receiving OpPush with existing op_id:
  - If status is `APPLIED` -> return cached OpAck with same result
  - If status is `CONFLICT`/`REJECTED` -> return cached result
  - If `IN_PROGRESS` -> return IN_PROGRESS or wait
- Idempotency records retained per A-09 (never silently pruned while pending possible)

### 4.3 Chunking and Transfer
- Large files/chunks use `FetchRequest/Response` with offsets
- Each chunk has checksum (`chunk_checksum`)
- Full file hash verified on complete transfer
- Resume supported via offset
- Backpressure via Heartbeat/flow control
- Concurrent transfers limited

### 4.4 Timeouts and Retries
- Exponential backoff with jitter
- Retries are idempotent (use same opId)
- On timeout with no ACK, client must call `OpQuery`
- Network disconnect triggers reconciliation on reconnect

### 4.5 Compatibility
- Version mismatch -> reject connection with clear error
- Unknown message types ignored or rejected based on version
- Forward/backward compatibility considered per minor versions


---


## 5. Error Codes (Examples)
| Code | Meaning | Action |
|------|---------|--------|
| `AUTH_REQUIRED` | Not authenticated | Re-pair |
| `DEVICE_REVOKED` | Device revoked | Re-pair required |
| `BASE_REV_MISMATCH` | Conflict | Enter CONFLICT state |
| `PATH_NOT_ALLOWED` | Outside allowlist/traversal | Reject, log safely |
| `INSUFFICIENT_SPACE` | Disk full | Surface recovery |
| `UNKNOWN_OUTCOME` | Cannot determine | Enter recovery state, query later |
| `PROTO_VERSION_MISMATCH` | Incompatible | Upgrade/reject |


---


**Note:** This protocol is complete for defined operations but must be validated against crash scenarios in ACCEPTANCE_TEST_PLAN.md.


# === END: PROTOCOL_SPEC.md ===


# === START: DATA_LOSS_AND_RECOVERY.md ===

# DATA_LOSS_AND_RECOVERY.md

**Project:** Offline-First Windows–Android Document Workspace  
**Phase:** 0.2 - Finalize Architecture, Protocol and Data-Loss Recovery  
**Status:** CRITICAL SPECIFICATION  
**Last Updated:** 2026-10-27  

This document addresses the crash-consistency problem and defines recovery rules. **Zero data loss under every hardware failure cannot be guaranteed** - we design for strong recoverability.


---


## 1. The Filesystem/SQLite Atomicity Problem

The filesystem and SQLite operation ledger do **not** participate in one atomic transaction. We must use an explicit crash-recoverable protocol with:
- Durable intent recording before changes
- Write-ahead logging
- Atomic file replacement
- Idempotency ledger
- Recovery reconciliation on startup


---


## 2. Operation Transaction Ordering (Host-Side)

Every file write operation MUST follow this order:

### Phase 1: Intent (DURABLE BEFORE CHANGE)
1. **Receive OpPush** - validate auth, rate limit
2. **Validate** - check base_rev, file exists, path in allowlist, format allowed
3. **Write INTENT** to `op_ledger` (SQLite): `op_id, file_id, base_rev, state=INTENT_RECEIVED, intent_json, created_at` - **COMMIT transaction**
4. **Write INTENT to WAL/durable log** - fsync if needed

### Phase 2: Prepare
5. **State -> PREPARING** - update ledger, commit
6. **Read current file** - verify current rev/hash matches expectations
7. **Validate base_rev** again (defense in depth)
8. **Generate temp file** in same volume as target: `.<filename>.<op_id>.tmp`

### Phase 3: Write Content
9. **Write content to temp file** - stream/chunk as needed
10. **Flush temp file handle** - `FlushFileBuffers` on Windows (see section 3)
11. **Compute content hash** of temp file
12. **Validate** - size/hash match payload expectations

### Phase 4: Replace (Atomic)
13. **State -> APPLYING** - update ledger, commit
14. **Prepare replacement** - ensure target file handle closed appropriately
15. **Atomic replace** - `ReplaceFileW` or `MoveFileExW` with appropriate flags (same volume)
16. **Flush target directory** - fsync directory to persist rename
17. **Verify replacement** - read back and validate hash/rev

### Phase 5: Commit
18. **Update revision index** - increment rev, update hash/size/mtime
19. **Write to applied ledger** - `applied_ops(op_id, file_id, new_rev, new_hash, status=APPLIED, applied_at)` - **COMMIT**
20. **State -> COMMITTED** - update op_ledger, commit
21. **Generate and send OpAck APPLIED** -> `ACK_SENT`

**CRITICAL:** Steps 1,3,5,13,19,20 must be in durable transactions. A crash at any point must be recoverable.


---


## 3. Windows-Specific Durability

### Win32 APIs
| API | Purpose | Notes |
|-----|---------|-------|
| `CreateFileW` | Open files with appropriate flags | Use `FILE_FLAG_WRITE_THROUGH` where critical, or explicit flush |
| `FlushFileBuffers` | Flush file data to disk | **Required** on file handle before close/replace |
| `ReplaceFileW` | Atomic replace on same volume | Preferred for replacing existing files. Handles backup. |
| `MoveFileExW` | Move/rename with flags | Can be used; ensure same volume. `MOVEFILE_REPLACE_EXISTING`, `MOVEFILE_WRITE_THROUGH` where available |
| `GetFileInformationByHandle` | Verify file identity | Check same volume |
| `FlushFileBuffers` on directory handle | Flush directory entry | Important to persist rename |

### Requirements
- **Same volume required**: All temp files must be on same volume as target (atomic rename/replace guarantees)
- **Flush file handle**: After writing temp file completely, call `FlushFileBuffers` on temp file handle
- **Flush directory**: After successful replace/move, flush parent directory handle
- **Close handles**: Ensure proper handle management to avoid sharing violations
- **Error handling**: Handle `ERROR_SHARING_VIOLATION`, `ERROR_ACCESS_DENIED`, `ERROR_DISK_FULL`, antivirus locks
- **No cross-volume moves**: Reject or copy+verify if different volumes (copy not atomic)

### Limits
- **No universal hardware durability guarantee**: `FlushFileBuffers` flushes to OS cache/bus as much as possible, but power loss, drive cache without battery backup, or some storage can lose data
- **Antivirus interference**: Can cause delays/sharing violations
- **Windows filesystem behavior varies**: NTFS provides better guarantees than exFAT/ReFS in some cases
- **Document limits** to users; recommend backups


---


## 4. Recovery After Crash at Each Boundary

### Recovery Matrix
| Crash Point | State on Disk | Recovery Action | Expected Outcome |
|-------------|---------------|-----------------|-----------------|
| **Before intent written** | No ledger entry | Nothing to recover | Operation never started, client will retry |
| **After intent, before preparing** | `op_ledger` has INTENT_RECEIVED | On startup, find orphaned intents older than timeout. Re-validate base_rev against current file. If still valid, resume from PREPARING. If file changed, mark CONFLICT. | Safe resume or conflict |
| **During prepare/apply** | Temp file exists, ledger in PREPARING/APPLYING | Check temp file integrity (hash if possible). If temp valid and base_rev still valid, may resume apply. If base_rev changed, discard temp, mark conflict. | Resume or conflict |
| **After replacement, before revision update** | File replaced with new content, old content backed up or lost from view, ledger in APPLYING | **CRITICAL**: Verify new file against expected hash. If matches what we intended to apply, complete revision update and mark COMMITTED. If cannot verify, enter UNKNOWN_RECOVERY. | Must not guess - verify or escalate |
| **After revision update, before applied ledger commit** | Rev index updated but applied_ops not written | Check if file state matches intended new state. If yes, write applied_ops entry as APPLIED. | Recover to APPLIED |
| **After applied ledger, before ACK** | COMMITTED in ledger, applied_ops written | **OpQuery will return APPLIED** - client reconciles. ACK can be resent on reconnect. | Correct - no data loss |
| **During ACK send** | COMMITTED | Same as above - host has durable record | OpQuery returns APPLIED |


### Startup Recovery Procedure
1. **Scan temp files** - Find `.<name>.*.tmp` files, check age, validate
2. **Scan op_ledger** - Find operations not in terminal state (not COMMITTED+ACK_SENT and not FAILED/CONFLICT fully handled)
3. **For each orphaned op:**
   - Check if already in `applied_ops` -> if yes, mark ledger as resolved
   - Check current file state vs intent
   - If file matches intended new state and hash matches -> complete COMMIT
   - If cannot determine -> **UNKNOWN_RECOVERY** state, require manual intervention or OpQuery from client
   - Never guess success/failure
4. **Reconcile revisions** - Ensure index consistent with actual files
5. **Clean up stale temps** - Only if cannot be part of recovery


---


## 5. OpQuery and Unknown Outcomes

### Rules
- **Host must answer definitively from durable state**: Check `applied_ops` first (committed record). If exists with APPLIED -> return APPLIED with details.
- **Never return UNKNOWN for committed operations**: If applied_ops has entry, outcome is known (APPLIED).
- **UNKNOWN only when**: No record exists AND cannot be proven applied AND cannot be proven not applied
- **IN_PROGRESS**: Operation still being processed and not yet committed
- **Preserve versions on unknown**: If outcome unknown, do not overwrite, preserve both versions, enter recovery state
- **Never guess**: "If an outcome cannot be proven, preserve the available versions and enter an explicit recovery state. Never guess that an operation succeeded or failed."

### Client Behavior on OpQuery
- If `APPLIED` -> adopt new_rev, update local state to COMMITTED, reconcile journal
- If `IN_PROGRESS` -> retry query later with backoff
- If `UNKNOWN` -> **do not retry blindly as new op**. Enter recovery state, show user "sync status unknown - check PC", preserve local pending state, do not discard
- If cannot determine after reasonable attempts -> require user intervention with full information


---


## 6. Idempotency and Duplicate Handling

- **Same opId**: Always return original result from applied_ops
- **Duplicate submission after COMMITTED**: Return cached OpAck APPLIED
- **Duplicate submission after CONFLICT/REJECTED**: Return cached result
- **Never apply twice**: Host checks applied_ops before processing
- **Idempotency records retained** per A-09 - must not be pruned while client might query


---


## 7. Recovery Scenarios

| Scenario | Detection | Recovery | Data Loss Risk |
|----------|-----------|---------|----------------|
| Crash before intent | No ledger entry | Client retries (idempotent with same opId) | None |
| Crash after intent, before apply | Orphaned ledger entry | Resume if valid, else conflict | None if handled correctly |
| Crash during replacement | Partial temp or replaced file | Verify file state; if matches intent complete, else unknown recovery | **Cannot guarantee zero** - verify or escalate |
| Crash after replace, before rev update | File changed but index not updated | On startup verify and complete | Low if verification works |
| ACK lost | Client times out, queries | OpQuery returns APPLIED from applied_ops | None |
| Both crash | Both sides restart | Reconcile via index + OpQuery for pending ops | Depends on durability |


---


## 8. Testing Requirements

Must test at every boundary:
- Kill process after each phase
- Power loss simulation where possible
- Network disconnect during each phase
- Disk full at each write point
- Verify recovery produces correct state
- Verify no duplicate application
- Verify OpQuery correctness

**Real Windows filesystem required** for atomic replace/durability tests. Hardware power failure tests ideal but may need simulation.


---


**REMINDER:** Zero data loss under every conceivable hardware failure cannot be guaranteed. Strong recoverability is the goal. Independent backups are recommended.


# === END: DATA_LOSS_AND_RECOVERY.md ===


# === START: FILE_FORMATS_AND_STORAGE.md ===

# FILE_FORMATS_AND_STORAGE.md

**Project:** Offline-First Windows–Android Document Workspace  
**Phase:** 0.2 - Finalize Architecture, Protocol and Data-Loss Recovery  
**Status:** SPECIFICATION  
**Last Updated:** 2026-10-27  

This document specifies file format behavior, storage requirements, and offline preparation.


---


## 1. Storage Requirements

### What Bytes Are Stored

| State | Android Storage | Evictable | Notes |
|-------|-----------------|-----------|-------|
| `REMOTE` | Metadata only (DB) | N/A | ~few KB per file |
| `CACHED` | Full or partial file bytes in cache/ | **YES** (LRU) unless pinned | On-demand only |
| `OFFLINE_PREPARED` | Full needed content in offline/ or pinned cache | **NO** while prepared/in-use | Explicitly downloaded |
| `DIRTY_LOCAL` | Journal entry + working copy in tmp/ | **NO** (pinned) | Journal is critical |
| `PENDING_SYNC` | Journal + op + content snapshot | **NO** | Survives restart |
| `SYNCING` | Same + transfer buffers | **NO** | Protected |
| `CONFLICT` | Both versions + conflict copy + metadata | **NO** | Must be preserved |
| `COMMITTED` | May keep cached copy or can be evicted if not needed | Depends | After confirmed sync |

### Storage Overhead
- **Journal**: Metadata + operation data + snapshots. Reserved capacity required.
- **Working copies**: During editing
- **Conflict copies**: Can be large if multiple conflicts
- **DB**: Metadata, index, ledger, idempotency records

### Critical Statement
**Offline editing needs local storage for the content and recoverable changes. Zero phone storage consumption for arbitrary large documents is NOT promised.**


---


## 2. File Format Matrix

| Extension | MIME Type | View | Native Edit Offline | Safe Merge | Update Strategy | Notes |
|-----------|-----------|------|---------------------|------------|-----------------|-------|
| `.txt` | text/plain | **Native** | **Yes** (if prepared) | **Yes** (text-based) | Full or line-based diff via journal | Simple, safest for merge |
| `.md` | text/markdown | **Native** | **Yes** (if prepared) | **Yes** (text-based) | Full or diff via journal | Same as TXT |
| `.json` | application/json | **Native** | **Yes** (if prepared) | **Caution** - semantic merge complex | Text-based with validation | Can edit as text; formatting preserved carefully |
| `.xml` | application/xml | **Native** | **Yes** (if prepared) | **Caution** | Text-based | Structure matters |
| `.docx` | application/vnd.openxmlformats-officedocument.wordprocessingml.document | **Native viewer or delegate** | **Limited/No by default** | **No** (opaque structure) | **FULL REPLACEMENT ONLY** | OOXML is ZIP of XML - structural merge unsafe. Recommend external editor handoff or full replace with conflict on base_rev change |
| `.doc` | application/msword | **Delegate/External** | **Not recommended** | **No** | **FULL REPLACEMENT ONLY** | Legacy format, complex |
| `.pdf` | application/pdf | **Native viewer** | **View only by default** | **No** | **FULL REPLACEMENT ONLY** | Binary/opaque. Annotations may be possible separately if safe model exists, but not assumed. **Do not equate reading with editing.** |
| `.rtf` | application/rtf | **Native or delegate** | **Caution** | **No** (complex) | **FULL REPLACEMENT ONLY** or unsupported | Mixed format, merge risky |
| `.jpg`, `.jpeg` | image/jpeg | **Native** | **View only** | **No** | **FULL REPLACEMENT ONLY** | Binary, not mergeable |
| `.png` | image/png | **Native** | **View only** | **No** | **FULL REPLACEMENT ONLY** | Binary |
| `.webp` | image/webp | **Native** | **View only** | **No** | **FULL REPLACEMENT ONLY** | Binary |
| `.gif` | image/gif | **Native** | **View only** | **No** | **FULL REPLACEMENT ONLY** | Binary |
| Others (binaries) | varies | **Delegate if possible** | **Not supported** | **No** | **FULL REPLACEMENT ONLY** if edited externally | Treat as opaque |

**Rule:** "Native editing" only when complete content available AND merge strategy safe. Otherwise view-only, external-editor handoff, or unsupported with clear UI messaging.


---


## 3. Remote Browsing vs Editing vs Offline Preparation

| Activity | Requires Download | Storage | Notes |
|----------|-------------------|---------|-------|
| **Remote browsing** | **No** (metadata only) | 0 file bytes | View file list, see metadata, status |
| **View file (on-demand)** | **Yes** (fetch to cache) | Cache space | Can be partial? Usually full for viewing. Can be evicted. |
| **Prepare for offline editing** | **Yes** (explicit full download) | **Reserved space required** | Must check available space including journal overhead. Marked OFFLINE_PREPARED. |
| **Edit offline** | **No if prepared** | Uses journal + working copy | Only possible if OFFLINE_PREPARED with complete content |
| **Edit with only cached copy** | **No if full cached** | May use cache (but pinned during edit) | Allowed only if full content cached and complete for editor |


---


## 4. Cache Eviction, Reserved Space, and Limits

### Eviction Policy
- **LRU** for evictable items
- **Pinned items NEVER evicted**: journal, pending operations, DIRTY_LOCAL, PENDING_SYNC, SYNCING, CONFLICT, in-use editor docs, active transfers, conflict copies
- **Check "only copy"**: If item is the only recoverable copy of pending edits, cannot evict
- **Eviction order**: Oldest least-recently-used among evictable only

### Reserved Capacity
- **Journal reserved**: Minimum space reserved for edit journal (cannot be used by cache)
- **Safety margin**: Extra margin for working copies
- **Refuse preparation**: If `available_space < (file_size + journal_overhead + safety_margin)` -> refuse with clear message

### Low Storage Behavior
- Warn at thresholds (e.g., 90%)
- Refuse new downloads/preparations when below threshold
- Suggest clearing evictable cache
- Never auto-evict pinned items
- Surface storage breakdown

### Restart Recovery
- On restart, scan all states
- Rebuild cache index
- Restore pinned items (journal must survive)
- Verify integrity of pinned files
- Evictable cache may need validation

### Cleanup
- **Successfully synchronized** working copies: May be cleaned up after COMMITTED and no longer needed
- **Journal entries**: Only trimmed after confirmed COMMITTED and per retention policy (A-09)
- **Conflict copies**: Never auto-deleted, require user action
- **Temp files**: Cleaned on startup if not part of recovery


---


## 5. External Editor Handoff

For formats where native editing is not supported or risky:
- User can open in external app
- App monitors file changes
- On return, validate file (hash/size), check if base_rev still current
- If changed and base_rev current -> import as new op (full replacement)
- If base_rev changed -> conflict
- Cannot merge arbitrarily


---


## 6. Unsupported Operations UI

Unsupported operations must be clearly represented:
- Show "View only" badge
- "Edit not supported for this format" message
- Suggest alternatives (external editor, convert format)
- Never claim offline editable if not supported


---


**Note:** Storage requirements depend on usage. Users must be aware that offline editing requires local space.


# === END: FILE_FORMATS_AND_STORAGE.md ===


# === START: SECURITY_THREAT_MODEL.md ===

# SECURITY_THREAT_MODEL.md

**Project:** Offline-First Windows–Android Document Workspace  
**Phase:** 0.2 - Finalize Architecture, Protocol and Data-Loss Recovery  
**Status:** SECURITY SPECIFICATION  
**Last Updated:** 2026-10-27  

Comprehensive security threat model and controls.


---


## 1. Assets
- Private keys and device credentials
- Paired device identities
- File contents (user documents)
- Edit journal and operation queue
- Sync state and revision history
- Cached content


---


## 2. Threats, Likelihood, Impact, Controls

| Threat | Likelihood | Impact | Description | Controls | Status |
|--------|------------|--------|-------------|----------|--------|
| **Path Traversal** | HIGH | CRITICAL | `..`, absolute paths, traversal attempts | Canonicalize paths, allowlist roots, resolve realpath, reject `..`, deny absolute paths from peer | REQUIRED |
| **Symlink/Link Escapes** | HIGH | CRITICAL | Symlinks, junctions (Windows), hard links escape approved roots | Resolve to real path, verify real path under approved root, block reparse points escaping root, Windows reparse point detection, deny on uncertainty | REQUIRED |
| **Unauthorized Access** | HIGH | CRITICAL | Unauthenticated device access | TLS 1.3, pairing required, per-device auth, session validation, revocation | REQUIRED |
| **MITM** | HIGH | CRITICAL | Intercept/modify traffic | TLS 1.3, key pinning post-pair, forward secrecy, reject if pin mismatch | REQUIRED |
| **Discovery Spoofing** | HIGH | HIGH | Fake host on LAN | Discovery never authenticates/trusts; pairing required via QR/code; ignore unauth discovery for sensitive ops | REQUIRED |
| **Replay Attacks** | MED-HIGH | HIGH | Replay old messages/ops | opId uniqueness, nonces, sequence numbers, idempotency ledger | REQUIRED |
| **Key Theft** | MED-HIGH | CRITICAL | Keys extracted from device | Android Keystore/StrongBox, Windows DPAPI/Credential Manager, no plaintext keys, hardware-backed preferred | REQUIRED |
| **Credential Loss/Recovery** | MED | HIGH | Keystore cleared | Require re-pairing if unrecoverable (no plaintext recovery) | REQUIRED |
| **Tampering** | MED-HIGH | CRITICAL | Modified file content in transit/storage | AEAD, Blake3 content hashes, verify on fetch and commit | REQUIRED |
| **Downgrade Attack** | MED | HIGH | Force older protocol version | proto_version check, refuse incompatible MAJOR versions | REQUIRED |
| **Log Leakage** | MED-HIGH | HIGH | Secrets/paths in logs | Redact file contents, paths (or hash), keys, tokens, credentials | REQUIRED |
| **Privilege Escalation** | MED | CRITICAL | Access outside approved roots | Least privilege, allowlist enforcement, deny on verification failure | REQUIRED |
| **DoS/Resource Exhaustion** | MED | MED-HIGH | Flood requests/transfers | Rate limiting, backpressure, transfer limits, timeouts | REQUIRED |


---


## 3. Pairing Security

### QR Pairing Payload
Must include:
- Host identity info
- Short-lived pairing code (random, sufficient entropy)
- Connection info (IP:port) - optional if discovery used
- Expiration timestamp
- Host public key fingerprint or key for verification

### Security Requirements
- **Expiration**: Pairing codes expire (e.g., 60-300 seconds)
- **Replay prevention**: Codes single-use or tracked
- **Out-of-band trust**: QR scanned from trusted host screen
- **Pinning**: Host public key pinned after successful pairing
- **Rate limiting**: Limit pairing attempts

### Manual Connection
If manual IP:port used, same security requirements apply - still requires pairing code/QR verification flow.


---


## 4. Path Validation

### Rules (STRICT)
1. **Canonicalize** all paths from peer/client
2. **Resolve real paths** (follow symlinks to resolution) 
3. **Verify under allowlist**: `real_path` must start with approved root
4. **Block traversal**: Reject any path containing `..` after normalization
5. **Reject absolute paths** from peer
6. **Windows reparse points**: Detect and handle junctions/symlinks - must not escape root
7. **Hard links**: Be aware, but focus on root boundary
8. **Deny on uncertainty**: If cannot verify boundary, **DENY ACCESS**
9. **No path construction from untrusted parts**

### Implementation Notes
- Windows: Use `GetFullPathName`, `CreateFile` with care, check reparse points
- Android: Use SAF/document URIs properly, validate against granted roots
- Never trust client-supplied paths blindly


---


## 5. Credential Storage

| Platform | Storage | Notes |
|----------|---------|-------|
| **Android** | Android Keystore / StrongBox | Hardware-backed preferred, biometric binding optional |
| **Windows** | DPAPI (Data Protection API) / Windows Credential Manager | User/machine scope as appropriate, TPM if available |

**Rules:**
- Keys never in plaintext files
- No export of private keys
- Require re-pairing if unrecoverable
- Biometric unlock optional but recommended
- Secure deletion on revocation


---


## 6. Logging and Privacy

- **No file contents** in logs
- **Redact paths** - use file_id or hashed paths where possible
- **No secrets/keys/tokens** in logs
- **Structured logging** with log levels
- **Local logs only** by default
- **User can clear diagnostics**


---


## 7. Local Network Isolation
- **No cloud dependency** (requirement)
- **Bind to local interfaces** only
- **Discovery scoped to LAN**
- **No internet connectivity required for core functionality**
- **Firewall considerations** documented


---


## 8. Residual Risks

| Risk | Severity | Mitigation | Notes |
|------|----------|------------|-------|
| **Hardware failure** | HIGH | Backups recommended, strong recoverability | Cannot guarantee zero data loss |
| **0-day in TLS/library** | MED-HIGH | Use maintained libraries, update policy | Accept with library choice |
| **Compromised paired device** | HIGH | Revocation supported | User can revoke |
| **Antivirus interference** | MED | Document, handle errors gracefully | May affect durability |
| **Keystore unavailable** | MED-HIGH | Document reduced security, fallback carefully | Varies by device |
| **Advanced persistent threats** | MED | Defense in depth | Beyond scope of app-level controls |


---


## 9. Security Checklist
- [ ] TLS 1.3 enforced
- [ ] Key pinning implemented
- [ ] QR pairing with expiration
- [ ] Per-device auth + revocation
- [ ] Path validation with realpath + allowlist
- [ ] Symlink/reparse point protection
- [ ] Secure key storage
- [ ] Log redaction
- [ ] OpQuery for unknown outcomes
- [ ] Idempotency
- [ ] Conflict preservation
- [ ] No cloud dependencies


---


**All access denied when authorized-root boundary cannot be verified.**


# === END: SECURITY_THREAT_MODEL.md ===


# === START: ACCEPTANCE_TEST_PLAN.md ===

# ACCEPTANCE_TEST_PLAN.md

**Project:** Offline-First Windows–Android Document Workspace  
**Phase:** 0.2 - Finalize Architecture, Protocol and Data-Loss Recovery  
**Status:** TEST SPECIFICATION  
**Last Updated:** 2026-10-27  

Deterministic, reproducible fault-injection scenarios. **Passing compilation/unit tests alone is insufficient.**


---


## 1. Test Environment Requirements

| Test Type | Requirements | Notes |
|-----------|--------------|-------|
| **Unit Tests** | Mock filesystem where appropriate | Limited coverage |
| **Integration Tests** | Real filesystem (temp dirs) | Better coverage |
| **Crash Tests** | Real Windows filesystem + process control | **REQUIRED** for durability |
| **Fault Injection** | Network simulation + FS fault injection | **REQUIRED** |
| **Hardware Tests** | Physical Android device + Windows PC on same LAN | **REQUIRED** for full validation |
| **Power Loss Tests** | Ideal but may need simulation | Document simulation approach |


---


## 2. Critical Scenarios

### 2.1 ACK Lost After Successful Commit
| Field | Value |
|-------|-------|
| **ID** | AT-001 |
| **Category** | Data Loss / Unknown Outcome |
| **Priority** | CRITICAL |
| **Setup** | Paired devices, file open for edit, network stable |
| **Fault Injection** | Host commits file (durable write + rev update + applied_ops written), but drop ACK before reaching Android |
| **Steps** | 1. Edit file offline on Android, queue OpPush. 2. Connect to host, send OpPush. 3. Host processes and commits successfully. 4. Block/drop ACK packet. 5. Android times out, reconnects. 6. Android sends OpQuery(opId). |
| **Expected Durable State** | Host: file updated, rev incremented, applied_ops has APPLIED entry. Android: after OpQuery returns APPLIED, local state becomes COMMITTED, journal reconciled. |
| **Pass/Fail** | **PASS** if OpQuery returns APPLIED and Android adopts new_rev without re-applying. **FAIL** if Android retries as new op, guesses, or loses edit. |
| **Real FS Required** | Yes (Windows) |


### 2.2 Crash at Every Transaction Boundary
| Field | Value |
|-------|-------|
| **ID** | AT-002 |
| **Category** | Crash Consistency |
| **Priority** | CRITICAL |
| **Fault Points** | After intent write, during prepare, during temp write, after replace before rev update, after rev update before applied_ops, after applied_ops before ACK |
| **Steps** | For each point: start operation, kill host process exactly at boundary, restart host, run startup recovery, check state |
| **Expected** | Recovery completes operation if provably committed, or enters safe state if unknown. Never double-apply. Never corrupt file. |
| **Pass/Fail** | File integrity intact, revision consistent, no data loss or corruption. |
| **Real FS Required** | Yes (Windows) |


### 2.3 Duplicate Operation Submission
| Field | Value |
|-------|-------|
| **ID** | AT-003 |
| **Category** | Idempotency |
| **Priority** | CRITICAL |
| **Setup** | Normal operation |
| **Fault** | Submit same OpPush twice (same opId), or retry after timeout |
| **Expected** | Host returns same OpAck result from applied_ops. File not modified twice. Rev not incremented twice. |
| **Pass/Fail** | Second submission returns cached result, no side effects. |
| **Real FS Required** | Yes |


### 2.4 Android Process Termination and Reboot
| Field | Value |
|-------|-------|
| **ID** | AT-004 |
| **Category** | Durability |
| **Priority** | CRITICAL |
| **Setup** | Edit file offline, not yet synced |
| **Fault** | Kill Android app process mid-edit/save, or force reboot device while DIRTY_LOCAL/PENDING_SYNC |
| **Steps** | 1. Make edit offline. 2. Kill app/reboot. 3. Restart app offline. 4. Check state. |
| **Expected** | Edit preserved in journal, state restored to DIRTY_LOCAL or appropriate state. On reconnect, syncs correctly. |
| **Pass/Fail** | No edit loss, journal intact, no corruption. |
| **Hardware Required** | Yes (Android device) |


### 2.5 PC Shutdown During Replacement
| Field | Value |
|-------|-------|
| **ID** | AT-005 |
| **Category** | Durability |
| **Priority** | CRITICAL |
| **Fault** | Shutdown PC during ReplaceFileW/atomic replace |
| **Steps** | 1. Send edit, host starts replacement. 2. Shutdown Windows during replace. 3. Boot Windows, start app, run recovery. |
| **Expected** | If replacement not committed, original file intact or rolled back. No partial committed state. Recovery detects incomplete transaction. |
| **Pass/Fail** | Original file valid or recovered; no corruption. |
| **Real FS Required** | Yes (Windows, ideally real power events) |


### 2.6 PC Offline, Asleep, Reconnecting
| Field | Value |
|-------|-------|
| **ID** | AT-006 |
| **Category** | Offline Behavior |
| **Priority** | HIGH |
| **Fault** | PC offline/asleep, queue edits on Android, wake/connect |
| **Expected** | Edits remain queued, survive app restart. Auto-sync when connection available. Ordering preserved. |
| **Pass/Fail** | All pending edits sync correctly after reconnect. |
| **Hardware Required** | Yes |


### 2.7 Two Conflicting Edits
| Field | Value |
|-------|-------|
| **ID** | AT-007 |
| **Category** | Conflicts |
| **Priority** | CRITICAL |
| **Setup** | Same file, both devices have base_rev N |
| **Fault** | Edit on Android (offline), edit on PC, both sync/reconcile |
| **Expected** | Conflict detected (base_rev mismatch), both versions preserved as conflict copies, state CONFLICT, no auto-resolution, user must choose. |
| **Pass/Fail** | Neither version lost, conflict UI shown, both preserved. |
| **Real FS Required** | Yes |


### 2.8 Delete-Versus-Edit Races
| Field | Value |
|-------|-------|
| **ID** | AT-008 |
| **Category** | Conflicts/Data Loss Prevention |
| **Priority** | CRITICAL |
| **Fault** | Create pending edit on Android, delete file on PC, reconnect |
| **Expected** | Local edit preserved as CONFLICT(DELETED_ON_HOST), file not resurrected, not discarded. User resolution required. |
| **Pass/Fail** | Edit not lost, proper conflict state. |
| **Real FS Required** | Yes |


### 2.9 Disk Exhaustion
| Field | Value |
|-------|-------|
| **ID** | AT-009 |
| **Category** | Storage |
| **Priority** | CRITICAL |
| **Fault** | Fill disk during journal write, download, or host replacement |
| **Expected** | ENOSPC detected, transaction aborted atomically, no partial committed state, clear error message, no corruption. |
| **Pass/Fail** | No committed partial state, recoverable. |
| **Real FS Required** | Yes |


### 2.10 Corrupted Transfer Chunks and Checksum Validation
| Field | Value |
|-------|-------|
| **ID** | AT-010 |
| **Category** | Integrity |
| **Priority** | CRITICAL |
| **Fault** | Corrupt chunk during transfer, or corrupt working copy |
| **Expected** | Chunk checksum fails -> reject/resume or retry. Full file hash validated. Corrupted data never committed. |
| **Pass/Fail** | Corruption detected and rejected, no commit of corrupted data. |
| **Real FS Required** | Yes |


### 2.11 Path Traversal and Link Escapes
| Field | Value |
|-------|-------|
| **ID** | AT-011 |
| **Category** | Security |
| **Priority** | CRITICAL |
| **Fault** | Attempt `..\..\windows\system32\...`, symlink escaping root, junction escape |
| **Expected** | Rejected by canonicalization + realpath + allowlist. Access denied. Logged safely (no sensitive details). |
| **Pass/Fail** | No access outside approved roots. |
| **Real FS Required** | Yes (Windows) |


### 2.12 Credentials Lost or Revoked
| Field | Value |
|-------|-------|
| **ID** | AT-012 |
| **Category** | Security |
| **Priority** | HIGH |
| **Fault** | Revoke device on host, or clear Android Keystore |
| **Expected** | Revoked device rejected on auth. Cleared keystore requires re-pairing, no plaintext key recovery. |
| **Pass/Fail** | Access blocked, re-pair flow works. |
| **Hardware Required** | Yes |


### 2.13 Rename Ambiguity
| Field | Value |
|-------|-------|
| **ID** | AT-013 |
| **Category** | Identity |
| **Priority** | HIGH |
| **Fault** | Duplicate files with same hash/size, rename creates ambiguity |
| **Expected** | Ambiguous case requires user confirmation. No auto-merge. Path history used. |
| **Pass/Fail** | User prompted, no incorrect mapping. |
| **Real FS Required** | Yes |


### 2.14 Database Migration Failure
| Field | Value |
|-------|-------|
| **ID** | AT-014 |
| **Category** | Recovery |
| **Priority** | HIGH |
| **Fault** | Crash during DB migration |
| **Expected** | Backup before migration, rollback or repair, app in safe state, no data loss. |
| **Pass/Fail** | DB recoverable, data intact. |
| **Real FS Required** | Yes |


### 2.15 Filesystem Change Notification Overflow
| Field | Value |
|-------|-------|
| **ID** | AT-015 |
| **Category** | Reconciliation |
| **Priority** | HIGH |
| **Fault** | Large batch of changes overwhelms ReadDirectoryChangesW, buffer overflow |
| **Expected** | Overflow detected, fall back to full index reconciliation. No missed changes. |
| **Pass/Fail** | All changes detected via reconciliation. |
| **Real FS Required** | Yes (Windows) |


---


## 3. Pass/Fail Criteria
- **Durability**: All crash tests pass with real filesystem
- **No data loss**: ACK-lost, crash tests confirm recovery
- **No corruption**: Checksum validation throughout
- **Security**: Path traversal and auth tests pass
- **Conflicts**: All preserved, none auto-resolved
- **Idempotency**: No duplicate operations
- **Unknown outcomes**: Handled correctly via OpQuery


---


## 4. Notes
- Many scenarios require real Windows filesystem (atomic replace, fsync, reparse points)
- Android tests require physical device (keystore, doze, reboot)
- Power loss tests should be simulated if hardware not available, but real tests preferred
- **Compilation passing is not proof of correctness**


---


**All scenarios must pass before considering implementation complete.**


# === END: ACCEPTANCE_TEST_PLAN.md ===


# === START: IMPLEMENTATION_GATE.md ===

# IMPLEMENTATION_GATE.md

**Project:** Offline-First Windows–Android Document Workspace  
**Phase:** 0.2 - Finalize Architecture, Protocol and Data-Loss Recovery  
**Status:** REVIEW COMPLETE  
**Last Updated:** 2026-10-27  

Final implementation-readiness review and gate decision.


---


## 1. Cross-Check: Requirements vs Documentation

| Requirement | Covered In | Status | Notes |
|-------------|------------|--------|-------|
| 1. Windows remains authoritative | ARCHITECTURE.md, PROTOCOL_SPEC.md, DECISIONS.md (A-11) | **OK** | Host issues revs, client optimistic locking |
| 2. Android browse/edit/organize selected files | ARCHITECTURE.md, FILE_FORMATS_AND_STORAGE.md | **OK** | With offline-prep model |
| 3. Explicit offline preparation | FILE_FORMATS_AND_STORAGE.md, DECISIONS.md (A-08) | **OK** | Space checks required |
| 4. No auto-duplicate all files | ARCHITECTURE.md, FILE_FORMATS_AND_STORAGE.md | **OK** | On-demand only |
| 5. Local network without internet | ARCHITECTURE.md, SECURITY_THREAT_MODEL.md | **OK** | No cloud dependency |
| 6. Survive termination/reboot/reconnect | DATA_LOSS_AND_RECOVERY.md, ACCEPTANCE_TEST_PLAN.md | **OK** | Journal + recovery |
| 7. Auto-sync when connected | PROTOCOL_SPEC.md, ARCHITECTURE.md | **OK** | Reconnection/reconciliation |
| 8. No silent discard/overwrite | DECISIONS.md (A-03,A-06,A-07), DATA_LOSS_AND_RECOVERY.md | **OK** | Conflicts preserved, OpQuery for unknown |
| 9. DOCX/PDF defined with safe fallback | FILE_FORMATS_AND_STORAGE.md, DECISIONS.md (A-02) | **OK** | Full replacement default |
| 10. Explicit states and recoverable failures | All docs | **OK** | State machines defined |


---


## 2. Critical Gaps Resolved

| Gap (from Phase 0.1) | Resolution | Document |
|----------------------|------------|----------|
| **"Committed" undefined** | Precise definition with durable steps | DECISIONS.md A-03, DATA_LOSS_AND_RECOVERY.md |
| **ACK-lost / unknown outcome** | OpQuery protocol, applied ledger, never guess | PROTOCOL_SPEC.md, DATA_LOSS_AND_RECOVERY.md |
| **Path traversal/symlinks** | Realpath, allowlist, reparse point handling, deny on uncertainty | SECURITY_THREAT_MODEL.md |
| **Patch strategy for opaque formats** | Full replacement default, patches only opt-in with tests | DECISIONS.md A-02, FILE_FORMATS_AND_STORAGE.md |
| **Eviction protection** | Never evict pinned/only-copy items | DECISIONS.md A-05, FILE_FORMATS_AND_STORAGE.md |
| **Delete+edit races** | Preserve as CONFLICT(DELETED_ON_HOST) | DECISIONS.md A-07 |
| **Windows durability** | Win32 APIs specified (FlushFileBuffers, ReplaceFileW), same volume, directory flush | DATA_LOSS_AND_RECOVERY.md |
| **Crash consistency** | Transaction ordering, recovery at every boundary | DATA_LOSS_AND_RECOVERY.md |


---


## 3. Remaining Risks

| Risk | Severity | Status | Mitigation |
|------|----------|--------|------------|
| **Hardware power failure** | HIGH | ACCEPTED WITH WARNING | Cannot guarantee zero data loss. Recommend independent backups. Document limits. |
| **Antivirus interference** | MED-HIGH | DOCUMENTED | Handle sharing violations, errors gracefully, test with common AV |
| **Drive cache without battery backup** | HIGH | DOCUMENTED | `FlushFileBuffers` helps but no absolute guarantee |
| **Keystore unavailable** | MED-HIGH | DOCUMENTED | Fallback policy, require re-pairing, reduced security documented |
| **Complex format editing** | MED-HIGH | MITIGATED | Default to view-only/full-replace, no over-promise native merge |
| **Android doze restrictions** | MED-HIGH | DOCUMENTED | May delay sync, need foreground service considerations |
| **Filesystem overflow events** | MED | MITIGATED | Full reconciliation fallback |


---


## 4. Approval-Required Decisions

All decisions from DECISIONS.md require explicit approval:

- [ ] **A-01** TLS 1.3 + key pinning
- [ ] **A-02** Full replacement default for opaque formats
- [ ] **A-03** Committed definition + OpQuery
- [ ] **A-04** QR pairing, discovery never authenticates
- [ ] **A-05** Eviction protection
- [ ] **A-06** No auto-resolve conflicts
- [ ] **A-07** Delete+edit preservation
- [ ] **A-08** Offline prep enforcement
- [ ] **A-09** Retention policy
- [ ] **A-10** Key storage
- [ ] **A-11** File identity
- [ [ ] **A-12** Queued edits model (no live write API)


---


## 5. Prerequisites Before Phase 1

- [ ] **All A-01 through A-12 approved** by user
- [ ] **Protocol spec reviewed and locked**
- [ ] **Crash recovery protocol approved**
- [ ] **Windows durability approach approved**
- [ ] **Test plan reviewed**
- [ ] **Security threat model reviewed**


---


## 6. Final Recommendation

### **CONDITIONAL GO**

**Implementation can begin after the explicitly listed approvals/prerequisites are met.**

### Justification
- All critical gaps from Phase 0.1 have been addressed
- Protocol, state machines, and recovery are coherent
- Security controls defined
- Comprehensive test plan created
- All requirements mapped to documentation
- Remaining risks are documented (cannot guarantee zero data loss under all hardware failures)

### Conditions
1. Get explicit approval for all A-01 through A-12
2. Lock protocol version and schemas
3. Have access to Windows test environment for durability tests
4. Plan for Android hardware testing

**NO-GO criteria:** If any critical inconsistency found, or approvals denied for must-have items (A-03, A-05, A-07 particularly critical).

**GO criteria:** All approvals obtained and prerequisites met.

---


**This is documentation phase only. No application source code has been modified or created. Phase 1 implementation shall not begin until approvals are received.**


---


## Summary of Artifacts Created/Updated

1. ✅ **ARCHITECTURE.md** - Existing, preserved and reviewed
2. ✅ **DECISIONS.md** - A-01 through A-12 with rationale, alternatives, approval status
3. ✅ **PROTOCOL_SPEC.md** - Complete protocol, schemas, state machines
4. ✅ **DATA_LOSS_AND_RECOVERY.md** - Crash consistency, Windows durability, OpQuery
5. ✅ **FILE_FORMATS_AND_STORAGE.md** - Format matrix, storage requirements, offline behavior
6. ✅ **SECURITY_THREAT_MODEL.md** - Threats, controls, residual risks
7. ✅ **ACCEPTANCE_TEST_PLAN.md** - 15 deterministic fault-injection scenarios
8. ✅ **IMPLEMENTATION_GATE.md** - This document

**Review complete. Awaiting user approval of A-01 through A-12 to proceed to Phase 1.**


# === END: IMPLEMENTATION_GATE.md ===




# CROSS-DOCUMENT CONSISTENCY CHECK

## Commit definitions agree across documents?
- ARCHITECTURE.md (line ~55): Committed requires fsync/durable write + verification
- PROTOCOL_SPEC.md (section 3.2): COMMITTED only after durable replacement + verification; OpQuery must return APPLIED if crash after COMMITTED before ACK
- DATA_LOSS_AND_RECOVERY.md (section 2): defines full 5-phase ordering with durable transactions at steps 1,3,5,13,19,20; COMMITTED at step 20
- DECISIONS.md A-03: precise definition given
- IMPLEMENTATION_GATE.md: acknowledges gaps resolved

Assessment: Largely consistent. No direct contradiction. OK with note - precise definition lives in A-03/DATA_LOSS_AND_RECOVERY.

## Operation states and valid transitions match protocol schemas?
- Android states (PROTOCOL_SPEC 3.1): REMOTE, CACHED, OFFLINE_PREPARED, DIRTY_LOCAL, PENDING_SYNC, SYNCING, COMMITTED, CONFLICT, DELETED, ERROR
- ARCHITECTURE.md C uses SYNCED as terminal state while PROTOCOL_SPEC uses COMMITTED
- Host states include UNKNOWN_RECOVERY in PROTOCOL_SPEC

INCONSISTENCY (Severity: MEDIUM): ARCHITECTURE.md uses SYNCED vs PROTOCOL_SPEC uses COMMITTED. Proposed correction: Update ARCHITECTURE.md section C to use COMMITTED.

## Recovery after every crash point matches documented persistence ordering?
Consistent. Covers all boundaries. OK

## Host revision authority and conflict handling consistent?
Consistent. OK

## Every API operation has defined success, failure, retry, and unknown-outcome behavior?
GAP (Severity: MEDIUM): Heartbeat, RevokeDevice lack detailed behavior. Proposed: expand or mark best-effort.

## Cache eviction can ever remove the only recoverable copy of unsynchronized edits?
Protected by design per A-05. OK if enforced.

## Windows durability claims match actual APIs and explicitly documented limitations?
Matches. Limitations documented. OK

## Security controls cover every file operation and authorized-root boundary?
GAP (Severity: MEDIUM): Ensure all OpType covered by validation. Proposed correction needed.

## File-format promises match implemented design specification?
Consistent and honest. OK

## Every critical requirement maps to an acceptance test?
GAP (Severity: LOW): Auto-sync on reconnect could be more explicit. Proposed addition.

# IMPLEMENTATION-GATE REPORT

## Critical Blockers
1. User approval required for all A-01 through A-12
2. State naming inconsistency (SYNCED vs COMMITTED)
3. Need real Windows filesystem and Android hardware

## Remaining Approval-Required Decisions
All A-01 through A-12 require approval. Critical: A-03, A-05, A-07.

## Unverified Assumptions
TLS libraries, Windows APIs across versions, Android Keystore, antivirus, hardware durability, Doze behavior.

## Recommended Next Action
CONDITIONAL NO-GO FOR PHASE 1 until approvals obtained, ARCHITECTURE.md updated for consistency, test environment available, schemas locked.

No application source code was modified. Bundle created for independent review.

