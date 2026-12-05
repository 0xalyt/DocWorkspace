# Agent skills

Installed 2026-12-05 with the official CLI (`npx skills@latest add …`), project scope, into
`.agents/skills/` with a `skills-lock.json` at the repository root. Nothing was installed globally,
no existing configuration was changed, and no duplicate copies exist: re-running `add` for an
already-installed skill updates it in place.

## Installed

| Skill | Source repository | Location | Job in this project |
| --- | --- | --- | --- |
| `extract-taste` | `ibelick/skills` | `.agents/skills/extract-taste/` | Turn the six visual references into a measured, editable taste canvas (`taste/docworkspace-references/`). Ships `measure.mjs` and `canvas/`. |
| `improve-ui` | `ibelick/skills` | `.agents/skills/improve-ui/` | Audit an existing surface against its own contracts. **Read-only on product source**; writes only under `design-plans/`. |
| `be-superintelligent` | `DannyMac180/skills` | `.agents/skills/be-superintelligent/` | Challenge the plan: ÷30 triage, 4-layer anti-slop harness, `IMPOSSIBLE.md` log/re-run. |
| `be-delusional` | `DannyMac180/skills` | `.agents/skills/be-delusional/` | Escalate one axis by 10–100× with a hard invariant and a proof bar. |
| `be-ambitious` | `DannyMac180/skills` | `.agents/skills/be-ambitious/` | Deeper, not bigger: raw sources, named methods, external check. |
| `move-37` | `DannyMac180/skills` | `.agents/skills/move-37/` | Reframe a major decision across five structural axes; stops for a choice before code. |
| `fix-layout-shift` | `emilkowalski/skills` | `.agents/skills/fix-layout-shift/` | Find and fix layout shift under throttling at two widths, with before/after evidence. Ships `scripts/shifts.cjs` and `CATALOG.md`. |

All seven were read in full (`SKILL.md`, plus `improve-ui/references/plan-template.md`,
`fix-layout-shift/CATALOG.md`). None is referenced by `AGENTS.md`/`CLAUDE.md` — this repository has
neither.

## How they are invoked here

They are **not** interchangeable, and they conflict in one place that matters:

| Skill | Invoke when | Writes |
| --- | --- | --- |
| `extract-taste` | Deriving or re-deriving visual language from references | `taste/` only |
| `improve-ui` | Reviewing a surface, discovering design-system drift, preparing a handoff | `design-plans/` only — **never product source** |
| `fix-layout-shift` | Content moves when the user did not move it | Product source, with before/after measurement |
| `be-*`, `move-37` | Before committing to a plan, target or architecture | Documents only; each stops for approval |

**The conflict:** `improve-ui` forbids editing product source; `fix-layout-shift` requires it. They
run in sequence, never interleaved: audit and plan first (read-only), then shift fixes in a separate
pass that cites the audit. This document exists partly so that rule is not rediscovered later.

## Evidence produced with them

- `taste/docworkspace-references/index.html` — the measured canvas (palette, fonts, type scale,
  signature, element states, application piece).
- `design-plans/AUDIT.md`, `design-plans/PLAN-001-type-labels.md`,
  `design-plans/PLAN-002-recent-table-semantics.md`.
- `scripts/taste_measure.py` — exact palettes from the reference images (Pillow), used because
  `measure.mjs image` hangs on this machine: Edge never completes the `--remote-debugging-pipe`
  handshake, so the skill's "Without Chrome" path was used and the values are marked as measured
  with a different instrument, not read by eye.
- `scripts/shift_probe.mjs` — Layout Instability probe under Slow 4G at 390 and 1440 px, with an
  interaction pass. Reports in `out/layout-shift/before|after/`.

## Unavailable / failed

Nothing failed to install. Two environment limits are worth recording because they change how the
skills can be used:

- `extract-taste`'s `measure.mjs` cannot drive a browser here (above); its `check` step therefore
  does not run, and the canvas was checked by reading it against the skill's list.
- `fix-layout-shift`'s `shifts.cjs` expects Playwright (`playwright-core` + ffmpeg). Nothing was
  installed for it: a project-local CDP probe already existed in spirit (`review_capture.mjs`) and
  `scripts/shift_probe.mjs` reuses that approach with Node's built-in WebSocket, so no dependency
  was added to the project.
