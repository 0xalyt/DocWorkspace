use anyhow::{Context, Result};
use axum::{
    body::Bytes,
    extract::{DefaultBodyLimit, Path as AxumPath, Query, State},
    http::{HeaderMap, HeaderValue, StatusCode},
    response::{IntoResponse, Response},
    routing::{delete, get, post, put},
    Json, Router,
};
use base64::Engine as _;
use hyper_util::rt::{TokioExecutor, TokioIo};
use hyper_util::service::TowerToHyperService;
use serde::Deserialize;
use serde_json::json;
use std::collections::HashMap;
use std::sync::{Arc, Mutex, OnceLock};
use std::time::{Duration, Instant};
use tokio::net::TcpListener;
use tokio_rustls::TlsAcceptor;
use tower_http::compression::predicate::{DefaultPredicate, NotForContentType, Predicate};
use tower_http::compression::CompressionLayer;

use crate::{db, identity, index, ops, thumbs, util, versions};

pub const PROTO_VERSION: &str = "1.0.0";

static TLS_FAILURES: std::sync::atomic::AtomicU64 = std::sync::atomic::AtomicU64::new(0);

/// The largest document the host will hand to a phone in one whole response.
/// Larger approved files must use authenticated byte ranges, which stream in
/// bounded chunks instead of allocating the document in host or phone memory.
pub const MAX_TRANSFER_BYTES: i64 = 64 * 1024 * 1024;
const FIRST_PORT: u16 = 47821;
const LAST_PORT: u16 = 47840;

#[derive(Clone)]
pub struct AppState {
    pub port: u16,
}

/// Failed pairing attempts inside the current window. A six-digit code is only
/// safe while guessing stays expensive, so misses are counted and the endpoint
/// locks itself instead of answering an unlimited number of guesses.
static PAIR_FAILURES: OnceLock<Mutex<Vec<i64>>> = OnceLock::new();
const PAIR_WINDOW_MS: i64 = 5 * 60 * 1000;
const PAIR_MAX_FAILURES: usize = 8;

fn pair_failures() -> &'static Mutex<Vec<i64>> {
    PAIR_FAILURES.get_or_init(|| Mutex::new(Vec::new()))
}

fn pairing_locked(now: i64) -> bool {
    let mut guard = pair_failures().lock().unwrap_or_else(|p| p.into_inner());
    guard.retain(|at| now - *at < PAIR_WINDOW_MS);
    guard.len() >= PAIR_MAX_FAILURES
}

fn record_pair_failure(now: i64) {
    pair_failures()
        .lock()
        .unwrap_or_else(|p| p.into_inner())
        .push(now);
}

fn clear_pair_failures() {
    pair_failures()
        .lock()
        .unwrap_or_else(|p| p.into_inner())
        .clear();
}

pub async fn start() -> Result<u16> {
    let ident = identity::get();
    let (listener, port) = bind().await?;
    let state = AppState { port };

    let certs = vec![rustls::pki_types::CertificateDer::from(
        ident.cert_der.clone(),
    )];
    let key = rustls::pki_types::PrivateKeyDer::Pkcs8(rustls::pki_types::PrivatePkcs8KeyDer::from(
        ident.key_der.clone(),
    ));
    // TLS 1.2 is offered alongside 1.3 because Android only ships a TLS 1.3
    // client from version 10 onward, and this app supports Android 8 and newer.
    // The phone pins this exact certificate either way.
    let mut tls = rustls::ServerConfig::builder_with_protocol_versions(&[
        &rustls::version::TLS13,
        &rustls::version::TLS12,
    ])
    .with_no_client_auth()
    .with_single_cert(certs, key)
    .context("building TLS server config")?;
    // HTTP/2 is preferred so one pinned phone connection can carry concurrent
    // metadata, thumbnail and document streams. HTTP/1.1 stays in ALPN as the
    // compatibility path for older clients and simple diagnostic tools.
    tls.alpn_protocols = vec![b"h2".to_vec(), b"http/1.1".to_vec()];
    let acceptor = TlsAcceptor::from(Arc::new(tls));

    crate::relay::spawn(port);

    let app = router(state);
    tokio::spawn(async move {
        loop {
            let (tcp, _peer) = match listener.accept().await {
                Ok(pair) => pair,
                Err(e) => {
                    crate::diag_eprintln!("[server] accept failed: {e}");
                    continue;
                }
            };
            let acceptor = acceptor.clone();
            let app = app.clone();
            tokio::spawn(async move {
                // A peer that opens TCP and never finishes the handshake must
                // not occupy a task indefinitely. Ten seconds is far longer
                // than a phone on the same LAN needs.
                let accepted =
                    tokio::time::timeout(std::time::Duration::from_secs(10), acceptor.accept(tcp))
                        .await;
                match accepted {
                    Ok(Ok(stream)) => {
                        let io = TokioIo::new(stream);
                        let service = TowerToHyperService::new(app);
                        let connection =
                            hyper_util::server::conn::auto::Builder::new(TokioExecutor::new());
                        if let Err(e) = connection.serve_connection(io, service).await {
                            // Clients drop connections routinely; only unexpected
                            // protocol errors are worth a log line.
                            let text = e.to_string();
                            if !text.contains("connection closed") && !text.contains("reset") {
                                crate::diag_eprintln!("[server] connection error: {text}");
                            }
                        }
                    }
                    Ok(Err(e)) => {
                        // A client with the wrong certificate retries forever;
                        // each retry is one of these lines. The first few are
                        // evidence, the ten-thousandth is noise — and before
                        // diagnostics moved off the runtime, enough of them
                        // were a wedge. Log sparingly once the pattern is clear.
                        let count = TLS_FAILURES.fetch_add(1, std::sync::atomic::Ordering::Relaxed);
                        if count < 4 || count % 256 == 0 {
                            crate::diag_eprintln!("[server] TLS handshake failed: {e}");
                        }
                    }
                    Err(_) => crate::diag_eprintln!("[server] TLS handshake timed out"),
                }
            });
        }
    });

    if let Err(e) = crate::discovery::advertise(port) {
        // Discovery is a reconnection aid, not the service itself. A multicast
        // failure must not take down a host the user can still reach by address.
        crate::diag_eprintln!("[discovery] mDNS advertisement unavailable: {e:#}");
    }

    Ok(port)
}

async fn bind() -> Result<(TcpListener, u16)> {
    let mut last_error = None;
    for port in FIRST_PORT..=LAST_PORT {
        match TcpListener::bind(("0.0.0.0", port)).await {
            Ok(listener) => return Ok((listener, port)),
            Err(e) => last_error = Some(e),
        }
    }
    Err(anyhow::anyhow!(
        "could not bind a port {FIRST_PORT}-{LAST_PORT}: {}",
        last_error
            .map(|e| e.to_string())
            .unwrap_or_else(|| "unknown error".into())
    ))
}

pub(crate) fn router(state: AppState) -> Router {
    // JSON metadata is highly repetitive and dominates remote browsing cost;
    // document bytes stay untouched because Office/PDF/media are usually
    // already compressed and must not pay a second CPU pass for no gain.
    let compression_predicate = DefaultPredicate::new()
        .and(NotForContentType::const_new("application/octet-stream"))
        .and(NotForContentType::const_new("image/jpeg"));
    Router::new()
        .route("/v1/health", get(health))
        .route("/v1/pair", post(pair))
        .route("/v1/roots", get(roots))
        .route("/v1/tree", get(tree))
        .route("/v1/folder-stats", get(folder_stats_route))
        .route("/v1/index-state", get(index_state))
        .route("/v1/backup/state", get(backup_state))
        .route("/v1/backup/run", post(run_backup_now))
        .route("/v1/backup/enabled", post(set_backup_enabled))
        .route("/v1/files", get(all_files))
        .route("/v1/recent", get(recent_files_http))
        .route("/v1/files/meta", post(file_meta_batch))
        .route("/v1/files/content-batch", post(file_content_batch))
        .route("/v1/search", post(search_share))
        .route("/v1/recovery/deleted", get(deleted_recovery))
        .route("/v1/recovery/deleted/:file_id", delete(purge_deleted_recovery))
        .route("/v1/recovery/folders", get(folder_recovery))
        .route(
            "/v1/recovery/folders/:deletion_id/restore",
            post(restore_folder_recovery),
        )
        .route(
            "/v1/recovery/folders/:deletion_id",
            delete(purge_folder_recovery),
        )
        .route("/v1/file/:file_id", get(file_meta))
        .route("/v1/file/:file_id/download-info", get(download_info))
        .route("/v1/file/:file_id/content", get(file_content))
        .route("/v1/file/:file_id/text-preview", get(file_text_preview))
        .route("/v1/file/:file_id/archive", get(file_archive_listing))
        .route("/v1/file/:file_id/archive-entry", post(file_archive_entry))
        .route("/v1/file/:file_id/delta", post(file_delta_download))
        .route("/v1/file/:file_id/thumbnail", get(file_thumbnail))
        .route("/v1/file/:file_id/versions", get(file_versions))
        .route("/v1/version/:version_id", get(version_content))
        .route("/v1/version/:version_id/restore", post(restore_version))
        .route("/v1/uploads", post(initiate_upload))
        // Replacement initiation is deliberately a different route. An older
        // create-only host must answer 404 instead of silently treating a
        // replacement as a same-name create after ignoring unknown JSON fields.
        .route("/v1/replacement-uploads", post(initiate_upload))
        .route("/v1/uploads/:op_id", delete(cancel_upload))
        .route("/v1/uploads/:op_id/chunk", put(upload_chunk))
        .route("/v1/uploads/:op_id/complete", post(complete_upload))
        .route("/v1/ops", post(push_op))
        .route("/v1/ops/query", post(query_op))
        .route("/v1/conflicts", get(conflicts))
        .layer(CompressionLayer::new().gzip(true).compress_when(compression_predicate))
        .layer(DefaultBodyLimit::max(64 * 1024 * 1024))
        .with_state(state)
}

struct ApiError {
    status: StatusCode,
    code: &'static str,
    detail: String,
}

impl ApiError {
    fn unauthorized() -> Self {
        Self {
            status: StatusCode::UNAUTHORIZED,
            code: "AUTH_REQUIRED",
            detail: "a device token is required".into(),
        }
    }
    fn not_allowed(detail: impl ToString) -> Self {
        Self {
            status: StatusCode::FORBIDDEN,
            code: "PATH_NOT_ALLOWED",
            detail: detail.to_string(),
        }
    }
    fn bad_request(code: &'static str, detail: impl ToString) -> Self {
        Self {
            status: StatusCode::BAD_REQUEST,
            code,
            detail: detail.to_string(),
        }
    }
    /// The resource exists but this device may not use it right now: paused,
    /// explicitly denied, or shared as View only for a write.
    fn unavailable(code: &'static str, detail: impl ToString) -> Self {
        Self {
            status: StatusCode::FORBIDDEN,
            code,
            detail: detail.to_string(),
        }
    }
    fn internal(detail: impl ToString) -> Self {
        Self {
            status: StatusCode::INTERNAL_SERVER_ERROR,
            code: "INTERNAL",
            detail: detail.to_string(),
        }
    }
}

impl IntoResponse for ApiError {
    fn into_response(self) -> Response {
        (
            self.status,
            Json(json!({ "ok": false, "error": self.code, "detail": self.detail })),
        )
            .into_response()
    }
}

fn authorize(headers: &HeaderMap) -> Result<String, ApiError> {
    let value = headers
        .get("authorization")
        .and_then(|v| v.to_str().ok())
        .ok_or_else(ApiError::unauthorized)?;
    let token = value
        .strip_prefix("Bearer ")
        .ok_or_else(ApiError::unauthorized)?;
    identity::authenticate_token(token.trim()).ok_or_else(|| ApiError {
        status: StatusCode::UNAUTHORIZED,
        code: "DEVICE_REVOKED",
        detail: "this device is not paired or was revoked".into(),
    })
}

async fn health(State(state): State<AppState>) -> impl IntoResponse {
    let ident = identity::get();
    Json(json!({
        "ok": true,
        "app": "DocWorkspace",
        "proto_version": PROTO_VERSION,
        "host_id": ident.host_id,
        "host_name": ident.host_name,
        "fingerprint": ident.fingerprint,
        "port": state.port,
        // Every address this PC answers on, LAN first. The phone stores the
        // list as its routes, so a network change falls back to the next
        // address instead of going dark until the user edits it.
        "urls": identity::reachable_urls(state.port),
        "route_info": identity::reachable_routes(state.port)
            .into_iter()
            .map(|(url, interface)| json!({ "url": url, "interface": interface }))
            .collect::<Vec<_>>(),
    }))
}

#[derive(Deserialize)]
struct PairBody {
    code: String,
    device_id: Option<String>,
    device_name: Option<String>,
    proto_version: Option<String>,
}

async fn pair(State(state): State<AppState>, Json(body): Json<PairBody>) -> Response {
    let ident = identity::get();
    if let Some(version) = &body.proto_version {
        let major = version.split('.').next().unwrap_or("");
        if major != PROTO_VERSION.split('.').next().unwrap_or("") {
            return (
                StatusCode::BAD_REQUEST,
                Json(json!({ "ok": false, "error": "PROTO_VERSION_MISMATCH" })),
            )
                .into_response();
        }
    }

    let now = db::now_ms();
    if pairing_locked(now) {
        return (
            StatusCode::TOO_MANY_REQUESTS,
            Json(json!({
                "ok": false,
                "error": "TOO_MANY_ATTEMPTS",
                "detail": "Too many incorrect codes. Wait five minutes and create a new code."
            })),
        )
            .into_response();
    }

    let code = body.code.trim();
    // A pairing code is exactly six digits; anything else never touches the DB.
    if code.len() != 6 || !code.bytes().all(|b| b.is_ascii_digit()) {
        record_pair_failure(now);
        return (
            StatusCode::BAD_REQUEST,
            Json(json!({ "ok": false, "error": "PAIRING_CODE_INVALID" })),
        )
            .into_response();
    }

    let conn = db::db().conn();
    let session_id: Option<String> = conn
        .query_row(
            "SELECT id FROM pairing_sessions WHERE code = ?1 AND used_at IS NULL AND expires_at > ?2
             ORDER BY created_at DESC LIMIT 1",
            rusqlite::params![code, now],
            |row| row.get(0),
        )
        .ok();
    let session_id = match session_id {
        Some(id) => id,
        None => {
            record_pair_failure(now);
            return (
                StatusCode::BAD_REQUEST,
                Json(json!({ "ok": false, "error": "PAIRING_CODE_INVALID" })),
            )
                .into_response();
        }
    };

    // One successful pairing proves the caller knew the live code.
    clear_pair_failures();

    let device_id = body
        .device_id
        .filter(|d| !d.trim().is_empty())
        .unwrap_or_else(|| uuid::Uuid::now_v7().to_string());
    let device_name = body
        .device_name
        .filter(|d| !d.trim().is_empty())
        .unwrap_or_else(|| "Android device".to_string());
    let token = util::random_token();
    let token_hash = util::sha256_hex(token.as_bytes());

    let _ = conn.execute(
        "UPDATE pairing_sessions SET used_at = ?1 WHERE id = ?2",
        rusqlite::params![now, session_id],
    );
    let _ = conn.execute(
        "INSERT INTO devices (device_id, name, token_hash, paired_at, last_seen_at, revoked_at)
         VALUES (?1, ?2, ?3, ?4, ?4, NULL)
         ON CONFLICT(device_id) DO UPDATE SET name = excluded.name, token_hash = excluded.token_hash, revoked_at = NULL, last_seen_at = excluded.last_seen_at",
        rusqlite::params![device_id, device_name, token_hash, now],
    );

    Json(json!({
        "ok": true,
        "device_id": device_id,
        "token": token,
        "host_id": ident.host_id,
        "host_name": ident.host_name,
        "fingerprint": ident.fingerprint,
        "proto_version": PROTO_VERSION,
        "port": state.port,
    }))
    .into_response()
}

