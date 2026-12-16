# DocWorkspace 1.0.0 — Known Limitations

**Date:** 2 December 2026  
**Scope:** Windows host and Android client, release 1.0.0

This is the open-limitations register for the 1.0.0 release candidate. It
separates **known defects** from **unverified behaviour** and from **deliberate
product limits**. A limitation is not automatically a release blocker; the
severity says what it does to a commercial launch.

**P0:** critical data loss, security compromise or fundamental failure.  
**P1:** core functionality, serious usability or release-blocking defect.  
**P2:** important refinement that can be scheduled.  
**P3:** minor cosmetic or maintenance issue.

---

## 1. Release-blocking and serious limitations

| ID | Severity | Area | Limitation | Why it matters | Required disposition |
|---|---|---|---|---|---|
| LIM-01 | **P1** | Windows distribution | `release/DocWorkspace-Setup.msi` and `release/portable/DocWorkspace.exe` are **unsigned**. | SmartScreen/enterprise policy can warn or block; users cannot verify the publisher. | Authenticode-sign both artifacts with a trusted certificate before public distribution. |
| LIM-02 | **P1** | Android distribution | The APK/AAB target **API 34**. Google Play has required API 36 for new apps and updates since 31 August 2026. | The AAB cannot be submitted as built; API 34 apps are available to new users only on devices running Android 14 or lower. | Retarget to API 36, rebuild, test edge-to-edge/behavior changes, and re-sign. Until then, direct APK sideload only. |
| LIM-03 | **P1** | Signing security | `apps/android/keystore.properties` and `apps/android/keystore/docworkspace-release.jks` are inside the project tree; the password file sits beside the key. | A leaked source archive or future commit exposes the ability to sign updates accepted by installed apps. | Move key and passwords to a secret store/CI; restrict access; rotate if exposure is possible. Do not ship the key in a source deliverable. |
| LIM-04 | **P1** | Device verification | QR scanning, camera permission, and real Wi-Fi pairing were not executed. Pairing was verified only with the manual address/code/fingerprint path over USB `adb reverse`. | QR is the advertised easy path; Wi-Fi router/firewall/AP-isolation behavior is unproven. | Test QR and manual pairing on at least two camera-equipped phones and one no-camera/denied-permission phone over real Wi-Fi. |
| LIM-05 | **P1** | Host lifetime | The Windows host is foreground-only. Closing the window stops the server; there is no tray mode, service or auto-start. | A desktop user can close the window and conclude the phone app is broken. Phone access ends silently. | Either implement a tray/service mode or make the host-stopped state and keep-open requirement prominent on both platforms. |
| LIM-07 | **P1** | Background sync | Doze, OEM battery restrictions, reboot and WorkManager execution were not tested. Background sync is a 15-minute minimum, not a guarantee. | Users may believe edits synced when Android deferred the worker. | Run a device matrix with battery restrictions, reboot, force-stop and 15-minute observation; keep the "Waiting" state honest. |
| LIM-08 | **P1** | Windows lifecycle | MSI install, Start-menu launch, upgrade, repair and uninstall were not executed. The portable EXE was launched, but the MSI path is unproven. | Installer defects can block first-run or leave data behind. | Clean Windows 10 and 11 install/upgrade/uninstall tests with screenshots and registry/file checks. |
| LIM-09 | **P1** | Crash diagnostics | Windows and Android now keep bounded local diagnostic events, capture crashes/panics into them, and can export user-reviewed redacted reports. | Support can diagnose recent failures when the user chooses to share reports. | Verify the Windows flow on a real Windows installation and the Android share-sheet flow on a physical phone. |

**Resolved since the original register:** LIM-06's deliberate ~500 ms Android
editor in-memory window has been removed. Journal writes now start immediately
and replace the previous journal atomically. Emulator force-stop tests about
50–80 ms after input completion recovered completed writes exactly; only a
final keystroke killed before its write could start was absent. This does not
claim zero-loss physics, power-loss immunity, or proof on physical devices.

No **P0** issue was reproduced in the tested paths. The conflict copy, offline
retention, atomic host write and revoked-token checks all held. This register
does not claim that no P0 exists outside those paths.

---

## 2. Important refinements (P2)

