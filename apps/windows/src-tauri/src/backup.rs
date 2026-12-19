use anyhow::{Context, Result};
use rusqlite::{Connection, OpenFlags};
use serde_json::json;
use std::collections::HashSet;
use std::path::{Path, PathBuf};

use crate::{db, identity, index, util};

pub const FORMAT: &str = "docworkspace-workspace-backup";
pub const FORMAT_VERSION: i64 = 1;

#[derive(Debug)]
struct VersionRow {
    file_id: String,
    hash: String,
    size: i64,
    path: String,
}

#[derive(Debug)]
struct DocumentRow {
    root_id: String,
    rel_path: String,
    hash: String,
    size: i64,
}

fn sqlite_immutable_uri(path: &Path) -> String {
    let raw = path.to_string_lossy().replace('\\', "/");
    let mut encoded = String::new();
    for byte in raw.bytes() {
        if byte.is_ascii_alphanumeric() || matches!(byte, b'/' | b':' | b'.' | b'_' | b'-') {
            encoded.push(byte as char);
        } else {
            encoded.push_str(&format!("%{byte:02X}"));
        }
    }
    format!("file:{encoded}?immutable=1")
}

fn open_index(path: &Path) -> Result<Connection> {
    // FTS5 integrity validation can write temporary bookkeeping even for a
    // logical check, so validate a disposable writable copy first. Only after
    // that proof do we open the backup itself immutably; the artifact being
    // inspected must never gain WAL/SHM sidecars or verifier writes.
    db::validate_index_file(path)?;
    let conn = Connection::open_with_flags(
        sqlite_immutable_uri(path),
        OpenFlags::SQLITE_OPEN_READ_ONLY | OpenFlags::SQLITE_OPEN_URI,
    )
    .with_context(|| format!("opening backup index {}", path.display()))?;
    conn.query_row("SELECT COUNT(*) FROM roots", [], |_| Ok(()))
        .context("backup index does not contain the workspace schema")?;
    Ok(conn)
}

fn join_relative(base: &Path, rel: &str) -> Result<PathBuf> {
    let mut out = base.to_path_buf();
    for part in rel.split(['/', '\\']) {
        if part.is_empty() || part == "." || part == ".." || part.contains(':') {
            anyhow::bail!("unsafe backup path: {rel}");
        }
        out.push(part);
    }
    Ok(out)
}

fn copy_verified(
    source: &Path,
    target: &Path,
    expected_hash: &str,
    expected_size: i64,
) -> Result<u64> {
    if let Some(parent) = target.parent() {
        std::fs::create_dir_all(parent)?;
    }
    let copied = util::copy_file_and_blake3(source, target)
        .with_context(|| format!("copying {}", source.display()))?;
    if copied.0 != expected_size.max(0) as u64 || copied.1 != expected_hash {
        let _ = std::fs::remove_file(target);
        anyhow::bail!(
            "{} does not match the integrity recorded for it, so the copy was not used.",
            source.display()
        );
    }
    Ok(copied.0)
}

fn version_rows(conn: &Connection) -> Result<Vec<VersionRow>> {
    let mut stmt = conn.prepare(
        "SELECT file_id, content_hash, size, path FROM versions ORDER BY file_id, created_at",
    )?;
    let rows = stmt.query_map([], |row| {
        Ok(VersionRow {
            file_id: row.get(0)?,
            hash: row.get(1)?,
            size: row.get(2)?,
            path: row.get(3)?,
        })
    })?;
    Ok(rows.filter_map(|row| row.ok()).collect())
}

fn document_rows(conn: &Connection) -> Result<Vec<DocumentRow>> {
    let mut stmt = conn.prepare(
        "SELECT root_id, rel_path, content_hash, size FROM files WHERE deleted = 0 ORDER BY root_id, rel_path",
    )?;
    let rows = stmt.query_map([], |row| {
        Ok(DocumentRow {
            root_id: row.get(0)?,
            rel_path: row.get(1)?,
            hash: row.get(2)?,
            size: row.get(3)?,
        })
    })?;
    Ok(rows.filter_map(|row| row.ok()).collect())
}

fn safe_backup_component<'a>(value: &'a str, what: &str) -> Result<&'a str> {
    if value.is_empty()
        || value.len() > 128
        || !value
            .chars()
            .all(|c| c.is_ascii_alphanumeric() || c == '-' || c == '_')
    {
        anyhow::bail!("unsafe {what} in backup index: {value}");
    }
    Ok(value)
}

