# Security threat model — remote control of a Windows filesystem

Scope: the PC host, the Android client, the pairing channel, the transport, and (future) a relay.
Method: STRIDE per trust boundary, with assets and residual risk stated plainly. This supersedes
`docs/security/THREAT_MODEL.md` for this pass and extends `docs/security/SECURITY_AND_PQC_PLAN.md`.

## 1. Assets, in order of what would hurt most

1. **File contents on the PC** — the only copy of the user's work.
2. **The ability to write/delete on the PC** — an attacker with this has ransomware.
3. **Device tokens** — impersonation of a paired phone.
4. **File names and folder structure** — metadata leaks the shape of a life.
5. **Revision snapshots** — history that can expose deleted material.
6. **Host identity key** — certificate forgery for future pairings.
7. **Activity/audit data** — who did what, when.

## 2. Trust boundaries

| # | Boundary | Crosses |
| --- | --- | --- |
| B1 | Phone app ↔ network | JSON over TLS |
| B2 | Network ↔ host listener | TLS handshake, token auth |
| B3 | Host process ↔ Windows filesystem | paths, ACLs, symlinks |
| B4 | Host process ↔ local DB and snapshot store | files under `%APPDATA%` |
| B5 | Host process ↔ user-installed mesh VPN | IP reachability only |
| B6 | *(future)* host ↔ relay ↔ phone | opaque frames |
| B7 | Phone app ↔ other Android apps | `FileProvider`/`ContentProvider` |

## 3. STRIDE per boundary

| Threat | Where | Current mitigation | Gap / action |
| --- | --- | --- | --- |
| **Spoofing** — a different PC answers | B1/B2 | certificate pinning by fingerprint; wrong pin refused (tested) | none; keep pinning regardless of route |
| Spoofing — a stolen phone token | B2 | token is random, only SHA-256 stored; per-device revocation | no device binding (token works from any device that has it) → consider binding to a device keypair |
| **Tampering** — altered bytes in transit | B1 | TLS 1.3; blake3 declared and verified by host; sha256 header | none |
| Tampering — altered op body | B2 | host recomputes hash, rejects mismatch | none |
| Tampering — a modified local DB | B4 | SQLite + WAL, corrupt DB quarantined | no integrity check on `files` rows; hashes are the guard at read time |
| **Repudiation** — "the phone did it" | B2 | `ops.device_id`, timestamps | no user-facing audit trail on the phone; add one |
| **Information disclosure** — relay reads documents | B6 | not built | **must be content-blind** (ADR A7) |
| Information disclosure — plaintext snapshots | B4 | OS file permissions only | **gap**: encrypt at rest before shipping any backup UI |
| Information disclosure — metadata over a relay | B6 | not built | pad/limit metadata; document what a relay can see |
| Information disclosure — other Android apps | B7 | cover: handoff uses `FileProvider` grants | verify grants are read-only and per-URI |
| **Denial of service** — op flooding | B2 | size caps; pairing lockout | **gap**: no per-device rate limit on ops → add 429 + retry-after |
| DoS — huge directory listing | B2 | none | **gap**: no pagination; a 100k-entry folder is one response |
| DoS — disk fill via snapshots | B4 | 20 revisions/file | 20 × large files still unbounded → add byte-based retention |
| **Elevation of privilege** — path traversal | B3 | `paths::validate_rel`, canonicalisation, symlink rejection (tested) | re-verify for new ops (move/restore) |
| EoP — symlink/junction escape | B3 | canonical check before write | junctions need explicit tests on Windows |
| EoP — reserved names / long paths | B3 | validation exists | add tests for `CON`, `NUL`, `..`, trailing dots |
| EoP — VIEW share bypass | B2 | host checks `root_edit_allowed` on every create/op | keep the check in the ops layer, not the UI |
| EoP — revoked device keeps working | B2 | `revoked_at`, 401 | confirm every route checks revocation, not just auth |

## 4. Attack surfaces, enumerated

1. `/v1/pair` — guessed codes; lockout exists (5 min after failures). Rate limit is global, not per-IP
   (a LAN attacker could lock the owner out; acceptable, worth noting).
2. `/v1/ops` — the highest-value surface: writes. Every kind must validate: access mode, base_rev,
   hash, path, size.
3. `/v1/file/*/content` — read of any indexed file; must be scoped by root grants.
4. `/v1/tree|files` — metadata enumeration; pagination and caps missing.
5. Future `/v1/events` — must not leak names to a device without grants.
6. Future relay ticket endpoint — must authenticate the *device*, and bind tickets to a room/host.
7. Android `FileProvider` — a URI handed to a third-party app is a read grant; scope it.
8. Windows UI → commands — local, but `open_external`/`reveal` must not be scriptable remotely.

## 5. Cryptography inventory (verified vs claimed)

| Property | Status |
| --- | --- |
| TLS 1.3 with rustls; 1.2 fallback | **verified** (server config + tests) |
| Hybrid PQ group `X25519MLKEM768` negotiated | **verified on the host** by a test that inspects the negotiated group |
| PQ on Android | **not implemented** — do not claim |
| Certificate pinning on the phone | **verified** (`integration_journey` refuses a wrong pin) |
| Host identity key sealed with DPAPI | **verified** in `secure_store.rs` |
| Snapshot encryption | **absent** — plaintext on disk |
| Token storage on the phone | app-private storage; **not** hardware-backed keystore — document this |
| Signature scheme post-quantum | **absent**; pinning is a hash, not a signature — relevant when certificates rotate |

## 6. Residual risks we accept, for now

- Anyone with the phone unlocked and the app open has full access to authorized folders. Mitigation
  path: biometric gate, per-session unlock.
- The PC's snapshots sit on the same disk as the originals; disk loss loses both.
- A relay (future) will learn connection metadata.
- Windows ACLs are respected by running as the user, so the app cannot exceed the user's own rights —
  which also means a compromised user account compromises the workspace.

## 7. Definition of done for any new endpoint

1. Authenticated and authorized (device + root grant + access mode).
2. Rate limited per device; bounded payload; path validated; canonicalized.
3. Uses the ops ledger if it mutates anything.
4. Has a test for: happy path, wrong device, revoked device, VIEW share, oversize, traversal.
5. Emits one structured audit event with no contents.
