# DocWorkspace — Test Gap Analysis

Compiled from the test sources and the runs executed on 2026-11-28 after the
Phase 2 and creation changes: `cargo test` 10/10, `:app:testDebugUnitTest`
85/85, `_e2e_host.py` 57/57. A later session can re-run the same three
commands; the counts below are those runs, not estimates.

## 1. What exists

| Suite | Location | Size | What it actually proves |
| --- | --- | --- | --- |
| Host contract (Rust) | `apps/windows/src-tauri/src/protocol_tests.rs` (+ `paths` tests) | `cargo test`: 10 passed on 2026-11-28 | Atomic write, replay (including a different payload under the same op id), stale revision, external modification preserved with a usable new revision, terminal post-intent I/O rejection, two concurrent writers, unprovable recovery via `base_hash`, lost-ACK resolution, path traversal, grant overlap, permissions |
| Host end-to-end | `_e2e_host.py` | 57 checks (adds folder/file creation, replay, collision, lost-response query) | Real TLS handshake (1.2 and 1.3), health/proto, auth, single-use code, roots envelope, unicode names, traversal 403, stale 409, idempotent replay, conflict keeps both, revocation across restart |
| Renderer unit | `apps/windows/src/__tests__/format.test.ts`, `theme.test.ts` | 8 tests | Byte/time formatting, appearance persistence |
| Android unit | 10 files under `app/src/test/java/com/docworkspace/app` | 85 `@Test` | Capability mapping (8), conflict naming (5), document state machine (9), host JSON contract (25), live payloads (2), Markdown parser (9), new-item naming (5), storage policy (6), sync outcome classification (12), retry backoff/budget (4) |
| Build checks | `assembleRelease`, `tauri build`, `apksigner verify` | — | Compiles, packages, is signed with the local key |

There is **no** Compose UI test, no instrumented Android test, no Windows UI
automation beyond two PowerShell picker scripts, and no fault-injection harness
that kills a process mid-write on either platform.

## 2. Coverage by requirement

| Requirement | Coverage | Gap |
| --- | --- | --- |
| Pairing, pinning, revocation (FR-01…03) | Strong host-side; Android DTOs decode captured payloads | Phone handshake and reconnection never executed |
| Browse, capabilities (FR-08/09) | Capability unit tests both sides; host listing exercised | Android rendering; no test for a folder with 10k entries |
| Text edit and save (FR-17/20/21) | State machine + sync classification tests; host commit tests | No end-to-end edit→sync→verify on a phone; no Android process-kill test |
| Conflict (FR-22/23) | Host preserves both; naming tested; three decisions unit-backed | No UI test that the decision actually requeues; no diff test |
| Unknown outcome (FR-26) | Host query tests; 12 client classification tests | Lost-ACK on a real socket not simulated |
| Storage/eviction (FR-28…31) | 6 policy tests; eviction protects drafts/pending | No test with a full disk; no test that eviction cannot race a download |
| Path containment (NFR-01) | Rust traversal tests + 403 in E2E | No test for Windows reserved names (not needed yet, needed for create) |
| Accessibility (NFR-05/06) | None automated | Narrator, TalkBack, font scaling, 200 % text all manual/unverified |
| Create/organise (FR-11…16/32) | **Zero** | Feature absent; no tests can exist yet |
| External modification | Covered | Host adopts disk bytes, preserves the phone version, returns a usable revision; asserted in the E2E test |
| Post-intent I/O failure | Covered | Rejection is terminal and queryable with `error` + `detail` |
| Concurrent writers | Covered | Two threads, same base: exactly one APPLIED, one CONFLICT, no overwrite |
| Unprovable recovery | Covered | `base_hash` mismatch refuses to finalise; `UNKNOWN_RECOVERY` |
| Retry bound / pause | Covered (unit) | `SyncRetryTest`, resolver tests; not rendered on a device |
| Create file/folder | Covered (host + unit) | Rust E2E and `_e2e_host.py` cover any-extension creation, replay, collision, traversal, missing folder, View-only; `NewItemNameTest` covers UI naming |
| Offline create reconciliation | Covered in code only | Re-keying is replay-safe by construction; no device process-kill test |
| Remote (FR-05) | **Zero** | No transport to test |
| Discovery/tray (FR-04/06) | **Zero** | Not implemented |

## 3. The five highest-risk untested paths

1. **Android first run to first edit.** 73 unit tests do not execute a single
   Compose frame, a camera intent, a Keystore read, or a WorkManager run.
2. **Lost ACK on a real connection.** The classification logic is tested with
   synthetic exceptions, not with a server that commits and then drops the
   response.
