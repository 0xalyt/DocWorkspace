# DELIVERY_REPORT.md

> **Superseded in part (2026-11-28).** The synchronization and data-integrity
> work of Phase 2 is recorded in `docs/engineering/SYNC_STATE_MACHINE.md` and
> the 2026-11-28 entry of `docs/EXECUTION_LOG.md`. Counts quoted below are from
> the 2026-11-24/25 pass; the current runs are 10 Rust tests, 80 Android unit
> tests and 51/51 host E2E checks. The rest of this report still describes the
> same product and artifacts.

Verification pass over DocWorkspace (Windows Tauri host + Android Compose client).
Every number below comes from a command run on this machine on 2026-11-24/25; the
command and its real output are quoted so the claims can be re-checked or
disproved. Anything that could not be executed is listed in section F and is
**not** claimed as working.

Scope of this pass: the two reported regressions, the host↔client wire contract,
the native folder picker, keyboard accessibility, test suites, and the release
artifacts.

---

## A. What was verified, and how

### A.1 Host protocol, driven over real TLS from outside the process

`_e2e_host.py` starts the **built** host (`apps/windows/src-tauri/target/release/app.exe`)
with an isolated `DOCWORKSPACE_DATA_DIR`, waits for its listener, then speaks the
real protocol over TLS 1.3 — the same code path a phone uses, not a mock.

```
cd <repo root>
python _e2e_host.py            # 48/48 checks passed
```

```
$ grep -c '^PASS' _e2e_host.log
48
$ tail -1 _e2e_host.log
48/48 checks passed
```

Covered, in order:

| Area | Check | Observed |
|---|---|---|
| Reachability | `/v1/health` | 200, `proto_version 1.0.0` |
| Transport | negotiated cipher | TLSv1.3 |
| Transport | cert pinning | served cert SHA-256 == advertised fingerprint |
| Auth | no token | 401 `AUTH_REQUIRED` |
| Auth | wrong pairing code | 400 `PAIRING_CODE_INVALID` |
| Auth | valid code | device_id echoed, port returned |
| Auth | code reuse | rejected (single use) |
| Contract | `/v1/roots` shape | JSON **object** with a `roots` array |
| Unicode | filename fidelity | `Ünïcode – документ.txt` intact end to end |
| Browsing | kinds | folders reported as `kind:"folder"` |
| Browsing | empty folder | `entries: []` |
| Browsing | nested dir | listed and traversable |
| Escape | `..` traversal | 403 `PATH_NOT_ALLOWED: parent traversal` |
| Metadata | size / rev / hash | agree with bytes on disk |
| Download | integrity | `x-content-sha256` and `x-content-size` match |
| Write | stale preconditions | `?rev=999` → 409 `BASE_REV_MISMATCH` |
| Write | apply | push → `APPLIED`, `new_rev=2` |
| Write | replay | same `op_id` replayed → no second write (idempotent) |
| Query | result shape | `status` and `result` agree |
| Conflict | divergent edit | `CONFLICT`, host file preserved, phone bytes kept as a separate conflict copy on disk |
| Conflict | external modification | 409 instead of silent overwrite |
| Roots | added at runtime | appears without restart |
| Revocation | after host restart | 401 `DEVICE_REVOKED`, content unreadable |
| Recovery | restart | health reachable, state intact |

The captured responses were written to
`apps/android/app/src/test/resources/fixtures/live_roots.json` and `live_tree.json`,
and `LiveHostPayloadTest` decodes them with the **real** Kotlin/DTO stack. This is
the closest obtainable substitute for a phone on the wire (see F.1).

### A.2 Host unit and integration tests

```
cd apps/windows/src-tauri
cargo test --release 2>&1 | tee ../../_rust_test.log
```

```
running 8 tests
test result: ok. 8 passed; 0 failed; 0 ignored; 0 measured; 0 filtered out; finished in 0.14s
```

Includes the in-process protocol test (which now asserts the `status` key) and
`paths::tests::verbatim_prefix_is_hidden_from_people`.

### A.3 Android tests

