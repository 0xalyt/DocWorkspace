use serde::{Deserialize, Serialize};
use std::path::PathBuf;
use std::sync::{Mutex, OnceLock};

use crate::{db, util};

const FORMAT: &str = "docworkspace-editor-journal-v1";
pub const MAX_EDITOR_JOURNAL_BYTES: usize = 2 * 1024 * 1024;

#[derive(Clone, Debug, Serialize, Deserialize, PartialEq, Eq)]
pub struct EditorJournal {
    pub file_id: String,
    pub base_rev: i64,
    pub content: String,
    pub generation: u64,
    pub updated_at: i64,
}

#[derive(Clone, Debug, Serialize, Deserialize, PartialEq, Eq)]
pub struct EditorJournalState {
    pub generation: u64,
    pub journal: Option<EditorJournal>,
}

#[derive(Serialize, Deserialize)]
struct JournalRecord {
    format: String,
    file_id: String,
    base_rev: i64,
    content: String,
    generation: u64,
    updated_at: i64,
    cleared: bool,
}

fn lock() -> &'static Mutex<()> {
    static LOCK: OnceLock<Mutex<()>> = OnceLock::new();
    LOCK.get_or_init(|| Mutex::new(()))
}

fn validate_file_id(file_id: &str) -> Result<(), String> {
    let valid = !file_id.is_empty()
        && file_id.len() <= 128
        && file_id
            .chars()
            .all(|ch| ch.is_ascii_alphanumeric() || ch == '-' || ch == '_');
    if valid {
        Ok(())
    } else {
        Err("The document identity is not valid for crash recovery.".into())
    }
}

fn journal_path(file_id: &str) -> Result<PathBuf, String> {
    validate_file_id(file_id)?;
    Ok(db::data_dir()
        .join("editor-journals")
        .join(format!("{file_id}.json")))
}

fn read_record(path: &PathBuf) -> Result<Option<JournalRecord>, String> {
    let text = match std::fs::read_to_string(path) {
        Ok(text) => text,
        Err(error) if error.kind() == std::io::ErrorKind::NotFound => return Ok(None),
        Err(error) => {
            return Err(format!(
                "The crash recovery journal cannot be read: {error}"
            ))
        }
    };
    let record: JournalRecord = serde_json::from_str(&text)
        .map_err(|_| "The crash recovery journal is damaged. It was left in place.".to_string())?;
    if record.format != FORMAT {
        return Err("The crash recovery journal uses a format this app does not understand. It was left in place.".into());
    }
    Ok(Some(record))
}

fn existing_generation(path: &PathBuf) -> Result<u64, String> {
    Ok(read_record(path)?
        .map(|record| record.generation)
        .unwrap_or(0))
}

fn write_record(path: &PathBuf, record: &JournalRecord) -> Result<(), String> {
    let text = serde_json::to_string(record)
        .map_err(|_| "The crash recovery journal could not be encoded.".to_string())?;
    util::atomic_write(path, text.as_bytes())
        .map_err(|error| format!("The crash recovery journal could not be written: {error}"))
}

/// Returns false when a newer generation already reached disk first. Tauri
/// invokes can complete out of order; an older keystroke must never overwrite
/// the newest visible text.
pub fn write(file_id: &str, base_rev: i64, content: &str, generation: u64) -> Result<bool, String> {
    validate_file_id(file_id)?;
    if base_rev < 0 {
        return Err("The crash recovery revision is not valid.".into());
    }
    if content.len() > MAX_EDITOR_JOURNAL_BYTES {
        return Err("This document is too large for editor crash recovery.".into());
    }
    let path = journal_path(file_id)?;
    let _guard = lock()
        .lock()
        .map_err(|_| "The crash recovery journal is busy.")?;
    if existing_generation(&path)? > generation {
        return Ok(false);
    }
    write_record(
        &path,
        &JournalRecord {
            format: FORMAT.into(),
            file_id: file_id.into(),
            base_rev,
            content: content.into(),
            generation,
            updated_at: db::now_ms(),
            cleared: false,
        },
    )?;
    Ok(true)
}