fn backup_version_target(base: &Path, row: &VersionRow) -> Result<PathBuf> {
    let filename = row
        .path
        .rsplit(['/', '\\'])
        .next()
        .filter(|name| !name.is_empty())
        .ok_or_else(|| anyhow::anyhow!("version row has no backup filename"))?;
    if filename.len() > 255
        || filename == ".."
        || filename == "."
        || !filename
            .chars()
            .all(|c| c.is_ascii_alphanumeric() || c == '.' || c == '_' || c == '-')
    {
        anyhow::bail!("unsafe version backup filename in backup index");
    }
    let file_id = safe_backup_component(&row.file_id, "file id")?;
    Ok(base.join("versions").join(file_id).join(filename))
}

fn backup_document_target(base: &Path, row: &DocumentRow) -> Result<PathBuf> {
    let root_id = safe_backup_component(&row.root_id, "root id")?;
    join_relative(&base.join("documents").join(root_id), &row.rel_path)
}

fn resolve_backup_dir(path: &Path) -> Result<PathBuf> {
    if path.join("manifest.json").is_file() {
        return Ok(path.to_path_buf());
    }
    let mut candidates = Vec::new();
    if let Ok(entries) = std::fs::read_dir(path) {
        for entry in entries.filter_map(|entry| entry.ok()) {
            let child = entry.path();
            if child.is_dir() && child.join("manifest.json").is_file() {
                candidates.push(child);
            }
        }
    }
    if candidates.len() == 1 {
        return Ok(candidates.remove(0));
    }
    if candidates.is_empty() {
        anyhow::bail!("choose a DocWorkspace workspace backup folder");
    }
    anyhow::bail!(
        "this folder contains more than one workspace backup; choose the backup folder itself"
    );
}

fn read_manifest(path: &Path) -> Result<serde_json::Value> {
    let text =
        std::fs::read_to_string(path.join("manifest.json")).context("reading backup manifest")?;
    let manifest: serde_json::Value =
        serde_json::from_str(&text).context("parsing backup manifest")?;
    if manifest.get("format").and_then(|v| v.as_str()) != Some(FORMAT) {
        anyhow::bail!("this folder is not a DocWorkspace workspace backup");
    }
    if manifest.get("format_version").and_then(|v| v.as_i64()) != Some(FORMAT_VERSION) {
        anyhow::bail!("this workspace backup uses a format this app does not understand");
    }
    let expected = manifest
        .get("index_hash")
        .and_then(|v| v.as_str())
        .filter(|value| !value.is_empty())
        .ok_or_else(|| {
            anyhow::anyhow!("workspace backup manifest does not record the index hash")
        })?;
    let index_path = path.join("index").join("docworkspace.db");
    let actual = util::blake3_file(&index_path).context("hashing backup index")?;
    if actual != expected {
        anyhow::bail!("backup index does not match its manifest");
    }
    Ok(manifest)
}

/// Export a consistent, verified disaster-recovery folder. The SQLite snapshot
/// fixes the metadata point in time; every copied byte is compared with the
/// hash recorded in that snapshot, so a race with a writer fails the export
/// rather than producing a comforting but inconsistent backup.
pub fn export_workspace_backup(directory: &Path) -> Result<serde_json::Value> {
    export_workspace_backup_mode(directory, false)
}

