# DocWorkspace Windows UI Design

## Purpose
Browse shared folders and edit documents across paired devices. (Secure pairing/credential issuance remains Phase 2.)

## Foundations
- Theme: CSS custom properties in `src/index.css`, light/dark via `prefers-color-scheme`; `color-scheme` set.
- Accessibility: visible `:focus-visible` rings, `aria-*` labels/roles for key regions, `aria-busy` during async actions, reduced motion via `@media (prefers-reduced-motion: reduce)`.
- Security UX: never display pairing secrets, credential hashes, or permanent credentials. Approval may require device setup (Phase 2); UI must not claim secure pairing complete.

## Color roles (tokenized)
Use variables only in components (no raw hex/rgba/`white`/`bg-black/*` except documented QR scan exception).
- Surfaces: `--bg`, `--bg-subtle`, `--bg-elevated`
- Text: `--fg`, `--fg-muted` (metadata), `--fg-faint` (decorative/non-essential only; avoid for small critical text)
- Lines/elevation: `--border`, `--border-strong`, `--shadow`
- Interaction: `--hover`, `--active`, `--focus-ring`
- Accent: `--accent`, `--accent-soft`, `--accent-border`, `--accent-fg` (text/icon on accent where needed)
- Danger: `--danger`, `--danger-soft`, `--danger-border`
- Exception: QR codes render with `--qr-bg`/`--qr-fg` for scan reliability.

## Typography
- UI: system stack, default 13px/1.4 (existing); compact desktop density.
- Scale (guidance): micro 11, meta 12, body 13, strong 14, section 16, page 20, metric 24. Prefer rem/fluid sizing for new work; existing arbitrary px sizes are tolerated where unchanged.
- Editor: monospace, 14px, relaxed leading.

## Spacing / shape
- 4px rhythm. Common padding: controls `px-2.5/3 py-1.5`, cards `p-4/5`, page inset `px-4/6`.
- Radius tiers: control `rounded-md/lg`, card `rounded-xl`, surface `rounded-2xl`.
- Control target: >=40px tap target for primary touchable actions on narrow layouts where feasible; do not regress desktop density badly.

## Components (same kind, same treatment)
- **Primary button**: accent fill, white/contrast fg, focus ring, disabled opacity, busy label.
- **Secondary/ghost**: border or transparent + hover token, muted fg, focus ring.
- **Danger action**: danger fg/border or fill per context, confirmation for destructive actions.
- **Segmented/view toggle**: shared container; selected uses tokenized fg/bg, not raw white.
- **Fields/selects**: border, bg token, focus ring, `color-scheme` inherited.
- **Alerts/banners**: danger uses `--danger-soft` + `--danger-border` + `--danger` text; neutral uses border/subtle bg.
- **Empty/loading/error**: clear title/body/action; StateCard pattern for browser states; plain focused states acceptable in narrow side contexts.

## Motion
- Subtle transitions (opacity/transform) for pane and panel changes. All transitions respect `prefers-reduced-motion: reduce`.

## Layout
- App header: adaptive nav (menu on narrow widths), `min-w-0` truncation.
- File Browser: collapsible Locations on narrow widths; toolbar wraps; no sideways page scroll from fixed panes.
- Editor: toolbar wraps; history panel becomes overlay/stack on narrow widths; editor height uses flex, not fixed `vh` subtraction.
- Devices: single-column flow at narrow widths.
