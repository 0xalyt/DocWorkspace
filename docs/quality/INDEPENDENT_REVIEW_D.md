# Independent Review D — Engineering and Performance Audit

**Reviewer role:** independent senior software engineer
**Scope:** the complete DocWorkspace codebase — Windows host (Tauri + Rust + React) and Android app (Kotlin + Compose + Room).
**Date:** 3 December 2026
**Code modified by this audit:** none. Report only.

---

## 1. Method and what was actually run

Every finding below comes from reading the source and from checks executed against this tree. Nothing is inferred from the design documents, and nothing is carried over from Reviews A/B/C without being re-verified against the code.

### Checks executed

| Check | Command | Result |
|---|---|---|
| Rust unit + protocol tests | `cargo test --release` (in `apps/windows/src-tauri`) | **11 passed, 0 failed, 2 ignored**, 0.74 s. One compiler warning: `roots_body` is never used. |
| Rust performance baseline | `cargo test --release --lib perf_host_baseline -- --ignored --nocapture --test-threads=1` | **passed**, numbers in §4.2 |
| TypeScript typecheck | `npm run typecheck` | **exit 0**, no errors |
| Frontend tests | `npx vitest run` | **25 passed / 25**, 5 files, 12.07 s |
| Frontend production build | `npm run build` | **exit 0**, 55 modules |
| Android unit tests | `gradlew testDebugUnitTest --rerun` | **BUILD SUCCESSFUL**, **134 tests, 0 failures** across 17 classes |

### Code volume

| Surface | Implementation | Tests | Ratio |
|---|---|---|---|
| Windows Rust | 6,178 lines (8,917 with `failure_tests` 1,142 / `protocol_tests` 1,448 / `perf_tests` 149) | 2,739 | 1 : 0.44 |
| Windows TypeScript/React | 7,168 lines (of which `devFixtures.ts` is 608) | 25 tests, ~350 lines | 1 : 0.05 |
| Android Kotlin | 14,213 lines | 1,602 lines, 134 tests | 1 : 0.11 |

### Performance measurement (this machine, release build)

The project ships a reproducible host probe. I ran it; these are its actual numbers, not estimates:

```
files: 1501
cold_scan_ms: 4274.65          <- first index of 1,501 small files
warm_scan_ms: 1127.76          <- SAME tree, NOTHING changed
warm_scan_changed: 0
list_dir_root:   median 13.96 ms, p95 20.97 ms  (1,500-entry folder)
workspace_stats_with_1200_backups: median 5.01 ms, p95 6.91 ms
recent_files:    median 1.01 ms
recent_ops:      median 0.06 ms
read_1mb_ms: 1.55    blake3_1mb_ms: 1.91
```

The warm-scan number is the single most important measurement in this audit; §4.2 builds on it.

---

## 2. Verdict

This is a genuinely strong codebase with an unusually disciplined data-integrity core, and three or four architectural mistakes that will hurt real users at scale. The strongest parts — the durable operation ledger, the atomic replace path, the path-containment rules, the pinned TLS — are better than most commercial sync tools. The weakest parts are all in the same place: **work that scales with total corpus size being run on a fixed timer, and secrets sitting in the source tree.**

| Severity | Count | One-line summary |
|---|---|---|
| Critical | 2 | Release signing key + passwords in the tree; every shared file re-hashed every 60 s forever |
| High | 6 | DB write lock held across filesystem I/O; N+1 network pulls; OkHttpClient per call; blocking startup recovery; three divergent version stores; the two riskiest Android classes have no tests |
| Medium | 9 | Connection-per-query churn; writes through the read connection; dead Tailwind toolchain; global pairing lockout; unauthenticated health endpoint; non-atomic FS+DB rename; ignored-only failure suite; dead network call on conflict resolution; no log file |
| Low | 6 | Dead `roots_body`; 4-px-level polish is Review C's; listener never removed; 90 scratch files at repo root; no VCS; unminified release |

**Nothing here justifies a rewrite.** §3 lists the decisions that must be preserved, because the cheapest way to break this product is to "clean up" the parts that are actually right.

---

## 3. What must not be changed (and why the evidence says so)

Listed first so that no finding below is read as an invitation to restructure these.

1. **The operation ledger is the product.** `ops` rows are written as `INTENT_RECEIVED` *before* any bytes move (`ops.rs`, `apply`), and an op id is a primary key, so a retry can never apply twice. Rejections are replayed from the ledger rather than re-executed. This is the correct design and it is the reason Review B's conflict findings are recoverable at all.
2. **`finalize_if_disk_proves` is the right answer to the crash-after-commit window.** It refuses to guess: it requires the on-disk hash to equal the intent hash *and* the revision to agree with `base_rev`/`base_hash`. Do not simplify this into "if the file changed, assume we wrote it".
3. **The write path is correctly ordered.** temp file → `sync_all` → verify temp hash → re-verify target hash → `ReplaceFileW` → flush directory → then update `files`/`versions`. Every step exists for a reason and the ordering is right.
4. **Path containment is defence in depth, not decoration.** `validate_rel` rejects `..`, drive prefixes, NUL; `resolve_read`/`resolve_write`/`resolve_dir` canonicalize and re-check `starts_with(root)`. It has tests (`paths::tests::rejects_traversal`, `escape_is_denied`). Leave it.
5. **TLS pinning is correct.** `PinnedTrustManager` compares the SHA-256 of the leaf DER against the fingerprint and additionally calls `checkValidity()`. The `hostnameVerifier { _, _ -> true }` is justified in a comment *and* sound: identity is the pinned key, not the SAN, which goes stale when DHCP moves the PC.
6. **WAL + `synchronous=FULL` + `busy_timeout`** (`db.rs`, `Db::open`) is the right durability posture for a document store.
7. **`create` uses `hard_link` to install a new file**, so a name that appears mid-write cannot be overwritten. Rare and correct.
8. **Android's draft versioning** (`Repository.draftVersion` `AtomicLong` + per-file `lastDraftVersion`) correctly prevents a slow autosave from clobbering a newer explicit save. That is a subtle bug most apps ship.

