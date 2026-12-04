# DocWorkspace — Design Research and Direction

**Date:** 4 December 2026
**Purpose:** state what was studied, what was taken, what was deliberately rejected, and the resulting original design direction. Research informs decisions here; it does not produce a copy of anyone's interface.

---

## 1. What was studied

| Source | What it is authoritative for | What was taken |
|---|---|---|
| Apple Human Interface Guidelines | Hierarchy, restraint, direct manipulation, motion as explanation | One primary action per view; content over chrome; motion that describes a spatial change |
| Material Design 3 / M3 Expressive (2025–26) | Android platform conventions, motion physics, shape and type emphasis | Spring-based motion (spatial vs effects springs), expressive type reserved for moments, state layers |
| Microsoft Fluent / Windows app guidance (2026) | Windows conventions, materials, input | Mica on long-lived surfaces, Acrylic only on transient layers, Segoe UI Variable, native frame semantics |
| WCAG 2.2 / EN 301 549 v4.1.1 | Accessibility obligations (EAA in force since 28 June 2025) | AA as the floor; measured contrast; 200 % text; visible focus; no colour-only meaning |
| File managers: Explorer, Finder, Files (Windows 11), Files by Google, Commander-style dual pane | Table density, selection, breadcrumb, context menu, keyboard | Dense rows with tabular numerics; breadcrumb + Up; context menu as the action home; type-ahead |
| Document editors: Obsidian, Bear, Craft, Typora, Notion, iA Writer, VS Code | Editor surface, preview parity, save state, focus modes | Write/Preview parity; visible save state; find/replace; no chrome over the text |
| Local-first tools: Syncthing, Resilio, Dropbox, Nextcloud | Sync status legibility, conflict UX, trust signals | A named state per document; a stated cadence; conflicts always keep both |
| Platform capability references | Portability of design decisions | Mica requires Windows 11 (solid fallback); springs require Compose animation-core; edge-to-edge is mandatory |

---

## 2. Principles adopted

1. **State before content.** Every screen answers "is this working, and is my work safe" before it shows a list. This is the single biggest gap in the current product (see `USER_JOURNEY_MAP.md` §13).
2. **One primary action per view.** Overview, Files, Editor, Conflicts and Settings each get exactly one. Everything else is secondary or in a menu.
3. **Native where the platform has a convention, branded where it does not.** A Windows window should behave like a Windows window (Mica, native frame, standard shortcuts, Snap Layouts). The identity lives in typography, colour and the mark — not in reinventing window chrome.
4. **Density is a property of the surface, not of the brand.** Tables get 40 px rows at 100 % and 48 px on touch; documents get a generous measure; empty states get air.
5. **Motion explains, never decorates.** If an animation does not describe where something came from or went, it does not ship.
6. **Colour carries meaning once.** Amber is the brand's warmth and the attention channel; it is not also "warning". Semantic tones keep their own hue.
7. **The document is the interface.** In the editor, everything else recedes: no toolbars over text, no borders, no background patterns.

---

## 3. Direction: "Quiet Paper"

**Concept.** A workspace of plain paper on a dark desk. Ink for text and structure, one warm fold for attention, paper white for surfaces. No gradients-as-decoration, no glass everywhere, no accent gradient meshes. The identity is in the *fold* — a single warm element that survives at 16 px — and in the calm that comes from restraint.

**Why this and not "modern dashboard".** The product's value is trust and calm. Dashboards signal activity; this product should signal quiet reliability. A user who leaves it open all day should not be looking at a coloured wall.

### 3.1 Colour

Roles, not values, with values for both themes. Both platforms consume the same generated tokens.

