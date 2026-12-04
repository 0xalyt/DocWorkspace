# DocWorkspace 1.0.0 — Final Test Results

**Test window:** 1–2 December 2026  
**Build:** DocWorkspace 1.0.0  
**Host:** Windows 11, build 10.0.26200, release binary  
**Phone:** Xiaomi M2006C3MII, Android 11 (API 30), 720×1600, 320 dpi  
**Transport for the phone test:** USB `adb reverse` (not Wi-Fi)  
**Overall result:** core local workflow **verified on a real phone and real host**;
release remains **NO-GO** because P1 distribution/security and several device
scenarios are still unverified.

---

## 1. Bottom line

The real Android release APK was installed on a physical phone and paired to the
real Windows host with the manual address/code/fingerprint path. The host
certificate was pinned, the shared folder loaded, `notes.txt` opened, an edit was
saved locally, “Send to Windows” changed the actual file on disk, an offline edit
stayed on the phone until the host link was restored, and a simultaneous edit
created a conflict copy and a working “Keep both” resolution. The same-version
APK was then reinstalled (data preserved) and uninstalled.

The host passed **57/57** wire-contract checks. Automated suites passed:
**25/25** Windows UI tests, **11** Rust tests (1 ignored performance probe) and
**123** Android JVM tests. The APK and AAB are signed with the same local
release certificate; the Windows MSI and portable EXE are unsigned.

This is enough to prove the core product works. It is not enough for a commercial
release: the Android AAB targets API 34 (Play requires API 36), Windows has no
publisher signature, the signing key is inside the project, and QR/camera,
real Wi-Fi, Doze/background sync and process-death-during-typing were not run.

---

## 2. Environment

| Item | Value |
|---|---|
| Windows host | Windows 11, 10.0.26200 |
| Host binary | `release/portable/DocWorkspace.exe`, 1.0.0 |
| Host data | Isolated temporary directory for the E2E and device fixtures |
| Phone | Xiaomi M2006C3MII |
| Android | 11, API 30 |
| Display | 720×1600, 320 dpi |
| App | `com.docworkspace.app`, versionName 1.0.0, versionCode 1 |
| Transport | `adb reverse tcp:47821 tcp:47821` over USB |
| Device serial | Omitted from this report |

The phone was connected over USB. It reached the host at
`https://127.0.0.1:47821` through the reverse tunnel; the host certificate
fingerprint was entered manually and matched the host identity. This validates the application/TLS/pairing path,
but not Wi-Fi, router, firewall, AP isolation or DHCP behavior.

---

## 3. Commands and automated results

### Windows

```text
cd apps/windows
npm run typecheck                         # exit 0
npx vitest run                            # 25 passed, 0 failed
cd src-tauri
cargo fmt --check                         # exit 0
cargo test --lib                          # 11 passed, 0 failed, 1 ignored
cd ..
npx tauri build                           # exit 0
```

Build output:

```text
dist/index.html                       0.58 kB
dist/assets/index-9HO6OaDh.js       254.25 kB │ gzip: 80.02 kB
dist/assets/Browse-Cfw_v6Pr.js       34.23 kB │ gzip: 9.74 kB
...
DocWorkspace_1.0.0_x64_en-US.msi     7.67 MiB
```

The release build emitted two warnings that are not release blockers:

- the Tauri identifier `com.docworkspace.app` ends in `.app` and may conflict
  with macOS bundle naming;
- an unused `roots_body` function in `server.rs`.

**Test flake disclosure:** in the first parallel batch (Windows tests plus the
Android Gradle build), the 4-second `browse.test.tsx` context-menu wait timed out.
The test passed alone (3/3) and the complete suite passed alone (25/25) with the
same tree. This is recorded as a timing flake under CPU saturation, not as a
passing result from the first run.

### Host wire contract

```text
python _e2e_host.py
57/57 checks passed
```

The harness starts the shipping release binary with a fresh temporary data
directory and talks HTTPS over loopback. It checks health/TLS 1.2+1.3, pairing,
single-use codes, auth, roots, traversal, tree, read hashes, write, replay,
conflicts, create, lost acknowledgement, revocation and restart.

### Android

```text
cd apps/android
./gradlew.bat :app:testDebugUnitTest :app:assembleRelease :app:bundleRelease
BUILD SUCCESSFUL in 3m 43s
```

JVM test XML totals: **123 tests, 0 failures, 0 errors** across 16 suites.

Build outputs:

```text
app-release.apk   8.1 MiB
app-release.aab   7.8 MiB
```

### Artifact checks

| Artifact | Result |
|---|---|
| MSI ProductVersion | 1.0.0 |
| MSI install scope | `ALLUSERS=1` (per-machine) |
| MSI default directory | `INSTALLDIR` under `Program Files\DocWorkspace` |
| MSI Authenticode | **NotSigned** |
| Portable Authenticode | **NotSigned** |
| Portable FileVersion/ProductVersion | 1.0.0 / 1.0.0 |
| APK `aapt dump badging` | `com.docworkspace.app`, versionCode 1, versionName 1.0.0, minSdk 26, targetSdk 34 |
| APK signature | `CN=DocWorkspace`; SHA-256 `f69bca0bfc188f9d6d2843bac6df2b9b97333e87a7a15599b606adc771ab1ef8` |
| AAB signature | `jarsigner -verify`: jar verified; self-signed warning expected |
| AAB target | 34 |
| SHA-256 | `release/SHA256SUMS.txt` |

