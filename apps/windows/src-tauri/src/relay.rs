//! Host side of the untrusted relay route (decision A-93).
//!
//! The host keeps a small pool of idle listener connections open to the
//! relay. When a phone joins, the relay splices one listener into a tunnel;
//! this module then splices the tunnel onto the local TLS server, so the
//! phone's pinned handshake reaches the same server it reaches on the LAN.
//! Every byte in both directions is the end-to-end TLS session: nothing here
//! is decrypted, terminated or re-encrypted.
//!
//! Failure posture: a dead relay or a dropped connection retries with backoff
//! and never disturbs the LAN server. The relay is a bonus route, never a
//! dependency.

use std::time::Duration;

use anyhow::Result;
use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::net::TcpStream;

use crate::diag_eprintln;
use crate::identity;

/// How many idle listener promises the host keeps open. Each one is replaced
/// the moment it is consumed — not when its session ends — so this number is
/// only about absorbing a burst of simultaneous joins, not about how many
/// sessions the phone may keep alive. Three covers a probe race plus a browse
/// pass landing in the same hundred milliseconds.
const LISTENER_POOL: usize = 3;

const HANDSHAKE_TIMEOUT: Duration = Duration::from_secs(10);
const PAIRED_WAIT: Duration = Duration::from_secs(310);
const RETRY_MIN: Duration = Duration::from_secs(2);
const RETRY_MAX: Duration = Duration::from_secs(120);

pub struct RelayConfig {
    pub address: String,
}

/// Read the configured relay, if any. The environment variable is an
/// operator override and wins when present; otherwise the address the user
/// saved in the Devices screen lives in the settings table.
pub fn configured() -> Option<RelayConfig> {
    if let Ok(addr) = std::env::var("DOCWORKSPACE_RELAY") {
        let addr = addr.trim().to_string();
        if !addr.is_empty() {
            return Some(RelayConfig { address: addr });
        }
    }
    saved_address().map(|address| RelayConfig { address })
}

/// The user-saved relay address, validated when written.
fn saved_address() -> Option<String> {
    let conn = crate::db::db().conn();
    conn.query_row(
        "SELECT value FROM settings WHERE key = 'relay_address'",
        [],
        |row| row.get::<_, String>(0),
    )
    .ok()
    .map(|v| v.trim().to_string())
    .filter(|v| !v.is_empty())
}

/// Strict host:port validation — the same shape the phone accepts.
pub fn validate_address(candidate: &str) -> Result<String, String> {
    let trimmed = candidate.trim();
    let mut parts = trimmed.split(':');
    let host = parts.next().unwrap_or("");
    let port_text = parts.next().unwrap_or("");
    if parts.next().is_some() || host.is_empty() || host.chars().any(|c| c.is_whitespace()) {
        return Err("Use the shape host:port, for example relay.example.com:7900".into());
    }
    let port: u16 = port_text
        .parse()
        .map_err(|_| "The port must be a number between 1 and 65535".to_string())?;
    if port == 0 {
        return Err("The port must be between 1 and 65535".into());
    }
    Ok(format!("{host}:{port}"))
}

pub fn save_address(address: &str) {
    let conn = crate::db::db().conn();
    let _ = conn.execute(
        "INSERT INTO settings (key, value) VALUES ('relay_address', ?1) \
         ON CONFLICT(key) DO UPDATE SET value = excluded.value",
        [address],
    );
}

pub fn clear_address() {
    let conn = crate::db::db().conn();
    let _ = conn.execute("DELETE FROM settings WHERE key = 'relay_address'", []);
}

/// The relay identity is the certificate fingerprint: a 256-bit capability
/// the phone already knows from pairing, so joining needs no new secret.
fn relay_host_id() -> String {
    identity::get().fingerprint.clone()
}

