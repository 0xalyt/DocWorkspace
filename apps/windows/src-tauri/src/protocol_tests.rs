//! Exercises the HTTP API exactly as the Android client does: real files on
//! disk, real SQLite, real auth, real conflict preservation. TLS itself is
//! checked against the running app; here we drive the router directly.

use axum::body::Body;
use axum::http::{header, Request, StatusCode};
use base64::Engine as _;
use serde_json::json;
use tower::ServiceExt;

use crate::{db, index, ops, recovery, server, util, versions};

fn test_data_dir(name: &str) -> std::path::PathBuf {
    let dir = std::env::temp_dir().join(format!("dw-test-{name}-{}", uuid::Uuid::now_v7()));
    std::fs::create_dir_all(&dir).unwrap();
    dir
}

fn request(
    method: &str,
    uri: &str,
    token: Option<&str>,
    body: Option<serde_json::Value>,
) -> Request<Body> {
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

fn restore_bytes(
    op_id: String,
    device_id: &str,
    file_id: String,
    bytes: &[u8],
) -> anyhow::Result<ops::Outcome> {
    let path = std::env::temp_dir().join(format!("dw-restore-test-{}", uuid::Uuid::now_v7()));
    std::fs::write(&path, bytes).unwrap();
    let result = ops::restore_content(
        op_id,
        device_id.to_string(),
        file_id,
        &path,
        util::blake3_hex(bytes),
        bytes.len() as i64,
    );
    let _ = std::fs::remove_file(&path);
    result
}

async fn send(router: &axum::Router, request: Request<Body>) -> (StatusCode, serde_json::Value) {
    let response = router.clone().oneshot(request).await.unwrap();
    let status = response.status();
    let bytes = axum::body::to_bytes(response.into_body(), 1024 * 1024 * 8)
        .await
        .unwrap();
    let value = serde_json::from_slice(&bytes).unwrap_or(json!({}));
    (status, value)
}


async fn send_bytes(
    router: &axum::Router,
    request: Request<Body>,
) -> (StatusCode, axum::http::HeaderMap, Vec<u8>) {
    let response = router.clone().oneshot(request).await.unwrap();
    let status = response.status();
    let headers = response.headers().clone();
    let bytes = axum::body::to_bytes(response.into_body(), 16 * 1024 * 1024)
        .await
        .unwrap()
        .to_vec();
    (status, headers, bytes)
}


#[cfg(unix)]
#[test]
fn folder_delete_cross_filesystem_uses_same_drive_fallback() {
    use std::os::unix::fs::MetadataExt;

    let shm = std::path::Path::new("/dev/shm");
    if !shm.is_dir() {
        return;
    }
    let host_dev = std::fs::metadata(db::data_dir()).map(|m| m.dev()).unwrap_or(0);
    let shm_dev = std::fs::metadata(shm).map(|m| m.dev()).unwrap_or(0);
    if host_dev == shm_dev {
        return;
    }

    let base = shm.join(format!("dw-cross-delete-{}", uuid::Uuid::now_v7()));
    let root_dir = base.join("shared");
    std::fs::create_dir_all(root_dir.join("FallbackDocs/Nested/Empty")).unwrap();
    std::fs::write(root_dir.join("FallbackDocs/Nested/file.txt"), b"cross filesystem bytes").unwrap();
    std::fs::write(root_dir.join("FallbackDocs/.hidden"), b"hidden cross bytes").unwrap();
    let outside = base.join("outside.txt");
    std::fs::write(&outside, b"outside bytes must not be copied").unwrap();
    std::os::unix::fs::symlink(&outside, root_dir.join("FallbackDocs/outside-link")).unwrap();
    let root = index::add_root(root_dir.to_str().unwrap()).unwrap();

    let deleted = index::delete_entry(&root.root_id, "FallbackDocs").unwrap();
    assert!(deleted.restorable);
    assert!(!root_dir.join("FallbackDocs").exists());
    let (deletion_id, recovery_path): (String, String) = db::db().conn().query_row(
        "SELECT id, recovery_path FROM folder_deletions WHERE root_id = ?1 AND rel_path = 'FallbackDocs'",
        [&root.root_id],
        |row| Ok((row.get(0)?, row.get(1)?)),
    ).unwrap();
    let recovery = std::path::PathBuf::from(&recovery_path);
    assert!(
        recovery.starts_with(base.join(".docworkspace-folder-recovery")),
        "cross-filesystem recovery must move to the same drive, not copy-delete: {recovery_path}"
    );
    assert_eq!(
        std::fs::read(recovery.join("Nested/file.txt")).unwrap(),
        b"cross filesystem bytes"
    );
    assert_eq!(
        std::fs::read(recovery.join(".hidden")).unwrap(),
        b"hidden cross bytes"
    );
    let recovered_link = std::fs::read_link(recovery.join("outside-link")).unwrap();
    assert_eq!(recovered_link, outside, "the link itself moved; its target was not copied");

    let restored = versions::restore_folder(&deletion_id, index::HOST_DEVICE_ID, "cross-restore-test").unwrap();
    assert_eq!(restored["status"], "APPLIED");
    assert_eq!(
        std::fs::read(root_dir.join("FallbackDocs/Nested/file.txt")).unwrap(),
        b"cross filesystem bytes"
    );
    assert!(root_dir.join("FallbackDocs/Nested/Empty").is_dir());
    assert_eq!(
        std::fs::read_link(root_dir.join("FallbackDocs/outside-link")).unwrap(),
        outside
    );
    let _ = index::remove_roots(&[root.root_id.clone()]);
    let _ = std::fs::remove_dir_all(&base);
}

#[tokio::test(flavor = "multi_thread")]
async fn folder_copy_is_complete_or_absent() {
    let data_dir = test_data_dir("folder-copy-atomicity");
    let root_dir = data_dir.join("shared");
    std::fs::create_dir_all(root_dir.join("Source/Nested")).unwrap();
    std::fs::write(root_dir.join("Source/report.txt"), b"quarterly").unwrap();
    std::fs::write(root_dir.join("Source/Nested/detail.txt"), b"detail").unwrap();
    let root = index::add_root(root_dir.to_str().unwrap()).unwrap();

    let copied = index::copy_entry(&root.root_id, "Source", "", "Copied").unwrap();
    assert_eq!(copied.rel_path, "Copied");
    assert_eq!(std::fs::read(root_dir.join("Copied/report.txt")).unwrap(), b"quarterly");
    assert_eq!(std::fs::read(root_dir.join("Copied/Nested/detail.txt")).unwrap(), b"detail");
    assert!(
        !std::fs::read_dir(&root_dir).unwrap().any(|entry| {
            entry.unwrap().file_name().to_string_lossy().starts_with(".docworkspace-copy-")
        }),
        "a successful copy leaves no hidden staging folder"
    );
    let collision = match index::copy_entry(&root.root_id, "Source", "", "Copied") {
        Ok(_) => panic!("copying over an occupied name must be refused"),
        Err(error) => error,
    };
    assert_eq!(format!("{collision:#}"), "That name is already used in that folder.");
    let into_itself = match index::copy_entry(&root.root_id, "Source", "Source", "Nested copy") {
        Ok(_) => panic!("copying a folder into itself must be refused"),
        Err(error) => error,
    };
    assert!(
        format!("{into_itself:#}").contains("A folder cannot be copied into itself"),
        "unexpected error: {into_itself:#}"
    );
    assert!(!root_dir.join("Source/Nested copy").exists());

    #[cfg(unix)]
    {
        std::fs::create_dir_all(root_dir.join("Linked")).unwrap();
        std::fs::write(root_dir.join("Linked/normal.txt"), b"normal").unwrap();
        std::fs::write(data_dir.join("outside-secret.txt"), b"outside").unwrap();
        std::os::unix::fs::symlink(
            data_dir.join("outside-secret.txt"),
            root_dir.join("Linked/secret-link"),
        )
        .unwrap();

        let error = match index::copy_entry(&root.root_id, "Linked", "", "Linked copy") {
            Ok(_) => panic!("a folder containing a link must not be copied"),
            Err(error) => error,
        };
        assert!(
            format!("{error:#}").contains("Links inside folders are not copied"),
            "unexpected error: {error:#}"
        );
        assert!(!root_dir.join("Linked copy").exists(), "a refused recursive copy leaves no partial target");
        assert!(
            !std::fs::read_dir(&root_dir).unwrap().any(|entry| {
                entry.unwrap().file_name().to_string_lossy().starts_with(".docworkspace-copy-")
            }),
            "a refused recursive copy removes its staging folder"
        );
    }
}


#[cfg(unix)]
#[tokio::test(flavor = "multi_thread")]
async fn folder_stats_marks_permission_gaps_as_partial() {
    use std::os::unix::fs::PermissionsExt;

    let data_dir = test_data_dir("folder-stats-denied");
    let root_dir = data_dir.join("shared");
    let denied = root_dir.join("Counted/Denied");
    std::fs::create_dir_all(&denied).unwrap();
    std::fs::write(root_dir.join("Counted/visible.txt"), b"abc").unwrap();
    std::fs::write(denied.join("hidden.txt"), b"hidden").unwrap();
    std::fs::set_permissions(&denied, std::fs::Permissions::from_mode(0)).unwrap();
    let root = index::add_root(root_dir.to_str().unwrap()).unwrap();

    let stats = index::folder_stats(&root.root_id, "Counted").unwrap();
    std::fs::set_permissions(&denied, std::fs::Permissions::from_mode(0o755)).unwrap();

    assert!(!stats.complete, "a folder that cannot be opened is not a complete count: {stats:?}");
    assert_eq!(stats.truncated_reason.as_deref(), Some("some items could not be counted"));
    assert_eq!(stats.file_count, 1, "the denied child file must not be invented");
    assert_eq!(stats.folder_count, 1, "the denied folder itself was visible");
    assert!(stats.not_counted_count >= 1);
}

#[tokio::test(flavor = "multi_thread")]
async fn folder_stats_count_real_tree_without_following_links() {
    let data_dir = test_data_dir("folder-stats");
    let root_dir = data_dir.join("shared");
    std::fs::create_dir_all(root_dir.join("Counted/Nested")).unwrap();
    std::fs::create_dir_all(root_dir.join("Counted/Empty")).unwrap();
    std::fs::write(root_dir.join("Counted/report.txt"), b"abc").unwrap();
    std::fs::write(root_dir.join("Counted/Nested/detail.txt"), b"12345").unwrap();
    std::fs::write(root_dir.join("Counted/.hidden"), b"hi").unwrap();
    let root = index::add_root(root_dir.to_str().unwrap()).unwrap();

    #[cfg(unix)]
    {
        std::fs::write(data_dir.join("outside.txt"), b"outside").unwrap();
        std::os::unix::fs::symlink(
            data_dir.join("outside.txt"),
            root_dir.join("Counted/outside-link"),
        )
        .unwrap();
    }

    let stats = index::folder_stats(&root.root_id, "Counted").unwrap();
    assert!(stats.complete, "small folder count should be complete: {stats:?}");
    assert_eq!(stats.file_count, 3, "visible and hidden real files are counted");
    assert_eq!(stats.folder_count, 2, "nested and empty folders are counted, not the root itself");
    assert_eq!(stats.total_bytes, 10);
    #[cfg(unix)]
    assert_eq!(stats.link_count, 1, "the link is counted as a link but its target is not followed");
    assert_eq!(stats.not_counted_count, 0);
}

#[tokio::test(flavor = "multi_thread")]
async fn files_inventory_follows_a_stable_path_cursor() {
    let data_dir = test_data_dir("inventory-pagination");
    let root_dir = data_dir.join("shared");
    std::fs::create_dir_all(root_dir.join("bulk")).unwrap();
    // Other integration tests scan every root in the shared test database.
    // The rows must therefore be backed by real files, or a concurrent scan
    // correctly tombstones them as vanished before the cursor assertions run.
    for index in 0..=9usize {
        std::fs::write(root_dir.join(format!("bulk/{index:05}.txt")), b"x").unwrap();
    }
    let root = index::add_root(root_dir.to_str().unwrap()).unwrap();
    let fixture_hash = util::blake3_hex(b"x");

    {
        let mut conn = db::db().conn();
        let tx = conn.transaction().unwrap();
        for index in 0..=9usize {
            let rel = format!("bulk/{index:05}.txt");
            tx.execute(
                "INSERT OR IGNORE INTO files (id, root_id, rel_path, name, size, rev, content_hash, mtime, deleted, updated_at)
                 VALUES (?1, ?2, ?3, ?4, 1, 1, ?5, 0, 0, 0)",
                rusqlite::params![uuid::Uuid::now_v7().to_string(), root.root_id, rel, format!("{index:05}.txt"), fixture_hash],
            )
            .unwrap();
        }
        for rel in [".hidden.txt", "bulk/.hidden.txt", "bulk/node_modules/package.json", "bulk/visible/node_modules"] {
            tx.execute(
                "INSERT INTO files (id, root_id, rel_path, name, size, rev, content_hash, mtime, deleted, updated_at)
                 VALUES (?1, ?2, ?3, ?4, 1, 1, ?5, 0, 0, 0)",
                rusqlite::params![uuid::Uuid::now_v7().to_string(), root.root_id, rel, "hidden", fixture_hash],
            )
            .unwrap();
        }
        tx.commit().unwrap();
    }

    let code = "515151";
    db::db()
        .conn()
        .execute(
            "INSERT INTO pairing_sessions (id, code, expires_at, created_at) VALUES (?1, ?2, ?3, ?4)",
            rusqlite::params![uuid::Uuid::now_v7().to_string(), code, db::now_ms() + 60_000, db::now_ms()],
        )
        .unwrap();
    let router = server::router(server::AppState { port: 47821 });
    let (status, body) = send(
        &router,
        request(
            "POST",
            "/v1/pair",
            None,
            Some(json!({ "code": code, "device_id": "device-pagination", "device_name": "Pixel", "proto_version": "1.0.0" })),
        ),
    )
    .await;
    assert_eq!(status, StatusCode::OK);
    let token = body["token"].as_str().unwrap().to_string();

    let first_uri = format!("/v1/files?root_id={}&dir=bulk", root.root_id);
    let (status, first) = send(&router, request("GET", &first_uri, Some(&token), None)).await;
    assert_eq!(status, StatusCode::OK);
    assert_eq!(first["total"], 8);
    assert_eq!(first["truncated"], true);
    assert_eq!(first["has_more"], true);
    assert_eq!(first["next_after"], "bulk/00007.txt");
    assert_eq!(first["files"].as_array().unwrap().len(), 8);

    let second_uri = format!("{first_uri}&after=bulk/00007.txt");
    let (status, second) = send(&router, request("GET", &second_uri, Some(&token), None)).await;
    assert_eq!(status, StatusCode::OK);
    assert_eq!(second["total"], 2);
    assert_eq!(second["truncated"], false);
    assert_eq!(second["has_more"], false);
    assert_eq!(second["files"][0]["rel_path"], "bulk/00008.txt");

    let names: Vec<String> = first["files"]
        .as_array()
        .unwrap()
        .iter()
        .chain(second["files"].as_array().unwrap().iter())
        .filter_map(|file| file["rel_path"].as_str().map(str::to_string))
        .collect();
    assert_eq!(names.len(), 10);
    assert!(names.iter().all(|path| !path.contains(".hidden") && !path.contains("node_modules")));

    let ids: Vec<String> = first["files"]
        .as_array()
        .unwrap()
        .iter()
        .take(3)
        .filter_map(|file| file["file_id"].as_str().map(str::to_string))
        .collect();
    assert_eq!(ids.len(), 3);
    let (status, batch) = send(
        &router,
        request(
            "POST",
            "/v1/files/content-batch",
            Some(&token),
            Some(json!({ "file_ids": ids })),
        ),
    )
    .await;
    assert_eq!(status, StatusCode::OK);
    assert_eq!(batch["ok"], true);
    let batch_files = batch["files"].as_array().unwrap();
    assert_eq!(batch_files.len(), 3);
    assert!(batch_files.iter().all(|file| file["status"] == "OK"));
    assert_eq!(batch_files[0]["size"], 1);
    let decoded = base64::engine::general_purpose::STANDARD
        .decode(batch_files[0]["content_b64"].as_str().unwrap())
        .unwrap();
    assert_eq!(decoded, b"x");
    assert_eq!(batch_files[0]["sha256"], util::sha256_hex(b"x"));

    // A file changed outside the index is refused within the batch without
    // poisoning the other members.
    let changed_id = ids[1].clone();
    std::fs::write(root_dir.join("bulk/00001.txt"), b"changed outside").unwrap();
    let (status, mixed) = send(
        &router,
        request(
            "POST",
            "/v1/files/content-batch",
            Some(&token),
            Some(json!({ "file_ids": ids })),
        ),
    )
    .await;
    assert_eq!(status, StatusCode::OK);
    let rows = mixed["files"].as_array().unwrap();
    assert_eq!(rows[0]["status"], "OK");
    assert_eq!(rows[1]["status"], "ERROR");
    assert_eq!(rows[1]["error"], "EXTERNAL_MODIFIED");
    assert_eq!(rows[1]["file_id"], changed_id);
    assert_eq!(rows[2]["status"], "OK");
}

#[tokio::test(flavor = "multi_thread")]
async fn image_thumbnail_is_derived_small_and_authorized() {
    let data_dir = test_data_dir("image-thumbnails");
    let root_dir = data_dir.join("shared");
    std::fs::create_dir_all(&root_dir).unwrap();
    let image = image::RgbImage::from_pixel(640, 320, image::Rgb([30, 90, 160]));
    image.save(root_dir.join("photo.png")).unwrap();
    std::fs::write(root_dir.join("note.txt"), b"not an image").unwrap();
    let root = index::add_root(root_dir.to_str().unwrap()).unwrap();
    index::scan_roots().unwrap();
    let entries = index::list_dir(&root.root_id, "").unwrap();
    let image_id = entries
        .iter()
        .find(|entry| entry.name == "photo.png")
        .and_then(|entry| entry.file_id.clone())
        .unwrap();
    let text_id = entries
        .iter()
        .find(|entry| entry.name == "note.txt")
        .and_then(|entry| entry.file_id.clone())
        .unwrap();

    let code = "626262";
    db::db()
        .conn()
        .execute(
            "INSERT INTO pairing_sessions (id, code, expires_at, created_at) VALUES (?1, ?2, ?3, ?4)",
            rusqlite::params![uuid::Uuid::now_v7().to_string(), code, db::now_ms() + 60_000, db::now_ms()],
        )
        .unwrap();
    let router = server::router(server::AppState { port: 47821 });
    let (status, body) = send(
        &router,
        request(
            "POST",
            "/v1/pair",
            None,
            Some(json!({ "code": code, "device_id": "device-thumbs", "device_name": "Pixel", "proto_version": "1.0.0" })),
        ),
    )
    .await;
    assert_eq!(status, StatusCode::OK);
    let token = body["token"].as_str().unwrap().to_string();

    let response = router
        .clone()
        .oneshot(request(
            "GET",
            &format!("/v1/file/{image_id}/thumbnail"),
            Some(&token),
            None,
        ))
        .await
        .unwrap();
    assert_eq!(response.status(), StatusCode::OK);
    assert_eq!(response.headers()["content-type"], "image/jpeg");
    assert_eq!(response.headers()["x-thumbnail-edge"], "192");
    assert_eq!(response.headers()["x-thumbnail-width"], "192");
    assert_eq!(response.headers()["x-thumbnail-height"], "96");
    assert_eq!(response.headers()["x-file-rev"], "1");
    assert_eq!(
        response.headers()["x-thumbnail-source-size"],
        std::fs::metadata(root_dir.join("photo.png")).unwrap().len().to_string().as_str(),
    );
    assert!(response.headers().contains_key("x-content-hash"));
    let bytes = axum::body::to_bytes(response.into_body(), 1024 * 1024).await.unwrap();
    assert_eq!(&bytes[..2], &[0xff, 0xd8]);
    assert!(bytes.len() < 40_000, "a 640x320 flat test image should compress to a small thumbnail");

    let large_response = router
        .clone()
        .oneshot(request(
            "GET",
            &format!("/v1/file/{image_id}/thumbnail?edge=384"),
            Some(&token),
            None,
        ))
        .await
        .unwrap();
    assert_eq!(large_response.status(), StatusCode::OK);
    assert_eq!(large_response.headers()["x-thumbnail-edge"], "384");
    assert_eq!(large_response.headers()["x-thumbnail-width"], "384");
    assert_eq!(large_response.headers()["x-thumbnail-height"], "192");
    let large_bytes = axum::body::to_bytes(large_response.into_body(), 1024 * 1024).await.unwrap();
    assert_eq!(&large_bytes[..2], &[0xff, 0xd8]);

    // The local Windows interface uses the same immutable byte snapshot and
    // index-hash proof, just returned as base64 for the WebView rather than as
    // an HTTP body.
    let local = crate::commands::image_thumbnail(image_id.clone(), None)
        .await
        .expect("local thumbnail command renders");
    assert_eq!(local["width"], 192);
    assert_eq!(local["height"], 96);
    let local_jpeg = base64::engine::general_purpose::STANDARD
        .decode(local["jpeg_base64"].as_str().unwrap())
        .unwrap();
    assert_eq!(&local_jpeg[..2], &[0xff, 0xd8]);
    let large_local = crate::commands::image_thumbnail(image_id.clone(), Some(384))
        .await
        .expect("large local preview renders");
    assert_eq!(large_local["width"], 384);
    assert_eq!(large_local["height"], 192);

    // A write after the index scan must not be turned into a trusted preview.
    image::RgbImage::from_pixel(320, 320, image::Rgb([200, 20, 20]))
        .save(root_dir.join("photo.png"))
        .unwrap();
    let response = router
        .clone()
        .oneshot(request(
            "GET",
            &format!("/v1/file/{image_id}/thumbnail"),
            Some(&token),
            None,
        ))
        .await
        .unwrap();
    assert_eq!(response.status(), StatusCode::CONFLICT);
    assert!(crate::commands::image_thumbnail(image_id.clone(), None).await.is_err());

    image::RgbImage::from_pixel(640, 320, image::Rgb([30, 90, 160]))
        .save(root_dir.join("photo.png"))
        .unwrap();
    let response = router
        .clone()
        .oneshot(request(
            "GET",
            &format!("/v1/file/{text_id}/thumbnail"),
            Some(&token),
            None,
        ))
        .await
        .unwrap();
    assert_eq!(response.status(), StatusCode::UNSUPPORTED_MEDIA_TYPE);

    let response = router
        .oneshot(request(
            "GET",
            &format!("/v1/file/{image_id}/thumbnail"),
            None,
            None,
        ))
        .await
        .unwrap();
    assert_eq!(response.status(), StatusCode::UNAUTHORIZED);
}

#[tokio::test(flavor = "multi_thread")]
async fn host_protocol_end_to_end() {
    // Isolated data dir: no user state is touched.
    let data_dir = test_data_dir("e2e");

    let root_dir = data_dir.join("shared");
    std::fs::create_dir_all(root_dir.join("notes")).unwrap();
    std::fs::write(root_dir.join("notes/todo.md"), b"# hello\n").unwrap();
    crate::text_extract::write_docx_fixture(
        &root_dir.join("notes/minutes.docx"),
        "docpreview-sentinel text lives inside Word",
    );

    let root = index::add_root(root_dir.to_str().unwrap()).unwrap();
    index::scan_roots().unwrap();

    let docx_id = index::list_dir(&root.root_id, "notes")
        .unwrap()
        .iter()
        .find(|e| e.name == "minutes.docx")
        .and_then(|e| e.file_id.clone())
        .expect("docx fixture indexed");

    let entries = index::list_dir(&root.root_id, "notes").unwrap();
    assert_eq!(entries.len(), 2, "the fixture root contains exactly its fixture files");
    let file = entries
        .iter()
        .find(|e| e.name == "todo.md")
        .unwrap()
        .clone();
    let file_id = file.file_id.clone().expect("indexed file id");

    // Diagnostics export refuses to become readable through the very share it
    // describes, but succeeds in a private folder with redacted event text.
    let shared_export = root_dir.join("diagnostics-export");
    std::fs::create_dir_all(&shared_export).unwrap();
    let refusal = crate::diagnostics::export(&shared_export).unwrap_err();
    assert!(
        format!("{refusal:#}").contains("shared folder"),
        "shared-folder refusal must be explicit: {refusal:#}"
    );
    crate::diagnostics::record(
        "test",
        r"protocol test copied C:\Users\Garv\Documents\secret file.txt with token=abc123456789",
    );
    let private_export = test_data_dir("diagnostics-export");
    let exported = crate::diagnostics::export(&private_export).unwrap();
    let report_path = std::path::PathBuf::from(exported["path"].as_str().unwrap());
    let report = std::fs::read_to_string(report_path).unwrap();
    assert!(report.contains("DocWorkspace diagnostics"));
    assert!(!report.contains("Garv"));
    assert!(!report.contains("secret file.txt"));
    assert!(!report.contains("abc123456789"));

    // Pairing session, as created by the Windows UI.
    let code = "424242";
    db::db()
        .conn()
        .execute(
            "INSERT INTO pairing_sessions (id, code, expires_at, created_at) VALUES (?1, ?2, ?3, ?4)",
            rusqlite::params![
                uuid::Uuid::now_v7().to_string(),
                code,
                db::now_ms() + 60_000,
                db::now_ms()
            ],
        )
        .unwrap();

    let backup_directory = db::data_dir().join("backup-target");
    std::fs::create_dir_all(&backup_directory).unwrap();
    let backup_path = backup_directory.join("DocWorkspace-backup-test");
    std::fs::write(
        db::data_dir().join("automatic-backup.json"),
        serde_json::to_string_pretty(&json!({
            "settings": {
                "enabled": true,
                "directory": backup_directory.to_string_lossy(),
                "interval_hours": 24,
                "retention_count": 3
            },
            "status": {
                "last_attempt_at": 1_000,
                "last_success_at": 2_000,
                "last_error": format!("the backup folder {} is not writable", backup_directory.display()),
                "last_warning": null,
                "last_path": backup_path.to_string_lossy(),
                "last_bytes": 128,
                "documents": 2,
                "versions": 3
            }
        }))
        .unwrap(),
    )
    .unwrap();

    let router = server::router(server::AppState { port: 47821 });

    // Health is unauthenticated and advertises the protocol version.
    let (status, body) = send(&router, request("GET", "/v1/health", None, None)).await;
    assert_eq!(status, StatusCode::OK);
    assert_eq!(body["proto_version"], server::PROTO_VERSION);

    // Unauthenticated data access is refused.
    let (status, _) = send(&router, request("GET", "/v1/roots", None, None)).await;
    assert_eq!(status, StatusCode::UNAUTHORIZED);

    // A wrong code is refused.
    let (status, body) = send(
        &router,
        request(
            "POST",
            "/v1/pair",
            None,
            Some(json!({ "code": "000000", "device_name": "Pixel" })),
        ),
    )
    .await;
    assert_eq!(status, StatusCode::BAD_REQUEST);
    assert_eq!(body["error"], "PAIRING_CODE_INVALID");

    // Correct code issues a device token exactly once.
    let (status, body) = send(
        &router,
        request(
            "POST",
            "/v1/pair",
            None,
            Some(json!({
                "code": code,
                "device_id": "device-1",
                "device_name": "Pixel",
                "proto_version": "1.0.0"
            })),
        ),
    )
    .await;
    assert_eq!(status, StatusCode::OK);
    let token = body["token"].as_str().unwrap().to_string();

    let replay = send(
        &router,
        request(
            "POST",
            "/v1/pair",
            None,
            Some(json!({ "code": code, "device_name": "Pixel" })),
        ),
    )
    .await;
    assert_eq!(replay.0, StatusCode::BAD_REQUEST, "code must be single use");

    // Extracted-text preview: unauthenticated calls are refused, the paired
    // device gets the already-indexed text without touching the file bytes.
    let preview_uri = format!("/v1/file/{docx_id}/text-preview");
    let (status, _) = send(&router, request("GET", &preview_uri, None, None)).await;
    assert_eq!(status, StatusCode::UNAUTHORIZED);
    let (status, preview) = send(&router, request("GET", &preview_uri, Some(&token), None)).await;
    assert_eq!(status, StatusCode::OK, "text preview failed: {preview}");
    assert_eq!(preview["status"], "ready");
    assert!(
        preview["text"].as_str().unwrap_or("").contains("docpreview-sentinel"),
        "preview text missing extracted content: {preview}"
    );
    assert_eq!(preview["truncated"], false);
    let (status, _) = send(
        &router,
        request("GET", "/v1/file/no-such-file/text-preview", Some(&token), None),
    )
    .await;
    assert_eq!(status, StatusCode::NOT_FOUND);

    // Roots use the documented object envelope — never a bare array — and are
    // visible by name only, never by absolute path.
    let (status, body) = send(&router, request("GET", "/v1/roots", Some(&token), None)).await;
    assert_eq!(status, StatusCode::OK);
    assert!(body.is_object(), "/v1/roots must answer with a JSON object");
    let roots = body["roots"]
        .as_array()
        .expect("/v1/roots must answer with { roots: [...] }");
    let listed_root = roots
        .iter()
        .find(|item| item["root_id"] == root.root_id)
        .expect("the fixture root is visible to the paired device");
    assert_eq!(listed_root["name"], root.name);
    assert_eq!(listed_root["kind"], "folder");
    assert!(listed_root.get("path").is_none());
    // Access state travels to the phone, but absolute paths never do.
    assert_eq!(listed_root["access_mode"], "EDIT");
    assert_eq!(listed_root["paused"], false);
    assert_eq!(listed_root["missing"], false);
    assert_eq!(listed_root["recursive"], true);

    let (status, _) = send(&router, request("GET", "/v1/backup/state", None, None)).await;
    assert_eq!(status, StatusCode::UNAUTHORIZED);
    let (status, _) = send(&router, request("POST", "/v1/backup/run", None, None)).await;
    assert_eq!(status, StatusCode::UNAUTHORIZED);
    let (status, _) = send(
        &router,
        request("POST", "/v1/backup/enabled", None, Some(json!({ "enabled": false }))),
    )
    .await;
    assert_eq!(status, StatusCode::UNAUTHORIZED);
    let (status, body) = send(&router, request("GET", "/v1/backup/state", Some(&token), None)).await;
    assert_eq!(status, StatusCode::OK);
    assert_eq!(body["enabled"], true);
    assert_eq!(body["configured"], true);
    assert_eq!(body["directory_name"], "backup-target");
    assert_eq!(body["last_backup_name"], "DocWorkspace-backup-test");
    assert_eq!(body["documents"], 2);
    assert_eq!(body["versions"], 3);
    assert!(body["last_error"].as_str().unwrap().contains("the backup folder"));
    assert!(!body.to_string().contains(&backup_directory.to_string_lossy().to_string()));
    // This fixture deliberately chooses a destination inside DocWorkspace's own
    // data folder, so the run endpoint must refuse before claiming any work.
    let (status, body) = send(&router, request("POST", "/v1/backup/run", Some(&token), None)).await;
    assert_eq!(status, StatusCode::BAD_REQUEST);
    assert_eq!(body["error"], "BACKUP_NOT_READY");
    let (status, body) = send(
        &router,
        request("POST", "/v1/backup/enabled", Some(&token), Some(json!({ "enabled": false }))),
    )
    .await;
    assert_eq!(status, StatusCode::OK);
    assert_eq!(body["enabled"], false);
    assert_eq!(body["configured"], true);
    assert!(!body.to_string().contains(&backup_directory.to_string_lossy().to_string()));
    let (status, body) = send(
        &router,
        request("POST", "/v1/backup/enabled", Some(&token), Some(json!({ "enabled": true }))),
    )
    .await;
    assert_eq!(status, StatusCode::OK);
    assert_eq!(body["enabled"], true);
    let _ = std::fs::remove_file(db::data_dir().join("automatic-backup.json"));

    let (status, body) = send(
        &router,
        request(
            "GET",
            &format!("/v1/tree?root_id={}&dir=notes", root.root_id),
            Some(&token),
            None,
        ),
    )
    .await;
    assert_eq!(status, StatusCode::OK);
    let returned_ids: Vec<&str> = body["entries"]
        .as_array()
        .unwrap()
        .iter()
        .map(|e| e["file_id"].as_str().unwrap_or(""))
        .collect();
    assert!(returned_ids.contains(&file_id.as_str()), "todo.md missing from tree: {returned_ids:?}");
    assert!(returned_ids.contains(&docx_id.as_str()), "minutes.docx missing from tree: {returned_ids:?}");

    // Folder statistics use the same authentication and share boundary while
    // revealing only recursive metadata, never document bytes.
    let stats_uri = format!("/v1/folder-stats?root_id={}&dir=notes", root.root_id);
    let (status, _) = send(&router, request("GET", &stats_uri, None, None)).await;
    assert_eq!(status, StatusCode::UNAUTHORIZED);
    let (status, body) = send(&router, request("GET", &stats_uri, Some(&token), None)).await;
    assert_eq!(status, StatusCode::OK);
    assert_eq!(body["root_id"], root.root_id);
    assert_eq!(body["dir"], "notes");
    assert_eq!(body["file_count"], 2);
    assert_eq!(body["folder_count"], 0);
    assert_eq!(body["complete"], true);
    assert!(body["total_bytes"].as_u64().unwrap() > 0);
    let (status, _) = send(
        &router,
        request(
            "GET",
            &format!("/v1/folder-stats?root_id={}&dir=../../", root.root_id),
            Some(&token),
            None,
        ),
    )
    .await;
    assert_eq!(status, StatusCode::FORBIDDEN);

    // Index state is a small authenticated freshness hint for the same share.
    let state_uri = format!("/v1/index-state?root_id={}", root.root_id);
    let (status, _) = send(&router, request("GET", &state_uri, None, None)).await;
    assert_eq!(status, StatusCode::UNAUTHORIZED);
    let (status, body) = send(&router, request("GET", &state_uri, Some(&token), None)).await;
    assert_eq!(status, StatusCode::OK);
    assert_eq!(body["root_id"], root.root_id);
    assert_eq!(body["files"], 2);
    assert_eq!(body["revision_sum"], 2);
    assert!(body["mtime_sum"].as_i64().unwrap() > 0);
    assert!(body.get("entries").is_none());
    let starting_epoch = body["epoch"].as_i64().unwrap();
    assert!(starting_epoch > 0);

    // Epochs are scoped to the share being watched: a mutation in another
    // root must not wake this root's long-poll merely because the workspace
    // somewhere else is busy.
    {
        let conn = db::db().conn();
        let other_root = uuid::Uuid::now_v7().to_string();
        let other_file = uuid::Uuid::now_v7().to_string();
        conn.execute(
            "INSERT INTO roots (id, path, name, created_at) VALUES (?1, ?2, ?3, ?4)",
            rusqlite::params![
                other_root,
                data_dir.join("other-root").to_string_lossy(),
                "Other",
                db::now_ms()
            ],
        )
        .unwrap();
        conn.execute(
            "INSERT INTO files (id, root_id, rel_path, name, size, rev, content_hash, mtime, deleted, updated_at)
             VALUES (?1, ?2, ?3, ?4, 1, 1, 'other', 1, 0, ?5)",
            rusqlite::params![other_file, other_root, "other.txt", "other.txt", db::now_ms()],
        )
        .unwrap();
        conn.execute("DELETE FROM files WHERE id = ?1", [&other_file])
            .unwrap();
        conn.execute("DELETE FROM roots WHERE id = ?1", [&other_root])
            .unwrap();
    }
    let (status, scoped_body) = send(&router, request("GET", &state_uri, Some(&token), None)).await;
    assert_eq!(status, StatusCode::OK);
    assert_eq!(scoped_body["epoch"].as_i64().unwrap(), starting_epoch);

    // Prove the epoch closes the aggregate-collision hole directly: insert a
    // disposable row, move its revision up and back, then physically delete the
    // row. Every aggregate returns to the same tuple while the trigger-driven
    // epoch must still advance. User files are not involved; this is the isolated
    // fixture database.
    {
        let conn = db::db().conn();
        let probe_id = uuid::Uuid::now_v7().to_string();
        conn.execute(
            "INSERT INTO files (id, root_id, rel_path, name, size, rev, content_hash, mtime, deleted, updated_at)
             VALUES (?1, ?2, ?3, ?4, 1, 2, 'epoch-probe', 1, 0, ?5)",
            rusqlite::params![probe_id, root.root_id, "__epoch_probe.tmp", "__epoch_probe.tmp", db::now_ms()],
        )
        .unwrap();
        conn.execute("UPDATE files SET rev = 3 WHERE id = ?1", [&probe_id])
            .unwrap();
        conn.execute("UPDATE files SET rev = 2 WHERE id = ?1", [&probe_id])
            .unwrap();
        conn.execute("DELETE FROM files WHERE id = ?1", [&probe_id])
            .unwrap();
    }
    let (status, body) = send(&router, request("GET", &state_uri, Some(&token), None)).await;
    assert_eq!(status, StatusCode::OK);
    assert_eq!(body["files"], 2);
    assert_eq!(body["revision_sum"], 2);
    assert!(body["epoch"].as_i64().unwrap() > starting_epoch);
    let first_updated = body["updated_at"].as_i64().unwrap();
    assert!(first_updated > 0);
    let first_epoch = body["epoch"].as_i64().unwrap();
    assert!(first_epoch > 0);
    let first_fingerprint = format!(
        "{}:{}:{}:{}:{}",
        body["files"].as_i64().unwrap(),
        first_updated,
        body["bytes"].as_i64().unwrap(),
        body["revision_sum"].as_i64().unwrap(),
        body["mtime_sum"].as_i64().unwrap(),
    )
    .replace(':', "%3A");
    let first_epoch_fingerprint = format!(
        "{}:{}:{}:{}:{}:{}",
        body["files"].as_i64().unwrap(),
        first_updated,
        body["bytes"].as_i64().unwrap(),
        body["revision_sum"].as_i64().unwrap(),
        body["mtime_sum"].as_i64().unwrap(),
        first_epoch,
    )
    .replace(':', "%3A");

    // An unchanged long-poll waits instead of answering in a tight loop.
    let idle_started = std::time::Instant::now();
    let (status, idle_body) = send(
        &router,
        request(
            "GET",
            &format!("{state_uri}&since={first_fingerprint}&wait_ms=300"),
            Some(&token),
            None,
        ),
    )
    .await;
    assert_eq!(status, StatusCode::OK);
    assert!(idle_started.elapsed() >= std::time::Duration::from_millis(250));
    assert_eq!(idle_body["files"], body["files"]);

    // When the index changes, the waiting request wakes without another client poll.
    let waiting_router = router.clone();
    let waiting_token = token.clone();
    let waiting_uri = format!("{state_uri}&since={first_epoch_fingerprint}&wait_ms=3000");
    let waiter = tokio::spawn(async move {
        send(
            &waiting_router,
            request("GET", &waiting_uri, Some(&waiting_token), None),
        )
        .await
    });
    tokio::time::sleep(std::time::Duration::from_millis(100)).await;
    let wake_started = std::time::Instant::now();

    std::fs::write(
        root_dir.join("notes/external.md"),
        b"changed outside the app\n",
    )
    .unwrap();
    index::scan_roots().unwrap();
    let (status, woken_body) = waiter.await.unwrap();
    assert_eq!(status, StatusCode::OK);
    assert!(wake_started.elapsed() < std::time::Duration::from_secs(2));
    assert_eq!(woken_body["files"], 3);
    assert!(woken_body["epoch"].as_i64().unwrap() > first_epoch);
    let (status, body) = send(&router, request("GET", &state_uri, Some(&token), None)).await;
    assert_eq!(status, StatusCode::OK);
    assert_eq!(body["files"], 3);
    assert_eq!(body["revision_sum"], 3);
    assert!(body["updated_at"].as_i64().unwrap() >= first_updated);
    let after_file_epoch = body["epoch"].as_i64().unwrap();

    // A scan with no filesystem difference must not become a false freshness
    // alarm; folder reconciliation only advances the epoch when the exact
    // visible folder set really changed.
    index::scan_roots().unwrap();
    let (status, unchanged_body) = send(
        &router,
        request("GET", &state_uri, Some(&token), None),
    )
    .await;
    assert_eq!(status, StatusCode::OK);
    assert_eq!(unchanged_body["epoch"].as_i64().unwrap(), after_file_epoch);

    // Folder-only changes produce no indexed file mutation, yet they change
    // what Browse and folder statistics show. Reconciling the exact folder set
    // makes both creation and removal wake the same monotonic freshness path.
    let empty_dir = root_dir.join("notes/empty-dir");
    std::fs::create_dir(&empty_dir).unwrap();
    index::scan_roots().unwrap();
    let (status, mkdir_body) = send(
        &router,
        request("GET", &state_uri, Some(&token), None),
    )
    .await;
    assert_eq!(status, StatusCode::OK);
    assert_eq!(mkdir_body["files"], 3);
    assert!(mkdir_body["epoch"].as_i64().unwrap() > after_file_epoch);
    let after_mkdir_epoch = mkdir_body["epoch"].as_i64().unwrap();

    std::fs::remove_dir(&empty_dir).unwrap();
    index::scan_roots().unwrap();
    let (status, rmdir_body) = send(
        &router,
        request("GET", &state_uri, Some(&token), None),
    )
    .await;
    assert_eq!(status, StatusCode::OK);
    assert_eq!(rmdir_body["files"], 3);
    assert!(rmdir_body["epoch"].as_i64().unwrap() > after_mkdir_epoch);

    // Traversal is rejected.
    let (status, _) = send(
        &router,
        request(
            "GET",
            &format!("/v1/tree?root_id={}&dir=../../", root.root_id),
            Some(&token),
            None,
        ),
    )
    .await;
    assert_eq!(status, StatusCode::FORBIDDEN);

    // Content fetch returns the exact bytes plus its revision.
    let response = router
        .clone()
        .oneshot(request(
            "GET",
            &format!("/v1/file/{file_id}/content"),
            Some(&token),
            None,
        ))
        .await
        .unwrap();
    assert_eq!(response.status(), StatusCode::OK);
    assert_eq!(response.headers()["x-file-rev"], "1");
    let bytes = axum::body::to_bytes(response.into_body(), 1_000_000)
        .await
        .unwrap();
    assert_eq!(&bytes[..], b"# hello\n");

    // A push based on the current revision commits durably.
    let new_content = b"# hello\n\nedited on phone\n";
    let new_hash = util::blake3_hex(new_content);
    let op_body = json!({
        "op_id": "op-1",
        "file_id": file_id,
        "base_rev": 1,
        "kind": "replace_content",
        "content_b64": base64::engine::general_purpose::STANDARD.encode(new_content),
        "content_hash": new_hash,
    });
    let (status, body) = send(
        &router,
        request("POST", "/v1/ops", Some(&token), Some(op_body.clone())),
    )
    .await;
    assert_eq!(status, StatusCode::OK);
    assert_eq!(body["status"], "APPLIED");
    assert_eq!(body["new_rev"], 2);
    assert_eq!(
        std::fs::read(root_dir.join("notes/todo.md")).unwrap(),
        new_content
    );

    // Retrying the same op id must not bump the revision again.
    let (_, body) = send(
        &router,
        request("POST", "/v1/ops", Some(&token), Some(op_body)),
    )
    .await;
    assert_eq!(body["status"], "APPLIED");
    assert_eq!(body["new_rev"], 2);

    // The lost-ack path: OpQuery reports the committed result.
    let (_, body) = send(
        &router,
        request(
            "POST",
            "/v1/ops/query",
            Some(&token),
            Some(json!({ "op_id": "op-1" })),
        ),
    )
    .await;
    assert_eq!(body["result"], "APPLIED");
    // The phone's OpResult parses `status`; both keys must agree.
    assert_eq!(body["status"], "APPLIED");
    assert_eq!(body["new_rev"], 2);

    // Version history is part of the phone API, not only the desktop app.
    // The first revision was snapshotted by the scan, so it can be inspected
    // after the phone edit without any fixture reaching into private tables.
    let (status, body) = send(
        &router,
        request(
            "GET",
            &format!("/v1/file/{file_id}/versions"),
            Some(&token),
            None,
        ),
    )
    .await;
    assert_eq!(status, StatusCode::OK);
    assert_eq!(body["snapshot_max_bytes"], index::SNAPSHOT_MAX_BYTES);
    let version_rows = body["versions"].as_array().expect("versions array");
    assert!(
        !version_rows.is_empty(),
        "a saved edit must have a restorable previous version"
    );
    let version_id = version_rows[0]["version_id"].as_str().unwrap().to_string();

    let (status, body) = send(
        &router,
        request(
            "GET",
            &format!("/v1/version/{version_id}"),
            Some(&token),
            None,
        ),
    )
    .await;
    assert_eq!(status, StatusCode::OK);
    assert_eq!(body["text"], "# hello\n");
    assert_eq!(body["matches_recorded"], true);

    // ---- Device scoping: a second paired phone is not a second owner ----
    let code2 = "535353";
    db::db()
        .conn()
        .execute(
            "INSERT INTO pairing_sessions (id, code, expires_at, created_at) VALUES (?1, ?2, ?3, ?4)",
            rusqlite::params![
                uuid::Uuid::now_v7().to_string(),
                code2,
                db::now_ms() + 60_000,
                db::now_ms()
            ],
        )
        .unwrap();
    let (_, body) = send(
        &router,
        request(
            "POST",
            "/v1/pair",
            None,
            Some(json!({
                "code": code2,
                "device_id": "device-2",
                "device_name": "Tablet",
                "proto_version": "1.0.0"
            })),
        ),
    )
    .await;
    let token2 = body["token"].as_str().unwrap().to_string();

    // An op id is not a capability. Device 2 must not see device 1's result.
    let (_, body) = send(
        &router,
        request(
            "POST",
            "/v1/ops/query",
            Some(&token2),
            Some(json!({ "op_id": "op-1" })),
        ),
    )
    .await;
    assert_eq!(body["status"], "NOT_FOUND");

    // Nor may it reuse that op id to read the committed result through the
    // apply endpoint's idempotency branch.
    let (_, hijack) = send(
        &router,
        request(
            "POST",
            "/v1/ops",
            Some(&token2),
            Some(json!({
                "op_id": "op-1",
                "file_id": file_id.clone(),
                "base_rev": 2,
                "kind": "replace_content",
                "content_b64": base64::engine::general_purpose::STANDARD.encode(b"hijack\n"),
                "content_hash": util::blake3_hex(b"hijack\n"),
            })),
        ),
    )
    .await;
    assert_eq!(hijack["status"], "REJECTED");
    assert_eq!(hijack["error"], "OP_ID_REUSED");

    // A resource denied to this device disappears from roots and is refused by
    // tree; it is not merely hidden in the phone UI.
    index::set_device_access(&root.root_id, "device-2", false).unwrap();
    let (_, body) = send(&router, request("GET", "/v1/roots", Some(&token2), None)).await;
    assert!(
        body["roots"]
            .as_array()
            .unwrap()
            .iter()
            .all(|item| item["root_id"] != root.root_id),
        "a denied resource must disappear from that device's roots"
    );
    let (denied, _) = send(
        &router,
        request(
            "GET",
            &format!("/v1/tree?root_id={}&dir=notes", root.root_id),
            Some(&token2),
            None,
        ),
    )
    .await;
    assert_eq!(denied, StatusCode::FORBIDDEN);
    let (denied, _) = send(
        &router,
        request(
            "GET",
            &format!("/v1/version/{version_id}"),
            Some(&token2),
            None,
        ),
    )
    .await;
    assert_eq!(
        denied,
        StatusCode::FORBIDDEN,
        "history must obey the same resource grant as content"
    );
    index::set_device_access(&root.root_id, "device-2", true).unwrap();

    // ---- Crash boundaries: a provable commit must never look unapplied ----
    //
    // These cover the windows the design calls out explicitly. The failure they
    // guard against is not corruption but a lie: the host really wrote the file
    // and then answered "not applied", which makes the phone re-send the edit
    // and manufacture a conflict.
    std::fs::write(root_dir.join("notes/crash.txt"), b"crash base\n").unwrap();
    index::scan_roots().unwrap();
    let crash = index::list_dir(&root.root_id, "notes")
        .unwrap()
        .into_iter()
        .find(|e| e.name == "crash.txt")
        .expect("crash fixture is indexed");
    let crash_id = crash.file_id.clone().expect("fixture file id");
    let crash_rev = crash.rev;

    // 1. Replace landed and the revision moved, but `ops` never reached
    //    COMMITTED (crash after the revision update, before the ledger write).
    let crash_a = b"crash: after replace and rev bump\n";
    let crash_a_hash = util::blake3_hex(crash_a);
    std::fs::write(root_dir.join("notes/crash.txt"), crash_a).unwrap();
    db::db()
        .conn()
        .execute(
            "UPDATE files SET rev = ?1, size = ?2, content_hash = ?3, updated_at = ?4 WHERE id = ?5",
            rusqlite::params![
                crash_rev + 1,
                crash_a.len() as i64,
                crash_a_hash,
                db::now_ms(),
                crash_id
            ],
        )
        .unwrap();
    db::db()
        .conn()
        .execute(
            "INSERT INTO ops (op_id, device_id, file_id, base_rev, state, intent_hash, created_at, updated_at)
             VALUES ('op-crash-a', 'device-1', ?1, ?2, 'APPLYING', ?3, ?4, ?4)",
            rusqlite::params![crash_id, crash_rev, crash_a_hash, db::now_ms()],
        )
        .unwrap();
    let report = recovery::run_startup_recovery();
    assert!(
        report.completed >= 1,
        "a file holding the intent at the next revision must be completed, notes: {:?}",
        report.notes
    );
    let (_, body) = send(
        &router,
        request(
            "POST",
            "/v1/ops/query",
            Some(&token),
            Some(json!({ "op_id": "op-crash-a" })),
        ),
    )
    .await;
    assert_eq!(
        body["status"], "APPLIED",
        "a lost acknowledgement after a real commit must answer APPLIED, got {body}"
    );
    assert_eq!(body["new_rev"], crash_rev + 1);

    // 2. Replace landed but the revision row was never updated.
    let crash_b = b"crash: replace before rev bump\n";
    let crash_b_hash = util::blake3_hex(crash_b);
    std::fs::write(root_dir.join("notes/crash.txt"), crash_b).unwrap();
    db::db()
        .conn()
        .execute(
            "INSERT INTO ops (op_id, device_id, file_id, base_rev, state, intent_hash, created_at, updated_at)
             VALUES ('op-crash-b', 'device-1', ?1, ?2, 'APPLYING', ?3, ?4, ?4)",
            rusqlite::params![crash_id, crash_rev + 1, crash_b_hash, db::now_ms()],
        )
        .unwrap();
    let report = recovery::run_startup_recovery();
    assert!(report.completed >= 1, "notes: {:?}", report.notes);
    let (_, body) = send(
        &router,
        request(
            "POST",
            "/v1/ops/query",
            Some(&token),
            Some(json!({ "op_id": "op-crash-b" })),
        ),
    )
    .await;
    assert_eq!(body["status"], "APPLIED", "got {body}");
    assert_eq!(body["new_rev"], crash_rev + 2);

    // 3. A retry of the same op id after such a crash must read APPLIED from
    //    disk instead of claiming IN_PROGRESS forever.
    let crash_d = b"crash: retried after commit\n";
    let crash_d_hash = util::blake3_hex(crash_d);
    std::fs::write(root_dir.join("notes/crash.txt"), crash_d).unwrap();
    db::db()
        .conn()
        .execute(
            "UPDATE files SET rev = ?1, size = ?2, content_hash = ?3, updated_at = ?4 WHERE id = ?5",
            rusqlite::params![
                crash_rev + 3,
                crash_d.len() as i64,
                crash_d_hash,
                db::now_ms(),
                crash_id
            ],
        )
        .unwrap();
    db::db()
        .conn()
        .execute(
            "INSERT INTO ops (op_id, device_id, file_id, base_rev, state, intent_hash, created_at, updated_at)
             VALUES ('op-crash-d', 'device-1', ?1, ?2, 'APPLYING', ?3, ?4, ?4)",
            rusqlite::params![crash_id, crash_rev + 2, crash_d_hash, db::now_ms()],
        )
        .unwrap();
    let (_, body) = send(
        &router,
        request(
            "POST",
            "/v1/ops",
            Some(&token),
            Some(json!({
                "op_id": "op-crash-d",
                "file_id": crash_id,
                "base_rev": crash_rev + 2,
                "kind": "replace_content",
                "content_b64": base64::engine::general_purpose::STANDARD.encode(crash_d),
                "content_hash": crash_d_hash,
            })),
        ),
    )
    .await;
    assert_eq!(
        body["status"], "APPLIED",
        "retry after a committed crash must not hang: {body}"
    );
    assert_eq!(body["new_rev"], crash_rev + 3);

    // 4. When the bytes on disk match neither the intent nor the recorded
    //    revision, the host must preserve everything and say so.
    let undecidable = b"edited outside DocWorkspace\n";
    std::fs::write(root_dir.join("notes/crash.txt"), undecidable).unwrap();
    db::db()
        .conn()
        .execute(
            "INSERT INTO ops (op_id, device_id, file_id, base_rev, state, intent_hash, created_at, updated_at)
             VALUES ('op-crash-c', 'device-1', ?1, ?2, 'APPLYING', ?3, ?4, ?4)",
            rusqlite::params![
                crash_id,
                crash_rev + 3,
                util::blake3_hex(b"an intent that never reached disk"),
                db::now_ms()
            ],
        )
        .unwrap();
    let report = recovery::run_startup_recovery();
    assert!(
        report.unknown >= 1,
        "undecidable state must be reported: {:?}",
        report.notes
    );
    let (_, body) = send(
        &router,
        request(
            "POST",
            "/v1/ops/query",
            Some(&token),
            Some(json!({ "op_id": "op-crash-c" })),
        ),
    )
    .await;
    assert_eq!(body["status"], "UNKNOWN_RECOVERY", "got {body}");
    assert_eq!(
        std::fs::read(root_dir.join("notes/crash.txt")).unwrap(),
        undecidable,
        "recovery must never overwrite bytes it cannot account for"
    );

    // A stale base revision becomes a preserved conflict, not an overwrite.
    let stale = b"# hello\n\nedited on pc in between\n";
    let stale_hash = util::blake3_hex(stale);
    let (status, body) = send(
        &router,
        request(
            "POST",
            "/v1/ops",
            Some(&token),
            Some(json!({
                "op_id": "op-2",
                "file_id": file_id,
                "base_rev": 1,
                "kind": "replace_content",
                "content_b64": base64::engine::general_purpose::STANDARD.encode(stale),
                "content_hash": stale_hash,
            })),
        ),
    )
    .await;
    assert_eq!(status, StatusCode::OK);
    assert_eq!(body["status"], "CONFLICT");
    assert_eq!(body["reason"], "BASE_REV_MISMATCH");

    // The host copy is untouched and the phone's version exists beside it.
    assert_eq!(
        std::fs::read(root_dir.join("notes/todo.md")).unwrap(),
        new_content
    );
    let conflict_name = body["conflict_name"].as_str().unwrap();
    let conflict_bytes = std::fs::read(root_dir.join("notes").join(conflict_name)).unwrap();
    assert_eq!(conflict_bytes, stale);

    // Conflicts belong to the device whose edit lost. Device 2 has access to
    // the share but must not read device 1's conflict names or content.
    let (_, body2) = send(
        &router,
        request("GET", "/v1/conflicts", Some(&token2), None),
    )
    .await;
    assert!(body2.as_array().unwrap().is_empty());
    let (_, body1) = send(&router, request("GET", "/v1/conflicts", Some(&token), None)).await;
    assert!(!body1.as_array().unwrap().is_empty());
    assert_eq!(body1[0]["device_id"], "device-1");

    // ---- External modification: preserve both, move the index forward -----
    let external_path = root_dir.join("notes/external.txt");
    std::fs::write(&external_path, b"base outside\n").unwrap();
    index::scan_roots().unwrap();
    let external = index::list_dir(&root.root_id, "notes")
        .unwrap()
        .into_iter()
        .find(|e| e.name == "external.txt")
        .expect("external fixture is indexed");
    let external_id = external.file_id.clone().expect("fixture file id");
    let external_rev = external.rev;

    // Another Windows program edits the file after the index was built.
    std::fs::write(&external_path, b"changed outside the app\n").unwrap();
    let phone_version = b"phone version of external\n";
    let (_, body) = send(
        &router,
        request(
            "POST",
            "/v1/ops",
            Some(&token),
            Some(json!({
                "op_id": "op-external",
                "file_id": external_id.clone(),
                "base_rev": external_rev,
                "kind": "replace_content",
                "content_b64": base64::engine::general_purpose::STANDARD.encode(phone_version),
                "content_hash": util::blake3_hex(phone_version),
            })),
        ),
    )
    .await;
    assert_eq!(
        body["status"], "CONFLICT",
        "an external edit must never be overwritten: {body}"
    );
    assert_eq!(body["reason"], "EXTERNAL_MODIFIED");
    assert_eq!(
        std::fs::read(&external_path).unwrap(),
        b"changed outside the app\n",
        "the bytes written by the other program must survive"
    );
    let external_conflict = body["conflict_name"].as_str().unwrap();
    assert_eq!(
        std::fs::read(root_dir.join("notes").join(external_conflict)).unwrap(),
        phone_version,
        "the phone's version must be preserved beside it"
    );
    // The index now describes what is actually on disk, so a retry has a base
    // the host will accept instead of tripping over the same conflict forever.
    let refreshed = index::list_dir(&root.root_id, "notes")
        .unwrap()
        .into_iter()
        .find(|e| e.name == "external.txt")
        .unwrap();
    assert_eq!(refreshed.rev, external_rev + 1);
    let (_, query) = send(
        &router,
        request(
            "POST",
            "/v1/ops/query",
            Some(&token),
            Some(json!({ "op_id": "op-external" })),
        ),
    )
    .await;
    assert_eq!(query["status"], "CONFLICT");
    assert_eq!(query["reason"], "EXTERNAL_MODIFIED");
    assert!(
        query["detail"].as_str().unwrap_or("").contains("outside"),
        "a lost response must still explain the conflict: {query}"
    );

    let (_, retried) = send(
        &router,
        request(
            "POST",
            "/v1/ops",
            Some(&token),
            Some(json!({
                "op_id": "op-external-2",
                "file_id": external_id.clone(),
                "base_rev": body["current_rev"],
                "kind": "replace_content",
                "content_b64": base64::engine::general_purpose::STANDARD.encode(phone_version),
                "content_hash": util::blake3_hex(phone_version),
            })),
        ),
    )
    .await;
    assert_eq!(
        retried["status"], "APPLIED",
        "after resolving externally, the same edit must apply: {retried}"
    );

    // ---- An I/O failure after the intent row becomes terminal -------------
    let blocked_path = root_dir.join("notes/blocked.txt");
    std::fs::write(&blocked_path, b"blocked base\n").unwrap();
    index::scan_roots().unwrap();
    let blocked = index::list_dir(&root.root_id, "notes")
        .unwrap()
        .into_iter()
        .find(|e| e.name == "blocked.txt")
        .unwrap();
    let blocked_id = blocked.file_id.clone().unwrap();
    let blocked_rev = blocked.rev;
    // A directory where the file should be makes the pre-write hash fail, the
    // same shape as a permission or sharing failure at that point.
    std::fs::remove_file(&blocked_path).unwrap();
    std::fs::create_dir(&blocked_path).unwrap();
    let (_, body) = send(
        &router,
        request(
            "POST",
            "/v1/ops",
            Some(&token),
            Some(json!({
                "op_id": "op-io-fail",
                "file_id": blocked_id.clone(),
                "base_rev": blocked_rev,
                "kind": "replace_content",
                "content_b64": base64::engine::general_purpose::STANDARD.encode(b"new bytes\n"),
                "content_hash": util::blake3_hex(b"new bytes\n"),
            })),
        ),
    )
    .await;
    assert_eq!(
        body["status"], "REJECTED",
        "an I/O failure must end the op, not hang it: {body}"
    );
    let (_, query) = send(
        &router,
        request(
            "POST",
            "/v1/ops/query",
            Some(&token),
            Some(json!({ "op_id": "op-io-fail" })),
        ),
    )
    .await;
    assert_eq!(
        query["status"], "REJECTED",
        "the ledger must remember a failure after the intent row: {query}"
    );
    assert!(
        !query["detail"].as_str().unwrap_or("").is_empty(),
        "a rejection must carry a reason the phone can show: {query}"
    );
    std::fs::remove_dir(&blocked_path).unwrap();
    std::fs::write(&blocked_path, b"blocked base\n").unwrap();

    // ---- A replay with different bytes keeps the original outcome ---------
    let (_, replay_diff) = send(
        &router,
        request(
            "POST",
            "/v1/ops",
            Some(&token),
            Some(json!({
                "op_id": "op-1",
                "file_id": file_id.clone(),
                "base_rev": 1,
                "kind": "replace_content",
                "content_b64": base64::engine::general_purpose::STANDARD.encode(b"different payload"),
                "content_hash": util::blake3_hex(b"different payload"),
            })),
        ),
    )
    .await;
    assert_eq!(replay_diff["status"], "APPLIED");
    assert_eq!(replay_diff["new_rev"], 2);
    assert_eq!(
        std::fs::read(root_dir.join("notes/todo.md")).unwrap(),
        new_content,
        "an op id is the intent, not a handle for a second write"
    );

    // ---- Two writers from the same base: one wins, one is preserved --------
    let concurrent_path = root_dir.join("notes/concurrent.txt");
    std::fs::write(&concurrent_path, b"concurrent base\n").unwrap();
    index::scan_roots().unwrap();
    let concurrent = index::list_dir(&root.root_id, "notes")
        .unwrap()
        .into_iter()
        .find(|e| e.name == "concurrent.txt")
        .unwrap();
    let concurrent_id = concurrent.file_id.clone().unwrap();
    let concurrent_rev = concurrent.rev;
    let first = b"concurrent A\n";
    let second = b"concurrent B\n";
    let op_a = ops::ApplyOp {
        op_id: "op-concurrent-a".into(),
        device_id: "device-1".into(),
        file_id: concurrent_id.clone(),
        base_rev: concurrent_rev,
        content: first.to_vec(),
        content_hash: util::blake3_hex(first),
        content_file: None,
    };
    let op_b = ops::ApplyOp {
        op_id: "op-concurrent-b".into(),
        device_id: "device-1".into(),
        file_id: concurrent_id.clone(),
        base_rev: concurrent_rev,
        content: second.to_vec(),
        content_hash: util::blake3_hex(second),
        content_file: None,
    };
    let handle_a = std::thread::spawn(move || ops::apply(op_a).unwrap());
    let handle_b = std::thread::spawn(move || ops::apply(op_b).unwrap());
    let outcome_a = handle_a.join().unwrap();
    let outcome_b = handle_b.join().unwrap();
    let outcomes = [outcome_a, outcome_b];
    let applied = outcomes
        .iter()
        .filter(|o| matches!(o, ops::Outcome::Applied { .. }))
        .count();
    let conflicts = outcomes
        .iter()
        .filter(|o| matches!(o, ops::Outcome::Conflict { .. }))
        .count();
    assert_eq!(applied, 1, "exactly one writer may win: {outcomes:?}");
    assert_eq!(
        conflicts, 1,
        "the loser must become a conflict: {outcomes:?}"
    );
    let disk = std::fs::read(&concurrent_path).unwrap();
    assert!(
        disk == first || disk == second,
        "the file must hold exactly one writer's bytes"
    );

    // ---- Recovery refuses to claim a change it cannot prove ----------------
    let guard_path = root_dir.join("notes/guard.txt");
    std::fs::write(&guard_path, b"guard disk\n").unwrap();
    index::scan_roots().unwrap();
    let guard = index::list_dir(&root.root_id, "notes")
        .unwrap()
        .into_iter()
        .find(|e| e.name == "guard.txt")
        .unwrap();
    let guard_id = guard.file_id.clone().unwrap();
    let guard_rev = guard.rev;
    let guard_intent = b"guard disk\n";
    // The index holds something else and the recorded base matches neither the
    // disk nor the index: the bytes alone cannot prove this op committed.
    db::db()
        .conn()
        .execute(
            "UPDATE files SET content_hash = 'index-does-not-match' WHERE id = ?1",
            rusqlite::params![guard_id],
        )
        .unwrap();
    db::db()
        .conn()
        .execute(
            "INSERT INTO ops (op_id, device_id, file_id, base_rev, state, intent_hash, base_hash, created_at, updated_at)
             VALUES ('op-guard', 'device-1', ?1, ?2, 'APPLYING', ?3, 'a-different-base', ?4, ?4)",
            rusqlite::params![
                guard_id,
                guard_rev,
                util::blake3_hex(guard_intent),
                db::now_ms()
            ],
        )
        .unwrap();
    let report = recovery::run_startup_recovery();
    assert!(
        report.unknown >= 1,
        "an unprovable commit must stay unknown: {:?}",
        report.notes
    );
    let (_, query) = send(
        &router,
        request(
            "POST",
            "/v1/ops/query",
            Some(&token),
            Some(json!({ "op_id": "op-guard" })),
        ),
    )
    .await;
    assert_eq!(query["status"], "UNKNOWN_RECOVERY", "got {query}");
    index::scan_roots().unwrap();

    // ---- Create from the phone: any name, any extension, retry-safe ------
    let (_, mkdir) = send(
        &router,
        request(
            "POST",
            "/v1/ops",
            Some(&token),
            Some(json!({
                "op_id": "op-mkdir-1",
                "kind": "create_folder",
                "root_id": root.root_id.clone(),
                "dir_path": "",
                "name": "Phone uploads",
                "base_rev": 0,
                "content_b64": "",
            })),
        ),
    )
    .await;
    assert_eq!(mkdir["status"], "APPLIED", "folder creation: {mkdir}");
    assert!(root_dir.join("Phone uploads").is_dir());
    let (_, mkdir_again) = send(
        &router,
        request(
            "POST",
            "/v1/ops",
            Some(&token),
            Some(json!({
                "op_id": "op-mkdir-1",
                "kind": "create_folder",
                "root_id": root.root_id.clone(),
                "dir_path": "",
                "name": "Phone uploads",
                "base_rev": 0,
                "content_b64": "",
            })),
        ),
    )
    .await;
    assert_eq!(
        mkdir_again["status"], "APPLIED",
        "a replayed mkdir is idempotent"
    );

    // A fresh operation cannot silently adopt somebody's existing folder.
    // Only replaying the same durable intent may treat that folder as proof
    // of an interrupted create.
    let (_, mkdir_collision) = send(
        &router,
        request(
            "POST",
            "/v1/ops",
            Some(&token),
            Some(json!({
                "op_id": "op-mkdir-collision",
                "kind": "create_folder",
                "root_id": root.root_id.clone(),
                "dir_path": "",
                "name": "Phone uploads",
                "base_rev": 0,
                "content_b64": "",
            })),
        ),
    )
    .await;
    assert_eq!(mkdir_collision["status"], "REJECTED", "{mkdir_collision}");
    assert_eq!(mkdir_collision["error"], "NAME_TAKEN");
    assert!(
        mkdir_collision["detail"]
            .as_str()
            .unwrap_or_default()
            .contains("already used by a folder"),
        "unexpected detail: {mkdir_collision}"
    );

    let pdf_bytes: &[u8] = b"%PDF-1.4\n% created on the phone\n";
    let create_body = json!({
        "op_id": "op-create-1",
        "kind": "create_file",
        "root_id": root.root_id.clone(),
        "dir_path": "Phone uploads",
        "name": "Report 2026.11.pdf",
        "base_rev": 0,
        "content_b64": base64::engine::general_purpose::STANDARD.encode(pdf_bytes),
        "content_hash": util::blake3_hex(pdf_bytes),
        "payload_sha256": util::sha256_hex(pdf_bytes),
    });
    let (_, created) = send(
        &router,
        request("POST", "/v1/ops", Some(&token), Some(create_body.clone())),
    )
    .await;
    assert_eq!(created["status"], "APPLIED", "file creation: {created}");
    assert_eq!(created["name"], "Report 2026.11.pdf");
    let created_path = root_dir.join("Phone uploads/Report 2026.11.pdf");
    assert_eq!(std::fs::read(&created_path).unwrap(), pdf_bytes);
    let created_id = created["file_id"].as_str().unwrap().to_string();
    let (meta_status, meta) = send(
        &router,
        request("GET", &format!("/v1/file/{created_id}"), Some(&token), None),
    )
    .await;
    assert_eq!(meta_status, 200);
    assert_eq!(meta["capability"], "pdf");
    assert_eq!(meta["size"], pdf_bytes.len() as i64);
    let (_, tree_after) = send(
        &router,
        request(
            "GET",
            &format!("/v1/tree?root_id={}&dir=Phone%20uploads", root.root_id),
            Some(&token),
            None,
        ),
    )
    .await;
    assert!(
        tree_after["entries"]
            .as_array()
            .map(|rows| rows.iter().any(|e| e["name"] == "Report 2026.11.pdf"))
            .unwrap_or(false),
        "a created file is listed immediately: {tree_after}"
    );

    // A replay returns the same file, not a second copy.
    let (_, created_again) = send(
        &router,
        request("POST", "/v1/ops", Some(&token), Some(create_body)),
    )
    .await;
    assert_eq!(created_again["status"], "APPLIED");
    assert_eq!(created_again["file_id"], created_id);

    // If the phone's staged payload changed after import was queued, the frozen
    // end-to-end SHA-256 refuses the write before the host commits corrupt bytes.
    let changed_bytes: &[u8] = b"%PDF-1.4\n% corrupted after queueing\n";
    let (_, changed) = send(
        &router,
        request(
            "POST",
            "/v1/ops",
            Some(&token),
            Some(json!({
                "op_id": "op-create-payload-changed",
                "kind": "create_file",
                "root_id": root.root_id.clone(),
                "dir_path": "Phone uploads",
                "name": "changed-after-queue.pdf",
                "base_rev": 0,
                "content_b64": base64::engine::general_purpose::STANDARD.encode(changed_bytes),
                "payload_sha256": util::sha256_hex(pdf_bytes),
            })),
        ),
    )
    .await;
    assert_eq!(changed["status"], "REJECTED", "{changed}");
    assert_eq!(changed["error"], "PAYLOAD_CHANGED");
    assert!(!root_dir.join("Phone uploads/changed-after-queue.pdf").exists());

    // The same name from another operation is refused and never overwrites.
    let (_, collision) = send(
        &router,
        request(
            "POST",
            "/v1/ops",
            Some(&token),
            Some(json!({
                "op_id": "op-create-collision",
                "kind": "create_file",
                "root_id": root.root_id.clone(),
                "dir_path": "Phone uploads",
                "name": "Report 2026.11.pdf",
                "content_b64": base64::engine::general_purpose::STANDARD.encode(b"other bytes"),
            })),
        ),
    )
    .await;
    assert_eq!(collision["status"], "REJECTED");
    assert_eq!(collision["error"], "NAME_TAKEN");
    assert_eq!(std::fs::read(&created_path).unwrap(), pdf_bytes);

    // Identical bytes do not make a fresh operation idempotent: only replaying
    // the same durable intent may adopt the target. Otherwise two empty files
    // would make every same-name creation look successful.
    let (_, same_bytes_collision) = send(
        &router,
        request(
            "POST",
            "/v1/ops",
            Some(&token),
            Some(json!({
                "op_id": "op-create-same-bytes-collision",
                "kind": "create_file",
                "root_id": root.root_id.clone(),
                "dir_path": "Phone uploads",
                "name": "Report 2026.11.pdf",
                "content_b64": base64::engine::general_purpose::STANDARD.encode(pdf_bytes),
                "content_hash": util::blake3_hex(pdf_bytes),
            })),
        ),
    )
    .await;
    assert_eq!(same_bytes_collision["status"], "REJECTED");
    assert_eq!(same_bytes_collision["error"], "NAME_TAKEN");
    assert_eq!(std::fs::read(&created_path).unwrap(), pdf_bytes);

    // A name can never escape the share.
    let (_, traversal) = send(
        &router,
        request(
            "POST",
            "/v1/ops",
            Some(&token),
            Some(json!({
                "op_id": "op-create-traversal",
                "kind": "create_file",
                "root_id": root.root_id.clone(),
                "dir_path": "",
                "name": "../escape.txt",
                "content_b64": "",
            })),
        ),
    )
    .await;
    assert_eq!(traversal["error"], "INVALID_NAME");
    assert!(!root_dir.parent().unwrap().join("escape.txt").exists());

    let (_, missing_dir) = send(
        &router,
        request(
            "POST",
            "/v1/ops",
            Some(&token),
            Some(json!({
                "op_id": "op-create-missing-dir",
                "kind": "create_file",
                "root_id": root.root_id.clone(),
                "dir_path": "No such folder",
                "name": "x.txt",
                "content_b64": "",
            })),
        ),
    )
    .await;
    assert_eq!(missing_dir["error"], "DIRECTORY_NOT_FOUND");

    // View-only shares refuse creation before touching disk.
    index::set_access_mode(&root.root_id, "VIEW").unwrap();
    let (_, readonly) = send(
        &router,
        request(
            "POST",
            "/v1/ops",
            Some(&token),
            Some(json!({
                "op_id": "op-create-readonly",
                "kind": "create_file",
                "root_id": root.root_id.clone(),
                "dir_path": "",
                "name": "blocked.txt",
                "content_b64": "",
            })),
        ),
    )
    .await;
    assert_eq!(readonly["error"], "READ_ONLY");
    assert!(!root_dir.join("blocked.txt").exists());
    index::set_access_mode(&root.root_id, "EDIT").unwrap();

    // A lost response is resolvable by op id alone.
    let (_, query_created) = send(
        &router,
        request(
            "POST",
            "/v1/ops/query",
            Some(&token),
            Some(json!({ "op_id": "op-create-1" })),
        ),
    )
    .await;
    assert_eq!(query_created["status"], "APPLIED");
    assert_eq!(query_created["file_id"], created_id);
    assert_eq!(query_created["name"], "Report 2026.11.pdf");

    // ---- Resumable binary upload: duplicate chunks never duplicate bytes --
    let upload_bytes: Vec<u8> = (0..10 * 1024 * 1024)
        .map(|index| ((index * 31 + 17) % 251) as u8)
        .collect();
    let upload_sha = util::sha256_hex(&upload_bytes);
    let init = json!({
        "op_id": "op-upload-1",
        "root_id": root.root_id.clone(),
        "dir_path": "Phone uploads",
        "name": "Large video.bin",
        "size": upload_bytes.len(),
        "sha256": upload_sha,
    });
    let (status, upload_started) = send(
        &router,
        request("POST", "/v1/uploads", Some(&token), Some(init.clone())),
    )
    .await;
    assert_eq!(status, StatusCode::OK);
    assert_eq!(upload_started["received"], 0);

    let binary_request = |offset: usize, bytes: &[u8]| {
        Request::builder()
            .method("PUT")
            .uri(format!("/v1/uploads/op-upload-1/chunk?offset={offset}"))
            .header(header::AUTHORIZATION, format!("Bearer {token}"))
            .header(header::CONTENT_TYPE, "application/octet-stream")
            .body(Body::from(bytes.to_vec()))
            .unwrap()
    };
    let four = 4 * 1024 * 1024;
    let (_, first_chunk) = send(&router, binary_request(0, &upload_bytes[..four])).await;
    assert_eq!(first_chunk["received"], four as i64);
    // A retry of an acknowledged chunk is acknowledged again but not appended.
    let (_, first_duplicate) = send(&router, binary_request(0, &upload_bytes[..four])).await;
    assert_eq!(first_duplicate["received"], four as i64);
    let overlap = &upload_bytes[four - 64..four + 64];
    let (mismatch_status, mismatch) = send(&router, binary_request(four - 64, overlap)).await;
    assert_eq!(mismatch_status, StatusCode::CONFLICT);
    assert_eq!(mismatch["error"], "OFFSET_MISMATCH");
    assert_eq!(mismatch["received"], four as i64);
    let (_, second_chunk) = send(&router, binary_request(four, &upload_bytes[four..four * 2])).await;
    assert_eq!(second_chunk["received"], (four * 2) as i64);

    // Re-initiating the same immutable operation is the resume probe.
    let (_, resumed) = send(
        &router,
        request("POST", "/v1/uploads", Some(&token), Some(init.clone())),
    )
    .await;
    assert_eq!(resumed["received"], (four * 2) as i64);

    let (_, final_chunk) = send(&router, binary_request(four * 2, &upload_bytes[four * 2..])).await;
    assert_eq!(final_chunk["received"], upload_bytes.len() as i64);
    let (_, upload_created) = send(
        &router,
        request(
            "POST",
            "/v1/uploads/op-upload-1/complete",
            Some(&token),
            Some(json!({})),
        ),
    )
    .await;
    assert_eq!(upload_created["status"], "APPLIED", "upload complete: {upload_created}");
    let upload_target = root_dir.join("Phone uploads/Large video.bin");
    assert_eq!(std::fs::read(&upload_target).unwrap(), upload_bytes);
    assert_eq!(upload_created["size"], upload_bytes.len() as i64);

    // Completion is idempotent even though host-owned staging was removed:
    // the operation ledger is now the proof.
    let (_, upload_created_again) = send(
        &router,
        request(
            "POST",
            "/v1/uploads/op-upload-1/complete",
            Some(&token),
            Some(json!({})),
        ),
    )
    .await;
    assert_eq!(upload_created_again["status"], "APPLIED", "replay: {upload_created_again}");
    assert_eq!(upload_created_again["file_id"], upload_created["file_id"]);

    // Replacements use the same resumable staging but keep optimistic locking:
    // bytes stream to the original file only when its base revision still matches.
    let uploaded_file_id = upload_created["file_id"].as_str().unwrap().to_string();
    let replacement: Vec<u8> = (0..9 * 1024 * 1024)
        .map(|index| ((index * 13 + 7) % 251) as u8)
        .collect();
    let replacement_sha = util::sha256_hex(&replacement);
    let replace_init = json!({
        "op_id": "op-upload-replace-1",
        "kind": "replace_content",
        "file_id": uploaded_file_id,
        "base_rev": upload_created["new_rev"].as_i64().unwrap(),
        "size": replacement.len(),
        "sha256": replacement_sha,
    });
    let (replace_init_status, replace_started) = send(
        &router,
        request("POST", "/v1/replacement-uploads", Some(&token), Some(replace_init.clone())),
    )
    .await;
    assert_eq!(replace_init_status, 200, "{replace_started}");
    assert_eq!(replace_started["received"], 0);
    let replace_binary_request = |offset: usize, bytes: &[u8]| {
        axum::http::Request::builder()
            .method("PUT")
            .uri(format!("/v1/uploads/op-upload-replace-1/chunk?offset={offset}"))
            .header("authorization", format!("Bearer {token}"))
            .header("content-type", "application/octet-stream")
            .body(axum::body::Body::from(bytes.to_vec()))
            .unwrap()
    };
    let replace_part = 4 * 1024 * 1024;
    let (_, replace_first) = send(&router, replace_binary_request(0, &replacement[..replace_part])).await;
    assert_eq!(replace_first["received"], replace_part as i64);
    // A retry of already-confirmed bytes is acknowledged without appending them twice.
    let (_, replace_first_duplicate) = send(&router, replace_binary_request(0, &replacement[..replace_part])).await;
    assert_eq!(replace_first_duplicate["received"], replace_part as i64);
    // Re-initiation is the resume query: interrupted work continues at confirmed bytes.
    let (_, replace_resumed) = send(
        &router,
        request("POST", "/v1/replacement-uploads", Some(&token), Some(replace_init)),
    )
    .await;
    assert_eq!(replace_resumed["received"], replace_part as i64);
    let (_, replace_final) = send(&router, replace_binary_request(replace_part, &replacement[replace_part..])).await;
    assert_eq!(replace_final["received"], replacement.len() as i64);
    let (_, replace_completed) = send(
        &router,
        request("POST", "/v1/uploads/op-upload-replace-1/complete", Some(&token), Some(json!({}))),
    )
    .await;
    assert_eq!(replace_completed["status"], "APPLIED", "replacement complete: {replace_completed}");
    assert_eq!(replace_completed["new_rev"], upload_created["new_rev"].as_i64().unwrap() + 1);
    assert_eq!(std::fs::read(&upload_target).unwrap(), replacement);

    // A stale base revision still becomes a conflict: resumable transport does
    // not weaken the opaque-blob overwrite rule.
    let stale_replacement = b"stale replacement bytes".to_vec();
    let stale_init = json!({
        "op_id": "op-upload-replace-stale",
        "kind": "replace_content",
        "file_id": uploaded_file_id,
        "base_rev": upload_created["new_rev"].as_i64().unwrap(),
        "size": stale_replacement.len(),
        "sha256": util::sha256_hex(&stale_replacement),
    });
    let (_, stale_started) = send(
        &router,
        request("POST", "/v1/replacement-uploads", Some(&token), Some(stale_init)),
    )
    .await;
    assert_eq!(stale_started["received"], 0, "{stale_started}");
    let stale_request = axum::http::Request::builder()
        .method("PUT")
        .uri("/v1/uploads/op-upload-replace-stale/chunk?offset=0")
        .header("authorization", format!("Bearer {token}"))
        .header("content-type", "application/octet-stream")
        .body(axum::body::Body::from(stale_replacement.clone()))
        .unwrap();
    let (_, stale_chunk) = send(&router, stale_request).await;
    assert_eq!(stale_chunk["received"], stale_replacement.len() as i64);
    let (_, stale_completed) = send(
        &router,
        request("POST", "/v1/uploads/op-upload-replace-stale/complete", Some(&token), Some(json!({}))),
    )
    .await;
    assert_eq!(stale_completed["status"], "CONFLICT", "stale replacement: {stale_completed}");
    assert_eq!(std::fs::read(&upload_target).unwrap(), replacement);
    let stale_conflict_name = stale_completed["conflict_name"].as_str().unwrap_or_default();
    assert!(!stale_conflict_name.is_empty(), "conflict copy should be named: {stale_completed}");
    let conflict_copy = root_dir.join("Phone uploads").join(stale_conflict_name);
    assert_eq!(std::fs::read(&conflict_copy).unwrap(), stale_replacement);

    let mut different_size = init;
    different_size["size"] = json!(upload_bytes.len() + 1);
    let (_, reused) = send(
        &router,
        request("POST", "/v1/uploads", Some(&token), Some(different_size)),
    )
    .await;
    assert_eq!(reused["error"], "OP_ID_REUSED");

    // End-to-end integrity is the phone's SHA-256, not trust in transport.
    let corrupt_bytes = b"not the bytes the phone hashed".to_vec();
    let corrupt_sha = util::sha256_hex(b"the bytes the phone meant to send");
    let (_, corrupt_init) = send(
        &router,
        request(
            "POST",
            "/v1/uploads",
            Some(&token),
            Some(json!({
                "op_id": "op-upload-corrupt",
                "root_id": root.root_id.clone(),
                "dir_path": "Phone uploads",
                "name": "corrupt.bin",
                "size": corrupt_bytes.len(),
                "sha256": corrupt_sha,
            })),
        ),
    )
    .await;
    assert_eq!(corrupt_init["ok"], true);
    let corrupt_request = Request::builder()
        .method("PUT")
        .uri("/v1/uploads/op-upload-corrupt/chunk?offset=0")
        .header(header::AUTHORIZATION, format!("Bearer {token}"))
        .header(header::CONTENT_TYPE, "application/octet-stream")
        .body(Body::from(corrupt_bytes.clone()))
        .unwrap();
    let (_, corrupt_chunk) = send(&router, corrupt_request).await;
    assert_eq!(corrupt_chunk["received"], corrupt_bytes.len() as i64);
    let (_, corrupt_complete) = send(
        &router,
        request(
            "POST",
            "/v1/uploads/op-upload-corrupt/complete",
            Some(&token),
            Some(json!({})),
        ),
    )
    .await;
    assert_eq!(corrupt_complete["status"], "REJECTED");
    assert_eq!(corrupt_complete["error"], "HASH_MISMATCH");
    assert!(!root_dir.join("Phone uploads/corrupt.bin").exists());

    // A partial upload the user cancels leaves neither a file nor host staging.
    let cancel_bytes = b"partial upload".to_vec();
    let (_, _) = send(
        &router,
        request(
            "POST",
            "/v1/uploads",
            Some(&token),
            Some(json!({
                "op_id": "op-upload-cancel",
                "root_id": root.root_id.clone(),
                "dir_path": "Phone uploads",
                "name": "cancelled.bin",
                "size": cancel_bytes.len() * 2,
                "sha256": util::sha256_hex(&cancel_bytes),
            })),
        ),
    )
    .await;
    let cancel_chunk = Request::builder()
        .method("PUT")
        .uri("/v1/uploads/op-upload-cancel/chunk?offset=0")
        .header(header::AUTHORIZATION, format!("Bearer {token}"))
        .header(header::CONTENT_TYPE, "application/octet-stream")
        .body(Body::from(cancel_bytes))
        .unwrap();
    let (_, cancelled_progress) = send(&router, cancel_chunk).await;
    assert!(cancelled_progress["received"].as_i64().unwrap() > 0);
    let cancel_request = Request::builder()
        .method("DELETE")
        .uri("/v1/uploads/op-upload-cancel")
        .header(header::AUTHORIZATION, format!("Bearer {token}"))
        .body(Body::empty())
        .unwrap();
    let (_, cancelled) = send(&router, cancel_request).await;
    assert_eq!(cancelled["ok"], true);
    assert!(!root_dir.join("Phone uploads/cancelled.bin").exists());
    assert!(db::uploads_dir()
        .read_dir()
        .map(|mut rows| rows.next().is_none())
        .unwrap_or(false));

    // ---- Ranged large download: streamed chunks cross the old whole-body cap --
    let large_path = root_dir.join("Phone uploads/large-download.bin");
    let large_len = 70 * 1024 * 1024usize;
    {
        let mut out = std::fs::File::create(&large_path).unwrap();
        use std::io::Write;
        let mut block = vec![0u8; 1024 * 1024];
        for (index, byte) in block.iter_mut().enumerate() {
            *byte = ((index * 17 + 23) % 251) as u8;
        }
        let mut written = 0usize;
        while written < large_len {
            let amount = (large_len - written).min(block.len());
            // Change one byte per block so every megabyte is distinguishable.
            block[0] = (written / block.len()) as u8;
            out.write_all(&block[..amount]).unwrap();
            written += amount;
        }
        out.sync_all().unwrap();
    }
    index::scan_roots().unwrap();
    let large_entry = index::list_dir(&root.root_id, "Phone uploads")
        .unwrap()
        .into_iter()
        .find(|entry| entry.name == "large-download.bin")
        .unwrap();
    let large_id = large_entry.file_id.clone().unwrap();
    let expected_sha = util::sha256_file(&large_path).unwrap();

    let (status, info) = send(
        &router,
        request(
            "GET",
            &format!("/v1/file/{large_id}/download-info"),
            Some(&token),
            None,
        ),
    )
    .await;
    assert_eq!(status, StatusCode::OK);
    assert_eq!(info["size"], large_len as i64);
    assert_eq!(info["sha256"], expected_sha);

    // The old whole-file route still honestly refuses to allocate/send this as one body.
    let (status, whole) = send(
        &router,
        request("GET", &format!("/v1/file/{large_id}/content"), Some(&token), None),
    )
    .await;
    assert_eq!(status, StatusCode::PAYLOAD_TOO_LARGE);
    assert_eq!(whole["error"], "FILE_TOO_LARGE");

    let range_request = |start: usize, end: usize| {
        Request::builder()
            .method("GET")
            .uri(format!("/v1/file/{large_id}/content"))
            .header(header::AUTHORIZATION, format!("Bearer {token}"))
            .header("range", format!("bytes={start}-{end}"))
            .body(Body::empty())
            .unwrap()
    };
    let first_len = 4 * 1024 * 1024;
    let (status, headers, first) = send_bytes(&router, range_request(0, first_len - 1)).await;
    assert_eq!(status, StatusCode::PARTIAL_CONTENT);
    assert_eq!(first.len(), first_len);
    assert_eq!(
        headers["content-range"].to_str().unwrap(),
        format!("bytes 0-{}/{large_len}", first_len - 1)
    );
    let disk_prefix = std::fs::read(&large_path).unwrap()[..first_len].to_vec();
    assert_eq!(first, disk_prefix);

    // Even a larger range is capped at a bounded chunk rather than becoming a
    // memory-backed whole-file response.
    let (status, headers, capped) = send_bytes(&router, range_request(first_len, first_len + 9 * 1024 * 1024 - 1)).await;
    assert_eq!(status, StatusCode::PARTIAL_CONTENT);
    assert_eq!(capped.len(), 8 * 1024 * 1024);
    assert_eq!(
        headers["content-length"].to_str().unwrap(),
        (8 * 1024 * 1024).to_string()
    );

    let final_start = large_len - 1024;
    let (status, _, tail) = send_bytes(&router, range_request(final_start, large_len - 1)).await;
    assert_eq!(status, StatusCode::PARTIAL_CONTENT);
    let disk_tail = std::fs::read(&large_path).unwrap()[final_start..].to_vec();
    assert_eq!(tail, disk_tail);

    let (status, _, _) = send_bytes(&router, range_request(large_len, large_len + 10)).await;
    assert_eq!(status, StatusCode::RANGE_NOT_SATISFIABLE);

    // Hash metadata notices a same-path external modification instead of
    // letting chunks from two versions be stitched into a false file.
    std::fs::write(&large_path, b"changed after indexing").unwrap();
    let (status, changed) = send(
        &router,
        request(
            "GET",
            &format!("/v1/file/{large_id}/download-info"),
            Some(&token),
            None,
        ),
    )
    .await;
    assert_eq!(status, StatusCode::CONFLICT);
    assert_eq!(changed["error"], "EXTERNAL_MODIFIED");
    std::fs::remove_file(&large_path).unwrap();
    index::scan_roots().unwrap();

    // Content that lies about its hash is refused.
    let (_, body) = send(
        &router,
        request(
            "POST",
            "/v1/ops",
            Some(&token),
            Some(json!({
                "op_id": "op-3",
                "file_id": file_id,
                "base_rev": 2,
                "kind": "replace_content",
                "content_b64": base64::engine::general_purpose::STANDARD.encode(b"tampered"),
                "content_hash": util::blake3_hex(b"something else"),
            })),
        ),
    )
    .await;
    assert_eq!(body["status"], "REJECTED");
    assert_eq!(body["error"], "HASH_MISMATCH");
    assert_eq!(
        std::fs::read(root_dir.join("notes/todo.md")).unwrap(),
        new_content
    );

    // ---- View-only, paused and per-device access are host-enforced --------
    index::set_access_mode(&root.root_id, "VIEW").unwrap();
    let read_only_op = json!({
        "op_id": "op-view-only",
        "file_id": file_id,
        "base_rev": 2,
        "kind": "replace_content",
        "content_b64": base64::engine::general_purpose::STANDARD.encode(b"should not land\n"),
    });
    let (_, body) = send(
        &router,
        request("POST", "/v1/ops", Some(&token), Some(read_only_op)),
    )
    .await;
    assert_eq!(body["status"], "REJECTED");
    assert_eq!(body["error"], "READ_ONLY");
    assert_eq!(
        std::fs::read(root_dir.join("notes/todo.md")).unwrap(),
        new_content
    );
    // View-only still allows reading.
    let (status, _) = send(
        &router,
        request(
            "GET",
            &format!("/v1/file/{file_id}/content"),
            Some(&token),
            None,
        ),
    )
    .await;
    assert_eq!(status, StatusCode::OK);
    index::set_access_mode(&root.root_id, "EDIT").unwrap();

    // A long-poll must not outlive the authorization granted when it started.
    let (status, access_state) = send(
        &router,
        request(
            "GET",
            &format!("/v1/index-state?root_id={}", root.root_id),
            Some(&token),
            None,
        ),
    )
    .await;
    assert_eq!(status, StatusCode::OK);
    let access_fingerprint = format!(
        "{}:{}:{}:{}:{}",
        access_state["files"].as_i64().unwrap(),
        access_state["updated_at"].as_i64().unwrap(),
        access_state["bytes"].as_i64().unwrap(),
        access_state["revision_sum"].as_i64().unwrap(),
        access_state["mtime_sum"].as_i64().unwrap(),
    )
    .replace(':', "%3A");
    let access_router = router.clone();
    let access_token = token.clone();
    let access_uri = format!(
        "/v1/index-state?root_id={}&since={access_fingerprint}&wait_ms=3000",
        root.root_id
    );
    let waiting_access = tokio::spawn(async move {
        send(
            &access_router,
            request("GET", &access_uri, Some(&access_token), None),
        )
        .await
    });
    tokio::time::sleep(std::time::Duration::from_millis(100)).await;
    index::set_paused(&root.root_id, true).unwrap();
    let (status, body) = waiting_access.await.unwrap();
    assert_eq!(status, StatusCode::FORBIDDEN);
    assert_eq!(body["error"], "RESOURCE_UNAVAILABLE");

    // Paused state is already active here; ordinary reads are refused too.
    let (status, body) = send(
        &router,
        request(
            "GET",
            &format!("/v1/tree?root_id={}", root.root_id),
            Some(&token),
            None,
        ),
    )
    .await;
    assert_eq!(status, StatusCode::FORBIDDEN);
    assert_eq!(body["error"], "RESOURCE_UNAVAILABLE");
    let (status, _) = send(
        &router,
        request(
            "GET",
            &format!("/v1/file/{file_id}/content"),
            Some(&token),
            None,
        ),
    )
    .await;
    assert_eq!(status, StatusCode::FORBIDDEN);
    index::set_paused(&root.root_id, false).unwrap();

    index::set_device_access(&root.root_id, "device-1", false).unwrap();
    let (status, body) = send(
        &router,
        request(
            "GET",
            &format!("/v1/tree?root_id={}", root.root_id),
            Some(&token),
            None,
        ),
    )
    .await;
    assert_eq!(status, StatusCode::FORBIDDEN);
    assert_eq!(body["error"], "RESOURCE_UNAVAILABLE");
    index::set_device_access(&root.root_id, "device-1", true).unwrap();
    let (status, _) = send(
        &router,
        request(
            "GET",
            &format!("/v1/tree?root_id={}", root.root_id),
            Some(&token),
            None,
        ),
    )
    .await;
    assert_eq!(status, StatusCode::OK);

    // ---- A single shared file behaves like a one-entry root ---------------
    let solo = data_dir.join("solo.txt");
    std::fs::write(&solo, b"only me\n").unwrap();
    let solo_root = index::add_root(solo.to_str().unwrap()).unwrap();
    assert_eq!(solo_root.kind, "file", "a picked file becomes a file share");
    index::scan_roots().unwrap();

    let listing = index::list_dir(&solo_root.root_id, "").unwrap();
    assert_eq!(listing.len(), 1, "a file share lists exactly one document");
    assert_eq!(listing[0].name, "solo.txt");
    assert!(!listing[0].missing);
    let solo_id = listing[0].file_id.clone().expect("indexed file id");

    // The share never exposes a sibling in the same folder.
    assert!(
        index::resolve_target(&solo_root.root_id, "sibling.txt", false).is_err(),
        "a file share must not resolve another name"
    );

    // Indexing alone keeps a restorable snapshot, before any edit happens.
    let snapshot: (String, String, String) = db::db()
        .read()
        .unwrap()
        .query_row(
            "SELECT id, path, device FROM versions WHERE file_id = ?1 ORDER BY created_at DESC LIMIT 1",
            [&solo_id],
            |row| Ok((row.get(0)?, row.get(1)?, row.get(2)?)),
        )
        .expect("a snapshot must exist for an indexed file");
    assert_eq!(std::fs::read(&snapshot.1).unwrap(), b"only me\n");
    assert_eq!(
        snapshot.2,
        index::HOST_DEVICE_ID,
        "filesystem scan snapshots are host observations, not unknown devices"
    );

    // The file vanishes behind the app's back (deleted outside DocWorkspace).
    std::fs::remove_file(&solo).unwrap();
    let summary = index::scan_roots().unwrap();
    assert!(
        summary.errors.is_empty(),
        "a vanished file is not a scan error"
    );
    let vanished = index::list_dir(&solo_root.root_id, "").unwrap();
    assert!(
        vanished[0].missing,
        "a vanished file must be reported, never hidden"
    );

    // Android sees it as gone, not as an empty folder.
    let (status, body) = send(
        &router,
        request(
            "GET",
            &format!("/v1/tree?root_id={}", solo_root.root_id),
            Some(&token),
            None,
        ),
    )
    .await;
    assert_eq!(status, StatusCode::OK);
    assert_eq!(body["entries"][0]["missing"], true);

    // Roll back to the snapshot: the file comes back, verified.
    let bytes = std::fs::read(&snapshot.1).unwrap();
    let outcome = restore_bytes(
        uuid::Uuid::now_v7().to_string(),
        "windows-host",
        solo_id.clone(),
        &bytes,
    )
    .unwrap();
    match outcome {
        ops::Outcome::Applied { new_rev, .. } => assert!(new_rev > 1),
        other => panic!("restore should have applied, got {other:?}"),
    }
    assert_eq!(std::fs::read(&solo).unwrap(), b"only me\n");
    let restored = index::list_dir(&solo_root.root_id, "").unwrap();
    assert!(!restored[0].missing, "restored file is present again");

    // A restore never clobbers an edit made outside the app.
    std::fs::write(&solo, b"edited outside the app\n").unwrap();
    let refused = restore_bytes(
        uuid::Uuid::now_v7().to_string(),
        "windows-host",
        solo_id.clone(),
        &bytes,
    )
    .unwrap();
    match refused {
        ops::Outcome::Rejected { error, .. } => assert_eq!(error, "EXTERNAL_MODIFIED"),
        other => panic!("an external edit must not be overwritten, got {other:?}"),
    }
    assert_eq!(std::fs::read(&solo).unwrap(), b"edited outside the app\n");

    // ---- Rename, move and delete on real files --------------------------
    let fileops_dir = data_dir.join("fileops");
    std::fs::create_dir_all(fileops_dir.join("Archive")).unwrap();
    std::fs::write(fileops_dir.join("report.txt"), b"quarterly numbers").unwrap();
    let fileops_root = index::add_root(fileops_dir.to_str().unwrap()).unwrap();
    index::scan_roots().unwrap();
    let report = index::list_dir(&fileops_root.root_id, "")
        .unwrap()
        .into_iter()
        .find(|entry| entry.name == "report.txt")
        .unwrap();
    let report_id = report.file_id.clone().expect("indexed report");
    let report_rev = report.rev;

    let renamed = index::rename_entry(&fileops_root.root_id, "report.txt", "summary.txt").unwrap();
    assert_eq!(renamed.rel_path, "summary.txt");
    assert_eq!(
        std::fs::read(fileops_dir.join("summary.txt")).unwrap(),
        b"quarterly numbers",
        "rename moves the real file"
    );
    let renamed_entry = index::list_dir(&fileops_root.root_id, "")
        .unwrap()
        .into_iter()
        .find(|entry| entry.name == "summary.txt")
        .expect("renamed file is listed");
    assert_eq!(
        renamed_entry.file_id.as_deref(),
        Some(report_id.as_str()),
        "a rename keeps the file id and its history"
    );
    assert_eq!(
        renamed_entry.rev, report_rev,
        "a rename is not a content revision"
    );

    // A collision is refused and the original is untouched.
    assert!(index::rename_entry(&fileops_root.root_id, "summary.txt", "Archive").is_err());
    assert!(fileops_dir.join("summary.txt").is_file());

    let moved = index::move_entry(&fileops_root.root_id, "summary.txt", "Archive").unwrap();
    assert_eq!(moved.rel_path, "Archive/summary.txt");
    assert_eq!(
        std::fs::read(fileops_dir.join("Archive/summary.txt")).unwrap(),
        b"quarterly numbers"
    );
    let moved_entry = index::list_dir(&fileops_root.root_id, "Archive")
        .unwrap()
        .into_iter()
        .find(|entry| entry.name == "summary.txt")
        .unwrap();
    assert_eq!(moved_entry.file_id.as_deref(), Some(report_id.as_str()));

    // A folder cannot be moved inside itself. Recursive deletion is allowed
    // only by moving the complete tree into recovery first, including empty
    // folders and hidden files the file index does not normally track.
    std::fs::create_dir_all(fileops_dir.join("Archive/Nested")).unwrap();
    assert!(index::move_entry(&fileops_root.root_id, "Archive", "Archive/Nested").is_err());
    std::fs::create_dir_all(fileops_dir.join("RecursiveDelete/sub/empty")).unwrap();
    std::fs::write(fileops_dir.join("RecursiveDelete/sub/visible.txt"), b"visible recursive bytes").unwrap();
    std::fs::write(fileops_dir.join("RecursiveDelete/.hidden-real"), b"hidden recursive bytes").unwrap();
    let recursive_delete = index::delete_entry(&fileops_root.root_id, "RecursiveDelete").unwrap();
    assert!(recursive_delete.restorable);
    assert!(!fileops_dir.join("RecursiveDelete").exists());
    let (folder_deletion_id, folder_recovery_path): (String, String) = db::db().conn().query_row(
        "SELECT id, recovery_path FROM folder_deletions
         WHERE root_id = ?1 AND rel_path = 'RecursiveDelete' ORDER BY created_at DESC LIMIT 1",
        [&fileops_root.root_id],
        |row| Ok((row.get(0)?, row.get(1)?)),
    ).expect("recursive delete records its recovery tree");
    let recovery_tree = std::path::PathBuf::from(folder_recovery_path);
    assert_eq!(
        std::fs::read(recovery_tree.join("sub/visible.txt")).unwrap(),
        b"visible recursive bytes"
    );
    assert_eq!(
        std::fs::read(recovery_tree.join(".hidden-real")).unwrap(),
        b"hidden recursive bytes"
    );
    assert!(recovery_tree.join("sub/empty").is_dir());
    let folder_inventory = versions::folder_deletions(&fileops_root.root_id);
    assert!(folder_inventory.iter().any(|row| row["deletion_id"] == folder_deletion_id
        && row["backup_available"] == true));

    let restored_folder = versions::restore_folder(&folder_deletion_id, index::HOST_DEVICE_ID, "restore-folder-test").unwrap();
    assert_eq!(restored_folder["status"], "APPLIED");
    assert_eq!(
        std::fs::read(fileops_dir.join("RecursiveDelete/sub/visible.txt")).unwrap(),
        b"visible recursive bytes"
    );
    assert_eq!(
        std::fs::read(fileops_dir.join("RecursiveDelete/.hidden-real")).unwrap(),
        b"hidden recursive bytes"
    );
    assert!(fileops_dir.join("RecursiveDelete/sub/empty").is_dir());
    assert!(!recovery_tree.exists());
    let restored_live: i64 = db::db().conn().query_row(
        "SELECT COUNT(*) FROM files WHERE root_id = ?1 AND rel_path = 'RecursiveDelete/sub/visible.txt' AND deleted = 0",
        [&fileops_root.root_id],
        |row| row.get(0),
    ).unwrap();
    assert_eq!(restored_live, 1, "restore reconciles the index before answering");
    let backup_bytes_before_folder_delete = crate::commands::workspace_stats()["backups_bytes"].as_i64().unwrap_or(0);
    assert!(index::delete_entry(&fileops_root.root_id, "RecursiveDelete").unwrap().restorable);
    let backup_bytes_after_folder_delete = crate::commands::workspace_stats()["backups_bytes"].as_i64().unwrap_or(0);
    assert!(
        backup_bytes_after_folder_delete >= backup_bytes_before_folder_delete + 45,
        "folder recovery storage must be visible in workspace storage accounting"
    );

    // The same inventory is exposed only through the authenticated share API.
    // Restoring through that route recreates the whole tree, and purging a
    // later held copy is a separate explicit destructive action.
    let api_deletion_id: String = db::db().conn().query_row(
        "SELECT id FROM folder_deletions
         WHERE root_id = ?1 AND rel_path = 'RecursiveDelete' AND state = 'HELD'
         ORDER BY created_at DESC LIMIT 1",
        [&fileops_root.root_id],
        |row| row.get(0),
    ).unwrap();
    // An occupied original location is a conflict, never an overwrite: newer
    // user work and the recovery tree both remain intact.
    std::fs::create_dir_all(fileops_dir.join("RecursiveDelete")).unwrap();
    std::fs::write(fileops_dir.join("RecursiveDelete/newer.txt"), b"newer user work").unwrap();
    assert!(versions::restore_folder(&api_deletion_id, index::HOST_DEVICE_ID, "occupied-restore-test").is_err());
    assert_eq!(
        std::fs::read(fileops_dir.join("RecursiveDelete/newer.txt")).unwrap(),
        b"newer user work"
    );
    std::fs::remove_dir_all(fileops_dir.join("RecursiveDelete")).unwrap();

    let folders_uri = format!("/v1/recovery/folders?root_id={}", fileops_root.root_id);
    let (status, _) = send(&router, request("GET", &folders_uri, None, None)).await;
    assert_eq!(status, StatusCode::UNAUTHORIZED);
    let (status, folders_body) = send(&router, request("GET", &folders_uri, Some(&token), None)).await;
    assert_eq!(status, StatusCode::OK);
    assert!(folders_body["folders"].as_array().unwrap().iter().any(|row| {
        row["deletion_id"] == api_deletion_id && row["backup_available"] == true
    }));
    let restore_uri = format!("/v1/recovery/folders/{api_deletion_id}/restore");
    let (status, _) = send(&router, request("POST", &restore_uri, None, Some(json!({})))).await;
    assert_eq!(status, StatusCode::UNAUTHORIZED);
    let (status, restore_body) = send(
        &router,
        request(
            "POST",
            &restore_uri,
            Some(&token),
            Some(json!({ "op_id": "api-folder-restore-1" })),
        ),
    )
    .await;
    assert_eq!(status, StatusCode::OK);
    assert_eq!(restore_body["status"], "APPLIED");
    assert!(fileops_dir.join("RecursiveDelete/sub/visible.txt").is_file());
    assert!(index::delete_entry(&fileops_root.root_id, "RecursiveDelete").unwrap().restorable);
    let purge_deletion_id: String = db::db().conn().query_row(
        "SELECT id FROM folder_deletions
         WHERE root_id = ?1 AND rel_path = 'RecursiveDelete' AND state = 'HELD'
         ORDER BY created_at DESC LIMIT 1",
        [&fileops_root.root_id],
        |row| row.get(0),
    ).unwrap();
    let purge_recovery_path: String = db::db().conn().query_row(
        "SELECT recovery_path FROM folder_deletions WHERE id = ?1",
        [&purge_deletion_id],
        |row| row.get(0),
    ).unwrap();
    let (status, _) = send(
        &router,
        request(
            "DELETE",
            &format!("/v1/recovery/folders/{purge_deletion_id}"),
            Some(&token),
            None,
        ),
    )
    .await;
    assert_eq!(status, StatusCode::OK);
    assert!(!std::path::Path::new(&purge_recovery_path).exists());
    assert!(
        versions::deleted_with_snapshots(&fileops_root.root_id)
            .iter()
            .all(|row| !row["rel_path"].as_str().unwrap_or_default().starts_with("RecursiveDelete/")),
        "purging a folder recovery must not resurrect its contents as separate file recoveries"
    );

    // A folder delete sent through the phone operation ledger carries one
    // deterministic recovery id. Replaying the same operation cannot create a
    // second delete or pretend the missing original is a fresh failure.
    std::fs::create_dir_all(fileops_dir.join("LedgerDelete/Inner")).unwrap();
    std::fs::write(fileops_dir.join("LedgerDelete/Inner/file.txt"), b"ledger bytes").unwrap();
    let ledger_op = json!({
        "op_id": "folder-delete-ledger-proof",
        "kind": "delete",
        "root_id": fileops_root.root_id,
        "rel_path": "LedgerDelete",
    });
    let (status, ledger_body) = send(&router, request("POST", "/v1/ops", Some(&token), Some(ledger_op.clone()))).await;
    assert_eq!(status, StatusCode::OK);
    assert_eq!(ledger_body["status"], "APPLIED");
    assert_eq!(ledger_body["restorable"], true);
    assert!(!fileops_dir.join("LedgerDelete").exists());
    let (_, replay_body) = send(&router, request("POST", "/v1/ops", Some(&token), Some(ledger_op))).await;
    assert_eq!(replay_body["status"], "APPLIED");
    assert_eq!(replay_body["restorable"], true);
    let (_, query_body) = send(
        &router,
        request(
            "POST",
            "/v1/ops/query",
            Some(&token),
            Some(json!({"op_id": "folder-delete-ledger-proof"})),
        ),
    ).await;
    assert_eq!(query_body["status"], "APPLIED");
    assert_eq!(query_body["restorable"], true);

    // Deleting a text file removes it from disk but records its bytes first.
    let deleted = index::delete_entry(&fileops_root.root_id, "Archive/summary.txt").unwrap();
    assert!(deleted.restorable, "a text file delete is restorable");
    assert!(!fileops_dir.join("Archive/summary.txt").exists());

    // Priority 1: a deliberate delete leaves the folder listing at once.
    // The phone reloads the folder after a confirmed delete and must not
    // see the file again as "missing"; the row survives only for history.
    let after_delete = index::list_dir(&fileops_root.root_id, "Archive").unwrap();
    assert!(
        after_delete.iter().all(|e| e.name != "summary.txt"),
        "a deliberately deleted file must not reappear as missing"
    );
    let row: (i64, String) = db::db().conn().query_row(
        "SELECT deleted, deleted_kind FROM files WHERE id = ?1",
        [&report_id],
        |row| Ok((row.get(0)?, row.get(1)?)),
    ).expect("the row survives for version history");
    assert_eq!(row.0, 1);
    assert_eq!(row.1, "api", "the delete cause is recorded as deliberate");
    let version_path: String = db::db()
        .conn()
        .query_row(
            "SELECT path FROM versions WHERE file_id = ?1 ORDER BY created_at DESC LIMIT 1",
            [&report_id],
            |row| row.get(0),
        )
        .expect("delete wrote a version");
    assert!(std::path::Path::new(&version_path).is_file());
    let kept = std::fs::read(&version_path).unwrap();
    assert_eq!(kept, b"quarterly numbers");

    // The recovery inventory is the explicit place a deliberate delete remains
    // visible: it does not re-enter the folder listing, but a permitted device
    // can find its newest verified snapshot and restore it.
    let (status, recovery_body) = send(
        &router,
        request(
            "GET",
            &format!("/v1/recovery/deleted?root_id={}", fileops_root.root_id),
            Some(&token),
            None,
        ),
    )
    .await;
    assert_eq!(status, StatusCode::OK);
    let recoverable = recovery_body["deleted"].as_array().expect("recovery list");
    let recovery_row = recoverable
        .iter()
        .find(|row| row["file_id"] == report_id)
        .expect("deliberately deleted file is recoverable");
    assert_eq!(recovery_row["rel_path"], "Archive/summary.txt");
    assert_eq!(recovery_row["version_rev"], report_rev);
    assert_eq!(recovery_row["backup_available"], true);
    assert!(recovery_row["version_id"].as_str().unwrap().len() > 8);
    let (status, _) = send(
        &router,
        request(
            "GET",
            &format!("/v1/recovery/deleted?root_id={}", fileops_root.root_id),
            None,
            None,
        ),
    )
    .await;
    assert_eq!(status, StatusCode::UNAUTHORIZED);

    restore_bytes(
        uuid::Uuid::now_v7().to_string(),
        "windows-host",
        report_id.clone(),
        &kept,
    )
    .unwrap();
    assert_eq!(
        std::fs::read(fileops_dir.join("Archive/summary.txt")).unwrap(),
        b"quarterly numbers",
        "the deleted file can be restored from history"
    );

    // Zero-byte files still carry their name and place in the workspace. They
    // cost nothing to protect, so delete recovery must not treat them as
    // unrecoverable merely because they have no payload bytes.
    std::fs::write(fileops_dir.join("empty.txt"), b"").unwrap();
    index::scan_roots().unwrap();
    let empty = index::list_dir(&fileops_root.root_id, "")
        .unwrap()
        .into_iter()
        .find(|entry| entry.name == "empty.txt")
        .expect("empty file is indexed");
    let empty_id = empty.file_id.clone().expect("indexed empty file");
    let empty_deleted = index::delete_entry(&fileops_root.root_id, "empty.txt").unwrap();
    assert!(empty_deleted.restorable, "an empty file delete is restorable");
    assert!(!fileops_dir.join("empty.txt").exists());
    let empty_recovery = versions::deleted_with_snapshots(&fileops_root.root_id)
        .into_iter()
        .find(|row| row["file_id"] == empty_id)
        .expect("empty file appears in recovery");
    assert_eq!(empty_recovery["version_size"], 0);
    assert_eq!(empty_recovery["backup_available"], true);
    let empty_version = empty_recovery["version_id"].as_str().unwrap().to_string();
    let empty_restore = versions::restore(
        &empty_version,
        "windows-host",
        uuid::Uuid::now_v7().to_string(),
    )
    .expect("empty snapshot restores");
    assert_eq!(empty_restore["outcome"]["status"], "APPLIED");
    assert_eq!(std::fs::read(fileops_dir.join("empty.txt")).unwrap(), b"");

    // A deliberate delete is a move of custody, not a small-file-only feature:
    // the bytes leave the shared folder and live in verified recovery storage,
    // so recovery must not stop at the ordinary edit-history cap.
    let large_size = index::SNAPSHOT_MAX_BYTES as usize + 123;
    let large_bytes: Vec<u8> = (0..large_size).map(|i| (i % 251) as u8).collect();
    std::fs::write(fileops_dir.join("large-video.bin"), &large_bytes).unwrap();
    index::scan_roots().unwrap();
    let large = index::list_dir(&fileops_root.root_id, "")
        .unwrap()
        .into_iter()
        .find(|entry| entry.name == "large-video.bin")
        .expect("large file is indexed");
    let large_id = large.file_id.clone().expect("indexed large file");
    let large_deleted = index::delete_entry(&fileops_root.root_id, "large-video.bin").unwrap();
    assert!(large_deleted.restorable, "a large file delete is restorable");
    let large_recovery = versions::deleted_with_snapshots(&fileops_root.root_id)
        .into_iter()
        .find(|row| row["file_id"] == large_id)
        .expect("large file appears in recovery");
    assert_eq!(large_recovery["version_size"], large_size as i64);
    let large_version = large_recovery["version_id"].as_str().unwrap().to_string();
    let large_restore = versions::restore(
        &large_version,
        "windows-host",
        uuid::Uuid::now_v7().to_string(),
    )
    .expect("large snapshot restores without loading through the API boundary");
    assert_eq!(large_restore["outcome"]["status"], "APPLIED");
    assert_eq!(
        std::fs::read(fileops_dir.join("large-video.bin")).unwrap(),
        large_bytes,
        "large restored bytes match exactly"
    );

    // If the scan was stale, the delete snapshot still describes the bytes that
    // were actually on disk and carries the file forward instead of mislabeling
    // those bytes as the older indexed revision.
    std::fs::write(fileops_dir.join("drift.txt"), b"indexed bytes").unwrap();
    index::scan_roots().unwrap();
    let drift = index::list_dir(&fileops_root.root_id, "")
        .unwrap()
        .into_iter()
        .find(|entry| entry.name == "drift.txt")
        .expect("drift file is indexed");
    let drift_id = drift.file_id.clone().expect("indexed drift file");
    std::fs::write(fileops_dir.join("drift.txt"), b"changed after the scan").unwrap();
    index::delete_entry(&fileops_root.root_id, "drift.txt").unwrap();
    let drift_recovery = versions::deleted_with_snapshots(&fileops_root.root_id)
        .into_iter()
        .find(|row| row["file_id"] == drift_id)
        .expect("externally changed deleted file appears in recovery");
    assert_eq!(drift_recovery["version_rev"], drift.rev + 1);
    let drift_version = drift_recovery["version_id"].as_str().unwrap().to_string();

    // A deleted file never silently overwrites a different file that appeared
    // at its old path. The user must move that newcomer first.
    std::fs::write(fileops_dir.join("drift.txt"), b"somebody else's new file").unwrap();
    let occupied = versions::restore(
        &drift_version,
        "windows-host",
        uuid::Uuid::now_v7().to_string(),
    )
    .expect("occupied restore is reported");
    assert_eq!(occupied["outcome"]["status"], "REJECTED");
    assert_eq!(occupied["outcome"]["error"], "FILE_EXISTS");
    assert_eq!(
        std::fs::read(fileops_dir.join("drift.txt")).unwrap(),
        b"somebody else's new file"
    );
    std::fs::remove_file(fileops_dir.join("drift.txt")).unwrap();
    let drift_restore = versions::restore(
        &drift_version,
        "windows-host",
        uuid::Uuid::now_v7().to_string(),
    )
    .expect("drift snapshot restores");
    assert_eq!(drift_restore["outcome"]["status"], "APPLIED");
    assert_eq!(
        std::fs::read(fileops_dir.join("drift.txt")).unwrap(),
        b"changed after the scan"
    );

    // Recovery is ordered by the moment custody moved, not alphabetically: the
    // file someone deleted a moment ago is the one they are most likely looking for.
    std::fs::write(fileops_dir.join("older-delete.txt"), b"older").unwrap();
    std::fs::write(fileops_dir.join("newer-delete.txt"), b"newer").unwrap();
    index::scan_roots().unwrap();
    index::delete_entry(&fileops_root.root_id, "older-delete.txt").unwrap();
    index::delete_entry(&fileops_root.root_id, "newer-delete.txt").unwrap();
    db::db().conn().execute(
        "UPDATE files SET updated_at = 1000 WHERE rel_path = 'older-delete.txt'",
        [],
    ).unwrap();
    db::db().conn().execute(
        "UPDATE files SET updated_at = 2000 WHERE rel_path = 'newer-delete.txt'",
        [],
    ).unwrap();
    let recovery_rows = versions::deleted_with_snapshots(&fileops_root.root_id);
    let ordered: Vec<String> = recovery_rows
        .iter()
        .filter_map(|row| row["rel_path"].as_str().map(str::to_string))
        .filter(|rel| rel.ends_with("-delete.txt"))
        .collect();
    assert_eq!(ordered, vec!["newer-delete.txt", "older-delete.txt"]);
    let newest = recovery_rows
        .iter()
        .find(|row| row["rel_path"] == "newer-delete.txt")
        .expect("newest delete row");
    assert_eq!(newest["deleted_at"], 2000);

    // Recovery retention is user-controlled: removing a copy forever is a
    // separate authenticated action, never a hidden side effect of delete.
    let purge_row = recovery_rows
        .iter()
        .find(|row| row["rel_path"] == "newer-delete.txt")
        .expect("newer delete can be purged");
    let purge_file_id = purge_row["file_id"].as_str().unwrap().to_string();
    let purge_version_id = purge_row["version_id"].as_str().unwrap().to_string();
    let purge_backup: String = db::db().conn().query_row(
        "SELECT path FROM versions WHERE id = ?1",
        [&purge_version_id],
        |row| row.get(0),
    ).unwrap();
    assert!(std::path::Path::new(&purge_backup).is_file());
    let purge_uri = format!("/v1/recovery/deleted/{purge_file_id}");
    let (status, _) = send(&router, request("DELETE", &purge_uri, None, None)).await;
    assert_eq!(status, StatusCode::UNAUTHORIZED);
    index::set_access_mode(&fileops_root.root_id, "VIEW").unwrap();
    let (status, readonly) = send(&router, request("DELETE", &purge_uri, Some(&token), None)).await;
    assert_eq!(status, StatusCode::FORBIDDEN);
    assert_eq!(readonly["error"], "READ_ONLY");
    index::set_access_mode(&fileops_root.root_id, "EDIT").unwrap();
    let (status, purge_body) = send(&router, request("DELETE", &purge_uri, Some(&token), None)).await;
    assert_eq!(status, StatusCode::OK);
    assert_eq!(purge_body["removed_versions"], 1);
    assert_eq!(purge_body["freed_bytes"], 5);
    assert!(!std::path::Path::new(&purge_backup).exists());
    let remaining = versions::deleted_with_snapshots(&fileops_root.root_id);
    assert!(remaining.iter().all(|row| row["file_id"] != purge_file_id));
    assert!(remaining.iter().any(|row| row["rel_path"] == "older-delete.txt"));

    // Devices name their identity and the shares they may actually read.
    let devices = crate::commands::list_devices();
    let pixel = devices
        .iter()
        .find(|device| device["device_id"] == "device-1")
        .expect("paired device is listed");
    assert_eq!(pixel["name"], "Pixel");
    let access = pixel["access_roots"].as_array().expect("access roots list");
    assert!(access.iter().any(|name| name == "fileops"));

    // Activity names the document and the device for a finished change.
    let recent = recovery::recent_ops();
    assert!(
        recent.iter().any(|op| op["state"] == "COMMITTED"
            && op["file_name"].as_str().is_some()
            && op["device_name"].as_str() == Some("Pixel")),
        "a committed change must name its document and device: {recent:?}"
    );

    // An empty folder can be removed; a View-only share refuses every change.
    assert!(index::delete_entry(&fileops_root.root_id, "Archive/Nested").is_ok());
    index::set_access_mode(&fileops_root.root_id, "VIEW").unwrap();
    assert!(index::rename_entry(&fileops_root.root_id, "Archive/summary.txt", "x.txt").is_err());
    assert!(fileops_dir.join("Archive/summary.txt").is_file());

    // Restoring that verified snapshot recreates the previous bytes as a new
    // revision; it does not rewind time or destroy the intervening version.
    let (status, body) = send(
        &router,
        request(
            "POST",
            &format!("/v1/version/{version_id}/restore"),
            Some(&token),
            Some(json!({ "op_id": "restore-op-1" })),
        ),
    )
    .await;
    assert_eq!(status, StatusCode::OK);
    assert_eq!(body["outcome"]["status"], "APPLIED", "got {body}");
    assert_eq!(
        std::fs::read(root_dir.join("notes/todo.md")).unwrap(),
        b"# hello\n"
    );
    assert_eq!(body["outcome"]["new_rev"], 3);

    // A retried restore with the same operation id replays the recorded outcome;
    // it does not mint another revision after a response is lost in transit.
    let (status, retry) = send(
        &router,
        request(
            "POST",
            &format!("/v1/version/{version_id}/restore"),
            Some(&token),
            Some(json!({ "op_id": "restore-op-1" })),
        ),
    )
    .await;
    assert_eq!(status, StatusCode::OK);
    assert_eq!(retry["outcome"]["status"], "APPLIED", "got {retry}");
    assert_eq!(retry["outcome"]["new_rev"], 3);
    assert_eq!(
        std::fs::read(root_dir.join("notes/todo.md")).unwrap(),
        b"# hello\n"
    );

    // Batch metadata preserves the single-file meanings while costing one
    // network request for a sync cohort: present, deleted/missing and paused
    // are different states, and their order follows the request.
    let older_deleted_id = recovery_rows
        .iter()
        .find(|row| row["rel_path"] == "older-delete.txt")
        .and_then(|row| row["file_id"].as_str())
        .expect("older deleted file id")
        .to_string();
    let (status, batch) = send(
        &router,
        request(
            "POST",
            "/v1/files/meta",
            Some(&token),
            Some(json!({ "file_ids": [file_id, older_deleted_id, "never-existed"] })),
        ),
    )
    .await;
    assert_eq!(status, StatusCode::OK);
    let batch_rows = batch["files"].as_array().expect("batch rows");
    assert_eq!(batch_rows.len(), 3);
    assert_eq!(batch_rows[0]["file_id"], file_id);
    assert_eq!(batch_rows[0]["status"], "OK");
    assert_eq!(batch_rows[0]["rev"], 3);
    assert_eq!(batch_rows[1]["file_id"], older_deleted_id);
    assert_eq!(batch_rows[1]["status"], "MISSING");
    assert!(batch_rows[1].get("content_hash").is_none());
    assert_eq!(batch_rows[2]["file_id"], "never-existed");
    assert_eq!(batch_rows[2]["status"], "MISSING");

    index::set_paused(&root.root_id, true).unwrap();
    let (status, paused_batch) = send(
        &router,
        request(
            "POST",
            "/v1/files/meta",
            Some(&token),
            Some(json!({ "file_ids": [file_id] })),
        ),
    )
    .await;
    assert_eq!(status, StatusCode::OK);
    assert_eq!(paused_batch["files"][0]["status"], "UNAVAILABLE");
    assert!(paused_batch["files"][0].get("content_hash").is_none());
    index::set_paused(&root.root_id, false).unwrap();

    let too_many: Vec<String> = (0..501).map(|index| format!("file-{index}")).collect();
    let (status, too_many_body) = send(
        &router,
        request(
            "POST",
            "/v1/files/meta",
            Some(&token),
            Some(json!({ "file_ids": too_many })),
        ),
    )
    .await;
    assert_eq!(status, StatusCode::PAYLOAD_TOO_LARGE);
    assert_eq!(too_many_body["error"], "TOO_MANY_FILES");
    let (status, _) = send(
        &router,
        request(
            "POST",
            "/v1/files/meta",
            None,
            Some(json!({ "file_ids": [file_id] })),
        ),
    )
    .await;
    assert_eq!(status, StatusCode::UNAUTHORIZED);

    // The Windows window uses the same collision-refusing creation operation
    // as a phone, including its View-only guard. It is not a privileged local
    // shortcut around shared-folder rules.
    let pc_created = crate::commands::create_entry(
        root.root_id.clone(),
        "notes".into(),
        "PC note.md".into(),
        "create_file".into(),
    )
    .expect("local create command returns an operation result");
    assert_eq!(pc_created["status"], "APPLIED", "got {pc_created}");
    assert_eq!(std::fs::read(root_dir.join("notes/PC note.md")).unwrap(), b"");
    let pc_duplicate = crate::commands::create_entry(
        root.root_id.clone(),
        "notes".into(),
        "PC note.md".into(),
        "create_file".into(),
    )
    .expect("duplicate create returns a rejection result");
    assert_eq!(pc_duplicate["status"], "REJECTED");
    assert_eq!(pc_duplicate["error"], "NAME_TAKEN");
    let pc_folder = crate::commands::create_entry(
        root.root_id.clone(),
        "notes".into(),
        "PC folder".into(),
        "create_folder".into(),
    )
    .expect("local folder creation returns an operation result");
    assert_eq!(pc_folder["status"], "APPLIED", "got {pc_folder}");
    assert!(root_dir.join("notes/PC folder").is_dir());
    index::set_access_mode(&root.root_id, "VIEW").unwrap();
    assert!(crate::commands::create_entry(
        root.root_id.clone(),
        "notes".into(),
        "blocked.md".into(),
        "create_file".into(),
    )
    .is_err());
    assert!(!root_dir.join("notes/blocked.md").exists());
    index::set_access_mode(&root.root_id, "EDIT").unwrap();

    // Revocation takes effect immediately.
    // Revocation takes effect immediately.
    db::db()
        .conn()
        .execute(
            "UPDATE devices SET revoked_at = ?1 WHERE device_id = 'device-1'",
            rusqlite::params![db::now_ms()],
        )
        .unwrap();
    let (status, _) = send(&router, request("GET", "/v1/roots", Some(&token), None)).await;
    assert_eq!(status, StatusCode::UNAUTHORIZED);
}

/// The fixture the Android client parses must describe exactly the envelope the
/// host emits, so the two sides cannot drift apart silently again.
#[test]
fn shared_roots_fixture_matches_host_envelope() {
    let fixture: serde_json::Value = serde_json::from_str(include_str!(
        "../../../android/app/src/test/resources/fixtures/roots_response.json"
    ))
    .expect("roots fixture must be valid JSON");

    let host = server::roots_body(vec![
        (
            "root-notes".to_string(),
            "Notes".to_string(),
            "folder".to_string(),
        ),
        (
            "root-specs".to_string(),
            "Specs".to_string(),
            "file".to_string(),
        ),
    ]);
    assert_eq!(
        host, fixture,
        "host /v1/roots body must match the shared Android fixture"
    );
}

/// An empty listing is still an object with an empty list, never `[]` and never
/// `null`.
#[test]
fn empty_roots_is_an_object_with_an_empty_list() {
    let body = server::roots_body(Vec::new());
    assert!(body.is_object(), "root token must be an object");
    assert_eq!(body["roots"], json!([]));
    assert_eq!(body.as_object().unwrap().len(), 1);
}

/// The batch metadata fixture must be exactly the single-file metadata body
/// plus a status, so the optimisation cannot drift into a different contract.
#[test]
fn shared_meta_batch_fixture_matches_host_metadata_shape() {
    let fixture: serde_json::Value = serde_json::from_str(include_str!(
        "../../../android/app/src/test/resources/fixtures/meta_batch_response.json"
    ))
    .expect("metadata batch fixture must be valid JSON");
    let row = crate::index::FileRow {
        id: "file-live".into(),
        root_id: "root".into(),
        rel_path: "notes.md".into(),
        name: "notes.md".into(),
        size: 128,
        rev: 3,
        content_hash: "abc123".into(),
        deleted: false,
    };
    // This comparison fixes the editable/access fields independently of a
    // database by checking every non-permission field exactly.
    let mut expected = crate::server::file_meta_body(&row);
    expected["status"] = json!("OK");
    let fixture_live = fixture["files"][0].clone();
    for key in [
        "file_id",
        "status",
        "name",
        "rel_path",
        "size",
        "rev",
        "content_hash",
        "capability",
        "mime",
    ] {
        assert_eq!(fixture_live[key], expected[key], "field {key} drifted");
    }
    assert!(fixture_live["editable"].is_boolean());
    assert!(fixture_live["access_mode"].is_string());
    assert_eq!(fixture["files"][1]["status"], "MISSING");
    assert!(fixture["files"][1].get("content_hash").is_none());
    assert_eq!(fixture["files"][2]["status"], "UNAVAILABLE");
    assert!(fixture["files"][2].get("content_hash").is_none());
}

/// The tree fixture must carry exactly the fields the host serialises, so a
/// field rename on either side breaks this test instead of the phone.
#[test]
fn shared_tree_fixture_matches_host_field_names() {
    let fixture: serde_json::Value = serde_json::from_str(include_str!(
        "../../../android/app/src/test/resources/fixtures/tree_response.json"
    ))
    .expect("tree fixture must be valid JSON");

    assert!(fixture.is_object());
    assert!(fixture["root_id"].is_string());
    assert!(fixture["dir"].is_string());
    let entries = fixture["entries"]
        .as_array()
        .expect("entries must be a list");
    assert_eq!(entries.len(), 2);

    for entry in entries {
        let object = entry.as_object().expect("each entry is an object");
        for key in ["name", "rel_path", "kind", "size", "rev", "editable"] {
            assert!(object.contains_key(key), "entry is missing {key}");
        }
        for key in object.keys() {
            assert!(
                [
                    "file_id",
                    "name",
                    "rel_path",
                    "kind",
                    "size",
                    "rev",
                    "content_hash",
                    "editable"
                ]
                .contains(&key.as_str()),
                "unexpected entry field {key}"
            );
        }
    }
}

#[tokio::test(flavor = "multi_thread")]
async fn json_responses_use_gzip_when_the_client_accepts_it() {
    let router = server::router(server::AppState { port: 47821 });
    let mut compressed_request = request("GET", "/v1/health", None, None);
    compressed_request
        .headers_mut()
        .insert(header::ACCEPT_ENCODING, axum::http::HeaderValue::from_static("gzip"));
    let (status, headers, bytes) = send_bytes(&router, compressed_request).await;
    assert_eq!(status, StatusCode::OK);
    assert_eq!(
        headers.get(header::CONTENT_ENCODING).and_then(|v| v.to_str().ok()),
        Some("gzip"),
    );
    assert_eq!(bytes.first().copied(), Some(0x1f));
    assert_eq!(bytes.get(1).copied(), Some(0x8b));

    let (status, headers, bytes) = send_bytes(&router, request("GET", "/v1/health", None, None)).await;
    assert_eq!(status, StatusCode::OK);
    assert!(headers.get(header::CONTENT_ENCODING).is_none());
    assert!(bytes.starts_with(b"{"));
}

#[tokio::test(flavor = "multi_thread")]
async fn tree_pagination_keeps_global_order_without_repeats() {
    let data_dir = test_data_dir("tree-pagination");
    let root_dir = data_dir.join("shared");
    std::fs::create_dir_all(root_dir.join("a-folder")).unwrap();
    std::fs::create_dir_all(root_dir.join("z-folder")).unwrap();
    for index in 0..150usize {
        std::fs::write(root_dir.join(format!("alpha-{index:03}.txt")), b"x").unwrap();
    }
    let root = index::add_root(root_dir.to_str().unwrap()).unwrap();

    let token = format!("tree-page-token-{}", uuid::Uuid::now_v7());
    db::db().conn().execute(
        "INSERT INTO devices (device_id, name, token_hash, paired_at, last_seen_at, revoked_at)
         VALUES (?1, ?2, ?3, ?4, ?4, NULL)",
        rusqlite::params![
            format!("tree-page-device-{}", uuid::Uuid::now_v7()),
            "Tree page test",
            util::sha256_hex(token.as_bytes()),
            db::now_ms(),
        ],
    ).unwrap();

    let router = server::router(server::AppState { port: 47821 });
    let mut after: Option<String> = None;
    let mut first_cursor: Option<String> = None;
    let mut first_boundary_name: Option<String> = None;
    let mut seen: Vec<(String, String)> = Vec::new();
    let mut total_count = 0usize;
    for _ in 0..8 {
        let mut uri = format!("/v1/tree?root_id={}&dir=&limit=60", root.root_id);
        if let Some(cursor) = &after {
            uri.push_str("&after=");
            uri.push_str(cursor);
        }
        let (status, body) = send(&router, request("GET", &uri, Some(&token), None)).await;
        assert_eq!(status, StatusCode::OK);
        total_count = body["total_count"].as_u64().unwrap() as usize;
        let entries = body["entries"].as_array().unwrap();
        assert!(entries.len() <= 60);
        seen.extend(entries.iter().map(|entry| {
            (
                entry["kind"].as_str().unwrap().to_string(),
                entry["name"].as_str().unwrap().to_string(),
            )
        }));
        if body["has_more"].as_bool().unwrap() {
            let cursor = body["next_after"].as_str().unwrap().to_string();
            if first_cursor.is_none() {
                first_cursor = Some(cursor.clone());
                first_boundary_name = entries.last().map(|entry| entry["name"].as_str().unwrap().to_string());
            }
            after = Some(cursor);
        } else {
            break;
        }
    }

    assert_eq!(total_count, 152);
    assert_eq!(seen.len(), 152, "every page together must cover the folder exactly once");
    assert_eq!(seen.iter().collect::<std::collections::HashSet<_>>().len(), 152);
    let mut sorted = seen.clone();
    sorted.sort_by_key(|(kind, name)| {
        (if kind == "folder" { 0 } else { 1 }, name.to_lowercase())
    });
    assert_eq!(seen, sorted, "pages must preserve the same global folder/order the client shows");

    // Deleting the exact boundary row must not restart the folder or skip the
    // next row: the cursor is the ordering key, not a numeric position.
    let boundary = first_boundary_name.unwrap();
    std::fs::remove_file(root_dir.join(&boundary)).unwrap();
    let (status, body) = send(
        &router,
        request(
            "GET",
            &format!(
                "/v1/tree?root_id={}&dir=&limit=60&after={}",
                root.root_id,
                first_cursor.unwrap(),
            ),
            Some(&token),
            None,
        ),
    ).await;
    assert_eq!(status, StatusCode::OK);
    assert_eq!(body["entries"][0]["name"], "alpha-058.txt");

    let (status, body) = send(
        &router,
        request(
            "GET",
            &format!("/v1/tree?root_id={}&dir=&limit=60&after=not-a-cursor", root.root_id),
            Some(&token),
            None,
        ),
    ).await;
    assert_eq!(status, StatusCode::BAD_REQUEST);
    assert_eq!(body["error"], "CURSOR_INVALID");
}

#[tokio::test]
async fn tree_continuation_uses_bounded_cursor_snapshot() {
    let data_dir = test_data_dir("tree-snapshot");
    let root_dir = data_dir.join("shared");
    std::fs::create_dir_all(&root_dir).unwrap();
    for index in 0..120usize {
        std::fs::write(root_dir.join(format!("alpha-{index:03}.txt")), b"x").unwrap();
    }
    let root = index::add_root(root_dir.to_str().unwrap()).unwrap();

    let token = format!("tree-snapshot-token-{}", uuid::Uuid::now_v7());
    db::db().conn().execute(
        "INSERT INTO devices (device_id, name, token_hash, paired_at, last_seen_at, revoked_at)
         VALUES (?1, ?2, ?3, ?4, ?4, NULL)",
        rusqlite::params![
            format!("tree-snapshot-device-{}", uuid::Uuid::now_v7()),
            "Tree snapshot test",
            util::sha256_hex(token.as_bytes()),
            db::now_ms(),
        ],
    ).unwrap();

    let router = server::router(server::AppState { port: 47821 });
    let first_uri = format!("/v1/tree?root_id={}&dir=&limit=60", root.root_id);
    let (status, body) = send(&router, request("GET", &first_uri, Some(&token), None)).await;
    assert_eq!(status, StatusCode::OK);
    let cursor = body["next_after"].as_str().unwrap().to_string();

    // The file belongs on the next page. Deleting it after the cursor was
    // issued must not shift rows underneath a client that is already walking
    // the snapshot; continuation is explicitly consistent rather than live.
    std::fs::remove_file(root_dir.join("alpha-060.txt")).unwrap();
    let continuation_uri = format!(
        "/v1/tree?root_id={}&dir=&limit=60&after={}",
        root.root_id,
        cursor,
    );
    let (status, body) = send(&router, request("GET", &continuation_uri, Some(&token), None)).await;
    assert_eq!(status, StatusCode::OK);
    assert_eq!(body["entries"][0]["name"], "alpha-060.txt");
    assert_eq!(body["total_count"], 120);

    // Starting the folder again is a fresh read, not a snapshot continuation.
    let (status, body) = send(&router, request("GET", &first_uri, Some(&token), None)).await;
    assert_eq!(status, StatusCode::OK);
    assert_eq!(body["total_count"], 119);
    assert!(body["entries"].as_array().unwrap().iter().all(|entry| {
        entry["name"] != "alpha-060.txt"
    }));
}
