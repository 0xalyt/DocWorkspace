# Experience audit — where the product feels weak, and why

Audited on the real packaged Windows app and the Redmi 9C (debug APK), 2026-12-08.
Severity: **S1** data risk or blocked task · **S2** task possible but confusing · **S3** polish.

## The core journey, step by step

| Step | What happens today | Verdict | Severity |
| --- | --- | --- | --- |
| Open app | Home shows host name and `connected`, then a summary | Clear, but "connected" is a cached health result, not a live channel | S2 |
| Select PC | Only one host can exist; pairing replaces it | Fine for v1, invisible how to add a second | S3 |
| Connect | Automatic on launch; no notion of *how* it is connected (LAN / remote / relay) | The user cannot tell why it fails when away | **S1** (with the reach gap) |
| Browse | Live remote listing per folder, breadcrumb, type chips | Good; no filesystem search, no sort control, no multi-select | S2 |
| Open | Tap opens editor for text, or hands a local copy to a system viewer otherwise | Viewer handoff is read-only and looks like "editing" until save fails | S2 |
| Edit | Strong Compose editor, markdown preview, tool sheet | Best part of the product | — |
| Save | Ctrl/Cmd-equivalent action, hash-verified on host, conflict preserved | Honest and correct | — |
| Verify sync | Home card + pending/in-flight/review counts | Counts are trustworthy; there is no per-file history on the phone | S2 |
| Continue offline | Outbox persists, drafts survive process death | Solid | — |

## Findings, ordered by cost to the user

### 1. The product cannot reach the PC when the user is away (S1)
The phone stored exactly one address. When the PC was on the phone's hotspot, everything worked; away
from it, nothing did, and nothing on screen explained that. Reach is the product's headline feature and
it did not exist. **Mitigated 2026-12-08** by an editable address (mesh VPN now usable); relay and
automatic route selection still absent.

### 2. "Create" was offered where it could never work (S1, fixed)
The workspace contained two single-file shares. The PC answered `NOT_A_FOLDER`; the phone had already
opened a create sheet, accepted a name, queued an operation, and finally showed a failure under a row
called "Being created". A structural fact became an error the user could not act on.
**Fixed:** file shares disable Create and explain what to do instead.

### 3. Browsing is remote, but the UI never says so (S2)
Every folder is a round trip. On a slow or unreachable network the list arrives late or fails, and
there is no distinction between "this folder is empty" and "we could not ask". Empty and error states
must be different, and cached listings should render instantly with a "showing saved copy" marker.

### 4. "Search" is a filter, not a search (S2)
Typing filters only the rows already loaded in the current folder. A user looking for a file on their
PC will type its name at the root and find nothing. Either implement host-side search (an index exists
and can answer it) or label the control "Filter this folder".

### 5. The phone cannot rename, move or delete (S1 for the stated goal)
The host has all three as Windows commands; the protocol exposes none of them. On the phone these are
missing entirely, so "file manager" is currently "file viewer". This is the largest functional gap
after reach.

### 6. Version history is invisible from the phone (S2)
The host keeps 20 revisions per file with verified restore, and the phone cannot show a single one.
Safety exists but cannot be seen, so it cannot be trusted.

### 7. The Windows app explains almost nothing about the phone (S2)
Six views (Overview, Files, Activity, Devices, Settings, Editor). Devices lists paired phones and
revocation, but there is no "what can this phone do", no audit of what it did, and no way to see a
failed operation from the PC side.

### 8. First-run onboarding asks for attention before value (S2)
Pairing works, but the first screen after pairing should be the user's actual folders. Today the
workspace can be empty (or, as in this account, contain only two individual files), and the app does
not tell the user that sharing a **folder** is the difference between a viewer and a workspace.

### 9. Terminology drifts between the two apps (S3)
"Share", "root", "workspace", "resource", "cache", "offline", "kept" all appear. Pick three words:
**workspace** (an authorized folder), **cached**, **kept offline**. Use them everywhere.

### 10. Visual language is coherent but anonymous (S3)
The design system is real (tokens, typography, calm palette) yet reads as a competent template: the
same rounded card everywhere, minimal hierarchy between "primary action" and "metadata", and no
signature element a user would recognise. See `docs/design/BRAND.md` for the identity work already
documented; it has not been pushed into the product.

### 11. Motion is decorative where it should be informative (S3)
Transitions exist; the moments that matter (connection change, save committed, conflict raised) are
not the ones animated. A save should visibly settle. A reconnect should visibly re-establish.

### 12. Accessibility is untested at scale (S2)
Compose text scales, but dense single-line rows with fixed heights were never rendered at 200 %.
`contentDescription` exists on 4 of 18 UI files; icon-only controls elsewhere are unlabelled by
construction. This is a render-time question with no render-time evidence.

## What already feels right (do not break it)

- The save path: typed → dirty → committed → verified on disk. It is the most trustworthy interaction.
- The conflict model: both sides preserved, explicit choices, nothing overwritten.
- Offline honesty: "Saved on this phone" is not dressed up as "Saved on PC".
- The editor's restraint: no embellishment, real tools, real preview.

## The gap in one line

DocWorkspace today is a **trustworthy document conveyor between two devices on one network**. It is
not yet a **remote workspace**: it cannot go anywhere else, cannot manage files, and cannot show the
safety net it has.
