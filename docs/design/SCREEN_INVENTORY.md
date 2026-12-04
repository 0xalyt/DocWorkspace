# DocWorkspace — Screen and State Inventory

> **Superseded — 4 December 2026.** This interface document was written before the
> interface was rebuilt. The current authority is `docs/design/SCREEN_DESIGN_SPECIFICATION.md`. This file is kept
> for history: it is not wrong about the plan, but it no longer describes the build.
> See `docs/INDEX.md` for what is authoritative.

Required by §03 of the investigation brief. One block per surface, with the
fields the brief asks for. "Unrendered" means the code exists but no Android
device or emulator was available to display it.

**Updated 2026-11-29 (Phase 3).** Windows now opens on Overview and Android on
Home; Android onboarding is Welcome → Connect → Ready with persisted progress;
Storage moved under Settings. The full flow, state and copy specification is in
`UX_REDESIGN.md`; entries below describe the current surfaces.

Legend: **A11y** = accessibility state; **Problems** = design debt observed in
source; **Missing** = interactions that do not exist.

---

## WINDOWS

### W1 · Shell / window frame
- **Purpose:** hold the five destinations, the host status and global feedback.
- **User intent:** know where they are and whether the PC is serving.
- **Entry:** app launch.
- **Primary action:** switch destination (rail, `Ctrl+1…5`).
- **Secondary:** sync/status, toast dismissal, leave guard.
- **Navigation:** icon rail; collapses to icons below 1,100 px with `title` and
  `aria-label`.
- **Data:** `host_info`, `server_status`, `workspace_stats`, `list_devices`.
- **Loading:** host card shows a placeholder until `host_info` resolves.
- **Empty:** not applicable.
- **Error:** server failure appears as a warning in the host card, not a modal.
- **A11y:** landmarks, named buttons, visible focus, focus-trapped guard.
- **Problems:** guard covers rail navigation only; toasts do not pause.
- **Missing:** tray/background indicator, update status.

### W1b · Overview (default)
- **Purpose:** answer "is this PC ready?" and "what do I do next?".
- **User intent:** confirm the workspace is healthy before opening files.
- **Entry:** app launch; rail; `Ctrl+1`.
- **Primary:** `Open Files`; setup-dependent actions share/pair/review.
- **Secondary:** manage folders, manage phones, Activity, copyable address.
- **Navigation:** five destinations; Overview is peer to Files, not a modal.
- **Data:** `host_info`, `workspace_stats`, `list_devices`, `list_roots`,
  `recent_files`.
- **Loading:** `—` facts and skeleton recent rows until data arrives.
- **Empty:** setup checklist with the three real steps; no-share recent state.
- **Error:** recent-list failure banner with retry; server-starting sentence.
- **A11y:** ordered checklist, named buttons, facts as text not colour.
- **Problems:** recently-changed ordering follows index `updated_at`, which can be
  refreshed by a scan.
- **Missing:** dismissal of the setup checklist once intentionally declined.

### W2 · Files — first run
- **Purpose:** explain the product and expose the first share when the user opens
  Files directly with no approved content.
- **Intent:** "make my documents available".
- **Entry:** Files with zero roots.
- **Primary:** `Choose folder` (native picker).
- **Secondary:** `Share files`, pair a phone, open Settings.
- **Navigation:** wizard steps are static labels, not a stepper.
- **Data:** `list_roots`, `list_devices`.
- **Loading:** `Opening…` on the picker button; `Indexing…` after a grant.
- **Empty:** the screen is the empty state.
- **Error:** picker refusal gets a specific sentence; indexing errors list the
  real message.
- **A11y:** ordered list semantics; buttons are real buttons.
- **Problems:** third step ("Work offline") is explanatory but sits in the same
  visual sequence as actions.
- **Missing:** explain same-network requirement before pairing.

### W3 · Files — workspace
- **Purpose:** browse approved content and inspect a file.
- **Intent:** find a document and open it.
- **Entry:** at least one root.
- **Primary:** open a row.
- **Secondary:** search, type filters, sort, multi-select, right-click actions,
  rename, move, delete, refresh, Up, scan, reveal, open externally, remove share
  (via Settings).
- **Navigation:** root chips / sidebar → breadcrumb → list → details pane.
- **Data:** `list_roots`, `list_dir`, `rename_entry`, `move_entry`,
  `delete_entry`, `workspace_stats`, `index_roots`.
