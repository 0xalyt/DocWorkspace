# DocWorkspace — Implementation Status

**Date:** 4 December 2026
**Purpose:** the honest record of what has actually been changed and verified during the transformation, what has not, and what remains. Every claim names its evidence.

---

## 1. Where this stands in one paragraph

Five commits landed on a repository that previously had no version control: the tree is under git with a baseline that still contains everything removed, signing material is out of the tree, reconciliation no longer re-reads the whole workspace, one version policy governs every save path, Android compiles and targets API 36 and exports its Room schema, the webview has a Content-Security-Policy, the host prefers a post-quantum hybrid key exchange, closing the window no longer kills the workspace, the app can start at sign-in and cannot run twice, and a dead network call was removed from the conflict path. The measured effect of the largest change is a 95 % reduction in the cost of a reconciliation pass. The remaining phases — organise-from-the-phone, a changes endpoint, discovery, the interface system, and everything commercial — are not started.

---

## 2. Commits

| # | Commit | Scope |
|---|---|---|
| 1 | `06f1d11` | Baseline: 405 files under version control, build output and secrets excluded |
| 2 | `950076c` | Phase 0: signing material out of the tree, 29 scratch artefacts removed |
| 3 | `5fecbb7` | Reconciliation by metadata; one version policy; dead code removed |
| 4 | `efa9ab5` | Post-quantum key exchange preferred; CSP enforced; unused Tailwind removed; Android API 36 + exported schema |
| 5 | `8c0b68b` | Tray, close-to-tray, explicit Quit; redundant health call removed |
| 6 | `026ca28` | Start at sign-in; single-instance guard; Settings switch |

---

## 3. What was verified, and how

| Check | Command | Result |
|---|---|---|
| Host tests | `cargo test --release` | **13 passed, 0 failed, 2 ignored**, zero warnings |
| Post-quantum preference | `cargo test --release` → `server::pq_tests` | **`post_quantum_group_is_preferred ... ok`** |
| Host performance | `perf_host_baseline -- --ignored` | warm scan **58.49 ms** on 1,501 unchanged files, **zero content reads** |
| Typecheck | `npx tsc --noEmit` | exit 0 |
| Frontend tests | `npx vitest run` | **25 / 25** |
| Frontend build | `npm run build` | exit 0 |
| Android unit tests | `gradlew testDebugUnitTest` | **134 tests, 0 failures** |
| Android release config | same build | `compileSdk 36`, `targetSdk 36`, schema at `app/schemas/…/5.json` |
| Windows release build | `cargo build --release` | exit 0, 3m 30s |
| Signing material | `ls apps/android/keystore*` | absent from the tree |

### Measured improvement

```
                    before      after
cold scan (1,501)   4,274 ms    2,324 ms
warm scan (1,501)   1,128 ms       58 ms   <- unchanged tree, zero content reads
```

The cold figure also fell because per-file `canonicalize` calls were removed from the walk; the warm figure is the one that matters, because that pass runs every sixty seconds.

---

## 4. What changed, in product terms

### The workspace survives the window

Closing the window hides it. A tray icon shows the workspace is still available, restores the window on a left click or **Open DocWorkspace**, and offers **Quit DocWorkspace** which actually stops the host. If an edit is unsaved, the save dialog still appears first and the copy now explains that the app keeps running. A second launch focuses the first instead of starting a rival host.

**Unverified:** the tray menu, the restore-on-click behaviour and the hide-instead-of-close path have not been exercised in a running window — only compiled. This is the single most important thing to try by hand (§6).

### The workspace comes back after a restart

Settings now has **Keeping the workspace available → Start when I sign in**. The switch reports what Windows recorded, not what was clicked, and the commands read the state back from the OS.

**Unverified:** enabling it writes a real autostart entry on this machine; the toggle round trip has not been run.

### The workspace stops re-reading itself

A file whose size and modification time already match the index is no longer opened. Two exceptions keep it honest: a file with no stored version is read once so an upgraded database can backfill a snapshot, and a file above the 8 MiB snapshot ceiling is not forced through that path because it could never gain a version. A regression test pins the decision.

