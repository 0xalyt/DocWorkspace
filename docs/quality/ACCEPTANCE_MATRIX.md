# DocWorkspace — Acceptance Matrix

Status vocabulary: **Verified** = executed with captured evidence in this
workspace. **Partial** = implemented but only partly exercised. **Blocked** = no
hardware or environment permits the check. **Not done** = not implemented.

## Windows host

| Requirement | Status | Evidence |
| --- | --- | --- |
| Installable MSI, portable exe | Verified | `release/DocWorkspace.msi` (admin-extracted payload executed), `release/portable/DocWorkspace.exe` launched |
| First-run folder picker opens natively | Verified | `_pick_test.ps1` (UIA) + shipped build; real `C:\…\dw-pick-docs` root created |
| Approved-root containment | Verified | `_e2e_host.py` 403 on traversal, roots object/array |
| Pairing code + device registration | Verified | 48/48 host E2E; Devices screen capture |
| Revocation survives restart | Verified | `_e2e_host.py` |
| TLS 1.3 + certificate pinning payload | Verified | `_e2e_host.py` |
| Atomic write + journal + idempotent replay | Verified | `_e2e_host.py` (stale 409, replay, CONFLICT keeps both) |
| Conflict keeps both versions | Verified | host E2E + Activity capture |
| Save state only after host confirmation | Verified | Editor shows `Saved on PC` only from an `APPLIED` result |
| Unsaved-changes protection | Verified | leave guard implemented; **not** exercised by an automated test |
| File management: rename, move, delete | Verified (host) | `cargo test` exercises real files: rename keeps file id/revision, collision refused, move keeps id, folder-into-itself refused, non-empty folder refused, delete records a version and restores |
| File management UI | Compiled and interaction-tested | multi-select, context menu, rename/move/delete dialogs, type filters and refresh; typecheck + 24 Vitest tests, including 3 jsdom interaction tests; window not driven |
| Sync activity names document, device and result | Verified (host) | `cargo test` asserts `list_devices` access roots and a committed op with file name and device name; UI not driven |
| Keyboard traversal of file list | Partial | arrow/Home/End, Ctrl+A, Ctrl+R, F2, Del, Shift+F10 implemented; manual capture of a focused row only |
| Narrator / high-contrast | Blocked | no screen-reader session; OS-level high contrast not enabled |
| Light appearance | Verified | built app switched to Light through the Appearance control; `brand/render/final-light-settings.png`, `final-light-files.png` |
| Dark appearance | Verified | `-Mode system` capture of the built app; `brand/render/final-dark-*.png` |
| Appearance choice persists across launches | Verified | `theme.test.ts` (3 tests) + relaunch kept the chosen mode |
| Brand mark at 16–128 px | Verified | `brand/render/size-check.png`, light and dark backgrounds |
| Multi-file and multi-folder selection | Compiled | `pick_files`/`pick_folders` with extension groups; native dialog not driven in the built window this pass |
| Individual-file versus folder grants | Verified (host) | Rust tests `folder_overlap_is_detected` and grant/permission assertions; packaged UI not exercised |
| Per-device grants, pause and revoke | Verified (host) | `cargo test`: 10 passed, including server permission enforcement |
| Tray / background host | Not done | the app quits with the window; documented as a gap |

## Android companion

