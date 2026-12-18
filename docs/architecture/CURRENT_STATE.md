# Current state — what is actually built

Snapshot 2026-12-08, commit `5699252`. Everything below was read from source or measured on this
machine. Nothing is described as working without a pointer to evidence.

## 1. Components

```
┌────────────────────────── Windows PC (source of truth) ──────────────────────────┐
│  Tauri 2 shell (productName DocWorkspace, v1.1.0, targets=msi)                   │
│  ├── React/TS UI            apps/windows/src  (6 views, ~? LOC, dist embedded)    │
│  ├── Rust core              apps/windows/src-tauri/src  (10,263 LOC)             │
│  │   ├── axum HTTPS server  /v1/* on 47821–47840, TLS1.3, certificate pinning    │
│  │   ├── index/ops/recovery  filesystem index, op ledger, crash recovery         │
│  │   ├── db (rusqlite)      %APPDATA%\DocWorkspace\docworkspace.db (WAL)         │
│  │   └── identity/secure_store  host key + DPAPI-sealed identity                 │
│  └── data/backups/<file_id>/<rev>  revision snapshots (plaintext)                │
└──────────────────────────────────────────────────────────────────────────────────┘
                    ▲ TLS 1.3, pinned, token auth, JSON + bytes
                    │ reachable route list: LAN first, private/custom routes when configured
┌──────────────────────────────────────────────────────────────────────────────────┐
│  Android (Kotlin/Compose, 14,510 LOC)                                            │
│  ├── net/       HostApi (OkHttp?), PinnedTrustManager, HostFailure classification │
│  ├── data/      Room: hosts, cache_entries, drafts, outbox, conflicts, mirrors    │
│  ├── sync/      SyncEngine (outbox), MirrorEngine (share/folder-scope download)          │
│  └── ui/        18 files: Onboarding, Home, Browse, Editor, Offline, Conflicts,   │
│                 Storage, Settings, MirrorSheet, CreateSheet, Components, Icons    │
└──────────────────────────────────────────────────────────────────────────────────┘
```

## 2. Protocol (HTTP/1.1 over pinned TLS, JSON)

| Method | Path | Purpose |
| --- | --- | --- |
| GET | `/v1/health` | app, proto_version, host_name, host_id, port, fingerprint |
| POST | `/v1/pair` | 6-digit code → device token (SHA-256 stored) |
| GET | `/v1/roots` | authorized shares (file or folder, EDIT/VIEW, paused) |
| GET | `/v1/tree?root_id&dir` | one folder's entries; optional `limit`/`after` pagination, with live first pages and bounded snapshot continuations |
| GET | `/v1/folder-stats?root_id&dir` | bounded recursive folder count/size metadata; links are never followed and partial counts are explicit lower bounds |
| GET | `/v1/index-state?root_id[&since&wait_ms]` | tiny share freshness aggregate plus monotonic epoch; optional bounded long-poll |
| GET | `/v1/files?root_id&dir[&after]` | flattened file list in stable path-cursor pages |
| GET | `/v1/file/:id` | metadata |
| POST | `/v1/files/meta` | batched metadata for up to 500 cached files; present, missing and unavailable stay distinct |
| POST | `/v1/files/content-batch` | bounded small-file content bundle for mirror copies: ≤100 files, ≤256 KiB each, ≤4 MiB payload, per-file authorization and hashes |
| POST | `/v1/search` | bounded share-wide name/path plus UTF-8/PDF/Office Open XML content search with snippets, unreadable-extraction and index-completeness truth |
| GET | `/v1/file/:id/download-info` | streaming integrity proof for ranged large download |
| GET | `/v1/file/:id/thumbnail` | bounded host-rendered JPEG row/single-image preview for supported images; hash-checked, revision-headed, never authoritative document bytes |
| GET | `/v1/file/:id/content` | bytes, hash headers; whole response ≤64 MiB, bounded byte ranges above it |
| POST | `/v1/ops` | replace_content / create_file / create_folder / rename / move / copy / delete; small binary payloads |
| POST/PUT/DELETE | `/v1/uploads*` | resumable binary create staging; fsync-confirmed chunks, completion folds into normal ops |
| POST | `/v1/replacement-uploads` | resumable binary replacement initiation carrying immutable file/base-revision intent |
| POST | `/v1/ops/query` | settle an ambiguous op by id |
| GET | `/v1/file/:id/versions` | retained version metadata for one authorized file |
| GET | `/v1/version/:id` | bounded version content |
| POST | `/v1/version/:id/restore` | idempotent version restoration with collision protection |
| GET | `/v1/recovery/deleted` | restorable deleted-file inventory |
| DELETE | `/v1/recovery/deleted/:id` | explicit purge of one deleted-file recovery copy |
| GET | `/v1/recovery/folders` | restorable whole-folder recovery inventory |
| POST | `/v1/recovery/folders/:id/restore` | staged whole-folder restore to the original path |
| DELETE | `/v1/recovery/folders/:id` | explicit purge of one whole-folder recovery copy |
| GET | `/v1/conflicts` | host-side conflicts (bare JSON array) |

