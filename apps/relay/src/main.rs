//! docworkspace-relay — an untrusted byte-splice relay.
//!
//! Design contract (docs/architecture/REMOTE_ACCESS.md):
//! - The relay authenticates neither side and stores no document bytes.
//! - Everything it forwards is already end-to-end TLS between the phone and
//!   the PC; the relay sees ciphertext and a host id, nothing else.
//! - A host id is a 256-bit capability: knowing it lets you attempt a join,
//!   but the pinned TLS handshake and device credential still gate access.
//!
//! Protocol (plain TCP, one line of ASCII then raw bytes):
//!   Host side:  "HOST <64-hex>\n"  — registers one idle listener. The host
//!               keeps a small pool of these open; each time one is paired it
//!               opens a replacement.
//!   Phone side: "JOIN <64-hex>\n"  — pairs with the oldest idle listener of
//!               that host and the two connections are spliced byte-for-byte.
//!   Both sides receive "PAIRED\n" before forwarding begins; errors arrive as
//!   "ERR <reason>\n". A joiner that finds no listener within the wait budget
//!   receives "ERR no-host\n".
//!
//! The handshake line is read one byte at a time: buffered read-ahead would
//! swallow the first TLS bytes the client sends immediately after the line,
//! and losing them corrupts the tunnel before it opens.
//!
//! Abuse resistance: per-host listener caps, per-host active-session caps,
//! join rate limiting, idle timeouts. There is no accounting of contents
//! because contents are unreadable by design.

use std::collections::HashMap;
use std::net::SocketAddr;
use std::sync::Arc;
use std::time::{Duration, Instant};

use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::net::{TcpListener, TcpStream};
use tokio::sync::Mutex;

const MAX_LINE: usize = 128;
const IDLE_LISTENER_TIMEOUT: Duration = Duration::from_secs(300);
const JOIN_WAIT_TIMEOUT: Duration = Duration::from_secs(20);
const MAX_LISTENERS_PER_HOST: usize = 8;
const MAX_ACTIVE_SESSIONS_PER_HOST: usize = 16;
const MAX_HOSTS: usize = 4096;
const JOIN_RATE_WINDOW: Duration = Duration::from_secs(60);
const JOIN_RATE_MAX: usize = 30;

/// A listener promise: the host task waits on this receiver; when a joiner
/// arrives, the relay hands the joiner's socket through it.
type ListenerTx = tokio::sync::mpsc::Sender<TcpStream>;

struct HostEntry {
    listeners: std::collections::VecDeque<ListenerTx>,
    active_sessions: usize,
    joins: Vec<Instant>,
}

#[derive(Default)]
struct State {
    hosts: HashMap<String, HostEntry>,
}

type Shared = Arc<Mutex<State>>;

#[tokio::main]
async fn main() {
    let bind = std::env::var("RELAY_BIND").unwrap_or_else(|_| "0.0.0.0:7900".to_string());
    let listener = TcpListener::bind(&bind)
        .await
        .expect("relay bind failed");
    eprintln!("docworkspace-relay listening on {bind}");
    let state: Shared = Arc::new(Mutex::new(State::default()));
    loop {
        match listener.accept().await {
            Ok((stream, peer)) => {
                // Dead-but-unclosed peers must not pin a splice forever: the OS
                // default keepalive is two hours, which would let a phone that
                // fell off a network hold a host listener hostage indefinitely.
                // One minute idle, then five probes ten seconds apart.
                let ka = socket2::TcpKeepalive::new()
                    .with_time(std::time::Duration::from_secs(60))
                    .with_interval(std::time::Duration::from_secs(10));
                #[cfg(not(target_os = "windows"))]
                let ka = ka.with_retries(5);
                let _ = socket2::SockRef::from(&stream).set_tcp_keepalive(&ka);
                let shared = Arc::clone(&state);
                tokio::spawn(async move {
                    if let Err(e) = handle_conn(stream, peer, shared).await {
                        eprintln!("{peer} connection error: {e}");
                    }
                });
            }
            Err(e) => eprintln!("accept error: {e}"),
        }
    }
}

