# DocWorkspace — Responsive and Adaptive Layout

Responsiveness is not a second design. It is the same hierarchy answering to the
space it actually has. This document describes what is implemented in
`apps/windows/src` and `apps/android`, and what was verified on this machine.

## 1. Principles

1. **The window/container decides, not the device name.** Windows uses the window
   width; Android measures the real Compose window, so a phone, a foldable and a
   tablet follow the same rules.
2. **One navigation model per size class.** Phones keep the bottom bar; anything
   with side room gets a rail. Destinations never change, only their placement.
3. **Content measures, not just columns.** Wide screens do not stretch a single
   column of text or cards edge to edge; they either gain a second pane or a
   centred column.
4. **Nothing is hidden without a replacement.** When the Windows roots rail is
   dropped, the same locations appear as a scrollable strip above the list.
5. **Accessible names survive visual collapse.** Labels removed by CSS are
   replaced by `aria-label` and `title` on the same control.
6. **No layout animation.** Resizing is instant; existing reveals remain. There is
   no attempt to animate a column change, which would stutter while dragging.

## 2. Windows host

Default window **1320 × 860**, minimum **720 × 520** (`tauri.conf.json`). The
minimum is the smallest size at which every control is still reachable.

| Window width | Rail | Files workspace | Table |
|---|---|---|---|
| ≥ 1361 px | 240 px, icon + label | roots 184 px + list + details 252 px | name, size, updated, state |
| 1181–1360 px | 240 px, labelled | roots strip (only with 2+ roots) + list + details | all four columns (list ≥ 700 px) |
| 1000–1180 px | 76 px, icon only (tooltips + `aria-label`) | roots strip + list + details side by side | all four columns |
| 720–999 px | 68 px, icon only | roots strip; list, then details below it | updated drops ≤ 700 px of list, size ≤ 560, state ≤ 460 |
| height ≤ 640 px | unchanged | page padding and editor minimum height tighten | unchanged |

### 2.1 Rail

- `1180px` and below: labels are hidden, icons centred, the active indicator moves
  from the left edge to the bottom edge, and badges pin to the icon's top-right.
- Every rail button keeps `aria-label` and a `title` that includes the Ctrl
  shortcut, so the icon-only state is still named for pointer and screen-reader
  users.
- The host status card reduces to its status dot; the card's accessible name
  carries the address and state.

### 2.2 Files workspace

- Wide: the roots rail, the document list and the inspector are three columns.
- Medium: the roots move to `.root-strip` (chips above the list, rendered only
  when there is more than one root) and the inspector stays beside the list.
  The list is the only thing that grows.
- Narrow: the inspector drops below the list, full width. It is still the same
  pane, with its own close control, not a modal.
- The table answers to the **list card** through CSS container queries
  (`container-type: inline-size`), not to the window: a 1360 px window with a
  wide inspector can hold a narrower list than a 1000 px window without one.
  Updated is dropped at ≤700 px of list, size at ≤560 px, state at ≤460 px.

### 2.3 Fluid type and rhythm

Headings, page padding and card padding use `clamp()` so the steps between
breakpoints are smooth instead of jumps:

```
.page        padding: clamp(18px, 2.6vw, 32px) clamp(14px, 2.4vw, 32px) …
h1           font-size: clamp(22px, 1.1vw + 16px, 28px)
.hero-title  font-size: clamp(25px, 1.6vw + 15px, 34px)
.doc-title   font-size: clamp(21px, 1.2vw + 15px, 27px)
```

The editor keeps its readable measure on prose (`74ch`, centred through padding)
and keeps the mono grid for data formats at every width. At ≤720 px the prose
padding falls back to 18 px and the document title is allowed to wrap rather than
being clipped.

### 2.4 Other steps

- `page-head` stacks its actions under the title at ≤900 px; the file bar wraps
  its breadcrumb onto its own row and lets search take the remaining width.
