mod commands;
mod db;
mod identity;
mod index;
mod ops;
mod paths;
#[cfg(test)]
mod failure_tests;
#[cfg(test)]
mod perf_tests;
#[cfg(test)]
mod protocol_tests;
mod recovery;
mod secure_store;
mod server;
mod util;

use std::sync::OnceLock;

pub static SERVER_PORT: OnceLock<u16> = OnceLock::new();
pub static RECOVERY_REPORT: OnceLock<String> = OnceLock::new();

#[cfg_attr(mobile, tauri::mobile_entry_point)]
pub fn run() {
    let _ = db::db();
    let report = recovery::run_startup_recovery();
    if let Ok(text) = serde_json::to_string(&report) {
        let _ = RECOVERY_REPORT.set(text);
    }
    identity::get();

    tauri::async_runtime::spawn(async move {
        // A port can be held briefly by a crashed instance or the stack can be
        // unavailable during sign-in. Retry with bounded backoff instead of
        // leaving the window on "starting" until the whole app is restarted.
        let mut delay = std::time::Duration::from_secs(1);
        loop {
            match server::start().await {
                Ok(port) => {
                    let _ = SERVER_PORT.set(port);
                    println!("[server] listening on {}", identity::local_url(port));
                    break;
                }
                Err(e) => {
                    eprintln!("[server] failed to start: {e:#}; retrying in {delay:?}");
                    tokio::time::sleep(delay).await;
                    delay = (delay * 2).min(std::time::Duration::from_secs(30));
                }
            }
        }
    });

    // Reconcile the index with the disk even when nobody presses Scan. Without
    // this, an edit made in another Windows app stays invisible until a manual
    // scan and the phone keeps editing a revision the index no longer matches.
    // The first pass runs shortly after launch, not a minute later: files that
    // changed while the host was closed should be current when the user looks.
    // `scan_roots_if_idle` skips a pass instead of stacking scans when a large
    // root is still being hashed.
    tauri::async_runtime::spawn(async move {
        tokio::time::sleep(std::time::Duration::from_secs(2)).await;
        loop {
            if let Some(result) = index::scan_roots_if_idle() {
                match result {
                    Ok(summary) if summary.changed > 0 || summary.removed > 0 => {
                        println!(
                            "[reconcile] {} changed, {} removed",
                            summary.changed, summary.removed
                        );
                    }
                    Ok(_) => {}
                    Err(e) => eprintln!("[reconcile] scan failed: {e:#}"),
                }
            }
            tokio::time::sleep(std::time::Duration::from_secs(60)).await;
        }
    });

    tauri::Builder::default()
        .plugin(tauri_plugin_dialog::init())
        .invoke_handler(tauri::generate_handler![
            commands::host_info,
            commands::server_status,
            commands::create_pairing_session,
            commands::list_devices,
            commands::revoke_device,
            commands::list_roots,
            commands::add_root,
            commands::add_files,
            commands::add_folder,
            commands::remove_root,
            commands::remove_roots,
            commands::set_root_access,
            commands::set_root_paused,
            commands::list_resource_devices,
            commands::set_resource_device,
            commands::index_roots,
            commands::rename_entry,
            commands::move_entry,
            commands::delete_entry,
            commands::list_dir,
            commands::read_document,
            commands::save_document,
            commands::list_versions,
            commands::restore_version,
            commands::workspace_stats,
            commands::recent_files,
            commands::activity,
            commands::acknowledge_conflict,
            commands::resolve_unknown_op,
            commands::open_external,
            commands::reveal_document,
        ])
        .run(tauri::generate_context!())
        .expect("error while running DocWorkspace");
}
