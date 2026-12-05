# DocWorkspace — Security and Post-Quantum Plan

**Date:** 4 December 2026
**Scope:** the Windows host, the Android client, the protocol between them, and the release pipeline.
**Posture:** the product's central claim is that documents never leave two devices the user owns. Security is therefore not a feature of this product; it is the product.

---

## 1. Current state, verified

**Holding correctly** (E2E evidence or verified source):

| Control | State |
|---|---|
| Anonymous access to document endpoints | Refused (`AUTH_REQUIRED`) |
| Path traversal | Refused by `validate_rel` + canonicalized containment; tested |
| Token storage | SHA-256 at rest on the host; Keystore-wrapped on the phone |
| Token in transit | `Authorization: Bearer`, over TLS only; `usesCleartextTraffic="false"` |
| Certificate pinning | SHA-256 of the DER leaf, plus `checkValidity()` |
| Revocation | Effective on the next request and across restart |
| Stale write protection | Refused with both versions preserved |
| Android backup | `allowBackup="false"`, `data_extraction_rules` excludes secrets |
| Exported components | Only the launcher activity; FileProvider is `exported="false"` |
| Host private key | DPAPI-sealed (`CryptProtectData`) |
| Phone secrets | `EncryptedSharedPreferences`, AES-256-GCM MasterKey |

**Open weaknesses**, in severity order. Each has an owner phase in `MASTER_TRANSFORMATION_PLAN.md`.

| # | Weakness | Severity | Phase |
|---|---|---|---|
| S1 | Release keystore + plaintext passwords in the delivery tree | **Critical** | P0 |
| S2 | `"csp": null` — no Content-Security-Policy in the webview | High | P6 |
| S3 | Unsigned Windows binaries; Android not Play-signed | High | P7 |
| S4 | Global pairing lockout (one LAN peer denies everyone) | Medium | P6 |
| S5 | `/v1/health` discloses host name, id, port, fingerprint unauthenticated | Medium | P6 |
| S6 | No per-source rate limiting on authenticated routes | Medium | P6 |
| S7 | No token expiry (deliberate) | Medium | P6 decision |
| S8 | Plaintext databases and cached documents | Medium | P6 decision |
| S9 | No dependency CVE gate; `security-crypto:1.1.0-alpha06` in release | Medium | P6 |
| S10 | Classical-only key exchange | Medium | P6 |
| S11 | Certificate rotation forces re-pairing every phone | Low | P6 |
| S12 | Symlink race between create validation and creation | Low | documented |
| S13 | No persisted security diagnostics | Low | P6 |

---

## 2. Threat model (delta from `docs/security/THREAT_MODEL.md`)

| Adversary | Capability | Current exposure | Required |
|---|---|---|---|
| Same-LAN host | ARP/Wi-Fi sniffing, active MITM | TLS + pin defeats interception; `/v1/health` gives reconnaissance | Reduce disclosure; per-source limits |
| Same-LAN attacker, offline | Guessing the 6-digit code | 8-failure global lockout is a denial-of-service lever, not a defence | Per-source buckets + code invalidation |
| Malicious app on the phone | Read app-private storage | Keystore-wrapped secrets; cache plaintext on disk | Decide at-rest encryption (D7) |
| Malicious process on the PC | Read the data directory | DB plaintext; key DPAPI-sealed to the user | Document the boundary honestly; it is the OS user boundary |
| Stolen phone, unlocked | Open the app | Full access to cached documents | Biometric lock option (Phase 6 decision) |
| Supply chain | A tampered dependency | No audit gate | CVE gate + lockfile pinning + reproducible builds |
| **Future quantum adversary** | Record today's traffic, decrypt later | **Classical key exchange ⇒ recorded sessions become readable** | Hybrid key exchange now (§4) |

**The quantum row is the one this product must not ignore.** Documents in this product are exactly the kind that stay sensitive for decades — contracts, medical notes, legal drafts, unpublished writing. An adversary recording Wi-Fi traffic today gets plaintext later, and both endpoints are long-lived devices. The fix costs one Cargo feature and a test.

---

## 3. Cryptographic inventory

| Purpose | Algorithm today | Post-quantum status | Action |
|---|---|---|---|
| Session key establishment | X25519 ECDHE (TLS 1.3) | **Broken by Shor** | **Hybrid X25519MLKEM768** |
| Host identity (signature) | ECDSA P-256 self-signed (rcgen) | **Broken by Shor** (forgery, not decryption) | Plan ML-DSA; pin scheme tagging now |
| Identity verification | SHA-256 pin of the leaf DER | Not broken (preimage → 128-bit) | Tag the scheme in the pin |
| Device tokens | Random 256-bit, stored as SHA-256 | Fine (Grover → 128-bit) | Keep; consider HMAC with a host secret |
| Content integrity | BLAKE3-256 | Fine (128-bit collision, 256-bit preimage) | Keep |
| At-rest key wrapping | DPAPI (host), Keystore AES-256-GCM (phone) | Fine (symmetric) | Keep |
| Pairing code | 6 digits, 5-minute single use | Fine (never a key) | Keep; add per-source limits |

