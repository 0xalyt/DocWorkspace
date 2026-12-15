# DocWorkspace — Background Execution

Date: 2026-12-01. How sync behaves when the app is backgrounded, the phone is
restarted, the PC sleeps, or the network disappears — and what is deliberately
**not** promised.

## 1. The short version

- Android uses **WorkManager** periodic work every 15 minutes with an
  **UNMETERED** network constraint. WorkManager may defer it under Doze, battery
  saver, an OEM power manager, or when the app is force-stopped.
- The Windows host is a **foreground desktop app**, not a service. Closing it or
  sleeping the PC stops the host. There is no push, wake-on-LAN or relay.
- Manual sync and in-app actions run in the foreground and are not subject to
  the 15-minute interval.
- **No sync time is guaranteed.** The product promises durability of queued
  work, not delivery by a deadline.

## 2. Android scheduling

### 2.1 What is scheduled

`SyncWorker.schedulePeriodic()` is called once from `AppController.start()`:

| Property | Value | Why |
| --- | --- | --- |
| Worker | `SyncWorker` (`CoroutineWorker`) | Runs sync on a background dispatcher |
| Interval | 15 minutes | WorkManager's minimum periodic interval |
| Constraint | `NetworkType.UNMETERED` | The host is on the LAN; cellular cannot reach it. Avoids waking the radio to fail |
| Backoff | Exponential, 60 s initial | WorkManager owns retry timing; minimum backoff is 10 s |
| Unique name | `docworkspace-sync-periodic` | One schedule per app install |
| Existing policy | `UPDATE` | A new build's constraint/backoff replaces the old schedule; `KEEP` would have left `CONNECTED` in place |
| Charging/storage constraint | None | Sync is small; a charging requirement would make it rarely run. Storage is checked per download instead |

There is also a one-shot `requestNow()` helper, but no current UI path enqueues
it: manual refresh runs `Repository.syncNow()` in the app's coroutine scope, so
the user sees the result immediately and can retry. Do not describe the periodic
worker as "sync now".

### 2.2 What the worker does

1. Reads `sync_paused`; if true, returns `success` without contacting the PC.
   Pause is a real behaviour, not a label.
2. Loads the paired host and token. With no host/token it succeeds (nothing to
   do); it does not spin.
3. Builds `SyncEngine` with a client pinned to the stored certificate.
4. `syncAll()` — push queued ops first, then pull PC-side changes into cached
   documents.
5. Returns `Result.retry()` **only when `report.waiting > 0`**. `waiting` means
   the PC was unreachable or the host returned a transient retryable result.
   A rejected op, a conflict and an `UNKNOWN` outcome are terminal for the
   background run; retrying them would hide the reason and wake the radio for
   nothing.

`SyncEngine` holds a process-wide `Mutex` around `syncAll`, so a foreground sync
and the worker cannot interleave writes to the outbox or cache.

### 2.3 What the worker does not do

- It does not start a foreground service, acquire a wakelock, use exact alarms,
  or request ignore-battery-optimizations.
- It does not retry forever. WorkManager exponential backoff applies per run;
  an op that keeps returning `waiting` is retried by later runs, but there is no
  unbounded tight loop.
- It does not run while the user has paused sync.
- It does not download every file. It processes queued ops and refreshes cached
  documents; a file the user never opened is not fetched.
- It does not resume a partial download across process death; the `.part` file
  is discarded and the next attempt starts a fresh stream.

## 3. Android lifecycle behaviour

| Event | What happens | User-visible result |
| --- | --- | --- |
| App backgrounded | WorkManager schedule remains; in-flight foreground coroutine may finish or be cancelled with the process | Sync may continue later; no promise of immediate completion |
| Screen off / Doze | Periodic work is deferred to a maintenance window | Sync can be hours late; UI shows the last known state |
| Battery saver / OEM manager | Work can be restricted or killed | Same; the app does not fight the OS |
| Process killed (LMK/crash) | Room outbox and drafts are durable; WorkManager reschedules | Next launch or next worker run resumes; no lost queued op |
| Force-stop | Android puts the package in stopped state; WorkManager and alarms do not run until the user opens the app | No background sync at all while stopped. This is an OS rule, not a bug |
| Reboot | WorkManager persists eligible work across reboot (unless force-stopped) | Schedule returns after boot; exact timing is not guaranteed |
| Network loss | Request fails; op stays `QUEUED` with a retry time; worker returns retry if `waiting` | The queued edit is not discarded; UI shows "waiting for your PC" |
| Wi-Fi returns | Next periodic or manual run pushes the outbox | Edits apply; a stale base rev becomes a conflict, not a silent overwrite |
| PC sleeps/shuts down | Connect timeout (8 s) or read/write timeout (30 s) | Marked unreachable/offline; queued work remains |
| PC address changes | Stored URL no longer answers | Repeated unreachable; no discovery. Re-scan/re-pair is required |
| Token revoked | Every request returns 401 `DEVICE_REVOKED` | Sync stops with an access error; pairing is required again |
| User pauses sync | Worker exits early; manual sync is also gated by the UI | Nothing is sent until resumed |
| Storage quota reached | New downloads are refused before bytes are written | Existing copies and queued edits are preserved; Storage screen offers cleanup |

### 3.1 Retry classes

`SyncEngine` classifies a failed push:

