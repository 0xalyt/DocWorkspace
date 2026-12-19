//! Automatic verified workspace backups.
//!
//! This module owns only scheduling, destination safety and retention. The
//! byte-for-byte verification and recovery format stay in `backup.rs`; an
//! automatic backup must be exactly as trustworthy as a manual export.

use anyhow::{Context, Result};
use serde::{Deserialize, Serialize};
use serde_json::json;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Mutex, MutexGuard, OnceLock};
use std::thread;
use std::time::Duration;

use crate::{backup, db, identity, index, util};

const DEFAULT_INTERVAL_HOURS: i64 = 24;
const DEFAULT_RETENTION: i64 = 3;
const MAX_RETENTION: i64 = 10;
const RETRY_DELAY_MS: i64 = 60 * 60 * 1000;
const STARTUP_DELAY: Duration = Duration::from_secs(10);
const SCHEDULE_TICK: Duration = Duration::from_secs(15);

static RUNNING: AtomicBool = AtomicBool::new(false);

#[derive(Clone, Debug, Serialize, Deserialize, PartialEq, Eq)]
#[serde(default)]
pub struct AutoBackupSettings {
    pub enabled: bool,
    pub directory: Option<String>,
    pub interval_hours: i64,
    pub retention_count: i64,
}

impl Default for AutoBackupSettings {
    fn default() -> Self {
        Self {
            enabled: false,
            directory: None,
            interval_hours: DEFAULT_INTERVAL_HOURS,
            retention_count: DEFAULT_RETENTION,
        }
    }
}

#[derive(Clone, Debug, Default, Serialize, Deserialize, PartialEq, Eq)]
#[serde(default)]
pub struct AutoBackupStatus {
    pub last_attempt_at: i64,
    pub last_success_at: i64,
    pub last_error_at: i64,
    pub last_error: Option<String>,
    pub last_warning: Option<String>,
    pub last_path: Option<String>,
    pub last_bytes: i64,
    pub documents: i64,
    pub versions: i64,
}

#[derive(Clone, Debug, Default, Serialize, Deserialize)]
struct Store {
    #[serde(default)]
    settings: AutoBackupSettings,
    #[serde(default)]
    status: AutoBackupStatus,
}

fn store_path() -> PathBuf {
    db::data_dir().join("automatic-backup.json")
}

fn store_lock() -> &'static Mutex<()> {
    static LOCK: OnceLock<Mutex<()>> = OnceLock::new();
    LOCK.get_or_init(|| Mutex::new(()))
}

fn export_lock() -> &'static Mutex<()> {
    static LOCK: OnceLock<Mutex<()>> = OnceLock::new();
    LOCK.get_or_init(|| Mutex::new(()))
}

fn lock<'a>(mutex: &'a Mutex<()>) -> MutexGuard<'a, ()> {
    mutex.lock().unwrap_or_else(|poison| poison.into_inner())
}

fn load_store() -> Store {
    let _guard = lock(store_lock());
    load_store_unlocked()
}

fn load_store_unlocked() -> Store {
    let path = store_path();
    let Ok(text) = std::fs::read_to_string(&path) else {
        return Store::default();
    };
    match serde_json::from_str(&text) {
        Ok(store) => store,
        Err(error) => {
            crate::diag_eprintln!("[backup] automatic-backup settings could not be read: {error}");
            Store::default()
        }
    }
}

fn save_store(store: &Store) -> Result<()> {
    let _guard = lock(store_lock());
    let text = serde_json::to_string_pretty(store)?;
    util::atomic_write(&store_path(), text.as_bytes()).context("saving automatic-backup settings")
}

fn mutate_status(mutate: impl FnOnce(&mut Store)) {
    let _guard = lock(store_lock());
    let mut store = load_store_unlocked();
    mutate(&mut store);
    if let Err(error) = serde_json::to_string_pretty(&store)
        .map_err(anyhow::Error::from)
        .and_then(|text| {
            util::atomic_write(&store_path(), text.as_bytes())
                .context("saving automatic-backup status")
        })
    {
        crate::diag_eprintln!("[backup] automatic-backup status could not be saved: {error:#}");
    }
}

