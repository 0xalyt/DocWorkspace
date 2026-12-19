# DocWorkspace — Design System

**Version:** 1.0 · 4 December 2026
**Sources of truth:** `apps/windows/src/index.css` (base palette), `apps/windows/src/design-system.css` (scale and component contracts, loaded last), `apps/android/app/src/main/java/com/docworkspace/app/ui/Theme.kt` (Compose mirror).

This document describes what is implemented, in the values the code actually uses. Anything not implemented is marked **specified**. Where the two platforms deliberately differ, the difference is stated rather than hidden.

---

## 1. Why there are two layers

`index.css` grew screen by screen: 3,918 lines with several later blocks overriding earlier ones. Rewriting it in place would have broken screens that were not part of this pass. Instead:

- `index.css` keeps the base palette and every existing component rule.
- `design-system.css` is loaded **after** it and holds the canonical scale (`--space-*`, `--text-*`, `--radius-*`, `--elevation-*`, `--motion-*`) plus new component contracts.
- New work uses the `--space-*` / `--text-*` scale only. Nothing new uses a raw pixel number for spacing.

**Consequence, stated plainly:** two layers is a migration state, not an ideal. The remaining work is folding `index.css`'s duplicated overrides into the canonical layer, screen by screen (§8).

---

## 2. Colour

### 2.1 Roles, not colour names

Every colour token names a **job**. A rule that says "use `--amber` for the fold" is a rule about the fold; a rule that says "use the attention colour for the fold" survives a repaint.

| Token | Light | Dark | Job |
|---|---|---|---|
| `--canvas` | `#F6F4EF` | `#101216` | the page behind everything |
| `--surface` | `#FFFEFA` | `#171A1F` | a raised region: rail, dialog, table |
| `--surface-2` | `#EFEDE6` | `#1D2127` | inset area, row hover |
| `--surface-3` | `#E7E4DA` | `#0B0D10` | pressed, sunken |
| `--raised` | `#FFFFFF` | `#262B33` | a control that must lift off its surface |
| `--line` | `#E3E0D6` | `#262A31` | hairline separator |
| `--line-2` | `#CFCCC0` | `#39404B` | boundary that must be seen (field edge) |
| `--text` | `#17202E` | `#ECEFF2` | reading |
| `--text-2` | `#525B68` | `#A7AEBA` | metadata, secondary |
| `--text-3` | `#626B76` | `#8B94A1` | placeholder, disabled, eyebrow |
| `--ink` | `#17202E` | `#ECEFF2` | primary action, the product's voice |
| `--accent` | `#2F5D8A` | `#8FB3D9` | focus ring, links, selection |
| `--amber` | `#975707` | `#F2BC77` | attention — only attention |
| `--danger` | `#C0362B` | `#F6968D` | destructive, error |
| `--success` | `#0C6B4C` | `#82DFB7` | "Ready" |
| `--warning` | `var(--amber)` | `var(--amber)` | a state that needs a person but is not destructive |

### 2.2 Rules

1. **Amber means attention.** It is spent in exactly three places: the "needs attention" marker, a paused share, and the brand fold. It is never a hover, never a focus ring, never a heading accent.
2. **Ink is the primary action.** A filled near-black button is the only solid-dark element on a page. If two solid-dark elements are visible at once, one of them is wrong.
3. **One hairline weight.** 1 px at `--line`. A 2 px rule is a structure, not a separator.
4. **Dark mode lifts.** Surfaces get lighter as they come forward, except `--surface-3`, which is the sunken well behind a list.
5. **Never start a new screen with a card.** Surfaces earn their border by grouping things that could not otherwise be read as a group.
6. **Five chromatic families are enough.** Ink carries primary action, slate carries focus/information, amber carries attention, red carries danger, green carries success. `--warning` is amber and `--info` is slate, not extra hues. Neutrals are the canvas/surface/text/line roles above. Decorative gradients are not part of the palette; functional hard-stop theme previews and flat loading tints are the only exceptions.

### 2.3 Contrast

- `--text` on `--canvas` and on `--surface`: ≥ 12:1 both themes.
- `--text-2` on any surface: ≥ 4.6:1 (measured against `--surface-2`, the worst case).
- `--text-3` is only used for text at 11–12.5 px that is **not** required to act on: paths, eyebrows, placeholders. Where it carries information the user must act on, it is replaced by `--text-2`.
- `--amber` on `--amber-soft` and `--danger` on `--danger-soft`: ≥ 4.5:1 in light theme.

These are design targets stated as values. The rendered Files surface was measured with the portable `scripts/a11y_probe.mjs` on 18 December 2026 after aligning Windows `--text-3` with Android: **0 contrast violations**, 0 interactive elements without an accessible name, 0 targets below the minimum. Forced-colours mode and screen-reader certification are still untested.

---

## 3. Typography

### 3.1 Families

```
--font-ui:       'Figtree', 'Segoe UI Variable Text', 'Segoe UI', Inter, system-ui, sans-serif
--font-display:  'Newsreader', Georgia, 'Times New Roman', serif
--font-mono:     'Cascadia Mono', 'SFMono-Regular', Consolas, monospace
```

