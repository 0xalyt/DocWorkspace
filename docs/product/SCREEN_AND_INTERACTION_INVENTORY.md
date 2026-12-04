# DocWorkspace — Screen and Interaction Inventory

**Date:** 4 December 2026
**Method:** every screen read in source and mapped to its real states. No device run and no packaged-window run this date, so anything marked *unobserved* is a source-derived expectation, not a sighting.

**Legend.** *Regions* = persistent layout areas. *States* = empty / loading / partial / error / offline / read-only as the screen actually implements them. *Issue* = what the transformation must fix. *Target* = the required end state.

---

## Part 1 — Windows (Tauri + React)

**Shell:** `App.tsx` (472 lines). Fixed left rail (248 px, 76 px ≤1180 px), content area, toast host, guard dialog host. 5 destinations, `Ctrl+1…5`. Window 1320×860 default, min 720×520.

| Element | Today | Issue | Target |
|---|---|---|---|
| Rail brand | 30 px mark + "DocWorkspace" + "Windows host" | "Windows host" is engineer language; the name is not set as a wordmark | Mark + wordmark lockup; subtitle becomes the Computer's name |
| Rail nav | 5 items, conflict count badge on Activity | Badge only counts conflicts, not pending edits | Badges for Needs you (conflicts + failed ops), with the same vocabulary as the phone |
| Rail foot | Sync status button: "Sharing over Wi-Fi" + address, click → Settings | Two states only (online / starting); no "Away", no tray explanation | Three states; address behind the click, not in the label |
| Toast host | Bottom-right, pause on hover/focus, lifetime bar, 5 s | Good | Keep; add a "Details" action for anything actionable |
| Guard dialog | Save / Keep editing / Discard, focus trapped, Escape = safe answer, native close hooked | Good | Keep exactly |

### W1 — Overview (`Home.tsx`, 266 lines)

- **Purpose:** is the workspace healthy, and what should I do next.
- **Regions:** greeting + workspace summary, sync card, setup checklist, recent documents, quick actions.
- **States:** no share → checklist; share + no device → pair prompt; complete → summary. Error: none (silent failure of `refresh`).
- **Actions:** navigate to Files/Devices/Settings; open a recent document.
- **Issue:** three competing primary actions in the first viewport; the checklist's third step completes on *indexed*, not opened; `refresh()` swallows errors so a broken host looks like an empty one.
- **Target:** one primary action, derived from real state. Summary = Computer name, Live/Away, documents available, phones paired, "needs you" count. A failed refresh must say so.

### W2 — Files (`Browse.tsx`, 1,814 lines)

- **Purpose:** find, inspect and act on documents in the workspace.
- **Regions:** toolbar (root chips, breadcrumb, search with `Ctrl+F`, type filter, sort, view switch, refresh, create), table/cards, details pane, selection bar, context menu, dialogs (rename, move, delete, create).
- **States:** empty share, empty folder, loading skeleton, filtered-to-nothing, missing rows, host-deleted rows, read-only (View) share, paused share, scan in progress, 5,000-entry truncation.
- **Actions:** open, reveal, open externally, rename, move, delete, multi-select, copy path, add/remove share, pause, per-device grants.
- **Shortcuts:** `Ctrl+F` search, `Escape` clear/close, `Enter` open, arrow traversal, `Ctrl+A` select all, `Delete`, `F2` rename (context menu equivalent).
- **Accessibility:** `role="row"` semantics, `aria-current`, focus restoration, ring inside clipped rows.
- **Issue:** a single 1,814-line component (T-04); no drag-and-drop; no bulk rename; no virtualisation for 2,000 rows; markdown files open as plain text (R-203); "Create" is absent although the phone can create.
- **Target:** split into `browse/` modules (list in `MASTER_TRANSFORMATION_PLAN.md` §15.9); virtualise beyond 200 rows; add create + drag-and-drop + bulk rename; scoped search across the share.

### W3 — Editor (`Editor.tsx`, 460 lines, overlay)

- **Purpose:** read and change one document without losing it.
- **Regions:** header (name, path, dirty state, close), toolbar (save, formatting for MD/JSON), body textarea, footer (counts, line:col, revision).
- **States:** clean, dirty, saving, saved, conflict, error, read-only, loading, missing-on-disk.
- **Actions:** type, save (`Ctrl+S`), close (guarded), open externally, reveal.
- **Issue:** a textarea is not a document experience in 2026 — no Markdown preview, no syntax affordance, 43 ms to paint 200k characters, no find/replace parity with the phone; the title is not distinguishable from the file list when both are open (U14).
- **Target:** a real editor surface: virtualised or windowed rendering, Markdown Write/Preview, JSON format/validate, find/replace, unsaved-guard retained, and a header that names the document and the location.

