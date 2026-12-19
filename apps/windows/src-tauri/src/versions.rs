use serde_json::json;

use crate::{db, index, ops, util};

/// Version history is a recovery surface shared by the Windows app and paired
/// phones. These functions contain the verification rules once; transport
/// layers decide how their errors are represented.

pub fn file_id_for(version_id: &str) -> Option<String> {
    db::db()
        .read()
        .ok()?
        .query_row(
            "SELECT file_id FROM versions WHERE id = ?1",
            [version_id],
            |row| row.get(0),
        )
        .ok()
}

fn device_name(device: &str, paired_name: &str) -> String {
    if device == index::HOST_DEVICE_ID {
        "This PC".to_string()
    } else if paired_name.is_empty() {
        if device.is_empty() {
            "Unknown device".to_string()
        } else {
            "A device no longer paired".to_string()
        }
    } else {
        paired_name.to_string()
    }
}

pub fn list(file_id: &str) -> Vec<serde_json::Value> {
    let conn = db::db().conn();
    let mut stmt = match conn.prepare(
        "SELECT v.id, v.rev, v.size, v.created_at, v.device,
                COALESCE((SELECT d.name FROM devices d WHERE d.device_id = v.device), '')
           FROM versions v WHERE v.file_id = ?1 ORDER BY v.created_at DESC LIMIT 20",
    ) {
        Ok(s) => s,
        Err(_) => return Vec::new(),
    };
    stmt.query_map([file_id], |row| {
        let device: String = row.get(4)?;
        let paired_name: String = row.get(5)?;
        // "Which device made this change" should never be a database id. A row
        // written before devices were recorded says so instead of guessing.
        Ok(json!({
            "version_id": row.get::<_, String>(0)?,
            "rev": row.get::<_, i64>(1)?,
            "size": row.get::<_, i64>(2)?,
            "created_at": row.get::<_, i64>(3)?,
            "device_name": device_name(&device, &paired_name),
        }))
    })
    .map(|rows| rows.filter_map(|row| row.ok()).collect())
    .unwrap_or_default()
}

/// Deleted files in one share whose newest version snapshot can be offered as a
/// recovery action. Files covered by a whole-folder deletion are suppressed
/// here so one delete does not appear as competing recovery meanings; purging
/// the folder copy must not make its contents look recoverable again merely
/// because older independent edit snapshots exist.
pub fn deleted_with_snapshots(root_id: &str) -> Vec<serde_json::Value> {
    let conn = db::db().conn();
    let mut stmt = match conn.prepare(
        "SELECT f.id, f.rel_path, f.name, f.size, f.rev, f.deleted_kind,
                v.id, v.rev, v.size, v.created_at, v.device, v.path, f.updated_at,
                COALESCE((SELECT d.name FROM devices d WHERE d.device_id = v.device), '')
           FROM files f
           JOIN versions v ON v.file_id = f.id
          WHERE f.root_id = ?1 AND f.deleted = 1
            AND NOT EXISTS (
                SELECT 1 FROM folder_deletions fd
                WHERE fd.root_id = f.root_id AND fd.state != 'FAILED'
                  AND substr(f.rel_path, 1, length(fd.rel_path) + 1) = fd.rel_path || '/'
            )
            AND v.rowid = (
                SELECT newer.rowid FROM versions newer
                WHERE newer.file_id = f.id
                ORDER BY newer.created_at DESC, newer.rowid DESC LIMIT 1
            )
          ORDER BY f.updated_at DESC, f.rel_path COLLATE NOCASE",
    ) {
        Ok(s) => s,
        Err(_) => return Vec::new(),
    };
    stmt.query_map([root_id], |row| {
        let device: String = row.get(10)?;
        let paired_name: String = row.get(13)?;
        let backup_path: String = row.get(11)?;
        Ok(json!({
            "file_id": row.get::<_, String>(0)?,
            "rel_path": row.get::<_, String>(1)?,
            "name": row.get::<_, String>(2)?,
            "size": row.get::<_, i64>(3)?,
            "rev": row.get::<_, i64>(4)?,
            "deleted_kind": row.get::<_, String>(5)?,
            "version_id": row.get::<_, String>(6)?,
            "version_rev": row.get::<_, i64>(7)?,
            "version_size": row.get::<_, i64>(8)?,
            "created_at": row.get::<_, i64>(9)?,
            "device_name": device_name(&device, &paired_name),
            "backup_available": std::path::Path::new(&backup_path).is_file(),
            "deleted_at": row.get::<_, i64>(12)?,
        }))
    })
    .map(|rows| rows.filter_map(|row| row.ok()).collect())
    .unwrap_or_default()
}

