//! Read-only inspection of zip archives. An archive is a container, not a
//! document: the honest surface is its real contents — names and sizes as the
//! archive itself records them. Nothing is extracted, nothing is written;
//! opening an entry for real still means the original bytes, so this listing
//! never becomes a side channel around verification.

use crate::index;
use serde_json::{json, Value};

/// Beyond this many entries the listing is shortened and says so. Browsing a
/// hundred thousand rows in a dialog helps no one; the archive stays openable
/// in the default app.
pub const MAX_LISTED_ENTRIES: usize = 5_000;
/// Archives larger than this are not listed in-app. The central directory of
/// a huge archive is itself large, and reading it is real time and memory.
pub const MAX_ARCHIVE_LIST_BYTES: u64 = 256 * 1024 * 1024;

pub fn list_indexed_archive(file_id: &str) -> Result<Value, String> {
    let file = index::file_row(file_id).ok_or_else(|| "File not found.".to_string())?;
    if file.deleted {
        return Err("This file was deleted or moved.".to_string());
    }
    if !file.name.to_lowercase().ends_with(".zip") {
        return Err("Only zip archives can be browsed here.".to_string());
    }
    if file.size as u64 > MAX_ARCHIVE_LIST_BYTES {
        return Ok(json!({
            "status": "too_large",
            "size": file.size,
        }));
    }
    let path = index::resolve_read_target(&file.root_id, &file.rel_path).map_err(|e| format!("{e:#}"))?;
    let handle = std::fs::File::open(&path).map_err(|error| format!("Could not open the archive: {error}"))?;
    let mut archive = zip::ZipArchive::new(handle)
        .map_err(|_| "This file is damaged or is not really a zip archive.".to_string())?;
    let total = archive.len();
    let mut entries = Vec::new();
    let mut total_size: u64 = 0;
    for index_in_archive in 0..total {
        let entry = match archive.by_index(index_in_archive) {
            Ok(entry) => entry,
            Err(_) => continue,
        };
        total_size = total_size.saturating_add(entry.size());
        if entries.len() < MAX_LISTED_ENTRIES {
            entries.push(json!({
                "path": entry.name().to_string(),
                "size": entry.size(),
                "is_dir": entry.is_dir(),
            }));
        }
    }
    Ok(json!({
        "status": "ready",
        "entries": entries,
        "entry_count": total,
        "listed": entries.len(),
        "shortened": total > MAX_LISTED_ENTRIES,
        "total_size": total_size,
    }))
}

/// Beyond this many bytes of decompressed entry content the text is shortened
/// and says so. Reading inside an archive is presentation data — the verified
/// original is still the whole archive — so a cap is honest, not lossy.
pub const MAX_ENTRY_TEXT_BYTES: u64 = 512 * 1024;
/// An entry claiming to decompress beyond this is not read at all: the cost
/// is real memory and the use case (reading a document) does not need it.
pub const MAX_ENTRY_SIZE_BYTES: u64 = 64 * 1024 * 1024;
/// Compression bombs: a small archive entry claiming extreme expansion is
/// refused outright. The ratio test only engages beyond a floor so ordinary
/// well-compressed logs and documents are unaffected.
const BOMB_RATIO: u64 = 100;
const BOMB_FLOOR_BYTES: u64 = 1024 * 1024;

pub fn read_indexed_archive_entry(file_id: &str, entry_path: &str) -> Result<Value, String> {
    let file = index::file_row(file_id).ok_or_else(|| "File not found.".to_string())?;
    if file.deleted {
        return Err("This file was deleted or moved.".to_string());
    }
    if !file.name.to_lowercase().ends_with(".zip") {
        return Err("Only zip archives can be read here.".to_string());
    }
    if file.size as u64 > MAX_ARCHIVE_LIST_BYTES {
        return Err("This archive is too large to read in place.".to_string());
    }
    let path = index::resolve_read_target(&file.root_id, &file.rel_path).map_err(|e| format!("{e:#}"))?;
    let handle = std::fs::File::open(&path).map_err(|error| format!("Could not open the archive: {error}"))?;
    let mut archive = zip::ZipArchive::new(handle)
        .map_err(|_| "This file is damaged or is not really a zip archive.".to_string())?;
    read_entry_from_open_archive(&mut archive, entry_path)
}

