# Remote access — how the phone reaches the PC from other networks

Status: **LAN + address learning, local discovery, network-change reprobing and parallel read-only route failover are runtime-verified. Multi-route pairing is implemented. Background route fallback is implemented; worker internals remain untested. Anywhere access is not claimed.**
This note states what is built, what is not built, and what must be true
before anyone may say the phone reaches the PC from anywhere.

## Principle

Identity is separate from address.

- The PC has one identity: a host id and a self-signed certificate. The
  phone pins the SHA-256 fingerprint of that certificate at pairing.
- An address is only a route to that identity. Any route that presents the
  pinned certificate is the same PC. Any route that presents a different
  certificate is refused, on every route, with no fallback.

That separation is what makes a route list safe: trying the next address
can never silently trust a different machine.

## What is built now

1. **The PC reports all its addresses.** `GET /v1/health` returns `urls`:
   the LAN address first, then every other IPv4 interface, including any
   private overlay address (for example a mesh-VPN interface). The same
   list is shown in the Windows app under Devices → Connection details.
2. **The phone stores an ordered route list** (Room `hosts.routes`,
   migration 5→6). The pairing QR now carries every interface the PC reports,
   and Android races read-only health probes across those routes while requiring
   the same pinned certificate, so a dead lead route does not delay a fast
   private-network answer. Private-overlay candidates are ordered immediately
   after the PC's primary route as a preference, not a correctness rule.
   Pairing also saves the routes from the first health reply.
   The user can type a new address in Settings; it becomes the first route and
   the old routes stay behind it.
3. **Per-request fallback for one-shot calls.** Browse (roots, tree),
   download, entry changes (copy, rename, move, delete) and the refresh
   of one document try the saved routes in order. The route that answers
   is remembered and tried first next time, and is promoted to the saved
   primary address.
4. **Route learning.** A successful health probe merges the PC's reported
   `urls` into the stored list, so a new overlay address is learned
   without re-pairing.
5. **Honest failure.** A failure that proves an endpoint was reached — wrong
   certificate, refused certificate, HTTP refusal from the host itself — is
   preserved and reported when no route succeeds. It does not cancel another
   route that completes the pinned authenticated probe, because a stale
   address can later belong to an unrelated endpoint. Operation fallback
   remains ordered and single-shot; only read-only probes race.
6. **Bulk passes use one client.** Sync and share-keep passes take one
   client for the route that last answered. This keeps the outbox rules
   intact: a push that was never sent stays `QUEUED` (not ambiguous), and
   an ambiguous push is settled by querying the PC, never by guessing.
7. **Background sync chooses a route before the pass.** The worker races
   read-only probes across the saved routes instead of blindly using the stale
   primary or waiting behind it. The pass itself still uses one client,
   preserving the outcome semantics above.
8. **Network changes reprobe immediately.** Android listens for network
   transitions, checks the pinned host with an authenticated request, and
   queues sync rather than waiting for the next periodic pass.
9. **Local discovery is a recovery mechanism, never authentication.** The
   PC advertises `_docworkspace._tcp.local.` with its public host id and
   certificate fingerprint. Android uses a discovered address only when it
   matches the already-paired identity, then still verifies the pinned TLS
   certificate and device credential before connecting.
10. **Connection status is more honest.** Android distinguishes connected,
    checking, unreachable, access refused and certificate refused, and says
    whether the active route is local, private-overlay or custom.

## Deployment: the supported way to be away from home

Install a private overlay on both devices (Option B in
`REMOTE_ACCESS_RESEARCH.md`, for example Tailscale or plain WireGuard).
Pair the phone with the PC's overlay name or address — or type it later
in Settings. Nothing in DocWorkspace changes: same port, same pinning,
same protocol.

Requirements and limits, stated plainly:

- The overlay must be installed and signed in on both devices. DocWorkspace
  does not install it, manage accounts for it, or keep it awake.
- The PC must be on and the DocWorkspace host running, bound to all
  interfaces as today. Sleep still breaks the connection.
- A wrong or expired fingerprint is still a hard refusal. Pairing again
  is the only cure, and it needs a fresh code from the PC screen.
- Port forwarding (Option C) also works with a typed address, but it
  exposes a listener to the internet. It is supported, never the default,
  and never suggested in the UI as the easy path.

## Security notes

- Every route is TLS with certificate pinning. Plain HTTP is refused at
  parse time on the phone, so a route can never downgrade.
- The relay (option D in the research) is **built** under exactly the
  constraints this file set for it: the tunnel carries end-to-end TLS, the
  relay authenticates neither side, stores no document bytes, and the host
  can refuse the relay simply by not configuring one. A TLS-terminating
  relay would break pinning and is rejected by design. The full treatment
  of what it can and cannot do is in `docs/security/THREAT_MODEL.md` §4.
- Route lists contain addresses only. They carry no credentials, and the
  bearer token is sent only over the pinned connection.

## The relay route (built)

Option D from the research is now being built under the constraints this file
set: frames are end-to-end encrypted between phone and PC, the relay
authenticates neither side, stores no document bytes, and the host can refuse
the relay with a setting.

**Why a relay and not hole-punching first.** ICE/STUN-style NAT traversal
still needs a TURN relay for symmetric NATs and carrier-grade NAT — the exact
cases a phone on mobile data most often hits. A relay-only first iteration
therefore is not a shortcut past the hard case; it covers every case, at the
price of bandwidth on the relay host. Direct peer-to-peer can later be added
as a faster preferred route without changing anything the phone or PC already
does, because identity is pinned end-to-end on every route.

**Why the relay cannot read anything.** The tunnel is byte-level, not
TLS-terminating. The phone performs the same pinned TLS handshake with the PC
through the tunnel as it does on the LAN — same certificate, same device
credential, same protocol. The relay sees ciphertext, timing and volume. A
TLS-terminating relay remains rejected by design.

**The protocol** (`apps/relay`): plain TCP, one ASCII line, then raw bytes.
The host keeps a small pool of idle `HOST <host-id>` listener connections;
a phone sends `JOIN <host-id>` and the relay splices the two sockets
byte-for-byte. The host id is a 256-bit capability. Abuse resistance is
structural: per-host listener and session caps, join rate limits, idle
timeouts. There is no accounting of content because content is unreadable.

**What a relay deployment means.** One small static binary, one TCP port,
no database, no accounts, no keys of its own. It can run on any cheap VPS or
a home server. Bandwidth is the only real cost: every remote byte crosses it
twice. Failure behaviour is honest: the phone treats a dead relay exactly
like any dead route and says so, never falling back to anything unpinned.

## What is not built or not verified

- No test has run with the phone and PC on different networks. The route
  logic is unit-tested (`HostAddressTest`, `PairingPayloadTest`) and the
  protocol workflow is verified on one machine; cross-network behaviour is
  unproven. Multi-route QR payload generation/parsing and route ordering are
  tested, but camera scanning of the expanded QR is not separately claimed.
- Wake-on-LAN is not built. The connection indicator covers the states in
  item 10, not every possible host/firewall failure as a separate state.
- Android mDNS discovery is emulator-verified on this development network,
  but emulator multicast is not a physical-phone guarantee; real-device
  discovery remains to be proven.
- Listing addresses is not connectivity. Until acceptance tests 1–7 in
  `REMOTE_ACCESS_RESEARCH.md` pass on real devices on two networks, no
  screen, doc or release note may claim anywhere access.
