# DocWorkspace — API Contract (host surface used by the clients)

Canonical detail lives in `PROTOCOL_SPEC.md` and the host implementation
(`apps/windows/src-tauri/src/server.rs`, `PROTO_VERSION = "1.0.0"`). This page is
the short contract both clients code against; it must be changed with the code,
not independently.

## Transport

- HTTPS only, TLS 1.3 preferred with TLS 1.2 retained for older supported
  Android TLS stacks, using a self-signed host certificate pinned by fingerprint
  at pairing. There is no cleartext fallback and no "trust any certificate" path.
- ALPN prefers HTTP/2 and keeps HTTP/1.1 as a required compatibility fallback.
  Transport choice never changes authentication, status codes, revisions or byte
  integrity rules.
- `Authorization` header carries the per-device token issued at pairing. A
  missing or unknown token is `401 UNAUTHORIZED`; a known but revoked device is
  `401` with `code: "DEVICE_REVOKED"` so the client can stop retrying and say so.
- Every path is resolved inside an approved root; attempts to escape it are
  refused (`403`), including `..` and symlink/reparse traversal.

## Routes

| Method | Path | Purpose | Notes |
| --- | --- | --- | --- |
| GET | `/v1/health` | liveness + `proto_version` | unauthenticated |
| POST | `/v1/pair` | redeem a one-time pairing code | single use, expires in 5 minutes |
| GET | `/v1/roots` | approved roots | **object** `{ "roots": [...] }`, never a bare array |
| GET | `/v1/tree` | folder listing | optional `limit`/`after` page parameters; legacy calls still receive the complete listing |
| GET | `/v1/folder-stats` | recursive folder metadata counts | links are counted separately and never followed; bounded partial results are lower bounds |
| GET | `/v1/file/:file_id` | document metadata | stable file identity, current revision |
| GET | `/v1/file/:file_id/download-info` | large-download integrity metadata | streaming SHA-256/BLAKE3 proof, size and revision |
| GET | `/v1/file/:file_id/thumbnail` | derived JPEG row or single-image preview for a supported image | optional bounded `edge`; revision/size headers; never authoritative document bytes |
| GET | `/v1/file/:file_id/content` | document bytes | hash and size accompany the body; absolute byte `Range` returns bounded streaming 206 chunks |
| POST | `/v1/ops` | submit a write or a creation | `replace_content` carries `op_id` + `file_id` + `base_rev`; `create_file`/`create_folder` carry `root_id`, `dir_path`, `name` |
| POST | `/v1/uploads` | start/resume a large binary create | same immutable `op_id`; returns host-confirmed `received` bytes |
| PUT | `/v1/uploads/:op_id/chunk` | append one raw chunk | sequential `offset`, at most 8 MiB; duplicates never append twice |
| POST | `/v1/uploads/:op_id/complete` | verify and create the file | end-to-end SHA-256, then the ordinary durable create op |
| DELETE | `/v1/uploads/:op_id` | cancel unfinished staging | refused once completion is in progress or complete |
| POST | `/v1/ops/query` | resolve an operation | response includes `status`, and for `REJECTED`/`CONFLICT` the `error`/`detail` and current revision |
| GET | `/v1/conflicts` | conflicts awaiting review | both versions are preserved |


### Folder pagination

- `/v1/tree` without `limit` is the legacy complete response. New clients may send `limit` (clamped to 1–1,000) and then follow opaque `after` cursors until `has_more` is false.
- Paginated responses add `has_more` and `total_count`; `next_after` is present when another page exists. Clients must not parse or fabricate the cursor.
- Ordering is folders first, case-insensitive name, then relative path. A partial listing is not a complete count, empty result or fully sorted custom ordering.
- A malformed cursor is `400 CURSOR_INVALID`; start the folder again rather than silently repeating or skipping rows.

### Folder statistics

- `/v1/folder-stats?root_id&dir` returns point-in-time recursive `file_count`, `folder_count`, `total_bytes`, `link_count`, `not_counted_count`, `complete` and optional `truncated_reason` without transferring document bytes.
- Hidden real files are included because folder copy/move operations include them even when the browse index hides them. Links are counted only as links; their targets are never followed outside the approved share.
- The host bounds the walk by entry count and time. If the walk is bounded or any item cannot be counted, `complete` is false and the counts must be presented as lower bounds, never exact properties.

## Write semantics

- `op_id` is client-generated and stable across retries; replaying the same
  `op_id` returns the recorded outcome instead of writing twice.
- `base_rev` is the revision the client last read. A stale value returns
  `409` / `CONFLICT` with `reason`, `current_rev`, `current_hash`,
  `conflict_file_id` and `conflict_name`; the host has already written the
  client's content beside the original, so nothing is lost.
- `APPLIED` is returned only after the durable journal entry, the temporary
  file, the flush, the atomic replace and the hash verification have completed.
- `REJECTED` includes an `error` and human `detail`. The pair is written to the
  durable `ops` row before the response, so it survives a lost response and a
  host restart.
- `EXTERNAL_MODIFIED` is returned as a `CONFLICT`, not a rejection: the host
  adopts the bytes that exist on disk as revision + 1, preserves the incoming
  content as a conflict copy, and reports `current_rev` / `current_hash` for
  that refreshed revision. A retry based on those values can apply; nothing is
  overwritten.
