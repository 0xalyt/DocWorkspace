use anyhow::{Context, Result};
use rusqlite::{backup::Backup, Connection};
use std::path::PathBuf;
use std::sync::{Mutex, MutexGuard, OnceLock};

const SCHEMA: &str = r#"
CREATE TABLE IF NOT EXISTS roots (
    id          TEXT PRIMARY KEY,
    path        TEXT NOT NULL UNIQUE,
    name        TEXT NOT NULL,
    created_at  INTEGER NOT NULL
);

CREATE TABLE IF NOT EXISTS files (
    id            TEXT PRIMARY KEY,
    root_id       TEXT NOT NULL REFERENCES roots(id) ON DELETE CASCADE,
    rel_path      TEXT NOT NULL,
    name          TEXT NOT NULL,
    size          INTEGER NOT NULL DEFAULT 0,
    rev           INTEGER NOT NULL DEFAULT 1,
    content_hash  TEXT NOT NULL DEFAULT '',
    mtime         INTEGER NOT NULL DEFAULT 0,
    deleted       INTEGER NOT NULL DEFAULT 0,
    updated_at    INTEGER NOT NULL DEFAULT 0,
    -- Why the file left the disk: '' = live or unknown, 'api' = a deliberate
    -- delete through DocWorkspace, 'vanished' = gone without our say-so.
    -- Only 'vanished' files are listed as missing; an 'api' delete is done
    -- and the row stays only for version history and restore.
    deleted_kind  TEXT NOT NULL DEFAULT ''
);
CREATE UNIQUE INDEX IF NOT EXISTS idx_files_path ON files(root_id, rel_path);
CREATE INDEX IF NOT EXISTS idx_files_root ON files(root_id);

-- Monotonic index epoch. Aggregates such as size/revision sums are only
-- probabilistic fingerprints: two compensating changes can theoretically land
-- on the same tuple. SQLite triggers make this counter advance for every files
-- table mutation no matter which scan/operation/recovery path caused it, while
-- scan reconciliation advances it once when the exact folder set below changes.
-- Over-notifying remains safe and under-notifying is the data-loss case.
CREATE TABLE IF NOT EXISTS index_epochs (
    root_id TEXT PRIMARY KEY REFERENCES roots(id) ON DELETE CASCADE,
    epoch   INTEGER NOT NULL DEFAULT 0
);

-- Exact visible-folder reconciliation state. Folders are not indexed files,
-- but creating or removing one still changes what Browse and folder statistics
-- show; comparing this set during a scan means the monotonic epoch cannot miss
-- a folder-only filesystem change.
CREATE TABLE IF NOT EXISTS folder_entries (
    root_id   TEXT NOT NULL REFERENCES roots(id) ON DELETE CASCADE,
    rel_path  TEXT NOT NULL,
    PRIMARY KEY (root_id, rel_path)
);
DROP TRIGGER IF EXISTS files_epoch_insert;
CREATE TRIGGER files_epoch_insert AFTER INSERT ON files BEGIN
    INSERT INTO index_epochs (root_id, epoch) VALUES (NEW.root_id, 1)
    ON CONFLICT(root_id) DO UPDATE SET epoch = epoch + 1;
END;
DROP TRIGGER IF EXISTS files_epoch_update;
CREATE TRIGGER files_epoch_update AFTER UPDATE ON files BEGIN
    INSERT INTO index_epochs (root_id, epoch) VALUES (NEW.root_id, 1)
    ON CONFLICT(root_id) DO UPDATE SET epoch = epoch + 1;
    INSERT INTO index_epochs (root_id, epoch)
        SELECT OLD.root_id, 1 WHERE OLD.root_id <> NEW.root_id
    ON CONFLICT(root_id) DO UPDATE SET epoch = epoch + 1;
END;
DROP TRIGGER IF EXISTS files_epoch_delete;
CREATE TRIGGER files_epoch_delete AFTER DELETE ON files BEGIN
    INSERT INTO index_epochs (root_id, epoch) VALUES (OLD.root_id, 1)
    ON CONFLICT(root_id) DO UPDATE SET epoch = epoch + 1;
END;

-- Searchable document text. `file_id` and `extract_status` are join/truth
-- keys rather than indexed content; `content` is the only full-text column.
-- Rows are deleted with the file's live state so a deleted document's text is
-- not searchable.
CREATE VIRTUAL TABLE IF NOT EXISTS file_text USING fts5(file_id UNINDEXED, content, extract_status UNINDEXED, extractor_version UNINDEXED);

