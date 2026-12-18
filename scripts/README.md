# Scripts

Tooling that supports development and measurement. None of these run in the product; none are required to build it.

Run everything from the repository root.

---

## `prune_css.py` — remove styles for things that no longer exist

```bash
# See what would go, without writing
python scripts/prune_css.py apps/windows/src/index.css --classes home-hero,doc-card --dry-run

# Remove it
python scripts/prune_css.py apps/windows/src/index.css --classes home-hero,doc-card
```

Drops a rule when **every** selector in its list names a dead class, trims only the dead selectors out of a mixed list, and removes media queries left empty. Never touches `@keyframes`, `@font-face` or `@import`.

Use it when a component is deleted. Verify with `npm run build` and a screenshot afterwards: the tool proves the CSS parses, not that the remaining styles look right.

**Caution:** a class can be dead in the CSS but alive in markup written by hand (`.toolbar` is). Check `grep -rn 'className=".*name' apps/windows/src` before listing one.

---

## `measure_motion.mjs` — frame timing during navigation

```bash
node scripts/measure_motion.mjs [url]
```

Launches headless Chromium with the DevTools Protocol, clicks all five rail destinations twice, samples `requestAnimationFrame` deltas, then repeats with `prefers-reduced-motion: reduce` emulated. Prints p50/p95/max frame time and the count of frames over 34 ms.

It exits non-zero if the browser cannot be driven, if fewer than 30 frames were sampled, or if more than 5 % of frames were long — so a broken harness cannot look like a clean result.

**Requires** the dev server running on `http://127.0.0.1:5173` (`cd apps/windows && VITE_FIXTURES=1 npx vite --host 127.0.0.1`). Latest run: p50 16.7 ms, p95 16.8 ms, zero long frames, identical with reduced motion.

---

## `e2e_host.py` — end-to-end host checks against a real server

```bash
python scripts/e2e_host.py      # host must already be running
```

Talks to the shipping binary over real TLS 1.3 the way the Android client does: unauthenticated health probe, certificate fingerprint pinning, pairing by code, then authenticated roots/tree/content/ops calls. Prints a PASS/FAIL line per check and **writes the real payloads into the Android test fixtures** — so it modifies test data, not documents.

---

## `failure_wire.py` — failure injection over the real protocol

```bash
cargo build --manifest-path apps/windows/src-tauri/Cargo.toml
python scripts/failure_wire.py
```

Attacks the transport and the process rather than the ledger: a reply lost after the host committed, a request cut mid-body, a reply delayed past the phone's patience, the host killed with a request in flight, a certificate that no longer matches the pin. The harness starts and kills its own isolated host on Windows (`target/release/app.exe`) or Linux/macOS (`target/debug/app` when the Windows-named binary is absent). The in-process version of these lives behind `cargo test failure_injection_suite -- --ignored`.

**Caution:** this one kills the host processes it starts on purpose. Do not run it while another test host is using the same port range.

---

## `a11y_probe.mjs`, `flow_probe.mjs`, `perf_probe.mjs`

Browser probes written during the audit phase:

All three take a URL and an optional label, and need the fixture server running:

```bash
node scripts/a11y_probe.mjs http://127.0.0.1:5173/ [label]
node scripts/flow_probe.mjs  http://127.0.0.1:5173/ [label]
node scripts/perf_probe.mjs  http://127.0.0.1:5173/ [label]
```

| Script | What it checks |
|---|---|
| `a11y_probe.mjs` | accessible names, target sizes, contrast, reduced motion, focus in the unsaved-changes dialog, and a 200 %-equivalent narrow layout |
| `flow_probe.mjs` | navigation, folder and document opening, a 200,000-character editor update, long-task and heap counters |
| `perf_probe.mjs` | renderer navigation and list-render timings |

They are kept because they document how the audit numbers were produced. `measure_motion.mjs` covers motion; none of the four is wired into CI. Browser discovery is cross-platform through `chrome_path.mjs` (`CHROME_BIN` may point at a nonstandard installation).

Verified on Linux on 18 December 2026: the flow probe reached Files, opened the editor, applied a 200,000-character replacement in 93.9 ms to paint with a 25.3 ms deferred stats update; motion probing sampled zero long frames in normal navigation.

---

## Conventions

1. A script that writes to the repository must accept `--dry-run` or print what it would change before changing it.
2. A script that measures must fail loudly when it cannot measure. A silent zero is worse than an error.
3. Anything requiring a running server says so in its `--help`.
4. No script may touch a user's real documents; work on a temporary root.
