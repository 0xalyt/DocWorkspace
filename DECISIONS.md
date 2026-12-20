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

## A-13 — Discovery Is Never Authentication

**Status:** IMPLEMENTED IN CONNECTION-RESILIENCE WORK

**Category:** Security/Connectivity

### Decision
- Host identity is the paired host id plus the pinned certificate and private key, never an IP address or DNS-SD answer.
- DNS-SD may advertise only public identity metadata and may only rediscover a route for an already-paired host.
- Android must require the saved host id and certificate fingerprint in discovery metadata, verify pinned TLS before saving a discovered route, and require an authenticated request before showing the PC as connected.
- A wrong certificate or device refusal stops route fallback; a dead route may fall through to the next saved route.

### Rationale
Automatic reconnection must not weaken pairing or let a copied multicast advertisement create trust.

### Trade-offs
- A hostile stale address can deny service by refusing the certificate, but it cannot impersonate the PC.
- Discovery recovery is limited to networks where multicast works; users can still enter a private-overlay route manually.


---

## A-14 — Imported Phone Files Are Copied Before They Are Queued

**Status:** IMPLEMENTED IN ANDROID FILE IMPORT WORK

**Category:** Data protection/Sync

### Decision
- A file chosen for import is copied into app-owned payload storage and fsynced before its `create_file` outbox row is written.
- The outbox row must never depend on the original content URI or source file remaining available.
- Payload bytes are streamed, never decoded as text and never held as one full in-memory base64 string.
- A missing, length-changed or hash-mismatched staged payload becomes a visible terminal failure; sync must not upload partial or altered bytes as if they were the file.
- Successful reconciliation, explicit discard, unpair cleanup and startup orphan cleanup must remove staged payload bytes.

### Rationale
The Android picker grants access to files owned by other applications, and that access can disappear. Data protection therefore starts before the first network request.

### Trade-offs
- Imports temporarily use additional phone storage before they reach the PC.
- Small imports can still use the single-request path; larger imports use the chunked/resumable protocol in A-15 rather than silent degradation.


---

## A-15 — Large Imports Resume From Host-Confirmed Bytes

**Status:** IMPLEMENTED IN RESUMABLE IMPORT WORK

**Category:** Sync/Data protection

### Decision
- Imports up to 40 MiB may continue through the single `POST /v1/ops` create request, but that request carries the frozen payload SHA-256 so the PC can reject bytes altered after queueing. Larger binary imports use immutable chunked uploads: `POST /v1/uploads`, sequential `PUT /v1/uploads/:op_id/chunk?offset=…`, and `POST /v1/uploads/:op_id/complete`.
- The upload id is the same durable operation id as the eventual create. Repeating initiation with different metadata is `OP_ID_REUSED`; repeating it with identical metadata returns the host-confirmed byte count.
- The host writes chunks only at the confirmed end of host-owned staging, fsyncs before recording `received`, and truncates unconfirmed extra bytes before another append. A lost chunk response can therefore be retried without duplication.
- Android stores the copied payload's SHA-256 and last confirmed byte count in the outbox. Completion verifies that end-to-end SHA-256 before the host derives BLAKE3 and folds the bytes into the existing idempotent create-operation ledger.
- Cancellation is allowed only before completion starts. Once completion is in progress or finished, the operation ledger is the source of truth and must not be hidden.

### Rationale
A large video, archive or document must not depend on one enormous request remaining flawless. Resume state has to be measured by what the PC confirmed, not by what the phone remembers sending.

### Trade-offs
- Very large imports temporarily use storage on both devices while queued or uploading.
- The host reads the staged file for end-to-end SHA-256 and BLAKE3 verification before installing it; correctness is deliberately chosen over minimum disk traffic.



---


## A-16 — Large Downloads Resume From Locally Confirmed Chunks

**Status:** IMPLEMENTED IN RESUMABLE DOWNLOAD WORK

**Category:** Sync/Data protection

### Decision
- Whole document downloads remain limited to 64 MiB. Larger files use `download-info` plus absolute byte ranges; each host range response is bounded to 8 MiB and Android requests 4 MiB chunks.
- Android writes into a hidden `.part` file, fsyncs each chunk, and only then records confirmed bytes plus size/revision/BLAKE3/SHA-256 in a sibling progress file. A partial chunk left by process death is truncated before resume.
- Reusing stored SHA-256 is allowed only when cheap current metadata still has the same size, revision and BLAKE3. Otherwise the host proves the file again with a streaming hash pass.
- A completed download is promoted only after the assembled bytes match the end-to-end SHA-256. Mixed bytes from a file changed mid-transfer must never become the offline copy.
- Files over 64 MiB are no longer skipped by share keeping merely because of size; storage quota and free disk remain enforcing limits.

### Rationale
Phone access to real PC files cannot stop at videos, archives or disk images larger than 64 MiB. Resume state has to mean bytes fsynced and accounted for locally, not merely bytes a network call was asked to write.

### Trade-offs
- First-time large downloads cost one extra streaming hash pass on the PC before chunks begin.
- Interrupted large downloads temporarily use partial phone storage until resumed or deliberately deleted; Storage makes those bytes visible.


---


## A-17 — One Bundled Type System Carries Both Apps

**Status:** IMPLEMENTED IN WINDOWS PRODUCT-IDENTITY WORK

**Category:** Design/Product identity

### Decision
- Newsreader is the document/display voice: screen titles, the Windows wordmark, editor document titles, dialog/sheet titles and prose Markdown editing.
- Figtree is the working-interface voice: navigation, tables, metadata, controls and dense settings.
- Both typefaces are bundled with the application rather than requested from a network font service. The SIL Open Font License text ships with both apps.
- Utility section headings remain the interface face; serif is reserved for moments where the product is speaking about documents, not for every label.

### Rationale
DocWorkspace is one workspace across Windows and Android, not two loosely related applications. Android already used Newsreader/Figtree; Windows using an unrelated platform UI stack made the host feel like a generic utility beside it.

### Trade-offs
- Bundled fonts add a small amount of application size.
- Latin subsets cover the current English interface; broader script support must be designed before localisation.


---


## A-18 — Temporary Cache May Open Offline, But Never Looks Protected

**Status:** IMPLEMENTED IN ANDROID OFFLINE-SURFACE WORK

**Category:** Data protection/Offline UX

### Decision
- A pinned document is protected offline content: downloaded in full, verified, and excluded from automatic cleanup.
- An unpinned cached document is temporary local content: while its verified bytes exist it may be opened without the PC, but the interface must say that it may be cleaned up.
- Cache presence must never be presented as a complete last-known folder listing, current PC state, or durable offline protection.
- When the PC is unreachable, Files may offer the verified copies currently present on the phone even if they are not pinned; the copy must distinguish “protected from cleanup” from “may be cleaned up”.
- Protecting an already verified cached copy is a local move into offline storage and must not require the PC or a second download. It does not prove the PC still has the same revision.
- Local cache/offline moves stream bytes and keep the previous database path usable until Room has been updated to the verified new path; a failed move must never strand the only usable copy. Replacing verified bytes uses same-disk rename rather than partial overwrite, so refusal leaves the previous target intact.
- If the backing file for a cache/offline row is missing or its length no longer matches the recorded copy, the row is damaged attention rather than “ready offline”. The offered recovery is a fresh verified download, not opening or protecting those bytes.

### Rationale
A document the phone already verified should not become artificially unavailable merely because the PC is away. At the same time, calling every cache entry “offline” would silently promise durability the cache does not have.

### Trade-offs
- Temporary copies can disappear later during cleanup, so the user still needs explicit Keep offline for durable access.
- Offline Files is not a full substitute for the PC folder listing until complete folder metadata snapshots are designed.


---

## A-19 — Deleted Files Stay Out Of The Folder, But Recovery Is Explicit

**Status:** IMPLEMENTED IN RECOVERY-WORKFLOW WORK

**Category:** Data protection/Recovery UX

### Decision
- A file deleted deliberately through DocWorkspace must leave the folder listing immediately; it must not reappear there as though it vanished externally.
- The PC keeps a recovery inventory of deleted files that still have version snapshots. That inventory is authenticated and per-share, and it is the explicit place Android/Windows recovery actions come from.
- Restore uses the existing verified version-restore operation and creates a new revision; it never rewinds history.
- Ordinary edit/scan version snapshots remain bounded at 8 MiB. Deliberate deletion is different: the file's bytes are copied into verified recovery storage before the original is removed, whatever its size, because custody is moving rather than merely adding history. If that copy cannot be written, the delete is refused instead of proceeding unprotected.
- A row whose backup file is missing may be shown as unrecoverable, but never offered as a normal restore.
- Recovery copies are retained until the user explicitly removes them. Permanent removal is a separate authenticated edit action, never a hidden side effect of deleting the original file.

### Rationale
Delete needs to feel decisive without becoming unrecoverable. Mixing deliberately deleted rows back into the folder makes the listing untruthful; hiding every trace makes recovery depend on memory of implementation details.

### Trade-offs
- Deleting a very large file can temporarily need a second copy of its bytes while custody moves into recovery storage; failure must preserve the original and report the refusal. Retention therefore costs disk until the user explicitly removes recovery copies.
- The recovery inventory lists the newest snapshot first-class rather than exposing the whole history inline.


---

## Summary

A-1 through A-12 are **PROPOSED** and require explicit user approval before implementation. A-13 records the implemented discovery trust rule from the connection-resilience work. A-14 records the implemented import durability rule. A-15 records the implemented resumable-upload rule. A-16 records the implemented resumable-download rule. A-17 records the implemented cross-app type system. A-18 records the implemented distinction between volatile cache availability and protected offline copies. A-19 records the implemented deleted-file recovery inventory and honest snapshot boundary. A-20 records the implemented index-corruption recovery rule. A-21 records the implemented route-interface evidence rule. A-22 records the implemented portable index-backup boundary. A-23 records the implemented verified workspace-backup and non-destructive recovery rule. A-24 records the implemented filesystem-freshness rule. A-25 records the implemented automatic-backup safety rule. A-26 records the implemented crash-safe editor-journal rule. A-27 records the implemented user-managed PC route rule.


---

## A-20 — The Index Has A Rolling Safety Copy, But It Is Not Off-Device Backup

**Status:** IMPLEMENTED IN INDEX-RECOVERY WORK

**Category:** Data protection/Release readiness

### Decision
- The host keeps a rolling SQLite safety copy of the workspace index, refreshed periodically while the app runs and written through the SQLite backup API rather than by copying bytes under WAL.
- If the live index is corrupt at startup, the host first tries this safety copy. Only if no usable copy exists does it create a fresh index and require shares, history metadata and devices to be set up again.
- The safety copy protects workspace metadata from index corruption. It is stored on the same PC and is not represented as protection against disk loss, theft or device destruction.
- Version-history file bytes remain separate from index metadata; the safety copy protects the rows that describe them, not the files themselves.

### Rationale
Losing the SQLite index used to mean losing approved shares, version metadata and paired-device trust even when every document on disk was intact. A rolling database snapshot is small compared with the damage it prevents, but calling it a backup would be dishonest because it remains on the same machine.

### Trade-offs
- Metadata changes made after the latest refresh can still be absent after corruption recovery.
- A true disaster-recovery backup requires an explicit off-device/export design and is not claimed here.


---

## A-21 — Interface Names May Classify Routes, But Never Identify The PC

**Status:** IMPLEMENTED IN PRIVATE-ROUTE METADATA WORK

**Category:** Connectivity truth/Protocol

### Decision
- The PC may advertise the OS interface name beside each candidate route in health responses and pairing payloads.
- Android may store that metadata and use it to distinguish a private overlay such as WireGuard or Tailscale from an ordinary local RFC-1918 address.
- Interface names are evidence for transport labels and route ordering only. They never establish trust, replace certificate pinning, or make an unauthenticated route safe.
- The field is additive and optional: older PCs and older phones continue using address-only route classification.

### Rationale
WireGuard commonly uses ordinary private IP ranges, so address-only classification cannot honestly tell a LAN route from a private-overlay route. The operating system already knows which interface owns the address; propagating that fact is smaller and safer than guessing.

### Trade-offs
- Interface naming is not perfectly uniform across operating systems, so unknown names still fall back to conservative address classification.
- Route metadata must be migrated and kept fresh on Android, adding a small amount of protocol and storage complexity.


---

## A-22 — An Exported Index Backup Protects Metadata, Not Document Bytes

**Status:** IMPLEMENTED IN PORTABLE INDEX-BACKUP WORK

**Category:** Data protection/Recovery UX

### Decision
- The user may export the rolling SQLite index snapshot to a folder they choose, including a folder on another drive.
- The user may choose an exported index backup for restore. The file must pass SQLite integrity and schema checks, then it is staged and applied only on the next application start; the pre-restore index is preserved first.
- An exported index backup contains workspace metadata such as approved roots, file index rows, version references, operations and device records. It does not contain the document bytes or the separate version-backup files.
- The interface must describe this boundary plainly and must never call the export a complete workspace backup.

### Rationale
Metadata loss can strand pairing and history even when documents survive. A portable metadata copy is useful and small, but presenting it as full disaster recovery would be false because documents and version payload bytes live outside the SQLite file.

### Trade-offs
- Restore requires an application restart, because replacing a live SQLite database in place would risk corruption and inconsistent state.
- A complete disaster-recovery archive needed a larger explicit format including selected payload data; A-23 now defines that format.


---

## A-23 — A Workspace Backup Is Verified, Portable, And Never Self-Overwriting