- **Loading:** skeleton rows; `Indexing…` in the header; action dialogs disable
  their confirm button while working.
- **Empty:** "This folder is empty" + `Scan again`; filter/search-empty + `Clear`.
- **Error:** banner with retry; missing rows stay visible and explained; a
  failed rename/move leaves the item where it was and says why.
- **A11y:** arrow/Home/End, Enter, Ctrl+F, Ctrl+A, Ctrl+R, F2, Del, Escape,
  Backspace, Shift+F10 / Menu key; focus ring on rows; menu and dialogs trap
  focus and restore it.
- **Problems:** no drag-and-drop; deleting a folder requires it to be empty;
  selection is path-based, so a rename clears it to the new path.
- **Missing:** new file/folder in a share, drag-and-drop, undo of a file
  operation, bulk rename.

### W4 · Document workspace
- **Purpose:** edit a text document and see its sync truth.
- **Intent:** change content and be sure it reached the disk.
- **Entry:** open a text-family row (editable or View-only).
- **Primary:** `Ctrl+S` / Save.
- **Secondary:** back to Files, version history, restore, conflict actions.
- **Navigation:** replaces Files content; `← Files` returns with state intact.
- **Data:** `read_document`, `save_document`, `list_versions`, `restore_version`.
- **Loading:** save button state; history loads inline.
- **Empty:** not applicable (a document is open).
- **Error:** read-only banner, conflict banner, save error banner.
- **A11y:** labelled textarea, keyboard shortcuts, guard dialog.
- **Problems:** no find, no diff, no Markdown preview; dirty state is text-only.
- **Missing:** rename/move/delete of the open document; "copy path".

### W5 · Activity
- **Purpose:** resolve conflicts and unfinished writes.
- **Intent:** make the workspace consistent again.
- **Entry:** rail, `Ctrl+2`, badge count.
- **Primary:** acknowledge/resolve a conflict.
- **Secondary:** review in-flight writes, confirm recent results, read the
  startup report, open the phone's version of a conflict.
- **Navigation:** single page: Needs review, In flight, Recent changes, startup
  check.
- **Data:** `activity` (conflicts, in-flight ops, last 20 completed ops),
  `acknowledge_conflict`, `resolve_unknown_op`.
- **Loading:** initial fetch; eight-second refresh.
- **Empty:** "All clear", "Nothing queued", "No completed changes yet".
- **Error:** a known failure code becomes an actionable sentence; unknown ones
  say the write did not finish and keep the copies.
- **A11y:** section headings, outcome badges with text, op id only as a support
  reference.
- **Problems:** a rejected write is not retried from here; the phone owns retry.
- **Missing:** filtering the history, bulk acknowledge, jump from a row to the
  affected document (conflicts can open their kept copy).

### W6 · Devices
- **Purpose:** pair, inspect and revoke phones.
- **Intent:** connect a phone once; remove one that is lost.
- **Entry:** rail, `Ctrl+3`, Files reminder row.
- **Primary:** `Pair a phone`.
- **Secondary:** copy address/code/fingerprint/device identity, revoke, view
  connection details.
- **Navigation:** single page; pairing panel expands in place.
- **Data:** `create_pairing_session`, `list_devices` (identity, connection,
  last-seen, authorized shares), `revoke_device`, `host_info`.
- **Loading:** `Preparing…`; live countdown; five-second device refresh.
- **Empty:** "No devices yet" plus the pairing action.
- **Error:** "server not running" banner disables pairing.
- **A11y:** countdown is text, not colour; buttons named; revoke is a focus-
  trapped dialog that states what it does.
- **Problems:** no network guidance; QR assumes same LAN.
- **Missing:** rename a device, remote/VPN instructions.

### W7 · Settings
- **Purpose:** appearance, access grants, space, security, about.
- **Intent:** control what is shared and how.
- **Entry:** rail, `Ctrl+4`.
- **Primary:** varies by section (add folder, change access, pause).
- **Secondary:** per-device grants, remove share, theme.
- **Navigation:** one scrolling page with sections and four dialogs.
- **Data:** `list_roots`, `add_folder`, `add_files`, `remove_roots`,
  `set_root_access`, `set_root_paused`, `list_resource_devices`,
  `set_resource_device`, `workspace_stats`.
- **Loading:** per-action button states.
- **Empty:** "Nothing shared yet" with the picker.
- **Error:** inline banner per action.
- **A11y:** dialog titles, focus management, Esc on the leave guard (Settings
  dialogs have their own confirm/cancel).
