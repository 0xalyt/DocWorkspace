# DocWorkspace — Product Requirements (recovered and current)

> **Superseded — 4 December 2026.** This requirements document was written before the
> interface was rebuilt. The current authority is `docs/product/COMPLETE_REQUIREMENTS.md`. This file is kept
> for history: it is not wrong about the plan, but it no longer describes the build.
> See `docs/INDEX.md` for what is authoritative.

**Version:** 2 — 3 December 2026. Supersedes the 28 November inventory.
**Why rewritten:** the previous version listed creation, folder creation and
offline creation as *missing*. They were implemented on 28 November and remain in
the source. A requirements document that understates the product is as dangerous
as one that overstates it, so every row below was re-derived from source during
the 3 December audit (`PRODUCT_GAP_AUDIT.md` §1 lists the runs used).

**Sources used:** `REBUILD_BRIEF.md`, `ARCHITECTURE.md`, `PROTOCOL_SPEC.md`,
`DECISIONS.md`, `DATA_LOSS_AND_RECOVERY.md`, `FILE_FORMATS_AND_STORAGE.md`,
`docs/engineering/*`, `docs/product/ONBOARDING_AND_USER_FLOWS.md`, the
`docs/release/evidence/` captures of 2 December, and the user's own statements of
intent: *work on real Windows files from Android, edit and sync them, create new
files, keep working offline, and manage them without losing work.*

Status vocabulary follows `PRODUCT_GAP_AUDIT.md` §2: **verified** ·
**unverified** · **partial** · **missing** · **broken** · **needs decision**.

---

## 0. What the product is for

DocWorkspace exists so one person can work on the documents that live on their
Windows PC from their Android phone, over their own network, without a cloud
account — and trust that nothing is lost or silently overwritten.

Three sentences define the product's identity and every requirement below:

1. **The PC holds the originals.** Android never becomes a second source of truth.
2. **Nothing is lost.** Local work is journalled before it is sent, and a
   disagreement produces two copies, never one overwritten copy.
3. **Nothing is pretended.** The phone only says work reached the PC when the PC
   said so.

---

## 1. Connection, trust and reachability

| ID | Requirement | Status | Evidence |
|---|---|---|---|
| FR-01 | Pair by six-digit code, by QR, or manually with address + code + certificate fingerprint | **unverified** | `/v1/pair`, `OnboardingScreen.kt`; host E2E 57/57 (not re-run) |
| FR-02 | Pin the PC certificate; refuse any other host even with the right name | **unverified** | `PinnedTrustManager.kt`, `identity.rs` |
| FR-03 | Trust survives restarts; revocation on the PC stops the phone | **verified** (host) / **unverified** (phone) | `_p5_e2e.log` revocation across restart |
| FR-04 | Reconnect after a network or address change | **missing** | no mDNS/NSD; stored address only |
| FR-05 | Reach the PC from outside the LAN | **needs decision** | LAN bind only; transport decision required |
| FR-06 | The host stays available while the phone is away | **missing** | closing the window ends the server |

## 2. Workspace and files

| ID | Requirement | Status | Evidence |
|---|---|---|---|
| FR-07 | Share folders or single files, recursive or flat, read-only or editable | **verified** | `index.rs`, `Settings.tsx`, host tests |
| FR-08 | Browse by folder with breadcrumbs, search, filter and sort | **unverified** | `Browse.tsx`, `BrowseScreen.kt`; 1 UI test failing on rename path |
| FR-09 | Honest capability labels for every format | **unverified** | `capability_for`, `Capabilities.kt` + tests |
| FR-10 | Open non-text formats in the platform viewer | **unverified** | `open_external`, `FileProvider` |
| FR-11 | Create a file from the phone in a chosen folder, any name, any extension | **unverified** | `ops::create`, `CreateSheet.kt`, `NewItemNameTest` |
| FR-12 | Choose the destination folder while creating | **partial** | destination = currently open folder; no picker |
| FR-13 | Any extension, Windows-safe validation, no silent overwrite | **unverified** | `ops::create` validation; unit tests |
| FR-14 | Create folders from the phone | **unverified** | `create_folder` kind; parent must exist first |
| FR-15 | **Rename, move and delete from the phone** | **missing** | no wire route; desktop-only commands |
| FR-16 | Create and edit while offline, sync later | **unverified** | outbox `create_file` + `reconcileCreate` |
| FR-17 | Edit text documents with undo/redo, find, and Markdown preview | **unverified** | `EditorScreen.kt`, `MarkdownTest` |
| FR-18 | Edit read-only when the share is View-only, without leaving the app | **verified** (Windows) | `Browse.tsx` branch, `Editor.tsx` banner |
| FR-19 | Keep 20 versions per document and restore as a new revision | **unverified** | `versions` table, `restore_version` |

## 3. Synchronisation and data safety

| ID | Requirement | Status | Evidence |
|---|---|---|---|
| FR-20 | Journal the edit before any network call | **unverified** | `FileStore.writeSynced` fsync + `DraftEntity` |
| FR-21 | Queue edits durably, survive process death, replay the same op id | **verified** (host) / **unverified** (phone) | ledger, `requeueStale`, host replay checks |
| FR-22 | Optimistic locking; a stale base is a conflict, never an overwrite | **verified** | host E2E stale-409, `cargo test` |
| FR-23 | Preserve both versions on conflict and require a decision | **unverified** | `write_conflict_copy`, `ConflictsScreen.kt` |
| FR-24 | Say "Saved to Windows" only after host confirmation | **unverified** | `DocumentStateResolver.RECONCILED_WITH_HOST` |
| FR-25 | Pull PC-side changes without clobbering local work | **unverified** | `SyncEngine.pullChanges` skips drafts/ops |
| FR-26 | Resolve an unknown outcome by asking the host, never guessing | **verified** | `/v1/ops/query`, `finalize_if_disk_proves` |
| FR-27 | Sync a created file/folder with the same guarantees | **unverified** | create + reconcile path |
| FR-28 | **Rename, move or delete synchronise with the same guarantees** | **missing** | no op kind, no outbox shape, no route |