**Status:** IMPLEMENTED IN WORKSPACE-BACKUP WORK

**Category:** Data protection/Recovery UX

### Decision
- A workspace backup is a portable folder containing a point-in-time index snapshot, every referenced version-backup payload, and a verified copy of every current shared document. It is plaintext user data and must be presented as something to keep on a private drive, not as encrypted backup-at-rest protection.
- Export scans the approved workspace first, then uses the SQLite snapshot as its consistency point. Document and version bytes are copied in streaming passes and accepted only when size and BLAKE3 match the snapshot metadata; a concurrent write fails the export rather than creating an inconsistent backup.
- Inspection and recovery validate the manifest, index integrity, and payload hashes before use. A damaged backup must say so instead of restoring uncertainty.
- Restoring workspace metadata and version history is staged for the next application start. The current index and backup payload directory are preserved before replacement, and restored version rows may be relocated to the current PC's backup folder only after their bytes verify.
- Current document copies are never written back over live paths by metadata restore. They are recovered explicitly into a fresh folder chosen by the user, after which the user may approve that folder as a new share.
- The private host key is not exported. Device records may be restored as metadata, but a replacement PC has a new certificate identity and devices must pair again; backup recovery must not silently claim otherwise.

### Rationale
An index-only backup cannot restore history because version bytes live outside SQLite, while copying live files back over a workspace would risk overwriting newer user work. Separating metadata restore from explicit document extraction keeps disaster recovery useful without making recovery itself destructive.

### Trade-offs
- A complete backup can be large because it intentionally contains current document copies as well as revision payloads.
- Restoring metadata requires an application restart, and extracted documents need a deliberate re-approval step on a replacement PC.


---

## A-24 — Filesystem Watching Is A Freshness Cue, Never The Correctness Boundary

**Status:** IMPLEMENTED IN LIVE-WORKSPACE-FRESHNESS WORK

**Category:** Synchronization freshness/Performance

### Decision
- Approved roots are watched by the host operating system where possible. File, folder, rename, delete and end-of-write notifications are coalesced briefly and trigger reconciliation without stacking scans or growing an unbounded event queue.
- Watching is only a cue to scan. It does not authorize access, prove content, replace crash recovery, or guarantee delivery; the periodic full reconciliation remains the correctness fallback for missed events, watch-limit failures and unavailable roots.
- Clients must not download a whole folder blindly to appear live. An open Windows or Android file screen may poll the small authenticated indexed-state aggregate and reload the visible listing only when that host-confirmed fingerprint changes.
- User-facing copy may say files are indexed automatically, but must not claim realtime push or instant synchronization: the implemented behavior is near-live indexing plus lightweight refresh while a file screen is open.

### Rationale
A minute-scale scan makes ordinary PC-side work feel invisible to the phone, while continuous full-folder polling would waste network, battery and disk. Event-triggered reconciliation plus a tiny state fingerprint gives the workspace the responsiveness people expect without weakening the rule that content hashes and scans decide truth.

### Trade-offs
- Filesystem watchers can be unavailable, hit OS watch limits, or miss events around unmounts; in those cases freshness falls back to the periodic scan.
- Lightweight polling still costs a small foreground network/request budget, so it is scoped to open file screens rather than run as a global realtime channel.


---

## A-25 — Automatic Backups Are Managed Copies, Never Silent Cleanup

**Status:** IMPLEMENTED IN AUTOMATIC-WORKSPACE-BACKUP WORK

**Category:** Backup/Recovery/Data safety

### Decision
- Automatic workspace backups use the same verified portable backup format as a manual export: index, version payloads and current document copies are checked against recorded hashes.
- A workspace-backup destination must be outside DocWorkspace's data folder and outside every approved folder. This prevents recursive self-backup growth and keeps recovery bytes independent of the workspace they protect.
- Automatic backups run at most once at a time, once per day when healthy, and no sooner than one hour after a failed attempt. The schedule, destination, last error and last verified result are local machine state, not portable identity.
- Retention applies only to backup folders whose manifest says they were created automatically by this same host identity. Manual exports, backups from another PC, symlinks and unrelated folders are never removed by retention.
- Retention is applied only after a newer verified backup has completed. The Settings surface must show whether automatic backup is on, paused, running, when it last succeeded, what failed, and where the latest copy lives.

### Rationale
A backup that exists only when the user remembers to export it is not dependable protection. At the same time, automatic deletion is dangerous: broad cleanup rules could destroy the only surviving copy after a disk replacement. Restricting retention to verified managed backups from the same host keeps the feature useful without silently widening its destructive power.

### Trade-offs
- A full verified backup rereads and copies documents, so very large workspaces pay disk and I/O cost once per day.
- Backups remain plaintext by design and must live on a private drive; automatic operation does not change that boundary.


---

## A-26 — Editor Journaling Must Not Have A Deliberate In-Memory Window

**Status:** IMPLEMENTED IN CRASH-SAFE-EDITOR-JOURNAL WORK

**Category:** Android editor/Data durability

### Decision
- A visible Android edit must start its local journal write immediately; the editor must not wait through a fixed multi-hundred-millisecond autosave window while the only copy of new text is process memory.
- Journal replacement is atomic: write and fsync a sibling, then rename it over the previous complete journal. A process kill during the write may lose the still-moving newest snapshot, but it must not truncate or corrupt the last complete journal.
- The journal stores base-revision metadata beside the document bytes. If the process dies after the bytes reach disk but before the Room row exists, startup recovery rebuilds the draft from the journal, including the valid empty-document edit.
- Cancellation may skip an older queued write only because a newer write already carries newer bytes. Once a blocking write starts it may finish; cancellation must never cut a file in half.
- If a journal write fails, the editor must leave the text visibly unsaved rather than claim a save.

### Rationale
The PC remains the source of truth after synchronization, but before synchronization the phone's journal is the only protection for a person's words. A fixed debounce is appropriate for cosmetic validation, not for the durability boundary of user work. Atomic whole-file replacement is more write work than a purely in-memory debounce, and that cost is accepted because the journal protects irreplaceable input; writes are still naturally coalesced when a newer keystroke cancels an older write before it starts.

### Trade-offs
- No local implementation can promise zero loss for a kill in the few milliseconds before a write starts or power loss during storage flush; the rule removes the deliberate window and prevents corruption, not physics.
- Large documents cost more flash and I/O because snapshots are whole-file writes. The current 1.5 MB editable ceiling bounds that cost.


---

## A-27 — User-Managed PC Routes Are Fallbacks, Never Identity

**Status:** IMPLEMENTED IN MANAGE-PC-ROUTES WORK

**Category:** Android connectivity/Remote access

### Decision
- A manually entered PC route is only a route. It may lead the fallback list, but it never changes trust: host identity remains host id plus the pinned certificate.
- A route that answers with the wrong certificate or a different workspace identity must not be saved. A route that merely does not answer may be saved intentionally because the phone may not currently be on that network; the UI must say it was not verified now.
- Routes learned manually must not disappear merely because the PC's own interface advertisement does not include them. A PC cannot always see the path by which the phone reaches it.
- The user may remove dead fallback routes, but the last remaining route cannot be removed while the pairing exists. A removed route stays hidden and is not silently resurrected by later PC interface advertisements; explicitly adding it again is the way to restore it.
- Routes explicitly entered on the phone keep manual provenance so the interface does not guess whether they are host-advertised or user-configured.
- Removing a route must never remove pairing, tokens, drafts, offline files or certificate trust.

### Rationale
Access away from home often depends on a Tailnet, WireGuard endpoint or user-managed forward that the PC cannot prove from its own interface list. Treating only PC-advertised addresses as durable makes remote access fragile; treating addresses as identity would be unsafe. The correct boundary is user-managed routes plus pinned-certificate proof.

### Trade-offs
- Saving a route that is currently unreachable can add a bounded probe delay before fallback. The user can remove it.
- Route classification remains evidence-based and cannot prove that a custom public hostname is safe or permanently reachable.

---

## A-28 — Operation Retirement And Draft Rebase Are One Atomic Queueing Transition

**Status:** IMPLEMENTED IN SYNC-RACE WORK

**Category:** Android sync/Conflict correctness

### Decision
- When the host commits an edit while a newer local draft exists, retiring the committed outbox operation and rebasing/queueing that newer draft must happen under the same draft-journal lock.
- No writer may observe the intermediate state where the committed operation is already gone but the newer draft has not yet been rebased or queued.
- A newer draft created while its predecessor was in flight must be sent against the revision the PC just confirmed, not against the predecessor's stale base revision.
- This rule prevents duplicate same-device sends from becoming conflicts; it does not weaken real conflict detection when the PC bytes actually diverge.

### Rationale
The outbox operation and draft journal are two representations of the same user work. If a manual send can enter the gap between them, it can queue the same bytes with an old base revision while reconciliation queues them with the new one. One send then loses to the other and the product reports a conflict although the person never created divergent versions.

### Trade-offs
- Reconciliation holds the journal lock slightly longer. That is necessary because correctness depends on the transition being indivisible to every journal writer.
- The rule orders local queue state; it cannot remove the need for host-side idempotency or conflict copies when genuinely different bytes race.

---

## A-29 — Text Editors Preserve Newline Bytes, Not Just Logical Lines

**Status:** IMPLEMENTED IN LINE-ENDING FIDELITY WORK

**Category:** Text editing/Data fidelity

### Decision
- A document's dominant newline style is the style newly inserted line breaks must use. Empty documents default to LF because there is no existing style to preserve.
- Editing must not rewrite newline bytes outside the user's changed span merely because the editing control canonicalises line endings.
- Android input is reconciled at the model layer; Windows additionally keeps a byte-faithful model because HTML textareas always expose LF-only values.
- Files already containing mixed newline styles are not automatically repaired or rewritten. Unchanged newline bytes remain exactly as they were, even when they are lone LF or lone CR.
- This rule does not weaken conflict detection or byte hashing: synchronized content remains the exact UTF-8 bytes shown by the editor model.

### Rationale
CRLF and LF are user data in text files. An editor that silently turns a Windows document into LF creates noisy diffs, breaks tools that expect the original encoding shape, and violates the workspace rule that the original file is authoritative. Browser and mobile controls cannot be trusted to preserve these bytes by themselves, so fidelity belongs in the document model rather than in the widget.

### Trade-offs
- Newline identity inside a replaced span is fundamentally ambiguous when every control exposes only LF; the implementation treats newlines in that span as newly inserted and uses the dominant style.
- The editors perform additional model diff work while typing. Android has a constant-time fast path for ordinary non-newline characters; Windows is bounded by its existing 2 MiB large-document editing ceiling.

---

## A-30 — Creation Idempotency Belongs To The Same Operation, Never To Equal Bytes

**Status:** IMPLEMENTED IN WINDOWS-CREATION WORK

**Category:** File creation/Data correctness

### Decision
- Replaying the same durable create-operation id may adopt a target whose bytes prove that the earlier attempt finished.
- A fresh create operation at an occupied name must fail as `NAME_TAKEN` even when the existing file has identical bytes. Empty files make this rule essential because every empty file has the same hash.
- The Windows window and Android clients use the same creation operation and collision rules; local UI is not a privileged bypass around View-only, paused, containment or name-safety checks.
- Creation success means the operation created or verifiably completed its own intended target. It must not silently claim ownership of a pre-existing file.

### Rationale
Idempotency protects retries after lost responses; it is not a reason to weaken creation semantics. Equal bytes can prove a retry only in the context of the same operation id. Outside that context they prove nothing about authorship, and treating them as success would hide name collisions from the user.

### Trade-offs
- A first attempt cannot adopt a same-byte file that appears before the operation has a durable intent row. This is deliberate: the user is told the name is occupied rather than given a misleading success.
- A tiny crash window around recording a rejection can still leave recovery dependent on operation state, but no committed or visible file is overwritten.

---

## A-31 — Batch Metadata Is A Transport Optimisation, Never A Lossy State Collapse

**Status:** IMPLEMENTED IN BATCHED-METADATA-SYNC WORK

**Category:** Android sync/Protocol correctness

### Decision
- A batch metadata response preserves the same meaning as the single-file metadata response. `OK` carries the full metadata shape plus an explicit status; it is not a reduced or approximate record.
- `MISSING` means the host no longer has a live document with that id. The phone may mark its cached copy as removed on the PC, but it must keep local bytes available for recovery.
- `UNAVAILABLE` means access is paused, revoked or otherwise unavailable to this device. It is not deletion and must never mark a file as removed on the PC.
- An omitted file, malformed item, failed chunk or transport failure is a failed refresh for that file. Failure is uncertainty, not evidence of deletion.
- Files with unsynced drafts, pending operations or open conflicts are not batch-refreshed at all; local work still wins over PC-side pulls.
- The phone may fall back to one metadata request per file only when the host proves it does not know the batch endpoint. A network failure must not trigger a request storm.

### Rationale
Sync used to spend one network round trip per cached document before it could decide that nothing changed. Batching is necessary for a large workspace, but only if it preserves the distinction between deleted, unavailable and merely unreachable. Collapsing those states would turn a performance optimisation into silent data misrepresentation.

### Trade-offs
- A batch failure can leave some files unchecked even after earlier chunks succeeded. Those files are retried on a later sync rather than guessed at.
- The host still reads metadata for each id inside one request. The saving is network round trips and TLS/HTTP overhead, not database work.

---

## A-32 — Editor Transformations Must Preserve Meaning And User-Controlled Bytes