| Class | Meaning | Background action |
| --- | --- | --- |
| `APPLIED` | Host committed or proved the write | Mark done, refresh cache |
| `CONFLICT` | Host kept both versions (stale revision/external change) | Surface conflict; do not auto-retry |
| `FAILED` | 4xx rejection, validation/permission/path error | Keep bytes, mark "Needs attention"; no background loop |
| `RETRY` | Host unavailable or transient 5xx/network | Stay queued; count as `waiting`; WorkManager may retry |
| `UNKNOWN` | Response lost; the host may have applied it | Query the op id; if still unknown, require recovery/decision, not a blind retry |

The op ledger on the host is what makes `UNKNOWN` recoverable. A retry with the
same op id is idempotent for the same device and returns the original outcome.

## 4. Windows host lifecycle

| Event | Behaviour |
| --- | --- |
| App launch | Opens/quarantines the DB, runs startup recovery (pending ops, missing files, conflicts), loads identity, starts the server on the first free port in 47821–47840 |
| Port temporarily held | Startup retries with 1 s → 2 s → … → 30 s backoff, indefinitely; it does not give up after one failure |
| Startup recovery | Reconciles op ledger against disk, restores/records versions, marks missing files; report is exposed to the UI |
| Index reconciliation | First scan 2 s after launch, then every 60 s while the app runs; skips if a scan is already running |
| Network interface change | Listener is on `0.0.0.0`, so a new LAN address still accepts connections; the certificate SANs do not change; the phone's stored URL may be stale |
| PC sleep | Process is suspended; TCP connections stall/time out; phone marks unreachable |
| Window closed | Tauri process ends; server stops. There is no tray/service mode |
| Abrupt process kill | SQLite WAL + `synchronous=FULL`; committed ops survive; startup recovery handles the in-flight window |
| OS reboot | App does not auto-start; the user must launch it |
| DB corrupt at launch | Quarantined and a fresh index created (see `RECOVERY_STRATEGY.md`); shares/devices must be set up again |
| All ports unavailable | Server keeps retrying; UI remains in a starting/unavailable state. No fallback to a random port outside the range |

The host cannot wake a sleeping PC, cannot run while the app is closed, and does
not push to the phone. A phone can only sync when both processes are running and
reachable.

## 5. Battery, storage and network rules

- **Battery:** no wakelock, no foreground service, no exact alarm. WorkManager
  batches the 15-minute work with other app work. A run processes the outbox and
  refreshes cached documents; when hashes already match there is no transfer,
  but it still performs the small metadata requests for those cached entries.
- **Network:** unmetered only. The PC is normally on the same Wi-Fi/LAN; a
  cellular-only phone shows unreachable and keeps queued work. VPN/tailnet users
  may need to treat that interface as unmetered at the OS level; the app does not
  override the OS classification.
- **Storage:** the phone refuses a download when the app quota (default 512 MiB)
  or free-disk reserve (8 MiB journal headroom) would be crossed. Clearing
  cached files is manual; there is no automatic age-based eviction. Pinned
  offline files, drafts and unsent ops are never eviction candidates.
- **Data size:** whole-response downloads are capped at 64 MiB. Larger files
  use ranged resumable chunks; storage quota and free disk still bound them.

## 6. Detecting host availability

- The Android UI calls `HostApi.health()` when checking the connection and shows
  ONLINE/OFFLINE/CHECKING. It is a point-in-time check, not a persistent socket.
- A sync failure maps connect/timeout/TLS errors to "PC not reachable" and keeps
  the outbox. A certificate/PIN mismatch maps to a different message: the host
  is reachable but its identity changed, so re-pairing is required.
- There is no heartbeat loop, no continuous ping, no mDNS. An idle phone can show
  the last known state until the next check or sync.
- Windows shows `last_seen_at` per device from requests, not a live connection.

## 7. Verification

| Check | Result |
| --- | --- |
| Rust crate tests (`cargo test --lib`) | 11 passed; covers lost ACK, duplicate op, crash boundaries, external modification, terminal I/O failure |
| Android JVM tests (`:app:testDebugUnitTest`) | 119 passed; includes `SyncRetryTest`/`SyncOutcomeTest` classification |
| Gradle compile of worker and manifest | passed |
| WorkManager runtime scheduling | **Not executed** — no device/emulator/adb |
| Force-stop / reboot / Doze / OEM behaviour | **Not executed** — no device |
| Real PC sleep/shutdown during a sync | **Not executed** |
| Network interruption / Wi-Fi change | **Not executed** on a device; only request-level code paths are reviewed/unit-tested |

The honest conclusion: durability of queued work is designed and unit-tested;
delivery timing and OS scheduling behaviour on a real phone are unverified.

## 8. Known limitations

| Limitation | Impact | Possible improvement |
| --- | --- | --- |
| WorkManager only, 15-minute minimum | Sync can be late; Doze can defer hours | Accept, or add an optional foreground "sync now" with progress |
| `UNMETERED` excludes cellular | A phone on cellular never syncs, even via a reachable VPN if the OS marks it metered | Document the VPN case or allow a user "metered allowed" opt-in |
| No foreground service | Long transfers may be interrupted when backgrounded | Use a foreground service with a visible notification for > a few MB, if needed |
| No push/wake | Host and phone must both be awake and running | Would require a relay/cloud, which the product deliberately avoids |
| Force-stop disables everything | No background recovery until the app is opened | OS rule; document it |
| No address discovery | DHCP change breaks the stored URL | mDNS/NSD or an editable host address |
| No automatic cache eviction | Cache can sit until quota/cleanup | Add age/size-based eviction while preserving pins/drafts |
| Large transfers can keep partial storage | Interrupted downloads keep fsynced partial bytes until resumed or deliberately deleted | Partial downloads are visible in Storage; consider age-based cleanup later |
| Foreground host only | Closing the window stops the phone | Tray/service mode is future work |
