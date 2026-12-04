# DocWorkspace 1.0.0 — Release Checklist

**Date:** 2 December 2026  
**Release:** 1.0.0  
**Current decision:** **NO-GO for unrestricted commercial release**  
**Use:** a controlled pilot may proceed only after the P1 gates below are closed.

Legend: ✅ verified · ⚠️ partially verified / accepted limitation · ❌ not verified
or not met · N/A not applicable.

---

## 1. Freeze and versioning

| Check | Status | Evidence |
|---|---|---|
| Source tree frozen for this candidate | ⚠️ | No Git repository; working tree reviewed manually |
| Windows product version is 1.0.0 | ✅ | `tauri.conf.json`, `Cargo.toml`, `Settings.tsx` |
| Android `versionName` is 1.0.0 | ✅ | `app/build.gradle`, Settings screen |
| Android `versionCode` is present and increments for updates | ✅ / ⚠️ | Code is 1; future updates must increment it |
| Wire protocol version is documented separately from product version | ✅ | `/v1/health` reports `proto_version 1.0.0`; `Models.kt` |
| Windows and Android install docs agree with the build | ✅ | `release/START-HERE.md`, `Install-Android.cmd` |
| Release notes drafted | ✅ | `LAUNCH_READINESS_REPORT.md` §12.7 |
| Checksums generated for every distributable | ✅ | `release/SHA256SUMS.txt` |

---

## 2. Windows release gates

| Gate | Status | Evidence / action |
|---|---|---|
| TypeScript typecheck | ✅ | `npm run typecheck` exit 0 |
| Windows UI tests | ✅ | `npx vitest run`: 25/25 |
| Rust formatting | ✅ | `cargo fmt --check` exit 0 |
| Rust unit/protocol tests | ✅ | `cargo test --lib`: 11 passed, 1 ignored |
| Production frontend build | ✅ | 254.25 kB JS / 80.02 kB gzip |
| Tauri release build | ✅ | MSI + portable EXE built, version 1.0.0 |
| Packaged EXE launches a real window | ✅ | MainWindowTitle `DocWorkspace`; health served; process stopped |
| Host protocol E2E | ✅ | 57/57 checks |
| MSI ProductVersion 1.0.0 | ✅ | MSI Property table |
| MSI `ALLUSERS=1` and install directory known | ✅ | Per-machine; `INSTALLDIR` under `Program Files\DocWorkspace` |
| MSI is Authenticode-signed | ❌ | `Get-AuthenticodeSignature`: **NotSigned** |
| Portable EXE is Authenticode-signed | ❌ | `Get-AuthenticodeSignature`: **NotSigned** |
| MSI install on clean Windows 10/11 | ❌ | Not executed |
| MSI upgrade/repair/uninstall | ❌ | Not executed |
| Start-menu shortcut and first-run picker | ❌ | Not driven through the installed app |
| Windows uninstall data behavior documented | ⚠️ | Assumed `%APPDATA%\DocWorkspace` retained; verify |
| Native startup/first-scan performance measured | ❌ | Phase 8 renderer data only |
| Narrator, high contrast, 200% scaling | ❌ | Not exercised |
| CSP configured and tested | ❌ | `csp: null` |
| Updater configured | ❌ | No Tauri updater; manual MSI |

**Windows release gate: ❌ blocked by code signing and install/uninstall
verification.**

---

## 3. Android release gates

| Gate | Status | Evidence / action |
|---|---|---|
| Unit tests | ✅ | 123 passed, 0 failed |
| Debug build | ✅ | `assembleDebug` previously and current tree |
| Release APK builds | ✅ | `assembleRelease` exit 0, 8.1 MiB |
| AAB builds | ✅ | `bundleRelease` exit 0, 7.8 MiB |
| APK is signed | ✅ | `apksigner verify --print-certs`: `CN=DocWorkspace` |
| AAB is signed | ✅ | `jarsigner -verify`: jar verified (self-signed warning expected) |
| APK versionName is 1.0.0 | ✅ | `aapt dump badging` |
| Android `targetSdk` meets Play's current requirement | ❌ | target 34; Play requires **API 36** for new apps/updates |
| AAB can be submitted to Play as built | ❌ | Target 34; do not upload |
| Clean APK install on real device | ✅ | Xiaomi M2006C3MII, Android 11 |
| App launches to first-run screen | ✅ | Welcome screen captured |
| Manual pairing against real host | ✅ | Address/code/fingerprint; certificate pin shown |
| QR/camera pairing | ❌ | Not executed |
| Real Wi-Fi/local-network transport | ❌ | Pairing used `adb reverse` over USB |
| Files list and search | ✅ | 1 folder/3 docs; `field` filtered to one |
| Open TXT | ✅ | `notes.txt` |
| Edit and local save | ✅ | “Saved on this phone” |
| Send to Windows and verify disk bytes | ✅ | Host file changed; “Saved to Windows” |
| Offline edit and reconnect | ✅ | Host link removed/restored; host unchanged until reconnect |
| Conflict creation | ✅ | External host edit + phone edit → conflict copy |
| Conflict resolution | ✅ | “Keep both” → “Decision saved” |
| Process death during a pending edit | ❌ | Force-stop after save only |
| Doze/reboot/background WorkManager | ❌ | Not executed |
| Storage exhaustion | ❌ | Not executed |
| Reinstall/update path | ✅ / ⚠️ | Same-version `adb install -r` preserved data; no versionCode upgrade |
| Uninstall | ✅ | Package removed |
| TalkBack/font scaling/tablet | ❌ | Not executed |
| Camera permission rationale | ❌ | Not driven |
| Privacy/store declaration | ❌ | No Play listing or privacy URL |