/// A managed backup is one DocWorkspace may prune under the retention count
/// the person chose for that backup destination. Manual exports are never
/// pruned automatically.
pub fn export_workspace_backup_mode(
    directory: &Path,
    automatic: bool,
) -> Result<serde_json::Value> {
    let created_at = db::now_ms();
    let stamp = chrono::Local::now().format("%Y-%m-%d-%H%M%S");
    let mut final_dir = directory.join(format!("DocWorkspace-backup-{stamp}"));
    if final_dir.exists() {
        final_dir = directory.join(format!("DocWorkspace-backup-{stamp}-{created_at}"));
    }
    if final_dir.exists() {
        anyhow::bail!("a backup with this timestamp already exists; try again");
    }
    let temp_dir = directory.join(format!(
        ".docworkspace-backup-tmp-{}-{}",
        std::process::id(),
        created_at
    ));
    let _ = std::fs::remove_dir_all(&temp_dir);
    std::fs::create_dir_all(&temp_dir).context("creating backup staging folder")?;

    let result = (|| {
        let scan = index::scan_roots().context("scanning the workspace before backup")?;
        if !scan.errors.is_empty() {
            anyhow::bail!(
                "the workspace could not be fully scanned before backup: {}",
                scan.errors.join("; ")
            );
        }
        let snapshot = db::snapshot_index().context("refreshing the workspace index snapshot")?;
        let index_target = temp_dir.join("index").join("docworkspace.db");
        std::fs::create_dir_all(index_target.parent().unwrap())?;
        std::fs::copy(&snapshot, &index_target).context("copying index into backup")?;
        if let Ok(file) = std::fs::File::open(&index_target) {
            let _ = file.sync_all();
        }
        let conn = open_index(&index_target)?;

        let mut version_count = 0i64;
        let mut version_bytes = 0i64;
        let mut copied_versions = HashSet::new();
        for row in version_rows(&conn)? {
            let source = PathBuf::from(&row.path);
            if !source.is_file() {
                anyhow::bail!("a version backup is missing: {}", source.display());
            }
            let target = backup_version_target(&temp_dir, &row)?;
            if copied_versions.insert(target.clone()) {
                version_bytes += copy_verified(&source, &target, &row.hash, row.size)? as i64;
            }
            version_count += 1;
        }

        let mut document_count = 0i64;
        let mut document_bytes = 0i64;
        for row in document_rows(&conn)? {
            if row.hash.is_empty() {
                anyhow::bail!(
                    "{} has no recorded integrity hash; scan the workspace before backing it up",
                    row.rel_path
                );
            }
            let source = index::resolve_read_target(&row.root_id, &row.rel_path)
                .with_context(|| format!("resolving {}", row.rel_path))?;
            let target = backup_document_target(&temp_dir, &row)?;
            document_bytes += copy_verified(&source, &target, &row.hash, row.size)? as i64;
            document_count += 1;
        }

        let index_hash = util::blake3_file(&index_target).context("hashing backup index")?;
        let index_bytes = std::fs::metadata(&index_target)
            .map(|m| m.len())
            .unwrap_or(0) as i64;
        let manifest = json!({
            "format": FORMAT,
            "format_version": FORMAT_VERSION,
            "created_at": created_at,
            "app_version": env!("CARGO_PKG_VERSION"),
            "host_id": identity::get().host_id,
            "host_name": identity::get().host_name,
            "index_hash": index_hash,
            "index_bytes": index_bytes,
            "documents": { "count": document_count, "bytes": document_bytes },
            "versions": { "count": version_count, "bytes": version_bytes },
            "complete": true,
            "automatic": automatic,
        });
        let manifest_text = serde_json::to_string_pretty(&manifest)?;
        util::atomic_write(&temp_dir.join("manifest.json"), manifest_text.as_bytes())
            .context("writing backup manifest")?;
        util::flush_dir(&temp_dir);
        std::fs::rename(&temp_dir, &final_dir).context("placing completed backup")?;
        Ok(json!({
            "path": final_dir.to_string_lossy(),
            "bytes": index_bytes + document_bytes + version_bytes,
            "documents": document_count,
            "document_bytes": document_bytes,
            "versions": version_count,
            "version_bytes": version_bytes,
        }))
    })();

    if result.is_err() {
        let _ = std::fs::remove_dir_all(&temp_dir);
    }
    result
}

fn validate_version_payloads(conn: &Connection, backup_dir: &Path) -> Result<(i64, i64)> {
    let mut version_count = 0i64;
    let mut version_bytes = 0i64;
    let mut checked = HashSet::new();
    for row in version_rows(conn)? {
        let path = backup_version_target(backup_dir, &row)?;
        if checked.insert(path.clone()) {
            let size = std::fs::metadata(&path)
                .map(|m| m.len() as i64)
                .with_context(|| format!("missing version backup {}", path.display()))?;
            let hash = util::blake3_file(&path)
                .with_context(|| format!("reading version backup {}", path.display()))?;
            if size != row.size || hash != row.hash {
                anyhow::bail!("version backup {} is damaged", path.display());
            }
            version_bytes += size;
        }
        version_count += 1;
    }
    Ok((version_count, version_bytes))
}

fn validate_payloads(backup_dir: &Path, include_documents: bool) -> Result<(i64, i64, i64, i64)> {
    read_manifest(backup_dir)?;
    let conn = open_index(&backup_dir.join("index").join("docworkspace.db"))?;
    let (version_count, version_bytes) = validate_version_payloads(&conn, backup_dir)?;

    let mut document_count = 0i64;
    let mut document_bytes = 0i64;
    if include_documents {
        for row in document_rows(&conn)? {
            let path = backup_document_target(backup_dir, &row)?;
            let size = std::fs::metadata(&path)
                .map(|m| m.len() as i64)
                .with_context(|| format!("missing backed-up document {}", path.display()))?;
            let hash = util::blake3_file(&path)
                .with_context(|| format!("reading backed-up document {}", path.display()))?;
            if size != row.size || hash != row.hash {
                anyhow::bail!("backed-up document {} is damaged", path.display());
            }
            document_bytes += size;
            document_count += 1;
        }
    }
    Ok((document_count, document_bytes, version_count, version_bytes))
}

