# DocWorkspace — Data and Privacy

Date: 2026-12-01. This document describes what DocWorkspace stores, where it
goes, how long it stays, and what the user can remove. It describes the code in
this repository, not a hosted service.

## 1. Principles

1. **Local by default.** There is no account, cloud sync, relay, analytics,
   crash reporting or telemetry. Document bytes move only between the paired PC
   and phone.
2. **Collect only what the pairing and sync need.** The host knows a device id,
   a display name, a token hash, pairing/last-seen times and access grants. It
   does not collect contacts, location, advertising id, usage analytics or
   device hardware identifiers.
3. **The phone is a copy, the PC is the source of truth.** Android caches only
   documents the user browses or explicitly keeps offline. Losing the phone does
   not lose the PC's documents.
4. **The user controls access.** Approving a share, pausing it, denying one
   device, revoking a device and unpairing are the privacy controls. Removing a
   share removes its access; revoking a device invalidates its token.
5. **No silent retention beyond the product's needs.** Version history, activity
   and caches have explicit caps and cleanup paths (Section 5).

## 2. Data inventory

### 2.1 On the Windows host

Location: `%APPDATA%\DocWorkspace` by default, or `DOCWORKSPACE_DATA_DIR` when
set (the tests and portable runs use an isolated directory).

| Data | Form | Purpose | Protection |
| --- | --- | --- | --- |
| `host_identity.json` | Host id, display name, certificate, DPAPI-sealed private key | TLS identity and pairing fingerprint | Private key sealed with Windows DPAPI for the current user; file inherits `%APPDATA%` ACLs |
| `docworkspace.db` | SQLite: roots, files, versions, ops, devices, pairing sessions, conflicts, per-resource grants | Index, access control, audit and recovery | Plaintext SQLite under the user's profile; WAL + `synchronous=FULL`; no application encryption |
| `docworkspace.db-wal`, `-shm` | SQLite journal files | Crash recovery | Same directory/ACLs; may contain recent rows |
| `backups/` | Version snapshots, capped at 20 per file, only for files ≤ 8 MiB | Restore/version history | Plaintext under `%APPDATA%` |
| Conflict copies | `name (conflict …).ext` beside the document | Preserve both sides of an external edit | Plaintext in the user's approved folder, with the folder's ACLs |
| `docworkspace.db.corrupt-<ms>*` | Quarantined database after corruption | Forensic/recovery | Plaintext; created only when corruption is detected |

The database contains document **metadata**: absolute root paths, relative
paths, names, sizes, hashes, revisions, timestamps and the operation ledger.
It does not contain document bytes; the bytes remain in the user's folders.

The host **does not** store the plaintext device token. It stores
`sha256(token)` and can only verify a presented token.

### 2.2 On Android

The app's private directory is
`/data/data/com.docworkspace.app/` (or the equivalent per-user path).

| Data | Form | Purpose | Protection |
| --- | --- | --- | --- |
| `shared_prefs/docworkspace_secure.xml` | Device id, per-host bearer token, storage quota | Authentication and settings | `EncryptedSharedPreferences` backed by an Android Keystore AES-256-GCM master key; keys AES-256-SIV, values AES-256-GCM |
| Room database | Host, cache index, drafts, outbox, conflicts | UI state and durable sync | App sandbox; plaintext database; no backup/transfer |
| `files/docworkspace/cache/` | Downloaded copies of browsed documents | Fast reopen | App sandbox; plaintext; evictable |
| `cache/thumbs/` | Small derived JPEG image previews, revision-scoped and capped at 24 MiB | Visual file rows without downloading originals | App sandbox/cache; plaintext derived representation; deleted on unpair; never authoritative document bytes |
| `files/docworkspace/offline/` | Copies the user pinned for offline use | Offline reading/editing | App sandbox; plaintext; protected from automatic eviction |
| `files/docworkspace/journal/` | Recoverable editor journals | Recover unsaved text after process death | App sandbox; plaintext; cleared on unpair |
| `files/docworkspace/local-copies/` | "Keep both" copies | Conflict resolution | App sandbox; plaintext; cleared on unpair |
| `*.part` files | In-progress download | Atomic promotion | App sandbox; deleted on failure/unpair |
| `shared_prefs/docworkspace.xml` | `sync_paused`, UI preferences | Behaviour | App sandbox; no document content |

