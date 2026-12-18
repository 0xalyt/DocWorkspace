# DocWorkspace — Known issues and unverified areas

Updated 2026-12-01 (Phase 8 performance, accessibility and QA). Only items that
are actually open are listed; resolved items live in `docs/EXECUTION_LOG.md` and
`docs/quality/INVENTORY_AND_LEDGER.md`.

## Phase 8 — performance, accessibility, QA (2026-12-01)

Measured improvements are in `PERFORMANCE_REPORT.md`. Open limits:

| Area | Limitation |
|---|---|
| Native startup | No Tauri window/MSI run. Renderer timings are headless Chrome; WebView2/Tauri startup and first host scan are unmeasured. The eager-vs-lazy startup A/B was too noisy to claim a latency win, although initial JS fell 350.63 → 254.21 kB. |
| First navigation | First Files click loads a 34.23 kB lazy chunk; 378 ms in the production fixture. Preload-on-hover is not implemented. |
| Large folders | `content-visibility` reduces layout/paint, but React still creates and reconciles every row; no virtualization. A 2,000-row folder was not driven. |
| Large documents | 200k-character input still takes ~43.5 ms to paint because the textarea paints the document; counting is no longer the bottleneck. |
| Android runtime | No device/emulator/adb. Recomposition, frame times, memory, CPU, battery, WorkManager execution, Keystore, Compose UI and instrumentation were not measured or run. |
| Android sync pull | Database guards are now 3 queries total, but `pullChanges` still makes one metadata HTTP request per cached document. No batch metadata endpoint. |
| Backup size | `workspace_stats.backups_bytes` is the sum of recorded version sizes, not a disk walk. Orphaned `backups/` files are omitted, so Settings can under-report actual disk use. |
| Accessibility | Only the Files screen was contrast-scanned and AX-audited. No Narrator/TalkBack, no OS text scaling, no native WebView2 accessibility. Android live-region verbosity is unverified. |
| End-to-end | No phone-in-the-loop scenario was completed. `_e2e_host.py` proves the host half (57/57) but not Android pairing, editing, offline, process death or two-device conflict. |
| Automated Android layers | Room/Repository and WorkManager request shapes now have real JVM tests. No ViewModel/AppController or Compose UI test exists; instrumentation is unavailable. |
| Battery | No battery measurement on either platform. |

## Phase 7 — security, privacy, background (2026-12-01)

Host-side authorization, transfer limits, identity/DB recovery, Android backup
exclusions, unpair cleanup and the WorkManager constraint are implemented and
pass the checks listed in `docs/EXECUTION_LOG.md`. Open limits:

| Area | Limitation |
|---|---|
| Android runtime | No device/emulator/adb. WorkManager scheduling, force-stop, reboot, Doze, Keystore, QR/camera, certificate mismatch and real TLS pairing were not executed. |
| Pairing lockout | The 8-failures/5-minutes lock is global. A LAN attacker can keep legitimate pairing unavailable by sending bad codes. Documented in `SECURITY_AUDIT.md` (S10); no per-source bucket yet. |
| Device tokens | No expiry. A stolen token is valid until the device is revoked. Kept deliberately to preserve offline access; see `DATA_PRIVACY.md`. |
| Data at rest | Host SQLite, Android Room DB and cached/offline documents are plaintext. Host private key is DPAPI-sealed; Android secrets are Keystore-wrapped. No SQLCipher/app-level document encryption. |
| Certificate rotation | Identity is rotated after corruption, not on a schedule, and there is no graceful overlap. Every rotation requires re-pairing all phones. |
| Host DB recovery | A corrupt DB is quarantined and a fresh index is created. Shares, version rows, devices and pairing sessions are lost and must be set up again; documents and `backups/` remain. |
| Large partial-download cleanup | Files larger than 64 MiB use ranged resumable transfer and interrupted partial bytes are visible in Storage, but there is no age-based cleanup. |
| Background sync | WorkManager only (15-minute minimum, UNMETERED). Doze/OEM can defer for hours; force-stop stops everything until the app opens. No push, wake, relay or foreground service. |
| Host lifetime | The Windows app is foreground-only. Closing it, sleeping the PC or rebooting stops the host; there is no tray/service/auto-start. |
| Address changes | Local mDNS can rediscover the already-paired host identity, but editable/manual routes and cross-network reachability remain limited; some DHCP/network changes still require intervention. |
| Pairing abuse | No per-source rate limit on pairing or authenticated routes. A stolen token can read its granted shares as fast as the host serves them. |
| Symlink race | Create validates then creates as separate operations. A local attacker who can already write inside the share could race the final component; documented residual. |
| Watchers | External changes are found by the 60-second scan, not a filesystem watcher. The pre-write hash check prevents overwrite, but detection is delayed. |
| Tests | No dependency CVE audit, penetration test, disk-full/PC-shutdown fault injection, or packaged-window drive this phase. |