fn path_leaf(path: &str) -> Option<String> {
    let trimmed = path.trim_end_matches(['/', '\\']);
    trimmed
        .rsplit(['/', '\\'])
        .next()
        .filter(|part| !part.is_empty())
        .map(str::to_string)
}

fn redact_backup_paths(text: &str, paths: &[String]) -> String {
    let mut redacted = text.to_string();
    for path in paths {
        if !path.is_empty() {
            redacted = redacted.replace(path, "the backup folder");
        }
    }
    redacted
}

/// Host-wide backup assurance for a paired phone. Absolute host paths stay on
/// the PC; the phone receives the folder name, schedule, counts, timing and a
/// redacted failure reason rather than a location it cannot usefully open.
async fn backup_state(headers: HeaderMap) -> Response {
    if let Err(e) = authorize(&headers) {
        return e.into_response();
    }
    Json(sanitized_backup_state()).into_response()
}

fn sanitized_backup_state() -> serde_json::Value {
    let state = crate::auto_backup::state();
    let directory = state.get("directory").and_then(|value| value.as_str()).unwrap_or("");
    let last_path = state.get("last_path").and_then(|value| value.as_str()).unwrap_or("");
    let raw_paths = [directory.to_string(), last_path.to_string()];
    let configured = !directory.is_empty();
    let error = state
        .get("last_error")
        .and_then(|value| value.as_str())
        .map(|text| redact_backup_paths(text, &raw_paths));
    let warning = state
        .get("last_warning")
        .and_then(|value| value.as_str())
        .map(|text| redact_backup_paths(text, &raw_paths));
    json!({
        "enabled": state.get("enabled").and_then(|value| value.as_bool()).unwrap_or(false),
        "configured": configured,
        "directory_name": if configured { path_leaf(directory) } else { None },
        "interval_hours": state.get("interval_hours").and_then(|value| value.as_i64()).unwrap_or(24),
        "retention_count": state.get("retention_count").and_then(|value| value.as_i64()).unwrap_or(3),
        "running": state.get("running").and_then(|value| value.as_bool()).unwrap_or(false),
        "next_due_at": state.get("next_due_at").and_then(|value| value.as_i64()),
        "last_attempt_at": state.get("last_attempt_at").and_then(|value| value.as_i64()).unwrap_or(0),
        "last_success_at": state.get("last_success_at").and_then(|value| value.as_i64()).unwrap_or(0),
        "last_error_at": state.get("last_error_at").and_then(|value| value.as_i64()).unwrap_or(0),
        "last_error": error,
        "last_warning": warning,
        "last_backup_name": if last_path.is_empty() { None } else { path_leaf(last_path) },
        "last_bytes": state.get("last_bytes").and_then(|value| value.as_i64()).unwrap_or(0),
        "documents": state.get("documents").and_then(|value| value.as_i64()).unwrap_or(0),
        "versions": state.get("versions").and_then(|value| value.as_i64()).unwrap_or(0),
        "settings_error": state.get("settings_error").and_then(|value| value.as_str()),
    })
}

fn require_backup_operator(headers: &HeaderMap, action: &str) -> Result<String, Response> {
    let device = authorize(headers).map_err(|error| error.into_response())?;
    if !index::device_can_edit_anything(&device) {
        return Err(ApiError::unavailable(
            "READ_ONLY",
            format!("this device can read files but cannot {action}"),
        )
        .into_response());
    }
    Ok(device)
}

/// Starts a configured backup in the host background. The response is the
/// current state, not a false claim that a multi-minute copy already finished.
async fn run_backup_now(headers: HeaderMap) -> Response {
    if let Err(response) = require_backup_operator(&headers, "start backup work on the PC") {
        return response;
    }
    match crate::auto_backup::start_configured_backup_async() {
        Ok(_) => Json(sanitized_backup_state()).into_response(),
        Err(error) => ApiError::bad_request("BACKUP_NOT_READY", format!("{error:#}")).into_response(),
    }
}

#[derive(Deserialize)]
struct BackupEnabledBody {
    enabled: bool,
}

/// Pauses or resumes the configured automatic schedule. The current running
/// backup is never killed; the flag controls future work only.
async fn set_backup_enabled(headers: HeaderMap, Json(body): Json<BackupEnabledBody>) -> Response {
    if let Err(response) = require_backup_operator(&headers, "change backup settings on the PC") {
        return response;
    }
    match crate::auto_backup::set_enabled(body.enabled) {
        Ok(_) => Json(sanitized_backup_state()).into_response(),
        Err(error) => ApiError::bad_request("BACKUP_NOT_READY", format!("{error:#}")).into_response(),
    }
}

async fn roots(headers: HeaderMap) -> Response {
    // A paired device sees only the shares it may actually read. Filtering in
    // the UI was never enough: the envelope previously listed every approved
    // share name and file count to any valid token.
    //
    // The body is always an object with a `roots` array, never a bare array: an
    // array root token makes the phone's strict parser fail with
    // `Expected BEGIN_OBJECT but was BEGIN_ARRAY`. `protocol_tests` pins the
    // envelope shape independently of this handler.
    let device = match authorize(&headers) {
        Ok(id) => id,
        Err(e) => return e.into_response(),
    };
    match index::list_roots() {
        Ok(roots) => {
            // The phone receives only the metadata it needs to browse: an
            // approved resource id, its display name, whether it is a folder
            // or one file, its access mode, and availability. Absolute host
            // paths are never sent.
            let items = roots
                .into_iter()
                .filter(|r| index::device_can_access(&r.root_id, &device))
                .map(|r| {
                    json!({
                        "root_id": r.root_id,
                        "name": r.name,
                        "kind": r.kind,
                        "access_mode": r.access_mode,
                        "recursive": r.recursive,
                        "paused": r.paused,
                        "missing": r.missing,
                        "file_count": r.file_count,
                        "granted_at": r.granted_at,
                        "verified_at": r.verified_at,
                    })
                })
                .collect::<Vec<_>>();
            Json(json!({ "roots": items })).into_response()
        }
        Err(e) => {
            crate::diag_eprintln!("[server] roots failed: {e:#}");
            ApiError::internal("the PC could not list its shares").into_response()
        }
    }
}

/// Canonical `/v1/roots` body: an object carrying a `roots` list, matching the
/// envelope `/v1/tree` uses. The Android client parses exactly this shape
/// (`net/Models.kt` → `RootsResponse`). Kept as a free function so the shape
/// can be pinned by a test without a database.
///
/// Pins the `/v1/roots` envelope shape without needing a database, the way
/// `protocol_tests` uses it. Test-only so the release build carries no unused
/// function and no warning.
///
/// Never return a bare array here: an array root token makes the phone's strict
/// parser fail with `Expected BEGIN_OBJECT but was BEGIN_ARRAY`.
#[cfg(test)]
pub fn roots_body(roots: Vec<(String, String, String)>) -> serde_json::Value {
    let items = roots
        .into_iter()
        .map(|(root_id, name, kind)| json!({ "root_id": root_id, "name": name, "kind": kind }))
        .collect::<Vec<_>>();
    json!({ "roots": items })
}

#[derive(Deserialize)]
struct TreeQuery {
    root_id: String,
    dir: Option<String>,
    after: Option<String>,
    limit: Option<usize>,
}

const TREE_PAGE_MAX: usize = 1_000;
const TREE_SNAPSHOT_TTL: Duration = Duration::from_secs(300);
const TREE_SNAPSHOT_MAX_FOLDERS: usize = 4;
const TREE_SNAPSHOT_MAX_ENTRIES: usize = 100_000;
type TreeSortKey = (u8, String, String);
type TreeEntries = Arc<Vec<index::Entry>>;

struct TreeSnapshot {
    created: Instant,
    entries: TreeEntries,
}

static TREE_SNAPSHOTS: OnceLock<
    Mutex<HashMap<(String, String, bool), TreeSnapshot>>,
> = OnceLock::new();

fn tree_snapshots() -> &'static Mutex<HashMap<(String, String, bool), TreeSnapshot>> {
    TREE_SNAPSHOTS.get_or_init(|| Mutex::new(HashMap::new()))
}

fn prune_tree_snapshots(guard: &mut HashMap<(String, String, bool), TreeSnapshot>) {
    guard.retain(|_, snapshot| snapshot.created.elapsed() < TREE_SNAPSHOT_TTL);
}

fn cached_tree_entries(root_id: &str, dir: &str) -> Option<TreeEntries> {
    let key = (
        root_id.to_string(),
        dir.to_string(),
        index::root_edit_allowed(root_id),
    );
    let mut guard = tree_snapshots().lock().unwrap_or_else(|p| p.into_inner());
    prune_tree_snapshots(&mut guard);
    guard.get(&key).map(|snapshot| snapshot.entries.clone())
}

fn remember_tree_entries(root_id: &str, dir: &str, entries: &TreeEntries) {
    if entries.len() > TREE_SNAPSHOT_MAX_ENTRIES {
        return;
    }
    let key = (
        root_id.to_string(),
        dir.to_string(),
        index::root_edit_allowed(root_id),
    );
    let mut guard = tree_snapshots().lock().unwrap_or_else(|p| p.into_inner());
    prune_tree_snapshots(&mut guard);
    guard.remove(&key);
    loop {
        let total = guard.values().map(|snapshot| snapshot.entries.len()).sum::<usize>();
        if guard.len() < TREE_SNAPSHOT_MAX_FOLDERS
            && total + entries.len() <= TREE_SNAPSHOT_MAX_ENTRIES
        {
            break;
        }
        let Some(oldest) = guard
            .iter()
            .min_by_key(|(_, snapshot)| snapshot.created)
            .map(|(key, _)| key.clone())
        else {
            break;
        };
        guard.remove(&oldest);
    }
    if guard.len() < TREE_SNAPSHOT_MAX_FOLDERS {
        guard.insert(
            key,
            TreeSnapshot {
                created: Instant::now(),
                entries: entries.clone(),
            },
        );
    }
}

fn read_tree_entries(root_id: &str, dir: &str) -> Result<TreeEntries> {
    let entries: TreeEntries = Arc::new(index::list_dir(root_id, dir)?);
    remember_tree_entries(root_id, dir, &entries);
    Ok(entries)
}

fn tree_sort_key(entry: &index::Entry) -> TreeSortKey {
    (
        if entry.kind == "folder" { 0 } else { 1 },
        entry.name.to_lowercase(),
        entry.rel_path.clone(),
    )
}

fn encode_tree_cursor(entry: &index::Entry) -> String {
    let key = tree_sort_key(entry);
    base64::engine::general_purpose::URL_SAFE_NO_PAD
        .encode(json!([key.0, key.1, key.2]).to_string())
}

fn decode_tree_cursor(cursor: &str) -> Option<TreeSortKey> {
    let raw = base64::engine::general_purpose::URL_SAFE_NO_PAD.decode(cursor).ok()?;
    let value: serde_json::Value = serde_json::from_slice(&raw).ok()?;
    let parts = value.as_array()?;
    if parts.len() != 3 {
        return None;
    }
    Some((
        u8::try_from(parts[0].as_u64()?).ok()?,
        parts[1].as_str()?.to_string(),
        parts[2].as_str()?.to_string(),
    ))
}

async fn tree(headers: HeaderMap, Query(q): Query<TreeQuery>) -> Response {
    let device = match authorize(&headers) {
        Ok(id) => id,
        Err(e) => return e.into_response(),
    };
    if !index::device_can_access(&q.root_id, &device) {
        return ApiError::unavailable(
            "RESOURCE_UNAVAILABLE",
            "Windows paused sharing, or this phone no longer has access",
        )
        .into_response();
    }
    let dir = q.dir.clone().unwrap_or_default();
    let limit = q.limit.map(|value| value.clamp(1, TREE_PAGE_MAX));
    let cursor_key = match (limit, q.after.as_deref()) {
        (Some(_), Some(cursor)) => match decode_tree_cursor(cursor) {
            Some(key) => Some(key),
            None => {
                return ApiError::bad_request(
                    "CURSOR_INVALID",
                    "that folder page cursor is not valid; start the folder again",
                )
                .into_response()
            }
        },
        _ => None,
    };
    // A continuation can reuse the folder's recent bounded snapshot instead of
    // rescanning and re-sorting the whole directory for every page. The cursor
    // remains a stable sort key even if that snapshot expired or was refreshed;
    // a first page or legacy unpaginated request always reads the live folder.
    let listed = if limit.is_some() && q.after.is_some() {
        cached_tree_entries(&q.root_id, &dir)
            .map(Ok)
            .unwrap_or_else(|| read_tree_entries(&q.root_id, &dir))
    } else {
        read_tree_entries(&q.root_id, &dir)
    };
    match listed {
        Ok(entries) => {
            let total_count = entries.len();
            let mut page_entries: Vec<&index::Entry> = entries.iter().collect();
            let mut has_more = false;
            let mut next_after: Option<String> = None;
            if let Some(limit) = limit {
                let start = match cursor_key {
                    None => 0,
                    Some(cursor_key) => match entries
                        .binary_search_by(|entry| tree_sort_key(entry).cmp(&cursor_key))
                    {
                        // Rows after the cursor, whether the exact boundary row
                        // still exists or the insertion point is the next row.
                        Ok(position) => position + 1,
                        Err(position) => position,
                    },
                };
                let end = (start + limit).min(entries.len());
                has_more = end < entries.len();
                if has_more {
                    next_after = entries.get(end.saturating_sub(1)).map(encode_tree_cursor);
                }
                page_entries = entries[start..end].iter().collect();
            }
            let mut body = json!({
                "root_id": q.root_id,
                "dir": dir,
                "entries": page_entries,
            });
            if limit.is_some() {
                body["has_more"] = json!(has_more);
                body["total_count"] = json!(total_count);
                if let Some(cursor) = next_after {
                    body["next_after"] = json!(cursor);
                }
            }
            Json(body).into_response()
        }
        // Directory errors can carry an absolute host path. The phone gets the
        // contract code, not the PC's filesystem layout.
        Err(_) => ApiError::not_allowed("that folder is unavailable or outside the approved share")
            .into_response(),
    }
}


#[derive(Deserialize)]
struct FolderStatsQuery {
    root_id: String,
    dir: Option<String>,
}

