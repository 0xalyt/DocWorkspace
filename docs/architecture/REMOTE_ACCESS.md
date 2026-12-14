# Remote access — how the phone reaches the PC from other networks

Status: **LAN + address learning works. Anywhere access is not claimed.**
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
   migration 5→6). Pairing saves the routes from the first health reply.
   The user can also type a new address in Settings; it becomes the first
   route and the old routes stay behind it.
3. **Per-request fallback for one-shot calls.** Browse (roots, tree),
   download, entry changes (copy, rename, move, delete) and the refresh
   of one document try the saved routes in order. The route that answers
   is remembered and tried first next time, and is promoted to the saved
   primary address.
4. **Route learning.** A successful health probe merges the PC's reported
   `urls` into the stored list, so a new overlay address is learned
   without re-pairing.
5. **Honest stopping.** A failure that proves the PC was reached — wrong
   certificate, refused certificate, HTTP refusal from the host itself —
   stops fallback at once and is reported as itself. Only
   "this address did not answer" moves to the next route.
6. **Bulk passes use one client.** Sync and share-keep passes take one
   client for the route that last answered. This keeps the outbox rules
   intact: a push that was never sent stays `QUEUED` (not ambiguous), and
   an ambiguous push is settled by querying the PC, never by guessing.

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
- The relay option D in the research is **not built**. If it is built, it
  must satisfy: frames are end-to-end encrypted between phone and PC;
  the relay authenticates neither side and stores no document bytes; the
  host can refuse the relay with a setting. A TLS-terminating relay would
  break pinning and is rejected by design.
- Route lists contain addresses only. They carry no credentials, and the
  bearer token is sent only over the pinned connection.

## What is not built or not verified

- No test has run with the phone and PC on different networks. The route
  logic is unit-tested (`HostAddressTest`) and the protocol workflow is
  verified on one machine; cross-network behaviour is unproven.
- The background worker uses the first saved route. If that route is dead
  and a later one works, periodic sync waits until a foreground call
  promotes the working route. This is known and acceptable for now.
- No network-change reaction (`ConnectivityManager` callback), no
  Wake-on-LAN, and no six-state connection indicator yet. The status text
  today distinguishes connected / checking / offline only.
- Listing addresses is not connectivity. Until acceptance tests 1–7 in
  `REMOTE_ACCESS_RESEARCH.md` pass on real devices on two networks, no
  screen, doc or release note may claim anywhere access.