- Editor toolbar wraps and the “Ctrl+S saves” hint is hidden at ≤900 px.
- Onboarding wizard becomes horizontally scrollable with 148 px stops at ≤720 px;
  supporting lines are hidden, labels stay.
- Dialogs cap at 88 vh and scroll; toasts keep their measured width on desktop.

## 3. Android companion

Measured with `BoxWithConstraints` in `ProvideWindowLayout` (`ui/Adaptive.kt`).

| Window width | Width class | Navigation | Content measure |
|---|---|---|---|
| < 600 dp | Compact | bottom bar, five equal-weight items | full width |
| 600–839 dp | Medium | 92 dp navigation rail | Browse 1180 dp, other screens 880 dp |
| ≥ 840 dp | Expanded | navigation rail | same, plus two-pane Browse at ≥ 1000 dp |

### 3.1 Shell

- The bottom bar no longer adds `navigationBarsPadding()` inside a shell that
  already applies `safeDrawingPadding()`; the inset is counted once.
- Bottom items use `weight(1f)` instead of a fixed 68 dp, so a 320 dp-wide screen
  or a 200 % font scale cannot push the fifth destination off-screen.
- The rail carries the brand mark, the five destinations, a sync action and the
  live connection state. Badges keep the same counts as the phone bar.
- The work column is capped and centred (`1180 dp` for Browse, `880 dp` for the
  secondary screens), so a tablet does not render a 1200 dp-wide settings card.

### 3.2 Two-pane Browse

- At ≥ 1000 dp window width the list and a 348 dp inspector share the screen; the
  details bottom sheet is not used at that size.
- The inspector shows the same facts as the sheet (state, size, PC revision,
  local copy, format) and the same actions (`Open`, `Keep offline`,
  `Remove offline copy`).
- Below 1000 dp the existing sheet is unchanged.

### 3.3 Onboarding and editor

- Onboarding is capped at 560 dp and centred; the pairing form remains one
  readable column on tablets and in landscape.
- The editor is capped at 860 dp and centred, with the same actions at the bottom
  on phones and tablets.
- The editor buffer and baseline use `rememberSaveable`, and a background refresh
  no longer replaces text while it differs from the baseline. Rotating the device
  cannot drop keystrokes.
- `MainActivity` keeps one application-scoped controller and coroutine scope, so
  a configuration change preserves the selected tab and the open document.
- Browse remembers its last root and folder in the controller, so rotation, a
  foldable resize or a tab switch returns to the same listing.

## 4. Verification

### Windows (real packaged binary)

`_shot.ps1` gained `-Width` / `-Height`; each run launches
`apps/windows/src-tauri/target/release/app.exe` and captures the real window.

| Size | Capture | Result |
|---|---|---|
| 1520 × 940 | `brand/render/resp-wide-files.png`, `resp-wide-selected.png`, `resp-wide-document.png` | three columns, labelled rail, inspector populated, document workspace |
| 1320 × 860 (default) | `brand/render/resp-default-files.png` | roots strip, list + inspector, all four table columns |
| 1100 × 760 | `brand/render/resp-mid-files.png` | icon rail, roots strip, list + inspector, all table columns |
| 760 × 600 | `brand/render/resp-narrow-files.png`, `resp-narrow-document.png` | icon rail, stacked header and file bar, name + size + state table, document workspace |

### Android

- `./gradlew.bat :app:compileReleaseKotlin --offline` — success.
- `./gradlew.bat testDebugUnitTest assembleRelease --offline` — 44 tests, 0
  failures; signed release APK produced.

**Not verified:** no Android device or emulator is present on this machine
(`adb` is unavailable, no AVD), so none of the Android layouts above has been
seen rendered. The two-pane threshold, rail spacing and rotation behaviour are
implemented and compiled, not visually confirmed. Windows light theme and
high-contrast mode also remain unverified because the OS is in dark mode.
