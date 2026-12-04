# DocWorkspace — Design System

Status: **implemented** on Windows and Android. This document is the canonical
definition; the executable values live in:

- Windows: `apps/windows/src/design-system.css` (tokens + component layer,
  loaded after the legacy sheet), `apps/windows/src/index.css` (screen rules).
- Android: `apps/android/app/src/main/java/com/docworkspace/app/ui/Theme.kt`
  (`DocPalette`, `DocSpacing`, `DocRadii`, `DocSizes`, `DocMotion`) and
  `Components.kt` (shared controls).

Both platforms use the same palette, type scale, spacing rhythm, radii, icon
weight and motion intent. Platform expression differs only where the input
model differs: a pointer and keyboard on Windows, touch and system insets on
Android.

## 1. Principles

1. **Documents are the subject.** Chrome recedes: hairlines, one warm accent,
   no gradients, no glass, no decorative illustration.
2. **Calm is a density, not emptiness.** A screen earns its whitespace from
   grouping, not from stretching a few elements across the window.
3. **One reason per layer.** Canvas → card → control → transient overlay. A
   raised control is never the same surface as the page.
4. **State is real.** Every badge, count, revision, timestamp and progress
   value comes from the host or the local database. There are no placeholder
   metrics in the product.
5. **Quiet by default, precise on contact.** Accent appears on focus, selection
   and primary action; semantic colour appears only when it carries meaning.
6. **Native manners.** Windows keeps pointer, keyboard and window conventions.
   Android keeps touch targets, system bars, back behaviour and reduced motion.
7. **Text before decoration.** If a sentence can replace an icon or a colour,
   the sentence wins.

## 2. Colour

Light and dark are tuned independently. Dark is not an inversion: surfaces lift,
borders soften, and semantic hues gain lightness so they remain legible.

| Role | Token (Windows) | Light | Dark |
| --- | --- | --- | --- |
| App canvas | `--canvas` | `#F5F6F8` | `#0A0F1B` |
| Card surface | `--surface` | `#FFFFFF` | `#131B2B` |
| Secondary surface | `--surface-2` | `#F0F2F6` | `#1A2334` |
| Recessed track | `--surface-3` | `#E9ECF1` | `#070C15` |
| Navigation rail | `--rail` | `#FBFBFD` | `#0D1421` |
| Raised control | `--raised` | `#FFFFFF` | `#283349` |
| Primary text | `--text` | `#0E1626` | `#EDF1F7` |
| Secondary text | `--text-2` | `#5A6473` | `#A3AEC0` |
| Tertiary/metadata | `--text-3` | `#66707E` | `#8E9AAD` |
| Hairline | `--line` | `#E3E6EC` | `#232E42` |
| Strong border | `--line-2` | `#CFD5DE` | `#33405A` |
| Primary action | `--ink` | `#111C33` | `#EAF0FA` |
| On primary | `--on-ink` | `#FFFFFF` | `#0B1220` |
| Accent | `--accent` | `#1D3F8F` | `#9DB7FF` |
| Accent tint | `--accent-soft` | `#E9EEFA` | `#1B2740` |
| Attention | `--amber` / `--amber-soft` | `#B4690E` / `#FBEFDD` | `#F0B871` / `#2B2317` |
| Danger | `--danger` / `--danger-soft` | `#BE2F26` / `#FBEAE8` | `#F4948C` / `#2E1A1A` |
| Warning | `--warning` / `--warning-soft` | `#9A5B08` / `#FAF0DF` | `#EFC27F` / `#2A2317` |
| Success | `--success` / `--success-soft` | `#0B6B4C` / `#E6F4EF` | `#7FDCB4` / `#152A23` |
| Info | `--info` / `--info-soft` | `#1B5199` / `#E8F0FA` | `#9CC4F5` / `#152437` |
| On danger fill | `--on-danger` | `#FFFFFF` | `#21100E` |
| On warning fill | `--on-warning` | `#FFFFFF` | `#241605` |
| On success fill | `--on-success` | `#FFFFFF` | `#06130E` |

Android names the same roles `DocColors.Background`, `Elevated`, `Subtle`,
`Inset`, `Foreground`, `Muted`, `Faint`, `Border`, `BorderStrong`, `Ink`,
`OnInk`, `Accent`, `AccentSoft`, `Amber`, `Danger`, `Warning`, `Success`,
`Info` (plus their soft variants).

Rules:

- `--text-3` is for metadata at 10.5–12.5px; it is deliberately darker than a
  decorative grey so it clears 4.5:1 on canvas and card surfaces.
- Semantic colour is never the only signal. A dot is paired with a word
  (“Connected now”), a badge with a sentence, an error with a remedy.