pub fn inspect_workspace_backup(backup_dir: &Path) -> Result<serde_json::Value> {
    let backup_dir = resolve_backup_dir(backup_dir)?;
    let manifest = read_manifest(&backup_dir)?;
    let (documents, document_bytes, versions, version_bytes) =
        validate_payloads(&backup_dir, true)?;
    Ok(json!({
        "path": backup_dir.to_string_lossy(),
        "created_at": manifest.get("created_at").and_then(|v| v.as_i64()).unwrap_or(0),
        "host_name": manifest.get("host_name").and_then(|v| v.as_str()).unwrap_or("Unknown PC"),
        "app_version": manifest.get("app_version").and_then(|v| v.as_str()).unwrap_or("unknown"),
        "documents": documents,
        "document_bytes": document_bytes,
        "versions": versions,
        "version_bytes": version_bytes,
    }))
}

/// Copy backed-up current documents into a fresh folder. Recovery never
/// overwrites a live workspace path; the person chooses where these extracted
/// copies land, then can approve that folder again if this is a new PC.
pub fn extract_workspace_documents(
    backup_dir: &Path,
    destination: &Path,
) -> Result<serde_json::Value> {
    let backup_dir = resolve_backup_dir(backup_dir)?;
    validate_payloads(&backup_dir, true)?;
    let conn = open_index(&backup_dir.join("index").join("docworkspace.db"))?;
    let stamp = chrono::Local::now().format("%Y-%m-%d-%H%M%S");
    let out_dir = destination.join(format!("DocWorkspace-recovered-{stamp}"));
    std::fs::create_dir_all(&out_dir).context("creating recovery folder")?;

    let mut root_names = std::collections::HashMap::new();
    {
        let mut stmt =
            conn.prepare("SELECT id, name, kind FROM roots ORDER BY name COLLATE NOCASE")?;
        let rows = stmt.query_map([], |row| {
            Ok((
                row.get::<_, String>(0)?,
                row.get::<_, String>(1)?,
                row.get::<_, String>(2)?,
            ))
        })?;
        let mut used = HashSet::new();
        for row in rows.filter_map(|row| row.ok()) {
            let (id, name, kind) = row;
            let cleaned: String = name
                .chars()
                .map(|c| {
                    if c.is_alphanumeric() || c == ' ' || c == '-' || c == '_' {
                        c
                    } else {
                        '-'
                    }
                })
                .collect();
            let mut candidate = cleaned.trim().trim_matches('.').to_string();
            if candidate.is_empty() {
                candidate = if kind == "file" {
                    "Recovered file"
                } else {
                    "Recovered folder"
                }
                .into();
            }
            if !used.insert(candidate.to_lowercase()) {
                candidate = format!("{}-{}", candidate, &id.chars().take(8).collect::<String>());
            }
            root_names.insert(id, candidate);
        }
    }

    let result = (|| {
        let mut count = 0i64;
        let mut bytes = 0i64;
        for row in document_rows(&conn)? {
            let source = backup_document_target(&backup_dir, &row)?;
            let root_name = root_names.get(&row.root_id).cloned().unwrap_or_else(|| {
                let cleaned: String = row
                    .root_id
                    .chars()
                    .filter(|c| c.is_ascii_alphanumeric() || *c == '-' || *c == '_')
                    .take(16)
                    .collect();
                if cleaned.is_empty() {
                    "Recovered share".to_string()
                } else {
                    format!("Recovered-{cleaned}")
                }
            });
            let target = join_relative(&out_dir.join(root_name), &row.rel_path)?;
            bytes += copy_verified(&source, &target, &row.hash, row.size)? as i64;
            count += 1;
        }
        util::flush_dir(&out_dir);
        Ok::<serde_json::Value, anyhow::Error>(json!({
            "path": out_dir.to_string_lossy(),
            "documents": count,
            "bytes": bytes,
        }))
    })();
    if result.is_err() {
        let _ = std::fs::remove_dir_all(&out_dir);
    }
    result
}

pub fn workspace_restore_staging_dir() -> PathBuf {
    db::data_dir().join("workspace-restore-staging")
}

