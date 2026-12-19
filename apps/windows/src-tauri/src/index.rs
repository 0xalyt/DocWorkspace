use anyhow::{Context, Result};
use rusqlite::{params, Connection};
use serde::Serialize;
use std::collections::HashMap;
use std::path::{Path, PathBuf};
use std::time::Instant;

use crate::db;
use crate::paths;
use crate::text_extract;
use crate::util;

/// Index-observed filesystem snapshots are made on the Windows host itself.
pub const HOST_DEVICE_ID: &str = "windows-host";

/// True when the index already proves this file's content cannot have changed.
///
/// `has_version` keeps the first scan after an upgrade honest: a file with no
/// stored version is read once so a snapshot can be backfilled. A file above
/// the snapshot ceiling can never gain one, so requiring a version would read
/// that file on every pass forever — exactly the cost this check removes.
///
/// `mtime == 0` means the platform did not report a modification time; the
/// bytes are read rather than guessed at.
fn unchanged_by_metadata(
    size: i64,
    mtime: i64,
    indexed_size: i64,
    indexed_mtime: i64,
    has_version: bool,
) -> bool {
    mtime != 0
        && size == indexed_size
        && mtime == indexed_mtime
        && (has_version || size > SNAPSHOT_MAX_BYTES)
}

/// Content indexing is part of knowing a file, but only for formats with a
/// real extraction path. Unsupported binary files are deliberately absent
/// rather than full of lossy bytes.
fn needs_text_index(rel_path: &str, size: i64) -> bool {
    is_text_editable(rel_path, size) || text_extract::is_extractable_binary(rel_path, size)
}

pub(crate) fn update_text_index(conn: &Connection, file_id: &str, rel_path: &str, path: &Path, size: i64) -> rusqlite::Result<()> {
    conn.execute("DELETE FROM file_text WHERE file_id = ?1", [file_id])?;
    if !needs_text_index(rel_path, size) {
        return Ok(());
    }
    // Even a failed or empty extraction gets a row after being examined. That
    // row is the proof that a later unchanged scan does not have to keep
    // reparsing the same document merely because its extension is supported.
    let (status, text, structure) = if is_text_editable(rel_path, size) {
        match std::fs::read(path).ok().map(String::from_utf8) {
            Some(Ok(text)) if text.trim().is_empty() => (text_extract::ExtractStatus::Empty, String::new(), String::new()),
            Some(Ok(text)) => (text_extract::ExtractStatus::Ready, text, String::new()),
            _ => (text_extract::ExtractStatus::Failed, String::new(), String::new()),
        }
    } else {
        text_extract::extract_binary_document(rel_path, path)
    };
    conn.execute(
        "INSERT INTO file_text (file_id, content, extract_status, extractor_version, structure) VALUES (?1, ?2, ?3, ?4, ?5)",
        params![file_id, text, status.as_str(), text_extract::CURRENT_EXTRACTOR_VERSION, structure],
    )?;
    Ok(())
}

fn mark_text_index_pending(conn: &Connection, file_id: &str) -> rusqlite::Result<()> {
    conn.execute("DELETE FROM file_text WHERE file_id = ?1", [file_id])?;
    conn.execute(
        "INSERT INTO file_text (file_id, content, extract_status, extractor_version, structure) VALUES (?1, '', ?2, ?3, '')",
        params![file_id, text_extract::ExtractStatus::Pending.as_str(), text_extract::CURRENT_EXTRACTOR_VERSION],
    )?;
    Ok(())
}

fn queue_or_update_text_index(
    conn: &Connection,
    file_id: &str,
    rel_path: &str,
    path: &Path,
    size: i64,
) -> rusqlite::Result<bool> {
    if text_extract::is_extractable_binary(rel_path, size) {
        mark_text_index_pending(conn, file_id)?;
        Ok(true)
    } else {
        update_text_index(conn, file_id, rel_path, path, size)?;
        Ok(false)
    }
}

struct PendingTextExtract {
    file_id: String,
    rel_path: String,
    path: PathBuf,
    size: i64,
    hash: String,
}

/// Parse outside the scan transaction, then spend only the short insert inside
/// SQLite. The content hash guard keeps a file changed during parsing from
/// being labeled with text extracted from bytes it no longer has.
fn complete_text_extract(pending: &PendingTextExtract) -> rusqlite::Result<()> {
    let (status, text, structure) = text_extract::extract_binary_document(&pending.rel_path, &pending.path);
    let conn = db::db().conn();
    let tx = conn.unchecked_transaction()?;
    tx.execute(
        "DELETE FROM file_text WHERE file_id = ?1",
        [&pending.file_id],
    )?;
    tx.execute(
        "INSERT INTO file_text (file_id, content, extract_status, extractor_version, structure)
         SELECT ?1, ?2, ?3, ?6, ?7
         WHERE EXISTS (
           SELECT 1 FROM files
           WHERE id = ?1 AND content_hash = ?4 AND size = ?5 AND deleted = 0
         )",
        params![
            pending.file_id,
            text,
            status.as_str(),
            pending.hash,
            pending.size,
            text_extract::CURRENT_EXTRACTOR_VERSION,
            structure
        ],
    )?;
    tx.commit()
}

fn remove_text_index(conn: &Connection, file_id: &str) {
    let _ = conn.execute("DELETE FROM file_text WHERE file_id = ?1", [file_id]);
}

/// Ordinary edit/scan snapshots are capped so version history cannot silently
/// eat the disk. Deliberate deletion uses a separate full-size custody copy:
/// those bytes already existed, and refusing the delete is safer than losing them.
pub(crate) const SNAPSHOT_MAX_BYTES: i64 = 8 * 1024 * 1024;

/// How many restorable versions are kept per document.
pub(crate) const SNAPSHOT_KEEP: usize = 20;

/// One approved resource. A folder grant exposes its permitted contents; a
/// file grant exposes exactly one document and never its parent folder.
#[derive(Serialize, Clone)]
pub struct RootView {
    pub root_id: String,
    pub name: String,
    pub path: String,
    /// "folder" or "file".
    pub kind: String,
    /// "VIEW" or "EDIT".
    pub access_mode: String,
    /// Folders only: whether nested folders are included.
    pub recursive: bool,
    /// Paused resources stay granted but refuse new reads and writes.
    pub paused: bool,
    /// The approved object is no longer at its recorded path.
    pub missing: bool,
    pub file_count: i64,
    pub granted_at: i64,
    pub verified_at: Option<i64>,
}


#[derive(Serialize, Clone, Debug, PartialEq, Eq)]
pub struct IndexState {
    pub root_id: String,
    pub files: i64,
    pub updated_at: i64,
    pub bytes: i64,
    pub revision_sum: i64,
    pub mtime_sum: i64,
    pub epoch: i64,
}

/// A cheap fingerprint of the indexed state of one share. It lets clients
/// notice external filesystem changes without downloading a whole folder every
/// few seconds. This is a freshness hint, not an integrity proof: content is
/// still verified by hash wherever bytes are read or written.
pub fn root_index_state(root_id: &str) -> Result<IndexState> {
    let conn = db::db().read()?;
    let (files, updated_at, bytes, revision_sum, mtime_sum): (i64, i64, i64, i64, i64) = conn
        .query_row(
            "SELECT COALESCE(SUM(CASE WHEN deleted = 0 THEN 1 ELSE 0 END), 0), COALESCE(MAX(updated_at), 0), COALESCE(SUM(size), 0), COALESCE(SUM(rev), 0), COALESCE(SUM(mtime), 0)
             FROM files WHERE root_id = ?1",
            params![root_id],
            |row| Ok((row.get(0)?, row.get(1)?, row.get(2)?, row.get(3)?, row.get(4)?)),
        )
        .context("reading workspace index freshness")?;
    let epoch = conn
        .query_row(
            "SELECT COALESCE((SELECT epoch FROM index_epochs WHERE root_id = ?1), 0)",
            params![root_id],
            |row| row.get(0),
        )
        .context("reading workspace index epoch")?;
    Ok(IndexState {
        root_id: root_id.to_string(),
        files,
        updated_at,
        bytes,
        revision_sum,
        mtime_sum,
        epoch,
    })
}

#[derive(Serialize, Clone)]
pub struct Entry {
    pub kind: String,
    pub name: String,
    pub rel_path: String,
    pub file_id: Option<String>,
    pub size: i64,
    pub rev: i64,
    pub content_hash: Option<String>,
    pub mtime: i64,
    pub editable: bool,
    /// Content family, independent of whether it can be edited here:
    /// text, markdown, json, xml, pdf, word, rtf, image, audio, video, binary.
    pub capability: String,
    pub mime: String,
    /// The file is still known to the workspace but is gone from disk.
    pub missing: bool,
}

#[derive(Serialize)]
pub struct SkippedGrant {
    pub path: String,
    pub reason: String,
}

/// Result of adding one or more picks. Every selected item is accounted for:
/// an item is either added or explained in `skipped`, never silently dropped.
#[derive(Serialize)]
pub struct GrantReport {
    pub added: Vec<RootView>,
    pub skipped: Vec<SkippedGrant>,
}

#[derive(Serialize)]
pub struct ResourceDevice {
    pub device_id: String,
    pub name: String,
    pub paired_at: i64,
    pub revoked: bool,
    pub allowed: bool,
}

#[derive(Serialize)]
pub struct ScanSummary {
    pub roots: i64,
    pub files: i64,
    pub changed: i64,
    pub removed: i64,
    pub errors: Vec<String>,
}

pub fn list_roots() -> Result<Vec<RootView>> {
    let conn = db::db().read()?;
    let mut stmt = conn.prepare(
        "SELECT r.id, r.name, r.path, r.kind, r.access_mode, r.recursive, r.paused, r.granted_at, r.verified_at,
                (SELECT COUNT(*) FROM files f WHERE f.root_id = r.id AND f.deleted = 0)
         FROM roots r
         ORDER BY CASE WHEN r.kind = 'folder' THEN 0 ELSE 1 END, r.name COLLATE NOCASE",
    )?;
    let rows = stmt.query_map([], |row| {
        let path = crate::paths::display_path(&row.get::<_, String>(2)?);
        let kind: String = row.get(3)?;
        let present = if kind == "file" {
            Path::new(&path).is_file()
        } else {
            Path::new(&path).is_dir()
        };
        Ok(RootView {
            root_id: row.get(0)?,
            name: row.get(1)?,
            path,
            kind,
            access_mode: row.get(4)?,
            recursive: row.get::<_, i64>(5)? != 0,
            paused: row.get::<_, i64>(6)? != 0,
            missing: !present,
            file_count: row.get(9)?,
            granted_at: row.get(7)?,
            verified_at: row.get(8)?,
        })
    })?;
    Ok(rows.filter_map(|r| r.ok()).collect())
}

/// True when this device may read the resource at all. Paused and explicitly
/// denied resources are refused on every endpoint, not just hidden in the UI.
pub fn device_can_access(root_id: &str, device_id: &str) -> bool {
    let Ok(conn) = db::db().read() else {
        return false;
    };
    let paused: Option<i64> = conn
        .query_row("SELECT paused FROM roots WHERE id = ?1", [root_id], |r| {
            r.get(0)
        })
        .ok();
    if paused.unwrap_or(1) != 0 {
        return false;
    }
    let denied: i64 = conn
        .query_row(
            "SELECT allowed FROM resource_devices WHERE root_id = ?1 AND device_id = ?2",
            params![root_id, device_id],
            |r| r.get(0),
        )
        .unwrap_or(1);
    denied != 0
}

/// True when this device may change at least one active share. Host-wide
/// maintenance actions use this as their privilege boundary; a view-only
/// device must not consume PC resources by starting backup work.
pub fn device_can_edit_anything(device_id: &str) -> bool {
    list_roots()
        .map(|roots| {
            roots.iter().any(|root| {
                device_can_access(&root.root_id, device_id) && root_edit_allowed(&root.root_id)
            })
        })
        .unwrap_or(false)
}

/// Editing requires the resource itself to be in "View and edit" mode and
/// active. Per-format editability is checked separately.
pub fn root_edit_allowed(root_id: &str) -> bool {
    let Ok(conn) = db::db().read() else {
        return false;
    };
    conn.query_row(
        "SELECT access_mode, paused FROM roots WHERE id = ?1",
        [root_id],
        |r| Ok((r.get::<_, String>(0)?, r.get::<_, i64>(1)?)),
    )
    .map(|(mode, paused)| mode == "EDIT" && paused == 0)
    .unwrap_or(false)
}

pub fn set_access_mode(root_id: &str, mode: &str) -> Result<()> {
    let mode = mode.to_uppercase();
    if mode != "VIEW" && mode != "EDIT" {
        anyhow::bail!("access mode must be VIEW or EDIT");
    }
    let conn = db::db().conn();
    let changed = conn.execute(
        "UPDATE roots SET access_mode = ?1 WHERE id = ?2",
        params![mode, root_id],
    )?;
    if changed == 0 {
        anyhow::bail!("resource not found");
    }
    Ok(())
}

pub fn set_paused(root_id: &str, paused: bool) -> Result<()> {
    let conn = db::db().conn();
    let changed = conn.execute(
        "UPDATE roots SET paused = ?1 WHERE id = ?2",
        params![if paused { 1 } else { 0 }, root_id],
    )?;
    if changed == 0 {
        anyhow::bail!("resource not found");
    }
    Ok(())
}

pub fn set_device_access(root_id: &str, device_id: &str, allowed: bool) -> Result<()> {
    let conn = db::db().conn();
    let exists: i64 = conn.query_row(
        "SELECT COUNT(*) FROM devices WHERE device_id = ?1 AND revoked_at IS NULL",
        [device_id],
        |r| r.get(0),
    )?;
    if exists == 0 {
        anyhow::bail!("device is not paired");
    }
    conn.execute(
        "INSERT INTO resource_devices (root_id, device_id, allowed, updated_at)
         VALUES (?1, ?2, ?3, ?4)
         ON CONFLICT(root_id, device_id) DO UPDATE SET allowed = excluded.allowed, updated_at = excluded.updated_at",
        params![root_id, device_id, if allowed { 1 } else { 0 }, db::now_ms()],
    )?;
    Ok(())
}

