# DocWorkspace — Phase 3 product and UX redesign

> **Superseded — 4 December 2026.** This interface document was written before the
> interface was rebuilt. The current authority is `docs/design/SCREEN_DESIGN_SPECIFICATION.md`. This file is kept
> for history: it is not wrong about the plan, but it no longer describes the build.
> See `docs/INDEX.md` for what is authoritative.

Implemented 2026-11-29. This document describes the experience that now exists in
`apps/android` and `apps/windows`; it is not a proposal. The state machine,
pairing, TLS pinning and sync protocol were kept. What changed is the information
architecture, first run, the landing screen, the vocabulary around status and the
route a person takes from "installed" to "editing every day".

## 1. What the product is, in one screen

DocWorkspace connects one Windows PC to one or more Android phones over the local
network. The PC owns the files and serves approved folders. The phone opens and
edits supported text documents, keeps copies for offline work, and sends changes
back. A change is only called saved on the PC after the PC confirms it. There is
no account and no cloud.

The first screen now says this with a small, real product picture: a PC folder
list, a paired-over-Wi-Fi line, and a phone row whose edit is explicitly
`WAITING`. No abstract illustration and no carousel.

## 2. Principles used for every decision

1. **Status before inventory.** A person opens the app to know whether their work
   is safe and what needs them, not to admire a file count. Home leads with one
   sentence and one next action.
2. **One true sentence.** `Everything is in step` is only shown when the PC is
   reachable and nothing is queued or conflicted. Otherwise the screen names the
   strongest true condition: conflict → failure → pause → checking → unreachable →
   pending → calm.
3. **Progressive disclosure.** Permissions and explanations appear at the moment
   they matter. The camera is requested only after tapping the scanner, with a
   rationale first. Folder access is a PC-side action, explained when the phone
   has no roots.
4. **Resumable, never repetitive.** First run is three steps persisted after each
   move. A paired device never sees onboarding again. A user who left during
   pairing resumes at pairing, not at the welcome page.
5. **No false success.** Pending work, unknown outcomes, conflicts and pauses are
   distinct states with distinct copy. The UI never turns an unconfirmed write
   into "saved".
6. **The PC is the original.** Every trust line names where the bytes live and
   what revocation does.

## 3. Navigation architecture

### Windows

```
Overview   Files   Activity   Devices   Settings        Ctrl+1…5
   │         │         │          │          │
   │         └─ document workspace (child of Files, not a destination)
   │                    │
   └─ setup checklist, health, recents, attention
```

- `Overview` is the default destination. Five peer destinations, defined once in
  `src/navigation.ts`; the rail and the shortcuts read the same array.
- Opening a document still replaces the Files content and returns there. A
  document is work, not a place.
- The rail is the desktop model: persistent, keyboard reachable, with badges for
  review work.

### Android

```
Home   Files   Review   Offline   Settings
 │       │        │        │         └─ Storage (child, hidden from the bars)
 │       │        │        └─ offline copies + owed edits
 │       │        └─ conflicts requiring a decision
 │       └─ workspace, search, create, open
 └─ status, recents, pending actions, workspace and next step
```

- `Home` is the first and default tab. `Tab.STORAGE` exists but is
  `visible = false`; both the bottom bar and the ≥600 dp rail filter on that flag.
- Storage is reached from Settings and returns with an explicit `Done` action.
  This removes a whole settings concern from 20 % of the primary navigation.
- `Review` is used for conflicts, so the tab answers "is anything wrong?" rather
  than naming a technical object.
- Tab badges remain: pending on Offline, conflicts on Review. Home itself does not
  need a badge because it states both in words.

## 4. First run

```
Launch with no host
        │
        ▼
┌──────────────────────┐      already has a code
│ WELCOME              │────────────────────────┐
│ product picture      │                        │
│ "Connect my PC"      │                        │
└──────────┬───────────┘                        │
           ▼                                    ▼
┌──────────────────────────────────────────────────────┐
│ CONNECT                                              │
│ scan QR  ── camera rationale only when tapped        │
│ manual: address + 6-digit code + pinned fingerprint  │
│ errors: camera, malformed QR, expired code, identity,│
│         unreachable, revoked — each with next step   │
└──────────┬───────────────────────────────────────────┘
           │ PC issues token; certificate pinned
           ▼
┌──────────────────────────────────────────────────────┐
│ READY                                                │
│ "Connected to <PC>" + verified key prefix            │
│ next: share a folder → open a document → watch sync  │
│ [Open my workspace]                                  │
└──────────┬───────────────────────────────────────────┘
           ▼
         HOME (permanent)
```

