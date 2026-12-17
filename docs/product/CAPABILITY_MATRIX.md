# Capability matrix — what exists, what works, what is missing

Legend: **Works** = verified by execution in this repository (test or real device);
**Partial** = implemented but limited, or verified only on one side;
**Absent** = no implementation; **Broken** = implemented and known to fail.

Verified 2026-12-08 on: Windows release binary `app.exe` (Tauri, embedded assets), Redmi 9C
(`M2006C3MII`, Android 10, debug APK), host `192.168.71.34:47821`.

## 1. Reach and identity

| Capability | Windows | Android | Evidence |
| --- | --- | --- | --- |
| Host service on a port range | **Works** (47821–47840, TLS 1.3, ALPN http/1.1) | — | `server.rs`, live `/v1/health` |
| Pairing with 6-digit code | **Works** (expiry, single use, lockout after failures) | **Works** | `pair()` in `server.rs`; `OnboardingScreen` |
| Token authentication | **Works** (only SHA-256 hash stored) | **Works** | `devices.token_hash` |
| Certificate pinning | **Works** (self-signed, SANs, pinned fingerprint) | **Works** (`PinnedTrustManager`) | `integration_journey.rs` refuses a wrong pin |
| Post-quantum key exchange | **Works** (X25519MLKEM768 negotiated; test asserts the real group) | **Absent** (no PQ provider in the Android client) | `server::pq_tests` |
| LAN access | **Works** | **Works** | Whole product runs on this |
| Remote access (different network) | **Absent** | **Absent** as a product feature; address is now editable, so a mesh VPN works manually | `Repository.updateHostAddress` |
| Relay / NAT traversal | **Absent** | **Absent** | — |
| Connection state shown truthfully | Partial (status view) | **Partial** — `Connected` reflects the last health check, not a live channel | `AppController.checkConnection` |
| Device revocation | **Works** (`revoke_device`) | UI shows the result | `commands.rs` |
| Device rename | **Works** | — | `rename_device` |

## 2. Filesystem

| Capability | Windows | Android | Evidence |
| --- | --- | --- | --- |
| Authorize a folder | **Works** | — | `add_folder` |
| Authorize a single file | **Works** | — | `add_files` |
| Browse live remote tree | **Works** (`/v1/tree`) | **Works** (each folder is a request) | `Repository` line 182 |
| Breadcrumbs / navigation | **Works** | **Works** | `BrowseScreen` |
| Search | Filter of the current folder | **Partial** — filters only the loaded list; no filesystem-wide search | `BrowseScreen` line 443 |
| Sorting / filtering | **Works** | **Partial** (type filter chips) | `BrowseScreen` |
| Create file / folder (folder share) | **Works** | **Works** | 140 JVM tests; `queueCreateFile` |
| Create in a single-file share | Refused correctly (`NOT_A_FOLDER`) | **Fixed 2026-12-08**: button disabled + explanation | device screenshot; outbox row |
| Rename | **Works** (`rename_entry`) | **Absent** (no protocol op) | — |
| Move | **Works** (`move_entry`) | **Absent** | — |
| Copy / duplicate | **Absent** | **Absent** | — |
| Delete | **Works** (`delete_entry`, host-side) | **Absent** from the phone protocol | — |
| Multi-select / bulk | **Absent** (single-item) | **Absent** | — |
| Upload from phone | — | **Absent** (no `ACTION_OPEN_DOCUMENT`) | grep found none |
| Download to phone storage | — | **Partial** — bytes land in the app cache, not in a user-chosen folder | `Repository.download` |
| Hidden/system files | Policy in `index.rs` | Inherited | — |
| Large directories | Pagination on the host? **No** — full listing per folder | Loads whole listing | `/v1/tree` |
| Path traversal / symlink escape | **Works** (`paths::validate_rel`, canonical checks) | n/a | `paths.rs`, `protocol_tests` |

## 3. Editing and formats

| Capability | Status | Notes |
| --- | --- | --- |
| Text / Markdown / JSON / CSV / HTML / code editing | **Works** | Compose editor, 1,512 lines, with markdown preview and editor tools |
| Images / PDF preview | **Partial** | Local copy handed to the system viewer via `FileProvider` (read-only) |
| Office formats (`docx`, `xlsx`) | **Absent** | No handoff-with-write-back |
| Preview-only formats | **Absent** as a registry | No capability registry exists |
| Remote Windows application control | **Absent** | Not implemented; research only |
| Concurrent edit detection | **Works** | `BASE_REV_MISMATCH` → conflict, both versions kept |
| Save verification | **Works** | Host hashes bytes; packaged-app test compares file on disk |

## 4. Sync, versions, recovery

| Capability | Status | Evidence |
| --- | --- | --- |
| Durable outbox with states | **Works** | `outbox(state, attempts, lastError)`; `SyncOutcome` tests |
| Idempotent operations | **Works** | `op_id` reuse returns the same file |
| Hash verification on push/pull | **Works** | blake3 + sha256 headers |
| Resumable transfers | **Works** | Binary imports and replacements above 40 MiB resume from host-confirmed bytes; downloads above 64 MiB use ranged chunks, fsynced progress and end-to-end SHA-256 |
| Whole-share mirror (download all) | **Works** | `MirrorEngine`, `mirrors` table |
| Windows → phone change detection | **Partial** | On demand, plus periodic sync; no push channel |
| Version history | **Works on Windows** (20 revisions/file, blake3, restore) | `versions`, `prune_versions`, `restore_version` |
| Version history on phone | **Works** | Android lists/previews/restores verified host versions |
| Backup of snapshots | **Partial** — snapshots are local files, **plaintext**, never off-device | `data/backups/<file_id>/` |
| Restore a revision | **Works** (Windows) | Verified in packaged app |
| Corrupt DB quarantine | **Works** | `db::tests` |
| Crash-safe op application | **Works** | `recovery.rs`, failure suite |

## 5. Trust boundaries and sharing

| Capability | Status |
| --- | --- |
| Per-root access mode (EDIT/VIEW) | **Works**, enforced on the host |
| Per-device root grants | **Works** (`resource_devices`) |
| Pause a root | **Works** |
| Audit log of operations | **Partial** — `ops` + `conflicts` rows; no user-facing audit view on Android |
| Rate limiting of operations | **Absent** (only pairing attempts are limited) |

## 6. The honest summary

- **Strong:** identity and pinning, operation ledger, hashes, conflict preservation, revision
  snapshots, crash recovery, the text editor, the packaged Windows app's save path.
- **The product-defining gap:** reach beyond the LAN, and phone-side file management parity
  (rename, move, delete, multi-select, upload, search).
- **The trust gap:** version history and backup exist but are invisible from the phone, and snapshots
  are not encrypted — do not imply otherwise.
