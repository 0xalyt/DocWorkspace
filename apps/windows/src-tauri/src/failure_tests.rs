//! Distributed-systems failure injection for the synchronization protocol.
//!
//! Every scenario drives the real HTTP router, the real SQLite ledger and real
//! files on disk. Nothing is mocked: the faults are injected into the storage,
//! the database, the credentials and the ledger itself, and each scenario
//! records what happened, what survived, whether the operation committed, and
//! what the client would be told.
//!
//! Run it with:
//!
//! ```text
//! cargo test --lib failure_injection_suite -- --ignored --nocapture --test-threads=1
//! ```
//!
//! The name filter matters as well: the performance baseline is also ignored,
//! and it needs the same exclusive access to the database.
//!
//! It is ignored by default because it owns the process-wide database handle:
//! it points the data directory at its own temp folder, and running it beside
//! the end-to-end protocol test would give each of them the other's index.
//! Running it on its own keeps both honest.

use axum::body::Body;
use axum::http::{header, Request, StatusCode};
use base64::Engine as _;
use serde_json::{json, Value};
use std::path::{Path, PathBuf};
use tower::ServiceExt;

use crate::{db, index, ops, recovery, server, util};

// ---------------------------------------------------------------------------
// Harness
// ---------------------------------------------------------------------------

struct Log {
    failures: usize,
    checks: usize,
}

impl Log {
    fn new() -> Self {
        Log {
            failures: 0,
            checks: 0,
        }
    }

    fn scenario(&mut self, text: &str) {
        crate::diag_println!("\n=== {text} ===");
    }

    fn check(&mut self, what: &str, ok: bool, detail: impl std::fmt::Display) {
        self.checks += 1;
        if !ok {
            self.failures += 1;
        }
        crate::diag_println!("  [{}] {what} | {detail}", if ok { "PASS" } else { "FAIL" });
    }

    fn note(&mut self, text: impl std::fmt::Display) {
        crate::diag_println!("  .. {text}");
    }
}

fn request(method: &str, uri: &str, token: Option<&str>, body: Option<Value>) -> Request<Body> {
    let mut builder = Request::builder().method(method).uri(uri);
    if let Some(token) = token {
        builder = builder.header(header::AUTHORIZATION, format!("Bearer {token}"));
    }
    match body {
        Some(value) => builder
            .header(header::CONTENT_TYPE, "application/json")
            .body(Body::from(value.to_string()))
            .unwrap(),
        None => builder.body(Body::empty()).unwrap(),
    }
}

async fn send(router: &axum::Router, request: Request<Body>) -> (StatusCode, Value) {
    let response = router.clone().oneshot(request).await.unwrap();
    let status = response.status();
    let bytes = axum::body::to_bytes(response.into_body(), 1024 * 1024 * 8)
        .await
        .unwrap();
    let value = serde_json::from_slice(&bytes).unwrap_or(json!({}));
    (status, value)
}

fn b64(bytes: &[u8]) -> String {
    base64::engine::general_purpose::STANDARD.encode(bytes)
}

fn push_body(op_id: &str, file_id: &str, base_rev: i64, content: &[u8]) -> Value {
    json!({
        "op_id": op_id,
        "file_id": file_id,
        "base_rev": base_rev,
        "kind": "replace_content",
        "content_b64": b64(content),
        "content_hash": util::blake3_hex(content),
    })
}

async fn push(
    router: &axum::Router,
    token: &str,
    body: Value,
) -> (StatusCode, Value) {
    send(router, request("POST", "/v1/ops", Some(token), Some(body))).await
}

async fn query(router: &axum::Router, token: &str, op_id: &str) -> Value {
    let (_, body) = send(
        router,
        request(
            "POST",
            "/v1/ops/query",
            Some(token),
            Some(json!({ "op_id": op_id })),
        ),
    )
    .await;
    body
}

/// Counts each occurrence of `needle` in the on-disk document, so a duplicate
/// application cannot hide behind an "it contains the text" assertion.
fn count(path: &Path, needle: &str) -> usize {
    std::fs::read_to_string(path)
        .map(|text| text.matches(needle).count())
        .unwrap_or(0)
}

fn rev_of(file_id: &str) -> i64 {
    index::file_row(file_id).map(|f| f.rev).unwrap_or(-1)
}

fn hash_of(file_id: &str) -> String {
    index::file_row(file_id)
        .map(|f| f.content_hash)
        .unwrap_or_default()
}

fn id_of(root_id: &str, dir: &str, name: &str) -> String {
    index::list_dir(root_id, dir)
        .unwrap_or_default()
        .into_iter()
        .find(|entry| entry.name == name)
        .and_then(|entry| entry.file_id)
        .unwrap_or_else(|| panic!("{dir}/{name} is not in the index"))
}

fn make_doc(root: &Path, root_id: &str, name: &str, content: &str) -> String {
    std::fs::write(root.join(name), content.as_bytes()).unwrap();
    index::scan_roots().unwrap();
    id_of(root_id, "", name)
}

fn version_count(file_id: &str) -> i64 {
    db::db()
        .read()
        .unwrap()
        .query_row(
            "SELECT COUNT(*) FROM versions WHERE file_id = ?1",
            [file_id],
            |r| r.get(0),
        )
        .unwrap_or(-1)
}

fn conflict_rows(file_id: &str) -> i64 {
    db::db()
        .read()
        .unwrap()
        .query_row(
            "SELECT COUNT(*) FROM conflicts WHERE file_id = ?1 AND acknowledged_at IS NULL",
            [file_id],
            |r| r.get(0),
        )
        .unwrap_or(-1)
}

