# DocWorkspace — Threat Model

Status: Phase 7, 2026-12-01. This describes the system as it is built, not an
aspiration. Findings and their fixes are in `docs/security/SECURITY_AUDIT.md`.

## 1. What DocWorkspace is

A two-device, local-first document workspace:

- **Windows host** (Tauri/Rust) owns the documents. The user approves individual
  folders or files ("approved shares") and the host indexes them.
- **Android app** (Kotlin/Compose) pairs with one host over the LAN, browses the
  approved shares, edits text-like files, and keeps local/offline copies.
- **No cloud service.** There is no account server, relay, telemetry endpoint or
  document upload. The only network path is phone → PC.

The security goal follows from that shape: a document never leaves the PC except
to a paired phone that the PC's user authorised, and a paired phone can only
touch the shares granted to it.

## 2. Assets

| Asset | Where it lives | Why it matters |
| --- | --- | --- |
| Document bytes | User's folders on the PC; Android app-private cache/offline copies | The content the product exists to protect |
| Version history and conflict copies | `%APPDATA%\DocWorkspace\backups`, conflict copies beside the document | Previous content can be as sensitive as current content |
| Device bearer token | Android Keystore-backed preferences; SHA-256 hash in the host DB | Whoever holds it acts as the paired device |
| Host private key and certificate | `host_identity.json`, private key sealed with Windows DPAPI | Identity of the PC; a substitute key enables impersonation |
| Pairing code and session | Host DB + QR/manual display on Windows | Short-lived authorisation to become a device |
| Device identity and name | Host DB; Android secure preferences | Access-control subject and audit label |
| File metadata (names, paths, sizes, revisions, hashes) | Host DB; Android Room DB | Reveals document existence and structure |
| Activity/ops ledger | Host DB | Audit of who wrote what and the recovery proof |
| Host name, host id, certificate fingerprint, port | Host identity + `/v1/health` | Identity and network location, not document content |
| Android drafts/journals/outbox | Android app-private files and Room DB | Unsaved user content |

## 3. Trust boundaries

```
 [ Android app ] --(1) LAN, HTTPS + pinned cert + bearer token--> [ Windows host ]
        |                                                                |
   app sandbox                                                   user's Windows account
        |                                                                |
  app-private files                                         approved shares + %APPDATA%
                                                                         |
                                                              (2) filesystem boundary
```

1. **Network boundary.** The host listens on all interfaces at a port in
   47821–47840. The LAN is not trusted: any device on it can open a TCP
   connection and attempt pairing. TLS protects confidentiality and integrity in
   transit; the certificate pin establishes the host's identity; the bearer
   token establishes the device's identity. The host does not authenticate the
   network or the router.
2. **Filesystem boundary.** Every request resolves an approved root and a
   relative path. The host canonicalises and enforces containment before reading
   or writing. The Windows user account is the outer boundary; DocWorkspace does
   not protect documents from that user or from administrators.
3. **Device boundary.** The Android app sandbox protects its cached copies from
   other apps on a healthy device. A rooted device, a compromised OS, or an
   attacker with the unlocked phone is outside what the app can defend.

## 4. Actors

| Actor | Capability assumed |
| --- | --- |
| LAN attacker (unpaired) | Can reach the port, send arbitrary HTTP/TLS, replay traffic, flood requests, spoof ARP/DNS, attempt to pair |
| Malicious or compromised paired device | Holds a valid token; may guess resource ids and op ids, replay requests, send malformed or oversized payloads |
| Thief with a locked phone | Has the device and app-private storage, but not the Keystore key material |
| Thief with an unlocked phone | Has the app and its cached documents; equivalent to the paired-device actor plus local UI access |
| Other local Windows user | Can read files their NTFS permissions allow; may read `%APPDATA%` if ACLs permit |
| Malicious document | Content crafted to exploit an editor/viewer; DocWorkspace treats documents as data, not code |
| Supply-chain attacker | A compromised crate, Gradle dependency or build tool |

The **PC's own user is trusted**. They choose shares, see pairing codes and can
revoke devices. DocWorkspace is not a multi-user server and does not defend one
Windows account from another beyond normal NTFS permissions.

## 5. Data flows

### Pairing

1. Windows creates a six-digit code and a session expiring after five minutes.
2. The code, host address and certificate fingerprint are shown as a QR and as
   text. The QR contains no token and no document data.