/// Recursive metadata count for one visible folder. This route uses the same
/// authorization and path resolution as `/v1/tree`; it reveals counts and byte
/// totals only inside a share the device can already browse.
async fn folder_stats_route(headers: HeaderMap, Query(q): Query<FolderStatsQuery>) -> Response {
    let device = match authorize(&headers) {
        Ok(id) => id,
        Err(e) => return e.into_response(),
    };
    if !index::device_can_access(&q.root_id, &device) {
        return ApiError::unavailable(
            "RESOURCE_UNAVAILABLE",
            "Windows paused sharing, or this phone no longer has access",
        )
        .into_response();
    }
    let dir = q.dir.unwrap_or_default();
    match index::folder_stats(&q.root_id, &dir) {
        Ok(stats) => Json(json!({
            "root_id": q.root_id,
            "dir": dir,
            "file_count": stats.file_count,
            "folder_count": stats.folder_count,
            "total_bytes": stats.total_bytes,
            "link_count": stats.link_count,
            "not_counted_count": stats.not_counted_count,
            "complete": stats.complete,
            "truncated_reason": stats.truncated_reason,
        }))
        .into_response(),
        Err(_) => ApiError::not_allowed("that folder is unavailable or outside the approved share")
            .into_response(),
    }
}

#[derive(Deserialize)]
struct IndexStateQuery {
    root_id: String,
    since: Option<String>,
    wait_ms: Option<u64>,
}

fn legacy_index_state_fingerprint(state: &index::IndexState) -> String {
    format!(
        "{}:{}:{}:{}:{}",
        state.files, state.updated_at, state.bytes, state.revision_sum, state.mtime_sum
    )
}

fn epoch_index_state_fingerprint(state: &index::IndexState) -> String {
    format!(
        "{}:{}:{}:{}:{}:{}",
        state.files,
        state.updated_at,
        state.bytes,
        state.revision_sum,
        state.mtime_sum,
        state.epoch
    )
}

fn index_state_fingerprint_matches(state: &index::IndexState, since: Option<&str>) -> bool {
    let Some(since) = since else { return false };
    // Five parts are the pre-epoch aggregate fingerprint sent by already-paired
    // older clients. Six parts opt into the monotonic epoch. Treating a legacy
    // value as an epoch value would make it never match and turn every older
    // client into an immediate-response loop.
    if since.split(':').count() >= 6 {
        since == epoch_index_state_fingerprint(state)
    } else {
        since == legacy_index_state_fingerprint(state)
    }
}

const INDEX_WAIT_MAX: Duration = Duration::from_secs(10);
const INDEX_WAIT_CHECK: Duration = Duration::from_millis(200);

/// A cheap authenticated freshness hint for one approved share. Polling this
/// small aggregate lets a phone notice filesystem changes without repeatedly
/// downloading a large folder listing; it grants no paths or file metadata.
/// `since`/`wait_ms` are optional so older clients keep the original immediate
/// response, while a foreground client can hold one inexpensive long-poll
/// instead of waking the radio on a fixed cadence.
async fn index_state(headers: HeaderMap, Query(q): Query<IndexStateQuery>) -> Response {
    let device = match authorize(&headers) {
        Ok(id) => id,
        Err(e) => return e.into_response(),
    };
    if !index::device_can_access(&q.root_id, &device) {
        return ApiError::unavailable(
            "RESOURCE_UNAVAILABLE",
            "Windows paused sharing, or this phone no longer has access",
        )
        .into_response();
    }
    let wait = q
        .wait_ms
        .map(Duration::from_millis)
        .unwrap_or(Duration::ZERO)
        .min(INDEX_WAIT_MAX);
    let started = Instant::now();
    loop {
        // A wait must not outlive authorization. Permission can be paused or
        // revoked while the request is open; the aggregate is still metadata
        // and must stop being answered at that moment.
        if !index::device_can_access(&q.root_id, &device) {
            return ApiError::unavailable(
                "RESOURCE_UNAVAILABLE",
                "Windows paused sharing, or this phone no longer has access",
            )
            .into_response();
        }
        let state = match index::root_index_state(&q.root_id) {
            Ok(state) => state,
            Err(_) => {
                return ApiError::internal("the workspace index state is unavailable")
                    .into_response()
            }
        };
        let unchanged = index_state_fingerprint_matches(&state, q.since.as_deref());
        let remaining = wait
            .checked_sub(started.elapsed())
            .unwrap_or(Duration::ZERO);
        if !unchanged || remaining.is_zero() {
            return Json(json!({
                "root_id": state.root_id,
                "files": state.files,
                "updated_at": state.updated_at,
                "bytes": state.bytes,
                "revision_sum": state.revision_sum,
                "mtime_sum": state.mtime_sum,
                "epoch": state.epoch,
            }))
            .into_response();
        }
        tokio::time::sleep(remaining.min(INDEX_WAIT_CHECK)).await;
    }
}

/// The limit on one inventory reply. A phone follows the path cursor for a
/// "keep everything" pass; a share with 100k files must not produce an
/// unbounded body, and every page says whether another cursor exists rather
/// than pretending to be complete.
#[cfg(not(test))]
const MAX_LISTED_FILES: usize = 5000;
// The protocol test exercises the same boundary logic with a small page so a
// parallel suite does not spend its time scanning thousands of fixture files.
#[cfg(test)]
const MAX_LISTED_FILES: usize = 8;

#[derive(Deserialize)]
struct FilesQuery {
    root_id: String,
    dir: Option<String>,
    after: Option<String>,
}

/// Flat, recursive inventory of one approved share (or one folder inside it).
/// Same authorization, same access check and the same path resolver as a
/// directory listing: this route grants nothing that `/v1/tree` would not.
#[derive(serde::Deserialize)]
struct RecentQuery {
    limit: Option<i64>,
}

/// Recently changed documents across every root this device may access,
/// newest first. The home screen on the phone renders a living surface from
/// this even before anything has been opened on the phone itself.
async fn recent_files_http(headers: HeaderMap, Query(q): Query<RecentQuery>) -> Response {
    let device = match authorize(&headers) {
        Ok(id) => id,
        Err(e) => return e.into_response(),
    };
    let limit = q.limit.unwrap_or(8).clamp(1, 24);
    // Rows are filtered per root in Rust: device access is a per-root rule
    // expressed in existing index code, not something to duplicate in SQL.
    // Over-read a modest multiple so the filter still fills the page.
    let conn = db::db().conn();
    let mut stmt = match conn.prepare(
        "SELECT f.id, f.root_id, f.name, f.rel_path, f.size, f.rev, f.updated_at
         FROM files f
         WHERE f.deleted = 0
         ORDER BY f.updated_at DESC, f.mtime DESC
         LIMIT ?1",
    ) {
        Ok(s) => s,
        Err(e) => return ApiError::internal(format!("recent query failed: {e}")).into_response(),
    };
    let cap = (limit * 4).min(96);
    let rows = stmt.query_map([cap], |row| {
        Ok((
            row.get::<_, String>(0)?,
            row.get::<_, String>(1)?,
            row.get::<_, String>(2)?,
            row.get::<_, String>(3)?,
            row.get::<_, i64>(4)?,
            row.get::<_, i64>(5)?,
            row.get::<_, i64>(6)?,
        ))
    });
    let rows = match rows {
        Ok(rows) => rows,
        Err(e) => return ApiError::internal(format!("recent read failed: {e}")).into_response(),
    };
    let mut seen_roots = std::collections::HashMap::new();
    let files: Vec<serde_json::Value> = rows
        .filter_map(|row| row.ok())
        .filter(|(_, root_id, _, _, _, _, _)| {
            *seen_roots
                .entry(root_id.clone())
                .or_insert_with(|| index::device_can_access(root_id, &device))
        })
        .take(limit as usize)
        .map(|(file_id, root_id, name, rel_path, size, rev, updated_at)| {
            json!({
                "file_id": file_id,
                "root_id": root_id,
                "name": name,
                "rel_path": rel_path,
                "size": size,
                "rev": rev,
                "updated_at": updated_at,
            })
        })
        .collect();
    Json(json!({ "files": files })).into_response()
}

async fn all_files(headers: HeaderMap, Query(q): Query<FilesQuery>) -> Response {
    let device = match authorize(&headers) {
        Ok(id) => id,
        Err(e) => return e.into_response(),
    };
    if !index::device_can_access(&q.root_id, &device) {
        return ApiError::unavailable(
            "RESOURCE_UNAVAILABLE",
            "Windows paused sharing, or this phone no longer has access",
        )
        .into_response();
    }
    let dir = q.dir.unwrap_or_default();
    let after = q.after.as_deref().filter(|value| !value.is_empty());
    match index::list_files_flat_after(&q.root_id, &dir, MAX_LISTED_FILES + 1, after) {
        Ok(mut files) => {
            let has_more = files.len() > MAX_LISTED_FILES;
            files.truncate(MAX_LISTED_FILES);
            let total_bytes: i64 = files.iter().map(|file| file.size.max(0)).sum();
            let next_after = if has_more {
                files.last().map(|file| file.rel_path.clone())
            } else {
                None
            };
            Json(json!({
                "root_id": q.root_id,
                "dir": dir,
                "total": files.len(),
                "total_bytes": total_bytes,
                // `truncated` remains the legacy first-page signal for older
                // phones. New clients follow `has_more` + `next_after` until
                // the final page instead of treating 5,000 as the share limit.
                "truncated": has_more,
                "has_more": has_more,
                "next_after": next_after,
                "files": files
                    .into_iter()
                    .map(|file| json!({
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
                    }))
                    .collect::<Vec<_>>(),
            }))
            .into_response()
        }
        Err(_) => ApiError::not_allowed("that folder is unavailable or outside the approved share")
            .into_response(),
    }
}

#[derive(Deserialize)]
struct BatchContentRequest {
    file_ids: Vec<String>,
}

/// Small-file mirror batches trade a bounded amount of memory for removing one
/// TLS/HTTP round trip per tiny document. Large files deliberately stay on the
/// streaming single-file/ranged paths; this batch never becomes a second
/// unbounded transfer mechanism.
const BATCH_CONTENT_MAX_FILES: usize = 100;
const BATCH_CONTENT_FILE_MAX_BYTES: i64 = 256 * 1024;
const BATCH_CONTENT_TOTAL_MAX_BYTES: i64 = 4 * 1024 * 1024;

struct BatchReadWork {
    position: usize,
    file: index::FileRow,
    path: std::path::PathBuf,
    disk_size: i64,
}

fn batch_file_error(file_id: &str, error: &str) -> serde_json::Value {
    json!({
        "file_id": file_id,
        "status": "ERROR",
        "error": error,
    })
}

/// Bounded content bundle for mirror copies. Each file is independently
/// authorized, independently hash-checked against the index, and carries both
/// the host BLAKE3 identity hash and the end-to-end SHA-256 transport hash. A
/// poisoned or externally changed member must not reject the whole batch.
async fn file_content_batch(headers: HeaderMap, Json(body): Json<BatchContentRequest>) -> Response {
    let device = match authorize(&headers) {
        Ok(id) => id,
        Err(e) => return e.into_response(),
    };
    if body.file_ids.is_empty() {
        return (
            StatusCode::BAD_REQUEST,
            Json(json!({ "ok": false, "error": "BATCH_EMPTY" })),
        )
            .into_response();
    }
    if body.file_ids.len() > BATCH_CONTENT_MAX_FILES {
        return (
            StatusCode::PAYLOAD_TOO_LARGE,
            Json(json!({
                "ok": false,
                "error": "BATCH_TOO_LARGE",
                "limit": BATCH_CONTENT_MAX_FILES,
            })),
        )
            .into_response();
    }

    let mut results = vec![serde_json::Value::Null; body.file_ids.len()];
    let mut work = Vec::new();
    let mut total_bytes = 0i64;
    for (position, file_id) in body.file_ids.iter().enumerate() {
        let Some(file) = index::file_row(file_id) else {
            results[position] = batch_file_error(file_id, "UNKNOWN_FILE");
            continue;
        };
        if file.deleted {
            results[position] = batch_file_error(file_id, "DELETED_ON_HOST");
            continue;
        }
        if !index::device_can_access(&file.root_id, &device) {
            results[position] = batch_file_error(file_id, "RESOURCE_UNAVAILABLE");
            continue;
        }
        let Ok(path) = index::resolve_read_target(&file.root_id, &file.rel_path) else {
            results[position] = batch_file_error(file_id, "OUTSIDE_SHARE");
            continue;
        };
        let disk_size = std::fs::metadata(&path)
            .map(|metadata| metadata.len() as i64)
            .unwrap_or(file.size);
        if file.size > BATCH_CONTENT_FILE_MAX_BYTES || disk_size > BATCH_CONTENT_FILE_MAX_BYTES {
            results[position] = batch_file_error(file_id, "FILE_TOO_LARGE");
            continue;
        }
        total_bytes += disk_size.max(0);
        if total_bytes > BATCH_CONTENT_TOTAL_MAX_BYTES {
            return (
                StatusCode::PAYLOAD_TOO_LARGE,
                Json(json!({
                    "ok": false,
                    "error": "BATCH_TOO_LARGE",
                    "limit": BATCH_CONTENT_TOTAL_MAX_BYTES,
                })),
            )
                .into_response();
        }
        work.push(BatchReadWork { position, file, path, disk_size });
    }

    let read_results = match tokio::task::spawn_blocking(move || {
        work.into_iter()
            .map(|item| {
                let read = std::fs::read(&item.path);
                (item, read)
            })
            .collect::<Vec<_>>()
    })
    .await
    {
        Ok(values) => values,
        Err(_) => return ApiError::internal("read failed").into_response(),
    };

    for (item, read) in read_results {
        let file_id = item.file.id.clone();
        match read {
            Ok(bytes) => {
                if bytes.len() as i64 > BATCH_CONTENT_FILE_MAX_BYTES || bytes.len() as i64 != item.disk_size {
                    results[item.position] = batch_file_error(&file_id, "EXTERNAL_MODIFIED");
                    continue;
                }
                let actual = util::blake3_hex(&bytes);
                if actual != item.file.content_hash {
                    results[item.position] = batch_file_error(&file_id, "EXTERNAL_MODIFIED");
                    continue;
                }
                results[item.position] = json!({
                    "file_id": file_id,
                    "status": "OK",
                    "size": bytes.len() as i64,
                    "rev": item.file.rev,
                    "content_hash": item.file.content_hash,
                    "sha256": util::sha256_hex(&bytes),
                    "content_b64": base64::engine::general_purpose::STANDARD.encode(bytes),
                });
            }
            Err(_) => {
                results[item.position] = batch_file_error(&file_id, "READ_FAILED");
            }
        }
    }

    Json(json!({
        "ok": true,
        "files": results,
    }))
    .into_response()
}

#[derive(Deserialize)]
struct SearchRequest {
    root_id: String,
    query: String,
}

const MAX_SEARCH_RESULTS: usize = 100;

