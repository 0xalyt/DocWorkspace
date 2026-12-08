# Master roadmap — from LAN document conveyor to remote workspace

Sequenced so that every phase is shippable, testable on real devices, and does not put existing working
functionality at risk. Exit criteria are the gate; nothing advances on "mostly done".

## Phase 0 — Investigation (this pass, done)

Deliverables: `VISION.md`, `CAPABILITY_MATRIX.md`, `EXPERIENCE_AUDIT.md`, `CURRENT_STATE.md`,
`REFERENCE_MODELS.md`, `OSI_NETWORK_MAPPING.md`, `C4_ARCHITECTURE.md`, `PROPOSED_ARCHITECTURE.md`,
`REMOTE_ACCESS_RESEARCH.md`, `SECURITY_THREAT_MODEL.md`, `KNOWN_ISSUES.md`, this file.

Findings that matter:
- Create failed because the workspace had only **single-file** shares; the phone offered the button
  anyway. Fixed.
- "Far away" failed because the phone stored one LAN address with no way to change it. Fixed (editable).
- Browsing is already **remote** (no mass download) — good. But management ops, search, upload and
  history are missing from the phone.

## Phase 1 — Reach (highest value)

Build: route set + preference, `Connection` state machine with six truthful states, network-change
reaction, backoff with jitter, onboarding that explains LAN vs anywhere in two sentences, diagnostics
panel.

Exit criteria (all on real devices):
1. Phone on mobile data → PC on home Wi-Fi via a mesh name: browse, open, edit, save, hash verified.
2. Wi-Fi → mobile data mid-edit: draft survives, one op, no duplicate file.
3. Phone shows the actual route (`LAN` / `Tailscale` / `relay`), not just "connected".
4. PC not running vs no route vs wrong certificate produce three different messages.

## Phase 2 — File-manager parity

Build: `rename`, `move`, `delete` (to trash), `restore_trash` as ledger ops; multi-select and bulk
delete/move on the phone; upload via `ACTION_OPEN_DOCUMENT`; download to a user-chosen folder;
filesystem-wide search (host index query, paginated).

Exit criteria:
1. Every operation the Windows Files view offers is available on the phone, with the same audit row.
2. Deleting on the phone moves to trash; restoring puts it back; nothing is unlinked.
3. A 10k-file folder loads in chunks and scrolls without jank (measured).
4. Search from the root finds a nested file by name in < 1 s on a 50k-file index.

## Phase 3 — Live

Build: `/v1/events` (SSE on LAN, WSS via relay); phone subscribes while foregrounded; list and open
document update on host change; save state driven by committed revision.

Exit criteria: edit on the PC, see the change on the phone in ≤ 2 s without a refresh; no event leaks
paths for roots the device cannot see.

## Phase 4 — History and recovery on the phone

Build: versions list, revision content, restore-through-ledger, conflict resolution with both sides and
a text diff.

Exit criteria: restore an older revision from the phone; bytes on disk match the snapshot hash.

## Phase 5 — Format-aware editing

Build: capability registry shared by both apps; `ContentProvider` handoff with write-back for
office/binary formats; preview for images/PDF; clear "unsupported" state.

Exit criteria: edit a `.docx` in a real Android office app, return, and the PC receives a new revision
with a matching hash; a `.psd` is honestly labelled preview-only.

## Phase 6 — Backup that can restore

Build: encrypted snapshots at rest (DPAPI-sealed key, AES-GCM, integrity tag); byte-based retention;
export bundle with manifest and per-object sha256; restore drill.

Exit criteria: delete the workspace, restore from the bundle on a clean machine, every file matches its
hash. Until this passes, no backup UI ships.

## Phase 7 — Relay (universal reach)

Build: outbound WSS from the host, ticket-authenticated phone connection, content-blind forwarding,
presence, quotas; kill switch in settings.

Exit criteria: two uncontrolled networks, no port forwarding, bytes verified end-to-end; relay logs
contain no names or contents; direct connection preferred when available.

## Phase 8 — Experience and identity

Build: the IA from `EXPERIENCE_AUDIT.md`; one vocabulary; distinctive brand pushed through both apps;
motion on the moments that matter (save committed, reconnect, conflict); accessibility at 200 % font
and with a screen reader; reduced-motion support.

Exit criteria: a new user pairs, finds a file and saves an edit in under two minutes without help;
200 % font causes no clipping in the primary flows; TalkBack can operate the core journey.

## Phase 9 — Hardening and release

Build: per-device rate limits, pagination everywhere, resumable transfers, audit view, diagnostics
export, signed MSI, upgrade test, independent security and product review.

Exit criteria: fresh install → upgrade preserves data and pairing; signed installer; the review's
critical list is empty; known-issues list contains no S1.

## Dependency graph

```
Phase 1 (reach) ─┬─> Phase 2 (ops) ─> Phase 3 (live) ─> Phase 4 (history)
                 ├─> Phase 5 (formats) ────────────────┘
                 └─> Phase 7 (relay, after 3's event transport design)
Phase 6 (backup) independent, gated on encryption work
Phase 8 after 2 and 4 (needs the real surfaces)
Phase 9 last
```

## What is explicitly not on this roadmap

- A universal native editor.
- Real-time collaborative editing.
- Working while the PC is asleep (Wake-on-LAN is a LAN-only convenience at best).
- Cloud storage of documents.

## Risk register

| Risk | Likelihood | Impact | Mitigation |
| --- | --- | --- | --- |
| Mesh VPN is too much to ask of users | high | reach stays niche | Phase 7 relay |
| Relay cost | medium | operating loss | quotas, direct-first, configurable off |
| Format handoff breaks on OEM Android | medium | "edit anything" feels fake | test on 3 devices before claiming |
| Snapshot encryption adds a failure mode | medium | unreadable backups | detect and report, never silently drop |
| Scope creep into a cloud product | medium | trust destroyed | the five-state model and "no document at the relay" rule |
