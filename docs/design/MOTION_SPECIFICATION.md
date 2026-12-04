# DocWorkspace — Motion Specification

> **Superseded — 4 December 2026.** This motion document was written before the
> interface was rebuilt. The current authority is `docs/design/MOTION_AND_INTERACTION.md`. This file is kept
> for history: it is not wrong about the plan, but it no longer describes the build.
> See `docs/INDEX.md` for what is authoritative.

Motion explains a state change. It never delays work, never loops for
decoration, and never becomes the only signal that something happened.

## 1. Tokens

| Intent | Windows | Android |
| --- | --- | --- |
| Press / micro feedback | `--motion-fast` 110ms | `DocMotion.FAST` 120ms |
| Hover, focus, colour | `--motion-base` 170ms | `DocMotion.MEDIUM` 200ms |
| Enter / settle | `--motion-slow` 260ms | `DocMotion.SLOW` 280ms |
| Page change | 260ms | `DocMotion.PAGE` 260ms |
| Exit | `--motion-ease-in` 170ms | `DocMotion.FAST` with exit |
| Enter curve | `cubic-bezier(.22,1,.36,1)` | `FastOutSlowInEasing` |
| Standard curve | `cubic-bezier(.2,.8,.2,1)` | `FastOutSlowInEasing` |

Windows also exposes `--motion-slower` (300ms) for the storage meter. Android
uses `DocMotion.duration(base)`, which returns 0 when the system animation scale
is off.

## 2. Windows catalogue

| # | Interaction | Trigger | From → to | Duration | Interruption |
| --- | --- | --- | --- | --- | --- |
| 1 | Section change | Rail click, Ctrl+1…5 | Incoming page opacity 0 + translate(±9px, 4px) → identity | 260ms `--motion-ease` | A new click unmounts the old page and restarts on the new one; no queue |
| 2 | Section direction | Rail order | Forward enters from the right, back from the left (`main[data-dir]`) | as #1 | Direction recomputed per click |
| 3 | File rows settle | Folder load, sort, filter | opacity 0 + translateY(3px) → identity, 12ms stagger, capped at 78ms | 220ms | New data replaces rows; a fresh list restarts at row one |
| 4 | Row hover | Pointer over a file row | Background `--surface-2`, 2px accent edge at 40%, chevron +2px | 170ms | Leaving reverses immediately |
| 5 | Selection | Click, arrows, Space | Tint + solid 2px edge | 170ms | State change only; no travel between rows, so fast arrows stay exact |
| 6 | Details pane | Info button, selection | Reveal opacity 0 + translateY(−5px) → identity | 200ms | Closing removes; reopening restarts |
| 7 | Disclosure | Devices/Settings “Details” | Panel reveal; chevron 0→90° | 220/170ms | Toggle retargets rotation |
| 8 | Dialog enter | Rename, move, delete, revoke | Backdrop fade; panel opacity 0 + translateY(6px) + scale(.99) → identity | 130/180ms | Backdrop click cancels; no exit blocks the decision |
| 9 | Bottom sheet | Dialog below 640px | translateY(18px) + opacity 0 → identity | 260ms | Resize while open re-targets; Escape cancels |
| 10 | Context menu | Right-click, Shift+F10 | Appears at the pointer; no scale animation | Instant | A new menu replaces the old |
| 11 | Toast enter | Any host result | opacity 0 + translate(−50%, 9px) + scale(.985) → identity | 240ms | A new toast restarts the lifetime |
| 12 | Toast lifetime | 5s after entry | 2px hairline scaleX(1) → 0 | 5000ms linear | Hover/focus pauses; dismiss starts exit |
| 13 | Toast exit | Timer, Dismiss | → opacity 0 + translate(−50%, 8px) + scale(.985) | 170ms | Node removed after 180ms |
| 14 | Button press | Pointer down | translateY(1px); primary adds inset shadow | 110ms | Release restores; no bounce |
| 15 | Rail press | Pointer down | translateY(1px) | 110ms | — |
| 16 | QR reveal | Pairing session created | opacity 0 + scale(.97) → identity | 260ms | New code restarts |
| 17 | Storage meter | Settings load, rescan | Segments scaleX(0) → width, 60ms stagger | 560ms | Width itself transitions in 170ms |
| 18 | Progress | Scan, setup, copy | Determinate width transition; indeterminate bar slides while the operation is unresolved | 260ms / 1.1s loop | Ends when the real result arrives; never a fake timer |
| 19 | Banner/error | Failure or conflict | opacity 0 + translateY(−5px) → identity | 190ms | Replacement restarts |