- **Problems:** shares are managed here *and* listed in Files; no cleanup action
  for backups; `index.css` duplication shows as inconsistent spacing.
- **Missing:** create folder in a share, rename share label, export diagnostics.

### W8 · Global dialogs and feedback
- Leave guard (`Keep these changes?`), revoke dialog, remove-share confirm,
  access-mode switch confirm, rename/move/delete dialogs, context menu, toast,
  error boundary (`Something broke in this window`).
- **A11y:** titles are `h2` with ids; focus starts inside and is trapped in the
  guard, every `Dialog` and the context menu; Escape keeps the safe answer.
- **Problems:** error boundary is a dead end apart from reload.
- **Missing:** a single shared confirm primitive in Settings (Devices and Files
  now use the same dialog).

---

## ANDROID

### A0 · Home (default)
- **Purpose:** answer connection, sync, recent work and next action in one screen.
- **Intent:** "is my work safe, and what was I doing?".
- **Entry:** app launch with a stored host; first tab; after onboarding.
- **Primary:** condition-dependent — Review, Sync details, Sync now, or Open Files.
- **Secondary:** sync, Files, Review, Offline, workspace counts, Settings.
- **Navigation:** five visible tabs; Home is first. Storage is not a tab.
- **Data:** `roots`, `cache_entries` ordered by `lastAccess`, `stateFor`,
  `storageStats`, engine issues, controller counts/connection.
- **Loading:** recent-card loading sentence; skeleton-free calm layout.
- **Empty:** setup-folder card when no roots; "Nothing opened yet" with Browse.
- **Error:** refresh banner with retry; attention rows for conflicts/failures.
- **A11y:** status is text plus dot; rows have open semantics; 48 dp actions.
- **Problems:** not rendered on a device; live layout unobserved.
- **Missing:** conflict preview inline (deliberately routed to Review).

### A1 · Onboarding — Welcome
- **Purpose:** explain PC ownership and start pairing in one page.
- **Intent:** "connect this phone to my PC".
- **Entry:** first launch with no host and no completed intro.
- **Primary:** `Connect my PC`.
- **Secondary:** `I already have a pairing code` (opens manual entry).
- **Navigation:** Welcome → Connect → Ready; progress persisted each step.
- **Data:** product preview is drawn UI, not a screenshot; no network calls.
- **Loading:** none.
- **Empty:** the page is the empty state.
- **Error:** n/a.
- **A11y:** heading order, large targets, readable body.
- **Problems:** does not state the same-Wi-Fi requirement explicitly.
- **Missing:** "I don't have my PC nearby" explanation.

### A2 · Onboarding — Connect / scan
- **Purpose:** capture the QR and pin identity.
- **Entry:** `Connect my PC` or `I already have a pairing code`.
- **Primary:** camera preview / scan.
- **Secondary:** enter details manually, back.
- **Data:** camera frames → `PairPayload`.
- **Loading:** connecting state after a successful decode.
- **Empty:** n/a.
- **Error:** permission denied, no camera, malformed code, expired code,
  identity mismatch, host unreachable — each with its own copy
  (`HostFailure`, `Banner(detail)`).
- **A11y:** camera rationale before the system prompt; manual entry is a full
  alternative, not a hidden fallback.
- **Problems:** permission copy is long; no torch control visible in source.
- **Missing:** import a QR image from the gallery.

### A3 · Onboarding — manual entry
- **Purpose:** pair without a camera.
- **Primary:** `Pair`.
- **Secondary:** paste fingerprint, show/hide details.
- **Data:** address, six digits, 64-hex fingerprint.
- **Loading:** inline spinner on the button.
- **Error:** field-level (length, hex, scheme) and server-level (wrong/expired
  code, different certificate).
- **A11y:** numeric keyboard for the code, counter for the fingerprint.
- **Problems:** three fields is a lot to transcribe; the PC now offers copy
  buttons, which helps.
- **Missing:** recent-host suggestion.

### A4 · Files (Browse)
- **Purpose:** the workspace.
- **Intent:** find, inspect, pin, open.
- **Entry:** second tab; Home Continue/workspace rows; deep state restored
  from controller.
