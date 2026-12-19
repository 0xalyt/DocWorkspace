mod auto_backup;
mod delta;
mod backup;
mod commands;
mod db;
mod diagnostics;
mod editor_journal;
mod discovery;
mod identity;
mod index;
mod archive;
mod media;
mod ops;
mod paths;
mod power;
mod relay;
#[cfg(test)]
mod failure_tests;
#[cfg(test)]
mod integration_journey;
#[cfg(test)]
mod perf_tests;
#[cfg(test)]
mod protocol_tests;
mod recovery;
mod remote_access;
mod secure_store;
mod server;
mod text_extract;
mod thumbs;
mod util;
mod versions;
mod watch;

use std::sync::OnceLock;

pub static SERVER_PORT: OnceLock<u16> = OnceLock::new();
pub static RECOVERY_REPORT: OnceLock<String> = OnceLock::new();

#[cfg_attr(mobile, tauri::mobile_entry_point)]
/// Tray icon with the two actions that matter: bring the window back, and quit.
///
/// Closing the window hides it; the host keeps serving the phone. Without an
/// explicit Quit, a background process that serves documents would be
/// impossible to stop, which is why Quit sits second in the menu rather than
/// behind a settings screen.
fn build_tray(app: &tauri::AppHandle) -> tauri::Result<()> {
    use tauri::menu::{Menu, MenuItem};
    use tauri::tray::{MouseButton, MouseButtonState, TrayIconBuilder, TrayIconEvent};

    let open = MenuItem::with_id(app, "open", "Open DocWorkspace", true, None::<&str>)?;
    let quit = MenuItem::with_id(app, "quit", "Quit DocWorkspace", true, None::<&str>)?;
    let menu = Menu::with_items(app, &[&open, &quit])?;

    let mut builder = TrayIconBuilder::with_id("docworkspace")
        .tooltip("DocWorkspace — your workspace is available to your phone")
        .menu(&menu)
        // A left click opens the window; the menu is a right-click affordance,
        // which is what Windows users expect from a tray icon.
        .show_menu_on_left_click(false)
        .on_menu_event(|app, event| match event.id().as_ref() {
            "open" => show_main_window(app),
            "quit" => app.exit(0),
            _ => {}
        })
        .on_tray_icon_event(|tray, event| {
            if let TrayIconEvent::Click {
                button: MouseButton::Left,
                button_state: MouseButtonState::Up,
                ..
            } = event
            {
                show_main_window(tray.app_handle());
            }
        });

    if let Some(icon) = app.default_window_icon() {
        builder = builder.icon(icon.clone());
    }
    builder.build(app)?;
    Ok(())
}

fn show_main_window(app: &tauri::AppHandle) {
    if let Some(window) = tauri::Manager::get_webview_window(app, "main") {
        let _ = window.show();
        let _ = window.unminimize();
        let _ = window.set_focus();
    }
}