pub fn resource_devices(root_id: &str) -> Result<Vec<ResourceDevice>> {
    let conn = db::db().read()?;
    let mut stmt = conn.prepare(
        "SELECT d.device_id, d.name, d.paired_at, d.revoked_at,
                COALESCE(rd.allowed, 1)
         FROM devices d
         LEFT JOIN resource_devices rd ON rd.device_id = d.device_id AND rd.root_id = ?1
         ORDER BY d.revoked_at IS NOT NULL, d.paired_at DESC",
    )?;
    let rows = stmt.query_map([root_id], |row| {
        Ok(ResourceDevice {
            device_id: row.get(0)?,
            name: row.get(1)?,
            paired_at: row.get(2)?,
            revoked: row.get::<_, Option<i64>>(3)?.is_some(),
            allowed: row.get::<_, i64>(4)? != 0,
        })
    })?;
    Ok(rows.filter_map(|r| r.ok()).collect())
}

/// Content family used by both apps to describe a file honestly. This never
/// filters a listing: an unknown file is still shown, as `binary`.
pub fn capability_for(name: &str) -> &'static str {
    let ext = Path::new(name)
        .extension()
        .map(|e| e.to_string_lossy().to_lowercase())
        .unwrap_or_default();
    const IMAGE: &[&str] = &[
        "png", "jpg", "jpeg", "webp", "gif", "bmp", "svg", "tif", "tiff", "heic",
    ];
    const AUDIO: &[&str] = &["mp3", "wav", "m4a", "flac", "ogg", "aac"];
    const VIDEO: &[&str] = &["mp4", "mkv", "mov", "webm", "avi", "m4v"];
    if ext == "md" || ext == "markdown" || ext == "mdx" {
        "markdown"
    } else if ext == "json" || ext == "jsonc" {
        "json"
    } else if ext == "xml" || ext == "html" || ext == "htm" || ext == "xhtml" {
        "xml"
    } else if ext == "pdf" {
        "pdf"
    } else if ext == "doc" || ext == "docx" {
        "word"
    } else if ext == "xls" || ext == "xlsx" {
        "spreadsheet"
    } else if ext == "ppt" || ext == "pptx" {
        "presentation"
    } else if ext == "rtf" {
        "rtf"
    } else if IMAGE.contains(&ext.as_str()) {
        "image"
    } else if AUDIO.contains(&ext.as_str()) {
        "audio"
    } else if VIDEO.contains(&ext.as_str()) {
        "video"
    } else if is_text_editable(name, 0) {
        "text"
    } else {
        "binary"
    }
}

pub fn mime_for(name: &str) -> &'static str {
    match capability_for(name) {
        "markdown" => "text/markdown",
        "json" => "application/json",
        "xml" => "application/xml",
        "pdf" => "application/pdf",
        "word" if name.to_ascii_lowercase().ends_with(".doc") => "application/msword",
        "word" => "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
        "spreadsheet" if name.to_ascii_lowercase().ends_with(".xls") => "application/vnd.ms-excel",
        "spreadsheet" => "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
        "presentation" if name.to_ascii_lowercase().ends_with(".ppt") => "application/vnd.ms-powerpoint",
        "presentation" => "application/vnd.openxmlformats-officedocument.presentationml.presentation",
        "rtf" => "application/rtf",
        "image" => "image/*",
        "audio" => "audio/*",
        "video" => "video/*",
        "text" => "text/plain",
        _ => "application/octet-stream",
    }
}

pub fn root_path(root_id: &str) -> Result<PathBuf> {
    let conn = db::db().read()?;
    let path: String = conn
        .query_row("SELECT path FROM roots WHERE id = ?1", [root_id], |row| {
            row.get(0)
        })
        .context("root not found")?;
    Ok(PathBuf::from(path))
}

/// True when this root is a single shared file rather than a folder.
pub fn root_is_file(root_id: &str) -> bool {
    let Ok(conn) = db::db().read() else {
        return false;
    };
    conn.query_row("SELECT kind FROM roots WHERE id = ?1", [root_id], |row| {
        row.get::<_, String>(0)
    })
    .map(|kind| kind == "file")
    .unwrap_or(false)
}

/// Resolve a path for writing inside a root. A file share accepts only its own
/// file name, so a peer can never reach a sibling in the same folder.
pub fn resolve_target(root_id: &str, rel: &str, allow_missing: bool) -> Result<PathBuf> {
    let root = root_path(root_id)?;
    if root_is_file(root_id) {
        let name = root
            .file_name()
            .map(|n| n.to_string_lossy().to_string())
            .unwrap_or_default();
        if rel.replace('\\', "/") != name {
            anyhow::bail!("PATH_NOT_ALLOWED: this share exposes a single file");
        }
        if !root.is_file() && !allow_missing {
            anyhow::bail!("file is unavailable: {}", root.display());
        }
        return Ok(root);
    }
    paths::resolve_write(&root, rel)
}

/// Resolve an existing file for reading inside a root, honouring file shares.
pub fn resolve_read_target(root_id: &str, rel: &str) -> Result<PathBuf> {
    let root = root_path(root_id)?;
    if root_is_file(root_id) {
        let name = root
            .file_name()
            .map(|n| n.to_string_lossy().to_string())
            .unwrap_or_default();
        if rel.replace('\\', "/") != name {
            anyhow::bail!("PATH_NOT_ALLOWED: this share exposes a single file");
        }
        if !root.is_file() {
            anyhow::bail!("file is unavailable");
        }
        return Ok(root);
    }
    paths::resolve_read(&root, rel)
}

fn clean_path(text: &str) -> String {
    let trimmed = text.trim().trim_end_matches(['\\', '/']);
    crate::paths::display_path(trimmed)
}

fn path_eq(a: &str, b: &str) -> bool {
    clean_path(a).eq_ignore_ascii_case(&clean_path(b))
}

fn is_inside(child: &str, parent: &str) -> bool {
    let child = clean_path(child);
    let parent = clean_path(parent);
    if child.eq_ignore_ascii_case(&parent) {
        return false;
    }
    let prefix = format!("{parent}\\");
    child.to_lowercase().starts_with(&prefix.to_lowercase())
        || child
            .to_lowercase()
            .starts_with(&format!("{}/", parent.to_lowercase()))
}

/// Add a single resource with explicit properties. Used by the folder action
/// and kept as the primitive behind the multi-file action.
fn insert_grant(canonical: &Path, kind: &str, recursive: bool) -> Result<RootView> {
    let display = crate::paths::display_from_path(canonical);
    let name = canonical
        .file_name()
        .map(|n| n.to_string_lossy().to_string())
        .unwrap_or_else(|| display.clone());
    let conn = db::db().conn();
    let id = uuid::Uuid::now_v7().to_string();
    let now = db::now_ms();
    conn.execute(
        "INSERT INTO roots (id, path, name, kind, created_at, access_mode, recursive, paused, granted_at)
         VALUES (?1, ?2, ?3, ?4, ?5, 'EDIT', ?6, 0, ?5)",
        params![id, display, name, kind, now, if recursive { 1 } else { 0 }],
    )?;
    Ok(RootView {
        root_id: id,
        name,
        path: display,
        kind: kind.to_string(),
        access_mode: "EDIT".into(),
        recursive,
        paused: false,
        missing: false,
        file_count: 0,
        granted_at: now,
        verified_at: None,
    })
}

/// Add one or many individual files. A file grant covers exactly that file:
/// the containing folder and every sibling stay unauthorized.
pub fn add_files(paths: &[String]) -> Result<GrantReport> {
    let roots = list_roots()?;
    let mut report = GrantReport {
        added: Vec::new(),
        skipped: Vec::new(),
    };
    for raw in paths {
        if raw.trim().is_empty() {
            continue;
        }
        let canonical = match Path::new(raw).canonicalize() {
            Ok(path) => path,
            Err(_) => {
                report.skipped.push(SkippedGrant {
                    path: crate::paths::display_path(raw),
                    reason: "This file is no longer at that location.".into(),
                });
                continue;
            }
        };
        if !canonical.is_file() {
            report.skipped.push(SkippedGrant {
                path: crate::paths::display_from_path(&canonical),
                reason: "Only files can be added here. Use Add folder for a folder.".into(),
            });
            continue;
        }
        let display = crate::paths::display_from_path(&canonical);
        let duplicate = roots.iter().any(|r| path_eq(&r.path, &display));
        let covered = roots
            .iter()
            .find(|r| r.kind == "folder" && is_inside(&display, &r.path));
        let already_added = report.added.iter().any(|r| path_eq(&r.path, &display));
        if duplicate || already_added {
            report.skipped.push(SkippedGrant {
                path: display,
                reason: "Already approved.".into(),
            });
            continue;
        }
        if let Some(folder) = covered {
            report.skipped.push(SkippedGrant {
                path: display,
                reason: format!(
                    "Already reachable through the approved folder “{}”. A separate file grant would duplicate it.",
                    folder.name
                ),
            });
            continue;
        }
        let root = insert_grant(&canonical, "file", false)?;
        report.added.push(root);
    }
    Ok(report)
}

/// Add a folder. Nested folders are included only when `recursive` is true.
pub fn add_folder(path: &str, recursive: bool) -> Result<GrantReport> {
    let canonical = Path::new(path)
        .canonicalize()
        .with_context(|| format!("cannot open: {path}"))?;
    let display = crate::paths::display_from_path(&canonical);
    let mut report = GrantReport {
        added: Vec::new(),
        skipped: Vec::new(),
    };
    if !canonical.is_dir() {
        report.skipped.push(SkippedGrant {
            path: display,
            reason: "Only a folder can be added here. Use Add files for files.".into(),
        });
        return Ok(report);
    }
    let roots = list_roots()?;
    if let Some(existing) = roots.iter().find(|r| path_eq(&r.path, &display)) {
        report.skipped.push(SkippedGrant {
            path: display,
            reason: format!("“{}” is already approved.", existing.name),
        });
        return Ok(report);
    }
    if let Some(parent) = roots
        .iter()
        .find(|r| r.kind == "folder" && is_inside(&display, &r.path))
    {
        report.skipped.push(SkippedGrant {
            path: display,
            reason: format!(
                "Already inside the approved folder “{}”, so its contents are already reachable.",
                parent.name
            ),
        });
        return Ok(report);
    }
    if let Some(child) = roots
        .iter()
        .find(|r| r.kind == "folder" && is_inside(&r.path, &display))
    {
        report.skipped.push(SkippedGrant {
            path: display,
            reason: format!(
                "This folder contains the approved folder “{}”. Approve them separately so each grant stays explicit.",
                child.name
            ),
        });
        return Ok(report);
    }
    let root = insert_grant(&canonical, "folder", recursive)?;
    report.added.push(root);
    Ok(report)
}

/// Compatibility entry point for older callers: chooses by filesystem type.
pub fn add_root(path: &str) -> Result<RootView> {
    let canonical = Path::new(path)
        .canonicalize()
        .with_context(|| format!("cannot open: {path}"))?;
    let report = if canonical.is_dir() {
        add_folder(path, true)?
    } else if canonical.is_file() {
        add_files(&[path.to_string()])?
    } else {
        anyhow::bail!("choose a folder or a file");
    };
    report.added.into_iter().next().ok_or_else(|| {
        anyhow::anyhow!(
            "{}",
            report
                .skipped
                .first()
                .map(|s| s.reason.clone())
                .unwrap_or_else(|| "nothing was added".into())
        )
    })
}

pub fn remove_roots(root_ids: &[String]) -> Result<()> {
    let conn = db::db().conn();
    for root_id in root_ids {
        // State that pointed at those files has to go with them; otherwise a
        // pending edit for a share nobody shares any more keeps appearing in
        // Activity forever. The real documents on disk are never touched here.
        conn.execute(
            "DELETE FROM conflicts WHERE file_id IN (SELECT id FROM files WHERE root_id = ?1) OR conflict_file_id IN (SELECT id FROM files WHERE root_id = ?1)",
            [root_id],
        )?;
        conn.execute(
            "DELETE FROM ops WHERE file_id IN (SELECT id FROM files WHERE root_id = ?1)",
            [root_id],
        )?;
        conn.execute(
            "DELETE FROM file_text WHERE file_id IN (SELECT id FROM files WHERE root_id = ?1)",
            [root_id],
        )?;
        conn.execute("DELETE FROM files WHERE root_id = ?1", [root_id])?;
        conn.execute("DELETE FROM resource_devices WHERE root_id = ?1", [root_id])?;
        conn.execute("DELETE FROM roots WHERE id = ?1", [root_id])?;
    }
    drop(conn);
    // Unit tests share one process-wide database, while thumbnail tests create
    // source files outside that index. Production pruning must not race those
    // isolated renderer tests; the pruning rule itself is covered in thumbs.
    if cfg!(not(test)) {
        crate::thumbs::prune_cache_to_live_sources();
    }
    Ok(())
}

pub fn remove_root(root_id: &str) -> Result<()> {
    remove_roots(&[root_id.to_string()])
}

/// The new identity of an item after a rename or a move.
#[derive(Serialize)]
pub struct EntryChange {
    pub rel_path: String,
    pub name: String,
}

#[derive(Serialize)]
pub struct DeleteResult {
    pub name: String,
    pub kind: String,
    /// True when the bytes are in version history, so the file can be restored.
    pub restorable: bool,
}

fn normalized_rel(rel: &str) -> String {
    rel.replace('\\', "/").trim_matches('/').to_string()
}

/// Resolve a file or folder the window is allowed to change. The relative path
/// comes from the index, is re-validated, and the canonical result must stay
/// inside the approved root — the same containment rule as a read.
fn resolve_change_target(root_id: &str, rel: &str) -> Result<PathBuf> {
    if root_is_file(root_id) {
        anyhow::bail!(
            "This is a single shared file. Remove the share instead of renaming, moving or deleting it."
        );
    }
    let root = root_path(root_id)?;
    let canonical = root
        .canonicalize()
        .with_context(|| format!("The shared folder is unavailable: {}", root.display()))?;
    let rel_path = paths::validate_rel(rel)?;
    if rel_path.as_os_str().is_empty() {
        anyhow::bail!("Choose a file or folder inside the share.");
    }
    let real = canonical
        .join(&rel_path)
        .canonicalize()
        .context("That item is no longer on disk. Rescan the folder and try again.")?;
    if !real.starts_with(&canonical) || real == canonical {
        anyhow::bail!("PATH_NOT_ALLOWED: escapes approved root");
    }
    Ok(real)
}

