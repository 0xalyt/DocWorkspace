//! Local diagnostic events and user-initiated support exports.
//!
//! The log is deliberately small and local. It is not telemetry: nothing is
//! sent anywhere unless the user chooses a folder and sends the exported file
//! themselves. Document bytes, file listings and tokens are never part of the
//! report; path-looking text is redacted before it is written down.

use anyhow::{Context, Result};
use serde_json::json;
use std::io::Write;
use std::path::{Path, PathBuf};
use std::sync::{Mutex, MutexGuard, OnceLock};

use crate::{auto_backup, db, discovery, identity, index, SERVER_PORT};

const CURRENT_LOG: &str = "docworkspace-diagnostics.jsonl";
const MAX_LOG_BYTES: u64 = 256 * 1024;
const ROTATED_LOGS: usize = 3;
const EXPORT_EVENT_LIMIT: usize = 400;

fn lock<'a>(mutex: &'a Mutex<()>) -> MutexGuard<'a, ()> {
    mutex.lock().unwrap_or_else(|poison| poison.into_inner())
}

fn log_lock() -> &'static Mutex<()> {
    static LOCK: OnceLock<Mutex<()>> = OnceLock::new();
    LOCK.get_or_init(|| Mutex::new(()))
}

fn diagnostics_dir() -> PathBuf {
    let dir = db::data_dir().join("diagnostics");
    let _ = std::fs::create_dir_all(&dir);
    dir
}

fn token_regex() -> &'static regex::Regex {
    static REGEX: OnceLock<regex::Regex> = OnceLock::new();
    REGEX.get_or_init(|| {
        regex::Regex::new(r"(?i)(bearer\s+|token[=:]\s*)[A-Za-z0-9._~+/=-]{8,}")
            .expect("token redaction regex")
    })
}

fn windows_path_regex() -> &'static regex::Regex {
    static REGEX: OnceLock<regex::Regex> = OnceLock::new();
    REGEX.get_or_init(|| {
        regex::Regex::new(r#"(?i)\b(?:[a-z]:[\\/]|\\\\)[^\n\r\t"'<>|]*"#)
            .expect("Windows path redaction regex")
    })
}

fn unix_path_regex() -> &'static regex::Regex {
    static REGEX: OnceLock<regex::Regex> = OnceLock::new();
    REGEX.get_or_init(|| {
        regex::Regex::new(r#"(^|[\s(\[])/[^\n\r\t"'<>|]*"#).expect("Unix path redaction regex")
    })
}

fn redact_tokens(text: &str) -> String {
    token_regex()
        .replace_all(text, "$1[redacted-token]")
        .into_owned()
}

fn redact_absolute_paths(text: &str) -> String {
    // This is intentionally conservative: when a path is adjacent to prose the
    // prose may be redacted too. Losing a few words is better than writing a
    // user's folder structure into a support file.
    let without_windows = windows_path_regex().replace_all(text, "[redacted-path]");
    unix_path_regex()
        .replace_all(&without_windows, "$1[redacted-path]")
        .into_owned()
}

fn root_paths() -> Vec<String> {
    let Some(db) = db::try_db() else {
        return Vec::new();
    };
    let conn = db.conn();
    let mut stmt = match conn.prepare("SELECT path FROM roots") {
        Ok(stmt) => stmt,
        Err(_) => return Vec::new(),
    };
    let rows = match stmt.query_map([], |row| row.get::<_, String>(0)) {
        Ok(rows) => rows,
        Err(_) => return Vec::new(),
    };
    rows.flatten().collect()
}

fn redact_known_paths(text: &str, include_roots: bool) -> String {
    let mut redacted = redact_absolute_paths(&redact_tokens(text));
    let mut exact = vec![db::data_dir().to_string_lossy().to_string()];
    if let Some(home) = dirs::home_dir() {
        exact.push(home.to_string_lossy().to_string());
    }
    if include_roots {
        exact.extend(root_paths());
    }
    exact.sort_by_key(|path| std::cmp::Reverse(path.len()));
    for path in exact.into_iter().filter(|path| path.len() > 2) {
        // Match the approved root and whatever suffix follows it. This may
        // over-redact the rest of a sentence when a path is not quoted; that is
        // the safe direction for a user-initiated support export.
        let pattern = format!("(?i){}(?:[\\/][^\n\r\t\"'<>|]*)?", regex::escape(&path));
        if let Ok(regex) = regex::Regex::new(&pattern) {
            redacted = regex
                .replace_all(&redacted, "[redacted-approved-path]")
                .into_owned();
        }
    }
    redacted
}

