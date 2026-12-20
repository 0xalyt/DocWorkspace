use base64::Engine as _;
use serde::Serialize;
use serde_json::json;

use crate::{auto_backup, backup, db, diagnostics, editor_journal, identity, index, ops, power, recovery, thumbs, util, versions, SERVER_PORT};
use crate::index::HOST_DEVICE_ID;

#[derive(Serialize)]
pub struct EditorRecoveryView {
    pub file_id: String,
    pub name: String,
    pub rel_path: String,
    pub size: i64,
    pub updated_at: i64,
    /// `ready` can be opened in place; `missing` needs the original index entry
    /// restored first; `damaged` is preserved evidence that could not be read.
    pub status: &'static str,
}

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

fn route_info(port: u16) -> Vec<serde_json::Value> {
    identity::reachable_routes(port)
        .into_iter()
        .map(|(url, interface)| json!({ "url": url, "interface": interface }))
        .collect()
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
        "route_info": route_info(port),
        "fingerprint": ident.fingerprint,
        "proto_version": crate::server::PROTO_VERSION,
        "app_version": env!("CARGO_PKG_VERSION"),
        "sealed": ident.sealed,
        "discovery_advertising": crate::discovery::is_advertising(),
    })
}

fn pairing_qr_payload(
    url: &str,
    urls: &[String],
    routes: &[serde_json::Value],
    code: &str,
    fingerprint: &str,
    host_name: &str,
    host_id: &str,
) -> String {
    json!({
        "v": 1,
        "url": url,
        // Every interface the PC answers on. The phone still pins the
        // certificate; these are only candidate routes to that same identity.
        "urls": urls,
        // Optional interface evidence. Identity is still the pinned
        // certificate; this only lets the phone describe WireGuard/Tailscale
        // honestly when the IP range alone is ambiguous.
        "route_info": routes,
        "code": code,
        "fp": fingerprint,
        "host": host_name,
        "host_id": host_id,
        // When the PC keeps relay listeners, the phone should never have to
        // type the relay address by hand: pairing carries it like the routes.
        // It is a hint about transport, not identity — the pinned certificate
        // still decides which PC is real.
        "relay": crate::relay::configured().map(|c| c.address),
    })
    .to_string()
}

#[tauri::command]
pub fn create_pairing_session() -> Result<serde_json::Value, String> {
    let ident = identity::get();
    let port = SERVER_PORT.get().copied().unwrap_or(0);
    if port == 0 {
        return Err("The local server is not running yet. Try again in a moment.".into());
    }
    let now = db::now_ms();
    let id = uuid::Uuid::now_v7().to_string();
    let expires_at = now + 5 * 60 * 1000;
    // The connection guard must be released before the response is built:
    // the QR payload carries the relay configuration, which is itself read
    // from this same database. Holding the guard across that read deadlocked
    // the command against itself — the session row landed, the promise never
    // resolved, and the pairing surface never changed. Pairing was silently
    // impossible whenever the relay address came from settings.
    let code = {
        let conn = db::db().conn();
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

        conn.execute(
            "INSERT INTO pairing_sessions (id, code, expires_at, created_at) VALUES (?1, ?2, ?3, ?4)",
            rusqlite::params![id, code, expires_at, now],
        )
        .map_err(|e| e.to_string())?;
        code
    };

    let url = identity::local_url(port);
    let urls = identity::reachable_urls(port);
    let routes = route_info(port);
    let qr_payload = pairing_qr_payload(
        &url,
        &urls,
        &routes,
        &code,
        &ident.fingerprint,
        &ident.host_name,
        &ident.host_id,
    );

    Ok(json!({
        "session_id": id,
        "code": code,
        "expires_at": expires_at,
        "url": url,
        "urls": urls,
        "route_info": routes,
        "fingerprint": ident.fingerprint,
        "host_name": ident.host_name,
        "qr_payload": qr_payload,
    }))
}