CREATE TABLE IF NOT EXISTS versions (
    id            TEXT PRIMARY KEY,
    file_id       TEXT NOT NULL,
    rev           INTEGER NOT NULL,
    content_hash  TEXT NOT NULL,
    size          INTEGER NOT NULL,
    path          TEXT NOT NULL,
    created_at    INTEGER NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_versions_file ON versions(file_id);

-- Folder recovery is deliberately separate from per-file version history. A
-- recursive delete moves the real folder tree into host-managed recovery
-- storage, including empty folders and unindexed/hidden files that the file
-- index does not know. root_id is evidence rather than a cascading foreign
-- key: removing a share must not silently orphan the only recovery copy.
CREATE TABLE IF NOT EXISTS folder_deletions (
    id            TEXT PRIMARY KEY,
    root_id       TEXT NOT NULL,
    rel_path      TEXT NOT NULL,
    name          TEXT NOT NULL,
    recovery_path TEXT NOT NULL,
    file_count    INTEGER NOT NULL DEFAULT 0,
    folder_count  INTEGER NOT NULL DEFAULT 0,
    total_bytes   INTEGER NOT NULL DEFAULT 0,
    link_count    INTEGER NOT NULL DEFAULT 0,
    state         TEXT NOT NULL,
    device_id     TEXT NOT NULL DEFAULT '',
    created_at    INTEGER NOT NULL,
    updated_at    INTEGER NOT NULL
);

CREATE TABLE IF NOT EXISTS ops (
    op_id            TEXT PRIMARY KEY,
    device_id        TEXT NOT NULL,
    file_id          TEXT NOT NULL,
    base_rev         INTEGER NOT NULL,
    state            TEXT NOT NULL,
    intent_hash      TEXT NOT NULL,
    new_rev          INTEGER,
    new_hash         TEXT,
    conflict_file_id TEXT,
    error            TEXT,
    created_at       INTEGER NOT NULL,
    updated_at       INTEGER NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_ops_state ON ops(state);

-- Resumable binary creation. The upload row is the durable intent while bytes
-- are still arriving; when complete it is folded into the normal ops ledger,
-- whose op_id is the same primary key. `received` is updated only after the
-- payload file has been fsynced, and extra unrecorded bytes are truncated
-- before another append so a crash cannot duplicate a chunk.
CREATE TABLE IF NOT EXISTS uploads (
    op_id         TEXT PRIMARY KEY,
    device_id     TEXT NOT NULL,
    kind          TEXT NOT NULL DEFAULT 'create_file',
    root_id       TEXT NOT NULL,
    file_id       TEXT NOT NULL DEFAULT '',
    base_rev      INTEGER NOT NULL DEFAULT 0,
    dir_path      TEXT NOT NULL,
    name          TEXT NOT NULL,
    size          INTEGER NOT NULL,
    sha256        TEXT NOT NULL,
    blake3        TEXT NOT NULL DEFAULT '',
    received      INTEGER NOT NULL DEFAULT 0,
    path          TEXT NOT NULL,
    state         TEXT NOT NULL,
    created_at    INTEGER NOT NULL,
    updated_at    INTEGER NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_uploads_state ON uploads(state);

CREATE TABLE IF NOT EXISTS devices (
    device_id     TEXT PRIMARY KEY,
    name          TEXT NOT NULL,
    token_hash    TEXT NOT NULL,
    paired_at     INTEGER NOT NULL,
    last_seen_at  INTEGER,
    revoked_at    INTEGER
);

CREATE TABLE IF NOT EXISTS pairing_sessions (
    id          TEXT PRIMARY KEY,
    code        TEXT NOT NULL,
    expires_at  INTEGER NOT NULL,
    used_at     INTEGER,
    created_at  INTEGER NOT NULL
);

CREATE TABLE IF NOT EXISTS conflicts (
    id                TEXT PRIMARY KEY,
    op_id             TEXT NOT NULL,
    file_id           TEXT NOT NULL,
    conflict_file_id  TEXT NOT NULL,
    device_id         TEXT NOT NULL,
    reason            TEXT NOT NULL,
    created_at        INTEGER NOT NULL,
    acknowledged_at   INTEGER
);

-- Per-resource device access. No row means "every paired device may read",
-- which keeps the common case simple; a row with allowed = 0 blocks one
-- trusted device without touching the others.
CREATE TABLE IF NOT EXISTS resource_devices (
    root_id     TEXT NOT NULL REFERENCES roots(id) ON DELETE CASCADE,
    device_id   TEXT NOT NULL,
    allowed     INTEGER NOT NULL DEFAULT 1,
    updated_at  INTEGER NOT NULL DEFAULT 0,
    PRIMARY KEY (root_id, device_id)
);
"#;

/// Additive migrations for databases created by earlier builds. Every step is
/// guarded, so opening an already-migrated database is a no-op.
fn migrate(conn: &Connection) -> Result<()> {
    // Operator-facing key/value settings, written through Tauri commands.
    conn.execute(
        "CREATE TABLE IF NOT EXISTS settings (key TEXT PRIMARY KEY, value TEXT NOT NULL)",
        [],
    )?;
    let mut has_kind = false;
    {
        let mut stmt = conn.prepare("PRAGMA table_info(roots)")?;
        let names = stmt.query_map([], |row| row.get::<_, String>(1))?;
        for name in names.flatten() {
            if name == "kind" {
                has_kind = true;
            }
        }
    }
    if !has_kind {
        // Older databases only ever shared folders; that is the default.
        conn.execute(
            "ALTER TABLE roots ADD COLUMN kind TEXT NOT NULL DEFAULT 'folder'",
            [],
        )?;
    }

    let cols: Vec<String> = {
        let mut stmt = conn.prepare("PRAGMA table_info(roots)")?;
        let names = stmt.query_map([], |row| row.get::<_, String>(1))?;
        names.flatten().collect()
    };
    let add = |name: &str, ddl: &str| -> Result<()> {
        if !cols.iter().any(|c| c == name) {
            conn.execute(&format!("ALTER TABLE roots ADD COLUMN {ddl}"), [])?;
        }
        Ok(())
    };
    // Existing grants were folders the user explicitly shared, so they keep
    // full edit access and recursive indexing.
    add("access_mode", "access_mode TEXT NOT NULL DEFAULT 'EDIT'")?;
    add("recursive", "recursive INTEGER NOT NULL DEFAULT 1")?;
    add("paused", "paused INTEGER NOT NULL DEFAULT 0")?;
    add("granted_at", "granted_at INTEGER NOT NULL DEFAULT 0")?;
    add("verified_at", "verified_at INTEGER")?;
    conn.execute(
        "UPDATE roots SET granted_at = created_at WHERE granted_at = 0",
        [],
    )?;

    // Resumable uploads began as create-only rows. Replacement uploads need
    // the file and optimistic-lock revision recorded before any bytes arrive;
    // existing rows remain creates because that was the only possible meaning.
    let uploads_exists = conn.query_row(
        "SELECT COUNT(*) FROM sqlite_master WHERE type = 'table' AND name = 'uploads'",
        [],
        |row| row.get::<_, i64>(0),
    )? > 0;
    if uploads_exists {
        let upload_cols: Vec<String> = {
            let mut stmt = conn.prepare("PRAGMA table_info(uploads)")?;
            let names = stmt.query_map([], |row| row.get::<_, String>(1))?;
            names.flatten().collect()
        };
        for (name, ddl) in [
            ("kind", "kind TEXT NOT NULL DEFAULT 'create_file'"),
            ("file_id", "file_id TEXT NOT NULL DEFAULT ''"),
            ("base_rev", "base_rev INTEGER NOT NULL DEFAULT 0"),
        ] {
            if !upload_cols.iter().any(|c| c == name) {
                conn.execute(&format!("ALTER TABLE uploads ADD COLUMN {ddl}"), [])?;
            }
        }
    }

    // Which device produced the change this snapshot preserves. Without it a
    // history row says a document changed but not whether the phone or the PC
    // was responsible, which is the first question anyone asks of a bad edit.
    let version_cols: Vec<String> = {
        let mut stmt = conn.prepare("PRAGMA table_info(versions)")?;
        let names = stmt.query_map([], |row| row.get::<_, String>(1))?;
        names.flatten().collect()
    };
    if !version_cols.iter().any(|c| c == "device") {
        // Rows written before this column existed keep an empty value and are
        // shown as "Unknown device" rather than guessed at.
        conn.execute(
            "ALTER TABLE versions ADD COLUMN device TEXT NOT NULL DEFAULT ''",
            [],
        )?;
    }

    // Operation proof and diagnostics. `base_hash` is the index hash the edit
    // was written against; recovery uses it to distinguish "the replace landed"
    // from "someone else changed the file". `detail` carries the human reason
    // for a rejection so an OpQuery can explain it after the response is lost.
    let op_cols: Vec<String> = {
        let mut stmt = conn.prepare("PRAGMA table_info(ops)")?;
        let names = stmt.query_map([], |row| row.get::<_, String>(1))?;
        names.flatten().collect()
    };
    if !op_cols.iter().any(|c| c == "base_hash") {
        conn.execute(
            "ALTER TABLE ops ADD COLUMN base_hash TEXT NOT NULL DEFAULT ''",
            [],
        )?;
    }
    if !op_cols.iter().any(|c| c == "detail") {
        conn.execute(
            "ALTER TABLE ops ADD COLUMN detail TEXT NOT NULL DEFAULT ''",
            [],
        )?;
    }
    // Creation rows carry their target with the intent: op_id alone is not
    // enough to recover a file that did not exist when the ledger was written.
    for (name, ddl) in [
        ("kind", "kind TEXT NOT NULL DEFAULT 'replace_content'"),
        ("root_id", "root_id TEXT NOT NULL DEFAULT ''"),
        ("dir_path", "dir_path TEXT NOT NULL DEFAULT ''"),
        ("name", "name TEXT NOT NULL DEFAULT ''"),
    ] {
        if !op_cols.iter().any(|c| c == name) {
            conn.execute(&format!("ALTER TABLE ops ADD COLUMN {ddl}"), [])?;
        }
    }

    // Folder recovery predates release, but development databases may already
    // have the first shape of this table. Links are part of the tree shape even
    // though they are never followed or counted as file bytes.
    let folder_table_exists = conn.query_row(
        "SELECT COUNT(*) FROM sqlite_master WHERE type = 'table' AND name = 'folder_deletions'",
        [],
        |row| row.get::<_, i64>(0),
    )? > 0;
    if folder_table_exists {
        let folder_cols: Vec<String> = {
            let mut stmt = conn.prepare("PRAGMA table_info(folder_deletions)")?;
            let names = stmt.query_map([], |row| row.get::<_, String>(1))?;
            names.flatten().collect()
        };
        if !folder_cols.iter().any(|c| c == "link_count") {
            conn.execute(
                "ALTER TABLE folder_deletions ADD COLUMN link_count INTEGER NOT NULL DEFAULT 0",
                [],
            )?;
        }
    }

    // Why a file left the disk. Rows written before this column existed keep
    // an empty value, which code treats as an external vanish: a file deleted
    // before this upgrade can still be listed as missing, but a delete made
    // through the app after the upgrade is never listed again.
    let file_cols: Vec<String> = {
        let mut stmt = conn.prepare("PRAGMA table_info(files)")?;
        let names = stmt.query_map([], |row| row.get::<_, String>(1))?;
        names.flatten().collect()
    };
    if !file_cols.iter().any(|c| c == "deleted_kind") {
        conn.execute(
            "ALTER TABLE files ADD COLUMN deleted_kind TEXT NOT NULL DEFAULT ''",
            [],
        )?;
    }
    // Rows deleted before the column existed carry no reason. When the ledger
    // has a committed delete for that path, the app made the delete on purpose,
    // so it is safe to stop listing it as missing. Files that only vanished on
    // disk have no such record and stay visible as missing, which is the point.
    conn.execute(
        "UPDATE files SET deleted_kind = 'api'\n         WHERE deleted = 1 AND deleted_kind = ''\n           AND EXISTS (\n             SELECT 1 FROM ops o\n             WHERE o.kind = 'delete' AND o.state = 'COMMITTED'\n               AND (o.base_hash = files.rel_path OR files.rel_path LIKE o.base_hash || '/%')\n           )",
        [],
    )?;

    // The first FTS build had only file_id/content. Extraction status is part
    // of search truth for binary documents, and FTS tables cannot be altered,
    // so rebuild the derived index table when upgrading. The next scan
    // backfills rows; no user document or revision metadata is dropped.
    let text_cols: Vec<String> = {
        let mut stmt = conn.prepare("PRAGMA table_info(file_text)")?;
        let names = stmt.query_map([], |row| row.get::<_, String>(1))?;
        names.flatten().collect()
    };
    const FILE_TEXT_SHAPE: &str = "CREATE VIRTUAL TABLE file_text USING fts5(file_id UNINDEXED, content, extract_status UNINDEXED, extractor_version UNINDEXED, structure UNINDEXED);";
    if !text_cols.iter().any(|c| c == "extract_status")
        || !text_cols.iter().any(|c| c == "extractor_version")
        || !text_cols.iter().any(|c| c == "structure")
    {
        // Extractor output shapes evolve (xlsx learned row structure, then
        // docx learned heading structure). FTS tables cannot be altered, so
        // the derived index is rebuilt; the next scan re-extracts everything
        // exactly once and stamps it, after which only genuinely stale
        // versions re-parse. No user document or revision metadata is dropped.
        conn.execute_batch(&format!(
            "DROP TABLE IF EXISTS file_text;
             {FILE_TEXT_SHAPE}"
        ))?;
    }
    Ok(())
}

pub struct Db {
    conn: Mutex<Connection>,
    path: PathBuf,
}

impl Db {
    fn open(path: &PathBuf) -> Result<Self> {
        let conn = Connection::open(path)
            .with_context(|| format!("opening database {}", path.display()))?;
        conn.pragma_update(None, "journal_mode", "WAL")?;
        // FULL: a committed transaction is fsynced before we report success.
        conn.pragma_update(None, "synchronous", "FULL")?;
        conn.pragma_update(None, "foreign_keys", "ON")?;
        conn.busy_timeout(std::time::Duration::from_secs(5))?;
        conn.execute_batch(SCHEMA).context("applying schema")?;
        migrate(&conn).context("applying migrations")?;
        Ok(Self {
            conn: Mutex::new(conn),
            path: path.clone(),
        })
    }

    /// A corrupt database must not stop the host from starting. Quarantine the
    /// unreadable file and its WAL/SHM siblings, then create a fresh index. The
    /// user's documents are untouched, but shares, versions and device tokens
    /// are metadata that has to be set up again — hence the loud log line.
    ///
    /// Only a real corruption error is recovered this way: a permission or
    /// disk-full failure is reported, because replacing the file would destroy
    /// recoverable state without fixing the cause.
    fn open_resilient(path: &PathBuf) -> Result<Self> {
        match Self::open(path) {
            Ok(db) => Ok(db),
            Err(error) if is_corruption(&error) => {
                let stamp = now_ms();
                let quarantine = path.with_file_name(format!("docworkspace.db.corrupt-{stamp}"));
                crate::diag_eprintln!(
                    "[db] {error:#}; moving unreadable database to {} and starting a fresh index",
                    quarantine.display()
                );
                std::fs::rename(path, &quarantine).with_context(|| {
                    format!("quarantining database to {}", quarantine.display())
                })?;
                for suffix in ["-wal", "-shm"] {
                    let sibling = PathBuf::from(format!("{}{suffix}", path.display()));
                    let archived = PathBuf::from(format!("{}{suffix}", quarantine.display()));
                    if sibling.exists() {
                        let _ = std::fs::rename(&sibling, &archived);
                    }
                }
                let snapshot = index_snapshot_path_for(path);
                if snapshot.exists() {
                    if let Err(copy_error) = std::fs::copy(&snapshot, path) {
                        crate::diag_eprintln!("[db] could not restore index snapshot: {copy_error:#}");
                    } else {
                        match Self::open(path) {
                            Ok(db) => {
                                crate::diag_eprintln!(
                                    "[db] recovered the index from {}. Files on disk were not changed.",
                                    snapshot.display()
                                );
                                return Ok(db);
                            }
                            Err(open_error) => {
                                crate::diag_eprintln!("[db] index snapshot was not usable: {open_error:#}");
                                let _ = std::fs::remove_file(path);
                            }
                        }
                    }
                }
                crate::diag_eprintln!(
                    "[db] fresh index created; approved shares, version history and paired \
                     devices must be set up again. Files on disk were not changed."
                );
                Self::open(path).context("opening a fresh database after corruption")
            }
            Err(error) => Err(error),
        }
    }

    pub fn conn(&self) -> MutexGuard<'_, Connection> {
        // A poisoned mutex only means some thread panicked while holding it; the
        // connection itself is still usable for SQLite calls.
        self.conn
            .lock()
            .unwrap_or_else(|poison| poison.into_inner())
    }

    /// Write a consistent SQLite snapshot beside the live database. The live
    /// connection stays authoritative; the copy exists so a corrupt index does
    /// not also erase approved shares and paired-device metadata.
    pub fn snapshot_to(&self, destination: &PathBuf) -> Result<()> {
        let temp = destination.with_file_name(format!(
            "{}.tmp-{}",
            destination
                .file_name()
                .and_then(|name| name.to_str())
                .unwrap_or("docworkspace-index"),
            std::process::id()
        ));
        let _ = std::fs::remove_file(&temp);
        {
            let conn = self.conn();
            let mut target = Connection::open(&temp)
                .with_context(|| format!("opening index snapshot {}", temp.display()))?;
            let backup = Backup::new(&conn, &mut target).context("starting index snapshot")?;
            backup
                .run_to_completion(128, std::time::Duration::from_millis(20), None)
                .context("writing index snapshot")?;
        }
        std::fs::File::open(&temp)
            .and_then(|file| file.sync_all())
            .with_context(|| format!("flushing index snapshot {}", temp.display()))?;
        if let Some(parent) = destination.parent() {
            let _ = std::fs::create_dir_all(parent);
        }
        // `rename` does not reliably replace an existing file on Windows. The
        // complete replacement is already fsynced at `temp`; remove only the
        // old copy at the final instant, then atomically move the new one in.
        if destination.exists() {
            std::fs::remove_file(destination).with_context(|| {
                format!("replacing index snapshot {}", destination.display())
            })?;
        }
        std::fs::rename(&temp, destination).with_context(|| {
            format!("placing index snapshot at {}", destination.display())
        })?;
        Ok(())
    }

    /// A short-lived extra connection, used by helpers that may be called
    /// while the main connection is already held. Re-locking the same mutex
    /// there would deadlock.
    pub fn read(&self) -> Result<Connection> {
        // Read connections must follow the database that was actually opened.
        // Re-reading the environment here makes tests that isolate their data
        // directory open a different, empty SQLite file while the primary
        // connection still belongs to the process-wide database.
        let conn = Connection::open(&self.path).context("opening read connection")?;
        conn.busy_timeout(std::time::Duration::from_secs(5))?;
        Ok(conn)
    }
}

static DB: OnceLock<Db> = OnceLock::new();

/// SQLite reports corruption with these phrases; anything else (permissions,
/// a full disk, a locked file) must not cause a quarantine.
fn is_corruption(error: &anyhow::Error) -> bool {
    let text = format!("{error:#}").to_ascii_lowercase();
    text.contains("database disk image is malformed")
        || text.contains("file is not a database")
        || text.contains("not a database")
}

pub fn db() -> &'static Db {
    DB.get_or_init(|| {
        let path = db_path();
        Db::open_resilient(&path).unwrap_or_else(|e| panic!("database init failed: {e:#}"))
    })
}

pub fn try_db() -> Option<&'static Db> {
    DB.get()
}

