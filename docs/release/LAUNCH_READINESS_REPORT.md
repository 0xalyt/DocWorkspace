# DocWorkspace 1.0.0 — Commercial Launch Readiness Report

**Date:** 2 December 2026  
**Scope:** Windows host (`apps/windows`) and Android client (`apps/android`), release 1.0.0  
**Review type:** independent product, release-engineering, QA and security review  
**Decision:** **NO-GO for an unrestricted commercial release.** A controlled,
invitation-only pilot is defensible after the release gates in §12 are closed.

---

## 1. Executive summary

DocWorkspace is a coherent local-first product. On 2 December 2026 an actual
Xiaomi M2006C3MII running Android 11 was paired to the real Windows host, a
shared folder was browsed, `notes.txt` was edited on the phone, the change was
committed to the Windows file, an offline edit was held and later sent, and a
simultaneous edit produced a preserved conflict copy and a working
"Keep both" resolution. The host-side wire contract passed **57/57** checks and
the automated suites passed **25/25** Windows UI tests, **11** Rust tests and
**123** Android JVM tests.

That is a real product, not a demo. It is not yet a commercial release:

- the Windows MSI and portable EXE are **unsigned**;
- the Android build targets **API 34**, while Google Play has required **API 36**
  for new apps and updates since 31 August 2026, so the AAB cannot be submitted
  as built;
- the Android release signing key and its password file are stored **inside the
  project tree**;
- QR/camera pairing, real Wi-Fi transport, Doze/background sync, process death
  during a pending edit, storage exhaustion and real network transitions were not
  exercised;
- the Windows host is foreground-only and has no persisted crash diagnostics,
  updater or code signing;
- the Windows MSI was built and inspected but **not installed or uninstalled**.

There is **no confirmed P0 data-loss or authentication bypass** in the paths that
were tested. The core integrity controls — pinned TLS, scoped authorization,
atomic writes, conflict copies, offline retention and conflict resolution —
behaved correctly. The no-go is driven by unresolved P1 distribution, signing and
verification gaps, not by a reproduced critical data-loss defect.

### Release test count

| Result | Count |
|---|---:|
| Phone-in-the-loop scenarios fully completed | **9 of 21** |
| Partially completed | **4 of 21** |
| Not run | **8 of 21** |

The previous Phase 8 claim of 0 of 21 completed phone scenarios is superseded for
this build by `FINAL_TEST_RESULTS.md`.

---

## 2. Release artifacts and versioning

| Artifact | Version | Size | Verification |
|---|---|---:|---|
| `release/DocWorkspace-Setup.msi` | 1.0.0 | 7.7 MiB | ProductVersion 1.0.0; `ALLUSERS=1`; **NotSigned** |
| `release/portable/DocWorkspace.exe` | 1.0.0 | 16 MiB | FileVersion/ProductVersion 1.0.0; **NotSigned**; window launched and health served |
| `release/DocWorkspace.apk` | 1.0.0 (code 1) | 8.1 MiB | `apksigner verify` OK; `CN=DocWorkspace`; targetSdk 34 |
| `release/DocWorkspace-1.0.0.aab` | 1.0.0 (code 1) | 7.8 MiB | `jarsigner -verify` OK (self-signed); targetSdk 34; **not Play-submittable** |
| `release/SHA256SUMS.txt` | — | — | SHA-256 for all four artifacts |

Versioning was previously inconsistent: Windows was 0.1.0 while Android was 1.0.
It is now aligned to **1.0.0** across Tauri, Cargo, the Windows About surface, the
Android Gradle build and the Android Settings surface. Android `versionCode`
remains **1**; every future Android update must increase it.

The host's `/v1/health` reports `proto_version: "1.0.0"`. That is the wire
protocol version, not the product version, although they currently coincide.

---

## 3. Product comprehension

The question is not whether the screens exist; it is whether a new person can
explain the product after using it.

| Required understanding | What the product says/does | Verdict |
|---|---|---|
| What DocWorkspace does | Windows is the host and keeps the originals; Android is the companion; documents move over the local network; no account or cloud | **Clear** on both platforms |
| Why Windows and Android are connected | Android onboarding: "Your PC keeps the originals and nothing is copied to a cloud." Home: "Your PC is the original." | **Clear** |
| How to pair | Windows Devices → Pair a phone; five-minute single-use code; Android scanner or manual address/code/fingerprint | **Clear**; manual path verified; QR/camera not verified |
| Which documents can be accessed | Only approved folders or single files; Files shows folders, names, sizes and revisions; text formats are editable, other formats open externally | **Clear**, with the format limits below |
| How editing works | Android opens a text workspace; "Save here" journals locally; "Send to Windows" commits to the host | **Clear and verified** |
| Where documents are stored | Windows `%APPDATA%\DocWorkspace`; approved originals stay in their folders; Android keeps private cached/offline copies | **Clear**; Windows Settings shows the data folder |
| When changes are saved | Status ladder: "Saved on this phone" → "Waiting for Windows" → "Saved to Windows" | **Clear and verified** |
| What happens offline | Cached/kept documents remain open; edits stay local; the app says "Waiting for Windows" | **Clear and verified** |
| How sync failures are handled | Conflicts are preserved as a separate copy; Review explains both revisions and offers three choices; network failure waits/retries | **Clear and verified** |

### Comprehension gaps