| ID | Area | Limitation | Impact / workaround |
|---|---|---|---|
| LIM-10 | Updates | No Tauri updater and no Android in-app update/Play track. Android updates require a new APK and a higher `versionCode`; Windows updates require a new MSI. | Users must update manually; stale clients may speak an older protocol. Keep release notes and checksums with each build. |
| LIM-11 | Webview hardening | `apps/windows/src-tauri/tauri.conf.json` sets `"csp": null`. | No content-security policy defense in depth. Set and test a strict CSP before public release. |
| LIM-12 | Data at rest | Host SQLite, Android Room, cached/offline documents, journals and conflict copies are plaintext to the OS. Only the host private key is DPAPI-sealed and the Android token is Keystore-wrapped. | A compromised OS account or rooted device can read documents. Document this clearly; consider SQLCipher/app-level encryption for regulated users. |
| LIM-13 | Tokens | Device tokens do not expire; a stolen token is valid until the device is revoked. | Revocation is immediate, but there is no time-based expiry. Keep the token out of logs and backups; consider rotation/expiry. |
| LIM-14 | Pairing abuse | The pairing lockout is global (8 failures / 5 minutes). An attacker on the LAN can keep pairing unavailable. | Availability issue, not data disclosure. Add per-source buckets or an explicit recovery path. |
| LIM-15 | Request abuse | No authenticated-request rate limit. A stolen token can read granted shares as fast as the host serves them. | Add per-device throttling before untrusted-network deployments. |
| LIM-16 | Partial-download cleanup | Files larger than **64 MiB** use ranged resumable transfer and interrupted partial bytes are visible/deletable in Storage, but there is no age-based cleanup. | Partial files can occupy phone storage until resumed or manually deleted. Consider safe stale-partial cleanup. |
| LIM-17 | Editing ceilings | Windows edits text files ≤ **8 MiB**; Android edits text ≤ **1.5 MB**; version snapshots are capped at **8 MiB** and **20 revisions**. | Large documents open read-only or have no history. Surface the exact reason and a PC-side path. |
| LIM-18 | Discovery | Local mDNS can rediscover the already-paired host identity; Android can save/remove/check routes and records when a private-overlay route completes an authenticated pinned-certificate probe. Real cross-network reachability remains unverified on physical devices, and the product does not configure VPN/NAT traversal itself. | A travelling laptop, non-local network or discovery-blocking network can still break reconnection. Verify Tailscale/WireGuard and port-forwarded routes on physical devices and networks. |
| LIM-19 | External changes | No filesystem watcher; a 60-second scan discovers external edits. | A change can be invisible for up to a minute. The pre-write hash check prevents overwrite and turns it into a conflict. |
| LIM-20 | Windows data on uninstall | The MSI uninstaller was not run; `%APPDATA%\DocWorkspace` should be assumed retained unless explicitly removed. | Users may expect uninstall to erase documents/index/keys. Document backup and manual cleanup, or add an opt-in data removal step. |
| LIM-21 | Privacy/store | No in-app privacy policy page, Play data-safety declaration, store listing or support URL. | Play submission and commercial support are incomplete. Add the policy and listing before store distribution. |
| LIM-22 | Accessibility | TalkBack, Narrator, 200% text, high contrast, switch access and native WebView2 accessibility were not exercised in this pass. Android Compose was not read by a screen reader. | Accessibility claims are source-level, not observed. Run platform accessibility checks before launch. |
| LIM-23 | Performance | No large-folder (2,000 rows), large-document typing, Wi-Fi throughput, battery or frame-time test. Android cold start and PSS were measured only on one low-end device. | Cannot promise performance across devices. Complete a device/performance matrix. |
| LIM-24 | Dependencies | No dependency CVE audit (`cargo audit`, Gradle/npm audit), fuzzing or penetration test. | Unknown supply-chain risk. Add a CI security gate and a pre-release audit. |
| LIM-25 | Windows editor | No Markdown preview on Windows; Android has one. | Cross-platform editing feels asymmetric. Keep the Windows editor as plain text or add preview in a later release. |
| LIM-26 | Android first-run copy | Ready always says "Share a folder on the PC" even when a folder already exists. The welcome preview shows a paired/saved state before pairing without a "preview" label. | Can make a new user think a step is incomplete or already done. Make the folder step state-aware and label the illustration. |
| LIM-27 | Conflict notice | The modal title and body both say "conflict needs your decision". | Minor confusion at the exact moment of a data decision. Use a specific body ("Both versions were kept…"). |
| LIM-28 | Windows package identifier | Tauri identifier `com.docworkspace.app` ends in `.app`; Tauri warns about macOS bundle naming. | Not a Windows runtime failure; may complicate a future macOS target. Choose a non-`.app` identifier before cross-platform expansion. |