Rules:

- `onboarding_step` is written on every transition (`welcome`, `connect`,
  `ready`, `done`). `intro_done` remains the completion flag.
- `OnboardingFlow.resume(stored, hasHost, introDone)` owns the decision:
  - host present → done, regardless of stored step;
  - `connect` → connect;
  - `ready` without a host → connect (a token was never issued, so never show a
    false success page);
  - otherwise welcome only on a genuinely fresh install.
- The old two-page introduction and the separate "How it fits together" page are
  gone. The product picture replaces the explanation.
- Pairing remains a real handshake. No convenience token, no skipped fingerprint.
- The PC-side folder grant is deliberately not requested during onboarding. It
  happens on the PC when the user chooses what to share; READY and Home explain
  that boundary instead of pretending the phone can grant it.

## 5. Pairing journey

| Concern | Behaviour |
| --- | --- |
| QR | `ScanContract` on Android; the QR payload carries address, code and fingerprint. Scanning submits immediately. |
| Manual | Address, six digits, 64-hex fingerprint. Fingerprint accepts groups/spaces/dashes; the code field is digits-only. |
| Verification | The phone pins the PC certificate during pairing. READY shows a short verified-key fingerprint; Windows Devices shows the full fingerprint and copy buttons. |
| Expiry | Host sessions last five minutes and are deleted when expired. The phone copy says codes expire after five minutes; an expired code maps to a specific failure with "scan a new code". |
| Network failure | `HostFailure` distinguishes unreachable, timeout, TLS identity, unauthorized, revoked and contract mismatch. Each banner has cause, next step and a retry or re-scan action. |
| Connection state | Home distinguishes checking, reachable and unreachable. A rejected op never masquerades as a network outage. |
| Device identity | The PC names the device and lists paired phones with last seen; the phone shows the PC name and key. |
| Revocation | Windows Devices revokes; Android receives an unauthorized/revoked failure and returns to pairing. Unpair on the phone deletes local credentials and cached state only after confirmation. |
| Discovery | Not added. There is still no mDNS responder/browser, so pairing is QR or manual with the address shown on the PC. This is a known gap, not an implied feature. |

## 6. Home

### Android

`HomeScreen` loads roots, recent cache entries, per-entry states, pinned count and
sync issues. It reloads when the connection, last sync, pending count or conflict
count changes.

Sections, in order:

1. **Header:** `Home`, `<PC name> · connected / checking connection / not reachable`,
   sync action.
2. **Status card:** one sentence from `HomeSummary`, a body sentence, and a
   primary action chosen by the condition:
   - conflict → `Review`
   - failed/unknown work → `Sync details`
   - paused → `Sync details`
   - unreachable → `Sync now`
   - queued work → `Sync now`
   - calm → `Open Files`
3. **Needs you:** only when conflicts or failed/unknown operations exist. Rows
   name the document and route to Review or Settings. No duplicate decision UI.
4. **Setup card:** only when no folder is shared. Says exactly where to do it on
   the PC and offers `I've shared a folder` (re-check + sync) and `Open Files`.
5. **Continue:** up to six recently opened documents, derived from
   `cache_entries.lastAccess`, which is now touched whenever a document is
   opened. Parent folder and the real `StatusPill` state are visible. Text
   documents on editable shares reopen directly; other formats route to Files
   with an explanation instead of failing silently.
6. **Ready offline:** only when pinned copies exist; opens Offline.
7. **Workspace:** shared-folder and document counts; opens Files.
8. **Trust footer:** the PC is the original, no account, no cloud.

Empty recents are an invitation (`Browse your files`), not a statistic.

### Windows

`Overview` uses host/workspace/device data already refreshed by the shell, plus
the new `recent_files` command (indexed files, newest `updated_at` first).

1. **Header:** what the PC is for, and `Open Files`.
2. **Hero:** server readiness, the LAN address, and four facts: shared folders,
   documents, paired phones, changes in flight. Actions: manage/share a folder,
   pair/manage phones, Activity.
3. **Attention banners:** conflicts first, then pending writes. Each routes to
   Activity and explains that nothing was discarded.