3. Android opens TLS to the address, verifies the leaf certificate against the
   fingerprint, calls `/v1/health` for the protocol version, then posts the code,
   its device id and a display name to `/v1/pair`.
4. The host checks the code, marks the session used, creates a 256-bit random
   token, stores only its SHA-256 hash, and returns the token once.
5. Android stores the token in Keystore-backed encrypted preferences.

The code is a bearer secret for five minutes. Anyone who sees the QR can pair
during that window; after a successful pair the session is single-use, but
another live code must be generated for another device.

### Normal request

`GET /v1/roots`, `/v1/tree`, `/v1/file/:id`, `/v1/file/:id/content`,
`POST /v1/ops`, `POST /v1/ops/query`, `GET /v1/conflicts` all require
`Authorization: Bearer <token>`. The host hashes the presented token and looks up
a non-revoked device. Resource access is then checked per root:

- the device must be paired and not revoked;
- the root must not be paused;
- a `resource_devices` row with `allowed = 0` denies that device;
- a write additionally requires the root to be `EDIT`, not `VIEW`.

The phone's UI filtering is convenience only; the host repeats every check.

### File read

The host resolves the root's canonical path plus the relative path, rejects
traversal and reparse escapes, and either returns a bounded whole document or a
bounded byte range. Whole responses remain capped at 64 MiB; ranged large
downloads first use `download-info` for streaming BLAKE3/SHA-256 proof, then
assemble fsynced 4 MiB chunks on the phone. The phone verifies end-to-end
SHA-256 before atomically promoting the copy.

### File write

The phone sends an op id, file id, base revision and base64 content. The host
checks device/root access and editability, rejects oversized bodies, checks the
declared hash, and records the intent. It re-hashes the file on disk, writes a
new version backup, writes and fsyncs a temp file, re-hashes it, then replaces
the target. The op ledger records `COMMITTED` or a terminal rejection so a lost
response can be queried without writing twice.

## 6. Threats and dispositions

Severity here means impact if exploited, before the Phase 7 fixes. The audit
records evidence and residual risk.

| ID | Threat | STRIDE | Disposition |
| --- | --- | --- | --- |
| T1 | Unpaired LAN attacker reads documents or metadata | Information disclosure | TLS + certificate pin + bearer token; unauthenticated data routes return 401. **Mitigated.** |
| T2 | Attacker impersonates the PC by presenting another certificate | Spoofing | Exact leaf SHA-256 pin in `PinnedTrustManager`; hostname matching is deliberately disabled because the name is not the identity. **Mitigated.** |
| T3 | Passive LAN observer reads document bytes or tokens | Information disclosure | TLS 1.2/1.3 on every route; no HTTP listener. **Mitigated.** |
| T4 | Paired device reads a share that was not granted to it, or a paused share | Elevation / disclosure | Host-side `device_can_access` on roots, tree, metadata, content, ops and conflicts. **Fixed in Phase 7** — three routes previously filtered only in the UI. |
| T5 | Paired device guesses another device's op id to read its result or replay its write | Spoofing / tampering | `ops::query_for_device` scopes queries; `apply` and `create` reject an op id owned by another device with `OP_ID_REUSED`. **Fixed in Phase 7.** |
| T6 | Paired device sends an enormous file read or body to exhaust host/phone memory | Denial of service | Whole bodies are capped at 64 MiB; large reads use bounded streamed ranges rather than host/phone memory. Storage exhaustion remains bounded by phone quota/free-disk checks. **Fixed for memory; storage residual documented.** |
| T7 | Brute-force the six-digit pairing code | Spoofing | Five-minute session, single use, eight failures per five minutes → 429. Global lock is a deliberate availability trade-off. **Mitigated, residual DoS.** |
| T8 | Stolen phone uses its token indefinitely | Elevation | Token is Keystore-wrapped; host revocation clears the stored hash immediately. No automatic expiry. **Accepted, documented.** |
| T9 | Malicious path traverses out of an approved share, including symlink/reparse points | Tampering / disclosure | Canonical root + relative-path validation, NUL rejection, symlink-aware read/write, final-component create-new. **Mitigated with a small TOCTOU residual.** |
| T10 | Local unprivileged process reads the host DB, identity or backups | Information disclosure | Files live under the user's `%APPDATA%` and inherit its ACLs; the private key is DPAPI-sealed. **Accepted, depends on Windows ACLs.** |
| T11 | Android backup or device transfer copies tokens/documents off the phone | Information disclosure | `allowBackup=false`, explicit backup/data-extraction exclusions, no cleartext traffic. **Hardened in Phase 7.** |
| T12 | Unpair leaves document copies or tokens on the phone | Information disclosure | `Repository.unpair()` clears token and all cache/offline/journal/copy/`.part` files; backup exclusions prevent resurrection. **Fixed in Phase 7.** |
| T13 | Host identity file is corrupt, so the app silently uses an invalid key or cannot start | Denial of service / spoofing | Corrupt identity is archived, a new key/cert is generated, and re-pairing is required. **Fixed in Phase 7.** |
| T14 | Host DB corruption prevents the app from starting | Denial of service | A genuinely corrupt DB is quarantined and a fresh index is created; documents are untouched, metadata must be reconfigured. **Fixed in Phase 7.** |
| T15 | LAN attacker floods `/v1/pair` to lock out legitimate pairing | Denial of service | Failure window is global, not per-source. **Accepted residual.** |
| T16 | A paired device replays a captured request | Tampering | TLS prevents passive capture; a stolen token can replay reads, and writes are idempotent by op id so a replay cannot duplicate a write. **Partially mitigated by design.** |
| T17 | Host address changes after DHCP renewal, so the phone cannot reconnect | Denial of service | The phone reports unreachable; there is no discovery or address update. Re-scan/re-pair. **Accepted limitation.** |
| T18 | Windows app is closed or the PC sleeps, so background sync cannot run | Denial of service | Host is a foreground Tauri process, not a service. WorkManager terms are best-effort. **Accepted limitation.** |
| T19 | A document exploits the Android viewer or Windows editor | Elevation | Files are handed to system viewers with a specific MIME type; DocWorkspace does not sandbox third-party viewers. **Out of scope / OS responsibility.** |
| T20 | Supply-chain compromise of a dependency | Tampering | Lockfiles and pinned versions; no runtime plugin loading. **Partially mitigated; no SBOM/signing yet.** |

