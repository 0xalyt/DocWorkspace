//! Truthful private-overlay setup evidence for away-from-home access.
//!
//! Tailscale/WireGuard is never identity and never a proof of future routing.
//! It is only a network path. The pinned certificate and device token remain
//! the security boundary on every route.

#[cfg(windows)]
use anyhow::Context;
use serde_json::json;
use std::ffi::OsString;
use std::time::Duration;

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct TailscaleProbe {
    pub state: &'static str,
    /// Whether the Tailscale CLI was found. Unknown when an overlay route is
    /// already present but the CLI is absent or cannot be inspected.
    pub installed: Option<bool>,
    pub backend_state: Option<String>,
    pub ips: Vec<String>,
}

fn is_tailnet_ipv4(text: &str) -> bool {
    let mut parts = text.split('.');
    let first: u8 = match parts.next().and_then(|part| part.parse().ok()) {
        Some(value) => value,
        None => return false,
    };
    let second: u8 = match parts.next().and_then(|part| part.parse().ok()) {
        Some(value) => value,
        None => return false,
    };
    first == 100 && (64..=127).contains(&second)
}

/// Classifies a route using interface evidence plus the Tailscale CGNAT range.
/// RFC-1918 WireGuard addresses need the interface name; they are indistinguishable
/// from LAN addresses otherwise.
pub fn route_is_private_overlay(url: &str, interface: &str) -> bool {
    let lower = interface.to_ascii_lowercase();
    if lower.contains("tailscale") || lower.contains("wireguard") || lower.starts_with("wg") {
        return true;
    }
    let host = url
        .trim_start_matches("https://")
        .trim_start_matches("http://")
        .split([':', '/'])
        .next()
        .unwrap_or("");
    is_tailnet_ipv4(host) || host.ends_with(".ts.net")
}

/// Turns Tailscale CLI output into one honest setup state. The command's exact
/// output varies by platform/version, so this function never prints stderr to
/// the user and never treats absence of evidence as proof of connectivity.
pub fn infer_tailscale_probe(
    command_found: bool,
    stdout: &str,
    stderr: &str,
    overlay_route_present: bool,
) -> TailscaleProbe {
    let parsed = serde_json::from_str::<serde_json::Value>(stdout).ok();
    let backend = parsed
        .as_ref()
        .and_then(|value| value.get("BackendState"))
        .and_then(|value| value.as_str())
        .map(str::to_string);
    let ips: Vec<String> = parsed
        .as_ref()
        .and_then(|value| value.get("TailscaleIPs"))
        .and_then(|value| value.as_array())
        .map(|items| {
            items
                .iter()
                .filter_map(|item| item.as_str())
                .filter(|ip| is_tailnet_ipv4(ip))
                .map(str::to_string)
                .collect()
        })
        .unwrap_or_default();

    if overlay_route_present || (backend.as_deref() == Some("Running") && !ips.is_empty()) {
        return TailscaleProbe {
            state: "ready",
            installed: if command_found { Some(true) } else { None },
            backend_state: backend,
            ips,
        };
    }
    if !command_found {
        return TailscaleProbe {
            state: "install_tailscale",
            installed: Some(false),
            backend_state: backend,
            ips,
        };
    }

    let stderr_lower = stderr.to_ascii_lowercase();
    let state = match backend.as_deref() {
        Some("NeedsLogin") | Some("NeedsMachineAuth") => "sign_in",
        Some("Stopped") | Some("Starting") | Some("NoState") => "start_tailscale",
        _ if stderr_lower.contains("logged out")
            || stderr_lower.contains("needs login")
            || stderr_lower.contains("machine auth") => "sign_in",
        _ if stderr_lower.contains("stopped") || stderr_lower.contains("not running") => {
            "start_tailscale"
        }
        _ => "unknown",
    };
    TailscaleProbe {
        state,
        installed: Some(true),
        backend_state: backend,
        ips,
    }
}

fn command_candidates() -> Vec<OsString> {
    #[cfg(windows)]
    {
        let mut out = Vec::new();
        for key in ["ProgramFiles", "ProgramFiles(x86)", "ProgramW6432"] {
            if let Some(root) = std::env::var_os(key) {
                out.push(
                    std::path::PathBuf::from(root)
                        .join("Tailscale")
                        .join("tailscale.exe")
                        .into_os_string(),
                );
            }
        }
        out.push(OsString::from("tailscale.exe"));
        out
    }
    #[cfg(not(windows))]
    {
        vec![OsString::from("tailscale")]
    }
}

async fn tailscale_status_output() -> (bool, String, String) {
    for command in command_candidates() {
        let output = tokio::time::timeout(
            Duration::from_millis(1_500),
            tokio::process::Command::new(&command)
                .args(["status", "--json"])
                .output(),
        )
        .await;
        match output {
            Ok(Ok(process)) => {
                return (
                    true,
                    String::from_utf8_lossy(&process.stdout).to_string(),
                    String::from_utf8_lossy(&process.stderr).to_string(),
                );
            }
            Ok(Err(error)) if error.kind() == std::io::ErrorKind::NotFound => continue,
            Ok(Err(error)) => return (true, String::new(), error.to_string()),
            Err(_) => return (true, String::new(), "Tailscale did not answer in time".to_string()),
        }
    }
    (false, String::new(), String::new())
}