4. **Setup checklist:** three observed steps — share a folder, pair a phone, open
   a document. Progress is derived from real counts; unknown device data is not
   treated as "paired". Each incomplete step links to the place that completes it.
5. **Recently changed:** up to six indexed documents with root, size and time;
   opens the same document workspace used from Files.
6. **Footer:** originals stay on the PC; the phone waits for confirmation.

The checklist is the Windows first impression when no folder exists, so the empty
Files table is no longer the first thing a new install shows.

## 7. Document discovery

The existing Browse surfaces already had search, format filter, sort, breadcrumbs,
root chips, details, offline pinning and honest last-known-listing behaviour. The
Phase 3 changes keep that and fix the entry into it:

- `Files` is the second tab, no longer the ambiguous `Browse`.
- Home's Continue list provides a direct route to recent work without navigating
  a folder tree.
- The Home workspace row states how many folders and documents exist before the
  user enters Files.
- Opening from Home preserves the Browse location; returning from the editor
  preserves folder, search, filter and sort.
- Unsupported formats still open in the system viewer with a specific message if
  no viewer exists; missing files explain that the PC moved or deleted them;
  view-only shares say the PC will refuse edits; oversized text explains the
  editable limit and offers the external viewer.
- Search/filter empty states distinguish "nothing matches" from "folder empty"
  and offer the correct reset action.

Not added: rename/move/delete, folder-level offline preparation, multi-select.
These remain listed in the ledger rather than half-implemented.

## 8. Open → edit → save → confirm

```
tap document
   │
   ├─ already local? ── yes ──► open editor
   │
   └─ no ─► download + verify ─► open editor
                                │
                                ▼
                     edit (journal-first autosave)
                                │
                     ┌──────────┴───────────┐
                     │ draft + outbox op    │
                     │ visible as:          │
                     │ Saved locally /      │
                     │ Waiting for PC /     │
                     │ Paused / Unknown     │
                     └──────────┬───────────┘
                                │ PC reachable
                                ▼
                     push op → PC commits → read back
                                │
                     ┌──────────┴───────────┐
                     │ Reconciled with host │
                     │ or conflict / reject │
                     └──────────────────────┘
```

Interaction rules:

- Tapping a recent document or a Files row is the only transition needed to
  start editing; Home does not add an intermediate detail screen.
- The editor remains an overlay on the shell. Closing it returns to the tab the
  user came from, with that screen's state intact.
- The editor header names the document, its folder and PC, whether it can be
  edited, and where the text is: saved on the phone, waiting, sending,
  confirming, or saved to Windows. The full ladder is in
  `docs/design/EDITOR_WORKSPACE.md`.
- Save status lives in the editor and in Home. It is readable at a glance and
  never demands a modal for ordinary autosave.
- Conflict and rejection are decisions, not errors to dismiss. Home routes them
  to Review/Settings; the editor keeps the local bytes.

## 9. Returning users

- Host stored → `DocWorkspaceApp` renders the shell immediately. Onboarding is not
  reachable and `intro_step` is `done`.
- Android starts on Home; Windows starts on Overview. Both show current status,
  recent work and pending actions without a welcome screen.
- Selecting a tab clears the open editor but keeps Browse's folder/search/filter
  state in the controller.
- Interrupted first run resumes at Connect (or Ready while the process still has
  the paired host). It never replays the welcome page.

## 10. Complete state coverage

| State | Where it is now stated | What the copy promises | Available action |
| --- | --- | --- | --- |
| No paired phone | Windows Overview checklist, Devices; Android first run | Pairing is required before any phone access | Pair / show QR |
| Computer unavailable | Android Home status; Browse disconnected content; Settings | Work on this phone is safe; offline copies still open | Sync now / open cached / Settings |
| Offline (no network) | Home status; Files "last known listing"; Offline tab | Nothing was lost; edits queue | Retry, read offline |
| No authorized folders | Home setup card; Windows checklist; Files empty | Only PC-side grants create access | Follow PC steps / re-check |
| Empty workspace | Files empty; Home "Nothing opened yet" | Approved formats appear after the PC scan | Refresh / browse |
| Loading | Skeleton rows on Home, Files, Activity, Overview | Work is being read, not missing | Wait; retry after error |
| No local copy | Editor download state; Files open path | The PC copy is the source | Download / retry |
| Pending sync | Home status, Offline, pills, Settings | Saved here, waiting for PC | Sync now |
| Sync failure | Home Needs you; Settings Sync details | Saved here; PC did not confirm; nothing discarded | Retry / details |
| Conflict | Home Needs you; Review; pill | Both versions kept, no auto-merge | Choose a version |
| Storage limit | Settings → Storage; download errors | Quota applies to local copies only | Free space / raise quota |
| Permission denied | `HostFailure`; View-only banner; Windows access UI | The PC refused; nothing changed | Change access on PC / re-pair |
| Unsupported format | Files row/detail; external-viewer fallback | Downloaded and verifiable; no in-app editor | Open in another app / keep offline |
| Expired authentication | Pairing failure; revocation failure | No data sent; credentials rejected | Scan a new code |
| Recovery in progress | Windows Activity startup report; Android Recovery required | Each op is real and accounted for | Retry / resolve unknown |

