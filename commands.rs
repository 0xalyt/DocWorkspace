    #[test]
    fn deterministic_idempotent_contention_request_b_replays_original_committed_result() {
        use std::sync::Arc;
        let (dir, db_path, f, host) = setup_idem("idem_det", "a.txt", b"v1");
        let key = "save-key-det".to_string();
        let payload = "v2".to_string();
        let rev = f.rev;
        let conn0 = db::get_conn_path(&db_path).unwrap();
        let base_versions: i64 = conn0.query_row("SELECT COUNT(*) FROM document_versions WHERE host_id=?1 AND file_id=?2", rusqlite::params![host.clone(), f.file_id.clone()], |r| r.get(0)).unwrap();
        drop(conn0);
        let hook = test_hooks::ReservePause { key: key.clone(), reserved: Arc::new(std::sync::Barrier::new(2)), proceed: Arc::new(std::sync::Barrier::new(2)) };
        { let mut g = test_hooks::RESERVE_PAUSE.lock().unwrap(); *g = Some(hook.clone()); }
        let p_a = db_path.clone(); let fid_a = f.file_id.clone(); let k_a = key.clone(); let pay_a = payload.clone();
        let a = std::thread::spawn(move || write_file_path_idempotent(&p_a, fid_a, pay_a, rev, Some(k_a)));
        hook.reserved.wait();
        let b_err = write_file_path_idempotent(&db_path, f.file_id.clone(), payload.clone(), rev, Some(key.clone())).unwrap_err();
        assert!(b_err.contains("idempotency_in_progress") || b_err.contains("idempotency_unresolved"), "B must get retryable in-progress while A reserved, got: {}", b_err);
        assert_eq!(fs::read(dir.path().join("r").join("a.txt")).unwrap(), b"v1", "B must not mutate while A in progress");
        let diff_err = write_file_path_idempotent(&db_path, f.file_id.clone(), "DIFFERENT".to_string(), rev, Some(key.clone())).unwrap_err();
        assert!(diff_err.contains("idempotency_conflict") || diff_err.contains("same_key_different_request"), "different payload must conflict while in progress, got: {}", diff_err);
        assert_eq!(fs::read(dir.path().join("r").join("a.txt")).unwrap(), b"v1");
        hook.proceed.wait();
        let a_res = a.join().unwrap().expect("A must commit");
        { let mut g = test_hooks::RESERVE_PAUSE.lock().unwrap(); *g = None; }
        assert_eq!(a_res["ok"], true);
        assert_eq!(a_res["rev"], rev + 1);
        assert_eq!(a_res.get("replayed").and_then(|v| v.as_bool()).unwrap_or(false), false, "A is original commit");
        assert_eq!(fs::read(dir.path().join("r").join("a.txt")).unwrap(), b"v2");
        let b_replay = write_file_path_idempotent(&db_path, f.file_id.clone(), payload.clone(), rev, Some(key.clone())).expect("B must replay after commit");
        assert_eq!(b_replay["ok"], true);
        assert_eq!(b_replay["rev"], a_res["rev"], "B replay must return A's committed rev");
        assert_eq!(b_replay["replayed"], true, "B must be marked replayed");
        assert_eq!(fs::read(dir.path().join("r").join("a.txt")).unwrap(), b"v2");
        let conn = db::get_conn_path(&db_path).unwrap();
        let fp = save_request_fingerprint(&f.file_id, rev, &sha256_bytes(payload.as_bytes()));
        let committed: i64 = conn.query_row("SELECT COUNT(*) FROM document_op_journal WHERE host_id=?1 AND op_type='save' AND idempotency_key=?2 AND request_fingerprint=?3 AND phase='METADATA_COMMITTED'", rusqlite::params![host.clone(), key.clone(), fp.clone()], |r| r.get(0)).unwrap();
        assert_eq!(committed, 1, "exactly one committed journal op for key+fingerprint");
        let (_op_id, response_json): (String, Option<String>) = conn.query_row("SELECT op_id,response_json FROM document_op_journal WHERE host_id=?1 AND op_type='save' AND idempotency_key=?2 AND phase='METADATA_COMMITTED'", rusqlite::params![host.clone(), key.clone()], |r| Ok((r.get(0)?, r.get(1)?))).unwrap();
        let stored = serde_json::from_str::<serde_json::Value>(response_json.as_deref().unwrap_or("{}")).unwrap();
        assert_eq!(stored["ok"], true);
        assert_eq!(stored["rev"], rev + 1, "stored response must be original committed result");
        let committed2: i64 = conn.query_row("SELECT COUNT(*) FROM document_op_journal WHERE host_id=?1 AND op_type='save' AND idempotency_key=?2 AND request_fingerprint=?3 AND phase='METADATA_COMMITTED'", rusqlite::params![host.clone(), key.clone(), fp], |r| r.get(0)).unwrap();
        assert_eq!(committed2, 1, "replay must not create second committed op");
        let after_versions: i64 = conn.query_row("SELECT COUNT(*) FROM document_versions WHERE host_id=?1 AND file_id=?2", rusqlite::params![host.clone(), f.file_id.clone()], |r| r.get(0)).unwrap();
        let delta = after_versions - base_versions;
        assert!(delta >= 1, "one committed save must record version history per save semantics; delta={}", delta);
        let replay2 = write_file_path_idempotent(&db_path, f.file_id.clone(), payload.clone(), rev, Some(key.clone())).unwrap();
        assert_eq!(replay2["replayed"], true);
        let after_versions2: i64 = conn.query_row("SELECT COUNT(*) FROM document_versions WHERE host_id=?1 AND file_id=?2", rusqlite::params![host.clone(), f.file_id.clone()], |r| r.get(0)).unwrap();
        assert_eq!(after_versions2, after_versions, "additional replay must not add version rows/mutation");
        drop(conn);
        let reopened = write_file_path_idempotent(&db_path, f.file_id.clone(), payload.clone(), rev, Some(key)).unwrap();
        assert_eq!(reopened["ok"], true);
        assert_eq!(reopened["rev"], rev + 1);
        assert_eq!(reopened["replayed"], true);
        assert_eq!(fs::read(dir.path().join("r").join("a.txt")).unwrap(), b"v2");
        let conn2 = db::get_conn_path(&db_path).unwrap();
        let committed3: i64 = conn2.query_row("SELECT COUNT(*) FROM document_op_journal WHERE host_id=?1 AND op_type='save' AND idempotency_key='save-key-det' AND phase='METADATA_COMMITTED'", rusqlite::params![host], |r| r.get(0)).unwrap();
        assert_eq!(committed3, 1);
    }
}