3. **Pull overwriting local intent.** `pullChanges` skips files with drafts/ops;
   there is no test that a draft created *during* a pull is preserved.
4. **Process death between journal write and DB row.** The journal is fsynced
   first by design, but `requeueStale()` only covers the outbox; a crash between
   file and row is not exercised.
5. **Windows native dialogs and external handoff.** `open_external`,
   `reveal_document` and the multi-file picker compile and typecheck; no test
   opened Explorer or verified a grant.

## 4. Test plan for the create/organise feature

### 4.1 Host contract (Rust, must be written before the UI)

| Test | Assertion |
| --- | --- |
| `create_file_applies_and_indexes` | File exists on disk, `files` row exists with rev 1, response carries its id |
| `create_file_replay_is_idempotent` | Same `op_id` twice → one file, same `file_id`, no second revision |
| `create_folder_then_file_inside` | Nested creation works in one session |
| `create_name_collision_keeps_existing` | `NAME_TAKEN` with the existing id; original bytes untouched |
| `create_rejects_traversal` | `../x`, absolute paths, separators in `name` → `PATH_NOT_ALLOWED` |
| `create_rejects_windows_reserved_names` | `CON`, `PRN`, `AUX`, `NUL`, `COM1`, `a:b`, trailing dot/space |
| `create_refused_on_view_only` | `READ_ONLY` before bytes are decoded |
| `create_refused_when_paused` | `RESOURCE_UNAVAILABLE` |
| `rename_updates_rel_path_and_rev` | Listing shows the new name, old path gone, history intact |
| `move_rejects_folder_into_itself` | `PATH_NOT_ALLOWED` |
| `delete_recycles_and_tombstones` | Row `deleted=1`, file in recycle, cache/outbox/conflicts cleaned for that file |
| `delete_of_pending_only_local_file` | No host call needed; phone handles it locally |

### 4.2 Host end-to-end (`_e2e_host.py`)

Extend the existing harness with: create `.txt` and `.pdf` over real TLS, list
the parent and see both, download the created bytes, replay the create, attempt
a traversal name, attempt a create in a View-only grant, rename, move, delete,
then re-list. Keep the same exit-status discipline (each check counted, failure
returns non-zero).

### 4.3 Android unit tests

| Test | Assertion |
| --- | --- |
| `NameValidationTest` | Illegal characters, reserved names, empty extension, 200-char limit, whitespace trimming |
| `ExtensionTest` | `.TXT` normalises to `txt`; unknown extension → `binary`; no extension → `text` with warning |
| `CollisionTest` | Deterministic `name (2).ext`, then `(3)`, no overwrite |
| `CreateOutboxTest` | A create op serialises `kind`, `parent_rel`, `name` and bytes; retry preserves `op_id` |
| `PendingNodeMappingTest` | `APPLIED` rewrites draft/cache/pending rows in one transaction; `local:` id disappears |
| `RoomMigration2To3Test` | Existing hosts/cache/drafts/outbox/conflicts survive; new columns default correctly |
| `CreateStateTest` | Pending create renders `On device only`, then `Saving on PC…`, then `Saved on PC`; never early |

### 4.4 Manual/instrumented matrix (requires a device)

- Create offline, kill the app, relaunch, reconnect → file exists on the PC once.
- Create with a name that already exists → choice shown, nothing overwritten.
- Create in a read-only share → action disabled with the reason.
- Create a folder, move a file into it, rename both, delete the folder.
- Rotate during the sheet; font scale 200 %; TalkBack traversal of the sheet.
- Two phones creating the same name concurrently.

## 5. Migration and data-safety requirements

1. Room 2→3 must be explicit and non-destructive, like 1→2. No
   `fallbackToDestructiveMigration`.
2. New host columns (folder ids, recycle metadata) must be additive; existing
   `files`, `ops` and `conflicts` rows must remain readable.
3. A create that fails validation must leave **no** file, **no** row and **no**
   outbox entry behind.
4. An interrupted create must be recoverable by replay, never by a second
   user-visible file.
5. Version-history policy for created files must be stated: a 0-byte file has no
   snapshot; the first non-empty write becomes revision 1 (or 2 if creation
   counted as 1 — pick one and test it).

## 6. Evidence standard for the next delivery

A feature is "verified" only with:

- the exact command, its exit status and its pass/fail counts;
- the artifact hash when a package is rebuilt;
- for UI, a capture or an instrumented assertion — not "compiles";
- an explicit list of what was **not** run (device, screen reader, network
  change, disk full).

The current repository already follows this standard for the host. The gap is
entirely on the Android runtime and on the not-yet-built create path.