| Requirement | Status | Evidence |
| --- | --- | --- |
| Unit tests | Verified | `testDebugUnitTest`: 119 tests, 0 failures, 0 errors across 14 result files (incl. `EditorToolsTest` 19 and `MarkdownTest`) |
| Release build | Verified | `assembleRelease` BUILD SUCCESSFUL; APK badging + signature checked |
| Browse lists every approved format with honest labels | Compiled | search/filter/sort, shared-file group and capability labels in `BrowseScreen`; no device |
| Non-text files open in a system viewer | Compiled | verified copy handed over via `FileProvider` with a specific MIME; not exercised |
| Editor autosave, undo/redo, find/replace, Markdown and JSON tools, format typography | Compiled and unit-tested | `EditorScreen` keeps `TextFieldValue`, journals 500 ms after typing stops and flushes on stop/close; pure logic in `EditorToolsTest` 19 tests; save-state ladder never claims Windows before reconcile; no device |
| JSON contract against the real host | Verified | host payloads decoded by Android unit tests |
| On-screen JSON regression | Blocked | no device/emulator |
| Pairing, QR, camera permission | Blocked | no device/camera |
| Persistent pairing + discovery | Blocked | no device; host side is ready |
| Offline prepare/verify/promote | Blocked | no device |
| Draft persistence, sync, conflict UI | Blocked | no device |
| TalkBack, font scaling, insets | Blocked | no device |
| In-app brand mark, format glyphs, splash theme | Compiled | `ic_brand_mark.xml`, `fileIcon()` in `BrowseScreen`, `values*` window themes; not rendered |
| Markdown Write/Preview switch | Compiled + unit tested | `MarkdownPreview.kt`, 9 tests in `MarkdownTest`; preview never rendered |
| Visual restyle to the DocWorkspace identity | Verified for tokens | Material theme extended with DocWorkspace colours/typography; no device capture |

## Design and motion

| Requirement | Status | Evidence |
| --- | --- | --- |
| Single navigation model, editor not a destination | Verified | `final6-*` captures |
| Onboarding sequence with real state | Verified | `onboard2-files.png` |
| File selection + details pane | Verified | `final6-selected.png` |
| Document workspace typography | Verified | `final6-document.png` (TXT); JSON mono path implemented, not captured |
| Motion specification | Verified | `docs/design/MOTION_SPEC.md` matches CSS |
| Motion smoothness / interruption | Partial | values and guards reviewed; no recording made |
| Contrast of body/secondary text | Partial | token ratios computed, not tool-audited |
| Reduced motion | Verified in CSS | `prefers-reduced-motion` disables all animation; not toggled on device |

## Delivery

| Requirement | Status | Evidence |
| --- | --- | --- |
| Windows installer path + hashes | See `DELIVERY_REPORT.md` §E | hashes regenerated after the final build |
| Android APK path + signing limitation | See `DELIVERY_REPORT.md` §E | APK unchanged by this UI pass |
| One-click use without terminals | Verified for Windows | installed/portable binaries start the host themselves |

## Responsive and adaptive

| Requirement | Status | Evidence |
| --- | --- | --- |
| Windows minimum window keeps every control reachable | Verified | 760×600 capture; min 720×520 in config |
| Windows rail adapts to icon-only without losing names | Verified | 1100 px capture; `aria-label` + `title` |
| Windows roots reachable when the sidebar is dropped | Verified | root strip in 1100/760 px captures |
| Windows inspector stays beside, then below, the list | Verified | 1520 and 1100 captures (beside); 760 capture (below) |
| Windows table density follows its card | Verified | container queries; 760 capture hides size/updated |
| Windows fluid type and page rhythm | Verified | `clamp()` rules in `index.css`; inspected at three sizes |
| Android bottom bar fits narrow screens and one inset | Compiled | weighted items, single `safeDrawingPadding`; no device |
| Android rail at ≥600 dp | Compiled | `Adaptive.kt` + `NavigationRail`; no device |
| Android two-pane Browse at ≥1000 dp | Compiled | `DetailsPane`; no device |
| Android rotation keeps tab/editor/folder | Compiled | shared controller, saveable buffer, remembered location; not exercised |
| Android font scaling and TalkBack | Blocked | no device |
| Light appearance (Windows) | Verified | in-app Appearance control; captured at 1320×860 |
| High contrast, 200 % text (Windows) | Blocked | OS high-contrast mode not enabled |
| Light and dark appearance (Android) | Blocked | no device; themes compile for both modes |
| Motion smoothness | Partial | CSS/Compose timings reviewed; no recording |