fn rotated_path(dir: &Path, generation: usize) -> PathBuf {
    dir.join(format!("{CURRENT_LOG}.{generation}"))
}

fn append_event_in(dir: &Path, category: &str, message: &str) -> Result<()> {
    std::fs::create_dir_all(dir)?;
    let line = json!({
        "ts": db::now_ms(),
        "level": if category == "stderr" || category == "panic" { "error" } else { "info" },
        "category": category,
        "message": redact_known_paths(message, false),
    })
    .to_string();
    let line_len = line.len() as u64 + 1;
    let current = dir.join(CURRENT_LOG);
    let current_len = std::fs::metadata(&current)
        .map(|meta| meta.len())
        .unwrap_or(0);
    if current_len > 0 && current_len + line_len > MAX_LOG_BYTES {
        let oldest = rotated_path(dir, ROTATED_LOGS);
        let _ = std::fs::remove_file(&oldest);
        for generation in (1..ROTATED_LOGS).rev() {
            let from = rotated_path(dir, generation);
            let to = rotated_path(dir, generation + 1);
            if from.exists() {
                std::fs::rename(&from, &to).with_context(|| "rotating diagnostic log")?;
            }
        }
        std::fs::rename(&current, rotated_path(dir, 1))
            .with_context(|| "rotating diagnostic log")?;
    }
    let mut file = std::fs::OpenOptions::new()
        .create(true)
        .append(true)
        .open(&current)
        .with_context(|| "opening diagnostic log")?;
    file.write_all(line.as_bytes())?;
    file.write_all(b"\n")?;
    Ok(())
}

/// Persist one diagnostic event. Logging must never make the host fail —
/// and it must never make the host WAIT either. The write happens on a
/// dedicated thread drained through a bounded channel: a client retrying a
/// rejected handshake can produce unbounded log volume, and opening and
/// writing the file synchronously under a global lock once let exactly that
/// client starve the runtime — the accept loop fell behind, the window
/// stopped answering clicks, the host wedged without crashing. When the
/// channel is full the event is dropped: a diagnostic that costs the product
/// its responsiveness is not a diagnostic worth keeping.
pub fn record(category: &str, message: &str) {
    let sender = log_sender();
    // Category and message travel as one owned line so the writer thread is
    // the only place the filesystem is ever touched.
    let _ = sender.try_send((category.to_string(), message.to_string()));
}

fn log_sender() -> &'static std::sync::mpsc::SyncSender<(String, String)> {
    static SENDER: OnceLock<std::sync::mpsc::SyncSender<(String, String)>> = OnceLock::new();
    SENDER.get_or_init(|| {
        let (tx, rx) = std::sync::mpsc::sync_channel::<(String, String)>(2048);
        std::thread::Builder::new()
            .name("diagnostics-writer".into())
            .spawn(move || {
                while let Ok((category, message)) = rx.recv() {
                    let _guard = lock(log_lock());
                    let _ = append_event_in(&diagnostics_dir(), &category, &message);
                }
            })
            .expect("diagnostics writer thread");
        tx
    })
}

/// Install the panic hook once. Panics still use the standard hook; this adds a
/// durable local event first so a later support export can see that the crash
/// happened even when stderr was not visible.
pub fn install_panic_hook() {
    static INSTALLED: OnceLock<()> = OnceLock::new();
    INSTALLED.get_or_init(|| {
        let default_hook = std::panic::take_hook();
        std::panic::set_hook(Box::new(move |info| {
            record("panic", &info.to_string());
            default_hook(info);
        }));
    });
}

#[macro_export]
macro_rules! diag_println {
    ($($arg:tt)*) => {{
        let text = format!($($arg)*);
        $crate::diagnostics::record("stdout", &text);
        println!("{text}");
    }};
}

#[macro_export]
macro_rules! diag_eprintln {
    ($($arg:tt)*) => {{
        let text = format!($($arg)*);
        $crate::diagnostics::record("stderr", &text);
        eprintln!("{text}");
    }};
}