fn canonical_or_original(path: &Path) -> PathBuf {
    path.canonicalize().unwrap_or_else(|_| path.to_path_buf())
}

/// Windows filesystems are normally case-insensitive while Rust path equality
/// is byte-for-byte. Compare lowercase only there; Unix paths remain exact.
fn comparable_path(path: &Path) -> PathBuf {
    let path = canonical_or_original(path);
    #[cfg(windows)]
    {
        return PathBuf::from(path.to_string_lossy().to_lowercase());
    }
    #[cfg(not(windows))]
    {
        path
    }
}

fn path_within(path: &Path, ancestor: &Path) -> bool {
    path == ancestor || path.starts_with(ancestor)
}

/// Validate the folder before it is trusted with automatic copies. The key
/// invariant is that a backup folder must never sit inside an approved folder:
/// otherwise the next backup would recursively copy its own previous backups.
pub fn validate_destination(directory: &Path) -> Result<PathBuf> {
    if !directory.is_dir() {
        anyhow::bail!("choose an existing folder for automatic backups");
    }
    let destination = canonical_or_original(directory);
    let destination_cmp = comparable_path(directory);
    let data_dir = comparable_path(&db::data_dir());
    if path_within(&destination_cmp, &data_dir) {
        anyhow::bail!("workspace backups cannot be stored inside DocWorkspace's own data folder");
    }
    for root in index::list_roots().context("reading approved locations")? {
        if root.kind != "folder" {
            continue;
        }
        let root_path = comparable_path(Path::new(&root.path));
        if path_within(&destination_cmp, &root_path) {
            anyhow::bail!(
                "workspace backups cannot be stored inside a shared folder; choose a private folder outside it"
            );
        }
    }
    let probe = destination.join(format!(".docworkspace-write-test-{}", std::process::id()));
    util::atomic_write(&probe, b"ok").context("the backup folder is not writable")?;
    let _ = std::fs::remove_file(&probe);
    Ok(destination)
}

fn next_due_at(settings: &AutoBackupSettings, status: &AutoBackupStatus, _now: i64) -> Option<i64> {
    if !settings.enabled || settings.directory.is_none() {
        return None;
    }
    if status.last_attempt_at == 0 {
        return None;
    }
    let interval_ms = settings.interval_hours.max(1) * 60 * 60 * 1000;
    if status.last_error_at > status.last_success_at {
        return Some(status.last_error_at + RETRY_DELAY_MS);
    }
    let base = if status.last_success_at > 0 {
        status.last_success_at
    } else {
        status.last_attempt_at
    };
    Some(base + interval_ms)
}

fn due(settings: &AutoBackupSettings, status: &AutoBackupStatus, now: i64) -> bool {
    if !settings.enabled || settings.directory.is_none() {
        return false;
    }
    if status.last_attempt_at == 0 {
        return true;
    }
    next_due_at(settings, status, now).is_some_and(|due_at| now >= due_at)
}


fn stored_settings_error() -> Option<String> {
    match std::fs::read_to_string(store_path()) {
        Ok(text) => serde_json::from_str::<Store>(&text)
            .err()
            .map(|error| format!("automatic-backup settings could not be read: {error}")),
        Err(error) if error.kind() == std::io::ErrorKind::NotFound => None,
        Err(_) => Some("automatic-backup settings could not be read".into()),
    }
}

pub fn state() -> serde_json::Value {
    let store = load_store();
    let now = db::now_ms();
    json!({
        "enabled": store.settings.enabled,
        "directory": store.settings.directory,
        "interval_hours": store.settings.interval_hours,
        "retention_count": store.settings.retention_count,
        "running": RUNNING.load(Ordering::SeqCst),
        "next_due_at": next_due_at(&store.settings, &store.status, now),
        "last_attempt_at": store.status.last_attempt_at,
        "last_success_at": store.status.last_success_at,
        "last_error_at": store.status.last_error_at,
        "last_error": store.status.last_error,
        "last_warning": store.status.last_warning,
        "last_path": store.status.last_path,
        "last_bytes": store.status.last_bytes,
        "documents": store.status.documents,
        "versions": store.status.versions,
        "settings_error": stored_settings_error(),
    })
}

