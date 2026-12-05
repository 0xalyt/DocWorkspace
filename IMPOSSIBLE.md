# IMPOSSIBLE.md

Empirical log of ambitious tasks that could not pass under real verification. Re-run entries as
checks, prompts and environments improve.

---

## [2026-12-05] Verify any Android behaviour on a real device

- **Status:** `OPEN`
- **Diagnosis:** `missing-check`
- **Model / Harness:** Buffy (Freebuff Desktop) on Windows 11, Git Bash, Android SDK 34 platform-tools
- **Goal:** produce runtime evidence — launch time, first frame, a real PQ handshake, battery, the new
  history screen — for the current Android build on the attached Redmi 9C (Android 11, API 30).
- **Prompt used:**
  > Install app-release.aab / app-debug.apk on the attached device, then measure cold start, first-frame
  > time, a live tunnel handshake and the editor round trip.
- **Context:** `apps/android`, HEAD `4521228`, device serial `UCY5I7J7IJM7L7KB`
- **Failing check:**
  `adb install -r app/build/outputs/apk/debug/app-debug.apk` →
  `Failure [INSTALL_FAILED_USER_RESTRICTED]`. The device needs "Install via USB" enabled in Developer
  options *and* a physical confirmation tap that only the person holding the phone can perform. No
  emulator image is installed, and the app's network path assumes the same LAN as the Windows host.
- **Next time, try:** either (a) the owner enables Install via USB and taps approve, then re-run the
  measurement script; or (b) provision an emulator (`sdkmanager "system-images;android-34;google_apis;x86_64"`)
  and accept that the LAN/handshake evidence needs the owner's machine anyway. Until one of those exists,
  every Android claim in this repository stays labelled as source-read, not observed.

---

## [2026-12-05] Prove the packaged Windows window, not the browser fixture

- **Status:** `OPEN`
- **Diagnosis:** `missing-check`
- **Goal:** measure cold/warm launch of the Tauri binary, WebView2 memory, and layout shift inside the
  real shell rather than Chromium.
- **Failing check:** no packaged run was performed in this pass; `scripts/shift_probe.mjs` drives
  Chromium, which shares the WebView2 engine but not the shell, the window chrome, or the Rust sidecar
  timing.
- **Next time, try:** build with `cargo tauri build --debug`, launch it against a fixture folder, and
  attach the CDP probe to the WebView2 remote-debugging port (`WEBVIEW2_ADDITIONAL_BROWSER_ARGUMENTS=--remote-debugging-port=9333`).