**Status:** IMPLEMENTED IN WINDOWS-EDITOR-POWER-TOOLS WORK

**Category:** Text editing/Data fidelity

### Decision
- JSON validation is strict. Formatting is offered only as an explicit user action; invalid JSON is never rewritten or "repaired" silently.
- JSON formatting preserves object member order and the raw spelling of strings and numbers rather than round-tripping through host-language object ordering or numeric coercion.
- Formatting preserves whether the document ended in a newline. Newline bytes inside the formatted document use the document's dominant newline style under A-29.
- Find/replace uses non-overlapping plain-text matches. Replacement text is never rescanned as part of the same Replace all operation, and the caret lands after the final replacement rather than at a pre-shift offset.
- Search highlighting is presentation only. The textarea/document model remains the source of truth; a highlight mirror must never change bytes, selection semantics or editing focus.

### Rationale
A document editor is trusted with user data. Convenience transformations are not permission to reorder authorship, normalize numeric spellings, drop final newlines or hide the exact reason invalid input cannot be formatted. Search must help a person see and move through the real document without becoming a second editing surface.

### Trade-offs
- Strict JSON rejects comments and trailing commas even when users may think of the file as "JSON-like"; the editor must say so plainly rather than guessing.
- Very repetitive documents do not paint every inactive match beyond a bounded number; the active match and total count remain truthful while the DOM stays responsive.

---

## A-33 — Diagnostics Are Local, User-Exported, And Redacted By Default

**Status:** IMPLEMENTED IN WINDOWS-DIAGNOSTICS WORK

**Category:** Supportability/Privacy

### Decision
- Diagnostic logging is local only. DocWorkspace does not send telemetry, crash reports or support bundles automatically.
- Host diagnostic events are bounded rotating files. Logging must never make document access fail; a diagnostics write failure is ignored rather than cascading into the product.
- A support report is written only after the user chooses **Export diagnostics** and chooses a destination.
- The report never includes document contents, file listings, device tokens, private keys or pairing codes. Text resembling user paths is redacted conservatively; losing some surrounding prose is preferable to exposing a folder structure.
- PC name, host id, protocol version, certificate fingerprint and network routes may remain because connectivity cannot be diagnosed without them. The user is told to review the file before sending it.
- The report may not be written inside an approved shared folder, because that would make it readable to paired devices without a deliberate sharing decision.

### Rationale
Supportability cannot come at the cost of silent surveillance or accidental disclosure. A user-controlled redacted artifact is compatible with the no-cloud trust model; automatic telemetry is not.

### Trade-offs
- Conservative redaction can remove some useful prose around paths.
- Bounded logs mean very old events disappear. They are for recent diagnosis, not an audit archive.
- Windows and Android keep separate local diagnostic artifacts because their failure modes and export mechanisms differ; neither sends anything automatically.

---

## A-34 — Remote Access Claims Require Fresh Identity-Checked Evidence

**Status:** IMPLEMENTED IN ANDROID-REMOTE-ROUTE-PROOF WORK

**Category:** Connectivity honesty

### Decision
- A saved route is only a route. It must never be presented as proof that remote access works.
- A positive remote-access indication requires the pinned certificate, the same workspace id and an authenticated device response over a route classified as a private overlay.
- A successful private-overlay probe is evidence at a point in time, not a guarantee of future reachability. The interface must use wording such as “last answered” or “answering now,” never “remote access is set up forever.”
- A route check that receives no answer is a truthful negative result, not a pairing or certificate failure. TLS, wrong-workspace and device-authorization failures remain hard identity/access failures.
- If the proven route is removed or the PC is unpaired, its stored proof is removed too.

### Rationale
The product can support user-managed private networks without falsely claiming that DocWorkspace configures or guarantees those networks. Evidence must be precise enough for a user to diagnose travel, sleep and VPN membership problems.

### Trade-offs
- WireGuard routes using ordinary private IPv4 ranges cannot be called private-overlay routes without interface evidence; the product remains conservative rather than guessing.
- Proof is stored only as route plus timestamp. It cannot capture every NAT, firewall or battery-policy change that may affect the next attempt.

---

## A-35 — Exported Copies Use the Newest Local Version and Must Read Back Exactly

**Status:** IMPLEMENTED IN ANDROID-SAVE-COPY WORK

**Category:** File export integrity

### Decision
- **Save a copy** exports the newest version present on the phone. If an unsent text draft exists, the export uses an exact snapshot of that draft because it is the version the person most recently edited.
- If no draft exists, export uses only a local copy whose end-to-end SHA-256 was recorded during download. Legacy cached copies without that proof are downloaded again before export when possible; they are not assumed corrupt, but they are not promoted to proof either.
- Source integrity is checked before Android creates the destination document. After writing, the destination is read back and its SHA-256 must equal the source snapshot exactly.
- A failed export must not leave partial bytes where Android allows deletion. If the provider refuses deletion, the failure message must say the incomplete destination may remain.
- Export never modifies the original PC file and never counts as synchronization.

### Rationale
A copy that silently uses older PC bytes can surprise a user who just edited on the phone. A copy that cannot be read back byte-for-byte is not a reliable copy. The destination picker may create a zero-byte document immediately, so integrity failures must be caught before opening the picker whenever possible.

### Trade-offs
- Exporting a legacy offline copy can require one fresh download even though the bytes were originally verified before the upgrade.
- Byte verification requires reading large files more than once. This is deliberate: correctness matters more than hiding the cost of a user-initiated export.

---

## A-36 — Android Shares Are Staged Before Destination Selection

**Status:** IMPLEMENTED IN ANDROID-SHARE-INBOX WORK

**Category:** Android file intake durability

### Decision
- Android may share one or more files into DocWorkspace with `ACTION_SEND` or `ACTION_SEND_MULTIPLE`.
- The shared bytes are copied immediately into private application storage before the user is asked for a PC destination, because Android's URI permission is temporary. The copy is owned by a foreground data-sync service so ordinary backgrounding does not make large shares depend on an activity staying alive.
- A completed staged file is represented by a durable `incoming_shares` row with byte count and SHA-256. It is not yet an outbox operation and must not be described as created or queued for the PC.
- Only after the user chooses a destination does the staged payload become a normal durable `create_file` outbox operation. Until then **Not now** leaves it reachable through a visible waiting strip, and **Discard** requires explicit confirmation.
- Text or links without file bytes are refused honestly; DocWorkspace does not invent filenames or document contents for them.
- Because Android may redeliver the original share intent after rotation or process death, a completed or discarded batch leaves a small opaque 30-day consumption record. Exact redelivery is not duplicated silently; the user is told it was already handled and may explicitly choose to receive it again.

### Rationale
Waiting until after destination selection to copy the source can silently lose the only accessible bytes if the other app's permission expires. Copying first makes the user's share action durable without pretending that a PC operation already exists.

### Trade-offs
- Large shared files temporarily occupy phone storage before a destination is chosen. Storage accounting counts them because they are real bytes in the app's payload area.
- Completed staged copies are durable and recoverable. Force-stop or an actual process kill can still interrupt the initial copy; incomplete bytes are removed rather than treated as received. The foreground service covers ordinary backgrounding/system reclamation, not impossible force-stop semantics.

---

## A-37 — Renaming a Failed Create Produces a Fresh Operation Id

**Status:** IMPLEMENTED IN ANDROID-RENAME-FAILED-CREATE WORK

**Category:** Operation identity and collision recovery

### Decision
- A failed `create_file` or `create_folder` may be renamed on Android only while no upload bytes have been confirmed by the PC.
- Renaming does **not** mutate the rejected operation in place. It creates a fresh outbox operation id and removes the old failed row in one local transaction.
- Binary payloads are revalidated before ownership moves to the new operation. The payload file itself is reused rather than copied again.
- The PC remains the final authority on name validity and collisions; Android validation only prevents mistakes it can already know about.
- Operations with confirmed uploaded bytes are not renamed into a false fresh start. The truthful path is to discard and import/share again.

### Rationale
The host operation ledger is idempotent by operation id. Reusing a rejected op id after changing its name would either be rejected forever or would violate the meaning of idempotence. A fresh id makes the user's changed intent explicit while preserving unsent bytes.

### Trade-offs
- The host may retain evidence of the original rejected operation. That is correct: the rejection really happened.
- Partially confirmed uploads cannot use this recovery path because their resume session is bound to the original operation intent.

---

## A-38 — Full-Text Search Is an Index of Searchable Documents, Not a Guess at Binary Meaning

**Status:** IMPLEMENTED IN WORKSPACE-CONTENT-SEARCH WORK

**Category:** Search indexing and data boundaries

### Decision
- Share-wide search may combine three honest match kinds: file name, relative path and UTF-8 document text.
- Only formats already classified as editable/searchable text are content-indexed, subject to the same 8 MiB ceiling. Binary extensions are not treated as text merely because some bytes happen to decode.
- The host maintains a SQLite FTS5 `file_text` index beside the file index. It is rebuilt or backfilled during scans when missing, updated synchronously after committed DocWorkspace writes, removed when a file is deleted, and removed with its file rows when a share is removed.
- Search responses are bounded, authenticated by the normal device/share rules, and report whether the searchable-file index is complete. Name/path inventory remains the Android fallback when an older or unavailable PC cannot answer content search.
- Snippets are compact presentation previews, not document excerpts. Newlines may be collapsed and irrelevant leading fragments omitted so the matching context is actually visible in a result row.
- The FTS index is plaintext at rest like the existing index, cache, version snapshots and verified workspace backups. It is a deliberate local search index, not a new encrypted store.

### Rationale
A connected workspace is not genuinely manageable if users can search only filenames. At the same time, pretending binary Office/PDF/media bytes are searchable text would be false. The index must be exact about what it covers and must not leak deleted or unshared text through the search surface.

### Trade-offs
- Text content is duplicated into the local SQLite index, increasing database and backup size for text-heavy workspaces.
- Office formats, PDFs and other binary documents are still searchable only by name/path unless they are separately exported as text.
- A crash in the narrow window between a committed write and its FTS update can leave the index briefly stale; filesystem watching and the next scan rebuild it. Search correctness after normal commits is synchronous and tested.

---

## A-39 — Binary Document Search Requires Real Extraction and an Honest Unreadable Count

**Status:** IMPLEMENTED IN BINARY-DOCUMENT-SEARCH WORK

**Category:** Search extraction boundaries

### Decision
- PDF (`.pdf`) and modern Word (`.docx`) files up to 32 MiB are content-indexed through real document extraction, not by lossy decoding of binary bytes.
- Legacy `.doc`, Office formats other than `.docx`, encrypted/malformed documents, oversized documents and image-only/scanned pages are not represented as fully searchable. They remain searchable by name and path.
- Parser errors or panics are contained inside extraction. They must not crash indexing, corrupt the file index, or expose parser internals/paths to the phone.
- Every examined supported document records an extraction status. Scan-time binary parsing is queued as `pending`, performed outside the SQLite write transaction, and completed only if the file hash still matches; search responses count `unreadable_files` so the interface can say when some documents are still only name/path searchable.
- Image-only PDFs that parse successfully but contain no text are “empty,” not extraction failures; no OCR is performed or implied.

### Rationale
Users reasonably expect document search to include PDFs and Word files. But pretending raw binary bytes are text would create false matches and false confidence. Extraction status preserves the difference between “searched” and “could not be read.”

### Trade-offs
- PDF extraction depends on embedded text and does not perform OCR. Scanned documents can therefore produce no content matches even though a human can read them visually.
- Extraction is bounded at 32 MiB and can add indexing cost for large document collections. Correctness and honesty take precedence over pretending coverage is unlimited.
- Word extraction covers the main document, footnotes, endnotes, comments, headers and footers in `.docx` containers; it is not a full layout or tracked-changes model.

---

## A-40 — Office Open XML Search Covers Word, Excel and PowerPoint Content Separately

**Status:** IMPLEMENTED IN OFFICE-DOCUMENT-SEARCH WORK

**Category:** Search extraction boundaries

### Decision
- Modern Excel (`.xlsx`) and PowerPoint (`.pptx`) files join `.docx` in the bounded Office extraction path. They use their real ZIP/XML containers; raw bytes are not treated as text.
- Spreadsheet extraction indexes shared strings, inline strings and ordinary typed cell values. Shared-string table indexes are not indexed as if they were cell content, because that would create false numeric matches. Phonetic guide metadata is not treated as visible spreadsheet text.
- Presentation extraction indexes slide, notes-slide and comment XML text. It does not claim layout, speaker-view rendering or embedded-object/OLE content extraction.
- Legacy `.xls`/`.ppt`, encrypted or malformed containers, embedded objects, oversized files and unsupported XML structures remain outside content-search coverage and continue to match only by name/path.
- Office capability labels distinguish `spreadsheet` and `presentation` on both platforms so these files are no longer presented as generic binaries merely because they are not editable in-app.

### Rationale
Excel and PowerPoint are normal working documents, not exotic formats. Search coverage should include them when their visible text can be extracted truthfully, while preserving the established boundary that unsupported or unreadable documents are never silently implied to have been searched.

### Trade-offs
- Spreadsheet dates and formatted numbers are indexed by stored cell values, not locale-specific display formatting. A search for exactly what Excel renders may therefore miss some formatted cells.
- PowerPoint embedded charts, images, video captions and OLE objects are outside this extraction pass. Search is truthful about visible text in the OOXML text parts it reads, not every possible object inside the container.

---

## A-41 — External Editing Is Verified Staging, Then a Frozen Full-Content Replacement