- Solid semantic fills use an `--on-*` label token. Dark mode flips it to dark
  text; white on the light dark-mode fills would fall below 3:1. All six fill /
  label pairs measure 5.4:1 or better (toasts: 5.42–11.56:1).
- No screen defines its own hex values. If a new job needs a colour, add a
  semantic token, not a literal.
- `prefers-contrast: more` strengthens text and borders; `forced-colors` maps
  controls to system colours.

## 3. Spacing

The base is 2px with a 4px rhythm. Windows exposes the full scale; Android uses
the same steps as `DocSpacing`.

| Token | Value | Typical use |
| --- | --- | --- |
| `--space-1` / `xxs` | 2px | hairline offsets, badge inner gap |
| `--space-2` / `xs` | 4px | icon-to-label, tight stacks |
| `--space-3` / `sm` | 6px | chip gaps, small control padding |
| `--space-4` / `md` | 8px | button groups, card inner gaps |
| `--space-5` | 10px | toolbar padding, compact rows |
| `--space-6` / `lg` | 12px | list row gaps, panel padding |
| `--space-7` | 14px | section spacing |
| `--space-8` / `xl` | 16px | page gutter, card padding |
| `--space-10` / `xxl` | 20px | page header, dialog padding |
| `--space-12` / `xxxl` | 24px | major groups |
| `--space-14` | 28px | page top rhythm |
| `--space-16` / `section` | 32px | page gutter at wide sizes |
| `--space-20` / `huge` | 40–44px | empty states |
| `--space-24`–`--space-28` | 48–56px | page bottom breathing room |

Screens use a step. A one-off `13px` gap is a review failure unless it is an
optical correction documented next to the rule.

## 4. Typography

Windows uses Segoe UI Variable (Display for headings, Text for UI) with
Cascadia Mono for identifiers and the editor. Android uses the system font
family and the same size/weight intent.

| Role | Windows token | Size / line | Android style |
| --- | --- | --- | --- |
| Page title | `--text-3xl` | 26px / 1.15, semibold | `displaySmall` 26sp / 32 |
| Document title | — | 21–24px / 1.2, semibold | `headlineSmall` 20sp / 26 |
| Section title | `--text-lg` | 15px / 1.35, semibold | `titleMedium` 15sp / 21 |
| Row title | `--text-base-plus` | 13.5px / 1.5, medium | `titleLarge` 17sp (card) / `bodyMedium` (row) |
| Body | `--text-base-plus` | 13.5px / 1.55 | `bodyLarge` 15sp / 22 |
| Compact body | `--text-base` | 13px / 1.5 | `bodyMedium` 13.5sp / 19.5 |
| Metadata | `--text-sm-plus` | 12.5px / 1.5 | `bodySmall` 12.5sp / 17.5 |
| Micro label | `--text-2xs` | 11px, 0.07em, uppercase | `labelSmall` 11sp |
| Identifier | `--font-mono` | 12px | monospace |

Weights: 400 regular, 500 medium, 600 semibold. There is no 700 in the product
UI; emphasis comes from size, colour and space, not from bolder text.

Rules:

- One `h1` per screen, 23–26px. A productivity screen never opens with a
  34–40px hero.
- Body measure is capped at 68–72ch. Banners may run to 92ch because they are
  a row with an action, not an article.
- Single-line identifiers truncate with an ellipsis and keep the full value in
  a tooltip or details row. Paths wrap only in details, never in a table.
- Numbers in tables use tabular figures; sizes and dates are right-aligned.
- No letter-spacing on body text; slight negative tracking only on headings.

## 5. Radii, borders, elevation

| Token | Windows | Android | Use |
| --- | --- | --- | --- |
| `xs` | 6px | 6dp | badges, keycaps |
| `sm` | 8px | 8dp | buttons, fields, icon buttons |
| `md` | 12px | 12dp | cards inside panels, tabs, menus |
| `lg` | 16px | 16dp | panels, dialogs on desktop |
| `xl` | 20px | 20dp | bottom sheets, large surfaces |
| `pill` | 999px | 999dp | status pills, chips, meters |

Borders are 1px hairlines (`--line`), with `--line-2` reserved for hover,
inputs and separators that need to read at a glance. Elevation:

| Token | Value (light) | Use |
| --- | --- | --- |
| `--elevation-0` | none | page, table rows |
| `--elevation-1` | `0 1px 2px rgba(14,22,38,.06)` | cards, raised controls |
| `--elevation-2` | `0 8px 24px rgba(14,22,38,.08)` | menus, popovers |
| `--elevation-3` | `0 24px 64px rgba(8,12,20,.28)` | modal dialogs |

Dark mode replaces these with deeper, softer shadows and relies more on
surface lightness than on shadow.

