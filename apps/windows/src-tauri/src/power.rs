//! User-controlled system availability.
//!
//! Remote access is impossible once the PC sleeps. The setting is deliberately
//! explicit: DocWorkspace may prevent system sleep only while it is running,
//! never installs a separate power service, and the display may still sleep.

use anyhow::{Context, Result};
use serde::{Deserialize, Serialize};
use serde_json::json;
use std::path::PathBuf;
use std::sync::{mpsc, Mutex, OnceLock};

use crate::{db, util};

#[derive(Clone, Debug, Default, Serialize, Deserialize, PartialEq, Eq)]
#[serde(default)]
struct AvailabilitySettings {
    keep_awake: bool,
}

fn settings_path() -> PathBuf {
    db::data_dir().join("availability-settings.json")
}

fn load_settings() -> (AvailabilitySettings, Option<String>) {
    match std::fs::read_to_string(settings_path()) {
        Ok(text) => match serde_json::from_str::<AvailabilitySettings>(&text) {
            Ok(settings) => (settings, None),
            Err(_) => (
                AvailabilitySettings::default(),
                Some("Availability settings are damaged. Turn the setting off and on again.".into()),
            ),
        },
        Err(error) if error.kind() == std::io::ErrorKind::NotFound => {
            (AvailabilitySettings::default(), None)
        }
        Err(_) => (
            AvailabilitySettings::default(),
            Some("Availability settings could not be read.".into()),
        ),
    }
}

fn last_error() -> &'static Mutex<Option<String>> {
    static LAST_ERROR: OnceLock<Mutex<Option<String>>> = OnceLock::new();
    LAST_ERROR.get_or_init(|| Mutex::new(None))
}

fn remember_error(error: Option<String>) {
    *last_error().lock().unwrap_or_else(|p| p.into_inner()) = error;
}

#[cfg(windows)]
fn apply_keep_awake(enabled: bool) -> Result<()> {
    use windows_sys::Win32::System::Power::{
        SetThreadExecutionState, ES_CONTINUOUS, ES_SYSTEM_REQUIRED,
    };

    // ES_SYSTEM_REQUIRED prevents system sleep while this process is alive.
    // The display is not forced on, and Windows clears the request when the
    // process exits. Turning the setting off passes only ES_CONTINUOUS, which
    // clears this thread's system requirement.
    let flags = if enabled {
        ES_CONTINUOUS | ES_SYSTEM_REQUIRED
    } else {
        ES_CONTINUOUS
    };
    let previous = unsafe { SetThreadExecutionState(flags) };
    if previous == 0 {
        anyhow::bail!("Windows refused the power request");
    }
    Ok(())
}

#[cfg(not(windows))]
fn apply_keep_awake(_enabled: bool) -> Result<()> {
    anyhow::bail!("keeping the PC awake is available only on Windows")
}

fn platform_supported() -> bool {
    cfg!(windows)
}

type PowerCommand = (bool, mpsc::Sender<Result<()>>);

fn power_thread() -> &'static mpsc::Sender<PowerCommand> {
    static POWER_THREAD: OnceLock<mpsc::Sender<PowerCommand>> = OnceLock::new();
    POWER_THREAD.get_or_init(|| {
        let (sender, receiver) = mpsc::channel::<PowerCommand>();
        std::thread::spawn(move || {
            while let Ok((enabled, reply)) = receiver.recv() {
                let _ = reply.send(apply_keep_awake(enabled));
            }
        });
        sender
    })
}

fn apply_on_power_thread(enabled: bool) -> Result<()> {
    // Windows power execution state is thread-scoped. A one-shot Tauri worker
    // may exit immediately after answering the command, so all power requests
    // are applied by one dedicated long-lived thread.
    let (reply_sender, reply) = mpsc::channel();
    power_thread()
        .send((enabled, reply_sender))
        .map_err(|_| anyhow::anyhow!("the power-control thread is unavailable"))?;
    reply
        .recv()
        .map_err(|_| anyhow::anyhow!("the power-control thread did not answer"))?
}

/// Restore the user's persisted choice after sign-in/application restart.
/// Restore the user's persisted choice after sign-in/application restart.
/// Failure is recorded for Settings rather than preventing the host itself.
pub fn restore() {
    let (settings, _) = load_settings();
    if settings.keep_awake {
        if let Err(error) = apply_on_power_thread(true) {
            remember_error(Some(format!("Windows could not keep this PC awake: {error:#}")));
            crate::diag_eprintln!("[power] keep-awake restore failed: {error:#}");
        } else {
            remember_error(None);
            crate::diag_println!("[power] system sleep is prevented while DocWorkspace is running");
        }
    }
}

pub fn state() -> serde_json::Value {
    let (settings, settings_error) = load_settings();
    let runtime_error = last_error()
        .lock()
        .unwrap_or_else(|p| p.into_inner())
        .clone();
    json!({
        "supported": platform_supported(),
        "enabled": settings.keep_awake,
        "settings_error": settings_error,
        "error": runtime_error,
    })
}

pub fn set_enabled(enabled: bool) -> Result<serde_json::Value> {
    apply_on_power_thread(enabled).with_context(|| {
        if enabled {
            "Windows could not keep this PC awake".to_string()
        } else {
            "Windows could not restore normal sleep".to_string()
        }
    })?;
    let settings = AvailabilitySettings { keep_awake: enabled };
    let text = serde_json::to_string_pretty(&settings)?;
    if let Err(error) = util::atomic_write(&settings_path(), text.as_bytes())
        .context("availability settings could not be saved")
    {
        // Never leave the machine in the opposite power state from the durable
        // setting merely because the settings file could not be written.
        let _ = apply_on_power_thread(!enabled);
        return Err(error);
    }
    remember_error(None);
    crate::diagnostics::record(
        "power",
        if enabled {
            "system sleep prevention enabled"
        } else {
            "system sleep prevention disabled"
        },
    );
    Ok(state())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn partial_availability_settings_keep_safe_defaults() {
        let settings: AvailabilitySettings = serde_json::from_str("{}").unwrap();
        assert!(!settings.keep_awake);
        let enabled: AvailabilitySettings = serde_json::from_str(r#"{"keep_awake":true}"#).unwrap();
        assert!(enabled.keep_awake);
    }


    #[cfg(not(windows))]
    #[test]
    fn unsupported_platforms_do_not_write_a_false_enabled_setting() {
        let before = settings_path();
        let existed = before.exists();
        assert!(set_enabled(true).is_err());
        assert_eq!(before.exists(), existed);
        assert!(!state()["enabled"].as_bool().unwrap());
    }
}