---

## 4. Critical

### C1 — The release signing key and its plaintext passwords are inside the project tree

**Evidence.**
```
apps/android/keystore/docworkspace-release.jks      2,772 bytes
apps/android/keystore.properties                    keys: storeFile, storePassword, keyAlias, keyPassword
apps/android/app/build.gradle                       reads both, and signs release with them
```
`keystore.properties` is read with `keystoreProps.load(it)` and its `storePassword` / `keyPassword` values are passed straight into `signingConfigs.release`. The `.jks` sits beside it. Both are inside the delivered workspace, which is **not a git repository** (`git rev-parse` → `fatal: not a git repository`), so there is no history to establish whether they have already left this machine.

**Reproduction.**
```bash
ls -l apps/android/keystore/
cut -d= -f1 apps/android/keystore.properties   # lists the four keys, including both passwords
```

**User impact.** Anyone who obtains this tree can produce an APK that Android accepts as an update to DocWorkspace — same `applicationId`, same signing identity. That APK can read every document the user has ever shared, and the user's phone will offer to install it as a normal update. This is the highest-impact finding in the audit because it converts a code leak into a supply-chain compromise, and it is silent: the user sees "Update DocWorkspace".

**Root cause.** The release build was made convenient in place. `build.gradle` even guards with `if (keystorePropsFile.exists())`, which shows the author expected the file to be optional — but it was committed alongside the key instead of kept outside the artifact.

**Recommended fix.**
1. Rotate the key. Assume it is compromised; a new upload key is cheap, a malicious "update" is not.
2. Move `docworkspace-release.jks` and `keystore.properties` out of the project (a user-profile path or CI secret store). Read the location from an environment variable, e.g. `DOCWORKSPACE_KEYSTORE`, with the four values from env, not a properties file.
3. Add a `.gitignore` covering `*.jks`, `*.keystore`, `keystore.properties`, `local.properties`, `*.db`, `*.log` before this tree is ever put under version control.
4. Add a pre-commit/CI check that fails on those patterns.

**Regression test.** A repository-hygiene test (a shell script run in CI, or a Gradle task) that fails when `**/*.jks`, `**/*.keystore`, or `keystore.properties` exist anywhere in the tree, and a build assertion that `assembleRelease` fails with an explicit message when the signing env vars are absent (rather than silently producing an unsigned APK).

---

### C2 — The reconciliation loop re-hashes every byte of every shared file every 60 seconds

**Evidence.** `lib.rs` spawns a loop that calls `index::scan_roots_if_idle()` every 60 s. `index.rs`, `scan_root`, builds its candidate list and then, for **every** candidate, unconditionally calls `util::blake3_file(&path)`:

```rust
let scanned: Vec<Scanned> = candidates.into_iter().filter_map(|(path, rel)| {
    let metadata = std::fs::metadata(&path).ok()?;
    ...
    let hash = util::blake3_file(&path).ok()?;   // <-- every file, every pass
```

There is no comparison against the indexed `size`/`mtime` before hashing. The `mtime` it reads is only used *after* the hash, inside the transaction, to decide whether to re-hash again.

**Measured cost.** The project's own probe, on a tree where **nothing changed**:
```
warm_scan_ms: 1127.76      warm_scan_changed: 0      files: 1501
```
That is **0.75 ms per file per pass**, and the pass runs every 60 s.

Extrapolating the same measurement (linear in bytes/files, which is what BLAKE3-over-files is):
- 10,000 files → ~7.5 s per pass, every 60 s → **12 % of one core and a full read of the share, permanently**.
- 50,000 files → ~37 s per pass → **62 % of the interval spent scanning**, i.e. scanning essentially never stops.
- A 20 GB share on a 200 MB/s disk → ~100 s of I/O per pass, longer than the interval itself, so `scan_roots_if_idle` simply always finds the previous pass done and starts another.

**Reproduction.** Shipped and deterministic:
```bash
cd apps/windows/src-tauri
cargo test --release --lib perf_host_baseline -- --ignored --nocapture --test-threads=1
# observe warm_scan_ms with warm_scan_changed: 0
```
For a live repro: share a folder with a few GB of documents, watch Task Manager — the DocWorkspace process reads the entire share once per minute and the disk never idles.

**User impact.** On a laptop this is continuous disk activity, fan spin-up, battery drain and a machine that feels warm and slow all day for a feature the user did not ask for. On a shared network folder (SMB) it re-reads the entire share over the network every minute, which can saturate a Wi-Fi link and make the user's other work slow. It also defeats the product's own promise: the app is meant to sit quietly in the background.

**Root cause.** "Reconcile the index with disk" was implemented as "hash everything", and correctness was verified by hashing rather than by cheap change detection. The per-file guard that exists (`re-stat inside the lock`) protects *consistency*, not *cost*.

**Recommended fix.** Hash only what the metadata says may have changed:
1. Read `(size, mtime)` from the index for each candidate in one query (or reuse the `list_dir` batch pattern).
2. Skip the file entirely when `disk_size == indexed_size && disk_mtime == indexed_mtime`.
3. Hash only on a mismatch; keep the existing re-stat re-hash for files that changed during hashing.
4. Treat the interval as adaptive: back off to 5–10 minutes when consecutive passes find nothing, and to a much longer interval when a pass takes longer than a fraction of the period.
5. Consider `ReadDirectoryChangesW` for real change notification (the code already links `windows-sys` with `Win32_Storage_FileSystem`), keeping the periodic pass at a long interval as the safety net.

**Regression test.** Extend `perf_host_baseline` with an assertion that a second scan of an unchanged tree performs **zero** content reads — count them with a test-only counter around `blake3_file`, and assert `warm_hash_calls == 0`. As a budget assertion: `warm_scan_ms < cold_scan_ms / 4`. This turns today's silent regression into a test failure.

