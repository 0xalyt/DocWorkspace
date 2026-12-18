use anyhow::{Context, Result};
use rusqlite::{params, OptionalExtension};
use serde::Serialize;
use std::io::Write;
use std::path::{Path, PathBuf};

use crate::{db, index, paths, util};

/// Terminal outcome of an edit operation. The host never reports APPLIED
/// before the file is durably replaced and the revision row is committed.
#[derive(Serialize, Debug, Clone)]
#[serde(tag = "status")]
pub enum Outcome {
    #[serde(rename = "APPLIED")]
    Applied {
        op_id: String,
        file_id: String,
        new_rev: i64,
        content_hash: String,
        size: i64,
    },
    #[serde(rename = "CONFLICT")]
    Conflict {
        op_id: String,
        file_id: String,
        reason: String,
        current_rev: i64,
        current_hash: String,
        current_size: i64,
        conflict_file_id: String,
        conflict_name: String,
    },
    #[serde(rename = "REJECTED")]
    Rejected {
        op_id: String,
        error: String,
        detail: String,
    },
    #[serde(rename = "IN_PROGRESS")]
    InProgress { op_id: String },
    /// The durable intent survived, but nothing on disk can prove the outcome.
    /// Never folded into APPLIED, CONFLICT or REJECTED: a retry of the same op
    /// id must get this answer back instead of a fabricated verdict.
    #[serde(rename = "UNKNOWN_RECOVERY")]
    Unknown { op_id: String, detail: String },
}

pub struct ApplyOp {
    pub op_id: String,
    pub device_id: String,
    pub file_id: String,
    pub base_rev: i64,
    pub content: Vec<u8>,
    pub content_hash: String,
    /// Large binary replacements arrive as verified host-side staging. They
    /// must stream through apply/commit paths instead of being materialised in
    /// memory as `content`.
    pub content_file: Option<PathBuf>,
}

fn op_content_len(op: &ApplyOp) -> i64 {
    op.content_file
        .as_ref()
        .and_then(|path| std::fs::metadata(path).ok())
        .map(|meta| meta.len() as i64)
        .unwrap_or(op.content.len() as i64)
}

fn op_content_hash_matches(op: &ApplyOp) -> bool {
    let actual = if let Some(path) = &op.content_file {
        match util::blake3_file(path) {
            Ok(hash) => hash,
            Err(_) => return false,
        }
    } else {
        util::blake3_hex(&op.content)
    };
    actual == op.content_hash
}

/// Streams the payload into an already unique temp path and returns the hash
/// of the bytes that actually landed. Large replacements never become a Vec.
fn write_op_content_temp(op: &ApplyOp, target: &Path) -> std::io::Result<String> {
    if let Some(source) = &op.content_file {
        // The temp name is derived from the durable op id. A crash can leave a
        // partial copy behind, and retry must replace it rather than turning a
        // recoverable interruption into a permanent create-new failure.
        let _ = std::fs::remove_file(target);
        let (_, hash) = util::copy_file_and_blake3(source, target)?;
        return Ok(hash);
    }
    let mut file = std::fs::File::create(target)?;
    file.write_all(&op.content)?;
    file.sync_all()?;
    Ok(util::blake3_hex(&op.content))
}

fn atomic_write_op_content(op: &ApplyOp, target: &Path) -> std::io::Result<()> {
    if op.content_file.is_none() {
        return util::atomic_write(target, &op.content);
    }
    let dir = target
        .parent()
        .ok_or_else(|| std::io::Error::new(std::io::ErrorKind::InvalidInput, "no parent"))?;
    std::fs::create_dir_all(dir)?;
    let tmp = dir.join(format!(".dw-{}.tmp", uuid::Uuid::now_v7()));
    let copied = util::copy_file_and_blake3(
        op.content_file.as_ref().expect("checked content_file"),
        &tmp,
    );
    let (_, hash) = match copied {
        Ok(value) => value,
        Err(error) => {
            let _ = std::fs::remove_file(&tmp);
            return Err(error);
        }
    };
    if hash != op.content_hash {
        let _ = std::fs::remove_file(&tmp);
        return Err(std::io::Error::new(
            std::io::ErrorKind::InvalidData,
            "staged payload hash changed before conflict copy",
        ));
    }
    if let Err(error) = util::atomic_replace(target, &tmp) {
        let _ = std::fs::remove_file(&tmp);
        return Err(error);
    }
    util::flush_dir(dir);
    Ok(())
}

