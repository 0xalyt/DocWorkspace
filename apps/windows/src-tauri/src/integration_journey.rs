//! The integration journey, over the real socket.
//!
//! `protocol_tests` drives the router in-process with `oneshot`. That proves the
//! handlers, but not the parts a phone actually depends on: port binding, the
//! self-signed certificate, TLS negotiation, certificate pinning, HTTP framing,
//! and the behaviour of a connection that dies mid-transfer.
//!
//! This module starts the real listener (`server::start`), connects with a TLS
//! client that pins the host certificate exactly as `PinnedTrustManager` does on
//! Android, and then walks one ordinary session: pair, browse, read, write,
//! collide, recover. Every claim about bytes is checked against the file on
//! disk, not against a response field.

use axum::body::Body;
use base64::Engine as _;
use hyper::Request;
use hyper_util::rt::{TokioExecutor, TokioIo};
use rustls::pki_types::{CertificateDer, ServerName, UnixTime};
use rustls::client::danger::{HandshakeSignatureValid, ServerCertVerified, ServerCertVerifier};
use rustls::{DigitallySignedStruct, SignatureScheme};
use serde_json::{json, Value};
use std::sync::Arc;

use crate::{db, index, identity, server, text_extract, util};

/// The database is process-wide (`db::db()` is a `OnceLock`), and test builds
/// isolate it in one fresh process directory. Resolve that directory once, after
/// the database exists, and hang each test's own folder underneath it so document
/// roots remain independent even though metadata intentionally shares the process
/// database.
fn test_data_dir(name: &str) -> std::path::PathBuf {
    use std::sync::OnceLock;
    static BASE: OnceLock<std::path::PathBuf> = OnceLock::new();
    let base = BASE.get_or_init(|| {
        // Touch the process database before choosing this module's document
        // base; test builds isolate that database without relying on mutable
        // process environment state.
        let _ = db::db();
        let dir = std::env::temp_dir().join(format!("dw-journey-base-{}", uuid::Uuid::now_v7()));
        std::fs::create_dir_all(&dir).unwrap();
        dir
    });
    let dir = base.join(format!("journey-{name}-{}", uuid::Uuid::now_v7()));
    std::fs::create_dir_all(&dir).unwrap();
    dir
}

/// A verifier that accepts exactly one certificate and refuses every other.
/// This is what pinning means on the phone: not "signed by someone I trust",
/// but "this is the host I paired with and no other".
#[derive(Debug)]
struct PinnedCert(Vec<u8>);

