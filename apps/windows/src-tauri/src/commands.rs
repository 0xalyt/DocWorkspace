use serde::Serialize;
use serde_json::json;

use crate::{db, identity, index, ops, recovery, util, SERVER_PORT};

pub const HOST_DEVICE_ID: &str = "windows-host";

#[derive(Serialize)]
pub struct DocumentView {
    pub file_id: String,
    pub name: String,
    pub rel_path: String,
    pub content: String,
    pub rev: i64,
    pub size: i64,
    pub content_hash: String,
    /// False when the resource is shared as View only.
    pub editable: bool,
}

#[tauri::command]
pub fn host_info() -> serde_json::Value {
    let ident = identity::get();
    let port = SERVER_PORT.get().copied().unwrap_or(0);
    json!({
        "host_id": ident.host_id,
        "host_name": ident.host_name,
        "port": port,
        "url": if port == 0 { String::new() } else { identity::local_url(port) },
        // Every interface the PC answers on, so a user on another network can
        // copy the overlay address instead of guessing it.
        "urls": identity::reachable_urls(port),
        "fingerprint": ident.fingerprint,
        "proto_version": crate::server::PROTO_VERSION,
        "sealed": ident.sealed,
    })
}

#[tauri::command]
pub fn create_pairing_session() -> Result<serde_json::Value, String> {
    let ident = identity::get();
    let port = SERVER_PORT.get().copied().unwrap_or(0);
    if port == 0 {
        return Err("The local server is not running yet. Try again in a moment.".into());
    }
    let conn = db::db().conn();
    let now = db::now_ms();
    // Used and expired codes are both dead; retaining either only keeps a
    // short-lived secret in the database longer than necessary.
    let _ = conn.execute(
        "DELETE FROM pairing_sessions WHERE expires_at < ?1 OR used_at IS NOT NULL",
        [now],
    );

    // A code must identify exactly one live session.
    let mut code = util::random_code();
    for _ in 0..10 {
        let taken: i64 = conn
            .query_row(
                "SELECT COUNT(*) FROM pairing_sessions WHERE code = ?1 AND used_at IS NULL AND expires_at > ?2",
                rusqlite::params![code, now],
                |row| row.get(0),
            )
            .unwrap_or(0);
        if taken == 0 {
            break;
        }
        code = util::random_code();
    }

    let id = uuid::Uuid::now_v7().to_string();
    let expires_at = now + 5 * 60 * 1000;
    conn.execute(
        "INSERT INTO pairing_sessions (id, code, expires_at, created_at) VALUES (?1, ?2, ?3, ?4)",
        rusqlite::params![id, code, expires_at, now],
    )
    .map_err(|e| e.to_string())?;

    let url = identity::local_url(port);
    let qr_payload = json!({
        "v": 1,
        "url": url,
        "code": code,
        "fp": ident.fingerprint,
        "host": ident.host_name,
        "host_id": ident.host_id,
    })
    .to_string();

    Ok(json!({
        "session_id": id,
        "code": code,
        "expires_at": expires_at,
        "url": url,
        "fingerprint": ident.fingerprint,
        "host_name": ident.host_name,
        "qr_payload": qr_payload,
    }))
}

#[tauri::command]
pub fn list_devices() -> Vec<serde_json::Value> {
    let conn = db::db().conn();
    let devices: Vec<(String, String, i64, Option<i64>, Option<i64>)> = {
        let mut stmt = match conn.prepare(
            "SELECT device_id, name, paired_at, last_seen_at, revoked_at FROM devices ORDER BY paired_at DESC",
        ) {
            Ok(s) => s,
            Err(_) => return Vec::new(),
        };
        stmt.query_map([], |row| {
            Ok((
                row.get(0)?,
                row.get(1)?,
                row.get(2)?,
                row.get(3)?,
                row.get(4)?,
            ))
        })
        .map(|r| r.filter_map(|x| x.ok()).collect())
        .unwrap_or_default()
    };
    // Which shares this device may actually read. A resource with no per-device
    // row is allowed to every paired device; a row with allowed = 0 blocks one.
    let mut access_stmt = match conn.prepare(
        "SELECT r.name FROM roots r
         WHERE r.paused = 0 AND NOT EXISTS (
             SELECT 1 FROM resource_devices rd
             WHERE rd.root_id = r.id AND rd.device_id = ?1 AND rd.allowed = 0
         )
         ORDER BY r.name COLLATE NOCASE",
    ) {
        Ok(s) => s,
        Err(_) => return Vec::new(),
    };
    devices
        .into_iter()
        .map(|(device_id, name, paired_at, last_seen_at, revoked_at)| {
            let access_roots: Vec<String> = access_stmt
                .query_map([&device_id], |row| row.get::<_, String>(0))
                .map(|rows| rows.filter_map(|r| r.ok()).collect())
                .unwrap_or_default();
            json!({
                "device_id": device_id,
                "name": name,
                "paired_at": paired_at,
                "last_seen_at": last_seen_at,
                "revoked": revoked_at.is_some(),
                "revoked_at": revoked_at,
                "access_roots": access_roots,
            })
        })
        .collect()
}