## 3. Android catalogue

| # | Interaction | Trigger | Motion | Duration |
| --- | --- | --- | --- | --- |
| 1 | Tab change | Bottom bar or rail | Incoming slide from the direction of travel (width/14) + fade; outgoing reverse + fade | 260 / 200 / 120ms |
| 2 | Press | Any pressable row, card, button | Scale to 0.975 and back | 120ms |
| 3 | Rail/tab tint | Selection change | Colour animate to ink or faint | 200ms |
| 4 | Status colour | State change | Colour animate for pills, banners, primary button | 200ms |
| 5 | Meter | Storage/load | Width animate to the real fraction | 280ms |
| 6 | Progress line | Download/sync | Determinate meter, or a 13dp spinner while unresolved | 280ms / system |
| 7 | Bottom sheet | Create sheet, details | Material sheet spring; drag to dismiss | system |
| 8 | Dialog | Confirm, notice | Material dialog enter/exit | system |
| 9 | List change | Sync refresh | Content updates in place; no re-stagger | — |

Material handles sheet and dialog curves so they match the platform. Custom
motion uses `DocMotion.EASE` so it does not feel like a different app.

## 4. Rules enforced in code

- Only `transform`, `opacity` and colour animate. No width/height/top/left
  transitions except the meter and progress fill, which are the state itself.
- No animation gates a save, scan, restore, pairing or file operation. The
  command starts immediately and the control reports its own state.
- Lists animate on mount, not on every render, so unrelated state changes do
  not replay the stagger.
- Focus rings appear with the focus change; they are not faded in.
- No looping animation except indeterminate progress, and only while a real
  operation is unresolved.
- Dialogs are portalled to the body so their entry is not clipped by the page
  transform.
- Hover/press feedback never changes layout.

## 5. Reduced motion

Windows: `prefers-reduced-motion: reduce` collapses animation and transition
durations to 0.001ms, removes transforms, disables smooth scrolling, and turns
the indeterminate progress bar into a static 42% fill.

Android: `Settings.Global.ANIMATOR_DURATION_SCALE == 0` sets
`DocMotionSettings.reduceMotion`; every custom duration becomes 0, press scale
is skipped, and tab transitions become `EnterTransition.None togetherWith
ExitTransition.None`.

State is never communicated by motion alone: a success is also a badge and a
sentence, a failure is also an error icon and a remedy.

## 6. Review checklist

1. Does the motion have a cause a person can name?
2. Can it be interrupted without leaving a stale transform?
3. Does it stay under 300ms except for the deliberate page and meter?
4. Does it still make sense with motion disabled?
5. Is the same interaction using the same duration and curve on both platforms?

## 7. The two dimensions a curve answers

A duration alone does not make motion feel right; the curve encodes *what kind
of event* the change is. One expo-out for everything is why hover felt heavier
than the button it was tinting. Four curves, four jobs:

