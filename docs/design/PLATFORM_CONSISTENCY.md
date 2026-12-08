# Windows and Android: one product, two platforms

The rule: **share identity, language and state; differ in layout and input.** Android must not be a
shrunken desktop app, and Windows must not be a blown-up phone app. When they diverge, the difference is
deliberate and written here.

## 1. What is identical

| Element | Shared rule |
| --- | --- |
| Colour tokens | same names and values (`paper`, `ink`, `rule`, `oxide`, `ok`, `warn`, `danger`) |
| Type roles | Page title, Section, Row primary, Body, Meta, Machine — same sizes within 1 px |
| Vocabulary | **Workspace** (an authorized folder), **Cached**, **Kept offline**, **Unsent**, **Needs you**, **Revision**, **Route** |
| State names | `On PC`, `Cached`, `Kept offline`, `Saved on this phone`, `Needs you`, `Creating on the PC…` |
| File-state semantics | five states only, never a sixth invented per platform |
| Error structure | what happened / what is safe / one action |
| Sync line format | `Saved on PC · rev 8 · 09:14` |
| Route line format | `LAN · 41 ms`, `RELAY · 128 ms`, `OFFLINE · retrying in 8 s` |
| Destructive wording | "Move to trash", never "Delete permanently" (that action does not exist yet) |

## 2. What deliberately differs

| Concern | Windows | Android | Why |
| --- | --- | --- | --- |
| Navigation | 224 px left rail, 5 destinations | bottom bar, 4 destinations + overflow | platform convention; rail fits a mouse-driven window |
| Density | 40 px rows, 15 px text | 64 px two-line rows | touch targets and thumb reading distance |
| Primary action | toolbar text button + `Ctrl+N` | header `+` and a sheet | discoverability differs |
| Selection | click, ctrl, shift; contextual toolbar | long-press, haptic, contextual bottom bar | input model |
| File rows | name + size + date + revision columns | name + one meta line + state | width |
| Details | right-side pane | bottom sheet / full screen | width |
| Settings | index + single pane | grouped scroll, sections collapsible | depth vs scroll |
| Keyboard | shortcuts surfaced in `Ctrl-K` palette | none (hardware keyboard: same palette if present) | input |
| Empty states | one line + action, left aligned | same copy, centred in the content area | visual balance |
| Motion | 110/170/300 ms | 120/180/300 ms | perceived speed differs on 60 Hz phones |

## 3. State parity table

Every file state must look and read the same on both platforms, even if the layout differs.

| State | Windows label | Android label | Colour |
| --- | --- | --- | --- |
| Remote only | `On PC · rev 4` | `On PC · rev 4` | muted |
| Cached | `Cached` (meta) | `Cached · 12 KB` | muted |
| Kept offline | `Kept offline` | `Kept offline` | ink |
| Unsent edit | `Unsent · 1` | `Saved on this phone` | oxide |
| Conflict | `Needs you` | `Needs you` | oxide |
| Being created | `Creating on the PC…` | `Creating on the PC…` | muted |
| Revoked device | full-width notice | full-width notice | danger |

## 4. The Windows side of the relationship

Windows is the host and must answer three questions without the phone:

1. **What am I sharing?** A list with **full paths**, each expandable, with access mode and pause state.
   Truncated paths are a defect: the user must be able to verify what is exposed.
2. **Who can reach me, and how?** Devices with last-seen, route in use, and a revoke action; plus the
   listen address and a copy button.
3. **What happened?** An activity ledger shared with the phone: time, device, operation, target, result.
   The phone shows a filtered view of the same rows, not a separate history.

Windows must also never require the phone to be paired to be useful: local browsing/editing is primary.

## 5. The Android side

Android must answer three questions without the PC:

1. **Where is my work?** Unsent edits, conflicts, and offline copies in one place, each with a next action.
2. **Am I connected, and how?** The route line with latency and the last successful sync time.
3. **What did I change?** A local activity view of this device's operations, with their current state.

## 6. Shared component contracts

| Concept | Contract |
| --- | --- |
| File row | `name`, `state`, `size`, `rev`, `modified`, `originDevice`; both platforms render all six, hiding none silently |
| Sync line | exactly three states (`Saving…`, `Saved on PC · rev N · HH:MM`, `Needs you`) |
| Notice | kind (`info`, `warn`, `danger`), one sentence, one action, optional dismiss |
| Empty state | one line of copy, one action, no illustration |
| Confirmation | title, one-sentence consequence, destructive verb on the button |

## 7. Review checklist before shipping either platform

1. A screenshot of the same folder on both platforms uses the same words for the same states.
2. Every action available on the phone has a visible path on Windows (even if the reverse is not true:
   Windows has local-only actions like "open in Explorer").
3. No screen explains the system in a paragraph where a control could show it.
4. The route line is present on both, with the same vocabulary.
5. Errors are actionable on both; no "Something went wrong" anywhere.
6. Reduced motion, 200 % text and screen readers are checked on both, not just one.