/// A snapshot may be restored only if it is still the bytes the ledger recorded.
/// Size is checked as well as the hash so a truncated file is caught even if a
/// hash comparison is ever loosened.
#[cfg(test)]
pub(crate) fn snapshot_matches(bytes: &[u8], expected_hash: &str, expected_size: i64) -> bool {
    bytes.len() as i64 == expected_size && util::blake3_hex(bytes) == expected_hash
}

/// The bytes behind a history row, so a restore is a choice made after seeing
/// what comes back rather than a guess. Small enough to look at, and verified
/// against the recorded hash so a damaged backup is reported as damaged.
pub fn read(version_id: &str) -> Result<serde_json::Value, String> {
    const PREVIEW_MAX_BYTES: i64 = 1_048_576;
    let conn = db::db().conn();
    let (file_id, path, rev, content_hash, size): (String, String, i64, String, i64) = conn
        .query_row(
            "SELECT file_id, path, rev, content_hash, size FROM versions WHERE id = ?1",
            [version_id],
            |row| {
                Ok((
                    row.get(0)?,
                    row.get(1)?,
                    row.get(2)?,
                    row.get(3)?,
                    row.get(4)?,
                ))
            },
        )
        .map_err(|_| "Version not found.".to_string())?;
    drop(conn);
    if size > PREVIEW_MAX_BYTES {
        return Err(format!(
            "This version is {:.1} MB and is too large to preview here. Restoring it is still possible.",
            size as f64 / 1_048_576.0
        ));
    }
    let bytes =
        std::fs::read(&path).map_err(|_| "The backup for this version is gone.".to_string())?;
    // Integrity is verified against the snapshot bytes themselves, whatever
    // the format — never against a re-encoded derivation.
    let matches = util::blake3_hex(&bytes) == content_hash;
    let (text, extracted, structure) = match String::from_utf8(bytes) {
        Ok(text) => (text, false, String::new()),
        Err(_) => {
            // Binary formats are not unpreviewable: the same extractors the
            // indexer uses can read Office documents and PDFs, so a restore
            // decision is never blind. The extracted flag keeps the client
            // honest — this is a reading of the version, not its raw bytes.
            let rel_path: String = {
                let conn = db::db().conn();
                conn.query_row(
                    "SELECT rel_path FROM files WHERE id = ?1",
                    [&file_id],
                    |row| row.get(0),
                )
                .unwrap_or_default()
            };
            let (status, extracted_text, marks) =
                crate::text_extract::extract_binary_document(&rel_path, std::path::Path::new(&path));
            match status {
                crate::text_extract::ExtractStatus::Ready => (extracted_text, true, marks),
                crate::text_extract::ExtractStatus::Empty => {
                    return Err("This version has no readable text in it.".to_string());
                }
                _ => {
                    return Err(
                        "This version is not a text or readable document format, so it cannot be previewed."
                            .to_string(),
                    );
                }
            }
        }
    };
    Ok(json!({
        "version_id": version_id,
        "file_id": file_id,
        "rev": rev,
        "text": text,
        "extracted": extracted,
        "structure": structure,
        "matches_recorded": matches,
    }))
}

/// Permanently remove every preserved version of a file that is already
/// deleted. This is intentionally explicit and narrow: it never touches a live
/// file row, and the file's tombstone remains so operation history still has a
/// stable identity. Backup bytes are removed before the version rows disappear;
/// if removal fails, the rows stay visible so the user is not told storage was
/// cleared when it was not.
pub fn purge_deleted(file_id: &str) -> Result<serde_json::Value, String> {
    let conn = db::db().conn();
    let (rel_path, deleted): (String, i64) = conn
        .query_row(
            "SELECT rel_path, deleted FROM files WHERE id = ?1",
            [file_id],
            |row| Ok((row.get(0)?, row.get(1)?)),
        )
        .map_err(|_| "File not found.".to_string())?;
    if deleted == 0 {
        return Err("Only a file that is already deleted can be removed from recovery.".into());
    }
    let rows: Vec<(String, String, i64)> = conn
        .prepare("SELECT id, path, size FROM versions WHERE file_id = ?1")
        .map_err(|e| format!("{e:#}"))?
        .query_map([file_id], |row| Ok((row.get(0)?, row.get(1)?, row.get(2)?)))
        .map_err(|e| format!("{e:#}"))?
        .filter_map(|row| row.ok())
        .collect();
    drop(conn);

    let mut freed = 0i64;
    let mut first_failure: Option<String> = None;
    let mut seen_paths = std::collections::HashSet::new();
    for (_id, path, _size) in &rows {
        if !seen_paths.insert(path.clone()) {
            continue;
        }
        let backup = std::path::Path::new(path);
        if let Ok(meta) = std::fs::metadata(backup) {
            freed += meta.len() as i64;
        }
        match std::fs::remove_file(backup) {
            Ok(_) => {}
            Err(error) if error.kind() == std::io::ErrorKind::NotFound => {}
            Err(error) => {
                first_failure.get_or_insert_with(|| format!("{path}: {error}"));
            }
        }
    }
    if let Some(failure) = first_failure {
        return Err(format!(
            "Not every backup could be removed, so the recovery rows were kept. {failure}"
        ));
    }

    let conn = db::db().conn();
    conn.execute("DELETE FROM versions WHERE file_id = ?1", [file_id])
        .map_err(|e| format!("{e:#}"))?;
    if let Some(parent) = rows
        .first()
        .and_then(|(_, path, _)| std::path::Path::new(path).parent())
    {
        let _ = std::fs::remove_dir(parent);
    }
    Ok(json!({
        "file_id": file_id,
        "rel_path": rel_path,
        "removed_versions": rows.len(),
        "freed_bytes": freed.max(0),
    }))
}