pub fn apply(op: ApplyOp) -> Result<Outcome> {
    let conn = db::db().conn();

    // Idempotency: an op id is a primary key, so a retry never applies twice.
    if let Ok((owner, state, new_rev, new_hash, conflict_file_id, error, detail)) = conn.query_row(
        "SELECT device_id, state, new_rev, new_hash, conflict_file_id, error, detail FROM ops WHERE op_id = ?1",
        [&op.op_id],
        |row| {
            Ok((
                row.get::<_, String>(0)?,
                row.get::<_, String>(1)?,
                row.get::<_, Option<i64>>(2)?,
                row.get::<_, Option<String>>(3)?,
                row.get::<_, Option<String>>(4)?,
                row.get::<_, Option<String>>(5)?,
                row.get::<_, Option<String>>(6)?,
            ))
        },
    ) {
        // An op id belongs to the device that created it. Without this, a
        // second paired phone that guessed an id could read another device's
        // committed hash/revision through its own idempotent retry.
        if owner != op.device_id {
            return Ok(Outcome::Rejected {
                op_id: op.op_id,
                error: "OP_ID_REUSED".into(),
                detail: "this operation id belongs to another device".into(),
            });
        }
        match state.as_str() {
            "COMMITTED" => {
                let file = index::file_row(&op.file_id);
                return Ok(Outcome::Applied {
                    op_id: op.op_id.clone(),
                    file_id: op.file_id.clone(),
                    new_rev: new_rev.unwrap_or(0),
                    content_hash: new_hash.unwrap_or_default(),
                    size: file.map(|f| f.size).unwrap_or(op_content_len(&op)),
                });
            }
            "CONFLICT" => {
                let file = index::file_row(&op.file_id);
                let conflict_id = conflict_file_id.unwrap_or_default();
                let conflict_file = index::file_row(&conflict_id);
                return Ok(Outcome::Conflict {
                    op_id: op.op_id,
                    file_id: op.file_id,
                    reason: error.unwrap_or_else(|| "CONFLICT".into()),
                    current_rev: file.as_ref().map(|f| f.rev).unwrap_or(new_rev.unwrap_or(0)),
                    current_hash: file
                        .as_ref()
                        .map(|f| f.content_hash.clone())
                        .unwrap_or_default(),
                    current_size: file.as_ref().map(|f| f.size).unwrap_or(0),
                    conflict_name: conflict_file.map(|f| f.name).unwrap_or_default(),
                    conflict_file_id: conflict_id,
                });
            }
            "INTENT_RECEIVED" | "PREPARING" | "APPLYING" => {
                // The bytes on disk can prove this commit landed even when the
                // ledger row never reached COMMITTED (a crash between the two
                // writes). Only answer IN_PROGRESS when nothing is provable.
                if let Some(new_rev) = finalize_if_disk_proves(&conn, &op.op_id)? {
                    let file = index::file_row(&op.file_id);
                    return Ok(Outcome::Applied {
                        op_id: op.op_id.clone(),
                        file_id: op.file_id.clone(),
                        new_rev,
                        content_hash: file
                            .as_ref()
                            .map(|f| f.content_hash.clone())
                            .unwrap_or_default(),
                        size: file.map(|f| f.size).unwrap_or(op_content_len(&op)),
                    });
                }
                return Ok(Outcome::InProgress { op_id: op.op_id });
            }
            // A terminal rejection is replayed, never re-run. Retrying used to
            // fall through to a fresh attempt whose intent INSERT collided with
            // the primary key, and the client was told "INTERNAL" — a promise
            // that the edit failed when the host had actually refused it for a
            // reason it had already written down.
            "REJECTED" => {
                return Ok(Outcome::Rejected {
                    op_id: op.op_id,
                    error: error.unwrap_or_else(|| "REJECTED".into()),
                    detail: detail.filter(|d| !d.is_empty()).unwrap_or_else(|| {
                        "the PC refused this edit; its reason is recorded on the host".into()
                    }),
                });
            }
            // Recovery could not prove the outcome. The only honest answer is
            // that it is unknown; re-running the payload would be a guess, and
            // re-running is exactly what would write over evidence.
            "UNKNOWN_RECOVERY" => {
                return Ok(Outcome::Unknown {
                    op_id: op.op_id,
                    detail: error.filter(|d| !d.is_empty()).unwrap_or_else(|| {
                        "the PC cannot prove whether this edit was written; it needs recovery".into()
                    }),
                });
            }
            _ => {}
        }
    }

    // A content hash mismatch means the payload was corrupted or truncated.
    if !op_content_hash_matches(&op) {
        return Ok(Outcome::Rejected {
            op_id: op.op_id,
            error: "HASH_MISMATCH".into(),
            detail: "payload does not match its declared Blake3 hash".into(),
        });
    }

    let file = match index::file_row(&op.file_id) {
        Some(f) => f,
        None => {
            return Ok(Outcome::Rejected {
                op_id: op.op_id,
                error: "UNKNOWN_FILE".into(),
                detail: "file is not in the index; rescan the roots".into(),
            })
        }
    };

    let root = index::root_path(&file.root_id)?;

    // Durable intent before anything on disk changes.
    if let Err(e) = conn.execute(
        "INSERT INTO ops (op_id, device_id, file_id, base_rev, state, intent_hash, base_hash, created_at, updated_at)
         VALUES (?1, ?2, ?3, ?4, 'INTENT_RECEIVED', ?5, ?6, ?7, ?7)",
        params![
            op.op_id,
            op.device_id,
            op.file_id,
            op.base_rev,
            op.content_hash,
            file.content_hash,
            db::now_ms()
        ],
    ) {
        // The ledger could not be written, so nothing has touched the document
        // yet and the same op id is safe to retry. A storage condition the user
        // can act on is named as one instead of arriving as an opaque INTERNAL
        // failure that says nothing about what happened to the document.
        if is_database_full(&e) {
            return Ok(Outcome::Rejected {
                op_id: op.op_id,
                error: "DISK_FULL".into(),
                detail: "the PC has no free space for its index; the document was not changed"
                    .into(),
            });
        }
        if is_database_unwritable(&e) {
            return Ok(Outcome::Rejected {
                op_id: op.op_id,
                error: "INDEX_UNAVAILABLE".into(),
                detail: "the PC's index could not be written, so nothing was changed; try again"
                    .into(),
            });
        }
        return Err(e.into());
    }

    // Identical content: nothing to write, and no new revision is justified.
    if !file.deleted && file.content_hash == op.content_hash {
        conn.execute(
            "UPDATE ops SET state = 'COMMITTED', new_rev = ?1, new_hash = ?2, updated_at = ?3 WHERE op_id = ?4",
            params![file.rev, file.content_hash, db::now_ms(), op.op_id],
        )?;
        return Ok(Outcome::Applied {
            op_id: op.op_id,
            file_id: op.file_id,
            new_rev: file.rev,
            content_hash: file.content_hash,
            size: file.size,
        });
    }

    // Optimistic lock: a stale base revision is a conflict, never an overwrite.
    if file.deleted || file.rev != op.base_rev {
        let reason = if file.deleted {
            "DELETED_ON_HOST"
        } else {
            "BASE_REV_MISMATCH"
        };
        conn.execute(
            "UPDATE ops SET state = 'PREPARING', updated_at = ?1 WHERE op_id = ?2",
            params![db::now_ms(), op.op_id],
        )?;
        let (conflict_id, conflict_name) = match write_conflict_copy(&root, &file, &op) {
            Ok(v) => v,
            Err(e) => {
                conn.execute(
                    "UPDATE ops SET state = 'REJECTED', error = ?1, updated_at = ?2 WHERE op_id = ?3",
                    params![format!("conflict copy failed: {e}"), db::now_ms(), op.op_id],
                )?;
                return Ok(Outcome::Rejected {
                    op_id: op.op_id,
                    error: "CONFLICT_COPY_FAILED".into(),
                    detail: format!("{e:#}"),
                });
            }
        };
        conn.execute(
            "UPDATE ops SET state = 'CONFLICT', new_rev = ?1, new_hash = ?2, conflict_file_id = ?3, error = ?4, updated_at = ?5 WHERE op_id = ?6",
            params![file.rev, file.content_hash, conflict_id, reason, db::now_ms(), op.op_id],
        )?;
        let conflict_row_id = uuid::Uuid::now_v7().to_string();
        conn.execute(
            "INSERT INTO conflicts (id, op_id, file_id, conflict_file_id, device_id, reason, created_at)
             VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7)",
            params![conflict_row_id, op.op_id, op.file_id, conflict_id, op.device_id, reason, db::now_ms()],
        )?;
        return Ok(Outcome::Conflict {
            op_id: op.op_id,
            file_id: op.file_id.clone(),
            reason: reason.into(),
            current_rev: file.rev,
            current_hash: file.content_hash.clone(),
            current_size: file.size,
            conflict_file_id: conflict_id,
            conflict_name,
        });
    }

    // --- Apply. Original is preserved as a version backup until the commit lands.
    let target = match index::resolve_target(&file.root_id, &file.rel_path, false) {
        Ok(p) => p,
        Err(e) => {
            conn.execute(
                "UPDATE ops SET state = 'REJECTED', error = ?1, updated_at = ?2 WHERE op_id = ?3",
                params![format!("{e:#}"), db::now_ms(), op.op_id],
            )?;
            return Ok(Outcome::Rejected {
                op_id: op.op_id,
                error: "PATH_NOT_ALLOWED".into(),
                detail: format!("{e:#}"),
            });
        }
    };

    conn.execute(
        "UPDATE ops SET state = 'PREPARING', updated_at = ?1 WHERE op_id = ?2",
        params![db::now_ms(), op.op_id],
    )?;

    // Re-validate against the actual file (external edits between index and now).
    let on_disk_hash = match util::blake3_file(&target) {
        Ok(h) => h,
        Err(e) => {
            let (code, detail) = classify_write_error(&anyhow::Error::new(e));
            reject_op(&conn, &op.op_id, code, &detail);
            return Ok(Outcome::Rejected {
                op_id: op.op_id,
                error: code.into(),
                detail,
            });
        }
    };
    if on_disk_hash != file.content_hash {
        // Someone changed the file outside DocWorkspace. Never overwrite those
        // bytes and never make the phone guess: adopt what is on disk, keep the
        // phone's version beside it, and report a conflict both sides can see.
        return external_change_conflict(&conn, &root, &file, &op, &target, &on_disk_hash);
    }

    let backup_path = match backup_version(&file, &target) {
        Ok(path) => path,
        Err(e) => {
            let (code, detail) = classify_write_error(&e);
            reject_op(&conn, &op.op_id, code, &detail);
            return Ok(Outcome::Rejected {
                op_id: op.op_id,
                error: code.into(),
                detail,
            });
        }
    };

    let dir = target.parent().context("target has no parent")?;
    let temp_path = dir.join(format!(".dw-{}.tmp", op.op_id));
    let temp_hash = match write_op_content_temp(&op, &temp_path) {
        Ok(hash) => hash,
        Err(e) => {
            let _ = std::fs::remove_file(&temp_path);
            let (code, detail) = classify_write_error(&anyhow::Error::new(e));
            reject_op(&conn, &op.op_id, code, &detail);
            return Ok(Outcome::Rejected {
                op_id: op.op_id,
                error: code.into(),
                detail,
            });
        }
    };
    if temp_hash != op.content_hash {
        let _ = std::fs::remove_file(&temp_path);
        conn.execute(
            "UPDATE ops SET state = 'REJECTED', error = 'HASH_MISMATCH', updated_at = ?1 WHERE op_id = ?2",
            params![db::now_ms(), op.op_id],
        )?;
        return Ok(Outcome::Rejected {
            op_id: op.op_id,
            error: "HASH_MISMATCH".into(),
            detail: "written temp file did not verify".into(),
        });
    }

    // The temp file was written from bytes we hashed, but the target can still
    // change while it is being written. Re-check immediately before the swap
    // instead of trusting a hash that is now seconds old.
    let still_on_disk = match util::blake3_file(&target) {
        Ok(hash) => hash,
        Err(e) => {
            let _ = std::fs::remove_file(&temp_path);
            let (code, detail) = classify_write_error(&anyhow::Error::new(e));
            reject_op(&conn, &op.op_id, code, &detail);
            return Ok(Outcome::Rejected {
                op_id: op.op_id,
                error: code.into(),
                detail,
            });
        }
    };
    if still_on_disk != file.content_hash {
        let _ = std::fs::remove_file(&temp_path);
        return external_change_conflict(&conn, &root, &file, &op, &target, &still_on_disk);
    }

    conn.execute(
        "UPDATE ops SET state = 'APPLYING', updated_at = ?1 WHERE op_id = ?2",
        params![db::now_ms(), op.op_id],
    )?;

    if let Err(e) = util::atomic_replace(&target, &temp_path) {
        let _ = std::fs::remove_file(&temp_path);
        let (code, detail) = classify_replace_error(&e, &file, &target);
        reject_op(&conn, &op.op_id, code, &detail);
        return Ok(Outcome::Rejected {
            op_id: op.op_id,
            error: code.into(),
            detail,
        });
    }
    // ReplaceFileW/MoveFileEx move the entry; without flushing the directory the
    // rename can be lost by a power cut even though the bytes were fsynced.
    util::flush_dir(dir);

    let new_rev = file.rev + 1;
    let size = op_content_len(&op);
    let persisted = (|| -> rusqlite::Result<()> {
        conn.execute(
            "UPDATE files SET size = ?1, rev = ?2, content_hash = ?3, mtime = ?4, deleted = 0, deleted_kind = '', updated_at = ?5 WHERE id = ?6",
            params![size, new_rev, op.content_hash, db::now_ms(), db::now_ms(), file.id],
        )?;
        index::update_text_index(&conn, &file.id, &file.rel_path, &target, size)?;
        // No copy means the policy declined (too large, empty, or already
        // stored), not that the save is unprotected: the previous bytes are
        // either unrepresentable as a snapshot or already restorable.
        if let Some(path) = &backup_path {
            conn.execute(
                "INSERT INTO versions (id, file_id, rev, content_hash, size, path, created_at, device)
                 VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8)",
                params![
                    uuid::Uuid::now_v7().to_string(),
                    file.id,
                    file.rev,
                    file.content_hash,
                    file.size,
                    path.to_string_lossy().to_string(),
                    db::now_ms(),
                    // The snapshot holds the bytes this op replaced, so the op's
                    // device is the one whose change lost them.
                    op.device_id
                ],
            )?;
        }
        conn.execute(
            "UPDATE ops SET state = 'COMMITTED', new_rev = ?1, new_hash = ?2, updated_at = ?3 WHERE op_id = ?4",
            params![new_rev, op.content_hash, db::now_ms(), op.op_id],
        )?;
        Ok(())
    })();
    if let Err(e) = persisted {
        // The bytes are on disk. If the ledger did not learn about them, prove
        // the commit from disk instead of leaving the op stuck in APPLYING.
        if let Ok(Some(rev)) = finalize_if_disk_proves(&conn, &op.op_id) {
            return Ok(Outcome::Applied {
                op_id: op.op_id,
                file_id: op.file_id,
                new_rev: rev,
                content_hash: op.content_hash,
                size,
            });
        }
        return Err(e.into());
    }
    prune_versions(&file.id, 20);

    Ok(Outcome::Applied {
        op_id: op.op_id,
        file_id: op.file_id,
        new_rev,
        content_hash: op.content_hash,
        size,
    })
}