| Token | Windows | Android | Job |
| --- | --- | --- | --- |
| Arrival | `--ease-out` `cubic-bezier(.16,1,.3,1)` | `DocMotion.EASE` (`FastOutSlowIn`) | Something enters: page, dialog, sheet, reveal. Fast start, soft landing. |
| Working | `--ease-standard` `cubic-bezier(.2,0,0,1)` | `DocMotion.EASE` | Something changes state in place: hover tint, selection, focus, colour. No perceived travel. |
| Departure | `--ease-in-out` `cubic-bezier(.65,0,.35,1)` | `DocMotion.EASE` | Something leaves: toast exit, dialog close. Accelerates away instead of lingering. |
| Release | `--ease-spring` `cubic-bezier(.34,1.42,.64,1)` | `DocMotion.PRESS_SPRING` (`dampingRatio .72`, `stiffness 900`) | A press ending. A single small overshoot, never on an entrance. |

## 8. Press is faster than hover

Press feedback must land before the pointer or finger leaves the control, so it
is *shorter* than the hover tint, not equal to it.

| | Windows | Android |
| --- | --- | --- |
| Down | `--motion-press` **70ms**, scale `0.975` | `tween(90)` to scale `0.972` |
| Up | same token, `--ease-spring` | `PRESS_SPRING` |

Scale is the press vocabulary for surfaces that are *buttons*: `.btn`,
`.icon-btn`, `.segmented button`, tab triggers, `.doc-card`, rows, `.host-card`,
`.sync-status`. The rail keeps its 1px downward travel — it is spatial
navigation, not a surface being pushed. An `svg` inside a pressed button does
not scale again.

Primary buttons also deepen with an inset shadow on press, because a dark fill
scaling by 1.5px is not a readable signal on its own.

## 9. Touch and pen are not a smaller mouse

`@media (pointer: coarse)` raises `--control-sm/md/lg` to 36/44/48px and
`--row-min` to 48px, and relaxes press scale to `0.97` so a fat target does not
appear to shrink. `touch-action: manipulation` is set on every control to remove
the 300ms double-tap-zoom delay on touch laptops.

Android targets are already laid out in dp against 48dp minimums; the press ring
is Material's, kept as-is, because replacing a platform affordance with a custom
one is how an app starts feeling foreign.

## 10. Haptics: one vocabulary, not decoration

Android routes every haptic through `DocHaptics` (bound once per shell by
`BindDocHaptics()`) so the same event always feels the same:

| Call | Event | Backing constant |
| --- | --- | --- |
| `tick()` | Tab/destination actually changed | `CLOCK_TICK` |
| `success()` | A sync the person asked for applied or pulled changes | `CONFIRM` |
| `warning()` | A refusal, a conflict, a destructive confirm | `REJECT` |
| `contextPress()` | A long press resolved into a menu | `LONG_PRESS` |

Below API 30 (`CONFIRM`/`REJECT`/`CLOCK_TICK` arrived in R) every call degrades
to a single `LONG_PRESS` tick rather than falling silent. A background or
automatic sync never fires a haptic — only `announce = true` does.

Windows has no equivalent channel, so nothing in the desktop app may depend on
one: every haptic here also has a visual or textual counterpart.

## 11. Focus must not change an element's shape

`:focus-visible` styles the ring, never the element. The stylesheet previously
set `border-radius` on the focus rule, so receiving keyboard focus reshaped a
16px card or a pill into an 8px rectangle. The ring follows whatever radius the
element already has; against a dark fill it gains a 2px surface gap so it reads
as a ring rather than a glow.

## 12. System preferences are contracts

`prefers-reduced-motion: reduce` neutralises **transitions** globally and lists
the press transforms by selector. It deliberately does not zero
`animation-duration`: the toast lifetime is an animation *and* a timer
(`toast-life 5000ms`), and killing it would leave a toast on screen forever.

`prefers-reduced-transparency: reduce` drops backdrop blur from the dialog, menu
and toast and makes the backdrop solid.

`scrollbar-gutter: stable` on the page scroller reserves the gutter so a list
growing past the fold cannot shift the whole layout sideways; `overscroll-behavior:
contain` on the editor and dialogs stops inner momentum handing off to the page.
