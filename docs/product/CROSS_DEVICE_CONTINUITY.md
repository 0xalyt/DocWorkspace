# DocWorkspace — Cross-Device Continuity Model

**Date:** 4 December 2026
**Status:** describes the model the code implements. Where a rule is enforced, the enforcing code is named. Where the model is not yet implemented, it says so.

**The one-sentence promise:** the user's text is never replaced without their answer, and at any moment the app can say exactly where that text is.

---

## 1. Who owns what

| Thing | Owner | Never |
|---|---|---|
| The original file | the Windows PC, in the shared folder | rewritten by the phone without a recorded revision |
| The phone's copy | the phone, in its cache | treated as newer just because it is on the phone |
| An unsent edit | the phone's draft table | discarded by a scan, a reconnect or a remote change |
| Version history | the PC | deleted during normal saves (retention: last 20, 8 MiB cap each) |

There is no third copy and no cloud. Every rule below follows from that.

---

## 2. Identity

| Field | Meaning | Where it lives |
|---|---|---|
| `file_id` | stable identity of a document, independent of its path | host database; cached on the phone |
| `rel_path` | where the file is inside its root, now | host index; changes on rename/move |
| `rev` | monotonic revision of the content | host database; returned by every save |
| `content_hash` | SHA-256 of the bytes | host index; used to detect an unchanged file and to verify a write |
| `root_id` | which shared folder, which carries the access mode | host database |

**Identity is `file_id`, not the path.** A rename changes `rel_path` and keeps `file_id`, so a phone's draft survives the PC renaming the file. (`docs/engineering/` covers the path-identity work still outstanding for shares that are re-added.)

---

## 3. The five states a piece of text can be in

The Android editor names them; the Windows editor names the ones that exist on a PC, which is authoritative for its own files.

| State | Android label (implemented) | Windows label | Meaning | What the user can do |
|---|---|---|---|---|
| Edited, not yet written anywhere | **Unsaved changes** (warning) | **Unsaved changes** | the buffer differs from what is stored | keep typing; nothing is lost while the app lives |
| Written durably on the phone only | **Saved on this phone** (warning) | — (not applicable) | a draft row exists; the PC has not seen it | send it, or discard it |
| Queued for the PC | **Waiting for Windows** (warning) | — | an outbox op exists, not yet acknowledged | wait, or inspect it in Activity/Sync |
| PC committed, phone not yet reconciled | **Windows saved it · confirming** (info) | **Saved on PC 14:32** (success) | the PC wrote the bytes; the phone's state is being brought in line | nothing; it resolves itself |
| Fully in step | **Saved to Windows** (success) | **Saved on PC 14:32** | both sides agree | close with confidence |
| Unchanged | **No unsaved edits** (muted) | **No unsaved changes** | opened, not modified | — |

Failure states are separate and never share a tone with success:

| Failure | Android | Windows |
|---|---|---|
| Could not reach the PC | the text stays in **Saved on this phone** or **Waiting for Windows**; the Home screen carries "Your PC is not reachable" | n/a (the PC is local) |
| Save rejected by the host | inline message, draft kept | inline `Banner` with `REJECTED` detail, text kept |
| Another version won | **Another version is waiting** — draft safe, choose which continues | conflict banner + dialog: load PC version / overwrite with mine |

The rule: **no state is expressed by colour alone.** Every label is words first; the tone is secondary.

The full enum is `core/DocumentState.kt` (13 values, including `SYNCING`, `OFFLINE_PREPARED` → "Ready offline", `CONFLICT` and an in-retry-budget state). The table above lists the ones a user is likely to sit and read; the mapping function in `EditorScreen.kt` covers all of them.

---

## 4. Drafts

A draft is the phone's promise that text typed there is not lost.

| Rule | Implementation |
|---|---|
| Written after 500 ms of quiet | `EditorScreen.kt::AUTOSAVE_DELAY_MS` |
| Written again on leaving the editor | `persistDraftInBackground(...)` |
| Never overwritten by a remote change | `EditorScreen.kt` adopts remote bytes only when `!snapshot.hasDraft && field.text == baseline` |
| Survives process death | draft row in SQLite; selection restored via `controller.editorSelection(fileId)`; small buffers also survive `rememberSaveable` |
| Discarding is explicit and explained | "Discard this draft? … The copy on Windows is not changed." |
| Sending is explicit | "Save on this phone" writes locally; the send path queues an op and reports its result |