/// A clear is itself a durable generation. Deleting the file would let a
/// delayed older write recreate a journal after the text had already been
/// committed or intentionally discarded.
pub fn clear(file_id: &str, generation: u64) -> Result<bool, String> {
    validate_file_id(file_id)?;
    let path = journal_path(file_id)?;
    let _guard = lock()
        .lock()
        .map_err(|_| "The crash recovery journal is busy.")?;
    if existing_generation(&path)? > generation {
        return Ok(false);
    }
    write_record(
        &path,
        &JournalRecord {
            format: FORMAT.into(),
            file_id: file_id.into(),
            base_rev: 0,
            content: String::new(),
            generation,
            updated_at: db::now_ms(),
            cleared: true,
        },
    )?;
    Ok(true)
}

pub fn read(file_id: &str) -> Result<EditorJournalState, String> {
    let path = journal_path(file_id)?;
    let _guard = lock()
        .lock()
        .map_err(|_| "The crash recovery journal is busy.")?;
    let Some(record) = read_record(&path)? else {
        return Ok(EditorJournalState {
            generation: 0,
            journal: None,
        });
    };
    let generation = record.generation;
    if record.cleared {
        return Ok(EditorJournalState {
            generation,
            journal: None,
        });
    }
    if record.file_id != file_id {
        return Err(
            "The crash recovery journal belongs to a different document. It was left in place."
                .into(),
        );
    }
    Ok(EditorJournalState {
        generation,
        journal: Some(EditorJournal {
            file_id: record.file_id,
            base_rev: record.base_rev,
            content: record.content,
            generation: record.generation,
            updated_at: record.updated_at,
        }),
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    fn id() -> String {
        format!("journal-{}", uuid::Uuid::now_v7())
    }

    #[test]
    fn journal_round_trips_exact_text_and_newer_generation() {
        let file_id = id();
        let text = "alpha\r\nunicode — \r\n";
        assert_eq!(write(&file_id, 7, text, 10).unwrap(), true);
        let journal = read(&file_id).unwrap().journal.unwrap();
        assert_eq!(journal.content, text);
        assert_eq!(journal.base_rev, 7);
        assert_eq!(journal.generation, 10);
    }

    #[test]
    fn stale_generation_cannot_overwrite_newer_text() {
        let file_id = id();
        assert_eq!(write(&file_id, 1, "newer", 20).unwrap(), true);
        assert_eq!(write(&file_id, 1, "older", 19).unwrap(), false);
        assert_eq!(read(&file_id).unwrap().journal.unwrap().content, "newer");
    }

    #[test]
    fn clear_is_a_generation_barrier() {
        let file_id = id();
        assert_eq!(write(&file_id, 1, "draft", 20).unwrap(), true);
        assert_eq!(clear(&file_id, 21).unwrap(), true);
        let state = read(&file_id).unwrap();
        assert_eq!(state.journal, None);
        assert_eq!(state.generation, 21);
        assert_eq!(write(&file_id, 1, "delayed old draft", 20).unwrap(), false);
        assert_eq!(read(&file_id).unwrap().journal, None);
        assert_eq!(write(&file_id, 2, "new edit", 22).unwrap(), true);
        assert_eq!(read(&file_id).unwrap().journal.unwrap().content, "new edit");
    }

    #[test]
    fn corrupt_journal_is_preserved_and_refuses_overwrite() {
        let file_id = id();
        let path = journal_path(&file_id).unwrap();
        std::fs::create_dir_all(path.parent().unwrap()).unwrap();
        std::fs::write(&path, "not-json").unwrap();
        assert!(read(&file_id).unwrap_err().contains("damaged"));
        assert!(write(&file_id, 1, "replacement", 30).is_err());
        assert_eq!(std::fs::read_to_string(&path).unwrap(), "not-json");
    }

    #[test]
    fn unsafe_file_ids_are_rejected() {
        assert!(write("../outside", 1, "x", 1).is_err());
        assert!(read("").is_err());
    }
}