/// Give a phone a name the user recognises.
///
/// The phone reports its own model name, which is a good default and a poor
/// identifier: two phones of one model are indistinguishable in the list that
/// decides who may read the user's files, and a model name says nothing about
/// whose phone it is. The list is returned so the caller cannot keep a stale
/// row after a rename.
#[tauri::command]
pub fn rename_device(device_id: String, name: String) -> Result<Vec<serde_json::Value>, String> {
    let clean = name.trim();
    if clean.is_empty() {
        return Err("A device name cannot be empty.".to_string());
    }
    // Counted in characters rather than bytes: any script is allowed and the
    // limit is about reading a row, not about storage.
    if clean.chars().count() > 60 {
        return Err("A device name can be at most 60 characters.".to_string());
    }
    let changed = {
        let conn = db::db().conn();
        conn.execute(
            "UPDATE devices SET name = ?1 WHERE device_id = ?2",
            rusqlite::params![clean, device_id],
        )
        .map_err(|e| e.to_string())?
    };
    if changed == 0 {
        return Err("That device is no longer in the list.".to_string());
    }
    Ok(list_devices())
}

#[tauri::command]
pub fn revoke_device(device_id: String) -> Result<(), String> {
    let conn = db::db().conn();
    // Drop the credential as well as marking it revoked. Keeping a useless
    // token hash after revocation only widens the blast radius of a database
    // copy; re-pairing writes a fresh hash through the upsert.
    conn.execute(
        "UPDATE devices SET revoked_at = ?1, token_hash = '' WHERE device_id = ?2",
        rusqlite::params![db::now_ms(), device_id],
    )
    .map_err(|e| e.to_string())?;
    Ok(())
}

#[tauri::command]
pub fn list_roots() -> Result<Vec<index::RootView>, String> {
    index::list_roots().map_err(|e| format!("{e:#}"))
}

#[tauri::command]
pub fn add_root(path: String) -> Result<index::RootView, String> {
    index::add_root(&path).map_err(|e| format!("{e:#}"))
}

/// Add one or more individual files. Never grants their parent folder.
#[tauri::command]
pub fn add_files(paths: Vec<String>) -> Result<index::GrantReport, String> {
    index::add_files(&paths).map_err(|e| format!("{e:#}"))
}

/// Add a folder, choosing whether nested folders are included.
#[tauri::command]
pub fn add_folder(path: String, recursive: bool) -> Result<index::GrantReport, String> {
    index::add_folder(&path, recursive).map_err(|e| format!("{e:#}"))
}

#[tauri::command]
pub fn remove_root(root_id: String) -> Result<(), String> {
    index::remove_root(&root_id).map_err(|e| format!("{e:#}"))
}

#[tauri::command]
pub fn remove_roots(root_ids: Vec<String>) -> Result<(), String> {
    index::remove_roots(&root_ids).map_err(|e| format!("{e:#}"))
}

#[tauri::command]
pub fn set_root_access(root_id: String, mode: String) -> Result<(), String> {
    index::set_access_mode(&root_id, &mode).map_err(|e| format!("{e:#}"))
}

#[tauri::command]
pub fn set_root_paused(root_id: String, paused: bool) -> Result<(), String> {
    index::set_paused(&root_id, paused).map_err(|e| format!("{e:#}"))
}

#[tauri::command]
pub fn list_resource_devices(root_id: String) -> Result<Vec<index::ResourceDevice>, String> {
    index::resource_devices(&root_id).map_err(|e| format!("{e:#}"))
}