/// Record a terminal rejection in the durable ledger.
///
/// Every failure that happens *after* the intent row exists must be written
/// back. Otherwise `/v1/ops/query` has nothing to report and the client retries
/// an operation that can never succeed — a full disk or a permission change
/// used to do exactly that.
fn reject_op(conn: &rusqlite::Connection, op_id: &str, error: &str, detail: &str) {
    let _ = conn.execute(
        "UPDATE ops SET state = 'REJECTED', error = ?1, detail = ?2, updated_at = ?3
         WHERE op_id = ?4 AND state NOT IN ('COMMITTED', 'CONFLICT')",
        params![error, detail, db::now_ms(), op_id],
    );
}

/// SQLite reports a full volume as `SQLITE_FULL`; the bundled build always
/// carries the text, and matching on it keeps this independent of the ffi enum
/// naming across rusqlite releases.
/// A read-only or otherwise unwritable index is a storage failure, not an
/// internal bug: the edit was not attempted and the phone can retry it.
pub(crate) fn is_database_unwritable(error: &rusqlite::Error) -> bool {
    match error {
        rusqlite::Error::SqliteFailure(code, message) => {
            code.code == rusqlite::ffi::ErrorCode::ReadOnly
                || message
                    .as_deref()
                    .map(|text| text.to_ascii_lowercase().contains("readonly"))
                    .unwrap_or(false)
        }
        _ => false,
    }
}

pub(crate) fn is_database_full(error: &rusqlite::Error) -> bool {
    match error {
        rusqlite::Error::SqliteFailure(code, message) => {
            code.code == rusqlite::ffi::ErrorCode::DiskFull
                || message
                    .as_deref()
                    .map(|text| text.to_ascii_lowercase().contains("disk is full"))
                    .unwrap_or(false)
        }
        _ => false,
    }
}

/// Translate an I/O failure into the contract code the client shows.
pub(crate) fn classify_write_error(error: &anyhow::Error) -> (&'static str, String) {
    if let Some(io) = error.downcast_ref::<std::io::Error>() {
        if io.kind() == std::io::ErrorKind::PermissionDenied {
            return (
                "PERMISSION_DENIED",
                "the file is read-only or open in another program".into(),
            );
        }
        if let Some(code) = io.raw_os_error() {
            // 5 access denied, 13/EACCES, 32/33 sharing violation,
            // 39/112 disk full, 28/ENOSPC on the non-Windows build.
            return match code {
                5 | 13 | 32 | 33 => (
                    "PERMISSION_DENIED",
                    "the file is read-only or open in another program".into(),
                ),
                39 | 112 | 28 => (
                    "DISK_FULL",
                    "there is not enough free space on the PC".into(),
                ),
                // Never forward the OS message: it can contain a host path.
                _ => ("WRITE_FAILED", "the PC could not write this file".into()),
            };
        }
        return ("WRITE_FAILED", "the PC could not write this file".into());
    }
    ("WRITE_FAILED", "the PC could not write this file".into())
}

/// A replace can fail because the file is open elsewhere, read-only, or on a
/// full volume. Say which, because the next action differs.
fn classify_replace_error(
    error: &std::io::Error,
    _file: &index::FileRow,
    _target: &Path,
) -> (&'static str, String) {
    match error.raw_os_error() {
        Some(5) | Some(13) | Some(32) | Some(33) => (
            "PERMISSION_DENIED",
            "the file is read-only or open in another program".into(),
        ),
        Some(39) | Some(112) | Some(28) => (
            "DISK_FULL",
            "there is not enough free space on the PC".into(),
        ),
        _ => (
            "REPLACE_FAILED",
            "the PC could not replace this file".into(),
        ),
    }
}

/// Adopt content that changed outside DocWorkspace and preserve the phone's
/// bytes beside it. The index must move to the bytes that actually exist, or
/// the next write keeps tripping over a revision nobody can satisfy.
fn external_change_conflict(
    conn: &rusqlite::Connection,
    root: &Path,
    file: &index::FileRow,
    op: &ApplyOp,
    target: &Path,
    disk_hash: &str,
) -> Result<Outcome> {
    let meta = std::fs::metadata(target).ok();
    let size = meta.as_ref().map(|m| m.len() as i64).unwrap_or(file.size);
    let mtime = meta
        .and_then(|m| m.modified().ok())
        .and_then(|t| t.duration_since(std::time::UNIX_EPOCH).ok())
        .map(|d| d.as_millis() as i64)
        .unwrap_or(0);
    let current_rev = file.rev + 1;
    conn.execute(
        "UPDATE files SET size = ?1, rev = ?2, content_hash = ?3, mtime = ?4, updated_at = ?5 WHERE id = ?6",
        params![size, current_rev, disk_hash, mtime, db::now_ms(), file.id],
    )?;
    let (conflict_id, conflict_name) = match write_conflict_copy(root, file, op) {
        Ok(value) => value,
        Err(e) => {
            crate::diag_eprintln!("[ops] conflict copy failed: {e:#}");
            reject_op(
                conn,
                &op.op_id,
                "CONFLICT_COPY_FAILED",
                "the PC could not keep a copy of the conflicting version",
            );
            return Ok(Outcome::Rejected {
                op_id: op.op_id.clone(),
                error: "CONFLICT_COPY_FAILED".into(),
                detail: format!("{e:#}"),
            });
        }
    };
    conn.execute(
        "UPDATE ops SET state = 'CONFLICT', new_rev = ?1, new_hash = ?2, conflict_file_id = ?3,
         error = 'EXTERNAL_MODIFIED', detail = ?4, updated_at = ?5 WHERE op_id = ?6",
        params![
            current_rev,
            disk_hash,
            conflict_id,
            "the file changed outside DocWorkspace; both versions are kept",
            db::now_ms(),
            op.op_id
        ],
    )?;
    conn.execute(
        "INSERT INTO conflicts (id, op_id, file_id, conflict_file_id, device_id, reason, created_at)
         VALUES (?1, ?2, ?3, ?4, ?5, 'EXTERNAL_MODIFIED', ?6)",
        params![
            uuid::Uuid::now_v7().to_string(),
            op.op_id,
            op.file_id,
            conflict_id,
            op.device_id,
            db::now_ms()
        ],
    )?;
    Ok(Outcome::Conflict {
        op_id: op.op_id.clone(),
        file_id: op.file_id.clone(),
        reason: "EXTERNAL_MODIFIED".into(),
        current_rev,
        current_hash: disk_hash.to_string(),
        current_size: size,
        conflict_file_id: conflict_id,
        conflict_name,
    })
}

/// Capture the bytes a write is about to replace.
///
/// `Ok(None)` means the policy chose not to keep a copy: the file is
/// larger than `SNAPSHOT_MAX_BYTES`, or this exact content is already stored.
/// `Err` means a copy was needed and failed, which must reject the write rather
/// than proceed unprotected.
///
/// This used to copy unconditionally, so twenty saves of a 500 MB document
/// could cost 10 GB while a scan of the same document stored nothing at all.
/// Ordinary writes keep this bound; restore uses the stricter rollback rule below.
fn backup_version(file: &index::FileRow, source: &Path) -> Result<Option<PathBuf>> {
    backup_version_with_policy(file, source, true)
}

/// A restore is the one write where keeping the replaced bytes is not optional:
/// the user chose to roll back, so the thing being replaced must itself be
/// recoverable even when it is larger than ordinary edit history allows.
fn backup_version_before_restore(file: &index::FileRow, source: &Path) -> Result<Option<PathBuf>> {
    backup_version_with_policy(file, source, false)
}

fn backup_version_with_policy(
    file: &index::FileRow,
    source: &Path,
    enforce_snapshot_cap: bool,
) -> Result<Option<PathBuf>> {
    let size = std::fs::metadata(source)
        .map(|meta| meta.len() as i64)
        .unwrap_or(file.size);
    if size < 0
        || (enforce_snapshot_cap && size > index::SNAPSHOT_MAX_BYTES)
        || file.content_hash.is_empty()
    {
        return Ok(None);
    }

    // The same content may already be on disk from an earlier save, a scan or a
    // restore. Re-copying it would spend the same bytes twice and then let
    // pruning delete a file another row still points at.
    if let Ok(conn) = db::db().read() {
        let existing: Option<String> = conn
            .query_row(
                "SELECT path FROM versions WHERE file_id = ?1 AND content_hash = ?2 LIMIT 1",
                params![file.id, file.content_hash],
                |row| row.get(0),
            )
            .optional()?;
        if let Some(path) = existing {
            if Path::new(&path).is_file() {
                return Ok(None);
            }
        }
    }

    let dir = db::backups_dir().join(&file.id);
    std::fs::create_dir_all(&dir)?;
    let path = dir.join(format!("{}-{}.bak", file.rev, db::now_ms()));
    std::fs::copy(source, &path).context("copying version backup")?;
    if let Ok(handle) = std::fs::File::open(&path) {
        let _ = handle.sync_all();
    }
    Ok(Some(path))
}

fn prune_versions(file_id: &str, keep: usize) {
    let Ok(conn) = db::db().read() else { return };
    let mut stmt = match conn
        .prepare("SELECT id, path FROM versions WHERE file_id = ?1 ORDER BY created_at DESC")
    {
        Ok(s) => s,
        Err(_) => return,
    };
    let rows: Vec<(String, String)> = stmt
        .query_map([file_id], |row| Ok((row.get(0)?, row.get(1)?)))
        .map(|r| r.filter_map(|x| x.ok()).collect())
        .unwrap_or_default();
    drop(stmt);
    for (id, path) in rows.into_iter().skip(keep) {
        let _ = std::fs::remove_file(path);
        let _ = conn.execute("DELETE FROM versions WHERE id = ?1", [&id]);
    }
}

