# DocWorkspace — Security Audit

Date: 2026-12-01. Scope: Windows host (`apps/windows/src-tauri`), Android client
(`apps/android`), their local persistence and the pairing/transfer protocol.
This is a manual source audit plus the automated tests that were actually run.
It is not a penetration test and no Android device was available.

Companion documents: `THREAT_MODEL.md`, `DATA_PRIVACY.md`,
`../engineering/BACKGROUND_EXECUTION.md`, `../engineering/RECOVERY_STRATEGY.md`.

## 1. Method

1. Read every host request handler, identity/credential path, path resolver,
   operation ledger, recovery and startup path.
2. Read the Android network client, trust manager, WorkManager worker, sync
   engine, secure storage, file store, repository and manifest.
3. Traced each threat in the model to a control, a test, or a documented gap.
4. Fixed issues at the host boundary first, then the client and build config.
5. Re-ran the Rust crate tests and the Android compile/unit-test task.

No scanner, fuzzer, static-analysis service or dynamic proxy was used. No
dependency CVE audit is claimed; the project has no `cargo audit`/Dependabot
gate configured.

## 2. Findings

Severity is the impact if exploited. "Fixed" means the change is in this
working tree and the listed check passed; it does not mean a device-level
exploit was demonstrated.

| ID | Severity | Finding | Status |
| --- | --- | --- | --- |
| S1 | High | `/v1/roots` listed every approved share, including names and file counts, to any valid token, regardless of per-device grants or pause state. | Fixed |
| S2 | High | `/v1/ops/query` returned another device's operation result; `/v1/conflicts` returned conflicts for roots the caller could not access. | Fixed |
| S3 | High | An op id was a cross-device capability: a second phone could query it, or call apply/create with it and receive another device's committed hash/revision through the idempotency branch. | Fixed |
| S4 | High | `GET /v1/file/:id/content` read the whole file into memory with no application-level ceiling; a huge approved file could exhaust host memory and then the phone. The 64 MiB body limit only bounded requests, not responses. | Fixed |
| S5 | High | A corrupt or undecryptable host identity could leave the app without a usable certificate/key, or be handled by falling back to unusable material, instead of rotating identity and telling the user to re-pair. | Fixed |
| S6 | Medium | Android had `allowBackup=false` but no explicit backup/data-extraction exclusion XML. On some Android 12+ device-transfer paths, app-private data needed defence in depth. | Fixed |
| S7 | Medium | Unpair removed the host row and token but left cached/offline documents, journals, "keep both" copies and `.part` downloads on the phone. | Fixed |
| S8 | Medium | A corrupt host SQLite database made `db()` panic at startup; the app could not open, and there was no quarantine path. | Fixed |
| S9 | Low | Several internal errors returned `{e:#}` (anyhow chains) to the phone, which can contain absolute host paths. `/v1/tree` had already been sanitised; roots/create/apply/query and write errors were not. | Fixed |
| S10 | Medium | Pairing lockout is global. Any LAN host can send eight bad codes every five minutes and keep legitimate pairing unavailable. | Accepted (availability) |
| S11 | Medium | Device tokens do not expire. A stolen token works until the user revokes the device. | Accepted (by design) |
| S12 | Medium | Host SQLite, Android Room DB and Android cached/offline copies are plaintext at rest. The host private key is DPAPI-sealed, but documents and metadata are not encrypted by DocWorkspace. | Accepted / OS-dependent |
| S13 | Low | The TLS accept path had no handshake timeout; idle TCP connections could hold tasks. | Fixed |
| S14 | Low | Certificate rotation is only a corruption/recovery path, not a scheduled or user-initiated rotation with an overlap window. | Accepted / documented |
| S15 | Low | Certificate SANs are fixed at generation. After a DHCP address change the pinned certificate is still valid because the phone ignores hostnames, but any other TLS client would reject it. | Accepted |
| S16 | Low | `/v1/health` is unauthenticated and returns host id, host name, fingerprint and port. These are identity/network metadata, not documents, but they help LAN reconnaissance. | Accepted |
| S17 | Low | There is no authenticated-request rate limit. A stolen token can read shares as fast as the host can serve them. | Accepted |
| S18 | Low | The 64 MiB ceiling is a product limitation: larger approved files are not transferable to the phone at all. | Accepted / documented |
| S19 | Low | File create has a final-component symlink race: validation and create are separate filesystem operations. Exploiting it requires a local attacker who can already write inside the approved share. | Accepted residual |
| S20 | Low | There is no filesystem watcher; external changes are found by the 60-second scan. A write in that window is handled by the pre-write hash check and becomes a conflict, but detection is not immediate. | Accepted / documented |
| S21 | Medium | The Windows host is a foreground Tauri app. Closing it, sleeping the PC or an OEM killing the Android worker stops background sync; nothing wakes either side. | Accepted / documented |
| S22 | Low | Requests have no nonce or timestamp. TLS prevents passive capture; a stolen bearer token can replay reads, while writes are idempotent by op id. | Accepted by design |
| S23 | Medium | mDNS/NSD discovery and a "change host address" flow are absent. A DHCP address change requires re-scanning/re-pairing. | Accepted / documented |
| S24 | Low | Activity/error logs on Android include the exception class and message. No token is logged, but a transport message could include a URL or a host-supplied detail. | Accepted / reviewed |