### W4 — Activity (`Activity.tsx`, 373 lines)

- **Purpose:** what happened, to which document, from which device.
- **Regions:** pending operations, recent operations, conflicts needing review.
- **States:** empty, loading, per-row state chips, error rows.
- **Actions:** open the affected document, resolve a conflict.
- **Issue:** capped at 20; no filter; no export; no timestamps grouping; 15 s polling.
- **Target:** filter by device/document/outcome, date grouping, export to a text file, and a link into the document for every row.

### W5 — Devices (`Devices.tsx`, 481 lines)

- **Purpose:** pair, revoke, and grant.
- **Regions:** pairing session (QR + code + manual details), device list with state and last contact, per-device share grants, revoke dialog.
- **States:** no device, pairing active (with countdown), expired, locked out, revoked rows.
- **Issue:** connection state inferred from the last request, so an idle phone reads "not seen recently"; no "why" on a revoked row; QR path never driven end to end.
- **Target:** states named Live / Away / Last seen <relative>; revoke explains the consequence; pairing states are explicit (code valid for 4:57, then "new code").

### W6 — Settings (`Settings.tsx`, 920 lines)

- **Purpose:** configure the workspace and the app.
- **Regions:** appearance, workspace shares (add/remove/pause/recursive/grants), storage figures, connection (port, address), recovery/diagnostics, about.
- **States:** per-share validation errors, overlap warnings, storage totals.
- **Issue:** 920 lines mixing user settings with diagnostics; no version string; no diagnostics export; `backups_bytes` is a sum, not a disk figure; per-device grants duplicate the Devices screen.
- **Target:** split into *Settings* (appearance, behaviour, about) and *Workspace* (shares, storage, diagnostics) — or keep one screen but group by intent and move diagnostics to a labelled "Advanced" section with an export button.

---

## Part 2 — Android (Compose)

**Shell:** `App.kt` (472 lines). Three top-level states: no host → Onboarding; editing → Editor; otherwise MainShell with 5 destinations. Phone: bottom bar (floating capsule). ≥600 dp: navigation rail. ≥1000 dp: two-pane Browse. Edge-to-edge with `safeDrawingPadding`.

| Element | Today | Issue | Target |
|---|---|---|---|
| Bottom bar | Floating capsule, 5 items, badges, haptic tick on change | Good; caps label at one line | Keep; verify at 320 dp and 200 % text |
| Rail | Logo + 5 items + sync icon + status dot + word | "Live / Checking / Away" is only on the rail, not phone | Same three words everywhere; status reachable on phones too |
| Badges | Repository badges on Offline/Conflicts | Counts without labels for a reader | "3 waiting" announced, not "3" |
| Tab transition | Directional slide + fade, single tween curve | No spatial/effects distinction (V5) | Springs per MD3 Expressive (§DESIGN_RESEARCH) |

### A1 — Onboarding (`OnboardingScreen.kt`, 830 lines)

- **Purpose:** pair a phone to a Computer for the first time.
- **Regions:** welcome illustration, steps (install → find → pair), QR scanner, manual entry, "Ready" state.
- **States:** welcome, scanning, camera denied, code invalid, code expired, locked out, connecting, ready, failure.
- **Issue:** the welcome art depicts a paired, saved document before pairing exists; the Ready screen says "share a folder" even when one is shared (U3); 830 lines for one flow.
- **Target:** state-driven copy; illustration labelled as illustration; the Ready screen names the Computer and the share it can see; a "Try it" action that opens a document.

### A2 — Home (`HomeScreen.kt`, 586 lines)

- **Purpose:** orientation and the next action.
- **Regions:** greeting, connection strip, at-a-glance counts (waiting, to review, offline), recent documents, kept shares, primary action.
- **States:** empty, connected, away, syncing, needs attention.
- **Issue:** a zero "to review" count is unexplained; counts are not tappable everywhere they look tappable; no per-share state.
- **Target:** every count opens its list; one primary action; a per-share row showing `N of M local, last checked HH:MM`.

### A3 — Files (`BrowseScreen.kt`, 1,547 lines)

- **Purpose:** find and act on a document.
- **Regions:** top bar (share/root, breadcrumb, search, sort), list, pending-creation rows, create FAB/sheet, details sheet, selection.
- **States:** empty folder, loading, error, offline, filtered empty, truncated inventory, pending item, missing item, read-only.
- **Actions:** open, create file/folder, pin, download, view details, open externally, retry/discard a pending item.
- **Issue:** create is the only organise action (U4); no rename/move/delete; no destination picker; no multi-select; search is folder-scoped only; 1,547 lines.
- **Target:** long-press → selection → actions (rename, move, delete, pin, download); a real folder picker for move/create; search scoped to the share; split into `browse/` modules.