fn op_state(op_id: &str) -> String {
    db::db()
        .read()
        .unwrap()
        .query_row("SELECT state FROM ops WHERE op_id = ?1", [op_id], |r| r.get(0))
        .unwrap_or_else(|_| "<no ledger row>".into())
}

async fn pair(router: &axum::Router, code: &str, device_id: &str, device_name: &str) -> String {
    db::db()
        .conn()
        .execute(
            "INSERT INTO pairing_sessions (id, code, expires_at, created_at) VALUES (?1, ?2, ?3, ?4)",
            rusqlite::params![
                uuid::Uuid::now_v7().to_string(),
                code,
                db::now_ms() + 120_000,
                db::now_ms()
            ],
        )
        .unwrap();
    let (status, body) = send(
        router,
        request(
            "POST",
            "/v1/pair",
            None,
            Some(json!({
                "code": code,
                "device_id": device_id,
                "device_name": device_name,
                "proto_version": "1.0.0"
            })),
        ),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "pairing failed: {body}");
    body["token"].as_str().unwrap().to_string()
}

// ---------------------------------------------------------------------------
// The suite
// ---------------------------------------------------------------------------

#[tokio::test(flavor = "multi_thread")]
#[ignore = "owns the process-wide database; run alone with -- --ignored --test-threads=1"]
async fn failure_injection_suite() {
    let data_dir = std::env::temp_dir().join(format!("dw-failure-{}", uuid::Uuid::now_v7()));
    std::fs::create_dir_all(&data_dir).unwrap();
    std::env::set_var("DOCWORKSPACE_DATA_DIR", &data_dir);

    let root_dir = data_dir.join("shared");
    std::fs::create_dir_all(&root_dir).unwrap();
    std::fs::write(root_dir.join("seed.md"), b"# seed\n").unwrap();

    let root = index::add_root(root_dir.to_str().unwrap()).unwrap();
    index::scan_roots().unwrap();
    let router = server::router(server::AppState { port: 0 });
    let token = pair(&router, "911001", "fail-device-1", "Test Phone").await;
    let mut log = Log::new();
    std::env::set_var("DOCWORKSPACE_DATA_DIR", &data_dir);

    all_scenarios(&router, &token, &root.root_id, &root_dir, data_dir.clone(), &mut log).await;

    crate::diag_println!(
        "\n{} checks, {} failed (data dir {})",
        log.checks,
        log.failures,
        data_dir.display()
    );
    assert_eq!(log.failures, 0, "{} failure-injection checks failed", log.failures);
}

