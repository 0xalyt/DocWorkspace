# DocWorkspace — Information Architecture

> **Superseded — 4 December 2026.** This document describes a four-destination
> rail with the editor embedded. The shipped rail has five destinations —
> Overview, Files, Activity, Devices, Settings (`apps/windows/src/navigation.ts`)
> — and Android has Home, Files, Offline, Settings. The authoritative
> architecture is `docs/design/SCREEN_DESIGN_SPECIFICATION.md` §2. Kept for the
> reasoning behind embedding the editor, which still holds.

## 1. Windows host

```
DocWorkspace (rail)
├── Files            Ctrl+1   ← daily workspace, first-run sequence when empty
│   ├── Shared locations (roots)
│   ├── Breadcrumb + folder contents
│   ├── Selection details pane
│   └── Document workspace  ← opened from a row, returns to Files
│       ├── Save / save state / Ctrl+S
│       └── Version history (in place)
├── Activity         Ctrl+2   conflicts needing review, unfinished writes, startup recovery
├── Devices          Ctrl+3   pairing code, paired devices, revoke, connection details
└── Settings         Ctrl+4   shared folders, storage, security, about
```

**Why the editor is not a destination.** A document is a workspace with a
parent, not a peer of Files. The previous five-item rail implied "Editor" was a
place you go to find work, which is wrong: documents are found in Files. The
rail now holds four peers, and the open document keeps the Files context with a
`← Files` return path, its own breadcrumb and its title.

**Pairing reminder.** When no phone is paired, Files shows one inline row (not a
card): "No phone paired yet" with a single action that opens Devices. It
disappears once `list_devices` reports an active device — it is not dismissible
decoration, it is state.

**Activity badge.** The count on Activity is `workspace_stats.conflicts`, the
same value the Activity page lists. It is not a notification count.

## 2. Android companion (implemented)

```
DocWorkspace
├── Browse     roots → folder → document list → document details → editor
├── Offline    prepared files, verified downloads, drafts, size and state
├── Review     open conflicts: keep mine / keep the PC copy / keep both
├── Storage    caches, protected copies, drafts, quota and cleanup
└── Settings   connection, pairing details, this device, unpair
```

Compact phones use five equal-width bottom items. From 600 dp the same five
destinations sit in a left navigation rail that also carries the sync action and
the live connection dot; nothing is moved into a hidden “More”. Browse gains a
348 dp details inspector at ≥1000 dp and falls back to the existing sheet below
that. Onboarding is capped at 560 dp and the editor at 860 dp. See
`docs/design/RESPONSIVE_SPEC.md` for the full ladder.

## 3. Two state models that must never be merged

**Trust (persistent)**

| State | Meaning | Where shown |
| --- | --- | --- |
| Not paired | No stored credential | Windows Devices: "Pair a phone"; Android: onboarding |
| Pairing in progress | One-time code issued, ≤ 5 min | Windows Devices QR + countdown badge |
| Paired / trusted | Device credential accepted, host identity pinned | Windows Devices list; Android "Trusted PC" |
| Revoked | Host refuses the credential | Windows badge "Revoked"; Android "Revoked — pair again" |
| Forgotten | Android deleted the trust locally | Android onboarding; Windows still lists the device until removed |

**Live connection (ephemeral)**

| State | Meaning | Where shown |
| --- | --- | --- |
| Connected | TLS established and authenticated this session | Android top bar; Windows does not claim it |
| Discovering | Looking for the known host | Android status line |
| Reconnecting | Backoff in progress | Android status line |
| Paired, unavailable | Trust intact, host not reachable | Android banner + offline workspace |
| Host not running | PC asleep or app quit | Android banner, no data loss |
| Identity mismatch | Certificate does not match the pin | Android blocks the connection, explains why |
| Revoked | Host rejected the credential | Android stops retrying, offers re-pair |

The Windows app shows **host readiness** (is the server listening, on which
address) and **paired devices**. It does not show "phone connected" because the
host does not maintain a persistent session for the UI to observe.

## 4. Document states

`Available on PC` → `Preparing offline` → `Available offline` (only after
full download + hash verification) → `Edited on device` (draft journal) →
`Syncing` → `Saved on PC` (after authoritative confirmation) or `Conflict`
(both versions kept) or `Recovery required`.

The Windows side only ever says "Saved on PC" for a revision the host has
durably committed and verified; the editor's save result is the only source for
that label.
