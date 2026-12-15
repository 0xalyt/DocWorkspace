# Keeping a whole share on the phone

The feature answers one question the daily screen could not: *what if I want all
of these files, not one at a time?* It is deliberately built out of parts the app
already trusts — the indexed inventory, pinned cache entries, the durable job
table and the same storage policy — rather than a second, parallel sync path.

## The loop

1. On the PC, the file is created or edited. The indexer records it, and the
   sidecar records the revision.
2. On the phone, either the person asks for the share (`Keep this share` in the
   Files header) or a `KEEP` job exists from before.
3. The phone asks the PC for a flat inventory: `GET /v1/files?root_id=&dir=`.
4. Every file it does not have at that revision is downloaded into a temporary
   sibling, verified against the PC's size and hash, then promoted into place and
   recorded as a pinned cache entry.
5. Every later sync pulls a bounded batch of new files for `KEEP` jobs.

## Why the inventory is one request

`/v1/tree` is a directory listing. Keeping a share means walking hundreds of
folders, and a per-folder crawl on a phone radio is what makes "sync all" feel
broken: hundreds of round trips before the first byte moves. `/v1/files` is the
same authorization, the same access check and the same path resolver, but it
returns the whole subtree in one body. It is capped at 5,000 entries and says so
with `truncated`, because an unbounded body is a memory problem on both ends.

## The two modes

| Mode    | What it does                                                        |
| ------- | ------------------------------------------------------------------- |
| `ONCE`  | Downloads what is missing now, then stops.                          |
| `KEEP`  | Everything `ONCE` does, plus a bounded batch of new PC files on every sync. |

`KEEP` is what makes "create on Windows, read on the phone" work without the
person hunting for refresh. A paused job stays paused: intent is the user's.

## Durability and safety rules

- Progress is a Room row, not memory. Large-file chunks update byte progress as
  they are confirmed. Killing the app parks a `RUNNING` pass as `PAUSED`;
  nothing is lost and the next pass resumes from what is verified.
- Bytes always go to `.<name>.part`, are verified, then promoted. A failed
  transfer never destroys the previous good copy.
- A file with a local draft or an active outbox op is never replaced by a
  download. Local work wins until it is delivered.
- Storage is checked **before every file** against the limit and free disk
  space, with the journal reserve on top. A full disk pauses the job and says
  what to free; it never half-writes.
- Three consecutive failures pause the pass: an unreachable PC should not cost
  a thousand timeouts.
- Files the PC no longer lists are marked `hostDeleted`, not deleted. The person
  keeps their copy and the screen stops claiming it is current.
- Files over 64 MiB use the same ranged resumable download path; storage quota
  or unreadability can still skip/pause work visibly.

## Pause, stop, forget

| Action  | Effect                                                                |
| ------- | --------------------------------------------------------------------- |
| Pause   | Stops the pass between files. Copied files stay available offline.     |
| Resume  | Continues from what is missing, not from the start.                    |
| Stop    | The share no longer takes part in sync. Existing files stay on disk.   |
| Forget  | Removes the setting only. Documents remain ordinary offline files.     |

## Where it appears

- The cloud action in the Files header opens the sheet for the current share
  (or the current folder inside it).
- A thin strip under the header shows the pass and its percentage, and opens the
  same sheet. It is absent unless a share is being kept, so the everyday screen
  is unchanged.
- Copied documents are pinned cache entries, so they also appear under Offline
  and open with no connection.
