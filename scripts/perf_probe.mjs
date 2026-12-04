// Headless Chromium probe for the Windows renderer.
//
// Usage: node scripts/perf_probe.mjs <url> [label]
// Requires a running local preview/dev server. The browser profile and log live
// in the OS temp directory; nothing is written into the workspace except this
// script and the JSON printed to stdout.
import { spawn } from 'node:child_process';
import { existsSync, mkdtempSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';

const url = process.argv[2];
if (!url) throw new Error('usage: node scripts/perf_probe.mjs <url>');
const label = process.argv[3] ?? 'run';
const port = 9333;
const profile = mkdtempSync(join(tmpdir(), 'dw-perf-'));
const chrome = [
  'C:/Program Files/Google/Chrome/Application/chrome.exe',
  'C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe',
].find((candidate) => existsSync(candidate));

const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms));
const child = spawn(
  chrome,
  [
    '--headless=new',
    '--disable-gpu',
    '--no-first-run',
    '--no-default-browser-check',
    '--disable-background-networking',
    `--remote-debugging-port=${port}`,
    `--user-data-dir=${profile}`,
    'about:blank',
  ],
  { stdio: 'ignore' },
);

async function waitForDevtools() {
  for (let i = 0; i < 100; i += 1) {
    try {
      const response = await fetch(`http://127.0.0.1:${port}/json/version`);
      if (response.ok) return;
    } catch {}
    await sleep(100);
  }
  throw new Error('Chrome DevTools did not start');
}

let socket;
let nextId = 0;
const pending = new Map();
const events = [];

function send(method, params = {}) {
  const id = ++nextId;
  socket.send(JSON.stringify({ id, method, params }));
  return new Promise((resolve, reject) => {
    pending.set(id, { resolve, reject, method });
    setTimeout(() => {
      if (pending.has(id)) {
        pending.delete(id);
        reject(new Error(`${method} timed out`));
      }
    }, 20000);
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
  return result.result?.value;
}

async function main() {
  await waitForDevtools();
  const target = await fetch(
    `http://127.0.0.1:${port}/json/new?${encodeURIComponent(url)}`,
    { method: 'PUT' },
  ).then((response) => response.json());
  socket = new WebSocket(target.webSocketDebuggerUrl);
  await new Promise((resolve, reject) => {
    socket.addEventListener('open', resolve, { once: true });
    socket.addEventListener('error', reject, { once: true });
  });
  socket.addEventListener('message', (event) => {
    const message = JSON.parse(event.data);
    if (message.id && pending.has(message.id)) {
      const waiter = pending.get(message.id);
      pending.delete(message.id);
      if (message.error) waiter.reject(new Error(JSON.stringify(message.error)));
      else waiter.resolve(message.result);
    } else if (message.method) {
      events.push(message);
    }
  });

  await send('Page.enable');
  await send('Runtime.enable');
  await send('Performance.enable');
  await send('Network.enable');
  await send('Network.setCacheDisabled', { cacheDisabled: true });
  await send('Emulation.setDeviceMetricsOverride', {
    width: 1280,
    height: 900,
    deviceScaleFactor: 1,
    mobile: false,
  });

  const navigationStart = Date.now();
  await send('Page.navigate', { url });
  for (let i = 0; i < 200; i += 1) {
    if (events.some((event) => event.method === 'Page.loadEventFired')) break;
    await sleep(50);
  }
  const loadMs = Date.now() - navigationStart;
  await sleep(800);

  const timing = await evaluate(`(() => {
    const nav = performance.getEntriesByType('navigation')[0];
    const paints = performance.getEntriesByType('paint').map((p) => ({ name: p.name, ms: Math.round(p.startTime) }));
    const resources = performance.getEntriesByType('resource')
      .filter((r) => /\\.(js|css)(\\?|$)/.test(r.name))
      .map((r) => ({ name: r.name.split('/').slice(-2).join('/'), ms: Math.round(r.duration), bytes: r.transferSize, decoded: r.decodedBodySize }));
    return {
      domContentLoaded: nav ? Math.round(nav.domContentLoadedEventEnd) : null,
      load: nav ? Math.round(nav.loadEventEnd) : null,
      paints,
      resources,
      heading: document.querySelector('main h1')?.textContent ?? null,
      hidden: document.hidden,
    };
  })()`);

  const metrics = await send('Performance.getMetrics');
  const values = Object.fromEntries(metrics.metrics.map((m) => [m.name, m.value]));
  const heap = await send('Runtime.getHeapUsage');
  const dom = await send('Memory.getDOMCounters').catch(() => null);

  let warm = null;
  if (process.argv.includes('--warm')) {
    events.length = 0;
    await send('Network.setCacheDisabled', { cacheDisabled: false });
    const reloadStart = Date.now();
    await send('Page.reload', {});
    for (let i = 0; i < 200; i += 1) {
      if (events.some((event) => event.method === 'Page.loadEventFired')) break;
      await sleep(50);
    }
    const warmLoadMs = Date.now() - reloadStart;
    await sleep(500);
    warm = {
      loadMs: warmLoadMs,
      timing: await evaluate(`(() => {
        const nav = performance.getEntriesByType('navigation')[0];
        return {
          domContentLoaded: nav ? Math.round(nav.domContentLoadedEventEnd) : null,
          load: nav ? Math.round(nav.loadEventEnd) : null,
          paints: performance.getEntriesByType('paint').map((p) => ({ name: p.name, ms: Math.round(p.startTime) })),
        };
      })()`),
    };
  }

  console.log(JSON.stringify({
    label,
    url,
    loadMs,
    timing,
    warm,
    metrics: {
      taskDurationMs: Math.round(values.TaskDuration * 1000),
      scriptDurationMs: Math.round(values.ScriptDuration * 1000),
      layoutDurationMs: Math.round(values.LayoutDuration * 1000),
      recalcStyleDurationMs: Math.round(values.RecalcStyleDuration * 1000),
    },
    heap: heap ? { used: heap.usedSize, total: heap.totalSize } : null,
    dom,
  }, null, 2));
}

try {
  await main();
} finally {
  try { socket?.close(); } catch {}
  try { child.kill(); } catch {}
  await sleep(300);
  try { rmSync(profile, { recursive: true, force: true }); } catch {}
}