---

## 3. Minor issues (P3)

| ID | Area | Issue |
|---|---|---|
| LIM-29 | Text fidelity | **Resolved for new edits:** Android and Windows preserve the document's dominant newline style for newly inserted/pasted/programmatic newlines without rewriting unchanged bytes. Android was runtime-verified on emulator + isolated host; Windows was verified through the browser command payload, with native WebView2 still unverified. Files already mixed before this fix are not automatically rewritten. |
| LIM-30 | Long names | Conflict filenames and very long document names truncate in Android lists; the full name is not always visible without opening/details. |
| LIM-31 | Navigation | The Review tab uses a warning triangle and a badge even when the user has no conflicts; after resolution the tab remains a permanent destination. |
| LIM-32 | Version strings | Product versions are displayed from hardcoded UI strings rather than one runtime source; they are aligned now but can drift again. |
| LIM-33 | Localization | English-only copy; no RTL, locale formatting or translated store listing. |
| LIM-34 | Branding metadata | The MSI Manufacturer is `docworkspace` (lowercase) and Windows publisher identity is absent until code signing. |
| LIM-35 | Windows window | No native screenshot or click-through of the rebuilt 1.0.0 window was captured in this pass; the packaged window launch and health check passed. |
| LIM-36 | Android device | Tested on one Xiaomi Android 11 device at 720×1600; no tablet, foldable, Android 12–16, Samsung/OEM or low-storage device. |

---

## 4. Deliberate product limits

These are not defects, but they must be communicated:

- **Local network only.** There is no cloud relay, NAT traversal or account.
  A VPN/tailnet can make the PC reachable, but the product does not configure it.
- **PC is the source of truth.** The phone is a companion with cached/offline
  copies; losing the phone does not lose the PC originals.
- **No automatic merge.** Conflicts keep both versions and require a human
  decision. This is safer than a silent merge, but it is extra work.
- **No structural binary editing.** PDF/DOCX/Office files are opened externally;
  creating one from Android produces an empty text-based placeholder with that
  extension.
- **No cloud backup.** Version history is local; Windows profile loss can lose
  the index, keys and history. Documents in approved folders remain on disk.
- **Host must be running.** There is no background service or wake-on-LAN.
- **Version history is bounded.** Twenty revisions and 8 MiB snapshots; older
  content is pruned by policy, not silently kept forever.
- **No telemetry.** This is a privacy feature and a support limitation: the team
  receives no crash or usage data automatically.

---

## 5. Verification status by area

| Area | Status |
|---|---|
| Windows host protocol, TLS, auth, traversal, idempotency, conflict, revocation | **Verified** by 57/57 host E2E and Rust tests |
| Windows packaged launch and health | **Verified** (portable EXE) |
| Windows MSI install/uninstall/upgrade | **Not run** |
| Windows native UI click-through, Narrator, scaling | **Not run** |
| Android clean install and first run | **Verified** on Xiaomi Android 11 |
| Android manual pairing + certificate pin | **Verified** over USB reverse |
| Android QR/camera and real Wi-Fi | **Not run** |
| Android Files/search/open/edit/local save | **Verified** |
| Android → Windows write and disk verification | **Verified** |
| Android offline edit and reconnect | **Verified** by removing/restoring the host link |
| Android conflict creation/resolution | **Verified** (“Keep both”) |
| Android reinstall/uninstall | **Verified** same-version reinstall and uninstall |
| Android process death during pending edit | **Verified on emulator** for force-stop shortly after typing; physical-device and power-loss cases remain **not run** |
| Android Doze/reboot/background WorkManager | **Not run** |
| Android storage exhaustion | **Not run** |
| Android TalkBack, font scaling, tablet | **Not run** |
| Windows 0.1.0 → 1.0.0 database upgrade | **Not run** |
| Dependency CVE/penetration test | **Not run** |

The detailed commands and evidence are in `FINAL_TEST_RESULTS.md`. The release
gates and sign-off are in `RELEASE_CHECKLIST.md`; the product decision is in
`LAUNCH_READINESS_REPORT.md`.
