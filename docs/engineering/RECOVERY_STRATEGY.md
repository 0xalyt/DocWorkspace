# DocWorkspace — Recovery Strategy

Date: 2026-12-01. What survives each failure, what the apps do automatically,
and the exact steps a person can take when automatic recovery is not enough.
No recovery step promises a deadline; local-first software cannot sync while
either side is unavailable.

## 1. Principles

1. **Never guess a write.** A committed operation is finalised only when the
   bytes on disk prove it. If the proof is not there, both copies are preserved
   and the operation is marked `UNKNOWN_RECOVERY`, not silently replayed.
2. **Acknowledged work is durable.** The phone writes an op to Room and flushes
   its journal before showing it as queued; the host commits SQLite with WAL and
   `synchronous=FULL`; file writes go to a temp file, fsync, re-hash, replace,
   fsync the directory.
3. **Documents outlive metadata.** Corrupt host metadata (DB) can be
   quarantined; the files in approved folders are not touched. The cost is
   re-adding shares and re-pairing, not losing documents.
4. **Fail closed on identity.** A changed or unreadable certificate is not
   trusted. The phone requires a new pairing; the host rotates identity and
   archives the old file.
5. **Preserve the other side.** Conflicts and external edits keep both versions
   beside the document rather than overwriting one.

## 2. Failure matrix

| Failure | Detection | Automatic behaviour | Data outcome | Manual step |
| --- | --- | --- | --- | --- |
| Wi-Fi drops / PC unreachable | Connect/read timeout, `IOException` | Op stays `QUEUED`; worker retries later if `waiting` | No loss; unsent bytes stay in the outbox | Retry when back; inspect Sync details |
| PC sleeps / shuts down | Same as above | Same | Same | Wake/start the PC and the app, then sync |
| PC app closed | Connection refused | Same | Same | Reopen DocWorkspace; host must be running |
| Android process killed/crash | Process restart | Room outbox and drafts survive; orphan journal recovery on next start | Queued ops and unsaved text recovered (except the last <500 ms of typing) | Reopen the app; review drafts |
| Android force-stop | OS stopped state | WorkManager and alarms do not run until launch | Everything on disk survives; nothing syncs | Open the app |
| Android reboot | Boot | Eligible WorkManager work persists unless force-stopped | Outbox/drafts survive | Open the app; sync resumes |
| Host process killed / power loss | Restart | WAL recovery; startup recovery inspects INTENT/PREPARING/APPLYING ops | Committed bytes stay; uncommitted temps removed; uncertain ops become UNKNOWN_RECOVERY | Review Activity if an op is UNKNOWN |
| Host DB corrupted | SQLite open/schema error | Quarantine `docworkspace.db*`, create fresh index | Documents intact; shares/devices/versions metadata lost | Re-add shares, re-pair phones; keep `.corrupt-*` for forensics |
| Host identity corrupted | JSON parse/unseal failure | Archive `host_identity.corrupt-<ms>.json`, generate new cert/key | New fingerprint; old pairings invalid | Re-pair every phone; delete the archive if not needed |
| Certificate changed (rotation/reinstall) | TLS pin mismatch | Connection refused with a certificate-specific error | No data sent | Generate a new code on the PC and re-pair |
| PC LAN address changed | Timeouts | None; stored URL is stale | Outbox intact | Re-scan the QR/new address and pair (no discovery exists) |
| Permission denied on write | OS error 5/13/32/33 | Op rejected `PERMISSION_DENIED`; bytes kept | File unchanged; phone copy/draft kept | Close the file in the other app, fix ACL/read-only, Retry |
| Disk full on PC | OS error 39/112/28 | Op rejected `DISK_FULL`; temp removed | File unchanged; bytes kept | Free space, Retry |
| Phone storage/quota full | Pre-download check / write error | Download refused before promotion; `.part` removed | Existing copy/draft kept | Free space or raise quota; Storage → clear cached files |
| File deleted on PC | 410 `DELETED_ON_HOST` or missing index | Phone marks host-deleted; draft preserved | PC file gone (version may exist if ≤ 8 MiB) | Restore a version on Windows, or save a copy under a new name |
| File changed outside DocWorkspace | Pre-write hash differs | Host adopts disk bytes, writes a conflict copy, returns `CONFLICT` | Both versions preserved; new revision | Open the conflict copy; keep one, delete the other |
| Two devices edit from the same base | Revision/hash proof | First commits; second gets a conflict copy | Both preserved | Resolve in the app/Activity |
| Lost ACK (response never arrives) | Phone delivery `AMBIGUOUS` | Queries `/v1/ops/query`; host proves state | No duplicate write | If still UNKNOWN, use Activity → resolve/retry |
| Corrupt cached copy on phone | Refresh hash differs / read fails | Refreshes from PC when online; `.part` verification prevents bad promotion | Bad copy may be readable offline until refreshed | Clear cached files and re-download; drafts are separate |
| Partial download | Process death | `.part` remains only until cleanup; verification happens before promotion | Previous verified copy intact | Retry the download |
| Token revoked / lost phone | 401 `DEVICE_REVOKED` | Sync stops with access error | No data leaves the host | Revoke on Windows; re-pair a replacement |
| DB rows lost but files present | Fresh index after quarantine | Nothing auto re-added | Documents present, not shared | Add the folder again; scan; re-pair |
| Port range occupied | Bind failure | Server retries 1 s → 30 s indefinitely | Host not reachable meanwhile | Close the stale instance or free a port 47821–47840 |

