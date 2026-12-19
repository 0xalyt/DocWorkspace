# DocWorkspace — Threat Model

Status: December 2026, updated for the relay. This is the canonical threat
model; it describes the system as built, not as aspired to. It supersedes and
absorbs `docs/architecture/SECURITY_THREAT_MODEL.md` (now a pointer) and is
revisited whenever the review triggers in §10 fire. Method: STRIDE per trust
boundary, with verified vs claimed cryptographic properties stated separately.

## 1. What DocWorkspace is

A two-device, local-first document workspace:

- **Windows host** (Tauri/Rust) owns the documents. The user approves folders
  or files ("approved shares") and the host indexes them.
- **Android app** (Kotlin/Compose) pairs with one host, browses the approved
  shares, edits text-like files, and keeps offline copies.
- **An optional untrusted relay** (single static binary, no database) carries
  bytes between the two when no direct route exists. It is transport, never a
  party: TLS runs end-to-end through it. There is no account server, no
  telemetry endpoint, no document upload anywhere.

The security goal: a document never leaves the PC except to a paired phone
that the PC's user authorised, over a channel only those two endpoints can
read — regardless of which network or relay carries the bytes.

## 2. Assets, in order of what would hurt most

1. **File contents on the PC** — the only copy of the user's work.
2. **The ability to write/delete on the PC** — an attacker with this has ransomware.
3. **Device bearer tokens** — impersonation of a paired phone. Random 256-bit;
   only SHA-256 hashes are stored host-side.
4. **File names and folder structure** — metadata leaks the shape of a life.
5. **Version snapshots and conflict copies** — history as sensitive as content.
6. **Host identity key** — certificate forgery enables future impersonation.
   Sealed with DPAPI on Windows.
7. **Activity/audit data** — who did what, when.

## 3. Trust boundaries

| # | Boundary | Crosses |
| --- | --- | --- |
| B1 | Phone app ↔ network | JSON over TLS 1.3 |
| B2 | Network ↔ host listener | TLS handshake, pinned certificate, bearer token |
| B3 | Host process ↔ filesystem | paths, ACLs, symlinks, junctions |
| B4 | Host process ↔ local DB and snapshot store | files under the data directory |
| B5 | Host ↔ user-installed mesh VPN | IP reachability only |
| B6 | Host ↔ relay ↔ phone | opaque ciphertext bytes |
| B7 | Phone app ↔ other Android apps | `FileProvider` per-URI grants |

## 4. The relay boundary (B6) in detail

The relay exists because carrier-grade NAT makes direct connections impossible
in the common phone case. Its design constraint was that adding it must not
add a trusted party. Decision A-93; protocol in `docs/architecture/REMOTE_ACCESS.md`.

**What the relay sees:**

- TLS ciphertext in both directions. It terminates nothing, authenticates
  nothing, stores nothing; there is no plaintext anywhere in its process.
- Connection metadata: when a host is online, when phones connect, session
  durations, byte volumes and timing. This is real metadata exposure and is
  accepted deliberately — it is the minimum any transport-layer intermediary
  (including the ISP) already sees, and padding/traffic-shaping is out of
  scope for this product.
- The host identity it routes for: the certificate fingerprint is the relay
  host id. A hash of the public key — not a secret — but a **stable
  pseudonymous identifier**: a relay operator (or anyone who can query the
  relay) can observe that a particular host exists and when it is available.
  Documented here because it is a privacy fact, not because it is exploitable.

**What the relay cannot do:**

- **Read or alter a single byte of content.** TLS integrity means injection
  or tampering fails the handshake/record layer at the endpoints.
- **Mint a session.** The device bearer token is checked inside the tunnel by
  the host. A relay that splices a stranger in gives them exactly what the LAN
  attacker already has: a TLS endpoint that demands a token it does not know.
- **Impersonate the PC to the phone.** The phone pins the certificate
  fingerprint regardless of route; the relay cannot produce the private key.