/// Restore one verified snapshot through the same durable operation path the
/// host uses locally. The bytes on disk are preserved first when they exist,
/// so restoring the wrong version is itself recoverable.
pub fn restore(version_id: &str, device_id: &str, op_id: String) -> Result<serde_json::Value, String> {
    let conn = db::db().conn();
    let (file_id, path, expected_hash, expected_size): (String, String, String, i64) = conn
        .query_row(
            "SELECT file_id, path, content_hash, size FROM versions WHERE id = ?1",
            [version_id],
            |row| Ok((row.get(0)?, row.get(1)?, row.get(2)?, row.get(3)?)),
        )
        .map_err(|_| "Version not found.".to_string())?;
    drop(conn);
    index::file_row(&file_id).ok_or_else(|| "File not found.".to_string())?;
    let backup_path = std::path::Path::new(&path);
    let actual_size = std::fs::metadata(backup_path)
        .map(|meta| meta.len() as i64)
        .map_err(|_| "The backup for this version is gone.".to_string())?;
    let hash = util::blake3_file(backup_path)
        .map_err(|_| "The backup for this version cannot be read.".to_string())?;
    // Verify the snapshot is still the snapshot before touching the document.
    // Hashing whatever the file now contains and calling that the restore would
    // bless a damaged or replaced backup as a real revision — the one failure a
    // version history exists to prevent. This is deliberately streaming: a large
    // deleted document must be recoverable without loading it into memory.
    if actual_size != expected_size || hash != expected_hash {
        return Err(
            "This version\u{2019}s backup no longer matches what was recorded, so nothing was restored and the document is unchanged. Choose another version."
                .into(),
        );
    }
    // Restore may recreate a file that vanished from disk; `apply` never can.
    let outcome = ops::restore_content(
        op_id,
        device_id.to_string(),
        file_id,
        backup_path,
        hash,
        expected_size,
    )
    .map_err(|e| format!("{e:#}"))?;
    Ok(json!({
        "version_id": version_id,
        "outcome": serde_json::to_value(outcome).unwrap_or_default(),
    }))
}

/// Deleted folders held as whole trees in host-managed recovery storage. The
/// inventory stays truthful even when an interrupted delete never reached its
/// final ledger update: the presence of the tree is the recoverability proof.
pub fn folder_deletions(root_id: &str) -> Vec<serde_json::Value> {
    let conn = db::db().conn();
    let mut stmt = match conn.prepare(
        "SELECT f.id, f.rel_path, f.name, f.file_count, f.folder_count, f.total_bytes,
                f.link_count, f.recovery_path, f.state, f.created_at, f.device_id,
                COALESCE((SELECT d.name FROM devices d WHERE d.device_id = f.device_id), '')
           FROM folder_deletions f
          WHERE f.root_id = ?1 AND f.state IN ('PREPARING', 'HELD')
          ORDER BY f.created_at DESC, f.rel_path COLLATE NOCASE",
    ) {
        Ok(stmt) => stmt,
        Err(_) => return Vec::new(),
    };
    stmt.query_map([root_id], |row| {
        let recovery_path: String = row.get(7)?;
        let device: String = row.get(10)?;
        let paired_name: String = row.get(11)?;
        Ok(json!({
            "deletion_id": row.get::<_, String>(0)?,
            "rel_path": row.get::<_, String>(1)?,
            "name": row.get::<_, String>(2)?,
            "file_count": row.get::<_, i64>(3)?,
            "folder_count": row.get::<_, i64>(4)?,
            "total_bytes": row.get::<_, i64>(5)?,
            "link_count": row.get::<_, i64>(6)?,
            "backup_available": std::path::Path::new(&recovery_path).is_dir(),
            "state": row.get::<_, String>(8)?,
            "deleted_at": row.get::<_, i64>(9)?,
            "device_name": device_name(&device, &paired_name),
        }))
    })
    .map(|rows| rows.filter_map(|row| row.ok()).collect())
    .unwrap_or_default()
}