---

## 5. High

### H1 — The database write path is held across filesystem I/O, so scans block phone saves

**Evidence.** Two places hold the single SQLite connection across slow disk work.

`index.rs`, `scan_root`: the write transaction is opened and *then* snapshots are copied inside it —
```rust
let conn = db::db().conn();
let tx = conn.unchecked_transaction()?;
...
record_safety_snapshot(&tx, &id, 1, &hash, size, path);   // std::fs::copy inside the tx
```
`record_safety_snapshot` does `std::fs::copy` + `sync_all` for each new or changed file (up to 8 MiB each). A first scan of a 10,000-file share therefore performs 10,000 file copies inside **one** write transaction.

`ops.rs`, `apply`: the guard is taken at the top and the function does all of this before releasing it — BLAKE3 of the payload, `backup_version` (`std::fs::copy` of the whole previous document), temp write + `sync_all`, hash of temp, hash of target, `atomic_replace`, directory flush, then the DB updates.

`db.rs` sets `busy_timeout(5s)`. WAL allows one writer at a time.

**Reproduction.** Share a folder with ~5,000 files and restart the host; on the first scan (which the probe shows takes ~4.3 s for 1,501 files, so ~15 s here) push an edit from the phone with `curl` against `/v1/ops` in a loop. Every write that lands inside the scan window fails after the timeout or returns `INTERNAL`, and the phone records an ambiguous outcome.

**User impact.** Saves from the phone fail, or appear to fail, while the PC is scanning — and the user is told nothing except that the edit was not confirmed. Review B already documents how ambiguous outcomes become conflicts; this is a mechanism that manufactures them on a timer. It also explains "it worked the second time" reports: the retry lands outside the scan window.

**Root cause.** The scan was optimised to hash *outside* the lock (there is even a comment saying so, and it was the right fix) but the snapshot copies were left *inside* it. Similarly, `apply` treats the connection guard as a general-purpose lock rather than a lock around database statements only.

**Recommended fix.** Do the file work first, then take the connection for statements only:
1. In `scan_root`, collect the snapshots that are needed in the hashing phase (outside any transaction) into a list of `(file_id, rev, hash, size, source, backup_path)`, copying files during that phase. Inside the transaction, only `INSERT` the pre-written version rows.
2. In `apply`, compute the backup and temp file before acquiring the DB guard for the ledger writes, or wrap only the `INSERT INTO ops` / `UPDATE ops` sequences in short-lived transactions, releasing between phases.
3. Keep the invariant: no filesystem call happens while holding the `Mutex<Connection>`.

**Regression test.** A failure-injection case: hold a scan open (or inject a slow copy hook) and assert that a concurrent `ops::apply` completes within a bounded time. Instrument with a test-only flag that panics if `Db::conn()` is held while `blake3_file`/`fs::copy` runs.

---

### H2 — The Android pull is one HTTP round trip per cached file, every sync

**Evidence.** `SyncEngine.pullChanges`:
```kotlin
for (entry in db.cacheDao().all()) {
    if (entry.fileId in drafts || ...) continue
    when (refreshEntry(client, entry)) { ... }
}
```
and `refreshEntry` starts with `val meta = client.meta(entry.fileId)`, i.e. `GET /v1/file/{id}`. There is no bulk "what changed since revision X" endpoint in `server.rs` — the routes are `health`, `pair`, `roots`, `tree`, `files`, `file/:id`, `file/:id/content`, `ops`, `ops/query`, `conflicts`.

`SyncWorker`'s periodic request is 15 minutes (`PeriodicWorkRequestBuilder<SyncWorker>(15, MINUTES)`), so this loop runs every 15 minutes on every install.

**Reproduction.** Cache 1,000 documents on the phone (Mirror "keep everything"), then watch the PC's server log or a packet capture during a sync: 1,000 sequential `GET /v1/file/<id>` requests, regardless of whether anything changed.

**User impact.** With 1,000 cached files and ~10 ms per LAN request that is ~10 s of radio work every 15 minutes; on a slower link or a bigger library it is minutes, and it holds a wake lock. It also delays the thing the user actually cares about — their own edits being pushed — because pulling happens after pushing but still inside the same worker run, competing for the same battery budget. On a large library the sync will routinely exceed WorkManager's window.

**Root cause.** `pullChanges` was written against a per-file API because that is what the download path needed, and the "skip work" optimisation was applied to the *queries* (`drafts`/`pending`/`conflicted` read once, with a comment saying so) but not to the *network*.

**Recommended fix.** Add a cheap change-list endpoint and use it as the outer loop:
1. Host: `GET /v1/changes?since=<rev_or_timestamp>&root_id=…` returning `[{file_id, rev, content_hash, size, deleted}]` for rows whose `updated_at > since`, plus a `server_time` to feed the next call. The index already has `files.updated_at` and `files.deleted`, so this is a single indexed query.
2. Phone: store the last cursor per host, call `changes` once, then `meta`/`download` only for the ids that differ.
3. Keep the current per-file path as the fallback when the host returns `NOT_SUPPORTED` (protocol-version gated), so old hosts keep working.

**Regression test.** An Android unit test asserting that `pullChanges` with 100 cached entries and a change-list of 0 diffs issues exactly **one** request (inject a counting fake `HostApi`). On the host side, a protocol test that `/v1/changes` returns only rows newer than the cursor and that a cursor survives a restart.

---

### H3 — A new `OkHttpClient` (new connection pool, new TLS handshake) is built for every API call