/// The reading core, separated from the index lookup so tests can exercise
/// it against real archives on disk.
fn read_entry_from_open_archive<R: std::io::Read + std::io::Seek>(
    archive: &mut zip::ZipArchive<R>,
    entry_path: &str,
) -> Result<Value, String> {
    let mut entry = archive
        .by_name(entry_path)
        .map_err(|_| "That entry is not in this archive.".to_string())?;
    if entry.is_dir() {
        return Err("That entry is a folder.".to_string());
    }
    let declared = entry.size();
    if declared > MAX_ENTRY_SIZE_BYTES {
        return Ok(json!({
            "status": "too_large",
            "path": entry_path,
            "size": declared,
        }));
    }
    let compressed = entry.compressed_size();
    if declared > BOMB_FLOOR_BYTES && compressed > 0 && declared / compressed.max(1) > BOMB_RATIO {
        return Err("This entry expands far beyond what the archive bytes promise, so it is not read.".to_string());
    }
    // Read at most cap+1 decompressed bytes; the +1 is the truncation proof,
    // and the take() bound means a lying header cannot extract more anyway.
    let mut limited = std::io::Read::take(&mut entry, MAX_ENTRY_TEXT_BYTES + 1);
    let mut bytes = Vec::new();
    use std::io::Read as _;
    limited
        .read_to_end(&mut bytes)
        .map_err(|error| format!("Could not read the entry: {error}"))?;
    let truncated = bytes.len() as u64 > MAX_ENTRY_TEXT_BYTES;
    if truncated {
        bytes.truncate(MAX_ENTRY_TEXT_BYTES as usize);
    }
    // Lossy decode: a text-reading surface shows what is there rather than
    // failing on one stray byte; a partial sequence at the truncation cut
    // becomes the replacement char, which is honest for presentation data.
    let text = String::from_utf8_lossy(&bytes).to_string();
    Ok(json!({
        "status": "ready",
        "path": entry_path,
        "size": declared,
        "text": text,
        "truncated": truncated,
    }))
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::io::Write;

    #[test]
    fn lists_entries_and_totals() {
        let dir = std::env::temp_dir().join(format!("dw-archive-test-{}", uuid::Uuid::now_v7()));
        std::fs::create_dir_all(&dir).unwrap();
        let archive_path = dir.join("sample.zip");
        {
            let file = std::fs::File::create(&archive_path).unwrap();
            let mut writer = zip::ZipWriter::new(file);
            let options = zip::write::SimpleFileOptions::default();
            writer.start_file("notes/todo.txt", options).unwrap();
            writer.write_all(b"hello").unwrap();
            writer.start_file("read me.md", options).unwrap();
            writer.write_all(b"some longer content").unwrap();
            writer.add_directory("notes/", options).unwrap();
            writer.finish().unwrap();
        }
        let handle = std::fs::File::open(&archive_path).unwrap();
        let mut archive = zip::ZipArchive::new(handle).unwrap();
        assert_eq!(archive.len(), 3);
        let first = archive.by_index(0).unwrap();
        assert_eq!(first.name(), "notes/todo.txt");
        assert_eq!(first.size(), 5);
        std::fs::remove_dir_all(&dir).ok();
    }

    #[test]
    fn entry_reading_round_trips_text_and_unicode() {
        let dir = std::env::temp_dir().join(format!("dw-archive-test-{}", uuid::Uuid::now_v7()));
        std::fs::create_dir_all(&dir).unwrap();
        let archive_path = dir.join("reading.zip");
        {
            let file = std::fs::File::create(&archive_path).unwrap();
            let mut writer = zip::ZipWriter::new(file);
            let options = zip::write::SimpleFileOptions::default();
            writer.start_file("notes/todo.txt", options).unwrap();
            writer.write_all(b"hello world").unwrap();
            writer.start_file("japanese-\u{65e5}\u{672c}\u{8a9e}.txt", options).unwrap();
            writer.write_all("こんにちは".as_bytes()).unwrap();
            writer.finish().unwrap();
        }
        let handle = std::fs::File::open(&archive_path).unwrap();
        let mut archive = zip::ZipArchive::new(handle).unwrap();
        let read = read_entry_from_open_archive(&mut archive, "notes/todo.txt").unwrap();
        assert_eq!(read["status"], json!("ready"));
        assert_eq!(read["text"], json!("hello world"));
        assert_eq!(read["truncated"], json!(false));
        let missing = read_entry_from_open_archive(&mut archive, "missing.txt");
        assert!(missing.is_err());
        std::fs::remove_dir_all(&dir).ok();
    }

    #[test]
    fn entries_beyond_the_cap_report_truncation() {
        let dir = std::env::temp_dir().join(format!("dw-archive-test-{}", uuid::Uuid::now_v7()));
        std::fs::create_dir_all(&dir).unwrap();
        let archive_path = dir.join("big.zip");
        {
            let file = std::fs::File::create(&archive_path).unwrap();
            let mut writer = zip::ZipWriter::new(file);
            let options = zip::write::SimpleFileOptions::default();
            writer.start_file("big.log", options).unwrap();
            let chunk = vec![b'a'; 64 * 1024];
            for _ in 0..((MAX_ENTRY_TEXT_BYTES as usize / chunk.len()) + 1) {
                writer.write_all(&chunk).unwrap();
            }
            writer.finish().unwrap();
        }
        let handle = std::fs::File::open(&archive_path).unwrap();
        let mut archive = zip::ZipArchive::new(handle).unwrap();
        let read = read_entry_from_open_archive(&mut archive, "big.log").unwrap();
        assert_eq!(read["truncated"], json!(true));
        assert_eq!(read["text"].as_str().unwrap().len(), MAX_ENTRY_TEXT_BYTES as usize);
        std::fs::remove_dir_all(&dir).ok();
    }

    #[test]
    fn damaged_bytes_are_not_an_archive() {
        let dir = std::env::temp_dir().join(format!("dw-archive-test-{}", uuid::Uuid::now_v7()));
        std::fs::create_dir_all(&dir).unwrap();
        let archive_path = dir.join("broken.zip");
        std::fs::write(&archive_path, b"not a zip at all").unwrap();
        let handle = std::fs::File::open(&archive_path).unwrap();
        assert!(zip::ZipArchive::new(handle).is_err());
        std::fs::remove_dir_all(&dir).ok();
    }
}