/// Open Tailscale's per-user Windows tray/sign-in UI. This deliberately does
/// not run `tailscale up`: that command can alter a person's existing tailnet
/// flags, while the GUI is the safe supported place to sign in or connect.
#[cfg(windows)]
pub fn open_tailscale_app() -> anyhow::Result<()> {
    let mut candidates = Vec::new();
    for key in ["ProgramFiles", "ProgramFiles(x86)", "ProgramW6432"] {
        if let Some(root) = std::env::var_os(key) {
            let dir = std::path::PathBuf::from(root).join("Tailscale");
            candidates.push(dir.join("tailscale-ipn.exe"));
            candidates.push(dir.join("tailscale-gui-386.exe"));
        }
    }
    for path in candidates {
        if path.is_file() {
            std::process::Command::new(&path)
                .spawn()
                .with_context(|| format!("opening {}", path.display()))?;
            return Ok(());
        }
    }
    anyhow::bail!("Tailscale is installed according to its CLI, but its Windows app was not found")
}

#[cfg(not(windows))]
pub fn open_tailscale_app() -> anyhow::Result<()> {
    anyhow::bail!("Opening the Tailscale app is only supported on Windows")
}

pub async fn status_json(port: u16) -> serde_json::Value {
    let routes = crate::identity::reachable_routes(port);
    let overlay_routes: Vec<(String, String)> = routes
        .iter()
        .filter(|(url, interface)| route_is_private_overlay(url, interface))
        .cloned()
        .collect();
    let (found, stdout, stderr) = tailscale_status_output().await;
    let probe = infer_tailscale_probe(found, &stdout, &stderr, !overlay_routes.is_empty());
    let recommended_route = overlay_routes
        .first()
        .map(|(url, _)| url.clone())
        .or_else(|| probe.ips.first().map(|ip| format!("https://{ip}:{port}")));
    json!({
        "state": probe.state,
        "tailscale_installed": probe.installed,
        "tailscale_backend": probe.backend_state,
        "tailscale_ips": probe.ips,
        "overlay_routes": overlay_routes.iter().map(|(url, interface)| json!({
            "url": url,
            "interface": interface,
        })).collect::<Vec<_>>(),
        "recommended_route": recommended_route,
        "tailscale_download_url": "https://tailscale.com/download/windows",
        "checked_at": crate::db::now_ms(),
    })
}

#[cfg(test)]
mod tests {
    use super::{infer_tailscale_probe, route_is_private_overlay};

    #[test]
    fn private_overlay_uses_tailnet_range_and_interface_evidence() {
        assert!(route_is_private_overlay("https://100.64.1.2:47821", ""));
        assert!(route_is_private_overlay("https://pc.tailnet.ts.net:47821", ""));
        assert!(route_is_private_overlay("https://10.8.0.2:47821", "wg0"));
        assert!(route_is_private_overlay("https://10.8.0.2:47821", "WireGuard Tunnel"));
        assert!(!route_is_private_overlay("https://10.8.0.2:47821", "Ethernet"));
        assert!(!route_is_private_overlay("https://192.168.1.20:47821", "Ethernet"));
    }

    #[test]
    fn running_tailscale_with_ip_is_ready() {
        let probe = infer_tailscale_probe(
            true,
            r#"{"BackendState":"Running","TailscaleIPs":["100.64.1.2","fd7a::1"]}"#,
            "",
            false,
        );
        assert_eq!(probe.state, "ready");
        assert_eq!(probe.installed, Some(true));
        assert_eq!(probe.ips, vec!["100.64.1.2"]);
    }

    #[test]
    fn advertised_overlay_route_wins_even_if_cli_is_missing() {
        let probe = infer_tailscale_probe(false, "", "", true);
        assert_eq!(probe.state, "ready");
        // The CLI may be absent while the OS interface is present, so this is
        // unknown rather than a false yes/no claim.
        assert_eq!(probe.installed, None);
    }

    #[test]
    fn missing_command_means_install_is_needed() {
        let probe = infer_tailscale_probe(false, "", "", false);
        assert_eq!(probe.state, "install_tailscale");
        assert_eq!(probe.installed, Some(false));
    }

    #[test]
    fn login_and_stopped_states_are_distinct() {
        let login = infer_tailscale_probe(true, r#"{"BackendState":"NeedsLogin"}"#, "", false);
        assert_eq!(login.state, "sign_in");
        let stopped = infer_tailscale_probe(true, r#"{"BackendState":"Stopped"}"#, "", false);
        assert_eq!(stopped.state, "start_tailscale");
    }
}