#[cfg(test)]
fn data_dir_impl() -> PathBuf {
    // Unit tests share one process-wide database by design, but they must never
    // share the developer's real data directory or a mutable environment variable
    // that another parallel test can change underneath them. One fresh directory
    // per test process is the isolation boundary; test modules may still create
    // their own document roots beneath the OS temp directory.
    static TEST_DIR: OnceLock<PathBuf> = OnceLock::new();
    let dir = TEST_DIR.get_or_init(|| {
        let dir = std::env::temp_dir().join(format!(
            "docworkspace-test-process-{}",
            uuid::Uuid::now_v7()
        ));
        std::fs::create_dir_all(&dir).unwrap();
        dir
    });
    dir.clone()
}

#[cfg(not(test))]
fn data_dir_impl() -> PathBuf {
    if let Ok(custom) = std::env::var("DOCWORKSPACE_DATA_DIR") {
        let dir = PathBuf::from(custom);
        let _ = std::fs::create_dir_all(&dir);
        return dir;
    }
    let base = dirs::data_dir().unwrap_or_else(|| PathBuf::from("."));
    let dir = base.join("DocWorkspace");
    let _ = std::fs::create_dir_all(&dir);
    dir
}

pub fn data_dir() -> PathBuf {
    data_dir_impl()
}

