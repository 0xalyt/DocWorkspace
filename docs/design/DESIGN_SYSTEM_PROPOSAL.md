# Design system proposal — Direction A (Ledger), with B's status discipline

This is a **proposal** for approval. Values are final enough to implement; nothing here changes the
running product yet. Tokens are expressed for both `design-system.css` (React) and Compose (`Theme.kt`).

## 1. Colour

| Token | Light | Dark | Use |
| --- | --- | --- | --- |
| `--bg` paper | `#f5f1ea` | `#141312` | app canvas |
| `--surface` | `#fbf8f3` | `#1b1a18` | editor page, sheets |
| `--ink` | `#17191c` | `#f2ede4` | primary text, primary button |
| `--ink-2` | `#4a4a4a` | `#c9c2b6` | secondary text |
| `--muted` | `#6f6961` | `#9b9186` | metadata (must pass 4.5:1) |
| `--rule` | `#ded6c9` | `#2e2b27` | hairlines, dividers |
| `--rule-strong` | `#c3b9a9` | `#3d3934` | section rules |
| `--accent` oxide | `#b23a1f` | `#e2603f` | **only**: needs-you, unsent, open-on-phone |
| `--ok` | `#2f6b46` | `#6bbf8b` | committed save, connected |
| `--warn` | `#8a5a00` | `#d9a441` | degraded / retrying |
| `--danger` | `#9b1c1c` | `#ef6a6a` | destructive confirmations only |

Rules: the accent never decorates; `ok/warn/danger` never appear in the same row as `accent`; every
colour must pass 4.5:1 on its own surface (3:1 for 24 px+). Selection is `--ink` at 6 % opacity fill plus a
2 px ink left rule, not a blue highlight.

## 2. Typography

Families: **UI** = system humanist stack (`Segoe UI Variable`, `Roboto`, fallback sans). **Mono** =
`JetBrains Mono` on Windows (bundled) / `Roboto Mono` on Android. No display face.

| Role | Size / line | Weight | Tracking | Use |
| --- | --- | --- | --- | --- |
| Page title | 32 / 38 | 500 | -0.2 | one per screen |
| Section | 17 / 24 | 600 | 0 | group headings in settings/activity |
| Row primary | 15 / 22 | 400 (600 when selected/changed) | 0 | file names, list titles |
| Body | 15 / 24 | 400 | 0 | editor text, dialogs |
| Meta | 13 / 18 | 400 | 0 | modified, size, origin |
| Machine | 12 / 16 mono | 400 | 0 | paths, revisions, latency, ids |
| Label caps | 11 / 14 | 600 | +0.8 | column headers, rail sections |

Three sizes per block maximum. Body measure capped at 68ch. No all-caps sentences, only labels.

## 3. Spacing, radius, elevation

- Unit 4 px; allowed 4, 8, 12, 16, 24, 32, 48, 64.
- Row heights: desktop 40 (default), 44 (two-line), 32 (dense mode); phone 64 (two-line), 56 (single).
- Padding: page 32/40 desktop, 16/20 phone; pane 20; row horizontal 0 (table aligns to page) or 16 (list).
- Radius: 3 px for inputs/buttons, 6 px for sheets/modals, 0 for tables and rules. **No rounded cards.**
- Elevation: none by default. One shadow (`0 1px 2px rgba(23,25,28,.06), 0 8px 24px rgba(23,25,28,.08)`)
  for exactly two things: modals and the floating transfer tray.
- Hairline: 1 px `--rule`; section separations 1 px `--rule-strong`; never thicker than 2 px except the
  active-nav rule.

## 4. Iconography

- 16 px grid, 1.5 px stroke, square caps, currentColor; 20 px in headers.
- **No icon tiles.** File type is text (`.md`, `.csv`, `.xlsx`) in the meta column, or a 16 px glyph for
  folder/file with no container.
- One icon per concept, no duplicates: `folder`, `file`, `chevron`, `search`, `plus`, `more`, `refresh`,
  `history`, `trash`, `download`, `upload`, `phone`, `link`, `alert`.
- Status uses **no icons**: text + optional 6 px dot only for connection presence.

## 5. Components

| Component | Spec |
| --- | --- |
| Rail | 224 px; wordmark 17/600; five text items; active = 2 px ink left rule + 600 weight; footer = route line in mono |
| Table | header caps 11/600 muted; rows 40; hover = 3 % ink; selected = 6 % ink + 2 px left rule; right-aligned size and rev in mono |
| Breadcrumb | mono path with `/` separators, middle segments truncate from the left with `…`, current segment ink |
| Toolbar | text buttons; exactly one primary per view; search is a bordered field 220–320 px, never a pill |
| Filters | text tabs with a 2 px underline for the active one; no chips |
| Details pane | 320 px, slides from right, hairline left border, fields as label/value rows, actions at the bottom |
| Inline create | a new row with a focused name field; extension as three text buttons (`.md` `.txt` `.csv`) + custom |
| Notice | a full-width rule + one sentence + one action, inline where the problem is; never a floating toast for errors |
| Dialog | 480 px, paper surface, title 17/600, body 15/24, actions right-aligned text buttons, one primary |
| Sync line | under the document title: `Saving…` → `Saved on PC · rev 8 · 09:14`; the only place time is shown in a save |
| Empty state | two lines + one action, left-aligned to the content grid, no illustration |

## 6. Platform mapping

| Token | Windows | Android |
| --- | --- | --- |
| Type | Segoe UI Variable / JetBrains Mono | Roboto / Roboto Mono |
| Row height | 40 | 64 two-line |
| Nav | left rail | bottom bar (4) + overflow |
| Actions | toolbar text buttons + context menu on right-click | header icons + bottom sheet on long-press |
| Selection | click, ctrl-click, shift-click | long-press then tap; contextual bar replaces the bottom bar |
| Motion | 110/170/300 | 120/180/300 |
| Density | dense default | comfortable default, dense via setting |

## 7. What this deletes from the current build

- Every pale-blue-grey canvas and rounded white card.
- The icon tiles on file rows.
- The green/amber claim cards on Android Home.
- Body-text shortcut explanations.
- Five status treatments → one route line + one sync line.

## 8. Acceptance for implementation

1. Tokens exist in `design-system.css` and `Theme.kt` under these names; no raw hex in components.
2. A screenshot comparison of Files (desktop 1440, phone 390) matches the approved mockup within the
   layout, type scale and colour values above.
3. Contrast checker reports zero failures; 200 % font scale clips nothing; TalkBack reads rows as
   "name, size, state".
4. No screen uses more than one accent-coloured element.