| Role | Light | Dark | Use |
|---|---|---|---|
| `canvas` | `#F6F7F9` | `#0A0D14` | The desk |
| `surface` | `#FFFFFF` | `#141823` | Paper: cards, rows, sheets |
| `surface-2` | `#F1F3F7` | `#1B202C` | Inset fields, table headers |
| `line` | `#E7EAF0` | `#242A37` | Hairline separation only |
| `ink` | `#0B1220` | `#F2F5FA` | Primary text and primary buttons |
| `text-2` | `#454F5E` | `#C3CCDA` | Secondary text |
| `text-3` | `#69727F` | `#97A2B4` | Metadata (must clear 4.5:1) |
| `accent` | `#1E44A8` | `#9FB8FF` | Selection, links, focus |
| `amber` | `#B06A12` | `#F0A63C` | Brand warmth + attention (one meaning) |
| `danger` / `warning` / `success` / `info` | own hues, unchanged | own hues | Semantic only |

**Rules:** the accent is for *interactive* state. Amber is for *the one thing that needs the user*. Semantic colours never appear as decoration. `prefers-contrast: more` and forced-colours paths keep working.

### 3.2 Typography

| Role | Windows | Android | Size / line / tracking |
|---|---|---|---|
| Display (first-run, empty-state headline) | Segoe UI Variable Display Semibold | System display, MD3 `headlineMedium` + expressive weight | 32 / 1.1 / −0.03 em |
| Title (screen) | Segoe UI Variable Display Semibold | `headlineSmall` | 24–26 / 1.15 / −0.028 em |
| Section | Segoe UI Variable Text Semibold | `titleMedium` | 15 / 1.35 / −0.015 em |
| Body | Segoe UI Variable Text Regular | `bodyMedium` | 13.5–14 / 1.55 / 0 |
| Metadata | Segoe UI Variable Text Regular | `bodySmall` | 12.5 / 1.4 / 0 — floor 12.5, never 11 |
| Numeric / code | Cascadia Mono | System mono (or bundled JetBrains Mono if a code surface ships) | 12 / 1.5 / tabular |

**Decisions:** Android keeps the system face (Ryker/Inter-free, no licensing, no APK bloat) but the *scale and rhythm* come from the same token file as Windows, so a title is a title on both. Numbers are tabular everywhere they can change (`tabular-nums`, `fontFeatureSettings = "tnum"`). Metadata below 12.5 px is banned — it is the most common readability failure in this codebase today (11 px in several places).

### 3.3 Space, shape, elevation

- **Space:** 2 px base, 4 px rhythm; the working steps are 4/8/12/16/20/24/32/48. Section gap 24, group gap 12, row padding 8×12.
- **Radius:** one family — 8 (control), 12 (card/field), 16 (sheet/dialog), 20 (floating capsule), 999 (pill). The current `10px` override on controls is folded into 8 or 12, not kept as a third value.
- **Elevation:** on Windows, Mica is the base (no shadow). Shadows appear only on floating layers (dialog, menu, toast, capsule). On Android, tonal elevation + one shadow for the bottom bar. Nothing else.
- **Materials:** Mica on the window base (Windows 11, solid fallback); Acrylic only for light-dismiss surfaces, and never behind text that must be read at length.

### 3.4 Iconography

- One set, 1.75 px stroke at 16/20/24, round caps, 2 px corner radius. `DocIconKind` already has the vocabulary; it needs redrawing to a single grid so icons stop reading as mixed sources.
- The mark is the only filled, multi-colour glyph in the product. It appears at brand size only (rail 27–30 px, onboarding, About).
- Status uses a 8 px dot plus a word — never a dot alone.

### 3.5 Motion

| Name | Windows | Android | Applies to |
|---|---|---|---|
| Press | 70 ms, `cubic-bezier(0.34,1.42,0.64,1)` | `spring(damping 0.6, stiffness 900)` | Button/tile response |
| Hover | 110 ms, standard ease | n/a | Pointer surfaces |
| Enter | 170 ms, `cubic-bezier(0.16,1,0.3,1)` | `spring(damping 0.85, stiffness 380)` | Sheets, dialogs, list items |
| Exit | 130 ms, ease-in | `spring(damping 1.0, stiffness 500)` | Dismissal |
| Page (tab/section) | 260 ms, direction-aware | `spring(damping 0.9, stiffness 300)` | Navigation |
| Emphasise | 300 ms, one overshoot max | `spring(damping 0.55, stiffness 200)` | Save confirmation, conflict arrival — max 3 per session |