/// Stage metadata and version payloads for the next start. Document copies are
/// deliberately not copied into application data: they are recovered through
/// the explicit extraction action rather than silently overwriting live files.
pub fn stage_workspace_restore(backup_dir: &Path) -> Result<serde_json::Value> {
    let backup_dir = resolve_backup_dir(backup_dir)?;
    let summary = inspect_workspace_backup(&backup_dir)?;
    let staging = workspace_restore_staging_dir();
    let temp = db::data_dir().join(format!(
        ".workspace-restore-staging-tmp-{}",
        std::process::id()
    ));
    let _ = std::fs::remove_dir_all(&temp);

    let result = (|| {
        std::fs::create_dir_all(temp.join("versions"))
            .context("creating workspace restore staging")?;
        util::atomic_write(
            &temp.join("versions").join(".workspace-restore-payload"),
            b"docworkspace workspace restore payload
",
        )
        .context("marking restore payload")?;
        std::fs::copy(
            backup_dir.join("index").join("docworkspace.db"),
            temp.join("docworkspace.db"),
        )
        .context("copying backup index into restore staging")?;
        if let Ok(file) = std::fs::File::open(temp.join("docworkspace.db")) {
            let _ = file.sync_all();
        }

        let conn = open_index(&backup_dir.join("index").join("docworkspace.db"))?;
        let mut copied = HashSet::new();
        for row in version_rows(&conn)? {
            let source = backup_version_target(&backup_dir, &row)?;
            let target = backup_version_target(&temp, &row)?;
            if copied.insert(target.clone()) {
                copy_verified(&source, &target, &row.hash, row.size)?;
            }
        }
        util::flush_dir(&temp);
        Ok::<(), anyhow::Error>(())
    })();

    if let Err(error) = result {
        let _ = std::fs::remove_dir_all(&temp);
        return Err(error);
    }

    // A partial staging directory must never be what startup discovers. The
    // previous staged restore remains untouched until the complete replacement
    // is durable enough to move into place.
    let previous = db::data_dir().join(format!(
        ".workspace-restore-staging-previous-{}",
        std::process::id()
    ));
    let _ = std::fs::remove_dir_all(&previous);
    if staging.exists() {
        std::fs::rename(&staging, &previous).context("preserving previous staged restore")?;
    }
    if let Err(error) = std::fs::rename(&temp, &staging) {
        if previous.exists() {
            let _ = std::fs::rename(&previous, &staging);
        }
        let _ = std::fs::remove_dir_all(&temp);
        return Err(error).context("placing staged workspace restore");
    }
    let _ = std::fs::remove_dir_all(&previous);
    Ok(json!({
        "restart_required": true,
        "versions": summary.get("versions").cloned().unwrap_or(json!(0)),
    }))
}

/// Apply the staged workspace restore before the live database opens. Current
/// metadata and payload files are preserved beside the data folder, never
/// silently destroyed.
pub fn apply_staged_workspace_restore() -> Result<bool> {
    let staging = workspace_restore_staging_dir();
    if !staging.exists() {
        return Ok(false);
    }
    let staged_index = staging.join("docworkspace.db");
    let staged_conn = open_index(&staged_index)?;
    validate_version_payloads(&staged_conn, &staging)
        .context("staged workspace restore is incomplete or damaged")?;
    drop(staged_conn);

    let data = db::data_dir();
    let live_db = db::db_path();
    // Do not call backups_dir here: it creates the directory, and restore needs
    // to know whether a real pre-existing payload directory was present.
    let live_backups = data.join("backups");
    let stamp = db::now_ms();
    let preserved_db =
        live_db.with_file_name(format!("docworkspace.db.before-workspace-restore-{stamp}"));
    let preserved_backups = data.join(format!("backups.before-workspace-restore-{stamp}"));
    let marker_name = ".workspace-restore-payload";
    let staged_versions = staging.join("versions");
    let payload_already_placed =
        !staged_versions.exists() && live_backups.join(marker_name).is_file();

    // Prepare the small index replacement before touching either live store.
    // fsync it now so the final rename is metadata-only rather than the moment
    // bytes are first written.
    let temp_index = data.join(format!(
        ".docworkspace-restored-index-{}",
        std::process::id()
    ));
    let _ = std::fs::remove_file(&temp_index);
    std::fs::copy(&staged_index, &temp_index).context("preparing restored workspace index")?;
    if let Ok(file) = std::fs::File::open(&temp_index) {
        let _ = file.sync_all();
    }

    if !payload_already_placed {
        if live_backups.exists() {
            std::fs::rename(&live_backups, &preserved_backups)
                .context("preserving current version backups")?;
        }
        if staged_versions.exists() {
            if let Err(error) = std::fs::rename(&staged_versions, &live_backups) {
                if preserved_backups.exists() {
                    let _ = std::fs::rename(&preserved_backups, &live_backups);
                }
                let _ = std::fs::remove_file(&temp_index);
                return Err(error).context("placing restored version backups");
            }
        } else {
            std::fs::create_dir_all(&live_backups)?;
        }
    }

    if live_db.exists() {
        std::fs::rename(&live_db, &preserved_db).context("preserving current index")?;
    }
    for suffix in ["-wal", "-shm"] {
        let sibling = PathBuf::from(format!("{}{suffix}", live_db.display()));
        let archived = PathBuf::from(format!("{}{suffix}", preserved_db.display()));
        if sibling.exists() {
            let _ = std::fs::rename(&sibling, &archived);
        }
    }
    if let Err(error) = std::fs::rename(&temp_index, &live_db) {
        if preserved_db.exists() {
            let _ = std::fs::rename(&preserved_db, &live_db);
        }
        return Err(error).context("restoring workspace index");
    }
    let _ = std::fs::remove_dir_all(&staging);
    let _ = std::fs::remove_file(live_backups.join(marker_name));
    crate::diag_eprintln!(
        "[backup] workspace restore applied; previous index/backups preserved at {} and {}",
        preserved_db.display(),
        preserved_backups.display()
    );
    Ok(true)
}