struct FolderDeletionRow {
    root_id: String,
    rel_path: String,
    name: String,
    recovery_path: String,
    file_count: i64,
    folder_count: i64,
    total_bytes: i64,
    link_count: i64,
    state: String,
}

fn folder_deletion_row(deletion_id: &str) -> Option<FolderDeletionRow> {
    let conn = db::db().read().ok()?;
    conn.query_row(
        "SELECT root_id, rel_path, name, recovery_path, file_count, folder_count, total_bytes, link_count, state
           FROM folder_deletions WHERE id = ?1",
        [deletion_id],
        |row| {
            Ok(FolderDeletionRow {
                root_id: row.get(0)?,
                rel_path: row.get(1)?,
                name: row.get(2)?,
                recovery_path: row.get(3)?,
                file_count: row.get(4)?,
                folder_count: row.get(5)?,
                total_bytes: row.get(6)?,
                link_count: row.get(7)?,
                state: row.get(8)?,
            })
        },
    )
    .ok()
}

fn folder_recovery_path_allowed(path: &std::path::Path, row: &FolderDeletionRow) -> bool {
    if let Ok(host_root) = db::folder_deletions_dir().canonicalize() {
        if path.starts_with(host_root) {
            return true;
        }
    }
    let share_fallback = index::root_path(&row.root_id)
        .ok()
        .and_then(|root| root.canonicalize().ok())
        .and_then(|root| root.parent().map(|parent| parent.join(".docworkspace-folder-recovery")));
    share_fallback
        .map(|fallback| path.starts_with(fallback))
        .unwrap_or(false)
}

fn folder_summary_matches(path: &std::path::Path, row: &FolderDeletionRow) -> bool {
    if row.file_count < 0 || row.folder_count < 0 || row.total_bytes < 0 || row.link_count < 0 {
        return false;
    }
    index::folder_tree_summary(path)
        .map(|summary| {
            summary.file_count == row.file_count
                && summary.folder_count == row.folder_count
                && summary.total_bytes == row.total_bytes
                && summary.link_count == row.link_count
        })
        .unwrap_or(false)
}

fn mark_folder_restore_finished(deletion_id: &str) {
    if let Ok(conn) = db::db().read() {
        let _ = conn.execute(
            "UPDATE folder_deletions SET state = 'RESTORED', updated_at = ?1 WHERE id = ?2",
            rusqlite::params![db::now_ms(), deletion_id],
        );
    }
}

fn finish_folder_restore(
    deletion_id: &str,
    row: &FolderDeletionRow,
    op_id: &str,
) -> serde_json::Value {
    mark_folder_restore_finished(deletion_id);
    let mut body = restored_folder_json(deletion_id, row, op_id);
    if let Err(error) = index::scan_root_id(&row.root_id) {
        body["detail"] = json!(format!(
            "The folder is restored, but the PC index could not be refreshed yet: {error:#}"
        ));
    }
    body
}

fn restored_folder_json(deletion_id: &str, row: &FolderDeletionRow, op_id: &str) -> serde_json::Value {
    json!({
        "status": "APPLIED",
        "result": "APPLIED",
        "kind": "restore_folder",
        "deletion_id": deletion_id,
        "op_id": op_id,
        "rel_path": row.rel_path,
        "name": row.name,
        "file_count": row.file_count,
        "folder_count": row.folder_count,
        "total_bytes": row.total_bytes,
        "link_count": row.link_count,
    })
}

/// Restore a whole deleted folder tree. The recovery tree is first moved to a
/// hidden sibling staging folder and only then published at the original name,
/// so an interrupted restore cannot present a partial folder as complete.
pub fn folder_deletion_root(deletion_id: &str) -> Option<String> {
    folder_deletion_row(deletion_id).map(|row| row.root_id)
}