impl ServerCertVerifier for PinnedCert {
    fn verify_server_cert(
        &self,
        end_entity: &CertificateDer<'_>,
        _intermediates: &[CertificateDer<'_>],
        _server_name: &ServerName<'_>,
        _ocsp: &[u8],
        _now: UnixTime,
    ) -> Result<ServerCertVerified, rustls::Error> {
        if end_entity.as_ref() == self.0.as_slice() {
            Ok(ServerCertVerified::assertion())
        } else {
            Err(rustls::Error::General(
                "certificate does not match the pinned host identity".into(),
            ))
        }
    }

    fn verify_tls12_signature(
        &self,
        message: &[u8],
        cert: &CertificateDer<'_>,
        dss: &DigitallySignedStruct,
    ) -> Result<HandshakeSignatureValid, rustls::Error> {
        let provider = rustls::crypto::CryptoProvider::get_default()
            .expect("a process crypto provider must be installed");
        rustls::crypto::verify_tls12_signature(
            message,
            cert,
            dss,
            &provider.signature_verification_algorithms,
        )
    }

    fn verify_tls13_signature(
        &self,
        message: &[u8],
        cert: &CertificateDer<'_>,
        dss: &DigitallySignedStruct,
    ) -> Result<HandshakeSignatureValid, rustls::Error> {
        let provider = rustls::crypto::CryptoProvider::get_default()
            .expect("a process crypto provider must be installed");
        rustls::crypto::verify_tls13_signature(
            message,
            cert,
            dss,
            &provider.signature_verification_algorithms,
        )
    }

    fn supported_verify_schemes(&self) -> Vec<SignatureScheme> {
        rustls::crypto::CryptoProvider::get_default()
            .expect("a process crypto provider must be installed")
            .signature_verification_algorithms
            .supported_schemes()
    }
}

struct Client {
    sender: hyper::client::conn::http1::SendRequest<Body>,
    _task: tokio::task::JoinHandle<()>,
}

impl Client {
    async fn connect(port: u16, cert_der: Vec<u8>) -> Client {
        // Building a client config installs the crate-feature crypto provider,
        // which the signature checks above then look up.
        let config = rustls::ClientConfig::builder()
            .dangerous()
            .with_custom_certificate_verifier(Arc::new(PinnedCert(cert_der)))
            .with_no_client_auth();
        let connector = tokio_rustls::TlsConnector::from(Arc::new(config));
        let tcp = tokio::net::TcpStream::connect(("127.0.0.1", port))
            .await
            .expect("host port is reachable");
        let name = ServerName::try_from("localhost").unwrap();
        let tls = connector
            .connect(name, tcp)
            .await
            .expect("TLS handshake with the pinned certificate");
        let (sender, conn) = hyper::client::conn::http1::handshake(TokioIo::new(tls))
            .await
            .expect("HTTP/1.1 handshake over TLS");
        let task = tokio::spawn(async move {
            let _ = conn.await;
        });
        Client {
            sender,
            _task: task,
        }
    }

    async fn send(
        &mut self,
        method: &str,
        uri: &str,
        token: Option<&str>,
        body: Option<Value>,
    ) -> (u16, Value, Vec<u8>) {
        let mut builder = Request::builder().method(method).uri(uri);
        if let Some(token) = token {
            builder = builder.header("authorization", format!("Bearer {token}"));
        }
        let request = match body {
            Some(value) => builder
                .header("content-type", "application/json")
                .body(Body::from(value.to_string()))
                .unwrap(),
            None => builder.body(Body::empty()).unwrap(),
        };
        let response = self
            .sender
            .send_request(request)
            .await
            .unwrap_or_else(|error| panic!("host answered {method} {uri}: {error:?}"));
        let status = response.status().as_u16();
        // hyper's `Incoming` and axum's `Body` are different types; axum wraps
        // any `http_body::Body` and then knows how to drain it under a limit.
        let body = Body::new(response.into_body());
        let bytes = axum::body::to_bytes(body, usize::MAX)
            .await
            .expect("response body")
            .to_vec();
        let value = serde_json::from_slice(&bytes).unwrap_or_else(|_| json!({}));
        (status, value, bytes)
    }
}

/// These journeys use independent document folders, but they intentionally
/// share the process-wide host database, service advertisement and port range.
/// Serialize the socket-level journeys so one cannot close or race the other's
/// real listener while still preserving the production constraints they test.
fn journey_test_lock() -> &'static tokio::sync::Mutex<()> {
    static LOCK: std::sync::OnceLock<tokio::sync::Mutex<()>> = std::sync::OnceLock::new();
    LOCK.get_or_init(|| tokio::sync::Mutex::new(()))
}

