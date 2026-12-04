# DocWorkspace — User Journeys

> **Superseded — 4 December 2026.** This journey document was written before the
> interface was rebuilt. The current authority is `docs/product/USER_JOURNEY_MAP.md`. This file is kept
> for history: it is not wrong about the plan, but it no longer describes the build.
> See `docs/INDEX.md` for what is authoritative.

Every journey below is written against the source as it exists on 2026-11-28.
Where the product only *specifies* a step, it says so. Friction is rated
P0–P3 using the ledger vocabulary.

## J1 · Windows first launch

| Step | Actual behaviour | Source |
| --- | --- | --- |
| 1 | Files opens on a setup sequence: *Share a folder* → *Pair a phone* → *Work offline* | `Browse.tsx` wizard |
| 2 | `Choose folder` opens the native picker; `Share files` opens a multi-file picker | `api.ts`, `pickFolder/pickFiles` |
| 3 | The folder is indexed synchronously; the header reports `Indexing…`, then the real count | `index_roots`, `workspace_stats` |
| 4 | The list replaces onboarding; a *No phone paired yet* inline row offers Devices | `Browse.tsx` |

**Friction.** The wizard has three steps but only the first two are actionable;
*Work offline* is explanatory and carries no state. A new user can finish the
screen without knowing that the phone must be on the same Wi-Fi. **P2.**
Cancelling the picker leaves no trace, which is correct, but there is no
sentence explaining that nothing was shared.

## J2 · Pairing (the journey that failed in the field)

| Step | Actual behaviour |
| --- | --- |
| 1 | Devices → `Pair a phone` → address, six-digit code, 5-minute countdown, QR |
| 2 | Phone: scan, or type address + code + 64-hex fingerprint (copy buttons on Windows) |
| 3 | Phone fetches `/v1/health`, compares `proto_version`, posts `/v1/pair` |
| 4 | Host registers the device with a hashed token; phone stores host id, URL, pin |
| 5 | Both sides show the device/PC as paired |

**What broke (now fixed at the host, unproven on the phone).** The phone refused
the PC certificate before sending the pairing request, for two independent
reasons: hostname verification ran after the certificate pin, and both sides
offered TLS 1.3 only while the app supports Android 8. Identity is now the pin;
TLS 1.2 is offered. The failure copy separates *different certificate*,
*certificate rejected* and *no shared protocol* (`HostFailure.kt`).
**Residual friction.** Pairing is the only way to establish trust, and it is
also the only way to recover from a changed PC address. **P1** until discovery
exists.

## J3 · Browsing and opening a document (Windows)

1. Pick a share in the sidebar or the chip strip.
2. Breadcrumb / `Up` / `Backspace` to move; `Ctrl+F` to search, `Escape` to clear.
3. Single click or arrow keys select; the details pane fills with path, size,
   revision, hash and capability.
4. `Enter` or double click opens: text-family in the editor, everything else in
   the Windows default app.

**Friction.** The details pane offers *Show in folder* and *Open in default app*
but no *Copy path*, which is the action people reach for when they want to use
the file elsewhere. **P3.** Rows are single-select; there is no bulk move or
delete, so "organise" on the PC is done in Explorer. **P2** (DW-201).

## J4 · Editing and saving (Windows)

1. Editor opens with `In sync with disk`.
2. Typing marks the buffer dirty; `Ctrl+S` commits through `ops::apply`.
3. Success → `Saved on PC · revision N`; failure → banner with the real reason.
4. Leaving with unsaved edits raises a guard with *Keep editing* / *Discard and
   leave* (Escape = keep).

**Friction.** The save result is honest, but the editor cannot show what changed
against the previous revision — version history lists revisions with no diff.
**P2.** No Markdown preview on this side, while the phone has one. **P2**
(DW-202).

## J5 · Conflict

1. Phone pushes content with a stale `base_rev`.
2. Host writes the phone's bytes to a conflict copy, records the conflict, and
   returns `CONFLICT` with both revisions and the copy's id/name.
3. Phone lists it under Review with *Keep mine / Keep the PC copy / Keep both*.
4. Windows shows it in Activity with the same facts; acknowledge clears it.

