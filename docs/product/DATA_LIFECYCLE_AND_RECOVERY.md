# DocWorkspace — Data Lifecycle, Version History and Recovery

**Date:** 4 December 2026
**Status:** Part A and C describe code that exists and is tested on the host. Part B (backup) does not exist and is a design with an explicit gap list. Part D is a matrix of what exists. Part E is an inventory.

This document is written so that nothing here has to be taken on trust: every claim names the code that enforces it, and every absence is called an absence.

---

## Where the data actually lives

| Data | Location | Survives |
|---|---|---|
| Your documents | the shared folders you approved, wherever they already were | everything — DocWorkspace never owns them |
| Index and ledger | `%APPDATA%\docworkspace\workspace.db` (SQLite, WAL, `synchronous=FULL`) | restarts |
| Version snapshots | `%APPDATA%\docworkspace\backups\<file_id>\<rev>-<ms>.bak` | restarts, and until pruned |
| Phone cache and drafts | Android app storage (`cache`, Room database) | restarts, app updates; not "Clear storage" |
| Pairing secrets | PC: hashed token in `devices`; phone: Keystore | restarts |

Nothing leaves the PC. There is no account, no cloud, no telemetry endpoint. That is why §B's backup design is not a convenience feature but the only protection against a lost disk.

---

## A. Version history

### A.1 What is stored

```
versions(id, file_id, rev, content_hash, size, path, created_at, device)
```

- **Identity** — `id` (UUIDv7, time-ordered). A row points at bytes, not at a path; renaming the document later does not break its history.
- **What it is** — `rev` + `content_hash` + `size` of the exact content kept. Not a diff, not a compressed delta: a byte-for-byte copy, so a restore cannot be wrong about what it produces.
- **When** — `created_at` in epoch ms.
- **Who** — `device` (added 4 Dec 2026; older rows carry `''` and are shown as "Unknown device" rather than guessed). `list_versions` resolves it to "This PC", the paired device's name, or "A device no longer paired".

### A.2 When a version is created

A snapshot is taken in four situations, all of them before the bytes that produce it are replaced:

| Situation | Code | What is kept |
|---|---|---|
| Before DocWorkspace writes a file | `ops.rs` `apply` → `backup_version` | the bytes being replaced |
| Before a restore | `ops.rs` `restore_content` → `backup_version` | the current bytes, so a restore is reversible |
| Before a delete, and on first index of a new file | `index.rs` `store_version_file`, `record_safety_snapshot` | the content as it was found |
| When a scan finds a file whose content changed outside DocWorkspace | `index.rs` scan | the new content, at `rev + 1` — the previous one is already in history |

That fourth row is what makes "recover a document another app overwrote" true rather than aspirational: the pre-edit bytes were captured by the first index or by an earlier save, and the scan adds the changed content as a new version instead of silently replacing the old row.

### A.3 Retention

- **20 versions per document** (`index::SNAPSHOT_KEEP`), oldest pruned first, and the pruned `.bak` file is deleted with the row.
- **8 MiB per snapshot** (`index::SNAPSHOT_MAX_BYTES`). Larger, empty or unhashable content is not snapshotted — and `backup_version` returns `None` rather than writing a partial copy.
- **Deduplicated by content hash**: identical bytes are stored once, so twenty saves of an unchanged paragraph do not cost twenty copies.
- Retention is **fixed, not user-configurable**. Requirement recorded; control absent (see §E).

### A.4 Preview and restore (as implemented)

1. **History** in the editor lists revision, size, time and device.
2. **Preview** asks the host for the bytes (`read_version`) and shows them before anything is decided. No guessing what "Revision 7" contains.
3. Preview is **verified**: the bytes are hashed and compared with the recorded `content_hash`; a mismatch is shown as "This backup is damaged" and the restore button is disabled.
4. **Restore** re-verifies (`snapshot_matches`: size *and* hash), then:
   - snapshots the current bytes first (so the restore is itself reversible),
   - writes to `.dw-<op>.tmp` in the same directory, `fsync`s it, re-reads and verifies the hash,
   - `ReplaceFileW`s the temp over the target, then flushes the directory,
   - records a new revision and commits the op ledger row.
5. Limits stated in the UI, not hidden: snapshots are capped at 8 MiB, previews at 1 MiB, and a non-text version cannot be previewed (restoring it is still allowed).

**Nothing pretends.** If a version's file has gone, the row is still listed but preview and restore say "The backup for this version is gone." There is no state in which the UI offers a version it cannot produce.