pub fn restore_folder(
    deletion_id: &str,
    _device_id: &str,
    op_id: &str,
) -> Result<serde_json::Value, String> {
    let row = folder_deletion_row(deletion_id).ok_or_else(|| "Recovery copy not found.".to_string())?;
    if row.state == "RESTORED" {
        return Ok(restored_folder_json(deletion_id, &row, op_id));
    }
    if !index::root_edit_allowed(&row.root_id) {
        return Err("This share is View only or paused. Change its access in Settings first.".into());
    }
    let target = index::resolve_target(&row.root_id, &row.rel_path, true)
        .map_err(|error| format!("{error:#}"))?;
    let parent = target
        .parent()
        .ok_or_else(|| "The original folder has no parent folder.".to_string())?;
    let expected_tree = std::path::PathBuf::from(&row.recovery_path);
    if !folder_recovery_path_allowed(&expected_tree, &row) {
        return Err("The recovery path is outside DocWorkspace recovery storage.".into());
    }
    let staging = parent.join(format!(".docworkspace-folder-restore-{deletion_id}"));
    let complete_marker = parent.join(format!(".docworkspace-folder-restore-{deletion_id}.complete"));
    // Rename-only custody means the presence of either tree is already the
    // completeness proof; counts are display metadata and cannot be allowed to
    // veto access to bytes that were moved atomically.
    let tree_ok = expected_tree.is_dir();
    let staging_ok = staging.is_dir();

    if target.exists() {
        let publish_marker = complete_marker.is_file();
        if (publish_marker || folder_summary_matches(&target, &row)) && !tree_ok && !staging_ok {
            // The marker is written immediately before publishing and staging
            // is gone only after the final rename. Together they prove the
            // completed restore even if the process died before the ledger
            // update. Shape equality remains the narrower fallback for the tiny
            // window after the marker was already cleaned up.
            return Ok(finish_folder_restore(deletion_id, &row, op_id));
        }
        return Err(
            "A file or folder already exists at the original location. Move or rename it before restoring."
                .into(),
        );
    }

    if staging_ok && tree_ok {
        return Err(
            "Both the recovery copy and restore staging exist. Restore was stopped rather than choosing one copy over the other."
                .into(),
        );
    }

    let mut source_is_recovery = false;
    if !staging_ok {
        if !tree_ok {
            return Err("The recovery copy is missing or incomplete.".into());
        }
        source_is_recovery = true;
    }

    std::fs::create_dir_all(parent).map_err(|error| format!("The original parent folder cannot be prepared: {error}"))?;
    if source_is_recovery {
        index::move_tree_preserving(&expected_tree, &staging)
            .map_err(|error| format!("The recovery copy could not be prepared: {error:#}"))?;
        util::atomic_write(&complete_marker, b"complete")
            .map_err(|error| format!("The restore completion marker could not be written: {error}"))?;
    }
    if target.exists() {
        return Err(
            "A file or folder appeared at the original location. Move or rename it before restoring."
                .into(),
        );
    }
    std::fs::rename(&staging, &target)
        .map_err(|error| format!("Windows refused to restore the folder: {error}"))?;
    let _ = std::fs::remove_file(&complete_marker);
    if let Some(base) = expected_tree.parent() {
        let _ = std::fs::remove_dir(base);
    }
    util::flush_dir(parent);
    Ok(finish_folder_restore(deletion_id, &row, op_id))
}

/// Permanently discard one held folder recovery tree. This is deliberately a
/// separate action from deleting the folder in the share.
pub fn purge_folder(deletion_id: &str) -> Result<serde_json::Value, String> {
    let row = folder_deletion_row(deletion_id).ok_or_else(|| "Recovery copy not found.".to_string())?;
    let path = std::path::PathBuf::from(&row.recovery_path);
    if !folder_recovery_path_allowed(&path, &row) {
        return Err("The recovery path is outside DocWorkspace recovery storage.".into());
    }
    if path.exists() {
        std::fs::remove_dir_all(&path)
            .map_err(|error| format!("Windows refused to remove the recovery copy: {error}"))?;
    }
    if let Some(base) = path.parent() {
        let _ = std::fs::remove_dir(base);
    }
    let conn = db::db().conn();
    conn.execute(
        "UPDATE folder_deletions SET state = 'PURGED', updated_at = ?1 WHERE id = ?2",
        rusqlite::params![db::now_ms(), deletion_id],
    )
    .map_err(|error| format!("The recovery record could not be removed: {error}"))?;
    Ok(json!({
        "status": "APPLIED",
        "result": "APPLIED",
        "deletion_id": deletion_id,
        "rel_path": row.rel_path,
        "name": row.name,
        "freed_bytes": row.total_bytes,
    }))
}