**Evidence.** `Repository`:
```kotlin
suspend fun api(): HostApi? { ... return HostApi(host.baseUrl, host.fingerprint, token) }
private suspend fun requireApi(): HostApi = api() ?: throw IllegalStateException(...)
```
and `HostApi.init` builds a fresh client every time:
```kotlin
client = OkHttpClient.Builder()
    .sslSocketFactory(context.socketFactory, trust)
    ...
    .build()
```
Every screen call goes through `guarded("GET /v1/roots") { requireApi().roots() }` — one `HostApi`, therefore one `OkHttpClient`, therefore one `SSLContext` and one connection pool and one dispatcher — **per request**. `checkConnection()` does the same on every poll (`repo.api()?.health()`), and it is called from `MainActivity` on start, from `HomeScreen`, and from `Settings`.

**Reproduction.** Browse five folders on the phone, then inspect the PC's log at TLS level, or time 20 sequential `api().roots()` calls from a test: each pays a full handshake because no client ever reuses a pooled connection.

**User impact.** Every navigation in the app pays a TLS handshake that pinning makes more expensive than usual (ECDSA verify against a self-signed cert). On a mid-range phone over Wi-Fi this is tens of milliseconds of added latency per tap, felt as an app that is always slightly slow. It also churns file descriptors and threads: OkHttp's dispatcher and connection pool are per-client, and idle pooled sockets live up to 5 minutes, so a burst of navigation leaves abandoned sockets around until the cleaner runs.

**Root cause.** `HostApi` was written as a value object (base URL + fingerprint + token) and happens to own the transport. The transport is the expensive part and should be shared.

**Recommended fix.** Split the two: keep `HostApi` as a thin request builder, and hold one `OkHttpClient` (or one per host fingerprint) in `Repository`, created lazily and reused. Because the pinned trust manager is per-fingerprint, cache the client keyed by fingerprint and rebuild only when the host is re-paired.

**Regression test.** A unit test that calls `repo.api()` twice and asserts the underlying `OkHttpClient` instance is identical, plus a counting interceptor asserting that two sequential `roots()` calls open exactly one connection.

---

### H4 — Startup recovery walks every approved root synchronously before the window exists

**Evidence.** `lib.rs`:
```rust
pub fn run() {
    let _ = db::db();
    let report = recovery::run_startup_recovery();   // <-- synchronous, on the main thread
    ...
    tauri::Builder::default() ... .run(...)
```
and `recovery.rs` finishes with a full tree walk of every root:
```rust
for root in index::list_roots().unwrap_or_default() {
    let walker = walkdir::WalkDir::new(&root.path)...
    for entry in walker {
        if name.starts_with(".dw-") && name.ends_with(".tmp") { remove_file(...) }
    }
}
```

**Reproduction.** Share a folder with 50,000 files (or any folder on a network share that is slow to enumerate) and launch the app. The window does not appear until the walk completes; the taskbar shows no window for the duration.

**User impact.** Cold start becomes proportional to library size — seconds for a normal user, tens of seconds to minutes for the users who most need the app (large document folders, network shares). A user who launches the app and sees nothing happens will launch it again, and the second instance then fights for the port range and the database.

**Root cause.** Recovery is treated as a startup prerequisite. Only the *operation* reconciliation is a prerequisite (it must happen before serving edits); deleting leftover `.dw-*.tmp` files is housekeeping.

**Recommended fix.** Split the function: run `run_startup_recovery`'s op reconciliation synchronously (it is bounded by the number of non-terminal ops, which is small), and move the temp-file sweep into the existing background reconcile task, before its first pass. Also give the sweep the same "skip a pass if one is running" guard.

**Regression test.** A timing test that builds a root with 20,000 files and asserts `run_startup_recovery()` returns in under, say, 250 ms, with the temp sweep excluded; a separate test that the sweep still removes a planted `.dw-x.tmp`.

---

### H5 — Three divergent implementations of "keep a version of this file"

**Evidence.** Three near-identical routines, with **different policies**:
```
ops.rs:647    fn backup_version(file, source) -> Result<PathBuf>       // no size cap, no dedupe, copies every time
index.rs:1145 fn store_version_file(file_id, rev, hash, size, source) // 8 MiB cap + dedupe + keep 20
index.rs:1210 fn record_safety_snapshot(tx, ...)                      // 8 MiB cap + dedupe + keep 20
ops.rs:658    fn prune_versions(file_id, keep)
index.rs:1262 fn prune_snapshot_files(tx, file_id, keep)
```
`backup_version` (used by `apply` and `restore_content` — i.e. every save) has **no** `MAX_SNAPSHOT_BYTES` guard and no "already have this hash" check, while the two scan-path functions cap at 8 MiB and dedupe.

