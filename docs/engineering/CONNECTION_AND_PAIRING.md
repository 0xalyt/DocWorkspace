# DocWorkspace — Connection and Pairing

The product promise is **pair once, stay trusted, reconnect automatically**. That
requires keeping two things separate in code and in copy: the stored trust
relationship and the live network session. See
`docs/design/INFORMATION_ARCHITECTURE.md` §3 for the state vocabulary.

## What exists today (verified)

**Windows host**

- A stable host identity (id, name, certificate fingerprint) is generated once and
  persisted; the signing key is sealed with Windows protection
  (`sealed: true` in `host_info`) rather than regenerated per launch.
- The local HTTPS service starts with the app on a stable port and reports its
  real address (`https://<lan-ip>:<port>`); the rail foot and Settings show it.
- Pairing issues a single-use code valid for five minutes. The QR payload carries
  the primary host address plus every interface the PC reports, the code, host
  name and certificate fingerprint. Addresses remain routes only; the phone pins
  identity rather than trusting a name.
- `/v1/pair` redeems the code once; the device is registered with a hashed token.
- Revocation marks the device revoked and the credential is refused from the next
  request on, including after a host restart (exercised in `_e2e_host.py`).
- TLS 1.3 with the pinned certificate; clients that do not present a valid token
  get `401`, revoked ones get `DEVICE_REVOKED`.

**Android client (contract tested; emulator-verified within the development network)**

- Pairing, trusted-host storage and client-side representation of the states above
  are implemented and covered by unit tests against captured host payloads.
- Pairing parses the QR's route list strictly, tries the first pinned route that
  answers, orders private-overlay candidates immediately after the primary route,
  and stops fallback on certificate, access or protocol answers.
- Emulator reconnection, discovery, revocation and editing journeys have been
  exercised against isolated hosts on the development network. Physical-phone,
  real-mobile-data and cross-network behavior remain unverified and are not
  claimed here.

## Discovery, permission and background state

- **Automatic local discovery is implemented as a recovery path.** The host
  advertises `_docworkspace._tcp.local.` with public host identity metadata;
  Android browses only after saved routes fail, requires the already-paired
  host id and fingerprint, then still performs the pinned TLS + authenticated
  probe before using the address. Physical-device multicast behavior remains
  to be verified separately.
- **Android 17 local-network permission.** `targetSdkVersion` is 34, so no
  `ACCESS_LOCAL_NETWORK` runtime permission is required or requested. If the
  target is raised to 37+, discovery must be revisited: either request the runtime
  permission with an explanation at the moment discovery starts, or use a
  system-mediated picker. Adding the permission to a 34 target would be wrong.
- **Host background/tray mode exists.** Closing the window hides it while the
  host continues; explicit Quit stops the workspace. OS-level behaviour still
  needs Windows verification whenever the app changes.
- **Android background sync.** WorkManager handles durable queued work; there is
  no pretend permanent socket, and the UI must not promise an exact sync time.

## Reconnection design (to implement, in this order)

1. On launch: load trust → try the last successful address → if unreachable,
   discover the advertised service → verify the advertised identity against the
   stored fingerprint → authenticate the stored device credential → reconcile
   pending operations → only then show `Connected`.
2. Never auto-trust an unknown host, even with a familiar name or a copied
   fingerprint from another network. Identity mismatch is a blocking, explained
   error, not a retry.
3. On network change: re-resolve, reconnect with capped backoff, keep local work
   untouched.
4. On host restart / PC wake: keep the pairing, re-advertise, accept the known
   device.
5. On Forget: delete the credential and the pin, stop reconnecting, require a new
   QR pairing. On Revoke (host side): the client shows `Revoked` and stops.

## Security invariants

- Discovery is not authentication. A host is trusted only after the pinned
  fingerprint and the device credential both check out.
- No cleartext fallback, no "ignore certificate" switch, no tokens in logs or
  plain files.
- The host binds to private networks only; firewall exposure is not widened
  silently.