/// Read one handshake line byte-at-a-time so nothing past the newline is
/// consumed. Bounded and timed; the line is small by contract.
async fn read_handshake(stream: &mut TcpStream) -> Result<String, String> {
    let mut line = Vec::with_capacity(96);
    let mut byte = [0u8; 1];
    let budget = tokio::time::sleep(Duration::from_secs(10));
    tokio::pin!(budget);
    loop {
        tokio::select! {
            _ = &mut budget => return Err("handshake timeout".into()),
            got = stream.read(&mut byte) => {
                match got {
                    Ok(0) => return Err("closed during handshake".into()),
                    Ok(_) => {
                        if byte[0] == b'\n' {
                            break;
                        }
                        if byte[0] != b'\r' {
                            line.push(byte[0]);
                        }
                        if line.len() > MAX_LINE {
                            return Err("handshake too long".into());
                        }
                    }
                    Err(e) => return Err(e.to_string()),
                }
            }
        }
    }
    String::from_utf8(line).map_err(|_| "handshake not utf-8".to_string())
}

async fn handle_conn(mut stream: TcpStream, peer: SocketAddr, state: Shared) -> Result<(), String> {
    stream.set_nodelay(true).ok();
    let line = read_handshake(&mut stream).await?;
    let mut parts = line.split_whitespace();
    let verb = parts.next().unwrap_or("").to_string();
    let host_id = parts.next().unwrap_or("").to_string();
    if host_id.len() != 64
        || !host_id
            .chars()
            .all(|c| c.is_ascii_hexdigit() && !c.is_ascii_uppercase())
    {
        stream.write_all(b"ERR bad-host-id\n").await.ok();
        return Err(format!("bad host id from {peer}"));
    }
    match verb.as_str() {
        "HOST" => handle_host(host_id, stream, state).await,
        "JOIN" => handle_join(host_id, stream, state).await,
        other => {
            stream.write_all(b"ERR unknown-verb\n").await.ok();
            Err(format!("unknown verb {other} from {peer}"))
        }
    }
}

async fn handle_host(host_id: String, mut stream: TcpStream, state: Shared) -> Result<(), String> {
    // While this connection waits it is a promise: one joiner may be spliced
    // into it. The channel is how the joiner hands its socket across.
    let (tx, mut rx) = tokio::sync::mpsc::channel::<TcpStream>(1);
    {
        let mut st = state.lock().await;
        if st.hosts.len() >= MAX_HOSTS && !st.hosts.contains_key(&host_id) {
            stream.write_all(b"ERR relay-full\n").await.ok();
            return Err("relay full".into());
        }
        let entry = st.hosts.entry(host_id.clone()).or_insert_with(|| HostEntry {
            listeners: std::collections::VecDeque::new(),
            active_sessions: 0,
            joins: Vec::new(),
        });
        if entry.listeners.len() >= MAX_LISTENERS_PER_HOST {
            stream.write_all(b"ERR too-many-listeners\n").await.ok();
            return Err("too many listeners".into());
        }
        entry.listeners.push_back(tx);
    }

    // Wait to be paired. An idle listener that the host drops, or that outlives
    // the idle budget, is simply forgotten.
    let mut detect = [0u8; 1];
    let outcome = tokio::time::timeout(IDLE_LISTENER_TIMEOUT, async {
        tokio::select! {
            got = rx.recv() => got.map(|s| Some(s)),
            closed = stream.read(&mut detect) => match closed {
                Ok(0) | Err(_) => Some(None),
                // A byte arriving on an idle listener is a protocol violation,
                // but it cannot corrupt anything: the tunnel is not open yet.
                Ok(_) => Some(None),
            },
        }
    })
    .await;

    let joiner_stream = match outcome {
        Ok(Some(Some(s))) => s,
        _ => {
            // Timed out, dropped, or violated: sweep dead senders while here.
            let mut st = state.lock().await;
            if let Some(entry) = st.hosts.get_mut(&host_id) {
                entry.listeners.retain(|s| !s.is_closed());
                if entry.listeners.is_empty() && entry.active_sessions == 0 {
                    st.hosts.remove(&host_id);
                }
            }
            return Ok(());
        }
    };

    splice(host_id, stream, joiner_stream, state).await
}