pub fn run() {
    diagnostics::install_panic_hook();
    diagnostics::record("startup", "DocWorkspace host starting");
    if let Err(e) = backup::apply_staged_workspace_restore() {
        crate::diag_eprintln!("[backup] staged workspace restore was not applied: {e:#}");
    }
    if let Err(e) = db::apply_staged_index_restore() {
        crate::diag_eprintln!("[db] staged index restore was not applied: {e:#}");
    }
    let _ = db::db();
    match backup::heal_restored_version_paths() {
        Ok(count) if count > 0 => crate::diag_println!("[backup] relocated {count} restored version backups"),
        Ok(_) => {}
        Err(e) => crate::diag_eprintln!("[backup] restored version relocation failed: {e:#}"),
    }
    let report = recovery::run_startup_recovery();
    if let Ok(text) = serde_json::to_string(&report) {
        let _ = RECOVERY_REPORT.set(text);
    }
    identity::get();
    watch::start();
    auto_backup::start();
    power::restore();

    tauri::async_runtime::spawn(async move {
        // A port can be held briefly by a crashed instance or the stack can be
        // unavailable during sign-in. Retry with bounded backoff instead of
        // leaving the window on "starting" until the whole app is restarted.
        let mut delay = std::time::Duration::from_secs(1);
        loop {
            match server::start().await {
                Ok(port) => {
                    let _ = SERVER_PORT.set(port);
                    crate::diag_println!("[server] listening on {}", identity::local_url(port));
                    break;
                }
                Err(e) => {
                    crate::diag_eprintln!("[server] failed to start: {e:#}; retrying in {delay:?}");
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
        loop {
            if let Err(e) = db::snapshot_index() {
                crate::diag_eprintln!("[db] index snapshot failed: {e:#}");
            }
            tokio::time::sleep(std::time::Duration::from_secs(10 * 60)).await;
        }
    });

    tauri::async_runtime::spawn(async move {
        tokio::time::sleep(std::time::Duration::from_secs(2)).await;
        loop {
            if let Some(result) = index::scan_roots_if_idle() {
                match result {
                    Ok(summary) if summary.changed > 0 || summary.removed > 0 => {
                        crate::diag_println!(
                            "[reconcile] {} changed, {} removed",
                            summary.changed, summary.removed
                        );
                    }
                    Ok(_) => {}
                    Err(e) => crate::diag_eprintln!("[reconcile] scan failed: {e:#}"),
                }
            }
            tokio::time::sleep(std::time::Duration::from_secs(60)).await;
        }
    });

    tauri::Builder::default()
        // First, before anything else can claim state: a second launch focuses
        // the running window instead of starting a rival host on the same
        // database and port range.
        .plugin(tauri_plugin_single_instance::init(|app, _argv, _cwd| {
            show_main_window(app);
        }))
        .plugin(tauri_plugin_autostart::init(
            tauri_plugin_autostart::MacosLauncher::LaunchAgent,
            None,
        ))
        .plugin(tauri_plugin_dialog::init())
        .plugin(tauri_plugin_opener::init())
        .setup(|app| {
            // The tray is the difference between a document viewer and a
            // workspace: it keeps the host serving when the window is closed.
            // A failure here must not stop the app from running, so it is
            // reported and ignored rather than propagated.
            if let Err(e) = build_tray(app.handle()) {
                crate::diag_eprintln!("[tray] could not create the tray icon: {e}");
            }
            Ok(())
        })
        .invoke_handler(tauri::generate_handler![
            commands::host_info,
            commands::server_status,
            commands::remote_access_status,
            commands::open_tailscale_app,
            commands::create_pairing_session,
            commands::list_devices,
            commands::relay_status,
            commands::set_relay,
            commands::clear_relay,
            commands::revoke_device,
            commands::rename_device,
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
            commands::copy_entry,
            commands::delete_entry,
            commands::list_dir,
            commands::search_share,
            commands::create_entry,
            commands::index_state,
            commands::share_files,
            commands::image_thumbnail,
            commands::archive_listing,
            commands::archive_entry_text,
            commands::read_media_info,
            commands::read_media_bytes,
            commands::read_document,
            commands::save_document,
            commands::write_editor_journal,
            commands::read_editor_journal,
            commands::clear_editor_journal,
            commands::list_editor_recoveries,
            commands::list_versions,
            commands::file_text_preview,
            commands::deleted_recovery,
            commands::folder_recovery,
            commands::read_version,
            commands::restore_version,
            commands::purge_deleted_recovery,
            commands::restore_folder_recovery,
            commands::purge_folder_recovery,
            commands::workspace_stats,
            commands::automatic_backup_state,
            commands::export_diagnostics,
            commands::configure_automatic_backup,
            commands::set_automatic_backup_enabled,
            commands::set_automatic_backup_retention,
            commands::run_automatic_backup_now,
            commands::export_workspace_backup,
            commands::inspect_workspace_backup,
            commands::extract_workspace_documents,
            commands::stage_workspace_restore,
            commands::export_index_backup,
            commands::stage_index_restore,
            commands::recent_files,
            commands::activity,
            commands::acknowledge_conflict,
            commands::resolve_unknown_op,
            commands::open_external,
            commands::reveal_document,
            commands::autostart_enabled,
            commands::set_autostart,
            commands::power_state,
            commands::set_keep_awake,
        ])
        .on_window_event(|window, event| {
            // Closing the window is not quitting. Rust owns the unconditional
            // prevent/hide fallback because the host must keep serving phones;
            // journal evidence forwards the close to the frontend instead of
            // hiding a decision behind the tray.
            if let tauri::WindowEvent::CloseRequested { api, .. } = event {
                api.prevent_close();
                // The durable journal is the authority here, not a best-effort
                // renderer-to-host dirty bit. If a journal cannot even be read,
                // fail toward asking rather than hiding evidence of an edit.
                let guarded = match editor_journal::inventory() {
                    Ok(inventory) => !inventory.active.is_empty() || !inventory.damaged.is_empty(),
                    Err(_) => true,
                };
                crate::diagnostics::record(
                    "close_guard",
                    if guarded {
                        "close requested while editor journal evidence needs attention"
                    } else {
                        "close requested with no active or damaged editor journal"
                    },
                );
                if guarded {
                    use tauri::Emitter;
                    let _ = window.emit("docworkspace-close-guarded", ());
                } else {
                    let _ = window.hide();
                }
            }
        })
        .run(tauri::generate_context!())
        .expect("error while running DocWorkspace");
}