fn file_at_path(root_id: &str, rel: &str) -> Option<FileRow> {
    let conn = db::db().read().ok()?;
    conn.query_row(
        "SELECT id, root_id, rel_path, name, size, rev, content_hash, deleted FROM files
         WHERE root_id = ?1 AND rel_path = ?2",
        params![root_id, rel],
        |row| {
            Ok(FileRow {
                id: row.get(0)?,
                root_id: row.get(1)?,
                rel_path: row.get(2)?,
                name: row.get(3)?,
                size: row.get(4)?,
                rev: row.get(5)?,
                content_hash: row.get(6)?,
                deleted: row.get::<_, i64>(7)? != 0,
            })
        },
    )
    .ok()
}

/// Carry file ids, revisions and version history across a path change. File ids
/// are what the phone and the version table reference, so a rename must not
/// look like "delete one file, create another".
fn remap_index_paths(
    root_id: &str,
    old_rel: &str,
    new_rel: &str,
    renamed_name: Option<&str>,
) -> Result<()> {
    let conn = db::db().conn();
    let dest_prefix = format!("{new_rel}/");
    let old_prefix = format!("{old_rel}/");

    let live: Vec<String> =
        match conn.prepare("SELECT rel_path FROM files WHERE root_id = ?1 AND deleted = 0") {
            Ok(mut stmt) => stmt
                .query_map([root_id], |row| row.get::<_, String>(0))
                .map(|rows| rows.filter_map(|r| r.ok()).collect())
                .unwrap_or_default(),
            Err(e) => return Err(e.into()),
        };
    if live
        .iter()
        .any(|p| p == new_rel || p.starts_with(&dest_prefix))
    {
        anyhow::bail!(
            "Another indexed item already uses that name. Rescan the folder and try again."
        );
    }

    // A row for a file that is already gone at the destination would collide
    // with the unique path index; it is stale by definition and is dropped.
    let gone: Vec<(String, String)> =
        match conn.prepare("SELECT id, rel_path FROM files WHERE root_id = ?1 AND deleted = 1") {
            Ok(mut stmt) => stmt
                .query_map([root_id], |row| Ok((row.get(0)?, row.get(1)?)))
                .map(|rows| rows.filter_map(|r| r.ok()).collect())
                .unwrap_or_default(),
            Err(_) => Vec::new(),
        };
    for (id, path) in gone {
        if path == new_rel || path.starts_with(&dest_prefix) {
            remove_text_index(&conn, &id);
            let _ = conn.execute("DELETE FROM files WHERE id = ?1", [&id]);
        }
    }

    let rows: Vec<(String, String)> =
        match conn.prepare("SELECT id, rel_path FROM files WHERE root_id = ?1") {
            Ok(mut stmt) => stmt
                .query_map([root_id], |row| Ok((row.get(0)?, row.get(1)?)))
                .map(|rows| rows.filter_map(|r| r.ok()).collect())
                .unwrap_or_default(),
            Err(e) => return Err(e.into()),
        };
    for (id, path) in rows {
        let next = if path == old_rel {
            Some(new_rel.to_string())
        } else {
            path.strip_prefix(&old_prefix)
                .map(|rest| format!("{new_rel}/{rest}"))
        };
        let Some(next) = next else { continue };
        let result = if path == old_rel {
            match renamed_name {
                Some(name) => conn.execute(
                    "UPDATE files SET rel_path = ?1, name = ?2, updated_at = ?3 WHERE id = ?4",
                    params![next, name, db::now_ms(), id],
                ),
                None => conn.execute(
                    "UPDATE files SET rel_path = ?1, updated_at = ?2 WHERE id = ?3",
                    params![next, db::now_ms(), id],
                ),
            }
        } else {
            conn.execute(
                "UPDATE files SET rel_path = ?1, updated_at = ?2 WHERE id = ?3",
                params![next, db::now_ms(), id],
            )
        };
        let extension_changed = path == old_rel
            && Path::new(&path).extension() != Path::new(&next).extension();
        result?;
        // Renaming notes.txt to notes.bin changes whether those bytes are a
        // searchable document at all. Drop the old index row; the next scan
        // rebuilds it only when the new extension is genuinely searchable.
        if extension_changed {
            remove_text_index(&conn, &id);
        }
    }
    Ok(())
}

/// Rename a file or folder in place. The name rules are the same ones the host
/// applies to a phone-created file, so Explorer and the phone agree on what a
/// legal name is.
pub fn rename_entry(root_id: &str, rel_path: &str, new_name: &str) -> Result<EntryChange> {
    if !root_edit_allowed(root_id) {
        anyhow::bail!("This share is View only or paused. Change its access in Settings first.");
    }
    let new_name = new_name.trim();
    if let Some(detail) = crate::ops::validate_new_name(new_name) {
        anyhow::bail!("{detail}");
    }
    let old_rel = normalized_rel(rel_path);
    let source = resolve_change_target(root_id, &old_rel)?;
    let old_name = source
        .file_name()
        .map(|n| n.to_string_lossy().to_string())
        .context("That item has no name.")?;
    if old_name == new_name {
        return Ok(EntryChange {
            rel_path: old_rel,
            name: old_name,
        });
    }
    let parent = source.parent().context("That item has no parent folder.")?;
    let target = parent.join(new_name);
    // NTFS is case-insensitive, so a case-only rename cannot go straight to a
    // name that already "exists" as the same entry. Step through a temp name.
    let case_only = new_name.eq_ignore_ascii_case(&old_name);
    if target.exists() && !case_only {
        anyhow::bail!("An item with that name already exists here.");
    }
    if case_only && target.exists() {
        let temp = parent.join(format!(".dw-rename-{}.tmp", uuid::Uuid::now_v7()));
        std::fs::rename(&source, &temp).context("Windows refused the rename.")?;
        if let Err(error) = std::fs::rename(&temp, &target) {
            let _ = std::fs::rename(&temp, &source);
            return Err(error).context("Windows refused the rename.");
        }
    } else {
        std::fs::rename(&source, &target)
            .context("Windows refused the rename. The item may be open in another app.")?;
    }
    util::flush_dir(parent);
    let parent_rel = old_rel
        .rsplit_once('/')
        .map(|(p, _)| p.to_string())
        .unwrap_or_default();
    let new_rel = if parent_rel.is_empty() {
        new_name.to_string()
    } else {
        format!("{parent_rel}/{new_name}")
    };
    remap_index_paths(root_id, &old_rel, &new_rel, Some(new_name))?;
    Ok(EntryChange {
        rel_path: new_rel,
        name: new_name.to_string(),
    })
}

/// Move a file or folder to another folder inside the same share.
pub fn move_entry(root_id: &str, rel_path: &str, dest_dir: &str) -> Result<EntryChange> {
    if !root_edit_allowed(root_id) {
        anyhow::bail!("This share is View only or paused. Change its access in Settings first.");
    }
    let old_rel = normalized_rel(rel_path);
    let source = resolve_change_target(root_id, &old_rel)?;
    let name = source
        .file_name()
        .map(|n| n.to_string_lossy().to_string())
        .context("That item has no name.")?;
    let parent = source.parent().context("That item has no parent folder.")?;
    let dest_rel = normalized_rel(dest_dir);
    if paths::validate_rel(&dest_rel).is_err() {
        anyhow::bail!("The destination must be inside the shared folder.");
    }
    let root = root_path(root_id)?;
    let dest = paths::resolve_dir(&root, &dest_rel)
        .context("That destination folder no longer exists.")?;
    if dest == parent {
        return Ok(EntryChange {
            rel_path: old_rel,
            name,
        });
    }
    if source.is_dir() && (dest == source || dest.starts_with(&source)) {
        anyhow::bail!("A folder cannot be moved inside itself.");
    }
    let target = dest.join(&name);
    if target.exists() {
        anyhow::bail!("The destination already has an item named {name}.");
    }
    std::fs::rename(&source, &target)
        .context("Windows refused the move. The item may be open in another app.")?;
    util::flush_dir(&dest);
    util::flush_dir(parent);
    let new_rel = if dest_rel.is_empty() {
        name.clone()
    } else {
        format!("{dest_rel}/{name}")
    };
    remap_index_paths(root_id, &old_rel, &new_rel, None)?;
    Ok(EntryChange {
        rel_path: new_rel,
        name,
    })
}

/// Copy a file or folder to another folder inside the same share. The PC makes
/// the copy, so the bytes never travel to the phone and back.
pub fn copy_entry(
    root_id: &str,
    rel_path: &str,
    dest_dir: &str,
    new_name: &str,
) -> Result<EntryChange> {
    if !root_edit_allowed(root_id) {
        anyhow::bail!("This share is View only or paused. Change its access in Settings first.");
    }
    let source_rel = normalized_rel(rel_path);
    let source = resolve_change_target(root_id, &source_rel)?;
    let new_name = new_name.trim();
    if let Some(detail) = crate::ops::validate_new_name(new_name) {
        anyhow::bail!("{detail}");
    }
    let dest_rel = normalized_rel(dest_dir);
    if paths::validate_rel(&dest_rel).is_err() {
        anyhow::bail!("The destination must be inside the shared folder.");
    }
    let root = root_path(root_id)?;
    let dest = paths::resolve_dir(&root, &dest_rel)
        .context("That destination folder no longer exists.")?;
    if source.is_dir() && (dest == source || dest.starts_with(&source)) {
        anyhow::bail!("A folder cannot be copied into itself.");
    }
    let target = dest.join(new_name);
    if target.exists() {
        anyhow::bail!("That name is already used in that folder.");
    }
    if source.is_dir() {
        copy_dir_atomically(&source, &target)?;
    } else {
        std::fs::copy(&source, &target)
            .context("Windows refused the copy. The file may be open in another app.")?;
    }
    util::flush_dir(&dest);
    let new_rel = if dest_rel.is_empty() {
        new_name.to_string()
    } else {
        format!("{dest_rel}/{new_name}")
    };
    index_copied_files(root_id, &target, &new_rel)?;
    Ok(EntryChange {
        rel_path: new_rel,
        name: new_name.to_string(),
    })
}

/// Build a folder copy beside its destination first. The public target appears
/// only after the recursive copy succeeds, so a failed copy cannot masquerade
/// as a smaller complete duplicate. The staging name is hidden and therefore
/// ignored by the workspace scan; an interrupted process may leave it behind,
/// but never under the user's chosen copy name.
fn copy_dir_atomically(source: &Path, target: &Path) -> Result<()> {
    let parent = target.parent().context("That copy has no parent folder.")?;
    let staging = parent.join(format!(".docworkspace-copy-{}", uuid::Uuid::now_v7()));
    let copied = copy_dir_recursive(source, &staging);
    if let Err(error) = copied {
        let _ = std::fs::remove_dir_all(&staging);
        return Err(error);
    }
    if target.exists() {
        let _ = std::fs::remove_dir_all(&staging);
        anyhow::bail!("A copy named {} appeared while the folder was being copied.", target.file_name().map(|n| n.to_string_lossy()).unwrap_or_default());
    }
    if let Err(error) = std::fs::rename(&staging, target) {
        let _ = std::fs::remove_dir_all(&staging);
        return Err(error).context("Windows refused to finish the copied folder.");
    }
    util::flush_dir(parent);
    Ok(())
}

fn copy_dir_recursive(source: &Path, target: &Path) -> Result<()> {
    std::fs::create_dir(target).context("Windows refused to create the copied folder.")?;
    for entry in std::fs::read_dir(source).context("The folder cannot be read.")? {
        let entry = entry.context("The folder cannot be read.")?;
        let file_type = entry.file_type().context("A file in that folder cannot be identified.")?;
        if file_type.is_symlink() {
            anyhow::bail!("Links inside folders are not copied. Copy the real item instead.");
        }
        let from = entry.path();
        let to = target.join(entry.file_name());
        if file_type.is_dir() {
            copy_dir_recursive(&from, &to)?;
        } else {
            std::fs::copy(&from, &to).context("Windows refused to copy a file in that folder.")?;
        }
    }
    util::flush_dir(target);
    Ok(())
}

