# Three design directions

Three answers to the same brief, deliberately different in identity, density and temperature. Each is a
complete system, not a recolour. Visual mockups (desktop + Android file browser) live in the design
artifacts linked at the top of the review message.

| | **A · Ledger** | **B · Field** | **C · Studio** |
| --- | --- | --- | --- |
| Idea | a workspace as a ledger of changes | a machine you reach from anywhere | documents as objects on a shelf |
| Temperature | warm paper, ink | cold instrument panel | warm paper, daylight |
| Density | high, table-first | very high, console-first | medium, preview-first |
| Voice | precise, quiet, editorial | technical, direct, terse | literate, calm, generous |
| Risk | too quiet if we lose the accent | too tool-like for non-technical users | grids waste space in big folders |

---

## Direction A — Ledger

**Brand.** The workspace is a record: every file has a revision, every action has an entry. The identity
is built on **paper, ink, and one mark of change** (an oxide/vermilion accent used only for "needs you",
"open on phone", unsent edits). No shadows anywhere: hierarchy comes from rules and type.

- **Logo/icon direction.** The existing two-sheets mark, flattened to ink on paper, with the fold in
  oxide. On Windows the tile is paper; on Android the adaptive icon is ink with an oxide fold.
- **Typography.** A humanist text face for UI (system humanist on Windows, Roboto/Source Sans on
  Android), **one** semibold weight for emphasis, and **monospace for machine facts**: paths, sizes,
  revisions, latency, addresses. No display face; the title is just large text.
- **Colour.** `paper #f5f1ea`, `ink #17191c`, `rule #ded6c9`, `muted #6f6961`, `oxide #b23a1f`. Dark
  theme inverts to `#141312` ink-paper with the same oxide.
- **Spacing.** 4 px unit; only 4/8/12/16/24/32/48/64. Rows are 40–44 px on desktop, 60–64 px on phone.
- **Iconography.** 16 px linear glyphs, 1.5 px stroke, never inside tiles. File type is shown by
  extension text in the row (`.md`, `.xlsx`) rather than by a coloured square.
- **Surfaces.** Rules and one divider weight. Cards are reserved for modals and two genuinely floating
  elements (pairing code, upload queue).
- **Navigation.** Left rail 224 px, text-only, 2 px ink rule marking the current item, no icons — except
  a small chevron for nested share groups. Phone: bottom bar with four text labels.
- **Browser.** A real table: NAME (loud) · MODIFIED · SIZE · ON PC (rev). Breadcrumb is a mono path, not a
  pill run. Selection is a full-bleed ink row inversion; the details pane slides from the right.
- **Connection states.** One line in the rail footer: `SHARING ON LAN` + address, in mono. Remote becomes
  `REACHABLE VIA TAILSCALE` / `VIA RELAY`. Failure states are sentences with an action, never dots.
- **Empty state.** "This folder is empty. New file." — two lines, no illustration.
- **Motion.** 110/170/300 ms, cubic-bezier(.22,1,.36,1). Rows settle, nothing bounces.
- **Why it could win.** It is the only one of the three that looks like it was designed by someone who
  files things for a living. It ages well and is the cheapest to implement faithfully.

## Direction B — Field

**Brand.** DocWorkspace as a **remote instrument**: the PC is a device you operate, and the app never
hides that a connection exists. Dark, precise, keyboard-first.

- **Logo/icon.** The sheet mark drawn in 1.5 px outline, fold in signal lime. Adaptive icon: near-black.
- **Typography.** Geometric sans for UI, **mono for everything the machine knows** (paths, revisions,
  latency, byte counts). Small caps labels at 10–11 px with 1 px tracking.
- **Colour.** `#0b0d10` canvas, `#12161b` panel, `#232a33` rules, `#e9eef4` text, `#8b98a5` muted, one
  accent `#cdf264` for live/attention. Nothing else is coloured.
- **Spacing.** 4 px unit, 32 px rows on desktop, 56 px on phone. Dense by intent.
- **Navigation.** Top command bar (Jump / Ctrl-K) + left folder tree + bottom status line. Phone: header
  chip with route and latency, full-bleed list, four icon tabs.
