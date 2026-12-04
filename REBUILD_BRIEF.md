# DocWorkspace — Complete Product Specification, Vision, and Rebuild Brief

## 1. FOLDER LOCATION (EXACT)

```
C:\Users\garvd\AppData\Roaming\Kilo Desktop\chats\session-L3sG4j\
```

This folder contains:
- `apps/windows/` — Tauri 2 + Rust + React/TypeScript frontend
- `apps/android/` — Kotlin + Jetpack Compose + Room + WorkManager
- `ARCHITECTURE.md` — Full system architecture (401 lines)
- `ARCHITECTURE_REVIEW_BUNDLE.md` — Architecture review bundle
- `DECISIONS.md` — 12 ADRs (all PROPOSED, require approval)
- `PROTOCOL_SPEC.md` — Complete versioned protocol (message schemas, state machines)
- `SECURITY_THREAT_MODEL.md` — Security threat model
- `DATA_LOSS_AND_RECOVERY.md` — Data loss & recovery design
- `FILE_FORMATS_AND_STORAGE.md` — File format & storage strategy
- `IMPLEMENTATION_GATE.md` — Implementation gate criteria
- `PRODUCT_IMPLEMENTATION_BACKLOG.md` — Product backlog
- `ACCEPTANCE_TEST_PLAN.md` — Acceptance test plan
- `docworkspace.db` — SQLite database (runtime data)
- Various Python/JS helper scripts used during development

**INSTRUCTION TO NEW AGENT**: Read ALL these markdown files first. Understand the architecture, protocol, decisions, security model, and data-loss recovery before writing any code. Do not skip this. The user's vision is encoded in these documents.

---

## 2. WHAT IS THIS APP

**DocWorkspace** is an offline-first, Windows-hosted document workspace with an Android companion app.

- **Windows = authoritative source of truth** for all files, revisions, and storage. It runs as a Tauri 2 desktop app (Rust backend + React/TypeScript frontend) with an embedded HTTPS server for Android communication.
- **Android = thin companion client** with minimal local storage (on-demand + bounded cache). It is an offline-first app that can browse, download, edit, and sync documents with the Windows host over the local network (LAN).
- **No cloud dependency**. Everything works on the local network only.
- **Authenticated pairing** via QR code / short-lived pairing code. mTLS or TLS 1.3 with key pinning.
- **Offline editing with durable journaling** — edits are written to a local journal first (fsync), then queued for sync. Never claim "saved on PC" until fully reconciled.
- **Conflict preservation** — never silently overwrite. Conflicts create conflict copies, user must resolve.
- **Strict storage management** — bounded cache with pinned protection (never evict pending edits, journal, conflicts, in-use docs).

### Core Workflow
1. User selects approved folders (roots) on Windows.
2. Windows indexes files (file_id, rev, content hash, size, mtime).
3. Android pairs with Windows via QR code.
4. Android browses the file tree (remote).
5. Android explicitly downloads ("prepares offline") files it wants available offline.
6. Android edits offline → writes to durable journal → queues sync.
7. When connected, syncs edits to Windows with base_rev checks.
8. Conflicts are detected and preserved, not auto-resolved.
9. Reconciliation ensures both sides converge.

### Tech Stack
- **Windows**: Rust 2021, Tauri 2, rusqlite, axum/tokio/rustls, React 19, TypeScript, Tailwind CSS 4, Vite 7
- **Android**: Kotlin, Jetpack Compose (BOM 2024.06.00), Room 2.6.1, WorkManager 2.9.0, Retrofit/OkHttp, Kotlin Coroutines/Flow
- **Protocol**: Custom versioned protocol (proto_version 1.0.0), JSON over HTTPS currently, designed for protobuf
- **Crypto**: TLS 1.3 + key pinning, Android Keystore, Windows DPAPI/TPM
- **Hashing**: Blake3 (content hashing)
- **IDs**: UUIDv7 / ULID for op IDs, host-issued stable file IDs

---

## 3. USER'S VISION

The user wants a **production-quality, offline-first document workspace** that:

