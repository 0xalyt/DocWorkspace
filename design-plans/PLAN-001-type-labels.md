# Formats stop wearing a state badge

Written against: working tree at `4521228` + layout-shift fixes.

## Evidence chain

- Surface: `apps/windows/src/views/Browse.tsx`, the document table's last cell, rendered at `/#/browse`.
- Problem: the cell renders formats ("Word", "PDF", "Excel", "Image") in `Badge`, the same component and visual form used in that column for "Missing", "Not indexed" and "View only".
- Design evidence: `docs/design/DESIGN_SYSTEM.md` ¶207 — "A badge states a **state** (Paused, View, Missing), never a count."
- Owner: `apps/windows/src/views/Browse.tsx` (cell), `components.tsx` (`Badge`), `design-system.css` (`.state-quiet`).
- Scope and affected surfaces: Files table only. No other surface renders formats in a badge.
- Uncertainty: none.

## Design decision

A badge in this table must mean one thing: a condition that needs attention. A format is not a condition — it is what the file is — so it becomes quiet text, the same treatment plain text files already receive ("Text"). The column then reads: quiet labels for kinds, badges only for exceptions.

## Reuse

- `Badge` (`components.tsx`) — unchanged, kept for states.
- `.state-quiet` (`design-system.css`) — the existing quiet-label class already used for "Text".
- Exemplar: the same cell's `!TEXT_CAPABILITIES` branch and the `Editable` branch that now reads "Text".

## Changes

1. `apps/windows/src/views/Browse.tsx`
   - Change: replace `<Badge>{externalLabel(entry)}</Badge>` with `<span className="state-quiet">{externalLabel(entry)}</span>`. Leave `<Badge tone="danger">Missing</Badge>`, `<Badge tone="warning">Not indexed</Badge>` and `<Badge>View only</Badge>` exactly as they are.
   - Preserve: the `externalLabel()` extension fallback (Excel, PowerPoint, CSV, Archive), the column width, the sort, and the row's hit area.
   - Verify: in the Files table, "Word" and "Excel" render as quiet text at the same optical weight as "Text"; "Missing" still renders as a red badge.

## Scope

- Inherit: nothing else consumes `externalLabel`.
- Verify: the files table at 1440 and 640 px; the details pane for a `.docx` row (it reads the same capability map and must not change).
- Exclude: badges elsewhere (Activity outcomes, Settings states), which are states and correct.

## Validation

- Product: open Files in the fixture build, confirm every format is quiet text and every exception is a badge.
- Interface: 1440 × 900 and 640 px; a folder containing `Roadmap.docx`, `Budget 2026.xlsx`, a missing `.md`, and a view-only file; keyboard focus on each row.
- System: no new component, no new token; `Badge` keeps a single meaning.
- Repository: `npx tsc --noEmit` → 0; `npx vitest run` → 25 passed; `npm run build` → success.

## Stop conditions

- Stop if another surface is found rendering a format in `Badge`; that surface joins this plan rather than getting its own.

## Design documentation

- After acceptance: extend `DESIGN_SYSTEM.md` ¶207 with one clause — "A format is a label, not a badge" — and note it in `DIRECTION_PACK.md` §10.
