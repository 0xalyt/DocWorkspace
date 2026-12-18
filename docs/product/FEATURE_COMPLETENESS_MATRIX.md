> **Superseded snapshot.** This matrix was compiled on 2026-11-28 and several rows are now materially stale (including creation, rename/move/delete, background host behavior, Markdown preview, remote guidance and Android runtime evidence). Use [IMPLEMENTATION_STATUS.md](IMPLEMENTATION_STATUS.md), dated 2026-12-18, as the current truth table; keep this file only as historical context.

# DocWorkspace — Feature Completeness Matrix

Compiled 2026-11-28 from source. Class numbers follow
`PRODUCT_REQUIREMENTS.md`: 1 verified · 2 implemented, under-tested ·
3 partial · 4 poor UX · 5 missing · 6 broken · 7 technically limited ·
8 proposed, unapproved.

"Verified" means executed with captured evidence in this workspace. Android
runtime is **never** class 1 here: there is no device, emulator or `adb` on this
machine, so Android items top out at class 2 (compiled + unit-tested).

## 1. Connection, trust, reachability

| Feature | Platform | Class | Where it lives | What is actually true |
| --- | --- | --- | --- | --- |
| QR + six-digit pairing | Both | 2 | `server.rs /v1/pair`, `OnboardingScreen.kt` | Host issues a 5-minute single-use code, rate-limits after 8 failures; host E2E passes. Phone flow compiled, never executed |
| Manual pairing (address + code + fingerprint) | Both | 2 | `OnboardingScreen.kt`, `Devices.tsx` | Hex-only fingerprint, 6-digit code, `https://` added; `Devices` shows a copy block |
| Certificate pinning | Both | 2 | `PinnedTrustManager.kt`, `identity.rs` | Pin enforced; hostname verification intentionally disabled because the SAN cannot track DHCP |
| TLS 1.2 + 1.3 | Both | 1 (host) / 2 (phone) | `server.rs`, `HostApi.kt` | Host verified to serve the same certificate over 1.2; Android build carries the change |
| Revocation | Both | 2 | `revoke_device`, `authorize` | Host refuses the token next request and after restart (E2E). Phone shows `Revoked`; unrendered |
| Auto-reconnect after address change | Android | 5 | — | No discovery; stored address only |
| Background host (tray) | Windows | 5 | — | Closing the window stops the server |
| Internet / long-distance access | Both | 4 | `server.rs`, `HostApi.kt` | Works over any path that makes the PC reachable — VPN/tailnet or a secured port forward — because identity is the pinned certificate, not the address. No relay, discovery or NAT traversal is built (see `CREATE_AND_ORGANISE.md` §5) |
| Keep phone paired across reinstall | Both | 7 | `identity.rs` | A regenerated host certificate requires re-pairing by design |

## 2. Browse and inspect

| Feature | Platform | Class | Where it lives | What is actually true |
| --- | --- | --- | --- | --- |
| Multiple shares, folder or single file | Windows | 1 | `index.rs`, `Settings.tsx` | Recursive/flat, overlap detection, per-device grants |
| Folder tree with breadcrumbs and Up | Both | 1 (Win) / 2 (Android) | `Browse.tsx`, `BrowseScreen.kt` | Windows captured; Android compiled |
| Search / type filter / sort | Both | 1 (Win) / 2 (Android) | same | Windows Ctrl+F/Escape; Android local filter + sort |
| Details pane | Both | 1 (Win) / 2 (Android) | `Browse.tsx`, `DetailsPane` | Name, path, size, revision, hash, capability |
| Honest capability badges | Both | 2 | `capability_for`, `Capabilities.kt` | PDF/Word/Image badged; unknown formats still listed |
| Missing / host-deleted rows | Both | 2 | `Entry.missing`, `CacheEntry.hostDeleted` | Shown, not hidden |
| Open non-text in another app | Both | 2 | `open_external`, `FileProvider` | Commands compile; never driven |
| Multi-select and bulk actions | Windows | 5 | — | Single selection only (DW-201) |
| Create file / folder | Android | 2 | `ops::create`, `/v1/ops` kinds, `CreateSheet.kt`, Room v4 | Any name/extension in the open folder; offline-queued; idempotent on the PC. Compiled and unit/host-tested, not rendered on a device |
| **Rename / move / delete** | Both | 5 | — | `ops.kind` rejects everything except `replace_content` |
| Destination for creation | Android | 2 | `BrowseScreen.kt` | The folder currently open is the destination, named in the sheet; navigate first to change it |

## 3. Reading and editing

| Feature | Platform | Class | Where it lives | What is actually true |
| --- | --- | --- | --- | --- |
| Text editor (TXT/MD/JSON/XML and code formats) | Both | 1 (Win) / 2 (Android) | `Editor.tsx`, `EditorScreen.kt` | Host accepts ≤8 MiB; Android editor ≤1.5 MB |
| Autosave / journal-first save | Android | 2 | `Repository.saveDraft`, 0.9 s debounce | Kill inside the debounce can lose the last words |
| Undo/redo, find | Android | 2 | `EditorScreen.kt` | Implemented; unrendered |
| Markdown preview | Android | 2 | `MarkdownPreview.kt`, 9 tests | Unrendered |
| Markdown preview | Windows | 5 | — | Text editor only (DW-202) |
| Read-only editing of a View-only text file | Windows | 1 | `Browse.tsx` branch | Keeps the file inside the app, no external edit |
| Version history + restore | Both (host) | 2 | `index.rs`, `restore_version` | 20 revisions, ≤8 MiB snapshots |
| Editing a created-but-unsynced file | Android | 4 | `CreateSheet.kt` | Starting text is captured in the queued op; the editor opens only after the PC creates the file |
| **Edit binary formats (PDF/DOCX)** | Either | 5 / 7 | — | View/replace only; no structural edit, by design |