The AAB is signed but **not Play-submittable**: Google Play requires API 36 for
new apps and updates as of 31 August 2026. The APK can be sideloaded on Android
8.0+.

### Windows packaged launch

The 1.0.0 portable binary was started against an isolated data directory. It
opened a real window with title `DocWorkspace`, listened on port 47821, and
answered health:

```json
{"app":"DocWorkspace","ok":true,"port":47821,"proto_version":"1.0.0"}
```

The process was stopped by its recorded PID. The MSI was not installed; an
administrative extraction attempt did not complete within its timeout and is not
counted as an install test.

---

## 4. Phone-in-the-loop scenario matrix

This is the Phase 9 replacement for the Phase 8 “0 of 21” matrix.

| # | Scenario | Result | Evidence / remaining gap |
|---|---|---|---|
| 1 | Fresh installation | **Partial** | APK clean-installed on Android 11; Windows portable launched. MSI install not run. |
| 2 | First launch | **Partial** | Android welcome and Windows packaged window/health. Windows MSI first-run picker not driven. |
| 3 | Pairing | **Partial** | Manual address/code/fingerprint pairing succeeded; certificate pin shown. QR/camera and real Wi-Fi not run. |
| 4 | Authorized folder access | **Pass** | Files showed 1 shared folder / 3 documents. |
| 5 | Browse documents | **Pass** | Folder and document rows rendered at 720×1600; search also passed. |
| 6 | Open TXT | **Pass** | `notes.txt` opened with the real host content. |
| 7 | Edit TXT on Android | **Pass** | Edit entered; status “Saved on this phone.” |
| 8 | Verify Windows file modification | **Pass** | Host `notes.txt` contained the Android edit; status “Saved to Windows.” |
| 9 | Edit Markdown | **Not run** | Markdown source/parser exists; no Markdown document was opened on the phone. |
| 10 | Validate JSON | **Not run** | JSON editor/formatting exists in source; no runtime pass. |
| 11 | Work offline | **Pass** | Host link removed; edit stayed local; host file unchanged; status “Waiting for Windows.” |
| 12 | Reconnect | **Pass** | Link restored and Send to Windows applied the queued edit; disk content matched. |
| 13 | Terminate Android during pending changes | **Not run** | Force-stop was done after a save, not inside the 500 ms autosave window. |
| 14 | Restart Windows during an operation | **Not run** | Host restart was exercised by host E2E, not mid-phone-write. |
| 15 | Modify same document on both devices | **Pass** | External host edit + phone edit produced a conflict and a separate conflict file. |
| 16 | Resolve conflicts | **Pass** | Review showed both revisions; “Keep both” produced “Decision saved.” |
| 17 | Rename/delete documents | **Not run** | Windows operations exist; not driven end-to-end from the phone/UI. |
| 18 | Revoke a device | **Partial** | Host E2E verifies `DEVICE_REVOKED` before/after restart; Android revocation UI not driven. |
| 19 | Handle storage exhaustion | **Not run** | JVM storage policy tests only. |
| 20 | Change networks | **Not run** | USB reverse, not Wi-Fi/AP/DHCP change. |
| 21 | Reopen after extended inactivity | **Not run** | Force-stop/relaunch verified; no Doze/extended-idle/background gap. |

**Completed phone-in-the-loop scenarios: 9 of 21.**  
**Partial: 4 of 21.**  
**Not run: 8 of 21.**

---

## 5. Additional device checks

| Check | Result | Evidence |
|---|---|---|
| Search | **Pass** | Typing `field` reduced Files to `Field notes.md` |
| Same-version reinstall | **Pass** | `adb install -r` succeeded; pairing/conflict state remained |
| Force-stop/relaunch | **Pass** | Home restored with connection and conflict state |
| Uninstall | **Pass** | `adb uninstall com.docworkspace.app` removed the package |
| Cold start 1 | **1,042 ms** | `am start -W` after force-stop |
| Cold start 2 | **844 ms** | `am start -W` after force-stop |
| Total PSS | **45,128 KB** | `dumpsys meminfo` |
| Total RSS | **147,235 KB** | `dumpsys meminfo`; shared pages included |
| Android permissions | **Reviewed** | INTERNET, ACCESS_NETWORK_STATE, CAMERA (optional), plus WorkManager WAKE_LOCK/RECEIVE_BOOT_COMPLETED/FOREGROUND_SERVICE |
| Camera rationale/permission | **Not run** | No scanner interaction |
| TalkBack/font scaling | **Not run** | No accessibility pass |

### What the device actually showed