#[tauri::command]
pub fn relay_status() -> serde_json::Value {
    let env_set = std::env::var("DOCWORKSPACE_RELAY")
        .map(|v| !v.trim().is_empty())
        .unwrap_or(false);
    let configured = crate::relay::configured();
    json!({
        "configured": configured.is_some(),
        "address": configured.as_ref().map(|c| c.address.clone()).unwrap_or_default(),
        // The environment is an operator override; the user cannot change it
        // from this screen, and honesty about that prevents confusion.
        "source": if env_set { "environment" } else if configured.is_some() { "settings" } else { "none" },
    })
}

#[tauri::command]
pub fn set_relay(address: String) -> Result<(), String> {
    if std::env::var("DOCWORKSPACE_RELAY").map(|v| !v.trim().is_empty()).unwrap_or(false) {
        return Err("The relay is set by the DOCWORKSPACE_RELAY environment variable, which overrides this setting.".into());
    }
    let validated = crate::relay::validate_address(&address)?;
    crate::relay::save_address(&validated);
    Ok(())
}

#[tauri::command]
pub fn clear_relay() {
    crate::relay::clear_address();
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
            serde_json::json!({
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

/// Already-indexed text for the details-pane document preview. Capped for
/// the inspector: the full text belongs to search, and the original bytes
/// belong to Open. Presentation data only.
#[tauri::command]
pub fn file_text_preview(file_id: String) -> Result<serde_json::Value, String> {
    let file = index::file_row(&file_id).ok_or_else(|| "Unknown file".to_string())?;
    if file.deleted {
        return Err("Deleted on this PC".to_string());
    }
    let Some((status, content, structure)) = index::file_text_row(&file_id) else {
        return Err("No extracted text".to_string());
    };
    const CAP: usize = 8 * 1024;
    let (text, truncated) = if content.len() > CAP {
        let mut end = CAP;
        while !content.is_char_boundary(end) {
            end -= 1;
        }
        (content[..end].to_string(), true)
    } else {
        (content, false)
    };
    Ok(serde_json::json!({
        "status": status,
        "text": text,
        "truncated": truncated,
        "structure": structure,
    }))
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

/// Copy a file or folder inside the same share without sending bytes through a client.
#[tauri::command]
pub fn copy_entry(
    root_id: String,
    rel_path: String,
    dest_dir: String,
    new_name: String,
) -> Result<index::EntryChange, String> {
    index::copy_entry(&root_id, &rel_path, &dest_dir, &new_name).map_err(friendly)
}

/// Delete a file (kept in version history) or a folder moved whole into recovery.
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
pub fn search_share(root_id: String, query: String) -> Result<index::SearchReport, String> {
    index::search_documents(&root_id, &query, 100).map_err(|e| format!("{e:#}"))
}

/// Create an empty text file or folder inside an editable approved share.
/// This uses the same durable, collision-refusing creation operation as a
/// phone; the local window is not a privileged path around those rules.
#[tauri::command]
pub fn create_entry(
    root_id: String,
    dir_path: String,
    name: String,
    kind: String,
) -> Result<serde_json::Value, String> {
    if kind != "create_file" && kind != "create_folder" {
        return Err("Choose a file or a folder.".into());
    }
    if !index::root_edit_allowed(&root_id) {
        return Err("This resource is shared as View only or is paused.".into());
    }
    let content = Vec::new();
    let content_hash = util::blake3_hex(&content);
    ops::create(ops::CreateOp {
        op_id: uuid::Uuid::now_v7().to_string(),
        device_id: HOST_DEVICE_ID.to_string(),
        kind,
        root_id,
        dir_path,
        name,
        content,
        content_hash,
        content_file: None,
    })
    .map_err(|e| format!("{e:#}"))
}

#[tauri::command]
pub fn index_state(root_id: String) -> Result<index::IndexState, String> {
    index::root_index_state(&root_id).map_err(|e| format!("{e:#}"))
}

/// Flat recursive inventory for searching one approved share inside the PC
/// interface. Pages are followed to the end: filename search must not silently
/// stop at an arbitrary first segment of a large approved share.
#[tauri::command]
pub fn share_files(root_id: String) -> Result<serde_json::Value, String> {
    const INVENTORY_PAGE: usize = 1_000;
    let mut files = Vec::new();
    let mut after: Option<String> = None;
    loop {
        let page = index::list_files_flat_after(
            &root_id,
            "",
            INVENTORY_PAGE,
            after.as_deref(),
        )
        .map_err(|e| format!("{e:#}"))?;
        if page.is_empty() {
            break;
        }
        let complete_page = page.len() < INVENTORY_PAGE;
        after = page.last().map(|file| file.rel_path.clone());
        files.extend(page);
        if complete_page {
            break;
        }
    }
    let total_bytes: i64 = files.iter().map(|file| file.size.max(0)).sum();
    Ok(json!({
        "root_id": root_id,
        "total": files.len(),
        "total_bytes": total_bytes,
        "files": files.into_iter().map(|file| json!({
            "kind": "file",
            "file_id": file.file_id,
            "rel_path": file.rel_path,
            "name": file.name,
            "size": file.size,
            "rev": file.rev,
            "content_hash": file.content_hash,
            "mtime": file.mtime,
            "editable": file.editable,
            "capability": file.capability,
            "mime": index::mime_for(&file.name),
            "missing": false
        })).collect::<Vec<_>>()
    }))
}

/// Bounded derived preview for the local Windows file rows. It uses the same
/// byte snapshot/hash rule as the phone thumbnail API; the preview is never a
/// substitute for the document's verified bytes.
#[tauri::command]
pub async fn image_thumbnail(file_id: String, edge: Option<u32>) -> Result<serde_json::Value, String> {
    let file = index::file_row(&file_id).ok_or_else(|| "File not found.".to_string())?;
    if file.deleted {
        return Err("This file was deleted or moved.".to_string());
    }
    if index::capability_for(&file.name) != "image" {
        return Err("This file is not a supported image preview.".to_string());
    }
    let path = index::resolve_read_target(&file.root_id, &file.rel_path).map_err(|e| format!("{e:#}"))?;
    let _permit = thumbs::render_permits()
        .acquire()
        .await
        .map_err(|_| "Thumbnail rendering is unavailable.".to_string())?;
    let expected_hash = file.content_hash.clone();
    // The local interface may ask for a large single-image preview, never an
    // unbounded one. Rows omit the argument and keep the small phone-sized edge.
    let edge = edge.unwrap_or(thumbs::THUMBNAIL_EDGE).clamp(thumbs::MIN_PREVIEW_EDGE, thumbs::MAX_PREVIEW_EDGE);
    let rendered = tauri::async_runtime::spawn_blocking(move || thumbs::render_preview_cached(&path, edge))
        .await
        .map_err(|error| format!("Thumbnail rendering stopped: {error}"))?
        .map_err(|error| format!("Could not render this image preview: {error:?}"))?;
    if rendered.source_hash != expected_hash {
        return Err("This image changed on disk while its preview was being checked. Scan again before trusting the row.".to_string());
    }
    Ok(json!({
        "rev": file.rev,
        "width": rendered.width,
        "height": rendered.height,
        "source_size": file.size,
        "jpeg_base64": base64::engine::general_purpose::STANDARD.encode(rendered.bytes),
    }))
}

#[tauri::command]
pub async fn archive_listing(file_id: String) -> Result<serde_json::Value, String> {
    tauri::async_runtime::spawn_blocking(move || crate::archive::list_indexed_archive(&file_id))
        .await
        .map_err(|error| format!("Could not read the archive: {error}"))?
}

#[tauri::command]
pub async fn archive_entry_text(file_id: String, path: String) -> Result<serde_json::Value, String> {
    tauri::async_runtime::spawn_blocking(move || crate::archive::read_indexed_archive_entry(&file_id, &path))
        .await
        .map_err(|error| format!("Could not read the archive entry: {error}"))?
}

#[tauri::command]
pub async fn read_media_info(file_id: String) -> Result<serde_json::Value, String> {
    tauri::async_runtime::spawn_blocking(move || {
        match crate::media::indexed_media_info(&file_id)? {
            crate::media::MediaRead::WithinCap { mime } => Ok(json!({
                "status": "ready",
                "mime": mime,
            })),
            crate::media::MediaRead::TooLarge { size } => Ok(json!({
                "status": "too_large",
                "size": size,
            })),
        }
    })
    .await
    .map_err(|error| format!("Could not read the media: {error}"))?
}

#[tauri::command]
pub async fn read_media_bytes(file_id: String) -> Result<tauri::ipc::Response, String> {
    tauri::async_runtime::spawn_blocking(move || crate::media::indexed_media_bytes(&file_id))
        .await
        .map_err(|error| format!("Could not read the media: {error}"))?
        .map(tauri::ipc::Response::new)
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
        content_file: None,
    })
    .map_err(|e| format!("{e:#}"))?;
    serde_json::to_value(outcome).map_err(|e| e.to_string())
}

#[tauri::command]
pub fn write_editor_journal(
    file_id: String,
    base_rev: i64,
    content: String,
    generation: u64,
) -> Result<bool, String> {
    editor_journal::write(&file_id, base_rev, &content, generation)
}

#[tauri::command]
pub fn read_editor_journal(
    file_id: String,
) -> Result<editor_journal::EditorJournalState, String> {
    editor_journal::read(&file_id)
}

#[tauri::command]
pub fn clear_editor_journal(file_id: String, generation: u64) -> Result<bool, String> {
    editor_journal::clear(&file_id, generation)
}


#[tauri::command]
pub fn list_editor_recoveries() -> Result<Vec<EditorRecoveryView>, String> {
    let inventory = editor_journal::inventory()?;
    let mut rows = Vec::new();
    for journal in inventory.active {
        let file = index::file_row(&journal.file_id);
        let (name, rel_path, status) = match &file {
            Some(file) if !file.deleted => (file.name.clone(), file.rel_path.clone(), "ready"),
            Some(file) => (file.name.clone(), file.rel_path.clone(), "missing"),
            None => (
                "Recovered document".to_string(),
                journal.file_id.clone(),
                "missing",
            ),
        };
        rows.push(EditorRecoveryView {
            file_id: journal.file_id,
            name,
            rel_path,
            size: journal.content.len() as i64,
            updated_at: journal.updated_at,
            status,
        });
    }
    for file_id in inventory.damaged {
        rows.push(EditorRecoveryView {
            name: "Damaged crash recovery".to_string(),
            rel_path: file_id.clone(),
            file_id,
            size: 0,
            updated_at: 0,
            status: "damaged",
        });
    }
    Ok(rows)
}

#[tauri::command]
pub fn list_versions(file_id: String) -> Vec<serde_json::Value> {
    versions::list(&file_id)
}

/// The bytes behind a history row, so a restore is a choice made after seeing
/// what comes back rather than a guess. Small enough to look at, and verified
/// against the recorded hash so a damaged backup is reported as damaged.
/// Recovery rows for files deleted from one approved share. The local host
/// interface is already trusted; network clients use the authenticated server
/// route instead of this command.
#[tauri::command]
pub fn deleted_recovery(root_id: String) -> Vec<serde_json::Value> {
    versions::deleted_with_snapshots(&root_id)
}

#[tauri::command]
pub fn folder_recovery(root_id: String) -> Vec<serde_json::Value> {
    versions::folder_deletions(&root_id)
}

#[tauri::command]
pub fn restore_folder_recovery(deletion_id: String) -> Result<serde_json::Value, String> {
    versions::restore_folder(
        &deletion_id,
        HOST_DEVICE_ID,
        &uuid::Uuid::now_v7().to_string(),
    )
}

#[tauri::command]
pub fn purge_folder_recovery(deletion_id: String) -> Result<serde_json::Value, String> {
    versions::purge_folder(&deletion_id)
}

#[tauri::command]
pub fn read_version(version_id: String) -> Result<serde_json::Value, String> {
    versions::read(&version_id)
}

#[tauri::command]
pub fn purge_deleted_recovery(file_id: String) -> Result<serde_json::Value, String> {
    versions::purge_deleted(&file_id)
}

#[tauri::command]
pub fn restore_version(version_id: String) -> Result<serde_json::Value, String> {
    versions::restore(&version_id, HOST_DEVICE_ID, uuid::Uuid::now_v7().to_string())
}

#[tauri::command]
pub fn export_diagnostics(directory: String) -> Result<serde_json::Value, String> {
    diagnostics::export(std::path::Path::new(&directory)).map_err(|e| format!("{e:#}"))
}

#[tauri::command]
pub fn automatic_backup_state() -> serde_json::Value {
    auto_backup::state()
}

#[tauri::command]
pub fn configure_automatic_backup(directory: String) -> Result<serde_json::Value, String> {
    auto_backup::configure(std::path::Path::new(&directory)).map_err(|e| format!("{e:#}"))
}

#[tauri::command]
pub fn set_automatic_backup_enabled(enabled: bool) -> Result<serde_json::Value, String> {
    auto_backup::set_enabled(enabled).map_err(|e| format!("{e:#}"))
}

#[tauri::command]
pub fn set_automatic_backup_retention(retention_count: i64) -> Result<serde_json::Value, String> {
    auto_backup::set_retention(retention_count).map_err(|e| format!("{e:#}"))
}

#[tauri::command]
pub async fn run_automatic_backup_now() -> Result<serde_json::Value, String> {
    tauri::async_runtime::spawn_blocking(auto_backup::run_configured_backup)
        .await
        .map_err(|e| format!("backup task failed: {e}"))?
        .map_err(|e| format!("{e:#}"))
}

#[tauri::command]
pub async fn export_workspace_backup(directory: String) -> Result<serde_json::Value, String> {
    tauri::async_runtime::spawn_blocking(move || {
        auto_backup::export_manual(std::path::Path::new(&directory))
    })
    .await
    .map_err(|e| format!("backup task failed: {e}"))?
    .map_err(|e| format!("{e:#}"))
}

#[tauri::command]
pub async fn inspect_workspace_backup(path: String) -> Result<serde_json::Value, String> {
    tauri::async_runtime::spawn_blocking(move || {
        backup::inspect_workspace_backup(std::path::Path::new(&path))
    })
    .await
    .map_err(|e| format!("backup inspection failed: {e}"))?
        .map_err(|e| format!("{e:#}"))
}

#[tauri::command]
pub async fn extract_workspace_documents(
    path: String,
    destination: String,
) -> Result<serde_json::Value, String> {
    tauri::async_runtime::spawn_blocking(move || {
        backup::extract_workspace_documents(
            std::path::Path::new(&path),
            std::path::Path::new(&destination),
        )
    })
    .await
    .map_err(|e| format!("document recovery failed: {e}"))?
    .map_err(|e| format!("{e:#}"))
}

#[tauri::command]
pub async fn stage_workspace_restore(path: String) -> Result<serde_json::Value, String> {
    tauri::async_runtime::spawn_blocking(move || {
        backup::stage_workspace_restore(std::path::Path::new(&path))
    })
    .await
    .map_err(|e| format!("workspace restore failed: {e}"))?
        .map_err(|e| format!("{e:#}"))
}

#[tauri::command]
pub fn export_index_backup(directory: String) -> Result<serde_json::Value, String> {
    let snapshot = db::snapshot_index().map_err(|e| format!("{e:#}"))?;
    let name = format!("docworkspace-index-backup-{}.db", db::now_ms());
    let target = std::path::PathBuf::from(directory).join(name);
    std::fs::copy(&snapshot, &target).map_err(|e| format!("Could not copy the index backup: {e}"))?;
    Ok(json!({ "path": target.to_string_lossy(), "bytes": std::fs::metadata(&target).map(|m| m.len()).unwrap_or(0) }))
}

#[tauri::command]
pub fn stage_index_restore(path: String) -> Result<serde_json::Value, String> {
    let staged = db::stage_index_restore(std::path::Path::new(&path)).map_err(|e| format!("{e:#}"))?;
    Ok(json!({ "path": staged.to_string_lossy(), "restart_required": true }))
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
    // sizes already recorded when each snapshot or recovery move was written.
    let stats: (i64, i64, i64, i64, i64, i64, i64, i64) = conn
        .query_row(
            "SELECT
               (SELECT COUNT(*) FROM roots),
               (SELECT COUNT(*) FROM files f JOIN roots r ON r.id = f.root_id WHERE f.deleted = 0),
               (SELECT COALESCE(SUM(f.size), 0) FROM files f JOIN roots r ON r.id = f.root_id WHERE f.deleted = 0),
               (SELECT COUNT(*) FROM ops o JOIN files f ON f.id = o.file_id JOIN roots r ON r.id = f.root_id WHERE o.state NOT IN ('COMMITTED','CONFLICT','REJECTED')),
               (SELECT COUNT(*) FROM conflicts c JOIN files f ON f.id = c.file_id JOIN roots r ON r.id = f.root_id WHERE c.acknowledged_at IS NULL),
               (SELECT COUNT(*) FROM versions v JOIN files f ON f.id = v.file_id JOIN roots r ON r.id = f.root_id),
               (SELECT COALESCE(SUM(v.size), 0) FROM versions v JOIN files f ON f.id = v.file_id JOIN roots r ON r.id = f.root_id),
               (SELECT COALESCE(SUM(total_bytes), 0) FROM folder_deletions
                  WHERE state IN ('PREPARING', 'HELD') AND total_bytes > 0)",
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
                    r.get(7)?,
                ))
            },
        )
        .unwrap_or((0, 0, 0, 0, 0, 0, 0, 0));
    drop(conn);

    json!({
        "roots": stats.0,
        "files": stats.1,
        "total_bytes": stats.2,
        "pending_ops": stats.3,
        "conflicts": stats.4,
        "versions": stats.5,
        "backups_bytes": stats.6 + stats.7,
        "db_bytes": std::fs::metadata(db::db_path()).map(|m| m.len() as i64).unwrap_or(0),
        "index_snapshot_bytes": std::fs::metadata(db::index_snapshot_path()).map(|m| m.len() as i64).unwrap_or(0),
        "index_snapshot_mtime": std::fs::metadata(db::index_snapshot_path())
            .and_then(|m| m.modified())
            .ok()
            .and_then(|time| time.duration_since(std::time::UNIX_EPOCH).ok())
            .map(|duration| duration.as_millis() as i64),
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
        "discovery_advertising": crate::discovery::is_advertising(),
    })
}


