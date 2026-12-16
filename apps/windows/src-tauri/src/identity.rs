use anyhow::{Context, Result};
use base64::Engine as _;
use serde::{Deserialize, Serialize};
use std::path::PathBuf;
use std::sync::OnceLock;

use crate::db;
use crate::secure_store;
use crate::util;

pub struct Identity {
    pub host_id: String,
    pub host_name: String,
    pub cert_der: Vec<u8>,
    pub key_der: Vec<u8>,
    pub fingerprint: String,
    pub sealed: bool,
}

#[derive(Serialize, Deserialize)]
struct StoredIdentity {
    host_id: String,
    host_name: String,
    cert_pem: String,
    key_b64: String,
    sealed: bool,
    created_at: i64,
}

static IDENTITY: OnceLock<Identity> = OnceLock::new();

pub fn get() -> &'static Identity {
    IDENTITY
        .get_or_init(|| load_or_create().unwrap_or_else(|e| panic!("identity init failed: {e:#}")))
}

fn identity_path() -> PathBuf {
    db::data_dir().join("host_identity.json")
}

fn host_name() -> String {
    std::env::var("COMPUTERNAME")
        .or_else(|_| std::env::var("HOSTNAME"))
        .unwrap_or_else(|_| "Windows PC".to_string())
}

fn sans() -> Vec<String> {
    let mut names = vec!["localhost".to_string(), host_name().to_lowercase()];
    if let Ok(ip) = local_ip_address::local_ip() {
        names.push(ip.to_string());
    }
    if let Ok(list) = local_ip_address::list_afinet_netifas() {
        for (_, ip) in list {
            let text = ip.to_string();
            if !names.contains(&text) {
                names.push(text);
            }
        }
    }
    names
}

fn generate(host_name: &str) -> Result<StoredIdentity> {
    let key = rcgen::KeyPair::generate().context("generating host key")?;
    let mut params = rcgen::CertificateParams::new(sans()).context("certificate params")?;
    params
        .distinguished_name
        .push(rcgen::DnType::CommonName, "DocWorkspace Host");
    params
        .distinguished_name
        .push(rcgen::DnType::OrganizationName, "DocWorkspace");
    let cert = params
        .self_signed(&key)
        .context("creating self-signed certificate")?;

    let key_der = key.serialize_der();
    let (key_b64, sealed) = match secure_store::seal(&key_der) {
        Some(sealed_bytes) => (
            base64::engine::general_purpose::STANDARD.encode(sealed_bytes),
            true,
        ),
        None => (
            base64::engine::general_purpose::STANDARD.encode(&key_der),
            false,
        ),
    };

    Ok(StoredIdentity {
        host_id: uuid::Uuid::now_v7().to_string(),
        host_name: host_name.to_string(),
        cert_pem: cert.pem(),
        key_b64,
        sealed,
        created_at: db::now_ms(),
    })
}

fn write_identity(path: &PathBuf, stored: &StoredIdentity) -> Result<()> {
    let text = serde_json::to_string_pretty(stored)?;
    util::atomic_write(path, text.as_bytes()).context("writing host identity")
}

/// A new certificate is the documented rotation path. It is used only when the
/// existing identity cannot be read or its sealed key cannot be opened (a
/// different Windows profile, a damaged DPAPI blob, or a corrupt JSON file).
/// The old file is archived, never silently overwritten.
fn rotate(path: &PathBuf, reason: &str) -> Result<StoredIdentity> {
    if path.exists() {
        let backup = path.with_file_name(format!("host_identity.corrupt-{}.json", db::now_ms()));
        if std::fs::rename(path, &backup).is_ok() {
            crate::diag_eprintln!(
                "[identity] {reason}; previous identity kept at {}",
                backup.display()
            );
        }
    }
    let fresh = generate(&host_name())?;
    write_identity(path, &fresh)?;
    crate::diag_eprintln!(
        "[identity] generated a new certificate after {reason}. Paired devices must pair again."
    );
    Ok(fresh)
}

fn decode_key(stored: &StoredIdentity) -> Result<Vec<u8>> {
    let bytes = base64::engine::general_purpose::STANDARD
        .decode(&stored.key_b64)
        .context("decoding host key")?;
    if stored.sealed {
        secure_store::unseal(&bytes)
            .context("the sealed host key could not be opened for this Windows user")
    } else {
        Ok(bytes)
    }
}