See `docs/security/SECURITY_AUDIT.md`, `docs/security/THREAT_MODEL.md`,
`docs/security/DATA_PRIVACY.md`, `docs/engineering/BACKGROUND_EXECUTION.md` and
`docs/engineering/RECOVERY_STRATEGY.md`.

## Phase 6 — visual system (2026-11-30)

Implemented and checked: a canonical Windows token/component layer, a matching
Android token layer and shared controls, portalled dialogs and context menus,
bottom-sheet dialogs, narrow-width wrapping and a reviewed copy pass on every
Windows surface. `tsc`, 24 Vitest tests, the production build, 119 Android unit
tests and a debug APK pass. Limits:

| Area | Limitation |
|---|---|
| Android rendering | The whole Android surface was compiled, unit-tested and token-audited from source, but not rendered. There is no emulator, device or `adb` on this machine. Touch targets, ripples, sheet springs, system-bar insets, haptics and dark-mode contrast are design-review judgements, not observations. |
| Windows native window | Visual review used the browser review build with dev-only fixtures; the rebuilt Tauri window and MSI were not opened or rebuilt in this phase. Focus trapping, Escape and row focus restoration are exercised in the browser build. |
| Windows minimum width | The Tauri minimum is 720px; layout was measured at 1024px and at a 468px browser viewport plus 375px, not in a 720px native window. |
| Screens not re-captured | Pairing QR, first run, Settings, delete/move dialogs and dark-mode Files were reviewed by code/metrics but have no Phase 6 screenshot. The capture pipeline lags one navigation at this window size. |
| Scaling and assistive tech | 200% text, Windows Narrator and Android TalkBack were not exercised. Contrast was set from token values, not measured in the rendered UI. |
| Performance | The token layer adds no runtime dependency, but animation performance on a low-end Android device was not profiled. |

## Phase 5 — Windows workspace (2026-11-30)

Implemented and host-tested: rename, move and delete inside an approved share
with containment and View/edit checks; file ids, revisions and version history
survive a path change; delete records a restorable version before removing a
file; multi-selection with a context menu and keyboard shortcuts; type filters
and a directory refresh; device identity, connection state, last contact and
authorized shares; an explicit revocation dialog; Activity names the document,
the device and the result, including completed writes.

Limits:

| Area | Limitation |
|---|---|
| Window execution | The rebuilt Tauri window was not rendered or captured. Selection, context-menu rename, filtering and delete confirmation are exercised in jsdom; the device page, real focus order, layout at narrow widths, high-DPI rendering and visual polish were not observed. |
| Delete | Not the Windows Recycle Bin or an off-device backup. File recovery uses in-app version history; folder recovery uses same-drive whole-tree recovery. Occupied restore locations are refused rather than merged. |
| An empty file | A 0-byte file has little byte-level evidence to preview, though deliberate deletes still keep a recovery copy when the host can write one. |
| Single-file shares | A share that exposes one file cannot be renamed, moved or deleted from Files; remove the share instead. |
| Missing operations | No drag-and-drop, no bulk rename, no create-file folder action on Windows (creation is a phone capability), no file-operation history view. |
| Device connection state | Inferred from the last request the host recorded, not a live socket. A phone idle on a document can read as “not seen recently” until its next request. |
| Activity history | The completed list is capped at 20 and cannot be filtered or exported. A refused write is retried from the phone, not from Activity. |
| High-DPI, 200 % text, Narrator | Not measured. Layout uses the existing responsive rules; OS scaling was not exercised. |
| Concurrent editing from the Windows window | Not driven through the UI this pass. The host conflict path is covered by `_e2e_host.py` (stale revision, kept copy). |

