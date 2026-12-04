# DocWorkspace — Component Inventory

Status: implemented. Windows primitives live in
`apps/windows/src/components.tsx` and `design-system.css`; Android primitives
live in `apps/android/.../ui/Components.kt`. Screen-local compositions are
listed so the inventory describes what actually ships, not an aspirational kit.

Legend: **W** = Windows, **A** = Android. “Target” is the interactive hit area,
not necessarily the visible box.

## 1. Shell and navigation

| Component | W | A | States | Dimensions | Used in |
| --- | --- | --- | --- | --- | --- |
| App rail | `.rail` | `NavigationRail` | rest, hover, current, focus, badge | 240px (W), 92dp (A) | every screen |
| Rail item | `.rail-item` | `RailTabItem` | rest, hover, press (translate 1px), current (accent tint + 2px edge), focus | 36px high (W), 48dp target (A) | sections |
| Phone tab bar | — | `TabBar` / `TabItem` | rest, selected tint, badge, press | 5 equal items, 48dp+ | Android phones |
| Brand lockup | `.rail-brand` | `BrandLockup` | static | 30px mark (W), 38dp (A) | rail, onboarding |
| Host/sync status | `SyncStatus` | `RailStatus` | online, pending, offline; hover, focus | full rail width | rail foot |
| Section stripe | `.root-strip` | `LazyRow` of `Chip` | pressed, scroll | 30–36px | Files at narrow widths |
| Breadcrumbs | `.crumbs` | `Browse` header path | hover, focus, truncated | 12.5px | Files, Editor |

## 2. Actions

| Component | W | A | States | Dimensions | Notes |
| --- | --- | --- | --- | --- | --- |
| Primary button | `.btn.btn-primary` | `PrimaryButton` | rest, hover, active (1px sink), focus, disabled, loading label | 36px / 48dp | one per region |
| Secondary button | `.btn` | `Outlined` composition | rest, hover, active, focus, disabled | 36px / 48dp | default action |
| Ghost/text button | `.btn.btn-ghost`, `.btn-sm.btn-ghost` | `QuietButton` | rest, hover tint, focus, disabled | 30–36px / 48dp | tertiary actions |
| Danger button | `.btn.btn-danger`, `.btn-danger-text` | `ConfirmDialog` confirm | rest, hover, focus, disabled | 36px / 48dp | destructive |
| Icon button | `IconButton` | `IconAction` | rest, hover surface, pressed tint, pressed/selected, focus, disabled | 36×36, 30×30 small (W); 48×48 (A) | toolbars, headers |
| Link action | `.btn-ghost` text | `TextButton` | hover, focus, disabled | text | “Mark reviewed” |
| Keycap hint | `.kbd`, `.menu-key` | — | static | 19px high | search, menus |

Loading is expressed by a label change (“Preparing…”, “Saving…”) plus a
disabled control, never by replacing the label with a spinner alone.

## 3. Input

| Component | W | A | States | Dimensions |
| --- | --- | --- | --- | --- |
| Text field | `.field` | `OutlinedTextField` / `BasicTextField` | rest, hover border, focus (accent + halo), invalid, disabled, read-only | 36px (W), 44–48dp (A) |
| Search | `SearchField` | `SearchField` | rest, focus, with value, clear action | 208px wide (W), full width (A) |
| Select | `.access-select` | Material menu | rest, focus, open, disabled | 36px / 48dp |
| Checkbox | `.row-check` | Material checkbox | rest, checked, indeterminate (select all), focus | 16px visual, 32px target |
| Radio card | `.theme-choice` | — | rest, hover, selected (accent ring), focus | 3-up grid |
| Filter chip | `.filter-chip`, `.chip` | `Chip` | rest, pressed (ink fill), hover | 30px / 40dp; settings filters wrap below 760px |
| Segmented tabs | `Tabs` (`.tabs`) | sort text row | rest, hover, selected (raised), focus | 26px inner / 32px |
| Slider | — | — | not used | — |

## 4. Status and feedback