**Status:** IMPLEMENTED IN EXTERNAL-DOCUMENT-EDITING WORK

**Category:** Opaque document editing and data ownership

### Decision
- Office and other opaque files may be edited through another Android app only from a separate verified staging copy. The canonical cached PC copy is never handed over or mutated by that app.
- A durable `external_edits` row exists before the staging file is exposed. Reopening a session must never overwrite bytes the other app may already have written.
- There is at most one external editing session per document. Text drafts, queued operations and unresolved conflicts must be settled first so two owners cannot diverge silently.
- Returning to DocWorkspace scans the staging copy by byte count and SHA-256. `OPEN`, `CHANGED` and `MISSING` are evidence states, not guesses.
- Sending freezes the changed bytes by copying them into outbox-owned payload storage. The copied payload and the staging source must both still hash to the scanned bytes before the durable replace operation is committed.
- The PC validates `payload_sha256` before applying a replacement. Opaque formats remain complete-content replacements: matching `base_rev` may write; changed base revision becomes a visible conflict, never a merge guess or silent overwrite.
- Binary conflict bytes stay as byte files and are never decoded through UTF-8 preview or text journal paths.
- External replacement is currently limited to the existing single-request 40 MiB ceiling. Larger opaque replacements are refused truthfully until there is a resumable replace transport.

### Rationale
Users need to work with real Office/PDF-adjacent/binary documents in the apps that understand them, but Android external editors cannot be treated as part of DocWorkspace's storage engine. Durable ownership, frozen payloads and host conflict protection let the external app be powerful without making it authoritative.

### Trade-offs
- A copy costs extra local storage while a session is active.
- DocWorkspace cannot guarantee that every third-party editor honors write access or saves in place. It must show truthful preparation/no-editor states and detect only the bytes that actually exist when the user returns.
- Large binary replacements remain incomplete until replacement-specific resumable upload exists; the 40 MiB boundary is explicit rather than hidden.

---

## A-42 — Creation Must Offer Only Possible Actions and Produce Honest Artifacts

**Status:** IMPLEMENTED IN ANDROID-CREATION-RECOVERY WORK

**Category:** Creation truth and recovery

### Decision
- Creation affordances belong only where the current confirmed share metadata says creation is possible. A View-only or single-file share does not present a prominent dead create action; the interface explains the constraint instead.
- Ordinary sync refreshes share permissions into Android Room, not only screen opening or app relaunch. Permission-only changes must reach create/edit affordances after sync even when the file-index fingerprint does not change.
- `.docx`, `.xlsx`, `.pptx` and `.pdf` creation uses bundled valid blank document containers. The checked-in assets are reproducible through `scripts/generate_blank_templates.py`; an impressive extension must never mean a zero-byte impostor for these formats.
- Unknown binary extensions may still be empty files because they have no required container format, but the interface must say that some applications may refuse them. This is not represented as native editing support.
- Duplicate names visible in the current folder or pending-create list are blocked before queueing as a convenience. This client preflight never replaces host collision enforcement because the PC is authoritative and the local inventory can be stale.
- Host refusal codes are stored beside failed creates. Recovery actions must be failure-specific: Rename is offered only when renaming can help; permission, missing-folder and wrong-share failures explain their real recovery instead.
- Create-sheet actions remain visible as a stable footer while content scrolls; narrow screens wrap choices rather than hiding them in silent horizontal overflow.

### Rationale
Creation is the first promise the product makes. A button that cannot succeed, a `.docx` that is not a Word document, or a duplicate discovered only after a network round trip all feel like broken sync even when the host is enforcing correctly. The interface must prevent easy mistakes while preserving the PC as the final authority.

### Trade-offs
- Bundled blank containers add a small amount of application size, but they create real editable documents rather than placeholders.
- Permission freshness now costs a roots request during ordinary sync. That request is small compared with the confusion caused by stale write affordances.
- Local duplicate preflight can miss a PC-side duplicate when offline or stale. The durable outbox and truthful host rejection remain necessary.

---

## A-43 — Remote Access Uses a Private Overlay as Transport, Never as Identity

**Status:** IMPLEMENTED IN TRUTHFUL-REMOTE-ACCESS WORK

**Category:** Remote connectivity and setup truth

### Decision
- Away-from-home access is a private-overlay networking problem, not a new trust model. Tailscale is the recommended path because it solves NAT traversal and encrypted overlay routing; a user-managed WireGuard/private route remains valid transport when it carries the same pinned DocWorkspace host.
- Neither Tailscale nor any VPN is document identity. Host identity remains host id plus pinned certificate, and authorization remains the per-device bearer token on every route.
- Windows reports setup evidence as distinct states — Tailscale missing, sign-in/machine authorization needed, stopped, private route present, or unknown. CLI presence is tri-state because an overlay interface can exist even when the CLI cannot be inspected.
- Windows may open only the scoped official Tailscale download URL. The setup checklist must not tell an already paired phone to pair again merely because a private route appeared later; phones learn newly advertised routes through later authenticated contact.
- Android guides the next action from evidence in this order: answering private route, install Tailscale when no VPN transport exists, connect VPN when installed transport is off, add/copy/scan the PC's private route, then use prior authenticated proof/checking as evidence. Android VPN detection is only evidence that some VPN transport is active; it cannot prove the correct tailnet or account.
- A route QR contains only the bare HTTPS route. It is a transport hint, never a pairing credential, and the route is still refused if the pinned certificate is wrong.
- When Android currently sees VPN transport, private-overlay routes may be tried first as a latency optimization. A stale LAN or overlay success must not override that network context. Every saved route remains in the fallback list; prioritization must never silently narrow connectivity.
- Android network-transport callbacks trigger a debounced pinned reprobe. Moving between Wi-Fi, cellular and VPN should recover without making the user wait for the periodic timer or press a refresh button.
- No DocWorkspace cloud relay or automatic account creation is implied. A successful pinned connection over the private route is the only end-to-end proof.

### Rationale
The user's goal is seamless remote use, but pretending NAT traversal is automatic would be false, and building an invisible relay would create a new data-control and infrastructure trust surface. The honest product boundary is to make the well-established private-overlay path guided, fast and verifiable while preserving the existing zero-cloud identity model.

### Trade-offs
- Tailscale still requires installation and sign-in on both devices. That friction cannot truthfully be removed without either user-managed VPN infrastructure or a DocWorkspace-operated relay/control service.
- Android cannot always tell whether the active VPN is the correct one, so guidance remains evidence-based rather than a guarantee.
- The host cannot prove the phone-side half of setup by inspecting only itself; “route present” means the PC has a private address, not that remote use has already succeeded.


---

## A-44 — Resumable binary transport covers replacement without weakening revision safety

**Decision.** Binary create and replacement uploads share the host-side resumable staging machinery, but replacement initiation is a distinct `/v1/replacement-uploads` route and records `kind`, `file_id` and `base_rev` before any bytes arrive. Completion verifies the frozen SHA-256, streams the verified staging file through the normal `ops::apply` optimistic-lock path in bounded memory, and still turns a stale `base_rev` into a preserved conflict. Replacement has no arbitrary 40 MiB product ceiling; the remaining limits are real storage, network and filesystem failures, which must be visible.

**Why.** Office documents, media and other opaque binaries are legitimate user files, not second-class formats. A single base64 JSON request made large write-back fragile, memory-heavy and artificially capped. The separate replacement-initiation route prevents an older create-only host from ignoring new JSON fields and treating a replacement as a same-name create.

**Rules.**

- Upload progress is authoritative only after the chunk file is fsynced and the upload row is updated; unrecorded extra bytes are truncated before resume.
- Retried or overlapping chunks must never append twice. Re-initiation is the resume query.
- The phone's frozen payload, outbox row and SHA-256 are immutable for one op id. A different file, base revision, destination or byte stream with the same id is `OP_ID_REUSED`.
- Resumable transport is not a merge mechanism. Opaque replacement still requires exact `base_rev`; a host-side change is a conflict, never a silent overwrite.
- Completion is proved by the normal durable operation ledger. A lost completion response is settled by op query/replay, not by guessing from the staging file.
- Large payload bytes must stream through host apply/conflict paths; they must not be materialised as one memory buffer merely because they arrived in chunks.
- Android may show confirmed-upload percentages, but “Saved to Windows” still means only the reconciled host revision.

---

## A-45 — Routine success is quiet; warnings and decisions interrupt

**Decision.** Android uses a short-lived, non-blocking confirmation pill for routine successful actions whose result is already visible in the workspace (creation queued, import staged, external edit saved, rename or copy completed). The pill is inverse ink with a semantic status dot, auto-dismisses, and is a polite accessibility live region. Blocking dialogs remain for failures, destructive consequences, conflicts, recovery choices, explanations that are not visible in the workspace, and cases where nothing entered durable storage.

**Why.** Successful file management should feel continuous: the row changing in place is the primary confirmation, and forcing an OK tap after every routine action hides the workspace and trains people to dismiss important dialogs. Accessibility cannot depend on visual row changes alone, so quiet success still needs a live-region announcement.

**Rules.**

- Transient confirmation must state only what is already true. It never replaces durable pending rows, progress, conflicts or error details.
- A blocking decision notice should offer the truthful next surface directly when one exists (for example, “Review conflict”), with a non-destructive way to defer it.
- The pill must not take focus, must respect reduced motion, and must disappear without user action.
- Text-entry sheets and dialogs that exist primarily for typing open with the relevant field focused and the software keyboard visible. Rename/copy preselect only the base name so the extension is preserved by default.
- Keyboard Done follows the same validation as the visible primary action. It must not submit an invalid or empty required value.

---

## A-46 — An open document is near-live, but never at the expense of local work

**Decision.** While the Android editor is foreground and the pinned PC is connected, it keeps that document fresh on a short foreground cadence (A-47 defines the current long-poll transport). This liveness path uses only the route currently believed to work with short timeouts; rediscovery and fallback-route touring remain the connection probe's job, so a stopped PC cannot turn an idle open editor into a route-scanning battery drain. If the PC revision changed and the document has no draft or queued operation, the verified cached bytes are refreshed and adopted in place with a quiet “Updated from your PC” confirmation. If the PC deleted the file, the existing persistent removed/read-only warning appears instead. A draft, queued edit or in-flight send is never overwritten by this liveness path; divergence still becomes a conflict through the normal `base_rev` rules.

**Why.** The product promise is managing the Windows file from the phone, not opening a stale snapshot and discovering divergence only after a manual refresh. A small foreground freshness check is a pragmatic step toward realtime behavior without pretending that full collaborative editing or a push channel exists.

**Rules.**

- Liveness is a foreground optimization only; it is not a background sync or battery guarantee.
- The PC remains authoritative, but local unsent work is never overwritten merely because it has not reached the PC yet.
- A visible persistent state is preferred for removal/read-only consequences; transient confirmation is only for clean content replacement that might otherwise happen silently.
- This does not claim multi-user collaborative merging, presence, or instant push delivery.

---

## A-47 — Foreground freshness uses a bounded long-poll, never a hidden always-on channel

**Decision.** `/v1/index-state` accepts optional `since` and `wait_ms` parameters. When the fingerprint is unchanged, an authorized host holds the small response open for at most 10 seconds and returns as soon as the index fingerprint moves; authorization is rechecked during the wait so pause/revocation cannot outlive its grant. Android Browse and the open editor use one foreground long-poll on the currently trusted route. Older hosts ignore the unknown parameters and answer immediately, so the client keeps the prior fixed-cadence fallback pacing rather than spinning. Document bytes and metadata are still pulled only after the root fingerprint changes.

**Why.** Fixed polling either feels stale or wastes radio/battery. A bounded long-poll is a pragmatic realtime step: it lowers foreground latency without pretending there is a persistent push service, a relay, or background delivery. Keeping it inside the existing authenticated HTTPS API also preserves pinned-certificate identity and compatibility with already-paired older hosts.

**Rules.**

- `wait_ms` is a hint bounded by the host; clients must tolerate immediate, shortened, failed or unsupported waits.
- Long-poll freshness is foreground-only and must use short timeouts plus bounded backoff. It must not tour stale routes by itself.
- The aggregate fingerprint remains only a freshness hint; byte integrity still comes from content hashes and verified downloads.
- This does not claim push messaging, collaborative presence, background realtime sync, or merge semantics.

---

## A-48 — Index freshness is monotonic, not probabilistic

**Decision.** The host index carries a trigger-maintained per-root `index_epochs.epoch`. Every insert, update or delete of a `files` row increments it, regardless of whether the mutation came from a scan, phone operation, restore or recovery path. `/v1/index-state` exposes that epoch. New clients include it as a sixth fingerprint component; the host still accepts the older five-component aggregate in `since` so already-paired clients do not fall into an immediate-response loop.

**Why.** The aggregate fingerprint (`files`, `updated_at`, `bytes`, `revision_sum`, `mtime_sum`) is useful but only probabilistic: compensating mutations can theoretically return to the same tuple. Freshness is synchronization infrastructure, so a rare collision is still a correctness bug when it causes a phone not to notice a PC-side change. A monotonic epoch makes every committed index mutation visible. Over-notifying is safe; under-notifying is the data-loss direction.

**Rules.**

- The epoch is a freshness counter, not a revision, timestamp, integrity proof or ordering guarantee across workspaces.
- Clients must treat any fingerprint mismatch only as a reason to refresh truth; bytes still require hashes and revision checks.
- A restored or rebuilt index may restart the epoch. Clients must tolerate that as a mismatch and refresh rather than assuming regression means corruption.
- Trigger over-notification is acceptable; mutating code must never need to remember a separate event call for correctness. Each trigger increment is a single SQLite upsert rather than a separate update plus insert, so first-use creation cannot produce a primary-key race or abort the file mutation that should have been recorded.