**Android release gate: ❌ blocked by API 36 retargeting and the missing
QR/Wi-Fi/background matrix.**

---

## 4. Data integrity and recovery

| Check | Status | Evidence |
|---|---|---|
| Host write is temp → flush → atomic replace | ✅ | Source and host E2E |
| Base revision/hash prevents silent overwrite | ✅ | Host E2E stale edit |
| Conflict stores both versions | ✅ | Host file + conflict copy observed on device |
| Operation idempotency/replay | ✅ | 57/57 host E2E |
| Revoked token rejected after restart | ✅ | Host E2E |
| Corrupt host DB quarantine | ✅ | Rust unit test |
| Host DB upgrade from 0.1.0 to 1.0.0 | ❌ | Not run |
| Android Room migration from a prior release | ❌ | Not run |
| Offline edit retained when host absent | ✅ | Device offline test |
| Force-stop inside autosave window | ❌ | Known ~500 ms residual risk |
| Storage exhaustion and journal reservation | ❌ | Not run |
| Windows shutdown/crash during write | ❌ | Not run |
| Two-device concurrent editing beyond one conflict | ⚠️ | One conflict scenario verified; no multi-device stress |

**No P0 data-loss defect was reproduced. This is not proof that none exists
outside the tested paths.**

---

## 5. Security and privacy

| Check | Status | Evidence |
|---|---|---|
| TLS 1.2 and 1.3, same host identity | ✅ | Host E2E |
| Certificate pin verified on phone | ✅ | Paired screen shows verified key; host fingerprint match |
| Auth required for roots/content | ✅ | Host E2E 401/403 |
| Path traversal refused | ✅ | Host E2E |
| Per-device scoping/revocation | ✅ | Host E2E; Android UI not driven |
| Android backup/transfer excluded | ✅ | Manifest + XML rules |
| Cleartext traffic disabled | ✅ | Manifest |
| Camera optional and rationale present in source | ✅ | Manifest/composable |
| Android signing key outside project tree | ❌ | Key and password file are in `apps/android` |
| Windows publisher signature | ❌ | Unsigned |
| CSP configured | ❌ | `null` |
| At-rest encryption for documents/index | ❌ / accepted | Plaintext; documented |
| Token expiry/rotation | ❌ / accepted | No expiry; revoke only |
| Per-source pairing rate limit | ❌ / accepted | Global lockout only |
| Dependency CVE audit | ❌ | Not run |
| Penetration test/fuzzing | ❌ | Not run |
| Crash/log redaction review | ⚠️ | No persisted logs; source review only |

**Security release gate: ❌ blocked by signing-key custody and unsigned Windows
artifacts.**

---

## 6. Documentation and support

| Deliverable | Status | Location |
|---|---|---|
| Launch readiness report | ✅ | `docs/release/LAUNCH_READINESS_REPORT.md` |
| Known limitations | ✅ | `docs/release/KNOWN_LIMITATIONS.md` |
| Release checklist | ✅ | this file |
| Final test results | ✅ | `docs/release/FINAL_TEST_RESULTS.md` |
| Quick start | ✅ | report §12.1 and `release/START-HERE.md` |
| Pairing guide | ✅ | report §12.1 and `release/START-HERE.md` |
| Formats | ✅ | report §12.2 |
| Offline guide | ✅ | report §12.3 |
| Sync explanation | ✅ | report §12.4 |
| Troubleshooting | ✅ | report §12.5 |
| Privacy/security documentation | ✅ | report §12.6, `docs/security/DATA_PRIVACY.md` |
| Release notes | ✅ | report §12.7 |
| In-app privacy policy/link | ❌ | Not present |
| Support URL/contact | ❌ | Not present |
| Store listing, screenshots, data-safety form | ❌ | Not prepared |

