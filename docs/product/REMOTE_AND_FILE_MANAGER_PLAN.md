# Remote control, anywhere access, and real-time editing — the plan

This is the plan behind "manage my whole PC from my phone, from anywhere." It records what was
shipped, what is next, and the constraints that keep each step honest. Nothing here is implemented
unless it says **shipped**.

## What the user is asking for

1. Reach the PC from outside the house, not only on the same Wi-Fi.
2. Treat the PC's folders as the phone's file manager: browse, create, rename, delete, move.
3. Edit anything, natively, and have the PC's copy be the one that changes.
4. See changes in both directions without pressing a button.
5. Keep versions and never lose work, with a fallback when something goes wrong.

## Shipped in this pass

| Change | Where |
| --- | --- |
| Creating inside a **single-file share** no longer promises the impossible: the Create button is disabled and the screen says why | `ui/BrowseScreen.kt` |
| The PC's **address is editable without re-pairing**; identity (host id + pinned certificate) is untouched | `data/Repository.kt` (`updateHostAddress`), `ui/SettingsScreen.kt`, `ui/AppController.kt` |
| Address parsing is pure and tested (default port, https only, no paths or credentials) | `core/HostAddress.kt`, `core/HostAddressTest.kt` (6 tests) |

Why the create bug happened: the PC's workspace had two **file** shares and no folder share. The host
correctly answered `REJECTED / NOT_A_FOLDER — "this share is a single file"`, and the phone had offered
the Create sheet anyway, so the user saw an error for an action that could never work. Reproduced on the
device: outbox row `create_file … FAILED "this share is a single file"`.

Why "far away" failed: the phone stores one address (`https://192.168.71.34:47821`), which exists only
while the PC sits on the phone's hotspot. With no way to change it, leaving the network left the app
looking at an address that no longer routes.

## The reach problem, and what each option costs

| Option | Works from anywhere | Needs | Verdict |
| --- | --- | --- | --- |
| LAN address (today) | No | nothing | keep as the fast path |
| Private mesh VPN (Tailscale, WireGuard) | Yes | one install per device | **next step** — the address is now editable, so this works today |
| Own relay (WSS, content end-to-end encrypted) | Yes | a small always-on service, device keys, pairing service | phase 2 |
| Port forwarding + DDNS | Sometimes (breaks on CGNAT) | router access, exposes a port | not a default |

The rule that makes any of this safe: **pairing creates identity, not an address.** The address is a
route; the host id and pinned certificate are what was trusted. That separation now exists in code.

## Roadmap

**Phase 1 — reachable (in progress)**
- editable address (**shipped**)
- detect "connected" honestly: a saved address that no longer answers must read as *not reachable*
- onboarding that explains: at home = LAN address; anywhere = private network name

**Phase 2 — a real file manager**
- host ops: `rename`, `move`, `delete` (recoverable trash, not unlink)
- multi-select, search, sort, per-folder counts on the phone
- exit test: everything the Windows Files view can do, the phone can do, with the same audit rows in `ops`

**Phase 3 — live**
- host `GET /v1/events` (WSS): `file.created`, `file.changed`, `file.deleted`, `conflict.raised`
- phone shows the host's committed revision, never a hopeful spinner
- exit test: write on the PC, see it on the phone in ≤ 2 s without a manual refresh

**Phase 4 — edit anything**
- text family: native editor (exists)
- images/PDF: native viewer
- everything else: **open-with handoff** via a `ContentProvider`, then push the returned bytes as a new
  revision. This is how "any extension" is delivered honestly — the real app does the editing.
- exit test: edit a `.docx` in Word on the phone, come back, revision lands on the PC with a matching hash

**Phase 5 — history and safety on the phone**
- `GET /v1/file/:id/versions` + `restore` as an op through the ledger
- a "needs your attention" place for conflicts, with both versions and one-tap restore
- exit test: restore an old revision from the phone, verify the bytes on disk

**Phase 6 — relay for people who will not install a VPN**
- outbound connection from the PC, hole punching first, relay only as fallback
- frames encrypted before they leave the PC; the relay cannot read documents
- exit test: two networks, no port forwarding, no third party able to read content

## Non-negotiables

- A screen may not promise what the host refuses. (This pass fixed one such screen.)
- Saves are verified by hash on disk, never by an indicator.
- Conflicts preserve both sides; nothing is overwritten silently.
- Remote access never means "trust any certificate": the pin stays, and a different PC is refused.
- Snapshot backups are plaintext on the host disk today; do not claim encryption that does not exist.
