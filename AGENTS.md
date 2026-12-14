# Guide for coding agents

Read this file before you change anything. Then read `ARCHITECTURE.md` and `docs/architecture/CURRENT_STATE.md`.

## What this project is

DocWorkspace gives a phone access to files on a Windows PC, over the local network, without a cloud account.

- The **Windows app** is the source of truth. It scans approved folders, keeps a file index and revision numbers in SQLite, and runs an HTTPS server. The phone pairs with it by QR code and pinned certificate.
- The **Android app** is a thin client. It reads files on demand into a bounded cache, keeps a durable journal of offline edits, and syncs back. Conflicts are kept, never overwritten.

Two rules shape every design choice:

1. The PC owns the files. The phone holds a copy, never the only copy of an unsynced edit after a sync.
2. Never lose data quietly. A conflict, a missing file or a failed write must be visible to the user.

## Where the code is

| Path | What lives there |
|---|---|
| `apps/windows/src` | React 19 + TypeScript interface. Views in `views/`, styles in `styles`/`redesign.css`. |
| `apps/windows/src-tauri/src` | Rust core. `server.rs` (HTTPS + routes), `db.rs` (SQLite, migrations), `index.rs` (scan, file identity, revisions), `ops.rs` (write, rename, delete), `commands.rs` (Tauri commands), `identity.rs` (keys, pairing). |
| `apps/android/app/src/main/java/com/docworkspace/app` | `ui/` Compose screens, `sync/` engine and worker, `net/` client and models, `data/` Room database, repository, file store, `core/` pure logic. |
| `apps/android/app/src/test` | JVM unit tests. Add a test here for every pure logic change. |
| `packages/protocol` | Message shapes shared by both sides. Change both sides together. |
| `docs` | The specification, design system, audits and evidence. |

## Commands

Windows (from `apps/windows`):

```
npm install
npm run dev              # interface only, in a browser
npm run build:app        # what ships: vite build + cargo build --release
npm test                 # vitest
npm run typecheck        # tsc --noEmit
cargo test --manifest-path src-tauri/Cargo.toml
```

Android (from `apps/android`, Java 17 and the Android SDK are needed; `local.properties` must point at the SDK):

```
./gradlew testDebugUnitTest assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Keep both sides building. A change to the protocol is not done until the host tests and the Android tests both pass.

## Rules

- **Do not commit secrets.** No keystore, `.jks`, `keystore.properties`, token or `*.db`. Release signing is read from `DOCWORKSPACE_*` environment variables or `~/.docworkspace-signing`. See `apps/android/app/build.gradle`.
- **Never claim a check you did not run.** Say what you built, what you ran, and what you did not look at.
- **Prove UI changes on a screen.** Install the build on the emulator or phone and look at it. A passing build does not show that a layout is right.
- **Small, honest changes.** Keep the existing quiet, paper-like identity: warm off-white paper, ink text, one accent, serif screen titles, sans body text. Do not replace it with a new theme.
- **Do not touch real user data** in the host database or on disk while testing. Use a test folder.
- **Add a test** when you change pure logic: name rules, conflict naming, retry, path validation, revision checks.
- **Write down a decision** in `DECISIONS.md` when you change a rule that other code depends on.

## Data model in one minute

Host: `roots` (approved folders) -> `entries` (file_id, rel_path, rev, content_hash, size, tombstone). The revision goes up only when a write is committed. Android: `entries` mirror of the host, `pending_ops` (journal), `conflicts`, cache blobs. An edit carries `base_rev`; the host rejects it if the file moved on, and the client then makes a conflict copy.

## Current state (December 2026)

Working and tested on a real phone over the LAN: pairing, browse, open, offline edit, sync, conflict copy, rename/move/delete, single-file share, missing-file warnings, pending count after restart.

Latest work, not yet in a release: a new design pass on the Android app (Newsreader serif titles, Figtree body, new Home/Files/Settings layouts), a pending-count fix, and draft adoption after a sync. This is committed but only checked on an emulator.

Known gaps:

- Access from outside the local network is not built or tested.
- No signed release build yet.
- Onboarding, editor and bottom sheets were not viewed after the design pass.
- The host database may still hold stale "missing" rows from an older scan. Do not delete them without asking the owner.

## Working style

Report results in this order: implemented, build-tested, runtime-tested, physical-device-tested, end-to-end. Keep user-facing text in short, plain English.