/// Put the copied bytes in the index immediately, so the folder list the phone
/// reloads already knows their size, hash and revision.
fn index_copied_files(root_id: &str, target: &Path, new_rel: &str) -> Result<()> {
    let mut files: Vec<(PathBuf, String)> = Vec::new();
    if target.is_file() {
        files.push((target.to_path_buf(), new_rel.to_string()));
    } else {
        for entry in walkdir::WalkDir::new(target).follow_links(false) {
            let entry = match entry {
                Ok(e) => e,
                Err(_) => continue,
            };
            if !entry.file_type().is_file() {
                continue;
            }
            let rel = match paths::rel_from_canonical_root(target, entry.path()) {
                Ok(rel) => rel,
                Err(_) => continue,
            };
            files.push((entry.path().to_path_buf(), format!("{new_rel}/{rel}")));
        }
    }
    for (path, rel) in files {
        let size = std::fs::metadata(&path).map(|m| m.len() as i64).unwrap_or(0);
        let hash = util::blake3_file(&path).context("The copy cannot be read back.")?;
        register_new_file(root_id, &rel, size, &hash)?;
    }
    Ok(())
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub(crate) struct FolderTreeSummary {
    pub file_count: i64,
    pub folder_count: i64,
    pub total_bytes: i64,
    pub link_count: i64,
}

fn unknown_folder_tree_summary() -> FolderTreeSummary {
    FolderTreeSummary {
        file_count: -1,
        folder_count: -1,
        total_bytes: -1,
        link_count: -1,
    }
}

pub(crate) fn folder_tree_summary(root: &Path) -> Result<FolderTreeSummary> {
    let mut summary = FolderTreeSummary {
        file_count: 0,
        folder_count: 0,
        total_bytes: 0,
        link_count: 0,
    };
    for item in walkdir::WalkDir::new(root).follow_links(false).min_depth(1) {
        let entry = item.context("Windows refused to read part of the folder.")?;
        let file_type = entry.file_type();
        if file_type.is_symlink() {
            summary.link_count += 1;
        } else if file_type.is_dir() {
            summary.folder_count += 1;
        } else if file_type.is_file() {
            summary.file_count += 1;
            summary.total_bytes += entry.metadata().map(|m| m.len() as i64).unwrap_or(0);
        }
    }
    Ok(summary)
}

/// Move a whole tree with the filesystem's atomic same-volume rename. A
/// cross-volume copy-plus-delete fallback is deliberately not used for custody
/// moves: a file created after the copy pass but before source removal could be
/// lost, and refusing the move is safer than approximating deletion safety.
pub(crate) fn move_tree_preserving(source: &Path, target: &Path) -> Result<()> {
    if target.exists() {
        anyhow::bail!("the destination already exists");
    }
    if let Some(parent) = target.parent() {
        std::fs::create_dir_all(parent)?;
    }
    std::fs::rename(source, target).context(
        "Windows could not move this folder safely.",
    )?;
    if let Some(parent) = target.parent() {
        util::flush_dir(parent);
    }
    Ok(())
}

pub(crate) fn folder_recovery_paths(_root_id: &str, deletion_id: &str) -> (PathBuf, PathBuf) {
    let base = db::folder_deletions_dir().join(deletion_id);
    (base.clone(), base.join("tree"))
}

/// Host recovery storage is preferred because it is outside the shared tree.
/// Windows users often share a second drive while application data stays on
/// C:, and a rename cannot cross that boundary. The fallback sibling is still
/// outside the approved folder but on the same filesystem, so custody can move
/// atomically instead of using a racy copy-plus-delete approximation.
fn fallback_folder_recovery_paths(root_id: &str, deletion_id: &str) -> Option<(PathBuf, PathBuf)> {
    let root = root_path(root_id).ok()?.canonicalize().ok()?;
    let base = root
        .parent()?
        .join(".docworkspace-folder-recovery")
        .join(deletion_id);
    Some((base.clone(), base.join("tree")))
}

pub(crate) fn folder_recovery_candidates(root_id: &str, deletion_id: &str) -> Vec<PathBuf> {
    let (_host_base, host_tree) = folder_recovery_paths(root_id, deletion_id);
    let mut candidates = vec![host_tree];
    if let Some((_base, fallback_tree)) = fallback_folder_recovery_paths(root_id, deletion_id) {
        if !candidates.contains(&fallback_tree) {
            candidates.push(fallback_tree);
        }
    }
    candidates
}

fn recorded_folder_recovery_path(deletion_id: &str) -> Option<PathBuf> {
    let conn = db::db().read().ok()?;
    let path: String = conn
        .query_row(
            "SELECT recovery_path FROM folder_deletions WHERE id = ?1",
            [deletion_id],
            |row| row.get(0),
        )
        .ok()?;
    Some(PathBuf::from(path))
}

fn update_folder_recovery_path(deletion_id: &str, recovery_path: &Path) -> Result<()> {
    let conn = db::db().conn();
    conn.execute(
        "UPDATE folder_deletions SET recovery_path = ?1, updated_at = ?2 WHERE id = ?3",
        params![
            recovery_path.to_string_lossy().to_string(),
            db::now_ms(),
            deletion_id
        ],
    )?;
    Ok(())
}

#[cfg(windows)]
fn hide_fallback_recovery_root(root_id: &str) {
    if let Some(root) = root_path(root_id)
        .ok()
        .and_then(|path| path.canonicalize().ok())
        .and_then(|path| path.parent().map(|parent| parent.join(".docworkspace-folder-recovery")))
    {
        let _ = std::process::Command::new("attrib")
            .arg("+H")
            .arg(root)
            .status();
    }
}

#[cfg(not(windows))]
fn hide_fallback_recovery_root(_root_id: &str) {}

fn write_folder_delete_intent(
    deletion_id: &str,
    root_id: &str,
    rel: &str,
    name: &str,
    recovery_path: &Path,
    summary: FolderTreeSummary,
    device_id: &str,
) -> Result<()> {
    let conn = db::db().conn();
    conn.execute(
        "INSERT INTO folder_deletions
         (id, root_id, rel_path, name, recovery_path, file_count, folder_count, total_bytes,
          link_count, state, device_id, created_at, updated_at)
         VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?11, 'PREPARING', ?9, ?10, ?10)
         ON CONFLICT(id) DO UPDATE SET
           root_id = excluded.root_id,
           rel_path = excluded.rel_path,
           name = excluded.name,
           recovery_path = excluded.recovery_path,
           file_count = excluded.file_count,
           folder_count = excluded.folder_count,
           total_bytes = excluded.total_bytes,
           link_count = excluded.link_count,
           state = 'PREPARING',
           device_id = excluded.device_id,
           updated_at = excluded.updated_at",
        params![
            deletion_id,
            root_id,
            rel,
            name,
            recovery_path.to_string_lossy().to_string(),
            summary.file_count,
            summary.folder_count,
            summary.total_bytes,
            device_id,
            db::now_ms(),
            summary.link_count,
        ],
    )?;
    Ok(())
}

fn update_folder_delete_summary(deletion_id: &str, summary: FolderTreeSummary) -> Result<()> {
    let conn = db::db().conn();
    conn.execute(
        "UPDATE folder_deletions
            SET file_count = ?1, folder_count = ?2, total_bytes = ?3, link_count = ?4, updated_at = ?5
          WHERE id = ?6",
        params![
            summary.file_count,
            summary.folder_count,
            summary.total_bytes,
            summary.link_count,
            db::now_ms(),
            deletion_id
        ],
    )?;
    Ok(())
}

fn mark_folder_delete_failed(deletion_id: &str) {
    if let Ok(conn) = db::db().read() {
        let _ = conn.execute(
            "UPDATE folder_deletions SET state = 'FAILED', updated_at = ?1 WHERE id = ?2",
            params![db::now_ms(), deletion_id],
        );
    }
}

fn mark_folder_delete_held(deletion_id: &str) -> Result<()> {
    let conn = db::db().conn();
    conn.execute(
        "UPDATE folder_deletions SET state = 'HELD', updated_at = ?1 WHERE id = ?2",
        params![db::now_ms(), deletion_id],
    )?;
    Ok(())
}

fn mark_indexed_folder_deleted(root_id: &str, rel: &str) {
    let conn = db::db().conn();
    let prefix = format!("{rel}/");
    let ids: Vec<String> = match conn.prepare(
        "SELECT id FROM files WHERE root_id = ?1 AND deleted = 0 AND (rel_path = ?2 OR substr(rel_path, 1, length(?3)) = ?3)",
    ) {
        Ok(mut stmt) => stmt
            .query_map(params![root_id, rel, prefix], |row| row.get::<_, String>(0))
            .map(|rows| rows.filter_map(|row| row.ok()).collect())
            .unwrap_or_default(),
        Err(_) => Vec::new(),
    };
    for id in ids {
        let _ = conn.execute(
            "UPDATE files SET deleted = 1, deleted_kind = 'api', updated_at = ?1 WHERE id = ?2",
            params![db::now_ms(), id],
        );
        remove_text_index(&conn, &id);
    }
}

fn delete_folder_with_recovery(
    root_id: &str,
    rel: &str,
    source: &Path,
    name: String,
    parent: &Path,
    deletion_id: &str,
    device_id: &str,
) -> Result<DeleteResult> {
    // Counting is recovery metadata, not a precondition for custody. Walking a
    // huge or partly unreadable tree before rename would make an otherwise
    // atomic delete slow or impossible; the shape is counted best-effort after
    // the tree is already safe in recovery.
    let summary = unknown_folder_tree_summary();
    let candidates = folder_recovery_candidates(root_id, deletion_id);
    let recorded = recorded_folder_recovery_path(deletion_id);
    let mut recovery_tree = recorded
        .filter(|path| candidates.contains(path))
        .or_else(|| candidates.iter().find(|path| path.is_dir()).cloned())
        .or_else(|| candidates.first().cloned())
        .context("folder recovery has no safe destination")?;
    write_folder_delete_intent(
        deletion_id,
        root_id,
        rel,
        &name,
        &recovery_tree,
        summary,
        device_id,
    )?;

    if recovery_tree.exists() {
        // The custody move is rename-only. A present recovery tree is therefore
        // complete; it can never be a partially copied tree. If something now
        // exists at the original path it is newer user work, not residue that
        // recovery is allowed to remove.
        if source.exists() {
            anyhow::bail!(
                "The folder is already in recovery, but something new now exists at its original location. Move or rename that item before retrying."
            );
        }
    } else {
        let primary = recovery_tree.clone();
        let mut moved_to = None;
        let mut first_error = None;
        for candidate in candidates {
            if candidate != recovery_tree {
                update_folder_recovery_path(deletion_id, &candidate)?;
            }
            match move_tree_preserving(source, &candidate) {
                Ok(()) => {
                    moved_to = Some(candidate);
                    break;
                }
                Err(error) => {
                    if first_error.is_none() {
                        first_error = Some(format!("{error:#}"));
                    }
                }
            }
        }
        let Some(destination) = moved_to else {
            mark_folder_delete_failed(deletion_id);
            anyhow::bail!(
                "Windows could not move this folder into recovery safely. This attempt deleted nothing; another device may already have moved it. {}",
                first_error.unwrap_or_else(|| "No recovery location was available.".to_string())
            );
        };
        if destination != primary {
            hide_fallback_recovery_root(root_id);
        }
        recovery_tree = destination;
    }

    if let Ok(final_summary) = folder_tree_summary(&recovery_tree) {
        let _ = update_folder_delete_summary(deletion_id, final_summary);
    }
    mark_folder_delete_held(deletion_id)?;
    // The recovery tree is the byte-level source of truth. Index rows are only
    // browse/search state, so reconcile them best-effort here and let the scan
    // correct any remnant rather than pretending a completed disk move failed.
    mark_indexed_folder_deleted(root_id, rel);
    util::flush_dir(parent);
    Ok(DeleteResult {
        name,
        kind: "folder".into(),
        restorable: true,
    })
}

/// Delete a file, keeping its current bytes in version history so the existing
/// restore path can bring it back. Folders are moved whole into host-managed
/// recovery storage so recursive deletion never needs to destroy bytes first.
pub fn delete_entry(root_id: &str, rel_path: &str) -> Result<DeleteResult> {
    delete_entry_internal(
        root_id,
        rel_path,
        &uuid::Uuid::now_v7().to_string(),
        HOST_DEVICE_ID,
    )
}

/// Operation-scoped deletion keeps one deterministic recovery id. Replaying
/// the same durable intent after a lost reply can finish interrupted cleanup
/// instead of creating a second independent recovery copy.
pub fn delete_entry_for_op(
    root_id: &str,
    rel_path: &str,
    op_id: &str,
    device_id: &str,
) -> Result<DeleteResult> {
    delete_entry_internal(root_id, rel_path, op_id, device_id)
}

fn delete_entry_internal(
    root_id: &str,
    rel_path: &str,
    deletion_id: &str,
    device_id: &str,
) -> Result<DeleteResult> {
    if !root_edit_allowed(root_id) {
        anyhow::bail!("This share is View only or paused. Change its access in Settings first.");
    }
    let rel = normalized_rel(rel_path);
    let source = resolve_change_target(root_id, &rel)?;
    let name = source
        .file_name()
        .map(|n| n.to_string_lossy().to_string())
        .context("That item has no name.")?;
    let parent = source.parent().context("That item has no parent folder.")?;
    if source.is_dir() {
        return delete_folder_with_recovery(
            root_id,
            &rel,
            &source,
            name,
            parent,
            deletion_id,
            device_id,
        );
    }
    let row = file_at_path(root_id, &rel);
    let restorable = match &row {
        Some(file) => {
            store_delete_version_file(&file.id, file.rev, &file.content_hash, file.size, &source)?
        }
        None => false,
    };
    std::fs::remove_file(&source)
        .context("Windows refused to delete the file. It may be open in another app.")?;
    if let Some(file) = row {
        let conn = db::db().conn();
        let _ = conn.execute(
            "UPDATE files SET deleted = 1, deleted_kind = 'api', updated_at = ?1 WHERE id = ?2",
            params![db::now_ms(), file.id],
        );
        remove_text_index(&conn, &file.id);
    }
    util::flush_dir(parent);
    Ok(DeleteResult {
        name,
        kind: "file".into(),
        restorable,
    })
}

/// Proves, from the disk alone, that a rename, move or delete which never
/// reached a terminal ledger state actually happened — and repairs the index
/// path if the crash left it stale.
///
/// The proof is the absence of the source plus the presence of the exact
/// target. Nothing is claimed while the source is still where it was: that
/// means the change never started, and the caller must run it normally.
pub fn prove_entry_change(
    root_id: &str,
    kind: &str,
    rel_path: &str,
    dest_dir: &str,
    new_name: &str,
    op_id: &str,
) -> Result<Option<serde_json::Value>> {
    if root_is_file(root_id) || !matches!(kind, "rename" | "move" | "delete" | "copy") {
        return Ok(None);
    }
    let rel = normalized_rel(rel_path);
    if rel.is_empty() || paths::validate_rel(&rel).is_err() {
        return Ok(None);
    }
    let Ok(root) = root_path(root_id) else {
        return Ok(None);
    };
    let Ok(canonical) = root.canonicalize() else {
        return Ok(None);
    };
    let source = canonical.join(&rel);
    // A copy leaves its source in place, so its proof is the target instead.
    // Nothing to prove while the source itself is missing: the copy could not
    // have run.
    if kind == "copy" {
        if !source.exists() {
            return Ok(None);
        }
        let name = new_name.trim();
        if name.is_empty() {
            return Ok(None);
        }
        let dest_rel = normalized_rel(dest_dir);
        let Ok(dest) = paths::resolve_dir(&root, &dest_rel) else {
            return Ok(None);
        };
        let target = dest.join(name);
        if !target.exists() {
            return Ok(None);
        }
        let new_rel = if dest_rel.is_empty() {
            name.to_string()
        } else {
            format!("{dest_rel}/{name}")
        };
        // The bytes are there but the ledger never recorded them: index the
        // copy that the disk already holds, instead of claiming nothing.
        if file_at_path(root_id, &new_rel).is_none() && index_copied_files(root_id, &target, &new_rel).is_err()
        {
            return Ok(None);
        }
        return Ok(Some(serde_json::json!({
            "rel_path": new_rel, "name": name, "kind": "copy",
        })));
    }
    // Still in place: the disk refuses to prove anything, so the caller runs
    // the change as a first attempt.
    if source.exists() {
        return Ok(None);
    }

    match kind {
        "rename" | "move" => {
            let name = if kind == "rename" {
                new_name.trim().to_string()
            } else {
                rel.rsplit('/').next().unwrap_or_default().to_string()
            };
            if name.is_empty() {
                return Ok(None);
            }
            let parent_rel = if kind == "rename" {
                rel.rsplit_once('/')
                    .map(|(p, _)| p.to_string())
                    .unwrap_or_default()
            } else {
                normalized_rel(dest_dir)
            };
            let parent = if parent_rel.is_empty() {
                canonical.clone()
            } else {
                match canonical.join(&parent_rel).canonicalize() {
                    Ok(parent) => parent,
                    Err(_) => return Ok(None),
                }
            };
            if !parent.starts_with(&canonical) || parent == source {
                return Ok(None);
            }
            let target = parent.join(&name);
            if !target.exists() {
                return Ok(None);
            }
            let new_rel = if parent_rel.is_empty() {
                name.clone()
            } else {
                format!("{parent_rel}/{name}")
            };
            // A scan may already have moved the rows. Remapping twice would
            // collide with the row that is already at the target, so only do
            // it when the old path is still what the index holds.
            if index_has_live_path(root_id, &rel) {
                if remap_index_paths(
                    root_id,
                    &rel,
                    &new_rel,
                    if kind == "rename" { Some(&name) } else { None },
                )
                .is_err()
                {
                    return Ok(None);
                }
            }
            Ok(Some(serde_json::json!({
                "rel_path": new_rel, "name": name, "kind": kind,
            })))
        }
        _ => {
            let row = file_at_path(root_id, &rel);
            let name = row
                .as_ref()
                .map(|f| f.name.clone())
                .or_else(|| rel.rsplit('/').next().map(|s| s.to_string()))
                .unwrap_or_default();
            let folder_recovered = row.is_none()
                && folder_recovery_candidates(root_id, op_id)
                    .iter()
                    .any(|path| path.is_dir());
            let entry_kind = if row.is_some() { "file" } else { "folder" };
            if folder_recovered {
                mark_indexed_folder_deleted(root_id, &rel);
                let _ = mark_folder_delete_held(op_id);
            } else if let Some(file) = row {
                let conn = db::db().conn();
                let _ = conn.execute(
                    "UPDATE files SET deleted = 1, deleted_kind = 'api', updated_at = ?1 WHERE id = ?2",
                    params![db::now_ms(), file.id],
                );
                remove_text_index(&conn, &file.id);
            }
            Ok(Some(serde_json::json!({
                "rel_path": rel,
                "name": name,
                "entry_kind": entry_kind,
                "restorable": folder_recovered,
                "kind": "delete",
            })))
        }
    }
}