pub fn configure(directory: &Path) -> Result<serde_json::Value> {
    let validated = validate_destination(directory)?;
    let mut store = load_store();
    store.settings.enabled = true;
    store.settings.directory = Some(validated.to_string_lossy().to_string());
    store.settings.interval_hours = DEFAULT_INTERVAL_HOURS;
    if store.settings.retention_count < 1 || store.settings.retention_count > MAX_RETENTION {
        store.settings.retention_count = DEFAULT_RETENTION;
    }
    save_store(&store)?;
    Ok(state())
}

pub fn set_enabled(enabled: bool) -> Result<serde_json::Value> {
    let mut store = load_store();
    if enabled && store.settings.directory.is_none() {
        anyhow::bail!("choose a backup folder before turning automatic backups on");
    }
    store.settings.enabled = enabled;
    save_store(&store)?;
    Ok(state())
}

pub fn set_retention(retention_count: i64) -> Result<serde_json::Value> {
    if !(1..=MAX_RETENTION).contains(&retention_count) {
        anyhow::bail!("keep between 1 and {MAX_RETENTION} automatic backups");
    }
    let mut store = load_store();
    store.settings.retention_count = retention_count;
    save_store(&store)?;
    Ok(state())
}

struct RunningGuard;
impl Drop for RunningGuard {
    fn drop(&mut self) {
        RUNNING.store(false, Ordering::SeqCst);
    }
}

/// Manual exports follow the same destination safety rule and share the
/// backup lock, so neither manual nor automatic copies can overlap.
pub fn export_manual(directory: &Path) -> Result<serde_json::Value> {
    let directory = validate_destination(directory)?;
    let _guard = lock(export_lock());
    backup::export_workspace_backup(&directory)
}

fn automatic_manifest(path: &Path, host_id: &str) -> Option<i64> {
    let text = std::fs::read_to_string(path.join("manifest.json")).ok()?;
    let manifest: serde_json::Value = serde_json::from_str(&text).ok()?;
    if manifest.get("format").and_then(|v| v.as_str()) != Some(backup::FORMAT) {
        return None;
    }
    if manifest.get("format_version").and_then(|v| v.as_i64()) != Some(backup::FORMAT_VERSION) {
        return None;
    }
    if manifest.get("automatic").and_then(|v| v.as_bool()) != Some(true) {
        return None;
    }
    if manifest.get("host_id").and_then(|v| v.as_str()) != Some(host_id) {
        return None;
    }
    manifest.get("created_at").and_then(|v| v.as_i64())
}

fn prune_retention_with_host(directory: &Path, keep: i64, host_id: &str) -> Result<usize> {
    let mut backups = Vec::new();
    for entry in std::fs::read_dir(directory).context("reading backup folder for retention")? {
        let entry = entry?;
        let path = entry.path();
        let name = entry.file_name().to_string_lossy().to_string();
        if !name.starts_with("DocWorkspace-backup-") {
            continue;
        }
        let metadata = std::fs::symlink_metadata(&path)?;
        if !metadata.file_type().is_dir() {
            continue;
        }
        if let Some(created_at) = automatic_manifest(&path, host_id) {
            backups.push((created_at, path));
        }
    }
    backups.sort_by(|a, b| b.0.cmp(&a.0));
    let mut removed = 0;
    for (_, path) in backups.into_iter().skip(keep.max(1) as usize) {
        std::fs::remove_dir_all(&path)
            .with_context(|| format!("removing old automatic backup {}", path.display()))?;
        removed += 1;
    }
    Ok(removed)
}

fn prune_retention(directory: &Path, keep: i64) -> Result<usize> {
    prune_retention_with_host(directory, keep, &identity::get().host_id)
}