## 3. Mechanisms in detail

### 3.1 Phone: durable intent and journals

- A create/edit is written to Room as an outbox row before it is sent.
- The editor journals text after a short debounce and flushes on stop/close.
  On launch, `recoverOrphanDrafts()` rebuilds a draft whose journal survived
  but whose Room row did not.
- A download goes to a sibling `.part`; the previous verified copy is untouched
  until size and hash checks pass, then `Files.move(..., ATOMIC_MOVE)` (with a
  copy fallback) promotes it.
- `UNKNOWN` is not retried blindly: the engine queries the host by op id.

Limits: a force-stop inside the 500 ms debounce can lose the last words; a
partial `.part` is not resumable; a corrupt cached file can be read offline
until it is refreshed/cleared.

### 3.2 Host: operation ledger and crash proof

- The host records the intent before touching the document: op id, device,
  file/root, base revision, intent hash.
- A write creates a temp file, fsyncs it, re-hashes it, then replaces the target
  (`ReplaceFileW`, preserving ACLs) and flushes the directory.
- On restart, `run_startup_recovery` examines non-terminal ops:
  - if the target holds the intent bytes and the revision agrees, the op is
    **completed**;
  - if the target still holds the original, the op is **rolled back** (row
    deleted) and the phone may retry the same id;
  - otherwise the op is **UNKNOWN_RECOVERY**; all copies are preserved and a
    person must decide.
- Leftover `.dw-*.tmp` files are removed. An unapplied intent is still on the
  phone, so removing the host temp does not lose the user's edit.
- Every op is scoped to its creating device. A second phone cannot query or
  reuse the id (`OP_ID_REUSED`).

### 3.3 Host: metadata recovery

`Db::open_resilient` only quarantines on recognised SQLite corruption
(`database disk image is malformed`, `file is not a database`). It moves the DB
and `-wal`/`-shm` to `docworkspace.db.corrupt-<ms>*`, then creates a fresh DB.
Permission, lock and disk-full failures are not quarantined.

What is lost with a fresh DB: approved roots, file ids, revisions, version rows,
ops, devices and pairing sessions. What remains: all documents in their folders,
all files under `backups/`, and `host_identity.json`. Version copies are
orphaned until a new save creates history; they can be recovered manually from
`%APPDATA%\DocWorkspace\backups`.

### 3.4 Host: identity

A corrupt/unsealable `host_identity.json` is archived, not used. A new
certificate/key is generated and the host requires re-pairing. If the old file
is later recoverable, restoring it would return the old fingerprint, but the
phones already re-paired to the new identity; choose one identity deliberately
rather than swapping back and forth.

### 3.5 Host: server and scans

- The server retries binding every 1 s, doubling to 30 s, indefinitely. It does
  not fall back outside 47821–47840.
- A 2-second post-launch scan (then every 60 s) reconciles external changes.
  `scan_roots_if_idle` avoids stacking scans on a large tree.
- There is no filesystem watcher and no automatic app restart after reboot.

## 4. Runbooks

### A. Phone says the PC is unreachable

1. Confirm DocWorkspace is open on Windows (not just installed) and the PC is
   awake.
2. Confirm both are on the same network/VPN and the Windows firewall allows the
   app's port range.
3. On Windows, check **Connection details** for the current address/port.
4. If the PC's LAN address changed, the stored phone URL is stale. Generate a
   new pairing code and re-pair (there is no discovery/address edit).

### B. Re-pair after a certificate change

A new fingerprint means a new identity (reinstall, reset, deleted identity,
corruption rotation).

1. On Windows, open **Devices**, revoke the old phone entry.
2. Generate a new pairing code.
3. On Android, choose **Pair with your PC**, scan the new QR or type the address,
   code and 64-hex fingerprint.
4. Confirm the Devices list shows the new `paired_at`.

The phone's old cached documents remain until unpair; unpair removes them.

### C. Lost or stolen phone

1. Windows → **Devices** → select the phone → **Revoke**. The stored token hash
   is cleared; every request returns 401.
2. Review **Activity** for writes from that device.
3. Treat every document the phone had cached or pinned as disclosed.
4. If the phone was unlocked and the PC profile may be compromised, rotate the
   host identity (Section 4E) and revoke all devices.