/// Share-wide name/path plus UTF-8 content search. It is intentionally a POST:
/// a query is user input rather than a cacheable document, and the response is
/// bounded and explicitly marked when either indexing or result collection is
/// incomplete.
async fn search_share(headers: HeaderMap, Json(body): Json<SearchRequest>) -> Response {
    let device = match authorize(&headers) {
        Ok(id) => id,
        Err(e) => return e.into_response(),
    };
    if !index::device_can_access(&body.root_id, &device) {
        return ApiError::unavailable(
            "RESOURCE_UNAVAILABLE",
            "Windows paused sharing, or this phone no longer has access",
        )
        .into_response();
    }
    match index::search_documents(&body.root_id, &body.query, MAX_SEARCH_RESULTS) {
        Ok(report) => Json(report).into_response(),
        Err(error) => ApiError::internal(format!("the PC could not search this share: {error}"))
            .into_response(),
    }
}

/// Explicit recovery inventory for files no longer present in a share. Unlike
/// the folder listing, this includes files deleted deliberately through
/// DocWorkspace; unlike discovery, it exposes nothing without the normal
/// per-device share authorization.
async fn deleted_recovery(headers: HeaderMap, Query(q): Query<FilesQuery>) -> Response {
    let device = match authorize(&headers) {
        Ok(id) => id,
        Err(e) => return e.into_response(),
    };
    if !index::device_can_access(&q.root_id, &device) {
        return ApiError::unavailable(
            "RESOURCE_UNAVAILABLE",
            "Windows paused sharing, or this phone no longer has access",
        )
        .into_response();
    }
    Json(json!({
        "root_id": q.root_id,
        "deleted": versions::deleted_with_snapshots(&q.root_id),
    }))
    .into_response()
}

/// Permanently clears every preserved copy of one already-deleted file. This
/// is a write to recovery storage, so it requires the same edit authorization
/// as restoring; it is never a side effect of deleting the original document.
async fn purge_deleted_recovery(
    headers: HeaderMap,
    AxumPath(file_id): AxumPath<String>,
) -> Response {
    let device = match authorize(&headers) {
        Ok(id) => id,
        Err(e) => return e.into_response(),
    };
    let Some(file) = index::file_row(&file_id) else {
        return (
            StatusCode::NOT_FOUND,
            Json(json!({ "ok": false, "error": "UNKNOWN_FILE" })),
        )
            .into_response();
    };
    if !index::device_can_access(&file.root_id, &device) {
        return ApiError::unavailable(
            "RESOURCE_UNAVAILABLE",
            "Windows paused sharing, or this phone no longer has access",
        )
        .into_response();
    }
    if !index::root_edit_allowed(&file.root_id) {
        return (
            StatusCode::FORBIDDEN,
            Json(json!({
                "ok": false,
                "error": "READ_ONLY",
                "detail": "this resource is shared as View only",
            })),
        )
            .into_response();
    }
    match versions::purge_deleted(&file_id) {
        Ok(value) => Json(value).into_response(),
        Err(detail) => (
            StatusCode::UNPROCESSABLE_ENTITY,
            Json(json!({ "ok": false, "error": "PURGE_FAILED", "detail": detail })),
        )
            .into_response(),
    }
}

/// Explicit recovery inventory for whole folders moved into host-managed
/// recovery storage. It uses the same per-device share authorization as file
/// recovery; folder metadata is never exposed merely because the host has it.
async fn folder_recovery(headers: HeaderMap, Query(q): Query<FilesQuery>) -> Response {
    let device = match authorize(&headers) {
        Ok(id) => id,
        Err(e) => return e.into_response(),
    };
    if !index::device_can_access(&q.root_id, &device) {
        return ApiError::unavailable(
            "RESOURCE_UNAVAILABLE",
            "Windows paused sharing, or this phone no longer has access",
        )
        .into_response();
    }
    Json(json!({
        "root_id": q.root_id,
        "folders": versions::folder_deletions(&q.root_id),
    }))
    .into_response()
}

fn folder_recovery_access(
    headers: &HeaderMap,
    deletion_id: &str,
) -> Result<(String, String), Response> {
    let device = authorize(headers).map_err(|error| error.into_response())?;
    let Some(root_id) = versions::folder_deletion_root(deletion_id) else {
        return Err((
            StatusCode::NOT_FOUND,
            Json(json!({ "ok": false, "error": "UNKNOWN_RECOVERY" })),
        )
            .into_response());
    };
    if !index::device_can_access(&root_id, &device) {
        return Err(ApiError::unavailable(
            "RESOURCE_UNAVAILABLE",
            "Windows paused sharing, or this phone no longer has access",
        )
        .into_response());
    }
    if !index::root_edit_allowed(&root_id) {
        return Err((
            StatusCode::FORBIDDEN,
            Json(json!({
                "ok": false,
                "error": "READ_ONLY",
                "detail": "this resource is shared as View only",
            })),
        )
            .into_response());
    }
    Ok((device, root_id))
}

async fn restore_folder_recovery(
    headers: HeaderMap,
    AxumPath(deletion_id): AxumPath<String>,
    Json(body): Json<RestoreVersionBody>,
) -> Response {
    let (device, _root_id) = match folder_recovery_access(&headers, &deletion_id) {
        Ok(pair) => pair,
        Err(response) => return response,
    };
    let op_id = body
        .op_id
        .filter(|id| !id.trim().is_empty())
        .unwrap_or_else(|| uuid::Uuid::now_v7().to_string());
    if op_id.chars().count() > 128 || op_id.chars().any(char::is_control) {
        return (
            StatusCode::BAD_REQUEST,
            Json(json!({ "ok": false, "error": "BAD_OP_ID", "detail": "op_id must be at most 128 printable characters" })),
        )
            .into_response();
    }
    match versions::restore_folder(&deletion_id, &device, &op_id) {
        Ok(value) => Json(value).into_response(),
        Err(detail) => (
            StatusCode::UNPROCESSABLE_ENTITY,
            Json(json!({ "ok": false, "error": "RESTORE_FAILED", "detail": detail })),
        )
            .into_response(),
    }
}

async fn purge_folder_recovery(
    headers: HeaderMap,
    AxumPath(deletion_id): AxumPath<String>,
) -> Response {
    if let Err(response) = folder_recovery_access(&headers, &deletion_id) {
        return response;
    }
    match versions::purge_folder(&deletion_id) {
        Ok(value) => Json(value).into_response(),
        Err(detail) => (
            StatusCode::UNPROCESSABLE_ENTITY,
            Json(json!({ "ok": false, "error": "PURGE_FAILED", "detail": detail })),
        )
            .into_response(),
    }
}

pub(crate) fn file_meta_body(file: &index::FileRow) -> serde_json::Value {
    json!({
        "file_id": file.id,
        "name": file.name,
        "rel_path": file.rel_path,
        "size": file.size,
        "rev": file.rev,
        "content_hash": file.content_hash,
        "editable": index::root_edit_allowed(&file.root_id)
            && crate::index::is_editable_public(&file.rel_path, file.size),
        "capability": index::capability_for(&file.name),
        "mime": index::mime_for(&file.name),
        "access_mode": if index::root_edit_allowed(&file.root_id) { "EDIT" } else { "VIEW" },
    })
}

#[derive(Deserialize)]
struct FileMetaBatchRequest {
    file_ids: Vec<String>,
}

const MAX_META_BATCH_IDS: usize = 500;

/// Metadata for the files Android already caches. Sync used to spend one
/// network round trip per document before it could know whether anything had
/// changed; this endpoint keeps the same per-file truth but batches the asking.
/// Missing, unavailable and present files remain distinct because deleting a
/// document and losing access to its share must never mean the same thing.
async fn file_meta_batch(headers: HeaderMap, Json(body): Json<FileMetaBatchRequest>) -> Response {
    let device = match authorize(&headers) {
        Ok(id) => id,
        Err(e) => return e.into_response(),
    };
    if body.file_ids.len() > MAX_META_BATCH_IDS {
        return (
            StatusCode::PAYLOAD_TOO_LARGE,
            Json(json!({
                "ok": false,
                "error": "TOO_MANY_FILES",
                "detail": format!("at most {MAX_META_BATCH_IDS} files can be checked at once"),
            })),
        )
            .into_response();
    }
    let files = body
        .file_ids
        .iter()
        .map(|file_id| {
            match index::file_row(file_id) {
                Some(file) if !file.deleted => {
                    if !index::device_can_access(&file.root_id, &device) {
                        json!({
                            "file_id": file_id,
                            "status": "UNAVAILABLE",
                        })
                    } else {
                        let mut value = file_meta_body(&file);
                        value["status"] = json!("OK");
                        value
                    }
                }
                _ => json!({
                    "file_id": file_id,
                    "status": "MISSING",
                }),
            }
        })
        .collect::<Vec<_>>();
    Json(json!({ "files": files })).into_response()
}

async fn file_meta(headers: HeaderMap, AxumPath(file_id): AxumPath<String>) -> Response {
    let device = match authorize(&headers) {
        Ok(id) => id,
        Err(e) => return e.into_response(),
    };
    match index::file_row(&file_id) {
        Some(file) if !file.deleted => {
            if !index::device_can_access(&file.root_id, &device) {
                return ApiError::unavailable(
                    "RESOURCE_UNAVAILABLE",
                    "Windows paused sharing, or this phone no longer has access",
                )
                .into_response();
            }
            Json(file_meta_body(&file))
            .into_response()
        }
        _ => (
            StatusCode::NOT_FOUND,
            Json(json!({ "ok": false, "error": "UNKNOWN_FILE" })),
        )
            .into_response(),
    }
}

enum ThumbRenderFailure {
    Modified(String),
    Render(thumbs::ThumbError),
}

/// Small derived previews let Android browse image folders without downloading
/// originals merely to paint rows. The source is still hash-checked against the
/// index before decoding, symlinks stay inside the share, dimensions/bytes are
/// bounded, and one decode at a time prevents a paired client from turning a
/// preview pass into a host memory spike.
async fn file_thumbnail(
    headers: HeaderMap,
    AxumPath(file_id): AxumPath<String>,
    Query(q): Query<HashMap<String, String>>,
) -> Response {
    let device = match authorize(&headers) {
        Ok(id) => id,
        Err(e) => return e.into_response(),
    };
    let Some(file) = index::file_row(&file_id) else {
        return (
            StatusCode::NOT_FOUND,
            Json(json!({ "ok": false, "error": "UNKNOWN_FILE" })),
        )
            .into_response();
    };
    if file.deleted {
        return (
            StatusCode::GONE,
            Json(json!({ "ok": false, "error": "DELETED_ON_HOST" })),
        )
            .into_response();
    }
    if !index::device_can_access(&file.root_id, &device) {
        return ApiError::unavailable(
            "RESOURCE_UNAVAILABLE",
            "Windows paused sharing, or this phone no longer has access",
        )
        .into_response();
    }
    if index::capability_for(&file.name) != "image" {
        return (
            StatusCode::UNSUPPORTED_MEDIA_TYPE,
            Json(json!({ "ok": false, "error": "NOT_AN_IMAGE" })),
        )
            .into_response();
    }
    let Ok(path) = index::resolve_read_target(&file.root_id, &file.rel_path) else {
        return ApiError::not_allowed("file is outside the approved share").into_response();
    };

    // Rows omit `edge` and keep the small transfer size; a single-image viewer
    // may request a larger but still bounded derivative. The value is clamped
    // on the host so a paired client cannot turn this into unbounded work.
    let edge = q
        .get("edge")
        .and_then(|value| value.parse::<u32>().ok())
        .unwrap_or(thumbs::THUMBNAIL_EDGE)
        .clamp(thumbs::MIN_PREVIEW_EDGE, thumbs::MAX_PREVIEW_EDGE);
    let _permit = match thumbs::render_permits().acquire().await {
        Ok(permit) => permit,
        Err(_) => return ApiError::internal("thumbnail rendering is unavailable").into_response(),
    };
    let expected_hash = file.content_hash.clone();
    let outcome = tokio::task::spawn_blocking(move || {
        match thumbs::render_preview_cached(&path, edge) {
            Ok(rendered) if rendered.source_hash == expected_hash => Ok(rendered),
            Ok(rendered) => Err(ThumbRenderFailure::Modified(rendered.source_hash)),
            Err(error) => Err(ThumbRenderFailure::Render(error)),
        }
    })
    .await;

    let rendered = match outcome {
        Ok(Ok(rendered)) => rendered,
        Ok(Err(ThumbRenderFailure::Modified(actual))) => {
            return (
                StatusCode::CONFLICT,
                Json(json!({
                    "ok": false,
                    "error": "EXTERNAL_MODIFIED",
                    "current_hash": actual,
                    "indexed_hash": file.content_hash,
                })),
            )
                .into_response()
        }
        Ok(Err(ThumbRenderFailure::Render(error))) => {
            return match error {
                thumbs::ThumbError::TooLarge => (
                    StatusCode::PAYLOAD_TOO_LARGE,
                    Json(json!({ "ok": false, "error": "IMAGE_TOO_LARGE" })),
                )
                    .into_response(),
                thumbs::ThumbError::Unsupported => (
                    StatusCode::UNSUPPORTED_MEDIA_TYPE,
                    Json(json!({ "ok": false, "error": "UNSUPPORTED_IMAGE" })),
                )
                    .into_response(),
                thumbs::ThumbError::DecodeFailed => (
                    StatusCode::UNPROCESSABLE_ENTITY,
                    Json(json!({ "ok": false, "error": "IMAGE_DECODE_FAILED" })),
                )
                    .into_response(),
                thumbs::ThumbError::EncodeFailed | thumbs::ThumbError::ReadFailed => {
                    ApiError::internal("thumbnail rendering failed").into_response()
                }
            }
        }
        Err(_) => return ApiError::internal("thumbnail rendering failed").into_response(),
    };

    let mut response = Response::new(axum::body::Body::from(rendered.bytes));
    let h = response.headers_mut();
    h.insert("content-type", HeaderValue::from_static("image/jpeg"));
    h.insert(
        "x-file-rev",
        HeaderValue::from_str(&file.rev.to_string()).unwrap_or(HeaderValue::from_static("0")),
    );
    h.insert(
        "x-content-hash",
        HeaderValue::from_str(&file.content_hash).unwrap_or(HeaderValue::from_static("")),
    );
    h.insert(
        "x-thumbnail-edge",
        HeaderValue::from_str(&edge.to_string()).unwrap_or(HeaderValue::from_static("0")),
    );
    h.insert(
        "x-thumbnail-width",
        HeaderValue::from_str(&rendered.width.to_string()).unwrap_or(HeaderValue::from_static("0")),
    );
    h.insert(
        "x-thumbnail-height",
        HeaderValue::from_str(&rendered.height.to_string()).unwrap_or(HeaderValue::from_static("0")),
    );
    h.insert(
        "x-thumbnail-source-size",
        HeaderValue::from_str(&file.size.to_string()).unwrap_or(HeaderValue::from_static("0")),
    );
    response
}

fn parse_bytes_range(value: &str, disk_size: u64) -> Option<(u64, u64)> {
    let spec = value.strip_prefix("bytes=")?;
    if spec.contains(',') {
        return None;
    }
    let (start_text, end_text) = spec.split_once('-')?;
    if start_text.is_empty() {
        // Suffix ranges would make resume bookkeeping less explicit. Android
        // always sends an absolute offset, so anything else is refused.
        return None;
    }
    let start = start_text.parse::<u64>().ok()?;
    if start >= disk_size {
        return None;
    }
    let requested_end = if end_text.is_empty() {
        disk_size - 1
    } else {
        end_text.parse::<u64>().ok()?
    };
    if requested_end < start {
        return None;
    }
    let end = requested_end
        .min(disk_size - 1)
        .min(start + MAX_DOWNLOAD_CHUNK_BYTES - 1);
    Some((start, end))
}