### S1 — roots leaked every share

Evidence: `roots()` returned `index::list_roots()` mapped directly to JSON, with
no `device_can_access` filter. A revoked device was rejected, but any other
paired phone saw shares explicitly denied to it and paused shares.

Impact: names, folder/file type, file counts and grant timestamps. No document
bytes, but enough to enumerate a user's workspace and confirm a sensitive
folder exists.

Fix: filter each root through `index::device_can_access` before mapping. The
same predicate already backed tree/content/ops, so this makes the list agree
with actual access. Test: second device with `resource_devices.allowed = 0`
sees an empty `/v1/roots`, and `/v1/tree` returns 403.

### S2 — operation and conflict metadata crossed devices

Evidence: `ops::query` looked up an op id with no device condition, and
`recovery::list_conflicts` returned all conflicts. Both routes authorised the
caller but not the row.

Impact: a paired phone could learn another device's file names, revisions,
hashes and conflict reasons. In the worst case it could see that a document it
cannot open was edited.

Fix:

- `ops::query_for_device(op_id, device_id)` requires `ops.device_id = caller`
  and returns `NOT_FOUND` otherwise (the same answer as an unknown id, so it
  does not confirm existence).
- `recovery::list_conflicts_for_device` filters by `conflicts.device_id` and
  requires the file's root to still be readable by that device.

Tests: device 2 queries device 1's `op-1` → `NOT_FOUND`; `/v1/conflicts` is
empty for device 2 and non-empty for device 1.

### S3 — op ids were cross-device capabilities

Evidence: `ops::apply` read the existing row by `op_id` and returned
`APPLIED`/`CONFLICT` without comparing `device_id`; `ops::create` did the same.
The server had already authorised the caller for the supplied file/root, but a
second device with access to the same file could reuse a guessed op id and read
the committed outcome, or create with another device's id.

Impact: metadata disclosure, not a second write (the bytes were not changed).
Still a violation of the device boundary and of the idempotency contract.

Fix:

- `apply`: select `device_id` with the row; if it differs, return
  `REJECTED / OP_ID_REUSED`.
- `create`: `ExistingCreate` carries `device_id`; same rejection before any
  intent comparison.
- The server still checks the target file/root before calling either function,
  so this is an additional boundary, not the only one.

Test: after device 2 is paired and granted the same root, POST `/v1/ops` with
device 1's `op-1` and valid-looking content returns `REJECTED` with
`OP_ID_REUSED`.

### S4 — unbounded file read

Evidence: `file_content` called `std::fs::read` after checking the hash, with no
size comparison. `DefaultBodyLimit` bounds inbound requests only.

Impact: an approved multi-gigabyte file, or a file grown on disk since the last
scan, is allocated in host memory and then streamed. A phone could also be driven
into storage exhaustion. Both are denial of service; the host is the more
valuable target.

Fix:

- `MAX_TRANSFER_BYTES = 64 MiB` (matching the existing request ceiling).
- Check both the indexed `file.size` and current `std::fs::metadata` length
  before reading; return `413 FILE_TOO_LARGE` with the limit and size.
- Re-check `bytes.len()` after the read, closing the race where the file grows
  between metadata and read.
- Android `HostApi.downloadTo` enforces the same constant before and during the
  stream, deletes the `.part` file and reports a storage error.

Residual after the later ranged-transfer work: whole responses above 64 MiB are still refused, but ranged large downloads are supported with end-to-end integrity. Storage exhaustion is bounded by policy, not eliminated.

### S5 — identity corruption and rotation

Evidence: `identity::get()` loaded `host_identity.json`, unsealed the key with
DPAPI and used the certificate. A corrupt JSON document or a failed unseal had
no defined recovery; a damaged identity could make the host unusable, and there
was a risk of proceeding with unusable key material rather than rotating.