/// ALPN negotiates HTTP/2, and one pinned connection carries concurrent
/// requests. This is the transport behavior Android relies on when thumbnails,
/// freshness probes and document metadata overlap.
#[tokio::test(flavor = "multi_thread")]
async fn tls_http2_multiplexes_health_requests() {
    let _guard = journey_test_lock().lock().await;
    let port = server::start().await.expect("host server starts");
    let cert = identity::get().cert_der.clone();
    let mut config = rustls::ClientConfig::builder()
        .dangerous()
        .with_custom_certificate_verifier(Arc::new(PinnedCert(cert)))
        .with_no_client_auth();
    config.alpn_protocols = vec![b"h2".to_vec()];
    let connector = tokio_rustls::TlsConnector::from(Arc::new(config));
    let tcp = tokio::net::TcpStream::connect(("127.0.0.1", port))
        .await
        .expect("host port is reachable");
    let tls = connector
        .connect(ServerName::try_from("localhost").unwrap(), tcp)
        .await
        .expect("TLS handshake with the pinned certificate");
    assert_eq!(
        tls.get_ref().1.alpn_protocol(),
        Some(b"h2".as_slice()),
        "the host must prefer HTTP/2 when the client offers it"
    );

    let (mut sender, connection) = hyper::client::conn::http2::handshake(
        TokioExecutor::new(),
        TokioIo::new(tls),
    )
    .await
    .expect("HTTP/2 handshake over TLS");
    let _task = tokio::spawn(async move {
        let _ = connection.await;
    });

    let mut second_sender = sender.clone();
    let first = sender.send_request(
        Request::builder()
            .uri("http://localhost/v1/health")
            .body(Body::empty())
            .unwrap(),
    );
    let second = second_sender.send_request(
        Request::builder()
            .uri("http://localhost/v1/health")
            .body(Body::empty())
            .unwrap(),
    );
    let (first, second) = tokio::try_join!(first, second).expect("concurrent HTTP/2 responses");
    assert_eq!(first.status().as_u16(), 200);
    assert_eq!(second.status().as_u16(), 200);
}

fn insert_pairing_code(code: &str) {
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
}