async fn handle_join(host_id: String, mut stream: TcpStream, state: Shared) -> Result<(), String> {
    {
        let mut st = state.lock().await;
        if st.hosts.len() >= MAX_HOSTS && !st.hosts.contains_key(&host_id) {
            stream.write_all(b"ERR relay-full\n").await.ok();
            return Err("relay full".into());
        }
        let entry = st.hosts.entry(host_id.clone()).or_insert_with(|| HostEntry {
            listeners: std::collections::VecDeque::new(),
            active_sessions: 0,
            joins: Vec::new(),
        });
        let now = Instant::now();
        entry.joins.retain(|t| now.duration_since(*t) < JOIN_RATE_WINDOW);
        if entry.joins.len() >= JOIN_RATE_MAX {
            stream.write_all(b"ERR join-rate\n").await.ok();
            return Err("join rate limited".into());
        }
        if entry.active_sessions >= MAX_ACTIVE_SESSIONS_PER_HOST {
            stream.write_all(b"ERR busy\n").await.ok();
            return Err("host busy".into());
        }
        entry.joins.push(now);
    }

    // Wait for a listener promise; the host pool refills asynchronously.
    let deadline = Instant::now() + JOIN_WAIT_TIMEOUT;
    let listener_tx: ListenerTx = loop {
        let found = {
            let mut st = state.lock().await;
            st.hosts.get_mut(&host_id).and_then(|e| {
                while let Some(front) = e.listeners.front() {
                    if front.is_closed() {
                        e.listeners.pop_front();
                    } else {
                        break;
                    }
                }
                e.listeners.pop_front()
            })
        };
        match found {
            Some(tx) => break tx,
            None => {
                if Instant::now() > deadline {
                    stream.write_all(b"ERR no-host\n").await.ok();
                    return Err("no host listening".into());
                }
                tokio::time::sleep(Duration::from_millis(120)).await;
            }
        }
    };

    // Hand our socket to the host task; it owns the splice from here. The
    // account moves with it: the host task counts the session down when the
    // tunnel closes.
    {
        let mut st = state.lock().await;
        if let Some(entry) = st.hosts.get_mut(&host_id) {
            entry.active_sessions += 1;
        }
    }
    if listener_tx.send(stream).await.is_err() {
        let mut st = state.lock().await;
        if let Some(entry) = st.hosts.get_mut(&host_id) {
            entry.active_sessions = entry.active_sessions.saturating_sub(1);
        }
        return Err("stale listener".into());
    }
    // This task's work is done; the socket it carried lives on in the splice.
    Ok(())
}

/// The one thing the relay ever does with paired connections: move bytes in
/// both directions until either side closes, then count the session down.
async fn splice(
    host_id: String,
    mut host_stream: TcpStream,
    mut join_stream: TcpStream,
    state: Shared,
) -> Result<(), String> {
    host_stream
        .write_all(b"PAIRED\n")
        .await
        .map_err(|e| e.to_string())?;
    join_stream
        .write_all(b"PAIRED\n")
        .await
        .map_err(|e| e.to_string())?;
    let copy = tokio::io::copy_bidirectional(&mut host_stream, &mut join_stream).await;
    let mut st = state.lock().await;
    if let Some(entry) = st.hosts.get_mut(&host_id) {
        entry.active_sessions = entry.active_sessions.saturating_sub(1);
    }
    copy.map(|_| ()).map_err(|e| e.to_string())
}
