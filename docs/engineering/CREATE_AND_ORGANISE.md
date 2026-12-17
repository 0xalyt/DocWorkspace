# Creating files and folders on the PC from Android

Status: implemented 2026-11-28. Covers what the phone can create, how an
offline creation survives, what the PC guarantees, and what is deliberately
not built yet.

## 1. What the user can do

From **Browse → +** (enabled only for a share in *View and edit* mode):

- create a **file** in the folder currently open, with any name and any
  extension — presets `.txt/.md/.pdf/.json/.csv`, none, or a custom extension
  typed by the user (`.docx`, `.zip`, `.tar.gz`, …);
- give a text-like file its **starting text** (plain text, Markdown, JSON, XML,
  CSV, or no extension);
- create a **folder** in the current folder;
- import one or more real files already on the phone — documents, images,
  archives or other binary formats — small files through the single-request path and large files through resumable upload;
- do all of this while the PC is unreachable. The item is saved on the phone
  first and shown under **Being created** with its real stage;
- retry a failed creation, discard it once the PC has refused it, or cancel a queued creation before its result becomes uncertain.

The destination is always stated in words in the sheet ("In Documents / Work")
and is the folder the user is looking at. There is no hidden default folder.

Every list row created this way goes through the same synchronization rules as
an edit: nothing says *Saved on PC* until the PC returns `APPLIED` for that op.

## 2. Wire protocol (additive)

`POST /v1/ops` now accepts two more `kind` values. A replace still sends
`file_id`; a creation sends a destination instead.

```json
{
  "op_id": "…uuid…",
  "kind": "create_file",
  "root_id": "…",
  "dir_path": "Work/2026",
  "name": "Report 2026.11.pdf",
  "base_rev": 0,
  "content_b64": "…",
  "content_hash": "…blake3…"
}
```

For `create_folder`, `content_b64` is empty.

Replies use the same `OpResult` shape:

```json
{ "status": "APPLIED", "op_id": "…", "file_id": "…", "new_rev": 1,
  "content_hash": "…", "name": "Report 2026.11.pdf", "kind": "create_file" }
```

A folder returns `file_id: ""` and `new_rev: 0` — folders have no index row.

`/v1/ops/query` answers for creations too, including `name` and `kind`, so a
lost response is resolvable after a restart without re-sending the payload.

## 3. PC-side guarantees

Creation deliberately reuses the edit ledger and its rules:

1. **Intent before bytes.** `ops` gets a row (`INTENT_RECEIVED`) with op id,
   device, root, folder, name and content hash before anything is written.
2. **Idempotency.** Replaying an op id returns the original file id and
   revision. Reusing an op id with different content or a different destination
   is rejected (`OP_ID_REUSED`).
3. **No overwrite, ever.** If the name exists with different bytes the op is
   rejected `NAME_TAKEN`; the existing file is untouched. If it exists with
   exactly the intended bytes (a previous attempt of the same op), it is
   adopted and marked `COMMITTED`.
4. **Atomic appearance.** Bytes go to a sibling temp file, are fsynced and
   hash-verified, then installed with a hard link (fails if the name appeared
   meanwhile) or an exclusive create on filesystems without links. The folder
   entry is flushed before `APPLIED`.
5. **Recovery proves, never guesses.** A crash row is committed only if the
   target now exists with the intent hash (file) or is a directory (folder).
   Otherwise the op stays pending and the phone's retry with the same id
   finishes it.
6. **Access is checked before the payload is decoded.** View-only, paused,
   ungranted, single-file shares and paths outside the root are refused.
7. **Names are validated:** no slashes, control characters or
   `< > : " | ? *`, no trailing dot or space, no Windows device names, ≤ 240
   characters. Traversal is impossible by construction (`paths::resolve_dir`
   plus a separator-free name).

Letters keep their case; no extension is added or rewritten by the PC.

## 4. Android-side guarantees

- The outbox row is written **before** any network attempt, with `kind`,
  `root_id`, `dir_path` and `file_name` (Room v4). A process death or reboot
  keeps the pending creation intact. Room v9 adds the payload SHA-256 and the
  byte count the PC has confirmed, so a large upload resumes from host truth
  rather than the phone’s memory.