/// Hashing metadata for a resumable download. This is deliberately separate
/// from ordinary metadata because it reads the file once; chunk requests after
/// it stay streaming and never allocate the document in memory.
async fn download_info(headers: HeaderMap, AxumPath(file_id): AxumPath<String>) -> Response {
    let device = match authorize(&headers) {
        Ok(id) => id,
        Err(e) => return e.into_response(),
    };
    let Some(file) = index::file_row(&file_id) else {
        return (
            StatusCode::NOT_FOUND,
            Json(json!({ "ok": false, "error": "UNKNOWN_FILE" })),
        )
            .into_response();
    };
    if file.deleted {
        return (
            StatusCode::GONE,
            Json(json!({ "ok": false, "error": "DELETED_ON_HOST" })),
        )
            .into_response();
    }
    if !index::device_can_access(&file.root_id, &device) {
        return ApiError::unavailable(
            "RESOURCE_UNAVAILABLE",
            "Windows paused sharing, or this phone no longer has access",
        )
        .into_response();
    }
    let Ok(path) = index::resolve_read_target(&file.root_id, &file.rel_path) else {
        return ApiError::not_allowed("file is outside the approved share").into_response();
    };
    let hash_path = path.clone();
    let hashed = tokio::task::spawn_blocking(move || util::sha256_and_blake3_file(&hash_path)).await;
    let (sha256, blake3) = match hashed {
        Ok(Ok(values)) => values,
        _ => return ApiError::internal("read failed").into_response(),
    };
    if blake3 != file.content_hash {
        return (
            StatusCode::CONFLICT,
            Json(json!({
                "ok": false,
                "error": "EXTERNAL_MODIFIED",
                "current_hash": blake3,
                "indexed_hash": file.content_hash,
            })),
        )
            .into_response();
    }
    let size = std::fs::metadata(&path)
        .map(|m| m.len() as i64)
        .unwrap_or(file.size);
    Json(json!({
        "ok": true,
        "file_id": file.id,
        "rev": file.rev,
        "size": size,
        "content_hash": file.content_hash,
        "sha256": sha256,
    }))
    .into_response()
}

/// Cap an extracted-text preview so a pathological document cannot produce an
/// unbounded JSON body. The preview is presentation data only; a client that
/// needs the full document downloads the verified original.
const TEXT_PREVIEW_MAX_BYTES: usize = 256 * 1024;

/// Read-only zip archive listing. Same presentation-data rule as the text
/// preview: names and sizes as the archive records them, never extraction.
async fn file_archive_listing(headers: HeaderMap, AxumPath(file_id): AxumPath<String>) -> Response {
    let device = match authorize(&headers) {
        Ok(id) => id,
        Err(e) => return e.into_response(),
    };
    let Some(file) = index::file_row(&file_id) else {
        return (
            StatusCode::NOT_FOUND,
            Json(json!({ "ok": false, "error": "UNKNOWN_FILE" })),
        )
            .into_response();
    };
    if file.deleted {
        return (
            StatusCode::GONE,
            Json(json!({ "ok": false, "error": "DELETED_ON_HOST" })),
        )
            .into_response();
    }
    if !index::device_can_access(&file.root_id, &device) {
        return ApiError::unavailable(
            "RESOURCE_UNAVAILABLE",
            "Windows paused sharing, or this phone no longer has access",
        )
        .into_response();
    }
    match crate::archive::list_indexed_archive(&file_id) {
        Ok(mut listing) => {
            listing
                .as_object_mut()
                .map(|object| object.insert("ok".to_string(), json!(true)));
            Json(listing).into_response()
        }
        Err(message) => (
            StatusCode::UNPROCESSABLE_ENTITY,
            Json(json!({ "ok": false, "error": message })),
        )
            .into_response(),
    }
}

/// Read a single text entry inside a zip archive. POST because entry paths
/// carry slashes and unicode exactly as the archive records them; the body is
/// small and the read is presentation data only — extraction never touches
/// disk, and the verified original remains the whole archive.
#[derive(serde::Deserialize)]
struct DeltaDownloadRequest {
    /// Size of the copy the phone holds, in bytes.
    client_size: u64,
    /// One lower-case hex CRC-32 per 64 KiB block of that copy.
    blocks: Vec<String>,
}

/// Binary delta download: the phone describes its existing copy block by
/// block, and the host answers with only the blocks that differ. This is a
/// transport optimization, never a correctness mechanism — correctness is the
/// SHA-256 the phone verifies before promoting anything, with a silent fall
/// back to a whole download on any mismatch.
async fn file_delta_download(
    headers: HeaderMap,
    AxumPath(file_id): AxumPath<String>,
    Json(body): Json<DeltaDownloadRequest>,
) -> Response {
    let device = match authorize(&headers) {
        Ok(id) => id,
        Err(e) => return e.into_response(),
    };
    let Some(file) = index::file_row(&file_id) else {
        return (
            StatusCode::NOT_FOUND,
            Json(json!({ "ok": false, "error": "UNKNOWN_FILE" })),
        )
            .into_response();
    };
    if file.deleted {
        return (
            StatusCode::GONE,
            Json(json!({ "ok": false, "error": "DELETED_ON_HOST" })),
        )
            .into_response();
    }
    if !index::device_can_access(&file.root_id, &device) {
        return ApiError::unavailable(
            "RESOURCE_UNAVAILABLE",
            "Windows paused sharing, or this phone no longer has access",
        )
        .into_response();
    }
    let Ok(path) = index::resolve_read_target(&file.root_id, &file.rel_path) else {
        return ApiError::not_allowed("file is outside the approved share").into_response();
    };
    let max_bytes = (crate::delta::DELTA_MAX_BLOCKS * crate::delta::DELTA_BLOCK_SIZE) as u64;
    let disk_size = std::fs::metadata(&path).map(|m| m.len()).unwrap_or(file.size as u64);
    if disk_size > max_bytes || body.blocks.len() > crate::delta::DELTA_MAX_BLOCKS {
        // Too large for the checksum exchange to stay cheap; the honest
        // answer is the ordinary download the client will fall back to.
        return Json(json!({ "ok": true, "status": "full" })).into_response();
    }
    let mut checksums = Vec::with_capacity(body.blocks.len());
    for hex in &body.blocks {
        let Ok(crc) = u32::from_str_radix(hex, 16) else {
            return (
                StatusCode::BAD_REQUEST,
                Json(json!({ "ok": false, "error": "BAD_CHECKSUM" })),
            )
                .into_response();
        };
        checksums.push(crc);
    }
    // The checksum count must agree with the claimed client size, or the
    // positional comparison is meaningless.
    let expected_blocks = body.client_size.div_ceil(crate::delta::DELTA_BLOCK_SIZE as u64) as usize;
    if expected_blocks != checksums.len() && !(body.client_size == 0 && checksums.is_empty()) {
        return (
            StatusCode::BAD_REQUEST,
            Json(json!({ "ok": false, "error": "CHECKSUM_COUNT_MISMATCH" })),
        )
            .into_response();
    }
    let bytes = match std::fs::read(&path) {
        Ok(b) => b,
        Err(_) => return Json(json!({ "ok": true, "status": "full" })).into_response(),
    };
    let sha256 = util::sha256_hex(&bytes);
    let plan = crate::delta::plan_delta(&bytes, &checksums);
    if crate::delta::delta_not_worth_it(&plan) {
        crate::diag_eprintln!("[delta] {}: degraded to full", file.rel_path);
        return Json(json!({ "ok": true, "status": "full" })).into_response();
    }
    crate::diag_eprintln!(
        "[delta] {}: {} of {} bytes literal",
        file.rel_path,
        plan.literal_bytes,
        bytes.len(),
    );
    Json(json!({
        "ok": true,
        "status": "delta",
        "size": bytes.len() as u64,
        "sha256": sha256,
        "content_hash": file.content_hash,
        "rev": file.rev,
        "block_size": crate::delta::DELTA_BLOCK_SIZE,
        "ops": plan.ops_json,
        "literal_bytes": plan.literal_bytes,
    }))
    .into_response()
}

async fn file_archive_entry(
    headers: HeaderMap,
    AxumPath(file_id): AxumPath<String>,
    Json(body): Json<ArchiveEntryRequest>,
) -> Response {
    let device = match authorize(&headers) {
        Ok(id) => id,
        Err(e) => return e.into_response(),
    };
    let Some(file) = index::file_row(&file_id) else {
        return (
            StatusCode::NOT_FOUND,
            Json(json!({ "ok": false, "error": "UNKNOWN_FILE" })),
        )
            .into_response();
    };
    if file.deleted {
        return (
            StatusCode::GONE,
            Json(json!({ "ok": false, "error": "DELETED_ON_HOST" })),
        )
            .into_response();
    }
    if !index::device_can_access(&file.root_id, &device) {
        return ApiError::unavailable(
            "RESOURCE_UNAVAILABLE",
            "Windows paused sharing, or this phone no longer has access",
        )
        .into_response();
    }
    match crate::archive::read_indexed_archive_entry(&file_id, &body.path) {
        Ok(mut reading) => {
            reading
                .as_object_mut()
                .map(|object| object.insert("ok".to_string(), json!(true)));
            Json(reading).into_response()
        }
        Err(message) => (
            StatusCode::UNPROCESSABLE_ENTITY,
            Json(json!({ "ok": false, "error": message })),
        )
            .into_response(),
    }
}

#[derive(serde::Deserialize)]
struct ArchiveEntryRequest {
    path: String,
}

/// Read-only text preview served from the already-indexed search text. Used by
/// the Android in-app viewer for Office binaries (docx/xlsx/pptx): the index
/// already extracted this text during a scan, so the endpoint costs one SQLite
/// read and never touches the original file.
async fn file_text_preview(headers: HeaderMap, AxumPath(file_id): AxumPath<String>) -> Response {
    let device = match authorize(&headers) {
        Ok(id) => id,
        Err(e) => return e.into_response(),
    };
    let Some(file) = index::file_row(&file_id) else {
        return (
            StatusCode::NOT_FOUND,
            Json(json!({ "ok": false, "error": "UNKNOWN_FILE" })),
        )
            .into_response();
    };
    if file.deleted {
        return (
            StatusCode::GONE,
            Json(json!({ "ok": false, "error": "DELETED_ON_HOST" })),
        )
            .into_response();
    }
    if !index::device_can_access(&file.root_id, &device) {
        return ApiError::unavailable(
            "RESOURCE_UNAVAILABLE",
            "Windows paused sharing, or this phone no longer has access",
        )
        .into_response();
    }
    let Some((status, content, structure)) = index::file_text_row(&file_id) else {
        return (
            StatusCode::NOT_FOUND,
            Json(json!({ "ok": false, "error": "PREVIEW_UNAVAILABLE" })),
        )
            .into_response();
    };
    // Cut on a UTF-8 char boundary so the JSON body never carries a partial
    // multi-byte sequence.
    let (text, truncated) = if content.len() > TEXT_PREVIEW_MAX_BYTES {
        let mut end = TEXT_PREVIEW_MAX_BYTES;
        while !content.is_char_boundary(end) {
            end -= 1;
        }
        (content[..end].to_string(), true)
    } else {
        (content, false)
    };
    Json(json!({
        "ok": true,
        "file_id": file.id,
        "rev": file.rev,
        "status": status,
        "truncated": truncated,
        "text": text,
        "structure": structure,
    }))
    .into_response()
}

async fn file_content(
    headers: HeaderMap,
    AxumPath(file_id): AxumPath<String>,
    Query(q): Query<HashMap<String, String>>,
) -> Response {
    let device = match authorize(&headers) {
        Ok(id) => id,
        Err(e) => return e.into_response(),
    };
    let Some(file) = index::file_row(&file_id) else {
        return (
            StatusCode::NOT_FOUND,
            Json(json!({ "ok": false, "error": "UNKNOWN_FILE" })),
        )
            .into_response();
    };
    if file.deleted {
        return (
            StatusCode::GONE,
            Json(json!({ "ok": false, "error": "DELETED_ON_HOST" })),
        )
            .into_response();
    }
    if !index::device_can_access(&file.root_id, &device) {
        return ApiError::unavailable(
            "RESOURCE_UNAVAILABLE",
            "Windows paused sharing, or this phone no longer has access",
        )
        .into_response();
    }
    if let Some(wanted) = q.get("rev").and_then(|r| r.parse::<i64>().ok()) {
        if wanted != file.rev {
            return (
                StatusCode::CONFLICT,
                Json(json!({
                    "ok": false,
                    "error": "BASE_REV_MISMATCH",
                    "current_rev": file.rev,
                    "current_hash": file.content_hash,
                })),
            )
                .into_response();
        }
    }
    let Ok(path) = index::resolve_read_target(&file.root_id, &file.rel_path) else {
        return ApiError::not_allowed("file is outside the approved share").into_response();
    };
    // Check both the indexed size and the on-disk size: the index can be stale
    // between scans, and the read must never allocate an unbounded buffer.
    let disk_size = std::fs::metadata(&path)
        .map(|m| m.len() as i64)
        .unwrap_or(file.size);

    if let Some(range_value) = headers.get("range").and_then(|v| v.to_str().ok()) {
        if disk_size <= 0 {
            return (
                StatusCode::RANGE_NOT_SATISFIABLE,
                Json(json!({ "ok": false, "error": "RANGE_NOT_SATISFIABLE" })),
            )
                .into_response();
        }
        let Some((start, end)) = parse_bytes_range(range_value, disk_size as u64) else {
            return (
                StatusCode::RANGE_NOT_SATISFIABLE,
                Json(json!({ "ok": false, "error": "RANGE_NOT_SATISFIABLE" })),
            )
                .into_response();
        };
        let len = end - start + 1;
        let opened = async {
            let mut input = tokio::fs::File::open(&path).await?;
            use tokio::io::AsyncSeekExt;
            input.seek(std::io::SeekFrom::Start(start)).await?;
            Ok::<_, std::io::Error>(input)
        }
        .await;
        let Ok(input) = opened else {
            return ApiError::internal("read failed").into_response();
        };
        use tokio::io::AsyncReadExt;
        let stream = tokio_util::io::ReaderStream::new(input.take(len));
        let mut response = Response::new(axum::body::Body::from_stream(stream));
        *response.status_mut() = StatusCode::PARTIAL_CONTENT;
        let h = response.headers_mut();
        h.insert("content-type", HeaderValue::from_static("application/octet-stream"));
        h.insert("accept-ranges", HeaderValue::from_static("bytes"));
        h.insert(
            "content-range",
            HeaderValue::from_str(&format!("bytes {start}-{end}/{disk_size}"))
                .unwrap_or(HeaderValue::from_static("bytes */*")),
        );
        h.insert(
            "content-length",
            HeaderValue::from_str(&len.to_string()).unwrap_or(HeaderValue::from_static("0")),
        );
        h.insert(
            "x-file-rev",
            HeaderValue::from_str(&file.rev.to_string()).unwrap_or(HeaderValue::from_static("0")),
        );
        h.insert(
            "x-content-hash",
            HeaderValue::from_str(&file.content_hash).unwrap_or(HeaderValue::from_static("")),
        );
        h.insert(
            "x-content-size",
            HeaderValue::from_str(&disk_size.to_string()).unwrap_or(HeaderValue::from_static("0")),
        );
        return response;
    }

    if file.size > MAX_TRANSFER_BYTES || disk_size > MAX_TRANSFER_BYTES {
        return (
            StatusCode::PAYLOAD_TOO_LARGE,
            Json(json!({
                "ok": false,
                "error": "FILE_TOO_LARGE",
                "detail": format!("files larger than {} MiB must use a ranged resumable download", MAX_TRANSFER_BYTES / (1024 * 1024)),
                "size": disk_size,
                "limit": MAX_TRANSFER_BYTES,
            })),
        )
            .into_response();
    }
    let Ok(bytes) = std::fs::read(&path) else {
        return ApiError::internal("read failed").into_response();
    };
    if bytes.len() as i64 > MAX_TRANSFER_BYTES {
        return (
            StatusCode::PAYLOAD_TOO_LARGE,
            Json(json!({ "ok": false, "error": "FILE_TOO_LARGE" })),
        )
            .into_response();
    }
    let actual = util::blake3_hex(&bytes);
    if actual != file.content_hash {
        return (
            StatusCode::CONFLICT,
            Json(json!({
                "ok": false,
                "error": "EXTERNAL_MODIFIED",
                "current_hash": actual,
                "indexed_hash": file.content_hash,
            })),
        )
            .into_response();
    }

    let sha256 = util::sha256_hex(&bytes);
    let mut response = Response::new(axum::body::Body::from(bytes));
    let h = response.headers_mut();
    h.insert(
        "content-type",
        HeaderValue::from_static("application/octet-stream"),
    );
    h.insert(
        "x-file-rev",
        HeaderValue::from_str(&file.rev.to_string()).unwrap_or(HeaderValue::from_static("0")),
    );
    h.insert(
        "x-content-hash",
        HeaderValue::from_str(&file.content_hash).unwrap_or(HeaderValue::from_static("")),
    );
    h.insert(
        "x-content-sha256",
        HeaderValue::from_str(&sha256).unwrap_or(HeaderValue::from_static("")),
    );
    h.insert(
        "x-content-size",
        HeaderValue::from_str(&file.size.to_string()).unwrap_or(HeaderValue::from_static("0")),
    );
    response
}

