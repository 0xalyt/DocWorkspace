# DocWorkspace — design audit, 8 December 2026

Reviewed from real captures of the packaged Windows app (1320×860) and the Redmi 9C:
`out/packaged/seeded/{overview,browse,settings}.png`,
`docs/design/captures/android-home.png`, plus the Files, Settings, Create-sheet and pairing
screens captured on the device earlier in this session.

This is a critique of the **interface**, not of the engineering. Where an engineering fact drives a
visual problem, it is named.

## The verdict in one line

The app looks like a **competent admin dashboard**, not like a workspace you would trust with your
work. It is not ugly; it is anonymous. Nothing on screen tells you what DocWorkspace believes.

## Why it reads as generic — the specific causes

1. **Everything is a card.** Overview: three stacked cards. Files: one giant card containing the
   breadcrumb, filter chips, table header, rows and the footnote. Settings: six cards. Rounded white
   surfaces on a pale blue-grey canvas is the default shape of a generated dashboard.
2. **One radius, one border, one shadow, everywhere.** 10–12 px corners, `#e5e9f0` hairlines, a very soft
   shadow. No element earns emphasis through surface treatment; emphasis is done with a navy button.
3. **Type has no voice.** One system sans at five sizes. The difference between "GARV" (32 px) and
   "Recently changed" (17 px) and a table row (13 px) is size only — no weight, width, or family
   contrast. Nothing is set with tracking, nothing is mono, nothing is allowed to be small and quiet.
4. **Density is arbitrary.** The file table has 60 px rows with 13 px text, yet the page leaves 40 % of
   the right side empty. Settings has 16 px labels inside 24 px card padding. The screen is airy *and*
   cramped at the same time: airy in padding, cramped in information.
5. **Icon tiles.** Every file and folder sits in a pale rounded square with a 16 px glyph inside. That
   is a placeholder convention, not an identity — it makes a folder look like an app tile.
6. **Explanation copy everywhere.** "Phones you approve open these documents over your local network."
   "Newest first. Sizes and times come from this PC." "This PC holds the originals and serves them
   directly…" Three paragraphs on Overview explain the system instead of showing it. Copy is doing the
   work the design should do.
7. **Status is a coloured dot plus a word,** repeated in five places (Ready, Sharing over Wi-Fi,
   Connected, Key sealed, View and edit). Each uses a different treatment for the same idea.
8. **The left rail is 232 px of mostly nothing.** Five items at the top, one floating status pill at the
   bottom, ~700 px of void between them.
9. **Android is a miniature dashboard.** Home: a green success card, three equal stat cards with giant
   numerals, a card list, a closing safety paragraph. It is the same card grid as a SaaS analytics
   screen, applied to a file tool.
10. **Brand exists only in the logo.** The mark is genuinely good (two sheets, one amber fold), and the
    amber appears nowhere else. The interface could be any file utility.

## Screen-by-screen

### Windows · Overview
Hierarchy: three competing headers (workspace name, "Finish setting up", "Recently changed") at similar
weight. The checklist is the loudest thing on screen for a returning user who has already finished it.
The recent table has a wide dead column between name and size. Bottom-left status pill overlaps content
semantically ("Sharing over Wi-Fi" is a nav-level fact, not a floating chip). **Verdict: needs a
decision about what the page is for.** For a returning user it should be "what changed / what needs me",
not onboarding.

### Windows · Files
The strongest screen, undermined by containerisation: breadcrumb, chips, table and footnote are all
inside one rounded card, so the table's grid lines compete with the card's corners. Row height 60 for a
13 px label; no hover, no selection state visible in the capture. Search is a floating pill on the right
with a `Ctrl F` hint inside it. The footer hint ("Last index: 3 files · Ctrl-click selects several…") is
keyboard documentation in body text — it belongs in a shortcut sheet, not under the table.

### Windows · Settings
Twelve sections stacked in one column with equal weight; "Approved content" (the thing that matters)
sits above "Appearance" (cosmetic) with no visual priority difference. Paths are truncated mid-word
(`…\packaged\work…`), which is a data-safety problem: the user cannot confirm which folder they shared.
Storage bar and security checklist are cards of different densities in the same row. **Verdict: settings
needs an index, not a scroll.**

### Android · Home
Green success card + three stat cards + list + paragraph. The three counters ("ready offline", "in
flight", "to review") are useful but read as dashboard KPIs. "Saved on this phone" badges are the most
honest element in the product — keep that idea, change its form.

### Android · Files (single-file share)
The breadcrumb is a folder-run (`workspace / notes`), the "+" sits in the header with no label, and the
pending-create row ("Being created") duplicates a file row with different affordances. The warning row I
added (single-file share) is correctly placed but visually identical to body text.

## Severity

| # | Finding | Severity |
| --- | --- | --- |
| 1 | Card-everything: no hierarchy, no identity | **P1** |
| 2 | Density is inconsistent (airy padding, cramped data) | **P1** |
| 3 | Onboarding copy explains instead of the UI showing | P2 |
| 4 | File icons in pale tiles read as app tiles, not filesystem | P2 |
| 5 | Five different status treatments for one concept | P2 |
| 6 | Settings lacks an index; long scroll of equal-weight sections | P2 |
| 7 | Truncated share paths prevent verifying what is shared | **P1** (correctness of trust) |
| 8 | Android is a dashboard, not a file tool | **P1** |
| 9 | Body-text shortcut hints | P3 |
| 10 | Brand colour used only in the logo | P2 |

## What must survive any direction

- The **honesty of state**: "Saved on this phone", "Needs you", "On PC" are the product's spine.
- The **editor's restraint**: no chrome around the text, real tools behind one affordance.
- The **rail's clarity**: five destinations, obvious current location.
- The **mark**: two sheets, one fold, one warm accent.

## What the redesign must prove

1. At 1440 px, a file table reads as a table, not as cards.
2. On a 390 px phone, a list of files reads as a filesystem, not as a feed.
3. One accent colour is enough to communicate every state in the product.
4. Three type sizes can hold a screen; a fourth is a mistake.
5. A user can say what the app is for after five seconds, without reading a paragraph.