fn sanitize_device(device_id: &str) -> String {
    let name = crate::identity::device_name(device_id);
    let cleaned: String = name
        .chars()
        .map(|c| {
            if c.is_alphanumeric() || c == ' ' || c == '-' || c == '_' {
                c
            } else {
                '-'
            }
        })
        .collect();
    let trimmed = cleaned.trim().to_string();
    if trimmed.is_empty() {
        device_id.chars().take(8).collect()
    } else {
        trimmed.chars().take(32).collect()
    }
}

/// Preserve the incoming content next to the original. Never overwrites.
fn write_conflict_copy(
    root: &Path,
    file: &index::FileRow,
    op: &ApplyOp,
) -> Result<(String, String)> {
    let rel = Path::new(&file.rel_path);
    let parent_rel = rel
        .parent()
        .map(|p| p.to_string_lossy().replace('\\', "/"))
        .unwrap_or_default();
    let stem = rel
        .file_stem()
        .map(|s| s.to_string_lossy().to_string())
        .unwrap_or_else(|| "document".into());
    let ext = rel
        .extension()
        .map(|e| format!(".{}", e.to_string_lossy()))
        .unwrap_or_default();

    let dir_rel = if parent_rel.is_empty() {
        String::new()
    } else {
        parent_rel
    };
    // A file share points at one file, so its conflict copy belongs beside that
    // file in the folder the user chose. The share itself still exposes only
    // the original name.
    let file_share = index::root_is_file(&file.root_id);
    let dir = if file_share {
        root.parent()
            .map(|p| p.to_path_buf())
            .context("shared file has no folder")?
    } else if dir_rel.is_empty() {
        paths::resolve_dir(root, "")?
    } else {
        paths::resolve_dir(root, &dir_rel)?
    };

    let stamp = chrono::Utc::now().format("%Y-%m-%d %H%M%S");
    let device = sanitize_device(&op.device_id);
    let mut name = format!("{stem} (conflict from {device} {stamp}){ext}");
    let mut counter = 2;
    while dir.join(&name).exists() {
        name = format!("{stem} (conflict from {device} {stamp} {counter}){ext}");
        counter += 1;
    }

    let full = dir.join(&name);
    crate::paths::validate_rel(&name)?;
    atomic_write_op_content(op, &full).context("writing conflict copy")?;

    let rel_path = if file_share || dir_rel.is_empty() {
        name.clone()
    } else {
        format!("{dir_rel}/{name}")
    };
    let hash = op.content_hash.clone();
    let id = index::register_new_file(&file.root_id, &rel_path, op_content_len(op), &hash)?;
    Ok((id, name))
}

/// Roll a document back to bytes that were preserved earlier.
///
/// Unlike `apply`, this is the host operator's explicit recovery action, so it
/// is allowed to recreate a file that has vanished from disk: there are no
/// bytes left to prove anything with, and refusing would make a lost file
/// unrecoverable. An externally edited file is still never clobbered.
pub fn restore_content(
    op_id: String,
    device_id: String,
    file_id: String,
    content_path: &Path,
    content_hash: String,
    content_size: i64,
) -> Result<Outcome> {
    let conn = db::db().conn();

    // Restore is a network operation too, so a retry must be as safe as an
    // ordinary edit: the same op id returns its recorded outcome and never
    // increments the document twice after a lost response.
    if let Ok((owner, state, intent_hash, new_rev, new_hash, error, detail)) = conn.query_row(
        "SELECT device_id, state, intent_hash, new_rev, new_hash, error, detail FROM ops WHERE op_id = ?1",
        [&op_id],
        |row| {
            Ok((
                row.get::<_, String>(0)?,
                row.get::<_, String>(1)?,
                row.get::<_, String>(2)?,
                row.get::<_, Option<i64>>(3)?,
                row.get::<_, Option<String>>(4)?,
                row.get::<_, Option<String>>(5)?,
                row.get::<_, Option<String>>(6)?,
            ))
        },
    ) {
        if owner != device_id || intent_hash != content_hash {
            return Ok(Outcome::Rejected {
                op_id,
                error: "OP_ID_REUSED".into(),
                detail: "this operation id already belongs to a different restore".into(),
            });
        }
        match state.as_str() {
            "COMMITTED" => {
                return Ok(Outcome::Applied {
                    op_id,
                    file_id,
                    new_rev: new_rev.unwrap_or(0),
                    content_hash: new_hash.unwrap_or_else(|| content_hash.clone()),
                    size: content_size,
                });
            }
            "REJECTED" => {
                return Ok(Outcome::Rejected {
                    op_id,
                    error: error.unwrap_or_else(|| "REJECTED".into()),
                    detail: detail.filter(|d| !d.is_empty()).unwrap_or_else(|| {
                        "the PC refused this restore; its reason is recorded on the host".into()
                    }),
                });
            }
            "UNKNOWN_RECOVERY" => {
                return Ok(Outcome::Unknown {
                    op_id,
                    detail: error.filter(|d| !d.is_empty()).unwrap_or_else(|| {
                        "the PC cannot prove whether this restore was written; it needs recovery".into()
                    }),
                });
            }
            _ => return Ok(Outcome::InProgress { op_id }),
        }
    }

    let file = match index::file_row(&file_id) {
        Some(f) => f,
        None => {
            return Ok(Outcome::Rejected {
                op_id,
                error: "UNKNOWN_FILE".into(),
                detail: "file is not in the index; rescan the roots".into(),
            })
        }
    };

    let target = match index::resolve_target(&file.root_id, &file.rel_path, true) {
        Ok(t) => t,
        Err(e) => {
            return Ok(Outcome::Rejected {
                op_id,
                error: "PATH_NOT_ALLOWED".into(),
                detail: format!("{e:#}"),
            })
        }
    };

    let on_disk = util::blake3_file(&target).ok();
    if let Some(hash) = on_disk.as_deref() {
        // Something changed the file after the last scan. Restoring would lose
        // those bytes, so ask for a rescan instead of guessing.
        if hash != file.content_hash && !file.deleted {
            return Ok(Outcome::Rejected {
                op_id,
                error: "EXTERNAL_MODIFIED".into(),
                detail: "the file changed on disk since it was indexed; rescan, then restore"
                    .into(),
            });
        }
    }

    if file.deleted && target.exists() {
        return Ok(Outcome::Rejected {
            op_id,
            error: "FILE_EXISTS".into(),
            detail: "another file now exists at the original location; move or rename it before restoring the deleted copy".into(),
        });
    }

    conn.execute(
        "INSERT INTO ops (op_id, device_id, file_id, base_rev, state, intent_hash, created_at, updated_at)
         VALUES (?1, ?2, ?3, ?4, 'INTENT_RECEIVED', ?5, ?6, ?6)",
        params![op_id, device_id, file_id, file.rev, content_hash, db::now_ms()],
    )?;

    // Keep what is on disk now, so a rollback is itself reversible. If that
    // protection cannot be written, the restore must refuse rather than destroy
    // the only current copy.
    let backup_path = if on_disk.is_some() {
        match backup_version_before_restore(&file, &target) {
            Ok(path) => path,
            Err(error) => {
                let detail = format!("the current file could not be preserved first: {error:#}");
                conn.execute(
                    "UPDATE ops SET state = 'REJECTED', error = 'BACKUP_FAILED', detail = ?1, updated_at = ?2 WHERE op_id = ?3",
                    params![detail, db::now_ms(), op_id],
                )?;
                return Ok(Outcome::Rejected {
                    op_id,
                    error: "BACKUP_FAILED".into(),
                    detail,
                });
            }
        }
    } else {
        None
    };

    let dir = target.parent().context("restore target has no parent")?;
    let temp_path = dir.join(format!(".dw-{}.tmp", op_id));
    let copy_result = util::copy_file_and_blake3(content_path, &temp_path);
    let (copied_size, copied_hash) = match copy_result {
        Ok(result) => result,
        Err(error) => {
            let _ = std::fs::remove_file(&temp_path);
            let detail = format!("{error:#}");
            conn.execute(
                "UPDATE ops SET state = 'REJECTED', error = 'RESTORE_COPY_FAILED', detail = ?1, updated_at = ?2 WHERE op_id = ?3",
                params![detail, db::now_ms(), op_id],
            )?;
            return Ok(Outcome::Rejected {
                op_id,
                error: "RESTORE_COPY_FAILED".into(),
                detail,
            });
        }
    };
    if copied_size as i64 != content_size || copied_hash != content_hash {
        let _ = std::fs::remove_file(&temp_path);
        conn.execute(
            "UPDATE ops SET state = 'REJECTED', error = 'HASH_MISMATCH', updated_at = ?1 WHERE op_id = ?2",
            params![db::now_ms(), op_id],
        )?;
        return Ok(Outcome::Rejected {
            op_id,
            error: "HASH_MISMATCH".into(),
            detail: "the restored copy did not verify after writing".into(),
        });
    }

    conn.execute(
        "UPDATE ops SET state = 'APPLYING', updated_at = ?1 WHERE op_id = ?2",
        params![db::now_ms(), op_id],
    )?;

    if let Err(e) = util::atomic_replace(&target, &temp_path) {
        let _ = std::fs::remove_file(&temp_path);
        conn.execute(
            "UPDATE ops SET state = 'REJECTED', error = ?1, updated_at = ?2 WHERE op_id = ?3",
            params![format!("replace failed: {e}"), db::now_ms(), op_id],
        )?;
        return Ok(Outcome::Rejected {
            op_id,
            error: "REPLACE_FAILED".into(),
            detail: format!("{e}"),
        });
    }

    let new_rev = file.rev + 1;
    let size = content_size;
    conn.execute(
        "UPDATE files SET size = ?1, rev = ?2, content_hash = ?3, mtime = ?4, deleted = 0, deleted_kind = '', updated_at = ?5 WHERE id = ?6",
        params![size, new_rev, content_hash, db::now_ms(), db::now_ms(), file.id],
    )?;
    index::update_text_index(&conn, &file.id, &file.rel_path, &target, size)?;
    if let Some(path) = backup_path {
        conn.execute(
            "INSERT INTO versions (id, file_id, rev, content_hash, size, path, created_at, device)
             VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8)",
            params![
                uuid::Uuid::now_v7().to_string(),
                file.id,
                file.rev,
                file.content_hash,
                file.size,
                path.to_string_lossy().to_string(),
                db::now_ms(),
                device_id
            ],
        )?;
    }
    conn.execute(
        "UPDATE ops SET state = 'COMMITTED', new_rev = ?1, new_hash = ?2, updated_at = ?3 WHERE op_id = ?4",
        params![new_rev, content_hash, db::now_ms(), op_id],
    )?;
    prune_versions(&file.id, 20);

    Ok(Outcome::Applied {
        op_id,
        file_id: file.id,
        new_rev,
        content_hash,
        size,
    })
}

