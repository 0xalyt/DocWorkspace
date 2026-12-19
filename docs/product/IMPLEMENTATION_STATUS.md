# DocWorkspace — Current Implementation Status

**Date:** 19 December 2026
**Purpose:** current engineering-foundation truth for the Windows + Android product. This supersedes older transformation reports and feature matrices wherever they disagree.

This file is intentionally evidence-oriented. “Verified” below means host/unit tests plus emulator or browser runtime evidence in this repository's recent pull requests. It does **not** mean physical-device, real Windows OS, real Tailscale, or cross-network proof unless those words are explicit.

## 1. Current verification baseline

| Surface | Current evidence |
| --- | --- |
| Windows host Rust | 99 passed, 0 failed |
| Host failure-injection suites | 92/92 scenario checks plus 28/28 wire-level checks passed |
| Windows frontend | 111/111 tests, TypeScript clean, production build passing |
| Android | 441/441 JVM tests, `assembleRelease` passing |
| Runtime evidence | Android emulator + isolated test host; browser/native-Linux Windows-shell harness |
| Not proven here | physical Android phone, physical Windows PC/WebView2, real Tailscale/WireGuard network, cross-network route, store packaging |

Canonical architecture documents already present and still relevant:

- [C4 architecture](../architecture/C4_ARCHITECTURE.md)
- [Current protocol and measured state](../architecture/CURRENT_STATE.md)
- [Synchronization state machine](../engineering/SYNC_STATE_MACHINE.md)
- [Recovery strategy](../engineering/RECOVERY_STRATEGY.md)
- [Background execution truth](../engineering/BACKGROUND_EXECUTION.md)
- [Remote access design](../architecture/REMOTE_ACCESS.md)

## 2. Product workflow truth table