fn read_events_in(dir: &Path) -> Vec<String> {
    let mut files = Vec::new();
    for generation in (1..=ROTATED_LOGS).rev() {
        files.push(rotated_path(dir, generation));
    }
    files.push(dir.join(CURRENT_LOG));
    let mut lines = Vec::new();
    for path in files {
        if let Ok(text) = std::fs::read_to_string(path) {
            lines.extend(text.lines().map(str::to_string));
        }
    }
    if lines.len() > EXPORT_EVENT_LIMIT {
        lines.split_off(lines.len() - EXPORT_EVENT_LIMIT)
    } else {
        lines
    }
}

fn read_events() -> Vec<String> {
    read_events_in(&diagnostics_dir())
}

fn count(conn: &rusqlite::Connection, sql: &str) -> i64 {
    conn.query_row(sql, [], |row| row.get(0)).unwrap_or(0)
}

fn state_counts(conn: &rusqlite::Connection, table: &str) -> Vec<(String, i64)> {
    let sql = format!("SELECT state, COUNT(*) FROM {table} GROUP BY state ORDER BY state");
    let Ok(mut stmt) = conn.prepare(&sql) else {
        return Vec::new();
    };
    let Ok(rows) = stmt.query_map([], |row| {
        Ok((row.get::<_, String>(0)?, row.get::<_, i64>(1)?))
    }) else {
        return Vec::new();
    };
    rows.flatten().collect()
}

fn workspace_snapshot() -> String {
    let Some(db) = db::try_db() else {
        return "Workspace index: not opened\n".to_string();
    };
    let conn = db.conn();
    let roots = count(&conn, "SELECT COUNT(*) FROM roots");
    let paused = count(&conn, "SELECT COUNT(*) FROM roots WHERE paused != 0");
    let edit_roots = count(
        &conn,
        "SELECT COUNT(*) FROM roots WHERE access_mode = 'EDIT'",
    );
    let live_files = count(&conn, "SELECT COUNT(*) FROM files WHERE deleted = 0");
    let deleted_files = count(&conn, "SELECT COUNT(*) FROM files WHERE deleted != 0");
    let versions = count(&conn, "SELECT COUNT(*) FROM versions");
    let devices = count(
        &conn,
        "SELECT COUNT(*) FROM devices WHERE revoked_at IS NULL",
    );
    let revoked = count(
        &conn,
        "SELECT COUNT(*) FROM devices WHERE revoked_at IS NOT NULL",
    );
    let conflicts = count(
        &conn,
        "SELECT COUNT(*) FROM conflicts WHERE acknowledged_at IS NULL",
    );
    let ops = state_counts(&conn, "ops")
        .into_iter()
        .map(|(state, count)| format!("{state}={count}"))
        .collect::<Vec<_>>()
        .join(", ");
    let uploads = state_counts(&conn, "uploads")
        .into_iter()
        .map(|(state, count)| format!("{state}={count}"))
        .collect::<Vec<_>>()
        .join(", ");
    format!(
        "Approved locations: {roots} ({edit_roots} editable, {paused} paused)\n\
         Indexed files: {live_files} live, {deleted_files} deleted/missing\n\
         Version copies: {versions}\n\
         Paired devices: {devices} active, {revoked} revoked\n\
         Unacknowledged conflicts: {conflicts}\n\
         Operation states: {}\n\
         Upload states: {}\n",
        if ops.is_empty() {
            "none".to_string()
        } else {
            ops
        },
        if uploads.is_empty() {
            "none".to_string()
        } else {
            uploads
        },
    )
}

fn format_timestamp(ms: i64) -> String {
    chrono::DateTime::from_timestamp_millis(ms)
        .map(|time| {
            time.with_timezone(&chrono::Local)
                .format("%Y-%m-%d %H:%M:%S")
                .to_string()
        })
        .unwrap_or_else(|| ms.to_string())
}

fn format_backup_timestamp(ms: i64) -> String {
    if ms == 0 {
        "never".to_string()
    } else {
        format_timestamp(ms)
    }
}

