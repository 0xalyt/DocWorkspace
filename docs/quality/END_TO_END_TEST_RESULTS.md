# DocWorkspace — Phase 8 end-to-end test results

Date: 2026-12-01.

## Bottom line

The real Windows release binary passed **57/57 host-side checks** over TLS
against a fresh temp data directory, including first-launch schema creation,
pairing, browsing, hash-verified download, push-to-disk, replay, conflicts,
restart and revocation.

**No complete phone-in-the-loop scenario was executed.** There is no Android
device, emulator or `adb` on this computer. The Android application compiles and
its 123 JVM tests pass, but pairing, QR scanning, editing on Android, background
sync, process death and TalkBack were not run. Any scenario below marked
“host half” is not a completed two-device test.

## Commands

```text
python _e2e_host.py
# 57/57 checks passed

cargo test --lib
# 11 passed, 0 failed, 1 ignored (performance probe)

cargo build --release
# exit 0

cd apps/windows
npx tsc --noEmit                         # exit 0
npx vitest run                           # 25 passed
npm run build                            # exit 0

cd apps/android
.\gradlew.bat :app:testDebugUnitTest     # 123 passed
.\gradlew.bat :app:assembleDebug         # see REGRESSION_RESULTS.md
```

The host harness starts the shipping `app.exe` with
`DOCWORKSPACE_DATA_DIR=%TEMP%\dw-e2e-data`, talks HTTPS on a loopback port,
pins the served certificate, pairs a `Pixel 8 - E2E` device and exercises the
wire contract. It removes the data and document directories at the start of each
run.

## Scenario results

| # | Scenario | Result | Evidence / gap |
|---|---|---|---|
| 1 | Fresh installation | **Host half** | Empty temp data; first launch created the schema and listened; harness then seeded a share and pairing code. No Android APK install. |
| 2 | First launch | **Host half** | First process start/create-schema check passed; second start served health. Android first-run screen not rendered. |
| 3 | Pairing | **Host half** | Valid code paired; code single-use; wrong code `PAIRING_CODE_INVALID`; TLS 1.2/1.3 same certificate; pinned fingerprint matches. No camera/QR or Android pairing UI. |
| 4 | Authorized folder access | **Host half** | `/v1/roots` lists the share; traversal outside root is `403 PATH_NOT_ALLOWED`; single-file share appears without restart. Android permission UI not run. |
| 5 | Browse documents | **Host half + renderer** | Tree lists folders, empty folder, nested folder, unicode name; Files screen rendered in headless production fixture. Native window and Android Browse not run. |
| 6 | Open TXT | **Host half** | Meta and content agree on size/SHA-256; body equals the real file; stale revision is `409`. Android open path not run. |
| 7 | Edit TXT on Android | **NOT RUN** | No device/emulator/adb. |
| 8 | Verify actual Windows file modification | **Host half** | Push applied, host assigned rev 2, and `notes.txt` on disk contained “verified on host”. The write came from the harness, not from Android. |
| 9 | Edit Markdown | **NOT RUN end-to-end** | Renderer can open `Kickoff.md` and accept input; no save was sent. Markdown preview/format is unit-tested only. |
| 10 | Validate JSON | **Unit only** | `EditorToolsTest` covers JSON formatting and span handling. No editor E2E. |
| 11 | Work offline | **NOT RUN** | Offline policy and outbox logic are JVM-tested; no airplane-mode or process-level execution. |
| 12 | Reconnect | **NOT RUN** | No live socket or network transition on a device. |
| 13 | Terminate Android during pending changes | **NOT RUN** | No device or process-kill capability. |
| 14 | Restart Windows during an operation | **Partial** | Host cleanly restarted between operations and kept device/pairing state; revocation survived restart. Not a mid-write kill. |
| 15 | Modify the same document on both devices | **Host half** | A stale base revision produced `CONFLICT` with current rev/hash unchanged and a separate conflict copy. One client only. |
| 16 | Resolve conflicts | **Host half** | Conflict row and conflict copy created; `keepMine`/`keepHost` on Android not executed. |
| 17 | Rename and delete documents | **NOT RUN end-to-end** | Rename dialog and selection are jsdom-tested; actual host rename/delete and Android rename were not driven. |
| 18 | Revoke a device | **Host half** | Device revoked, host restarted, roots and content both `401 DEVICE_REVOKED`; health still reachable. Android revocation flow not run. |
| 19 | Handle storage exhaustion | **NOT RUN** | `StoragePolicy` unit tests cover thresholds; no full disk, no Android storage fault. |
| 20 | Change networks | **NOT RUN** | No device, no Wi-Fi/AP change, no host address change. |
| 21 | Reopen after extended inactivity | **Host half** | Host restart and pairing persistence verified; no Doze/background gap or Android process restore. |