Android stores the host address and certificate fingerprint in the Room
database. A fingerprint is public identity material; the token is the secret.
The manifest sets `android:allowBackup="false"`,
`android:usesCleartextTraffic="false"`, and explicit exclusions in
`res/xml/backup_rules.xml` and `res/xml/data_extraction_rules.xml`.

### 2.3 On the wire

| Data | Direction | Protection |
| --- | --- | --- |
| Pairing code, device id/name | Phone → PC, HTTPS | TLS 1.2/1.3; code expires in 5 minutes and is single-use |
| Token | PC → phone once, then phone → PC on every request | TLS; host stores only a SHA-256 hash; phone stores it Keystore-wrapped |
| Host id/name/fingerprint/port | PC → phone (`/v1/health`, pair response) | TLS; public identity material |
| Root/tree/file metadata | PC → phone | TLS; filtered by device access |
| Document bytes | Both directions | TLS; host/phone hash verification; 64 MiB ceiling |
| Op id, revision, content | Phone → PC | TLS; idempotent ledger; scoped to the creating device |

No document content is sent to a third party. The only optional handoff is the
user opening a downloaded file in a system viewer or sharing it through the
Android share sheet; that is an explicit user action and the receiving app's
privacy policy then applies.

## 3. Data flows and purposes

| Purpose | Data | Legal/product basis |
| --- | --- | --- |
| Pair a phone | Code, device id, device name, token | User action; code shown by the PC user |
| Authenticate | Token (hashed at host) | Necessary for access control |
| Browse and edit | File metadata and bytes for approved shares | User-approved share |
| Resolve conflicts | Base revision/hash, both versions, device id | Data integrity; user can inspect both copies |
| Recover after a crash | Op ledger, temp files, versions, journals | User expectation that an acknowledged save survives |
| Show devices/activity | Device name, last seen, op result | User visibility and revocation |

There is no secondary use, profiling, advertising or automated decision-making.

## 4. Who can see what

| Viewer | Can see |
| --- | --- |
| Windows user | Everything in their profile and approved shares; can revoke devices and remove shares |
| Other Windows users | Only what NTFS ACLs allow; `%APPDATA%` is normally per-user |
| Paired phone | Only roots granted to that device, their metadata, and content it requests; not another device's conflicts or op results |
| Unpaired LAN host | `/v1/health` identity metadata; everything else returns 401 |
| Revoked device | 401 `DEVICE_REVOKED` on every route; its token hash has been cleared |
| Third-party viewer/share target | Only the file the user explicitly hands to it |

The host filters roots, tree, metadata, content, ops query and conflicts by
device. The Android UI also hides denied items, but the host is the control.

## 5. Retention and cleanup

### Host

| Item | Retention | Cleanup |
| --- | --- | --- |
| Pairing sessions | 5 minutes; single use | New session creation deletes used and expired sessions; a used session is also marked `used_at` immediately |
| Device rows | Until the user revokes; revoked rows remain visible with `revoked_at` and an empty token hash | Revoke keeps the audit row; a fresh pair of the same device id replaces it |
| Ops ledger | Indefinite (needed for lost-ack recovery and Activity) | No automatic purge; Activity displays the latest 20 |
| Version snapshots | Latest 20 per file, files ≤ 8 MiB | Pruned on each save/delete; older files removed from disk and DB |
| Conflict copies | Until the user resolves/removes them | Conflict row is acknowledged; the copy is a normal file the user can delete |
| Quarantined DB | Until the user deletes it | Manual; documented in the recovery guide |
| Activity | Latest 20 displayed | Underlying ops remain; no UI export |

### Android

| Item | Retention | Cleanup |
| --- | --- | --- |
| Token | Until unpair/revoke | `unpair()` removes it; host revoke makes it unusable |
| Cache copies | Until the user clears them or the entry is replaced | The storage quota refuses new downloads; Storage screen "clear cached files" evicts least-recently-used unpinned copies. There is no automatic age-based eviction. |
| Derived image thumbnails/viewer previews | Until revision replacement, cache pressure, unpair, uninstall or OS cache clearing | Bounded at 24 MiB; cleanup can evict them; unpair deletes them explicitly |
| Offline/pinned copies | Until unpinned or unpaired | Explicit unpin; `clearAll()` on unpair |
| Journals | Until saved/discarded or unpaired | Cleared on successful save/unpair |
| Outbox | Until applied/rejected/discarded | Cleared on unpair |
| "Keep both" copies | Until the user removes them or unpairs | Cleared on unpair |
| Room rows | Until unpair/uninstall | `unpair()` clears host, cache, drafts, outbox and conflict rows |