fn format_event(line: &str) -> String {
    let Ok(value) = serde_json::from_str::<serde_json::Value>(line) else {
        return line.to_string();
    };
    let ts = value.get("ts").and_then(|v| v.as_i64()).unwrap_or(0);
    let category = value
        .get("category")
        .and_then(|v| v.as_str())
        .unwrap_or("event");
    let level = value
        .get("level")
        .and_then(|v| v.as_str())
        .unwrap_or("info");
    let message = value.get("message").and_then(|v| v.as_str()).unwrap_or("");
    format!(
        "{} [{}:{}] {}",
        format_timestamp(ts),
        level,
        category,
        message
    )
}

fn automatic_backup_snapshot() -> String {
    let state = auto_backup::state();
    let error = state
        .get("last_error")
        .and_then(|value| value.as_str())
        .map(|value| redact_known_paths(value, true))
        .unwrap_or_else(|| "none".to_string());
    format!(
        "Automatic backups: enabled={} running={} interval_hours={} retention={} last_success_at={} last_error_at={} last_error={}\n",
        state.get("enabled").and_then(|v| v.as_bool()).unwrap_or(false),
        state.get("running").and_then(|v| v.as_bool()).unwrap_or(false),
        state.get("interval_hours").and_then(|v| v.as_i64()).unwrap_or(0),
        state.get("retention_count").and_then(|v| v.as_i64()).unwrap_or(0),
        format_backup_timestamp(state.get("last_success_at").and_then(|v| v.as_i64()).unwrap_or(0)),
        format_backup_timestamp(state.get("last_error_at").and_then(|v| v.as_i64()).unwrap_or(0)),
        error,
    )
}

fn host_snapshot() -> String {
    let identity = identity::get();
    let port = SERVER_PORT.get().copied().unwrap_or(0);
    let routes = identity::reachable_routes(port)
        .into_iter()
        .map(|(url, interface)| {
            if interface.is_empty() {
                url
            } else {
                format!("{url} ({interface})")
            }
        })
        .collect::<Vec<_>>()
        .join(", ");
    format!(
        "Host name: {}\nHost id: {}\nProtocol: {}\nServer port: {}\nDiscovery advertising: {}\nCertificate fingerprint: {}\nRoutes visible to this PC: {}\n",
        identity.host_name,
        identity.host_id,
        crate::server::PROTO_VERSION,
        port,
        discovery::is_advertising(),
        identity.fingerprint,
        if routes.is_empty() { "none".to_string() } else { routes },
    )
}

fn render_report(events: Vec<String>) -> String {
    let generated = chrono::Local::now().to_rfc3339();
    let mut report = format!(
        "DocWorkspace diagnostics\n\
         Generated: {generated}\n\
         App version: {}\n\
         OS: {} {}\n\
         \n\
         Important privacy boundary\n\
         - This file was written only because you chose Export diagnostics. Nothing was sent automatically.\n\
         - It does not contain document contents, file listings, device tokens, private keys or pairing codes.\n\
         - Text resembling user paths is redacted before export. Review the file before sending it; network addresses and the PC name are included because connectivity cannot be diagnosed without them.\n\
         \n\
         Host\n\
         {}\n\
         Workspace\n\
         {}\n\
         Backup\n\
         {}\n\
         Recent local diagnostic events (newest last, at most {EXPORT_EVENT_LIMIT})\n",
        env!("CARGO_PKG_VERSION"),
        std::env::consts::OS,
        std::env::consts::ARCH,
        host_snapshot(),
        workspace_snapshot(),
        automatic_backup_snapshot(),
    );
    if events.is_empty() {
        report.push_str("none recorded\n");
    } else {
        for event in events {
            report.push_str(&redact_known_paths(&format_event(&event), true));
            report.push('\n');
        }
    }
    report
}

fn canonical_or_original(path: &Path) -> PathBuf {
    path.canonicalize().unwrap_or_else(|_| path.to_path_buf())
}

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

/// A diagnostics report is safe to send only because the user chooses that
/// act. It must not silently become readable to every paired device merely
/// because the user chose a folder inside the shared workspace.
fn validate_destination(directory: &Path) -> Result<PathBuf> {
    if !directory.is_dir() {
        anyhow::bail!("choose an existing folder for diagnostics");
    }
    let destination = canonical_or_original(directory);
    let destination_cmp = comparable_path(directory);
    for root in index::list_roots().context("reading approved locations")? {
        if root.kind != "folder" {
            continue;
        }
        let root_path = comparable_path(Path::new(&root.path));
        if path_within(&destination_cmp, &root_path) {
            anyhow::bail!(
                "diagnostics cannot be saved inside a shared folder; choose a private folder so paired devices cannot read the report"
            );
        }
    }
    Ok(destination)
}