fn load_or_create() -> Result<Identity> {
    let path = identity_path();
    let mut stored = if path.exists() {
        let parsed = std::fs::read_to_string(&path)
            .context("reading host identity")
            .and_then(|text| {
                serde_json::from_str::<StoredIdentity>(&text).context("parsing host identity")
            });
        match parsed {
            Ok(parsed) => parsed,
            Err(e) => rotate(
                &path,
                &format!("the existing identity was unreadable: {e:#}"),
            )?,
        }
    } else {
        let fresh = generate(&host_name())?;
        write_identity(&path, &fresh)?;
        fresh
    };

    // Never continue with the sealed bytes as if they were a key: that used to
    // start a server whose TLS handshake could never succeed, with no recovery.
    let key_der = match decode_key(&stored) {
        Ok(key) => key,
        Err(e) => {
            stored = rotate(&path, &format!("the host key was unavailable: {e:#}"))?;
            decode_key(&stored)?
        }
    };

    let cert_der = pem_to_der(&stored.cert_pem)?;
    let fingerprint = util::sha256_hex(&cert_der);

    Ok(Identity {
        host_id: stored.host_id,
        host_name: stored.host_name,
        cert_der,
        key_der,
        fingerprint,
        sealed: stored.sealed,
    })
}

fn pem_to_der(pem: &str) -> Result<Vec<u8>> {
    let body: String = pem
        .lines()
        .filter(|line| !line.starts_with("-----"))
        .collect::<Vec<_>>()
        .join("");
    Ok(base64::engine::general_purpose::STANDARD.decode(body.trim())?)
}

pub fn local_url(port: u16) -> String {
    match local_ip_address::local_ip() {
        Ok(ip) => format!("https://{ip}:{port}"),
        Err(_) => format!("https://127.0.0.1:{port}"),
    }
}

/// Every address this PC answers on. The LAN address comes first; a private
/// overlay such as WireGuard or Tailscale adds an interface here too, which is
/// what lets the phone reach the same PC from another network. The phone pins
/// the certificate, not the name, so any of these URLs pairs the same way.
pub fn reachable_urls(port: u16) -> Vec<String> {
    reachable_routes(port).into_iter().map(|route| route.0).collect()
}

/// Every route with the OS interface name that produced it. WireGuard often
/// uses ordinary RFC-1918 addresses, so the phone cannot infer the network
/// kind honestly from the address alone; the interface name is evidence, not
/// identity, and is safe to advertise.
pub fn reachable_routes(port: u16) -> Vec<(String, String)> {
    let mut out: Vec<(String, String)> = Vec::new();
    if port == 0 {
        return out;
    }
    if let Ok(list) = local_ip_address::list_afinet_netifas() {
        for (interface, ip) in list {
            if !ip.is_ipv4() || ip.is_loopback() {
                continue;
            }
            let url = format!("https://{ip}:{port}");
            if !out.iter().any(|(existing, _)| existing == &url) {
                out.push((url, interface));
            }
        }
    }
    if let Ok(ip) = local_ip_address::local_ip() {
        let url = format!("https://{ip}:{port}");
        if !out.iter().any(|(existing, _)| existing == &url) {
            out.insert(0, (url, String::new()));
        }
    }
    if out.is_empty() {
        out.push((format!("https://127.0.0.1:{port}"), String::new()));
    }
    out
}

/// Marks a device as seen. Returns the device id when the token is valid.
pub fn authenticate_token(token: &str) -> Option<String> {
    let token_hash = util::sha256_hex(token.as_bytes());
    let conn = db::db().conn();
    let device_id: Option<String> = conn
        .query_row(
            "SELECT device_id FROM devices WHERE token_hash = ?1 AND revoked_at IS NULL",
            [&token_hash],
            |row| row.get(0),
        )
        .ok();
    if let Some(id) = &device_id {
        let _ = conn.execute(
            "UPDATE devices SET last_seen_at = ?1 WHERE device_id = ?2",
            rusqlite::params![db::now_ms(), id],
        );
    }
    device_id
}

pub fn device_name(device_id: &str) -> String {
    let Ok(conn) = db::db().read() else {
        return device_id.to_string();
    };
    conn.query_row(
        "SELECT name FROM devices WHERE device_id = ?1",
        [device_id],
        |row| row.get::<_, String>(0),
    )
    .unwrap_or_else(|_| device_id.to_string())
}