Fix: distinguish "file absent, generate" from "file present but unreadable".
On corruption or unseal failure the host archives the file as
`host_identity.corrupt-<ms>.json`, generates a new certificate/key, writes it,
and logs that every phone must re-pair. It never substitutes ciphertext for a
key. The new certificate has a different fingerprint, so existing pins fail
closed and the phone shows a certificate-change message rather than silently
trusting a new key.

Residual: rotation invalidates all pairings. The archive contains the old
DPAPI-sealed key; it is kept for operator recovery and should be deleted if not
needed. Rotation is not scheduled and there is no overlap window for a graceful
rollover.

### S6 — Android backup/exfiltration settings

Evidence: `AndroidManifest.xml` had `allowBackup=false` and
`usesCleartextTraffic=false`, but no `fullBackupContent` or
`dataExtractionRules`. Android 12+ separates cloud backup from device-to-device
transfer, and OEM transfer tools can behave differently.

Fix:

- `res/xml/backup_rules.xml` excludes root/file/database/sharedpref/external
  for pre-31 backup.
- `res/xml/data_extraction_rules.xml` excludes the same domains for both
  `cloud-backup` and `device-transfer`.
- Manifest references both, keeping `allowBackup=false` and no cleartext.

Residual: a rooted device or a full filesystem image still contains the app's
private files. Keystore-wrapped preferences are not portable, but cached
documents are plaintext.

### S7 — unpair residue

Evidence: `Repository.unpair()` deleted the host row and cleared the token, but
`FileStore` cache/offline/journal/copies and `.part` files were untouched.

Fix: `FileStore.clearAll()` deletes the four document directories and recreates
them; `unpair()` calls it after clearing the token. This removes cached
documents, offline pins, journals, conflict copies and partial downloads.

Residual: files already exported through the system share sheet or saved by a
third-party viewer are outside the app sandbox and cannot be recalled.

### S8 — corrupt host database blocked startup

Evidence: `db::db()` called `Db::open(...).unwrap_or_else(panic)`. Schema
creation/migration errors and SQLite corruption both ended the process. There
was no backup or quarantine.

Fix: `Db::open_resilient` recognises the SQLite corruption phrases
(`database disk image is malformed`, `file is not a database`) and only those.
It renames the DB and its `-wal`/`-shm` siblings to
`docworkspace.db.corrupt-<ms>*`, logs that shares/versions/devices must be set
up again, and opens a fresh index. Permission, lock and disk-full errors are
returned unchanged, because renaming would destroy recoverable state without
fixing the cause.

Test: `db::tests::corrupt_database_is_quarantined_and_recreated` writes a
non-SQLite file, opens it through the resilient path, checks the fresh schema
and exactly one archived copy, and drops the connection before cleanup.

Residual: the fresh DB has no roots, version rows, ops, devices or pairing
sessions. It does **not** re-add shares automatically. Documents and identity
are untouched; phones must re-pair because their token hashes were in the lost
DB. Version backup files under `backups/` remain on disk but are no longer
referenced.

### S9 — internal error detail

Evidence: roots/create/apply/op-query and some write failures formatted the full
anyhow chain into the HTTP body. A Windows error can contain an absolute path.

Fix: log the full chain locally with `eprintln!`, return a fixed sentence and a
stable machine code. `classify_write_error` no longer forwards
`io.to_string()`; unknown errors become "the PC could not write this file".
`CONFLICT_COPY_FAILED` logs and returns a generic reason. `/v1/tree` was already
sanitised.

Residual: local console logs still contain paths; they are visible to the
Windows user, who already has access.

## 3. Controls that held up

These were reviewed and did not need a change:

- **TLS.** rustls with TLS 1.3 + 1.2, no client auth, ALPN HTTP/1.1; the phone
  uses a custom `SSLContext` with a leaf-certificate pin and deliberately
  disables hostname verification because the pin is the identity. Android
  blocks cleartext at the manifest.
- **Token storage.** 256-bit random token, returned once, SHA-256 hashed at
  rest, compared by hash lookup; revocation clears `token_hash` and the device
  is rejected. Tokens are never logged or placed in the QR code.
- **Pairing.** Exactly six digits, five-minute expiry, single use, protocol
  major check, failure window and 429 lock. Successful pairing clears failures.
- **Authorisation.** Every data route re-checks device, pause and per-resource
  grants on the host. UI filtering is not the control.
- **Path containment.** `validate_rel` rejects absolute paths, `..`, NUL and
  non-normal components; reads canonicalise and check the canonical root;
  writes canonicalise the parent; creates use create-new/hard-link semantics.