/// Write a user-initiated diagnostic report into a folder the user chose. The
/// chosen destination path is returned for the local UI but is not written into
/// the report itself.
pub fn export(directory: &Path) -> Result<serde_json::Value> {
    let directory = validate_destination(directory)?;
    record("diagnostics", "diagnostic export requested");
    let events = read_events();
    let report = render_report(events.clone());
    let name = format!(
        "docworkspace-diagnostics-{}.txt",
        chrono::Local::now().format("%Y%m%d-%H%M%S-%3f")
    );
    let target = directory.join(name);
    crate::util::atomic_write(&target, report.as_bytes()).context("writing diagnostic report")?;
    let bytes = std::fs::metadata(&target)
        .map(|meta| meta.len())
        .unwrap_or(report.len() as u64);
    record("diagnostics", "diagnostic export completed");
    Ok(json!({
        "path": target.to_string_lossy(),
        "bytes": bytes,
        "events": events.len(),
    }))
}

#[cfg(test)]
mod tests {
    use super::*;

    fn temp_dir(name: &str) -> PathBuf {
        let dir = std::env::temp_dir().join(format!(
            "docworkspace-diagnostics-test-{name}-{}",
            db::now_ms()
        ));
        std::fs::create_dir_all(&dir).unwrap();
        dir
    }

    #[test]
    fn rotation_keeps_bounded_generations() {
        let dir = temp_dir("rotation");
        for index in 0..900 {
            append_event_in(&dir, "test", &format!("event {index} {}", "x".repeat(240))).unwrap();
        }
        let current = dir.join(CURRENT_LOG).metadata().unwrap().len();
        assert!(current <= MAX_LOG_BYTES);
        assert!(rotated_path(&dir, 1).exists());
        assert!(rotated_path(&dir, ROTATED_LOGS + 1).exists() == false);
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn shared_folder_containment_is_exact_or_nested() {
        let root = Path::new("/workspace/shared");
        assert!(path_within(root, root));
        assert!(path_within(&root.join("support"), root));
        assert!(!path_within(Path::new("/workspace/private"), root));
    }

    #[test]
    fn export_writes_a_local_report() {
        // The process-wide data dir is deliberately not mutated here: parallel
        // protocol tests own that environment hook. This assertion proves the
        // user-initiated report file is written; sensitive-event rendering is
        // proved below against an isolated diagnostic directory instead.
        let destination = temp_dir("export-destination");
        let result = export(&destination).unwrap();
        let path = PathBuf::from(result["path"].as_str().unwrap());
        let report = std::fs::read_to_string(path).unwrap();
        assert!(report.contains("DocWorkspace diagnostics"));
        assert!(report.contains("Workspace"));
        assert!(report.contains("Important privacy boundary"));
        let _ = std::fs::remove_dir_all(&destination);
    }

    #[test]
    fn rendered_report_redacts_logged_paths_and_tokens() {
        let dir = temp_dir("export-events");
        append_event_in(
            &dir,
            "test",
            r"failed to copy C:\Users\Garv\Documents\secret file.txt with token=abc123456789",
        )
        .unwrap();

        let report = render_report(read_events_in(&dir));

        assert!(report.contains("failed to copy"));
        assert!(!report.contains("Garv"));
        assert!(!report.contains("secret file.txt"));
        assert!(!report.contains("abc123456789"));
        assert!(report.contains("[redacted-path]") || report.contains("[redacted-approved-path]"));
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn redaction_removes_absolute_paths_and_tokens() {
        let text = "copy C:\\Users\\Garv\\Documents\\secret file.txt failed; token=abc123456789 and /home/garv/private/file.txt";
        let redacted = redact_known_paths(text, false);
        assert!(!redacted.contains("Garv"));
        assert!(!redacted.contains("abc123456789"));
        assert!(redacted.contains("[redacted-path]"));
        let token_only = redact_known_paths("token=abc123456789", false);
        assert!(token_only.contains("[redacted-token]"));
        assert!(!token_only.contains("abc123456789"));
    }
}
