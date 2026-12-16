//! Near-live reconciliation for files changed outside DocWorkspace.
//!
//! The periodic scan is the correctness fallback. This watcher only decides
//! when a scan is worth running: filesystem events are coalesced briefly, scans
//! never stack, and a missed/failed watch still leaves the minute-level scanner
//! in place.

use anyhow::{Context, Result};
use notify::{Event, EventKind, RecursiveMode, Watcher};
use std::collections::HashMap;
use std::path::PathBuf;
use std::sync::mpsc;
use std::thread;
use std::time::{Duration, Instant};

use crate::index::{self, RootView};

const QUIET_PERIOD: Duration = Duration::from_millis(750);
const ROOT_REFRESH: Duration = Duration::from_secs(3);
const BUSY_RETRY: Duration = Duration::from_millis(500);
const SCAN_COOLDOWN: Duration = Duration::from_secs(2);
const WATCHER_RESTART: Duration = Duration::from_secs(5);
const WATCH_RETRY_QUIET: Duration = Duration::from_secs(60);

#[derive(Debug, Clone, PartialEq, Eq)]
struct WatchTarget {
    path: PathBuf,
    recursive: bool,
}

fn target_key(target: &WatchTarget) -> String {
    format!("{}|{}", target.path.to_string_lossy(), target.recursive)
}

fn target_for_root(root: &RootView) -> Option<WatchTarget> {
    if root.kind == "folder" {
        return Some(WatchTarget {
            path: PathBuf::from(&root.path),
            recursive: root.recursive,
        });
    }
    if root.kind == "file" {
        // Watching a single file is unreliable across save styles because many
        // editors replace the file rather than modify it in place. The parent
        // is watched non-recursively instead; the approval boundary is unchanged
        // because events are only a cue to scan, never authorization to read.
        let path = PathBuf::from(&root.path);
        return path.parent().map(|parent| WatchTarget {
            path: parent.to_path_buf(),
            recursive: false,
        });
    }
    None
}

fn desired_targets() -> Result<HashMap<String, WatchTarget>> {
    let mut targets = HashMap::new();
    for root in index::list_roots().context("reading approved roots for filesystem watching")? {
        if let Some(target) = target_for_root(&root) {
            targets.insert(target_key(&target), target);
        }
    }
    Ok(targets)
}

fn event_matters(event: &Event) -> bool {
    match event.kind {
        EventKind::Create(_) | EventKind::Modify(_) | EventKind::Remove(_) => true,
        // Closing a writable handle is the useful end-of-write signal. Other
        // access events are produced by reads, cannot change the index, and
        // would turn ordinary browsing into an endless scan loop.
        EventKind::Access(notify::event::AccessKind::Close(notify::event::AccessMode::Write)) => {
            true
        }
        EventKind::Access(_) => false,
        // Unknown/platform-specific events are treated as possible loss of
        // fidelity. A scan is safer than pretending nothing happened.
        EventKind::Any | EventKind::Other => true,
    }
}

fn refresh_watches(
    watcher: &mut notify::RecommendedWatcher,
    watched: &mut HashMap<String, WatchTarget>,
    watch_failures: &mut HashMap<String, Instant>,
) -> Result<()> {
    let desired = desired_targets()?;
    let stale: Vec<String> = watched
        .keys()
        .filter(|key| !desired.contains_key(*key))
        .cloned()
        .collect();
    for key in stale {
        if let Some(target) = watched.remove(&key) {
            let _ = watcher.unwatch(&target.path);
        }
    }
    for (key, target) in desired {
        if watched.contains_key(&key) {
            continue;
        }
        if watch_failures
            .get(&key)
            .is_some_and(|failed_at| failed_at.elapsed() < WATCH_RETRY_QUIET)
        {
            continue;
        }
        let mode = if target.recursive {
            RecursiveMode::Recursive
        } else {
            RecursiveMode::NonRecursive
        };
        match watcher.watch(&target.path, mode) {
            Ok(()) => {
                watch_failures.remove(&key);
                watched.insert(key, target);
            }
            // A missing/unmountable root is retried quietly. Do not log its
            // path: roots are user data even in diagnostics.
            Err(error) => {
                watch_failures.insert(key, Instant::now());
                crate::diag_eprintln!("[watch] a shared location could not be watched: {error}");
            }
        }
    }
    Ok(())
}

