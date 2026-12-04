# DocWorkspace — Motion and Interaction Specification

**Version:** 1.0 · 4 December 2026
**Scope:** every interactive element in the Windows client, the interaction states it owes the user, the motion tokens that govern it, the accessibility rules it must survive, and the measured result.
**Companions:** `DESIGN_SYSTEM.md` (visual contracts), `SCREEN_DESIGN_SPECIFICATION.md` (screen behaviour and acceptance criteria).

---

## 1. Principles

1. **Motion explains a change of state; it never announces itself.** If a motion does not make something easier to understand, it is removed.
2. **Nothing waits for an animation.** Every duration here is shorter than the time it takes to move a pointer to the next target. No transition is required before an action completes.
3. **Interruptible by construction.** Hover, press and focus use CSS transitions, which re-target immediately when the state flips. Entry animations are one-shot and never block input.
4. **Compositor-only.** Only `transform`, `opacity`, colour and shadow animate. Layout properties (`width`, `height`, `top`, `left`, `margin`, `padding`) are audited and removed — a width transition forces layout on every frame.
5. **Meaning survives motion being off.** Under reduced motion every state is still visible as an immediate change of colour, border or text.

---

## 2. Motion tokens

Defined in `apps/windows/src/design-system.css`, mirrored in intent on Android.

| Token | Value | Use |
|---|---|---|
| `--motion-fast` | 110 ms | hover, focus, press, colour changes |
| `--motion-base` | 170 ms | page change, dialogs, toasts |
| `--motion-slow` | 260 ms | progress, larger reveals |
| `--motion-slower` | 300 ms | reserved; not used for interaction |
| `--motion-ease` | `cubic-bezier(0.22, 1, 0.36, 1)` | enters, exits, state changes |
| `--motion-ease-standard` | `cubic-bezier(0.2, 0.8, 0.2, 1)` | looping/indeterminate motion |
| `--motion-ease-in` | `cubic-bezier(0.4, 0, 1, 1)` | dismissals only |
| `--press-y` | 1 px | the single press displacement |

**There are no springs on Windows.** A spring implies physical weight, which this product does not have; the interface is a document surface. Android uses MD3 springs where the platform expects them (§7).

---

## 3. Interaction inventory

`●` = implemented and stated. `○` = not applicable to the control. `—` = missing, listed in §8.

### 3.1 Navigation

| Element | Default | Hover | Focus | Pressed | Selected | Disabled |
|---|---|---|---|---|---|---|
| Rail item | muted text, transparent | `--surface-2` fill | 2 px `--accent` ring, offset 1 px | 1 px down, `--surface-2` | `--rail-active` fill + 3 px `--accent` inset edge + weight 600 | ○ (destinations are never unavailable) |
| Rail badge (count) | 11 px tabular in `--text-2` | inherits row | — | — | — | ○ |
| Rail connection card | dot + address + chevron | border `--line-2` | ring | 1 px down | ○ | ○ |
| Breadcrumb | 12.5 px `--text-2`, last segment `--text` | underline on hover | ring | ○ | ○ | ○ |
| Section transition | — | — | — | — | 8 px slide + fade, 170 ms, direction from rail order | ○ |

### 3.2 Controls

| Element | Default | Hover | Focus | Pressed | Selected | Disabled | Loading |
|---|---|---|---|---|---|---|---|
| Button (default) | 34 px, `--surface`, `--line-2` edge | `--surface-2` | ring | 1 px down + `--surface-3` | ○ | 0.5 opacity, no press, `not-allowed` | label replaced by `Saving…`, width held |
| Button (primary, ink) | `--ink` fill, `--on-ink` text | `--ink-hover` | ring | 1 px down | ○ | muted ink | as above |
| Button (danger) | `--danger` fill | darker | ring | 1 px down | ○ | muted | as above |
| Ghost button | transparent | `--surface-2` | ring | 1 px down | ○ | text `--text-3` | ○ |
| Icon button | 34 × 34, `--text-2` icon | `--surface-2` | ring | 1 px down | `pressed` → `--surface-3` | 0.5 opacity | spinner replaces glyph |
| Filter chip | 26 px, hairline | `--surface-2` | ring | 1 px down | `--ink` fill, `--on-ink` | ○ | ○ |
| Tabs (sort) | 13 px `--text-2` | `--text` | ring | 1 px down | `--surface-3` fill + `--text` | ○ | ○ |
| Search field | hairline `--line-2`, glyph inside | border `--text-3` | ring + border `--accent` | ○ | ○ | ○ | ○ |
| Switch / toggle | track `--surface-3`, knob `--surface` | track `--line-2` | ring | knob 1 px down | on = `--ink` track | 0.5 opacity | ○ |

