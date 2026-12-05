# Quality program — targets, harness and the gate

Written 2026-12-05 with `be-superintelligent`, `be-delusional`, `be-ambitious` and `move-37`.
Baselines are measured, not assumed; every number below names the instrument that produced it.

**Status: awaiting approval.** Nothing in §4–§6 is implemented. What has been implemented this pass
is in §7: skills, the taste canvas, two audit plans, and a layout-shift instrument plus one partial fix.

---

## 1. Where the programme actually stands

- **Rung: 5x.** The product is not short of features or screens; it is short of *verified* quality. The
  bottleneck is automatic checking (what can be proven without a human looking), not typing speed.
- **Conservative anchor in the briefs so far:** each pass has targeted one surface at a time — Overview,
  then Files, then the editor — which is human-paced slicing. The 10x version is: every screen held to
  one measured standard, enforced by scripts, in one pass.
- **Model reflex to avoid:** writing more docs about quality instead of building the checks that make
  quality visible. This document is deliberately the last of its kind until §4's harness exists.

### ÷30 triage — "why not this week?"

| Pile | Items | Action |
| --- | --- | --- |
| **Real constraints** | Android runtime evidence (device blocks install), Windows packaged-window measurement (needs a Tauri run), signed builds (certificate), independent review (another party) | Start these in parallel; they do not block the rest |
| **Inherited constraints** | "Review each screen by hand before moving on", "one design doc per asset" | Cut: replace with a script that measures every route at two widths |
| **Verification constraints** | No latency budget, no per-route CLS gate, no visual-regression baseline, no Android instrumentation | **Build these first** — they are the true ceiling |

---

## 2. Baseline (measured today)

| Metric | Value | Instrument |
| --- | --- | --- |
| Cold folder scan | 1,356.71 ms | `failure_injection_suite` / perf baseline |
| Warm scan | 49.19 ms | same |
| Listing p95 | 7.32 ms | same |
| Recent p95 | 0.42 ms | same |
| Layout shift, 11 route/width loads on Slow 4G | **CLS 0.0296 total**, worst route 0.0113 | `scripts/shift_probe.mjs before` |
| Accessibility (Windows, 1440 + 640) | 0 unnamed, 0 contrast failures, 0 targets < 24 px | `scripts/a11y_probe.mjs` |
| Failure-injection coverage | 94 checks, 0 failed | `cargo test --release failure_injection_suite` |
| Front-end tests | 25 passed | `npx vitest run` |

Two shifts survive in every run and are explained in §7: the page footnote moving 295 px when the file
list's real rows replace the skeleton (the skeleton's count is unknown on a cold visit), and a 17 px
horizontal move of one rail SVG at ~3.1 s.

---

## 3. Targets with invariants and proof bars (`be-delusional`)

Each target escalates one axis, names the invariant that must not break, and the check that decides it.
A target that cannot be measured does not enter this table.

| # | Target | Invariant | Proof bar | Honest floor |
| --- | --- | --- | --- | --- |
| T1 | **CLS < 0.01 on every route at both widths** (from 0.0296 total) | No content is hidden, faded or delayed to pass | `shift_probe.mjs` reports < 0.01 per row, twice in a row, on a cold profile | The first visit of a never-seen list cannot know its length; floor is "stable after one visit", proven by a persisted-count run |
| T2 | **Interaction starts < 100 ms, p75** on every button in the fixture build | Optimistic states never show success before evidence (`finalize_if_proof` untouched) | INP-style probe: click → first paint of pending state, 20 repetitions per control | Cold-start of the packaged WebView is outside this instrument; it needs a Tauri run |
| T3 | **One style layer ≤ 3,000 lines** for ten screens (today 5,683 across `index.css` + `design-system.css`) | Pixel parity of all ten screens at 1440 and 640 | Screenshot diff ≤ 0.1 % per screen after the subtraction | Cascade layers that exist only to override earlier files may not be removable without a redesign; floor is documented per file |
| T4 | **Every sync indicator is derived from a host reply** | No client-side "saved" without `APPLIED` | `failure_tests.rs` scenario count grows to cover each indicator; grep for success strings not fed by a reply | None — this is already true; the target is to keep it true under the redesign |
| T5 | **Android cold start < 1.5 s to first frame with data** | Offline drafts survive process death | `adb shell am start -W` + a killed-process reopen | Blocked: install fails on the attached device (see `IMPOSSIBLE.md`) |

**T3 is the delusional one and it is real:** the product has 5,683 lines of CSS for ten screens. Half of
it exists to override the other half (the "winning values" layer at `design-system.css:1120` says so in
its own header). Deleting 47 % of it while keeping pixels identical is a subtraction, not a redesign —
and it is the single largest maintainability win available.

---

## 4. The anti-slop harness (build before the next feature)

1. **Written "good":** the four rules above plus `DIRECTION_PACK.md` §2 — a result is shippable when every
   route passes T1/T2/T4 and the ten screens are pixel-parity under T3.