/// True when the index still maps any live row to this path or below it.
fn index_has_live_path(root_id: &str, rel: &str) -> bool {
    let prefix = format!("{rel}/");
    let conn = db::db().conn();
    let mut stmt = match conn.prepare(
        "SELECT rel_path FROM files WHERE root_id = ?1 AND deleted = 0",
    ) {
        Ok(stmt) => stmt,
        Err(_) => return false,
    };
    let rows = match stmt.query_map([root_id], |row| row.get::<_, String>(0)) {
        Ok(rows) => rows,
        Err(_) => return false,
    };
    for path in rows.filter_map(|r| r.ok()) {
        if path == rel || path.starts_with(&prefix) {
            return true;
        }
    }
    false
}

pub fn is_editable_public(rel_path: &str, size: i64) -> bool {
    is_text_editable(rel_path, size)
}

pub fn is_text_editable(rel_path: &str, size: i64) -> bool {
    let ext = Path::new(rel_path)
        .extension()
        .map(|e| e.to_string_lossy().to_lowercase())
        .unwrap_or_default();
    const TEXT: &[&str] = &[
        "txt", "md", "markdown", "json", "xml", "csv", "tsv", "log", "yaml", "yml", "toml", "ini",
        "html", "htm", "css", "js", "ts", "jsx", "tsx", "rs", "py", "java", "kt", "c", "h", "cpp",
        "hpp", "go", "sh", "sql", "cfg", "conf", "tex", "rst",
    ];
    TEXT.contains(&ext.as_str()) && size <= 8 * 1024 * 1024
}

#[derive(Serialize, Clone, Debug, PartialEq)]
pub struct SearchHit {
    pub file_id: String,
    pub rel_path: String,
    pub name: String,
    pub size: i64,
    pub rev: i64,
    pub content_hash: String,
    pub mtime: i64,
    pub editable: bool,
    pub capability: String,
    pub mime: String,
    /// name, content or both. Name matches are path-aware; content matches are UTF-8 text only.
    pub match_kind: String,
    pub snippet: Option<String>,
}

#[derive(Serialize, Clone, Debug, PartialEq)]
pub struct SearchReport {
    pub root_id: String,
    pub query: String,
    pub total: usize,
    pub truncated: bool,
    pub eligible_files: usize,
    pub indexed_files: usize,
    pub unreadable_files: usize,
    pub index_complete: bool,
    pub results: Vec<SearchHit>,
}

pub(crate) fn fts_query(raw: &str) -> Option<String> {
    let mut terms = Vec::new();
    let mut current = String::new();
    for ch in raw.chars() {
        if ch.is_alphanumeric() || ch == '_' {
            current.extend(ch.to_lowercase());
        } else if !current.is_empty() {
            terms.push(std::mem::take(&mut current));
        }
    }
    if !current.is_empty() {
        terms.push(current);
    }
    if terms.is_empty() {
        return None;
    }
    Some(
        terms
            .into_iter()
            .take(8)
            .map(|term| format!("\"{}\"*", term.replace('"', "\"\"")))
            .collect::<Vec<_>>()
            .join(" "),
    )
}

fn escape_like(raw: &str) -> String {
    raw.replace('\\', "\\\\")
        .replace('%', "\\%")
        .replace('_', "\\_")
}

/// Snippets are row previews, not document excerpts. Collapse Markdown/code
/// newlines so the first blank line cannot consume the whole two-line row
/// before the matching term becomes visible.
fn compact_search_snippet(raw: Option<String>, query: &str) -> Option<String> {
    let compact = raw
        .map(|text| text.split_whitespace().collect::<Vec<_>>().join(" "))
        .filter(|text| !text.is_empty())?;
    // FTS may join the document's opening heading to the matching fragment
    // with an ellipsis. On a two-line phone row that heading can consume every
    // visible pixel. When the latter fragment contains the query, lead with it.
    if let Some(at) = compact.find('…') {
        let after = compact[at + '…'.len_utf8()..].trim_start();
        let after_lower = after.to_lowercase();
        let matches_after = query
            .split(|ch: char| !(ch.is_alphanumeric() || ch == '_'))
            .filter(|term| !term.is_empty())
            .any(|term| after_lower.contains(&term.to_lowercase()));
        if matches_after && !after.is_empty() {
            return Some(format!("…{after}"));
        }
    }
    Some(compact)
}

fn search_hit_from_parts(
    file_id: String,
    rel_path: String,
    name: String,
    size: i64,
    rev: i64,
    content_hash: String,
    mtime: i64,
    match_kind: &str,
    snippet: Option<String>,
) -> SearchHit {
    SearchHit {
        editable: is_editable_public(&rel_path, size),
        capability: capability_for(&name).to_string(),
        mime: mime_for(&name).to_string(),
        file_id,
        rel_path,
        name,
        size,
        rev,
        content_hash,
        mtime,
        match_kind: match_kind.to_string(),
        snippet,
    }
}

/// Combined share-wide name/path and UTF-8 content search. Rows come only
/// from the already approved root; callers still enforce per-device access.
pub fn search_documents(root_id: &str, raw_query: &str, limit: usize) -> Result<SearchReport> {
    let query = raw_query.trim().to_string();
    let conn = db::db().read()?;
    let limit = limit.clamp(1, 200);
    let mut results = HashMap::<String, SearchHit>::new();
    let mut had_extra = false;

    if !query.is_empty() {
        let like = format!("%{}%", escape_like(&query.to_lowercase()));
        let mut stmt = conn.prepare(
            "SELECT id, rel_path, name, size, rev, content_hash, mtime
             FROM files
             WHERE root_id = ?1 AND deleted = 0
               AND (LOWER(name) LIKE ?2 ESCAPE '\\' OR LOWER(rel_path) LIKE ?2 ESCAPE '\\')
             ORDER BY LOWER(name) LIMIT ?3",
        )?;
        let rows = stmt.query_map(params![root_id, like, limit + 1], |row| {
            Ok(search_hit_from_parts(
                row.get(0)?,
                row.get(1)?,
                row.get(2)?,
                row.get(3)?,
                row.get(4)?,
                row.get(5)?,
                row.get(6)?,
                "name",
                None,
            ))
        })?;
        let mut count = 0usize;
        for hit in rows.flatten() {
            count += 1;
            if count <= limit {
                results.insert(hit.file_id.clone(), hit);
            }
        }
        had_extra = had_extra || count > limit;
    }

    if let Some(fts) = fts_query(&query) {
        let mut stmt = conn.prepare(
            "SELECT f.id, f.rel_path, f.name, f.size, f.rev, f.content_hash, f.mtime,
                    snippet(file_text, 1, '', '', '…', 8), bm25(file_text)
             FROM file_text
             JOIN files f ON f.id = file_text.file_id
             WHERE file_text MATCH ?1 AND f.root_id = ?2 AND f.deleted = 0
             ORDER BY bm25(file_text)
             LIMIT ?3",
        )?;
        let rows = stmt.query_map(params![fts, root_id, limit + 1], |row| {
            let file_id: String = row.get(0)?;
            let rel_path: String = row.get(1)?;
            let name: String = row.get(2)?;
            let size: i64 = row.get(3)?;
            let rev: i64 = row.get(4)?;
            let content_hash: String = row.get(5)?;
            let mtime: i64 = row.get(6)?;
            let snippet: Option<String> = compact_search_snippet(row.get(7)?, &query);
            Ok((
                file_id.clone(),
                search_hit_from_parts(
                    file_id,
                    rel_path,
                    name,
                    size,
                    rev,
                    content_hash,
                    mtime,
                    "content",
                    snippet,
                ),
            ))
        })?;
        let mut count = 0usize;
        for row in rows.flatten() {
            count += 1;
            if count > limit {
                continue;
            }
            let (file_id, hit) = row;
            if let Some(existing) = results.get_mut(&file_id) {
                existing.match_kind = "both".into();
                existing.snippet = hit.snippet;
            } else {
                results.insert(file_id, hit);
            }
        }
        had_extra = had_extra || count > limit;
    }

    let mut ordered: Vec<SearchHit> = results.into_values().collect();
    ordered.sort_by(|a, b| {
        fn priority(hit: &SearchHit) -> u8 {
            match hit.match_kind.as_str() {
                "both" => 0,
                "name" => 1,
                _ => 2,
            }
        }
        priority(a)
            .cmp(&priority(b))
            .then_with(|| a.name.to_lowercase().cmp(&b.name.to_lowercase()))
            .then_with(|| a.rel_path.cmp(&b.rel_path))
    });
    had_extra = had_extra || ordered.len() > limit;
    ordered.truncate(limit);

    let mut stmt = conn.prepare("SELECT id, rel_path, size FROM files WHERE root_id = ?1 AND deleted = 0")?;
    let eligible_rows = stmt.query_map([root_id], |row| {
        Ok((row.get::<_, String>(0)?, row.get::<_, String>(1)?, row.get::<_, i64>(2)?))
    })?;
    let mut eligible = 0usize;
    let mut indexed = 0usize;
    let mut index_probe = conn.prepare("SELECT 1 FROM file_text WHERE file_id = ?1 AND extract_status != 'pending'")?;
    for row in eligible_rows.flatten() {
        let (file_id, rel_path, size) = row;
        if needs_text_index(&rel_path, size) {
            eligible += 1;
            if index_probe.exists([&file_id])? {
                indexed += 1;
            }
        }
    }

    let unreadable: usize = conn.query_row(
        "SELECT COUNT(*) FROM file_text ft
         JOIN files f ON f.id = ft.file_id
         WHERE f.root_id = ?1 AND f.deleted = 0 AND ft.extract_status = 'failed'",
        [root_id],
        |row| row.get::<_, i64>(0),
    )? as usize;

    Ok(SearchReport {
        root_id: root_id.to_string(),
        query,
        total: ordered.len(),
        truncated: had_extra,
        eligible_files: eligible,
        indexed_files: indexed,
        unreadable_files: unreadable,
        index_complete: eligible == indexed,
        results: ordered,
    })
}

/// A scan hashes the whole approved tree. Manual scans queue behind each other;
/// the background reconciler skips a pass instead of stacking up.
static SCAN_LOCK: std::sync::Mutex<()> = std::sync::Mutex::new(());

/// Walk every approved root and reconcile the index with the filesystem.
pub fn scan_roots() -> Result<ScanSummary> {
    let _guard = SCAN_LOCK
        .lock()
        .unwrap_or_else(|poison| poison.into_inner());
    scan_roots_locked()
}

/// Reconcile one root after a host workflow already knows its filesystem
/// changed. This keeps a completed restore visible immediately without making
/// the caller wait for the periodic whole-workspace pass.
pub fn scan_root_id(root_id: &str) -> Result<bool> {
    let _guard = SCAN_LOCK
        .lock()
        .unwrap_or_else(|poison| poison.into_inner());
    let Some(root) = list_roots()?.into_iter().find(|root| root.root_id == root_id) else {
        return Ok(false);
    };
    scan_root(&root)?;
    Ok(true)
}

/// Periodic reconciliation: returns None when a scan is already running, so a
/// slow disk can never queue an unbounded number of scans.
pub fn scan_roots_if_idle() -> Option<Result<ScanSummary>> {
    match SCAN_LOCK.try_lock() {
        Ok(_guard) => Some(scan_roots_locked()),
        Err(_) => None,
    }
}

fn scan_roots_locked() -> Result<ScanSummary> {
    let roots = list_roots()?;
    let mut summary = ScanSummary {
        roots: roots.len() as i64,
        files: 0,
        changed: 0,
        removed: 0,
        errors: Vec::new(),
    };
    for root in &roots {
        match scan_root(root) {
            Ok((files, changed, removed)) => {
                summary.files += files;
                summary.changed += changed;
                summary.removed += removed;
            }
            Err(e) => summary.errors.push(format!("{}: {e}", root.name)),
        }
    }
    // See remove_roots: the shared unit-test database is not the owner of the
    // isolated files renderer tests create. Production scans do prune eagerly.
    if cfg!(not(test)) && (summary.changed > 0 || summary.removed > 0) {
        crate::thumbs::prune_cache_to_live_sources();
    }
    Ok(summary)
}