| Workflow | State | What is true now |
| --- | --- | --- |
| Pairing and authorization | **Verified locally** | Six-digit single-use pairing, pinned certificate, per-device token, revocation, wrong-certificate/plain-HTTP refusal are implemented and tested. |
| Route management | **Verified locally** | Android keeps manual and PC-advertised routes, hides removed routes, races read-only probes across saved routes before foreground use or engine passes, then keeps mutations/downloads on one selected route, and never treats an address/VPN as identity. |
| Remote access away from home | **Partial** | Guided Tailscale/WireGuard setup, route QR handoff, authenticated private-route checks, network-transition reprobing, parallel dead-route failover, Windows sign-in/keep-awake readiness actions, and safe opening of Tailscale's own Windows app exist. Real cross-network reachability and the Windows power/app-opening behavior remain physically unproven here. |
| Connection state | **Verified locally / inherently limited** | Android distinguishes connected/checking/not reachable/access refused/certificate refused and shows last authenticated contact when offline. A failed foreground long-poll triggers an immediate re-probe, so open screens correct a stale "live" claim within seconds of the PC stopping rather than waiting for the periodic probe. It cannot know whether an unreachable PC is asleep versus powered off versus isolated. |
| Browse authorized filesystem | **Verified locally** | Folder browsing, file shares, clickable breadcrumbs, filters, sorting, missing-row explanations and last-location restoration exist. Large single folders now load in bounded host pages without treating partial rows as complete. Image rows can use bounded host-rendered revision-scoped JPEG previews; unsupported/corrupt images fall back to type icons, and previews never replace authoritative document bytes. |
| Search | **Verified locally** | Name/path plus UTF-8, PDF, DOCX, XLSX and PPTX content search with snippets, unreadable state and index-completeness truth. No OCR or legacy `.doc`. Offline content search: the phone keeps a local FTS index over the extracted text of copies in the verified cache, so the Offline screen finds pinned Word/RTF/text documents by what they say with no connection at all — verified with the host process stopped, including mid-document snippet windows. Index rows are keyed to the content hash they were built from and rebuild within a sync pass when a copy follows an upstream revision; copies with no extractable text get tombstone rows rather than infinite retries (A-91); while any copy is unread the empty state says so instead of claiming absence. |
| Create files/folders | **Verified locally** | Android and Windows creation are durable, collision-aware, permission-aware and recoverable. Office/PDF blanks are valid containers, not zero-byte impostors. |
| Import/upload from phone | **Verified locally** | Files can be imported through Create → Import or Android share intake; bytes are privately staged, hashed, queued and resumable where large. |
| Download/export to phone | **Verified locally** | Save a copy preflights corruption, writes only after destination selection and verifies the exported bytes. |
| Rename/move/copy/delete | **Implemented and tested** | Host operation kinds and Android/Windows workflows exist, including single-item and batch move/copy through a visual drill-in destination picker that can also create a new destination folder, with explicit partial-failure selection, mixed batch deletion, visible/result-aware select-all batching, and no false success when an item is already in the chosen folder. Recursive folder copies are staged complete-or-absent and refuse links instead of following them outside the share. Recursive folder deletion moves the complete tree into recovery before deletion and can be restored or permanently purged on Android and Windows; it uses atomic same-drive custody moves rather than racy copy-delete. Deleted files enter explicit recovery rather than vanishing quietly. |
| Text editing | **Verified locally** | Android and Windows editors preserve LF/CRLF, autosave after a quiet pause, keep durable journals, and protect conflicts. |
| Markdown/JSON/editor tools | **Verified locally** | Markdown preview, find/replace, strict JSON validation/formatting and large-document highlighting are implemented. |
| Binary/Office reading | **Verified locally** | docx/xlsx/pptx/rtf open in-app instantly as extracted text from the PC's index — no download needed to look inside — and pinned copies are readable with no PC at all through on-device extraction with decompression-bomb guards. PDFs read progressively on Android (extracted text first on slow links, rendered pages when the verified bytes arrive) and render as real pages on Windows through lazy-loaded pdf.js with scroll-on-demand painting, falling back to the honest extracted text if rendering fails. Unsupported formats get an honest no-preview surface with the verified copy in hand, never binary noise or blank space. Spreadsheet extraction resolves shared strings in place as real rows with titled sections per worksheet. Documents carry their heading structure end to end (extractor contract A-90): Word headings and slide-by-slide presentation sections render with real hierarchy on both platforms, and pinned offline copies read with the same structure as online, verified with the host process stopped. The Windows details pane shows extracted document text for text/Office/PDF files. |
| Media playback | **Verified locally** | Android video and audio stream straight from the PC over the pinned, authenticated connection with range-request seeking — no waiting for the whole download — while a verified local copy always wins and plays with no PC at all. Windows plays video and audio in-window from the original local bytes transferred raw over the IPC bridge (never base64), with an honest size cap instead of hidden failure. Streaming and playback are presentation: nothing is stored and the provenance line says so. Playback positions resume across sessions on Android. |
| Archive browsing | **Verified locally** | Zip archives list their real contents in-app on both platforms — paths, sizes, folders distinguished, entry counts and unpacked totals as the archive itself records them — explicitly read-only with nothing ever extracted to disk. Text entries open read-only in place on both platforms with a 512 KiB honestly-reported cap, size and compression-bomb guards; a pinned archive reads its entries on-device with no PC at all (verified with the host process stopped, unicode entry names correct), and binary entries get the honest notice instead of noise. Android reads a verified pinned copy on-device or the PC's central directory without downloading the archive; oversized or enormous archives shorten honestly. |
| Binary/Office editing | **Partial by design** | Android natively edits small unknown-extension files only when their verified bytes are strict UTF-8 text, and hands genuinely opaque files to another app with durable verified write-back. External image handoff deliberately downloads and verifies original bytes. There is no in-place structural Office/PDF/binary editor. |
| Large file transfer | **Verified locally** | Ranged downloads, resumable replacements, fsync-confirmed chunks, progress and force-stop resume are implemented. No binary delta sync. |
| Version history | **Verified locally** | Host snapshots, Android full-history access, truthful preview limits, attribution and safe restore exist. Ordinary snapshots remain bounded and plaintext on the PC disk. |
| Delete/crash recovery | **Verified locally** | Deleted-file recovery, Windows crash-journal discovery, Android orphan draft recovery, damaged-evidence preservation and explicit keep/discard flows exist. |
| Workspace backup | **Verified locally** | Automatic and manual whole-workspace backups use a consistent verified SQLite snapshot plus hash-checked document/revision payloads. Android can inspect truthful backup state, start an already-configured backup asynchronously, and pause or resume future automatic backups without receiving absolute PC paths. Off-device restore drills and physical Windows validation remain open. |
| Conflict protection | **Verified locally** | Optimistic locking, conflict copies, actionable Android resolution and cache integrity protection exist. There is no collaborative merge. |
| Share/folder offline keeping | **Verified locally** | Cursor-paginated inventory, exact independent whole-share or folder scopes, durable queued start/resume intent, crash continuation, quiet one-pass/continuous modes, batch small-file downloads, per-file verification and truthful interruption/paused states exist. The Android Offline inventory is lazy and batch-evidence based; a 12,376-copy emulator library renders without ANR in a measured 2.41 s. An explicit cancellable byte-by-byte verification pass can detect same-size local corruption and route damaged copies into download-again repair; rows from before checksum persistence remain honestly unproven rather than byte-verified. |
| Foreground realtime feel | **Verified locally / not push** | Files and open editors use bounded long-poll freshness with a monotonic host epoch; measured emulator updates are about 2–3 seconds. There is no persistent push channel or background realtime guarantee. |
| Background sync | **Partial** | WorkManager plus expedited network-transition requests are implemented honestly. Android still controls background timing. |
| Diagnostics/support | **Verified locally** | Windows and Android redacted diagnostics exports require user review/action and do not upload automatically. |
| Accessibility/responsive UX | **Partial** | Light/dark, narrow layouts, enlarged-text fixes through 2× emulator inspection, keyboard/focus work and semantic labels exist. Full WCAG/screen-reader/localization certification is not done. |
| Release readiness | **Partial** | Android release signing configuration fails loudly without a key; the signed artifact is R8/resource-shrunk with runtime-proofed keep rules, and a throwaway local key successfully built signed APK/AAB artifacts that installed, paired, browsed, edited, synced and played media on the emulator. Windows builds exist conceptually. No production upload key, signed store submission, updater, notarization/Authenticode, privacy policy or final store assets here. |