async fn file_versions(headers: HeaderMap, AxumPath(file_id): AxumPath<String>) -> Response {
    let device = match authorize(&headers) {
        Ok(id) => id,
        Err(e) => return e.into_response(),
    };
    let Some(file) = index::file_row(&file_id) else {
        return (
            StatusCode::NOT_FOUND,
            Json(json!({ "ok": false, "error": "UNKNOWN_FILE" })),
        )
            .into_response();
    };
    if !index::device_can_access(&file.root_id, &device) {
        return ApiError::unavailable(
            "RESOURCE_UNAVAILABLE",
            "Windows paused sharing, or this phone no longer has access",
        )
        .into_response();
    }
    // Deleted files deliberately remain visible here: version history is the
    // recovery path for a document that vanished from its Windows folder.
    Json(json!({
        "file_id": file_id,
        "versions": versions::list(&file.id),
        "snapshot_max_bytes": index::SNAPSHOT_MAX_BYTES,
    }))
    .into_response()
}

fn version_access(
    headers: &HeaderMap,
    version_id: &str,
) -> Result<(String, crate::index::FileRow), Response> {
    let device = authorize(headers).map_err(|error| error.into_response())?;
    let Some(file_id) = versions::file_id_for(version_id) else {
        return Err((
            StatusCode::NOT_FOUND,
            Json(json!({ "ok": false, "error": "UNKNOWN_VERSION" })),
        )
            .into_response());
    };
    let Some(file) = index::file_row(&file_id) else {
        return Err((
            StatusCode::NOT_FOUND,
            Json(json!({ "ok": false, "error": "UNKNOWN_FILE" })),
        )
            .into_response());
    };
    if !index::device_can_access(&file.root_id, &device) {
        return Err(ApiError::unavailable(
            "RESOURCE_UNAVAILABLE",
            "Windows paused sharing, or this phone no longer has access",
        )
        .into_response());
    }
    Ok((device, file))
}

async fn version_content(headers: HeaderMap, AxumPath(version_id): AxumPath<String>) -> Response {
    if let Err(response) = version_access(&headers, &version_id) {
        return response;
    }
    match versions::read(&version_id) {
        Ok(value) => Json(value).into_response(),
        Err(detail) => (
            StatusCode::UNPROCESSABLE_ENTITY,
            Json(json!({ "ok": false, "error": "VERSION_UNAVAILABLE", "detail": detail })),
        )
            .into_response(),
    }
}

#[derive(Deserialize)]
struct RestoreVersionBody {
    op_id: Option<String>,
}

async fn restore_version(
    headers: HeaderMap,
    AxumPath(version_id): AxumPath<String>,
    Json(body): Json<RestoreVersionBody>,
) -> Response {
    let (device, file) = match version_access(&headers, &version_id) {
        Ok(pair) => pair,
        Err(response) => return response,
    };
    if !index::root_edit_allowed(&file.root_id) {
        return (
            StatusCode::FORBIDDEN,
            Json(json!({
                "ok": false,
                "error": "READ_ONLY",
                "detail": "this resource is shared as View only",
            })),
        )
            .into_response();
    }
    let op_id = body
        .op_id
        .filter(|id| !id.trim().is_empty())
        .unwrap_or_else(|| uuid::Uuid::now_v7().to_string());
    if op_id.chars().count() > 128 || op_id.chars().any(char::is_control) {
        return (
            StatusCode::BAD_REQUEST,
            Json(json!({ "ok": false, "error": "BAD_OP_ID", "detail": "op_id must be at most 128 printable characters" })),
        )
            .into_response();
    }
    match versions::restore(&version_id, &device, op_id) {
        Ok(value) => Json(value).into_response(),
        Err(detail) => (
            StatusCode::UNPROCESSABLE_ENTITY,
            Json(json!({ "ok": false, "error": "RESTORE_FAILED", "detail": detail })),
        )
            .into_response(),
    }
}


// ---------------------------------------------------------------------------
// Resumable binary uploads
// ---------------------------------------------------------------------------

const MAX_UPLOAD_CHUNK_BYTES: usize = 8 * 1024 * 1024;
const MAX_DOWNLOAD_CHUNK_BYTES: u64 = 8 * 1024 * 1024;

static UPLOAD_LOCK: OnceLock<Mutex<()>> = OnceLock::new();

fn upload_lock() -> &'static Mutex<()> {
    UPLOAD_LOCK.get_or_init(|| Mutex::new(()))
}

#[derive(Clone)]
struct UploadRow {
    device_id: String,
    kind: String,
    root_id: String,
    file_id: String,
    base_rev: i64,
    dir_path: String,
    name: String,
    size: i64,
    sha256: String,
    blake3: String,
    received: i64,
    path: String,
    state: String,
}

fn upload_row(conn: &rusqlite::Connection, op_id: &str) -> rusqlite::Result<Option<UploadRow>> {
    use rusqlite::OptionalExtension;
    conn.query_row(
        "SELECT device_id, kind, root_id, file_id, base_rev, dir_path, name, size, sha256, blake3, received, path, state
         FROM uploads WHERE op_id = ?1",
        [op_id],
        |row| {
            Ok(UploadRow {
                device_id: row.get(0)?,
                kind: row.get(1)?,
                root_id: row.get(2)?,
                file_id: row.get(3)?,
                base_rev: row.get(4)?,
                dir_path: row.get(5)?,
                name: row.get(6)?,
                size: row.get(7)?,
                sha256: row.get(8)?,
                blake3: row.get(9)?,
                received: row.get(10)?,
                path: row.get(11)?,
                state: row.get(12)?,
            })
        },
    )
    .optional()
}

fn upload_state_json(op_id: &str, row: &UploadRow) -> serde_json::Value {
    json!({
        "ok": true,
        "op_id": op_id,
        "state": row.state,
        "received": row.received,
        "size": row.size,
    })
}

fn valid_upload_op_id(op_id: &str) -> bool {
    (8..=80).contains(&op_id.len())
        && op_id
            .chars()
            .all(|c| c.is_ascii_alphanumeric() || c == '-' || c == '_')
}

fn normalize_upload_dir(dir: &str) -> String {
    dir.replace('\\', "/").trim_matches('/').to_string()
}

fn upload_write_access_rejection(root_id: &str, device_id: &str, op_id: &str) -> Option<Response> {
    if !index::device_can_access(root_id, device_id) {
        return Some(
            Json(json!({
                "status": "REJECTED", "op_id": op_id,
                "error": "RESOURCE_UNAVAILABLE",
                "detail": "Windows paused sharing, or this phone no longer has access",
            }))
            .into_response(),
        );
    }
    if !index::root_edit_allowed(root_id) {
        return Some(
            Json(json!({
                "status": "REJECTED", "op_id": op_id,
                "error": "READ_ONLY", "detail": "this resource is shared as View only",
            }))
            .into_response(),
        );
    }
    if index::root_is_file(root_id) {
        return Some(
            Json(json!({
                "status": "REJECTED", "op_id": op_id,
                "error": "NOT_A_FOLDER", "detail": "this share is a single file",
            }))
            .into_response(),
        );
    }
    None
}

/// Replacement uploads target an indexed file, including the one file exposed
/// by a single-file share. Folder-creation restrictions do not apply; the
/// current root grant and edit mode do.
fn upload_replace_file(
    file_id: &str,
    device_id: &str,
    op_id: &str,
) -> Result<index::FileRow, Response> {
    let Some(file) = index::file_row(file_id) else {
        return Err(Json(json!({
            "status": "REJECTED", "op_id": op_id,
            "error": "UNKNOWN_FILE",
            "detail": "file is not in the index; rescan the roots",
        }))
        .into_response());
    };
    if !index::device_can_access(&file.root_id, device_id) {
        return Err(Json(json!({
            "status": "REJECTED", "op_id": op_id,
            "error": "RESOURCE_UNAVAILABLE",
            "detail": "Windows paused sharing, or this phone no longer has access",
        }))
        .into_response());
    }
    if !index::root_edit_allowed(&file.root_id) {
        return Err(Json(json!({
            "status": "REJECTED", "op_id": op_id,
            "error": "READ_ONLY", "detail": "this resource is shared as View only",
        }))
        .into_response());
    }
    Ok(file)
}

fn upload_access_rejection(row: &UploadRow, device_id: &str, op_id: &str) -> Option<Response> {
    if row.kind == "replace_content" {
        return upload_replace_file(&row.file_id, device_id, op_id).err();
    }
    upload_write_access_rejection(&row.root_id, device_id, op_id)
}

#[derive(Deserialize)]
struct UploadInitBody {
    op_id: String,
    #[serde(default)]
    kind: Option<String>,
    #[serde(default)]
    root_id: String,
    #[serde(default)]
    file_id: String,
    #[serde(default)]
    base_rev: i64,
    #[serde(default)]
    dir_path: String,
    #[serde(default)]
    name: String,
    size: i64,
    sha256: String,
}

async fn initiate_upload(headers: HeaderMap, Json(body): Json<UploadInitBody>) -> Response {
    let device_id = match authorize(&headers) {
        Ok(id) => id,
        Err(e) => return e.into_response(),
    };
    if !valid_upload_op_id(&body.op_id)
        || body.size < 0
        || body.sha256.len() != 64
        || !body.sha256.chars().all(|c| c.is_ascii_hexdigit())
    {
        return Json(json!({
            "status": "REJECTED", "op_id": body.op_id,
            "error": "INVALID_PAYLOAD",
            "detail": "upload id, size and sha256 are required",
        }))
        .into_response();
    }
    let kind = body.kind.as_deref().unwrap_or("create_file");
    if kind != "create_file" && kind != "replace_content" {
        return Json(json!({
            "status": "REJECTED", "op_id": body.op_id,
            "error": "INVALID_PAYLOAD",
            "detail": "upload kind must be create_file or replace_content",
        }))
        .into_response();
    }
    let mut root_id = body.root_id.clone();
    let mut dir_path = normalize_upload_dir(&body.dir_path);
    let mut name = body.name.clone();
    if kind == "create_file" {
        if let Some(response) = upload_write_access_rejection(&root_id, &device_id, &body.op_id) {
            return response;
        }
        if let Some(detail) = ops::validate_new_name(&name) {
            return Json(json!({
                "status": "REJECTED", "op_id": body.op_id,
                "error": "INVALID_NAME", "detail": detail,
            }))
            .into_response();
        }
        if crate::paths::validate_rel(&dir_path).is_err() {
            return Json(json!({
                "status": "REJECTED", "op_id": body.op_id,
                "error": "PATH_NOT_ALLOWED",
                "detail": "the destination folder must be inside the approved share",
            }))
            .into_response();
        }
    } else {
        if body.file_id.is_empty() || body.base_rev < 0 {
            return Json(json!({
                "status": "REJECTED", "op_id": body.op_id,
                "error": "INVALID_PAYLOAD",
                "detail": "replacement uploads need file_id and base_rev",
            }))
            .into_response();
        }
        let file = match upload_replace_file(&body.file_id, &device_id, &body.op_id) {
            Ok(file) => file,
            Err(response) => return response,
        };
        root_id = file.root_id.clone();
        name = file.name.clone();
        dir_path = std::path::Path::new(&file.rel_path)
            .parent()
            .map(|parent| parent.to_string_lossy().replace('\\', "/"))
            .unwrap_or_default();
    }

    let _guard = upload_lock().lock().unwrap_or_else(|p| p.into_inner());
    let conn = db::db().conn();
    if let Ok(Some(existing)) = upload_row(&conn, &body.op_id) {
        let same = existing.device_id == device_id
            && existing.kind == kind
            && existing.root_id == root_id
            && existing.file_id == body.file_id
            && existing.base_rev == body.base_rev
            && existing.dir_path == dir_path
            && existing.name == name
            && existing.size == body.size
            && existing.sha256.eq_ignore_ascii_case(&body.sha256);
        if !same {
            return Json(json!({
                "status": "REJECTED", "op_id": body.op_id,
                "error": "OP_ID_REUSED",
                "detail": "this upload id was already used for different content or destination",
            }))
            .into_response();
        }
        // Bytes that were fsynced but whose database acknowledgement did not
        // survive are not authoritative. Truncate them so the next append can
        // never duplicate a chunk.
        let path = std::path::PathBuf::from(&existing.path);
        if let Ok(meta) = std::fs::metadata(&path) {
            let len = meta.len() as i64;
            if len > existing.received {
                let _ = std::fs::File::options()
                    .write(true)
                    .open(&path)
                    .and_then(|file| file.set_len(existing.received as u64));
            }
        }
        return Json(upload_state_json(&body.op_id, &existing)).into_response();
    }

    let path = db::uploads_dir().join(format!("{}.bin", body.op_id));
    let created = std::fs::OpenOptions::new()
        .write(true)
        .create_new(true)
        .open(&path);
    if let Err(error) = created {
        return ApiError::internal(format!("the PC could not prepare upload storage: {error}"))
            .into_response();
    }
    let now = db::now_ms();
    let inserted = conn.execute(
        "INSERT INTO uploads (op_id, device_id, kind, root_id, file_id, base_rev, dir_path, name,
                              size, sha256, blake3, received, path, state, created_at, updated_at)
         VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, '', 0, ?11, 'ACTIVE', ?12, ?12)",
        rusqlite::params![
            body.op_id,
            device_id,
            kind,
            root_id,
            if kind == "replace_content" { body.file_id.as_str() } else { "" },
            if kind == "replace_content" { body.base_rev } else { 0 },
            dir_path,
            name,
            body.size,
            body.sha256.to_lowercase(),
            path.to_string_lossy(),
            now
        ],
    );
    match inserted {
        Ok(_) => Json(json!({
            "ok": true,
            "op_id": body.op_id,
            "state": "ACTIVE",
            "received": 0,
            "size": body.size,
        }))
        .into_response(),
        Err(error) => {
            let _ = std::fs::remove_file(&path);
            ApiError::internal(format!("the PC could not record the upload: {error}")).into_response()
        }
    }
}

