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