**Conclusion:** the only quantum-vulnerable element that matters in practice is **key establishment**, because that is what protects recorded traffic. Signatures matter for impersonation *after* a quantum adversary exists, which is a later, slower risk and is cheap to stage.

---

## 4. Post-quantum plan

Standards basis: **FIPS 203** (ML-KEM), **FIPS 204** (ML-DSA), **FIPS 205** (SLH-DSA), all final since August 2024. **RFC 10024** (August 2026) standardises the TLS 1.3 PQ/T hybrid groups — `X25519MLKEM768`, `SecP256r1MLKEM768`, `SecP384r1MLKEM1024`. **NIST IR 8547** (October 2026) gives the transition guidance: migrate key establishment early specifically to defeat harvest-now-decrypt-later, recommends **ML-KEM-768** as the default parameter set, and notes that further non-PQ key establishment schemes are not expected. US federal high-value systems must reach quantum-resistant key establishment by 31 December 2030 (OMB M-26-15); a commercial product should be earlier, not later.

### Q1 — Hybrid key exchange (Phase 6, ~half a day)

**Today:** `Cargo.toml` has `rustls = { version = "0.23", features = ["tls12"] }`. With the default `aws-lc-rs` provider, `X25519MLKEM768` is *available* but not preferred — so the host will negotiate classical X25519 whenever the client offers both.

**Change:**
```toml
rustls = { version = "0.23", features = ["tls12", "prefer-post-quantum"] }
```
and confirm the server config's `kx_groups` order begins with `X25519MLKEM768`. No certificate change is required — this is exactly why hybrid key exchange is the first step.

**Still not PQ:** `tls12` remains enabled for Android 7–9 clients (which cannot speak TLS 1.3). Document that TLS 1.2 sessions are classical-only, and set a sunset: drop TLS 1.2 when the minimum supported Android reaches 10.

**Android:** OkHttp uses the platform TLS stack, so PQ availability follows the OS/BoringSSL version — hybrid-only, as `X25519MLKEM768`. Where absent, X25519 is negotiated and **nothing breaks**. This asymmetry is the whole point of a hybrid group: no flag day.

**Verification (required before claiming done):**
```
openssl s_client -connect <host>:<port> -groups X25519MLKEM768:X25519 -tls1_3 </dev/null \
  | grep -i "group\|Negotiated"
```
must report the hybrid group; and a client that offers only X25519 must still connect. Record both outputs. Also add a host test that asserts the configured group list order.

### Q2 — Pin scheme tagging and rotation without re-pairing (Phase 6, ~2 days)

Today the pin is a bare hex digest. Change the stored and displayed form to a scheme-tagged value:
```
pin:v1:ecdsa-p256-sha256:<base64url(sha256(SPKI))>
```
with `pin:v1` a *format* version, not an algorithm version, and the algorithm token explicit so a future `pin:v2:mldsa65-sha256:…` can coexist.

Simultaneously fix S11: the host stores **two** active identity keys during rotation (current + previous, with an expiry), and `/v1/pair` + `/v1/health` advertise both pins. A phone that still holds the old pin keeps working; a new pair uses the new one. Rotation then stops requiring every phone to re-pair.

### Q3 — ML-DSA identity (when the toolchain allows; not before)

- `rcgen` cannot yet issue an ML-DSA-signed certificate and `rustls` ML-DSA is behind `aws-lc-rs-unstable`.
- Because identity is a **pin**, not a CA chain, the host does not need a PQ certificate authority — it needs the ability to *verify* an ML-DSA signature over the handshake. That is the same blocker, but it means the migration is local, not ceremonial.
- Trigger condition: `rustls` ships stable ML-DSA verification **and** `rcgen` can sign with it. Then issue a dual-identity host: the current ECDSA key plus an ML-DSA-65 key, advertise both pins, and let the phone use whichever it can verify. Retire the ECDSA pin one release later.

### Q4 — Readiness statement and sunset dates (Phase 7)

Publish, in the product's security page and the privacy policy:

