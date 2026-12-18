# DocWorkspace — Phase 8 accessibility audit

Date: 2026-12-01. This audit combines a rendered browser check of the
production-shaped Windows build with source review of the Windows renderer and
the Android Compose UI. No screen reader, native Tauri window or Android device
was available.

## What was executed

Headless Chrome, 1280×900, production fixture build (built with
`VITE_FIXTURES=1 npx vite build --outDir dist-fixtures`, served statically):

```text
node scripts/a11y_probe.mjs http://127.0.0.1:5202/ production-fixture
```

The probe navigates to Files, inspects the accessibility tree and DOM, emulates
`prefers-reduced-motion: reduce`, opens a document, makes it dirty, triggers the
unsaved-changes dialog, presses Escape, and re-lays out at 640 CSS pixels
(equivalent to 200% zoom of a 1280-pixel window).

## Results

### Accessible names

| Check | Result |
|---|---|
| Interactive nodes with no name in Chrome’s accessibility tree | **0** |
| DOM heuristic for unnamed focusable elements | 1 — the search `<input>`, whose name comes from the wrapping `<label>` (`Search this folder`); the AX tree reports a name, so this is a probe false positive |
| Buttons/links sampled in tab order | Rail sections, sharing status, Rescan, Add files, Add folder, roots, Refresh, sort controls, type filters, document rows, details toggle all have readable names |

The row names are descriptive, for example “Field notes.md, Markdown document”,
not just the filename.

### Keyboard and focus order

- Tab order begins in the rail: Overview → Files → Activity → Devices → Settings
  → sharing status, then the main content controls. This follows the visual
  order.
- Every focused control is a native button, link, input or a row that handles
  Enter and Space; no positive `tabindex` reorders the page.
- The unsaved-changes dialog:
  - present with `role="alertdialog"`, `aria-modal="true"`,
    `aria-labelledby="guard-title"`;
  - title “Keep these changes?”;
  - initial focus on **Keep editing** (the safe action);
  - Escape closes it and does **not** discard edits;
  - focus returns to the element that opened it;
  - Tab is trapped inside the dialog.
- The generic dialog component does the same focus trap and restores focus on
  close.

### Target sizes

The Windows probe found **no interactive target smaller than 24×24 CSS pixels**
in the Files screen. The audit checked every visible button, link, input, select,
textarea and `tabindex` element.

Android source uses a single `TouchTarget = 48.dp` for shared buttons, icon
buttons, chips and pressable rows (`Components.kt`). This is a source guarantee,
not a rendered measurement.

### Colour contrast

The probe computed foreground and the nearest opaque background for every text
node on the Files screen using WCAG relative luminance, at 4.5:1 for normal text
and 3:1 for large/bold text.

| Result | Count |
|---|---|
| Text nodes checked | All visible text in the rendered Files screen |
| Failures below the required ratio | **0** |

This covers one screen in the dark theme. Overview, Settings, Devices, Activity
and the editor were not contrast-scanned in this phase.

### Reduced motion

With `prefers-reduced-motion: reduce`:

| Element | Computed value |
|---|---|
| Document row animation | `animation-name: none`, duration `0s` |
| Rail transition duration | `1e-06s` (effectively removed) |

The Windows token layer therefore honours the OS preference for the audited
surfaces. Android’s animation policy was reviewed in source but not rendered.

### Text scaling and reflow

At 640 CSS pixels wide:

| Check | Result |
|---|---|
| Document width | 640 px |
| Horizontal scroll width | 640 px |
| Horizontal overflow | **None** |
| Rail still present | Yes |

This is a 200%-zoom-equivalent layout check, not an OS text-scaling test. The
Windows app uses fixed px type sizes, so Windows “make text bigger” was not
exercised. Android typography uses `sp`, so system font scale should apply, but
no device was available to verify clipping at 200%.

### Status announcements and errors

| Surface | Mechanism | Verified |
|---|---|---|
| Windows toast (saved, conflict, failure) | `role="status"`, `aria-live="polite"` | Source and rendered DOM |
| Windows filtered result count | `role="status"`, `aria-live="polite"` (added this phase) | Rendered DOM |
| Windows error state | `role="alert"` with a retry action | Source and component tests |
| Windows connection/status button | Explicit `aria-label` including the URL or “Server starting” | Rendered AX tree |
| Android home status card | `LiveRegionMode.Polite` on the title/body/action card (added this phase) | Source only |
| Android onboarding status | Existing polite live region | Source only |
| Android section labels | `heading()` semantics (added this phase) | Source only |

No screen reader was run, so announcement timing, duplication and verbosity are
not verified. The Android live regions may announce the whole status card when
only one line changes; this needs TalkBack review.

### Dialogs and error messages

- The guard dialog is modal, labelled, keyboard-closable and focus-restoring.
- Validation and failure copy is specific: “Conflict — your version was kept as
  a separate file”, “If that recovery move cannot be made safely, the delete is
  refused instead”, “This document is larger than the stated transfer limit”, rather than a generic “Error”.
- Failed downloads and saves keep the user’s bytes and offer a next step.

## Android source review

| Area | Finding |
|---|---|
| Touch targets | Shared controls and icon buttons use `heightIn(min = 48.dp)` / `size(48.dp)`; rows are at least 56 dp |
| Labels | Document rows carry content descriptions such as “Open <name>”; icon-only controls have labels in shared components |
| Headings | Section labels now expose `heading()`; the home status card is a polite live region |
| Text scale | Typography is built from Material 3 `sp` sizes; no fixed-height text containers were found in shared rows |
| Reduced motion | Animations respect the system animator duration where the token layer uses it; not rendered |
| Errors | Host failures map to named causes and a next step (`HostFailure`), not a raw exception |
| Contrast | Token values were not re-measured on device; dark/light theme parity is a design-token claim only |

## What was not verified

1. **No Windows Narrator run.** The AX tree is a structural proxy; reading order,
   verbosity and live-region behaviour with a real screen reader are unknown.
2. **No native Tauri window.** The audit ran the renderer in Chrome. WebView2
   accessibility bridging, high-DPI scaling and OS text scaling are not covered.
3. **No Android device or TalkBack.** Touch target sizes, font scaling,
   announcement behaviour, focus order and contrast on an OLED phone are
   source-level claims only.
4. **One screen contrast-scanned.** Home, Settings, Devices, Activity and editor
   were not measured for contrast.
5. **No automated accessibility regression test.** The probe is a manual script,
   not part of `npm test`; a future change can regress these results silently.

## Recommended follow-ups

- Run Narrator through pairing, Files, the editor and the guard dialog.
- Run TalkBack with font scale 200% on a real phone, especially Browse rows and
  the home status live region.
- Add the a11y probe as an optional CI job with a saved baseline.
- Contrast-scan the remaining Windows screens and the light theme.