pub fn db_path() -> PathBuf {
    data_dir().join("docworkspace.db")
}


fn index_snapshot_path_for(path: &std::path::Path) -> PathBuf {
    path.with_file_name("docworkspace.db.backup")
}

pub fn index_snapshot_path() -> PathBuf {
    index_snapshot_path_for(&db_path())
}

/// Refresh the rolling index snapshot. A failure is deliberately non-fatal at
/// call sites: protection must never take the workspace itself down.
pub fn snapshot_index() -> Result<PathBuf> {
    let path = index_snapshot_path();
    db().snapshot_to(&path)?;
    Ok(path)
}


pub fn staged_restore_path() -> PathBuf {
    data_dir().join("docworkspace.db.restore")
}

pub(crate) fn validate_index_file(path: &std::path::Path) -> Result<()> {
    // FTS5 integrity validation needs a writable database even though it is
    // logically a check. Never give it the user's chosen backup file: validate
    // a disposable copy so the backup cannot gain journal/WAL side effects or
    // verifier writes while being inspected.
    let scratch = std::env::temp_dir().join(format!(
        "docworkspace-validate-index-{}.db",
        uuid::Uuid::now_v7()
    ));
    std::fs::copy(path, &scratch)
        .with_context(|| format!("copying index backup {} for validation", path.display()))?;
    let result = (|| -> Result<()> {
        let conn = Connection::open(&scratch)
            .with_context(|| format!("opening index backup {}", path.display()))?;
        let integrity: String = conn
            .query_row("PRAGMA integrity_check", [], |row| row.get(0))
            .context("checking index backup integrity")?;
        if integrity != "ok" {
            anyhow::bail!("index backup integrity check failed: {integrity}");
        }
        conn.query_row("SELECT COUNT(*) FROM roots", [], |_| Ok(()))
            .context("index backup does not contain the workspace schema")?;
        Ok(())
    })();
    for suffix in ["", "-wal", "-shm"] {
        let _ = std::fs::remove_file(PathBuf::from(format!("{}{suffix}", scratch.display())));
    }
    result
}

