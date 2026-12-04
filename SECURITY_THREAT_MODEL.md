# SECURITY_THREAT_MODEL.md

**Project:** Offline-First Windows–Android Document Workspace  
**Phase:** 0.2 - Finalize Architecture, Protocol and Data-Loss Recovery  
**Status:** SECURITY SPECIFICATION  
**Last Updated:** 2026-10-27  

Comprehensive security threat model and controls.


---


## 1. Assets
- Private keys and device credentials
- Paired device identities
- File contents (user documents)
- Edit journal and operation queue
- Sync state and revision history
- Cached content


---


## 2. Threats, Likelihood, Impact, Controls

| Threat | Likelihood | Impact | Description | Controls | Status |
|--------|------------|--------|-------------|----------|--------|
| **Path Traversal** | HIGH | CRITICAL | `..`, absolute paths, traversal attempts | Canonicalize paths, allowlist roots, resolve realpath, reject `..`, deny absolute paths from peer | REQUIRED |
| **Symlink/Link Escapes** | HIGH | CRITICAL | Symlinks, junctions (Windows), hard links escape approved roots | Resolve to real path, verify real path under approved root, block reparse points escaping root, Windows reparse point detection, deny on uncertainty | REQUIRED |
| **Unauthorized Access** | HIGH | CRITICAL | Unauthenticated device access | TLS 1.3, pairing required, per-device auth, session validation, revocation | REQUIRED |
| **MITM** | HIGH | CRITICAL | Intercept/modify traffic | TLS 1.3, key pinning post-pair, forward secrecy, reject if pin mismatch | REQUIRED |
| **Discovery Spoofing** | HIGH | HIGH | Fake host on LAN | Discovery never authenticates/trusts; pairing required via QR/code; ignore unauth discovery for sensitive ops | REQUIRED |
| **Replay Attacks** | MED-HIGH | HIGH | Replay old messages/ops | opId uniqueness, nonces, sequence numbers, idempotency ledger | REQUIRED |
| **Key Theft** | MED-HIGH | CRITICAL | Keys extracted from device | Android Keystore/StrongBox, Windows DPAPI/Credential Manager, no plaintext keys, hardware-backed preferred | REQUIRED |
| **Credential Loss/Recovery** | MED | HIGH | Keystore cleared | Require re-pairing if unrecoverable (no plaintext recovery) | REQUIRED |
| **Tampering** | MED-HIGH | CRITICAL | Modified file content in transit/storage | AEAD, Blake3 content hashes, verify on fetch and commit | REQUIRED |
| **Downgrade Attack** | MED | HIGH | Force older protocol version | proto_version check, refuse incompatible MAJOR versions | REQUIRED |
| **Log Leakage** | MED-HIGH | HIGH | Secrets/paths in logs | Redact file contents, paths (or hash), keys, tokens, credentials | REQUIRED |
| **Privilege Escalation** | MED | CRITICAL | Access outside approved roots | Least privilege, allowlist enforcement, deny on verification failure | REQUIRED |
| **DoS/Resource Exhaustion** | MED | MED-HIGH | Flood requests/transfers | Rate limiting, backpressure, transfer limits, timeouts | REQUIRED |


---


## 3. Pairing Security

### QR Pairing Payload
Must include:
- Host identity info
- Short-lived pairing code (random, sufficient entropy)
- Connection info (IP:port) - optional if discovery used
- Expiration timestamp
- Host public key fingerprint or key for verification

### Security Requirements
- **Expiration**: Pairing codes expire (e.g., 60-300 seconds)
- **Replay prevention**: Codes single-use or tracked
- **Out-of-band trust**: QR scanned from trusted host screen
- **Pinning**: Host public key pinned after successful pairing
- **Rate limiting**: Limit pairing attempts

### Manual Connection
If manual IP:port used, same security requirements apply - still requires pairing code/QR verification flow.


---


## 4. Path Validation

### Rules (STRICT)
1. **Canonicalize** all paths from peer/client
2. **Resolve real paths** (follow symlinks to resolution) 
3. **Verify under allowlist**: `real_path` must start with approved root
4. **Block traversal**: Reject any path containing `..` after normalization
5. **Reject absolute paths** from peer
6. **Windows reparse points**: Detect and handle junctions/symlinks - must not escape root
7. **Hard links**: Be aware, but focus on root boundary
8. **Deny on uncertainty**: If cannot verify boundary, **DENY ACCESS**
9. **No path construction from untrusted parts**

### Implementation Notes
- Windows: Use `GetFullPathName`, `CreateFile` with care, check reparse points
- Android: Use SAF/document URIs properly, validate against granted roots
- Never trust client-supplied paths blindly


---


## 5. Credential Storage

| Platform | Storage | Notes |
|----------|---------|-------|
| **Android** | Android Keystore / StrongBox | Hardware-backed preferred, biometric binding optional |
| **Windows** | DPAPI (Data Protection API) / Windows Credential Manager | User/machine scope as appropriate, TPM if available |

**Rules:**
- Keys never in plaintext files
- No export of private keys
- Require re-pairing if unrecoverable
- Biometric unlock optional but recommended
- Secure deletion on revocation


---


## 6. Logging and Privacy

- **No file contents** in logs
- **Redact paths** - use file_id or hashed paths where possible
- **No secrets/keys/tokens** in logs
- **Structured logging** with log levels
- **Local logs only** by default
- **User can clear diagnostics**


---


## 7. Local Network Isolation
- **No cloud dependency** (requirement)
- **Bind to local interfaces** only
- **Discovery scoped to LAN**
- **No internet connectivity required for core functionality**
- **Firewall considerations** documented


---


## 8. Residual Risks

| Risk | Severity | Mitigation | Notes |
|------|----------|------------|-------|
| **Hardware failure** | HIGH | Backups recommended, strong recoverability | Cannot guarantee zero data loss |
| **0-day in TLS/library** | MED-HIGH | Use maintained libraries, update policy | Accept with library choice |
| **Compromised paired device** | HIGH | Revocation supported | User can revoke |
| **Antivirus interference** | MED | Document, handle errors gracefully | May affect durability |
| **Keystore unavailable** | MED-HIGH | Document reduced security, fallback carefully | Varies by device |
| **Advanced persistent threats** | MED | Defense in depth | Beyond scope of app-level controls |


---


## 9. Security Checklist
- [ ] TLS 1.3 enforced
- [ ] Key pinning implemented
- [ ] QR pairing with expiration
- [ ] Per-device auth + revocation
- [ ] Path validation with realpath + allowlist
- [ ] Symlink/reparse point protection
- [ ] Secure key storage
- [ ] Log redaction
- [ ] OpQuery for unknown outcomes
- [ ] Idempotency
- [ ] Conflict preservation
- [ ] No cloud dependencies


---


**All access denied when authorized-root boundary cannot be verified.**
