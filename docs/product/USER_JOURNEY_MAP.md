# DocWorkspace — User Journey Map

**Date:** 4 December 2026
**Purpose:** describe the product as a sequence of human intentions, not screens. Each journey records what the product does today (from source), what it makes the user feel, where it fails, and what the target experience must be.

Notation: **[today]** is verified or source-derived behaviour; **[target]** is the required behaviour after the transformation. Cost is expressed in user effort, not engineering effort.

---

## J0 — Choosing the product

| Stage | What happens today | What the user needs |
|---|---|---|
| Encounter | No store listing, no download page, no licence, no price | A one-sentence reason to trust it: "your files never leave your devices" |
| Decide | MSI is unsigned → SmartScreen "Unknown publisher" | A signed installer and a publisher name they can recognise |
| Install | MSI or portable EXE; no autostart offered | An install that explains it will keep running in the background |

**Failure mode [today]:** the first signal a user gets from Windows is a security warning about an unknown publisher, on a product whose entire pitch is trust. That is the worst possible first impression, and it is fixed by a certificate, not by design.

**Target:** signed installer; a welcome that states the three promises and asks one question ("which folder holds your documents?").

---

## J1 — First launch on Windows

| Step | Today | Feeling | Target |
|---|---|---|---|
| Launch | Window opens (1320×860) with a rail: Overview, Files, Activity, Devices, Settings | "Where do I start?" | Overview leads with the one action that matters: **Choose a folder** |
| Empty state | Setup checklist of three steps, derived from real counts | Reasonable, but abstract | Step 1 is a button, not a description; the checklist disappears once complete |
| Add a folder | Native folder picker; root added; scan begins | "Is it doing something?" | Immediate row-level progress: "Indexed 1,204 of 3,880"; scan shown in the rail status |
| Wait | First scan is synchronous-ish; no progress until it ends | Uncertainty | Progress with a cancelling-safe state; documents usable as they are indexed |
| Success | Documents appear; checklist ticks | Relief | A single confirmation that names what happened: "3,880 documents are now available to your phone" |

**[today] defect:** the third checklist step ("Add documents") marks complete when documents are *indexed*, not opened. The user can finish onboarding without ever having proven the product works.

---

## J2 — Pairing a phone

| Step | Today | Feeling | Target |
|---|---|---|---|
| Discover the need | Overview says "Pair your phone" | Clear | Same |
| Open Devices | QR code + a manual address/code/fingerprint block | Slightly technical | QR dominates; the manual block is behind "Can't scan?" |
| Install the app | APK must be side-loaded | Friction, distrust | Play Store link, or a QR that opens it |
| Scan | Camera path never driven on hardware | Unknown | Works first time, with a torch and a framed scan area |
| Connect | Pin verified; token stored | — | A single "Connected" moment that names the phone and the PC |
| Fail (wrong network) | Generic failure | Blame | "This phone is on a different Wi-Fi than GARVD-DESKTOP" |
| Fail (expired code) | Says the code expired | Fine | Fine, but offer a one-tap new code |

**Failure mode [today]:** the manual path requires typing a 64-character fingerprint. It is a fallback that exists because discovery does not exist. With mDNS it becomes unnecessary in the common case.

---

## J3 — First successful document

| Step | Today | Feeling | Target |
|---|---|---|---|
| See the library | Home summary + Files with breadcrumbs | "It's my folder" | Same, with the root folders named as the user knows them |
| Open a document | Taps; editor loads | — | Under 300 ms for a 100 KB document on a mid-range phone |
| Read | Real typography, correct insets | Trust | Same; the text must be the best-rendered thing in the app |
| Edit | Keyboard opens, caret scrolls into view | — | No layout jump; the title stays visible; save state visible |
| Save | Debounced autosave, journal first | "Did it save?" | An unambiguous state: `Saved on the Computer` |
| Return | Back to Files, updated metadata | — | The row shows the new revision time |

**Moment of truth:** this is the journey that decides retention. Everything in Phase 1 exists to make the last two steps undeniable.

---

## J4 — Daily browsing