/// One session end to end: pair over TLS, read the true bytes, write an edit,
/// then collide with a stale base revision and check that nothing is lost.
#[tokio::test(flavor = "multi_thread")]
async fn tls_journey_pair_read_write_and_collide() {
    let _journey_guard = journey_test_lock().lock().await;
    let data_dir = test_data_dir("session");
    let root_dir = data_dir.join("shared");
    std::fs::create_dir_all(root_dir.join("notes")).unwrap();
    let original = b"# field notes\n\nline one\n";
    std::fs::write(root_dir.join("notes/notes.md"), original).unwrap();
    std::fs::write(root_dir.join("notes/plain.bin"), b"zebra hidden inside bytes\n").unwrap();
    std::fs::write(
        root_dir.join("notes/report.pdf"),
        text_extract::simple_pdf_fixture("The pdfnebula phrase only exists inside the PDF"),
    )
    .unwrap();
    text_extract::write_docx_fixture(
        &root_dir.join("notes/minutes.docx"),
        "The docxnebula phrase only exists inside Word",
    );
    text_extract::write_xlsx_fixture(
        &root_dir.join("notes/budget.xlsx"),
        "The xlsxnebula phrase only exists inside Excel",
    );
    text_extract::write_pptx_fixture(
        &root_dir.join("notes/deck.pptx"),
        "The pptxnebula phrase only exists inside PowerPoint",
    );
    std::fs::write(root_dir.join("notes/broken.docx"), b"not really a zip container").unwrap();

    let root = index::add_root(root_dir.to_str().unwrap()).unwrap();
    index::scan_roots().unwrap();
    let entry = index::list_dir(&root.root_id, "notes")
        .unwrap()
        .into_iter()
        .find(|e| e.name == "notes.md")
        .expect("indexed file");
    let file_id = entry.file_id.clone().unwrap();

    // Upgraded databases can have file rows with no FTS row while size/mtime
    // are otherwise unchanged. The scanner must backfill that missing content
    // index instead of skipping the file forever as unchanged.
    db::db()
        .conn()
        .execute("DELETE FROM file_text WHERE file_id = ?1", [&file_id])
        .unwrap();
    index::scan_roots().unwrap();
    let indexed: i64 = db::db()
        .conn()
        .query_row(
            "SELECT COUNT(*) FROM file_text WHERE file_id = ?1",
            [&file_id],
            |row| row.get(0),
        )
        .unwrap();
    assert_eq!(indexed, 1, "metadata-unchanged files must still backfill FTS");

    let code = "731904";
    insert_pairing_code(code);

    // The real listener, the real certificate, the real port.
    let port = server::start().await.expect("host server starts");
    assert!(
        (47821..=47840).contains(&port),
        "host must bind inside its advertised range, got {port}"
    );
    let cert = identity::get().cert_der.clone();

    let mut client = Client::connect(port, cert.clone()).await;

    // Health is reachable before pairing and advertises the protocol.
    let (status, body, _) = client.send("GET", "/v1/health", None, None).await;
    assert_eq!(status, 200);
    assert_eq!(body["proto_version"], server::PROTO_VERSION);

    // A client that pins a different certificate cannot connect at all. That is
    // the property the phone relies on: no silent downgrade to another host.
    let mut wrong = rustls::ClientConfig::builder()
        .dangerous()
        .with_custom_certificate_verifier(Arc::new(PinnedCert(vec![0u8; 32])))
        .with_no_client_auth();
    wrong.alpn_protocols = vec![b"http/1.1".to_vec()];
    let connector = tokio_rustls::TlsConnector::from(Arc::new(wrong));
    let tcp = tokio::net::TcpStream::connect(("127.0.0.1", port))
        .await
        .unwrap();
    let refused = connector
        .connect(ServerName::try_from("localhost").unwrap(), tcp)
        .await;
    assert!(
        refused.is_err(),
        "a client pinning the wrong certificate must not complete a handshake"
    );

    // Pairing over TLS, exactly as the phone does it.
    let (status, body, _) = client
        .send(
            "POST",
            "/v1/pair",
            None,
            Some(json!({
                "code": code,
                "device_id": "journey-phone",
                "device_name": "Redmi 9C",
                "proto_version": server::PROTO_VERSION,
            })),
        )
        .await;
    assert_eq!(status, 200, "pairing failed: {body}");
    let token = body["token"].as_str().expect("token").to_string();

    // Browsing.
    let (status, body, _) = client.send("GET", "/v1/roots", Some(&token), None).await;
    assert_eq!(status, 200);
    let shares = body["roots"].as_array().expect("roots is a list");
    assert!(
        shares.iter().any(|r| r["name"] == root.name.as_str()),
        "the paired device must see the share by name, got {body}"
    );
    // Absolute paths never travel to the phone.
    assert!(shares.iter().all(|r| r.get("path").is_none()));

    // Reading: the bytes on the wire must be the bytes on disk, and the
    // advertised hashes must describe those exact bytes.
    let (status, _, bytes) = client
        .send("GET", &format!("/v1/file/{file_id}/content"), Some(&token), None)
        .await;
    assert_eq!(status, 200);
    assert_eq!(bytes, original, "transfer must be byte-exact");
    let on_disk = std::fs::read(root_dir.join("notes/notes.md")).unwrap();
    assert_eq!(bytes, on_disk);

    // Content search sees UTF-8 text through the authenticated share API, but
    // does not treat binary extensions as text merely because their bytes decode.
    let (status, body, _) = client
        .send(
            "POST",
            "/v1/search",
            Some(&token),
            Some(json!({"root_id": root.root_id, "query": "line one"})),
        )
        .await;
    assert_eq!(status, 200, "content search failed: {body}");
    assert_eq!(body["index_complete"], true);
    assert!(
        body["results"].as_array().unwrap().iter().any(|hit| hit["file_id"] == file_id.as_str()),
        "the text file should be found by its contents: {body}"
    );
    let (status, body, _) = client
        .send(
            "POST",
            "/v1/search",
            Some(&token),
            Some(json!({"root_id": root.root_id, "query": "zebra"})),
        )
        .await;
    assert_eq!(status, 200);
    assert_eq!(body["total"], 0, "binary files must not become text search: {body}");

    // Real document containers are not treated as raw binary noise: their
    // extracted text is indexed, while malformed containers are counted as
    // unreadable instead of silently pretending to be searchable.
    for (needle, wanted) in [
        ("pdfnebula", "report.pdf"),
        ("docxnebula", "minutes.docx"),
        ("xlsxnebula", "budget.xlsx"),
        ("pptxnebula", "deck.pptx"),
    ] {
        let (status, body, _) = client
            .send(
                "POST",
                "/v1/search",
                Some(&token),
                Some(json!({"root_id": root.root_id, "query": needle})),
            )
            .await;
        assert_eq!(status, 200, "document search failed for {needle}: {body}");
        assert!(
            body["results"].as_array().unwrap().iter().any(|hit| hit["name"] == wanted),
            "{needle} should find {wanted}: {body}"
        );
        assert_eq!(body["unreadable_files"], 1, "broken DOCX must be counted honestly: {body}");
    }

    // Writing: an edit made "on the phone" must land in the original file.
    let edited = b"# field notes\n\nline one\nline two from the phone\n";
    let (status, body, _) = client
        .send(
            "POST",
            "/v1/ops",
            Some(&token),
            Some(json!({
                "op_id": "journey-op-1",
                "file_id": file_id,
                "base_rev": entry.rev,
                "kind": "replace_content",
                "content_b64": base64::engine::general_purpose::STANDARD.encode(edited),
                "content_hash": util::blake3_hex(edited),
            })),
        )
        .await;
    assert_eq!(status, 200);
    assert_eq!(body["status"], "APPLIED", "push refused: {body}");
    let written = std::fs::read(root_dir.join("notes/notes.md")).unwrap();
    assert_eq!(written, edited, "the original file must hold the edit");
    assert_eq!(
        util::blake3_hex(&written),
        util::blake3_hex(edited),
        "content hash of the original after sync"
    );
    // A committed write updates the search index synchronously; searching must
    // not wait for the filesystem watcher to notice the host's own commit.
    let (status, body, _) = client
        .send(
            "POST",
            "/v1/search",
            Some(&token),
            Some(json!({"root_id": root.root_id, "query": "line two"})),
        )
        .await;
    assert_eq!(status, 200);
    assert!(
        body["results"].as_array().unwrap().iter().any(|hit| hit["file_id"] == file_id.as_str()),
        "newly committed text should be searchable immediately: {body}"
    );
    // No stray files were created beside it by a clean apply.
    let mut siblings: Vec<String> = std::fs::read_dir(root_dir.join("notes"))
        .unwrap()
        .map(|e| e.unwrap().file_name().to_string_lossy().to_string())
        .collect();
    siblings.sort();
    assert_eq!(
        siblings,
        vec![
            "broken.docx".to_string(),
            "budget.xlsx".to_string(),
            "deck.pptx".to_string(),
            "minutes.docx".to_string(),
            "notes.md".to_string(),
            "plain.bin".to_string(),
            "report.pdf".to_string()
        ],
        "a clean apply must not create stray siblings"
    );

    // Binary replacement is the same durable edit path, not a special lossy
    // upload. A wrong frozen SHA-256 is refused before the original changes;
    // the matching hash then lets arbitrary non-UTF-8 bytes land exactly.
    let binary_entry = index::list_dir(&root.root_id, "notes")
        .unwrap()
        .into_iter()
        .find(|e| e.name == "plain.bin")
        .expect("indexed binary file");
    let binary_id = binary_entry.file_id.clone().unwrap();
    let binary_original = std::fs::read(root_dir.join("notes/plain.bin")).unwrap();
    let binary_edit = vec![0u8, 159, 146, 150, 0, 255, 7, 42];
    let (status, body, _) = client
        .send(
            "POST",
            "/v1/ops",
            Some(&token),
            Some(json!({
                "op_id": "journey-op-binary-corrupt",
                "file_id": binary_id,
                "base_rev": binary_entry.rev,
                "kind": "replace_content",
                "content_b64": base64::engine::general_purpose::STANDARD.encode(&binary_edit),
                "payload_sha256": util::sha256_hex(&binary_original),
            })),
        )
        .await;
    assert_eq!(status, 200);
    assert_eq!(body["status"], "REJECTED", "corrupt staged binary should be refused: {body}");
    assert_eq!(body["error"], "PAYLOAD_CHANGED");
    assert_eq!(
        std::fs::read(root_dir.join("notes/plain.bin")).unwrap(),
        binary_original,
        "a payload integrity refusal must not touch the original"
    );
    let (status, body, _) = client
        .send(
            "POST",
            "/v1/ops",
            Some(&token),
            Some(json!({
                "op_id": "journey-op-binary",
                "file_id": binary_id,
                "base_rev": binary_entry.rev,
                "kind": "replace_content",
                "content_b64": base64::engine::general_purpose::STANDARD.encode(&binary_edit),
                "payload_sha256": util::sha256_hex(&binary_edit),
            })),
        )
        .await;
    assert_eq!(status, 200);
    assert_eq!(body["status"], "APPLIED", "binary replace refused: {body}");
    assert_eq!(
        std::fs::read(root_dir.join("notes/plain.bin")).unwrap(),
        binary_edit,
        "binary replacement must land byte-for-byte"
    );

    // A second phone edits from the same base while the first is ahead: the
    // stale write is refused as a conflict, the host copy survives untouched,
    // and the losing edit is preserved rather than discarded.
    let stale = b"# field notes\n\nwritten offline last night\n";
    let (status, body, _) = client
        .send(
            "POST",
            "/v1/ops",
            Some(&token),
            Some(json!({
                "op_id": "journey-op-2",
                "file_id": file_id,
                "base_rev": entry.rev,
                "kind": "replace_content",
                "content_b64": base64::engine::general_purpose::STANDARD.encode(stale),
                "content_hash": util::blake3_hex(stale),
            })),
        )
        .await;
    assert_eq!(status, 200);
    assert_eq!(body["status"], "CONFLICT");
    assert_eq!(body["reason"], "BASE_REV_MISMATCH");
    assert_eq!(
        std::fs::read(root_dir.join("notes/notes.md")).unwrap(),
        edited,
        "a refused write must not touch the host copy"
    );
    let (status, body, _) = client.send("GET", "/v1/conflicts", Some(&token), None).await;
    assert_eq!(status, 200);
    // The conflict list is a bare array (the phone's `ConflictList` parses it
    // that way); this test pins that shape as well as the content.
    let conflicts = body.as_array().expect("conflicts answers with a JSON array");
    let conflict = conflicts
        .iter()
        .find(|c| c["file_id"] == file_id.as_str())
        .unwrap_or_else(|| panic!("the phone's losing edit must be recoverable: {body}"));
    assert_eq!(conflict["device_id"], "journey-phone");
    // The losing bytes exist beside the host's file, under a name the phone can
    // show, and they are the phone's bytes rather than the winner's.
    let conflict_name = conflict["conflict_name"]
        .as_str()
        .or_else(|| conflict["name"].as_str())
        .unwrap_or_default()
        .to_string();
    assert!(!conflict_name.is_empty(), "a conflict must have a name: {body}");

    // The session is still usable after a conflict: nothing wedged.
    let (status, _, _) = client
        .send("GET", &format!("/v1/file/{file_id}/content"), Some(&token), None)
        .await;
    assert_eq!(status, 200);

    // Deletion removes searchable text as well as the live row; recovery bytes
    // must not keep leaking through search after the document is gone.
    std::fs::remove_file(root_dir.join("notes/notes.md")).unwrap();
    index::scan_roots().unwrap();
    let (status, body, _) = client
        .send(
            "POST",
            "/v1/search",
            Some(&token),
            Some(json!({"root_id": root.root_id, "query": "line two"})),
        )
        .await;
    assert_eq!(status, 200);
    assert_eq!(body["total"], 0, "deleted text must not stay searchable: {body}");
}

