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
    if device == crate::commands::HOST_DEVICE_ID {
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
/// recovery action. The folder listing deliberately hides files deleted through
/// DocWorkspace; this inventory is their explicit recovery surface instead of
/// making a delete look like an external disappearance.
pub fn deleted_with_snapshots(root_id: &str) -> Vec<serde_json::Value> {
    let conn = db::db().conn();
    let mut stmt = match conn.prepare(
        "SELECT f.id, f.rel_path, f.name, f.size, f.rev, f.deleted_kind,
                v.id, v.rev, v.size, v.created_at, v.device, v.path, f.updated_at,
                COALESCE((SELECT d.name FROM devices d WHERE d.device_id = v.device), '')
           FROM files f
           JOIN versions v ON v.file_id = f.id
          WHERE f.root_id = ?1 AND f.deleted = 1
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
    let text = String::from_utf8(bytes)
        .map_err(|_| "This version is not text, so it cannot be previewed.".to_string())?;
    let matches = util::blake3_hex(text.as_bytes()) == content_hash;
    Ok(json!({
        "version_id": version_id,
        "file_id": file_id,
        "rev": rev,
        "text": text,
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