## 6. Iconography

- One family: 24×24 viewBox, 1.6px stroke, round caps and joins, no filled
  icons except the three-dot overflow.
- Sizes: 12 / 14 / 16 / 18 / 20 / 22px. Table rows use 16, navigation 18,
  empty-state art 20–22, dialog glyph 16.
- Icons are optical, not mathematical: folder and file glyphs share a baseline;
  the alert triangle keeps its exclamation inside the stroke.
- No emoji as a functional icon. The tick in onboarding is a drawn glyph in a
  circular token, not a text character in production.
- An icon-only control always has an accessible name and a tooltip. Icons never
  carry meaning alone: pair with a label or a status word.

## 7. Control dimensions and targets

| Element | Windows | Android |
| --- | --- | --- |
| Standard button | 36px high, 8px radius | 48dp minimum, 12dp radius |
| Small button | 30px high | 40–48dp with 48dp target |
| Icon button | 36×36 (30×30 small) | 48×48 |
| Text field | 36px high | 44–48dp |
| File row | 50px high at 1280px | 56dp minimum |
| List row | 40px minimum | 56dp |
| Navigation item | 36px high | 48dp target |
| Focus ring | 2px, 2px offset | Material ripple + 2dp outline |

Windows rows are compact because a pointer is precise; Android rows are taller
because a finger is not. Both meet their platform minimums.

## 8. Motion

Tokens: `--motion-fast 110ms`, `--motion-base 170ms`, `--motion-slow 260ms`,
`--motion-slower 300ms`; `--motion-ease cubic-bezier(.22,1,.36,1)`,
`--motion-ease-standard cubic-bezier(.2,.8,.2,1)`,
`--motion-ease-in cubic-bezier(.4,0,1,1)`. Android uses
`DocMotion.FAST/MEDIUM/SLOW/PAGE` and `DocMotion.EASE`.

Full catalogue: `docs/design/MOTION_SPECIFICATION.md`. Non-negotiables:

- Animate `transform` and `opacity` only; never layout, blur or `all`.
- No animation gates a primary action. Saves, scans and pairing start at once.
- No looping decoration. The only repeating animation is an indeterminate
  progress bar while a real operation is unresolved.
- Reduced motion collapses durations to zero and removes transforms; state
  remains fully communicated.

## 9. Layout and density

- Windows: 240px rail, `minmax(0,1fr)` main, max content width 1360px. Files
  adds a 208–232px locations rail and a 252–268px details rail when the window
  can afford them; below that, locations become a horizontal strip and details
  move below the list.
- Android: bottom navigation on phones, a 92dp rail from 600dp, content capped
  at 880dp (1180dp for Files).
- Page gutters step with the window (`clamp(14px, 2.4vw, 32px)`); vertical
  rhythm stays 12/14/16/24.
- Tables drop the Updated column, then compress metadata, before allowing
  horizontal scrolling. No screen may scroll horizontally at its minimum width.
- A dialog becomes a bottom sheet below 640px, with a drag handle, full-width
  surface and safe-area padding.

## 10. Component contracts

Every component has the same six states where they apply: rest, hover, pressed,
focus-visible, disabled, loading. Selected is a seventh for rows, tabs and
navigation. Full inventory: `docs/design/COMPONENT_INVENTORY.md`.

## 11. Accessibility baseline

- Focus is always visible. Inputs use a solid accent ring plus a soft halo;
  rows use an inset ring so it is not clipped.
- Modal dialogs are portalled to the body, trap Tab, close on Escape, restore
  focus, and cover the whole window, including the rail.
- Contrast: body and metadata text ≥ 4.5:1; large headings ≥ 3:1; focus ring
  and borders ≥ 3:1 against adjacent surfaces.
- Status is communicated with a dot, a label and, where relevant, a sentence.
- Android respects `Settings.Global.ANIMATOR_DURATION_SCALE`; Windows respects
  `prefers-reduced-motion`.
- Keyboard: Ctrl+1…5 sections, Ctrl+F search, Ctrl+R refresh, F2 rename,
  Del delete, Shift+F10 menu, Enter open, arrows move, Escape clears/back.
- High-contrast mode maps borders and selected rows to system colours.

## 12. Governance

1. Add a token only when a job recurs on two screens or two platforms.
2. Name tokens by role (`--danger-soft`), never by appearance (`--red-2`).
3. New components ship with rest/hover/pressed/focus/disabled states and a row
   in the component inventory.
4. Visual checks happen in both themes and at 1024, 720 (Windows minimum) and
   375 CSS px (Android-class width). The design is not accepted from a single
   screenshot.
5. A change to a token is a product change: review it on every screen that uses
   it, not just the one that motivated it.