/// Version rows are metadata and therefore portable; their original absolute
/// payload paths often are not. After a workspace restore, match rows whose old
/// path is gone to the verified payload copied under this PC's backup folder.
fn heal_restored_version_paths_in(conn: &Connection, backups_dir: &Path) -> Result<i64> {
    let mut stmt = conn.prepare("SELECT id, file_id, content_hash, size, path FROM versions")?;
    let rows: Vec<(String, String, String, i64, String)> = stmt
        .query_map([], |row| {
            Ok((
                row.get(0)?,
                row.get(1)?,
                row.get(2)?,
                row.get(3)?,
                row.get(4)?,
            ))
        })?
        .filter_map(|row| row.ok())
        .collect();
    drop(stmt);
    let mut healed = 0i64;
    for (id, file_id, expected_hash, expected_size, old_path) in rows {
        if Path::new(&old_path).is_file() {
            continue;
        }
        let Some(filename) = Path::new(&old_path).file_name() else {
            continue;
        };
        let Ok(file_id) = safe_backup_component(&file_id, "file id") else {
            continue;
        };
        let candidate = backups_dir.join(file_id).join(filename);
        if !candidate.is_file() {
            continue;
        }
        let size_matches = std::fs::metadata(&candidate)
            .map(|m| m.len() as i64 == expected_size)
            .unwrap_or(false);
        let hash_matches = size_matches
            && util::blake3_file(&candidate)
                .map(|hash| hash == expected_hash)
                .unwrap_or(false);
        if hash_matches {
            conn.execute(
                "UPDATE versions SET path = ?1 WHERE id = ?2",
                rusqlite::params![candidate.to_string_lossy().to_string(), id],
            )?;
            healed += 1;
        }
    }
    Ok(healed)
}

pub fn heal_restored_version_paths() -> Result<i64> {
    let conn = db::db().conn();
    heal_restored_version_paths_in(&conn, &db::backups_dir())
}

#[cfg(test)]
mod tests {
    use super::*;