## 7. Assumptions

- The PC's Windows account and its NTFS ACLs are the authority for local files.
  DocWorkspace does not elevate or bypass them.
- The PC is not compromised while serving. Malware with the user's rights can
  read the same documents and the DPAPI-sealed key.
- The Android device is not rooted and its Keystore is intact. A rooted device
  can extract app-private data; the pin and token still limit remote access, but
  cached documents are exposed.
- The LAN router does not forward the host port to the internet. Binding
  `0.0.0.0` is required for phones to reach the PC, so firewall/VPN configuration
  is part of the deployment, not the app.
- The user pairs only devices they control and revokes devices they lose.
- System time is roughly correct; certificate validity is not the identity check,
  but TLS still uses the platform trust configuration for the pin comparison.

## 8. Out of scope

- Multi-user accounts, roles, sharing between people, or a hosted relay.
- Protection from a compromised Windows account, administrator, or malware
  running as the user.
- Document DRM, watermarking, or preventing a legitimately paired user from
  copying content they can read.
- Network discovery, NAT traversal, or internet exposure hardening beyond the
  firewall/VPN guidance.
- Third-party viewers and editors that open a downloaded file.
- Physical attacks that extract Keystore keys or brute-force the device lock.

## 9. Residual risk statement

The highest-impact issues found in Phase 7 were authorisation gaps between two
paired devices and between the UI and the host. Those are fixed at the host
boundary and covered by the end-to-end protocol test. The remaining risks are
mostly availability and at-rest exposure that follow from the product's design:
a LAN listener, non-expiring device tokens, plaintext local metadata/caches, and
a foreground-only Windows host. They are listed with owners and triggers in the
audit's residual register, and in `docs/engineering/BACKGROUND_EXECUTION.md` and
`docs/engineering/RECOVERY_STRATEGY.md`.

## 10. Review triggers

Revisit this model when any of the following changes:

- a relay, cloud account, telemetry or remote access feature is added;
- the bind address, port range or TLS configuration changes;
- multiple users, roles or per-file sharing between people is introduced;
- the whole-response limit, ranged-download protocol or body limit changes;
- database encryption, token expiry or certificate rotation is added;
- Android backup, Keystore or `allowBackup` settings change;
- a new file type gets an in-app renderer rather than a system viewer.