### A.5 What version history is not

- It is **not a backup**. It lives on the same disk, under the same user, and dies with the same failure. Restoring a deleted document works; surviving a dead SSD does not.
- It is **not a comparison tool yet**. Two revisions cannot be diffed side by side in the app. The model supports it (both bodies are readable), the UI does not implement it. Recorded as a gap.
- It does **not capture every keystroke** — only the states DocWorkspace or a scan observed.

---

## B. Backup

**Nothing in this section is implemented.** There is no backup scheduler, no destination picker, no archive format, no verification UI. The only thing that exists is version history, which is explicitly not a backup. This section is the design that should be built next, followed by what would have to change.

### B.1 The correlated-failure problem

A copy is only a backup if it fails independently of the original. Today:

| Copy | Fails with |
|---|---|
| The document | disk failure, ransomware, accidental delete |
| Version snapshots | **the same disk**, the same ransomware, the same accidental delete |
| The phone's cache | a sync of the same corrupted file; uninstalling the app |

So the honest statement in-product must be: *"DocWorkspace keeps up to 20 previous versions on this PC. That protects against a bad edit, not against a lost disk."* An off-disk destination is required before the word "backup" is used.

### B.2 Design

| Decision | Choice | Reason |
|---|---|---|
| Unit | **workspace archive** (all shares, or a selected share) | a per-file backup is what history already does |
| Format | ZIP + `manifest.json` (path, file_id, rev, hash, size, mtime) + `SHA256SUMS` | readable without DocWorkspace; a fifteen-year-old file remains recoverable with any unzip tool |
| Location | any folder **outside** every shared root, refused if inside one | a backup inside the folder it protects shares that folder's fate |
| Scheduling | daily at a chosen hour, on manual request, or before an app update | predictable; no background daemon when the app is closed |
| Integrity | verify each entry against the manifest on write, on demand, and on restore | a backup nobody has read back is a hope |
| Encryption | optional passphrase → AES-256-GCM, key derived with Argon2id; the passphrase is never stored | the archive contains your documents; it must not be readable from a USB stick |
| Retention | keep N archives (default 3), delete oldest only after the new one verifies | never trade the last good backup for a broken new one |
| Interrupted backup | write to `.partial`, verify, `sync`, then rename | a half-written archive is never presented as valid |
| Status | last success, last attempt, size, destination, verification result — with failure reasons in words | "backup failed" without a reason is not a status |

### B.3 What must change before calling it done

1. A destinations table and a path-containment check that refuses a destination inside a root.
2. A streaming zip writer bounded by memory (a 40 GB share must not be buffered).
3. A verification pass and a restore-from-archive flow with the same staging rules as §C.
4. A Settings section that shows space used and the last verification result.
5. Tests: archive containing a deleted file; archive with a corrupted entry; restore refusing a bad hash; destination inside a root refused.

Until all five exist, the product says "version history", never "backup".

---

## C. Restore

### C.1 Restoring one document (implemented)

| Question the user must be able to answer | Where the answer is |
|---|---|
| What will be restored? | the preview, before anything is written |
| Where? | the document's current location, named in the dialog |
| Will existing files be replaced? | yes, this document's content — and the current content is kept as a version first, stated in the dialog |
| What conflicts exist? | a changed target produces a `CONFLICT` outcome with both versions kept, never an overwrite |
| Is the backup valid? | hash and size verified before the write, and again on the temp file |
| How do I cancel? | closing the dialog performs nothing; there is no queued work behind it |
| What if it is interrupted? | see C.2 |

### C.2 Interrupted restore

- The temp file is `.dw-<op_id>.tmp` in the target directory. A crash leaves it there; it is never mistaken for the document, because the swap is atomic.
- The op ledger row is written **before** the write with state `INTENT_RECEIVED`, moved to `APPLYING`, then `COMMITTED`.
- If the process dies between the swap and the commit, `finalize_if_disk_proves` reads the file back, compares the hash, and finishes the ledger row — the op is not left dangling and the user is not asked to do anything.
- A rejected op is marked `REJECTED` with a code and a reason, and the document is untouched.

### C.3 Restoring a workspace (not implemented)

There is no "restore everything" flow. It would need archive verification, a staging directory, a dry-run listing of what would be replaced, and a per-file outcome report. Recorded as a gap; the per-file restore above is the building block it would be composed from.

---

## D. Reset

