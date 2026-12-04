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
  the host address, code, host name and certificate fingerprint, so the phone can
  pin identity rather than trusting a name.
- `/v1/pair` redeems the code once; the device is registered with a hashed token.
- Revocation marks the device revoked and the credential is refused from the next
  request on, including after a host restart (exercised in `_e2e_host.py`).
- TLS 1.3 with the pinned certificate; clients that do not present a valid token
  get `401`, revoked ones get `DEVICE_REVOKED`.

**Android client (contract tested, runtime blocked)**

- Pairing, trusted-host storage and client-side representation of the states above
  are implemented and covered by unit tests against captured host payloads.
- No device or emulator exists on this machine, so no reconnection, discovery or
  revocation journey has been executed on Android. Nothing in this area is claimed
  as working end-to-end.

## What is not implemented yet

- **Automatic local discovery (DNS-SD / `NsdManager`).** The host does not
  advertise a service yet and Android does not browse. Today the phone uses the
  address from pairing; after a Wi-Fi change or a DHCP lease change, reconnection
  depends on the stored address still being valid. This is the largest gap
  between the current build and the "pair once" promise.
- **Android 17 local-network permission.** `targetSdkVersion` is 34, so no
  `ACCESS_LOCAL_NETWORK` runtime permission is required or requested. If the
  target is raised to 37+, discovery must be revisited: either request the runtime
  permission with an explanation at the moment discovery starts, or use a
  system-mediated picker. Adding the permission to a 34 target would be wrong.
- **Host background/tray mode.** Closing the window stops the host, so the phone
  sees "PC unavailable" rather than reconnecting. Pairing survives, but the PC is
  only reachable while the app is open.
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