1. The Android **Ready** screen always says "Share a folder on the PC" even when
   the host already has a shared folder. It is generic onboarding copy, not live
   state. A new user who shared first sees a step that is already done.
2. The Android welcome illustration shows "paired over your Wi-Fi" and a saved
   document before any pairing has happened. It is a product preview, but it is
   not labelled as one and can read as current state.
3. The conflict notice dialog repeats its title as the message ("Conflict needs
   your decision" / "A conflict needs your decision"). The underlying Review
   screen is much better.
4. There is no in-app privacy/security page; the information exists in
   `docs/security/DATA_PRIVACY.md` and the release documentation, but not behind
   a Settings link.

These are P2/P3 polish items, not reasons by themselves to block a pilot.

---

## 4. First-time experience

### Verified journey

`Clean APK install → launch → Welcome → Connect my PC → Pair with your PC →
Enter details by hand → address + code + fingerprint → Connected to GARV →
Open my workspace → Home → Files → open notes.txt → edit → Save here →
Send to Windows → host file changed.`

The pairing used the real host certificate fingerprint. The host issued the
token; the phone showed "Connected to GARV" and the verified key prefix/suffix.
This was a real two-device handshake over `adb reverse` (USB), not a mock or a
unit fixture.

### What feels coherent

- The Android welcome screen explains the product in one screen and one primary
  action.
- The manual form validates a 64-character fingerprint and shows a live count.
- The Ready screen confirms the host name and a shortened verified key.
- Home immediately shows the shared folder count, document count and connection.
- Files is scannable at 720×1600: folder row, three documents, search, filters and
  sort.
- The editor keeps file identity, host location, save state and word/line counts
  visible. The status footer changes to "Saved on this phone" and then "Saved to
  Windows."
- The Windows packaged binary opens a real `DocWorkspace` window and serves
  health; the host E2E exercises the same binary.

### Friction and open first-run work

- A manual pairing requires a 64-character fingerprint, which is unpleasant to
  type. The QR path exists in source but was not executed because the phone could
  not be pointed at the PC screen in this session.
- The ready screen's folder instruction is not conditional on host state.
- The Android camera rationale/permission prompt was not driven. The merged
  manifest still declares camera as optional.
- The Windows MSI install path, Start-menu shortcut, first-run folder picker and
  uninstaller were not executed. The portable binary was used for the native
  launch check.
- The Windows setup checklist now says "Add documents" rather than claiming a
  document was opened; it still marks that step complete when documents are
  indexed, not when one is actually opened.

---

## 5. Everyday usability

| Task | Result | Evidence |
|---|---|---|
| Open the application | **Pass** | Android cold starts 1,042 ms and 844 ms; Windows packaged binary opened a window |
| Find recent documents | **Partial** | Home has a Continue/Recent area and empty state; a populated recent list after editing was not re-captured |
| Search | **Pass** | Typing `field` reduced Files to one document (`Field notes.md`) |
| Open a document | **Pass** | `notes.txt` opened with real content |
| Edit | **Pass** | Android edit inserted text; local state showed "Saved on this phone" |
| Save | **Pass** | "Save here" journals locally; "Send to Windows" commits |
| Synchronize | **Pass** | Host `notes.txt` changed; UI showed "Saved to Windows" |
| Return to previous work | **Partial** | Force-stop/relaunch restored Home and pairing; editor caret/selection restore was not re-driven after process death |
| Work offline | **Pass** | Host link removed; edit stayed local; host file unchanged |
| Recover from errors | **Pass** for conflict | External host edit + phone edit produced a conflict copy; Review showed both; Keep both resolved |
| Reinstall/update | **Pass** for same-version reinstall | `adb install -r` preserved pairing, conflict state and data |
| Uninstall | **Pass** | `adb uninstall com.docworkspace.app` removed the package |
| Windows install/upgrade | **Not run** | MSI metadata inspected only |

The core daily loop is understandable and quick. The largest usability risk is
not the editor; it is the host lifetime: closing the Windows app stops phone
access. The Android copy says to keep it open, but a desktop user can easily
close the window and interpret the resulting failure as a broken phone app.

---

## 6. Release-engineering audit

| Area | State | Finding / risk |
|---|---|---|
| Windows installer | MSI 1.0.0 built | Per-machine (`ALLUSERS=1`); default WiX `INSTALLDIR` under `Program Files\DocWorkspace`; **unsigned**; not installed |
| Portable EXE | 1.0.0 built | Launches; **unsigned**; data under `%APPDATA%\DocWorkspace` |
| Android APK | 1.0.0 signed | `apksigner verify` OK; installs on Android 11; target 34, min 26 |
| Android AAB | 1.0.0 signed | `jarsigner -verify` OK; self-signed warning expected; **target 34, below Play's API 36 requirement** |
| Signing | Mixed | Android release key is local and valid; Windows has no Authenticode signature |
| Signing-key custody | **P1** | `apps/android/keystore.properties` and `apps/android/keystore/docworkspace-release.jks` are inside the project tree; passwords are stored beside the key. There is no Git repository here, but any source archive or future commit exposes the release identity. |
| Versioning | Aligned | Product 1.0.0 on both platforms; Android versionCode 1 |
| Update mechanism | Absent | No Tauri updater, no Android in-app update, no Play release track. Android updates are manual APK installs and require a higher versionCode. |
| Database migrations | Implemented, under-tested | Host has additive, guarded schema migrations and corrupt-DB quarantine; Android Room is version 4. No real 0.1.0 → 1.0.0 database upgrade was performed. |
| Installation paths | Documented | Windows `%APPDATA%\DocWorkspace`; MSI program files under `Program Files\DocWorkspace`; Android app-private directory |
| Permissions | Reasonable | Android merged manifest: INTERNET, ACCESS_NETWORK_STATE, CAMERA (optional), plus WorkManager's WAKE_LOCK, RECEIVE_BOOT_COMPLETED and FOREGROUND_SERVICE. No storage permission; backup/transfer excluded; cleartext disabled. |
| Uninstallation | Android verified; Windows not | Android package removed. Windows MSI uninstall was not run; `%APPDATA%` user data should be assumed retained unless a future uninstaller removes it explicitly. |
| Upgrade recovery | Partial | Corrupt host DB is quarantined and recreated (Rust test). Same-version Android reinstall preserved data. Cross-version upgrade was not tested. |
| Crash diagnostics | Weak | Host writes to stderr with no persisted rotating log; Android relies on logcat. No crash reporter or in-app diagnostic export. |
| Logging | Weak | `eprintln!`/`println!` only; no user-facing log location or retention policy. |
| Privacy | Good by design | No account, cloud, analytics, telemetry or crash upload. Local data is plaintext at rest; host key DPAPI-sealed; Android token Keystore-wrapped. |
| Release configuration | Needs hardening | `tauri.conf.json` has `"csp": null`; MSI-only bundle; identifier ends in `.app` (Tauri warns it conflicts with macOS app-bundle naming); no updater. |

### Android distribution policy (verified 2 December 2026)

Google Play's current rule, effective 31 August 2026, is that new apps and app
updates must target **Android 16 / API 36**. Apps targeting API 34 or lower are
available to new users only on devices running Android 14 or lower. The AAB in
`release/` therefore **cannot be submitted to Play as built**. Direct APK
sideloading is possible, but it is not a store-grade distribution path.

Sources: [Android Developers target API requirement](https://developer.android.com/google/play/requirements/target-sdk),
[Play Console Help](https://support.google.com/googleplay/android-developer/answer/11926878).

---

## 7. Security review

The host security audit and regression suite remain the basis for the protocol
claims. The Phase 9 device test confirmed the phone actually pins the host
certificate and pairs with the real identity; it did not attempt a hostile
network, stolen token, rooted phone or local attacker.

| Severity | Finding | Status |
|---|---|---|
| **P0** | No confirmed remote authentication bypass, path escape or silent overwrite in tested paths | **None observed** |
| **P1** | Windows MSI/EXE are unsigned; SmartScreen warns and there is no publisher identity | Open |
| **P1** | Android release key and password file live in the project tree | Open |
| **P1** | Android target 34 cannot be submitted to current Google Play | Open |
| **P2** | `csp: null` removes a defense-in-depth control from the Tauri webview | Open |
| **P2** | Host SQLite, Android Room and cached documents are plaintext at rest | Accepted/documented |
| **P2** | Device tokens have no expiry; one stolen token works until revocation | Accepted by design |
| **P2** | Pairing lockout is global (8 failures / 5 minutes); a LAN attacker can deny pairing | Accepted/documented |
| **P2** | No dependency CVE audit, penetration test or authenticated-request rate limit | Open |
| **P2** | No persisted crash/security diagnostics for support | Open |

Controls that were exercised and held:

- unauthenticated requests are rejected with `AUTH_REQUIRED`;
- path traversal outside an approved root is refused;
- the phone pins the certificate fingerprint shown at pairing;
- TLS 1.2 and 1.3 serve the same host identity;
- a stale edit returns a conflict and preserves the phone's bytes as a separate
  file rather than overwriting the host;
- revocation survives a host restart and rejects both roots and content;
- the Android manifest disables backup/transfer and cleartext traffic.

The release is not blocked by an observed P0. It is blocked by distribution
identity, key custody and unverified security-relevant device behavior. See
`KNOWN_LIMITATIONS.md` for the full register.

---

## 8. Performance measurements

| Measurement | Result | Scope |
|---|---:|---|
| Android cold start, run 1 | **1,042 ms** | Xiaomi M2006C3MII, Android 11, `am start -W`, after force-stop |
| Android cold start, run 2 | **844 ms** | Same device |
| Android total PSS | **45,128 KB** | `dumpsys meminfo` on Home after the test journey |
| Android total RSS | **147,235 KB** | Same sample; shared pages included |
| Windows renderer production bundle | **254.25 kB JS / 80.02 kB gzip** | `npm run build` |
| First Files navigation chunk | **34.23 kB / 378 ms** | Phase 8 production fixture; not re-measured natively |
| Host E2E | **57/57 checks** | Real release binary, TLS, temp data, real files |

These numbers are sufficient to say the app opens and remains responsive for the
small test set. They are **not** a performance qualification:

- no large-folder virtualization or 2,000-row run;
- no large-document typing test on the phone;
- no network throughput/latency measurement over Wi-Fi;
- no battery, Doze, WorkManager execution or frame-time measurement;
- no native WebView2 startup measurement.

Phase 8's detailed renderer measurements and limits remain valid and are not
repeated here.

---

## 9. Completed features

### Windows host

- Local HTTPS server with a persistent self-signed identity, TLS 1.2/1.3 and
  certificate pinning by the client.
- Folder and single-file grants; recursive/flat modes; per-device grants; pause
  and remove controls.
- Indexing, browse, search, type filters, sort, details, open, rename, move,
  delete, version history and restore.
- Text editor for TXT/Markdown/JSON/XML and code formats up to 8 MiB.
- Atomic write path, revision/hash checks, idempotent operation ledger,
  crash-boundary recovery, conflict copies and activity.
- Pairing sessions, QR/code display, device list, revocation, connection details
  and data-folder/space reporting.
- Trayless foreground host; no cloud, account, telemetry or analytics.

### Android client

- Welcome/onboarding, manual pairing and compiled QR scanner path; certificate
  pin and Keystore-backed token.
- Home with connection, sync state, conflict count, recent/continue and workspace
  summary.
- Browse, search, type filters, sort, folder navigation and document details.
- Text editor with journal-first autosave, explicit Save here / Send to Windows,
  find/replace, undo/redo, Markdown preview/tools, JSON validation/format and
  large-document read-only guard.
- Offline pins, cached copies, outbox, retry/backoff, WorkManager scheduling,
  sync details and storage breakdown.
- Conflict Review with Use my version / Use the PC version / Keep both.
- Create file/folder (text payloads), offline creation reconciliation, settings,
  unpair and local-data cleanup.

### Remaining feature gaps

- QR/camera pairing is compiled but not device-verified.
- No mDNS/NSD discovery or editable host address; a DHCP change requires manual
  re-pairing.
- No tray/background-only host; closing the Windows window stops access.
- No automatic updates on either platform.
- No crash reporting or persisted support diagnostics.
- No Play-compliant API 36 build; no store listing/privacy policy URL.
- Binary/Office/PDF editing is not supported; non-text files open externally.
- 64 MiB transfer ceiling; 8 MiB Windows edit/history ceiling; 1.5 MB Android
  editor ceiling.
- No Windows Markdown preview; no multi-select/bulk operations on Android;
  no folder creation on Windows (creation is from the phone).
- No Windows filesystem watcher; external changes are found by the 60-second
  reconciliation scan.
- No localization.

---

## 10. Release risks

| Risk | Likelihood | Impact | Mitigation before release |
|---|---|---|---|
| Unsigned Windows installer triggers SmartScreen or is blocked by policy | High | High | Authenticode-sign MSI and EXE with a trusted certificate; publish publisher name and checksums |
| Play rejects the AAB | Certain as built | High | Retarget API 36, rebuild, complete Play data-safety/privacy declarations |
| Signing key leaks with source | Medium | Critical if it occurs | Move key and `keystore.properties` to a secret store/CI; rotate if exposed; never commit |
| QR/camera pairing fails on real devices | Unknown | High | Test on at least two camera-equipped phones and one without a camera; verify permission-denied copy |
| Doze/OEM background sync never runs | Unknown | High | Device matrix with battery restrictions, reboot, force-stop, 15-minute/WorkManager observation |
| Last words lost on force-stop | Medium | Medium | Test kill inside the 500 ms autosave window; consider immediate journal flush on text change or a shorter window |
| Closing the Windows app looks like a broken phone | High | Medium | Keep-open copy is present; add tray mode or a clear host-stopped state/notification |
| No crash logs make support blind | High | Medium | Persist a rotating local log and add an export/diagnostics action |
| Conflict dialog duplicate copy confuses users | Certain | Low | Fix title/body copy; keep the Review screen as the primary path |
| Manual fingerprint entry is error-prone | Medium | Medium | Prefer QR; allow paste; validate and explain host identity changes |

---

## 11. Release gates

Do not publish a commercial release until all of these are true:

1. Windows MSI and portable EXE are Authenticode-signed and verified.
2. Android release key material is outside the project tree and access is
   controlled; rotation procedure is documented.
3. Android targets API 36 (or the release is explicitly limited to direct APK
   distribution with that limitation disclosed).
4. QR/camera pairing and real Wi-Fi pairing are tested on at least two devices.
5. Doze, reboot, force-stop, pending-edit process death and background sync are
   tested on at least one OEM device.
6. Windows install, first launch, upgrade, repair and uninstall are tested on a
   clean Windows 10 and Windows 11 machine.
7. An old database (0.1.0) upgrades to 1.0.0 without losing shares, devices or
   revisions.
8. `csp` is set to a tested policy, or the residual risk is explicitly accepted.
9. Crash diagnostics/log export exists and contains no tokens or document bytes.
10. The four release documents are reviewed and the final sign-off is recorded.

The full checklist and commands are in `RELEASE_CHECKLIST.md`.

---

## 12. User-facing release documentation

This section is the release-copy source for the quick start, pairing, formats,
offline, sync, troubleshooting, privacy and release notes. `release/START-HERE.md`
is the short printable companion.

### 12.1 Quick start

**Windows (host), about one minute**

1. Run `DocWorkspace-Setup.msi` and open DocWorkspace, or run
   `portable\DocWorkspace.exe` without installing.
2. Click **Choose folder** (or **Add folder**) and approve only the folder you
   want the phone to see.
3. Leave the Windows app running. Its data lives in
   `%APPDATA%\DocWorkspace`.

**Android (client), about two minutes**

1. Copy `DocWorkspace.apk` to the phone and install it. Android 8.0 or newer is
   required; allow "Install unknown apps" only for the app you use to open the
   APK.
2. Open DocWorkspace. On the welcome screen choose **Connect my PC**.
3. Scan the code shown on Windows, or choose **Enter details by hand** and enter
   the address, six-digit code and 64-character fingerprint.

**Pair, about 30 seconds**

1. On Windows open **Devices → Pair a phone → Generate a code**. The code is
   valid for five minutes and works once.
2. On Android scan it or enter the details.
3. The phone appears in **Paired devices** and the shared folder appears in
   Files.

Keep both devices on the same local network. Keep the Windows app open while
using the phone; closing the window stops the host. Revoking a phone on Windows
stops its next request.

### 12.2 Supported formats

| Format family | Browse/download | Edit on Windows | Edit on Android |
|---|---|---|---|
| TXT, Markdown, JSON, XML, CSV/TSV, YAML/TOML/INI, HTML/CSS/JS/TS, common code and config formats | Yes; ranged resumable transfer above 64 MiB | Yes, up to 8 MiB | Yes, up to 1.5 MB |
| PDF, Word/Office, images, audio, video, unknown binaries | Yes; ranged resumable transfer above 64 MiB | Opens externally; not structural edit | Downloads and opens in a system viewer; not structural edit |
| Very large files | Bounded by storage/quota, not a 64 MiB transfer ceiling | Open on the PC; in-app text editor capped at 8 MiB | Download/open externally; editing limits still apply |
| Version history | Latest 20 revisions per file | Files ≤ 8 MiB | Same host history |

Creating a file from Android accepts any name/extension but writes UTF-8 text;
creating a PDF/DOCX this way produces an empty file with that extension, not a
real binary document. Markdown preview is Android-only; the Windows editor is a
plain text editor.

### 12.3 Offline usage

- Open a document while the PC is reachable, or use **Keep** in Files, to retain a
  verified local copy.
- If the PC becomes unreachable, cached and kept documents still open. Edits are
  journaled on the phone and labeled **Saved on this phone** / **Waiting for
  Windows**.
- When the PC is reachable again, open the document and choose **Send to
  Windows**, or let automatic sync run. The status becomes **Saved to Windows**
  only after the host confirms the write.
- WorkManager is the background mechanism. Android may defer it under Doze, OEM
  battery restrictions or force-stop; the 15-minute interval is a minimum, not a
  promise.
- Unpair deletes the token, cache, offline copies, drafts, journals, partial
  downloads and conflict copies on the phone. It never deletes the PC's files.

### 12.4 How synchronization works

1. The host keeps a revision number and content hash for every indexed file.
2. The phone sends the revision it started from, the new bytes, and an operation
   id.
3. The host checks the base revision/hash, writes to a temporary file, flushes,
   and atomically replaces the target. It records the operation so a retry with
   the same id cannot write twice.
4. If the base no longer matches, the host returns a conflict and stores the
   phone's bytes in a separate conflict copy. It never silently merges.
5. The phone refreshes its state; Review offers **Use my version**, **Use the PC
   version** or **Keep both**. Keeping both leaves the phone's text as a separate
   file on the PC.
6. External filesystem changes are discovered by the 60-second reconciliation
   scan, not an instant watcher. A write during that window is caught by the
   pre-write hash check and becomes a conflict.

### 12.5 Troubleshooting

| Symptom | What to check |
|---|---|
| Phone cannot find or reach the PC | Keep the Windows app open; confirm both devices are on the same local network; mark the Windows network **Private**; check the address in **Devices → Connection details** |
| Pairing code expired or was used | Generate a new code; codes are single-use and expire after five minutes |
| "PC's identity could not be verified" | The host certificate changed (reinstall, reset, new data directory). Pair again and compare the new fingerprint; do not bypass the warning |
| APK will not install | Android 8.0+; if an older build used a different signing key, uninstall it first (`adb uninstall com.docworkspace.app`) |
| Edit stays "Waiting for Windows" | The PC is unreachable or the host is closed. Reconnect, then retry Send to Windows; the edit is still on the phone |
| "Needs decision" / Review | Two versions exist. Open Review and choose one; both are preserved until you decide |
| File too large | Editing limits are 8 MiB (Windows) and 1.5 MB (Android); version snapshots are capped at 8 MiB. Large-file transfer itself is resumable but still bounded by phone storage/quota. |
| Windows warns on install | This build is unsigned. Do not distribute it publicly; use a signed release build |
| Data seems missing after reinstall | Windows data is in `%APPDATA%\DocWorkspace`; the MSI uninstaller may leave it. Back up that folder before removing it |
| Background sync is late | Android Doze/OEM restrictions can defer WorkManager; open the app and use Sync now. Closing/force-stopping the Windows host stops access |

### 12.6 Privacy and security

- No account, cloud sync, relay, analytics, telemetry or crash upload.
- Document bytes move only between the approved PC and paired phone over TLS.
- The host stores document metadata and version snapshots under
  `%APPDATA%\DocWorkspace`; the phone stores cached/offline copies in its private
  app sandbox. Both are plaintext to the operating system; the host private key
  is DPAPI-sealed and the Android token is Keystore-wrapped.
- The host stores only a SHA-256 hash of each device token. Revoking a device
  invalidates its next request; unpairing deletes local phone copies.
- Approval is per folder/single file. The host scopes every request to the
  approved resource and refuses traversal.
- Android backup and device-transfer are disabled for app data; cleartext HTTP is
  disabled.
- The camera permission is optional and used only to scan a pairing QR code. The
  app does not record video.
- Removing a share does not delete the original file from disk. Version history
  and conflict copies may retain sensitive content; manage them in the app and
  in the data folder.

### 12.7 Release notes — DocWorkspace 1.0.0

**First commercial-version candidate**

- Windows host and Android companion for local-network document access.
- Certificate-pinned pairing, per-device access, revocation and local-only
  transport.
- Browse/search, text editing, atomic saves, version history, conflict copies
  and offline edits.
- Android offline pins, background WorkManager sync, conflict review and
  storage controls.
- Product and Android version aligned to **1.0.0**.

**Fixes in this release pass**

- Windows version raised from 0.1.0 to 1.0.0; Android versionName aligned to
  1.0.0.
- Windows setup checklist no longer claims a document was opened merely because
  files are indexed.
- Quick-start now states the correct `%APPDATA%\DocWorkspace` path and the
  keep-the-host-open requirement.
- Release artifacts rebuilt, signed where possible, checksummed and re-verified.

**Known limits**

- Windows binaries are unsigned in this build.
- Android targets API 34; the AAB is not Play-submittable until retargeted to API
  36.
- QR/camera and real Wi-Fi pairing, Doze/background sync and process death during
  an unsaved edit were not verified in this pass.
- Closing the Windows app stops phone access; there is no tray/service or
  updater.

**Upgrade notes**

- Android `versionCode` is 1. A future update must increment it.
- Windows data remains in `%APPDATA%\DocWorkspace`; back it up before uninstall
  or profile changes.
- A host identity reset requires re-pairing every phone.

---

## 13. Final recommendation

### NO-GO — unrestricted commercial release

Do not sell or publicly distribute this build as a finished commercial product.
The core product works, but the release lacks a trusted Windows publisher
identity, Play-compliant Android targeting, protected signing-key custody and
real-device coverage of the advertised QR, Wi-Fi and background behaviors.

### CONDITIONAL GO — controlled pilot

A supervised pilot with known users is reasonable **after**:

1. moving the Android signing key and passwords out of the project tree;
2. Authenticode-signing the Windows MSI and portable EXE;
3. either retargeting Android to API 36 or explicitly limiting the pilot to
   direct APK installation with that limitation disclosed;
4. completing QR/camera and real Wi-Fi pairing on at least two devices;
5. completing one Doze/reboot/force-stop/background-sync run and one
   process-death-during-edit run;
6. completing Windows install, upgrade and uninstall on clean Windows 10 and 11;
7. adding persisted diagnostics and fixing the P2 copy issues.

Until those gates are closed, the honest classification is **release candidate
for evaluation**, not commercial release.

---

## 14. Evidence and limitations of this review

- Device: Xiaomi M2006C3MII, Android 11 (API 30), 720×1600, 320 dpi.
- Host: Windows 11 build 10.0.26200, release binary 1.0.0.
- Transport for the device test: `adb reverse` over USB, not Wi-Fi. This proves
  the application/TLS/pairing path, not router, firewall, AP isolation, DHCP or
  Wi-Fi power behavior.
- The Windows MSI was built and its metadata read; it was not installed. The
  portable EXE was launched and served health.
- The Android APK was clean-installed, paired, exercised, reinstalled and
  uninstalled. The AAB was built and signature-checked only.
- QR scanning and camera permission were not executed.
- No Android process-kill-during-typing, storage-exhaustion, reboot, Doze,
  battery, TalkBack or multi-device test was performed.
- No Windows Narrator, high-contrast, 200% scaling or native click-through test
  was performed.
- Automated suites are necessary but not sufficient; the counts below do not
  replace the missing device/OS matrix.

Detailed commands, the 21-scenario matrix and artifact verification are in
`FINAL_TEST_RESULTS.md`. Open limitations are in `KNOWN_LIMITATIONS.md`.
The release gate list is in `RELEASE_CHECKLIST.md`.

---

## 13. Addendum — re-evaluated 5 December 2026 (release 1.1.0)

This section re-scores the report above against work done between 2 and 5 December. The earlier sections are left as written; where they are now out of date, this addendum says so.

### 13.1 Limitations closed since 2 December

| ID | Was | Now |
|---|---|---|
| LIM-02 | Android targeted API 34, below Play's API 36 requirement | `targetSdk 36`, `compileSdk 36`; `bundleRelease` builds and **`jarsigner -verify` reports "jar verified"** |
| LIM-03 | release keystore and passwords inside the project tree | key and `keystore.properties` moved to `%USERPROFILE%\.docworkspace-signing`; the project holds only the lookup logic |
| LIM-05 | foreground-only host, closing the window stopped phone access | tray icon with Open/Quit, close-to-tray, single instance, optional run-at-sign-in |

### 13.2 Evidence added since 2 December

| Area | Evidence |
|---|---|
| Sync failure modes | `failure_injection_suite`: **94 checks, 0 failed**, now 20 scenarios including rename, delete and permission change between queueing and applying |
| Upgrade path | new `db::migration_tests`: a 1.0.x schema opens with rows intact, `versions.device` added empty, shares default to `folder`/`EDIT`, second migration is a no-op |
| Version restore | snapshots verified against recorded size+hash before restoring; damaged backups refused and shown as damaged; preview before restore |
| Editor data safety | Windows refuses to edit >2 MiB and says why; one save-state chip instead of two |
| Post-quantum | host negotiates `X25519MLKEM768` when offered (real handshake test), falls back to X25519; Android asks for the group and falls back safely — **not observed on hardware** |
| Accessibility | 0 contrast violations, 0 unnamed controls, 0 undersized targets; reduced motion honoured |
| Version identity | Windows 1.1.0 = Android 1.1.0 (code 2). 1.0.0 had the two platforms disagreeing |

### 13.3 Release-engineering facts re-checked today

| Check | Result |
|---|---|
| Android release bundle | `bundleRelease` **BUILD SUCCESSFUL**, signed AAB produced, `jar verified` |
| Windows MSI | Authenticode: **NotSigned** (LIM-01 still open) |
| Windows portable EXE | Authenticode: **NotSigned** (LIM-01 still open) |
| Clean install / upgrade / uninstall of the MSI | **still not executed** (LIM-08) |
| Android install on hardware today | **blocked**: `INSTALL_FAILED_USER_RESTRICTED` (needs "Install via USB" plus a tap on the phone) |
| Update channel | **none** — no signed auto-update; a security fix reaches users only if they look for it |
| Data restore after uninstall | versions live in `%APPDATA%` and survive an uninstall; Android uninstall removes drafts and cache, by design |

### 13.4 Newly identified gaps, not in the 2 December register

| ID | Severity | Gap | Why it blocks a commercial price |
|---|---|---|---|
| LIM-10 | **P1** | No backup and no off-device recovery. Version history shares the disk with the documents. | A paid document product whose answer to "my laptop died" is "nothing" is not sellable. Design exists; implementation does not. |
| LIM-11 | **P1** | No independent security review. The threat model and this report were written by the authors of the code. | The brief itself requires outside review before strong claims; none has happened. |
| LIM-12 | **P2** | No diagnostics export (extends LIM-09). | Support cannot troubleshoot a crash without a console session. |
| LIM-13 | **P2** | Windows and Android save-state wording still differs ("Saved on PC" vs "Saved to Windows"). | Cross-device trust erodes exactly where it is claimed; identified in the visual-reference study as the highest-value fix. |
| LIM-14 | **P2** | Three security deliverables from the current pass are unfinished: security test plan, dependency/supply-chain review, limitations report. | Partial evidence invites over-claiming. |

### 13.5 Re-scored gates

| Gate | 2 Dec | 5 Dec | Why |
|---|---|---|---|
| Data loss | ⚠️ | ⚠️ | atomic writes, snapshots and conflicts hold; **no off-device recovery** (LIM-10), terminal-kill window remains (LIM-06) |
| Synchronization | ✅ | ✅ | 94 checks across 20 scenarios, 0 failed |
| Security | ⚠️ | ⚠️ | pinning, sealed key, revocation, hybrid KX negotiation; **unsigned MSI**, no independent review (LIM-01, LIM-11) |
| Installation | ❌ | ⚠️ | Android AAB builds and is signed; **MSI never installed**, both Windows artefacts unsigned |
| Restoration | ⚠️ | ⚠️ | per-file restore now preview-verified; **no workspace restore**, no backup |
| Platform compliance | ❌ | ✅ | targetSdk 36 |
| Hardware verification | ⚠️ | ❌ | nothing could be installed on the test phone today; the 2 Dec device evidence still stands for that build, not this one |

### 13.6 Decision

**NO-GO for an unrestricted commercial release.** The product's core loop is sound and now unusually well tested on the host, but four things a customer would reasonably expect are absent or unproven: a backup that survives the disk (LIM-10), a signed installer (LIM-01), an update path for security fixes, and independent security review (LIM-11). Selling before those would be selling a promise the code does not keep.

**GO for a controlled pilot** of up to 10 users, with these conditions stated to each of them in writing:

1. Keep your documents where they are; DocWorkspace does not become their only copy.
2. Version history protects against a bad edit, not against a lost disk.
3. Keep the Windows app running (tray) while using the phone.
4. Report anything that looks like data loss immediately; a diagnostics export does not exist yet.
5. No automatic updates: check the release page for fixes.

**Conditions for lifting the no-go** (all required, in this order):

1. Backup: a workspace archive to an external destination, verified on write, encrypted, with a restore that stages before committing.
2. Authenticode-sign the MSI and portable EXE.
3. A signed update channel (or a documented, verifiable manual one) so a security fix reaches users.
4. An independent security review of the pairing, pinning and file-write paths, with its findings published.
5. A clean install → upgrade → uninstall cycle executed on Windows 10 and 11, with evidence.
6. A real-device pass of this exact build: pair, edit, conflict, restore, offline, force-stop.

---

## 14. Independent-style product review — 5 December 2026

**Reviewer independence, stated up front:** this review was performed by the same agent that wrote the code. It is a *hostile self-review* with fresh evidence — every screen driven through a real browser, every number measured — not the outside review that LIM-11 asks for. Treat its passes as weaker evidence than its failures.

**Method:** the fixture build was driven through all five sections, the editor, its history, a version preview and two narrow widths with `scripts/review_capture.mjs`; every screenshot is in `docs/design/evidence/review/`. Layout claims are measured through the renderer, not inferred from CSS.

### 14.1 Confusing navigation / unnecessary steps

| ID | Severity | Finding | Evidence | Disposition |
|---|---|---|---|---|
| RV-01 | **P1** | A `#/settings` deep link only worked on a fresh launch. Changing the hash while the app ran did nothing, and navigation used `replaceState`, so Back never returned to a section. | `App.tsx` read the hash only in `initialTab()`; setting `#/browse` left Overview rendered. | **Fixed and re-verified in the renderer:** heading `Files → Settings → Files` when the hash changes. |
| RV-02 | P3 | Shortcuts are taught by a footer manual ("Ctrl-click selects several · F2 renames · Del deletes · Ctrl+R refreshes"). | `desktop-browse.png` | Open; a command surface is proposed in `VISUAL_REFERENCES.md` P2. |

### 14.2 Visual hierarchy and typography

| ID | Severity | Finding | Evidence | Disposition |
|---|---|---|---|---|
| RV-03 | **P1** | At ≤900 px the page header became **340 px tall** and pushed the primary action into the middle of empty space. Cause: `flex: 1 1 280px` is a *height* basis once `.page-head` turns into a column. | Measured before: `height 340`, title block `280`, button `top 318`. | **Fixed:** narrow-width override; measured after: `height 137`, button `top 115`. `narrow-overview.png`, `narrow-editor.png`. |
| RV-04 | P2 | The file table's last column was headed **"State"** but listed formats ("Word", "PDF", "Image") beside states ("Missing", "View only"). | `desktop-browse.png`; header markup | **Fixed:** headed "Type"; text rows read "Text". Exceptional states still use a badge. |
| RV-05 | P3 | Sort pills did not say which direction they applied; "Size" could mean either end. | `desktop-browse.png` | **Fixed:** "Name A–Z", "Recent first", "Largest first". |
| RV-06 | P3 | The selected sort chip is hard to distinguish from the other two at a glance. | `desktop-browse.png` | Open; needs a stronger selected treatment or a segmented control. |
| RV-07 | P3 | File details are behind a bare ⓘ icon; a first-time user has no reason to press it. | `desktop-browse.png` | Open; the icon has a tooltip and an accessible label, but no visible affordance. |

### 14.3 Feedback, and one crash

| ID | Severity | Finding | Evidence | Disposition |
|---|---|---|---|---|
| RV-08 | **P1** | **Preview on a version crashed** with `Cannot read properties of null (reading 'text')` shown to the user as a toast. The handler dereferenced the reply without checking it, and the fixture build had no `read_version` command at all. | `desktop-version-preview.png` (pre-fix toast) | **Fixed:** the handler rejects a reply that is not text and says nothing was changed; the fixture now returns the same shape as the host. Dialog verified rendering: title, device, target path, content, restore. |
| RV-09 | P2 | A version row whose device was unknown rendered a dangling separator ("8.2 KB · Dec 5, 01:24 PM · "). | `desktop-history.png` (pre-fix) | **Fixed:** the separator is conditional; fixtures cover "This PC", a paired phone and "Unknown device". |

### 14.4 Recovery, trust and completeness

| ID | Severity | Finding | Evidence | Disposition |
|---|---|---|---|---|
| RV-10 | **P1** | A customer's only recovery is on the same disk as the documents. The Settings screen says so, which is honest, but the product has no answer to a lost PC. | `LIM-10`, `DATA_LIFECYCLE_AND_RECOVERY.md` §B | Open; the design exists, the implementation does not. Blocks a commercial price. |
| RV-11 | P2 | Settings offers "Start when I sign in — **Not available in this build**" next to an enabled-looking "Turn on". | `desktop-settings.png` | Open; browser build only (the command exists in the packaged app), but the control should be hidden rather than disabled-by-contradiction. |
| RV-12 | P2 | No diagnostics export; support cannot see a user's log. | `LIM-09`, `LIM-12` | Open. |
| RV-13 | P3 | The empty-folder panel is ~300 px tall with a large void beneath it, which reads as a loading state that never finishes. | `desktop-browse.png` | Open; cosmetic. |

### 14.5 Accessibility (measured)

`scripts/a11y_probe.mjs` on the fixture build after the fixes: **0 interactive elements without an accessible name, 0 contrast violations, 0 targets below 24 px**, no horizontal overflow at 640 px, the unsaved-changes dialog keeps `aria-modal`, opens on "Keep editing", closes on Escape and returns focus. Reduced motion removes row animation. **Not verified:** keyboard traversal of the table and version history, screen-reader announcements for toasts, and forced-colours mode.

### 14.6 Android — not reviewed

The current Android build could not be installed on the attached device (`INSTALL_FAILED_USER_RESTRICTED`), so no screen of it was seen in this pass. The 2 December evidence for an earlier build stands; it is not evidence for this one.

### 14.7 What this review changes about the release decision

Nothing in §13.6's verdict changes, for a reason worth stating: the review found **no data-loss, synchronization or security defect**, and found three real defects in navigation, layout and a crashing dialog — all fixed and re-verified. The blockers remain recovery (RV-10), signing, updates and independent review. Fixed screenshots replace the pre-fix ones in `docs/design/evidence/review/`.