Unpair is the in-app privacy boundary: it removes the token and every
app-private document copy, derived thumbnail/viewer preview, journal and partial file. It does not and cannot remove
files the user previously exported to another app, nor files in a third-party
viewer's cache.

## 6. Security of stored data

- **Host private key:** DPAPI-sealed; readable only by the same Windows user on
  the same machine/profile. A profile reset or machine change loses it, which
  triggers identity rotation and re-pairing.
- **Device token:** Keystore-backed on Android; hash-only on the host. A copied
  encrypted preference file is not usable without the device's Keystore key.
- **Documents and metadata:** not encrypted by DocWorkspace at rest. They rely
  on the OS account/sandbox and NTFS/Android permissions. A stolen unlocked
  phone, a rooted phone, or a compromised Windows account can read them.
- **Backups:** Android backup and device transfer are explicitly excluded.
  Windows backups are the user's responsibility; `%APPDATA%` and the approved
  folders may be included in a Windows backup or OneDrive sync if the user
  configured that.
- **Logs:** no token or document body is logged. Transport errors may include an
  exception class/message; host `eprintln!` diagnostics can include local paths
  and are visible to the Windows user.

## 7. User controls

| Control | Effect |
| --- | --- |
| Approve a folder/file | Creates an index and a grant; no content is copied to the host DB |
| View-only share | Phone can read/download; writes are rejected |
| Pause a share | Hides it from every device and refuses reads/writes without deleting the index |
| Deny one device | Per-resource `allowed = 0`; other devices keep access |
| Revoke a device | Token hash cleared; that device gets 401 on every route |
| Remove a share | Removes the grant/index; documents remain on disk |
| Unpair (phone) | Deletes token and all app-private copies; server-side device row remains until revoked/removed |
| Clear cached files (phone) | Evicts derived thumbnails/viewer previews and least-recently-used non-pinned cached copies; keeps offline pins, drafts and queued edits. |
| Delete a document | Host records a version (≤ 8 MiB) where possible; the file is removed from the share |

## 8. What is deliberately absent

- No account, email, phone number or contact access.
- No analytics, crash reporting, advertising id or attribution SDK.
- No cloud backup of documents or credentials.
- No location, camera roll, microphone or contacts permission. The camera is
  used only to scan the pairing QR, if the user chooses that path.
- No document content in notifications.
- No server-side copy of the phone's cache, drafts or conflict copies.

## 9. Gaps and honest limits

| Gap | Consequence | Mitigation status |
| --- | --- | --- |
| Host DB and Android Room/cache are plaintext | A stolen profile/device image exposes metadata and cached documents | OS ACLs/sandbox only; encryption is a recommendation, not implemented |
| No UI "delete all host data" | Removing `%APPDATA%\DocWorkspace` is a manual step | Documented in `RECOVERY_STRATEGY.md`; deleting the folder also removes identity and pairings |
| No activity/ops purge | The ops ledger and old rows grow indefinitely | Latest 20 only in UI; DB can be reset manually |
| No data export | Users cannot export metadata/history from the app | Documents are already normal files; version copies are in `backups/` |
| No privacy policy text in-app | The local-only design is not explained in the product | This document is the source; product copy should link/summarize it |
| Token has no expiry | A stolen token remains valid until revocation | Documented; revocation is the control |
| Third-party viewer handoff | The receiving app may upload or retain the file | Explicit user action; outside DocWorkspace's control |

## 10. Incident handling

If a phone is lost:

1. On Windows, open **Devices**, select the phone and **Revoke**. This clears
   the token hash; the phone receives 401 on its next request and cannot read
   anything further.
2. If the phone was unlocked, treat every document it had cached as disclosed.
3. If the PC profile may also be compromised, rotate the host identity by
   moving `host_identity.json` aside and restarting (the app archives/regenerates
   on corruption; an operator can do the same deliberately), then re-pair
   trusted phones. Deleting `%APPDATA%\DocWorkspace` removes the DB, identity,
   versions and pairings; documents in approved folders are untouched.
4. Review the ops ledger/Activity for writes from the lost device before
   revocation.

There is no remote wipe. Revocation stops future access; it cannot delete
copies already on the phone or exported from it.