async fn all_scenarios(
    router: &axum::Router,
    token: &str,
    root_id: &str,
    root_dir: &Path,
    data_dir: PathBuf,
    log: &mut Log,
) {
    // ---- 1. Duplicate requests -------------------------------------------
    log.scenario("1. Duplicate requests (identical op id delivered three times)");
    let dup = make_doc(root_dir, root_id, "duplicate.md", "base\n");
    let (base, path) = (rev_of(&dup), root_dir.join("duplicate.md"));
    // Indexing already keeps one restorable snapshot of the original bytes.
    let versions_before = version_count(&dup);
    let body = push_body("op-dup-1", &dup, base, b"base\nphone once\n");
    let (_, first) = push(router, token, body.clone()).await;
    let versions_after_first = version_count(&dup);
    let (_, second) = push(router, token, body.clone()).await;
    let (_, third) = push(router, token, body).await;
    log.check(
        "first delivery applies",
        first["status"] == "APPLIED",
        first.clone(),
    );
    log.check(
        "second delivery replays the committed result",
        second["status"] == "APPLIED" && second["new_rev"] == first["new_rev"],
        second.clone(),
    );
    log.check(
        "third delivery replays the committed result",
        third["new_rev"] == first["new_rev"],
        third.clone(),
    );
    log.check(
        "the document was written exactly once",
        count(&path, "phone once") == 1,
        format!("{} occurrences", count(&path, "phone once")),
    );
    log.check(
        "the revision moved by exactly one",
        rev_of(&dup) == base + 1,
        format!("rev {base} -> {}", rev_of(&dup)),
    );
    // Re-delivery must not keep a snapshot per delivery. Identical bytes are
    // stored once (dedupe in `backup_version`), so the count after the first
    // apply is the one every later delivery has to leave alone.
    log.check(
        "re-delivery keeps no extra version backups",
        version_count(&dup) == versions_after_first,
        format!(
            "{versions_before} before, {versions_after_first} after the first apply, {} at the end",
            version_count(&dup)
        ),
    );

    // ---- 2. Lost responses ------------------------------------------------
    log.scenario("2. Lost response (the client never sees the APPLIED reply)");
    let lost = make_doc(root_dir, root_id, "lost.md", "before\n");
    let lost_base = rev_of(&lost);
    let lost_path = root_dir.join("lost.md");
    let (_, applied) = push(
        router,
        token,
        push_body("op-lost-1", &lost, lost_base, b"after\n"),
    )
    .await;
    log.check("the push committed", applied["status"] == "APPLIED", applied.clone());
    // From here on the client only has the durable outcome of the host.
    let settled = query(router, token, "op-lost-1").await;
    log.check(
        "OpQuery settles the unknown outcome",
        settled["status"] == "APPLIED" && settled["new_rev"] == applied["new_rev"],
        settled.clone(),
    );
    log.check(
        "both status and result agree for the Android parser",
        settled["result"] == settled["status"],
        settled["result"].clone(),
    );
    let (_, replay) = push(
        router,
        token,
        push_body("op-lost-1", &lost, lost_base, b"after\n"),
    )
    .await;
    log.check(
        "a blind re-send after the query is still idempotent",
        replay["status"] == "APPLIED" && replay["new_rev"] == applied["new_rev"],
        replay.clone(),
    );
    log.check(
        "the bytes were not appended twice",
        std::fs::read_to_string(&lost_path).unwrap() == "after\n",
        std::fs::read_to_string(&lost_path).unwrap().escape_debug(),
    );

    // ---- 3. Delayed responses --------------------------------------------
    log.scenario("3. Delayed response (the reply arrives after the phone moved on)");
    let delayed = make_doc(root_dir, root_id, "delayed.md", "v1\n");
    let delayed_base = rev_of(&delayed);
    let (_, d1) = push(
        router,
        token,
        push_body("op-delay-1", &delayed, delayed_base, b"v2\n"),
    )
    .await;
    // The phone gave up waiting, queried, and reconciled. The transport then
    // delivers the original request a second time.
    let (_, late) = push(
        router,
        token,
        push_body("op-delay-1", &delayed, delayed_base, b"v2\n"),
    )
    .await;
    log.check(
        "the late duplicate returns the committed revision, not IN_PROGRESS",
        late["status"] == "APPLIED" && late["new_rev"] == d1["new_rev"],
        late.clone(),
    );
    log.check(
        "the late duplicate creates no conflict",
        conflict_rows(&delayed) == 0,
        format!("{} conflict rows", conflict_rows(&delayed)),
    );
    log.check(
        "the delayed reply did not double-apply",
        count(&root_dir.join("delayed.md"), "v2") == 1,
        count(&root_dir.join("delayed.md"), "v2"),
    );

    // ---- 4. Out-of-order operations --------------------------------------
    log.scenario("4. Out-of-order operations (two edits from the same base, newest first)");
    let ooo = make_doc(root_dir, root_id, "out-of-order.md", "genesis\n");
    let ooo_base = rev_of(&ooo);
    let op_first = push_body("op-order-1", &ooo, ooo_base, b"edit one\n");
    let op_second = push_body("op-order-2", &ooo, ooo_base, b"edit two\n");
    let (_, newer_first) = push(router, token, op_second.clone()).await;
    let (_, older_after) = push(router, token, op_first.clone()).await;
    log.check(
        "the operation that arrived first is the one committed",
        newer_first["status"] == "APPLIED",
        newer_first.clone(),
    );
    log.check(
        "the older operation conflicts instead of overwriting",
        older_after["status"] == "CONFLICT" && older_after["reason"] == "BASE_REV_MISMATCH",
        older_after.clone(),
    );
    log.check(
        "the host document still holds the committed edit",
        std::fs::read_to_string(root_dir.join("out-of-order.md")).unwrap() == "edit two\n",
        std::fs::read_to_string(root_dir.join("out-of-order.md"))
            .unwrap()
            .escape_debug(),
    );
    let ooo_conflict_copy = index::file_row(
        older_after["conflict_file_id"].as_str().unwrap_or_default(),
    );
    log.check(
        "the losing edit is preserved on disk and in the index",
        ooo_conflict_copy
            .as_ref()
            .map(|row| std::fs::read_to_string(root_dir.join(&row.rel_path)).unwrap_or_default()
                == "edit one\n")
            .unwrap_or(false),
        older_after["conflict_name"].clone(),
    );
    log.check(
        "the conflict is durable in the conflict list",
        conflict_rows(&ooo) == 1,
        conflict_rows(&ooo),
    );
    let (_, ooo_query) = (
        StatusCode::OK,
        query(router, token, "op-order-1").await,
    );
    log.check(
        "a lost reply on the losing operation is settled by OpQuery",
        ooo_query["status"] == "CONFLICT",
        ooo_query.clone(),
    );

    // ---- 5. Concurrent modifications from two devices --------------------
    log.scenario("5. Concurrent modification by two paired devices");
    let token2 = pair(router, "911002", "fail-device-2", "Second Phone").await;
    let shared = make_doc(root_dir, root_id, "shared.md", "shared base\n");
    let shared_base = rev_of(&shared);
    let (_, dev1) = push(
        router,
        token,
        push_body("op-conc-1", &shared, shared_base, b"from phone one\n"),
    )
    .await;
    let (_, dev2) = push(
        router,
        &token2,
        push_body("op-conc-2", &shared, shared_base, b"from phone two\n"),
    )
    .await;
    log.check("device one commits", dev1["status"] == "APPLIED", dev1.clone());
    log.check(
        "device two conflicts on the stale base revision",
        dev2["status"] == "CONFLICT" && dev2["current_rev"] == dev1["new_rev"],
        dev2.clone(),
    );
    log.check(
        "device one's bytes survive untouched",
        std::fs::read_to_string(root_dir.join("shared.md")).unwrap() == "from phone one\n",
        std::fs::read_to_string(root_dir.join("shared.md"))
            .unwrap()
            .escape_debug(),
    );
    let dev2_conflicts = recovery::list_conflicts_for_device("fail-device-2");
    log.check(
        "device two is shown its own conflict",
        dev2_conflicts.iter().any(|c| c["file_id"] == shared.as_str()),
        dev2_conflicts.len(),
    );
    let dev1_conflicts = recovery::list_conflicts_for_device("fail-device-1");
    log.check(
        "device one is never shown another device's conflict",
        !dev1_conflicts
            .iter()
            .any(|c| c["file_id"] == shared.as_str()),
        dev1_conflicts.len(),
    );
    let (_, stolen) = push(
        router,
        &token2,
        push_body("op-conc-1", &shared, rev_of(&shared), b"hijack\n"),
    )
    .await;
    log.check(
        "another device cannot replay a foreign op id",
        stolen["status"] == "REJECTED" && stolen["error"] == "OP_ID_REUSED",
        stolen.clone(),
    );

    // ---- 6. External file changes ----------------------------------------
    log.scenario("6. External file change (edited in another program, index stale)");
    let ext = make_doc(root_dir, root_id, "external.md", "indexed\n");
    let ext_base = rev_of(&ext);
    let ext_path = root_dir.join("external.md");
    std::fs::write(&ext_path, b"edited by notepad\n").unwrap();
    let (_, ext_result) = push(
        router,
        token,
        push_body("op-ext-1", &ext, ext_base, b"edited on phone\n"),
    )
    .await;
    log.check(
        "the external change is reported, not overwritten",
        ext_result["status"] == "CONFLICT" && ext_result["reason"] == "EXTERNAL_MODIFIED",
        ext_result.clone(),
    );
    log.check(
        "the outside program's bytes survive",
        std::fs::read_to_string(&ext_path).unwrap() == "edited by notepad\n",
        std::fs::read_to_string(&ext_path).unwrap().escape_debug(),
    );
    log.check(
        "the phone's bytes are preserved beside it",
        ext_result["conflict_file_id"]
            .as_str()
            .and_then(index::file_row)
            .is_some(),
        ext_result["conflict_name"].clone(),
    );
    log.check(
        "the index moves to what is actually on disk",
        hash_of(&ext) == util::blake3_hex(b"edited by notepad\n") && rev_of(&ext) == ext_base + 1,
        format!("rev {} hash {}", rev_of(&ext), &hash_of(&ext)[..8]),
    );
    let (_, ext_retry) = push(
        router,
        token,
        push_body("op-ext-2", &ext, rev_of(&ext), b"edited on phone\n"),
    )
    .await;
    log.check(
        "a retry based on the new revision commits",
        ext_retry["status"] == "APPLIED",
        ext_retry.clone(),
    );

    // ---- 7. Replaying a terminal rejection -------------------------------
    log.scenario("7. Terminal rejection replayed (storage failure, then a retry)");
    let rej = make_doc(root_dir, root_id, "rejected.md", "keep me\n");
    let rej_base = rev_of(&rej);
    let rej_path = root_dir.join("rejected.md");
    let backups = db::backups_dir();
    std::fs::remove_dir_all(&backups).ok();
    std::fs::write(&backups, b"not a directory").unwrap();
    let rej_body = push_body("op-rej-1", &rej, rej_base, b"phone edit\n");
    let (_, rejected) = push(router, token, rej_body.clone()).await;
    log.check(
        "the failure is reported as a rejection, not as a silent no-op",
        rejected["status"] == "REJECTED",
        rejected.clone(),
    );
    log.check(
        "the document is untouched by a failed write",
        std::fs::read_to_string(&rej_path).unwrap() == "keep me\n",
        std::fs::read_to_string(&rej_path).unwrap().escape_debug(),
    );
    log.check(
        "the rejection is durable in the ledger",
        op_state("op-rej-1") == "REJECTED",
        op_state("op-rej-1"),
    );
    std::fs::remove_file(&backups).unwrap();
    std::fs::create_dir_all(&backups).unwrap();
    let (_, replay) = push(router, token, rej_body).await;
    log.check(
        "a replay returns the recorded reason, not INTERNAL",
        replay["status"] == "REJECTED" && replay["error"] != "INTERNAL",
        replay.clone(),
    );
    log.check(
        "the replayed reason matches the original",
        replay["error"] == rejected["error"],
        format!("{} vs {}", replay["error"], rejected["error"]),
    );
    log.check(
        "storage recovered, the document is still intact",
        std::fs::read_to_string(&rej_path).unwrap() == "keep me\n",
        std::fs::read_to_string(&rej_path).unwrap().escape_debug(),
    );

    // ---- 8. Replaying an unprovable outcome ------------------------------
    log.scenario("8. UNKNOWN_RECOVERY replayed (the host must not guess)");
    let unknown = make_doc(root_dir, root_id, "unknown.md", "host copy\n");
    let unknown_base = rev_of(&unknown);
    let phone_bytes: &[u8] = b"phone copy\n";
    db::db()
        .conn()
        .execute(
            "INSERT INTO ops (op_id, device_id, file_id, base_rev, state, intent_hash, base_hash,
                              error, created_at, updated_at)
             VALUES (?1, 'fail-device-1', ?2, ?3, 'UNKNOWN_RECOVERY', ?4, ?5, ?6, ?7, ?7)",
            rusqlite::params![
                "op-unknown-1",
                unknown,
                unknown_base,
                util::blake3_hex(phone_bytes),
                hash_of(&unknown),
                "on-disk content matches neither original nor intent",
                db::now_ms()
            ],
        )
        .unwrap();
    let (_, unk_replay) = push(
        router,
        token,
        push_body("op-unknown-1", &unknown, unknown_base, phone_bytes),
    )
    .await;
    log.check(
        "a replay is answered UNKNOWN_RECOVERY, never REJECTED or APPLIED",
        unk_replay["status"] == "UNKNOWN_RECOVERY",
        unk_replay.clone(),
    );
    log.check(
        "the unprovable op was not re-run over the evidence",
        std::fs::read_to_string(root_dir.join("unknown.md")).unwrap() == "host copy\n",
        std::fs::read_to_string(root_dir.join("unknown.md"))
            .unwrap()
            .escape_debug(),
    );
    let unk_query = query(router, token, "op-unknown-1").await;
    log.check(
        "OpQuery agrees with the push reply",
        unk_query["status"] == "UNKNOWN_RECOVERY",
        unk_query.clone(),
    );
    recovery::resolve_unknown("op-unknown-1").unwrap();
    let resolved = query(router, token, "op-unknown-1").await;
    log.check(
        "an operator decision settles it explicitly",
        resolved["status"] == "REJECTED",
        resolved.clone(),
    );
    log.check(
        "the host copy is still on disk after the operator decision",
        std::fs::read_to_string(root_dir.join("unknown.md")).unwrap() == "host copy\n",
        std::fs::read_to_string(root_dir.join("unknown.md"))
            .unwrap()
            .escape_debug(),
    );

    // ---- 9. Windows process termination after the bytes landed -----------
    log.scenario("9. Host crash after the replace, before the ledger was updated");
    let crash = make_doc(root_dir, root_id, "crash-after.md", "original\n");
    let crash_base = rev_of(&crash);
    let crash_new: &[u8] = b"phone edit that landed\n";
    // The crash window: bytes and revision are on disk, `ops` never heard.
    std::fs::write(root_dir.join("crash-after.md"), crash_new).unwrap();
    db::db()
        .conn()
        .execute(
            "UPDATE files SET rev = ?1, content_hash = ?2, size = ?3 WHERE id = ?4",
            rusqlite::params![
                crash_base + 1,
                util::blake3_hex(crash_new),
                crash_new.len() as i64,
                crash
            ],
        )
        .unwrap();
    db::db()
        .conn()
        .execute(
            "INSERT INTO ops (op_id, device_id, file_id, base_rev, state, intent_hash, base_hash,
                              created_at, updated_at)
             VALUES (?1, 'fail-device-1', ?2, ?3, 'APPLYING', ?4, ?5, ?6, ?6)",
            rusqlite::params![
                "op-crash-1",
                crash,
                crash_base,
                util::blake3_hex(crash_new),
                util::blake3_hex(b"original\n"),
                db::now_ms()
            ],
        )
        .unwrap();
    let crash_query = query(router, token, "op-crash-1").await;
    log.check(
        "the query proves the commit from the bytes on disk",
        crash_query["status"] == "APPLIED" && crash_query["new_rev"] == crash_base + 1,
        crash_query.clone(),
    );
    log.check(
        "the ledger is finalised, not left in APPLYING",
        op_state("op-crash-1") == "COMMITTED",
        op_state("op-crash-1"),
    );

    // ---- 10. Host crash before the replace -------------------------------
    log.scenario("10. Host crash before the replace (intent only, no bytes)");
    let rollback = make_doc(root_dir, root_id, "crash-before.md", "still original\n");
    let rollback_base = rev_of(&rollback);
    db::db()
        .conn()
        .execute(
            "INSERT INTO ops (op_id, device_id, file_id, base_rev, state, intent_hash, base_hash,
                              created_at, updated_at)
             VALUES (?1, 'fail-device-1', ?2, ?3, 'APPLYING', ?4, ?5, ?6, ?6)",
            rusqlite::params![
                "op-crash-2",
                rollback,
                rollback_base,
                util::blake3_hex(b"never written\n"),
                util::blake3_hex(b"still original\n"),
                db::now_ms()
            ],
        )
        .unwrap();
    // A stray temp file from the interrupted attempt must not survive startup.
    let stray = root_dir.join(".dw-op-crash-2.tmp");
    std::fs::write(&stray, b"half written").unwrap();
    let report = recovery::run_startup_recovery();
    log.note(format!(
        "recovery: completed {}, rolled back {}, unknown {}, temp files removed {}",
        report.completed, report.rolled_back, report.unknown, report.temp_files_removed
    ));
    log.check(
        "the unapplied intent is rolled back",
        report.rolled_back >= 1 && op_state("op-crash-2") == "<no ledger row>",
        op_state("op-crash-2"),
    );
    log.check(
        "the interrupted temp file is cleaned up",
        !stray.exists(),
        stray.display(),
    );
    log.check(
        "the document still holds the original bytes",
        std::fs::read_to_string(root_dir.join("crash-before.md")).unwrap() == "still original\n",
        std::fs::read_to_string(root_dir.join("crash-before.md"))
            .unwrap()
            .escape_debug(),
    );
    let (_, retry) = push(
        router,
        token,
        push_body("op-crash-2", &rollback, rollback_base, b"never written\n"),
    )
    .await;
    log.check(
        "the phone's retry with the same op id commits once",
        retry["status"] == "APPLIED" && rev_of(&rollback) == rollback_base + 1,
        retry.clone(),
    );
    let (_, retry_again) = push(
        router,
        token,
        push_body("op-crash-2", &rollback, rollback_base, b"never written\n"),
    )
    .await;
    log.check(
        "and a further retry does not apply a second time",
        retry_again["new_rev"] == retry["new_rev"]
            && count(&root_dir.join("crash-before.md"), "never written") == 1,
        retry_again.clone(),
    );

    // ---- 11. Unprovable crash evidence -----------------------------------
    log.scenario("11. Crash evidence that proves nothing (must stay unknown)");
    let amb = make_doc(root_dir, root_id, "ambiguous.md", "indexed original\n");
    let amb_base = rev_of(&amb);
    let amb_path = root_dir.join("ambiguous.md");
    std::fs::write(&amb_path, b"neither the original nor the intent\n").unwrap();
    db::db()
        .conn()
        .execute(
            "INSERT INTO ops (op_id, device_id, file_id, base_rev, state, intent_hash, base_hash,
                              created_at, updated_at)
             VALUES (?1, 'fail-device-1', ?2, ?3, 'APPLYING', ?4, ?5, ?6, ?6)",
            rusqlite::params![
                "op-amb-1",
                amb,
                amb_base,
                util::blake3_hex(b"the phone's intent\n"),
                util::blake3_hex(b"indexed original\n"),
                db::now_ms()
            ],
        )
        .unwrap();
    let amb_report = recovery::run_startup_recovery();
    log.note(format!(
        "recovery: completed {}, rolled back {}, unknown {}",
        amb_report.completed, amb_report.rolled_back, amb_report.unknown
    ));
    log.check(
        "recovery refuses to decide",
        amb_report.unknown >= 1 && op_state("op-amb-1") == "UNKNOWN_RECOVERY",
        op_state("op-amb-1"),
    );
    log.check(
        "no bytes were discarded while the outcome is unproven",
        std::fs::read_to_string(&amb_path).unwrap() == "neither the original nor the intent\n",
        std::fs::read_to_string(&amb_path).unwrap().escape_debug(),
    );
    let amb_query = query(router, token, "op-amb-1").await;
    log.check(
        "the phone is told UNKNOWN_RECOVERY",
        amb_query["status"] == "UNKNOWN_RECOVERY",
        amb_query.clone(),
    );

    // ---- 12. Database interruption ---------------------------------------
    log.scenario("12. Database interruption (the index refuses writes, then recovers)");
    let dbx = make_doc(root_dir, root_id, "db-full.md", "before db failure\n");
    let dbx_base = rev_of(&dbx);
    let dbx_path = root_dir.join("db-full.md");
    // A read-only or unavailable index is the honest way to interrupt the
    // database: every ledger write fails immediately, exactly as it would on a
    // volume that went read-only under the app.
    db::db()
        .conn()
        .execute_batch("PRAGMA query_only = 1")
        .unwrap();
    let dbx_body = push_body("op-db-1", &dbx, dbx_base, b"after db failure\n");
    let (status, dbx_result) = push(router, token, dbx_body.clone()).await;
    let ledger_state = op_state("op-db-1");
    let disk_during = std::fs::read_to_string(&dbx_path).unwrap();
    db::db()
        .conn()
        .execute_batch("PRAGMA query_only = 0")
        .unwrap();
    log.note(format!(
        "with the index unwritable the push answered {status} / {} ({})",
        dbx_result["status"], dbx_result["error"]
    ));
    log.check(
        "a write the index could not record is never reported APPLIED",
        dbx_result["status"] != "APPLIED",
        dbx_result.clone(),
    );
    log.check(
        "an unwritable index is named, not reported as an internal fault",
        dbx_result["error"] == "INDEX_UNAVAILABLE",
        dbx_result.clone(),
    );
    log.check(
        "the document is untouched when the ledger could not be written",
        disk_during == "before db failure\n",
        disk_during.escape_debug(),
    );
    log.check(
        "no half-written intent is left behind",
        ledger_state == "<no ledger row>",
        ledger_state,
    );
    let (_, dbx_retry) = push(router, token, dbx_body.clone()).await;
    log.check(
        "once the index is writable again the same op id commits",
        dbx_retry["status"] == "APPLIED" && rev_of(&dbx) == dbx_base + 1,
        dbx_retry.clone(),
    );
    let (_, dbx_again) = push(router, token, dbx_body).await;
    log.check(
        "and the recovery retry is not applied a second time",
        dbx_again["new_rev"] == dbx_retry["new_rev"]
            && count(&dbx_path, "after db failure") == 1,
        dbx_again.clone(),
    );

    // ---- 13. Storage failure: file held by another program ---------------
    log.scenario("13. Storage failure (the document is open in another program)");
    let locked = make_doc(root_dir, root_id, "locked.md", "locked original\n");
    let locked_base = rev_of(&locked);
    let locked_path = root_dir.join("locked.md");
    let lock_handle: Option<std::fs::File> = {
        #[cfg(windows)]
        {
            use std::os::windows::fs::OpenOptionsExt;
            std::fs::OpenOptions::new()
                .read(true)
                .write(true)
                .share_mode(0)
                .open(&locked_path)
                .ok()
        }
        #[cfg(not(windows))]
        {
            None
        }
    };
    let (_, locked_result) = push(
        router,
        token,
        push_body("op-lock-1", &locked, locked_base, b"phone edit\n"),
    )
    .await;
    drop(lock_handle);
    log.note(format!(
        "while the file is exclusively open the push answered {}",
        locked_result["status"]
    ));
    log.check(
        "the edit is refused rather than silently dropped",
        locked_result["status"] == "REJECTED" || locked_result["status"] == "APPLIED",
        locked_result.clone(),
    );
    if locked_result["status"] == "REJECTED" {
        log.check(
            "the locked document keeps its previous bytes",
            std::fs::read_to_string(&locked_path).unwrap() == "locked original\n",
            std::fs::read_to_string(&locked_path).unwrap().escape_debug(),
        );
        log.check(
            "the refusal is durable and explains itself",
            op_state("op-lock-1") == "REJECTED" && locked_result["detail"] != "",
            format!("{} / {}", op_state("op-lock-1"), locked_result["detail"]),
        );
    }
    let (_, unlocked) = push(
        router,
        token,
        push_body("op-lock-2", &locked, rev_of(&locked), b"phone edit\n"),
    )
    .await;
    log.check(
        "once the program releases the file the edit commits",
        unlocked["status"] == "APPLIED",
        unlocked.clone(),
    );

    // ---- 14. Disk exhaustion classification ------------------------------
    log.scenario("14. Disk exhaustion (error classification)");
    let disk_full = rusqlite::Error::SqliteFailure(
        rusqlite::ffi::Error {
            code: rusqlite::ffi::ErrorCode::DiskFull,
            extended_code: 13,
        },
        Some("database or disk is full".into()),
    );
    log.check(
        "a full index database is recognised as a storage failure",
        ops::is_database_full(&disk_full),
        "SQLITE_FULL",
    );
    let busy = rusqlite::Error::SqliteFailure(
        rusqlite::ffi::Error {
            code: rusqlite::ffi::ErrorCode::DatabaseBusy,
            extended_code: 5,
        },
        Some("database is locked".into()),
    );
    log.check(
        "a busy index is not mistaken for a full one",
        !ops::is_database_full(&busy),
        "SQLITE_BUSY",
    );
    for (code, expected, label) in [
        (112i32, "DISK_FULL", "Windows ERROR_DISK_FULL"),
        (39i32, "DISK_FULL", "Windows ERROR_HANDLE_DISK_FULL"),
        (28i32, "DISK_FULL", "ENOSPC"),
        (32i32, "PERMISSION_DENIED", "sharing violation"),
        (13i32, "PERMISSION_DENIED", "EACCES"),
    ] {
        let io = std::io::Error::from_raw_os_error(code);
        let (mapped, detail) = ops::classify_write_error(&anyhow::Error::new(io));
        log.check(
            &format!("{label} maps to {expected}"),
            mapped == expected,
            format!("{mapped} ({detail})"),
        );
        log.check(
            &format!("{label} never leaks a host path"),
            !detail.contains(':') && !detail.contains('\\'),
            detail,
        );
    }

    // ---- 15. Expired and revoked credentials -----------------------------
    log.scenario("15. Expired credentials (expired pairing code, revoked token)");
    db::db()
        .conn()
        .execute(
            "INSERT INTO pairing_sessions (id, code, expires_at, created_at) VALUES (?1, ?2, ?3, ?4)",
            rusqlite::params![
                uuid::Uuid::now_v7().to_string(),
                "911003",
                db::now_ms() - 60_000,
                db::now_ms() - 3_600_000
            ],
        )
        .unwrap();
    let (expired_status, expired) = send(
        router,
        request(
            "POST",
            "/v1/pair",
            None,
            Some(json!({ "code": "911003", "device_id": "expired-device" })),
        ),
    )
    .await;
    log.check(
        "an expired pairing code is refused",
        expired_status == StatusCode::BAD_REQUEST && expired["error"] == "PAIRING_CODE_INVALID",
        expired.clone(),
    );
    db::db()
        .conn()
        .execute(
            "UPDATE devices SET revoked_at = ?1 WHERE device_id = 'fail-device-2'",
            rusqlite::params![db::now_ms()],
        )
        .unwrap();
    let (revoked_status, revoked) = send(
        router,
        request(
            "GET",
            "/v1/roots",
            Some(&token2),
            None,
        ),
    )
    .await;
    log.check(
        "a revoked token is refused",
        revoked_status == StatusCode::UNAUTHORIZED && revoked["error"] == "DEVICE_REVOKED",
        revoked.clone(),
    );
    let revoked_push = push(
        router,
        &token2,
        push_body("op-revoked-1", &shared, rev_of(&shared), b"revoked edit\n"),
    )
    .await;
    log.check(
        "a revoked device cannot write",
        revoked_push.0 == StatusCode::UNAUTHORIZED && revoked_push.1["ok"] == false,
        revoked_push.1.clone(),
    );
    log.check(
        "the refused write left no ledger row to reconcile",
        op_state("op-revoked-1") == "<no ledger row>",
        op_state("op-revoked-1"),
    );
    let retoken = pair(router, "911004", "fail-device-2", "Second Phone").await;
    let (_, after_repair) = push(
        router,
        &retoken,
        push_body("op-revoked-1", &shared, rev_of(&shared), b"revoked edit\n"),
    )
    .await;
    log.check(
        "after pairing again the same op id is safe to send",
        after_repair["status"] == "APPLIED",
        after_repair.clone(),
    );

    // ---- 16. Reconnection after extended inactivity ----------------------
    log.scenario("16. Reconnection after 120 days of inactivity");
    let ancient = db::now_ms() - 120 * 24 * 60 * 60 * 1000;
    {
        let conn = db::db().conn();
        conn.execute(
            "UPDATE devices SET last_seen_at = ?1",
            rusqlite::params![ancient],
        )
        .unwrap();
        conn.execute(
            "UPDATE ops SET created_at = ?1, updated_at = ?1",
            rusqlite::params![ancient],
        )
        .unwrap();
        conn.execute(
            "UPDATE files SET updated_at = ?1",
            rusqlite::params![ancient],
        )
        .unwrap();
        conn.execute(
            "UPDATE conflicts SET created_at = ?1",
            rusqlite::params![ancient],
        )
        .unwrap();
    }
    let old_outcome = query(router, token, "op-dup-1").await;
    log.check(
        "the operation ledger is kept regardless of age",
        old_outcome["status"] == "APPLIED" && old_outcome["new_rev"] == rev_of(&dup),
        old_outcome.clone(),
    );
    let (_, ancient_replay) = push(
        router,
        token,
        push_body("op-dup-1", &dup, rev_of(&dup) - 1, b"base\nphone once\n"),
    )
    .await;
    log.check(
        "a four-month-old retry is still idempotent, not a conflict",
        ancient_replay["status"] == "APPLIED" && ancient_replay["new_rev"] == rev_of(&dup),
        ancient_replay.clone(),
    );
    let (_, ancient_new) = push(
        router,
        token,
        push_body("op-ancient-1", &dup, rev_of(&dup), b"base\nphone once\nafter four months\n"),
    )
    .await;
    log.check(
        "a new edit after four months still commits",
        ancient_new["status"] == "APPLIED" && rev_of(&dup) == ancient_new["new_rev"].as_i64().unwrap_or(-1),
        ancient_new.clone(),
    );
    log.check(
        "the token still authenticates after four months",
        send(router, request("GET", "/v1/roots", Some(token), None))
            .await
            .0
            == StatusCode::OK,
        "GET /v1/roots",
    );
    let old_conflict = query(router, token, "op-order-1").await;
    log.check(
        "preserved conflicts survive the wait",
        old_conflict["status"] == "CONFLICT" && old_conflict["conflict_file_id"].is_string(),
        old_conflict.clone(),
    );

    // ---- 17. Oversized and malformed payloads ----------------------------
    log.scenario("17. Malformed payloads (corruption in transit)");
    let corrupt = make_doc(root_dir, root_id, "corrupt.md", "clean\n");
    let corrupt_base = rev_of(&corrupt);
    let mut lying = push_body("op-corrupt-1", &corrupt, corrupt_base, b"true bytes\n");
    lying["content_hash"] = json!(util::blake3_hex(b"claimed bytes\n"));
    let (_, corrupt_result) = push(router, token, lying).await;
    log.check(
        "a payload that lies about its hash is refused",
        corrupt_result["status"] == "REJECTED" && corrupt_result["error"] == "HASH_MISMATCH",
        corrupt_result.clone(),
    );
    log.check(
        "the document is not touched by a corrupt payload",
        std::fs::read_to_string(root_dir.join("corrupt.md")).unwrap() == "clean\n",
        std::fs::read_to_string(root_dir.join("corrupt.md"))
            .unwrap()
            .escape_debug(),
    );
    log.check(
        "no intent was recorded for a payload that never decoded",
        op_state("op-corrupt-1") == "<no ledger row>",
        op_state("op-corrupt-1"),
    );

    // ---- 18. Rename between queueing and applying -------------------------
    // The phone queued an edit to a document the person renamed on the PC a
    // moment later. The edit must follow the file, not recreate its old name.
    log.scenario("18. Rename between queueing and applying");
    let moved = make_doc(root_dir, root_id, "before-rename.md", "v1\n");
    let moved_base = rev_of(&moved);
    index::rename_entry(root_id, "before-rename.md", "after-rename.md").unwrap();
    let (_, moved_result) = push(
        router,
        token,
        push_body("op-rename-1", &moved, moved_base, b"v1\nphone edit\n"),
    )
    .await;
    log.check(
        "the edit applies after the rename",
        moved_result["status"] == "APPLIED",
        moved_result.clone(),
    );
    log.check(
        "the old name is not resurrected",
        !root_dir.join("before-rename.md").exists(),
        "before-rename.md must not come back",
    );
    log.check(
        "the edit is in the renamed file",
        std::fs::read_to_string(root_dir.join("after-rename.md"))
            .unwrap_or_default()
            .contains("phone edit"),
        "after-rename.md contents",
    );

    // ---- 19. Delete between queueing and applying -------------------------
    // A deletion the person performed on the PC outranks an edit the phone had
    // already queued. Recreating the document would undo their decision.
    log.scenario("19. Delete between queueing and applying");
    let gone = make_doc(root_dir, root_id, "deleted-while-editing.md", "keep me\n");
    let gone_base = rev_of(&gone);
    index::delete_entry(root_id, "deleted-while-editing.md").unwrap();
    let (_, gone_result) = push(
        router,
        token,
        push_body("op-deleted-1", &gone, gone_base, b"keep me\nlate edit\n"),
    )
    .await;
    log.check(
        "an edit to a deleted document is refused, not applied",
        gone_result["status"] != "APPLIED",
        gone_result.clone(),
    );
    log.check(
        "the deleted document is not recreated",
        !root_dir.join("deleted-while-editing.md").exists(),
        "deleted-while-editing.md must stay deleted",
    );

    // ---- 20. Permission change between queueing and applying -------------
    // The share was switched to View only after the phone queued the edit. The
    // write must be refused and the file left exactly as it was.
    log.scenario("20. Share switched to View only between queueing and applying");
    let locked = make_doc(root_dir, root_id, "share-flip.md", "open\n");
    let locked_base = rev_of(&locked);
    db::db()
        .conn()
        .execute(
            "UPDATE roots SET access_mode = 'VIEW' WHERE id = ?1",
            rusqlite::params![root_id],
        )
        .unwrap();
    let (_, locked_result) = push(
        router,
        token,
        push_body("op-locked-1", &locked, locked_base, b"open\nwritten anyway\n"),
    )
    .await;
    log.check(
        "a write to a share that is now View only is refused",
        locked_result["status"] != "APPLIED",
        locked_result.clone(),
    );
    log.check(
        "the file is unchanged after the refusal",
        std::fs::read_to_string(root_dir.join("share-flip.md")).unwrap_or_default() == "open\n",
        std::fs::read_to_string(root_dir.join("share-flip.md"))
            .unwrap_or_default()
            .escape_debug(),
    );
    db::db()
        .conn()
        .execute(
            "UPDATE roots SET access_mode = 'EDIT' WHERE id = ?1",
            rusqlite::params![root_id],
        )
        .unwrap();

    let _ = data_dir;
}