/// A restore staged by the interface is applied before the live database is
/// opened. The current index is preserved beside the data rather than erased.
pub fn apply_staged_index_restore() -> Result<bool> {
    let staged = staged_restore_path();
    if !staged.exists() {
        return Ok(false);
    }
    validate_index_file(&staged)?;
    let live = db_path();
    let preserved = live.with_file_name(format!("docworkspace.db.before-restore-{}", now_ms()));
    if live.exists() {
        std::fs::rename(&live, &preserved).context("preserving current index before restore")?;
    }
    for suffix in ["-wal", "-shm"] {
        let sibling = PathBuf::from(format!("{}{suffix}", live.display()));
        let archived = PathBuf::from(format!("{}{suffix}", preserved.display()));
        if sibling.exists() {
            let _ = std::fs::rename(&sibling, &archived);
        }
    }
    std::fs::copy(&staged, &live).context("restoring staged index backup")?;
    std::fs::remove_file(&staged).context("removing applied staged index backup")?;
    crate::diag_eprintln!("[db] restored index backup; previous index preserved at {}", preserved.display());
    Ok(true)
}

pub fn stage_index_restore(source: &std::path::Path) -> Result<PathBuf> {
    validate_index_file(source)?;
    let staged = staged_restore_path();
    std::fs::copy(source, &staged).context("copying index backup into place")?;
    Ok(staged)
}

