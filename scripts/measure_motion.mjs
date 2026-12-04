/**
 * Measure frame timing of the desktop UI during navigation.
 *
 * The question this answers: does switching sections drop frames? It drives a
 * real Chromium over the DevTools Protocol, dispatches real clicks on the rail,
 * and samples requestAnimationFrame deltas the whole time.
 *
 * Usage:
 *   node scripts/measure_motion.mjs [url]
 *
 * Prints one line per mode (normal, reduced motion) with p50/p95/max frame
 * time and the number of frames that took longer than two refresh intervals.
 * Exits non-zero if the browser cannot be driven, so a silent failure cannot be
 * mistaken for a clean result.
 */

import { spawn } from 'node:child_process';
import { existsSync } from 'node:fs';

const URL_TARGET = process.argv[2] ?? 'http://127.0.0.1:5173/#/overview';
const PORT = 9333;
const CANDIDATES = [
  'C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe',
  'C:/Program Files/Microsoft/Edge/Application/msedge.exe',
  'C:/Program Files/Google/Chrome/Application/chrome.exe',
];

const browser = CANDIDATES.find((path) => existsSync(path));
if (!browser) {
  console.error('No Chromium binary found.');
  process.exit(2);
}

const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms));

async function waitForTarget(deadlineMs) {
  const until = Date.now() + deadlineMs;
  while (Date.now() < until) {
    try {
      const response = await fetch(`http://127.0.0.1:${PORT}/json/list`);
      const targets = await response.json();
      const page = targets.find((t) => t.type === 'page' && t.webSocketDebuggerUrl);
      if (page) return page;
    } catch {
      // Browser not listening yet.
    }
    await sleep(200);
  }
  throw new Error('DevTools target never appeared.');
}

const child = spawn(
  browser,
  [
    '--headless=new',
    '--disable-gpu',
    '--no-sandbox',
    // The first-run experience otherwise steals the target with its own page,
    // and the measurement navigates a page that is not ours.
    '--no-first-run',
    '--no-default-browser-check',
    '--disable-features=msEdgeFirstRunExperience,msEdgeSidebarV2',
    '--hide-scrollbars',
    `--remote-debugging-port=${PORT}`,
    `--user-data-dir=${process.env.TEMP ?? '/tmp'}/dw-motion-${Date.now()}`,
    '--window-size=1440,900',
    URL_TARGET,
  ],
  { stdio: 'ignore' },
);

let socket;
let nextId = 1;
const pending = new Map();

function send(method, params = {}) {
  const id = nextId++;
  socket.send(JSON.stringify({ id, method, params }));
  return new Promise((resolve, reject) => {
    pending.set(id, { resolve, reject });
    setTimeout(() => {
      if (pending.delete(id)) reject(new Error(`${method} timed out`));
    }, 20_000);
  });
}

async function evaluate(expression) {
  const result = await send('Runtime.evaluate', {
    expression,
    awaitPromise: true,
    returnByValue: true,
  });
  if (result.exceptionDetails) {
    throw new Error(result.exceptionDetails.text ?? 'evaluation failed');
  }
  return result.result.value;
}

/**
 * Runs inside the page: click each rail destination in turn while sampling
 * frame deltas. Returns timings in milliseconds.
 */
function measureInPage() {
  return `(async () => {
    const wait = (ms) => new Promise((r) => setTimeout(r, ms));
    // The app mounts after the first paint; poll rather than assume a timing.
    let items = [];
    for (let attempt = 0; attempt < 40 && items.length === 0; attempt += 1) {
      await wait(200);
      items = Array.from(document.querySelectorAll('.rail-item'));
    }
    if (items.length === 0) {
      throw new Error('rail not rendered: ' + document.body.innerText.slice(0, 120));
    }

    const frames = [];
    let last = performance.now();
    let running = true;
    const sample = (now) => {
      frames.push(now - last);
      last = now;
      if (running) requestAnimationFrame(sample);
    };

    await wait(400);              // let the first paint settle
    requestAnimationFrame(sample);

    for (let pass = 0; pass < 2; pass += 1) {
      for (const item of items) {
        item.click();
        await wait(260);
      }
    }

    running = false;
    await wait(60);
    const sorted = frames.slice(2).sort((a, b) => a - b);
    const at = (p) => sorted[Math.min(sorted.length - 1, Math.floor(sorted.length * p))];
    return {
      frames: sorted.length,
      p50: +at(0.5).toFixed(2),
      p95: +at(0.95).toFixed(2),
      max: +Math.max(...sorted).toFixed(2),
      long: sorted.filter((value) => value > 34).length,
    };
  })()`;
}

async function run(label, reduced) {
  await send('Emulation.setEmulatedMedia', {
    features: reduced
      ? [{ name: 'prefers-reduced-motion', value: 'reduce' }]
      : [{ name: 'prefers-reduced-motion', value: 'no-preference' }],
  });
  await send('Page.navigate', { url: URL_TARGET });
  await sleep(1200);
  const where = await evaluate('document.location.href');
  if (!where.startsWith('http://127.0.0.1')) {
    throw new Error(`page is not the app: ${where}`);
  }
  const stats = await evaluate(measureInPage());
  console.log(
    `${label.padEnd(16)} frames=${String(stats.frames).padEnd(4)} ` +
      `p50=${stats.p50}ms p95=${stats.p95}ms max=${stats.max}ms ` +
      `over-34ms=${stats.long}`,
  );
  return stats;
}

try {
  const target = await waitForTarget(15_000);
  socket = new WebSocket(target.webSocketDebuggerUrl);
  await new Promise((resolve, reject) => {
    socket.addEventListener('open', resolve, { once: true });
    socket.addEventListener('error', reject, { once: true });
  });
  socket.addEventListener('message', (event) => {
    const message = JSON.parse(event.data);
    if (message.id && pending.has(message.id)) {
      const { resolve, reject } = pending.get(message.id);
      pending.delete(message.id);
      if (message.error) reject(new Error(message.error.message));
      else resolve(message.result);
    }
  });

  await send('Page.enable');
  await send('Runtime.enable');

  const normal = await run('normal', false);
  const reduced = await run('reduced motion', true);

  if (normal.frames < 30) {
    console.error('Too few frames sampled; the result is not meaningful.');
    process.exitCode = 1;
  } else if (normal.long > normal.frames * 0.05) {
    console.error('More than 5% of frames were long during navigation.');
    process.exitCode = 1;
  }
} catch (error) {
  console.error(`measurement failed: ${error.message}`);
  process.exitCode = 1;
} finally {
  socket?.close();
  child.kill();
}