/// Spawn the relay supervisor. It reconciles the listener pool against the
/// configured address every few seconds, so saving or clearing the address
/// in the Devices screen takes effect without a restart. Replacing the pool
/// drops any session mid-splice; configuration changes are rare and explicit,
/// and the phone's route fallback treats the drop like any other network
/// interruption.
pub fn spawn(port: u16) {
    tokio::spawn(async move {
        let mut current: Option<String> = None;
        let mut lanes: Vec<tokio::task::JoinHandle<()>> = Vec::new();
        loop {
            let configured = configured().map(|c| c.address);
            if configured != current {
                diag_eprintln!("[relay] configuration now: {configured:?}");
                for lane in lanes.drain(..) {
                    lane.abort();
                }
                if let Some(address) = &configured {
                    for lane in 0..LISTENER_POOL {
                        let address = address.clone();
                        lanes.push(tokio::spawn(async move {
                            listener_loop(address, port, lane).await;
                        }));
                    }
                }
                current = configured;
            }
            tokio::time::sleep(Duration::from_secs(4)).await;
        }
    });
}

async fn listener_loop(address: String, port: u16, lane: usize) {
    let mut backoff = RETRY_MIN;
    loop {
        match one_listener(&address, port).await {
            Ok((mut tunnel, local_port)) => {
                // Paired. The splice belongs to the session now, but the lane
                // owes the pool a replacement listener immediately: a splice
                // lives as long as the phone's connection (minutes), and a
                // pool that only refills when splices end is a pool that
                // drains to zero under one chatty client.
                tokio::spawn(async move {
                    match TcpStream::connect(("127.0.0.1", local_port)).await {
                        Ok(mut local) => {
                            local.set_nodelay(true).ok();
                            let _ = tokio::io::copy_bidirectional(&mut tunnel, &mut local).await;
                        }
                        Err(e) => diag_eprintln!("[relay] lane {lane} local connect failed: {e:#}"),
                    }
                });
                backoff = RETRY_MIN;
            }
            Err(e) => {
                diag_eprintln!("[relay] lane {lane} dropped: {e:#}");
                tokio::time::sleep(backoff).await;
                backoff = (backoff * 2).min(RETRY_MAX);
            }
        }
    }
}

async fn one_listener(address: &str, port: u16) -> Result<(TcpStream, u16)> {
    let mut stream = tokio::time::timeout(HANDSHAKE_TIMEOUT, TcpStream::connect(address))
        .await
        .map_err(|_| anyhow::anyhow!("relay connect timed out"))??;
    stream.set_nodelay(true).ok();
    // A spliced lane whose phone fell off the network must be noticed in
    // minutes, not at the two-hour OS default: the listener pool is small,
    // and a pinned lane is remote access silently dying.
    let ka = socket2::TcpKeepalive::new()
        .with_time(Duration::from_secs(60))
        .with_interval(Duration::from_secs(10));
    #[cfg(not(target_os = "windows"))]
    let ka = ka.with_retries(5);
    let _ = socket2::SockRef::from(&stream).set_tcp_keepalive(&ka);
    stream
        .write_all(format!("HOST {}\n", relay_host_id()).as_bytes())
        .await?;

    // Wait for the PAIRED line byte-at-a-time: nothing past the newline may be
    // consumed, because the bytes after it already belong to the tunnel.
    let mut line = Vec::with_capacity(16);
    let mut byte = [0u8; 1];
    tokio::time::timeout(PAIRED_WAIT, async {
        loop {
            let n = stream.read(&mut byte).await?;
            if n == 0 {
                return Err(anyhow::anyhow!("relay closed while idle"));
            }
            if byte[0] == b'\n' {
                break;
            }
            if byte[0] != b'\r' {
                line.push(byte[0]);
            }
            if line.len() > 64 {
                return Err(anyhow::anyhow!("relay answer too long"));
            }
        }
        Ok::<(), anyhow::Error>(())
    })
    .await??;
    let answer = String::from_utf8_lossy(&line).to_string();
    if answer != "PAIRED" {
        anyhow::bail!("relay refused the listener: {answer}");
    }

    // The tunnel is open. Ownership passes to the caller so the lane can
    // re-register at once while the session runs in its own task.
    Ok((stream, port))
}
