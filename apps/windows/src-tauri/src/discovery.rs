use anyhow::{Context, Result};
use mdns_sd::{IfKind, ServiceDaemon, ServiceInfo};
use std::sync::OnceLock;

use crate::identity;
use crate::server::PROTO_VERSION;

pub const SERVICE_TYPE: &str = "_docworkspace._tcp.local.";
static ADVERTISED: OnceLock<()> = OnceLock::new();

/// A DNS-SD host label: lower-case ASCII letters/digits/hyphen, no punctuation
/// that a renderer or resolver could mistake for another name.
fn host_label(name: &str) -> String {
    let mut label = String::new();
    let mut last_dash = true;
    for ch in name.chars().flat_map(char::to_lowercase) {
        if ch.is_ascii_alphanumeric() {
            label.push(ch);
            last_dash = false;
        } else if !last_dash {
            label.push('-');
            last_dash = true;
        }
    }
    let label = label.trim_matches('-');
    if label.is_empty() {
        "docworkspace-pc".chars().collect()
    } else {
        label.chars().take(63).collect()
    }
}

pub fn is_advertising() -> bool {
    ADVERTISED.get().is_some()
}

/**
 * Advertise the already-running HTTPS service on the local network.
 *
 * The TXT record carries only public identity facts. It never carries the
 * bearer token, and a phone must not trust the service merely because the
 * fingerprint matches; it still opens TLS and verifies the pinned certificate.
 * Discovery exists to replace a stale address, not to replace authentication.
 */
pub fn advertise(port: u16) -> Result<()> {
    if ADVERTISED.get().is_some() {
        return Ok(());
    }
    let ident = identity::get();
    let daemon = ServiceDaemon::new().context("starting mDNS daemon")?;
    let host = format!("{}.local.", host_label(&ident.host_name));
    // Auto-detection can choose only a link-local IPv6 address on some Linux
    // and Windows configurations, leaving Android with no usable route. The
    // host already knows its real IPv4 interfaces; advertise them explicitly.
    let ipv4 = match local_ip_address::list_afinet_netifas() {
        Ok(interfaces) => interfaces
            .into_iter()
            .map(|(_, ip)| ip)
            .filter(|ip| ip.is_ipv4() && !ip.is_loopback())
            .map(|ip| ip.to_string())
            .collect::<Vec<_>>()
            .join(","),
        Err(_) => String::new(),
    };
    let properties = [
        ("host_id", ident.host_id.as_str()),
        ("fingerprint", ident.fingerprint.as_str()),
        ("proto", PROTO_VERSION),
        ("name", ident.host_name.as_str()),
    ];
    let service = ServiceInfo::new(
        SERVICE_TYPE,
        &ident.host_name,
        &host,
        ipv4.as_str(),
        port,
        &properties[..],
    )
    .context("building DocWorkspace DNS-SD service")?;
    // Explicit IPv4 addresses seed the first answer on systems where automatic
    // detection initially exposes only IPv6.
    let mut service = service.enable_addr_auto();
    // Android intentionally uses IPv4 for the first discovery implementation:
    // scoped IPv6 link-local answers are not portable across phones and VPNs.
    // Keeping auto-detection on IPv4 still follows DHCP/interface changes.
    service.set_interfaces(vec![IfKind::IPv4]);
    let fullname = service.get_fullname().to_string();
    daemon
        .register(service)
        .context("registering DocWorkspace DNS-SD service")?;
    // The service is intentionally process-lifetime state: dropping the daemon
    // would unregister the host while the server is still accepting requests.
    Box::leak(Box::new(daemon));
    let _ = ADVERTISED.set(());
    crate::diag_println!("[discovery] advertising {fullname} on port {port}");
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::host_label;

    #[test]
    fn host_label_is_dns_safe() {
        assert_eq!("garv-pc", host_label("GARV PC"));
        assert_eq!("garv-s-pc", host_label("Garv's PC"));
        assert_eq!("docworkspace-pc", host_label("!!!"));
        assert!(host_label(&"x".repeat(100)).len() <= 63);
    }
}