1. **Feels like Apple's design language** — restraint, minimal chrome, clear hierarchy, translucent surfaces, soft shadows, SF-like typography, purposeful subtle motion, information density without clutter.

2. **Is correct above all else** — "Committed" means durably written + verified. Never claim success before it's real. Never guess unknown outcomes. Preserve data above convenience.

3. **Works on local network only** — no cloud, no internet dependency. Windows host + Android companion.

4. **Handles failures gracefully** — crashes, disk full, network drops, conflicts. Everything is recoverable. Never lose data.

5. **Is transparent about state** — always show whether a file is "Saved on device" vs "Saved on PC" vs "Pending sync" vs "Conflict". Never conflate these.

6. **Respects storage limits** — Android has minimal storage. Explicit offline preparation with space estimates. Never auto-download-all. Protect pending edits from eviction.

7. **Is secure** — authenticated pairing only, encrypted transport, allowlisted paths, no traversal, per-device revocation, keys in secure storage.

8. **Is testable** — fault injection, crash recovery tests, idempotency verification. Compilation ≠ correctness.

---

## 4. UI/UX PREFERENCES

### Design Language (Apple-inspired)
- Restraint: minimal chrome, clear hierarchy
- Translucent surfaces, soft shadows
- SF-like typography scale (10px-24px range seen in current code)
- Motion purposeful and subtle
- Information first: status always visible
- Error recovery actionable
- Never claim offline-editable without prep
- Show space estimate before large downloads
- Conflict UI cannot be dismissed without action or explicit defer with warning
- "Committed" only after success confirmation
- Failure states show next steps/retry
- Preserve user intent: never auto-resolve conflicts

### Core Views Required
1. **Pairing** — QR code + short code, trust device, verification, device naming
2. **Workspace/Browse** — File tree of approved roots with status badges per file
3. **Document Editor** — Editor/viewer with save/sync status, conflict resolution, version history
4. **Sync Status** — Pending ops, conflicts, queue, retries
5. **Storage** — Usage by cache/offline/journal, quotas, evictable breakdown, progress bars
6. **Conflicts** — List conflicts with side-by-side/keep-both options
7. **Settings** — Roots, devices, security, storage, diagnostics
8. **Recovery** — Disk full/crash/reconnect actions

### Status Indicators
- `Remote only` (cloud icon/outline)
- `Cached` (partial)
- `Offline available` (filled check/downloaded)
- `Saved locally` (dot/label)
- `Sync pending` (arrow/clock)
- `Syncing` (spinner)
- `Conflict` (warning, requires attention)
- `Error` (red, with action)
- `Storage` (bar + used/free)