- **Browser.** Tree + dense table + optional details drawer; column headers 10 px caps; states as mono
  words (`editing here`, `kept offline`, `rev 7`).
- **Connection states.** Always visible: `LAN · 41 ms`, `RELAY · 120 ms`, `OFFLINE · retrying in 8 s`.
  This is the direction's best idea and should survive into whichever direction ships.
- **Empty state.** `// empty folder` + one command hint (mono).
- **Motion.** 90/140/220 ms, linear-out; anything longer feels wrong in a console.
- **Why it could win.** It is unmistakably a *remote* tool, and it makes the hardest thing (reach)
  legible. Risk: it looks like a developer tool, which narrows the audience.

## Direction C — Studio

**Brand.** Files as **objects with weight**: previews, serif titles, generous margins. The product should
feel like a well-made desk, not a control panel.

- **Logo/icon.** The sheet mark inside a warm rounded square; fold in cobalt. Softer silhouette.
- **Typography.** Serif display for page and document titles (Fraunces-class), humanist sans for UI, mono
  for metadata. This is where the brand lives.
- **Colour.** `#fbf7f1` canvas, white surfaces, `#1b1815` ink, `#6b6156` muted, `#e8dfd3` rules, cobalt
  `#2a4bd7` for links and selection.
- **Spacing.** 4 px unit with a 28–48 px section rhythm; 10 px radii; only two elevations.
- **Navigation.** Rail with a serif wordmark and workspace list; phone: large title, two-column preview
  grid, four-item bar.
- **Browser.** Grid of previews (3-up desktop, 2-up phone) with a serif name and one metadata line;
  list view available as a toggle for large folders.
- **Connection states.** A quiet sentence in the rail footer; on phone, a single line above the bar.
- **Empty state.** A serif line and a single action: "Nothing here yet. Create the first file."
- **Motion.** 140/220/320 ms with a gentle ease; previews fade in on load.
- **Why it could win.** It gives the product warmth and a memorable identity. Risk: previews are expensive
  (thumbnails must be generated on the host), and grids are worse than tables for 500-file folders.

---

## Recommendation

**Direction A, with two borrowings.** Reasons:

1. **The product is a file manager.** Tables scale; grids and hero previews do not, and the brief
   explicitly asks for efficiency in large directories.
2. **Trust is the brand.** Paper and ink read as "your files, unmodified"; gradients and dark consoles
   read as "a service". A is the only direction that makes "Windows is the source of truth" feel true.
3. **It is honestly implementable** in both React and Compose with the tokens already in the codebase,
   without a thumbnail pipeline.

Borrow from **B**: the always-visible route/latency line and the mono treatment of machine facts. Borrow
from **C**: the idea of a *preview when a preview exists*, as a toggle inside the details pane — never as
the default layout.

## How the 16 required screens map in A

| Screen | Direction A treatment |
| --- | --- |
| First launch | paper sheet, one sentence, one button: "Share a folder on this PC" |
| Pairing | 6-digit code set in 40 px mono, expiry as a thin countdown rule; QR beside it |
| Workspace home | "What changed since you last looked": a short list of revisions, not stat cards |
| Remote connection | rail footer line, six states, each a sentence + action |
| File browser | table, breadcrumb path, filter row, footer counts/shortcuts |
| Folder navigation | breadcrumb + `Backspace`; the rail remembers the last folder |
| File details | right-side pane: metadata, revisions, actions; slides over content |
| File creation | inline row at the top of the table, name field focused, extension chips as text |
| Document opening | full-window editor, title as path, nothing else on screen |
| Editing | text on paper, tool rail hidden until hover/selection |
| Saving and sync | one line under the title: `Saving… → Saved on PC · rev 8 · 09:14` |
| Recent files | table with "where" and "when", no thumbnails |
| Activity | reverse-chronological ledger, grouped by day, mono timestamps |
| Version history | list of revisions with origin device and size; diff for text |
| Error and recovery | a full-width rule and a sentence: what happened, what is safe, one action |
| Settings | index on the left (Shares, Devices, Connection, Storage, Security), one pane at a time |