- **Write integrity.** Intent ledger, base revision/hash proof, fsync of temp
  and directory, hash re-check before replace, version backup, `ReplaceFileW`
  to preserve ACLs, conflict copy on external modification.
- **Local credential protection.** Windows private key is DPAPI-sealed; Android
  uses `EncryptedSharedPreferences` with `MasterKey` AES-256-GCM and
  AES-256-SIV key encryption. No secrets in Room or plain files.
- **Transport limits.** 64 MiB whole-body cap, bounded streamed ranges for
  large downloads, 10-second TLS handshake timeout, 5 s SQLite busy timeout,
  streamed download hashing.
- **No cloud surface.** No analytics, telemetry, crash uploader, relay or
  account service is present in the code or manifest.

## 4. Verification performed

All commands were run on this Windows machine on 2026-12-01.

| Check | Command | Result |
| --- | --- | --- |
| Rust formatting | `cargo fmt` in `apps/windows/src-tauri` | exit 0 (no diff reported by the command) |
| Host tests | `cargo test --lib` in `apps/windows/src-tauri` | **11 passed, 0 failed** |
| Android compile + unit tests | `gradlew.bat :app:compileDebugKotlin :app:testDebugUnitTest` | **BUILD SUCCESSFUL**, **119 tests, 0 failures, 0 errors** |
| Manifest/resource link | included in the Gradle task (`processDebugManifestForPackage`, `processDebugResources`) | succeeded |

The host test `protocol_tests::host_protocol_end_to_end` is the reproducible
security test for the network boundary. It starts from an isolated
`DOCWORKSPACE_DATA_DIR`, pairs two devices, and covers:

- unauthenticated `/v1/roots` → 401;
- wrong pairing code → `PAIRING_CODE_INVALID`;
- second-device query of the first device's op → `NOT_FOUND`;
- second-device reuse of that op id through `/v1/ops` → `REJECTED /
  OP_ID_REUSED`;
- a denied root absent from `/v1/roots` and 403 from `/v1/tree`;
- per-device conflict lists;
- revoking a device makes its token fail;
- stale revision, lost acknowledgement, external modification, I/O failure
  terminal state, duplicate op id and crash boundaries;
- path traversal rejection, malformed/unknown requests.

Reproduce:

```bash
cd apps/windows/src-tauri
cargo test --lib

cd ../../android
./gradlew :app:compileDebugKotlin :app:testDebugUnitTest
```

The Android suite is local JVM only. It does not start a WorkManager scheduler,
open a Keystore, or perform a TLS handshake.

## 5. Not verified

| Area | Why | Consequence |
| --- | --- | --- |
| Real phone/emulator | No device, emulator or `adb` on this machine | Pairing, camera/QR, Keystore, pin mismatch, WorkManager, force-stop, reboot, Doze and cache eviction are **not** executed |
| Certificate mismatch UI | No second identity/device; no test harness generates a mismatched leaf | The pin logic is inspected and compiled; the mismatch path is not exercised |
| Windows packaged app | Not rebuilt/opened this phase | Host changes are library-test verified; the native window and MSI were not driven |
| Firewall / LAN exposure | No second machine or firewall control | Binding `0.0.0.0` and the actual reachable surface were not probed from another host |
| Storage exhaustion | Not injected on either platform | 64 MiB checks and disk-full classification are code-reviewed, not fault-injected |
| Simultaneous symlink race | Requires a local racing attacker | Residual risk accepted; not attempted |
| Dependency CVEs | No audit tool configured | Not assessed |

## 6. Prioritised recommendations

1. **Add a per-source pairing failure bucket** (or a proof-of-work/incremental
   delay) so one LAN host cannot keep the global lock engaged. This is the
   clearest remaining availability weakness.
2. **Decide the token lifetime policy.** Either add explicit expiry with a
   re-pair flow, or state in the product UI that a token is valid until revoked.
   Do not add silent expiry that breaks offline access.
3. **Encrypt local metadata at rest** (SQLCipher or an app-level envelope) if
   the threat model includes a stolen Windows profile. Document the key
   recovery story before shipping it.
4. **Add an address-update/re-discovery path** (mDNS or an editable host URL)
   so a DHCP change does not require re-pairing.
5. **Expose and test certificate rotation** as a deliberate action with a
   "phones must re-pair" confirmation, separate from corruption recovery.
6. **Add a large-file test** at just over `MAX_TRANSFER_BYTES` to keep the
   413 paths pinned, and a JVM test for `PinnedTrustManager` using a generated
   self-signed leaf.
7. **Add a dependency/SBOM gate** to CI when CI exists; the current build is
   local and unsigned for Windows.