Android and Windows both bundle Newsreader for document/display moments and Figtree for the working interface. They are local application assets under the SIL Open Font License, never network font requests: a document tool must not wait on a font service or leak even that small piece of usage metadata.

### 3.2 Scale

| Token | px | Line | Weight | Use |
|---|---|---|---|---|
| `--text-2xs` | 11 | 1.35 | 600, 0.1em tracking, uppercase | eyebrow above a page title |
| `--text-sm` | 12 | 1.45 | 400 | file paths, captions |
| `--text-sm-plus` | 12.5 | 1.45 | 400 | numeric metadata (size, time) |
| `--text-base` | 13 | 1.55 | 400 | body |
| `--text-base-plus` | 13.5 | 1.5 | 560 | attention titles, list emphasis |
| `--text-md` | 14 | 1.45 | 550 | file names, control labels |
| `--text-lg` | 15 | 1.4 | 600 | section headings |
| `--text-2xl` | 20 | 1.25 | 600 | dialog titles |
| `--text-3xl` | 26 | 1.18 | 600, −0.026em | page title (compact) |
| `--text-4xl` | 32 | 1.15 | 600, −0.028em | page title (the host name) |

### 3.3 Hierarchy rules

- Exactly **one** thing per screen may be at `--text-3xl`/`--text-4xl`. On Overview it is the machine name.
- A section heading is 15 px, not 20 px. Big headings inside a page flatten the page title.
- Letter-spacing is negative on headings and positive on 11 px uppercase only. Never both on the same element.
- Numbers in a column use `font-variant-numeric: tabular-nums`; numbers in a sentence do not.
- Text contrast before text weight: a 400-weight `--text` reads better than a 700-weight `--text-3`.

---

## 4. Space, grid, density

Base unit 2 px, rhythm 4 px. `--space-1` = 2 px … `--space-28` = 56 px.

| Context | Value |
|---|---|
| Page padding | `clamp(20px, 2.6vw, 38px)` horizontal, 64 px bottom |
| Content measure | 1080 px on Overview (reading), 1240 px on Files (working) |
| Section gap | 34 px |
| Section head to content | 10 px |
| List row height | 40–44 px (Overview), 50 px (Files, two-line rows) |
| Row horizontal padding | 10 px, with −10 px margin so text aligns to the page rule |
| Rail width | 240 px; 76 px icons below 1180 px, 68 px below 1000 px |
| Details pane | 260 px, only while it has something to describe |

**Density rule:** density is not the same as tightness. Rows may be 40 px, but a page never has fewer than 24 px between two unrelated sections.

---

## 5. Radii, borders, elevation

| Token | Value | Where |
|---|---|---|
| `--radius-xs` | 6 px | badges, chips |
| `--radius-sm` | 8 px | buttons, inputs, row hover |
| `--radius-md` | 12 px | cards, menus, dialogs |
| `--radius-lg` | 16 px | large panels, sheets |
| `--radius-pill` | 999 px | **status dots only** — never a button |

Two elevations exist: `--elevation-1` (a hairline shadow for a card at rest) and `--elevation-2` (menus, popovers). A page-surface card with `--elevation-2` is a mistake; it reads as floating for no reason.

**Not every button is a pill.** Pills are the default shape of nothing in this system. Buttons are 8 px rectangles at 34 px height.

---

## 6. Controls

| Control | Height | Radius | Notes |
|---|---|---|---|
| Button, default | 34 | 8 | `--text-md`, weight 550, 14 px horizontal |
| Button, small | 28 | 8 | inside toolbars and rows |
| Button, large | 40 | 10 | empty states, dialogs |
| Icon button | 34 × 34 | 8 | 16 px icon, `--text-2`, hover `--surface-2` |
| Input | 34 | 8 | `--line-2` border, focus ring `--accent` |
| Chip / filter | 26 | 6 | pressed = `--ink` fill, not amber |

**Touch targets** on Android: 48 dp minimum, 44 dp for a row action; on Windows 32 px is the floor for a mouse, 40 px where the control sits near a scroll edge.

### 6.1 Focus

`outline: 2px solid var(--accent); outline-offset: 2px` — one ring everywhere, on both platforms, always visible on `:focus-visible`. A focus ring is never removed; if it looks wrong, the element's radius or offset is wrong.

---

## 7. Component contracts

Each contract states what the component must be true to, not how it looks pixel by pixel.

### 7.1 Page header

Eyebrow (optional, 11 px uppercase) → title → one-sentence subtitle → at most one primary action, right-aligned on the same baseline as the title. The subtitle answers "what is this page for", never "welcome back".

### 7.2 Status line (`.status-strip`)

A single row, no card, no shadow: dot → state word → facts, right-aligned. Top and bottom hairlines make it a rule rather than a panel. The dot is 7 px with a 3 px halo at ≤16 % tint; it is never animated in the happy path, because a permanently pulsing "ready" is a lie about activity.

*Implemented on Overview. Specified for the Android home.*

### 7.3 Attention list (`.attention`)