Every error surface uses the same structure: what happened, whether content is
safe, what to do next. Raw op ids remain support detail inside Settings, not the
first sentence.

## 11. Platform-specific behaviour

| Concern | Windows | Android |
| --- | --- | --- |
| Navigation | Persistent rail, `Ctrl+1…5`, dense overview | Thumb bottom bar / rail at ≥600 dp, five visible destinations |
| First run | Setup checklist on Overview | Product page → pairing → ready |
| Information density | Four facts, recents, checklist, actions in one viewport | One status sentence, recents, one next action per card |
| Input | Keyboard search, arrow/Enter selection, focus-trapped dialogs | 48 dp targets, camera scanner, numeric code field, IME insets |
| Reading/writing | Resizable workspace, version history | Comfortable measure, format typography, find, preview |
| Background | Host serves while the window is open | WorkManager sync + journal-first drafts |
| Conflict home | Activity | Review |

## 12. Implementation map

- Android flow logic: `core/OnboardingFlow.kt`, `core/HomeSummary.kt`.
- Android editor logic and surface: `core/EditorTools.kt`, `ui/EditorScreen.kt`,
  `ui/MarkdownPreview.kt`; behaviour spec in
  `docs/design/EDITOR_WORKSPACE.md`.
- Android screens: `ui/OnboardingScreen.kt`, `ui/HomeScreen.kt`, `ui/App.kt`,
  `ui/SettingsScreen.kt`, `ui/StorageScreen.kt`.
- Android recents: `data/Repository.kt` (`openDocument` touches `lastAccess`,
  `recentDocuments`).
- Windows navigation: `src/navigation.ts`, `src/App.tsx`, `src/types.ts`.
- Windows Overview: `src/views/Home.tsx`, styles in `src/index.css`, recents
  command in `src-tauri/src/commands.rs` registered in `lib.rs`.

## 13. Automated coverage

- Android `OnboardingFlowTest`: fresh start, interrupted connect, paired user,
  no repeated welcome, false-ready recovery, all stored steps.
- Android `HomeSummaryTest`: priority order, unreachable not calm, queued vs
  failed, paused, failure outranks connection, calm includes last check.
- Android `NavigationTest`: Home first, exact visible order, Storage hidden,
  readable labels.
- Android `EditorToolsTest`: find/replace offsets, counts, line/column, Markdown
  edits, undo/redo bounds, JSON validation and formatting.
- Windows `navigation.test.ts`: tab order, Ctrl+1/Ctrl+5 mapping, out-of-range
  rejection, shortcut follows the array, setup checklist truth table and
  unknown-device handling.

Current results: Android 119/119 unit tests (14 result files), Windows 17/17
Vitest tests, Rust 10/10 and host E2E 57/57. Commands and artifact sizes are in
`docs/EXECUTION_LOG.md`; environment limits are repeated below.

## 14. Deliberate non-goals and remaining gaps

- **mDNS discovery** is still absent. QR/manual pairing is the whole supported
  path; the UI does not claim automatic discovery.
- **Remote access** still requires a network path the user supplies (VPN/tailnet
  or a secured forward). No relay was added.
- **Conflict diff** remains a choice between two versions, not a text diff.
- **Rename/move/delete** remain absent; create is the only write-side file
  management operation.
- **No Android device/emulator** was available. Compose screens compile and their
  state logic is unit-tested, but layout, TalkBack and gesture behaviour were not
  observed. This is the largest remaining evidence gap.
