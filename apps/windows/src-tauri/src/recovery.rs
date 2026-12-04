use serde::Serialize;

use crate::{db, index, util};

#[derive(Serialize)]
pub struct RecoveryReport {
    pub completed: i64,
    pub rolled_back: i64,
    pub unknown: i64,
    pub temp_files_removed: i64,
    pub notes: Vec<String>,
}

/// Startup reconciliation of operations that were interrupted by a crash or a
/// power loss. An operation is finalised only when the bytes on disk prove it
/// committed; otherwise all copies are preserved and the op is marked
/// UNKNOWN_RECOVERY, never guessed.
pub fn run_startup_recovery() -> RecoveryReport {
    let mut report = RecoveryReport {
        completed: 0,
        rolled_back: 0,
        unknown: 0,
        temp_files_removed: 0,
        notes: Vec::new(),
    };
    let conn = db::db().conn();

    let mut stmt = match conn.prepare(
        "SELECT op_id, file_id, base_rev, state, intent_hash, kind FROM ops
         WHERE state IN ('INTENT_RECEIVED', 'PREPARING', 'APPLYING')",
    ) {
        Ok(s) => s,
        Err(e) => {
            report.notes.push(format!("recovery query failed: {e}"));
            return report;
        }
    };
    let rows: Vec<(String, String, i64, String, String, String)> = stmt
        .query_map([], |row| {
            Ok((
                row.get(0)?,
                row.get(1)?,
                row.get(2)?,
                row.get(3)?,
                row.get(4)?,
                row.get(5)?,
            ))
        })
        .map(|r| r.filter_map(|x| x.ok()).collect::<Vec<_>>())
        .unwrap_or_default();
    drop(stmt);

    for (op_id, file_id, _base_rev, state, _intent_hash, kind) in rows {
        // A create has no indexed row yet. Prove it from its target; when the
        // target is absent the intent is simply still pending and the client's
        // retry with the same op id will finish it. It must not be declared
        // "unknown" just because no file row exists.
        if kind == "create_file" || kind == "create_folder" {
            match crate::ops::finalize_if_disk_proves(&conn, &op_id) {
                Ok(Some(_)) => {
                    report.completed += 1;
                    report
                        .notes
                        .push(format!("completed interrupted creation {op_id}"));
                }
                Ok(None) => {}
                Err(e) => report.notes.push(format!("could not check {op_id}: {e:#}")),
            }
            continue;
        }
        let file = match index::file_row(&file_id) {
            Some(f) => f,
            None => {
                mark_unknown(&conn, &op_id, "file missing from index during recovery");
                report.unknown += 1;
                continue;
            }
        };
        if index::root_path(&file.root_id).is_err() {
            mark_unknown(&conn, &op_id, "root unavailable during recovery");
            report.unknown += 1;
            continue;
        }
        let target = match crate::index::resolve_target(&file.root_id, &file.rel_path, true) {
            Ok(t) => t,
            Err(_) => {
                mark_unknown(&conn, &op_id, "file unavailable during recovery");
                report.unknown += 1;
                continue;
            }
        };

        // Provable commit: the file holds the intent's exact bytes, and its
        // revision agrees with the operation. This covers both crash windows —
        // after the replace and after the revision update — so a real commit is
        // never misreported as rolled back (which used to strand the phone on a
        // false conflict).
        match crate::ops::finalize_if_disk_proves(&conn, &op_id) {
            Ok(Some(_rev)) => {
                report.completed += 1;
                report
                    .notes
                    .push(format!("completed interrupted commit for {op_id}"));
                continue;
            }
            Ok(None) => {}
            Err(e) => {
                report.notes.push(format!("could not check {op_id}: {e:#}"));
            }
        }

        let on_disk = util::blake3_file(&target).ok().unwrap_or_default();
        if on_disk == file.content_hash {
            // Disk still holds the original: the swap never happened, so it is
            // safe for the client to retry with the same op id.
            let _ = conn.execute("DELETE FROM ops WHERE op_id = ?1", [&op_id]);
            report.rolled_back += 1;
            report
                .notes
                .push(format!("rolled back unapplied operation {op_id} ({state})"));
        } else {
            mark_unknown(
                &conn,
                &op_id,
                "on-disk content matches neither original nor intent",
            );
            report.unknown += 1;
            report.notes.push(format!(
                "UNKNOWN_RECOVERY for {op_id}: all copies preserved, manual review required"
            ));
        }
    }

    // Remove our leftover temp files. They are disposable: an unapplied intent
    // is retried by the phone with the same op id, and a committed one has
    // already been proved from the target bytes above.
    for root in index::list_roots().unwrap_or_default() {
        let walker = walkdir::WalkDir::new(&root.path)
            .into_iter()
            .filter_map(|e| e.ok());
        for entry in walker {
            let name = entry.file_name().to_string_lossy().to_string();
            if name.starts_with(".dw-") && name.ends_with(".tmp") {
                if std::fs::remove_file(entry.path()).is_ok() {
                    report.temp_files_removed += 1;
                }
            }
        }
    }

    report
}

