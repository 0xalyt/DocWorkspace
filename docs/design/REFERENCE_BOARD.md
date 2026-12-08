# Visual reference board — what to learn, what not to copy

Seven products, each studied for one decision worth stealing and one thing that would be wrong for
DocWorkspace. No screenshots are reproduced; the point is the reasoning, not the pixels.

## 1. Apple Finder (macOS)

**The decision worth learning:** the *column view* and the *status bar*. Finder never explains what a
folder is; it shows the hierarchy spatially and puts the count of items and free space in a single
quiet line at the bottom. Navigation is spatial memory, not breadcrumb reading.

**Adopt:** a persistent location memory; one-line status with counts; list view where the *name* is the
only loud column and size/date are quiet and right-aligned.

**Do not copy:** the toolbar's icon soup, or the 2010-era source list with coloured icons. It is
functional, not beautiful, and it would make DocWorkspace look older than it is.

## 2. Google Files (Android)

**The decision worth learning:** *one job per screen*. The list is the product; actions live in a
contextual bar that appears on selection. Nothing is nested inside cards.

**Adopt:** selection-first interaction on the phone; a contextual action bar that replaces the bottom
bar while items are selected.

**Do not copy:** category colour-coding and the "clean" upsell energy. It makes files feel like clutter
management, and DocWorkspace is about *your* workspace, not junk.

## 3. Craft (documents)

**The decision worth learning:** *documents as objects with weight*. A document card has a real preview,
a real title, and almost no chrome. Typography carries the brand; the interface gets out of the way.

**Adopt:** the idea that a file can be represented by its *content* rather than by a generic icon tile —
where a preview exists — and generous type in empty states.

**Do not copy:** the floating-card canvas metaphor. It works for a notes app with ten documents; it
collapses for a 20,000-file workspace.

## 4. Things 3

**The decision worth learning:** *typography as structure*. One serif-free face, a strict scale, and
whitespace used to group — not borders. A list row is a line of text with a checkbox, and it feels
precise because every measurement is related to the type.

**Adopt:** whitespace and rules instead of containers; a strict 4 px-based vertical rhythm; a single
accent used for exactly one thing (today, focus).

**Do not copy:** the playful check-circle animation language. DocWorkspace's motion must communicate
committing a change to a *computer*, not completing a to-do.

## 5. Linear

**The decision worth learning:** *density with air*. 32 px rows, 12–13 px text, hairline separators,
one accent, and a keyboard-first command surface. It proves a dense professional tool can feel calm.

**Adopt:** row density, keyboard shortcuts surfaced in a palette rather than in body copy, the
"status is a small glyph + text" pattern, the discipline of one accent.

**Do not copy:** the dark violet gradient hero and the glow. That aesthetic is Linear's, and copying it
is exactly how a product starts looking AI-generated.

## 6. Raycast

**The decision worth learning:** *the command bar as the primary navigation*. One field, ranked results,
actions on the right. It makes a complex tool feel like one keystroke away.

**Adopt:** a global command surface (Ctrl/Cmd-K) that can jump to a folder, open a recent file, run a
sync, or change a setting. This is the single biggest lever for "feels fast" on both platforms.

**Do not copy:** the extended-dark chrome and neon iconography; it reads as a developer toy.

## 7. Dropbox (web)

**The decision worth learning:** *file rows with real metadata and in-place previews*, and a details
pane that slides rather than navigating away.

**Adopt:** the details pane for a selected file (metadata, versions, sharing, actions), and previews in
the browser when a file type supports them.

**Do not copy:** the marketing-blue personality and the oversized upload dropzone. DocWorkspace is not
a cloud service and should never look like one.

## Cross-cutting principles distilled

1. **The data is the design.** A filesystem is a table of names, dates and sizes. Style the table, not
   the container around it.
2. **One accent, one meaning.** Pick a colour for "live / needs attention" and never use it for
   decoration. Everything else is ink, paper, and one muted tone.
3. **Rules, not boxes.** A hairline separator costs 1 px; a card costs 24 px of padding and a corner
   radius that flattens hierarchy.
4. **Type carries identity.** A distinctive display face for titles, a workhorse for data, a mono for
   paths and revisions. The brand lives in these three choices, not in a gradient.
5. **Density is respect.** A file manager that shows 8 rows where 20 fit is wasting the user's screen.
6. **Status is textual and small.** "On PC · rev 4" beats a coloured dot. Colour is reserved for
   *change* and *danger*.
7. **Navigation is memory.** Keep the rail stable, remember the last folder, and never make the user
   re-orient after opening a file.
8. **Motion explains causality.** A save moves the content from phone to PC: animate *that*, in 160–220 ms,
   and animate nothing else.
9. **Empty states teach once.** One sentence, one action, no illustration of a cartoon folder.
10. **Platform conventions are not a compromise.** Windows gets information density and keyboard; Android
    gets touch targets, sheets and a bottom bar. They should share type, colour and vocabulary — not
    layout.