- **Impersonate the relay to the host** in any way that matters: the host's
  outbound connection is the only thing it consumes, and a fake relay can only
  decline to carry traffic (denial of service, same as pulling the cable).

**What a malicious relay can do:** refuse service, drop or delay bytes, correlate
timing. All availability attacks, none of them new in kind. The honest failure
shape is deliberate: a dead relay looks exactly like any other dead route, and
the phone's fallback logic needs nothing special for it.

**Rate limiting and resource bounds on the relay:** joins are rate-limited per
host identity; listeners, sessions and total hosts are capped
(`MAX_LISTENERS_PER_HOST`, `MAX_ACTIVE_SESSIONS_PER_HOST`, `MAX_HOSTS`). These
protect the relay process from abuse. They do not protect the host from a relay
that simply drops everything — nothing can; that is the accepted residual.

## 5. STRIDE per boundary

| Threat | Where | Current mitigation | Gap / action |
| --- | --- | --- | --- |
| **Spoofing** — a different PC answers | B1/B2 | certificate pinning by fingerprint; wrong pin refused (tested), enforced identically on every route including the relay | none; pinning must survive every future transport |
| Spoofing — a stolen phone token | B2 | random token, only SHA-256 stored; per-device revocation | no device binding (token works wherever presented) → consider binding to a device keypair |
| **Tampering** — altered bytes in transit | B1/B6 | TLS 1.3 end-to-end, including through the relay; blake3 content hashing | none |
| Tampering — altered op body | B2 | host recomputes hash, rejects mismatch | none |
| Tampering — modified local DB | B4 | SQLite + WAL; corrupt DB quarantined and rebuilt | no row integrity; content hashes guard reads |
| **Repudiation** — "the phone did it" | B2 | `ops.device_id`, timestamps | no user-facing audit view on the phone |
| **Information disclosure** — relay reads documents | B6 | zero-trust construction: relay is a byte splice, TLS runs through it (verified end-to-end) | none — this is the design invariant, test on every transport change |
| Information disclosure — plaintext snapshots | B4 | OS file permissions only | **gap**: snapshots plaintext on disk; encrypt at rest before any backup UI claims protection against disk theft |
| Information disclosure — other Android apps | B7 | handoff uses `FileProvider` per-URI grants | verify grants stay read-only and per-URI |
| **Denial of service** — op flooding | B2 | size caps; pairing lockout | **gap**: no per-device rate limit on ops |
| DoS — huge directory listing | B2 | pagination exists on the browse path | very large folders still costly; measured, not capped |
| DoS — disk fill via snapshots | B4 | revision count caps per file | byte-based retention missing |
| DoS — malicious relay drops everything | B6 | nothing possible; identical in kind to any network failure | accepted residual; the user can change relays |
| **Elevation of privilege** — path traversal | B3 | `paths::validate_rel`, canonicalisation, symlink rejection (tested) | re-verify for every new mutating op |
| EoP — junction escape on Windows | B3 | canonical check before write | junction-specific tests needed on real Windows |
| EoP — VIEW share bypass | B2 | host checks edit rights in the ops layer on every write | keep the check in the ops layer, never the UI |
| EoP — revoked device keeps working | B2 | `revoked_at` checked → 401 | confirm every new route checks revocation, not just authentication |

## 6. Attack surfaces, enumerated

1. `/v1/pair` — guessed codes; lockout exists. Rate limit is global, not
   per-IP — a LAN attacker could lock the owner out. Accepted, noted.
2. `/v1/ops` — the highest-value surface: writes. Every kind validates access
   mode, base revision, hash, path, size.
3. `/v1/file/*/content` — read of indexed files; scoped by root grants.
4. `/v1/tree`, `/v1/files` — metadata enumeration.
5. `/v1/events` — push channel; must not leak names to a device without grants.
6. The relay protocol — `HOST`/`JOIN` lines then raw bytes. No authentication
   on either line by design: the host id is a public-key hash, and everything
   after the splice is inside end-to-end TLS anyway. The relay's caps are its
   only abuse surface.