fn run_configured_backup_claimed() -> Result<serde_json::Value> {
    let _running = RunningGuard;
    let store = load_store();
    if !store.settings.enabled {
        anyhow::bail!("automatic backups are paused");
    }
    let directory = store
        .settings
        .directory
        .as_deref()
        .ok_or_else(|| anyhow::anyhow!("choose a backup folder first"))?;
    let retention = store.settings.retention_count.clamp(1, MAX_RETENTION);
    let attempt_at = db::now_ms();
    mutate_status(|store| {
        store.status.last_attempt_at = attempt_at;
        store.status.last_warning = None;
    });
    let directory = match validate_destination(Path::new(directory)) {
        Ok(directory) => directory,
        Err(error) => {
            let text = format!("{error:#}");
            mutate_status(|store| {
                store.status.last_error_at = db::now_ms();
                store.status.last_error = Some(text);
            });
            return Err(error);
        }
    };

    let result = {
        let _guard = lock(export_lock());
        backup::export_workspace_backup_mode(&directory, true)
    };
    match result {
        Ok(outcome) => {
            let warning = match prune_retention(&directory, retention) {
                Ok(_) => None,
                Err(error) => Some(format!(
                    "Backup succeeded, but an old automatic backup could not be removed: {error:#}"
                )),
            };
            mutate_status(|store| {
                store.status.last_success_at = db::now_ms();
                store.status.last_error = None;
                store.status.last_warning = warning;
                store.status.last_path = outcome
                    .get("path")
                    .and_then(|value| value.as_str())
                    .map(str::to_string);
                store.status.last_bytes = outcome
                    .get("bytes")
                    .and_then(|value| value.as_i64())
                    .unwrap_or(0);
                store.status.documents = outcome
                    .get("documents")
                    .and_then(|value| value.as_i64())
                    .unwrap_or(0);
                store.status.versions = outcome
                    .get("versions")
                    .and_then(|value| value.as_i64())
                    .unwrap_or(0);
            });
            Ok(outcome)
        }
        Err(error) => {
            let text = format!("{error:#}");
            mutate_status(|store| {
                store.status.last_error_at = db::now_ms();
                store.status.last_error = Some(text.clone());
            });
            Err(error)
        }
    }
}

pub fn run_configured_backup() -> Result<serde_json::Value> {
    if RUNNING.swap(true, Ordering::SeqCst) {
        anyhow::bail!("an automatic workspace backup is already running");
    }
    run_configured_backup_claimed()
}

/// Start a user-requested backup without holding a network request open for a
/// multi-minute copy. The same atomic claim governs scheduler and manual runs.
pub fn start_configured_backup_async() -> Result<serde_json::Value> {
    let settings = load_store().settings;
    if !settings.enabled {
        anyhow::bail!("automatic backups are paused");
    }
    let directory = settings
        .directory
        .as_deref()
        .ok_or_else(|| anyhow::anyhow!("choose a backup folder first"))?;
    // Reject an unusable destination before claiming the run: a network caller
    // must not receive even a momentary "running" state for work that cannot start.
    validate_destination(Path::new(directory))?;
    if RUNNING.swap(true, Ordering::SeqCst) {
        anyhow::bail!("an automatic workspace backup is already running");
    }
    thread::spawn(|| {
        if let Err(error) = run_configured_backup_claimed() {
            crate::diag_eprintln!("[backup] requested workspace backup failed: {error:#}");
        }
    });
    Ok(state())
}

fn scheduler_loop() {
    thread::sleep(STARTUP_DELAY);
    loop {
        let store = load_store();
        if due(&store.settings, &store.status, db::now_ms()) {
            if let Err(error) = run_configured_backup() {
                crate::diag_eprintln!("[backup] automatic workspace backup failed: {error:#}");
            }
        }
        thread::sleep(SCHEDULE_TICK);
    }
}

