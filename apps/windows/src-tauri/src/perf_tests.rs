//! Reproducible host-side performance probe.
//!
//! Run alone, because the database is process-global:
//! `cargo test --lib perf_host_baseline -- --ignored --nocapture`
//!
//! It creates an isolated tree under the OS temp directory, indexes 1,500
//! files, adds 1,200 version rows/backups, and reports medians and p95s in
//! JSON. It is deliberately ignored in normal test runs: wall-clock budgets on
//! a shared desktop are evidence, not a pass/fail gate.

use std::time::Instant;

use crate::{commands, db, index, recovery, util};

fn percentile(sorted: &[f64], p: f64) -> f64 {
    if sorted.is_empty() {
        return 0.0;
    }
    let at = ((sorted.len() - 1) as f64 * p).round() as usize;
    sorted[at]
}

fn summary(mut samples: Vec<f64>) -> serde_json::Value {
    samples.sort_by(|a, b| a.partial_cmp(b).unwrap());
    let median = percentile(&samples, 0.5);
    let p95 = percentile(&samples, 0.95);
    serde_json::json!({
        "median_ms": (median * 100.0).round() / 100.0,
        "p95_ms": (p95 * 100.0).round() / 100.0,
        "runs": samples.len(),
    })
}

fn time<T>(f: impl FnOnce() -> T) -> (f64, T) {
    let start = Instant::now();
    let value = f();
    (start.elapsed().as_secs_f64() * 1000.0, value)
}

#[test]
#[ignore = "wall-clock probe: run explicitly with --ignored --nocapture"]
fn perf_host_baseline() {
    let stamp = db::now_ms();
    let data = std::env::temp_dir().join(format!("dw-perf-{stamp}"));
    std::env::set_var("DOCWORKSPACE_DATA_DIR", &data);
    let docs = data.join("docs");
    std::fs::create_dir_all(docs.join("nested")).unwrap();

    for i in 0..1_500 {
        let folder = if i % 5 == 0 {
            docs.join("nested")
        } else {
            docs.clone()
        };
        std::fs::write(
            folder.join(format!("doc-{i:04}.md")),
            format!("# Document {i}\n\nA short paragraph used for the host probe.\n"),
        )
        .unwrap();
    }
    let large = docs.join("large-1mb.txt");
    std::fs::write(&large, vec![b'a'; 1024 * 1024]).unwrap();

    let root = index::add_root(docs.to_str().unwrap()).unwrap();
    let (cold_scan_ms, cold) = time(|| index::scan_roots().unwrap());
    let (warm_scan_ms, warm) = time(|| index::scan_roots().unwrap());

    let mut list_samples = Vec::new();
    for _ in 0..30 {
        let (ms, entries) = time(|| index::list_dir(&root.root_id, "").unwrap());
        assert!(entries.len() > 1_000);
        assert!(
            entries
                .iter()
                .filter(|e| e.kind == "file")
                .all(|e| e.file_id.is_some()),
            "every indexed file in the folder must resolve in one batch"
        );
        list_samples.push(ms);
    }

    // A realistic backup directory and the rows Settings would describe.
    let backups = db::backups_dir();
    let file_id: String = db::db()
        .conn()
        .query_row("SELECT id FROM files LIMIT 1", [], |row| row.get(0))
        .unwrap();
    {
        let conn = db::db().conn();
        let tx = conn.unchecked_transaction().unwrap();
        for i in 0..1_200 {
            let path = backups.join(format!("version-{i}.bak"));
            std::fs::write(&path, vec![b'v'; 1024]).unwrap();
            tx.execute(
                "INSERT INTO versions (id, file_id, rev, content_hash, size, path, created_at)
                 VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7)",
                rusqlite::params![
                    format!("perf-version-{i}"),
                    file_id,
                    i as i64,
                    "hash",
                    1024i64,
                    path.to_string_lossy(),
                    stamp
                ],
            )
            .unwrap();
        }
        tx.commit().unwrap();
    }

    let mut stats_samples = Vec::new();
    for _ in 0..20 {
        let (ms, stats) = time(commands::workspace_stats);
        assert!(stats["backups_bytes"].as_i64().unwrap() >= 1_200 * 1024);
        stats_samples.push(ms);
    }
    let mut recent_samples = Vec::new();
    for _ in 0..50 {
        let (ms, rows) = time(|| commands::recent_files(Some(6)));
        assert_eq!(rows.len(), 6);
        recent_samples.push(ms);
    }
    let mut ops_samples = Vec::new();
    for _ in 0..50 {
        let (ms, _) = time(recovery::recent_ops);
        ops_samples.push(ms);
    }
    let (read_ms, bytes) = time(|| std::fs::read(&large).unwrap());
    assert_eq!(bytes.len(), 1024 * 1024);
    let (hash_ms, _) = time(|| util::blake3_file(&large).unwrap());

    crate::diag_println!(
        "{}",
        serde_json::to_string_pretty(&serde_json::json!({
            "files": cold.files,
            "cold_scan_ms": (cold_scan_ms * 100.0).round() / 100.0,
            "warm_scan_ms": (warm_scan_ms * 100.0).round() / 100.0,
            "warm_scan_changed": warm.changed,
            "list_dir_root": summary(list_samples),
            "workspace_stats_with_1200_backups": summary(stats_samples),
            "recent_files": summary(recent_samples),
            "recent_ops": summary(ops_samples),
            "read_1mb_ms": (read_ms * 100.0).round() / 100.0,
            "blake3_1mb_ms": (hash_ms * 100.0).round() / 100.0,
        }))
        .unwrap()
    );
}
