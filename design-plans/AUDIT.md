# improve-ui audit — Windows Files and Android Browse

Written against: working tree at `4521228` plus the uncommitted layout-shift fixes
(2026-12-05). The audit reads; it changed nothing outside `design-plans/`.

## Design language

- **Audited surface:** Windows host — the Files destination (`apps/windows/src/views/Browse.tsx`) and everything it renders in the fixture build. Android — `BrowseScreen.kt`, audited at source only.
- **Design sources:** `docs/design/DESIGN_SYSTEM.md` (tokens, component contracts, badge rule ¶207, column-header contract ¶185), `apps/windows/src/design-system.css` (the winning token layer), `docs/design/SCREEN_DESIGN_SPECIFICATION.md`, and the rendered surface at `http://127.0.0.1:4173/#/browse` (production build, fixtures).
- **Documented decisions:** badges state a *state* ("Paused", "View", "Missing") and never a type or a count; the file table's column header shares the row's grid and uses `role="columnheader"`; hairline sections over cards (approved 5 Dec, `DIRECTION_PACK.md` §10).
- **Governing owners and consumers:** `components.tsx` (`Badge`, `SkeletonRows`), `views/Browse.tsx`, `views/Home.tsx`, `design-system.css` (`.doc-head`, `.doc-row`, `.wl-cols`, `.state-quiet`).
- **Explicit exceptions:** None documented.

## Findings

| # | Problem | Evidence | Proposed change | Scope | Confidence |
| --- | --- | --- | --- | --- | --- |
| 1 | The Files table's Type column renders formats inside `Badge` ("Word", "PDF", "Excel", "Image"), and the badge contract says a badge states a state, never a type. Two different meanings now share one visual form in the same table, where "Missing" and "View only" are also badges. | Contract: `DESIGN_SYSTEM.md` ¶207. Runtime: `Browse.tsx` renders `<Badge>{externalLabel(entry)}</Badge>` in the same cell that renders `<Badge tone="danger">Missing</Badge>`; screenshot `docs/design/evidence/review/desktop-browse.png`. | Render formats as quiet text with the existing `.state-quiet` class; reserve `Badge` for states. | `apps/windows/src/views/Browse.tsx` (one cell), no CSS change | High |
| 2 | Home's recent list has column labels that are visually identical to the Files table's, but they are `aria-hidden` and carry no table semantics, while the Files header is `role="columnheader"` inside `role="table"`. The same visual object has two different meanings to assistive technology. | Contract: `DESIGN_SYSTEM.md` ¶185 ("Column header shares the row's grid"). Runtime: `Home.tsx` `<div className="wl-cols" aria-hidden>`; `Browse.tsx` `<div role="table">` + `<span role="columnheader">`. | Give the recent list the same table semantics as Files: `role="table"` on the list wrapper, `role="row"` per item, `role="columnheader"` on the labels. | `apps/windows/src/views/Home.tsx` (structure only) | High |

Both findings are presentation or semantics, which is in scope for this skill. Neither changes whether a feature works.

## Android

`BrowseScreen.kt`, `HomeScreen.kt`, `EditorScreen.kt` were read in full. Candidates examined and **rejected at the proof gate**, not reported:

- *Row density differs from Windows.* Rejected: density is a platform convention, not a documented contract, and the skill requires rendered or user evidence for hierarchy and clarity claims.
- *Two labels for the same concept across platforms.* Rejected: no contradiction survives checking — both call the destination "Files" and the actor "Phone".
- *Compose theme tokens drift from the CSS token set.* Rejected: `Theme.kt`'s `DarkPalette.accent` is `#9FB8FF`, matching the CSS exactly (this was investigated on 5 Dec and closed as a documentation error, not a code one).

The Android surface has **no rendered evidence** — the current build cannot be installed on the attached phone (`INSTALL_FAILED_USER_RESTRICTED`). The skill forbids turning hierarchy, prominence, density or clarity into findings without rendered or user evidence, so this audit reports `No supported findings were found.` for Android rather than a list of guesses.

## Improve first

**Finding 1**, the badge overloading formats. It is the cheapest of the two to verify (one cell, one class), it repairs a documented contract rather than a preference, and it removes a real ambiguity in the densest screen: after it, every badge in the table means "something is wrong or restricted", and every plain label means "this is what the file is".