Every destructive control must state what it deletes, what it keeps, and whether the original files on Windows are affected. The matrix below is the current state of that promise.

| Control | Exists | Deletes | Keeps | Windows originals |
|---|---|---|---|---|
| Reset UI preferences (theme, density, tab) | **No** — theme is a setting, not resettable in bulk | — | — | untouched |
| Clear temporary cache (Windows) | **No** separate control; prune happens automatically | stale temp files | index, versions | untouched |
| Remove offline copies (Android) | **No** dedicated control | — | — | untouched |
| Disconnect a device (Windows) | **Yes** — Devices → remove/revoke | device row, its token | documents, versions | untouched |
| Remove trusted-device credentials (Android) | **Yes** — "Unpair this PC" | Keystore entry, pairing | documents on PC | untouched |
| Reset pairing (both sides) | **Yes** — revoke on PC, unpair on phone | pairing only | all data | untouched |
| Reset local workspace data (Windows) | **No** | — | — | — |
| Factory reset (Android) | **Yes**, in effect — "Forget this PC and delete everything on this phone" | offline documents, drafts, copies, queue | **every file on the PC** | untouched, stated in the copy |

The Android copy is explicit: *"Forgets this PC and deletes everything DocWorkspace keeps on this phone… Your files on the PC are never touched."* There is no code path in which an Android reset deletes a Windows file: the phone has no delete operation against the host index, only drafts and cached copies it owns.

**What is missing is granularity.** A user who wants to free space cannot remove only offline copies while keeping drafts. That is the most valuable missing control, because it is the one that avoids a destructive choice.

---

## E. User control inventory

| Control | Windows | Android |
|---|---|---|
| Device connections | Devices: list, rename, revoke, per-share access | "This phone", unpair, connection status |
| Shared folders | Add folder, recursive/files, pause, remove, change access | — (granted on the PC) |
| Permissions | View only / View and edit per share, per device | read-only editor banner explaining why |
| Offline availability | — | "See offline work", prepared copies |
| Sync behaviour | — | "Automatic sync" pause, "Sync now", "Check again" |
| Version retention | fixed (20) — **no control** | — |
| Backup | **absent** | **absent** |
| Restore | per document, from history | per document, from history |
| Storage | "Space on this PC": documents, version backups, database | "Storage on this phone" |
| Notifications | **absent** (no desktop notifications) | Android notifications not wired |
| Privacy | Security: pinned certificate, fingerprint, no telemetry | "Secure connection" details, certificate fingerprint |
| Data export | **absent** | **absent** |
| Reset | see §D | see §D |

The gap between "controls we have" and "controls a paid product needs" is concentrated in three places: **backup**, **export**, and **retention/offline granularity**. Each is a control the user reaches for precisely when something has gone wrong, which is the worst time to find it missing.

---

## F. The lifecycle in one table

| Stage | What happens | Reversible by |
|---|---|---|
| Approve a folder | a root row; files indexed; first content snapshot kept | removing the share (documents stay) |
| Edit on the PC | pre-edit bytes snapshotted, atomic replace, revision + 1 | restore the version |
| Edit outside DocWorkspace | scan finds the new hash; new content snapshotted; old version still in history | restore the version |
| Edit on the phone | draft → outbox → applied on PC → reconciled | discard the draft; restore the version |
| Edit on both | the PC refuses to overwrite: both versions kept, user chooses | keep either; both exist |
| Delete a document | snapshot taken before the delete | restore the version |
| Delete a share | root row removed; the documents are untouched on disk | add the folder again |
| Unpair a phone | tokens revoked; the phone's drafts remain until it resets | pair again |
| Lose the disk | **versions, index and documents all gone; nothing off-device** | **nothing — this is what §B exists to fix** |

---

## G. Sources

| Claim | File |
|---|---|
| Snapshot table, retention, dedupe | `apps/windows/src-tauri/src/db.rs`, `index.rs` (`SNAPSHOT_KEEP`, `SNAPSHOT_MAX_BYTES`) |
| Snapshot before write/restore, staged commit | `apps/windows/src-tauri/src/ops.rs` |
| Preview, integrity check, device attribution | `apps/windows/src-tauri/src/commands.rs` (`read_version`, `restore_version`, `list_versions`, `snapshot_matches`) |
| Editor history UI | `apps/windows/src/views/Editor.tsx` |
| Reset copy and unpair | `apps/android/.../ui/SettingsScreen.kt` |
| Storage accounting | `apps/windows/src/views/Settings.tsx` |