fn mark_unknown(conn: &rusqlite::Connection, op_id: &str, note: &str) {
    let _ = conn.execute(
        "UPDATE ops SET state = 'UNKNOWN_RECOVERY', error = ?1, updated_at = ?2 WHERE op_id = ?3",
        rusqlite::params![note, db::now_ms(), op_id],
    );
}

/// Operations that are still not in a terminal state, for the Activity view.
/// Each row names the document, the share and the device that initiated it, so
/// "waiting" is never an anonymous op id on screen.
pub fn pending_ops() -> Vec<serde_json::Value> {
    let conn = db::db().conn();
    let mut stmt = match conn.prepare(
        "SELECT o.op_id, o.file_id, o.state, o.base_rev, o.created_at, o.error, o.device_id,
                f.name, f.rel_path, r.name
         FROM ops o
         LEFT JOIN files f ON f.id = o.file_id
         LEFT JOIN roots r ON r.id = f.root_id
         WHERE o.state NOT IN ('COMMITTED', 'CONFLICT', 'REJECTED')
         ORDER BY o.created_at DESC LIMIT 50",
    ) {
        Ok(s) => s,
        Err(_) => return Vec::new(),
    };
    stmt.query_map([], |row| {
        let device_id = row.get::<_, String>(6)?;
        Ok(serde_json::json!({
            "op_id": row.get::<_, String>(0)?,
            "file_id": row.get::<_, String>(1)?,
            "state": row.get::<_, String>(2)?,
            "base_rev": row.get::<_, i64>(3)?,
            "created_at": row.get::<_, i64>(4)?,
            "error": row.get::<_, Option<String>>(5)?,
            "device_id": device_id,
            "device_name": crate::identity::device_name(&device_id),
            "file_name": row.get::<_, Option<String>>(7)?,
            "rel_path": row.get::<_, Option<String>>(8)?,
            "root_name": row.get::<_, Option<String>>(9)?,
        }))
    })
    .map(|r| r.filter_map(|x| x.ok()).collect())
    .unwrap_or_default()
}

/// The last completed changes, whatever the result. This is the other half of
/// synchronization visibility: a person can confirm that a change committed,
/// not only see the ones still waiting.
pub fn recent_ops() -> Vec<serde_json::Value> {
    let conn = db::db().conn();
    let mut stmt = match conn.prepare(
        "SELECT o.op_id, o.state, o.created_at, o.updated_at, o.error, o.device_id,
                f.name, f.rel_path, r.name
         FROM ops o
         LEFT JOIN files f ON f.id = o.file_id
         LEFT JOIN roots r ON r.id = f.root_id
         WHERE o.state IN ('COMMITTED', 'CONFLICT', 'REJECTED')
         ORDER BY o.updated_at DESC LIMIT 20",
    ) {
        Ok(s) => s,
        Err(_) => return Vec::new(),
    };
    stmt.query_map([], |row| {
        let device_id = row.get::<_, String>(5)?;
        Ok(serde_json::json!({
            "op_id": row.get::<_, String>(0)?,
            "state": row.get::<_, String>(1)?,
            "created_at": row.get::<_, i64>(2)?,
            "updated_at": row.get::<_, i64>(3)?,
            "error": row.get::<_, Option<String>>(4)?,
            "device_id": device_id,
            "device_name": crate::identity::device_name(&device_id),
            "file_name": row.get::<_, Option<String>>(6)?,
            "rel_path": row.get::<_, Option<String>>(7)?,
            "root_name": row.get::<_, Option<String>>(8)?,
        }))
    })
    .map(|r| r.filter_map(|x| x.ok()).collect())
    .unwrap_or_default()
}