**Completed phone-in-the-loop scenarios: 0 of 21.** The host half gives real
protocol and filesystem evidence; it does not satisfy the Android or
two-device parts.

## Host checks that passed (57)

Grouped, with representative evidence:

| Group | Checks |
|---|---|
| Health/TLS | health 200 and `proto_version 1.0.0`; TLS 1.3; TLS 1.2 accepted for Android 8–9; same certificate and identity on 1.2; pinned fingerprint matches |
| Auth | roots without token `401 AUTH_REQUIRED`; wrong code `400`; valid code pairs; device id/fingerprint/port returned; code single-use; unknown token `401` |
| Browse | roots object/array; shared root; folders/files; unicode name; empty folder empty array; nested folder resolves; path traversal `403`; file id exposed |
| Read | meta size/rev/hash; download SHA-256 header; size header; hash header; body byte-identical; stale revision `409` |
| Write | push `APPLIED`; rev +1; disk content changed; replay idempotent and not written twice; op query agrees with legacy `result` key |
| Conflict | stale write `CONFLICT`; current host rev/hash kept; host content preserved; conflict listed; phone bytes stored in separate conflict file |
| External change | externally modified file returns `409`, never stale bytes |
| Create | folder created; arbitrary extension created; host file id; replayed create keeps one file; existing name `REJECTED NAME_TAKEN`; op-id recovery after lost response |
| Roots | second root appears without restart |
| Revocation/restart | revoked device `401 DEVICE_REVOKED`; content also `401`; health 200 after restart |

## Automated test coverage relevant to the scenarios

| Layer | What ran | What it proves |
|---|---|---|
| Rust protocol | `host_protocol_end_to_end` + fixture checks | Host handler, envelopes, shared field names |
| Rust DB | corrupt-database quarantine | Recovery does not crash on corruption |
| Rust filesystem | path traversal, editability, folder overlap | Containment and format policy |
| Rust performance | ignored 1,501-file probe | Folder listing and stats paths |
| Windows UI | 25 jsdom tests | Browse selection/rename dialog, filters, navigation, format helpers, theme |
| Android logic | 123 JVM tests | Capabilities, conflict naming, state resolution, editor tools, home summary, protocol fixtures, markdown, navigation, onboarding flow, storage policy, sync outcomes/retries, WorkManager request shape |
| Android Room | `RepositoryStatesTest` | Folder batch query count and state parity, pinned queries |
| Live host | `_e2e_host.py` | Real TLS, real binary, real files, restart and revocation |

WorkManager is covered only at the request-builder level: the Robolectric test
asserts one unique schedule and `UNMETERED` for both periodic and manual work.
It cannot prove that Android actually runs the worker under Doze/OEM limits.

Not covered by any automated test: Android ViewModel/AppController, Compose UI,
instrumentation, real Android networking, device Keystore, QR/camera, process
death, and two-device concurrent editing.

## Logs and artifacts

- Host E2E output: `/tmp/dw-e2e-phase8.log`
- Room test report:
  `apps/android/app/build/test-results/testDebugUnitTest/TEST-com.docworkspace.app.RepositoryStatesTest.xml`
- Vitest: latest `npx vitest run` output; 25/25.
- No Android logcat, UI hierarchy dump or screenshot exists because no device
  was attached.