### A4 — Editor (`EditorScreen.kt`, 1,512 lines)

- **Purpose:** edit and save one document.
- **Regions:** header (name, location, editability, save state), toolbar (find, undo/redo, MD switch, JSON actions), body, footer (counts, position).
- **States:** clean, dirty, journaling, sending, saved-on-Computer, saved-on-phone-only, conflict, needs attention, read-only, too-large, error.
- **Actions:** type, find/replace, undo/redo, format, preview, save/close, retry.
- **Issue:** no per-document retry surfaced in the editor (U-Android); 1.5 MB cap unexplained until it blocks; 1,512 lines; save-state ladder exists but is not the same vocabulary as Windows.
- **Target:** one shared five-state vocabulary across platforms; retry beside the state; the limit stated on open; split into `editor/` modules.

### A5 — Offline (`OfflineScreen.kt`, 378 lines)

- **Purpose:** what is on this phone.
- **Regions:** filter (pinned / kept / drafts), list, storage line, sync action.
- **States:** empty, partial download, pinned, mirrored, failed, pending upload.
- **Issue:** flat list, no grouping, mirrored files indistinguishable from pinned (U8, G-12); a 5,000-file share is 5,000 rows.
- **Target:** group by share and by state; one model ("on this phone" vs "kept from <share>"); counts per group; bulk "remove from this phone".

### A6 — Conflicts (`ConflictsScreen.kt`, 369 lines)

- **Purpose:** decide what to keep when both sides changed.
- **Regions:** conflict card list, per-conflict detail, three decision actions, resulting-files summary.
- **States:** none, pending, resolving, resolved, failed.
- **Issue:** dialog copy repeats the title; no diff; no "when/where" context (U5).
- **Target:** a per-conflict screen with a text diff for text formats, timestamps and device names, and outcomes stated in words ("your version becomes the file; the Computer's copy is saved as …").

### A7 — Settings (`SettingsScreen.kt`, 417 lines) and Storage (`StorageScreen.kt`, 371 lines)

- **Purpose:** configure, inspect, and repair.
- **Regions:** connection (address, fingerprint, unpair), sync (interval, details, issues), storage (breakdown, quota), appearance, about.
- **States:** disconnected, syncing, per-category storage, error.
- **Issue:** "Sync details" exposes a diagnostic surface to a normal user; no version string visible; no export; storage figure derived from rows.
- **Target:** plain-language groups; "Sync details" behind Advanced; version + build + "copy diagnostics".

### A8 — Sheets

| Sheet | Purpose | Issue | Target |
|---|---|---|---|
| `CreateSheet.kt` (281) | Create a file or folder with any name/extension | No destination picker; binary formats created empty | Destination row; honest note for binary formats |
| `MirrorSheet.kt` (456) | Keep a whole share offline, with cost stated first | Skips are counted, not listed; KEEP semantics soft | Reasons list; "kept current while open, checked every 15 min" stated |
| Details | Metadata, capability, actions | No "why read-only" | Add the reason and the disk location |

---

## Part 3 — Cross-platform interaction contract

Both apps must use **one vocabulary, one state model, one motion catalogue**. Today they do not.

| Concept | Windows today | Android today | Required |
|---|---|---|---|
| Connection | "Sharing over Wi-Fi" / "Server starting" | "Live" / "Checking" / "Away" | **Live · Away · Needs you** |
| Save state | "Saved", "Saving…", conflict notice | `Saved on Windows` ladder | **Saved on the Computer · Sending… · Waiting for the Computer · Needs your decision · Saved on this phone only** |
| Document naming | "document" | "document" | Keep |
| The PC | "Windows host", "server", "your PC" | "your PC" | **the Computer** |
| The phone | "phone", "device" | — | **the Phone** |
| A share | "root", "folder", "share" | "share" | **Share** |
| Conflict | "Needs review" | "Resolve" | **Needs your decision** |

### Interaction invariants (must hold on both)

1. A destructive action always names the thing and the consequence.
2. Nothing is deleted without a recoverable copy, or an explicit statement that there will not be one.
3. Any state that blocks the user says what to do next, in one sentence.
4. A state never changes silently; every change is announced to assistive technology.
5. Escape / back closes the top layer only, and never discards work.
6. Focus returns to the element that opened any overlay.
7. No primary action is gated behind an animation.
8. Motion is disabled, never merely shortened, under `prefers-reduced-motion` / animator scale 0.