// ---------------------------------------------------------------------------
// Creation
// ---------------------------------------------------------------------------

/// A create names its destination instead of pointing at an indexed file. The
/// same durable-intent rule applies: the ledger row exists before any bytes do.
pub struct CreateOp {
    pub op_id: String,
    pub device_id: String,
    pub kind: String,
    pub root_id: String,
    pub dir_path: String,
    pub name: String,
    pub content: Vec<u8>,
    pub content_hash: String,
    /// Large imports already have fsynced bytes in host-owned staging. The
    /// create pipeline links/copies them into the destination without loading
    /// the file into memory; small JSON creates keep using `content`.
    pub content_file: Option<PathBuf>,
}

impl CreateOp {
    fn payload_len(&self) -> i64 {
        self.content_file
            .as_ref()
            .and_then(|path| std::fs::metadata(path).ok())
            .map(|meta| meta.len() as i64)
            .unwrap_or(self.content.len() as i64)
    }
}

struct ExistingCreate {
    device_id: String,
    state: String,
    kind: String,
    root_id: String,
    dir_path: String,
    name: String,
    intent_hash: String,
    new_rev: Option<i64>,
    new_hash: Option<String>,
    file_id: String,
    error: Option<String>,
    detail: Option<String>,
}

fn create_applied(
    op_id: &str,
    file_id: &str,
    new_rev: i64,
    hash: &str,
    size: i64,
    name: &str,
    kind: &str,
) -> serde_json::Value {
    serde_json::json!({
        "status": "APPLIED", "result": "APPLIED", "op_id": op_id,
        "file_id": file_id, "new_rev": new_rev, "content_hash": hash,
        "size": size, "name": name, "kind": kind,
    })
}

fn create_rejected(op_id: &str, error: &str, detail: &str) -> serde_json::Value {
    serde_json::json!({
        "status": "REJECTED", "result": "REJECTED", "op_id": op_id,
        "error": error, "detail": detail,
    })
}

/// Reject names that cannot be one file on Windows. Extensions are not limited:
/// any suffix the user types is allowed, including `.pdf`, `.txt` or none.
pub(crate) fn validate_new_name(name: &str) -> Option<String> {
    if name.is_empty() || name.len() > 240 {
        return Some("a name must be between 1 and 240 characters".into());
    }
    if name == "." || name == ".." {
        return Some("that name is not a file name".into());
    }
    if name
        .chars()
        .any(|c| c == '/' || c == '\\' || c == '\0' || (c as u32) < 32)
    {
        return Some("a name cannot contain slashes or control characters".into());
    }
    if name
        .chars()
        .any(|c| matches!(c, '<' | '>' | ':' | '"' | '|' | '?' | '*'))
    {
        return Some("Windows does not allow < > : \" | ? * in a name".into());
    }
    if name.ends_with('.') || name.ends_with(' ') {
        return Some("a name cannot end with a dot or a space on Windows".into());
    }
    let stem = name.split('.').next().unwrap_or(name).to_ascii_uppercase();
    const RESERVED: &[&str] = &[
        "CON", "PRN", "AUX", "NUL", "COM1", "COM2", "COM3", "COM4", "COM5", "COM6", "COM7", "COM8",
        "COM9", "LPT1", "LPT2", "LPT3", "LPT4", "LPT5", "LPT6", "LPT7", "LPT8", "LPT9",
    ];
    if RESERVED.contains(&stem.as_str()) {
        return Some(format!("{stem} is reserved by Windows"));
    }
    None
}

fn normalize_dir(dir: &str) -> String {
    dir.replace('\\', "/").trim_matches('/').to_string()
}

fn rel_for(dir_path: &str, name: &str) -> String {
    if dir_path.is_empty() {
        name.to_string()
    } else {
        format!("{dir_path}/{name}")
    }
}