## 3. Explicit state machines now in force

The detailed synchronization contract lives in [SYNC_STATE_MACHINE.md](../engineering/SYNC_STATE_MACHINE.md). The important product-level states are:

- **Connection:** unpaired → discovering/checking → connected locally / connected privately → unreachable → checking; access/certificate refusal are terminal until pairing or trust changes.
- **Phone document:** remote → cached/offline-ready → locally drafted → queued → syncing → acknowledged → reconciled; unknown/failed/conflict/deleted interrupt that happy path and cannot be hidden by later success.
- **Host operation:** intent received → preparing → applying → committed; stale input becomes conflict, invalid input becomes rejected, and ambiguous crash evidence remains unknown/recovery rather than being guessed.
- **Editor:** loading → clean → dirty journaled → autosaving → saved; offline draft, conflict, rejection and explicit recovery are separate states.
- **Mirror:** planned → queued → running → done for one-pass copies, or planned → queued → running → keeping for continuous mirrors; interrupted running work is queued again, while paused/cancelled/failed states preserve completed verified files and never get overwritten by late progress.

## 4. Prioritized remaining product backlog

Ordered by user value and risk, not by documentation convenience.

1. **Prove and harden real remote access** on physical devices across real networks: Tailscale/WireGuard setup, sleeping-PC behavior, route failover time, battery cost and recovery wording.
2. **Release hardening:** final versioning, signed Android artifact, Windows signing/notarization path, installer/update story, privacy policy/store assets, migration tests from real user databases.
3. **Accessibility certification:** TalkBack/Narrator journeys, keyboard-complete Windows workflows, 200% text, focus order, localization readiness.
4. **Physical Windows validation:** WebView2, tray/autostart/single instance, long paths, junctions, locked files, permission-denied folders, removable drives and real filesystem watcher behavior.
5. **Backup assurance:** documented off-device restore drills and clearer guidance about where automatic/manual workspace backups should live. Verified workspace backup export/restore already exists; Android can now inspect truthful automatic-backup state, start an already-configured backup, and pause or resume future backups without seeing absolute PC paths.
6. **Realtime architecture beyond foreground long-poll:** only if measurements show long-poll is insufficient; any event stream still needs replay/reconciliation and must not become a false background promise.
7. **Binary efficiency:** delta/chunk deduplication for large opaque replacements, without weakening end-to-end hashes or conflict semantics.
8. **Collaboration:** explicit multi-user/presence/merge design. Currently out of scope; conflicts are the correct honest behavior.

## 5. Foundations fixed during the current continuation

Recent merged evidence includes:

- [PR #82](https://github.com/0xalyt/DocWorkspace/pull/82): discoverable, quiet whole-share keeping.
- [PR #83](https://github.com/0xalyt/DocWorkspace/pull/83): cursor-paginated whole-share inventory.
- [PR #84](https://github.com/0xalyt/DocWorkspace/pull/84): batched verified small-file mirror downloads, about 88 → 176 tiny files/s locally.
- [PR #85](https://github.com/0xalyt/DocWorkspace/pull/85): route probing/failover before sync and mirror passes.
- [PR #86](https://github.com/0xalyt/DocWorkspace/pull/86): expedited network-transition sync requests plus honest PC-awake guidance.
- [PR #87](https://github.com/0xalyt/DocWorkspace/pull/87): last authenticated contact evidence when the PC is unreachable.

## 6. Do not misread this product

- Synchronization is not backup.
- A VPN route is not identity.
- A powered-off PC cannot serve files.
- Android background execution is not permanent connectivity.
- External-editor write-back is not native structural editing of every format.
- Emulator/browser evidence is not physical-device evidence.
- A conflict is correct data protection, not a sync failure to hide.
