# DocWorkspace — Motion Specification (Windows working notes)

> **Superseded — 4 December 2026.** This motion document was written before the
> interface was rebuilt. The current authority is `docs/design/MOTION_AND_INTERACTION.md`. This file is kept
> for history: it is not wrong about the plan, but it no longer describes the build.
> See `docs/INDEX.md` for what is authoritative.

> Canonical, cross-platform specification: `MOTION_SPECIFICATION.md`. This file
> keeps the original Windows catalogue and measurements.

Motion here explains a state change. It never delays work, never loops, and
never runs for decoration. All values below exist in
`apps/windows/src/index.css`; none are aspirational.

Tokens: `--dur-fast 110ms`, `--dur 170ms`, `--dur-slow 300ms`,
`--ease cubic-bezier(.22, 1, .36, 1)` (enter/settle),
`--ease-in cubic-bezier(.4, 0, 1, 1)` (exit).

| # | Interaction | Trigger | From → To | Duration / curve | Interruption | Reduced motion |
| --- | --- | --- | --- | --- | --- | --- |
| 1 | Section change | Rail click, `Ctrl+1…4` | Incoming page `opacity 0, translate3d(±9px, 4px, 0)` → identity | 260ms `--ease` | A new click restarts the animation on the new page; the old page unmounts immediately, so work is never queued behind it | Duration collapses to 0.001ms; only the destination state remains |
| 2 | Section direction | Rail order | Forward travels from the right (`+9px`), back from the left (`-9px`), driven by `main[data-dir]` | as #1 | Direction is recomputed per click; no queued transitions | as #1 |
| 3 | File rows settle | Folder load, sort, search | `opacity 0, translateY(3px)` → identity, staggered 12ms per row, capped at 78ms | 220ms `--ease` | Re-render replaces rows; a new list restarts at the first row | as #1 |
| 4 | Row hover | Pointer over a row | Background to `--surface-2` plus a 40% accent leading edge; folder chevron nudges 2px | 170ms `--ease` | Leaving reverses immediately; no residual offset | Colour change only, no translation |
| 5 | Selection | Click, arrow keys, Space | Tint `--accent-soft` + solid 2px accent edge | 170ms `--ease` | Selection is state; it never animates between rows, so rapid arrow keys stay exact | Instant |
| 6 | Details pane | `i` button, selection | Pane reveals `opacity 0, translateY(-5px)` → identity | 200ms `--ease` | Closing removes the node; reopening restarts | Fade only |
| 7 | Disclosure panels | Devices / Settings "Details" | Panel reveals from the header; chevron rotates 0° → 90° | 220ms / 170ms `--ease` | Toggling mid-flight retargets the rotation | Panel appears instantly, chevron snaps |
| 8 | Toast enter | Any host result | `opacity 0, translate(-50%, 9px), scale(.985)` → identity | 240ms `--ease` | A new toast replaces the old one and restarts its lifetime | Appears in place |
| 9 | Toast lifetime | After 5s | 2px hairline `scaleX(1)` → `scaleX(0)` | 5000ms linear | Dismiss stops the line and starts the exit | Hairline is static; toast still auto-dismisses |
| 10 | Toast exit | Timer or Dismiss | → `opacity 0, translate(-50%, 8px), scale(.985)` | 170ms `--ease-in` | Node unmounts after 180ms | Instant removal |
| 11 | Button press | Pointer down | `translateY(1px)`; primary also takes an inset shadow | 110ms | Release restores; no bounce | No transform |
| 12 | Rail press | Pointer down | `translateY(1px)` | 110ms | — | No transform |
| 13 | QR presentation | Pairing session created | `opacity 0, scale(.97)` → identity | 260ms `--ease` | New code restarts the reveal | Instant |
| 14 | Storage meter | Settings load | Each segment `scaleX(0)` → width, origin left, 60ms stagger | 560ms `--ease` | Rescan re-animates from the new values; width itself transitions in 170ms | Segments render at final width |
| 15 | Banner | Error, conflict, guard | `opacity 0, translateY(-5px)` → identity | 190ms `--ease` | Replacing the banner restarts | Instant |
| 16 | Leave guard dialog | Unsaved navigation | Backdrop fades 130ms; dialog `translateY(6px) scale(.99)` → identity 180ms | as listed | Backdrop click cancels; no close animation blocks the decision | Instant |

## Rules enforced in code

- Only `transform` and `opacity` are animated; no layout properties, no blur,
  no `transition: all`.
- No animation gates a network or disk operation. Saves, scans, pairing and
  restores start immediately and report their own state.
- Lists never re-stagger on unrelated state changes: the stagger is a CSS
  `animation` on mount, not on every render.
- Focus rings are not animated; they appear with the focus change.
- `prefers-reduced-motion: reduce` collapses every animation and transition to
  0.001ms and disables smooth scrolling globally, while preserving all state
  changes.

## Not yet specified

- Compose motion for Android (navigation, bottomsheet, list item placement) is
  not implemented; see the acceptance matrix.
- There is no captured recording of the Windows transitions, so smoothness is
  asserted from implementation + stills only.