---

## A-49 — A conflict never overwrites the verified cached PC copy

**Decision.** When a text edit conflicts, the phone-side bytes are preserved by the durable draft journal, frozen outbox payload, conflict row, and a separate best-effort conflict backup file. They are never written over the canonical cached copy that cache metadata describes. The canonical copy may be older than the PC's newest revision while the conflict is open, but its recorded size/hash must still describe its actual bytes. Explicit resolution decides which version replaces it.

**Why.** A cache row is an integrity contract: if the backing file length differs from the recorded copy, Offline must treat it as damaged. Writing the phone conflict version into that path made deliberate divergence indistinguishable from corruption and produced impossible states such as “21 B of 16 B”. The user edit needs redundancy, but that redundancy must not destroy the verified reference copy or misrepresent what it contains.

**Rules.**

- Conflict backup bytes are redundant recovery, not the primary ledger; failing to write that extra file must not turn a proven conflict into an ambiguous transport outcome.
- Binary conflict payloads already have immutable staged payload paths and must not be copied into the canonical cache either.
- Resolution may remove the redundant backup only after the chosen representation is durable.
- Existing cache rows damaged before this rule are not rewritten silently; the user-visible recovery remains a fresh verified download.

---

## A-50 — Filesystem snapshots are attributed to the observing PC

**Decision.** Version snapshots created because the Windows host indexed a filesystem change or deletion are recorded with the host device identity and shown as **This PC**. Snapshots written before device attribution existed keep their honest **Unknown device** label. Snapshots replaced by a paired-device operation continue to name that device because the operation is the reason the earlier bytes were replaced.

**Why.** Empty attribution meant “we do not know,” but new scan snapshots are not unknown: the host observed and preserved them. Calling them unknown trains people to distrust ordinary PC-side editing and makes real unattributed history less meaningful.

**Boundary.** “This PC” describes the observer/preserver, not proof of which human or program typed the bytes. It must not be presented as forensic authorship.

---

## A-51 — Foreground text drafts autosend after an idle debounce

**Decision.** Once editor text has been durably written to the draft journal and typing has been quiet for `AutoSyncPolicy.IDLE_MS`, the phone queues and pushes that draft automatically while it is connected. The debounce belongs to `AppController`, not the editor composable, so leaving the editor does not cancel the send. Manual **Send to Windows** remains available as an explicit immediate action.

**Safety rules.**

- Automatic send is only for ordinary push states. Conflicts, unknown outcomes, host rejection, deletion, in-flight operations and a user sync pause keep their existing explicit surfaces.
- A newer keystroke invalidates only a debounce that has not started; it never cancels an in-flight push, whose operation id and outcome recovery remain the safety boundary.
- Automatic pushes respect the ordinary retry backoff; reconnection and explicit user sends may force a fresh attempt, but offline typing must not burn the bounded automatic retry budget.
- Automatic success is quiet; conflicts and failures become persistent state/banners rather than modal interruptions.
- A new draft normally keeps the editor caller's base revision. It may advance to the cache revision only when process-local evidence proves that exact cache revision came from this phone's own reconciled commit; a cache advanced by the PC or a background pull never silently rebases text the person has not seen. An existing draft never changes its divergence base merely because later autosync or PC activity advanced the cache.
- This is foreground/editor autosend, not a collaborative merge protocol and not a guarantee for edits made after process death; the journal/outbox recovery path remains the durability boundary.

**Why.** Saving locally but waiting for a manual send made the phone feel like a transfer tool rather than a live workspace. The debounce is short enough to feel automatic while still batching ordinary typing pauses and avoiding one host revision per keystroke.

---

## A-52 — Windows editor drafts have a durable ordered crash journal

**Decision.** The Windows editor writes every dirty visible text state to a host-local journal before depending on the autosave debounce. Journals live in the host data directory, are written with the same fsync-plus-atomic-replace discipline as other safety files, and carry `file_id`, `base_rev`, exact content, time, and a monotonically increasing generation. Clearing a journal writes a tombstone generation rather than merely deleting the file, so an old in-flight write cannot recreate it after the text has been committed or intentionally discarded.

**Why.** Autosave after an idle pause still leaves typed bytes existing only in memory during that pause. Android already treats crash recovery as a durability problem; the Windows editor must not be weaker merely because it runs on the authoritative PC.

**Rules.**

- Generation ordering is the concurrency boundary: older writes may be skipped, never overwrite newer text. Reading a journal also exposes the latest clear/write generation so a restarted editor continues the sequence instead of being blocked by a tombstone.
- A damaged or unknown-format journal is preserved and blocks overwrite attempts; recovery must not destroy the only remaining evidence while trying to help.
- Recovered text is visible but autosave remains paused until the person explicitly keeps or discards it.
- A successful save retires the journal only when the exact visible bytes were committed. Text typed during the write is re-journaled against the new revision instead.
- The journal is crash recovery, not version history, collaboration, or a second source of truth. The Windows file and revision protocol remain authoritative.
- Active or damaged journals must be discoverable from the Windows Overview without exposing their contents in that inventory; a ready recovery opens the document, while a missing original or damaged journal is described truthfully rather than silently ignored.

---

## A-53 — Closing the Windows window is hiding, not a draft-loss boundary

**Decision.** The window's close button never quits the host. A clean close hides the window while the PC keeps serving paired phones. Ordinary dirty text follows the same invisible rule: it is already journal-backed and autosaving, so hiding must not interrupt the person; the editor remains alive in the hidden window and the save completes. A close interrupts only when the visible dirty edit already needs a decision because it is conflicted, is explicit crash recovery, or has been rejected.

**Why.** The desired interface is no interface for the successful path. Autosave and the durable journal already make a normal close safe, so a modal dialog there would be noise. The opposite failure is worse: hiding a conflicted or otherwise unresolved edit behind the tray makes a required decision easy to miss.

**Rules.**

- Rust owns the unconditional close suppression/tray fallback. It uses the durable active/damaged journal inventory—not a best-effort renderer dirty bit—to decide whether a close must be forwarded to the frontend, and failure to read that inventory fails toward asking.
- The frontend hides ordinary clean/autosaving closes itself. It shows the close dialog only for decision-needing dirty text.
- **Keep draft and close** is truthful wording: the draft, conflict copy or recovery evidence is preserved. It must not be called a discard unless the bytes are explicitly and durably discarded.
- Hiding is not quitting. The host server, watchers, sync access and tray Quit behavior remain unchanged.

---

## A-54 — Whole-share inventory uses path cursors, not offsets

**Decision.** Recursive share inventory is paginated by the indexed `rel_path` cursor. A `/v1/files` page is bounded at 5,000 visible files; `has_more` and `next_after` tell the client whether and how to continue. Android must follow the cursor before treating mirror planning or share-wide fallback search as complete.

**Why.** A hard 5,000-file ceiling made large shares impossible to mirror honestly, while numeric offsets can skip or repeat files if the PC index changes during a long inventory. A path cursor remains stable because rows are ordered by `rel_path` and the next page asks only for rows after the last visible path.

**Rules.**

- `truncated` remains the compatibility signal that a single response is partial. New clients use `has_more`/`next_after`; a partial response without a usable cursor is still incomplete, never silently complete.
- Hidden filler such as dotfiles and `node_modules` is excluded before page counting, so it cannot consume a page or distort the boundary.
- Directory authorization and hidden-file rules remain identical on every page. The cursor is not permission or proof of freshness; it is only a stable position in one ordered inventory.
- This does not paginate `/v1/tree` folder browsing. Large single-directory browsing remains a separate structural weakness.

---

## A-55 — Small-file mirror batches are bounded and independently verified

**Decision.** Whole-share mirroring may fetch small files through `/v1/files/content-batch`, bounded at 100 files, 256 KiB per file and 4 MiB of payload per request. Large files continue through the single-file whole/ranged download paths.

**Why.** One HTTPS round trip per tiny document makes a large share needlessly slow, especially away from home. A bounded batch removes most round trips without turning mirroring into an unbounded archive transfer or weakening byte integrity.

**Rules.**

- Every member is independently authorized against its own share. One missing, externally modified or unreadable file must not poison the other members.
- The host reads a member only after checking its size bound, verifies the bytes against the indexed BLAKE3 hash, and sends a per-member SHA-256 transport hash. The phone verifies size and SHA-256 before durable staging.
- The phone still fsyncs bytes to staging and promotes them before the cache row claims them. Batching changes transport granularity, never the durability or conflict rules.
- A missing/old batch endpoint or broken batch transport falls back to the ordinary verified single-file path.
- The batch is a mirror optimization, not a general file archive format, resumable transfer, merge mechanism or substitute for ranged large-file downloads.

---

## A-56 — Sync passes probe routes before choosing one client

**Decision.** Android sync and mirror passes probe the saved route list before beginning a pass, then keep the single selected client for that pass. They must not silently switch routes in the middle of an operation sequence.

**Why.** A phone leaving Wi‑Fi often still has a valid private-network route to the same pinned PC. If engines start with the stale last route, foreground work can fail even though the fallback would answer. Probing first preserves remote usability; keeping one client afterward preserves the meaning of NOT_SENT/UNKNOWN and avoids splitting one operation sequence across network paths.

**Rules.**

- Route selection probes are short, read-only health/workspace-identity (and, for foreground connection truth, authorization) checks. They may race across the saved/prioritized routes so a dead LAN address does not delay a fast private-network answer. Mutations, downloads and other operation sequences must never race in this way.
- A route miss is uninformative transport failure. A certificate, identity, protocol or authorization refusal is preserved and reported when no route succeeds, but it must not hide another route that does complete the pinned authenticated probe; a stale address can belong to an unrelated endpoint later.
- The pinned certificate remains identity. VPN state and route ordering are transport/preference hints only.
- Once a pass starts, its client is fixed. A mid-pass failure follows the ordinary outbox/UNKNOWN/recovery rules rather than guessing on another route.
- The same resolved client is reused inside one sync pass; probing must not duplicate once for push and again for pull.
- This is route failover, not proof of cross-network reachability, a relay, or a background realtime channel.

---

## A-57 — JSON metadata may use gzip; document bytes may not

**Decision.** The host may gzip JSON/API metadata responses when the client explicitly accepts gzip. `application/octet-stream` document content is excluded from compression.

**Why.** Folder, inventory, search and metadata responses are repetitive and dominate remote bandwidth away from home. Document bytes are often already compressed Office/PDF/media formats, and compressing them again would spend PC and phone CPU for little or no gain.

**Rules.**

- Compression is an HTTP transport encoding only. It never changes response semantics, authorization, revision numbers, hashes, byte ranges or the meaning of a successful transfer.
- Document integrity remains the existing BLAKE3/SHA-256 verification after decoding. A compressed transport representation is never treated as proof of content.
- Large file streaming and ranged downloads keep their exact byte semantics; clients that do not accept gzip receive the same uncompressed responses as before.
- This is bandwidth optimization, not a relay, delta sync or substitute for pagination/incremental loading.

---

## A-58 — Large folders page by stable sort keys

**Decision.** `/v1/tree` remains unpaginated for old clients, but new clients may pass `limit` and follow an opaque `after` cursor. A page is bounded at 1,000 entries; the host returns `has_more`, `next_after` and `total_count` only when pagination was requested. Android requests 800-entry pages, shows the first page immediately, and does not treat counts, empty states or custom ordering as complete until every page has arrived.

**Why.** One huge response made a large directory an all-or-nothing wait and memory spike. The cursor must be stable when the folder changes underneath the phone, so it carries the host's total ordering key—not a numeric offset.

**Rules.**

- The host's ordering is folders first, then case-insensitive name, then relative path as a total-order tie-break. The opaque cursor encodes that ordering key; clients must not parse or invent it.
- An invalid cursor is a `CURSOR_INVALID` client error, never permission evidence and never a reason to restart silently at the top.
- Omitting `limit` preserves the legacy complete response for already-paired older clients.
- A partial listing may paint in the host's name order, but recent/size ordering, counts and “nothing matches” states are incomplete until the final page. Refreshing an already visible folder must not blank it while pages arrive.
- This is incremental metadata loading only. It does not download document contents and does not make folder filtering share-wide.

---

## A-59 — Sleep prevention is explicit, thread-owned and process-scoped

**Decision.** Windows may prevent system sleep only through an explicit Settings control. The request applies only while the DocWorkspace host process is running, may still allow the display to sleep, and is never a Wake-on-LAN or powered-off recovery claim.

**Why.** Away-from-home access is impossible once the PC sleeps, but silently changing power behavior would betray user control and battery expectations. The correct product behavior is an understandable switch with truthful scope.

**Rules.**

- The default is off. The setting is stored locally and restored when the host starts.
- Windows execution-state requests are made on one dedicated long-lived thread because they are thread-scoped; a transient Tauri command worker must not own the power state.
- The display is not forced on. The request uses `ES_SYSTEM_REQUIRED`, not a claim that the screen or machine can never power down.
- If applying the OS request or saving the setting fails, the machine must not be left in the opposite state from the durable setting; rollback is required where possible.
- Closing the window is still safe because the host continues in the tray. Quitting the app, shutdown, or sleep after the setting is disabled can still make every route unreachable.

---

## A-60 — Recursive folder copies are staged and links are not followed