**Never silently replace user work** is enforced by three independent checks:

1. the editor refuses remote content over a local draft,
2. the save path sends `base_rev` and the host answers `CONFLICT` rather than overwriting,
3. `keepMine` and `keepHost` are the only two ways out, and both are user choices.

---

## 5. Pending operations

An edit becomes durable in three steps, and each step is observable:

```
draft row (phone)  →  outbox op (phone)  →  applied op (PC)  →  reconciled (phone)
   "Saved on this phone"   "Waiting for Windows"      "Windows saved it · confirming"   "Saved to Windows"
```

- The outbox row is removed **only** when the PC replies that it applied the op. A queued, unknown or failed op keeps the conflict or the waiting state on screen (see `SyncEngine.keepMine`).
- An op carries `base_rev`; the host compares it to the current revision. Stale base ⇒ `CONFLICT`, never silent overwrite.
- The PC keeps the pre-edit bytes in version history before writing, so even an accepted overwrite is reversible.

---

## 6. Conflicts

A conflict is not an error. It is the product declining to guess.

| Step | Behaviour |
|---|---|
| Detection | host compares `base_rev` with the current `rev` on `POST /ops` |
| What the host does | writes the phone's bytes to a **separate file** (`conflict_name`) and answers `CONFLICT`; the original keeps the PC's version |
| What the phone shows | "Another version is waiting"; the draft stays safe |
| What Windows shows | banner + the two-way dialog, naming both outcomes and what is preserved |
| Resolution | keep the PC version, keep the phone version (with a backup first), or keep both |

Both versions exist on disk at every point between detection and resolution. Nothing is deleted to resolve a conflict.

---

## 7. Sync status without guessing

| Surface | Answers |
|---|---|
| Android Home | one status line: reachable / not reachable / waiting / in step, with a retry that re-checks |
| Android editor | the six states of §3, per document |
| Windows Overview | workspace health in one line; a list of what needs attention, only when something does |
| Windows editor | the save state of *this* document, with revision and time |
| Windows Activity | the per-operation record, including ops that have not been confirmed |

**Deliberately absent:** a global "syncing…" spinner that means nothing, per-file progress that cannot be measured, and any claim of completion before the PC has acknowledged the write.

---

## 8. What is not yet true

1. **Windows cannot see a phone's unsent draft for the document it has open.** The information exists (pending ops) but the editor does not query it per file. A user editing a document on both devices learns about the conflict at save time, not before.
2. **Path identity across a re-added share.** A share removed and re-added gets a new `root_id`; drafts keyed to the old one are orphaned. Requirement recorded, not implemented.
3. **Large documents**: the Windows editor now refuses over 2 MiB and says why; Android has no equivalent cut-off and no measurement of a very large document's IME performance, because no device was available.
4. **Undo/redo across a reload** is platform-native only; there is no document-level undo stack, so reopening a document loses its undo history. This is stated in the editor's copy only implicitly ("Saved on PC").
5. **No verification on a real device.** Every Android statement in this document comes from reading the code and from 134 passing JVM tests, not from time spent with the app in hand.

---

## 9. Implementation references

| Rule | File |
|---|---|
| Editor states | `apps/android/app/src/main/java/com/docworkspace/app/ui/EditorScreen.kt` (save visual mapping) |
| Draft autosave and adoption rules | same file, autosave effect and adoption guard |
| Save state on Windows | `apps/windows/src/views/Editor.tsx` (`save-state` chip, conflict dialog) |
| Save semantics and conflict creation | `apps/windows/src-tauri/src/ops.rs` |
| Op queue and reconciliation | `apps/android/.../sync/SyncEngine.kt` |
| Status model | `apps/android/.../core/HomeSummary.kt` |
| Protocol | `PROTOCOL_SPEC.md` |