**Welcome — product purpose and no-cloud promise**

![Android welcome](evidence/android-welcome.png)

**Paired — real host identity and verified key**

![Android paired](evidence/android-paired.png)

**Files — shared folder and documents**

![Android files](evidence/android-files.png)

**Editor — real `notes.txt` content**

![Android editor](evidence/android-editor.png)

**After Send to Windows — host confirmed the write**

![Android synced](evidence/android-synced.png)

**Conflict — both versions preserved and reviewable**

![Android conflict](evidence/android-conflict.png)

---

## 6. Data-integrity evidence

### Normal write

The phone opened `notes.txt` with the host content. After the edit, the host file
changed from:

```text
Meeting notes

- first line
- second line
```

to content containing:

```text
edited from Android
```

The app changed to **Saved to Windows** only after the host responded; the status
is not optimistic.

### Offline retention

With the reverse link removed:

- the app kept the document open;
- the edit showed **Saved on this phone** / **Waiting for Windows**;
- the host file content remained unchanged;
- after the link was restored and Send was pressed, the host file changed and the
  app showed **Saved to Windows**.

### Conflict preservation

The host file was modified externally after the phone's last revision. The next
phone send produced:

- a conflict record and a visible Review entry;
- the host's own current content retained in `notes.txt`;
- the phone's version stored as
  `notes (conflict from M2006C3MII 2026-12-02 121133).txt`;
- UI text explaining both revisions and three choices;
- a successful **Keep both** resolution with “Decision saved.”

No silent overwrite or merged content was observed.

### Residual risk

The Android editor journals after a ~500 ms quiet period and flushes on stop.
A force-stop inside that window can still lose the last words. This was not
injected in this pass, so it is recorded as an open P1 risk, not a passed test.

---

## 7. Security and release evidence

| Check | Result |
|---|---|
| TLS 1.2 and 1.3, same certificate/identity | Pass (host E2E) |
| Pinned fingerprint matches served certificate | Pass (host E2E; manual pairing) |
| Roots/content require auth | Pass (401/403) |
| Traversal outside approved root | Pass (refused) |
| Stale write preserves host and phone bytes | Pass (conflict copy) |
| Revocation survives host restart | Pass (401 `DEVICE_REVOKED`) |
| Android backup/transfer excluded | Pass (manifest + rules) |
| Cleartext traffic disabled | Pass (manifest) |
| Windows publisher signature | **Fail — NotSigned** |
| Android key outside project tree | **Fail — key + password file in tree** |
| Android API 36 | **Fail — target 34** |
| CSP configured | **Fail — null** |
| CVE/penetration test | **Not run** |

The Android signing certificate is self-signed, which is normal for an Android
release key; the AAB `jarsigner` warning is expected. It is not a substitute for
Play App Signing or a protected key store.

---

## 8. Performance

| Measurement | Result | Caveat |
|---|---:|---|
| Android cold start | 1,042 ms / 844 ms | One low-end device, two runs |
| Android PSS | 45,128 KB | Home after test journey |
| Android RSS | 147,235 KB | Shared pages included |
| Windows renderer JS | 254.25 kB / 80.02 kB gzip | Production build |
| First Files chunk | 34.23 kB / 378 ms | Phase 8 fixture, not native |
| Host E2E | 57/57 | Functional, not a benchmark |

No claim is made for large folders, large documents, Wi-Fi throughput, battery,
frame times or other Android versions.

---

## 9. What was not tested

This list is deliberately explicit; these are not implied passes:

- QR scanning and camera permission allow/deny.
- Real Wi-Fi pairing, router isolation, firewall, DHCP change, VPN/tailnet.
- Android Doze, reboot, battery saver, OEM background restrictions and actual
  WorkManager execution.
- Force-stop or process death during an unsaved edit.
- Storage exhaustion/full disk, journal reservation failure and eviction under
  pressure.
- Windows MSI install, Start-menu launch, upgrade, repair and uninstall.
- Windows 0.1.0 → 1.0.0 database migration with real data.
- Windows Narrator, high contrast and 200% scaling.
- Android TalkBack, font scaling, tablet/foldable layouts.
- Multi-device concurrent editing beyond one conflict.
- Network latency/packet loss and large-file transfer.
- Dependency CVE scanning, fuzzing or penetration testing.
- Store listing, privacy policy URL, data-safety form and Play review.

---

## 10. Verdict

**Core workflow: passed on real hardware.** The app is understandable, opens
quickly, pairs with a real host, browses, edits, saves, syncs, waits offline,
reconnects and preserves conflicts.

**Commercial release: NO-GO.** The missing P1 gates are release engineering and
verification, not a reproduced critical data-loss failure. Sign the Windows
artifacts, move the Android signing key out of the tree, retarget API 36, and
complete the QR/Wi-Fi/background/install matrix before selling this build.

See `LAUNCH_READINESS_REPORT.md` for the decision and conditions;
`KNOWN_LIMITATIONS.md` for the open register; `RELEASE_CHECKLIST.md` for the
gates and sign-off.