**Decision.** Copying a folder first builds a hidden sibling staging folder, publishes the chosen target name only after the recursive copy succeeds, and removes the staging folder after a copy error. Symbolic links inside the source folder are refused rather than followed.

**Why.** A partial target folder can masquerade as a complete duplicate, which is a data-integrity failure. Following links can also copy bytes from outside the approved share without the user understanding that boundary was crossed.

**Rules.**

- The target name is still checked before copying and is never replaced. If the name appears during the copy, the operation fails and staging is removed.
- A process crash may leave a hidden `.docworkspace-copy-*` staging folder, but never a partial folder under the user's chosen copy name. The workspace scan ignores hidden names.
- Cleanup failure is not hidden as copy success. The original copy error remains the user-facing outcome.
- Links are not silently skipped or dereferenced. The user gets a truthful refusal and can copy the real item instead.
- This is same-share duplication safety, not a cross-filesystem transaction, incremental copy engine, or progress-reporting large-folder transfer.

---

## A-61 — Recursive folder statistics are physical, bounded and lower-bound truthful

**Decision.** Folder details may ask the Windows host for recursive file count, folder count and byte total without transferring document bytes. Hidden real files count because recursive move/copy operations include them even when browsing hides noise. Links count only as links and are never followed. Any bounded or inaccessible part makes the result explicitly partial.

**Why.** A real file manager needs folder properties, but a phone must not download a share merely to calculate them. At the same time, a partial recursive count that looks exact is worse than no count because users make cleanup and transfer decisions from it.

**Rules.**

- The host resolves the folder inside the approved share, walks metadata only, and never follows links. Permission, enumeration or metadata failures increase `not_counted_count` rather than being silently skipped.
- The walk is bounded by entry count and time so a huge or damaged tree cannot hold the API hostage. `complete=false` means file/folder/byte totals are lower bounds, not exact properties.
- A single-file share has no folder contents to count. Clients display counting failure plainly and may retry after a refresh; they must not cache a partial result as permanent folder metadata.
- Android refreshes open folder statistics after a detected PC index change or completed sync. Overlapping count responses are generation-guarded so an older answer cannot replace a newer one.

---

## A-62 — Folder-only changes reconcile exact scan-visible folder sets

**Decision.** The host scan keeps an exact set of scan-visible folder relative paths in `folder_entries`. When that set changes, the scan advances the same monotonic root epoch used by file freshness, even if no indexed file changed.

**Why.** Folders are listed live from disk rather than indexed as files. Without this reconciliation, a bare mkdir, rmdir or folder rename could leave a long-polling phone asleep while Browse and folder statistics were stale.

**Rules.**

- Folder reconciliation is exact set comparison, not a count or probabilistic aggregate. A no-change scan must not create a false freshness alarm.
- The tracked set follows the scan's existing noise boundary: hidden names, `node_modules` and `target` are outside the indexed workspace scan. Folder statistics may still count real hidden contents explicitly because recursive operations include them.
- One scan advances the epoch once for a folder-shape change; it is a freshness counter, not a folder revision or event history.
- Folder entries are reconciliation state only. They do not make folders independently addressable documents, do not follow links, and do not replace the live share-boundary checks used by Browse or writes.
- Filesystem watching remains a latency optimization and periodic scanning remains the correctness fallback; neither becomes proof that every folder-only change is delivered in realtime.

---

## A-63 — Recursive folder deletion moves whole trees into recovery

**Decision.** Deleting a folder moves the complete tree into recovery storage with a filesystem rename before it leaves the visible workspace. Recovery preserves empty folders, hidden files, unindexed files and links as links because the tree is moved rather than enumerated for deletion. Restore stages the complete tree beside its original name and publishes it only when complete.

**Why.** “Empty the folder first” is a dead end, while recursively deleting files one by one can destroy unindexed bytes and cannot be made recoverable as one folder. A same-filesystem rename is the only primitive here that changes custody without a copy-delete window in which new bytes could be stranded.

**Rules.**

- The delete intent is recorded before custody moves; the operation id is the recovery id, so a lost reply cannot create independent duplicate recovery trees. Shape metadata is counted best-effort after custody moves because walking a huge or partly unreadable tree must not delay or veto an otherwise atomic delete.
- Host recovery storage is preferred because it is outside the shared tree. If it is on another filesystem, the host may use a `.docworkspace-folder-recovery` sibling outside the approved share but on the same filesystem; on Windows that directory is hidden best-effort. A cross-filesystem copy-plus-delete fallback is never used. If neither atomic location is available, the delete is refused and the original folder remains in place.
- A present recovery tree is complete because only rename moves it. If something new occupies the original path during a retry, recovery must not remove it.
- Indexed descendant file rows are marked deliberately deleted best-effort after custody moves; scans remain the reconciliation fallback. They do not also appear as separate deleted-file choices; purging the folder copy must not make its contents look recoverable again merely because older independent edit snapshots exist. Metadata counts are recovery/display evidence, not a revision history or integrity proof.
- Restore refuses an occupied original location rather than replacing it. Interrupted restore staging is hidden; because custody moves are rename-only, a present staging tree is complete. Conflicting duplicate recovery/staging evidence stops the restore rather than being deleted or guessed away.
- Restoring a nested folder requires its original parent path to exist or be restored first. Permanent purge is a separate explicit action and removes only the recovery copy.
- This is crash-safe local recovery, not an off-device backup, a recycle-bin integration, or a promise that filesystem permissions can never prevent the move.

---

## A-64 — Remote readiness is actionable without mutating private-network configuration

**Decision.** The Windows remote-access checklist may offer explicit one-click actions to run DocWorkspace at sign-in and keep the PC awake because those are DocWorkspace-owned availability settings. It may open Tailscale's own Windows app for sign-in/connect, but it must not run bare `tailscale up` on the user's behalf because Tailscale flags are network configuration and can alter an existing setup.

**Why.** Away-from-home access fails most often because the PC is asleep, the workspace did not start, or the user cannot find the private-network app. Surfacing those dependencies beside the route is better than hiding them in Settings. At the same time, a file workspace must not silently rewrite VPN configuration or pretend opening Tailscale proves connectivity.

**Rules.**

- One-click availability actions are explicit user choices and must read back the operating-system state rather than trusting the click.
- Keep-awake is process-scoped and cannot wake a powered-off PC; sign-in autostart does not replace user power control.
- Opening Tailscale is only a navigation action. The pinned-route probe remains the proof boundary.
- Android's prior private-route proof is evidence, not a reason to hide the current missing transport step.

---

## A-65 — Offline mirror intent is scoped to the exact folder requested

**Decision.** Android mirror rows are identified by `(rootId, dirPath)`, not by share alone. A folder-scope download, pause, resume, stop or completion applies to that exact share-relative folder scope; the whole share remains a separate empty-path scope.

**Why.** The interface already offered the offline-copy action inside folders, but the database could hold only one row per share. Showing progress from another folder under the current folder's title would be false evidence, and treating a subfolder pass as proof about sibling files could mark healthy cache entries as removed.

**Rules.**

- Scope keys are normalized share-relative paths; root scope is the empty path. Path membership uses real `/` boundaries, never string-prefix guesses such as treating `Photos-archive` as inside `Photos`.
- Multiple folder scopes may coexist in one share. The download engine still runs one pass at a time in the process, but their durable intent and progress are independent.
- A scoped completion may reconcile removals only inside that scope. Whole-share completion remains the only pass that can reconcile the entire share.
- Upgrades must preserve existing mirror rows and their exact state through an explicit database migration; cached bytes and unsent work are never migration collateral.
- Overlapping scopes share the same verified file cache. Starting an overlapping scope is not a harmful duplicate byte transfer when the file is already current, but stopping one scope does not delete bytes or claim the other scope stopped.

---

## A-66 — Offline mirror intent is durable before it waits

**Decision.** Starting or resuming a mirror writes a durable `QUEUED` row before waiting for the single transfer gate or the PC. `QUEUED` means the user asked for the copy and Android should continue it automatically; `PAUSED` is reserved for an explicit user pause or a non-transient blocker such as storage or host refusal.

**Why.** A request that exists only in a coroutine can be lost if another mirror is running and the app closes before the first transfer finishes. Treating a crashed transfer as a user pause is also false: the person never chose to stop it.

**Rules.**

- The transfer gate still allows only one active pass in the process. Waiting work is represented in Room, not merely in memory.
- A row left `RUNNING` by process death is queued again when the mirror engine next owns the gate. Interrupted one-pass copies may continue once; finished one-pass copies must not turn into continuous mirroring. Continuous KEEP scopes still receive bounded catch-up batches after queued user intent.
- Pause, Stop and Forget are user decisions. Progress persistence and completion must never resurrect a row that was paused, cancelled or deleted while a file was in flight.
- If the PC is unreachable before the pass can plan, the row stays queued with truthful waiting wording so a later sync can continue it. Host refusals, storage exhaustion and other non-transient blockers remain visible paused states requiring action.
- Once started, transfer execution belongs to the application rather than the Browse sheet composition; closing or navigating away must not silently abandon it. A WorkManager watchdog and background sync may continue queued work, without claiming a realtime or foreground-service guarantee.
- The offline-copy sheet must open expanded enough that its primary action is visible; a durable engine is still a bad interface if the action is hidden below a compact bottom-sheet fold.

---

## A-67 — Android press targets are enforced at the shared interaction layer

**Decision.** The shared Android `pressable` interaction modifier applies Material's minimum interactive component size before attaching click handling.

**Why.** Small text actions and compact icon controls were individually easy to miss even when their labels were accessible. Fixing each screen separately would guarantee future regressions; row and card layouts already exceed the minimum, so the shared layer is the correct boundary.

**Rules.**

- A control may look compact, but its interactive bounds must not be compact merely because its text or icon is small.
- Do not bypass `pressable` with a raw clickable label unless the target is inherently large, such as the editor document surface.
- Increased target size must not be treated as permission to crowd controls; dense toolbars still need visual spacing, truncation rules and enlarged-text verification.

---

## A-68 — Large Android inventories must be lazy and shared-evidence based

**Decision.** Screens that can show every locally cached document must use batched state evidence, one shared filesystem evidence pass, lazy row composition, and deduplicated reload triggers.

**Why.** The Offline screen previously combined thousands of per-document Room round trips, repeated recursive storage walks, duplicate file stat calls, eager composition of every row and a duplicate initial reload. With a 12,376-copy emulator library this did not merely feel slow; Android raised an application-not-responding dialog.

**Rules.**

- Never call a per-document repository state/query method in a loop for a large inventory. Add a batch API or pass already loaded evidence explicitly.
- Never compose every row of an unbounded inventory inside one lazy item. Rows themselves must be lazy items with stable keys/content types.
- Storage accounting and integrity checks for the same bytes must share one filesystem pass. Presence of a zero-byte file is still evidence and must not be confused with absence.
- A screen's initial load and “reload after sync” effect must not both perform the same expensive scan for the same already-known sync timestamp.
- Performance claims for these screens need before/after runtime evidence on a large library, not merely a small fixture.

---

## A-69 — Local continuation must not wait for network evidence

**Decision.** Android startup and Home must render local continuation evidence—cached shares, recent verified copies and their states—before waiting for live PC routes. Live folder evidence may replace cached share evidence when it arrives, but it must not delay local recovery/continuation.

**Rules.**

- Do not order a fast local read after a network call merely because both feed one screen.
- Preserve truthful freshness wording: cached shares are shown as the last confirmed list until live roots arrive.
- Overlapping reloads need generation protection so an older slow network answer cannot overwrite newer evidence.
- Small continuation lists should use bounded SQL windows. If rows are filtered as missing/deleted, expand the window deterministically until enough rows are found or the cache is exhausted; never decode the whole cache in the common case.

---

## A-70 — Inventory row actions must be compact but explicit

**Decision.** Dense Android inventory rows place their secondary action inline with the row instead of adding a second full-width action row. The visible label must still describe the real consequence; accessibility text may be more specific, never less truthful.

**Rules.**

- Do not double the height of every inventory row merely to expose an occasional secondary action.
- Do not use a bare ambiguous label such as **Remove** for an action that does not delete the original PC file. Use explicit wording such as **Remove protection**, **Keep offline**, **Download again** or **Review**.
- A nested row action must consume its own click and must not open the document underneath it.
- Large-text layouts may become taller; they must not hide or clip the action.

---

## A-71 — Large-text adaptation belongs in layout before type compression

**Decision.** Android content layouts must first adapt to very large text by wrapping, stacking or prioritizing the important end of horizontally scarce content. Only compact navigation chrome whose one-word labels cannot wrap may cap effective caption scale, and that cap must still leave the text enlarged rather than reset it.

**Rules.**

- Do not let 200% text clip navigation labels, turn primary buttons into vertical fragments, or hide consequence-bearing actions.
- Rows may become taller at large text; moving an action below the metadata is correct when an inline action would consume the filename.
- Breadcrumbs and other horizontal location evidence must prioritize the current/end segment when space overflows; do not leave only its first letters visible.
- Compact bottom/rail captions may use the shared capped-scale compensation. Content, buttons and ordinary metadata must not use that escape hatch merely to preserve a small layout.

---

## A-72 — Unknown extensions may be proven text only from verified bytes

**Decision.** A file extension is a capability hint, not the truth about its bytes. When Android opens an unknown/binary-labelled file small enough for the native editor, it may first read the already verified local copy and use strict UTF-8/control-character evidence to open it as text. Anything malformed, control-bearing, too large or uncertain remains an opaque binary.

