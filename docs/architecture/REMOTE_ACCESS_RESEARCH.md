# Remote access research — how the phone should reach the PC from anywhere

Problem statement: the phone holds one address, `https://<ip>:47821`. That works only where the IP does.
Away from the hotspot / LAN, the app has no route, and the product's headline promise fails.

Sources consulted for this note: IETF RFC 8446 (TLS 1.3), RFC 8489 (STUN), RFC 8656 (TURN), RFC 8445
(ICE), RFC 9000 (QUIC), RFC 9308 (applicability of QUIC), NIST SP 800-52r2 (TLS guidance), WireGuard
whitepaper, Tailscale's NAT-traversal documentation, and the Android `NsdManager`/`ConnectivityManager`
reference docs. Numbers below are engineering estimates for this codebase, not vendor claims.

## 1. What is actually wrong (confirmed on device)

- The host listens on a private LAN address and nowhere else.
- The phone stores that address at pairing and has (until 2026-12-08) no way to change it.
- No discovery service exists beyond typing/pairing the address, and no relay, so nothing survives a
  network change.
- The phone's own hotspot (`ap0`, 192.168.71.0/24) is why it "worked" while the PC was tethered to it.

## 2. Options

| Option | Reach | Setup cost | Ops cost | Privacy | Latency | Complexity | Verdict |
| --- | --- | --- | --- | --- | --- | --- | --- |
| **A. LAN only** (today) | same subnet | none | none | best | best | none | keep as the fast path |
| **B. User-installed mesh VPN** (Tailscale, plain WireGuard) | anywhere, both devices logged into the mesh | one install per device, one account | none for us | good (relay sees metadata, not content; DERP relays can't read WireGuard) | good; direct when it can, relayed otherwise | **low** — just an address | **do this first** |
| **C. User port forward + DDNS** | anywhere with a public IP | router config, DNS name | none | medium — a public listener | best | medium | supported, never the default |
| **D. Our own relay (WSS)** | anywhere | a small always-on server | hosting + bandwidth | good if frames are end-to-end encrypted | +1 hop | high (identity, presence, quotas) | phase 2 |
| **E. Managed relay (vendor)** | anywhere | account + SDK | per-GB | depends on vendor; must be E2E | +1 hop | medium | only if D is rejected |
| **F. ICE/STUN + hole punching (QUIC)** | many home NATs | signalling (needs D or E anyway) | relay only as fallback | good | best when direct | **very high** | later, behind D |

### Why B first
It requires **no server from us**, no port forwarding, no new protocol, and it preserves the existing
TLS + pinning path exactly. The PC gets a stable name (`garv-pc.tailnet.ts.net`); the phone reaches
`:47821` on it. The work is product work, not networking work: an editable address (done), a "how are
you connected" indicator, and onboarding that explains the two modes in one sentence each.

Caveats to state in the UI: the user must install and stay logged into the VPN; sleep still breaks the
connection; some corporate networks block it.

### Why D is the real long-term answer
Most users will not install a VPN. A relay that the PC dials **outbound** (so no inbound port, no
router change) and the phone dials into gives universal reach. Design constraints:

1. **Content stays end-to-end encrypted.** The relay forwards frames; the phone's pinning and the host's
   certificate must authenticate the *PC*, not the relay. Practically: keep TLS between phone and host
   inside the tunnel, or terminate TLS only at the host.
2. **No document storage at the relay.** Presence and routing only; no queues of file bytes.
3. **Capacity is bounded** by the host, not the relay: the 64 MiB transfer cap and per-op rate limits
   apply before anything is tunnelled.
4. **Kill switch for the vendor.** If we ever use a managed relay, the host must be able to refuse to
   connect through it (a setting), and the protocol must not require it.
5. **Cost model:** relay bandwidth is the only recurring cost; idle presence should be a few KB/s.

### Why F is later
ICE buys latency and bypasses relays, but it requires a signalling channel — which is D — plus STUN/TURN
infrastructure, plus a transport (QUIC) the Android client would have to add alongside OkHttp. It is the
right third act, not the first.

## 3. What each option means for the existing protocol

| Option | Protocol change | Client change |
| --- | --- | --- |
| A | none | none |
| B | **none** | address editing (done); route indicator; retry across addresses |
| C | none | TLS must tolerate a non-LAN SAN (already has SANs; add the DDNS name at setup) |
| D | a WSS transport carrying the same HTTP requests, plus a ticket endpoint | a second `HostApi` transport behind the same interface |
| F | QUIC + ICE | new transport, new failure modes |

The architectural bet: **keep the application protocol unchanged** and swap the route underneath. That
is only possible because identity (host id + pin) is separate from address — which is now true.

## 4. Required behaviours (not yet built)

- **Route set, not a single address.** Host stores an ordered list: LAN, mesh name, forwarded address,
  relay endpoint. Try in order, remember which worked, prefer it next time.
- **Network-change reaction.** Listen to `ConnectivityManager.NetworkCallback`; on change, re-probe
  immediately instead of waiting for the next scheduled sync.
- **Honest status.** `Connected over LAN`, `Connected over Tailscale`, `Connected through relay`,
  `PC not running`, `No route`, `Certificate refused`. Six states, not two.
- **Backoff.** Exponential with jitter, capped; never a hot loop on mobile data.
- **Sleep handling.** If the PC is asleep nothing answers; offer Wake-on-LAN only where the phone is on
  the same LAN (it cannot work over mobile data), and say so plainly. Host-side: keep the listener alive
  with the Tauri app in the tray; register for wake so the listener rebinds.

## 5. Acceptance tests for "anywhere"

1. Phone on mobile data, PC on home Wi-Fi, via mesh name: open, edit, save; file hash on disk matches.
2. Same, via forwarded port: identical result.
3. Relay path (phase 2): identical bytes; relay logs contain no filenames or contents.
4. Phone moves Wi-Fi → mobile data mid-edit: draft survives, save succeeds after reconnect, no duplicate
   op (same `op_id`).
5. PC reboots during transfer: phone retries, gets `COMMITTED` or a clean rejection — never a corrupt file.
6. Revoked device: immediate `401`, phone shows "access revoked" and stops retrying.
7. Wrong certificate on the configured address: connection refused, no fallback, clear message.

## 6. Recommendation

Ship **B** now (address editing is in; add route preference, honest status, network-change reaction,
onboarding), then design **D** with end-to-end encryption and a hard "no content at the relay" rule.
Keep **C** as a documented option for advanced users. Treat **F** as a later optimisation, not a plan.