## 3. Data model

Host (`docworkspace.db`):

| Table | Columns |
| --- | --- |
| `roots` | id, path, name, created_at, kind(file/folder), access_mode, recursive, paused, granted_at, verified_at |
| `files` | id, root_id, rel_path, name, size, rev, content_hash, mtime, deleted, updated_at |
| `file_text` | FTS5 file_id/content/extract_status rows for searchable UTF-8, PDF, DOCX, XLSX and PPTX text; removed on delete/unshare |
| `versions` | id, file_id, rev, content_hash, size, path, created_at, device |
| `ops` | op_id, device_id, file_id, base_rev, state, intent_hash, new_rev, new_hash, conflict_file_id, error, detail, kind, root_id, dir_path, name, timestamps |
| `devices` | device_id, name, token_hash, paired_at, last_seen_at, revoked_at |
| `pairing_sessions` | id, code, expires_at, used_at |
| `conflicts` | id, op_id, file_id, conflict_file_id, device_id, reason, acknowledged_at |
| `resource_devices` | root_id, device_id, allowed |

Phone (Room):

| Table | Columns |
| --- | --- |
| `hosts` | id, name, baseUrl, routes, routeMeta, hiddenRoutes, manualRoutes, fingerprint, pairedAt |
| `cache_entries` | fileId, hostId, rootId, relPath, name, size, rev, contentHash, localPath, cachedAt, lastAccess, pinned, pinReason, acknowledged, hostDeleted, localSha256 |
| `drafts` | fileId, baseRev, content, updatedAt |
| `outbox` | opId, fileId, baseRev, content, hostHash, state, attempts, lastError, createdAt, lastAttemptAt, kind, rootId, dirPath, fileName, payloadPath, payloadBytes, payloadSha256, payloadSentBytes, lastErrorCode |
| `conflicts` | id, fileId, name, localContent, localBaseRev, hostRev, hostHash, reason, resolvedAt, localPayloadPath, localPayloadBytes, localPayloadSha256 |
| `external_edits` | fileId, rootId, relPath, name, baseRev, originalSha256, originalSize, stagingPath, state, lastSha256, lastSize, createdAt, updatedAt |
| `mirrors` | `(rootId, dirPath)` scope key, rootName, mode, state, total, done, skipped, failed, bytesTotal, bytesDone, message |
| `incoming_shares` | opId, batchId, name, sizeBytes, sha256, payloadPath, createdAt, position |

## 4. Operation lifecycle (verified by tests)

Host `ops.state`: `INTENT_RECEIVED → APPLYING → COMMITTED` (or `REJECTED` / `CONFLICT` /
`UNKNOWN_RECOVERY`). Recovery completes ops whose bytes provably landed, and refuses to guess.

Phone `outbox.state`: `QUEUED → SYNCING → ACKNOWLEDGED` (row deleted after reconcile) with `FAILED`,
`UNKNOWN` and backoff via `SyncRetry.dueAt`. Ambiguity is resolved by `/v1/ops/query`, never by retry.

## 5. Security, as implemented

- Pairing: 6 digits, single use, expiry, attempt lockout (5 min).
- Token: random, only its SHA-256 stored; per-device revocation.
- Transport: TLS 1.3 (1.2 allowed), ALPN `http/1.1`, self-signed cert with SANs (localhost, hostname,
  LAN IPs), pinned by fingerprint on the phone. `X25519MLKEM768` is the host's preferred group, proven
  by a test that inspects the *negotiated* group.