- A failure after the intent row exists (full disk, read-only file, sharing
  violation, replace failure) is terminal in the ledger. `/v1/ops/query` answers
  `REJECTED` with the classified code, never `IN_PROGRESS` forever.
- Unknown outcomes are queryable through `/v1/ops/query`; the host never guesses
  and the UI must not either.

### Creation (additive, 2026-11-28)

- `kind` may be `create_file` or `create_folder`. `file_id` is then absent and
  `root_id`, `dir_path` (empty for the share root) and `name` are required.
- Replies are the ordinary `OpResult`. An applied creation returns `file_id`,
  `new_rev`, `content_hash`, `name` and `kind`; a folder returns an empty
  `file_id` and `new_rev: 0`.
- A create is idempotent on `op_id`, refuses an existing name with different
  bytes (`NAME_TAKEN`), refuses traversal/reserved names (`INVALID_NAME`),
  refuses a missing folder (`DIRECTORY_NOT_FOUND`), a single-file share
  (`NOT_A_FOLDER`) and a View-only/paused share (`READ_ONLY`,
  `RESOURCE_UNAVAILABLE`). It never overwrites.
- Reusing an op id with different content or destination is `OP_ID_REUSED`.
- `/v1/ops/query` answers creations too, including `name` and `kind`.

### Image thumbnails

- `/v1/file/:file_id/thumbnail` is only a derived preview. It returns JPEG bytes with `x-file-rev`, `x-thumbnail-edge`, `x-thumbnail-width`, `x-thumbnail-height`, `x-thumbnail-source-size` and the indexed BLAKE3 hash of the exact immutable byte snapshot that was decoded.
- Omitting `edge` keeps the small row-preview size. A single-image viewer may ask for a larger edge; the host clamps it to the same bounded 32–1600 range as the local interface, so the parameter cannot become an unbounded render request.
- The host bounds source bytes, source pixels and concurrent decode work; unsupported/corrupt/over-limit images are explicit `415`/`422`/`413` answers so clients can fall back to type icons or authoritative bytes without retry storms.
- Previews are revision-scoped presentation data. They must not be used as the original document, edit source, export bytes or integrity proof; external opening must download verified original bytes explicitly.
- Transparency is composited onto the workspace paper color before JPEG encoding; EXIF orientation is applied before resizing.

### Ranged large download

- Whole document responses remain limited to 64 MiB. Above that, Android first calls `download-info`, which streams the file once on the PC and returns `size`, `rev`, indexed BLAKE3 and end-to-end SHA-256.
- `GET /v1/file/:id/content` accepts one absolute range such as `Range: bytes=4194304-8388607`; suffix and multi-range forms are refused with `416`. A response is `206`, at most 8 MiB, streamed from disk with `Content-Range` and the same revision/size/hash headers.
- Range chunks are not a snapshot across requests. Android therefore verifies the full SHA-256 after assembly; a file changed mid-download can fail honestly or restart, but mixed bytes must never be promoted.

### Resumable binary create and replacement

- Android uses this path for imported or externally edited binary files above 40 MiB; smaller binary payloads keep the single-request op path. Chunks are raw bytes, not base64.
- Creation initiation uses `/v1/uploads` and carries `op_id`, `root_id`, `dir_path`, `name`, total `size` and lowercase hex `sha256`. Replacement initiation deliberately uses `/v1/replacement-uploads` and carries `kind: replace_content`, `file_id` and `base_rev`; the separate route prevents a create-only host from silently treating a replacement as a create. Repeating an initiation with identical immutable metadata is the resume probe; changing any of it is `OP_ID_REUSED`.
- `received` is durable host truth. The host fsyncs each accepted chunk before recording it, rejects overlapping progress with `OFFSET_MISMATCH`, treats already acknowledged duplicate bytes as acknowledged without appending them, and truncates bytes never confirmed in SQLite before accepting more.
- Completion requires `received == size`, verifies the phone's SHA-256 over the staged file, derives BLAKE3 for the file index, and then applies the same durable/idempotent `create_file` or optimistic-locked `replace_content` operation used by small payloads. Large replacements stream through apply/conflict paths rather than materialising in host memory.
- `DELETE` is a user cancellation primitive for unfinished staging only. It is not a way to erase a completed or uncertain operation.

## Client rules

1. Parse `/v1/roots` and `/v1/tree` as envelopes. The Android regression
   (`Expected BEGIN_OBJECT but was BEGIN_ARRAY`) was this mismatch; the host now
   emits the documented object and Android has a unit test on the captured body.
2. Classify failures before showing them: network unavailable, timeout, host
   unreachable, TLS/pin failure, unauthorized, revoked, permission denied,
   response mismatch, server error, file access error, recovery required. Raw
   exceptions and Rust strings are diagnostics, not user copy.
3. Never claim `Saved on PC` from a local draft or a queued WorkManager run —
   only from an `APPLIED` response (or a reconciled `ops/query` result).

## Contract tests

- Rust: `apps/windows/src-tauri/src/protocol_tests.rs` (`cargo test --release`).
- Host behaviour over real TLS: `_e2e_host.py` (health, proto version, auth,
  single-use code, roots envelope, unicode names, traversal, stale revision,
  idempotent replay, conflict preservation, revocation after restart).
- Android: unit tests decode the exact payloads captured from the host.