async fn upload_chunk(
    headers: HeaderMap,
    AxumPath(op_id): AxumPath<String>,
    Query(query): Query<HashMap<String, String>>,
    body: Bytes,
) -> Response {
    let device_id = match authorize(&headers) {
        Ok(id) => id,
        Err(e) => return e.into_response(),
    };
    if body.len() > MAX_UPLOAD_CHUNK_BYTES {
        return (
            StatusCode::PAYLOAD_TOO_LARGE,
            Json(json!({
                "ok": false,
                "error": "CHUNK_TOO_LARGE",
                "detail": "one upload chunk may be at most 8 MiB",
            })),
        )
            .into_response();
    }
    let Some(offset) = query.get("offset").and_then(|v| v.parse::<i64>().ok()) else {
        return Json(json!({
            "ok": false, "error": "INVALID_PAYLOAD", "detail": "offset is required",
        }))
        .into_response();
    };
    if offset < 0 {
        return Json(json!({
            "ok": false, "error": "OFFSET_MISMATCH", "detail": "offset cannot be negative",
        }))
        .into_response();
    }

    let _guard = upload_lock().lock().unwrap_or_else(|p| p.into_inner());
    let conn = db::db().conn();
    let row = match upload_row(&conn, &op_id) {
        Ok(Some(row)) => row,
        _ => {
            return Json(json!({
                "ok": false, "error": "UNKNOWN_UPLOAD", "detail": "the PC has no upload with that id",
            }))
            .into_response()
        }
    };
    if row.device_id != device_id {
        return Json(json!({
            "ok": false, "error": "OP_ID_REUSED", "detail": "this upload belongs to another device",
        }))
        .into_response();
    }
    if row.state != "ACTIVE" {
        return Json(upload_state_json(&op_id, &row)).into_response();
    }
    if let Some(response) = upload_access_rejection(&row, &device_id, &op_id) {
        return response;
    }
    let end = offset.saturating_add(body.len() as i64);
    if end > row.size {
        return Json(json!({
            "ok": false,
            "error": "PAYLOAD_TOO_LONG",
            "detail": "the chunk would exceed the declared upload size",
            "received": row.received,
            "size": row.size,
        }))
        .into_response();
    }

    let path = std::path::PathBuf::from(&row.path);
    let actual_len = std::fs::metadata(&path).map(|m| m.len() as i64).unwrap_or(0);
    if actual_len > row.received {
        // The bytes reached disk but the SQLite acknowledgement did not. They
        // were never confirmed to the phone, so they are truncated before any
        // new append; confirmed bytes are never removed.
        if let Err(error) = std::fs::File::options()
            .write(true)
            .open(&path)
            .and_then(|file| file.set_len(row.received as u64))
        {
            return ApiError::internal(format!("the PC could not repair upload staging: {error}"))
                .into_response();
        }
    } else if actual_len < row.received {
        return ApiError::internal("the PC's staged upload is shorter than its recorded progress")
            .into_response();
    }

    if end <= row.received {
        // A retry of bytes the host already acknowledged. Do not append them twice.
        return Json(upload_state_json(&op_id, &row)).into_response();
    }
    if offset != row.received {
        return (
            StatusCode::CONFLICT,
            Json(json!({
                "ok": false,
                "error": "OFFSET_MISMATCH",
                "detail": "the next chunk must continue from the PC's confirmed byte count",
                "received": row.received,
                "size": row.size,
            })),
        )
            .into_response();
    }

    let write_result = std::fs::OpenOptions::new()
        .append(true)
        .open(&path)
        .and_then(|mut file| {
            use std::io::Write;
            file.write_all(&body)?;
            file.sync_data()
        });
    if let Err(error) = write_result {
        let (code, detail) = ops::classify_write_error(&anyhow::Error::new(error));
        return Json(json!({
            "status": "REJECTED",
            "op_id": op_id,
            "error": code,
            "detail": detail,
            "received": row.received,
            "size": row.size,
        }))
        .into_response();
    }
    if let Err(error) = conn.execute(
        "UPDATE uploads SET received = ?1, updated_at = ?2 WHERE op_id = ?3",
        rusqlite::params![end, db::now_ms(), op_id],
    ) {
        return ApiError::internal(format!("the PC could not confirm an upload chunk: {error}"))
            .into_response();
    }
    let updated = UploadRow {
        received: end,
        ..row
    };
    Json(upload_state_json(&op_id, &updated)).into_response()
}

/// Explicitly abandon bytes that have not yet become a file. Completion in
/// progress is never cancelled: at that point the operation ledger may already
/// be the only proof of a create, and hiding it would risk unaccounted data.
async fn cancel_upload(
    headers: HeaderMap,
    AxumPath(op_id): AxumPath<String>,
) -> Response {
    let device_id = match authorize(&headers) {
        Ok(id) => id,
        Err(e) => return e.into_response(),
    };
    let _guard = upload_lock().lock().unwrap_or_else(|p| p.into_inner());
    let conn = db::db().conn();
    let row = match upload_row(&conn, &op_id) {
        Ok(Some(row)) => row,
        _ => return Json(json!({ "ok": true, "cancelled": true })).into_response(),
    };
    if row.device_id != device_id {
        return Json(json!({
            "ok": false, "error": "OP_ID_REUSED", "detail": "this upload belongs to another device",
        }))
        .into_response();
    }
    if row.state != "ACTIVE" && row.state != "REJECTED" {
        return (
            StatusCode::CONFLICT,
            Json(json!({
                "ok": false,
                "error": "UPLOAD_NOT_CANCELLABLE",
                "detail": "this upload is already completing or completed",
            })),
        )
            .into_response();
    }
    let _ = std::fs::remove_file(&row.path);
    if let Err(error) = conn.execute("DELETE FROM uploads WHERE op_id = ?1", [&op_id]) {
        return ApiError::internal(format!("the PC could not cancel the upload: {error}")).into_response();
    }
    Json(json!({ "ok": true, "cancelled": true })).into_response()
}

async fn complete_upload(
    headers: HeaderMap,
    AxumPath(op_id): AxumPath<String>,
) -> Response {
    let device_id = match authorize(&headers) {
        Ok(id) => id,
        Err(e) => return e.into_response(),
    };
    let _guard = upload_lock().lock().unwrap_or_else(|p| p.into_inner());
    let conn = db::db().conn();
    let row = match upload_row(&conn, &op_id) {
        Ok(Some(row)) => row,
        _ => {
            return Json(json!({
                "status": "REJECTED", "op_id": op_id,
                "error": "UNKNOWN_UPLOAD", "detail": "the PC has no upload with that id",
            }))
            .into_response()
        }
    };
    if row.device_id != device_id {
        return Json(json!({
            "status": "REJECTED", "op_id": op_id,
            "error": "OP_ID_REUSED", "detail": "this upload belongs to another device",
        }))
        .into_response();
    }
    if let Some(response) = upload_access_rejection(&row, &device_id, &op_id) {
        return response;
    }
    if row.state != "ACTIVE" && row.state != "COMPLETING" && row.state != "COMPLETED" {
        return Json(json!({
            "status": "REJECTED", "op_id": op_id,
            "error": "UPLOAD_REJECTED", "detail": "this upload was already refused",
        }))
        .into_response();
    }
    if row.received != row.size {
        return (
            StatusCode::CONFLICT,
            Json(json!({
                "ok": false,
                "error": "UPLOAD_INCOMPLETE",
                "detail": "the PC has not received every byte yet",
                "received": row.received,
                "size": row.size,
            })),
        )
            .into_response();
    }
    // Completion is marked only after the create op is applied, but the client
    // can still lose the response. On retry the staged bytes may already be
    // gone; the durable op ledger, not the staging file, is the proof now.
    if row.state == "COMPLETED" {
        drop(conn);
        return match ops::query(&op_id) {
            Ok(value) => Json(value).into_response(),
            Err(error) => {
                crate::diag_eprintln!("[server] completed upload query failed: {error:#}");
                ApiError::internal("the PC could not read that upload's operation").into_response()
            }
        };
    }

    let path = std::path::PathBuf::from(&row.path);
    let actual_len = std::fs::metadata(&path).map(|m| m.len() as i64).unwrap_or(-1);
    if actual_len != row.size {
        return ApiError::internal("the PC's staged upload length does not match its record")
            .into_response();
    }
    let sha = match util::sha256_file(&path) {
        Ok(value) => value,
        Err(error) => {
            return ApiError::internal(format!("the PC could not verify the upload: {error}"))
                .into_response()
        }
    };
    if !sha.eq_ignore_ascii_case(&row.sha256) {
        let _ = conn.execute(
            "UPDATE uploads SET state = 'REJECTED', updated_at = ?1 WHERE op_id = ?2",
            rusqlite::params![db::now_ms(), op_id],
        );
        let _ = std::fs::remove_file(&path);
        return Json(json!({
            "status": "REJECTED", "op_id": op_id,
            "error": "HASH_MISMATCH",
            "detail": "the received file did not match the phone's integrity hash",
        }))
        .into_response();
    }
    let blake = if row.blake3.is_empty() {
        match util::blake3_file(&path) {
            Ok(value) => value,
            Err(error) => {
                return ApiError::internal(format!("the PC could not hash the upload: {error}"))
                    .into_response()
            }
        }
    } else {
        row.blake3.clone()
    };
    if let Err(error) = conn.execute(
        "UPDATE uploads SET state = 'COMPLETING', blake3 = ?1, updated_at = ?2 WHERE op_id = ?3",
        rusqlite::params![blake, db::now_ms(), op_id],
    ) {
        return ApiError::internal(format!("the PC could not record upload completion: {error}"))
            .into_response();
    }

    // `ops` owns its own database locking. Holding this guard across the call
    // would turn completion into a self-deadlock.
    drop(conn);
    let completed = if row.kind == "replace_content" {
        match ops::apply(ops::ApplyOp {
            op_id: op_id.clone(),
            device_id: device_id.clone(),
            file_id: row.file_id.clone(),
            base_rev: row.base_rev,
            content: Vec::new(),
            content_hash: blake,
            content_file: Some(path.clone()),
        }) {
            Ok(outcome) => match serde_json::to_value(outcome) {
                Ok(value) => value,
                Err(error) => {
                    crate::diag_eprintln!("[server] upload replace outcome could not serialize: {error:#}");
                    return ApiError::internal("the PC could not report the completed replacement").into_response();
                }
            },
            Err(error) => {
                crate::diag_eprintln!("[server] completing replacement upload failed: {error:#}");
                return ApiError::internal("the PC could not replace the uploaded file").into_response();
            }
        }
    } else {
        match ops::create(ops::CreateOp {
            op_id: op_id.clone(),
            device_id: device_id.clone(),
            kind: "create_file".into(),
            root_id: row.root_id.clone(),
            dir_path: row.dir_path.clone(),
            name: row.name.clone(),
            content: Vec::new(),
            content_hash: blake,
            content_file: Some(path.clone()),
        }) {
            Ok(value) => value,
            Err(error) => {
                crate::diag_eprintln!("[server] completing upload failed: {error:#}");
                return ApiError::internal("the PC could not create the uploaded file").into_response();
            }
        }
    };
    let conn = db::db().conn();
    let status = completed
        .get("status")
        .or_else(|| completed.get("result"))
        .and_then(|v| v.as_str())
        .unwrap_or("");
    if status == "APPLIED" {
        let _ = conn.execute(
            "UPDATE uploads SET state = 'COMPLETED', updated_at = ?1 WHERE op_id = ?2",
            rusqlite::params![db::now_ms(), op_id],
        );
        let _ = std::fs::remove_file(&path);
    } else if matches!(status, "REJECTED" | "CONFLICT" | "UNKNOWN_RECOVERY") {
        let _ = conn.execute(
            "UPDATE uploads SET state = 'REJECTED', updated_at = ?1 WHERE op_id = ?2",
            rusqlite::params![db::now_ms(), op_id],
        );
        let _ = std::fs::remove_file(&path);
    }
    Json(completed).into_response()
}

#[derive(Deserialize)]
struct OpPushBody {
    op_id: String,
    #[serde(default)]
    file_id: String,
    #[serde(default)]
    base_rev: i64,
    // Entry operations (rename/move/delete/copy) carry paths rather than a
    // content payload, so the field is optional at the protocol boundary.
    #[serde(default)]
    content_b64: String,
    #[serde(default)]
    content_hash: Option<String>,
    /// Frozen end-to-end hash of the phone's staged binary payload. Unlike a
    /// hash computed from the transported bytes, this can prove the payload did
    /// not change on the phone after import was queued.
    #[serde(default)]
    payload_sha256: Option<String>,
    #[serde(default)]
    kind: String,
    #[serde(default)]
    root_id: Option<String>,
    #[serde(default)]
    dir_path: Option<String>,
    #[serde(default)]
    name: Option<String>,
    /// Rename, move and delete name the item by its path inside the share.
    #[serde(default)]
    rel_path: Option<String>,
    #[serde(default)]
    dest_dir: Option<String>,
}