fn scan_root(root: &RootView) -> Result<(i64, i64, i64)> {
    // Resolve without requiring the shared file itself to exist: a vanished
    // file must be reconciled (and tombstoned), not turned into a scan error.
    let declared = PathBuf::from(&root.path);
    let mut folder_rels: Vec<String> = Vec::new();
    let (_root_path, candidates): (PathBuf, Vec<(PathBuf, String)>) = if root.kind == "file" {
        let name = declared
            .file_name()
            .map(|n| n.to_string_lossy().to_string())
            .with_context(|| format!("shared file has no name: {}", root.path))?;
        let parent = declared
            .parent()
            .with_context(|| format!("shared file has no folder: {}", root.path))?;
        let real_parent = parent
            .canonicalize()
            .with_context(|| format!("folder is unavailable: {}", parent.display()))?;
        let path = real_parent.join(&name);
        let list = if path.is_file() {
            vec![(path, name)]
        } else {
            Vec::new()
        };
        (real_parent, list)
    } else {
        // Canonicalize before walking: `rel_from_root` canonicalizes its own root
        // argument, and on Windows a `\\?\` prefix would otherwise make every
        // strip_prefix fail and index nothing at all.
        let canonical = declared
            .canonicalize()
            .with_context(|| format!("folder is unavailable: {}", root.path))?;
        if !canonical.is_dir() {
            anyhow::bail!("folder is unavailable");
        }
        let mut list: Vec<(PathBuf, String)> = Vec::new();
        let walker = walkdir::WalkDir::new(&canonical)
            .follow_links(false)
            // A non-recursive folder grant indexes only the files directly in
            // it; nested folders stay out of the index and out of browse.
            .max_depth(if root.recursive { usize::MAX } else { 1 })
            .into_iter()
            .filter_entry(|e| {
                let name = e.file_name().to_string_lossy();
                !(e.depth() > 0
                    && (name.starts_with('.') || name == "node_modules" || name == "target"))
            });
        for entry in walker {
            let entry = match entry {
                Ok(e) => e,
                // A single unreadable file must not abort the whole scan.
                Err(_) => continue,
            };
            if entry.file_type().is_dir() {
                if entry.depth() > 0 {
                    if let Ok(rel) = paths::rel_from_canonical_root(&canonical, entry.path()) {
                        folder_rels.push(rel.replace('\\', "/"));
                    }
                }
                continue;
            }
            if !entry.file_type().is_file() {
                continue;
            }
            let path = entry.path();
            match paths::rel_from_canonical_root(&canonical, path) {
                Ok(rel) => list.push((path.to_path_buf(), rel)),
                Err(_) => continue,
            }
        }
        (canonical, list)
    };
    folder_rels.sort();
    folder_rels.dedup();

    // ---- cheap change detection -----------------------------------------
    //
    // Reconciliation used to read and hash every byte of every approved folder
    // on every pass. Measured on 1,501 unchanged files that cost 1,128 ms, and
    // the pass runs every sixty seconds: a workspace of 50,000 documents spent
    // most of every minute reading a disk that had not changed at all.
    //
    // A file whose size and modification time already match the index is
    // treated as unchanged and skipped without being opened. Two
    // exceptions keep the index honest:
    //
    //   * a file with no stored version is still read once, because that pass
    //     is what backfills snapshots for a database upgraded from a build
    //     that never kept them;
    //   * a file too large to snapshot is not forced through that path, since
    //     it can never gain a version and would otherwise be read forever.
    //
    // Content is still verified wherever it matters: before a write replaces a
    // file, and when its bytes are served. A change made by another program
    // that deliberately preserves the modification time is therefore not seen
    // until the file is read or written, which is the same guarantee every
    // metadata-based synchroniser makes.
    struct Known {
        id: String,
        size: i64,
        mtime: i64,
        has_version: bool,
        has_text: bool,
    }
    let mut known: std::collections::HashMap<String, Known> = std::collections::HashMap::new();
    if let Ok(conn) = db::db().read() {
        // FTS5's UNINDEXED file_id column cannot satisfy a correlated EXISTS
        // per file: that shape made every warm scan walk the whole text index
        // once for every file. Read the ready ids once instead; the scan stays
        // O(files + text rows), not O(files × text rows).
        let mut text_ready: std::collections::HashSet<String> = std::collections::HashSet::new();
        if let Ok(mut stmt) = conn.prepare(
            &format!(
            "SELECT file_id FROM file_text WHERE extract_status != 'pending' AND extractor_version >= {}",
            text_extract::CURRENT_EXTRACTOR_VERSION
        ),
        ) {
            if let Ok(rows) = stmt.query_map([], |row| row.get::<_, String>(0)) {
                text_ready.extend(rows.flatten());
            }
        }
        if let Ok(mut stmt) = conn.prepare(
            "SELECT f.id, f.rel_path, f.size, f.mtime,
                    EXISTS(SELECT 1 FROM versions v WHERE v.file_id = f.id)
             FROM files f WHERE f.root_id = ?1 AND f.deleted = 0",
        ) {
            if let Ok(rows) = stmt.query_map([&root.root_id], |row| {
                Ok((
                    row.get::<_, String>(0)?,
                    row.get::<_, String>(1)?,
                    row.get::<_, i64>(2)?,
                    row.get::<_, i64>(3)?,
                    row.get::<_, i64>(4)? != 0,
                ))
            }) {
                for (id, rel, size, mtime, has_version) in rows.flatten() {
                    let has_text = text_ready.contains(&id);
                    known.insert(
                        rel,
                        Known {
                            id,
                            size,
                            mtime,
                            has_version,
                            has_text,
                        },
                    );
                }
            }
        }
    }

    // Hash before taking the database lock. The scan used to hold the single
    // SQLite connection for its whole duration, so a large root blocked every
    // HTTP request and could make a commit look like a network failure.
    struct Scanned {
        path: PathBuf,
        rel: String,
        name: String,
        size: i64,
        mtime: i64,
        hash: String,
    }
    // Files proven unchanged by (size, mtime) are carried straight into the
    // transaction as "seen" so the tombstone pass does not mistake them for
    // deleted files.
    let mut unchanged: Vec<(String, String)> = Vec::new();
    let scanned: Vec<Scanned> = candidates
        .into_iter()
        .filter_map(|(path, rel)| {
            let metadata = std::fs::metadata(&path).ok()?;
            let size = metadata.len() as i64;
            let mtime = metadata
                .modified()
                .ok()
                .and_then(|t| t.duration_since(std::time::UNIX_EPOCH).ok())
                .map(|d| d.as_millis() as i64)
                .unwrap_or(0);
            let mut unchanged_id: Option<String> = None;
            if let Some(previous) = known.get(rel.as_str()) {
                let text_ready = !needs_text_index(&rel, size) || previous.has_text;
                if unchanged_by_metadata(
                    size,
                    mtime,
                    previous.size,
                    previous.mtime,
                    previous.has_version,
                ) && text_ready {
                    unchanged_id = Some(previous.id.clone());
                }
            }
            if let Some(id) = unchanged_id {
                unchanged.push((id, rel));
                return None;
            }
            let hash = util::blake3_file(&path).ok()?;
            let name = path
                .file_name()
                .map(|n| n.to_string_lossy().to_string())
                .unwrap_or_else(|| rel.clone());
            Some(Scanned {
                path,
                rel,
                name,
                size,
                mtime,
                hash,
            })
        })
        .collect();

    let conn = db::db().conn();
    let tx = conn.unchecked_transaction()?;

    // Files are indexed rows, but folders are read live from disk. Keep an
    // exact set of the visible folder shape alongside the scan so a bare
    // mkdir/rmdir/rename still advances the monotonic freshness epoch. Without
    // this reconciliation a folder-only change could leave long-polling phones
    // asleep even though Browse and folder statistics were stale.
    let known_folders: std::collections::BTreeSet<String> = {
        let mut stmt = tx.prepare(
            "SELECT rel_path FROM folder_entries WHERE root_id = ?1",
        )?;
        let rows = stmt.query_map([&root.root_id], |row| row.get::<_, String>(0))?;
        rows.filter_map(|row| row.ok()).collect()
    };
    let scanned_folders: std::collections::BTreeSet<String> =
        folder_rels.iter().cloned().collect();
    if known_folders != scanned_folders {
        tx.execute(
            "DELETE FROM folder_entries WHERE root_id = ?1",
            [&root.root_id],
        )?;
        {
            let mut insert = tx.prepare(
                "INSERT INTO folder_entries (root_id, rel_path) VALUES (?1, ?2)",
            )?;
            for rel in &scanned_folders {
                insert.execute(params![root.root_id, rel])?;
            }
        }
        tx.execute(
            "INSERT INTO index_epochs (root_id, epoch) VALUES (?1, 1)
             ON CONFLICT(root_id) DO UPDATE SET epoch = epoch + 1",
            [&root.root_id],
        )?;
    }

    let mut seen: Vec<(String, String)> = Vec::new();
    let mut pending_extracts: Vec<PendingTextExtract> = Vec::new();
    // Unchanged files still count as present, so `files` keeps its meaning and
    // the tombstone pass below leaves them alone.
    let mut files = unchanged.len() as i64;
    let mut changed = 0i64;
    for (id, rel) in unchanged {
        seen.push((id, rel));
    }

    for item in scanned {
        let Scanned {
            path,
            rel,
            name,
            size: sampled_size,
            mtime: sampled_mtime,
            hash: sampled_hash,
        } = item;
        let full_path = path;
        let path = full_path.as_path();
        // Re-stat inside the lock. If the file changed while we were hashing,
        // hash again rather than recording a revision for bytes that are gone.
        let metadata = match std::fs::metadata(path) {
            Ok(meta) => meta,
            Err(_) => continue,
        };
        let now_size = metadata.len() as i64;
        let now_mtime = metadata
            .modified()
            .ok()
            .and_then(|t| t.duration_since(std::time::UNIX_EPOCH).ok())
            .map(|d| d.as_millis() as i64)
            .unwrap_or(0);
        let (size, mtime, hash) = if now_size == sampled_size && now_mtime == sampled_mtime {
            (sampled_size, sampled_mtime, sampled_hash)
        } else {
            match util::blake3_file(path) {
                Ok(hash) => (now_size, now_mtime, hash),
                Err(_) => continue,
            }
        };

        let existing: Option<(String, i64, String)> = tx
            .query_row(
                "SELECT id, rev, content_hash FROM files WHERE root_id = ?1 AND rel_path = ?2",
                params![root.root_id, rel],
                |row| Ok((row.get(0)?, row.get(1)?, row.get(2)?)),
            )
            .ok();

        match existing {
            None => {
                let id = uuid::Uuid::now_v7().to_string();
                tx.execute(
                    "INSERT INTO files (id, root_id, rel_path, name, size, rev, content_hash, mtime, deleted, updated_at)
                     VALUES (?1, ?2, ?3, ?4, ?5, 1, ?6, ?7, 0, ?8)",
                    params![id, root.root_id, rel, name, size, hash, mtime, db::now_ms()],
                )?;
                // Keep a restorable copy from the moment a file is first seen,
                // so a file that vanishes later is never unrecoverable.
                record_safety_snapshot(&tx, &id, 1, &hash, size, path);
                if queue_or_update_text_index(&tx, &id, &rel, path, size)? {
                    pending_extracts.push(PendingTextExtract {
                        file_id: id.clone(),
                        rel_path: rel.clone(),
                        path: full_path.clone(),
                        size,
                        hash: hash.clone(),
                    });
                }
                seen.push((id, rel));
                files += 1;
                changed += 1;
            }
            Some((id, rev, current_hash)) => {
                let content_changed = current_hash != hash;
                if content_changed {
                    tx.execute(
                        "UPDATE files SET name = ?1, size = ?2, rev = ?3, content_hash = ?4, mtime = ?5, deleted = 0, deleted_kind = '', updated_at = ?6 WHERE id = ?7",
                        params![name, size, rev + 1, hash, mtime, db::now_ms(), id],
                    )?;
                    record_safety_snapshot(&tx, &id, rev + 1, &hash, size, path);
                    if queue_or_update_text_index(&tx, &id, &rel, path, size)? {
                        pending_extracts.push(PendingTextExtract {
                            file_id: id.clone(),
                            rel_path: rel.clone(),
                            path: full_path.clone(),
                            size,
                            hash: hash.clone(),
                        });
                    }
                    changed += 1;
                } else {
                    // Same content: keep the revision, refresh metadata only.
                    tx.execute(
                        "UPDATE files SET name = ?1, size = ?2, mtime = ?3, deleted = 0, deleted_kind = '' WHERE id = ?4",
                        params![name, size, mtime, id],
                    )?;
                    // Covers a database upgraded from a build that never kept
                    // snapshots: the first scan gives every file one.
                    record_safety_snapshot(&tx, &id, rev, &current_hash, size, path);
                    if queue_or_update_text_index(&tx, &id, &rel, path, size)? {
                        pending_extracts.push(PendingTextExtract {
                            file_id: id.clone(),
                            rel_path: rel.clone(),
                            path: full_path.clone(),
                            size,
                            hash: hash.clone(),
                        });
                    }
                }
                seen.push((id, rel));
                files += 1;
            }
        }
    }

    // Tombstone files that disappeared from this root.
    let mut dtmt =
        tx.prepare("SELECT id, rel_path FROM files WHERE root_id = ?1 AND deleted = 0")?;
    let known: Vec<(String, String)> = dtmt
        .query_map([&root.root_id], |row| Ok((row.get(0)?, row.get(1)?)))?
        .filter_map(|r| r.ok())
        .collect();
    drop(dtmt);

    let mut removed = 0i64;
    // A set, not a scan of `seen` per row: the pairwise search was quadratic in
    // the number of documents and dominated a pass on a large folder.
    let present: std::collections::HashSet<&str> =
        seen.iter().map(|(id, _)| id.as_str()).collect();
    for (id, _rel) in known {
        if !present.contains(id.as_str()) {
            tx.execute(
                "UPDATE files SET deleted = 1, deleted_kind = 'vanished', updated_at = ?1 WHERE id = ?2",
                params![db::now_ms(), id],
            )?;
            remove_text_index(&tx, &id);
            removed += 1;
        }
    }

    tx.execute(
        "UPDATE roots SET verified_at = ?1 WHERE id = ?2",
        params![db::now_ms(), root.root_id],
    )?;
    tx.commit()?;
    drop(conn);

    // Binary parsers can be orders of magnitude slower than metadata writes.
    // They run after the transaction so a large PDF does not keep every other
    // write operation waiting behind one scan.
    for pending in pending_extracts {
        complete_text_extract(&pending)?;
    }
    Ok((files, changed, removed))
}