pub fn list_conflicts() -> Vec<serde_json::Value> {
    let conn = db::db().conn();
    let mut stmt = match conn.prepare(
        "SELECT c.id, c.file_id, c.conflict_file_id, c.device_id, c.reason, c.created_at,
                f.name, f.rel_path, cf.name, cf.rel_path, cf.rev
         FROM conflicts c
         LEFT JOIN files f ON f.id = c.file_id
         LEFT JOIN files cf ON cf.id = c.conflict_file_id
         WHERE c.acknowledged_at IS NULL
         ORDER BY c.created_at DESC",
    ) {
        Ok(s) => s,
        Err(_) => return Vec::new(),
    };
    stmt.query_map([], |row| {
        Ok(serde_json::json!({
            "id": row.get::<_, String>(0)?,
            "file_id": row.get::<_, String>(1)?,
            "conflict_file_id": row.get::<_, String>(2)?,
            "device_id": row.get::<_, String>(3)?,
            "device_name": crate::identity::device_name(&row.get::<_, String>(3)?),
            "reason": row.get::<_, String>(4)?,
            "created_at": row.get::<_, i64>(5)?,
            "file_name": row.get::<_, Option<String>>(6)?,
            "file_rel_path": row.get::<_, Option<String>>(7)?,
            "conflict_name": row.get::<_, Option<String>>(8)?,
            "conflict_rel_path": row.get::<_, Option<String>>(9)?,
            "conflict_rev": row.get::<_, Option<i64>>(10)?,
        }))
    })
    .map(|r| r.filter_map(|x| x.ok()).collect())
    .unwrap_or_default()
}

/// Conflicts the calling device is allowed to see. A conflict names both the
/// document and the device/version that lost, so it is scoped to that device
/// and to shares it can still read.
pub fn list_conflicts_for_device(device_id: &str) -> Vec<serde_json::Value> {
    let conn = db::db().conn();
    let mut stmt = match conn.prepare(
        "SELECT c.id, c.file_id, c.conflict_file_id, c.device_id, c.reason, c.created_at,
                f.name, f.rel_path, cf.name, cf.rel_path, cf.rev
         FROM conflicts c
         LEFT JOIN files f ON f.id = c.file_id
         LEFT JOIN files cf ON cf.id = c.conflict_file_id
         WHERE c.acknowledged_at IS NULL AND c.device_id = ?1
           AND EXISTS (
             SELECT 1 FROM roots r
             WHERE r.id = f.root_id AND r.paused = 0
               AND NOT EXISTS (
                 SELECT 1 FROM resource_devices rd
                 WHERE rd.root_id = r.id AND rd.device_id = ?1 AND rd.allowed = 0
               )
           )
         ORDER BY c.created_at DESC",
    ) {
        Ok(s) => s,
        Err(_) => return Vec::new(),
    };
    stmt.query_map([device_id], |row| {
        Ok(serde_json::json!({
            "id": row.get::<_, String>(0)?,
            "file_id": row.get::<_, String>(1)?,
            "conflict_file_id": row.get::<_, String>(2)?,
            "device_id": row.get::<_, String>(3)?,
            "device_name": crate::identity::device_name(&row.get::<_, String>(3)?),
            "reason": row.get::<_, String>(4)?,
            "created_at": row.get::<_, i64>(5)?,
            "file_name": row.get::<_, Option<String>>(6)?,
            "file_rel_path": row.get::<_, Option<String>>(7)?,
            "conflict_name": row.get::<_, Option<String>>(8)?,
            "conflict_rel_path": row.get::<_, Option<String>>(9)?,
            "conflict_rev": row.get::<_, Option<i64>>(10)?,
        }))
    })
    .map(|r| r.filter_map(|x| x.ok()).collect())
    .unwrap_or_default()
}

pub fn acknowledge_conflict(id: &str) -> bool {
    let conn = db::db().conn();
    conn.execute(
        "UPDATE conflicts SET acknowledged_at = ?1 WHERE id = ?2",
        rusqlite::params![db::now_ms(), id],
    )
    .map(|n| n > 0)
    .unwrap_or(false)
}

/// Resolve an operation that recovery could not prove either way, by adopting
/// the version currently on disk. All preserved copies stay on disk.
pub fn resolve_unknown(op_id: &str) -> Result<(), String> {
    let conn = db::db().conn();
    conn.query_row("SELECT file_id FROM ops WHERE op_id = ?1", [op_id], |r| {
        r.get::<_, String>(0)
    })
    .map_err(|_| "operation not found".to_string())?;
    conn.execute(
        "UPDATE ops SET state = 'REJECTED', error = 'resolved manually: kept host version', updated_at = ?1 WHERE op_id = ?2",
        rusqlite::params![db::now_ms(), op_id],
    )
    .map_err(|e| e.to_string())?;
    Ok(())
}