#[tauri::command]
pub fn set_resource_device(
    root_id: String,
    device_id: String,
    allowed: bool,
) -> Result<(), String> {
    index::set_device_access(&root_id, &device_id, allowed).map_err(|e| format!("{e:#}"))
}

/// Rename a file or folder inside an editable share.
#[tauri::command]
pub fn rename_entry(
    root_id: String,
    rel_path: String,
    new_name: String,
) -> Result<index::EntryChange, String> {
    index::rename_entry(&root_id, &rel_path, &new_name).map_err(friendly)
}

/// Move a file or folder to another folder in the same share.
#[tauri::command]
pub fn move_entry(
    root_id: String,
    rel_path: String,
    dest_dir: String,
) -> Result<index::EntryChange, String> {
    index::move_entry(&root_id, &rel_path, &dest_dir).map_err(friendly)
}

/// Delete a file (kept in version history) or an empty folder.
#[tauri::command]
pub fn delete_entry(root_id: String, rel_path: String) -> Result<index::DeleteResult, String> {
    index::delete_entry(&root_id, &rel_path).map_err(friendly)
}

/// Internal codes are for logs; the window gets the sentence after them.
fn friendly(error: anyhow::Error) -> String {
    format!("{error:#}")
        .replace("NAME_TAKEN: ", "")
        .replace("PATH_NOT_ALLOWED: ", "")
}

#[tauri::command]
pub fn index_roots() -> Result<index::ScanSummary, String> {
    index::scan_roots().map_err(|e| format!("{e:#}"))
}

#[tauri::command]
pub fn list_dir(root_id: String, dir: String) -> Result<Vec<index::Entry>, String> {
    index::list_dir(&root_id, &dir).map_err(|e| format!("{e:#}"))
}

#[tauri::command]
pub fn read_document(file_id: String) -> Result<DocumentView, String> {
    let file = index::file_row(&file_id).ok_or_else(|| "File not found.".to_string())?;
    if file.deleted {
        return Err("This file was deleted or moved.".into());
    }
    if !index::is_editable_public(&file.rel_path, file.size) {
        return Err("This format cannot be edited here. Open it in its own app.".into());
    }
    let editable = index::root_edit_allowed(&file.root_id);
    let path =
        index::resolve_read_target(&file.root_id, &file.rel_path).map_err(|e| format!("{e:#}"))?;
    let bytes = std::fs::read(&path).map_err(|e| e.to_string())?;
    let content =
        String::from_utf8(bytes).map_err(|_| "This file is not valid UTF-8 text.".to_string())?;
    Ok(DocumentView {
        file_id: file.id,
        name: file.name,
        rel_path: file.rel_path,
        content,
        rev: file.rev,
        size: file.size,
        content_hash: file.content_hash,
        editable,
    })
}

#[tauri::command]
pub fn save_document(
    file_id: String,
    content: String,
    base_rev: i64,
) -> Result<serde_json::Value, String> {
    let file = index::file_row(&file_id).ok_or_else(|| "File not found.".to_string())?;
    if !index::root_edit_allowed(&file.root_id) {
        return Err(
            "This resource is shared as View only. Change its access to View and edit first."
                .into(),
        );
    }
    let bytes = content.into_bytes();
    let hash = util::blake3_hex(&bytes);
    let outcome = ops::apply(ops::ApplyOp {
        op_id: uuid::Uuid::now_v7().to_string(),
        device_id: HOST_DEVICE_ID.to_string(),
        file_id,
        base_rev,
        content: bytes,
        content_hash: hash,
    })
    .map_err(|e| format!("{e:#}"))?;
    serde_json::to_value(outcome).map_err(|e| e.to_string())
}

#[tauri::command]
pub fn list_versions(file_id: String) -> Vec<serde_json::Value> {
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
        let device_name = if device == HOST_DEVICE_ID {
            "This PC".to_string()
        } else if paired_name.is_empty() {
            if device.is_empty() {
                "Unknown device".to_string()
            } else {
                "A device no longer paired".to_string()
            }
        } else {
            paired_name
        };
        Ok(json!({
            "version_id": row.get::<_, String>(0)?,
            "rev": row.get::<_, i64>(1)?,
            "size": row.get::<_, i64>(2)?,
            "created_at": row.get::<_, i64>(3)?,
            "device_name": device_name,
        }))
    })
    .map(|r| r.filter_map(|x| x.ok()).collect())
    .unwrap_or_default()
}