---

## 7. Exact verification commands

Run from the repository root.

```bash
# Windows
cd apps/windows
npm run typecheck
npx vitest run
cd src-tauri
cargo fmt --check
cargo test --lib
cd ..
npx tauri build

# Host protocol against the real release binary
cd ../..
python _e2e_host.py

# Android
cd apps/android
./gradlew.bat :app:testDebugUnitTest :app:assembleRelease :app:bundleRelease

# Artifact checks (Windows Git Bash; adjust SDK path if needed)
cd ../..
"$LOCALAPPDATA/Android/Sdk/build-tools/35.0.0/aapt.exe" dump badging release/DocWorkspace.apk | head -4
"$LOCALAPPDATA/Android/Sdk/build-tools/35.0.0/apksigner.bat" verify --print-certs release/DocWorkspace.apk
jarsigner -verify release/DocWorkspace-1.0.0.aab

# Windows signatures and version
powershell.exe -NoProfile -Command 'Get-AuthenticodeSignature "release\DocWorkspace-Setup.msi" | Select-Object Status; Get-AuthenticodeSignature "release\portable\DocWorkspace.exe" | Select-Object Status; (Get-Item "release\portable\DocWorkspace.exe").VersionInfo | Select-Object FileVersion,ProductVersion'

# Checksums
cd release
sha256sum -c SHA256SUMS.txt
```

The current machine's PowerShell invocation became unavailable late in the
session after the MSI administrative-install attempt; the earlier signature and
version checks succeeded and are recorded in `FINAL_TEST_RESULTS.md`. Re-run the
commands on a clean release workstation before publishing.

---

## 8. Signing and distribution runbook (not yet executed)

### Windows

1. Obtain a trusted Authenticode certificate for the publisher.
2. Sign `DocWorkspace-Setup.msi` and `DocWorkspace.exe` with a timestamp.
3. Verify with `Get-AuthenticodeSignature`; both must be `Valid`.
4. Recompute SHA-256 and update `release/SHA256SUMS.txt`.
5. Install on clean Windows 10 and 11, test first run, upgrade from 1.0.0 and
   uninstall; record whether `%APPDATA%\DocWorkspace` is retained.

### Android

1. Move `keystore.properties` and the `.jks` outside the project into a secret
   store; restrict access and record custody.
2. Retarget `compileSdk`/`targetSdk` to 36 (or the current Play minimum), resolve
   behavior changes, and run the device matrix.
3. Increment `versionCode`; keep `versionName` semantic.
4. Build and sign a fresh AAB/APK; verify with `jarsigner`/`apksigner`.
5. Complete Play data safety, privacy policy, content rating, screenshots,
   support URL and staged rollout.
6. Never upload the development helper, test keystore or local test data.

### Rollback

- Do not publish a build with unsigned artifacts or the current API 34 AAB.
- If a pilot build must be withdrawn, remove the download and revoke/rotate any
  exposed signing material. Android users can uninstall; there is no remote
  wipe.
- Windows uninstall does not guarantee deletion of `%APPDATA%\DocWorkspace`;
  publish manual cleanup instructions if user data must be removed.

---

## 9. Pilot acceptance criteria

A controlled pilot may start only when:

- [ ] LIM-01 Windows signing is closed.
- [ ] LIM-02 API 36 or an explicit direct-APK-only scope is approved.
- [ ] LIM-03 signing key custody is closed.
- [ ] LIM-04 QR + real Wi-Fi pairing is verified on two devices.
- [ ] LIM-06/07 process death + Doze/background sync are verified.
- [ ] LIM-08 Windows install/upgrade/uninstall is verified.
- [ ] A rollback contact and artifact withdrawal procedure exist.
- [ ] Pilot users are told the host must stay open and there is no cloud backup.
- [ ] Support can collect an app log without exposing document bytes or tokens.

Commercial release additionally requires all P1/P2 items in
`KNOWN_LIMITATIONS.md` to be closed or explicitly accepted, plus store/legal
review.

---

## 10. Sign-off

| Role | Name | Decision | Date |
|---|---|---|---|
| Product owner | — | — | — |
| Release manager | — | — | — |
| QA lead | — | — | — |
| Security reviewer | — | — | — |
| Engineering lead | — | — | — |

**Current release recommendation:** **NO-GO for unrestricted commercial
release.** The candidate is suitable only for internal evaluation until the
unchecked P1 gates above are closed and signed artifacts are produced.