/// Create an empty file (optionally with initial UTF-8 content), any extension,
/// in an existing folder of an editable share. Offline creation is just a
/// queued op: the same id retried after a network loss returns the same file.
pub fn create(op: CreateOp) -> Result<serde_json::Value> {
    let conn = db::db().conn();
    if op.kind != "create_file" && op.kind != "create_folder" {
        return Ok(create_rejected(
            &op.op_id,
            "UNSUPPORTED_OP",
            "unknown operation kind",
        ));
    }
    if let Some(detail) = validate_new_name(&op.name) {
        return Ok(create_rejected(&op.op_id, "INVALID_NAME", &detail));
    }
    let dir_path = normalize_dir(&op.dir_path);
    if paths::validate_rel(&dir_path).is_err() {
        return Ok(create_rejected(
            &op.op_id,
            "PATH_NOT_ALLOWED",
            "the destination folder must be inside the approved share",
        ));
    }
    if op.kind == "create_folder" && !op.content.is_empty() {
        return Ok(create_rejected(
            &op.op_id,
            "INVALID_PAYLOAD",
            "a folder has no content",
        ));
    }

    let existing: Option<ExistingCreate> = conn
        .query_row(
            "SELECT device_id, state, kind, root_id, dir_path, name, intent_hash, new_rev, new_hash,
                    file_id, error, detail FROM ops WHERE op_id = ?1",
            [&op.op_id],
            |row| {
                Ok(ExistingCreate {
                    device_id: row.get(0)?,
                    state: row.get(1)?,
                    kind: row.get(2)?,
                    root_id: row.get(3)?,
                    dir_path: row.get(4)?,
                    name: row.get(5)?,
                    intent_hash: row.get(6)?,
                    new_rev: row.get(7)?,
                    new_hash: row.get(8)?,
                    file_id: row.get(9)?,
                    error: row.get(10)?,
                    detail: row.get(11)?,
                })
            },
        )
        .optional()?;

    // A target with identical bytes is evidence of a previous attempt only
    // when this operation already had a durable intent row. On a first attempt
    // it is simply a pre-existing file, even when it is empty: two empty files
    // having the same bytes must not turn a name collision into success.
    let retrying_intent = existing.is_some();
    if let Some(e) = existing {
        if e.device_id != op.device_id {
            return Ok(create_rejected(
                &op.op_id,
                "OP_ID_REUSED",
                "this operation id belongs to another device",
            ));
        }
        if e.kind != op.kind
            || e.root_id != op.root_id
            || e.dir_path != dir_path
            || e.name != op.name
        {
            return Ok(create_rejected(
                &op.op_id,
                "OP_ID_REUSED",
                "this op id was already used for a different destination",
            ));
        }
        if op.kind == "create_file" && e.intent_hash != op.content_hash {
            return Ok(create_rejected(
                &op.op_id,
                "OP_ID_REUSED",
                "this op id was already used for different content",
            ));
        }
        match e.state.as_str() {
            "COMMITTED" => {
                let size = index::file_row(&e.file_id)
                    .map(|f| f.size)
                    .unwrap_or(op.payload_len());
                return Ok(create_applied(
                    &op.op_id,
                    &e.file_id,
                    e.new_rev
                        .unwrap_or(if op.kind == "create_file" { 1 } else { 0 }),
                    e.new_hash.as_deref().unwrap_or(""),
                    size,
                    &op.name,
                    &op.kind,
                ));
            }
            "REJECTED" | "CONFLICT" | "UNKNOWN_RECOVERY" => {
                let mut body = create_rejected(
                    &op.op_id,
                    e.error.as_deref().unwrap_or("REJECTED"),
                    e.detail.as_deref().unwrap_or(""),
                );
                body["status"] = serde_json::Value::String(e.state.clone());
                body["result"] = serde_json::Value::String(e.state.clone());
                return Ok(body);
            }
            _ => {}
        }
        // The intent survived; a crash may have finished the file. Prove it
        // before touching the disk again.
        if finalize_if_disk_proves(&conn, &op.op_id)?.is_some() {
            return query(&op.op_id);
        }
    } else {
        let file_id = if op.kind == "create_file" {
            uuid::Uuid::now_v7().to_string()
        } else {
            String::new()
        };
        conn.execute(
            "INSERT INTO ops (op_id, device_id, file_id, base_rev, state, intent_hash, base_hash,
                              kind, root_id, dir_path, name, created_at, updated_at)
             VALUES (?1, ?2, ?3, 0, 'INTENT_RECEIVED', ?4, '', ?5, ?6, ?7, ?8, ?9, ?9)",
            params![
                op.op_id,
                op.device_id,
                file_id,
                op.content_hash,
                op.kind,
                op.root_id,
                dir_path,
                op.name,
                db::now_ms()
            ],
        )?;
    }

    let root = match index::root_path(&op.root_id) {
        Ok(path) => path,
        Err(_) => {
            reject_op(
                &conn,
                &op.op_id,
                "RESOURCE_UNAVAILABLE",
                "the share is no longer available",
            );
            return Ok(create_rejected(
                &op.op_id,
                "RESOURCE_UNAVAILABLE",
                "the PC no longer has this share, or it is paused",
            ));
        }
    };
    if index::root_is_file(&op.root_id) {
        reject_op(
            &conn,
            &op.op_id,
            "NOT_A_FOLDER",
            "this share is a single file",
        );
        return Ok(create_rejected(
            &op.op_id,
            "NOT_A_FOLDER",
            "this share is a single file, not a folder",
        ));
    }
    let dir = match paths::resolve_dir(&root, &dir_path) {
        Ok(path) => path,
        Err(_) => {
            reject_op(
                &conn,
                &op.op_id,
                "DIRECTORY_NOT_FOUND",
                "the destination folder does not exist on the PC",
            );
            return Ok(create_rejected(
                &op.op_id,
                "DIRECTORY_NOT_FOUND",
                "that folder no longer exists on the PC",
            ));
        }
    };
    let target = dir.join(&op.name);
    let rel_path = rel_for(&dir_path, &op.name);

    conn.execute(
        "UPDATE ops SET state = 'PREPARING', updated_at = ?1 WHERE op_id = ?2",
        params![db::now_ms(), op.op_id],
    )?;

    // Anything already at that name is somebody's file or folder. Adopt it
    // only while replaying the same durable intent; otherwise refuse rather
    // than overwriting or falsely claiming a fresh create succeeded.
    if target.symlink_metadata().is_ok() {
        if op.kind == "create_folder" {
            let detail = if target.is_dir() {
                "That name is already used by a folder here."
            } else {
                "That name is already used by a file here."
            };
            if target.is_dir() && retrying_intent {
                return commit_folder(&conn, &op.op_id, &dir, 0, &op.name);
            }
            reject_op(&conn, &op.op_id, "NAME_TAKEN", detail);
            return Ok(create_rejected(&op.op_id, "NAME_TAKEN", detail));
        }
        let same = target.is_file()
            && util::blake3_file(&target).ok().as_deref() == Some(op.content_hash.as_str());
        if same && retrying_intent {
            return commit_file(&conn, &op, &dir, &rel_path, &target);
        }
        reject_op(
            &conn,
            &op.op_id,
            "NAME_TAKEN",
            "a different file with that name already exists",
        );
        return Ok(create_rejected(
            &op.op_id,
            "NAME_TAKEN",
            "a different file with that name already exists in the folder",
        ));
    }

    if op.kind == "create_folder" {
        return match std::fs::create_dir(&target) {
            Ok(()) => {
                util::flush_dir(&dir);
                commit_folder(&conn, &op.op_id, &dir, 0, &op.name)
            }
            Err(e) if e.kind() == std::io::ErrorKind::AlreadyExists => {
                if target.is_dir() && retrying_intent {
                    commit_folder(&conn, &op.op_id, &dir, 0, &op.name)
                } else {
                    let detail = if target.is_dir() {
                        "That name is already used by a folder here."
                    } else {
                        "That name is already used by a file here."
                    };
                    reject_op(&conn, &op.op_id, "NAME_TAKEN", detail);
                    Ok(create_rejected(&op.op_id, "NAME_TAKEN", detail))
                }
            }
            Err(e) => {
                let (code, detail) = classify_write_error(&anyhow::Error::new(e));
                reject_op(&conn, &op.op_id, code, &detail);
                Ok(create_rejected(&op.op_id, code, &detail))
            }
        };
    }

    let temp_path = dir.join(format!(".dw-{}.tmp", op.op_id));
    let written = (|| -> std::io::Result<()> {
        // A temp named by this op id can only be evidence of an earlier attempt
        // of the same operation. Reuse it when it verifies; remove it when it
        // does not, rather than turning a crash into a permanent create_new
        // collision.
        if temp_path.exists() {
            if util::blake3_file(&temp_path).ok().as_deref() == Some(op.content_hash.as_str()) {
                return Ok(());
            }
            std::fs::remove_file(&temp_path)?;
        }
        if let Some(source) = &op.content_file {
            if !source.is_file() {
                return Err(std::io::Error::new(
                    std::io::ErrorKind::InvalidInput,
                    "staged upload bytes are missing",
                ));
            }
            // A hard link avoids a second full copy when the upload staging and
            // share are on the same volume. Cross-volume filesystems fall back
            // to streaming; neither path loads the payload into memory.
            if std::fs::hard_link(source, &temp_path).is_err() {
                let mut input = std::fs::File::open(source)?;
                let mut temp = std::fs::OpenOptions::new()
                    .write(true)
                    .create_new(true)
                    .open(&temp_path)?;
                std::io::copy(&mut input, &mut temp)?;
                temp.sync_all()?;
            }
        } else {
            let mut temp = std::fs::OpenOptions::new()
                .write(true)
                .create_new(true)
                .open(&temp_path)?;
            temp.write_all(&op.content)?;
            temp.sync_all()?;
        }
        Ok(())
    })();
    if let Err(e) = written {
        let _ = std::fs::remove_file(&temp_path);
        let (code, detail) = classify_write_error(&anyhow::Error::new(e));
        reject_op(&conn, &op.op_id, code, &detail);
        return Ok(create_rejected(&op.op_id, code, &detail));
    }
    if util::blake3_file(&temp_path).ok().as_deref() != Some(op.content_hash.as_str()) {
        let _ = std::fs::remove_file(&temp_path);
        reject_op(
            &conn,
            &op.op_id,
            "HASH_MISMATCH",
            "the written file did not verify",
        );
        return Ok(create_rejected(
            &op.op_id,
            "HASH_MISMATCH",
            "the written file did not verify",
        ));
    }

    // Install without replacing: a hard link fails if the name appeared while
    // the bytes were being written. Filesystems without links fall back to an
    // exclusive create, which still cannot overwrite.
    match std::fs::hard_link(&temp_path, &target) {
        Ok(()) => {
            let _ = std::fs::remove_file(&temp_path);
        }
        Err(e) if e.kind() == std::io::ErrorKind::AlreadyExists => {
            let _ = std::fs::remove_file(&temp_path);
            reject_op(
                &conn,
                &op.op_id,
                "NAME_TAKEN",
                "that name appeared while creating",
            );
            return Ok(create_rejected(
                &op.op_id,
                "NAME_TAKEN",
                "a file with that name appeared while this was being created",
            ));
        }
        Err(_) => {
            let installed = (|| -> std::io::Result<()> {
                let mut out = std::fs::OpenOptions::new()
                    .write(true)
                    .create_new(true)
                    .open(&target)?;
                let mut input = std::fs::File::open(&temp_path)?;
                std::io::copy(&mut input, &mut out)?;
                out.sync_all()?;
                Ok(())
            })();
            let _ = std::fs::remove_file(&temp_path);
            if let Err(e) = installed {
                if e.kind() == std::io::ErrorKind::AlreadyExists {
                    reject_op(&conn, &op.op_id, "NAME_TAKEN", "that name was taken");
                    return Ok(create_rejected(
                        &op.op_id,
                        "NAME_TAKEN",
                        "a file with that name already exists in the folder",
                    ));
                }
                let (code, detail) = classify_write_error(&anyhow::Error::new(e));
                reject_op(&conn, &op.op_id, code, &detail);
                return Ok(create_rejected(&op.op_id, code, &detail));
            }
        }
    }
    util::flush_dir(&dir);
    commit_file(&conn, &op, &dir, &rel_path, &target)
}

fn commit_folder(
    conn: &rusqlite::Connection,
    op_id: &str,
    _dir: &Path,
    rev: i64,
    name: &str,
) -> Result<serde_json::Value> {
    conn.execute(
        "UPDATE ops SET state = 'COMMITTED', file_id = '', new_rev = ?1, new_hash = '',
         detail = '', updated_at = ?2 WHERE op_id = ?3",
        params![rev, db::now_ms(), op_id],
    )?;
    Ok(create_applied(op_id, "", rev, "", 0, name, "create_folder"))
}

fn commit_file(
    conn: &rusqlite::Connection,
    op: &CreateOp,
    dir: &Path,
    rel_path: &str,
    target: &Path,
) -> Result<serde_json::Value> {
    let size = std::fs::metadata(target)
        .map(|m| m.len() as i64)
        .unwrap_or(op.payload_len());
    let file_id = index::register_new_file(&op.root_id, rel_path, size, &op.content_hash)?;
    index::update_text_index(&conn, &file_id, rel_path, target, size)?;
    let rev: i64 = conn
        .query_row("SELECT rev FROM files WHERE id = ?1", [&file_id], |r| {
            r.get(0)
        })
        .unwrap_or(1);
    conn.execute(
        "UPDATE ops SET state = 'COMMITTED', file_id = ?1, new_rev = ?2, new_hash = ?3,
         detail = '', updated_at = ?4 WHERE op_id = ?5",
        params![file_id, rev, op.content_hash, db::now_ms(), op.op_id],
    )?;
    crate::util::flush_dir(dir);
    Ok(create_applied(
        &op.op_id,
        &file_id,
        rev,
        &op.content_hash,
        size,
        &op.name,
        &op.kind,
    ))
}