pub fn uploads_dir() -> PathBuf {
    let dir = data_dir().join("uploads");
    let _ = std::fs::create_dir_all(&dir);
    dir
}

pub fn backups_dir() -> PathBuf {
    let dir = data_dir().join("backups");
    let _ = std::fs::create_dir_all(&dir);
    dir
}

pub fn folder_deletions_dir() -> PathBuf {
    let dir = backups_dir().join("folder-deletions");
    let _ = std::fs::create_dir_all(&dir);
    dir
}

pub fn now_ms() -> i64 {
    chrono::Utc::now().timestamp_millis()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn corrupt_database_recovers_from_its_index_snapshot() {
        let dir = std::env::temp_dir().join(format!("docworkspace-db-snapshot-test-{}", now_ms()));
        std::fs::create_dir_all(&dir).unwrap();
        let path = dir.join("docworkspace.db");
        let snapshot = dir.join("docworkspace.db.backup");

        let original = Db::open(&path).expect("database should open");
        original
            .conn()
            .execute(
                "INSERT INTO roots (id, path, name, created_at) VALUES ('root-1', '/tmp/docs', 'Docs', 1)",
                [],
            )
            .unwrap();
        original.snapshot_to(&snapshot).expect("snapshot should be written");
        drop(original);
        std::fs::write(&path, b"this is not a sqlite database").unwrap();

        let recovered = Db::open_resilient(&path).expect("snapshot recovery should open");
        let roots: i64 = recovered
            .conn()
            .query_row("SELECT COUNT(*) FROM roots", [], |row| row.get(0))
            .unwrap();
        assert_eq!(roots, 1, "pairing/share metadata should survive index corruption");
    }

    #[test]
    fn create_only_upload_rows_gain_replacement_columns() {
        let dir = std::env::temp_dir().join(format!("docworkspace-upload-migration-{}", now_ms()));
        std::fs::create_dir_all(&dir).unwrap();
        let db = Db::open(&dir.join("docworkspace.db")).unwrap();
        let conn = db.conn();
        conn.execute("DROP TABLE uploads", []).unwrap();
        conn.execute(
            "CREATE TABLE uploads (
                op_id TEXT PRIMARY KEY,
                device_id TEXT NOT NULL,
                root_id TEXT NOT NULL,
                dir_path TEXT NOT NULL,
                name TEXT NOT NULL,
                size INTEGER NOT NULL,
                sha256 TEXT NOT NULL,
                blake3 TEXT NOT NULL DEFAULT '',
                received INTEGER NOT NULL DEFAULT 0,
                path TEXT NOT NULL,
                state TEXT NOT NULL,
                created_at INTEGER NOT NULL,
                updated_at INTEGER NOT NULL
            )",
            [],
        )
        .unwrap();
        conn.execute(
            "INSERT INTO uploads (op_id, device_id, root_id, dir_path, name, size, sha256, path, state, created_at, updated_at)
             VALUES ('op-old', 'device', 'root', '', 'old.bin', 1, 'aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa', '/tmp/old.bin', 'ACTIVE', 1, 1)",
            [],
        )
        .unwrap();
        migrate(&conn).unwrap();
        let cols: Vec<String> = conn
            .prepare("PRAGMA table_info(uploads)")
            .unwrap()
            .query_map([], |row| row.get::<_, String>(1))
            .unwrap()
            .flatten()
            .collect();
        assert!(cols.iter().any(|c| c == "kind"));
        assert!(cols.iter().any(|c| c == "file_id"));
        assert!(cols.iter().any(|c| c == "base_rev"));
        let (kind, file_id, base_rev): (String, String, i64) = conn
            .query_row("SELECT kind, file_id, base_rev FROM uploads WHERE op_id = 'op-old'", [], |row| {
                Ok((row.get(0)?, row.get(1)?, row.get(2)?))
            })
            .unwrap();
        assert_eq!(kind, "create_file");
        assert_eq!(file_id, "");
        assert_eq!(base_rev, 0);
    }

    #[test]
    fn index_backup_validation_accepts_schema_and_rejects_other_files() {
        let dir = std::env::temp_dir().join(format!("docworkspace-backup-validation-{}", now_ms()));
        std::fs::create_dir_all(&dir).unwrap();
        let valid = dir.join("valid.db");
        let invalid = dir.join("invalid.db");
        let db = Db::open(&valid).unwrap();
        drop(db);
        std::fs::write(&invalid, b"not an index backup").unwrap();
        let before = std::fs::read(&valid).unwrap();
        if let Err(error) = validate_index_file(&valid) {
            panic!("valid index backup was rejected: {error:#}");
        }
        assert_eq!(std::fs::read(&valid).unwrap(), before, "validation must not mutate the backup");
        assert!(!PathBuf::from(format!("{}-wal", valid.display())).exists());
        assert!(!PathBuf::from(format!("{}-shm", valid.display())).exists());
        assert!(validate_index_file(&invalid).is_err());
    }

    #[test]
    fn corrupt_database_is_quarantined_and_recreated() {
        let dir = std::env::temp_dir().join(format!("docworkspace-db-test-{}", now_ms()));
        std::fs::create_dir_all(&dir).unwrap();
        let path = dir.join("docworkspace.db");
        std::fs::write(&path, b"this is not a sqlite database").unwrap();

        let db = Db::open_resilient(&path).expect("a fresh database should open");
        assert!(path.exists());
        assert!(db
            .conn()
            .query_row("SELECT COUNT(*) FROM roots", [], |r| r.get::<_, i64>(0))
            .is_ok());
        let archived: Vec<_> = std::fs::read_dir(&dir)
            .unwrap()
            .filter_map(|entry| entry.ok())
            .filter(|entry| {
                entry
                    .file_name()
                    .to_string_lossy()
                    .starts_with("docworkspace.db.corrupt-")
            })
            .collect();
        assert_eq!(archived.len(), 1);
        assert_eq!(
            std::fs::read(archived[0].path()).unwrap(),
            b"this is not a sqlite database"
        );
        drop(db);
        std::fs::remove_dir_all(&dir).unwrap();
    }
}