2. **Automated rejection:** `scripts/shift_probe.mjs` (CLS), `scripts/a11y_probe.mjs` (contrast, names,
   targets), `scripts/review_capture.mjs` (screens at two widths), `cargo test --release`
   (`failure_injection_suite`, `db::migration_tests`), `vitest`, `tsc`. Missing today: a visual-regression
   baseline (screenshot hashes per route/width) and an interaction-latency probe.
3. **Safe exposure:** the fixture build is the sandbox; changes ship to `main` only with the five checks
   green. No production surface exists to flag.
4. **Real signal & kill rule:** these are internal-quality targets, so the signal is the check itself. A
   target that survives two passes without moving is killed from this table rather than reworded.

---

## 5. `move-37` — three decisions worth reframing

### 5.1 Pairing

- **Direct (baseline):** QR code on the PC, phone scans, both sides display a fingerprint; trust on first
  use with a 5-minute code. Already implemented, already reviewed.
- **Upstream/elimination:** drop the user-visible pairing step entirely — the phone discovers the PC on
  the LAN and the PC shows "Allow «Pixel 8»?" with one button. Fewer steps, but it moves the trust
  decision to a moment when the user has less context, and it needs discovery to be reliable.
- **Move 37 candidate — "pair by carrying the workspace":** the one-time channel transfers the *manifest*
  (folder names, counts, the fingerprint) along with trust, so the phone's first post-pair screen is not
  an empty list but the user's actual documents. Breaks the assumption that pairing and first sync are
  separate phases. Failure mode: a large manifest on a weak link delays the "paired" confirmation, which
  is the one thing users need immediately — mitigated by sending identity first and the manifest after.
  First cheap test: instrument time-to-first-row after pairing in the fixture build.

### 5.2 Write path

**Preserve the existing solution.** The PC already refuses a write it cannot reverse: a durable note,
a backup of the previous bytes, atomic replacement, and `finalize_if_proof` before any success indicator.
A CRDT or last-write-wins layer would add a failure class this product does not currently have. The
Move-37 discipline here is to say so rather than manufacture novelty.

### 5.3 Version history as the recovery story

- **Direct:** keep history inside each document's ⋯ menu (this is what Windows does).
- **Upstream:** surface "restore" wherever a missing or conflicting file is shown — the moment of need —
  instead of making the user navigate to the document first. This is a small change with large effect:
  the list row already knows the file is missing.
- **Move 37 candidate — "the workspace has a history, not the file":** one append-only timeline of
  operations (the op ledger already exists) presented as a single Activity surface with a filter, so
  "what happened to my documents" has one answer instead of one answer per file. Failure mode: a global
  timeline is noise for a 10,000-file workspace; it needs grouping by day and document.

**Recommendation:** implement 5.3's upstream move (restore at the moment of need), keep 5.1's direct
pairing, and prototype 5.1's Move 37 in the fixture build before committing to it. 5.2 stays untouched.

---

## 6. Verification matrix (what "done" means, per surface)

| Surface | Windows | Android | Automated today |
| --- | --- | --- | --- |
| First run / pairing | fixture + packaged run | install blocked | partially |
| Browse + search | yes (renderer) | source only | no |
| Editor + save | yes (renderer + failure suite) | source only | yes (host side) |
| Version history + restore | yes | absent (drawn, not built) | yes (host side) |
| Offline / recovery | n/a | screen exists, unverified | no |
| Settings + security | yes (renderer) | source only | partial |
| Accessibility | measured 0/0/0 | never measured | Windows only |
| Layout stability | measured, 2 causes open | never measured | Windows only |

Supported environments must be written down per platform (T2 needs the packaged WebView, T5 needs a
device). Until then, no claim of universal compatibility is made.

---

## 7. What this pass actually changed

- **Skills installed and read:** seven, project-scope, `.agents/skills/`, recorded in `docs/agent-skills.md`.
- **Taste canvas:** `taste/docworkspace-references/` — measured palettes (`scripts/taste_measure.py`) and
  six pieces. Measured finding: five of six references are light-ground with soft-black ink; the product
  should follow the system theme by default rather than assume dark.
- **Audit + plans:** `design-plans/AUDIT.md`, `PLAN-001-type-labels.md`, `PLAN-002-recent-table-semantics.md`.
  Android produced no supported findings (no rendered evidence — the skill forbids guessing).
- **Layout-shift instrument:** `scripts/shift_probe.mjs`, before/after reports in `out/layout-shift/`.
- **One partial fix:** skeleton rows now carry the real row's geometry (chip 22 px, line 14/11 px, two meta
  columns) instead of a 34 px icon — so rows no longer resize internally when data arrives. It did **not**
  move the measured CLS, because the remainder is the *count* mismatch on a cold profile, which needs
  persisted counts (T1's honest floor) rather than a bigger skeleton.

No product surface was redesigned in this pass, per the brief's own gate ("do not begin broad
implementation until this plan is reviewed and approved").
