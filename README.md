# DocWorkspace

Your Windows files, on your phone.

DocWorkspace has two parts that work together:

- **A Windows app** that owns your files. It serves an approved folder over your local network. Rust (Tauri) core, React interface.
- **An Android app** that reads and edits those files from the phone. Kotlin and Jetpack Compose.

The PC is the source of truth. The phone keeps a small cache and an edit journal, so you can edit offline and sync later. Changes never overwrite each other: when two sides move apart, the app keeps both and asks you to resolve.

## Repository layout

```
apps/android                     Android app (Kotlin, Jetpack Compose, Room)
apps/windows                     Windows app
  src                            React + TypeScript interface
  src-tauri                      Rust core: file index, server, protocol, sync
packages/protocol                Shared protocol definitions
packages/shared                  Code used by both sides
docs                             Design, architecture, testing and release notes
brand                            Logo, palette and brand material
scripts                          Verification and probe scripts
out, release                     Evidence captures and packaged builds
ARCHITECTURE.md ...              The written specification (read these first)
```

Start with `AGENTS.md`. It has the build commands, the rules and the current state.

## Build

Windows app:

```
cd apps/windows
npm install
npm run build:app        # interface + Rust release build
npm test                 # interface tests
npm run typecheck
```

Android app:

```
cd apps/android
./gradlew testDebugUnitTest assembleDebug
```

The APK lands in `apps/android/app/build/outputs/apk/debug/app-debug.apk`.

## Status

Working: pairing over the local network, file list, on-demand read, offline edit with a durable journal, sync back to the PC, conflict copy, rename/move/delete from the phone, single-file share.

Not yet proven: access from another network (outside the LAN), signed release builds, and the full onboarding and editor paths on the latest design.
