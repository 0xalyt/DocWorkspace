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