## 4. Synchronisation

| Feature | Platform | Class | Where it lives | What is actually true |
| --- | --- | --- | --- | --- |
| Durable outbox with stable op ids | Android | 2 | `OutboxEntity`, `SyncEngine` | 73 unit tests; no device run |
| Idempotent apply + replay | Host | 1 | `ops::apply`, `ops` table | Host E2E duplicate-replay passes |
| Optimistic locking, conflict copy | Host | 1 | `ops::apply`, `write_conflict_copy` | E2E stale revision keeps both |
| Unknown-outcome query | Host | 1 | `/v1/ops/query`, `finalize_if_disk_proves` | Crash boundaries covered by Rust tests |
| Pull PC changes into cache | Android | 2 | `SyncEngine.pullChanges` | Skips files with drafts/ops |
| Conflict decisions (mine / PC / both) | Android | 2 | `ConflictsScreen.kt`, `keepMine/keepHost/keepBoth` | Unit-backed; unrendered |
| Background sync | Android | 2 | `SyncWorker` (WorkManager) | Scheduled; no exact-time promise |
| Create ops | Both | 2 | `ops::create`, `OutboxEntity.kind` | Create file/folder is implemented and tested; rename/move/delete remain absent |
| Offline creation reconciliation | Android | 2 | `SyncEngine.reconcileCreate` | Local placeholder id is replaced by the host `file_id` only on `APPLIED`; replay-safe |
| Binary-safe op payload | Android | 5 / 7 | `OutboxEntity.content: String` | Only UTF-8 initial content; binary formats are created empty with their extension. Still no binary queue |

## 5. Storage and recovery

| Feature | Platform | Class | Where it lives | What is actually true |
| --- | --- | --- | --- | --- |
| On-demand download with progress | Android | 2 | `Repository.download` | Temp file + verify + atomic promote |
| Pin for offline | Android | 2 | `CacheEntry.pinned` | Never evicted |
| Quota + free-space check | Android | 1 | `StoragePolicy` | 6 tests |
| LRU eviction that protects pending work | Android | 2 | `evictToFree` | Drafts/outbox/pinned excluded |
| Storage breakdown | Both | 2 | `StorageScreen.kt`, Settings | Cache/offline/journal/copies; Windows data dir |
| Startup recovery report | Windows | 1 | `recovery.rs` | Temp sweep, rolled-back ops, unknown list |
| Journal replay after process death | Android | 2 | `requeueStale`, drafts | Survives restart; no device evidence |
| Corrupt-cache detection | Android | 2 | SHA-256 on download | Verified at fetch, not re-verified on every read |
| Reserved space for journal | Android | 3 | `StoragePolicy` | Quota logic exists; no hard reservation |

## 6. Platform, design, accessibility

| Feature | Platform | Class | Where it lives | What is actually true |
| --- | --- | --- | --- | --- |
| Adaptive layout (rail / bottom bar) | Android | 2 | `App.kt`, `Adaptive.kt` | ≥600 dp rail, ≥1000 dp two-pane; unrendered |
| Window-responsive layout 760–1520 px | Windows | 1 | `index.css` container queries | Captured at three widths |
| Light / dark / system | Both | 1 (Win) / 2 (Android) | `theme.ts`, `Theme.kt` | Windows captured both |
| Motion with reduced-motion guard | Both | 3 | `MOTION_SPEC.md`, `index.css`, `DocMotion` | Values reviewed; no recording |
| Keyboard access and focus traps | Windows | 3 | `App.tsx`, `Browse.tsx` | Implemented; Narrator and keys not driven |
| Screen-reader labels | Both | 3 | `aria-label`, `semantics` | Present; not audited with a reader |
| High contrast / 200 % text | Both | 3 | tokens | Not exercised |
| Tabular density and truncation at 320 dp | Android | 3 | `App.kt`, `BrowseScreen.kt` | Label truncation open (DW-207) |

## 7. Distribution

| Feature | Platform | Class | Evidence |
| --- | --- | --- | --- |
| MSI + portable exe, unsigned | Windows | 1 | `release/DocWorkspace.msi`, `release/portable/DocWorkspace.exe` |
| Signed release APK (local key) | Android | 1 (build) / 2 (runtime) | `apksigner verify` OK; never installed here |
| Install docs | Both | 1 | `release/START-HERE.md`, `Install-Android.cmd` |
| Auto-update | Both | 5 | Not implemented |

## 8. The requested feature, scored

| Sub-feature | Class | Blocking gap |
| --- | --- | --- |
| Create file with chosen name | 5 | No host node API; no phone action |
| Any extension | 5 | No creation path; capability map would label but not allocate |
| Create folder | 5 | No mkdir endpoint |
| Choose destination | 5 | No creation path; Browse path state is screen-local and not passed to any writer |
| Create offline | 5 | Outbox rows require an existing host `fileId`; payload is text-only |
| Rename / move / delete | 5 | `kind` gate rejects them |
| Organise (folders, moving documents) | 5 | None of the above exist |
| Long-distance use | 5 | LAN-only transport, dynamic port, self-signed certificate |
| "Best UX" for creation | 5 | Nothing to review; design specified in `UX_AUDIT.md` §7 |

## 9. Counts

- Verified end-to-end on this machine: host pairing, auth, traversal refusal,
  atomic write, replay, conflict preservation, revocation, TLS 1.2/1.3, Windows
  install/build, Windows browse/edit capture, light/dark capture.
- Implemented and unit-tested but never rendered: the entire Android UI,
  including Browse, Editor, Conflicts, Storage, Settings, pairing.
- Missing outright: creation, rename, move, delete, folder management,
  discovery, tray mode, internet reachability, Windows Markdown preview,
  multi-select.