**Friction.** Conflict copy names are deterministic but long; on a small phone
the two similar names in the editor banner are hard to tell apart. **P2.** The
copy is never deleted automatically, which is correct but accumulates — Settings
explains the policy rather than offering cleanup. **P3.**

## J6 · Offline preparation and offline reading (Android)

1. Open a document's details → *Keep offline* (pin).
2. Download streams to a temp file, checks size and SHA-256, then atomically
   promotes; state becomes `Offline ready`.
3. With the PC away, Browse shows the last known listing and cached copies open
   read-only-or-editable depending on capability.

**Friction.** There is no "make this folder available offline" action; pinning
is per file, so preparing a project folder is repetitive. **P2** and directly
relevant to the requested organisation feature.

## J7 · Offline edit → reconnect → saved on PC

1. Edit a pinned/cached text file; the draft is fsynced to the journal and the
   row reads `Saved on device`.
2. Save queues an outbox op with a UUID and the frozen text; state `Pending sync`.
3. `Sync now` or WorkManager pushes; success → `Saved on PC`, failure →
   `Waiting for your PC`, `Outcome unknown` or `Sync error` with a reason.
4. Process death mid-push is recovered by `requeueStale()` and idempotent replay.

**Friction.** The path is correct but has never been executed on a phone. The
user cannot see *which* bytes are queued, only the state name; Sync details in
Settings lists op id, stage and attempts, which is diagnostic rather than
reassuring. **P2.**

## J8 · Creating a file from the phone (requested — blocked at step 1)

| Step | Status |
| --- | --- |
| 1 | Open the folder that should receive the file — **works** |
| 2 | Tap *New file* — **no such action exists** |
| 3 | Name it, choose `.txt`/`.pdf`/anything — **no sheet, no validation** |
| 4 | Choose a destination folder — **no picker; Browse has no "create here" contract** |
| 5 | Write content offline — **outbox cannot express a create; `fileId` must exist** |
| 6 | Sync, see it on the PC, keep editing it — **host rejects unknown `file_id`** |

This is the single largest product gap and the user's explicit request. Full
design in `UX_AUDIT.md` §7; protocol in `SYNC_ARCHITECTURE.md` §7.

## J9 · Organising from the phone (requested — blocked)

Desired: create a folder, drag or move documents into it, rename a file,
delete with recovery. Actual: folders can only be *browsed*; every mutating
verb except "replace the bytes of an existing file" is missing. **P1.**

## J10 · Using the workspace from another city (requested — blocked)

Desired: phone on cellular, PC at home, create and edit files. Actual: the host
listens on all interfaces at `https://<lan-ip>:<dynamic-port>` with a
self-signed certificate pinned at pairing. There is no relay, tunnel, NAT
traversal or DNS name, and the port can change between launches. **P1** for the
requirement, and it cannot be solved by a setting: see
`ARCHITECTURE_AUDIT.md` §8.

## J11 · Returning after days (Android)

Specified: open into the cached workspace, show `Reconnecting…`, verify the
pinned identity, authenticate, reconcile pending ops, then `Connected`.
Actual: the stored address is tried; if the PC's address changed, the app shows
the offline banner and the user must re-pair or retype the address. **P1**
(FR-04).

## J12 · Removing a device or a share

- Revoke: inline confirm on Windows → device row `Revoked`; the credential stops
  working on the next request, including after a host restart. **Verified.**
- Remove a share: roots and their indexed rows are deleted; pending ops and
  conflicts for those files are deleted with them; version backups stay on disk
  on purpose. Counts no longer include orphaned rows. **Verified by tests.**

**Friction.** Removing a share does not say that backups remain, so disk usage
in Settings can exceed what the file list implies. **P3**, documented rather
than fixed.

## Cross-journey observations

1. **The vocabulary is the strongest part of the product.** `On PC only`,
   `Saved on device`, `Pending sync`, `Saved on PC`, `Conflict`,
   `Outcome unknown` are used consistently in code and copy.
2. **The weakest part is anything that mutates the tree.** The host has exactly
   one write verb, and the UI reflects that. Creation, folders, renaming and
   deletion are absent on both platforms, not merely hidden on Android.
3. **Android is a designed but unrendered product.** Every journey above that
   ends on the phone is a code path plus unit tests, never an observed screen.