    /// The brief's rule: never claim backup works without completing a
    /// restore test. This is the whole chain with real bytes — scan, export,
    /// lose the originals, recover documents byte-for-byte, and verify the
    /// backup index can be staged for restore without damage.
    #[test]
    fn full_chain_backup_and_recovery_returns_byte_identical_documents() {
        let stamp = db::now_ms();
        let base = std::env::temp_dir().join(format!("docworkspace-chain-{stamp}"));
        let docs = base.join("docs");
        let backup_dest = base.join("backups");
        let extract_dest = base.join("extract");
        std::fs::create_dir_all(&docs).unwrap();
        std::fs::create_dir_all(&backup_dest).unwrap();
        std::fs::create_dir_all(&extract_dest).unwrap();
        let content_a = b"# the chain test\n\nthese exact bytes must come back.\n".repeat(30);
        let content_b: Vec<u8> = (0..5000u32).map(|i| (i % 251) as u8).collect();
        std::fs::write(docs.join("notes.md"), &content_a).unwrap();
        std::fs::create_dir_all(docs.join("Photos")).unwrap();
        std::fs::write(docs.join("Photos").join("binary.bin"), &content_b).unwrap();

        let root_id = uuid::Uuid::now_v7().to_string();
        {
            let conn = db::db().conn();
            conn.execute(
                "INSERT INTO roots (id, path, name, kind, access_mode, recursive, paused, created_at) VALUES (?1, ?2, ?3, 'folder', 'EDIT', 1, 0, ?4)",
                rusqlite::params![root_id, docs.to_string_lossy(), "ChainTest", db::now_ms()],
            )
            .unwrap();
        }
        crate::index::scan_root_id(&root_id).unwrap();

        let exported = export_workspace_backup(&backup_dest).unwrap();
        let backup_dir = std::fs::read_dir(&backup_dest)
            .unwrap()
            .map(|e| e.unwrap().path())
            .find(|p| p.is_dir() && p.join("manifest.json").is_file())
            .unwrap();
        let _ = exported;
        assert!(backup_dir.join("manifest.json").is_file());

        // Lose the originals completely.
        std::fs::remove_dir_all(&docs).unwrap();
        assert!(!docs.exists());

        // Recover the documents from nothing but the backup.
        let recovered = extract_workspace_documents(&backup_dir, &extract_dest).unwrap();
        assert!(recovered["documents"].as_i64().unwrap_or(0) >= 2);
        let recovery_root = std::fs::read_dir(&extract_dest)
            .unwrap()
            .map(|e| e.unwrap().path())
            .find(|p| p.is_dir())
            .unwrap();
        let mut notes = None;
        let mut binary = None;
        for entry in walkdir(&recovery_root) {
            if entry.ends_with("notes.md") {
                notes = Some(std::fs::read(&entry).unwrap());
            }
            if entry.ends_with("binary.bin") {
                binary = Some(std::fs::read(&entry).unwrap());
            }
        }
        assert_eq!(notes.as_deref(), Some(content_a.as_slice()), "text bytes differ after recovery");
        assert_eq!(binary.as_deref(), Some(content_b.as_slice()), "binary bytes differ after recovery");

        // And the backup index must stage cleanly — proof the workspace itself
        // can come back, not only the documents inside it.
        let staged = stage_workspace_restore(&backup_dir).unwrap();
        assert_eq!(staged["restart_required"], serde_json::json!(true));
        // Do not apply it here: applying replaces the process-wide test index.
        // The apply path is gated by validate_version_payloads within stage,
        // which is the damage check that matters before any replacement.
        let _ = std::fs::remove_dir_all(workspace_restore_staging_dir());

        {
            let conn = db::db().conn();
            let _ = conn.execute("DELETE FROM files WHERE root_id = ?1", [&root_id]);
            let _ = conn.execute("DELETE FROM roots WHERE id = ?1", [&root_id]);
        }
        let _ = std::fs::remove_dir_all(&base);
    }

    fn walkdir(root: &Path) -> Vec<std::path::PathBuf> {
        let mut out = Vec::new();
        let mut stack = vec![root.to_path_buf()];
        while let Some(dir) = stack.pop() {
            if let Ok(entries) = std::fs::read_dir(&dir) {
                for entry in entries.flatten() {
                    let path = entry.path();
                    if path.is_dir() {
                        stack.push(path);
                    } else {
                        out.push(path);
                    }
                }
            }
        }
        out
    }

    #[test]
    fn relative_backup_paths_reject_traversal() {
        let base = Path::new("backup");
        assert!(join_relative(base, "Documents/notes.md")
            .unwrap()
            .ends_with("notes.md"));
        assert!(join_relative(base, "../secrets.txt").is_err());
        assert!(join_relative(base, "C:/Windows/system.ini").is_err());
    }

    #[test]
    fn backup_layout_rejects_unsafe_ids() {
        let version = VersionRow {
            file_id: "../outside".into(),
            hash: "hash".into(),
            size: 1,
            path: "/tmp/data/backups/file-1/2-123.bak".into(),
        };
        assert!(backup_version_target(Path::new("backup"), &version).is_err());
        let document = DocumentRow {
            root_id: "..".into(),
            rel_path: "notes.md".into(),
            hash: "hash".into(),
            size: 1,
        };
        assert!(backup_document_target(Path::new("backup"), &document).is_err());
    }