## 4. Storage, offline and organisation

| ID | Requirement | Status | Evidence |
|---|---|---|---|
| FR-29 | Fetch on demand, pin for offline, never auto-download the library | **unverified** | `Repository.download(pin)` |
| FR-30 | Compute quota and free space before preparing a download | **verified** | `StoragePolicy` + 6 tests |
| FR-31 | Evict LRU but never drafts, pending ops, conflicts or pinned content | **unverified** | `evictToFree` |
| FR-32 | Report storage by cache / offline / journal / copies | **unverified** | `storageStats`, `StorageScreen.kt` |
| FR-33 | Keep a whole share available offline, once | **unverified** | `MirrorEngine` `MODE_ONCE` |
| FR-34 | Keep a share current as new files appear on the PC | **unverified** | `keepUp(25)` inside `syncNow` |
| FR-35 | State the cost of a kept share before downloading | **unverified** | `plan()` `roomBytes`, `PlanSummary` |
| FR-36 | Explain why a file was skipped | **partial** | counts only, no per-file reason |
| FR-37 | Handle a PC-side rename without duplicating content | **broken** | mirror keys on `fileId` |
| FR-38 | Handle a PC-side delete without destroying local bytes | **unverified** | `hostDeleted` flag |
| FR-39 | Organise the workspace from the phone (folders, move, rename, delete) | **partial** (create only) | FR-11…FR-15 |

## 5. Quality, security and platform

| ID | Requirement | Status | Evidence |
|---|---|---|---|
| NFR-01 | Containment: no path from the network escapes an approved root | **verified** | `paths.rs`, traversal 403 in host E2E |
| NFR-02 | No cleartext fallback; tokens hashed at rest | **verified** | `server.rs`, `identity.rs`, network config |
| NFR-03 | Refuse writes on View-only or paused resources before decoding | **verified** | `push_op` early checks |
| NFR-04 | Explain every failure in product language | **partial** | `HostFailure.kt`; some branches still surface raw text |
| NFR-05 | Keyboard and screen-reader access on Windows | **partial** | focus rings and labels exist; Narrator never run |
| NFR-06 | Adaptive layout 320 dp → tablet | **unverified** | rail ≥600 dp, two-pane ≥1000 dp; unrendered |
| NFR-07 | Reduced motion honoured on both platforms | **verified** (CSS + Compose guards) | `prefers-reduced-motion`, `DocMotion` |
| NFR-08 | No cloud dependency by default | **verified by design** | no account, no telemetry |
| NFR-09 | Cross-version upgrades preserve user data | **broken (unverified)** | Room v5 migrations exist but no schema/test |
| NFR-10 | Release identity is safe to ship | **broken** | unsigned Windows build; in-tree Android keystore; `csp: null` |
| NFR-11 | Actionable diagnostics when something fails | **missing** | stderr/println only |

---

## 6. Requirements recovered from user statements

Restated precisely, because they are the reason for the current work:

- **R1** "Sync all files from Windows to Android, create new files on Windows
  and have them arrive, edit and manage them from Android." → FR-33, FR-34,
  FR-11…FR-15, FR-39. *Arrival works in principle; management from Android is the
  gap.*
- **R2** "Better workings, UI/UX, security, features and details." → NFR-04…NFR-11,
  `docs/design/*`.
- **R3** "Award-winning, Apple-level interface quality." → the design-system
  requirements in `docs/design/DESIGN_SYSTEM.md`, which is the owning document
  for visual quality; this file only requires that it is *consistent and honest*.
- **R4** "Do not lose my work." → FR-20…FR-28, FR-37, FR-38, NFR-09.

---

## 7. Requirements that cannot be recovered from the project

These are stated as unknown rather than invented:

1. **Target audience and scale.** Single user with one PC and one phone, or a
   small team? The architecture assumes one host and N devices, with no
   multi-user model.
2. **Remote access policy.** FR-05 is genuinely undecided; the "no cloud"
   principle and the "work from anywhere" wish conflict.
3. **Supported document formats.** TXT/MD/JSON/XML are editable. Whether DOCX or
   PDF will ever be editable in-app is not recorded anywhere.
4. **Commercial intent.** Pilot, personal use or store release? It changes
   signing, target API, telemetry and support requirements.
5. **Deletion semantics.** FR-15's implementation does not exist, and the earlier
   assumption "delete = move to a recycle folder" was never approved.
6. **Data-retention expectations** for cached documents on the phone.

---

## 8. Product-level acceptance for this programme

The product is complete when, on real hardware and with the real Windows build:

1. a new user pairs once, understands what happened, and can browse real files;
2. an edit made on the phone is journalled, sent, verified, and visible in the
   original Windows file, with an accurate state at every step;
3. the same is true offline, after a process kill, and after a reboot;
4. a whole share can be kept offline, stays current, explains its cost and its
   skips, and never duplicates or destroys a document because of a rename or a
   deletion on the PC;
5. a disagreement between the two sides always yields two preserved copies and
   an explicit choice;
6. every screen states its own state truthfully — including "the PC app is
   closed", which is currently indistinguishable from a network failure;
7. the release is installable and updatable without exposing the signing
   identity.

Until then the product is a strong local-first prototype with real integrity
guarantees, not a finished workspace.