#[cfg(test)]
mod migration_tests {
    use super::*;

    /// The schema as it was before any of the additive migrations: no `kind`,
    /// no access controls, no `device` on versions, no `base_hash` on ops.
    fn legacy_schema(conn: &Connection) {
        conn.execute_batch(
            r#"
            CREATE TABLE roots (
                id TEXT PRIMARY KEY,
                path TEXT NOT NULL UNIQUE,
                name TEXT NOT NULL,
                created_at INTEGER NOT NULL
            );
            CREATE TABLE files (
                id TEXT PRIMARY KEY,
                root_id TEXT NOT NULL,
                rel_path TEXT NOT NULL,
                name TEXT NOT NULL,
                size INTEGER NOT NULL DEFAULT 0,
                rev INTEGER NOT NULL DEFAULT 1,
                content_hash TEXT NOT NULL DEFAULT '',
                mtime INTEGER NOT NULL DEFAULT 0,
                deleted INTEGER NOT NULL DEFAULT 0,
                updated_at INTEGER NOT NULL DEFAULT 0
            );
            CREATE TABLE versions (
                id TEXT PRIMARY KEY,
                file_id TEXT NOT NULL,
                rev INTEGER NOT NULL,
                content_hash TEXT NOT NULL,
                size INTEGER NOT NULL,
                path TEXT NOT NULL,
                created_at INTEGER NOT NULL
            );
            CREATE TABLE ops (
                op_id TEXT PRIMARY KEY,
                device_id TEXT NOT NULL,
                file_id TEXT NOT NULL,
                base_rev INTEGER NOT NULL,
                content_hash TEXT NOT NULL,
                state TEXT NOT NULL,
                created_at INTEGER NOT NULL,
                updated_at INTEGER NOT NULL
            );
            CREATE TABLE devices (
                device_id TEXT PRIMARY KEY,
                name TEXT NOT NULL,
                token_hash TEXT NOT NULL,
                paired_at INTEGER NOT NULL,
                last_seen_at INTEGER,
                revoked_at INTEGER
            );
            "#,
        )
        .unwrap();
    }