| Statement | Value |
|---|---|
| Key exchange | Hybrid X25519 + ML-KEM-768 (TLS 1.3) |
| TLS 1.2 | Supported for legacy clients; classical only; sunset documented |
| Identity | ECDSA P-256 pinned; ML-DSA migration tracked against toolchain support |
| Symmetric | AES-256-GCM, BLAKE3-256 — not weakened by quantum attack beyond 128-bit |
| Classical-only retirement | No later than 2030, aligned with NIST IR 8547 guidance |

**Do not claim "quantum-proof".** Claim precisely what is true: hybrid key establishment now, signature migration staged.

---

## 5. Application-layer security work

### 5.1 Content-Security-Policy (S2)

Current: `"security": { "csp": null }` — the webview will execute any injected script with full `invoke` access to every command, including file writes.

Target, to be validated inside the packaged window before it is claimed (Tauri 2 needs its IPC origin allowed, and the exact asset protocol must be confirmed from the built bundle, not guessed):

```
default-src 'self';
script-src 'self';
style-src 'self' 'unsafe-inline';   /* the design system uses inline style attributes */
img-src 'self' data: asset:;
font-src 'self';
connect-src 'self' ipc: http://ipc.localhost;
object-src 'none';
base-uri 'none';
frame-ancestors 'none';
form-action 'none'
```

`style-src 'unsafe-inline'` is required by the current use of `style={{…}}` in several components. Removing it is a Phase 5 cleanup (move inline styles to classes), after which the directive is dropped entirely.

**Verification:** build the app, open devtools in the packaged window, attempt an injected `<script>` via a document containing HTML (the editor renders text, so this also proves the renderer is not interpreting content), and confirm a CSP violation is logged and nothing executes.

### 5.2 Typed error codes (S14 / G-24)

Today `api.ts::errorText` classifies Rust messages with five regexes; unmatched strings reach the user verbatim, and nothing can be translated. Replace with a wire shape:

```json
{ "code": "SHARE_PAUSED", "detail": "This share is paused on the Computer.", "retryable": false }
```

Rules: `code` is `SCREAMING_SNAKE`, stable, documented; `detail` is user-facing, already localised on the host for the current locale, never a stack trace; `retryable` drives the UI's Retry affordance. The phone maps codes to its own copy so both platforms can phrase the same condition natively.

### 5.3 Rate limiting (S4, S6)

| Surface | Limit | Keyed on |
|---|---|---|
| `POST /v1/pair` | 5 failures / 5 min, then code invalidation | peer address **and** session id |
| Authenticated routes | 600 requests / min sustained, burst 120 | device id |
| Content download | 4 concurrent per device | device id |
| Global | Keep a very high ceiling as a backstop only | process |

The pairing lockout stops being a denial-of-service lever: a bad actor burns their own bucket and invalidates the code they were guessing, which the legitimate user resolves by pressing "new code".

### 5.4 Minimal disclosure (S5)

`/v1/health` → `{ ok, proto_version, pin }` only. Host name, id and port move to the authenticated `GET /v1/host`. The phone already has the pin from the QR, so pairing is unaffected.

### 5.5 Tokens (S7)

**Recommendation:** keep non-expiring, revocable tokens, and say so. A refresh flow requires the PC to be reachable at refresh time, which breaks the product's offline promise. Compensations: per-device revocation is immediate; the device list shows last contact; a stolen token is bounded by the share grants of that device; tokens are per-device, so revocation is surgical. Document the trade-off where a user will see it (privacy page), not only in engineering docs.

### 5.6 Data at rest (S8, D7)

**Recommendation:** encrypt the **phone** side (SQLCipher for Room, or app-level encryption of cached bytes) and leave the **PC** side plaintext behind the OS user boundary.

Reasoning: the phone leaves the house, is lost, is repaired by strangers, and is backed up by whatever the OEM does. The PC is already protected by the Windows account and, for the one secret that matters, DPAPI. Encrypting the PC database adds a key-management problem (where does the key live if not DPAPI?) for a boundary the OS already draws.

If SQLCipher is adopted, the passphrase must be a Keystore-held random value, not a user-entered one — no password prompts in a document viewer.

### 5.7 Release engineering (S1, S3, S9)

1. **Rotate** the Android upload key. Assume the current key is compromised; a new upload key is free, a malicious update is not.
2. Move `docworkspace-release.jks` and `keystore.properties` out of the tree. Signing reads from environment variables (`DOCWORKSPACE_KEYSTORE`, `..._STORE_PASSWORD`, `..._KEY_ALIAS`, `..._KEY_PASSWORD`). `assembleRelease` fails loudly when they are absent, instead of silently producing an unsigned artifact.
3. Enrol in **Play App Signing** so Google holds the app-signing key and the upload key can be replaced.
4. **Authenticode-sign** the MSI and the portable EXE (OV minimum; EV for SmartScreen reputation). Timestamp every signature so it outlives the certificate.
5. **CI gates:** `cargo audit`, `npm audit --audit-level=high`, an OSV scan for Gradle dependencies, and a repository check that fails on `*.jks`, `*.keystore`, `keystore.properties`, and any file containing `-----BEGIN PRIVATE KEY-----`.
6. **Lockfiles committed**; `cargo vet`/`cargo deny` optional but recommended for a commercial product.