- Paths: `paths::validate_rel` + canonicalisation; symlink escapes rejected in `protocol_tests`.
- Diagnostics: both apps keep bounded local diagnostic events and export only user-reviewed redacted reports; nothing is telemetry or automatic upload.
- Remote-access truth: Tailscale/WireGuard is transport evidence only, never identity. Windows exposes truthful Tailscale install/sign-in/start/private-route states; Android guides install → connect → add/scan route → pinned check from phone evidence. VPN-active route ordering is an optimization that never drops fallback routes, and private-network reachability is proven only by an authenticated pinned-certificate connection. Foreground checks, pairing and sync/mirror pass setup race read-only probes across saved routes before choosing one client, so a dead LAN route does not delay a private-route answer while mutations/downloads and mid-pass identity semantics remain single-route. When no route answers, Android also shows the last authenticated contact time as stale evidence rather than guessing whether the PC is asleep, closed or merely unreachable. Windows has an explicit process-scoped keep-awake setting because remote access cannot survive system sleep; Devices also surfaces sign-in/keep-awake readiness actions and can open Tailscale's own Windows app without mutating tailnet configuration. Physical Windows power validation is still pending.
- Credential repair: Android can re-pair a revoked device credential without unpairing or deleting preserved offline work. Repair is accepted only for the same host id and pinned certificate; a different workspace is refused. A same-host certificate change requires exact explicit user approval of the old/new fingerprint transition before the one-time pairing code is spent, while cache entries, drafts, outbox rows, conflicts and route provenance remain in place either way.
- Export truth: Android Save a copy uses the newest local draft snapshot or a SHA-256-proven cached copy, preflights corruption before destination creation, and requires the exported destination to read back byte-for-byte.
- Android share intake: ACTION_SEND file bytes are copied by a foreground data-sync service into private staging before destination selection, hashed, and only then converted by explicit user choice into ordinary durable create operations.
- Failed creates are recoverable on Android: before any confirmed upload bytes exist, renaming produces a fresh operation id while preserving and revalidating the unsent payload.
- Android creation preflights visible duplicate names, refreshes share permissions during ordinary sync, hides impossible create affordances in View-only/single-file shares, stores host refusal codes for failure-specific recovery, and creates `.docx`/`.xlsx`/`.pptx`/`.pdf` as valid blank document containers rather than zero-byte impostors. Unknown extensions remain empty files with truthful wording.
- Whole-share/folder inventory is cursor-paginated: `/v1/files` returns at most 5,000 visible indexed files plus `has_more`/`next_after`, and Android follows the path cursor before mirror planning or share-wide fallback search. Older/invalid incomplete responses still surface as truncated rather than pretending a partial share is complete.
- Single-folder browsing is incrementally paginated when the client opts in: `/v1/tree` pages are bounded at 1,000 entries, Android requests 800-entry pages and ordinary unfiltered Name browsing fetches later pages only as the person approaches them; local filters and client-owned Recent/Size ordering explicitly complete the folder before claiming complete evidence. Partial rows cannot masquerade as complete counts, empty results or fully sorted custom orderings. Cursor continuations reuse a bounded five-minute folder snapshot when one is available, so large folders are not rescanned for every page; the stable sort-key cursor still prevents numeric-position skipping if that snapshot expires or is refreshed. First pages and legacy unpaginated responses still read live. Omitting `limit` preserves the legacy complete response for old clients.
- Share/folder mirroring batches consecutive small files into bounded verified content bundles instead of paying one HTTPS round trip per tiny document. Mirror intent is keyed by exact `(rootId, dirPath)` scope, so independent folders can be kept without one scope impersonating another; scoped removal reconciliation is limited by real path boundaries. Start/resume intent is durable as `QUEUED` before waiting for the single transfer gate, execution belongs to the application rather than the Browse sheet composition, background sync has a mirror watchdog, interrupted running work is queued rather than falsely paused, and cancellation/forget cannot be resurrected by late progress. Queued one-pass copies continue once while finished ONCE rows do not become continuous mirroring. Large files remain on the streaming single-file/ranged paths, and every batched member is independently authorized, BLAKE3-checked against the host index, SHA-256-checked on the phone, fsynced to staging and promoted before its cache row claims it.
- Recursive folder copies are built in a hidden sibling staging folder and appear under the chosen name only after the recursive copy succeeds. Copying refuses links inside folders instead of following them outside the approved share; an interrupted process can leave hidden staging evidence, but not a partial folder masquerading under the chosen name.
- Android move/copy destinations use a drill-in picker over the paginated tree for both batch operations and single-item copy/move. Folders being moved/copied and their descendants are not offered as destinations, and the picker disables confirmation if it is already inside one. Creating a folder from that picker is a synchronous host `create_folder` operation because the destination must exist before it can be confirmed; it still uses a durable operation id and lost-reply query recovery, and fresh operations cannot silently adopt an occupied folder name.
- Recursive folder deletion is recovery-first on both Android and Windows: the host moves the complete tree with a same-filesystem rename into host recovery storage or a same-drive hidden sibling outside the share, preserves hidden/unindexed contents and links as links, and refuses the delete when no atomic recovery move is available. Android Review and the Windows recovery panel can restore the whole tree to an unoccupied original path or permanently purge its recovery copy. This is local crash recovery, not off-device backup.
- Android folder rows expose the same Details action as files. Folder details use truthful folder metadata rather than fabricated file size/date/cache state, and folder rows do not show a document-only offline-pin action. Opening folder details automatically asks the PC for recursive contents count/size; hidden real files are included because folder operations include them, links are counted but never followed, bounded or permission-limited results are displayed as explicit lower bounds, and an open details surface refreshes after detected PC changes instead of holding stale counts.
- Android has an in-workspace PDF/media viewer for verified cached copies and an image viewer that first uses bounded derived PC previews before downloading originals, including progressive use of an already cached row preview while the larger edge is prepared. Image navigation covers the visible image sequence, integrity refusal remains explicit, external handoff downloads and verifies original bytes deliberately, and these formats are not pretended to be editable in place.
- Android unknown-extension opening is byte-truthful: after the verified copy is local, strict UTF-8/control-character evidence can open a small unknown file in the native text editor even when its extension is unrecognised. Malformed UTF-8, NUL/control-bearing binaries and oversized opaque files still use the external-edit path; no lossy conversion is used.
- Android also plays audio/video in place through Media3 ExoPlayer after the same verified-cache integrity checks. Playback is read-only, starts paused, survives rotation at the correct offset, pauses in the background, and reports unsupported codecs truthfully instead of pretending success.
- Android external editing uses a separate verified staging copy, durable session record, SHA-256 scan, frozen outbox payload and host-side `payload_sha256` validation. Opaque replacements still require the original base revision; a PC-side change is a conflict, never a silent overwrite. Large binary replacements use fsync-confirmed resumable chunks and file-backed host apply, with no arbitrary 40 MiB ceiling. Rows show confirmed upload progress as “sent” without claiming the PC commit, and files above the ordinary 8 MiB snapshot boundary say plainly that edit history does not protect them.
- Conflict cache truth: a conflicted phone text edit is preserved through the journal, outbox, conflict row and a separate best-effort backup file. It no longer overwrites the canonical cached PC copy whose size/hash metadata describes different bytes; existing pre-rule damaged rows are still recovered only by fresh verified download.
- Android document details expose every retained version on demand rather than stopping at a four-row teaser. Text previews disclose their 4,000-character display cap, while host-observed filesystem snapshots are attributed to **This PC**; older unattributed rows remain honestly unknown.
- Browse and an open Android editor are near-live while foreground and connected: they hold a bounded root-fingerprint long-poll, refresh only after the PC index changes, adopt clean PC-side content changes in place, surface deletion as read-only, and never overwrite a draft or queued edit. Text drafts also autosend after a 1.8 second typing pause through the durable journal/outbox, including after the editor closes; genuine conflicts still stop for user choice. Freshness uses a trigger-maintained monotonic host epoch rather than relying only on compensatable aggregate sums; host scans also reconcile the exact scan-visible folder set so folder-only creation/removal/rename advances that epoch even when no indexed file changes. Older hosts fall back to the prior fixed polling cadence. Network-transition background sync requests are expedited when Android quota permits, with ordinary deferrable WorkManager as the explicit fallback; neither is a realtime or delivery guarantee.
- Windows text editing autosaves after the same quiet 1.8 second pause and keeps an atomic generation-ordered crash journal in host data. Recovery reopens the exact unsaved text but pauses autosave until the person explicitly keeps or discards it; successful exact saves write a tombstone generation so delayed older journal writes cannot resurrect bytes. Overview inventories active or damaged journals without exposing their contents, opens ready recoveries directly, and tells the person when an original is missing or the evidence is damaged. Closing the window hides it without quitting the host: ordinary journaled autosave continues invisibly, while conflicted, rejected or explicit-recovery edits ask first and “keep draft” wording does not masquerade as discard.
- Not present: relay, per-op rate limits, encrypted snapshots, PQ on the Android side.

