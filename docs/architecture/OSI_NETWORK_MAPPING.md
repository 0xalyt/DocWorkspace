# OSI mapping — the real path from phone to PC, layer by layer

OSI is used here as a **diagnostic taxonomy**. The implementation is TCP/IP: HTTP/1.1 over TLS over TCP
over IP. There is no session or presentation layer in the stack; TLS and the JSON codec play those roles.

## The path today

```
Android app (Kotlin)                     Windows host (Rust/axum)
────────────────────                     ────────────────────────
Compose UI                               index + ops (filesystem)
  ↓ intent                                  ↑
Repository / SyncEngine                  routes (/v1/*)
  ↓ JSON body                                ↑
HostApi (OkHttp + PinnedTrustManager)    axum handler
  ↓ TLS record                               ↑
TLS 1.3 (X25519MLKEM768 + …)  ◄────────► TLS 1.3 (rustls, SAN cert)
  ↓ TCP                                      ↑
TCP (ephemeral port)          ◄────────► TCP :47821–47840
  ↓ IP                                       ↑
IP (Wi-Fi / hotspot / mobile) ◄────────► IP (LAN address)
  ↓                                          ↑
Wi-Fi / cellular radio        ◄────────► Ethernet / Wi-Fi NIC
```

## Layer table

| Layer | What we use | Failure mode | What the user should be told | Diagnostic |
| --- | --- | --- | --- | --- |
| **1 Physical / link** | Wi-Fi, USB tethering, cellular | radio off, hotspot dropped, cable pulled | "This phone is offline." | `ConnectivityManager` state |
| **2 Data link** | ARP on the LAN; none for cellular | wrong subnet, AP isolation (guest Wi-Fi blocks client-to-client) | "This Wi-Fi does not allow devices to reach each other." | ping/ARP fail while internet works |
| **3 Network** | IPv4 (LAN), provider NAT for mobile | PC has a private address the phone cannot route to; double NAT; CGNAT | "The PC is on a network your phone cannot reach. Use a private network or a relay." | route lookup, `UnknownHostException`, timeout vs refused |
| **4 Transport** | TCP | nothing listening (host not running), firewall drop, port changed (47821–47840) | "The PC is reachable but the app is not running." vs "Nothing answers on that port." | `ECONNREFUSED` vs `ETIMEDOUT` |
| **5 Session** | *(none — HTTP is stateless; TLS session tickets)* | stale token after revocation | "This phone's access was revoked. Pair again." | `401` / `403` with code |
| **6 Presentation** | TLS 1.3 record layer; JSON; base64 for bin | certificate mismatch, handshake failure, ALPN mismatch, PQ negotiation | "The PC answered with a different certificate. Refused." | pin compare, handshake error string |
| **7 Application** | `/v1/*` semantics: ops, revisions, conflicts | revision mismatch, size cap, path rules | specific codes, never "something went wrong" | `error` + `detail` fields |

## Where the product currently misdiagnoses

`HostFailure` (Android, 227 lines) already separates several causes, but the UI collapses most of them
into "Not reachable". The three most useful distinctions to surface:

1. **No route to the host** (layer 3) — the PC is fine, the network is not. Action: change address /
   enable the mesh VPN.
2. **Nothing listening** (layer 4) — the address is right, the host process is not running. Action:
   start DocWorkspace on the PC.
3. **Certificate refused** (layer 6) — something answered, but not your PC. Action: none; this is a
   protective failure, and must never be dismissible.

## What "remote access" adds to the picture

| Mode | Layers it changes | Consequence |
| --- | --- | --- |
| LAN (today) | 1–3 unchanged | works only on the same subnet |
| Mesh VPN (Tailscale) | 3 — a virtual interface with routable addresses, authenticated by device keys | same TCP/TLS path, different route; our pinning still applies |
| Forwarded port | 3 — public IP + NAT rule | exposes a TLS listener to the internet; needs rate limits and revocation discipline |
| Relay (WSS) | 5–7 — the transport becomes an outbound connection from the PC and a WebSocket from the phone | our HTTP semantics ride inside a tunnel; TLS must be end-to-end, relay must not be able to read payloads |
| STUN/ICE (future P2P) | 3–4 — hole punching, then QUIC or TCP | best latency, most complexity; ICE needs a signalling channel (a relay) anyway |

## Rules that follow from the mapping

- **Never diagnose at the wrong layer.** A timeout is not an authentication failure, and a refusal is
  not a misconfigured address.
- **Keep pinning at layer 6 regardless of route.** A mesh VPN is convenient, not a substitute for
  identity.
- **A relay is a layer-5 convenience, not a trust anchor.** If the relay can terminate TLS, it can read
  documents; it must forward encrypted frames instead.
- **Port range is not a protocol detail.** The host may listen on 47821–47840; the phone's address is
  therefore `host:port`, not `host`, which is why the editable address accepts a port.

## Diagnostics we should add (from this mapping)

1. Per-layer status in Settings: radio state, route to host, TCP reachability, TLS handshake + negotiated
   group, authenticated host id, protocol version.
2. A "why can't I connect" panel that runs the four probes and reports the first failing layer.
3. Host-side connection log: source (LAN/mesh/relay), handshake result, device id, request counts, no
   paths or contents.