### 3.3 Lists and rows

| Element | Default | Hover | Focus | Pressed | Selected | Disabled |
|---|---|---|---|---|---|---|
| Document row (Overview) | transparent, hairline between | `--surface-2` | inset ring, hug | `--surface-3` | ○ | ○ |
| File row (Files) | transparent | `--surface-2` + 2 px `--accent` inset | inset ring | `--surface-3` | `--accent-soft` + 2 px `--accent` edge | ○ |
| Shared location | transparent | `--surface-2` | ring | 1 px down | `--accent-soft` | paused = amber `Paused` badge |
| Device row | hairline | no hover (not clickable as a whole) | ring on its actions | ○ | ○ | revoked = muted, actions hidden |
| Context menu item | 13 px, 30 px tall | `--surface-2` | ring | `--surface-3` | ○ | `--text-3` |
| Empty state action | as button | as button | as button | as button | ○ | ○ |

### 3.4 Feedback

| State | Implementation |
|---|---|
| Saving | the command button's label becomes `Saving…` with a spinner; the button keeps its width so the layout does not shift |
| Saved | toast, one sentence, 5 s, pausable on hover, hairline lifetime bar |
| Sync progress | `.progress` bar; determinate = `scaleX`, indeterminate = 34 % block sliding on the compositor |
| Completion | row state changes (`Editable`, `Word`, `PDF`) with no animation; the state is text, not colour |
| Error | inline `role="alert"` region on the page, never only a toast; the failing control keeps its value |
| Retry | the same button, in place, with the same label |

---

## 4. Transition catalogue

| Transition | Property | Duration | Easing | Notes |
|---|---|---|---|---|
| Hover / focus colour | `background-color`, `border-color`, `color`, `box-shadow` | 110 ms | `--motion-ease` | one shared rule for all clickables |
| Press | `transform: translateY(1px)` | 110 ms | `--motion-ease` | rows darken instead of lifting |
| Section change | `opacity` + `translateX(8px)` | 170 ms | `--motion-ease` | keyframes `page-fwd` / `page-back` |
| Dialog enter | `opacity` + `scale(0.98 → 1)` | 170 ms | `--motion-ease` | scrim fades separately |
| Menu enter | `opacity` + `translateY(-4px)` | 120 ms | `--motion-ease` | one-shot |
| Toast in / out | `translateY` + `opacity` | 170 ms | `--motion-ease` | lifetime bar is `width`-free (`scaleX`) |
| Skeleton | `background-position` shimmer | 1.4 s | ease, infinite | paint-only; removed under reduced motion |
| Progress | `transform: scaleX()` | 260 ms | `--motion-ease` | was `width`; changed in this pass |
| Meter (storage) | `scaleX` entry animation | 560 ms | `--motion-ease` | staggered 60 ms; was also transitioning `width` — removed |
| Row entry (Files) | `opacity` + `translateY(3px)` | 220 ms | `--motion-ease` | capped to the first 20 rows (§6) |

---

## 5. Accessibility

| Requirement | State |
|---|---|
| `prefers-reduced-motion: reduce` | A global block sets every animation and transition to ~0 and the skeleton to a flat tint; a second block removes press transforms so nothing jumps. **Verified** with `scripts/a11y_probe.mjs`: with reduced motion emulated, the row entry animation computes to `none`, its duration to `0s`, and the rail transition to `1e-06s`. |
| Motion never carries meaning alone | every animated state also changes text or colour: `Ready` ↔ `Starting`, `Editable` ↔ `Missing`, `Saved` ↔ `Unsaved` |
| Focus visibility | one ring — `2px solid var(--accent)`, offset 2 px, `:focus-visible` only. Never removed; inset on rows so it hugs the row |
| Keyboard | Tab order follows reading order; `Ctrl+1…5`, `Ctrl+F`, `F2`, `Del`, arrows, `Home`/`End`, `Enter`, `Esc`, `Shift+F10` |
| Screen readers | **Verified by probe:** 0 interactive elements without an accessible name, `role="progressbar"` / `role="status"` carry labels, live regions are `polite`. A real screen-reader pass (Narrator/TalkBack) was **not** run. |
| Font scaling | **Verified by probe** at the 200 %-equivalent narrow layout (640 px): no horizontal overflow, rail still visible. Actual 200 % browser zoom was not exercised. |
| Contrast | **Verified by probe:** 0 contrast violations across the rendered Overview and Files, measured on computed colours and backgrounds |
| High contrast | colours are tokens; forced-colours mode is **not tested** |
| Dialog focus | **Verified by probe:** `aria-modal`, `aria-labelledby`, initial focus on "Keep editing", Escape closes, focus returns to the invoker |
| Android system animation scale | Compose animations honour the system setting automatically; no custom `Animatable` loop bypasses it. Haptics go through `DocHaptics.kt` and are absent when the system has them off |

