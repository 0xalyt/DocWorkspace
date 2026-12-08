# DocWorkspace — Product Vision

Status: **authoritative for this pass.** Earlier `docs/product/PRODUCT_VISION.md` and
`docs/product/MASTER_TRANSFORMATION_PLAN.md` remain as history; where they disagree with this file,
this file wins.

## The product in one sentence

DocWorkspace turns a Windows PC into a workspace you can operate from your phone — the real files, in
their real folders, from anywhere — with Windows always the authority and nothing ever lost.

## What "remote workspace" means here

Not a sync app that copies a folder. Not a cloud drive. Not a file transfer tool. A **remote interface
to a real filesystem**, where:

- the phone browses the PC's authorized folders live, reading metadata without pulling contents;
- contents move only when they are opened, cached or kept offline;
- every create, rename, move and delete lands on the actual Windows disk;
- the phone never claims a change the PC has not committed;
- a lost connection is a pause, not a corruption.

Windows is the source of truth. The phone is a client with a durable queue, not a second authority.

## The five states a file can be in, and why they must look different

| State | Meaning | Must be obvious in the UI |
| --- | --- | --- |
| **Remote** | Exists on the PC, not on this phone | "On PC" — browsing is free, opening transfers |
| **Cached** | A verified copy exists locally, evictable | "Cached" + size, never confused with "safe offline" |
| **Kept offline** | A copy the user protected from eviction | "Ready offline" — survives airplane mode |
| **Draft** | Local edits the PC has not accepted | "Saved on this phone" with the count of unsent changes |
| **Conflicted** | Two versions exist, neither discarded | "Needs you" with both sides recoverable |

The current app distinguishes four of these; conflict and draft states are real but the visual language
is not yet consistent across Home, Files and Offline.

## Goals

1. **Reach.** The same pairing works on the LAN, on the phone's hotspot, on another Wi-Fi, on mobile
   data, in another city — without re-pairing and without exposing a port to the internet by default.
2. **Completeness.** Everything the Windows Files view can do, the phone can do, on the same files,
   with the same audit trail.
3. **Truth.** Every state on screen is derived from a committed fact on the host or an explicit local
   fact on the phone. No optimistic "saved" that the PC never accepted.
4. **Recoverability.** Any single mistake, crash, or interrupted transfer has a path back. A delete is
   recoverable. A conflict keeps both sides. A save is verified by hash.
5. **Calm.** The interface explains the system only as much as the user needs, and never lies to
   simplify.

## Non-goals (deliberate, not oversights)

- **A universal native editor.** Android cannot natively edit `.docx`, `.psd`, `.xlsx` or `.zip`.
  DocWorkspace will be format-aware: native text editing, previews for images/PDF, handoff to the
  right Android app with write-back, and — later — controlled remote control of a Windows application.
  Anything else is honestly labelled unsupported.
- **A cloud copy of your files.** Documents stay on the PC. A relay may carry encrypted frames; it
  never stores documents.
- **Working with the PC asleep.** A sleeping PC cannot answer. Wake-on-LAN is investigated in
  `REMOTE_ACCESS_RESEARCH.md` and is not a promise: it requires the NIC, the router and the network to
  cooperate, and it is impossible over mobile data without a device on that LAN.
- **Collaborative real-time editing.** Watching a file change and editing one document are different
  problems. Concurrency is handled by revision checks and preserved conflicts, not by OT/CRDT.

## Principles that decide arguments

1. **The host is the only authority.** The phone proposes operations; the host decides.
2. **Bytes are the evidence.** Identity is blake3 over content, not a timestamp or a size.
3. **Never silently destroy.** Conflicts preserve both sides; deletes are recoverable; cleanup never
   touches user files.
4. **A screen may not promise what the protocol refuses.** (This rule caught the create-in-a-file-share
   bug: the PC said `NOT_A_FOLDER` and the phone had offered the button anyway.)
5. **Route is not identity.** Pairing trusts a host id and a pinned certificate; the address is only a
   path to it, which is what makes reaching it from anywhere possible at all.
6. **Preserve what works.** The op ledger, hash verification, revision snapshots and atomic writes are
   the strongest parts of the product and the hardest to rebuild. New work wraps them.

## Success measures

| Measure | Target | How it is measured |
| --- | --- | --- |
| Reach | Phone on mobile data edits a PC file on home Wi-Fi, hash verified | Real devices, two networks |
| Parity | Every Windows Files operation available on the phone | Operation matrix in `CAPABILITY_MATRIX.md` |
| Truth | Zero saves reported without a committed host revision | Failure-injection tests + audit of UI states |
| Recovery | Any interrupted op resolves to committed/rejected, never ambiguous | Existing crash-boundary suite, extended |
| First value | Pair → see files → open → save in under 2 minutes | Timed fresh install on a real device |
| Calm | A new user can explain the difference between cached and kept offline | Usability check with 5 people |

## Honest platform limits, stated in the product

- PC must be powered on, running the host, and reachable. Sleep and network loss are normal, not bugs.
- Remote reach needs something that maps the internet to the PC: a private mesh (Tailscale), a
  forwarded port the user controls, or a relay. The product must say which one is in use.
- Android background work is subject to OEM battery policy; sync is scheduled work plus foreground
  work, never a permanently running service the OS will kill without notice.
- Windows file locks, reserved names, long paths and junctions are real; the phone must surface them
  as specific, actionable errors.

## The bar

A commercial remote-workspace product: someone can install it on their PC, pair their phone, and trust
it with the only copy of their work — because it tells the truth about where every byte is.