## Phase 4 — editor workspace (2026-11-30)

Implemented and unit-backed: find/replace with match case and counts, undo/redo,
select all, word/character counts and line:column; Markdown Write/Preview with
H1, list, link, code block and selection formatting; JSON validation with line
and column, Format and highlighting; a debounced autosave with a monotonic draft
version and a serialised journal/outbox write; target, caret and selection
restored after process recreation; distinct save states through to
"Saved to Windows"; read-only reasons per format; IME padding, caret scrolling
and keyboard shortcuts; selective haptics.

Still limited:

| Area | Limitation |
|---|---|
| Device execution | Nothing in this list was run on a phone. There is no device, emulator or `adb`, so IME composition, caret scrolling, rotation, process death, force-stop inside the 500 ms debounce window, external keyboards, haptics and large-document frame cost are unobserved. |
| Kill inside the debounce | Text reaches the journal 500 ms after typing stops, or immediately on stop/close. A process kill inside that window can lose the last edit; a force-stop bypasses `ON_STOP`. |
| Markdown fidelity | Preview covers headings, emphasis, lists, links and code, not tables, footnotes or embedded HTML. |
| JSON strictness | The parser is strict JSON: comments and trailing commas are reported as errors, though typing them is never blocked and the text is never discarded. |
| Find scope | Find is literal text with optional case matching; there is no regular expression or whole-word mode. |
| Undo scope | Undo history is per open editor session and in memory; it does not survive leaving the document, and it is reduced to 6 steps above 200,000 characters. |
| Very large documents | Above 1,500,000 bytes the editor opens read-only; no windowing or chunked editing. |

## Phase 2 — synchronization integrity (2026-11-28)

Fixed and covered by tests: terminal ledger on I/O failure, `base_hash` proof,
flushed directory entry, pre-swap re-hash, external modification preserved as a
conflict with a refreshed revision, query `error`/`detail`, scan hashing outside
the database lock, 60-second reconciliation, bounded Android retry with backoff,
process-wide sync gate, real pause, orphan journal recovery.

Still limited:

| Area | Limitation |
|---|---|
| Concurrency outside the app | No OS-level lock. A program writing the same file during the final milliseconds before the swap can still be overwritten; the host re-hashes immediately before the replace and reports `PERMISSION_DENIED` when Windows refuses a locked replace. |
| External changes | Detected by a 60-second poll, not a filesystem watcher. A change can be invisible for up to a minute; a large tree is stat-heavy each pass. |
| Legacy operations | Ops recorded before `base_hash` existed keep the weaker recovery proof. |
| Very large files | Ranged transfer avoids whole-file memory, but first-time integrity proof adds one streaming hash pass on the PC and transfer times on slow networks are unmeasured. |
| Android runtime | Still no device/emulator. The new pause switch, state labels and retry behaviour are compiled and unit-tested, never rendered. |
| Retry exhaustion | After 8 automatic attempts the op stops and shows "Needs attention"; the bytes are kept, but nothing progresses until the user taps Retry. |

## Creation (2026-11-28)

Works: create a file with any name/extension or a folder in the open PC folder,
from Android, online or offline; queued durably; idempotent on the PC; name
collisions refused; View-only/paused/traversal refused; pending items shown
separately with Retry/Discard.

Limits:

| Area | Limitation |
|---|---|
| Binary content | Initial content is UTF-8 text. `.pdf`, `.docx` and other binary formats are created as empty files with the chosen extension; there is no binary payload queue or PDF synthesis. |
| Folder depth | The parent folder must exist when the op runs. Create `A`, open it, then create `B`; `A/B` in one action is not offered. |
| Rename / move / delete | Not built. Creating is the first organise primitive; the rest still need path-based ops with a stale-path guard. |
| Editing before sync | Starting text is captured in the sheet; the editor opens only after the PC confirms the file. |
| Remote | No relay, discovery or NAT traversal. It works wherever the PC is reachable — a VPN/tailnet or a secured port forward — with the paired certificate still pinning identity. |
| Windows visibility | New phone-created files appear in the PC app after its next scan/reconciliation (≤ 60 s), not instantly in an open Windows folder view. |
| Device rendering | The sheet and pending rows were never displayed on a device; only compiled and unit-tested. |