| Step | Today | Feeling | Target |
|---|---|---|---|
| Open the app | Phone: Home with a summary strip; Windows: Overview | Oriented | Both show "Live / Away" and the last sync, in the same words |
| Find a document | Local search within the open folder only | Frustration in a deep tree | Search scoped to the share, with recent and pinned as starting points |
| Navigate | Breadcrumbs and Up (both platforms) | Fine | Plus a folder jump and remembered position per share |
| Inspect | Details pane (Windows) / sheet (Android) | Fine | Add "why read-only" and "where this is on disk" |
| Act | Windows: rename/move/delete/multi-select. Phone: **none** | Asymmetry | Rename/move/delete on both, with the same confirmation copy |
| Large folder | 5,000-entry cap with honest truncation | "Where are my files?" | Paged inventory, no silent cap |

---

## J5 — Editing on the phone (the core promise)

| Step | Today | Feeling | Target |
|---|---|---|---|
| Open a 40 KB Markdown file | Editor with header, find, undo, preview | Good | Same, faster |
| Type | Debounced journal after 0.9 s | — | Journal on every pause > 150 ms and on every lifecycle event |
| Switch apps | Draft survives | Confidence | Same; the state line says `Saved on this Phone` while offline |
| Return | Text is intact | Trust | Same |
| Save | Queued op; state ladder | "Is it on the PC?" | `Sending…` → `Saved on the Computer`, or `Waiting for the Computer` with a reason |
| Kill the app | Draft survives if past the debounce | Risk | No window where typing is unprotected |
| Large document | Read-only above 1.5 MB | Frustration, unexplained | Either windowed editing, or the limit stated when the file is opened, not when saving |

**Moment of truth:** the only thing the user must never see is text they typed, gone. Today there is a 0.9 s window and no flush on `onPause`. That is Phase 1.

---

## J6 — Trusting sync

| Step | Today | Feeling | Target |
|---|---|---|---|
| Look for status | Windows rail: "Sharing over Wi-Fi · 192.168.1.4:47821". Phone: Live/Checking/Away | Partial | One shared vocabulary: **Live**, **Away**, **Needs you** |
| Understand a delay | Nothing explains why an edit has not landed | Distrust | Per-document state and a plain reason |
| Force a sync | Phone: "Sync now"; Windows: none | — | Both, plus "last checked / next check" |
| Background | WorkManager, 15 min, may be deferred for hours | Silent under-delivery | "Kept current while the app is open; checked at least every 15 minutes otherwise" — truthfully worded |
| Keep a share | Sheet states cost before downloading | Good | Plus live progress and a pause that is a pause |

---

## J7 — Working offline

| Step | Today | Feeling | Target |
|---|---|---|---|
| Lose the network | Phone shows Away | — | Away, with "your changes are safe here" |
| Open a pinned file | Works | Confidence | Same |
| Open an unpinned file | Fails | Frustration | An explicit "not on this phone" offer to download later |
| Edit offline | Queued in the outbox | Confidence | Same, with a count: "3 changes waiting" |
| Reconnect | Ops replay automatically | Relief | Same, with a confirmation naming what landed |
| Reconnect after hours | Retry exhaustion after 8 attempts → "Needs attention" | Confusion | A visible queue with Retry, not a dead end |

---

## J8 — Resolving a conflict

| Step | Today | Feeling | Target |
|---|---|---|---|
| Notice | Badge on the rail/tab | Alert | Same |
| Open | Conflicts screen with the two versions | — | A diff for text formats; a clear "this changed on the Computer at 14:32" |
| Decide | Keep mine / keep the Computer's / keep both | Uncertainty — the dialog repeats its title as the body | Three options explained in outcomes: "Your version becomes the file; the Computer's copy is kept as a backup" |
| After | Resolved; the outbox keeps the merged op | Anxiety | A confirmation that names both surviving files |

**Why this matters most:** a conflict is the moment the user is most afraid of losing work. The product's underlying behaviour is excellent here (both versions are always kept). The interface does not say so.

---

## J9 — Recovering from a mistake