fn watch_loop() -> Result<()> {
    // A bounded queue is enough because every event has the same meaning:
    // "scan once after the disk becomes quiet". If thousands arrive during a
    // slow scan, coalescing must not turn them into unbounded memory growth.
    let (events_tx, events_rx) = mpsc::sync_channel(1024);
    let mut watcher = notify::recommended_watcher(move |event| {
        let _ = events_tx.try_send(event);
    })
    .context("creating filesystem watcher")?;
    let mut watched = HashMap::new();
    let mut watch_failures = HashMap::new();
    let mut last_root_refresh = Instant::now() - ROOT_REFRESH;
    let mut scan_due: Option<Instant> = None;
    let mut scan_not_before = Instant::now();

    loop {
        if last_root_refresh.elapsed() >= ROOT_REFRESH {
            if let Err(error) = refresh_watches(&mut watcher, &mut watched, &mut watch_failures) {
                crate::diag_eprintln!("[watch] shared locations could not be refreshed: {error:#}");
            }
            last_root_refresh = Instant::now();
        }

        let timeout = if scan_due.is_some() {
            Duration::from_millis(100)
        } else {
            Duration::from_millis(500)
        };
        match events_rx.recv_timeout(timeout) {
            Ok(Ok(event)) if event_matters(&event) => {
                scan_due = Some((Instant::now() + QUIET_PERIOD).max(scan_not_before));
            }
            Ok(Ok(_)) => {}
            Ok(Err(error)) => {
                // A watcher error can mean events were missed. Scan rather than
                // silently trusting a stale index; the periodic scan remains the
                // fallback if this scan itself fails.
                crate::diag_eprintln!("[watch] filesystem notification error: {error}");
                scan_due = Some((Instant::now() + QUIET_PERIOD).max(scan_not_before));
            }
            Err(mpsc::RecvTimeoutError::Timeout) => {}
            Err(mpsc::RecvTimeoutError::Disconnected) => {
                anyhow::bail!("filesystem watcher event channel disconnected");
            }
        }

        if scan_due.is_some_and(|due| Instant::now() >= due) {
            match index::scan_roots_if_idle() {
                Some(Ok(summary)) => {
                    scan_not_before = Instant::now() + SCAN_COOLDOWN;
                    if summary.changed > 0 || summary.removed > 0 {
                        crate::diag_println!(
                            "[watch] indexed {} changed, {} removed",
                            summary.changed, summary.removed
                        );
                    }
                    scan_due = None;
                }
                Some(Err(error)) => {
                    scan_not_before = Instant::now() + SCAN_COOLDOWN;
                    crate::diag_eprintln!("[watch] scan after filesystem change failed: {error:#}");
                    scan_due = None;
                }
                None => {
                    // The scan already running may have started before this
                    // event was visible. Try again after it finishes rather
                    // than trusting it to have seen the change.
                    scan_due = Some(Instant::now() + BUSY_RETRY);
                }
            }
        }
    }
}

fn run_forever() {
    loop {
        if let Err(error) = watch_loop() {
            crate::diag_eprintln!("[watch] filesystem watching stopped: {error:#}; restarting");
            thread::sleep(WATCHER_RESTART);
        }
    }
}

pub fn start() {
    thread::Builder::new()
        .name("docworkspace-fs-watch".into())
        .spawn(run_forever)
        .map(|_| ())
        .unwrap_or_else(|error| {
            crate::diag_eprintln!("[watch] filesystem watching is unavailable: {error}");
        });
}

#[cfg(test)]
mod tests {
    use super::*;
    use notify::event::{AccessKind, AccessMode, CreateKind, ModifyKind, RemoveKind};

    fn root(kind: &str, path: &str, recursive: bool) -> RootView {
        RootView {
            root_id: "root".into(),
            name: "root".into(),
            path: path.into(),
            kind: kind.into(),
            access_mode: "EDIT".into(),
            recursive,
            paused: false,
            missing: false,
            file_count: 0,
            granted_at: 0,
            verified_at: None,
        }
    }

    #[test]
    fn folder_targets_follow_their_recursion_grant() {
        let target = target_for_root(&root("folder", "/tmp/docs", true)).unwrap();
        assert_eq!(target.path, PathBuf::from("/tmp/docs"));
        assert!(target.recursive);
        let target = target_for_root(&root("folder", "/tmp/docs", false)).unwrap();
        assert!(!target.recursive);
    }

    #[test]
    fn single_file_targets_watch_only_the_parent() {
        let target = target_for_root(&root("file", "/tmp/docs/notes.md", false)).unwrap();
        assert_eq!(target.path, PathBuf::from("/tmp/docs"));
        assert!(!target.recursive);
    }

    #[test]
    fn reads_do_not_trigger_reconciliation_but_writes_do() {
        assert!(!event_matters(
            &Event::new(EventKind::Access(AccessKind::Read)).add_path(PathBuf::from("/tmp/a"))
        ));
        assert!(event_matters(
            &Event::new(EventKind::Create(CreateKind::File)).add_path(PathBuf::from("/tmp/a"))
        ));
        assert!(event_matters(
            &Event::new(EventKind::Modify(ModifyKind::Data(
                notify::event::DataChange::Content
            )))
            .add_path(PathBuf::from("/tmp/a"))
        ));
        assert!(event_matters(
            &Event::new(EventKind::Remove(RemoveKind::File)).add_path(PathBuf::from("/tmp/a"))
        ));
        assert!(event_matters(
            &Event::new(EventKind::Access(AccessKind::Close(AccessMode::Write)))
                .add_path(PathBuf::from("/tmp/a"))
        ));
    }
}
