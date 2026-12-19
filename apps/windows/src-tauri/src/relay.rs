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

/// How many idle listener promises the host keeps open. Two cover a phone
/// opening several parallel HTTP streams without queueing; each paired
/// listener is replaced as soon as it is consumed.
const LISTENER_POOL: usize = 2;

const HANDSHAKE_TIMEOUT: Duration = Duration::from_secs(10);
const PAIRED_WAIT: Duration = Duration::from_secs(310);
const RETRY_MIN: Duration = Duration::from_secs(2);
const RETRY_MAX: Duration = Duration::from_secs(120);

pub struct RelayConfig {
    pub address: String,
}

/// Read the configured relay, if any. An environment variable is the first
/// surface so the route can be exercised before the settings UI lands; the
/// database-backed setting overrides it when present.
pub fn configured() -> Option<RelayConfig> {
    if let Ok(addr) = std::env::var("DOCWORKSPACE_RELAY") {
        let addr = addr.trim().to_string();
        if !addr.is_empty() {
            return Some(RelayConfig { address: addr });
        }
    }
    None
}

/// The relay identity is the certificate fingerprint: a 256-bit capability
/// the phone already knows from pairing, so joining needs no new secret.
fn relay_host_id() -> String {
    identity::get().fingerprint.clone()
}

/// Spawn the relay client pool. Runs for the life of the process; individual
/// listeners come and go as they are consumed or dropped.
pub fn spawn(port: u16) {
    let Some(config) = configured() else {
        return;
    };
    for lane in 0..LISTENER_POOL {
        let address = config.address.clone();
        tokio::spawn(async move {
            listener_loop(address, port, lane).await;
        });
    }
}

async fn listener_loop(address: String, port: u16, lane: usize) {
    let mut backoff = RETRY_MIN;
    loop {
        match one_listener(&address, port).await {
            Ok(()) => {
                // A cleanly consumed listener is a success: replace it at once.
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

async fn one_listener(address: &str, port: u16) -> Result<()> {
    let mut stream = tokio::time::timeout(HANDSHAKE_TIMEOUT, TcpStream::connect(address))
        .await
        .map_err(|_| anyhow::anyhow!("relay connect timed out"))??;
    stream.set_nodelay(true).ok();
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

    // Spliced. Bridge the tunnel onto the local TLS server and move bytes in
    // both directions until either side closes.
    let mut local = TcpStream::connect(("127.0.0.1", port)).await?;
    local.set_nodelay(true).ok();
    tokio::io::copy_bidirectional(&mut stream, &mut local).await?;
    Ok(())
}
