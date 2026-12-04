 = 'C:\Users\garvd\AppData\Roaming\Kilo Desktop\chats\session-L3sG4j\apps\windows\src-tauri\src\server.rs'
 = Get-Content  -Raw
 = @'
async fn download_file(State(state): State<AppState>, Path(file_id): Path<String>, Query(q): Query<HashMap<String, String>>) -> Result<axum::response::Response, StatusCode> {
    let token = q.get("token").cloned().unwrap_or_default();
    if !auth_check(&state, &token) {
        return Err(StatusCode::UNAUTHORIZED);
    }
    match commands::read_file_bytes_path("docworkspace.db", file_id.clone()) {
        Ok((bytes, rev)) => {
            let body = axum::body::Body::from(bytes);
            Ok(axum::response::Response::builder()
                .status(200)
                .header("content-type", "application/octet-stream")
                .header("x-rev", rev.to_string())
                .body(body)
                .unwrap())
        }
        Err(_) => Err(StatusCode::INTERNAL_SERVER_ERROR)
    }
}
'@
 = @'
async fn download_file(State(state): State<AppState>, Path(file_id): Path<String>, Query(q): Query<HashMap<String, String>>) -> Result<axum::response::Response, StatusCode> {
    let token = q.get("token").cloned().unwrap_or_default();
    if !auth_check(&state, &token) {
        return Err(StatusCode::UNAUTHORIZED);
    }
    let conn = match db::get_conn() {
        Ok(c) => c,
        Err(_) => return Err(StatusCode::INTERNAL_SERVER_ERROR),
    };
    let mut stmt = match conn.prepare("SELECT root_id, rel_path, rev FROM files WHERE file_id = ?1") {
        Ok(s) => s,
        Err(_) => return Err(StatusCode::INTERNAL_SERVER_ERROR),
    };
    let (root_id, rel_path, rev): (String, String, i64) = match stmt.query_row([&file_id], |row| Ok((row.get(0)?, row.get(1)?, row.get(2)?))) {
        Ok(r) => r,
        Err(_) => return Err(StatusCode::NOT_FOUND),
    };
    let roots = match db::get_roots_db() {
        Ok(r) => r,
        Err(_) => return Err(StatusCode::INTERNAL_SERVER_ERROR),
    };
    let root = match roots.iter().find(|r| r.id == root_id) {
        Some(r) => r,
        None => return Err(StatusCode::NOT_FOUND),
    };
    let root_path = std::path::PathBuf::from(&root.path);
    let full = root_path.join(&rel_path);
    let full_canon = match full.canonicalize() {
        Ok(p) => p,
        Err(_) => return Err(StatusCode::INTERNAL_SERVER_ERROR),
    };
    let root_canon = match root_path.canonicalize() {
        Ok(p) => p,
        Err(_) => return Err(StatusCode::INTERNAL_SERVER_ERROR),
    };
    if !full_canon.starts_with(&root_canon) {
        return Err(StatusCode::FORBIDDEN);
    }
    let file = match File::open(&full_canon) {
        Ok(f) => f,
        Err(_) => return Err(StatusCode::INTERNAL_SERVER_ERROR),
    };
    let stream = ReaderStream::new(std::io::BufReader::new(file));
    let body = Body::from_stream(stream);
    Ok(axum::response::Response::builder()
        .status(200)
        .header("content-type", "application/octet-stream")
        .header("x-rev", rev.to_string())
        .body(body)
        .unwrap())
}
'@
if ( -match [regex]::Escape()) {
     = .Replace(, )
    Set-Content  
    Write-Host "replaced"
} else {
    Write-Host "not found"
}