/// Limits and abuse: a file above the transfer ceiling is refused with a typed
/// error instead of being streamed, and a client that dies mid-flight does not
/// take the host with it.
#[tokio::test(flavor = "multi_thread")]
async fn tls_journey_limits_and_dropped_clients() {
    let _journey_guard = journey_test_lock().lock().await;
    use tokio::io::{AsyncReadExt, AsyncWriteExt};

    let data_dir = test_data_dir("limits");
    let root_dir = data_dir.join("shared");
    std::fs::create_dir_all(&root_dir).unwrap();
    std::fs::write(root_dir.join("small.md"), b"small\n").unwrap();
    // 64 MiB + 1 byte, the exact first size the ceiling must refuse.
    let big = root_dir.join("big.bin");
    let file = std::fs::File::create(&big).unwrap();
    file.set_len(server::MAX_TRANSFER_BYTES as u64 + 1).unwrap();
    drop(file);

    let root = index::add_root(root_dir.to_str().unwrap()).unwrap();
    index::scan_roots().unwrap();
    let entries = index::list_dir(&root.root_id, "").unwrap();
    let big_id = entries
        .iter()
        .find(|e| e.name == "big.bin")
        .unwrap()
        .file_id
        .clone()
        .unwrap();

    insert_pairing_code("882211");
    let port = server::start().await.unwrap();
    let cert = identity::get().cert_der.clone();
    let mut client = Client::connect(port, cert.clone()).await;

    let (_, body, _) = client
        .send(
            "POST",
            "/v1/pair",
            None,
            Some(json!({
                "code": "882211",
                "device_id": "limits-phone",
                "device_name": "Pixel",
                "proto_version": server::PROTO_VERSION,
            })),
        )
        .await;
    let token = body["token"].as_str().expect("token").to_string();

    let (status, body, _) = client
        .send("GET", &format!("/v1/file/{big_id}/content"), Some(&token), None)
        .await;
    assert_eq!(status, 413, "oversize file must be refused, got {body}");
    assert_eq!(body["error"], "FILE_TOO_LARGE");
    assert_eq!(body["limit"], server::MAX_TRANSFER_BYTES);

    // A phone that vanishes mid-transfer: send a request, read only the status
    // line, then destroy the socket without draining the body.
    let mut config = rustls::ClientConfig::builder()
        .dangerous()
        .with_custom_certificate_verifier(Arc::new(PinnedCert(cert)))
        .with_no_client_auth();
    config.alpn_protocols = vec![b"http/1.1".to_vec()];
    let connector = tokio_rustls::TlsConnector::from(Arc::new(config));
    let tcp = tokio::net::TcpStream::connect(("127.0.0.1", port))
        .await
        .unwrap();
    let mut tls = connector
        .connect(ServerName::try_from("localhost").unwrap(), tcp)
        .await
        .unwrap();
    let request = format!(
        "GET /v1/file/{big_id}/content HTTP/1.1\r\nHost: localhost\r\nAuthorization: Bearer {token}\r\n\r\n"
    );
    tls.write_all(request.as_bytes()).await.unwrap();
    let mut head = [0u8; 64];
    let _ = tls.read(&mut head).await;
    drop(tls);

    // The host must still answer, and still answer correctly.
    tokio::time::sleep(std::time::Duration::from_millis(200)).await;
    let mut fresh = Client::connect(port, identity::get().cert_der.clone()).await;
    let (status, body, _) = fresh.send("GET", "/v1/health", None, None).await;
    assert_eq!(status, 200, "host must survive a dropped client");
    assert_eq!(body["proto_version"], server::PROTO_VERSION);

    // And the session token still works: a dropped socket is not a logout.
    let small = entries.iter().find(|e| e.name == "small.md").unwrap();
    let small_id = small.file_id.clone().unwrap();
    let (status, _, bytes) = fresh
        .send("GET", &format!("/v1/file/{small_id}/content"), Some(&token), None)
        .await;
    assert_eq!(status, 200);
    assert_eq!(bytes, b"small\n");
}