```
cd apps/android
./gradlew.bat testDebugUnitTest assembleRelease --offline
```

```
> Task :app:testDebugUnitTest UP-TO-DATE
> Task :app:assembleRelease
BUILD SUCCESSFUL in 1m 58s
```

Result XML tally (`app/build/test-results/testDebugUnitTest/*.xml`):
`tests=44 failures=0 errors=0 skipped=0`. The task reported `UP-TO-DATE`, i.e. no
test input changed since that passing run.

---

## B. Defects found and fixed in this pass

These were not assumed correct — each was found by inspection or by the harness
above.

**B.1 `/v1/ops/query` omitted `status`, so a phone could not read a write outcome.**
The host returned only `result`; Android's `OpResult` reads `status`, so a
successful write would have decoded as `UNKNOWN` on the client. `ops.rs` now emits
`status` **and** keeps `result` for compatibility (host remains authoritative).
`protocol_tests.rs` asserts `body["status"] == "APPLIED"` alongside `result`; the
harness confirms both agree at runtime.

**B.2 Windows verbatim paths leaked into stored roots and the UI.**
Roots picked through the native dialog were stored/displayed as
`\\?\C:\Users\...`, which is unreadable and confusing. Added
`paths::display_path` / `display_from_path` and used them in `index::add_root` and
`index::list_roots`, with a unit test. Visible proof in
`brand/render/final-files.png` (`Temp\dw-pick-docs`) and
`brand/render/final-settings.png`
(`C:\Users\garvd\AppData\Local\Temp\dw-pick-docs`) — no `\\?\` prefix.

**B.3 Conflict responses carried no usable detail.**
A `CONFLICT` now includes `conflict_name`, `current_rev` and `current_hash` so the
client can show *both* versions instead of guessing. The harness verifies the phone
bytes survive as a separate copy on disk; nothing is merged or overwritten.

---

## C. The two reported regressions, as real tests

### C.1 Android: `Expected BEGIN_OBJECT but was BEGIN_ARRAY at line 1 column 2 path $`

That message means the client expected a JSON object where the host sent an array.
Verified both ways:

* Harness: `PASS /v1/roots is an object with a roots array`.
* `LiveHostPayloadTest` decodes the captured live payload with the shipping DTOs —
  passes, alongside the other 43 Android tests.

The wire shape is now locked by a test on both sides, so a regression fails a test
rather than reaching a phone.

### C.2 Windows: `Command plugin:dialog|open not allowed by ACL`

Checked the configuration first, not just the symptom:

* `apps/windows/src-tauri/capabilities/main.json` grants `["core:default", "dialog:allow-open"]`
  and targets the window label the app actually creates (`main`).
* `tauri-plugin-dialog = "2"` in `Cargo.toml`, `@tauri-apps/plugin-dialog ^2.8.4` in
  `package.json`, `.plugin(tauri_plugin_dialog::init())` in `lib.rs:39`.

Then driven through the real UI (`_pick_test.ps1`, UI Automation — a real click on
the app's own button and a real answer to the native dialog):

```
PICK_BUTTON=found
DIALOG=found CLASS=#32770        <- the real Win32 folder picker opened; no ACL error
DIALOG_CLOSED=True
ADD_FOLDER_AFTER_PICK=True
```

The chosen directory (`C:\Users\garvd\AppData\Local\Temp\dw-pick-docs`) was
persisted as a plain path and indexed (2 files: `a.txt`, `sub/b.md`), with no error
shown in the UI or on the console.

Cancel path, same script:

```
CANCEL_DIALOG=True
CANCEL_CLOSED=True
UI_INTACT_AFTER_CANCEL=True      <- still exactly one root; nothing added, nothing lost
```

The ACL failure was a permissions/manifest problem, so it is only "fixed" if the
dialog actually opens: it does, and the cancel case leaves state untouched.

---

## D. Accessibility

* Keyboard chain probed with real key presses (`_keys_test.ps1`):
  Files → Editor → Activity → Devices → Settings → host card → Share a file
  (122×46) → Add folder (149×46) → Rescan (118×46) → root item. Every stop is
  reachable, enabled, and at least 46 px tall.
* The nav rail is exposed to assistive tech as real named buttons (`Files` …
  `Settings`) with `aria-current="page"` on the active one; tab switching was
  performed through UI Automation in the final captures, which is itself a check
  that those names and roles are correct.
* Markup verified in source: `nav[aria-label]`, table roles plus column headers,
  `aria-pressed` on toggles, `:focus-visible` rings, `prefers-reduced-motion`
  handling, `aria-hidden` on decorative icons.
* The focus ring is visible in every screenshot in `brand/render/final-*.png`.
* Not verified: screen-reader (TalkBack/Narrator) announcements, font scaling, and
  contrast measurements. See F.2.

---

## E. Release artifacts

Current artifacts, rebuilt on **2026-11-28** and copied to `release/`:

| Artifact | Size (bytes) | SHA-256 |
|---|---|---|
| `release/DocWorkspace-Setup.msi` | 7,917,568 | `ca0e0fff254b1a8325c3657c4585f6d162cbcc83c4b037e34b4777a28c566141` |
| `release/portable/DocWorkspace.exe` (no install) | 15,566,336 | `4259cd19a56e0d7d970521bb2ea52cba7dcde0f662d3ac581eff6e5151347d6c` |
| `release/DocWorkspace.apk` | 8,305,969 | `79716bfb67c3451393aa8edc9533c2a66871f6081843b92739b0866a55745462` |

The APK is still signed with the same `CN=DocWorkspace` certificate
(`f69bca0b…ab1ef8`), so it upgrades over an existing install.

Checks actually run for the 2026-11-28 build:

| Check | Command | Result |
|---|---|---|
| Host tests | `cd apps/windows/src-tauri && cargo test` | 10 passed, 0 failed, exit 0 |
| Types | `cd apps/windows && npm run typecheck` | exit 0 |
| UI tests | `cd apps/windows && npx vitest run` | 8 passed (2 files) |
| Android unit tests | `./gradlew.bat :app:testDebugUnitTest` | 73 passed, 0 failed, 0 errors |
| Android release | `./gradlew.bat :app:assembleRelease` | BUILD SUCCESSFUL (4m 18s, incremental) |
| Windows bundle | `npx tauri build` | exit 0, MSI produced |
| Real host over TLS | `python _e2e_host.py` | 51/51 checks passed, including TLS 1.2 and TLS 1.3 |
| APK signature | `apksigner verify --print-certs` | `CN=DocWorkspace`, `f69bca0b…ab1ef8` |
| APK contents | `unzip classes.dex` + string grep | new pairing copy present |

No screen captures were taken for the 2026-11-28 build: the Android screen cannot
be rendered here, and the Windows change is a small panel addition inside an
already-captured page. The captures below belong to the 2026-11-27 build.

The captures show the corrected build: the Files header reads "7 documents from
one shared location" (it previously said 26, counting rows for a removed share)
and PDF/image rows are labelled `PDF` / `Image` rather than `View only`. The
first capture after the build showed the old badges because the frontend had
been bundled before the last source edit; the package was rebuilt and captured
again instead of shipping the stale one.

Plus `release/START-HERE.md` (four-step guide for both platforms) and
`release/Install-Android.cmd` (one-double-click install to a USB phone).

Commands:

```
cd apps/windows && npx tauri build                                   # MSI + app.exe
cd apps/android && ./gradlew.bat testDebugUnitTest assembleRelease --offline
cp apps/windows/src-tauri/target/release/bundle/msi/DocWorkspace_0.1.0_x64_en-US.msi release/DocWorkspace-Setup.msi
cp apps/android/app/build/outputs/apk/release/app-release.apk release/DocWorkspace.apk
sha256sum release/*
```

Both Windows artifacts were rebuilt after the final responsive source change
(build finished 20:02). `cmp` confirms `release/DocWorkspace-Setup.msi` and
`release/portable/DocWorkspace.exe` are byte-identical to that build's outputs.

Rebuilt again on **2026-11-26** after the file-grant, Android Browse and editor
changes. Checks actually run for this build:

| Check | Command | Result |
|---|---|---|
| Host tests | `cd apps/windows/src-tauri && cargo test` | 10 passed, 0 failed, exit 0 |
| Types | `cd apps/windows && npm run typecheck` | exit 0 |
| UI tests | `cd apps/windows && npx vitest run` | 5 passed / 5 |
| Android unit tests | `./gradlew.bat :app:testDebugUnitTest` | 52 passed, 0 failed |
| Android release | `./gradlew.bat :app:assembleRelease` | BUILD SUCCESSFUL |
| MSI + exe | `cd apps/windows && npx tauri build` | exit 0, 7.54 MiB MSI |
| APK signature | `apksigner verify --print-certs release/DocWorkspace.apk` | verified, `CN=DocWorkspace` |

The first `tauri build` attempt failed while patching `app.exe`
(`os error 1224`, file mapped by a running process); the retry after compilation
succeeded and produced the MSI above. The new portable exe was copied over a still
running older instance by renaming that file aside, so
`release/portable/DocWorkspace.exe.old` is the previous build and may be deleted
once that window is closed.

### E.0 Brand and appearance pass (2026-11-26, second build)

A second pass replaced the mark and added a real appearance preference. Checks
actually run:

| Check | Command | Result |
|---|---|---|
| Host tests | `cargo test` | 10 passed, 0 failed |
| UI tests | `npx vitest run` | 8 passed / 8 (includes 3 appearance tests) |
| Types | `npm run typecheck` | exit 0 |
| Android unit tests | `:app:testDebugUnitTest` | 61 passed, 0 failed |
| Android release | `:app:assembleRelease` | BUILD SUCCESSFUL |
| Windows + MSI | `npx tauri build` | exit 0 |
| Light theme, real UI | `_shot_theme.ps1 -Mode light` | Appearance control switched the live window; `brand/render/final-light-*.png` |
| Dark theme, real UI | `_shot_theme.ps1 -Mode system` | restored and captured; `brand/render/final-dark-*.png` |
| Icon sizes | `brand/build_assets.py` + size sheet | `brand/render/size-check.png` at 16–128 px on both backgrounds |

Appearance is stored per profile (`localStorage`) and applied before the first
paint. A stored value that is not `system|light|dark` falls back to the system.
The captures were taken on an isolated seeded profile, not the user's data dir.

### E.1 The packaged builds were executed, not just produced

* **MSI payload.** Extracted the installer without touching the installed copy
  (`msiexec /a … TARGETDIR=…`, `MSIEXEC_EXIT=0`) and ran the extracted
  `PFiles\DocWorkspace\app.exe`: window opened, **Files** and **Settings** both
  rendered with real data (`brand/render/msi-files.png`, `msi-settings.png`).
* **Portable exe.** Copied `app.exe` alone into an empty folder and ran it: window
  opened and the files list rendered (`brand/render/portable-files.png`). This is
  what `release/portable/DocWorkspace.exe` is.
* **APK.** `aapt dump badging`: `package com.docworkspace.app`, `versionName 1.0`,
  `sdkVersion 26`, `targetSdkVersion 34`, label `DocWorkspace`, launchable
  activity `com.docworkspace.app.MainActivity`. `apksigner verify --print-certs`:
  signed (`CN=DocWorkspace`, SHA-256
  `f69bca0bfc188f9d6d2843bac6df2b9b97333e87a7a15599b606adc771ab1ef8`).
* **`Install-Android.cmd`.** Run for real on this machine: found `adb` at the SDK
  path, then reported `[X] No phone detected.` with the USB and no-cable steps
  instead of failing silently — the branch a user hits with no phone attached.

A full install onto this machine was deliberately not performed: an earlier installed
copy is currently running and WiX would require closing it. Running the installer's
own payload covers the files it places, which is what determines whether the app
works after install.

What none of that proves: that the APK *installs and runs on a phone* (F.1).

No signing keys, passwords or tokens were added to the repository, and the APK is
signed with the existing local debug/test keystore only — it is **not** a
Play-Store-signed production build.

Screenshots of the shipped binary (real data, current build):
`brand/render/final6-files.png`, `final6-selected.png`, `final6-document.png`,
`final6-activity.png`, `final6-devices.png`, `final6-settings.png`, the first-run
sequence `onboard2-files.png`, and the responsive set `resp-wide-*.png`,
`resp-mid-files.png`, `resp-narrow-*.png`, `resp-default-files.png` (1520, 1320,
1100 and 760 px windows). The installer's payload is shown in
`msi-files.png` / `msi-settings.png`, and the portable exe in
`portable-files.png`.

A final re-run of the host harness against the current build gave
`48/48 checks passed`, 0 FAIL (`_e2e_host_final.log`).

---

## F. Not verified, and why

### F.1 Android runtime journeys — BLOCKED, no device or emulator

`adb devices` returns an empty list, and the installed SDK has no `emulator`
package and no AVDs. Therefore none of the following were executed on Android and
none are claimed as working:

onboarding, QR scanning, camera permission flow, offline download and promotion,
draft persistence across process death, sync over a real network, the conflict
review UI, TalkBack, and font scaling.

What stands in their place: the host was exercised over real TLS by an external
client (section A.1), and the exact payloads it produced are decoded by the
shipping Android code in unit tests (section A.3). That validates the contract and
parsing, **not** the Android UI, its lifecycle behaviour, or performance on a
phone. A physical device pass is still required before this is treated as
delivered to users.

### F.2 Other gaps

* **Light theme** could not be captured: the machine is set to dark and the app
  follows `prefers-color-scheme`. Layout was only reviewed at one (large) window
  size; the focused/keyboard-only paths were exercised, but not at 100 % / 200 %
  display scaling.
* **No screen-reader session** was run, so announcement order and labels are
  verified by markup and the UIA tree only.
* **No performance or battery measurement** was taken.
* The Data-loss scenarios in `ACCEPTANCE_TEST_PLAN.md` are covered by unit and
  protocol tests where feasible (idempotent replay, conflict preservation, crash
  recovery counters shown in `final-activity.png`), but disk-exhaustion and
  mid-write power loss were not induced on real hardware.

---

## G. Interface refinement (design pass after sign-off)

Visual and interaction polish on the Windows client; no protocol, storage or write
logic was touched. Each item below was checked on the running app, not in theory.

* **Action hierarchy.** Rescan was the loudest control on Files despite being
  maintenance; it is now an icon-only ghost button, and "Add folder" is the single
  primary action ("Share a file" secondary). One primary per view.
* **Table legibility.** Size/Updated/State are right-aligned with tabular figures,
  the header sticks while the list scrolls, hover adds a 2px left marker, and the
  "Editable" badge — which applied to almost every row — is now quiet text, so only
  real exceptions (Missing, Not indexed, View only) carry colour.
* **Storage proportions.** The Settings meter is a stacked bar (documents / backups /
  index) with a legend, instead of one opaque fill that read as "full".
* **Empty states.** A compact variant is used inside sections that already have a
  heading (Activity, Devices, Editor), removing the large dead areas; icon art sits
  in a soft ring rather than a bare square.
* **Consistency.** Editor now has a page heading and subtitle like every other tab;
  search reads as one control (icon inside the field, accent on focus); the rail
  shows the active icon in accent colour and advertises its Ctrl+1…5 shortcut in the
  tooltip; toasts take their tone's colour.
* **Typography and motion.** Base size 14px, 27px page titles with tighter tracking,
  `text-wrap: pretty` on prose, and a 240ms rise-in per view — all suppressed by the
  existing `prefers-reduced-motion` rule.

Verified with `tsc --noEmit` (clean), `npm run build:app`, `npx tauri build`, and a
fresh capture of all five tabs from the packaged binary. The MSI and portable exe
were rebuilt and their hashes above are the current ones.

## H. Second refinement pass — motion, dark-mode control states, and de-templating

Presentation and interaction only again; no protocol, storage or write path touched.
The aim was craft rather than decoration: every animation has to explain a change,
and nothing should look like a default component kit.

* **Section transitions follow the rail.** Moving forward through Files → Editor →
  Activity travels left; moving back travels right (9px + fade, 260ms). The
  direction is derived from the rail order, so it reads as position, not a generic
  fade-in on every view.
* **Tables settle in reading order.** Rows enter with a 3px rise and a 12ms stagger
  capped at the eighth row, so a folder of two never crawls and a folder of fifty
  never becomes a cascade.
* **Toasts now have a lifetime and a real exit.** A 2px hairline drains over the
  message's 5s life, the node animates out instead of vanishing, and dismissal
  happens after the exit completes (180ms) — the message used to pop out mid-read.
* **Dark-mode control states were sunk, not raised.** The segmented sort control and
  the active rail item used `--surface`, which is *darker* than the track they sit
  on in dark mode, so the selected state looked recessed. Added `--raised` and
  `--rail-active` (light keeps white; dark lifts to `#283349` / `#1b2540`). Selection
  is now a filled chip plus a 2px accent edge, not an outline alone.
* **One focus indicator per control.** Text fields drew both the browser outline and
  the accent ring; the outline is suppressed where the ring is the indicator, so
  keyboard focus is a single, calm outline instead of a double one.
* **Hover states point at the thing that moves.** Row hover now uses an accent
  hairline instead of the neutral border colour, and folder rows nudge their chevron
  2px on hover — the row tells you it opens something.
* **Fewer decorative effects.** The empty-state stamp lost its radial gradient
  (flat fill, one hairline, one shadow); the QR frame is a plain matte that the code
  fades into; the storage meter grows from zero with a 60ms stagger between
  segments rather than appearing fully drawn.
* **Panels that open in place announce themselves.** Devices → Connection details and
  Settings → technical details fade-and-settle in, with the chevron rotating to show
  the state; error banners enter the same way.
* **Typography.** Headings use the Segoe UI Variable **Display** optical-size cut with
  tighter tracking (28px page titles, 30px first-run hero at a 20ch measure); prose
  keeps `text-wrap: pretty` and the editor toolbar now reports a live word count so
  the editor says something useful about the file it holds.

Checked: `npm run typecheck` (exit 0), `npm test` (5/5), `npm run build:app` (exit 0),
`npx tauri build` (MSI produced). All five tabs were re-captured from the packaged
binary (`final3-*`), and the two tabs affected by the token fix re-captured after the
rebuild (`final4-*`). The shipped `release/portable/DocWorkspace.exe` was then launched
directly: `TITLE=[DocWorkspace] RESPONDING=True ALIVE=True`. The MSI and portable exe
were re-copied and the hashes above are the new ones; the APK is unchanged (no Android
source was edited).

Not verified: the light theme (this machine is dark-only, the app follows
`prefers-color-scheme`), intermediate animation frames (screenshots capture the
settled state; the timings are in the CSS and suppressed under
`prefers-reduced-motion`), and the rail focus ring as a *mouse* user sees it — the
capture path drives tabs through UI Automation, which leaves the button
keyboard-focused, so the accent ring in the screenshots is the keyboard state.

## I. Third refinement pass — desktop information architecture and selection

Presentation and information architecture only; no protocol, storage or write path
touched. The aim was to remove the last "stretched web page" feel and make the
Windows app behave like a desktop document tool.

* **The editor is no longer a destination.** The rail is Files / Activity / Devices /
  Settings. A document opens as a workspace with `← Files`, its own breadcrumb, its
  title as the largest type on screen, and `Ctrl+S`. The previous five-item rail
  implied you go to "Editor" to find work, which is not how documents are found.
  Keyboard shortcuts renumbered to `Ctrl+1…4`.
* **Selection is a real desktop interaction.** Single click selects and fills a 268px
  details pane (location, size, revision, updated, state, content-hash prefix, `Open`,
  `Copy path`); double click or `Enter` opens; `↑ ↓ Home End` walk the list. The pane
  is toggleable and shows an explanatory empty state rather than guessing.
* **First run is a sequence, not a card.** Three numbered stops on a hairline
  connector (Share a folder → Pair a phone → Work offline), a real "This PC" panel
  (host readiness, approved folders, paired devices, listening address) and a privacy
  boundary list. The panel disappears the moment a root exists; nothing claims a step
  is complete before it is.
* **Pairing is surfaced where it is missing.** With zero trusted devices, Files shows
  one inline row — "No phone paired yet" with a single action into Devices — driven by
  `list_devices`, not a dismissible decoration.
* **The document workspace reads like a document.** Text and Markdown use Segoe UI
  Variable Text at 15.5/1.8 on a 74ch measure; JSON and code keep the mono grid. The
  identity line carries revision, size and a hash prefix; the toolbar carries format,
  line and word counts; the editor fills the window and no longer shows a resize grip.
* **Unsaved text cannot be lost silently.** The editor reports dirty state and a leave
  guard appears on `← Files`, rail navigation, or opening another file — `Keep editing`
  or `Discard and leave`. Previously switching tabs unmounted the editor and dropped
  the buffer.

Checked: `npm run typecheck` (exit 0), `npm test` (5/5), `npm run build:app` (exit 0),
`npx tauri build` (MSI produced). Ten captures were taken from the packaged binary with
`_shot.ps1`, which now drives a real row focus and `Space`/`Enter` (UIA `Invoke` is not
exposed on `role=row` elements). The shipped `release/portable/DocWorkspace.exe` was
launched from `release/`: `TITLE=[DocWorkspace] RESPONDING=True ALIVE=True`. Both
Windows artifacts were re-copied and the hashes in E are the new ones. The APK is
unchanged because no Android source changed.

Not verified in this pass: light appearance (this machine is dark-only), Narrator and
high-contrast mode, motion smoothness (stills only; timings are in the CSS and
suppressed under `prefers-reduced-motion`), the leave guard by an automated test, and
any Android screen (no device/emulator). The rail ring and the row outline visible in
the captures come from the UIA/capture path focusing the element; the mouse-selected
capture shows the tinted row with its 2px accent edge.

## J. Responsive pass

Both applications now answer to the space they are given rather than to one
assumed screen. The full contract is in `docs/design/RESPONSIVE_SPEC.md`.

**Windows**

* Window defaults to **1320 × 860** with a **720 × 520** minimum, so the layout
  cannot be dragged into an unreachable state.
* The rail loses its labels at ≤1180 px and keeps `aria-label` + `title` on every
  button; the host card reduces to its state dot with a named control.
* At ≤1360 px the shared-locations rail becomes a scrollable chip strip above
  the list (only when more than one root exists); the inspector stays beside the
  list until 1000 px, then moves below.
* The document table responds to its own card with CSS container queries (700,
  560 and 460 px): updated, then size, then state drop out, so density follows
  the list, not the window.
* Page padding and heading sizes use `clamp()`; headers stack, the file bar wraps,
  and the editor keeps its readable measure down to the minimum window.

**Android**

* New dependency-free `ui/Adaptive.kt` (compact < 600 dp, medium < 840 dp,
  expanded above) measured once above the shell.
* Phones keep the bottom bar with weighted items and a single navigation-bar
  inset; 600 dp and up use a 92 dp navigation rail with brand, destinations,
  sync and live connection state.
* Browse becomes a list + 348 dp inspector at ≥1000 dp; the bottom sheet is only
  used below that. Other screens are capped at 880 dp and centred on tablets.
* Onboarding is capped at 560 dp; the editor at 860 dp. Editor text/baseline use
  `rememberSaveable`, background refreshes no longer replace unsaved text, and
  `MainActivity` keeps one application-scoped controller, so rotation preserves
  the tab, the open document and the Browse folder.

**Checked**

| Check | Command | Result |
|---|---|---|
| Windows types | `cd apps/windows && npx tsc --noEmit` | exit 0 |
| Windows unit tests | `npx vitest run` | 5 passed / 5 |
| Windows installer | `npx tauri build` | MSI 7,897,088 B, exit 0 |
| Windows captures | `_shot.ps1 -Width 1520/1320/1100/760` | 8 PNGs from the packaged `app.exe`, inspected |
| Android compile | `:app:compileReleaseKotlin --offline` | exit 0 |
| Android tests | `testDebugUnitTest --offline` | 44 tests, 0 failures |
| Android APK | `assembleRelease --offline` | 8,221,109 B, `apksigner` verified, `CN=DocWorkspace` |

**Not verified**: no Android device or emulator exists here, so the rail,
two-pane Browse and rotation behaviour are compiled and reviewed, not seen. The
Windows captures are dark appearance only (the OS is dark); light and
high-contrast are untested. No motion recording was made.

## Summary

The two reported regressions are reproduced as real, automated checks and now
pass: the roots payload is an object decoded by the shipping client, and the
native folder picker opens, persists, indexes and cancels correctly with no ACL
error. Three further defects found during this pass (missing `status` on
`/v1/ops/query`, `\\?\` paths in the UI, thin conflict payloads) are fixed with
tests. 48/48 host protocol checks, 8 Rust tests and 44 Android tests pass, and
both installers are rebuilt with recorded hashes.

For a non-technical hand-off, `release/` is self-contained: `START-HERE.md` walks
through both installs and the 30-second pairing, `DocWorkspace-Setup.msi`
installs the host with a Start-menu entry, `portable/DocWorkspace.exe` runs it with
no install at all, and `DocWorkspace.apk` is the tappable client (or
`Install-Android.cmd` for a USB phone).

The Android client is **not** verified on a real device — no device or emulator is
available here — so its runtime journeys, screen-reader support and performance
remain outstanding and must be tested on hardware before release. The Windows
side, including the exact payload the installer ships, was launched and rendered
on this machine (E.1).

### E.1 Sync-correctness rebuild (2026-11-26, third build)

The host gained disk-proof commit recovery and the phone gained delivery classification; both artifacts below were rebuilt from that source. See `docs/EXECUTION_LOG.md` for the failure analysis and the four crash boundaries now asserted in `protocol_tests.rs`.

| Check | Command | Result |
|---|---|---|
| Host tests | `cargo test` | 10 passed, 0 failed |
| Android unit tests | `:app:testDebugUnitTest` | 73 passed, 0 failed |
| Android release | `:app:assembleRelease` | BUILD SUCCESSFUL |
| Windows package | `npx tauri build` | exit 0, MSI 7.55 MiB |
| APK signature | `apksigner verify` | `CN=DocWorkspace`, unchanged key |
| Packaged app launches | `_shot_theme.ps1 -Mode system` | `brand/render/sync-pass-settings.png` |

### E.2 Pairing fix and pairing-screen rebuild (2026-11-28)

Pairing was the product's front door and it did not open: every attempt ended
with "The PC's identity could not be verified" no matter how the code was
provided. The cause was in the handshake, not in the code exchange — OkHttp kept
verifying the hostname after the certificate pin (the PC's certificate is issued
once, its DHCP address is not), and both sides spoke TLS 1.3 only while Android
8–9 have no TLS 1.3 client. The host now offers 1.3 and 1.2, the phone accepts
both and relies on the pinned key for identity, and the failure text separates a
changed certificate, a rejected certificate and a protocol mismatch.

The screen around it was rebuilt rather than patched: brand lockup, an elevated
scan card with a drawn scan glyph, hand entry with a six-digit code field, a
hex-only fingerprint field with a counter and Paste, and a problem banner that
shows the cause and the next step with Try again / Scan again. The Windows
Devices panel now shows address, code and fingerprint for hand entry with Copy
on each, since the fingerprint was previously hidden in Connection details.

Verified: `cargo test` 10/10, `npm run typecheck` exit 0, `npx vitest run` 8/8,
`:app:testDebugUnitTest` 73/73, `:app:assembleRelease` successful,
`npx tauri build` exit 0, and `python _e2e_host.py` 51/51 against the shipping
binary — including new checks that TLS 1.2 serves the same certificate and the
same host identity. Not verified: the phone half of the handshake and the
redesigned screen were not executed, because this machine has no Android device,
emulator or `adb`.