## Not verified in this environment

| Area | State | Why it matters |
|---|---|---|
| Android runtime (all screens) | **Unverified** | No phone, emulator or `adb` on this machine. The adaptive rail, two-pane Browse, search/filter/sort, the rewritten editor and the signed APK are compiled and unit-tested, never rendered. |
| Android font scaling, TalkBack, large screens | **Unverified** | Same missing hardware; the responsive rules are designed for it but not exercised. |
| Android external viewing of PDF/image/Office files | **Unverified** | Non-text files are downloaded, verified and handed to a system viewer through `FileProvider` with a specific MIME type. No device exists to confirm a viewer is offered and opens the copy. |
| Android Markdown preview, new file glyphs, splash | **Unverified on device** | The parser and inline spans have unit tests (61 total pass) and the release APK builds, but no Android renderer exists here to inspect the preview or splash. |
| Android unsaved text after a process kill | **Limited** | Typing is now journalled automatically after ~0.9 s of quiet and flushed when the app stops or the editor closes, so rotation/backgrounding no longer needs an explicit save. A kill inside that debounce window can still lose the last words. |
| Windows new pickers and approved-content flows in the packaged app | **Unverified in the built window** | Multi-file/multi-folder dialogs with filters, individual-file versus folder grants, overlap warnings, pause and per-device grants are covered by host tests and the UI typechecks. The native dialogs were not driven inside a built window during this pass. |
| Lost-ACK / unknown outcome on a live pair | **Partially verified** | Host paths are covered by `cargo test` (crash boundaries, lost-ack query, duplicate op, undecidable recovery). The phone-side classification and messages have 12 unit tests. No device exists to run the real edit → sync → verify journey (AT-006). |
| Sync details surface (Android Settings) | **Unverified on device** | Compiles and is unit-backed by `SyncEngine.issues()`, but has not been rendered. |
| Windows high contrast and enlarged text | **Unverified** | Light and dark are now both captured from the built app via the Appearance control; high-contrast mode and 200 % text were not exercised. |
| Windows Narrator and full keyboard traversal audit | **Unverified** | Named controls and focus rings are implemented and visible in captures; announcements are not tested. |
| Motion smoothness on device | **Partial** | Timings exist in CSS/Compose and reduced-motion is honoured; no recording or frame profile was made. |

| Windows "Open in default app" / "Show in folder" | **Unverified** | The new `open_external` / `reveal_document` commands compile and the app launches, but neither button was clicked in the built window, so no Explorer window was opened by a test. |
| Windows Ctrl+F / Escape / Backspace in Files | **Unverified** | The handlers are wired to the window and typecheck; no key was pressed in a built window. |
| Windows counts after a share was removed | **Partially verified** | `workspace_stats` now joins existing shares, so the header no longer counts orphaned rows. The sample profile still holds the old rows (their version backups are kept on disk on purpose); they are simply not counted. |

## Implemented but not captured

- The multi-root chip strip on Windows is captured at 1320 px and 760 px with two
  short-named roots. Very long root names rely on ellipsis inside the chip.
- Android two-pane Browse (≥1000 dp) is implemented with a 348 dp inspector; no
  screenshot exists because there is no Android renderer here.
- The Phase 4 Android editor keeps the document name, location, editability and
  save state in its header; find/replace, undo/redo, the Markdown
  Write/Preview switch, JSON validation and the save-state ladder are compiled
  and unit tested (119 Android tests), never observed on a device. See
  `docs/design/EDITOR_WORKSPACE.md`.
- The Windows editor stays a text editor for TXT/MD/JSON; there is no Markdown
  preview pane on the desktop side.

## Not built

