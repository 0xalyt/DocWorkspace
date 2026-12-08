# Interaction and motion specification (proposal)

Behaviour first, animation second. Every transition below exists to explain a cause; if a state change
can be shown without motion, it is. Reduced-motion users get the end state instantly, with the same
information.

## 1. Interaction contracts

### Opening a folder
- Windows: double-click, `Enter`, or single-click in the breadcrumb's parent segment. Contents replace in
  place; header and breadcrumb update; scroll resets to top. If the folder is already cached, rows render
  immediately with a 2 px top progress rule while the live listing arrives.
- Android: single tap. The list cross-fades (120 ms). Back returns to the parent **with the previous scroll
  offset restored**; this is non-negotiable — a file manager that loses position is unusable.

### Selecting files
- Windows: click selects (6 % ink fill, 2 px left rule), `Ctrl` toggles, `Shift` ranges, `Ctrl+A` all,
  `Esc` clears. Selection shows in the status bar: `3 selected · 42 KB` and a contextual toolbar replaces
  the filter row.
- Android: long-press enters selection with a haptic tick; taps toggle; the bottom bar is replaced by a
  contextual bar (Share, Move, Rename, Delete, More). Back exits selection before navigating.

### Context menu
- Windows: right-click or `Menu` key at the cursor; items: Open, Open on PC, Rename (F2), Move…, Duplicate,
  Download, Versions, Delete (Del). Destructive items separated by a rule and never first.
- Android: long-press → bottom sheet with the same items, ordered identically, plus "Open with…".

### Creating a file
- Windows: `Ctrl+N` or the toolbar's primary. An inline row appears at the top of the table with the name
  field focused and the extension guessed from the current filter. `Enter` creates, `Esc` cancels. The row
  persists until the host confirms, labelled `creating…`; on commit it becomes a normal row.
- Android: header `+` opens a sheet with name, extension and optional starting text. On confirm the sheet
  closes and a **pending row** appears in the list — never a toast. The row shows `Waiting for the PC` →
  `Creating on the PC…` → disappears when the real row arrives.
- Never: optimistic "created" before the host answers.

### Saving
- Windows editor: `Ctrl+S`. The sync line under the title goes `Saving…` → `Saved on PC · rev 8 · 09:14`,
  or `Needs you — changed on your phone` with two actions.
- Android editor: explicit Done/Save; the same three states. A save while offline reads `Saved on this
  phone · will send` and is never green.
- The save is confirmed only after the host returns the committed revision and hash; the UI may show
  `Saving…` with a thin indeterminate rule, but must not show success early.

### Sync feedback
- One route line in the rail/status: `LAN · 41 ms`, `RELAY · 128 ms`, `OFFLINE · retrying in 8 s`.
- One queue line when work is pending: `3 unsent edits` (accent) with a tap to the queue.
- Progress is a 2 px rule under the header, never a modal, never a full-screen spinner.

### Switching devices / connection states
- Changing the address or route keeps the same UI; the route line updates and the list marks itself stale
  (`showing saved copy`) until the first successful listing.
- Revoked access: a full-width notice `This phone's access was revoked on GARV. Pair again.` with one
  action; sync stops; nothing retries.

### Errors and recovery
- Errors appear **where the work is**, not as a toast: the save line, the row, or the pane.
- Every error names: what happened, what is safe, what to do. Example: `The name "CON" is reserved by
  Windows. Choose another name.` with the field focused and the invalid characters selected.
- Conflicts open a comparison: `PC version (rev 9, 09:12)` vs `This phone (based on rev 7)`; actions Keep
  PC, Keep phone, Keep both. Both copies remain on disk regardless.

### Restoring a version
- Details → Versions: a list (`rev 8 · phone · 09:14 · 12.4 KB`). Selecting shows a read-only preview and,
  for text, a diff. `Restore` is a destructive-adjacent action: it creates a **new revision** whose content
  equals the old one — history is never rewritten. Confirmation states that plainly.

### Motion rules
- Never animate layout that the user is reading; animate the arriving thing instead.
- No bounce, no spring overshoot, no attention-seeking loops. One-shot only.
- Interruptible: a second action cancels the first transition cleanly.
- Reduced motion: durations become 0, opacity transitions remain at 80 ms maximum.

## 2. Motion catalogue

| # | Interaction | From → To | Duration | Easing | Notes |
| --- | --- | --- | --- | --- | --- |
| M1 | Open folder (cached) | list fades 0→1, old list 1→0 | 120 ms | `cubic-bezier(.22,1,.36,1)` | crossfade only, no slide; scroll resets |
| M2 | Open folder (remote) | 2 px progress rule grows 0→60 %, then to 100 % on load | 180 ms in, 120 ms out | ease-out | never blocks input |
| M3 | Row hover (Windows) | background 0→3 % ink | 90 ms | linear | pointer only |
| M4 | Row select | 3 % → 6 % ink + left rule 0→2 px | 110 ms | ease-out | rule animates width, not position |
| M5 | Details pane | translateX 320→0, scrim 0→12 % | 170 ms | `(.22,1,.36,1)` | reverse on close, 140 ms |
| M6 | Context menu | opacity 0→1, scale .98→1 | 110 ms | ease-out | origin at cursor; no slide |
| M7 | Inline create row | height 0→44, opacity 0→1 | 150 ms | ease-out | field focused after motion ends |
| M8 | Pending → real row | pending row fades 1→0, real row 0→1 in the same slot | 160 ms | linear | no reflow above/below |
| M9 | Save state change | sync line crossfades text, 12 px dot pulses once | 140 ms | linear | no spinner; the line is the progress |
| M10 | Conflict arrival | banner height 0→auto | 200 ms | ease-out | accent rule at 2 px, one pulse |
| M11 | Android folder open | list translateX 12→0 + fade | 160 ms | `(.22,1,.36,1)` | back reverses; scroll restored |
| M12 | Android selection | contextual bar slides up 56 px | 180 ms | ease-out | bottom bar fades under it |
| M13 | Android sheet | translateY 24→0 + fade | 220 ms | `(.22,1,.36,1)` | dismiss 160 ms |
| M14 | Connection change | route line text crossfade; no layout jump | 200 ms | linear | dot colour changes after text |

Tokens: `--dur-1: 110ms`, `--dur-2: 170ms`, `--dur-3: 300ms`; `--ease-out: cubic-bezier(.22,1,.36,1)`,
`--ease-in: cubic-bezier(.4,0,1,1)`, `--ease-linear: linear`. Compose mirrors as
`tween(durationMillis, easing = FastOutSlowInEasing)` for M1–M4 and `LinearEasing` for M9/M14.

## 3. Feedback and accessibility

- Haptics (Android): selection tick (`TextHandleMove`), destructive confirm (`LongPress`), failed save
  (`Reject`). Windows: none; use the sync line.
- Focus: a 2 px ink outline with 2 px offset, always visible for keyboard users, never on mouse click.
- Announcements: a save announces `Saved on PC, revision 8`; a conflict announces `1 file needs you` via a
  polite live region; errors are assertive once, never repeated.
- Minimum targets: 40 px desktop, 48 px Android; rows are full-width targets.
- Reduced motion: M1, M3–M8, M11–M13 become instant; M2 keeps a static progress rule; M9/M14 crossfade at
  80 ms.
- Text scaling: layouts must survive 200 %; rows become two-line, never clip. Toolbar collapses to overflow
  at 150 %.