**Rules.**

- Never lossy-decode binary bytes merely because a person wants to edit them.
- Detection happens after the verified local copy exists; the file listing does not download every unknown file just to classify it.
- A successful detection may open the native text editor with the share's real edit permission; it does not mutate bytes or change host metadata by itself.
- UTF-16, malformed UTF-8 and control-bearing binary content remain external-edit formats. That is a truthful limitation, not a failed parse hidden from the person.

---

## A-73 — Credential repair must not destroy or redirect offline work

**Decision.** Android may re-pair a revoked credential only with the same host id and the same pinned certificate already associated with its preserved cache, drafts, routes and conflicts. The pairing row is replaced atomically; it is never cleared first. A different workspace or changed certificate is refused instead of silently inheriting local work.

**Why.** Access refusal previously pushed the person toward unpairing, which deliberately deleted offline documents, drafts and copies. That made a recoverable credential problem destructive and could strand unsent work. At the same time, preserving bytes must not weaken identity: a scan of another PC or a changed certificate is not proof that old local work now belongs to that endpoint.

**Rules.**

- Validate the unauthenticated health identity before spending the one-time pairing code; a wrong PC or changed certificate must not consume a valid code.
- Re-pairing may replace only the device credential for the same pinned workspace. It must not wipe cache entries, drafts, outbox rows, conflicts, saved routes or manual route evidence.
- Manual routes, hidden routes and interface metadata survive credential repair; fresh PC-reported routes merge into them without resurrecting hidden routes.
- A different host id is not a repair. A changed certificate is a new trust decision and must not be silently trusted merely because the host id matches.

---

## A-74 — Certificate renewal requires exact, explicit user trust

**Decision.** A same-host certificate change may preserve Android offline work only after the person explicitly approves that exact `(host id, old fingerprint, new fingerprint)` transition in the pairing-recovery flow. Approval never generalizes to another fingerprint, never applies to a different host id, and is checked before the one-time pairing code is spent.

**Why.** Reinstalling or resetting the PC app can legitimately replace its certificate. Refusing that forever would push people toward destructive unpairing; silently accepting it would let a network impersonator inherit preserved offline work. The safe boundary is an explicit, exact trust decision tied to the fingerprint shown by the PC.

**Rules.**

- The first mismatch remains a refusal, not a warning that retries can bypass accidentally.
- The confirmation must show the new and previously trusted fingerprint evidence and tell the person to compare the PC's own pairing screen.
- Approval is bound to the exact old/new fingerprint pair. Editing the fingerprint or contacting another workspace requires a new decision.
- A successful renewal still updates the host row atomically and preserves cache entries, drafts, outbox rows, conflicts and routes exactly as same-certificate credential repair does.

---

## A-75 — Folder page continuations use bounded snapshots

**Decision.** The first page of a paginated `/v1/tree` folder read scans the live directory and stores a bounded in-memory snapshot. Cursor continuations reuse that snapshot for up to five minutes; starting the folder again or using the legacy unpaginated API always reads live again. Snapshots are shared through `Arc`, bounded by folder count and total entries, keyed by share/path/edit capability, and never used for authorization or writes.

**Why.** Android requests large folders in pages. Re-scanning, re-querying and re-sorting the whole directory for every cursor page multiplied host cost by the page count and also allowed rows to shift underneath an in-progress walk. A snapshot is the correct meaning of a cursor continuation; freshness belongs to starting the folder again.

**Rules.**

- A cache hit is snapshot-consistent, not live. A file created or deleted after the first page may appear or remain missing within that in-progress walk; if the snapshot expired or was replaced, the stable sort-key cursor still prevents numeric-position skipping or repeats. A fresh first page must reflect the live directory.
- Snapshot reuse must never weaken access checks, path validation, write permission enforcement or content integrity. Those checks still happen on every request/operation.
- Snapshots must remain bounded and expire quickly. Do not turn them into a persistent directory cache or a replacement for the scanner/index.
- Any change that makes cursor ordering unstable invalidates the snapshot model and must be redesigned rather than hidden by client retries.

---

## A-76 — Folder continuation snapshots live long enough for lazy scrolling

**Decision.** A bounded `/v1/tree` continuation snapshot may live for five minutes, not merely for one rapid burst of automatic pagination.

**Why.** Android now fetches later folder pages only as the person approaches them. A slow reader can legitimately take minutes to reach the next page; expiring after 30 seconds would make ordinary lazy scrolling pay the full directory scan again. The memory bound does not grow with time because snapshot count and total entries remain capped, and a fresh first page or detected workspace change still replaces the evidence.

**Rules.**

- Five minutes is a continuation horizon, not a freshness claim. Starting a folder, pull-to-refresh or a detected workspace change must read live again.
- The total-entry and folder-count bounds still apply regardless of lifetime.

---

## A-77 — Android folder pages load lazily unless completeness is required

**Decision.** Ordinary Android folder browsing in the host's Name order loads the first page, then fetches another page only as the person approaches the loaded end. Typing a folder filter, choosing a type filter or choosing Recent/Size ordering explicitly loads the remaining pages because those client-side views cannot be truthful from partial evidence; active whole-share search does not, because it already uses its own complete inventory or indexed-search evidence. A refresh of an already deep listing restores the number of loaded pages before becoming lazy again.

**Why.** The product vision requires the authorized filesystem to be browsable without unnecessary download. Eagerly walking every page made pagination only a first-paint optimization: large folders still cost the whole scan, every round trip and all row state work even when the person never scrolled. Lazy continuation matches how people browse, while the completeness rule preserves honest filtering, sorting, counts and empty states.

**Rules.**

- Never silently present partial rows as a complete folder. Partial counts must say how much is shown; empty states and client-owned ordering wait for completeness.
- Name-order continuation must follow the host cursor order exactly; do not reorder a partial list in a way that can jump later.
- Pull-to-refresh and live change refreshes may restore already-loaded depth, because those pages were already needed by the person, but they must not eagerly fetch pages that were never reached.
- Selection labels must remain explicit: partial completeness is “Select visible”, never “Select all”.
- A continuation failure must preserve the rows already loaded and offer retry; it must not blank a useful partial folder merely because a later page failed.

---

## A-78 — Image thumbnails and viewer previews are derived data, never document bytes

**Decision.** The Windows host may render bounded JPEG image previews for approved image files so Windows and Android can scan mixed folders visually, and Android can look at an image full-screen, without downloading originals merely to paint or inspect them. A thumbnail or viewer preview is derived presentation evidence only: it is revision-scoped, hash-checked against the indexed source before rendering, and never treated as the document's authoritative bytes.

**Why.** The filesystem vision requires browsing without unnecessary download. Fetching every multi-megabyte image just to show a row would make visual browsing expensive, while downloading thumbnails blindly would weaken the product's byte-truth discipline. Host-side rendering is the correct split because the PC already owns the source file and can prove it still matches the index before decoding it.

**Rules.**

- Only image formats the host actually decodes may produce a preview; unsupported, corrupt or over-limit files fall back to the normal type icon without pretending a preview exists.
- Source bytes, pixel dimensions, output edge and concurrent decode work must remain bounded. Rows use the small thumbnail edge; a single-image viewer may use a larger bounded edge on the local interface or a paired device. Preview rendering must never become an unbounded memory or CPU surface for a paired device or the local interface.
- The source file is hash-checked against the workspace index before decoding. A mismatch is external-modification evidence, not a thumbnail.
- Android preview cache keys include file id, revision and output edge; host rendering cache keys are defined in A-81. A preview may be cached because it is derived, but opening externally, editing, sharing and integrity verification still use the original document path. A derived preview shown in a viewer must be labelled as a PC preview rather than a cached copy of the document.
- A viewer may paint an already materialized smaller revision-scoped preview while the larger edge is prepared, but it must say when detail is still being prepared and must never treat that quick derivative as original bytes.
- Transparency is flattened deliberately onto the workspace paper color before JPEG encoding; transparent pixels must not become black or imply content the source did not have. EXIF orientation is applied before resizing so a preview does not present a rotated version of the source.
- A verified offline copy may paint its own sampled preview when the PC is unreachable. That local preview is still presentation only and does not relax the original copy's byte verification.

---

## A-79 — HTTP/2 is a transport optimization with HTTP/1.1 always available

**Decision.** The pinned host HTTPS listener offers `h2` before `http/1.1` through ALPN. Clients that negotiate HTTP/2 may multiplex concurrent API requests over one pinned TLS connection; clients that do not, including diagnostic tools and older TLS stacks, continue using HTTP/1.1 against the same API.

**Why.** Phone browsing naturally overlaps metadata, freshness, thumbnails and downloads. On remote routes, separate TCP/TLS handshakes are expensive, while forcing every client onto a new HTTP version would be an unnecessary compatibility break. ALPN is the correct boundary because it negotiates capability before application bytes without changing identity, authorization or document semantics.

**Rules.**

- HTTP/2 must never become an authentication or identity mechanism. Certificate pinning, host id and bearer-device authorization stay unchanged on either transport.
- HTTP/1.1 fallback is part of the contract, not a temporary migration path. Do not remove it merely because Android prefers HTTP/2.
- Endpoint meaning, status codes, revision rules, byte integrity and operation idempotence must be transport-independent. A client must not need HTTP/2-specific behavior for correctness.
- Multiplexing is only a latency/connection-efficiency optimization. It must not bypass existing per-endpoint size, concurrency, timeout or decode bounds.

---

## A-80 — The brand mark is the split-D workspace mark, not a document clipart

**Decision.** DocWorkspace's product mark is a single D made from two separated parts: a paper-white vertical sheet/handset on the left and a slate workspace arc on the right, on ink. Android, Windows, installer artwork and in-app lockups must derive from the same vector geometry. Android startup must not add a brand-centric interstitial after the platform launch surface; while pairing state is still unknown it shows a shell-shaped loading skeleton instead.

**Why.** A plain document icon read as generic file-manager clipart and did not carry the product's two-device workspace idea. The split-D form is simple enough to survive launcher masks and 16 px use while its separation carries the meaning of two devices forming one workspace. A splash-like branded pause also conflicts with the product goal that the interface feel immediate and useful.

**Rules.**

- Do not reintroduce unrelated amber folds, gradients, stock document icons or one-off platform marks. If the mark evolves, change the shared generator and regenerate every platform asset together.
- The mark must remain legible as a silhouette at 16 px and under Android adaptive circular masks; fine lines, text and photographic texture do not belong in it.
- Android's unavoidable platform launch surface is not a product splash screen. Do not add a second branded waiting screen; use product-shaped loading skeletons that preserve the shell layout when data is genuinely unknown.

---

## A-81 — Host image derivatives are keyed by exact source bytes and die with live sources

**Decision.** The Windows host may persist bounded JPEG derivatives in its application data directory, keyed by renderer version, exact BLAKE3 source hash and output edge. Writes use unique staging plus atomic promotion, the cache is bounded at 96 MiB with FIFO eviction, and entries whose hashes are no longer live in any approved share are pruned after scans that observe changes or removals, and when roots are removed.

**Why.** Large image decoding is expensive and the same file is naturally shown as a row thumbnail, details preview and full viewer preview. Re-rendering it on every paint makes both the Windows interface and paired Android devices feel slow. Exact source bytes, not path/name/revision alone, are the correct cache identity because the derivative depends on those bytes; when identical bytes return, the identical derivative is still truthful. Live-source pruning prevents a hidden cache lifetime for image bytes after the user deletes the source.

**Rules.**

- A cache lookup must never replace the live-source hash check. Production rendering still reads the current source bytes, hashes them, and only then may use a derivative stored under that exact hash.
- Cache hits must be validated as bounded JPEG dimensions; corrupt cache entries are deleted and rendered again rather than becoming user-facing failures.
- Renderer-versioned keys are mandatory when visual output changes materially. Do not silently reuse bytes produced by a different orientation, alpha, resizing or encoding pipeline.
- Cache pruning and eviction failures are non-fatal to scanning or preview rendering, but the cache must never be allowed to grow without a bound.
- Cached derivatives remain presentation data only. They must not be used for editing, export, external handoff or integrity evidence.

---

## A-82 — Mirror progress rows describe the plan actually being run

**Decision.** Before an offline-mirror pass checks storage or transfers its first file, its durable progress row is primed from the fresh plan for that pass: total scope, already-present count, total bytes, already-present/partial bytes, and truncation evidence. User-facing progress then speaks about what remains to copy, while the bar continues to measure progress toward the complete offline scope.

**Why.** A resumed or background pass can start from a row written for an older listing. If storage stops that pass before the first file, the stale row can otherwise claim that copying is finished while simultaneously saying more space is needed. Priming before the first failure point keeps even an interrupted pass truthful.

**Rules.**

- Never let a pause, cancellation or process interruption resurrect an older running row over the user's decision.
- “Remaining” file and byte copy must be derived from the current plan-backed progress row, not from the total scope alone; files already verified on the phone are not “being brought” again.
- The progress bar may measure the complete target scope, but copy beside it must make clear whether bytes/files are remaining or already present.

---

## A-83 — Sync state and offline availability are separate facts

**Decision.** `DocState` remains the edit/sync outcome machine. Offline availability is queried alongside it as separate pinned-copy evidence (`StateSnapshot.offlinePrepared`) rather than inferred from `DocState.OFFLINE_PREPARED` alone. A file can be reconciled with the PC and protected offline at the same time; neither fact erases the other.

