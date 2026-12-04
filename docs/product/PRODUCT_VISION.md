# DocWorkspace — Product Vision

Status: recovered from the repository on 2026-11-28. This describes the product
as it is specified and as it is built, and marks the parts that are only
specified. Nothing here is a new promise made on the code's behalf.

## 1. What the product is

DocWorkspace is one document workspace split across two devices:

- **Windows is the owner of the bytes.** A Tauri 2 application (Rust host +
  React renderer) indexes folders the user explicitly shares, serves them over
  an authenticated HTTPS connection, and commits writes atomically to the real
  files on NTFS.
- **Android is the companion.** A Kotlin/Compose application browses that same
  index, keeps chosen documents available offline, edits the text-family
  formats in place, and queues every change until the PC has provably committed
  it.

There is no account, no cloud, no server the user does not own, and no second
copy of the library. The PC's disk is the library; the phone is a window and a
notebook.

## 2. The promise the product is trying to keep

1. **The PC is the truth.** A file the user sees on the phone exists on the PC
   under a path the user approved. Nothing is uploaded anywhere else.
2. **Trust is established once.** Pairing pins the PC's certificate and issues
   a per-device credential. After that, reconnection must not require the QR
   code again (specified; discovery is still missing).
3. **State words are earned.** "Saved on PC" is printed only after the host has
   written, flushed, replaced and verified the file and returned the new
   revision. "Saved on device" means a journal entry on the phone. The two are
   never conflated (`DocumentStateResolver`).
4. **Nothing is silently overwritten.** A stale base revision produces a
   conflict copy on the PC and an explicit decision on the phone.
5. **Offline is a normal condition, not an error.** Work continues, the queue
   survives restarts, and the UI says "waiting for your PC" rather than failing.
6. **The phone does not become a second library.** Content is fetched on
   demand, pinned only when asked, and eviction can never remove the only copy
   of pending work.
7. **Failures are explained in human terms.** Network, TLS identity, revoked
   device, read-only share, missing file and protocol mismatch are distinct
   messages, not one "retry".

## 3. The workspace the user is asking for

The current build is a **read-and-edit** workspace. The requested product is a
**create-and-organise** workspace:

> From the phone, create a file or folder anywhere inside a shared location on
> the PC, choose its name and any extension, write it, then rename, move, edit
> and remove it — with the same offline queue and the same honest state words,
> and reachable when the phone is not on the same Wi-Fi.

That is a real expansion of the product, not a screen on top of it. It changes
the host from "replace bytes of an indexed file" to "allocate new paths and
identities", changes the sync queue from text snapshots to typed operations
(including binary payloads), and requires a transport answer for use outside
the LAN. The audit records it as requirement group FR-11…FR-19 and finds **none
of it implemented**: there is no route, command, table or UI for creating,
renaming, moving or deleting anything.

## 4. Product principles for the next phase

| Principle | Consequence for the create feature |
| --- | --- |
| Host owns identity | The PC allocates `file_id` and the first revision; the phone's temporary id is mapped, never trusted as final. |
| Journal before network | A file created offline is a durable local draft with a queued intent, not an in-memory sheet. |
| One vocabulary | A new file is `On device only` → `Pending sync` → `Saving on PC…` → `Saved on PC`, the same words as an edit. |
| No hidden widening of access | Creation is allowed only inside an `EDIT` grant; a `VIEW` grant refuses before bytes are read. |
| No silent name collisions | Existing name → offer *Keep both* with a deterministic suffix; never replace. |
| Any extension, honest capability | `.pdf`, `.docx`, `.zip` can be created and stored, but the phone must not claim it can render or structurally edit them. |
| Remote is a decision, not a setting | Internet reachability needs a relay or a VPN with its own threat model; it cannot be bolted on by port forwarding a dynamic port. |

## 5. Non-goals (as recorded in the repository)

- Cloud accounts, hosted storage, telemetry — deliberately absent
  (`docs/quality/KNOWN_ISSUES.md`).
- Live collaborative editing; the model is offline-first with queued
  replacement (`DECISIONS.md` A-12).
- Structural merging of DOCX/XLSX/PDF; opaque formats are full-content
  replacements with conflicts (`DECISIONS.md` A-02).
- A second document store on the phone; cache is bounded and evictable.

## 6. What "done" means for this phase

Phase 1 is an investigation. It is done when:

- every screen and every host route has been read from source, not assumed;
- every requirement the user has stated, including the new creation and remote
  requirements, has an ID and a status;
- the audit names the exact files that must change and the risks of changing
  them;
- no production code has been modified.

Success for the following phase is narrower and testable: creating a `.txt` and
a `.pdf` from the phone into a chosen subfolder of an approved share, offline
and online, with the file present on disk at the end and the state word
`Saved on PC` shown only after the host's `APPLIED` receipt.