/// Store the complete bytes of a file being deliberately deleted. Unlike an
/// ordinary edit snapshot this is not size-capped: custody of bytes that already
/// existed is moving into recovery storage, and a failure must stop the delete.
fn store_delete_version_file(
    file_id: &str,
    rev: i64,
    hash: &str,
    size: i64,
    source: &Path,
) -> Result<bool> {
    if size < 0 || hash.is_empty() {
        return Ok(false);
    }
    let conn = db::db().conn();
    let newest: Option<(String, String)> = conn
        .query_row(
            "SELECT content_hash, path FROM versions WHERE file_id = ?1 ORDER BY created_at DESC LIMIT 1",
            [file_id],
            |row| Ok((row.get(0)?, row.get(1)?)),
        )
        .ok();
    let dir = db::backups_dir().join(file_id);
    std::fs::create_dir_all(&dir)?;
    let target = dir.join(format!("{rev}-{}.bak", db::now_ms()));
    let copied = util::copy_file_and_blake3(source, &target);
    let (copied_size, copied_hash) = match copied {
        Ok(result) => result,
        Err(error) => {
            let _ = std::fs::remove_file(&target);
            return Err(error).context("copying the file before delete");
        }
    };
    util::flush_dir(&dir);

    // Copying a large file is not instantaneous. Before custody moves, prove
    // the source still has the bytes that were preserved; otherwise deleting it
    // could lose a write that raced the copy. The original stays in place and
    // the caller is asked to try again.
    let source_still_matches = std::fs::metadata(source)
        .map(|meta| meta.len() == copied_size)
        .unwrap_or(false)
        && util::blake3_file(source)
            .map(|source_hash| source_hash == copied_hash)
            .unwrap_or(false);
    if !source_still_matches {
        let _ = std::fs::remove_file(&target);
        anyhow::bail!("The file changed while its recovery copy was being written. Nothing was deleted; try again when it is not being written.");
    }

    if let Some((newest_hash, newest_path)) = newest {
        if newest_hash == copied_hash && std::path::Path::new(&newest_path).is_file() {
            let _ = std::fs::remove_file(&target);
            return Ok(true);
        }
    }

    // The index may be a little behind a file changed outside DocWorkspace. A
    // delete snapshot must describe the bytes it actually preserved, not the
    // bytes the last scan remembered. When those differ, the delete first
    // carries the file forward one revision so history does not mislabel the
    // external bytes as the older revision.
    let snapshot_rev = if copied_size as i64 != size || copied_hash != hash {
        rev + 1
    } else {
        rev
    };
    let stored = conn.execute(
        "INSERT INTO versions (id, file_id, rev, content_hash, size, path, created_at, device)
         VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8)",
        params![
            uuid::Uuid::now_v7().to_string(),
            file_id,
            snapshot_rev,
            copied_hash,
            copied_size as i64,
            target.to_string_lossy().to_string(),
            db::now_ms(),
            HOST_DEVICE_ID,
        ],
    );
    if let Err(error) = stored {
        let _ = std::fs::remove_file(&target);
        return Err(error).context("recording the delete snapshot");
    }
    if snapshot_rev != rev {
        let mtime = std::fs::metadata(source)
            .and_then(|meta| meta.modified())
            .ok()
            .and_then(|time| time.duration_since(std::time::UNIX_EPOCH).ok())
            .map(|duration| duration.as_millis() as i64)
            .unwrap_or_else(db::now_ms);
        conn.execute(
            "UPDATE files SET size = ?1, rev = ?2, content_hash = ?3, mtime = ?4, updated_at = ?5 WHERE id = ?6",
            params![copied_size as i64, snapshot_rev, copied_hash, mtime, db::now_ms(), file_id],
        )?;
    }
    let rows: Vec<(String, String)> = match conn
        .prepare("SELECT id, path FROM versions WHERE file_id = ?1 ORDER BY created_at DESC")
    {
        Ok(mut stmt) => stmt
            .query_map([file_id], |row| Ok((row.get(0)?, row.get(1)?)))
            .map(|r| r.filter_map(|x| x.ok()).collect())
            .unwrap_or_default(),
        Err(_) => Vec::new(),
    };
    for (id, path) in rows.into_iter().skip(SNAPSHOT_KEEP) {
        let _ = conn.execute("DELETE FROM versions WHERE id = ?1", [&id]);
        let _ = std::fs::remove_file(&path);
    }
    Ok(true)
}

/// Copy the current bytes into version history before they are replaced or
/// removed. Returns true when a version with this exact content is stored (or
/// already was), so a caller can truthfully promise that the file is restorable.
fn record_safety_snapshot(
    tx: &rusqlite::Transaction,
    file_id: &str,
    rev: i64,
    hash: &str,
    size: i64,
    source: &Path,
) -> bool {
    if size < 0 || size > SNAPSHOT_MAX_BYTES || hash.is_empty() {
        return false;
    }
    let newest: Option<String> = tx
        .query_row(
            "SELECT content_hash FROM versions WHERE file_id = ?1 ORDER BY created_at DESC LIMIT 1",
            [file_id],
            |row| row.get(0),
        )
        .ok();
    if newest.as_deref() == Some(hash) {
        return true;
    }
    let dir = db::backups_dir().join(file_id);
    if std::fs::create_dir_all(&dir).is_err() {
        return false;
    }
    let target = dir.join(format!("{rev}-{}.bak", db::now_ms()));
    if std::fs::copy(source, &target).is_err() {
        let _ = std::fs::remove_file(&target);
        return false;
    }
    if let Ok(handle) = std::fs::File::open(&target) {
        let _ = handle.sync_all();
    }
    let stored = tx.execute(
        "INSERT INTO versions (id, file_id, rev, content_hash, size, path, created_at, device)
         VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8)",
        params![
            uuid::Uuid::now_v7().to_string(),
            file_id,
            rev,
            hash,
            size,
            target.to_string_lossy().to_string(),
            db::now_ms(),
            HOST_DEVICE_ID,
        ],
    );
    prune_snapshot_files(tx, file_id, SNAPSHOT_KEEP);
    stored.is_ok()
}

fn prune_snapshot_files(tx: &rusqlite::Transaction, file_id: &str, keep: usize) {
    let rows: Vec<(String, String)> = match tx
        .prepare("SELECT id, path FROM versions WHERE file_id = ?1 ORDER BY created_at DESC")
    {
        Ok(mut stmt) => stmt
            .query_map([file_id], |row| Ok((row.get(0)?, row.get(1)?)))
            .map(|r| r.filter_map(|x| x.ok()).collect())
            .unwrap_or_default(),
        Err(_) => return,
    };
    for (id, path) in rows.into_iter().skip(keep) {
        let _ = tx.execute("DELETE FROM versions WHERE id = ?1", [&id]);
        let _ = std::fs::remove_file(&path);
    }
}

pub fn list_dir(root_id: &str, dir: &str) -> Result<Vec<Entry>> {
    let root = root_path(root_id)?;
    let can_edit = root_edit_allowed(root_id);
    let conn = db::db().conn();

    // A file share exposes exactly one document, at its root level only.
    if root_is_file(root_id) {
        let name = root
            .file_name()
            .map(|n| n.to_string_lossy().to_string())
            .unwrap_or_default();
        if !dir.trim().is_empty() {
            return Ok(Vec::new());
        }
        let row: Option<(String, i64, i64, String, i64, bool)> = conn
            .query_row(
                "SELECT id, size, rev, content_hash, mtime, deleted FROM files WHERE root_id = ?1 AND rel_path = ?2",
                params![root_id, name],
                |r| {
                    Ok((
                        r.get(0)?,
                        r.get(1)?,
                        r.get(2)?,
                        r.get(3)?,
                        r.get(4)?,
                        r.get::<_, i64>(5)? != 0,
                    ))
                },
            )
            .ok();
        let on_disk = root.is_file();
        return Ok(match row {
            Some((file_id, size, rev, content_hash, mtime, deleted)) => vec![Entry {
                kind: "file".into(),
                name: name.clone(),
                rel_path: name.clone(),
                file_id: Some(file_id),
                size,
                rev,
                content_hash: Some(content_hash),
                mtime,
                editable: on_disk && !deleted && can_edit && is_text_editable(&name, size),
                capability: capability_for(&name).into(),
                mime: mime_for(&name).into(),
                missing: deleted || !on_disk,
            }],
            None => vec![Entry {
                kind: "file".into(),
                name: name.clone(),
                rel_path: name.clone(),
                file_id: None,
                size: 0,
                rev: 0,
                content_hash: None,
                mtime: 0,
                editable: false,
                capability: capability_for(&name).into(),
                mime: mime_for(&name).into(),
                missing: !on_disk,
            }],
        });
    }

    let dir_path = paths::resolve_dir(&root, dir)?;
    let normalize = |p: &str| p.replace('\\', "/");
    let dir_rel = paths::rel_from_root(&root, &dir_path).unwrap_or_default();
    let mut entries: Vec<Entry> = Vec::new();

    // One query for the whole folder instead of one per file. A 1,500-file
    // folder used to issue 1,500 round trips while the window was waiting to
    // paint the list; the same rows arrive here in a single read.
    let prefix = if dir_rel.is_empty() {
        String::new()
    } else {
        format!("{dir_rel}/")
    };
    let indexed: HashMap<String, (String, i64, i64, String, i64)> = match conn.prepare(
        "SELECT id, rel_path, size, rev, content_hash, mtime FROM files
         WHERE root_id = ?1 AND deleted = 0 AND (
           (?2 = '' AND instr(rel_path, '/') = 0)
           OR (?2 <> '' AND substr(rel_path, 1, length(?3)) = ?3
               AND instr(substr(rel_path, length(?3) + 1), '/') = 0)
         )",
    ) {
        Ok(mut stmt) => stmt
            .query_map(params![root_id, &dir_rel, &prefix], |row| {
                Ok((
                    row.get::<_, String>(1)?.replace('\\', "/"),
                    (
                        row.get::<_, String>(0)?,
                        row.get::<_, i64>(2)?,
                        row.get::<_, i64>(3)?,
                        row.get::<_, String>(4)?,
                        row.get::<_, i64>(5)?,
                    ),
                ))
            })
            .map(|rows| rows.filter_map(|row| row.ok()).collect())
            .unwrap_or_default(),
        Err(_) => HashMap::new(),
    };

    for item in std::fs::read_dir(&dir_path)? {
        let item = match item {
            Ok(i) => i,
            Err(_) => continue,
        };
        let name = item.file_name().to_string_lossy().to_string();
        if name.starts_with('.') || name == "node_modules" {
            continue;
        }
        let rel_path = if dir_rel.is_empty() {
            name.clone()
        } else {
            format!("{dir_rel}/{name}")
        };
        let rel_path = normalize(&rel_path);
        let file_type = match item.file_type() {
            Ok(t) => t,
            Err(_) => continue,
        };
        if file_type.is_dir() {
            // A folder's modified time is real information — it is how a
            // recently-touched project reads differently from an archive —
            // and the filesystem already knows it. Zero was never a fact.
            let folder_mtime = item
                .metadata()
                .and_then(|m| m.modified())
                .ok()
                .and_then(|t| t.duration_since(std::time::UNIX_EPOCH).ok())
                .map(|d| d.as_millis() as i64)
                .unwrap_or(0);
            entries.push(Entry {
                kind: "folder".into(),
                name,
                rel_path,
                file_id: None,
                size: 0,
                rev: 0,
                content_hash: None,
                mtime: folder_mtime,
                editable: false,
                capability: "folder".into(),
                mime: String::new(),
                missing: false,
            });
        } else if file_type.is_file() {
            let row = indexed.get(&rel_path).cloned();
            match row {
                Some((file_id, size, rev, content_hash, mtime)) => {
                    let editable = can_edit && is_text_editable(&rel_path, size);
                    entries.push(Entry {
                        kind: "file".into(),
                        name: name.clone(),
                        rel_path,
                        file_id: Some(file_id),
                        size,
                        rev,
                        content_hash: Some(content_hash),
                        mtime,
                        editable,
                        capability: capability_for(&name).into(),
                        mime: mime_for(&name).into(),
                        missing: false,
                    });
                }
                None => {
                    // Not indexed yet: still show it, so a file created seconds
                    // ago is browsable after a rescan.
                    let size = item.metadata().map(|m| m.len() as i64).unwrap_or(0);
                    let editable = can_edit && is_text_editable(&rel_path, size);
                    entries.push(Entry {
                        kind: "file".into(),
                        name: name.clone(),
                        rel_path: rel_path.clone(),
                        file_id: None,
                        size,
                        rev: 0,
                        content_hash: None,
                        mtime: 0,
                        editable,
                        capability: capability_for(&name).into(),
                        mime: mime_for(&name).into(),
                        missing: false,
                    });
                }
            }
        }
    }

    // Files that vanished from disk outside DocWorkspace stay visible (with
    // `missing: true`), so an external deletion is explained instead of
    // silently shrinking the folder, and history stays reachable. Files
    // deleted deliberately through the app (deleted_kind = 'api') are
    // skipped below: they are gone, and the row remains only for history.
    let gone: Vec<(String, String, String, i64, i64, String, String)> = match conn.prepare(
        "SELECT id, rel_path, name, size, rev, content_hash, deleted_kind FROM files
         WHERE root_id = ?1 AND deleted = 1",
    ) {
        Ok(mut stmt) => stmt
            .query_map([root_id], |row| {
                Ok((
                    row.get(0)?,
                    row.get(1)?,
                    row.get(2)?,
                    row.get(3)?,
                    row.get(4)?,
                    row.get(5)?,
                    row.get::<_, String>(6).unwrap_or_default(),
                ))
            })
            .map(|r| r.filter_map(|x| x.ok()).collect())
            .unwrap_or_default(),
        Err(_) => Vec::new(),
    };
    for (file_id, rel_path, name, size, rev, content_hash, deleted_kind) in gone {
        // A file deleted deliberately through DocWorkspace is done: its row
        // stays for version history and restore, but it never appears in a
        // folder listing again. Only a file that vanished outside the app
        // is shown as missing, so the disappearance is explained.
        if deleted_kind == "api" {
            continue;
        }
        let normalized = normalize(&rel_path);
        let parent = normalized
            .rsplit_once('/')
            .map(|(p, _)| p.to_string())
            .unwrap_or_default();
        if parent != dir_rel {
            continue;
        }
        if entries
            .iter()
            .any(|e| e.file_id.as_deref() == Some(file_id.as_str()))
        {
            continue;
        }
        entries.push(Entry {
            kind: "file".into(),
            name: name.clone(),
            rel_path: normalized,
            file_id: Some(file_id),
            size,
            rev,
            content_hash: Some(content_hash),
            mtime: 0,
            editable: false,
            capability: capability_for(&name).into(),
            mime: mime_for(&name).into(),
            missing: true,
        });
    }

    // Lowercasing inside the comparator allocates twice for every comparison.
    // Cache the exact same ordering key once per row; large folders otherwise
    // repeat that allocation thousands of times while ordering one page.
    entries.sort_by_cached_key(|entry| {
        (
            if entry.kind == "folder" { 0 } else { 1 },
            entry.name.to_lowercase(),
            entry.rel_path.clone(),
        )
    });
    Ok(entries)
}

