# Product quality spec — the details behind "feels like a real product"

Dated 8 December 2026. This is the non-visual half of the Columns direction: usability, motion,
accessibility, psychology and microcopy, written so a screen can be judged instead of admired.
Every rule below either is implemented on Windows Files now, or is the standard the remaining screens
must meet.

## 1. Density and reading

| Rule | Value | Why |
| --- | --- | --- |
| Row height (pointer) | 34 px | 12–14 files above the fold at 900 px, still ≥ 20 px of text height |
| Row height (touch/pen) | 48 px | `@media (pointer: coarse)`; a tablet is not a mouse |
| Header height | 30 px, sticky | column names must be present while scrolling 2,000 rows |
| File name | 13.5 px, 550 | the only loud thing in a row |
| Size / updated / type | 11.5 px mono, tabular | machine facts line up in a column, so they can be compared without reading |
| Hairline between rows | `line` at 62 % | a grid you can follow without a table's cage |
| Container | none | the page is the surface; a card around a table fights its own rules |

The first scan of a folder is a vertical one: names, then numbers. Anything that interrupts a vertical
scan (icon tiles, badges between columns, alternating colours) is removed.

## 2. Interaction contracts

- **Hover** is a 4 % tint, 90 ms. It never moves anything and never changes the cursor shape.
- **Selection** is a 2 px accent left marker plus a 9 % tint. The marker is what survives colour
  blindness, greyscale printing and forced-colours mode; the tint is confirmation.
- **Checkbox** appears on hover, focus or selection. It is never removed from the accessibility tree,
  only from the visual reading path.
- **Press** darkens the row (14 % accent) rather than translating it: a 34 px row that moves under the
  pointer reads as a card, not a list.
- **Focus** is a 2 px ring drawn *inside* the row so no row changes size or shifts the list.
- **Double-click opens; single click selects.** Enter opens; Space selects; F2 renames; Del deletes;
  Shift+F10 or the Context Menu key opens the row menu at the row.
- **Details** are opt-in and pinned once the user asks for them; until then the pane follows the
  selection and closes when the selection clears.
- **Deselect** is Esc, and Esc never closes the page before it clears a selection.

## 3. Motion

Four curves, four jobs — one easing for everything was why hover felt heavier than the action.

| Job | Duration | Curve | Notes |
| --- | --- | --- | --- |
| Hover / tint | 90 ms | `cubic-bezier(.2,0,0,1)` | must land before the pointer leaves |
| Press | 70 ms | `cubic-bezier(.34,1.42,.64,1)` | a hair of overshoot, never on arrival |
| Arriving surface (pane, sheet, dialog) | 170–220 ms | `cubic-bezier(.16,1,.3,1)` | transform and opacity only |
| State text change (save, route) | 120 ms | linear | crossfade; no spinner for a state you can name |

Removed on purpose: **row entrance stagger**. A list that fades in row by row delays the first useful
scan and is the most common "AI product" tell. Rows appear at once; only overlays animate in.

Nothing animates `width`, `height`, `top`, `left` or `margin`. Everything is reversible mid-flight.
Under `prefers-reduced-motion` transitions collapse to 1 ms and presses lose their scale; under
`prefers-reduced-transparency`, materials become solid.

## 4. Accessibility

- Contrast ≥ 4.5:1 for text, ≥ 3:1 for glyphs and the selection marker; verified by the design
  checker on the boards and by `--text-3` values in the sheet.
- State is **never colour alone**: every state has a word (`unsent`, `kept offline`, `needs you`).
- Focus is visible on every control, including filled buttons (ring offset 3 px) and rows (inset ring).
- Row semantics: `role="table"` / `role="row"` / `role="cell"`, `aria-selected`, and an accessible name
  of `name, type, selected` so a screen reader hears the same three facts a sighted user scans.
- Selection changes are announced politely (`role="status" aria-live="polite"`), not assertively, and
  the count is the message.
- Keyboard documentation is **not** body text under the table: it belongs in the shortcut sheet, or in a
  `title`/accessible description.
- Forced colours: the selection marker becomes an outline, glyphs become `CanvasText`, focus becomes
  `Highlight`. Nothing depends on a colour that the OS may have replaced.
- Text at 200 %: rows grow, columns keep their alignment, nothing clips; the rail collapses to icons.

## 5. Psychology, applied honestly

| Effect | Where it shows |
| --- | --- |
| Zeigarnik (unfinished work stays salient) | `1 unsent · 1 conflict` in the status line, and the row marker — never a toast that disappears |
| Peak–end | the last thing a save does is confirm *where* the file now lives: `Saved on PC · rev 7 · 09:14` |
| Progressive disclosure | history opens from the file, not from a permanent panel; details are opt-in |
| Direct manipulation | rename happens in the row; move shows the destination before committing |
| Fitts's law | row is a full-width target; destructive actions sit apart from frequent ones |
| Hick's law | one primary action per view; filters are a row of words, not a wall of chips |
| Loss aversion | destructive confirms name what moves to trash and that it is recoverable; nothing says "permanently" |
| Consistency | one word per state across both platforms (`needs you`, `kept offline`, `unsent`) |
| Competence signal | real metadata everywhere: revision, origin device, kernel-level sizes, path in full |

## 6. Microcopy

- Verbs, second person, no system voice: "Add folder", not "Folder addition".
- One sentence per state; the second sentence only explains a consequence the user cannot see.
- Name the thing: `This workspace holds one file, so there is nowhere to put another.` Never
  "Operation not permitted".
- Numbers are exact or omitted: `6 items · 1 unsent`, not "several items".
- No exclamation marks, no "Oops", no emoji.
- Errors state what happened, what is safe, and the one action: `The name "CON" is reserved by Windows.
  Choose another name.` with the field focused.
- Empty states are an invitation, not an apology: `No files yet · + new file`.
- Timestamps are relative under a day (`09:14`, `yesterday`), absolute beyond it.

## 7. What is implemented now, and what is not

Implemented in `apps/windows`:
- flat, ruled Files surface; 34 px rows; mono numeric columns; sticky header;
- selection marker + tint; checkbox on hover/focus only; inset focus ring; 48 px rows on coarse pointers;
- row entrance stagger removed; hover/press timings tightened;
- subtitle reduced to the facts (`6 documents · one shared location`);
- keyboard hint removed from the selection bar, selection count announced politely;
- forced-colours marker, reduced-motion safety net inherited from the sheet.

Not yet: the columns browser (the artifact is the approved target, `Browse.tsx` still uses the
table), the document overlay, Android density/motion parity, and the details pane's slide.