    fn columns(conn: &Connection, table: &str) -> Vec<String> {
        let mut stmt = conn
            .prepare(&format!("PRAGMA table_info({table})"))
            .unwrap();
        stmt.query_map([], |row| row.get::<_, String>(1))
            .unwrap()
            .flatten()
            .collect()
    }

    /// A database written by 1.0.x must open in 1.1.0 with its rows intact and
    /// the new columns present. This is the upgrade path every existing install
    /// takes, so it is tested rather than assumed.
    #[test]
    fn a_legacy_database_upgrades_without_losing_rows() {
        let conn = Connection::open_in_memory().unwrap();
        legacy_schema(&conn);
        conn.execute(
            "INSERT INTO roots (id, path, name, created_at) VALUES ('r1', 'C:/Docs', 'Docs', 1)",
            [],
        )
        .unwrap();
        conn.execute(
            "INSERT INTO versions (id, file_id, rev, content_hash, size, path, created_at)
             VALUES ('v1', 'f1', 3, 'hash', 10, 'C:/Docs/a.txt', 2)",
            [],
        )
        .unwrap();

        migrate(&conn).expect("the legacy schema migrates");

        let root_cols = columns(&conn, "roots");
        for expected in ["kind", "access_mode", "recursive", "paused", "granted_at"] {
            assert!(
                root_cols.iter().any(|c| c == expected),
                "roots.{expected} was added"
            );
        }
        let version_cols = columns(&conn, "versions");
        assert!(
            version_cols.iter().any(|c| c == "device"),
            "versions.device was added"
        );

        // The row survived, and its new device column is empty rather than
        // invented: an old snapshot does not know which device wrote it.
        let (rev, device): (i64, String) = conn
            .query_row("SELECT rev, device FROM versions WHERE id = 'v1'", [], |row| {
                Ok((row.get(0)?, row.get(1)?))
            })
            .unwrap();
        assert_eq!(rev, 3);
        assert_eq!(device, "");

        // Existing shares were folders the user explicitly approved.
        let (kind, access): (String, String) = conn
            .query_row("SELECT kind, access_mode FROM roots WHERE id = 'r1'", [], |row| {
                Ok((row.get(0)?, row.get(1)?))
            })
            .unwrap();
        assert_eq!(kind, "folder");
        assert_eq!(access, "EDIT");
    }

    #[test]
    fn the_first_file_text_shape_is_rebuilt_with_extraction_status() {
        let conn = Connection::open_in_memory().unwrap();
        legacy_schema(&conn);
        conn.execute(
            "CREATE VIRTUAL TABLE file_text USING fts5(file_id UNINDEXED, content)",
            [],
        )
        .unwrap();
        conn.execute(
            "INSERT INTO file_text (file_id, content) VALUES ('f1', 'derived text')",
            [],
        )
        .unwrap();

        migrate(&conn).expect("FTS shape migration");

        assert!(
            columns(&conn, "file_text").iter().any(|c| c == "extract_status"),
            "extract_status was added"
        );
        let rows: i64 = conn
            .query_row("SELECT COUNT(*) FROM file_text", [], |row| row.get(0))
            .unwrap();
        assert_eq!(rows, 0, "derived rows are rebuilt by the next scan, not migrated as unlabeled truth");
    }

    /// Opening an already-migrated database must change nothing. Without this,
    /// a second launch could add a column twice or rewrite defaults.
    #[test]
    fn migrating_twice_is_a_no_op() {
        let conn = Connection::open_in_memory().unwrap();
        legacy_schema(&conn);
        migrate(&conn).expect("first migration");
        let before = columns(&conn, "versions");
        migrate(&conn).expect("second migration");
        assert_eq!(before, columns(&conn, "versions"));
    }
}