/// Proves, from the bytes on disk, that an operation in a non-terminal state
/// actually committed, and finalises the ledger if so.
///
/// This is the boundary that used to answer `NOT_FOUND` for a file the host had
/// really written: after the revision update but before `ops` learnt about it,
/// startup recovery saw `on_disk == file.content_hash` and treated the commit as
/// rolled back. The client then re-sent the same edit and produced a spurious
/// conflict. Nothing here guesses: it only acts when the file's hash and the
/// preceding revision agree with the operation's intent.
pub(crate) fn finalize_if_disk_proves(
    conn: &rusqlite::Connection,
    op_id: &str,
) -> Result<Option<i64>> {
    let row: Option<(String, i64, String, String, String, String, String, String)> = conn
        .query_row(
            "SELECT file_id, base_rev, intent_hash, base_hash, kind, root_id, dir_path, name FROM ops
             WHERE op_id = ?1 AND state IN ('INTENT_RECEIVED', 'PREPARING', 'APPLYING')",
            [op_id],
            |r| {
                Ok((
                    r.get(0)?,
                    r.get(1)?,
                    r.get(2)?,
                    r.get(3)?,
                    r.get(4)?,
                    r.get(5)?,
                    r.get(6)?,
                    r.get(7)?,
                ))
            },
        )
        .optional()?;
    let Some((file_id, base_rev, intent_hash, base_hash, kind, root_id, dir_path, name)) = row
    else {
        return Ok(None);
    };

    // A create has no indexed file until it exists. Its proof is the target
    // itself: a directory, or a file holding exactly the intended bytes.
    if kind == "create_file" || kind == "create_folder" {
        let root = index::root_path(&root_id)?;
        let dir = match paths::resolve_dir(&root, &dir_path) {
            Ok(dir) => dir,
            Err(_) => return Ok(None),
        };
        let target = dir.join(&name);
        if kind == "create_folder" {
            if !target.is_dir() {
                return Ok(None);
            }
            conn.execute(
                "UPDATE ops SET state = 'COMMITTED', new_rev = 0, new_hash = '', updated_at = ?1
                 WHERE op_id = ?2 AND state IN ('INTENT_RECEIVED', 'PREPARING', 'APPLYING')",
                params![db::now_ms(), op_id],
            )?;
            return Ok(Some(0));
        }
        let Ok(on_disk) = util::blake3_file(&target) else {
            return Ok(None);
        };
        if on_disk != intent_hash {
            return Ok(None);
        }
        let size = std::fs::metadata(&target)
            .map(|m| m.len() as i64)
            .unwrap_or(0);
        let created_id =
            index::register_new_file(&root_id, &rel_for(&dir_path, &name), size, &intent_hash)?;
        let rev: i64 = conn
            .query_row("SELECT rev FROM files WHERE id = ?1", [&created_id], |r| {
                r.get(0)
            })
            .unwrap_or(1);
        conn.execute(
            "UPDATE ops SET state = 'COMMITTED', file_id = ?1, new_rev = ?2, new_hash = ?3,
             updated_at = ?4 WHERE op_id = ?5
             AND state IN ('INTENT_RECEIVED', 'PREPARING', 'APPLYING')",
            params![created_id, rev, intent_hash, db::now_ms(), op_id],
        )?;
        return Ok(Some(rev));
    }
    let Some(file) = index::file_row(&file_id) else {
        return Ok(None);
    };
    let Ok(target) = index::resolve_target(&file.root_id, &file.rel_path, true) else {
        return Ok(None);
    };
    let Ok(on_disk) = util::blake3_file(&target) else {
        return Ok(None);
    };
    if on_disk != intent_hash {
        return Ok(None);
    }
    // Either the revision row already moved (crash before the ledger write) or
    // it has not (crash between replace and revision update). Both are provable.
    let new_rev = if file.rev == base_rev && file.content_hash == intent_hash {
        // Content was already identical; no new revision was ever needed.
        file.rev
    } else if file.rev == base_rev + 1 && file.content_hash == intent_hash {
        // The replace and the revision update both landed; only the ledger did
        // not. This is the ordinary crash-after-commit window.
        file.rev
    } else if file.rev == base_rev
        && on_disk == intent_hash
        && (base_hash.is_empty() || file.content_hash == base_hash)
    {
        // The replace landed but the revision row did not. `base_hash` proves
        // the index still describes the content the edit was based on; without
        // that check an unrelated external change could be claimed as ours.
        // Rows written by older builds have no base_hash and keep the old proof.
        base_rev + 1
    } else {
        return Ok(None);
    };
    let size = std::fs::metadata(&target)
        .map(|m| m.len() as i64)
        .unwrap_or(file.size);
    conn.execute(
        "UPDATE files SET rev = ?1, size = ?2, content_hash = ?3, updated_at = ?4 WHERE id = ?5",
        params![new_rev, size, intent_hash, db::now_ms(), file.id],
    )?;
    conn.execute(
        "UPDATE ops SET state = 'COMMITTED', new_rev = ?1, new_hash = ?2, updated_at = ?3 WHERE op_id = ?4",
        params![new_rev, intent_hash, db::now_ms(), op_id],
    )?;
    Ok(Some(new_rev))
}

/// The effective op query result for a client that lost its acknowledgement.
/// Query an operation only when it belongs to the calling device. Op ids are
/// not secrets, so an authenticated device must not be able to read another
/// device's operation by guessing one.
pub fn query_for_device(op_id: &str, device_id: &str) -> Result<serde_json::Value> {
    let owned = {
        let conn = db::db().conn();
        conn.query_row(
            "SELECT device_id FROM ops WHERE op_id = ?1",
            [op_id],
            |row| row.get::<_, String>(0),
        )
        .ok()
        .as_deref()
            == Some(device_id)
    };
    if !owned {
        return Ok(outcome("NOT_FOUND", op_id, None, serde_json::json!({})));
    }
    query(op_id)
}

/// The same disk proof as above, for a rename, move or delete. It runs before a
/// connection is held, because the index helpers take the same lock.
fn recover_entry_intent(op_id: &str) -> Result<()> {
    let row: Option<(String, String, String, String, String)> = {
        let conn = db::db().conn();
        conn.query_row(
            "SELECT kind, root_id, base_hash, dir_path, name FROM ops
             WHERE op_id = ?1 AND state IN ('INTENT_RECEIVED', 'PREPARING', 'APPLYING')
             AND kind IN ('rename', 'move', 'delete')",
            [op_id],
            |r| {
                Ok((
                    r.get(0)?,
                    r.get(1)?,
                    r.get(2)?,
                    r.get(3)?,
                    r.get(4)?,
                ))
            },
        )
        .optional()?
    };
    let Some((kind, root_id, source_path, dest_dir, name)) = row else {
        return Ok(());
    };
    // Rows written before the source path was recorded cannot be proven from
    // disk; they keep the old uncertain answer.
    if source_path.is_empty() {
        return Ok(());
    }
    if let Some(body) = index::prove_entry_change(&root_id, &kind, &source_path, &dest_dir, &name, op_id)? {
        let conn = db::db().conn();
        conn.execute(
            "UPDATE ops SET state = 'COMMITTED', detail = ?1, updated_at = ?2 WHERE op_id = ?3",
            params![body.to_string(), db::now_ms(), op_id],
        )?;
    }
    Ok(())
}

pub fn query(op_id: &str) -> Result<serde_json::Value> {
    recover_entry_intent(op_id)?;
    let conn = db::db().conn();
    // A crash can leave a real commit unrecorded; answer APPLIED, never
    // IN_PROGRESS, when the bytes prove it.
    let _ = finalize_if_disk_proves(&conn, op_id);
    let row = conn.query_row(
        "SELECT state, file_id, new_rev, new_hash, conflict_file_id, error, detail, kind, name
         FROM ops WHERE op_id = ?1",
        [op_id],
        |row| {
            Ok((
                row.get::<_, String>(0)?,
                row.get::<_, String>(1)?,
                row.get::<_, Option<i64>>(2)?,
                row.get::<_, Option<String>>(3)?,
                row.get::<_, Option<String>>(4)?,
                row.get::<_, Option<String>>(5)?,
                row.get::<_, Option<String>>(6)?,
                row.get::<_, String>(7)?,
                row.get::<_, String>(8)?,
            ))
        },
    );
    match row {
        Err(_) => Ok(outcome("NOT_FOUND", op_id, None, serde_json::json!({}))),
        Ok((state, file_id, new_rev, new_hash, conflict_id, error, detail, kind, name)) => {
            let created = kind.starts_with("create_");
            // The phone reconciles an uncertain write from this reply alone, so
            // it must understand every field without extra round trips.
            let current: Option<(i64, String, i64)> = conn
                .query_row(
                    "SELECT rev, content_hash, size FROM files WHERE id = ?1",
                    [&file_id],
                    |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?)),
                )
                .ok();
            let conflict_name: Option<String> = conflict_id.as_ref().and_then(|cid| {
                conn.query_row("SELECT name FROM files WHERE id = ?1", [cid], |r| {
                    r.get::<_, String>(0)
                })
                .ok()
            });
            let body = match state.as_str() {
                "COMMITTED" => {
                    let mut extra = serde_json::json!({
                        "new_rev": new_rev,
                        "content_hash": new_hash,
                        "name": name,
                        "kind": kind,
                    });
                    // A rename, move or delete stores its reply body in
                    // `detail`. A client that lost the acknowledgement needs
                    // the new path from here, not only from a second push.
                    if !created && file_id.is_empty() {
                        if let Ok(stored) = serde_json::from_str::<serde_json::Value>(
                            detail.as_deref().unwrap_or(""),
                        ) {
                            if let (Some(dst), Some(src)) =
                                (extra.as_object_mut(), stored.as_object())
                            {
                                for (key, value) in src {
                                    dst.insert(key.clone(), value.clone());
                                }
                            }
                        }
                    }
                    outcome(
                        "APPLIED",
                        op_id,
                        if file_id.is_empty() {
                            None
                        } else {
                            Some(&file_id)
                        },
                        extra,
                    )
                }
                "CONFLICT" => outcome(
                    "CONFLICT",
                    op_id,
                    Some(&file_id),
                    serde_json::json!({
                        "reason": error,
                        "detail": detail,
                        "conflict_file_id": conflict_id,
                        "conflict_name": conflict_name,
                        "current_rev": current.as_ref().map(|c| c.0),
                        "current_hash": current.as_ref().map(|c| c.1.clone()),
                        "current_size": current.as_ref().map(|c| c.2),
                    }),
                ),
                "UNKNOWN_RECOVERY" => outcome(
                    "UNKNOWN_RECOVERY",
                    op_id,
                    Some(&file_id),
                    serde_json::json!({ "detail": detail }),
                ),
                "REJECTED" => outcome(
                    "REJECTED",
                    op_id,
                    if file_id.is_empty() {
                        None
                    } else {
                        Some(&file_id)
                    },
                    if created {
                        serde_json::json!({ "error": error, "detail": detail, "kind": kind, "name": name })
                    } else {
                        serde_json::json!({ "error": error, "detail": detail })
                    },
                ),
                _ => outcome("IN_PROGRESS", op_id, Some(&file_id), serde_json::json!({})),
            };
            Ok(body)
        }
    }
}