| Feature | Status |
|---|---|
| mDNS / NSD discovery on Windows and Android | Not implemented. Reconnection uses the stored host address; a changed PC address still needs a new pairing/manual address. |
| Windows tray / background-only host mode | Not implemented. Closing the window ends the host. |
| Cloud sync, accounts, telemetry | Deliberately absent. |

## Distribution

- `release/DocWorkspace-Setup.msi` and `release/portable/DocWorkspace.exe` are
  **unsigned**. Windows SmartScreen will warn on first run.
- `release/DocWorkspace.apk` is signed with the local DocWorkspace keystore
  (`CN=DocWorkspace`, verified with `apksigner verify --print-certs`) and is
  installable, but it is not a Play-Store release build or a reproducible
  CI-signed artifact.
- `release/portable/DocWorkspace.exe.old` is the previous portable build kept
  beside the new one because that older instance was still running while the
  artifact was replaced. Delete it after that window is closed.

## Known limitations by design

- Version history is bounded (20 revisions per document); older content is
  removed with the policy shown in Settings, never pending work or drafts.
- The Windows document workspace edits TXT, Markdown and JSON as text. DOCX, PDF
  and binaries are download/replace only; the UI does not claim structural
  merging.
- An individually shared file grants exactly that file. Its folder and sibling
  files are never listed, even when the folder itself is approved elsewhere.
- Restoring a version always creates a new revision; it never moves history
  backwards or deletes the current copy.

## Pairing (2026-11-28)

"Pair with your PC" used to fail on every attempt with *The PC's identity could
not be verified*. The cause was not the pairing code: the phone rejected the
PC's self-signed certificate during the TLS handshake, before any request was
sent. Two things produced it — hostname verification running after the
certificate pin (the PC's certificate never matches a changed DHCP address), and
both apps offering TLS 1.3 only, which Android below version 10 cannot speak.
Both are fixed; the host was verified over real TLS, while the phone side is
compiled and packaged but has not been run on a device here.

What remains true:

- A PC whose certificate was regenerated (reinstall, reset, or a second copy of
  the app with its own data directory) still needs a new pairing; the phone now
  says exactly that instead of implying a network fault.
- Typing a fingerprint by hand is still possible and still required in that
  path, but grouped, spaced or dashed pastes are accepted now.

## Phase 0 of the reinvention — 2026-12-08 (current)

Verified on the packaged Windows binary and a Redmi 9C; see
`docs/release/INTEGRATION_VERIFICATION_REPORT.md` and `docs/architecture/CURRENT_STATE.md`.

### Fixed this pass
- **Create in a single-file share** offered a button the host must refuse (`NOT_A_FOLDER`). The phone
  now disables Create there and explains that a folder share is needed. Reproduced on device first:
  outbox `create_file … FAILED "this share is a single file"`.
- **One hard-coded LAN address.** Address is now editable without re-pairing; identity stays the host id
  plus pinned certificate. Parsing tested (6 tests).

### Open — S1 (blocks the stated product goal)
- **No remote reach.** No relay, no NAT traversal; a mesh VPN now works manually, but the app neither
  sets it up nor explains the route it is using.
- **No rename / move / delete from the phone.** The host has all three; the protocol exposes none.
- **Version history invisible on the phone**, though the host keeps 20 revisions with verified restore.
- **Snapshots are plaintext** on the same disk as the originals, and there is no off-device backup.

### Open — S2
- Search is a filter of the loaded folder only.
- No upload from the phone; download lands in the app cache, not a chosen folder.
- No pagination: a large folder is one response.
- `Connected` reflects the last health check, not a live channel, and does not say *how* it is connected.
- No per-device rate limiting on `/v1/ops`; only pairing attempts are limited.
- No phone-side audit trail of what was changed and by which device.
- Font scaling at 200 % unverified; `contentDescription` present in 4 of 18 UI files.

### Open — S3
- Terminology drift (share/root/workspace/resource).
- The 62 px row reflow and 17 px icon shift on Files remain.
- One vitest run failed twice, then passed five times; cause unknown.

### Environment limits on this evidence
- No emulator/system image; Android claims rest on one physical device.
- No code signing; `bundle.targets=msi` exists but no installer was built or upgrade-tested.
- Rust suite still cannot run as one command (shared process-wide DB).