async fn push_op(headers: HeaderMap, Json(body): Json<OpPushBody>) -> Response {
    let device_id = match authorize(&headers) {
        Ok(id) => id,
        Err(e) => return e.into_response(),
    };
    let kind = if body.kind.is_empty() {
        "replace_content"
    } else {
        body.kind.as_str()
    };

    // Renaming, moving and deleting also name the item by path. They are
    // authorized against the share, and never against a path the phone sends
    // outside it.
    if matches!(kind, "rename" | "move" | "delete" | "copy") {
        let root_id = body.root_id.clone().unwrap_or_default();
        let rel_path = body.rel_path.clone().unwrap_or_default();
        if root_id.is_empty() || rel_path.is_empty() {
            return Json(json!({
                "status": "REJECTED", "op_id": body.op_id,
                "error": "INVALID_PAYLOAD", "detail": "root_id and rel_path are required",
            }))
            .into_response();
        }
        if !index::device_can_access(&root_id, &device_id) {
            return Json(json!({
                "status": "REJECTED", "op_id": body.op_id,
                "error": "RESOURCE_UNAVAILABLE",
                "detail": "Windows paused sharing, or this phone no longer has access",
            }))
            .into_response();
        }
        if !index::root_edit_allowed(&root_id) {
            return Json(json!({
                "status": "REJECTED", "op_id": body.op_id,
                "error": "READ_ONLY", "detail": "this resource is shared as View only",
            }))
            .into_response();
        }
        return match ops::change_entry(ops::EntryOp {
            op_id: body.op_id,
            device_id,
            kind: kind.to_string(),
            root_id,
            rel_path,
            new_name: body.name.unwrap_or_default(),
            dest_dir: body.dest_dir.unwrap_or_default(),
        }) {
            Ok(value) => Json(value).into_response(),
            Err(e) => {
                crate::diag_eprintln!("[server] entry change failed: {e:#}");
                Json(json!({
                    "status": "REJECTED",
                    "error": "INTERNAL",
                    "detail": "the PC could not change this item",
                }))
                .into_response()
            }
        };
    }

    // Creation names a destination instead of an indexed file id, so it is
    // authorized against the root before the payload is decoded.
    if kind == "create_file" || kind == "create_folder" {
        let root_id = body.root_id.clone().unwrap_or_default();
        if root_id.is_empty() {
            return Json(json!({
                "status": "REJECTED", "op_id": body.op_id,
                "error": "INVALID_PAYLOAD", "detail": "root_id is required to create",
            }))
            .into_response();
        }
        if !index::device_can_access(&root_id, &device_id) {
            return Json(json!({
                "status": "REJECTED", "op_id": body.op_id,
                "error": "RESOURCE_UNAVAILABLE",
                "detail": "Windows paused sharing, or this phone no longer has access",
            }))
            .into_response();
        }
        if !index::root_edit_allowed(&root_id) {
            return Json(json!({
                "status": "REJECTED", "op_id": body.op_id,
                "error": "READ_ONLY", "detail": "this resource is shared as View only",
            }))
            .into_response();
        }
        if index::root_is_file(&root_id) {
            return Json(json!({
                "status": "REJECTED", "op_id": body.op_id,
                "error": "NOT_A_FOLDER", "detail": "this share is a single file",
            }))
            .into_response();
        }
        let content =
            match base64::engine::general_purpose::STANDARD.decode(body.content_b64.as_bytes()) {
                Ok(bytes) => bytes,
                Err(_) => {
                    return Json(json!({
                        "status": "REJECTED", "op_id": body.op_id,
                        "error": "INVALID_PAYLOAD", "detail": "content_b64 is not valid base64",
                    }))
                    .into_response()
                }
            };
        let computed_hash = util::blake3_hex(&content);
        if let Some(declared) = body.content_hash.as_deref() {
            if !declared.is_empty() && !declared.eq_ignore_ascii_case(&computed_hash) {
                return Json(json!({
                    "status": "REJECTED", "op_id": body.op_id,
                    "error": "HASH_MISMATCH", "detail": "declared content_hash does not match payload",
                }))
                .into_response();
            }
        }
        if let Some(declared) = body.payload_sha256.as_deref() {
            if !declared.is_empty() && !declared.eq_ignore_ascii_case(&util::sha256_hex(&content)) {
                return Json(json!({
                    "status": "REJECTED", "op_id": body.op_id,
                    "error": "PAYLOAD_CHANGED",
                    "detail": "the phone's saved copy changed before it reached the PC; nothing was written",
                }))
                .into_response();
            }
        }
        return match ops::create(ops::CreateOp {
            op_id: body.op_id,
            device_id,
            kind: kind.to_string(),
            root_id,
            dir_path: body.dir_path.unwrap_or_default(),
            name: body.name.unwrap_or_default(),
            content,
            content_hash: computed_hash,
            content_file: None,
        }) {
            Ok(value) => Json(value).into_response(),
            Err(e) => {
                crate::diag_eprintln!("[server] create failed: {e:#}");
                Json(json!({
                    "status": "REJECTED",
                    "error": "INTERNAL",
                    "detail": "the PC could not create this item",
                }))
                .into_response()
            }
        };
    }

    // View-only and paused resources refuse writes before any bytes are
    // decoded, so a cached phone listing can never upgrade its own access.
    let file = index::file_row(&body.file_id);
    match file.as_ref() {
        Some(file) => {
            if !index::device_can_access(&file.root_id, &device_id) {
                return Json(json!({
                    "status": "REJECTED",
                    "op_id": body.op_id,
                    "error": "RESOURCE_UNAVAILABLE",
                    "detail": "Windows paused sharing, or this phone no longer has access",
                }))
                .into_response();
            }
            if !index::root_edit_allowed(&file.root_id) {
                return Json(json!({
                    "status": "REJECTED",
                    "op_id": body.op_id,
                    "error": "READ_ONLY",
                    "detail": "this resource is shared as View only",
                }))
                .into_response();
            }
        }
        None => {
            return Json(json!({
                "status": "REJECTED",
                "op_id": body.op_id,
                "error": "UNKNOWN_FILE",
                "detail": "file is not in the index on the host",
            }))
            .into_response();
        }
    }
    if kind != "replace_content" {
        return Json(json!({
            "status": "REJECTED",
            "op_id": body.op_id,
            "error": "UNSUPPORTED_OP",
            "detail": "unknown operation kind",
        }))
        .into_response();
    }
    let content =
        match base64::engine::general_purpose::STANDARD.decode(body.content_b64.as_bytes()) {
            Ok(bytes) => bytes,
            Err(_) => {
                return Json(json!({
                    "status": "REJECTED",
                    "op_id": body.op_id,
                    "error": "INVALID_PAYLOAD",
                    "detail": "content_b64 is not valid base64",
                }))
                .into_response()
            }
        };
    // The host derives the content hash from the bytes it received; a declared
    // hash is only used to detect corruption in transit.
    let computed_hash = util::blake3_hex(&content);
    if let Some(declared) = body.content_hash.as_deref() {
        if !declared.is_empty() && !declared.eq_ignore_ascii_case(&computed_hash) {
            return Json(json!({
                "status": "REJECTED",
                "op_id": body.op_id,
                "error": "HASH_MISMATCH",
                "detail": "declared content_hash does not match payload",
            }))
            .into_response();
        }
    }
    // Replacement uses the same end-to-end staged-payload proof as creation.
    // A phone that froze bytes before queueing must not have a same-length
    // corrupted staging file silently become the PC original.
    if let Some(declared) = body.payload_sha256.as_deref() {
        if !declared.is_empty() && !declared.eq_ignore_ascii_case(&util::sha256_hex(&content)) {
            return Json(json!({
                "status": "REJECTED",
                "op_id": body.op_id,
                "error": "PAYLOAD_CHANGED",
                "detail": "the phone's saved copy changed before it reached the PC; nothing was written",
            }))
            .into_response();
        }
    }
    match ops::apply(ops::ApplyOp {
        op_id: body.op_id,
        device_id,
        file_id: body.file_id,
        base_rev: body.base_rev,
        content,
        content_hash: computed_hash,
        content_file: None,
    }) {
        Ok(outcome) => Json(outcome).into_response(),
        Err(e) => {
            crate::diag_eprintln!("[server] apply failed: {e:#}");
            Json(json!({
                "status": "REJECTED",
                "error": "INTERNAL",
                "detail": "the PC could not save this edit",
            }))
            .into_response()
        }
    }
}

#[derive(Deserialize)]
struct OpQueryBody {
    op_id: String,
}

async fn query_op(headers: HeaderMap, Json(body): Json<OpQueryBody>) -> Response {
    let device = match authorize(&headers) {
        Ok(id) => id,
        Err(e) => return e.into_response(),
    };
    match ops::query_for_device(&body.op_id, &device) {
        Ok(value) => Json(value).into_response(),
        Err(e) => {
            crate::diag_eprintln!("[server] op query failed: {e:#}");
            ApiError::internal("the PC could not read that operation").into_response()
        }
    }
}

async fn conflicts(headers: HeaderMap) -> Response {
    let device = match authorize(&headers) {
        Ok(id) => id,
        Err(e) => return e.into_response(),
    };
    Json(crate::recovery::list_conflicts_for_device(&device)).into_response()
}

#[cfg(test)]
mod pq_tests {
    use std::sync::Arc;

    use rustls::client::danger::{HandshakeSignatureValid, ServerCertVerified, ServerCertVerifier};
    use rustls::pki_types::{CertificateDer, ServerName, UnixTime};

    /// Pins the property the `prefer-post-quantum` Cargo feature exists for: the
    /// hybrid group is first in the provider's preference order, so a client
    /// that offers it negotiates it. Without the feature the group is still
    /// available but classical X25519 wins, which is the state this test was
    /// written to prevent from returning unnoticed.
    #[test]
    fn post_quantum_group_is_preferred() {
        let provider = rustls::crypto::aws_lc_rs::default_provider();
        let first = provider.kx_groups.first().expect("a key exchange group");
        assert_eq!(
            first.name(),
            rustls::crypto::aws_lc_rs::kx_group::X25519MLKEM768.name(),
            "the host must prefer X25519MLKEM768 over a classical-only group"
        );
    }

    /// The host's TLS configuration, built the way `start()` builds it, minus
    /// the identity that lives in the database.
    fn server_config() -> Arc<rustls::ServerConfig> {
        let key = rcgen::KeyPair::generate().expect("a key");
        let params = rcgen::CertificateParams::new(vec!["localhost".to_string()])
            .expect("certificate parameters");
        let cert = params.self_signed(&key).expect("a certificate");
        let certs = vec![CertificateDer::from(cert.der().to_vec())];
        let key = rustls::pki_types::PrivateKeyDer::Pkcs8(
            rustls::pki_types::PrivatePkcs8KeyDer::from(key.serialize_der()),
        );
        Arc::new(
            rustls::ServerConfig::builder_with_protocol_versions(&[
                &rustls::version::TLS13,
                &rustls::version::TLS12,
            ])
            .with_no_client_auth()
            .with_single_cert(certs, key)
            .expect("a server configuration"),
        )
    }

    /// The test client trusts whatever it is shown: this is a test of key
    /// exchange, not of certificate validation, which is covered by the
    /// pinned-trust tests on the phone side.
    #[derive(Debug)]
    struct TrustAnything;

    impl ServerCertVerifier for TrustAnything {
        fn verify_server_cert(
            &self,
            _end_entity: &CertificateDer<'_>,
            _intermediates: &[CertificateDer<'_>],
            _server_name: &ServerName<'_>,
            _ocsp_response: &[u8],
            _now: UnixTime,
        ) -> Result<ServerCertVerified, rustls::Error> {
            Ok(ServerCertVerified::assertion())
        }

        fn verify_tls12_signature(
            &self,
            _message: &[u8],
            _cert: &CertificateDer<'_>,
            _dss: &rustls::DigitallySignedStruct,
        ) -> Result<HandshakeSignatureValid, rustls::Error> {
            Ok(HandshakeSignatureValid::assertion())
        }

        fn verify_tls13_signature(
            &self,
            _message: &[u8],
            _cert: &CertificateDer<'_>,
            _dss: &rustls::DigitallySignedStruct,
        ) -> Result<HandshakeSignatureValid, rustls::Error> {
            Ok(HandshakeSignatureValid::assertion())
        }

        fn supported_verify_schemes(&self) -> Vec<rustls::SignatureScheme> {
            rustls::crypto::aws_lc_rs::default_provider()
                .signature_verification_algorithms
                .supported_schemes()
        }
    }

    fn client_config(
        provider: rustls::crypto::CryptoProvider,
    ) -> Arc<rustls::ClientConfig> {
        Arc::new(
            rustls::ClientConfig::builder_with_provider(Arc::new(provider))
                .with_protocol_versions(&[&rustls::version::TLS13])
                .expect("a protocol version")
                .dangerous()
                .with_custom_certificate_verifier(Arc::new(TrustAnything))
                .with_no_client_auth(),
        )
    }

    /// Moves bytes between the two connections until the handshake settles.
    fn handshake(
        client: &mut rustls::ClientConnection,
        server: &mut rustls::ServerConnection,
    ) {
        for _ in 0..20 {
            let mut to_server = Vec::new();
            client.write_tls(&mut to_server).expect("client write");
            if !to_server.is_empty() {
                let mut buf: &[u8] = &to_server;
                server.read_tls(&mut buf).expect("server read");
                server.process_new_packets().expect("server packets");
            }
            let mut to_client = Vec::new();
            server.write_tls(&mut to_client).expect("server write");
            if !to_client.is_empty() {
                let mut buf: &[u8] = &to_client;
                client.read_tls(&mut buf).expect("client read");
                client.process_new_packets().expect("client packets");
            }
            if !client.is_handshaking() && !server.is_handshaking() {
                return;
            }
        }
        panic!("the handshake did not complete");
    }

    fn group_of(conn: &rustls::ServerConnection) -> String {
        conn.negotiated_key_exchange_group()
            .expect("a negotiated group")
            .name()
            .as_str()
            .unwrap_or("unnamed")
            .to_string()
    }

    /// The claim this product makes about post-quantum protection is about the
    /// group that is *actually negotiated*, not about a preference list. Here a
    /// client that offers the hybrid group must get it.
    #[test]
    fn hybrid_group_is_negotiated_when_offered() {
        let provider = rustls::crypto::aws_lc_rs::default_provider();
        let mut client = rustls::ClientConnection::new(
            client_config(provider),
            ServerName::try_from("localhost").unwrap(),
        )
        .expect("a client connection");
        let server_cfg = server_config();
        let mut server = rustls::ServerConnection::new(server_cfg).expect("a server connection");
        handshake(&mut client, &mut server);
        assert_eq!(group_of(&server), "X25519MLKEM768");
        assert_eq!(group_of(&server), group_of_client(&client));
    }

    fn group_of_client(conn: &rustls::ClientConnection) -> String {
        conn.negotiated_key_exchange_group()
            .expect("a negotiated group")
            .name()
            .as_str()
            .unwrap_or("unnamed")
            .to_string()
    }

    /// A phone whose Conscrypt predates ML-KEM offers only classical groups.
    /// That must still connect: there is no flag day, and no silent attempt to
    /// pretend the connection is post-quantum when it is not.
    #[test]
    fn a_classical_only_client_still_connects() {
        let mut provider = rustls::crypto::aws_lc_rs::default_provider();
        provider.kx_groups = vec![rustls::crypto::aws_lc_rs::kx_group::X25519];
        let mut client = rustls::ClientConnection::new(
            client_config(provider),
            ServerName::try_from("localhost").unwrap(),
        )
        .expect("a client connection");
        let server_cfg = server_config();
        let mut server = rustls::ServerConnection::new(server_cfg).expect("a server connection");
        handshake(&mut client, &mut server);
        assert_ne!(group_of(&server), "X25519MLKEM768");
        assert_eq!(group_of(&server), "X25519");
    }
}