**Rules:** spatial springs for position/size, effects springs for colour/opacity (MD3 Expressive). Only `transform` and `opacity` animate. Nothing blocks input. Reduced motion (or animator scale 0) disables, not shortens. The existing `MOTION_SPEC.md` and `MOTION_SPECIFICATION.md` are consolidated into this table plus an appendix.

### 3.6 Stated states (the copy system)

Every state is one sentence, in the user's terms, with the next action if any.

| State | Copy |
|---|---|
| Live | "Live — connected to GARVD-DESKTOP" |
| Away | "Away — DocWorkspace is not open on GARVD-DESKTOP" |
| Needs you | "2 documents need your decision" |
| Saved (host) | "Saved on the Computer · 14:32" |
| Sending | "Sending…" |
| Waiting | "Waiting for the Computer — it will retry when connected" |
| Local only | "Saved on this phone — will send when connected" |
| Decision | "Needs your decision — both versions are kept" |
| Read-only | "Read-only — this share is View-only on the Computer" |
| Too large | "Read-only — this file is larger than 1.5 MB" |

---

## 4. What was deliberately rejected

| Studied | Rejected because |
|---|---|
| Dashboard/card-grid home screens | Signal activity instead of reliability; a document tool is not a metrics product |
| Heavy glassmorphism / acrylic everywhere | Readability cost under text; battery cost on laptops |
| Dynamic colour on Android (Material You) | The brand's ink/amber identity would be replaced by the wallpaper; also breaks cross-platform parity |
| Custom window chrome on Windows | High risk, low reward; native frames get Snap Layouts, accessibility and DPI for free |
| Overshooting/bouncy entrances | Read as a toy; overshoot is reserved for press-release feedback only |
| Icon-only toolbars | Every icon-only action in this product is a destructive file operation |
| Dense 11 px metadata | Measured readability problem at 125–150 % scaling |
| A "dark mode is cool" default | Theme follows the system unless the user chooses |

---

## 5. Accessibility as a design constraint (not a phase)

Target: **WCAG 2.2 AA**, chosen because EN 301 549 v4.1.1 adopts WCAG 2.2 while the cited legal reference remains WCAG 2.1 AA — AA plus headroom.

| Criterion | Design consequence |
|---|---|
| 1.4.3 / 1.4.11 contrast | `text-3` is a designed value, measured on canvas *and* on surface; borders are ≥3:1 on their fill |
| 1.4.4 resize text 200 % | Layouts must reflow; no fixed-height rows containing two lines of text |
| 1.4.10 reflow | Windows min width 720 with no horizontal scroll; Android at 320 dp |
| 2.4.7 focus visible | Ring follows the element's radius; never removed; offset flips inside clipped rows |
| 2.4.11 focus not obscured | Sticky headers must not cover a focused row |
| 2.5.8 target size | 48 dp minimum on touch; 36 px pointer minimum on Windows |
| 3.3.1 error identification | Errors name the field and the fix, never a code |
| 4.1.3 status messages | Save state, sync state and conflict arrival are announced politely, not only drawn |
| 2.3.3 animation from interactions | Spring motion disabled under reduce-motion, not shortened |

---

## 6. Cross-platform parity contract

A screen is "done" when these hold on both platforms:

1. The same **names** (Live/Away/Needs you; the Computer; the Phone; Share).
2. The same **five save states** with the same words.
3. The same **three conflict outcomes** with the same outcomes described.
4. The same **type scale ratios** (a title is 1.8× body on both).
5. The same **spacing rhythm** (4/8/12/16/24/32/48).
6. The same **radius family** (8/12/16/20/pill).
7. The same **destructive confirmation** structure: name, consequence, escape.
8. The same **empty-state structure**: what this is, why it is empty, one action.
9. The same **motion taxonomy** (press/enter/exit/page/emphasise), implemented with the platform's own machinery.
10. The same **focus/selection language**: accent ring, accent-soft fill, ink text.

Anything that cannot be made identical for platform reasons (window chrome, haptics, system back) is listed explicitly as a platform difference, so it is a decision rather than a drift.