/// Fresh private-overlay setup evidence for the Devices screen. This is a
/// local host inspection command; it is not sent to phones and does not prove
/// any future network path.
#[tauri::command]
pub async fn remote_access_status() -> serde_json::Value {
    let port = SERVER_PORT.get().copied().unwrap_or(0);
    crate::remote_access::status_json(port).await
}

/// Open Tailscale's own Windows UI for sign-in/connect. DocWorkspace does not
/// mutate tailnet configuration or treat opening the app as proof of routing.
#[tauri::command]
pub fn open_tailscale_app() -> Result<(), String> {
    crate::remote_access::open_tailscale_app().map_err(|error| format!("{error:#}"))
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

/// Current explicit system-sleep prevention state. This is process-scoped power
/// behavior, not a Wake-on-LAN or powered-off recovery promise.
#[tauri::command]
pub fn power_state() -> serde_json::Value {
    power::state()
}

#[tauri::command]
pub fn set_keep_awake(enabled: bool) -> Result<serde_json::Value, String> {
    power::set_enabled(enabled).map_err(|e| format!("{e:#}"))
}

#[cfg(test)]
mod tests {
    use crate::versions::snapshot_matches;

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

    #[test]
    fn share_inventory_reads_past_the_legacy_first_segment() {
        let base = std::env::temp_dir().join(format!(
            "dw-share-inventory-test-{}",
            uuid::Uuid::now_v7()
        ));
        let shared = base.join("shared");
        let holding = base.join("holding");
        // Build the backing tree where no approved root points at it. While the
        // rows are inserted the approved path is absent, so a concurrent scan
        // errors before tombstoning them and never pays to reconcile 5,001 files.
        std::fs::create_dir_all(holding.join("bulk")).unwrap();
        let payload = base.join("payload.txt");
        std::fs::write(&payload, b"x").unwrap();
        for index in 0..5_001usize {
            let backing = holding.join(format!("bulk/{index:05}.txt"));
            if std::fs::hard_link(&payload, &backing).is_err() {
                std::fs::copy(&payload, &backing).unwrap();
            }
        }
        std::fs::create_dir_all(&shared).unwrap();
        let root = crate::index::add_root(shared.to_str().unwrap()).unwrap();
        std::fs::remove_dir(&shared).unwrap();
        {
            let mut conn = crate::db::db().conn();
            let tx = conn.transaction().unwrap();
            for index in 0..5_001usize {
                let rel = format!("bulk/{index:05}.txt");
                tx.execute(
                    "INSERT OR IGNORE INTO files (id, root_id, rel_path, name, size, rev, content_hash, mtime, deleted, updated_at)
                     VALUES (?1, ?2, ?3, ?4, 1, 1, '', 0, 0, 0)",
                    rusqlite::params![
                        uuid::Uuid::now_v7().to_string(),
                        root.root_id,
                        rel,
                        format!("{index:05}.txt")
                    ],
                )
                .unwrap();
            }
            tx.commit().unwrap();
        }
        std::fs::rename(&holding, &shared).unwrap();

        let inventory = super::share_files(root.root_id.clone()).unwrap();
        assert_eq!(inventory["total"], 5_001);
        assert_eq!(inventory["total_bytes"], 5_001);
        let files = inventory["files"].as_array().unwrap();
        assert_eq!(files.len(), 5_001);
        assert_eq!(files.first().unwrap()["rel_path"], "bulk/00000.txt");
        assert_eq!(files.last().unwrap()["rel_path"], "bulk/05000.txt");
        crate::index::remove_root(&root.root_id).unwrap();
    }

    #[test]
    fn pairing_qr_carries_every_route_as_route_not_identity() {
        let urls = vec![
            "https://192.168.1.20:47821".to_string(),
            "https://100.64.0.2:47821".to_string(),
        ];
        let route_info = vec![
            serde_json::json!({"url": urls[0], "interface": "Ethernet"}),
            serde_json::json!({"url": urls[1], "interface": "Tailscale"}),
        ];
        let payload = super::pairing_qr_payload(
            &urls[0],
            &urls,
            &route_info,
            "123456",
            &"a".repeat(64),
            "PC",
            "host-id",
        );
        let json: serde_json::Value = serde_json::from_str(&payload).unwrap();
        assert_eq!(json["url"], urls[0]);
        assert_eq!(json["urls"][0], urls[0]);
        assert_eq!(json["urls"][1], urls[1]);
        assert_eq!(json["route_info"][1]["interface"], "Tailscale");
        assert_eq!(json["fp"], "a".repeat(64));
    }

    #[test]
    fn pairing_qr_carries_the_configured_relay_as_transport_not_identity() {
        // Both cases live in one test so the environment mutation cannot race
        // itself; nothing else in this binary reads the variable.
        std::env::set_var("DOCWORKSPACE_RELAY", "relay.example.com:7900");
        let payload = super::pairing_qr_payload(
            "https://192.168.1.20:47821",
            &["https://192.168.1.20:47821".to_string()],
            &[],
            "123456",
            &"a".repeat(64),
            "PC",
            "host-id",
        );
        let json: serde_json::Value = serde_json::from_str(&payload).unwrap();
        assert_eq!(json["relay"], "relay.example.com:7900");

        std::env::remove_var("DOCWORKSPACE_RELAY");
        let payload = super::pairing_qr_payload(
            "https://192.168.1.20:47821",
            &["https://192.168.1.20:47821".to_string()],
            &[],
            "123456",
            &"a".repeat(64),
            "PC",
            "host-id",
        );
        let json: serde_json::Value = serde_json::from_str(&payload).unwrap();
        assert!(json["relay"].is_null());
    }
}
