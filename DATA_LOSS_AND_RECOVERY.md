# DATA_LOSS_AND_RECOVERY.md

**Project:** Offline-First Windows–Android Document Workspace  
**Phase:** 0.3 - Final Architecture Correction and Final Safety Gate  
**Status:** CRITICAL SPECIFICATION  
**Last Updated:** 2026-10-27  

This document addresses the crash-consistency problem. **Zero data loss under every conceivable hardware failure cannot be guaranteed** - we design for strong recoverability.


---


## 1. The Filesystem/SQLite Atomicity Problem

No single atomic transaction spans filesystem and SQLite. We use explicit crash-recoverable protocol:
- Durable intent persistence BEFORE changes
- Preserve original content until terminal result known
- Write-ahead logging
- Atomic file replacement with backup
- Idempotency ledger
- Recovery reconciliation at every boundary


---


## 2. Host Transaction Protocol (Preserve-Until-Terminal)

### Phase 1: Intent (DURABLE BEFORE CHANGE)
1. Receive OpPush, validate auth/authorization/path/rev
2. Write INTENT to `op_ledger` (SQLite): `op_id, file_id, base_rev, state=INTENT_RECEIVED, intent_json, created_at` - COMMIT
3. fsync if possible / ensure durable

### Phase 2: Prepare & Preserve
4. State -> `VALIDATING`/`PREPARING`, update ledger - COMMIT
5. Read current file, validate base_rev and current content hash
6. **PRESERVE ORIGINAL**: Copy original to backup location `.<filename>.<op_id>.bak` (same volume). Verify backup written.
7. Generate temp file in same volume: `.<filename>.<op_id>.tmp`

### Phase 3: Write & Validate
8. Write new content to temp file
9. **Flush file handle**: `FlushFileBuffers` on temp handle
10. Compute hash of temp file, validate
11. State -> `APPLYING` - COMMIT

### Phase 4: Replace
12. Ensure target handles closed
13. **Atomic replace**: `ReplaceFileW` (preferred) or `MoveFileExW`. Must be same volume.
14. **Flush directory**: Flush parent directory handle
15. Verify replacement against expected hash
16. If replacement fails, **RESTORE FROM BACKUP** if possible

### Phase 5: Commit Coherently
17. Update revision index
18. Write to `applied_ops`: `op_id, file_id, new_rev, new_hash, status=APPLIED, applied_at` - COMMIT
19. Update `op_ledger` state to `COMMITTED` - COMMIT
20. State -> `ACK_SENT`, send OpAck APPLIED

**CRITICAL:** Original preserved until step 18-19 complete successfully. Do not delete backup/temp until transaction resolved. Cleanup only after terminal state known.


---


## 3. Windows Durability (Corrected)

### API Behavior (Microsoft docs aligned)
| API | Behavior | Notes |
|-----|----------|-------|
| `FlushFileBuffers` | Flushes buffers for specified file handle to disk | Only affects that handle. Does **NOT** guarantee directory entry durability by itself. |
| `ReplaceFileW` | Replaces one file with another on same volume | Atomic replace where supported. Can use backup file. Returns error codes on failure. |
| `MoveFileExW` | Moves/renames files | `MOVEFILE_REPLACE_EXISTING`, `MOVEFILE_WRITE_THROUGH` flags exist but no absolute guarantee across all storage. Must be same volume. |

### Requirements
- **Same volume required** - no cross-volume atomic replace
- **Flush temp file handle** with `FlushFileBuffers`
- **Flush directory handle** separately (directory flush is NOT automatic from file flush)
- **Retain backup** until terminal result known
- **Handle errors**: sharing violations, access denied, disk full, antivirus locks
- **ACL/metadata**: consider permissions; replacement may affect them
- **No POSIX equivalence assumed**

### Limitations (Explicit)
- No universal hardware durability (power loss, battery-less write cache)
- NTFS better than exFAT in some cases
- Antivirus can interfere
- Recommend independent backups


---


## 4. Crash Recovery at Every Boundary

| Crash Point | State | Recovery | Action |
|-------------|-------|---------|--------|
| Before intent | None | None | Retry (idempotent) |
| After intent, before prepare | INTENT_RECEIVED in ledger | Validate base_rev vs current file | Resume or CONFLICT |
| During prepare | PREPARING, backup may exist | Check backup/temp integrity | Resume if possible else restore/CONFLICT |
| During apply/write | APPLYING, backup exists | Verify temp, check base_rev unchanged | Resume or restore from backup to previous state if safe |
| After replace, before rev update | File replaced, backup exists, ledger APPLYING | **Verify new file hash matches intent**. If matches -> complete commit. If cannot verify -> UNKNOWN_RECOVERY, do NOT delete backup/original | Must not guess |
| After rev update, before applied_ops | Index updated | Complete applied_ops write if file state matches | Recover to APPLIED |
| After applied_ops, before ACK | COMMITTED in ledger | OpQuery returns APPLIED | Reconcile client |

**If recovery cannot prove which version should be active:** Enter UNKNOWN_RECOVERY, preserve ALL versions (original backup, temp if exists, current file), do NOT delete anything, require manual reconciliation. Never guess.


---


## 5. External Edits

### Detection
- FS watcher (ReadDirectoryChangesW) with delay handling
- On operation start, record current file state (hash/mtime/size/rev)
- Before replacement, **re-validate against actual filesystem**
- If changed: check if external change supersedes base_rev

### Protection
- Serialize access or use appropriate sharing
- If target held open with incompatible sharing -> handle gracefully (retry/backoff)
- Watcher overflow -> full reconciliation
- **Never silently overwrite external edit that supersedes phone's base revision** -> treat as CONFLICT

### Tests
- External change between validation and replacement
- Target held open with incompatible permissions
- Delayed watcher notification
- Watcher overflow followed by reconciliation


---


## 6. OpQuery Recovery
As per PROTOCOL_SPEC.md - handle APPLIED/IN_PROGRESS/NOT_FOUND/UNKNOWN_RECOVERY correctly.


---


**Remember:** Strong recoverability, not zero data loss guarantee.