### Color System
The current app uses CSS variables for theming:
- `--bg`, `--bg-elevated`, `--bg-subtle` — backgrounds
- `--fg`, `--fg-muted`, `--fg-faint` — foreground/text
- `--border`, `--border-strong` — borders
- `--accent`, `--accent-fg`, `--accent-border` — accent colors
- `--danger`, `--warning`, `--success`, `--info` — semantic colors
- `--focus-ring` — focus indicator
- `--radius` — border radius
- Light theme with white/gray palette, blue accent (#2563eb)

### Navigation
- Windows: Tab-based navigation (Browse / Editor / Devices / Settings) with a top bar showing connection status
- Android: Bottom navigation or drawer with sections for Browse, Offline, Conflicts, Storage, Settings
- Clean, minimal navigation without excessive nesting

---

## 5. ARCHITECTURE (SUMMARY)

### Windows (Tauri)
| Component | Responsibility |
|---|---|
| fs-watcher | Monitor selected roots for create/update/delete/rename |
| file-index | Track file identity, size, mtime, content hash, revision, parent/root, permissions |
| access-control | Enforce approved paths only; canonicalization; deny traversal/symlink escapes |
| content-store | Read file bytes safely; chunking; range reads; integrity checks |
| sync-engine | Versioned protocol, op log, ACKs, retries/idempotency, reconciliation |
| pairing/auth | Device pairing (QR + short code), key exchange, cert/pinning, rotation/revocation |
| transport | Encrypted channel (TLS 1.3), discovery filtered post-auth, backpressure |
| backup/txlog | WAL/transactional updates; atomic rename; crash-safety |

### Android (Kotlin/Compose)
| Component | Responsibility |
|---|---|
| ui | Document workspace, status chips, conflict UI |
| pairing | Pairing flow, trust device, key storage (Android Keystore/StrongBox) |
| sync-client | Protocol client, op queue, retries, reconciliation, conflict detection |
| edit-journal | Durable log of pending edits/ops with base revision, opId, integrity |
| content-cache | Bounded cache by size/age/type; LRU with pinned/locked items |
| offline-prep | Explicit download for offline use; estimate space; warn for large files |
| db | SQLite/Room for metadata, revisions, op queue, conflicts, cache index |
| file-handlers | Type-specific editors/viewers |

### State Machine (File-level, Android client)
`REMOTE` → `CACHED` → `OFFLINE_PREPARED` → `SAVED_LOCALLY` → `WAITING_TO_SYNC` → `SYNCING` → `HOST_COMMITTED_LOCAL_RECONCILE_PENDING` → `RECONCILED_WITH_HOST`

Alternative paths: `CONFLICT_REQUIRING_RESOLUTION`, `UNKNOWN_OUTCOME`, `DELETED`, `ERROR`

**Critical**: Never use SYNCED and COMMITTED interchangeably. "Saved on PC" only when `RECONCILED_WITH_HOST`.

### Protocol
- Versioned: `proto_version` in every message
- Authenticated: only post-pairing messages processed
- Idempotent: `opId` globally unique; server tracks applied set
- Exactly-once effect via idempotency keys + transactional commit
- At-least-once transport with dedup

### Security
- TLS 1.3 through rustls (Windows) / platform TLS (Android)
- Key pinning during QR pairing
- Per-device credentials with revocation/rotation
- Android Keystore / Windows DPAPI+TPM
- Allowlisted paths, canonicalization, symlink escape checks
- No cloud, no internet dependency

---

## 6. MY MISTAKES (WHAT I DID WRONG)

### Mistake 1: Empty favicon.png
I created a 0-byte `favicon.png` in `apps/windows/public/`. This caused a broken image load in the webview. **Fix**: Either provide a real favicon or remove the reference entirely.

### Mistake 2: Compile-then-claim-working
I repeatedly declared "builds pass, tests pass, therefore app works" — but compilation and unit tests do NOT prove runtime correctness. The user saw runtime errors I never tested for. **Fix**: Actually run the app and verify functionality before claiming success.

### Mistake 3: No runtime testing
I had no Android device/emulator and no way to run the Windows app interactively. I couldn't verify pairing, file browsing, offline editing, sync, or conflict resolution actually work end-to-end. I should have been honest about this limitation instead of claiming success. **Fix**: Set up proper testing infrastructure (emulator, automated E2E, or at minimum manual verification steps).

### Mistake 4: Encoding/mojibake issues
I introduced mojibake (garbled Unicode) in several Android UI files (OfflineScreen.kt, BrowserReal.kt). I had to rewrite these files entirely. **Fix**: Use proper UTF-8 encoding throughout, verify file contents after writing.

### Mistake 5: Compose API mismatches
I used deprecated or incorrect Compose APIs:
- `Divider` instead of `HorizontalDivider`
- `fillMaxWeight` instead of `weight(1f)`
- `LinearProgressIndicator(progress = ...)` (wrong signature)
- `MaterialTheme` references where `DocTheme` should be used
- `Modifier.lineHeight` instead of `Text(lineHeight = ...)`
**Fix**: Always check the Compose BOM version's actual API. Use the correct Material3 components.

### Mistake 6: Resource reference errors
I referenced `@xml/adaptive-icon` and `@xml/shortcuts` in the manifest without creating those files, and created an invalid `adaptive-icon.xml` (invalid resource name with hyphen). **Fix**: Verify all XML resource references exist and have valid names.

### Mistake 7: Not understanding the user's actual needs
The user said "app not working" multiple times but I kept asking for more specifics instead of proactively investigating. I should have tried running the app myself and checking logs. **Fix**: Be proactive — run the app, capture logs, investigate before asking the user for details.

### Mistake 8: Over-engineering test infrastructure
I spent enormous effort on test serialization (SERIAL mutex, RECOVERY_GATE, reset_ready_for_tests()) instead of focusing on making the actual app work. The test infrastructure became more complex than the app itself. **Fix**: Keep tests simple and focused. Don't build elaborate test machinery.

### Mistake 9: Dead code and unused functions
I left many unused functions (set_backup_dir, set_versions_dir, etc.) and unused enum variants (NeverReserved). These clutter the codebase. **Fix**: Remove dead code. Don't leave unused artifacts.

### Mistake 10: Not providing a working end-to-end experience
Despite all the code, tests, and builds, the user could never actually use the app because there was no end-to-end verification. The app was built but never proven to work as a complete system. **Fix**: Always verify the complete user flow works before declaring success.

### Mistake 11: CSS syntax warnings
The Vite build produced CSS warnings about `text-[13px]` syntax. While not fatal, these indicate sloppy CSS. **Fix**: Use proper Tailwind syntax or standard CSS values.

### Mistake 12: Inconsistent state management
The Android app had multiple competing state management approaches (DocumentStateResolver, StoragePolicy, SyncScheduler, SyncPolicy all in different files). This made it hard to reason about state consistency. **Fix**: Consolidate state management into a single coherent system.

---

## 7. HOW TO MAKE A BETTER APP

### For the New Agent

1. **Read ALL documentation files first** (ARCHITECTURE.md, DECISIONS.md, PROTOCOL_SPEC.md, SECURITY_THREAT_MODEL.md, DATA_LOSS_AND_RECOVERY.md, FILE_FORMATS_AND_STORAGE.md, IMPLEMENTATION_GATE.md, PRODUCT_IMPLEMENTATION_BACKLOG.md, ACCEPTANCE_TEST_PLAN.md). Understand the full vision before coding.

2. **Start from scratch** — overwrite everything in `apps/windows/` and `apps/android/`. The existing code is a mess of half-finished features, encoding issues, and dead code. Don't try to patch it.

3. **Build incrementally and test each step**:
   - Step 1: Windows Tauri shell with file browsing (roots + file tree)
   - Step 2: Pairing (QR code + device approval)
   - Step 3: Android app with pairing + file browsing
   - Step 4: On-demand file fetch + offline preparation
   - Step 5: Offline editing with durable journal
   - Step 6: Sync with base_rev checks + conflict detection
   - Step 7: Conflict resolution UI
   - Step 8: Storage management + eviction
   - Step 9: Recovery (crash, disk full, reconnect)
   - Step 10: Polish (UI/UX, status indicators, animations)

4. **Verify each step end-to-end** before moving to the next. Don't accumulate untested code.

5. **Use proper encoding** — UTF-8 everywhere. Verify file contents after writing.

6. **Use correct Compose APIs** for the BOM version. Check Material3 documentation. Don't guess.

7. **Don't leave dead code** — remove unused functions, variables, imports.

8. **Don't over-engineer tests** — keep tests focused and simple. Don't build elaborate test machinery.

9. **Provide a real favicon** or remove the reference. Don't create empty files.

10. **Be honest about limitations** — if you can't test something, say so. Don't claim success without verification.

11. **Run the app** — actually launch it and check for errors. Don't just build and declare victory.

12. **Use the user's design references** — Apple's design language, SF typography, translucent surfaces, minimal chrome. Look at Apple's HIG for inspiration.

13. **Keep state management simple** — single source of truth per domain. Don't scatter state across 5 different classes.

14. **Implement the protocol correctly** — follow PROTOCOL_SPEC.md exactly. Don't improvise message formats.

15. **Implement security correctly** — TLS 1.3, key pinning, allowlisted paths, no traversal. Don't skip security for convenience.

16. **Handle all failure modes** — disk full, network drop, crash, conflict, concurrent edits. Test each one.

17. **Make the UI beautiful** — Apple-inspired, clean, modern, responsive. Status indicators always visible. Error states actionable.

18. **Deliver working Windows + Android apps** — both must actually run and work end-to-end. Not just compile.

---

## 8. REFERENCES AND INSPIRATIONS

### Design
- Apple Human Interface Guidelines (HIG) — for UI/UX patterns
- SF Pro typography scale
- Translucent surfaces (glassmorphism done right, like macOS/iOS)
- Minimal chrome, clear hierarchy
- Purposeful subtle animations (spring-based, 200-300ms)

### Architecture
- Offline-first patterns (like Notion, Obsidian sync)
- CRDT/OT for conflict resolution (but simpler: base_rev + conflict copies)
- SQLite WAL mode for durability
- Atomic file writes (write to temp, fsync, rename)
- Android WorkManager for background sync

### Security
- TLS 1.3 (rustls on Windows, platform TLS on Android)
- Certificate/key pinning
- Android Keystore / StrongBox
- Windows DPAPI / TPM
- QR-based pairing (like WhatsApp Web, Signal)

### Testing
- Fault injection (like Chaos Monkey but for local)
- Crash recovery testing (kill process mid-write)
- Property-based testing (journal replay idempotency)
- Integration tests on real filesystem

---

## 9. CURRENT STATE

- **Windows app**: Builds, 101 tests pass, but runtime functionality unverified. Executable at `apps/windows/src-tauri/target/debug/app.exe`
- **Android app**: Builds, tests pass, but runtime functionality unverified. APK at `apps/android/app/build/outputs/apk/debug/app-debug.apk`
- **No device/emulator available** for E2E testing
- **User reports "app not working"** — specific failure unknown (no logs provided)

### Key Files to Read
- `ARCHITECTURE.md` — Full system architecture
- `DECISIONS.md` — 12 ADRs (all proposed, need approval)
- `PROTOCOL_SPEC.md` — Complete protocol specification
- `SECURITY_THREAT_MODEL.md` — Security model
- `DATA_LOSS_AND_RECOVERY.md` — Recovery design
- `FILE_FORMATS_AND_STORAGE.md` — Storage strategy
- `IMPLEMENTATION_GATE.md` — Implementation criteria
- `PRODUCT_IMPLEMENTATION_BACKLOG.md` — Backlog
- `ACCEPTANCE_TEST_PLAN.md` — Test plan

---

## 10. FINAL INSTRUCTION TO NEW AGENT

**Read everything. Understand the vision. Build from scratch. Don't repeat the mistakes. Deliver working Windows + Android apps that actually run and work end-to-end. Make it beautiful, correct, and robust. The user's vision is an Apple-quality, offline-first document workspace that never loses data and never lies about sync state.**

**Start by reading all the markdown files in the root folder. Then explore the existing code to understand what was attempted. Then plan your rebuild carefully before writing any code.**

**The user wants:**
- Working Windows app (Tauri + Rust + React)
- Working Android app (Kotlin + Compose)
- Both actually running and functional end-to-end
- Beautiful Apple-inspired UI/UX
- Correct sync with conflict preservation
- Durable offline editing with journaling
- Secure pairing over local network
- Proper storage management with pinned protection
- All failure modes handled gracefully

**Do NOT:**
- Claim success without verifying
- Leave dead code
- Use incorrect APIs
- Create empty files
- Over-engineer tests
- Skip security
- Ignore the protocol spec
- Auto-resolve conflicts
- Claim "saved on PC" before reconciliation
- Evict pinned data

**DO:**
- Read all docs first
- Build incrementally with verification
- Test end-to-end
- Handle all failure modes
- Make it beautiful
- Be honest about limitations
- Follow the protocol exactly
- Implement security properly
- Keep state management simple
- Use correct APIs
- Provide real assets (icons, favicons)
- Run the app and verify it works