/// A snapshot may be restored only if it is still the bytes the ledger recorded.
/// Size is checked as well as the hash so a truncated file is caught even if a
/// hash comparison is ever loosened.
fn snapshot_matches(bytes: &[u8], expected_hash: &str, expected_size: i64) -> bool {
    bytes.len() as i64 == expected_size && util::blake3_hex(bytes) == expected_hash
}

/// The bytes behind a history row, so a restore is a choice made after seeing
/// what comes back rather than a guess. Small enough to look at, and verified
/// against the recorded hash so a damaged backup is reported as damaged.
#[tauri::command]
pub fn read_version(version_id: String) -> Result<serde_json::Value, String> {
    const PREVIEW_MAX_BYTES: i64 = 1_048_576;
    let conn = db::db().conn();
    let (file_id, path, rev, content_hash, size): (String, String, i64, String, i64) = conn
        .query_row(
            "SELECT file_id, path, rev, content_hash, size FROM versions WHERE id = ?1",
            [&version_id],
            |row| Ok((row.get(0)?, row.get(1)?, row.get(2)?, row.get(3)?, row.get(4)?)),
        )
        .map_err(|_| "Version not found.".to_string())?;
    drop(conn);
    if size > PREVIEW_MAX_BYTES {
        return Err(format!(
            "This version is {:.1} MB and is too large to preview here. Restoring it is still possible.",
            size as f64 / 1_048_576.0
        ));
    }
    let bytes = std::fs::read(&path).map_err(|_| "The backup for this version is gone.".to_string())?;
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

#[tauri::command]
pub fn restore_version(version_id: String) -> Result<serde_json::Value, String> {
    let conn = db::db().conn();
    let (file_id, path, expected_hash, expected_size): (String, String, String, i64) = conn
        .query_row(
            "SELECT file_id, path, content_hash, size FROM versions WHERE id = ?1",
            [&version_id],
            |row| Ok((row.get(0)?, row.get(1)?, row.get(2)?, row.get(3)?)),
        )
        .map_err(|_| "Version not found.".to_string())?;
    drop(conn);
    index::file_row(&file_id).ok_or_else(|| "File not found.".to_string())?;
    let bytes =
        std::fs::read(&path).map_err(|_| "The backup for this version is gone.".to_string())?;
    let hash = util::blake3_hex(&bytes);
    // Verify the snapshot is still the snapshot before touching the document.
    // Hashing whatever the file now contains and calling that the restore would
    // bless a damaged or replaced backup as a real revision — the one failure a
    // version history exists to prevent.
    if !snapshot_matches(&bytes, &expected_hash, expected_size) {
        return Err(
            "This version\u{2019}s backup no longer matches what was recorded, so nothing was restored and the document is unchanged. Choose another version."
                .into(),
        );
    }
    // Restore may recreate a file that vanished from disk; `apply` never can.
    let outcome = ops::restore_content(
        uuid::Uuid::now_v7().to_string(),
        HOST_DEVICE_ID.to_string(),
        file_id,
        bytes,
        hash,
    )
    .map_err(|e| format!("{e:#}"))?;
    Ok(json!({
        "version_id": version_id,
        "outcome": serde_json::to_value(outcome).unwrap_or_default(),
    }))
}

#[tauri::command]
pub fn workspace_stats() -> serde_json::Value {
    let conn = db::db().conn();
    // Every count is scoped to shares that still exist. A database written by an
    // older build can still hold rows for a share that was removed, and counting
    // them made the Files header claim "26 documents" for a folder holding 7.
    //
    // One statement, one read lock, and no directory walk: this runs every few
    // seconds. The previous version walked the entire backup tree on every poll,
    // which cost ~420 ms with 1,200 revisions. Revision bytes now come from the
    // sizes already recorded when each snapshot was written.
    let stats: (i64, i64, i64, i64, i64, i64, i64) = conn
        .query_row(
            "SELECT
               (SELECT COUNT(*) FROM roots),
               (SELECT COUNT(*) FROM files f JOIN roots r ON r.id = f.root_id WHERE f.deleted = 0),
               (SELECT COALESCE(SUM(f.size), 0) FROM files f JOIN roots r ON r.id = f.root_id WHERE f.deleted = 0),
               (SELECT COUNT(*) FROM ops o JOIN files f ON f.id = o.file_id JOIN roots r ON r.id = f.root_id WHERE o.state NOT IN ('COMMITTED','CONFLICT','REJECTED')),
               (SELECT COUNT(*) FROM conflicts c JOIN files f ON f.id = c.file_id JOIN roots r ON r.id = f.root_id WHERE c.acknowledged_at IS NULL),
               (SELECT COUNT(*) FROM versions v JOIN files f ON f.id = v.file_id JOIN roots r ON r.id = f.root_id),
               (SELECT COALESCE(SUM(v.size), 0) FROM versions v JOIN files f ON f.id = v.file_id JOIN roots r ON r.id = f.root_id)",
            [],
            |r| {
                Ok((
                    r.get(0)?,
                    r.get(1)?,
                    r.get(2)?,
                    r.get(3)?,
                    r.get(4)?,
                    r.get(5)?,
                    r.get(6)?,
                ))
            },
        )
        .unwrap_or((0, 0, 0, 0, 0, 0, 0));
    drop(conn);

    json!({
        "roots": stats.0,
        "files": stats.1,
        "total_bytes": stats.2,
        "pending_ops": stats.3,
        "conflicts": stats.4,
        "versions": stats.5,
        "backups_bytes": stats.6,
        "db_bytes": std::fs::metadata(db::db_path()).map(|m| m.len() as i64).unwrap_or(0),
        "data_dir": db::data_dir().to_string_lossy(),
    })
}

#[tauri::command]
pub fn recent_files(limit: Option<i64>) -> Vec<serde_json::Value> {
    let conn = db::db().conn();
    let limit = limit.unwrap_or(6).clamp(1, 50);
    let mut stmt = match conn.prepare(
        "SELECT f.id, f.name, f.rel_path, f.size, f.rev, f.updated_at, r.name
         FROM files f JOIN roots r ON r.id = f.root_id
         WHERE f.deleted = 0 ORDER BY f.updated_at DESC, f.mtime DESC LIMIT ?1",
    ) {
        Ok(s) => s,
        Err(_) => return Vec::new(),
    };
    let rows = stmt.query_map([limit], |row| {
        Ok(json!({
            "file_id": row.get::<_, String>(0)?,
            "name": row.get::<_, String>(1)?,
            "rel_path": row.get::<_, String>(2)?,
            "size": row.get::<_, i64>(3)?,
            "rev": row.get::<_, i64>(4)?,
            "updated_at": row.get::<_, i64>(5)?,
            "root_name": row.get::<_, String>(6)?,
        }))
    });
    match rows {
        Ok(rows) => rows.filter_map(|row| row.ok()).collect(),
        Err(_) => Vec::new(),
    }
}

#[tauri::command]
pub fn activity() -> serde_json::Value {
    let report = crate::RECOVERY_REPORT
        .get()
        .and_then(|text| serde_json::from_str::<serde_json::Value>(text).ok())
        .unwrap_or_else(|| json!({}));
    json!({
        "pending_ops": recovery::pending_ops(),
        "conflicts": recovery::list_conflicts(),
        "recent_ops": recovery::recent_ops(),
        "recovery": report,
    })
}

#[tauri::command]
pub fn acknowledge_conflict(id: String) -> bool {
    recovery::acknowledge_conflict(&id)
}

#[tauri::command]
pub fn resolve_unknown_op(op_id: String) -> Result<(), String> {
    recovery::resolve_unknown(&op_id)
}

/// Open an indexed document in whatever app Windows has for its type.
///
/// The path is rebuilt from the index and re-checked for root containment, so a
/// caller can only ever hand Explorer a file inside an approved share. Explorer is
/// launched directly (never through `cmd /c start`), so a file name can never be
/// read as a command.
#[tauri::command]
pub fn open_external(file_id: String) -> Result<(), String> {
    let path = openable_path(&file_id)?;
    std::process::Command::new("explorer.exe")
        .arg(&path)
        .spawn()
        .map(|_| ())
        .map_err(|_| {
            "Windows could not open this file. It may have been moved or renamed.".to_string()
        })
}

/// Show the file selected in a File Explorer window.
#[tauri::command]
pub fn reveal_document(file_id: String) -> Result<(), String> {
    let path = openable_path(&file_id)?;
    let arg = format!("/select,\"{}\"", path.display());
    spawn_explorer_select(arg).map(|_| ()).map_err(|_| {
        "Windows could not open File Explorer for this file. It may have been moved.".to_string()
    })
}

/// Resolve an indexed file to a path that still exists inside its approved root.
///
/// Opening a file hands its path to another program, so it gets the same
/// containment check as reading: the path comes from the index rather than the
/// caller, and a stale or moved entry is refused instead of opening something
/// that is no longer there.
fn openable_path(file_id: &str) -> Result<std::path::PathBuf, String> {
    let file = index::file_row(file_id)
        .ok_or_else(|| "That file is no longer in the index. Scan the folder again.".to_string())?;
    if file.deleted {
        return Err("That file was removed from this folder.".to_string());
    }
    let path =
        index::resolve_read_target(&file.root_id, &file.rel_path).map_err(|e| format!("{e:#}"))?;
    if !path.exists() {
        return Err(
            "That file is no longer on disk. It may have been moved or renamed.".to_string(),
        );
    }
    Ok(path)
}

/// `explorer.exe /select,"path"` has to arrive as one argument with its quotes
/// intact. A normal argument would have the quotes escaped by Rust, and going
/// through a shell would put the file name back into a command line.
#[cfg(windows)]
fn spawn_explorer_select(arg: String) -> std::io::Result<std::process::Child> {
    use std::os::windows::process::CommandExt;
    std::process::Command::new("explorer.exe")
        .raw_arg(arg)
        .spawn()
}

#[cfg(not(windows))]
fn spawn_explorer_select(_arg: String) -> std::io::Result<std::process::Child> {
    Err(std::io::Error::new(
        std::io::ErrorKind::Unsupported,
        "File Explorer is only available on Windows",
    ))
}

#[tauri::command]
pub fn server_status() -> serde_json::Value {
    let port = SERVER_PORT.get().copied().unwrap_or(0);
    json!({
        "running": port != 0,
        "port": port,
        "url": if port == 0 { String::new() } else { identity::local_url(port) },
        "proto_version": crate::server::PROTO_VERSION,
    })
}

/// "Run at sign-in": whether Windows will start the workspace for the user.
#[tauri::command]
pub fn autostart_enabled(app: tauri::AppHandle) -> Result<bool, String> {
    use tauri_plugin_autostart::ManagerExt;
    app.autolaunch().is_enabled().map_err(|e| e.to_string())
}

/// Turn "run at sign-in" on or off. Reading it back is the caller's job, so the
/// UI always shows what the operating system actually recorded rather than what
/// the toggle wishes were true.
#[tauri::command]
pub fn set_autostart(app: tauri::AppHandle, enabled: bool) -> Result<bool, String> {
    use tauri_plugin_autostart::ManagerExt;
    let launcher = app.autolaunch();
    if enabled {
        launcher.enable().map_err(|e| e.to_string())?;
    } else {
        launcher.disable().map_err(|e| e.to_string())?;
    }
    launcher.is_enabled().map_err(|e| e.to_string())
}

#[cfg(test)]
mod tests {
    use super::snapshot_matches;

    #[test]
    fn a_snapshot_matches_only_its_own_bytes() {
        let bytes = b"Chapter one.\n";
        let hash = crate::util::blake3_hex(bytes);
        assert!(snapshot_matches(bytes, &hash, bytes.len() as i64));
    }

    #[test]
    fn a_changed_byte_is_not_restorable() {
        let bytes = b"Chapter one.\n";
        let hash = crate::util::blake3_hex(bytes);
        let tampered = b"Chapter two.\n";
        assert!(!snapshot_matches(tampered, &hash, bytes.len() as i64));
    }

    #[test]
    fn a_truncated_snapshot_is_not_restorable() {
        let bytes = b"Chapter one.\n";
        let hash = crate::util::blake3_hex(bytes);
        // Same hash cannot be produced by a prefix, so guard the size too.
        assert!(!snapshot_matches(&bytes[..4], &hash, bytes.len() as i64));
    }
}