/// One file in a whole approved share, flattened. The phone's "keep this on my
/// phone" pass needs every document's id, revision and size at once; walking
/// the tree folder by folder cost one round trip per directory and made a
/// 40-folder share feel like a scan instead of a download.
pub struct FlatFile {
    pub file_id: String,
    pub rel_path: String,
    pub name: String,
    pub size: i64,
    pub rev: i64,
    pub content_hash: String,
    pub mtime: i64,
    pub editable: bool,
    pub capability: String,
}

/// Point-in-time recursive folder statistics. Counts are lower bounds when
/// `complete` is false; links are never followed because their target may be
/// outside the approved share.
#[derive(Debug, Clone, Serialize)]
pub struct FolderStats {
    pub file_count: u64,
    pub folder_count: u64,
    pub total_bytes: u64,
    pub link_count: u64,
    pub not_counted_count: u64,
    pub complete: bool,
    pub truncated_reason: Option<String>,
}

/// Count one folder on the PC without reading document bytes or following
/// links. The walk is bounded because a huge folder must not hold an HTTPS
/// connection hostage forever; partial counts are explicitly marked rather
/// than presented as complete.
pub fn folder_stats(root_id: &str, dir: &str) -> Result<FolderStats> {
    if root_is_file(root_id) {
        anyhow::bail!("A single-file share does not have folder contents to count.");
    }
    let root = root_path(root_id)?;
    let target = paths::resolve_dir(&root, dir)?;
    let mut stats = FolderStats {
        file_count: 0,
        folder_count: 0,
        total_bytes: 0,
        link_count: 0,
        not_counted_count: 0,
        complete: true,
        truncated_reason: None,
    };
    const MAX_ENTRIES: u64 = 100_000;
    const MAX_SECONDS: u64 = 3;
    let started = Instant::now();
    let mut visited = 0u64;

    for item in walkdir::WalkDir::new(&target)
        .follow_links(false)
        .min_depth(1)
    {
        if visited >= MAX_ENTRIES {
            stats.complete = false;
            stats.truncated_reason = Some("too many items to count completely".into());
            break;
        }
        if visited % 256 == 0 && started.elapsed().as_secs() >= MAX_SECONDS {
            stats.complete = false;
            stats.truncated_reason = Some("counting took too long".into());
            break;
        }
        visited += 1;
        let entry = match item {
            Ok(entry) => entry,
            Err(error) => {
                if error.depth() == 0 {
                    return Err(
                        anyhow::Error::new(error).context("Windows refused to open that folder."),
                    );
                }
                stats.not_counted_count += 1;
                continue;
            }
        };
        let file_type = entry.file_type();
        if file_type.is_symlink() {
            stats.link_count += 1;
        } else if file_type.is_dir() {
            stats.folder_count += 1;
        } else if file_type.is_file() {
            stats.file_count += 1;
            match entry.metadata() {
                Ok(metadata) => stats.total_bytes += metadata.len(),
                Err(_) => stats.not_counted_count += 1,
            }
        } else {
            stats.not_counted_count += 1;
        }
    }
    if stats.not_counted_count > 0 {
        stats.complete = false;
        if stats.truncated_reason.is_none() {
            stats.truncated_reason = Some("some items could not be counted".into());
        }
    }
    Ok(stats)
}

/// Every indexed file under `dir`, recursively. The index is authoritative: a
/// file it does not know has no id and could not be fetched, so it is left out
/// until a rescan registers it. `limit` bounds the reply; the caller reports
/// truncation instead of quietly listing part of a share as if it were all.
/// Cursor form of the flat file inventory. The cursor is the last visible indexed
/// path from the previous page, not an offset: inserting a file alphabetically
/// before it cannot make a later page skip that file, and deleting it does not
/// shift the page boundary. Hidden filler is excluded in SQL so a page limit
/// counts files the caller can actually use.
pub fn list_files_flat_after(
    root_id: &str,
    dir: &str,
    limit: usize,
    after: Option<&str>,
) -> Result<Vec<FlatFile>> {
    let root = root_path(root_id)?;
    let can_edit = root_edit_allowed(root_id);
    let dir_rel = if root_is_file(root_id) {
        String::new()
    } else {
        // Validate the folder through the same resolver every write uses, so a
        // crafted `dir` cannot reach outside the approved root.
        let dir_path = paths::resolve_dir(&root, dir)?;
        paths::rel_from_root(&root, &dir_path).unwrap_or_default()
    };
    let prefix = if dir_rel.is_empty() {
        String::new()
    } else {
        format!("{dir_rel}/")
    };
    let conn = db::db().conn();
    let mut stmt = conn.prepare(
        "SELECT id, rel_path, name, size, rev, content_hash, mtime FROM files
         WHERE root_id = ?1 AND deleted = 0
           AND (?2 = '' OR substr(rel_path, 1, length(?3)) = ?3)
           AND rel_path > ?4
           AND rel_path NOT GLOB '.*'
           AND rel_path NOT GLOB '*/.**'
           AND rel_path <> 'node_modules'
           AND rel_path NOT GLOB 'node_modules/*'
           AND rel_path NOT GLOB '*/node_modules'
           AND rel_path NOT GLOB '*/node_modules/*'
         ORDER BY rel_path
         LIMIT ?5",
    )?;
    let rows = stmt.query_map(
        params![root_id, &dir_rel, &prefix, after.unwrap_or(""), limit as i64],
        |row| {
            Ok((
                row.get::<_, String>(0)?,
                row.get::<_, String>(1)?,
                row.get::<_, String>(2)?,
                row.get::<_, i64>(3)?,
                row.get::<_, i64>(4)?,
                row.get::<_, String>(5)?,
                row.get::<_, i64>(6)?,
            ))
        },
    )?;
    let mut files = Vec::new();
    for row in rows {
        let (file_id, rel_path, name, size, rev, content_hash, mtime) = row?;
        let rel_path = rel_path.replace('\\', "/");
        let editable = can_edit && is_text_editable(&rel_path, size);
        files.push(FlatFile {
            file_id,
            name: name.clone(),
            rel_path,
            size,
            rev,
            content_hash,
            mtime,
            editable,
            capability: capability_for(&name).into(),
        });
    }
    Ok(files)
}

#[derive(Clone)]
pub struct FileRow {
    pub id: String,
    pub root_id: String,
    pub rel_path: String,
    pub name: String,
    pub size: i64,
    pub rev: i64,
    pub content_hash: String,
    pub deleted: bool,
}

pub fn file_row(file_id: &str) -> Option<FileRow> {
    let conn = db::db().read().ok()?;
    conn.query_row(
        "SELECT id, root_id, rel_path, name, size, rev, content_hash, deleted FROM files WHERE id = ?1",
        [file_id],
        |row| {
            Ok(FileRow {
                id: row.get(0)?,
                root_id: row.get(1)?,
                rel_path: row.get(2)?,
                name: row.get(3)?,
                size: row.get(4)?,
                rev: row.get(5)?,
                content_hash: row.get(6)?,
                deleted: row.get::<_, i64>(7)? != 0,
            })
        },
    )
    .ok()
}

/// Extracted text row for a file, if the text index holds one. Serves
/// already-indexed text only — never triggers extraction and never reads the
/// original bytes. Returns `(extract_status, content)`.
pub fn file_text_row(file_id: &str) -> Option<(String, String, String)> {
    let conn = db::db().read().ok()?;
    conn.query_row(
        "SELECT extract_status, content, structure FROM file_text WHERE file_id = ?1",
        [file_id],
        |row| {
            Ok((
                row.get::<_, String>(0)?,
                row.get::<_, String>(1)?,
                row.get::<_, String>(2).unwrap_or_default(),
            ))
        },
    )
    .ok()
}

/// Register a newly written file (e.g. a conflict copy) in the index.
pub fn register_new_file(root_id: &str, rel_path: &str, size: i64, hash: &str) -> Result<String> {
    let id = uuid::Uuid::now_v7().to_string();
    let name = Path::new(rel_path)
        .file_name()
        .map(|n| n.to_string_lossy().to_string())
        .unwrap_or_else(|| rel_path.to_string());
    let conn = db::db().read().context("register new file")?;
    conn.execute(
        "INSERT INTO files (id, root_id, rel_path, name, size, rev, content_hash, mtime, deleted, updated_at)
         VALUES (?1, ?2, ?3, ?4, ?5, 1, ?6, ?7, 0, ?8)
         ON CONFLICT(root_id, rel_path) DO UPDATE SET size = excluded.size, content_hash = excluded.content_hash, deleted = 0, deleted_kind = '', updated_at = excluded.updated_at",
        params![id, root_id, rel_path, name, size, hash, db::now_ms(), db::now_ms()],
    )?;
    let actual: String = conn.query_row(
        "SELECT id FROM files WHERE root_id = ?1 AND rel_path = ?2",
        params![root_id, rel_path],
        |row| row.get(0),
    )?;
    Ok(actual)
}

#[cfg(test)]
mod tests {
    use super::{compact_search_snippet, escape_like, fts_query, is_text_editable, unchanged_by_metadata, SNAPSHOT_MAX_BYTES};

    /// Guards the reconciliation fast path. Losing this check silently returns
    /// to reading every byte of every approved folder on every pass, which is
    /// exactly the regression the perf probe exists to catch.
    #[test]
    fn unchanged_files_are_not_reread() {
        let t = 1_700_000_000_000i64;
        // Same size and time, with a version stored: nothing to read.
        assert!(unchanged_by_metadata(120, t, 120, t, true));
        // Any difference means the content may differ, so it is read.
        assert!(!unchanged_by_metadata(121, t, 120, t, true));
        assert!(!unchanged_by_metadata(120, t + 1, 120, t, true));
        // No stored version: read once so a snapshot can be backfilled.
        assert!(!unchanged_by_metadata(120, t, 120, t, false));
        // Above the snapshot ceiling a version can never exist, so a file that
        // large must still be skippable or it is read forever.
        assert!(unchanged_by_metadata(
            SNAPSHOT_MAX_BYTES + 1,
            t,
            SNAPSHOT_MAX_BYTES + 1,
            t,
            false
        ));
        // No modification time from the platform: never guess.
        assert!(!unchanged_by_metadata(120, 0, 120, 0, true));
    }

    #[test]
    fn editability_by_extension() {
        assert!(is_text_editable("notes/todo.md", 100));
        assert!(is_text_editable("data.json", 10));
        assert!(!is_text_editable("photo.png", 100));
        assert!(!is_text_editable("huge.txt", 9 * 1024 * 1024));
    }

    #[test]
    fn capabilities_do_not_hide_unknown_files() {
        assert_eq!(super::capability_for("a/readme.md"), "markdown");
        assert_eq!(super::capability_for("report.PDF"), "pdf");
        assert_eq!(super::capability_for("letter.docx"), "word");
        assert_eq!(super::capability_for("budget.xlsx"), "spreadsheet");
        assert_eq!(super::capability_for("deck.pptx"), "presentation");
        assert_eq!(super::mime_for("legacy.doc"), "application/msword");
        assert_eq!(super::mime_for("legacy.xls"), "application/vnd.ms-excel");
        assert_eq!(super::mime_for("legacy.ppt"), "application/vnd.ms-powerpoint");
        assert!(super::mime_for("deck.pptx").contains("presentationml"));
        assert!(super::mime_for("budget.xlsx").contains("spreadsheetml"));
        assert_eq!(super::capability_for("shot.webp"), "image");
        assert_eq!(super::capability_for("blob.qqq"), "binary");
        assert_eq!(
            super::mime_for("letter.docx").contains("wordprocessingml"),
            true
        );
    }

    #[test]
    fn fts_queries_are_sanitized_prefix_terms() {
        assert_eq!(fts_query("meeting notes"), Some("\"meeting\"* \"notes\"*".to_string()));
        assert_eq!(fts_query("alpha-beta_gamma"), Some("\"alpha\"* \"beta_gamma\"*".to_string()));
        assert_eq!(fts_query("***"), None);
        assert_eq!(fts_query("  "), None);
        // More than eight terms are discarded rather than turning a paste into
        // an unbounded FTS expression.
        assert_eq!(
            fts_query("one two three four five six seven eight nine"),
            Some("\"one\"* \"two\"* \"three\"* \"four\"* \"five\"* \"six\"* \"seven\"* \"eight\"*".to_string())
        );
    }

    #[test]
    fn like_patterns_escape_wildcards() {
        assert_eq!(escape_like("100%"), "100\\%");
        assert_eq!(escape_like("a_b"), "a\\_b");
        assert_eq!(escape_like("c\\d"), "c\\\\d");
    }

    #[test]
    fn search_snippets_are_single_line_previews() {
        assert_eq!(
            compact_search_snippet(Some("# Title\n\n…needle in context\n".into()), "needle").as_deref(),
            Some("…needle in context")
        );
        assert_eq!(compact_search_snippet(Some("   \n\t  ".into()), "needle"), None);
        assert_eq!(compact_search_snippet(None, "needle"), None);
    }

    #[test]
    fn folder_overlap_is_detected() {
        assert!(super::is_inside(r"C:\Docs\Work\a.txt", r"C:\Docs"));
        assert!(!super::is_inside(r"C:\Docs", r"C:\Docs"));
        assert!(!super::is_inside(r"C:\Docs2\a.txt", r"C:\Docs"));
        assert!(super::path_eq(r"C:\Docs\", r"c:\docs"));
    }
}
