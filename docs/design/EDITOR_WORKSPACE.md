# DocWorkspace — Phase 4: the Android editor as a workspace

Phase 4 rebuilt the phone editor around one rule: the text the user typed is the
most valuable thing in the product. Everything else — header, tools, status,
haptics — exists to make that text safe, reachable and honest about where it is.

This document records the behaviour that shipped and the evidence behind it. The
supporting pure logic is in `core/EditorTools.kt`; the surface is
`ui/EditorScreen.kt`.

## 1. What the editor promises

- The header names the document, where it lives (folder and PC), whether it can
  be edited, whether it is saved on this phone, and what the PC has confirmed.
- A keystroke is not lost to tab navigation, backgrounding, rotation or process
  recreation.
- A synchronization update never replaces text the user is editing.
- Save language never claims the PC has a change before the PC has confirmed it.
- Tools match the format. Formats that cannot be edited say so instead of showing
  a disabled-looking editable field.

## 2. Where the truth lives

| Layer | Holds | Written when |
| --- | --- | --- |
| Compose buffer | `TextFieldValue` (text + selection) | every keystroke |
| Saved instance state | text and baseline, capped at 200,000 chars | configuration change / process recreation |
| Journal | `journal/<fileId>.md` | 500 ms after typing stops; immediately on stop/close |
| Room draft row | pointer + base revision + metadata | with the journal write |
| Outbox op | the change to send | with the draft |
| Host revision | the committed file | when the PC applies and returns a revision |

The journal is written first and fsynced; the row follows. `Repository` keeps a
monotonic draft version per file plus a `draftLock`, so a slow autosave that
finishes after a newer save cannot overwrite it. Draft write and outbox enqueue
happen under the same lock (`saveDraftAndQueue`), so the queue can never disagree
with the bytes on disk.

`DocSnapshot.hasDraft` is set when a draft exists. The editor skips the remote
pull in that case, which is why an incoming PC revision does not reset the
buffer. Disk or PC content is adopted only when the buffer is clean, and the
caret is carried across when the old offset still exists in the new text.

## 3. Never lose a keystroke

- Autosave is debounced at 500 ms. The pending write captures the exact text and
  `baseRev` it was scheduled for, so a later keystroke cannot be saved with an
  older base.
- The journal write runs under `NonCancellable`; leaving the screen does not
  cancel it mid-write.
- `ON_STOP` flushes the current buffer; disposing the editor flushes again; the
  back action and the Close button flush before leaving.
- The open target is saved with a nullable `EditTarget` saver and restored once
  after process recreation, and only when the host is available. A normal close
  clears it, so reopening the app does not resurrect an old document.
- Caret and selection are remembered per file in preferences
  (`editor_cursor_<fileId>`) and restored the next time that file opens.

## 4. Save language

One badge in the header and one line in the footer use the same vocabulary:

| Condition | Label | Meaning |
| --- | --- | --- |
| Not editable | Read only | The PC did not grant editing, or the format/length cannot be edited |
| Autosave in flight | Saving here… | The journal write is running |
| Buffer differs from baseline | Unsaved changes | Typing has not yet reached the journal |
| Conflict | Needs decision | Both versions are kept; a choice is required |
| Rejected / recovery | Needs attention | The PC refused or could not prove the outcome |
| Op in flight | Sending… | The change is being pushed |
| Queued or paused | Waiting for Windows | Saved here; the PC has not been reached |
| Unknown outcome | Confirming… | The push may have landed; the app is checking |
| Commit seen, reconcile pending | Windows saved it · confirming | The PC committed; the app is reading it back |
| Reconciled | Saved to Windows | The PC's revision matches the local text |
| Local only | Saved on this phone | Durable here, not yet on the PC |

The last three are deliberately distinct. "Saved to Windows" is only shown after
reconciliation, never after the request was merely accepted.

## 5. Tools by format