### 5.8 Diagnostics (S13)

Rotating file log under the data dir (`logs/host-YYYYMMDD.log`, 5 files × 2 MB), levels `info` by default. Redaction rules: never log tokens, never log full document contents, log paths only at `debug`. A "Copy diagnostics" action in Settings produces a bundle: version, OS, port range, share count, DB integrity result, the last 200 log lines, the last startup recovery report — no document names unless the user opts in.

### 5.9 Crash reporting (opt-in, off by default)

If adopted: a crash payload with stack, app version, OS version, and a device-scoped random id; **never** file names, paths or contents. Disabled until the user enables it, and disclosed in the privacy policy.

---

## 6. Security acceptance criteria

| # | Criterion | How it is proven |
|---|---|---|
| 1 | No signing material or private key in the tree | CI scan; `git ls-files` review |
| 2 | Release build fails without signing env vars | Build twice: with and without |
| 3 | CSP enforced; injected script does not execute | Packaged window + devtools; violation logged |
| 4 | `/v1/health` returns only `{ok, proto_version, pin}` | Wire test |
| 5 | Pairing cannot be denied by a third party | Two-source protocol test |
| 6 | Authenticated routes are per-device limited | Load test from one device |
| 7 | Hybrid group negotiated when offered; classical fallback works | `openssl s_client` with and without the group |
| 8 | Rotation accepts the previous pin until it expires | Protocol test across a rotation |
| 9 | Revocation effective on the next request and after restart | E2E |
| 10 | Traversal, symlink and path-prefix attacks refused | Host tests |
| 11 | No dependency with a known high CVE ships | CI gate |
| 12 | Diagnostics bundle contains no document names by default | Inspect the exported file |

---

## 4.6 Platform truth and what is now verified (5 December 2026)

The plan above assumed platform support would arrive; this section records what the platforms actually offer and what has been tested, so no claim rests on the assumption.

| Stack | Hybrid ML-KEM in TLS | Source | Consequence |
|---|---|---|---|
| rustls 0.23.46 / aws-lc-rs (this host) | yes, `prefer-post-quantum` | local build + tests | the only TLS stack that matters here |
| Windows Schannel | GA since 14 July 2026, **off by default**, TLS 1.3 only | Microsoft FAQ, *TLS Supported Groups in Windows 11 24H2+* | **irrelevant to this app**: the host terminates TLS in rustls; WebView2 only speaks to `ipc.localhost` |
| Android platform Conscrypt | group exists, **not offered by default**; needs `SSLParameters.setNamedGroups` | Conscrypt `CAPABILITIES.md` | the phone must ask for it; done in `PqSocketFactory` |
| Bundled Conscrypt 2.7.0+ | default-on | release notes | not adopted: a second TLS provider is a larger change than the benefit |

**Verified now**

- `server::pq_tests::hybrid_group_is_negotiated_when_offered` — a real rustls client and server complete a handshake and the server reports `X25519MLKEM768`. This tests the *negotiated* group, not the preference list.
- `server::pq_tests::a_classical_only_client_still_connects` — a client limited to X25519 completes the handshake and the server reports `X25519`, so there is no flag day and no silent mislabelling.
- `PinnedTrustManager` now compares the certificate digest with `MessageDigest.isEqual` instead of string inequality.

**Implementation note.** `SSLParameters.setNamedGroups` is not part of the SDK surface this project compiles against, so `PqSocketFactory` reaches it by reflection and falls back to platform defaults on any `ReflectiveOperationException` or `IllegalArgumentException`. Requiring `compileSdk` 29+ just for one setter would be a larger change than the guard.

**Still unverified — recorded as a gap, not claimed as working.** The phone half has not been observed in a handshake. `assembleDebug` succeeds, but installing the build on the attached test device (Redmi 9C, Android 11, 2021-era Conscrypt) was refused by the device: `INSTALL_FAILED_USER_RESTRICTED`, which requires "Install via USB" and a confirmation tap on the phone. Until a handshake is recorded on hardware, the honest statement is: *the host prefers hybrid and negotiates it when offered; the Android client asks for it and falls back safely; end-to-end hybrid on that phone is unverified.*