**Why.** Mirror downloads are verified host bytes and therefore can carry acknowledged sync evidence. If availability is inferred only from the single state enum, acknowledgement masks `OFFLINE_PREPARED` and a file that is actually protected on the phone still shows “keep offline”. Treating the facts independently avoids that false action without weakening the rule that only reconciled edits may claim the PC has local bytes.

**Rules.**

- Never reorder the state machine so offline protection hides an unsent edit, conflict, unknown outcome or failure.
- Never use `RECONCILED_WITH_HOST` as evidence that a file is not available offline; reconciliation is about edit provenance, not protected storage.
- Browse availability actions, offline filters and spoken row descriptions must use pinned-plus-complete-file evidence. Sync pills and editor state continue using `DocState`.
- Presence evidence may be supplied by an integrity scan so batch screens do not stat the same files twice, but missing or incomplete bytes must not be presented as protected offline copies.
---

## A-84 — Manual route proof does not seize the current network preference

**Decision.** Adding or revalidating a private-network route may move it to the first fallback slot, but proof alone must not displace the route already serving the current network. When Android sees no VPN transport, overlay-looking routes are ordered behind non-private routes while remaining present as fallbacks; when VPN transport appears, private routes may lead as an optimization.

**Why.** A Tailscale or WireGuard address can be verified while the phone is still beside the PC. Treating that proof as a reason to make the overlay primary would make ordinary local use depend on the wrong transport and could persist after the VPN disconnects. Ordering is a performance preference only: identity remains the pinned certificate, and no route is dropped because of the hint.

**Rules.**

- Never erase or duplicate routes while applying network-context ordering.
- Never let manual route verification overwrite the last-working/base route by itself.
- Network-context ordering may reorder transport preference, but probes and use still accept a route only through the pinned certificate and workspace identity. Parallel read-only probes give earlier routes a short preference grace so equivalent answers do not flap the primary route; a genuinely dead or slow route must not use that grace to hide a fast fallback.
---

## A-85 — Startup recovery must not hold the first usable shell hostage

**Decision.** Reading the paired-host row, rendering the correct shell and loading local continuation evidence start immediately at Android startup. Crash recovery, orphan cleanup and other filesystem repairs run beside that first usable frame, never before it.

**Why.** The host row is tiny compared with recovery work, but it decides whether the phone shows onboarding, pairing or the workspace. Letting cleanup run first turns rare repair work into a cold-start tax on every launch and makes the product feel slower without protecting any additional bytes.

**Rules.**

- Never let opportunistic cleanup delay host/workspace restoration, local continuation rendering or the first connection probe.
- Recovery still runs durably at startup; prioritizing the shell must not skip or weaken orphan-draft, import-payload or external-edit cleanup.
- Filesystem scans collected on the main scope must explicitly move their work off the collector thread.
---

## A-86 — Android release shrinking is allowed only with artifact-level proof

**Decision.** Android release builds use R8 shrinking plus resource shrinking. Wire DTOs remain explicitly kept because Gson constructs them reflectively. Every change that alters keep rules, reflective serialization or release packaging must be proven on the exact signed release artifact, not inferred from debug behavior.

**Why.** A bad keep rule is a release-only data-path failure: pairing, browsing or editing can pass every debug test and still fail for a user. The exact artifact is small enough to install and exercise, so runtime proof is cheaper than a mistaken production outage.

**Rules.**

- Never judge a release-shrinking change by unit tests or a debug install alone.
- At minimum the exact signed artifact must launch, connect through pinned authentication, browse host rows, edit and sync a file, and open the media paths affected by the change.
- Keep rules must name the smallest necessary surface. Do not keep the whole application merely to make shrinking easy.
---

## A-87 — Offline byte verification is explicit, and verified checksums must be durable

**Decision.** Android must preserve the SHA-256 produced while a download is verified. The Offline surface may use cheap size/type evidence for ordinary rendering, but same-size byte corruption is detected only through an explicit user-initiated byte verification pass; such a pass must run off the main thread, be cancellable and mark affected rows as needing repair.

**Why.** Hashing an entire offline library on every screen load can read gigabytes and burn battery, yet size alone cannot prove that bytes are unchanged. Making the deep scan explicit keeps normal browsing fast without pretending that inexpensive metadata is cryptographic evidence.

**Rules.**

- Every verified download path — single file, sync refresh, batched mirror and large ranged mirror — must persist the verified SHA-256 beside the cache row.
- Never silently discard a hash-mismatch result when an ordinary metadata refresh runs.
- A successful download-again repair clears that row's prior deep-damage evidence only after replacement bytes are verified and committed.
- Legacy rows without a SHA-256 must be reported as unproven, never treated as byte-verified.
---

## A-88 — Backup assurance may travel to Android, but backup control stays asynchronous and sanitized

**Decision.** A paired Android device may read host-wide automatic-backup state, ask the PC to start an already-configured backup, and pause or resume future automatic backups. The PC never holds the request open for the copy, never exposes absolute backup paths, and never treats a started job as a completed backup. Android shows only the current truthful state and refreshes it until running becomes success or failure.

**Why.** Backup protection is part of the connected workspace, but copying a workspace can take minutes. A synchronous remote action would look frozen or falsely imply completion, while host paths and raw filesystem errors are not useful phone-facing data.

**Rules.**

- Backup-start and backup-setting requests must come from a device allowed to edit at least one active share; backup-start requests must preflight configuration before claiming the single backup runner.
- Scheduler and phone-requested backups share the same atomic runner claim.
- Backup status responses expose folder/backup names, counts, timestamps and redacted failure reasons, never absolute host paths.
- Android must distinguish running, verified success, paused, unconfigured and failed states; a started backup is not a verified backup, and an older verified backup must not hide the fact that future backups are paused.
- FTS5 integrity validation must run on a disposable writable copy; the backup artifact itself must never gain verifier writes or WAL/SHM sidecars.
---

## A-89 — Previews and streams are presentation data; only verified bytes are the document

**Decision.** Reading a document and owning its bytes are separate concerns. The app may present a document through presentation data — host-extracted text, derived image previews, or media streamed over the pinned connection — but nothing presented is ever treated as the document itself. Only a hash-verified copy of the original bytes may be opened externally, edited, pinned, exported or written back.

**Why.** Waiting for a whole verified download before showing anything makes large documents and media unusable on slow links, which defeats working with the PC's files from anywhere. At the same time, silently treating previews as the document would corrupt the trust model: a truncated text extraction must never be edited and saved back over the original.

**Rules.**

- Every presentation surface must be honestly labeled: `PC preview` for host-extracted text, `Smaller PC preview` for a low-detail image derivative, `streaming from PC` for media playback, versus `cached copy` or `protected offline` for verified local bytes.
- A presentation surface must never be the source of an edit, export, external open or pin. Those actions always go through the verified-bytes path.
- When verified bytes arrive where presentation data was showing (progressive PDF), the swap is a quality upgrade, not a state trick: provenance changes with it.
- Office formats render in-app as extracted text — layout is faithfully neither promised nor implied; the original application remains the layout-true surface.
- Streaming never populates the verified cache. A file that only ever streamed has no offline availability, and the interface must not imply otherwise.
- Unsupported formats render nothing at all: no binary noise, no blank space — an explicit surface names the situation and offers the external handoff with the verified copy.

## A-90 — Extraction structure is a line-based contract; the text never changes shape for presentation

**Decision.** Extraction may record document structure alongside the plain text, but only as parallel metadata keyed by line position. Word headings travel as `line:level` marks in the unindexed `structure` column of the FTS table; slides, sheets, speaker notes and comments open with the section marker line (control byte 0x01 + caption) inside the text itself. The extracted text — the search corpus — never embeds styling, and no renderer may mutate it for presentation beyond inserting empty spacing lines.

**Why.** Both platforms render extraction independently, the phone extracts pinned copies offline with no host involved, and search indexes the same text. A single line-based contract keeps the three implementations honest without a schema per format: any line-oriented reader can apply it, degrade to flat reading when marks are absent, and never disagree with the index about what the text says.

**Rules.**

- Structure marks are presentation metadata: `line:level` pairs, levels 1–3, lines counted in the untrimmed extraction including soft line breaks.
- The section marker is control byte 0x01 followed by the caption; renderers must treat everything up to the next marker or end of text as one section, and must not require tabular content to honor sections.
- Renderers degrade gracefully: no marks or no markers means the flat reading, never an error, never hidden text.
- The offline phone extractor and the host extractor must produce interchangeable output for the same bytes; a divergence is a bug in whichever side disagrees with the document.
- Extractor-version bumps re-extract exactly once; the structure column is rebuilt with the FTS table because FTS5 cannot be altered.
---

## A-91 — The offline text index is search evidence, never document truth

**Decision.** Android keeps a phone-local FTS table (`offline_text_fts`) over the extracted text of copies present in the cache, so content search works while the PC is away. A row in that table is evidence for search only — never a statement about the document — and a copy with no extractable text gets an empty-content row as a tombstone meaning "indexed, nothing found".

**Why.** Content search offline must answer from what the phone holds; re-deriving it per query would scan every copy every time. The tombstone matters because without it a copy that yields no text (images, binaries) would be re-attempted on every sync pass forever — a permanent tax that never converges. And because the index is derived data, it may be dropped, rebuilt or lag behind reality at any time: the interface must never treat a missing row as "no text" or a snippet as the document.

**Rules.**

- Index rows are written only for copies present in the verified cache, and are deleted with the copy — eviction, unpair and the sync-pass prune all remove them.
- A missing row means "not indexed yet", never "no extractable text".
- Indexed content is bounded (200k characters); search cannot see beyond the bound and the interface must not imply it can.
- Snippets shown in results are presentation of the evidence, collapsed to one flowing line; they are never a reading surface.
- Query terms are stripped to letters and digits and lowercased before reaching FTS: nothing the user types can become a query operator.
---

## A-92 — Binary deltas are a transport optimization, never correctness

**Decision.** When the phone already holds a verified copy, re-downloads may use a fixed-block delta exchange (`POST /v1/file/:id/delta`): the phone sends one CRC-32 per 64 KiB block of its copy, and the host answers with only the positionally-differing blocks. Correctness is never the checksums — it is the SHA-256 of the reconstruction, verified byte-for-byte before anything is promoted, with a silent fall back to the whole download on any mismatch.

**Why.** Pinned copies follow upstream revisions, and large binaries mostly change in small ways; sending whole files again wastes the metered or distant link this product exists for. Rolling-checksum rsync was rejected deliberately: positional fixed blocks are simple enough to implement identically in Rust and Kotlin with no shared library, and the cost of the simplification is bounded and honest — an insertion near the start shifts later blocks into mismatch, the host measures that the delta is not cheaper, answers "full", and the transfer costs exactly what it did before.

**Rules.**

- The CRC-32 is the IEEE polynomial exactly as Java's `java.util.zip.CRC32` computes it; both sides pin reference vectors in tests because a divergence means no block ever matches.
- Deltas apply only to files between 256 KiB and 512 MiB; outside that range the ordinary path is cheaper or the checksum list too large.
- A copy op is positional only — the output block at index N may only copy the client block at index N; anything else is refused.
- Every delta path must keep the whole-download path as the silent fallback; a delta failure must never surface to the user as an error.
- Verified bytes remain the only document truth: the reconstruction is proven before promotion exactly like a full download (A-89).

## A-93: Remote access uses an untrusted byte-splice relay, never TLS-terminating

Date: 2026-12-19

The phone reaches the PC across networks through a relay that splices raw
bytes between the two sockets and understands nothing. The pinned TLS session
runs end-to-end through the tunnel exactly as it does on the LAN, so the relay
operator — or anyone who compromises the relay — sees ciphertext, timing and
volume, and cannot mint a session, because the device credential is checked
inside the tunnel. Hole-punching was deferred: symmetric and carrier-grade NAT
(the phone's usual case) need a relay regardless, and a direct route can be
added later as a preference without changing the security model, because every
route already pins the same identity. The protocol is plain TCP with a one-line
handshake; the host id is the only capability the relay ever sees.

## A-98 — The workspace is the home (December 2026)

The transformation directive's core structural decision, judged against the
shipping product (evidence: `/home/ubuntu/xform-evidence-home-before.png`):

**What was wrong.** The app opened onto a sync-admin dashboard: the hero
content was a sync-status sentence, documents appeared as identical generic
tiles split across three competing organizational schemes (Continue / From
your PC / Workspace), and the actual workspace — the reason the app exists —
sat behind a second tap while half the screen stayed empty. That is a
console for managing synchronization, not a window into your computer.

**The product model.** Opening the app means looking into your PC. The
workspace files ARE the home. Everything else is ambient or event-driven:

- Landing destination is the workspace browser itself.
- The computer's presence (name, connection state) is slim ambient header
  chrome — felt everywhere, centered nowhere.
- Continue-reading and PC-recent activity survive as a compact strip at the
  top of the workspace root, subordinate to the files, gone when irrelevant.
- Conflicts and attention items are event-driven banners at the workspace
  surface, not a permanent tab. A permanent Review tab claims there is
  always something to review; there usually is not.
- Offline remains a peer destination (what you hold without the PC).
- The Home tab dissolves entirely; its honest pieces migrate as above.

**Implementation order.**
1. Workspace-first shell: landing = browse; presence header; Home dissolved;
   recents strip integrated at workspace root.
2. Review tab dissolved into event-driven surfacing.
3. Visual depth: document tiles that show their content (text snippets for
   text files, real thumbnails for media), not identical generic glyphs.
4. Windows shell receives the same product-model treatment: presence and
   craft, not a server console.