| Format | Editing | Tools |
| --- | --- | --- |
| TXT | Full | Find/replace with match case, previous/next, replace, replace all and live counts; undo/redo; select all; word and character counts; line:column |
| Markdown | Full | Write/Preview switch; H1; bullet list; link; code block; selection formatting (bold, italic, inline code, link); preview rendered by `MarkdownPreview.kt` |
| JSON | Full, tolerant | Background highlighting of keys, strings, numbers and literals; **Format**; validation with line and column. Invalid JSON never blocks typing and never discards text; Format is refused with the first error instead |
| XML and other text | Viewing | Read-only field, no format tools advertised |
| Non-text (PDF, Office, images) | None | Read-only banner that states the format opens outside the app |
| Missing / deleted / over limit / no permission | None | Named banner explaining which condition applies |

Undo history keeps 50 steps, reduced to 6 above 200,000 characters so a large
document does not multiply its memory use.

## 6. Keyboard, selection and IME

- Caret scrolling uses the `TextLayoutResult` and the measured viewport, so the
  caret is brought back into view after typing, pasting and jumps from find.
- IME insets are applied to the editor; the bottom action row is hidden while the
  keyboard is open so it cannot cover the caret or the text.
- Hardware keys: `Ctrl+S` save and send, `Ctrl+F` find, `Ctrl+Z` undo, `Ctrl+Y`
  and `Shift+Ctrl+Z` redo, `Ctrl+A` select all, `Escape` closes find or preview
  first and the editor last.
- Haptics are selective: open, save, undo/redo, preview toggle, close and
  conflict. Typing does not buzz.

## 7. Large documents

- Saved instance state carries at most 200,000 characters. Above that the text
  is restored from the journal instead, so a rotation on a large document does
  not blank the field.
- JSON highlighting is skipped above 200,000 characters; the document stays
  editable.
- Documents above `Capabilities.MAX_EDITABLE_BYTES` (1,500,000 bytes) open
  read-only with an explanation rather than an editor that would be discarded.

## 8. Evidence

- `EditorToolsTest`: 19 JVM tests covering find matches (case-sensitive and not),
  replace and replace-all offsets, word and character counts including surrogate
  pairs, line/column, inline and line Markdown toggles, heading levels, link and
  code insertion, undo/redo bounds, and strict JSON validation/formatting.
- Full Android suite: **119 tests across 14 result files, 0 failures, 0 errors,
  0 skipped**.
- `gradlew.bat :app:testDebugUnitTest` and `:app:assembleRelease`: both exit 0.
- APK: `release/DocWorkspace.apk`, 8,411,133 bytes.

### Not verified

There is no Android device, emulator or `adb` on this machine. The following are
compiled and unit-backed, never observed: rapid typing with a real IME,
multilingual composition, caret scrolling inside the keyboard area, rotation and
process death on a device, force-stop inside the debounce window, haptics,
external keyboards, accessibility traversal, and frame behaviour on a 200,000
character document. These are environment limits, not claims that the behaviour
is correct; `docs/quality/KNOWN_ISSUES.md` lists them.

## 9. Implementation map

| Concern | Source |
| --- | --- |
| Find/replace, counts, line/column | `core/EditorTools.kt` (`EditorTools`, `ReplaceResult`) |
| Markdown edits | `core/EditorTools.kt` (`toggleInline`, `toggleLinePrefix`, `toggleHeading`, `insertLink`, `insertCodeBlock`) |
| JSON parser, formatter, spans | `core/EditorTools.kt` (`validateJson`, `formatJson`, `jsonSpans`) |
| Undo/redo | `core/EditorTools.kt` (`EditorHistory`) |
| Journal, versions, outbox lock | `data/Repository.kt` |
| Selection and target persistence | `ui/AppController.kt`, `ui/App.kt` |
| Editor surface | `ui/EditorScreen.kt` |
| Markdown renderer | `ui/MarkdownPreview.kt` |