Appears **only** when something needs a decision. One container, rows divided by hairlines, a 2 px inset rule on the left of each row whose tint carries the tone (amber = the user must choose, `--line-2` = something is in progress). Each row: title, one line of consequence, one action. No icon, no illustration.

Removed from Overview in this pass: two stacked banners and four statistic tiles that repeated the same numbers. Evidence: `evidence/overview-before.png` vs `evidence/overview-dark.png`.

### 7.4 Document list (`.wl-list`, `.wl-row`)

A grid, not cards: `20px | 1fr | 92px | 104px` for glyph, name+path, size, time. 44 px tall, 1 px separator, hover `--surface-2`, focus ring inset by 2 px. The name is 14 px/550 and the path 12 px/`--text-3`; the two are never the same weight, because the path is context and the name is the thing.

Empty state: glyph, one sentence, one action. Loading: 5 skeleton rows at the same height as real rows, so the page does not jump.

### 7.5 Table (Files)

Column header shares the row's grid (this was a defect: `.doc-head` was grouped with `.view-loading` and had no grid at all, so the four labels rendered as one word — "NAMESIZESTATE"). Sticky, 1 px bottom rule, 10.5 px uppercase `--text-3`.

Selection: `--accent-soft` fill plus a 2 px `--accent` inset edge on the left; the selection bar appears above the list with count and actions, and never replaces the list header.

### 7.6 Dialogs and sheets

Windows: centered dialog, max 420 px, title 20 px, body 13 px, actions right-aligned, destructive action last and in `--danger` text, not a red fill.

Android: bottom sheet for choices, full-screen dialog for text entry with a keyboard, MD3 tokens, drag handle 32 × 4.

Every dialog must answer: what happened, what are my options, what is the default, how do I get out. Escape and scrim-click are always "cancel"; the default button is never destructive.

### 7.7 Menus

228 px, 5 px padding, 12 px radius, `--elevation-2`, items 30 px tall, destructive item separated by a hairline and coloured `--danger`. Keyboard: arrows move, Enter activates, Escape closes and returns focus to the invoker.

### 7.8 Toasts

Bottom-left on Windows, bottom-center on Android, above the safe area. 13 px, one sentence, optional single action, auto-dismiss 5 s with a visible hairline that pauses on hover. A toast never carries the only copy of an error the user must act on — that belongs in the page.

### 7.9 Badges

`--radius-xs`, 11 px, weight 560, soft background. A badge states a **state** (Paused, View, Missing), never a count; counts are numerals next to the label, tabular.

---

## 8. Motion

| Purpose | Duration | Easing |
|---|---|---|
| Hover, focus, press | 110 ms | `--motion-ease` |
| Menu / popover appear | 120–170 ms | `--motion-ease` |
| Section change | 170 ms, 8 px translate | `--motion-ease` |
| Toast enter/exit | 170 ms | `--motion-ease` |
| Dialog enter | 170 ms, 2 % scale from 0.98 | `--motion-ease` |

Nothing overshoots on Windows. Android may use MD3 spring (medium stiffness) for sheet and screen transitions, where the platform expects it; **not implemented in this pass**.

`prefers-reduced-motion: reduce` removes translation and scale, keeps opacity.

---

## 9. Known drift, and the single-source plan

| Item | Windows | Android | Verdict |
|---|---|---|---|
| Canvas | `#F5F6F8` | `#F7F8FA` | 2-step drift; invisible alone, visible side by side in a screenshot |
| Ink | `#111C33` | `#0C1424` | 3-step drift |
| Accent | `#1D3F8F` | `#1E44A8` | different hue family |
| Amber | `#B4690E` | `#975707` | acceptable now, unacceptable after a repaint |

The two palettes were authored separately and agree in *intent* but not in *value*. The plan is a single `docs/design/tokens.json` compiled to `design-system.css` custom properties and to `Theme.kt` — **specified, not implemented**. Until then, `Theme.kt` is the Android truth and this file is the Windows truth, and any change must be made in both by hand.

---

## 10. What this pass changed in the system

1. Overview rebuilt on the new contracts (status line, attention list, document list) — `views/Home.tsx` + `design-system.css`.
2. `.doc-head` given its own grid — a real layout bug, not a restyle.
3. Details pane follows selection instead of occupying 260 px of empty space — `views/Browse.tsx`.
4. Shared-location rows keep their name: badges moved beside the truncatable path — `root-meta`.
5. Deep links (`#/files`) and section restore in `App.tsx`, so the design system's navigation model has a URL to point at.
6. New classes are prefixed `wl-` (`wl-list`, `wl-row`, `wl-name`, …) to stop them colliding with the pre-existing `.file-row` used by `components.tsx`.

## 11. What this pass did not do

- Android visual implementation: the tokens exist and are mirrored, the screens were not redesigned.
- The remaining screens were reviewed but not rebuilt: Activity, Devices, Settings, Editor still use the older composition (they are coherent, but they are not on the new contracts).
- Contrast audit, 200 % text, Narrator/TalkBack: not run.
- Token codegen: specified above, not built.