Trade-off, deliberate: a change made by another program that preserves the modification time is not noticed until the file is read or written. That is the same guarantee every metadata-based synchroniser makes, and both write paths already verify content before replacing it.

### One rule for version history

A save used to copy the previous file whatever its size, and to copy it again even when that exact content was already stored. Twenty saves of a 500 MB document could cost 10 GB while a scan of the same document stored nothing. The save path now shares the scan path's ceiling, its retention count and its duplicate check.

### The phone cannot lose a decision to a health check

`keepMine` made a `health()` request after the conflict had already been resolved, and the result was discarded. If that request failed, a completed choice surfaced as an error. It is gone.

### Crypto and the webview

- The host now prefers `X25519MLKEM768`; clients without ML-KEM still connect over X25519, so no flag day and no certificate change.
- The webview has a real CSP instead of `null`. `devCsp` stays permissive so hot reload keeps working.

**Unverified:** the CSP has not been exercised in a packaged window. If a directive is wrong, the window would render blank — which is why §6 starts there.

### Android can be submitted

`compileSdk`/`targetSdk` 36 with AGP 8.13.2 and Gradle 8.14.3, Room exports its schema, `versionCode` moves to 2, and the release signing config reads from the environment or `~/.docworkspace-signing` and **fails loudly** when neither exists.

---

## 5. What remains

| Phase | Item | State |
|---|---|---|
| P1 | Migration test from a real v4 database | Schema now exported; the v4 schema file still has to be generated from the last released build before a true upgrade test can exist |
| P2 | mDNS discovery, editable address | Not started |
| P2 | Honest connection states (Live / Away / **the Computer app is closed**) | Not started |
| P2 | State-aware onboarding copy | Not started |
| P3 | Rename / move / delete from the phone | Not started |
| P3 | Path identity so a PC rename stops duplicating a kept share | Not started |
| P3 | Conflict screen that explains the conflict | Not started |
| P4 | `GET /v1/changes` + cursor; one `OkHttpClient`; N+1 removal | Not started |
| P4 | Chunked/resumable transfer above 64 MiB | Implemented for Android downloads; binary imports and replacements above 40 MiB are also resumable |
| P5 | One token source + generated CSS/Compose | Not started |
| P5 | Monolith decomposition; Windows material; Android spring motion | Not started |
| P5 | WCAG 2.2 AA measured, 200 % text, Narrator/TalkBack, localisation | Not started |
| P6 | Per-source rate limits; `/v1/health` minimal disclosure; typed error codes | Not started |
| P6 | Log file + diagnostics export; dependency audit gate in CI | Not started |
| P6 | Pin scheme tagging and rotation without re-pairing | Not started |
| P7 | Authenticode, Play signing, updater, licence, EULA, store listing | Not started |

---

## 6. Try these by hand (in this order)

The build succeeds, but four things were changed that a compiler cannot judge.

1. **Launch the app** (`npm run tauri dev` or the built `app.exe`).
   - If the window is blank, the CSP is too strict: report it and the console output before anything else.
   - Expect the normal interface.
2. **Close the window.** It should disappear and the tray icon should remain; the tray tooltip should say the workspace is available.
   - Click the tray icon: the window returns.
   - Right-click → **Quit DocWorkspace**: the process stops.
3. **Open Settings → Keeping the workspace available.** Turn "Start when I sign in" on, close Settings, reopen it: the switch should still read On. Turn it off again if you do not want an autostart entry.
4. **Launch the app a second time.** The existing window should come to the front; no second process should stay running.
5. **With the window closed**, open a document on the phone. It should work — this is the change that makes the product's promise true.

If any of these misbehave, the previous behaviour is one commit away (`git revert 8c0b68b` or `026ca28`).

---

## 7. Still to prove before any release

- Room migration on a real device over an existing v4 database.
- Tray and autostart behaviour on Windows 10 as well as 11.
- CSP in the packaged build.
- Everything Android: no device run has happened in this transformation, so all 134 passing tests remain JVM tests.
- A capillary check of the new version policy: that a large file is honestly reported as not restorable rather than silently unprotected. The UI copy for that state does not exist yet.
