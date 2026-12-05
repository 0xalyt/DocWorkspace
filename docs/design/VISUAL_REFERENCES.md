# DocWorkspace — Visual Reference Study

**Date:** 5 December 2026
**Status:** analysis only. Nothing in this document has been implemented; §6 is a proposed order of work.
**References:** Apple Files, Dropbox (desktop), Craft, Things 3, Raycast, Linear.

---

## 0. Method

The point of studying a reference is to find the *mechanism* behind the impression, then ask whether that mechanism solves a problem this product has. Copying the surface — a rounded sidebar, a floating toolbar, a palette — produces a product that looks like Linear and works like neither.

For each reference: what it is actually doing, the one idea worth taking, where that idea lands in DocWorkspace **with exact values**, and what must not be taken.

The user of this product is one person with two devices and a set of documents. None of these six products is built for that: five are team or consumer-scale tools. Collaboration chrome (avatars, presence, comments, sharing menus) is the part that must be *excluded*, not the part that should be borrowed.

---

## 1. Apple Files — locations are the hierarchy

**What it is doing.** The screen is a list of places (iCloud Drive, On My iPhone, each app's folder) and, inside one, a flat list. A segmented control switches Browse/Recents. Sort and view controls sit in one bar. Search is reachable at every level. There is almost no chrome: no cards, no dashboard, no statistics.

**The idea worth taking.** *A folder is a place, not a filter.* The user's mental model is "where is the file", not "what is the state of my index".

**Where it lands here.** DocWorkspace already has this on Windows: `Browse.tsx` is a location list with breadcrumbs and a details pane, and Overview is deliberately a page rather than a dashboard. The gap is *on the phone*: the Android Files screen must present the PC's shares as named locations first, then contents — not as a sync status with a file list underneath.

**What not to take.** Files' Recents is time-ordered across locations; that is right for a phone and wrong for the desktop, where a recent list that ignores the folder is disorienting. Keep Recents as a separate, explicit view.

---

## 2. Dropbox — the sidebar carries the model

**What it is doing.** A persistent left rail names every top-level object (All files, Recents, Favourites, Shared, File requests, Trash). The rest of the window is one content region with a breadcrumb. Row actions appear on hover; the row itself is quiet. Storage is stated once, in plain figures.

**The idea worth taking.** *The rail is the table of contents for the product.* It makes the app's scope legible in one glance — five nouns, no verbs.

**Where it lands here.** DocWorkspace uses top tabs (Overview, Files, Devices, Activity, Settings). Five tabs is at the edge of what a tab bar carries well, and "Files" hides the fact that there may be three separate shares. Proposal (P3): a left rail at ≥1280 px that lists **places** — Overview, then each share by name, then Recently changed, Conflicts, then a footer group for Devices/Activity/Settings. Below 1280 px the rail collapses back to the existing tabs, so the change costs nothing on a laptop.

**What not to take.** Hover-revealed row actions. They are invisible to keyboard users and impossible on touch, and this product has a phone client. Actions belong in a context menu **and** a visible affordance (the existing `⋯` button), with hover only as an enhancement.

---

## 3. Craft — the document is the interface

**What it is doing.** Typography does the work: a large, tightly-tracked title, generous line height, a measure that never exceeds ~70 characters, and a toolbar that does almost nothing until you need it. Colour is nearly absent; the page reads like paper because the contrast is between text and margin, not between panels.

**The idea worth taking.** *Whitespace is the hierarchy.* The editor should feel like a page with a thin frame around it, not a form with fields.

**Where it lands here.** The Windows editor already uses a prose measure and a muted toolbar, but it keeps *line and word counts permanently visible in the toolbar* next to the extension badge — three pieces of chrome above the first line of text. Proposal (P5):

- editor column `max-width: 68ch`, inline padding `--space-6` (24 px);
- body `16px / 1.65`, `--text`, `text-wrap: pretty`;
- document title `22px / 1.25`, `-0.01em` tracking, `--font-display`;
- the toolbar keeps only the document name and the save state; **line/word count moves to a footer line** with the revision, where it is available and out of the reading path;
- the toolbar's border disappears until `:focus-within` or hover.

**What not to take.** Craft's block model and its infinite canvas. Both imply a document format this product does not own — the file on disk is plain text, and pretending otherwise is the one thing the editor must never do.

---

## 4. Things 3 — calm, and the same calm on both devices

**What it is doing.** One accent colour, used sparingly. Sections with quiet headers. A single floating action button whose placement is identical everywhere. Cross-device consistency is not "the same features" but the *same words and the same rhythm*: a task is a task, its metadata sits in the same order, and the animation of completing one is identical on both platforms.

**The idea worth taking.** *One vocabulary, two implementations.* Consistency is textual before it is visual.

**Where it lands here.** This is a real gap, not a taste question. Windows says **"Saved on PC"**; Android says **"Saved to Windows"**, **"Saved on this phone"**, **"Waiting for Windows"**. Each is defensible alone; together they are three names for one state machine, and the user is the one translating. Proposal (P7): fix the vocabulary in `CROSS_DEVICE_CONTINUITY.md` §3 and make both apps use it verbatim:

| State | Both platforms |
|---|---|
| edited, not written | Unsaved changes |
| durable on the phone only | Saved on this phone |
| queued for the PC | Waiting for this PC |
| PC wrote it, phone confirming | Saved on this PC · confirming |
| in step | Saved on this PC |
| unchanged | No unsaved changes |

Android currently prefers "Windows"; the product name for the peer should be **"this PC"** in labels (the device's own name, e.g. "STUDIO-PC", belongs in Settings, not in every sentence).

**What not to take.** Things' near-monochrome restraint. This product has a legitimate semantic colour system (amber = attention, ink = primary action) and removing it would cost information, not noise.

---

## 5. Raycast — the keyboard is a first-class surface

**What it is doing.** One keystroke opens a palette that unifies navigation, search and commands. Results are rows of identical anatomy (icon, title, subtitle, trailing shortcut hint). Feedback is compact and immediate — a HUD, not a dialog. The palette is not the whole app, but every action in the app is reachable from it.

**The idea worth taking.** *Discoverability through a single entry point.* The app currently teaches shortcuts in footnotes ("Ctrl-click selects several · F2 renames · Del deletes · Ctrl+R refreshes"), which is a manual, not an interface.

**Where it lands here.** There is no palette. Proposal (P2): `Ctrl+K` opens one command surface containing:

- **Go to** — Overview, each share, Devices, Activity, Settings;
- **Find** — the same query as the Files search, across the current share, with results as rows;
- **Do** — the actions already bound to keys: rename, delete, reveal in folder, copy path, save document, open history;
- **Recent** — the last five documents opened, first.

Row anatomy matches the file list exactly (16 px icon plate, 13.5 px title, 11.5 px `--text-3` subtitle, trailing `kbd` hint in `--text-3`). Empty query shows Go to + Recent; typing filters both rows and commands in one ranked list. No fuzzy-match library: prefix and word-boundary matching is enough for five nouns and ten verbs, and a naive scorer is testable.

**What not to take.** The palette as the *only* surface. Raycast can afford it because it is a launcher; a document app must remain fully usable with a mouse and on a phone.

---

## 6. Linear — density without noise

**What it is doing.** A narrow rail, a list that shows a lot without feeling crowded, and status as small colour chips whose palette is muted enough to be scanned rather than read. Hierarchy comes from weight and spacing, never from boxes. The command menu is the same idea as Raycast, executed more quietly.

**The idea worth taking.** *One list anatomy, reused everywhere.* Every list in the app — files, devices, activity, conflicts, versions — should be the same row: leading glyph, title, one line of metadata, trailing state.

**Where it lands here.** Largely done on Windows (`wl-list` rows on Overview, `.list-item` elsewhere), but three lists still invent their own anatomy: version history rows, device rows, and Activity entries. Proposal (P4): converge them on the existing row contract rather than creating a new component. This is a CSS-and-markup consolidation, not a redesign.

**What not to take.** Linear's information density at small widths. At 640 px the product must drop metadata, not shrink it; the a11y probe already checks for overflow there.

---

## 7. The grammar all six share

1. **One content region.** Chrome is a rail or a bar; never two competing columns of navigation.
2. **A row is a sentence.** Glyph, name, one subordinate fact, one state. Never more.
3. **State is a word first, a colour second.** (This product already states it as a rule.)
4. **Nothing important lives only in a toast or on hover.**
5. **The same nouns on every platform.** Features may differ; vocabulary may not.
6. **Motion confirms, it does not entertain.** 110 ms interactions, compositor-only properties — already the implemented rule.

## 8. Where DocWorkspace already matches

| Reference idea | Evidence in the product |
|---|---|
| Locations, not a dashboard (Files) | `Home.tsx`: status line + attention list + document list, no nested cards |
| One content region (Dropbox/Linear) | `Browse.tsx` table + optional details pane, single scroll region |
| Whitespace as hierarchy (Craft) | `--space-*` scale; editor prose measure; no card at the top of a screen |
| State as a word (Things) | save-state chip, `SaveVisual` labels on Android |
| Compact feedback (Raycast) | inline banners instead of modal confetti; 110 ms press states |
| One row anatomy (Linear) | `wl-list` rows on Overview, `.list-item` elsewhere |

## 9. Where it diverges, ranked

| # | Divergence | Cost to the user | Proposal | Effort | Risk |
|---|---|---|---|---|---|
| P1 | Three names for the same save state across platforms | mistrust at the exact moment trust matters | unify vocabulary (§4) | S | low |
| P2 | No command surface; shortcuts taught by footnote | actions are undiscoverable past the fifth | `Ctrl+K` palette (§5) | M | medium — needs keyboard tests |
| P3 | Tabs hide the number of shares | "where is my other folder" | rail ≥1280 px listing shares (§2) | M | medium — layout change |
| P4 | Version/device/activity lists invent anatomy | slightly slower scanning | converge on the row contract (§6) | S | low |
| P5 | Editor toolbar holds stats above the text | reading starts lower than it should | editor typography + footer stats (§3) | S | low |
| P6 | Density does not step down at 640 px consistently | cramped rows on small windows | drop metadata below 720 px, never shrink type | S | low |

## 10. What this study does not decide

- **Dark or light default.** The tokens support both; the app follows the system. Not a design defect, a decision for the launch screen shot.
- **Whether the rail replaces tabs.** P3 proposes a breakpoint, not a replacement; committing to a rail everywhere would change the app's identity and needs a deliberate yes.
- **Phone parity of the palette.** A command palette on a touch device is a different interaction; nothing here should be copied to Android unchanged.

## 11. If only two things were done

**P1** (vocabulary) and **P5** (editor typography). Together they are a day's work, they touch the two moments users judge the product by — "is my work saved" and "can I read my document" — and neither needs a design decision from anyone.