---

## 6. Performance

### 6.1 Measurement method

`scripts/measure_motion.mjs` launches Chromium headless, connects over the DevTools Protocol, and dispatches **real clicks** on all five rail destinations twice (ten section changes) while sampling `requestAnimationFrame` deltas. It runs twice: once with `prefers-reduced-motion: no-preference`, once with `reduce`.

### 6.2 Measured result (this machine, headless software renderer, 1440 × 900)

```
normal           frames=158  p50=16.7ms p95=16.8ms max=16.8ms over-34ms=0
reduced motion   frames=158  p50=16.7ms p95=16.8ms max=16.8ms over-34ms=0
```

- p50 equals one 60 Hz refresh interval (16.67 ms): the renderer never missed a vsync during navigation.
- Zero frames exceeded two intervals (34 ms): no dropped frames, no long task surfaced to the compositor.
- Reduced motion produced identical timing, which is the expected result: the transitions it removes are not on the critical path.

**Honest limits:** this is a headless software renderer, so absolute numbers do not describe a GPU-backed window on the user's machine, and it measures navigation only — not dragging, scrolling a 2,000-row folder, or a real Tauri webview. Drag and drop is not implemented, so it could not be measured.

### 6.3 Property audit

| Finding | Action |
|---|---|
| `.doc-row` declared an entry animation on **every** row | capped to the first 20 (`:nth-of-type(n + 21) { animation: none }`); a 2,000-row folder no longer declares 2,000 animations |
| `.progress > span` transitioned `width` | changed to `transform: scaleX()` with `transform-origin: left`; markup now sets `scaleX` |
| `.meter.is-stacked span` transitioned `width` as well as animating | width transition removed; the `scaleX` entry animation carries the reveal |
| Any `will-change` | none declared — it is not needed for a handful of short transitions and costs memory |
| Remaining layout transitions | none found by `grep -E "transition:.*(width|height|margin|top|left)"` |

### 6.4 Payload effect of this pass

| Metric | Value |
|---|---|
| `index.css` + `design-system.css` | 5,720 → **5,567 lines** (239 dead lines removed, ~86 lines of motion added) |
| Dead rules pruned | 28 whole rules, 4 selectors from mixed lists, 2 empty media queries |
| Dead components removed | 5 exports: `Toolbar`, `StatusIndicator`, `DocumentCard`, `SkeletonText`, `Section` |
| Built CSS (all of it) | 71.63 kB, **14.80 kB gzip** |
| Built JS, main chunk | 270.04 kB, **84.19 kB gzip** |

These are `vite build` numbers from the same run, not estimates. The stylesheet is smaller than before this pass even though a motion layer was added, because 239 lines of styles for deleted components went with them.

---

## 7. Android

| Item | State |
|---|---|
| Haptics | implemented in `ui/DocHaptics.kt`, invoked by taps and long-press actions |
| Screen transitions | platform defaults (Compose `AnimatedContent` is not used for tabs) |
| MD3 Expressive springs | **specified, not implemented.** The spring parameters for sheets and tab changes are recorded in `MASTER_TRANSFORMATION_PLAN.md`; no code exists |
| Reduced motion | automatic via the system animation scale; nothing loops outside `Animatable` |
| Measured performance | **not measured.** No device or emulator was available in this transformation, so no frame-timing claim is made |

---

## 8. What is still missing

1. **Expand and collapse animations** — the setup checklist and the details pane appear and disappear instantly. A 120 ms height-independent reveal (clip + fade) is specified and not built, because animating their height would violate §1.4.
2. **Drag and drop** — not implemented anywhere in the product, so there is nothing to animate or measure.
3. **Save feedback during editing** — the editor reports state in its header; it does not animate the transition from `Unsaved` to `Saved`, and there is no micro-feedback on `Ctrl+S`.
4. **200 % text and forced-colours testing** — specified, not run.
5. **Android motion** — no springs, and no measurement.

---

## 9. Evidence

| Item | Where |
|---|---|
| Frame timing, both modes | §6.2, reproducible with `node scripts/measure_motion.mjs` |
| Interaction states, rendered | `docs/design/evidence/overview-dark.png`, `files-dark.png` (dark), `overview-light.png` |
| Dead-code pruning tool | `scripts/prune_css.py` (dry-run by default is *not* implied — pass `--dry-run`) |
