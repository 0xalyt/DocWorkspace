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