7. Android `FileProvider` — a URI handed to a third-party app is a read grant.
8. Windows UI commands — local, but `open_external`/`reveal` must never become
   remotely scriptable.

## 7. Cryptography inventory — verified vs claimed, and agility

| Property | Status |
| --- | --- |
| TLS 1.3 with rustls | **verified** — server config + tests |
| Hybrid PQ group X25519MLKEM768 | **verified on the host** by a test inspecting the negotiated group |
| PQ on Android | **not implemented** — do not claim |
| Certificate pinning on the phone | **verified** — wrong pin refused, tested through direct and relay routes |
| Host identity key sealed | **verified** in secure_store.rs (DPAPI on Windows) |
| Snapshot encryption at rest | **absent** — plaintext; do not claim backup encryption |
| Token storage on phone | encrypted preferences; not hardware-backed keystore — documented, not hidden |
| Post-quantum signatures | absent; pinning is a hash of the public key, which is algorithm-dependent |

**Crypto agility** — how algorithms change without breaking the world:

- **Transport**: rustls is the single TLS implementation on the host; cipher
  suites and groups (including the PQ hybrid) are upgraded by upgrading rustls,
  and the negotiation is versioned by TLS itself. The Android client negotiates
  through the platform — both ends pick the strongest common suite per
  connection, so a strengthening deploys host-first, never breaks old phones.
- **Identity**: the pinned value is the SHA-256 hash of the certificate. The
  pin algorithm is fixed today; a migration path (documented in
  SECURITY_AND_PQC_PLAN.md) introduces a parallel pin during pairing before
  retiring SHA-256. The pairing protocol carries the fingerprint as data, so
  the agility lever is the pairing payload version, which exists (`v: 1`).
- **Content hashing**: blake3 for content identity; hashes are stored with the
  algorithm implied by width. A future migration needs a versioned hash column —
  accepted debt, recorded here.
- **The relay is algorithm-agnostic by construction**: it never parses the
  tunnel. Any TLS upgrade deploys end-to-end with zero relay changes.

## 8. Actors and assumptions

Assumed capabilities: LAN attackers can reach the port and send anything;
a compromised paired device holds a valid token; a thief with an unlocked
phone has the app and its cache; the relay operator sees all metadata in §4;
supply-chain compromise of dependencies is possible.

Assumed trustworthy: the PC's own Windows account (they choose shares, see
pairing codes, revoke devices); the Android device is unrooted with an intact
keystore; system time is roughly correct; the LAN router does not forward the
host port to the open internet — **and with the relay deployed this no longer
matters for availability, though it never mattered for confidentiality**:
even an internet-exposed listener demands the pinned handshake plus bearer token.

## 9. Out of scope

- Multi-user accounts, roles, sharing between people.
- Protection from a compromised Windows account or malware running as the user.
- Document DRM or preventing a paired user from copying what they can read.
- Traffic analysis resistance (padding, shaping) beyond what TLS gives.
- Third-party viewers/editors that open a downloaded file.
- Physical extraction attacks on the phone.

## 10. Residual risk statement

The highest-impact historical issues — authorisation gaps between paired
devices and between UI and host — are fixed at the host boundary and covered by
end-to-end tests. What remains: plaintext snapshots and caches at rest,
non-expiring device tokens, no per-device write rate limit, a foreground-only
Windows host, and the relay metadata exposure documented in §4. Each is a
conscious acceptance or a listed gap, none is hidden.

## 11. Review triggers

Revisit this model when any of the following changes:

- a hosted/default relay, accounts or telemetry are introduced;
- the bind address, port range, TLS configuration or pin algorithm changes;
- certificate rotation or expiry is added to the identity scheme;
- multiple users or per-file sharing between people is introduced;
- snapshot encryption, token expiry or database encryption lands;
- a new endpoint crosses any boundary in §3 (definition of done: authenticated
  and authorised, rate-limited, payload-bounded, path-validated, ledgered if
  mutating, tested for wrong-device/revoked/VIEW/oversize/traversal, audited
  without contents).