- Imported binary files are copied first into app-owned payload storage and
  fsynced. Only then is the create row written (Room v7). Deleting the source
  document, losing its content URI or rebooting the phone cannot strand the
  queued bytes in another app's storage. Orphaned payload bytes from a crash
  in the narrow copy-before-row gap are collected before another import.
- The payload path stores an expected byte count. A missing or changed backing
  file becomes a visible terminal failure instead of being uploaded as corrupt
  content or retried forever as a network problem.
- Binary creation uploads never hold the raw file or its full encoded form in
  Android memory. Files up to 40 MiB stream base64 inside the unchanged
  `POST /v1/ops` contract. Larger files use the resumable raw-chunk protocol:
  the phone first asks how many bytes the PC has confirmed, resumes exactly
  there, and the PC verifies the copied payload SHA-256 before folding the
  operation into the normal durable create ledger. After the PC applies the
  op, the payload is streamed once more into the verified cache row and the
  staging copy is deleted.
- The phone keeps a last-known snapshot of share metadata (Room v8): id, name,
  folder/file kind, access mode, paused and missing state. It is never
  authorization — the PC still enforces every operation — but after a cold
  start offline, creation/import can keep its correct destination and preserve
  the last confirmed view-only or single-file restriction instead of either
  blocking all offline work or guessing.
- Rows are sent in `created_at` order, so a folder queued before a file inside
  it is created first.
- The local placeholder id used while queued is **never** shown as a host id.
  On `APPLIED` the cache row is created under the PC's returned `file_id` and
  the outbox row is deleted only then. A crash between those steps is safe:
  the op stays `ACKNOWLEDGED`, the replay returns the same `file_id`, and
  reconciliation completes.
- Retry, backoff, pause and the one-sync-at-a-time gate are shared with edits:
  8 attempts, 5 s → 5 min, then **Not created** with Retry/Discard.
- The list separates **Being created** from real folder contents; a queued
  create is never rendered as a file that exists.

## 5. Deliberate limits

| Area | Limit |
| --- | --- |
| Content | New blank/text files still use UTF-8 starting text. Imported files and externally edited binary replacements are binary-safe; files above 40 MiB use resumable chunks. Practical size is bounded by the phone storage limit and free disk on both devices, not an artificial per-file cap. |
| Import collisions | A name already on the PC is never overwritten; the host rejects the create and the row becomes **Not created**. There is not yet a rename-in-place recovery action in the pending row. |
| Folders | The destination folder must exist on the PC when the op runs. Creating `A/B` in one action is not offered; create `A`, open it, create `B`. |
| Rename / move / delete | Not implemented yet. They need a path-based op with a stale-path guard and a UI for choosing a new name/folder; see `FEATURE_COMPLETENESS_MATRIX.md`. |
| Editing before first sync | The sheet captures starting text, but the item is not opened in the editor until the PC has created it. |
| Remote distance | The host is still a direct TLS server. It works from anywhere the PC is reachable — a VPN/tailnet (WireGuard, Tailscale, ZeroTier) or a correctly secured port forward — with the paired certificate still pinning identity. There is no DocWorkspace relay, discovery, or NAT traversal. |
| Windows UI | Files created from the phone appear in the PC app after its next scan/reconciliation (≤ 60 s). There is no separate Windows "new file" button for them. |

## 6. Verification

- `cargo test` 10/10: the end-to-end test creates a folder and a `.pdf` inside
  it, replays both, checks the file is listed with capability `pdf`, refuses a
  name collision without changing bytes, refuses `../escape.txt`, refuses a
  missing folder, and refuses creation on a View-only share.
- `_e2e_host.py` (real TLS against the built host): folder + `.pdf` creation,
  replay keeps one file, collision is `NAME_TAKEN`, query resolves the created
  id.
- `NewItemNameTest`: extension composition (`.pdf`, `txt`, `archive.tar` +
  `gz`, custom, none) and Windows-illegal/reserved names.
- Android unit tests now include the payload/resume migration, import naming,
  duplicate detection, exact binary payload validation, and streamed base64
  chunking. Host protocol tests cover duplicate chunks, offset mismatch,
  exact multi-chunk bytes, idempotent completion after staging removal,
  integrity mismatch, and cancellation.
- Runtime verification status is reported with the release evidence for each
  build; do not infer physical-device or cross-network coverage from this
  document.