| Component | W | A | States | Used in |
| --- | --- | --- | --- | --- |
| Badge | `Badge` (`.badge`) | `StatusPill` | neutral, accent, success, warning, danger | rows, headers |
| Status dot | `.dot` | `StatusDot` | online, offline, warning | rail, rows |
| Status line | `.status-strip` (+ `.status-dot`) | row composition | ready, starting | Overview |
| Banner | `Banner` (`.banner`) | `Banner` | neutral, danger (`role=alert`), warning, success; optional action | activity, setup, errors |
| Error state | `ErrorState` | `Banner` + `EmptyState` | rest, retry | activity load failure |
| Empty state | `Empty` | `EmptyState` | default, compact; optional action | folders, lists, search |
| Skeleton rows | `SkeletonRows` | `SkeletonRows`, `SkeletonBlock` | shimmer (W, static under reduced motion), static (A) | loading lists |
| Spinner | `Spinner`, `.spin` | `CircularProgressIndicator` | indeterminate | scans, saves |
| Progress bar | `ProgressBar` (`.progress`) | `Meter`, `ProgressLine` | determinate, indeterminate | setup, storage, sync |
| Toast | `.toast` | notice `AlertDialog` | enter, visible (life line), leaving, danger/warning/success/neutral; solid fills use `--on-*` labels | Windows results |
| Inline notice | `.banner`, `.nudge` | `Banner` | info, warning | pairing, onboarding |

## 5. Files and documents

| Component | W | A | States | Notes |
| --- | --- | --- | --- | --- |
| File/folder row | `.doc-row` | `BrowseRow` | rest, hover (surface + 2px edge), selected (tint + edge), focus inset, missing (warning subline), pending | 50px (W), 56dp+ (A) |
| Row checkbox | `.row-check` | Material checkbox | off, on, focus | always visible on Windows |
| File/folder icon | `.icon-box` | `DocIcon` in a tinted box | folder, editable file, external format | 32px / 36dp |
| Document row | `.wl-row` (list) / `.doc-row` (table) | `DocRow` | rest, hover, focus, pressed, selected | Overview recents, Files |
| Table header | `.doc-head` | list header | sticky | hides Updated at narrow widths |
| Details pane | `.details` | details bottom sheet | empty, one selected, multi-selected | 252–268px (W) |
| Selection bar | `.selection-bar` | selection header | count + rename/move/delete; wraps at 760px | Windows |
| Context menu | `ContextMenu` | long-press sheet | rest, hover, focus, disabled, danger | portalled on Windows |
| Editor surface | `.editor` | `EditorScreen` text field | editable, read-only, dirty, conflict | 72ch measure |
| Editor toolbar | `.editor-toolbar.toolbar` | editor toolbar | static, wrap | format, counts, save state |
| Save state | `.save-state` | `StatusPill` | clean, dirty, saved, conflict | Windows editor |
| Output/errors | `.banner` | `Banner` | danger | write failures |

## 6. Overlays

| Component | W | A | States | Contract |
| --- | --- | --- | --- | --- |
| Dialog | `Dialog` (`.dialog-form`) | `AlertDialog` | enter, focus, busy, danger confirm | Escape cancels; Tab trapped; focus restored; portalled to body |
| Bottom sheet | same `Dialog` below 640px | `ModalBottomSheet`, `CreateSheet` | drag handle, scroll, safe area | full width, 20px top radii, sticky actions |
| Menu | `.context-menu` + `.menu-scrim` | overflow sheet | roving focus, arrows, Escape, disabled | fixed to viewport; labels never icon-only |
| Confirmation | `Dialog` | `ConfirmDialog` | destructive/normal, busy | names the object and the consequence |
| Pairing code | `.qr-frame` + `.qr-card` | pairing screen | live QR, expired (QR replaced by New code, stale code removed), creating | five-minute single-use code, hand-entry values |
| Tooltip | native `title` | Compose tooltip/long-press content | hover | a label, not a paragraph |
| Toast | `.toast` | notice dialog | auto-dismiss, pause on hover/focus | 5s visible, 170ms exit |

## 7. Composition helpers

| Component | W | A | Purpose |
| --- | --- | --- | --- |
| Card | `.card` | `CardSurface` | one heading + content |
| Section heading | `.section-head` | `SectionLabel` | title + quiet explanation + optional action |
| Key/value rows | `.detail-row`, `.kv` | `KeyValueRow` | aligned metadata |
| Divider | `.divider`, `.divider-v` | `DividerLine` | grouping only |
| Toolbar | `.toolbar` class (no shared component) | screen-local toolbars | one horizontal action strip |
| Page header | `.page-head` | `ScreenHeader` | title, one-sentence subtitle, actions |
| Brand mark | `.brand-mark` | `painterResource(ic_brand_mark)` | identity, never decorative |

## 8. Known gaps

- No document grid/list switch on Windows; the row table is the only Files
  presentation.
- No command palette. Global shortcuts are limited to the documented five.
- Android has no custom toast; it uses the notice dialog and inline banners so
  a result is never transient on a small screen.
- No skeleton shimmer on Android (static blocks) to keep the list calm and
  avoid a looping animation.
- Windows tooltips are native `title` attributes, not a custom hover card.