## 6. What has been measured (this machine)

| Check | Result |
| --- | --- |
| Rust unit/integration | 74 passed, 2 ignored in the full suite; failure-injection suite 92/92; wire-level failure harness 28/28 |
| Front end | `tsc` 0; vitest 96/96; production build passes; portable a11y probe reports 0 unnamed controls, 0 small targets and 0 contrast failures |
| Android accessibility | Shared press targets enforce Material minimum interactive size; emulator screenshots inspected in normal, 1.3× and 2× text across Home, Files, Offline, Settings routes and editor controls. Compact captions remain whole, glance labels wrap, sync buttons stack, Offline row actions stack, and breadcrumbs prioritize the current folder |
| Large Android offline inventory | 12,376-copy emulator library no longer hits ANR; first Offline render measured 2.41 s after batching state evidence, sharing one filesystem pass and composing rows lazily |
| Android Home large-cache startup | With the same 12,376-copy library, launch-to-recent continuation improved from 6.45 s to 2.78 s; once the first Home frame appears, recent local documents are already present instead of waiting on live PC routes |
| Android Offline inventory density | Offline rows keep their real action inline with explicit wording; emulator evidence inspected at normal and 1.3× text, and the nested action was exercised without opening the row underneath |
| Android | 372 JVM tests, 0 failures; `assembleDebug`/`assembleRelease` OK |
| Packaged Windows app | 5 routes, 0 console errors, open→type→Ctrl+S→hash changed→restart→content intact |
| Transfer verification | byte-exact read, write to original, stale write → conflict, 64 MiB+1 unranged → 413, ranged chunks in host protocol tests, real emulator large-download/mirror workflows, and real emulator 48/82 MiB replacement write-backs including force-stop resume from host-confirmed bytes |
| Foreground liveness | emulator Files showed a PC-created file in 2.45 s, the open editor adopted a PC edit in 2.24 s, deletion became read-only in 2.15 s, and host stop showed checking in 2.15 s/unreachable in 9.30 s in single measured long-poll runs |
| Small-file mirror throughput | 1,200 tiny files on emulator/host test data: 88 files/s before batching, 176 files/s after; post-change copy bytes SHA-256 matched the PC fixture exactly |
| Warm host rescan | 1,501-file probe: 756.74 ms before the text-index scan fix, 22.86 ms after; cold first scan remained about 2.04 s because it must read, hash, snapshot and extract new files |
| JSON metadata transport | authenticated inventory response on the isolated host: 13,283 bytes uncompressed, 3,421 bytes gzip-encoded (3.88× smaller); gzip decoding matched the uncompressed bytes exactly, while document content remained uncompressed `application/octet-stream` |
| Pinned transport connections | same signed-release emulator cold browse workflow: 13 server-endpoint TCP/TLS connections before client pooling, 6 with pooled HTTP/1.1, and 3–4 after HTTP/2 multiplexing; curl against the real host returned HTTP/2 200 while explicit HTTP/1.1 fallback also returned 200 |
| Large-folder browsing | authenticated 905-file folder probe: first page exactly 800 entries with `has_more`, second page exactly 105 without repeats; unpaginated compatibility response still returned all 905 without pagination metadata. First-page JSON was 263,392 bytes before gzip and 53,705 bytes gzip-encoded (4.90× smaller) |
| Large-folder page continuations | authenticated 4,800-file folder probe, six 800-entry pages: 603–684 ms before bounded continuations, 279–359 ms in final runs; continuation pages improved from about 100 ms to the mid-30 ms range in steady runs on this debug-host measurement |
| Android lazy folder continuation | signed-release emulator probe on a 1,604-file folder: opening it stopped at “800 of 1604 shown”; rows beyond 800 appeared only after scrolling toward the loaded end; after a live PC-side file creation, the already deep view restored to the same visible rows file-0808 through file-0813 instead of clamping to the first page |
| Index epoch migration | existing emulator-host DB gained `index_epochs` plus three triggers on open; a new external file advanced the epoch sum 0 → 1, and the already-open editor adopted a PC edit in 2.19 s |
| CLS | desktop Files 0.0080 cold → 0.0014 warm after count persistence; phone 0.0113 unchanged |

## 7. Structural weaknesses

1. **First-page construction still inspects the live directory.** Cursor continuations now use bounded snapshots, but opening or refreshing an extremely large or slow directory still requires one live directory read plus index evidence before the first page can be truthful.
2. **No push channel.** Browse and the open editor use foreground long-polling for low latency, but there is no persistent push service, background realtime delivery, instant cross-device notification or collaborative presence.
3. **No collaborative merge.** Simultaneous text edits are protected by revision conflicts, not merged character-by-character.
4. **Snapshots are plaintext** and only on the same disk as the originals.
5. **Protocol has no version negotiation beyond major.** `proto_version` checked at pairing only.
6. **Large opaque replacements still copy the full file.** Resumable transport removes the 40 MiB ceiling and memory blow-up, but there is no binary delta sync: every replacement transmits the complete verified payload.