    #[test]
    fn damaged_version_payloads_are_rejected_before_use() {
        let dir =
            std::env::temp_dir().join(format!("docworkspace-damaged-version-{}", db::now_ms()));
        let file_dir = dir.join("versions").join("file-1");
        std::fs::create_dir_all(&file_dir).unwrap();
        std::fs::write(file_dir.join("1-1.bak"), b"different bytes").unwrap();
        let conn = Connection::open_in_memory().unwrap();
        conn.execute("CREATE TABLE versions (id TEXT PRIMARY KEY, file_id TEXT, rev INTEGER, content_hash TEXT, size INTEGER, path TEXT, created_at INTEGER)", []).unwrap();
        conn.execute(
            "INSERT INTO versions VALUES ('v1', 'file-1', 1, 'expected-hash', 14, '/old/profile/backups/file-1/1-1.bak', 1)",
            [],
        ).unwrap();
        assert!(validate_version_payloads(&conn, &dir).is_err());
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn restored_version_paths_relocate_only_when_payloads_verify() {
        let dir = std::env::temp_dir().join(format!("docworkspace-relocate-test-{}", db::now_ms()));
        let backups = dir.join("backups");
        let file_dir = backups.join("file-1");
        std::fs::create_dir_all(&file_dir).unwrap();
        let payload = file_dir.join("1-1.bak");
        std::fs::write(&payload, b"portable bytes").unwrap();
        let hash = util::blake3_file(&payload).unwrap();

        let conn = Connection::open_in_memory().unwrap();
        conn.execute("CREATE TABLE versions (id TEXT PRIMARY KEY, file_id TEXT, rev INTEGER, content_hash TEXT, size INTEGER, path TEXT, created_at INTEGER)", []).unwrap();
        conn.execute(
            "INSERT INTO versions VALUES ('v1', 'file-1', 1, ?1, ?2, '/old/profile/backups/file-1/1-1.bak', 1)",
            rusqlite::params![hash, b"portable bytes".len() as i64],
        ).unwrap();
        assert_eq!(heal_restored_version_paths_in(&conn, &backups).unwrap(), 1);
        let relocated: String = conn
            .query_row("SELECT path FROM versions WHERE id = 'v1'", [], |row| {
                row.get(0)
            })
            .unwrap();
        assert_eq!(relocated, payload.to_string_lossy());

        conn.execute(
            "INSERT INTO versions VALUES ('v2', 'file-1', 1, 'wrong-hash', ?1, '/old/profile/backups/file-1/1-1.bak', 1)",
            rusqlite::params![b"portable bytes".len() as i64],
        ).unwrap();
        assert_eq!(heal_restored_version_paths_in(&conn, &backups).unwrap(), 0);
        let untouched: String = conn
            .query_row("SELECT path FROM versions WHERE id = 'v2'", [], |row| {
                row.get(0)
            })
            .unwrap();
        assert!(untouched.starts_with("/old/profile/"));
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn a_containing_folder_resolves_one_backup_but_not_several() {
        let dir =
            std::env::temp_dir().join(format!("docworkspace-backup-resolve-{}", db::now_ms()));
        let backup = dir.join("DocWorkspace-backup-1");
        std::fs::create_dir_all(&backup).unwrap();
        std::fs::write(backup.join("manifest.json"), b"{}").unwrap();
        assert_eq!(resolve_backup_dir(&dir).unwrap(), backup);
        let second = dir.join("DocWorkspace-backup-2");
        std::fs::create_dir_all(&second).unwrap();
        std::fs::write(second.join("manifest.json"), b"{}").unwrap();
        assert!(resolve_backup_dir(&dir).is_err());
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn immutable_index_open_does_not_create_wal_sidecars() {
        let dir =
            std::env::temp_dir().join(format!("docworkspace-immutable-test-{}", db::now_ms()));
        std::fs::create_dir_all(&dir).unwrap();
        let path = dir.join("docworkspace.db");
        let conn = Connection::open(&path).unwrap();
        conn.execute("CREATE TABLE roots (id TEXT PRIMARY KEY, path TEXT NOT NULL, name TEXT NOT NULL, created_at INTEGER NOT NULL)", []).unwrap();
        conn.execute("INSERT INTO roots VALUES ('r', '/tmp', 'tmp', 1)", [])
            .unwrap();
        conn.execute("CREATE VIRTUAL TABLE file_text USING fts5(file_id UNINDEXED, content, extract_status UNINDEXED)", [])
            .unwrap();
        conn.execute("INSERT INTO file_text VALUES ('f1', 'searchable text', 'OK')", [])
            .unwrap();
        conn.pragma_update(None, "journal_mode", "WAL").unwrap();
        drop(conn);
        let checked = open_index(&path).unwrap();
        let count: i64 = checked
            .query_row("SELECT COUNT(*) FROM roots", [], |row| row.get(0))
            .unwrap();
        assert_eq!(count, 1);
        drop(checked);
        assert!(
            !dir.join("docworkspace.db-wal").exists()
                || std::fs::metadata(dir.join("docworkspace.db-wal"))
                    .unwrap()
                    .len()
                    == 0
        );
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn restored_filenames_stay_under_their_file_folder() {
        let row = VersionRow {
            file_id: "file-1".into(),
            hash: "hash".into(),
            size: 1,
            path: "/tmp/data/backups/file-1/2-123.bak".into(),
        };
        let target = backup_version_target(Path::new("backup"), &row).unwrap();
        assert!(target.ends_with(Path::new("versions/file-1/2-123.bak")));
    }
}