- **Primary:** open a row.
- **Secondary:** sync, search, filter, sort, root chips, back, pin, details.
- **Navigation:** roots → folders → rows; details sheet or two-pane inspector.
- **Data:** `roots`, `tree`, `cache_entries`, `drafts`, `outbox`, conflicts.
- **Loading:** 5 skeleton rows.
- **Empty:** "Nothing shared yet" (points at the PC), search-empty, folder-empty.
- **Error:** disconnected content with retry / open cached / Settings.
- **A11y:** row semantics, 48 dp targets, chips labelled, no colour-only state.
- **Problems:** no create/manage actions; empty state instructs a walk to the PC.
- **Missing:** new file/folder, rename, move, delete, multi-select, refresh
  gesture.

### A5 · Details (sheet / inspector)
- **Purpose:** one document's facts and actions.
- **Primary:** Open.
- **Secondary:** Keep offline / remove protection, copy path (source shows path
  text), close.
- **Data:** entry + cache + state.
- **Loading:** none.
- **Empty:** hidden until selection.
- **Error:** state banner if deleted on PC.
- **A11y:** labelled close, focus order.
- **Problems:** no rename/move/delete; no "open containing folder".
- **Missing:** file actions menu.

### A6 · Editor
- **Purpose:** edit text-family documents offline-first.
- **Entry:** open an editable row; overlay replaces the shell.
- **Primary:** implicit autosave; bottom "Send to Windows"; explicit close.
- **Secondary:** undo/redo, find/replace, select all, Write/Preview, heading,
  list, link, code block, Format (JSON), discard draft.
- **Navigation:** back closes find or preview first, then returns to the shell
  with folder/search intact.
- **Data:** draft + cache bytes + outbox + state; versioned journal write,
  `saveDraftAndQueue`.
- **Loading:** header badge and footer ladder (Saving here / Unsaved / Waiting /
  Sending / Confirming / Saved to Windows / Saved on this phone / Needs…).
- **Empty:** "Not on this phone" with a download action; empty document hint.
- **Error:** removed on PC, another copy waiting, too large, read-only, not text,
  invalid JSON with line/column, conflict.
- **A11y:** monospace for code formats, readable measure, IME insets, caret
  scrolled into view, `Ctrl+S/F/Z/Y/A`, `Escape`, 48 dp targets.
- **Problems:** no line numbers; no text diff; find is literal only; undo is per
  session and not persisted.
- **Missing:** rename, save-as, share sheet, split view.

### A7 · Offline
- **Purpose:** what is available without the PC.
- **Primary:** open a prepared copy.
- **Secondary:** remove protection, retry unconfirmed work.
- **Data:** cache entries, drafts, outbox issues.
- **Loading:** list load.
- **Empty:** "Nothing kept offline" with guidance.
- **Error:** "One result is unconfirmed" banner.
- **A11y:** list semantics.
- **Problems:** mixes "available offline" with "unsent edits"; two jobs in one
  tab.
- **Missing:** per-folder offline preparation.

### A8 · Review (conflicts)
- **Purpose:** decide divergent copies.
- **Primary:** Use my version / Use the PC version / Keep both.
- **Data:** `ConflictEntity`, host revision.
- **Loading:** resolving state.
- **Empty:** "Nothing to review".
- **Error:** resolution failure banner.
- **A11y:** three explicit buttons per card.
- **Problems:** no diff; long conflict names truncate.
- **Missing:** open either side before choosing.

### A8b · Ready (onboarding)
- **Purpose:** confirm the PC issued a token and explain the next three steps.
- **Entry:** successful pairing, or resume with a host while onboarding is open.
- **Primary:** `Open my workspace`.
- **Secondary:** read the verified key prefix; read safety and revocation copy.
- **Navigation:** final onboarding step; completion marks `intro_done` and Home.
- **Data:** stored `HostEntity` (name, pinned fingerprint).
- **Loading:** none.
- **Empty:** host null degrades to "your PC" without claiming verification.
- **Error:** none on this page; pairing errors stay on Connect.
- **A11y:** checklist is real text, not an image.
- **Problems:** the three steps are guidance; the folder grant still happens on
  the PC by design.
- **Missing:** direct deep link to the PC-side share action.

### A9 · Storage
- **Purpose:** space accounting and cleanup. Reached from Settings; hidden from
  the tab bar and rail.