5. There is no remote wipe.

### D. Host DB corruption

1. On next launch the app logs the quarantine and starts with a fresh index.
   If it cannot start, check the console/log for the first error.
2. Do **not** delete `docworkspace.db.corrupt-*` before deciding whether it is
   needed for forensics. SQLite's `.recover` may salvage rows.
3. Re-add each approved folder/file, scan, and confirm files are present.
4. Re-pair each phone (tokens were in the lost DB).
5. Version history in `backups/` is still on disk. It is not re-linked
   automatically; restore a file manually if needed.

### E. Full host reset (keep documents)

1. Quit DocWorkspace.
2. Move `%APPDATA%\DocWorkspace` aside (do not delete it until the new setup
   works). This removes DB, identity, versions and pairings.
3. Relaunch. A new identity is created.
4. Re-add shares, scan, re-pair phones.
5. Copy any wanted version files out of the old `backups/` folder manually.

Approved documents are never inside `%APPDATA%`; they are not removed by this
step. Deleting the app does not delete them.

### F. Stuck / UNKNOWN operation

1. Open Windows **Activity** and find the op; it names the document, device and
   reason.
2. If the phone still holds the edit, use **Retry** on the phone with the same
   op id (idempotent for that device).
3. If the host reports `UNKNOWN_RECOVERY`, compare the document and the conflict
   copy. Keep the correct bytes; do not delete the DB.
4. If the phone shows a conflict, choose/rename the copy; both are ordinary
   files.

### G. Restore a previous version

1. Windows → document → **Version history** (latest 20, files ≤ 8 MiB).
2. **Restore** creates a new revision; it never moves history backwards or
   deletes the current copy.
3. If the file is larger than 8 MiB or has no version, recover it from the
   user's own backup system.

### H. Phone cache looks wrong

1. **Storage → Clear cached files** evicts unpinned copies; offline pins, drafts
   and queued ops are protected.
2. Reopen the document to download and verify a fresh copy.
3. If a draft is involved, do not unpair; unpair deletes drafts and outbox rows.

### I. Disk full / permission denied

- PC: free space or fix the file's read-only/ACL state, then Retry. The op stays
  rejected with its bytes on the phone until retried or discarded.
- Phone: free space or raise the quota. A download is refused before it
  overwrites the last verified copy.

### J. Port range occupied

Close the stale DocWorkspace instance or whatever holds 47821–47840. The server
retries automatically; there is no need to reinstall. If it still cannot bind,
the window shows an unavailable/starting state rather than pretending to serve.

## 5. What recovery cannot do

- Recover text typed in the last <500 ms before a force-stop.
- Resume an interrupted download from a byte offset.
- Recover a document deleted on the PC when it was > 8 MiB or had no version
  snapshot.
- Re-link version history after a DB quarantine automatically.
- Reach a sleeping/closed PC or a phone that Android has force-stopped.
- Find a PC whose LAN address changed without a new pairing.
- Undo an export to a third-party viewer or share target.
- Recover a token from the host: only the hash exists.

## 6. Verification

| Check | Evidence | Result |
| --- | --- | --- |
| Startup recovery arithmetic | `protocol_tests::host_protocol_end_to_end` crash-boundary cases | Passed |
| Lost ACK / duplicate op | Same protocol test; op query and replay assertions | Passed |
| External modification / conflict copy | Same protocol test | Passed |
| Terminal I/O failure | Same protocol test (directory where file should be) | Passed |
| DB corruption quarantine | `db::tests::corrupt_database_is_quarantined_and_recreated` | Passed |
| Android retry classification | `SyncRetryTest`, `SyncOutcomeTest`, 119 JVM tests total | Passed |
| Real force-stop/reboot/PC shutdown/cert mismatch | No device/emulator/second host | **Not executed** |
| Native Windows process kill during a write | No fault-injection harness in the packaged app | **Not executed**; library tests cover the state machine |

## 7. Residual risks

| Risk | Why it remains | Mitigation |
| --- | --- | --- |
| Metadata loss on DB quarantine | Fresh index has no shares/devices/versions | Documents untouched; runbook D; backups folder kept |
| Re-pair requirement after identity rotation | Pin is the identity; no graceful rollover | Runbook B; deliberate rotation in the future |
| No address discovery | DHCP change breaks the stored URL | Runbook A; mDNS/address edit is future work |
| Crash inside the editor debounce | Force-stop bypasses `ON_STOP` | Journal after ~500 ms; no stronger guarantee without writing every keystroke |
| Corrupt offline cache | No local re-hash on open | Refresh when online; clear cache; `.part` verification stops bad downloads |
| Untested on hardware | No Android device/emulator | The matrix states what is designed vs observed; validate on a device before release |
| No automatic backup of the host DB | The DB is metadata, not documents | User backup of `%APPDATA%`; version files in `backups/` |