**Reproduction.** Save a 200 MB document from the phone three times, then look at `%APPDATA%\DocWorkspace\backups\<file_id>\`: three 200 MB copies (~600 MB) are created by the save path, whereas the same file found during a scan is not snapshotted at all (over the 8 MiB cap). Both behaviours are "intended" by their own function; they contradict each other.

**User impact.** Disk consumption on the save path is unbounded by size — twenty versions of a 500 MB file is 10 GB — while the scan path silently provides no protection for exactly those large files. So the user gets the worst of both: the disk cost from one code path, and the missing safety from the other. Verification of "restorable" also differs: `list_versions`/`restore_version` will happily offer a 200 MB backup that the other path would never have created.

**Root cause.** The snapshot idea was implemented twice for different call sites (transaction-scoped vs standalone) and a third time for the operation path, and the shared policy was never extracted. The comment block above `store_version_file` even contains two stacked doc comments from an earlier edit, which is a fingerprint of this duplication.

**Recommended fix.** One module, one policy, two signatures: `versions::capture(&Connection, file_id, rev, hash, size, source) -> Option<PathBuf>` used from the operation path, and `versions::capture_in(&Transaction, ...)` that delegates to the same policy (cap, dedupe, keep N, prune). Put `MAX_SNAPSHOT_BYTES` and `KEEP` in exactly one place. Decide deliberately what happens above the cap — skip, or store with a different policy — and implement that one answer.

**Regression test.** A table-driven test asserting all three call paths produce identical `versions` rows and identical on-disk counts for the same file at the same size (including a 9 MiB file and a file saved twice with identical content), and that pruning never leaves the `versions` table and the backup directory disagreeing.

---

### H6 — The two most dangerous Android classes have no tests at all

**Evidence.**
```bash
grep -rln "SyncEngine\|MirrorEngine" apps/android/app/src/test
# (no output)
```
`SyncEngine.kt` is 680 lines and `MirrorEngine.kt` is 408. They own: the outbox state machine, `requeueStale`, the ambiguous-outcome query, conflict recording, `keepMine`/`keepHost`/`keepBoth`, the "local work wins over pull" rule, and quota-bounded batch downloads. The 134 existing tests cover the *pure* helpers around them (`SyncOutcome`, `SyncRetry`, `ConflictNaming`, `DocumentStateResolver`, `StoragePolicy`) but not the code that calls them.

**Reproduction.** `grep -rln "SyncEngine" app/src/test` returns nothing; then note that `SyncEngine` requires a `HostApi`, an `AppDatabase` and a `FileStore`, so it is currently untestable without refactoring.

**User impact.** Every rule Review B relies on — "an op is never deleted until the host proves it", "an unknown transport outcome is UNKNOWN, not guessed", "a conflict preserves local bytes" — lives in untested code. These are exactly the paths that lose documents, and they are also the paths that change most often. A regression here is invisible until a user reports a lost edit.

**Root cause.** The dependencies are concrete classes (`AppDatabase` from `AppDatabase.get()`, `HostApi`, `FileStore` taking a `Context`) rather than interfaces, so no test double is possible without an emulator and a live host. The pure helpers were extracted and tested; the orchestrator was not.

**Recommended fix.** Introduce the smallest possible seams, not a rewrite: a `Host` interface (`roots`, `tree`, `meta`, `downloadTo`, `pushOp`, `queryOp`) implemented by `HostApi` in production and by an in-memory fake in tests; a `FileStore` interface or an injected root directory; and `AppDatabase.inMemory()` for Room (Room already supports this on Robolectric, which is already a dependency). Then test the state machine directly: push succeeds, push times out then `queryOp` says APPLIED, push says CONFLICT, `requeueStale` after a simulated process death, `keepMine` whose op stays queued, and pull refusing to overwrite a file with a draft.

**Regression test.** At minimum four tests, one per rule in the class doc comment, plus a `keepMine`-fails-to-reach-host test asserting the conflict row survives. These are cheap once the fake exists and they pin the behaviour Review B audited.

---

## 6. Medium

### M1 — A new SQLite connection per lookup, and an N+1 inside the Activity view

**Evidence.** `db.rs`:
```rust
pub fn read(&self) -> Result<Connection> { Connection::open(db_path()) ... }
```
`identity::device_name` uses `db::db().read()` (a fresh connection) and is called **per row** inside `recovery::pending_ops` (up to 50 rows), `recent_ops` (20), and both `list_conflicts` functions — while the outer statement is still open on the main connection. `index::device_can_access` and `root_edit_allowed` each open another connection per call, and `/v1/roots` calls `device_can_access` once per root.

**Reproduction.** Open Activity with 50 pending ops and `recent_ops` non-empty; count `Connection::open` calls (or watch file handles) — one per row per list, plus one per root per `/v1/roots`.

**User impact.** Each `Connection::open` re-opens the database file, reads the WAL header and sets pragmas. It is ~0.1–1 ms each, so Activity's construction is tens of milliseconds of pure overhead and `/v1/roots` with 20 shares opens 21 connections. It is not catastrophic, but it scales with data and it is the kind of cost that shows up as "the app is sluggish on a big library". It also means `read()` connections never have `foreign_keys=ON`, so any write that goes through them (see M2) silently skips referential integrity.

**Root cause.** `read()` exists to avoid deadlocking on the main mutex for helpers that might be called while it is held. That is a real constraint, but it was solved by opening a connection instead of by restructuring the call.

**Recommended fix.** Two steps: (a) replace the per-row `device_name` calls with a single join (`LEFT JOIN devices d ON d.device_id = o.device_id`) so the name arrives from the outer query; (b) keep a small pool (e.g. 2–4) of long-lived read connections with `foreign_keys` set, rather than one per call. Then `device_can_access` costs a query, not a connection.

**Regression test.** A counting test around `Connection::open` asserting `pending_ops()` with 50 rows performs at most one open, and that `/v1/roots` with 5 roots performs at most two.

### M2 — `register_new_file` performs a write through the read connection

**Evidence.** `index.rs`:
```rust
pub fn register_new_file(...) -> Result<String> {
    ...
    let conn = db::db().read().context("register new file")?;   // read() = separate, unconfigured connection
    conn.execute("INSERT INTO files ... ON CONFLICT(root_id, rel_path) DO UPDATE ...")?;
```
This is the only INSERT/DELETE in the codebase that goes through `read()`. `read()` sets only `busy_timeout`; it does not set `foreign_keys`, and it is not serialised by the main mutex.

**Reproduction.** Call `write_conflict_copy` while any other write transaction is open on the main connection (H1's scan window is the easy way): the secondary connection's INSERT waits `busy_timeout` (5 s) and then fails with `database is locked`, which surfaces to the phone as `CONFLICT_COPY_FAILED`.

**User impact.** A conflict copy is the app's last line of defence for the user's bytes. A lock collision at exactly that moment turns "we kept your version" into "we could not keep your version". Rare, but it fails at the worst possible time.

**Root cause.** The function needs to insert while the caller may hold variables derived from the main connection, and `read()` was the available escape hatch. It is a write disguised as a read.

**Recommended fix.** Rename `read()` to something that says what it does (`extra_connection`) or, better, make `register_new_file` take `&Connection` and have callers pass either the main guard or a transaction. Set `foreign_keys=ON` on every connection created.

**Regression test.** A test that opens a write transaction on the main connection and calls `register_new_file`, asserting it succeeds (or fails fast with a typed error, not a 5-second stall).

### M3 — Tailwind is wired into the build but used nowhere

**Evidence.**
```js
// postcss.config.js
'@tailwindcss/postcss': {},
```
```bash
grep -rn "@tailwind\|@apply" src/*.css     # no matches
ls tailwind.config.*                       # does not exist
```
`package.json` declares `tailwindcss`, `@tailwindcss/postcss`, `autoprefixer` and `postcss` as dev dependencies. The styling is entirely hand-authored in `design-system.css` and `index.css`.

**Reproduction.** Delete the four packages and the `postcss.config.js` plugin entry, run `npm run build`, and compare `dist/assets/*.css` — byte-identical output.

**User impact.** No runtime effect. It is a maintenance trap: a new contributor sees Tailwind configured and adds utility classes that do nothing, and every build pays a PostCSS pass for an empty plugin. It also implies a styling approach the code explicitly rejected.

**Recommended fix.** Remove the four dev dependencies and the Tailwind entry in `postcss.config.js` (keep PostCSS itself only if something else needs it; nothing does today).

**Regression test.** A build check asserting `postcss.config.js` declares no plugins, or simply the absence of the packages from `devDependencies` — the cheapest guard is a lint rule that fails on `@apply` in CSS.

### M4 — Pairing lockout is global, so one LAN peer can lock out every user

**Evidence.** `server.rs` holds `PAIR_FAILURES` as a process-global `Vec<i64>` with `PAIR_MAX_FAILURES = 8` over `PAIR_WINDOW_MS = 5 min`, and `pair()` returns `429 TOO_MANY_ATTEMPTS` for everybody once the count is reached. Only a *successful* pairing calls `clear_pair_failures()`.

**Reproduction.** From any machine on the same network, send 8 POSTs to `/v1/pair` with a wrong six-digit code. The legitimate phone now gets `TOO_MANY_ATTEMPTS` for five minutes even with the correct code.

**User impact.** A user cannot pair their own phone, and the message ("Too many incorrect codes. Wait five minutes and create a new code") blames them for something they did not do. On a shared or public Wi-Fi this is trivially reproducible by anyone.

**Root cause.** Rate limiting was implemented as a single counter because the endpoint has no authenticated identity to key on. That is the right instinct — a counter is necessary, since a six-digit code is only 10⁶ — but the scope is too wide.

**Recommended fix.** Keep the global ceiling but make it much higher, and add a per-source limit as the primary control: key the short window on the peer address (already available as `_peer` in the accept loop, currently discarded) or, if the code is the only handle, lock only the *code* being guessed rather than the endpoint — invalidate the active session after N failures and tell the phone to generate a new one.

**Regression test.** A protocol test: 8 failures from source A produce `429` for A, and a valid `pair` from source B still succeeds within the same window.

### M5 — `/v1/health` is unauthenticated and discloses the host name, id and certificate fingerprint

**Evidence.** `server.rs`, `health()` takes no `HeaderMap` and no token check; it returns `host_id`, `host_name`, `fingerprint`, `port`, `proto_version`.

**Reproduction.** From any device on the LAN: `curl -k https://<pc>:47821/v1/health`.

**User impact.** Any device on the network can enumerate DocWorkspace hosts and learn the machine's name (`COMPUTERNAME`, e.g. `GARVD-DESKTOP`) and the exact certificate fingerprint. That is reconnaissance: it tells an attacker which hosts are worth attacking and gives them the pin value they need to impersonate a host to a phone that trusts it. It does not by itself grant access, which is why this is Medium and not higher.

**Root cause.** Pairing needs *some* unauthenticated information (the phone must verify the fingerprint before it has a token), so the whole identity block was exposed. Only the fingerprint and protocol version are actually needed pre-pairing.

**Recommended fix.** Split it: an unauthenticated `/v1/health` returning `{ok, proto_version, fingerprint}` only, and an authenticated `/v1/host` returning name, id and port. The phone already has the fingerprint from the QR payload, so the pairing flow continues to work.

**Regression test.** A protocol test asserting the unauthenticated body's key set is exactly `{ok, proto_version, fingerprint}` and that the host name does not appear in it.

### M6 — The failure-injection suite is one ignored 1,142-line test that CI will never run

**Evidence.**
```
failures_tests.rs: 1,142 lines, exactly one #[tokio::test], annotated
  #[ignore = "owns the process-wide database; run alone with -- --ignored --test-threads=1"]
```
Observed in this audit's `cargo test --release` output:
```
test failure_tests::failure_injection_suite ... ignored, owns the process-wide database
test perf_tests::perf_host_baseline ... ignored, wall-clock probe
```
and when the two ignored tests are run in the same process, `perf_host_baseline` fails with `no such table: roots`, because `perf_tests` sets `DOCWORKSPACE_DATA_DIR` and initialises the process-global `DB` `OnceLock`, while `failure_tests` needs a different database. I observed that failure earlier in this audit sequence; run alone, `perf_host_baseline` passes (numbers in §1).

**Reproduction.** `cargo test --release` → 0 of the failure cases run. `cargo test --release -- --ignored --test-threads=1` → they collide.

**User impact.** The only tests that exercise the write path's failure modes (the ones this product's correctness depends on) are excluded from the default run, and cannot be run together. In practice they are run by hand, occasionally, by whoever remembers. A regression in the conflict path passes CI.

**Root cause.** The database is a process-global `OnceLock` (`static DB`), so tests cannot have isolated databases in one process, and the workaround was to serialise everything into one test with `--test-threads=1`. That is a design consequence of `db()` returning `&'static Db`, not a testing-only mistake.

**Recommended fix.** Make the database handle injectable (`Db` passed explicitly to `index`/`ops`/`recovery` functions, with a thin `db()` accessor for the command layer), then split the suite into one test per failure mode, each creating its own temp dir and `Db`. Until that refactor lands, at minimum add CI jobs that run each ignored test alone so they actually execute.

**Regression test.** `cargo test` alone should exercise at least one conflict and one rejection case without any `--ignored` flag. Track the ignored-test count as a failing budget if it grows.

### M7 — Rename/move are not atomic across the filesystem and the index

**Evidence.** `index.rs::rename_entry` and `move_entry`:
```rust
std::fs::rename(&source, &target)?;      // disk changed
util::flush_dir(parent);
remap_index_paths(root_id, &old_rel, &new_rel, Some(new_name))?;   // index changed
```
If `remap_index_paths` fails (it can: it bails on a conflicting destination after the rename has already happened, and any `?` on a `conn.execute` propagates), the window reports an error while the file **has** moved. The transfer/version code inside `remap_index_paths` also deletes stale `deleted = 1` rows at the destination, which is destructive and not rolled back.

**Reproduction.** Rename a file to a name that a tombstoned row still occupies, or make the DB read-only (`chmod`/ACL) and rename: the file moves, the command returns an error, and Files still lists the old path as `missing` while the new path is unindexed until the next scan.

**User impact.** A rename that appears to fail but succeeded — the user retries, and the second attempt fails with "An item with that name already exists here", which is confusing and contradicts the first error. The document is safe, but the index is wrong for up to 60 s (longer if C2's scanning is already saturated).

**Root cause.** Two stores (NTFS, SQLite) without a shared transaction, and the failure ordering was chosen for the happy path.

**Recommended fix.** Make the index update the *first* step that can fail cheaply: pre-validate the destination against the index (already partially done via `live`), then perform the rename, then update the index, and if the index update fails, rename back before returning the error. Alternatively, mark the row `pending_move` before the rename so a scan can complete the reconciliation rather than treating the file as new.

**Regression test.** A test that makes the DB fail after the rename (inject a failure hook) and asserts the file is back at its original path and the index still resolves it.

### M8 — `keepMine` makes a pointless network call that can fail the user's successful resolution

**Evidence.** `SyncEngine.keepMine` ends with:
```kotlin
if (db.outboxDao().find(op.opId) == null) { db.conflictDao().resolve(...) }
client.health()          // result discarded; and it can throw
return report
```
The conflict has already been resolved and the report already computed when this line runs. Nothing reads the value.

**Reproduction.** Resolve a conflict with "Keep mine" while the PC becomes unreachable in the last millisecond; the throw propagates out of `keepMine` even though the outbox row was delivered.

**User impact.** On the conflict-resolution path — the one place the app must not be flaky — a redundant round trip adds latency and can turn a completed resolution into an error dialog, inviting the user to retry something that already worked.

**Root cause.** Looks like a leftover liveness check from an earlier version of the flow.

**Recommended fix.** Delete the call. If a liveness signal is genuinely wanted, take it from the `report` that was just produced.

**Regression test.** A `keepMine` test with a fake host that throws on `health()` and succeeds on `pushOp`: assert `keepMine` returns the report and the conflict is resolved.

### M9 — Diagnostics only go to `eprintln!`

**Evidence.** Every log line in the Rust host is `eprintln!` (`[db]`, `[identity]`, `[server]`, `[ops]`, `[reconcile]`). A bundled MSI has no console, so on Windows these go to a detached stderr that nobody captures. `db.rs` even says "hence the loud log line" about database quarantine — but there is nowhere to read it.

**Reproduction.** Force a corrupt database (write garbage over `docworkspace.db`), launch the installed app: the index is quarantined and recreated with no message anywhere the user can see, and the app silently loses shares, versions and paired devices.

**User impact.** Recoverable events (corruption, certificate rotation, a failed reconcile) are invisible to the person they affect, and unreportable to whoever supports them. The recovery report *is* surfaced in Activity via `RECOVERY_REPORT`, but only the startup reconciliation — not the db quarantine or the identity rotation.

**Recommended fix.** Add a rolling log file under `data_dir()/logs/` (a `tracing` subscriber or a small `log` + file writer), and surface the two destructive-but-automatic events (DB quarantine, certificate rotation) in the UI as a persistent notice, not just a log line.

**Regression test.** A test asserting that a quarantined database produces a notice in the host's status payload, and that a log file is created on startup.

---

## 7. Low

### L1 — `roots_body` is dead code and the compiler says so
`cargo test` emits `warning: function 'roots_body' is never used` for `server.rs:395`. The doc comment explains it exists "so the shape can be pinned by a test without a database" — and `protocol_tests` does pin the envelope shape independently. Either wire the test to use it or delete it; a standing warning trains people to ignore warnings.

### L2 — `installAppearance` registers a media-query listener that is never removed
`theme.ts:56` calls `media?.addEventListener('change', ...)` with no counterpart `removeEventListener`. It is called once per app lifetime, so this is not a practical leak — but it is asymmetric with the careful cleanup everywhere else in `App.tsx`, and it will become a real leak the first time it is called from a component.

### L3 — `devFixtures.ts` (608 lines) ships in the source tree
It is correctly gated on `VITE_FIXTURES` and does not appear in a clean production build (I verified `dist/assets/*.js` contains no `Palette.json` after `npm run build`). Not a defect; noted so that a future reader does not mistake fixture data for a live-data path, and so the tree-shaking behaviour is not accidentally broken by importing it eagerly.

### L4 — Repository hygiene: ~90 scratch files at the root, and no version control
The project root contains `_e2e_host.py`, `_failure_wire.py`, ~30 `_*.log` capture files, `server.rs.broken`, `lib.rs.new`, `docworkspace.db`, `__pycache__/`, `recovered/`, `fns/`, and ~40 one-off `fix_*.py` / `rewrite_*.py` scripts. There is no `.git` (`git rev-parse` fails), so there is no history, no diff, and no way to bisect a regression — this audit had to rely on file timestamps to establish what is current. For a product at 1.0.0 this is the highest-value cleanup available: it costs nothing at runtime and it is the prerequisite for every other quality practice.

### L5 — Release build does not shrink or minify
`app/build.gradle`: `release { minifyEnabled false }`, with no `shrinkResources`. The app is small and its code is not secret, so this is cosmetic in effect — but it also means R8's dead-code and resource analysis never runs, so unused code and resources accumulate unnoticed.

### L6 — Stale build artifacts are indistinguishable from current ones
`apps/windows/dist` was rebuilt during this audit; before that it contained a `VITE_FIXTURES=1` bundle, and `apps/windows/src-tauri/target` holds release binaries from several dates. With no VCS and no build stamp in the UI, "which binary am I looking at" is unanswerable. A version + commit sha (or build timestamp) in the About/Settings surface would fix it.

---

## 8. Duplicate implementations

Beyond H5 (the three version stores), three smaller duplications are worth recording because each one is a place where two copies will drift.

| Area | Copies | Risk |
|---|---|---|
| Outcome serialisation | `Outcome` (serde, `ops.rs`) and `create_applied`/`create_rejected`/`outcome` (manual `json!`, `ops.rs`) both build the wire contract; `result` is duplicated alongside `status` for older clients | Already documented as intentional ("Both always agree"), but nothing enforces it. A test asserting `status == result` for every variant would. |
| Conflict-listing queries | `list_conflicts()` and `list_conflicts_for_device()` are the same 20-line query, differing only by the `device_id`/`EXISTS` predicate | The device-scoped one is the security boundary. A future fix applied to only one of them silently reopens Review A's "any token can see every conflict" bug. Extract the row-mapping closure and share it. |
| Root/file path resolution | `resolve_target`, `resolve_read_target`, and `paths::{resolve_read, resolve_write, resolve_dir}` each re-derive containment, with file-share special cases layered on top | This is the single most security-sensitive logic in the product and it exists in five variants. It is currently correct in all of them (I traced each), which is exactly why it is worth consolidating before one copy rots. |

---

## 9. Dependencies

**Rust (`Cargo.toml`).** No unnecessary dependency found. `blake3` (content) and `sha2` (tokens, cert fingerprint) are used for different purposes and cannot be merged without changing on-disk formats. `hyper`/`hyper-util`/`tower` are needed only because the TLS accept loop is hand-rolled rather than using `axum-server`; that is a defensible choice and I do not recommend changing it. `anyhow` is used for error context, not for control flow. Nothing to remove.

**npm.** Four dead packages (`tailwindcss`, `@tailwindcss/postcss`, `autoprefixer`, `postcss`) — see M3. Everything else is used: `qrcode.react` in Devices, `@tauri-apps/plugin-dialog` for file pickers, `jsdom` + testing-library in the 25 frontend tests.

**Gradle.** `zxing-android-embedded` + `zxing:core` are both present; the embedded wrapper normally brings `core` transitively, so `com.google.zxing:core:3.5.3` is likely redundant — worth checking with `./gradlew :app:dependencies` before removing. `security-crypto:1.1.0-alpha06` is an alpha in a release build; it is the current stable-line artifact for `EncryptedSharedPreferences` but the alpha pin deserves a note in the risk register.

**androidx.work** is correctly used with an `UNMETERED` constraint, and the comment explaining that cellular cannot reach a LAN host is right.

---

## 10. What the checks prove, and what they do not

**Proven by running them.**
- The Rust suite passes (11/11 runnable), the protocol tests pass, the corruption-quarantine test passes.
- The TypeScript compiles under `tsc --noEmit` with zero errors, and 25 frontend tests pass.
- 134 Android unit tests pass across 17 classes.
- The warm scan of an unchanged 1,501-file tree costs 1,128 ms (C2's evidence).
- `list_dir` at 1,500 entries is 14 ms median / 21 ms p95 — the batch-query optimisation in `list_dir` is real and effective. Do not touch it.

**Not proven.**
- **No end-to-end run of the two apps together.** I did not pair a phone with the host during this audit; findings about the push path are code-derived plus the project's own protocol/failure tests, which do exercise the HTTP surface.
- **No Android instrumentation test run.** The 134 tests are JVM/Robolectric unit tests; nothing exercised Compose rendering or a real Room file.
- **No measurement on a large corpus.** C2's projection to 50,000 files is arithmetic from the measured 0.75 ms/file, not a measurement of a 50,000-file tree. It is stated as a projection for that reason.
- **No profiling.** M1 and H3 are counted-call findings, not profiles. I did not run a sampler.
- **Memory safety review is by reading, not by tooling.** I did not run Miri or a sanitizer; the `unsafe` blocks are limited to `secure_store.rs` (DPAPI), `util.rs` (`ReplaceFileW`/`MoveFileExW`/`CreateFileW`/`FlushFileBuffers`) and both are correctly paired with `LocalFree`/`CloseHandle` on every path I traced.

---

## 11. Recommended order of work

1. **C1** — rotate the key and get the `.jks` and its passwords out of the tree. This is the only finding with an external blast radius.
2. **C2** — mtime short-circuit before hashing. One function, measured payoff, stops the biggest ongoing user-visible cost.
3. **H1** — get filesystem I/O out of the DB lock. This is what makes saves fail under load.
4. **H5** — one version-capture policy instead of three.
5. **H2** — a changes endpoint and a cursor on the phone.
6. **H3** — one shared `OkHttpClient`.
7. **H4** — move the temp sweep off the startup path.
8. **H6** — the `Host` fake and four `SyncEngine` tests.
9. **M1, M2, M7, M8** — cheap correctness and cost fixes in the same area.
10. Everything else, in the order listed.

The pattern worth noticing: five of the top eight are the same class of mistake — **work proportional to corpus size on a fixed schedule, or in a critical section**. Fixing that class (measure per-item cost, short-circuit on unchanged data, keep disk I/O out of the lock) resolves more user pain than any feature in the backlog.