- **Primary:** free space (dialog-confirmed).
- **Secondary:** change quota, delete a local version; `Done` returns to Settings.
- **Data:** `storageStats`, quota in encrypted prefs.
- **Loading:** computed on IO dispatcher.
- **Empty:** zero usage bars with explanation.
- **Error:** dialog remains open on failure.
- **A11y:** progress bars have text equivalents.
- **Problems:** previously a top-level tab; now correctly nested, but the screen
  still carries more detail than the rest of Settings.
- **Missing:** per-item breakdown, "evict all unpinned".

### A10 · Settings
- **Purpose:** connection, sync truth, quota, unpair.
- **Primary:** sync now / unpair.
- **Secondary:** view sync issues, open Storage (a nested destination with its own
  back action).
- **Data:** host entity, `engine.issues()`, `counts()`.
- **Loading:** action states.
- **Empty:** "Not paired" when no host.
- **Error:** unpair is destructive and confirmed.
- **A11y:** sections labelled; dialog for unpair.
- **Problems:** op ids and stages shown to end users.
- **Missing:** rename device, diagnostics export, "forget this PC" explanation
  of what is deleted.

### A11 · Global feedback
- `AlertDialog` notices with tone-tinted OK, snackbar-like banners, tab badges.
- **Problems:** a modal dialog is used for non-blocking sync results; it
  interrupts reading.
- **Missing:** non-modal inline status for sync completion.

---

## Coverage summary

| Platform | Surfaces | Rendered and captured | Unrendered |
| --- | --- | --- | --- |
| Windows | 10 (5 destinations + editor + first run + dialogs + narrow layout) | 10 (Phase 6, 2026-11-30; light and dark where noted) | 0 |
| Android | 12 | 0 | 12 |

The single largest evidence gap is the entire Android surface. Every design
judgement about it in this document is a reading of Compose source, not an
observation.

## Phase 6 design review (2026-11-30)

A unified token and component layer was added on both platforms and every
Windows surface was reviewed in the running review build. Android was
recompiled and token-audited from source; it was not rendered.

| Surface | Reviewed | Fixed after review |
| --- | --- | --- |
| Overview (light/dark) | Hierarchy, hero card, stats, banners, recents, empty card grid | Banner measure capped at 92ch; document title capped at 24px; card grid and progress bar tokenized |
| Files (light, 1600/1280/1024/468) | Header, actions, root strip, toolbar, filters, table, details, selection | Search/tabs/refresh toolbar unified; selection bar wraps below 760px instead of clipping; details stays a card below the list at narrow widths |
| Editor (light) | Header, save state, toolbar, 72ch measure, line height | Title 27px → 24px; editor line-height 1.75; toolbar class unified |
| Activity | Split layout, conflict card, in-flight, recent changes, error state | Removed duplicate filename in conflict subtitle; in-flight metadata shows elapsed time instead of an op id; banner copy width |
| Devices | Header, pairing block, share access, revoked hosts | Resolve access-root IDs to share names; remove duplicate “Revoked” badge and duplicate header “Pair a phone” |
| Settings | Title, theme choices, shortcuts, storage, host status, filter row at 468px | `<h1>` “Access” → “Settings”; raw `✓` glyphs replaced with the icon family; TLS copy now says 1.3 or 1.2; six filters wrap instead of clipping the last option |
| Dialogs | Rename, delete, move, revoke, first run | Portal to `document.body` so the backdrop covers the rail and the sheet uses the true viewport width; sheet padding 10px → 16px; delete focuses Cancel, move lists full-width destinations |
| Pairing | Live QR, five-minute expiry, hand-entry values | Expired state no longer shows a stale code as typeable: QR is replaced by New code and the column explains the expiry. Numbered steps use accent, not success green. Dev fixture expiry now starts at request time so the QR can be reviewed |
| Dark mode | Canvas, text, metadata, solid toasts | Added `--on-danger/-warning/-success`; dark fills use dark labels (8.26–11.56:1 instead of white on light fills) |
| Context menu | Row right-click/Shift+F10 | Portalled for the same containment reason |
| Narrow layout (468px) | Rail, header, toolbar, table, details, sheet | Rail collapses to icons; toolbar wraps to three short rows; details moves below; no horizontal page overflow |

Evidence: `review-overview-light.png`, `review-files-light.png`,
`review-activity-light.png`, `review-devices-light.png`,
`review-devices-light-2.png`, `review-editor-light.png` and
`review-rename-dialog-light.png`. Screenshots lag one navigation in the capture
pipeline; DOM metrics were used for the final measurements.