/// `/v1/ops/query` reply. `status` is the contract the Android client parses
/// (`net/Models.kt` → `OpResult`); `result` is kept because the host's own
/// recovery code and older builds read it. Both always agree.
fn outcome(
    status: &str,
    op_id: &str,
    file_id: Option<&str>,
    extra: serde_json::Value,
) -> serde_json::Value {
    let mut body = serde_json::json!({ "status": status, "result": status, "op_id": op_id });
    if let Some(id) = file_id {
        body["file_id"] = serde_json::Value::String(id.to_string());
    }
    if let (Some(map), Some(extra)) = (body.as_object_mut(), extra.as_object()) {
        for (key, value) in extra {
            map.insert(key.clone(), value.clone());
        }
    }
    body
}

// ---------------------------------------------------------------------------
// Rename, move and delete
// ---------------------------------------------------------------------------

/// A change to a name or a place. It keeps the same durable-intent contract as
/// an edit: the ledger row is written before the disk changes, and a retry with
/// the same op id returns the stored answer instead of acting twice.
pub struct EntryOp {
    pub op_id: String,
    pub device_id: String,
    pub kind: String,
    pub root_id: String,
    pub rel_path: String,
    pub new_name: String,
    pub dest_dir: String,
}

fn entry_applied(op_id: &str, body: serde_json::Value) -> serde_json::Value {
    let mut out = serde_json::json!({
        "status": "APPLIED", "result": "APPLIED", "op_id": op_id,
    });
    if let (Some(map), Some(extra)) = (out.as_object_mut(), body.as_object()) {
        for (key, value) in extra {
            map.insert(key.clone(), value.clone());
        }
    }
    out
}

fn entry_rejected(op_id: &str, error: &str, detail: &str) -> serde_json::Value {
    serde_json::json!({
        "status": "REJECTED", "result": "REJECTED", "op_id": op_id,
        "error": error, "detail": detail,
    })
}

fn normalize_rel_path(path: &str) -> String {
    path.replace('\\', "/").trim_matches('/').to_string()
}

pub fn change_entry(op: EntryOp) -> Result<serde_json::Value> {
    if !matches!(op.kind.as_str(), "rename" | "move" | "delete" | "copy") {
        return Ok(entry_rejected(
            &op.op_id,
            "UNSUPPORTED_OP",
            "unknown operation kind",
        ));
    }
    let rel_path = normalize_rel_path(&op.rel_path);
    if rel_path.is_empty() || paths::validate_rel(&rel_path).is_err() {
        return Ok(entry_rejected(
            &op.op_id,
            "PATH_NOT_ALLOWED",
            "the item must be inside the approved share",
        ));
    }
    let dest_dir = normalize_rel_path(&op.dest_dir);
    let new_name = op.new_name.clone();
    if op.kind == "rename" && new_name.trim().is_empty() {
        return Ok(entry_rejected(
            &op.op_id,
            "INVALID_NAME",
            "a new name is required",
        ));
    }
    if matches!(op.kind.as_str(), "move" | "copy") && paths::validate_rel(&dest_dir).is_err() {
        return Ok(entry_rejected(
            &op.op_id,
            "PATH_NOT_ALLOWED",
            "the destination must be inside the approved share",
        ));
    }
    if op.kind == "copy" {
        if new_name.trim().is_empty() {
            return Ok(entry_rejected(
                &op.op_id,
                "INVALID_NAME",
                "a name for the copy is required",
            ));
        }
        if let Some(detail) = validate_new_name(new_name.trim()) {
            return Ok(entry_rejected(&op.op_id, "INVALID_NAME", &detail));
        }
    }
    let intent_hash = util::blake3_hex(rel_path.as_bytes());

    // The ledger is read and written in a scope of its own: the index helpers
    // below take the same connection lock, so it must be free before they run.
    let existing: Option<(String, String, String, String, String, String, String, String)> = {
        let conn = db::db().conn();
        let row = conn
        .query_row(
            "SELECT device_id, state, kind, root_id, dir_path, name, intent_hash, detail
             FROM ops WHERE op_id = ?1",
            [&op.op_id],
            |row| {
                Ok((
                    row.get(0)?,
                    row.get(1)?,
                    row.get(2)?,
                    row.get(3)?,
                    row.get(4)?,
                    row.get(5)?,
                    row.get(6)?,
                    row.get(7)?,
                ))
            },
        )
        .optional()?;
        drop(conn);
        row
    };

    // A retry whose intent row never reached a terminal state must ask the disk
    // before it acts again. A crash between the change and the ledger write
    // leaves the item already renamed, moved or deleted; running the change a
    // second time used to answer "no longer on disk" for work that was done.
    let pending_recovery = existing
        .as_ref()
        .map(|row| matches!(row.1.as_str(), "INTENT_RECEIVED" | "PREPARING" | "APPLYING"))
        .unwrap_or(false);

    {
        let conn = db::db().conn();
    if let Some((device, state, kind, root, stored_dir, stored_name, stored_hash, detail)) = existing
    {
        if device != op.device_id {
            return Ok(entry_rejected(
                &op.op_id,
                "OP_ID_REUSED",
                "this operation id belongs to another device",
            ));
        }
        if kind != op.kind
            || root != op.root_id
            || stored_dir != dest_dir
            || stored_name != new_name
            || stored_hash != intent_hash
        {
            return Ok(entry_rejected(
                &op.op_id,
                "OP_ID_REUSED",
                "this op id was already used for a different item",
            ));
        }
        match state.as_str() {
            "COMMITTED" => {
                let stored: serde_json::Value =
                    serde_json::from_str(&detail).unwrap_or_else(|_| serde_json::json!({}));
                return Ok(entry_applied(&op.op_id, stored));
            }
            "REJECTED" => {
                let body: serde_json::Value =
                    serde_json::from_str(&detail).unwrap_or_else(|_| serde_json::json!({}));
                return Ok(serde_json::json!({
                    "status": "REJECTED", "result": "REJECTED", "op_id": op.op_id,
                    "error": body.get("error").and_then(|v| v.as_str()).unwrap_or("REJECTED"),
                    "detail": body.get("detail").and_then(|v| v.as_str()).unwrap_or(""),
                }));
            }
            _ => {}
        }
    } else {
        conn.execute(
            "INSERT INTO ops (op_id, device_id, file_id, base_rev, state, intent_hash, base_hash,
                              kind, root_id, dir_path, name, created_at, updated_at)
             VALUES (?1, ?2, '', 0, 'INTENT_RECEIVED', ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?9)",
            params![
                op.op_id,
                op.device_id,
                intent_hash,
                // `base_hash` carries the source path for an entry op. Nothing
                // else reads it for these kinds, and without it a recovery
                // could not know which item the intent was about.
                rel_path,
                op.kind,
                op.root_id,
                dest_dir,
                new_name,
                db::now_ms()
            ],
        )?;
    }
    }

    if pending_recovery {
        if let Some(body) =
            index::prove_entry_change(&op.root_id, &op.kind, &rel_path, &dest_dir, &new_name, &op.op_id)?
        {
            let conn = db::db().conn();
            conn.execute(
                "UPDATE ops SET state = 'COMMITTED', detail = ?1, updated_at = ?2 WHERE op_id = ?3",
                params![body.to_string(), db::now_ms(), op.op_id],
            )?;
            return Ok(entry_applied(&op.op_id, body));
        }
    }

    if index::root_path(&op.root_id).is_err() {
        let conn = db::db().conn();
        reject_op(
            &conn,
            &op.op_id,
            "RESOURCE_UNAVAILABLE",
            "the share is no longer available",
        );
        return Ok(entry_rejected(
            &op.op_id,
            "RESOURCE_UNAVAILABLE",
            "the PC no longer has this share, or it is paused",
        ));
    }
    if index::root_is_file(&op.root_id) {
        {
            let conn = db::db().conn();
            reject_op(&conn, &op.op_id, "NOT_A_FOLDER", "this share is a single file");
        }
        return Ok(entry_rejected(
            &op.op_id,
            "NOT_A_FOLDER",
            "renaming and deleting are not available for a single-file share",
        ));
    }

    let result = match op.kind.as_str() {
        "rename" => index::rename_entry(&op.root_id, &rel_path, &new_name).map(|change| {
            serde_json::json!({
                "rel_path": change.rel_path, "name": change.name, "kind": "rename",
            })
        }),
        "move" => index::move_entry(&op.root_id, &rel_path, &dest_dir).map(|change| {
            serde_json::json!({
                "rel_path": change.rel_path, "name": change.name, "kind": "move",
            })
        }),
        "copy" => index::copy_entry(&op.root_id, &rel_path, &dest_dir, &new_name).map(|change| {
            serde_json::json!({
                "rel_path": change.rel_path, "name": change.name, "kind": "copy",
            })
        }),
        _ => index::delete_entry_for_op(&op.root_id, &rel_path, &op.op_id, &op.device_id).map(|result| {
            serde_json::json!({
                "rel_path": rel_path,
                "name": result.name,
                "entry_kind": result.kind,
                "restorable": result.restorable,
                "kind": "delete",
            })
        }),
    };

    match result {
        Ok(body) => {
            let conn = db::db().conn();
            conn.execute(
                "UPDATE ops SET state = 'COMMITTED', detail = ?1, updated_at = ?2 WHERE op_id = ?3",
                params![body.to_string(), db::now_ms(), op.op_id],
            )?;
            Ok(entry_applied(&op.op_id, body))
        }
        Err(error) => {
            let detail = format!("{error:#}");
            let conn = db::db().conn();
            reject_op(&conn, &op.op_id, "REJECTED", &detail);
            conn.execute(
                "UPDATE ops SET detail = ?1 WHERE op_id = ?2",
                params![
                    serde_json::json!({ "error": "REJECTED", "detail": detail }).to_string(),
                    op.op_id
                ],
            )?;
            Ok(entry_rejected(&op.op_id, "REJECTED", &detail))
        }
    }
}