| Step | Today | Feeling | Target |
|---|---|---|---|
| Delete a file on Windows | Version recorded if ≤8 MiB, then removed | — | Always restorable, or the rule stated before deleting |
| Restore | Version history → restore as a new revision | Relief | Plus a preview of what will be restored |
| Overwrite by mistake | Previous version captured on save | Safety net | Same, but the retention policy is visible and configurable |
| Host DB corrupts | Quarantined, index rebuilt; shares/devices/versions lost, silently | Bewildered | A visible notice explaining exactly what survived, with an export |
| Phone loses its cache | Re-downloads on demand | Fine | Fine |

---

## J10 — Managing devices and shares

| Step | Today | Feeling | Target |
|---|---|---|---|
| See devices | List with last-seen and grants | Good | "Live now / last seen 2 h ago", not "not seen recently" |
| Revoke | Explicit dialog, effective immediately | Confidence | Same, with a one-line consequence |
| Change permissions | View / Edit per share per device | Good | Same |
| Pause a share | Toggle | Good | Same, with the phone told why |
| Remove a share | Confirmation with counts | Good | Same |

---

## J11 — Storage, backup and settings

| Step | Today | Feeling | Target |
|---|---|---|---|
| See storage use | Phone: breakdown by cache/offline/journal/copies. Windows: data dir size | Informative | Accurate figures (today `backups_bytes` sums recorded sizes, not disk) |
| Bound backup growth | Fixed 20 versions; save path uncapped by size | Risk | One policy, a stated budget, a visible figure |
| Change appearance | Light/dark/system | Fine | Fine |
| Find version info | **Not shown anywhere** | — | Version + a "Check for updates" control |
| Get help | None | — | Diagnostics export and a support link |

---

## J12 — Leaving, upgrading, uninstalling

| Step | Today | Feeling | Target |
|---|---|---|---|
| Close the window | **The workspace dies** | Confusion, then distrust | Closes to tray, with a one-time explanation and an explicit Quit |
| Quit the app | Phone cannot connect | — | Tray tooltip and phone copy both say "the Computer app is closed" |
| Update Windows | Manual reinstall | — | Signed updater, optional, keeps data |
| Update Android | Manual APK | — | Play update |
| Uninstall Windows | Data directory remains | — | An explicit "remove my settings and backups?" question |
| Uninstall Android | Pairs are forgotten; the PC keeps a stale device row | — | The host marks it away; the user can revoke |

---

## J13 — The 5-second test (why the interface must change)

A new user, handed the phone with the app open, should answer all five in five seconds without help:

1. What is this? → "My documents from my PC."
2. Is it working? → Live / Away, in words.
3. Where are my files? → The share name they chose, at the top of Files.
4. Is my work saved? → One of five states, always visible in the editor.
5. What should I do next? → One primary action per screen, never two.

Today questions 1, 2 and 4 fail. Question 5 fails on Overview (three competing actions) and on Settings (a diagnostic surface offered to a normal user).

---

## 14. Moments of truth (ranked)

| # | Moment | Why it decides the product | Phase |
|---|---|---|---|
| 1 | Install → SmartScreen warning | Trust before first use | P7 |
| 2 | First launch → "what do I do" | Retention | P2 |
| 3 | First edit → "did it save" | The core promise | P1 |
| 4 | Close the window → phone breaks | The product's premise | P2 |
| 5 | Router reboot → pairing lost | Everyday reliability | P2 |
| 6 | Conflict → "did I lose it" | Fear of data loss | P3 |
| 7 | 1,000 documents → sync takes minutes | Scale | P4 |
| 8 | 200 % text → layout survives | Accessibility and craft | P5 |
| 9 | Update available → one click | Maturity | P7 |

---

## 15. Emotional targets

| State | Today | Target |
|---|---|---|
| First run | Curious, then uncertain | Guided, one action at a time |
| Daily open | Functional | Instant: state first, then content |
| Editing | Slightly anxious ("did it save") | Calm: the state line is always true |
| Offline | Anxious | Reassured: work is safe here, count is visible |
| Conflict | Afraid | Informed: both copies are kept, and the screen says so |
| Recovering | Lost | Confident: one screen explains what survived |
| Leaving | Confused (app dies) | Understood (it keeps running, and Quit is explicit) |
