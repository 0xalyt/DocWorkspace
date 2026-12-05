# The recent list says the same thing to assistive technology as the file table

Written against: working tree at `4521228` + layout-shift fixes.

## Evidence chain

- Surface: `apps/windows/src/views/Home.tsx`, the "Recently changed" list.
- Problem: the column labels (`NAME · SIZE · UPDATED`) are pixels only — `<div className="wl-cols" aria-hidden>` — while the Files table's labels are `role="columnheader"` inside a `role="table"`. Two visually identical objects, two different meanings.
- Design evidence: `docs/design/DESIGN_SYSTEM.md` ¶185 — "Column header shares the row's grid… Sticky, 1 px bottom rule, 10.5 px uppercase `--text-3`." The contract defines one column-header treatment for the product; the Files table implements it as a table, the recent list implements its appearance only.
- Owner: `apps/windows/src/views/Home.tsx` (structure), `design-system.css` (`.wl-cols`, `.wl-row`).
- Scope and affected surfaces: Home only. No other surface uses `.wl-cols`.
- Uncertainty: none.

## Design decision

Make the recent list a table in semantics as well as appearance: a `role="table"` region with a labelled header row, one `role="row"` wrapping each row button, and `role="columnheader"` on the three labels. The visual treatment does not move a pixel; what changes is that a screen reader can say "Updated, 34 min ago" instead of reading four numbers with no column names.

## Reuse

- The Files table's pattern: `role="table"` + `role="row"` + `role="columnheader"` (`Browse.tsx`, the table around `.doc-head`).
- `.wl-cols` and `.wl-row` — unchanged visually; the grid already matches.
- Exemplar: `Browse.tsx` header row.

## Changes

1. `apps/windows/src/views/Home.tsx`
   - Change: wrap the labels and the list in a `role="table"` container with `aria-label="Recently changed documents"`; labels become `role="columnheader"` (the empty leading cell becomes `role="presentation"`); each `<li>` gains `role="row"`; the row's inner `<button>` stays the interactive element (a row is not focusable, the button inside it is).
   - Preserve: the `<button className="wl-row">` hit area and keyboard behaviour, the `.wl-cols` grid, the empty and skeleton states, and the `aria-hidden` on the format chip.
   - Verify: in the accessibility tree the list exposes a table with three named columns; tabbing still lands on each row button; the visual layout is byte-identical in a screenshot.

## Scope

- Inherit: nothing.
- Verify: Home at 1440 and 640, with 0, 1 and 8 recent files; `scripts/a11y_probe.mjs` still reports 0 unnamed, 0 contrast, 0 undersized.
- Exclude: the Files table (already correct) and the Activity list (no columns).

## Validation

- Product: Home shows a correct table in the accessibility tree and identical pixels.
- Interface: 1440 × 900, 640 px, keyboard Tab/Enter on each row, screen-reader reading of a row.
- System: reuses the Files pattern; no new primitive, no CSS change.
- Repository: `npx tsc --noEmit` → 0; `npx vitest run` → 25 passed; `node scripts/a11y_probe.mjs <url>` → 0 / 0 / 0.

## Stop conditions

- Stop if `role="row"` on a list item breaks the button's focus ring or the row's click target; in that case convert the list to a `div` grid rather than bending ARIA.

## Design documentation

- After acceptance: record in `DIRECTION_PACK.md` §10 that both document lists share one table contract.