pub fn start() {
    thread::Builder::new()
        .name("docworkspace-auto-backup".into())
        .spawn(scheduler_loop)
        .map(|_| ())
        .unwrap_or_else(|error| {
            crate::diag_eprintln!("[backup] automatic backup scheduler is unavailable: {error}");
        });
}

#[cfg(test)]
mod tests {
    use super::*;

    fn automatic_backup(dir: &Path, name: &str, created_at: i64, host_id: &str, automatic: bool) {
        let path = dir.join(name);
        std::fs::create_dir_all(&path).unwrap();
        let manifest = json!({
            "format": backup::FORMAT,
            "format_version": backup::FORMAT_VERSION,
            "created_at": created_at,
            "host_id": host_id,
            "automatic": automatic,
        });
        std::fs::write(path.join("manifest.json"), manifest.to_string()).unwrap();
    }

    #[test]
    fn retention_removes_only_old_managed_backups_for_this_host() {
        let dir = std::env::temp_dir().join(format!("dw-retention-{}", uuid::Uuid::now_v7()));
        std::fs::create_dir_all(&dir).unwrap();
        automatic_backup(&dir, "DocWorkspace-backup-1", 1, "host", true);
        automatic_backup(&dir, "DocWorkspace-backup-2", 2, "host", true);
        automatic_backup(&dir, "DocWorkspace-backup-3", 3, "host", true);
        automatic_backup(&dir, "DocWorkspace-backup-manual", 4, "host", false);
        automatic_backup(&dir, "DocWorkspace-backup-other", 5, "other-host", true);
        assert_eq!(prune_retention_with_host(&dir, 2, "host").unwrap(), 1);
        assert!(!dir.join("DocWorkspace-backup-1").exists());
        assert!(dir.join("DocWorkspace-backup-2").exists());
        assert!(dir.join("DocWorkspace-backup-3").exists());
        assert!(dir.join("DocWorkspace-backup-manual").exists());
        assert!(dir.join("DocWorkspace-backup-other").exists());
        let _ = std::fs::remove_dir_all(&dir);
    }


    #[test]
    fn partial_stored_settings_keep_their_defaults() {
        let store: Store = serde_json::from_str(
            r#"{"settings":{"enabled":true,"directory":"/backup"},"status":{}}"#,
        )
        .unwrap();
        assert!(store.settings.enabled);
        assert_eq!(store.settings.interval_hours, DEFAULT_INTERVAL_HOURS);
        assert_eq!(store.settings.retention_count, DEFAULT_RETENTION);
        assert_eq!(store.status.last_attempt_at, 0);
    }

    #[test]
    fn failed_backups_retry_before_the_next_daily_backup() {
        let settings = AutoBackupSettings {
            enabled: true,
            directory: Some("/backup".into()),
            interval_hours: 24,
            retention_count: 3,
        };
        let status = AutoBackupStatus {
            last_attempt_at: 10_000,
            last_error_at: 10_000,
            ..AutoBackupStatus::default()
        };
        assert_eq!(
            next_due_at(&settings, &status, 20_000),
            Some(10_000 + RETRY_DELAY_MS)
        );
        assert!(due(&settings, &status, 10_000 + RETRY_DELAY_MS));
        assert!(!due(&settings, &status, 10_000 + RETRY_DELAY_MS - 1));
    }

    #[test]
    fn a_never_attempted_configured_backup_is_due() {
        let settings = AutoBackupSettings {
            enabled: true,
            directory: Some("/backup".into()),
            interval_hours: 24,
            retention_count: 3,
        };
        let status = AutoBackupStatus::default();
        assert!(due(&settings, &status, 123));
        let mut paused = settings.clone();
        paused.enabled = false;
        assert!(!due(&paused, &status, 123));
    }

    #[test]
    fn nested_path_detection_respects_path_components() {
        assert!(path_within(Path::new("/data/docs"), Path::new("/data")));
        assert!(path_within(Path::new("/data"), Path::new("/data")));
        assert!(!path_within(Path::new("/data2/docs"), Path::new("/data")));
    }
}
