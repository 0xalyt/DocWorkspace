// Headless interaction probe for the Windows fixture build.
//
// Usage: node scripts/flow_probe.mjs <url> [label]
// Measures navigation, folder opening, document opening, a 200k-character
// editor update, and collects long-task/heap counters. The dev fixture server
// must already be running. No workspace files are modified.
import { spawn } from 'node:child_process';
import { mkdtempSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { findChrome } from './chrome_path.mjs';

const url = process.argv[2];
if (!url) throw new Error('usage: node scripts/flow_probe.mjs <url>');
const label = process.argv[3] ?? 'run';
const port = 9334;
const profile = mkdtempSync(join(tmpdir(), 'dw-flow-'));
const chrome = findChrome();
const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms));

const child = spawn(chrome, [
  '--headless=new',
  '--disable-gpu',
  '--no-first-run',
  '--no-default-browser-check',
  '--disable-background-networking',
  `--remote-debugging-port=${port}`,
  `--user-data-dir=${profile}`,
  'about:blank',
], { stdio: 'ignore' });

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
    }, 30000);
  });
}

async function evaluate(expression) {
  const result = await send('Runtime.evaluate', {
    expression,
    awaitPromise: true,
    returnByValue: true,
  });
  if (result.exceptionDetails) {
    throw new Error(result.exceptionDetails.exception?.description ?? result.exceptionDetails.text);
  }
  return result.result?.value;
}

async function waitFor(expression, timeoutMs = 8000) {
  const started = Date.now();
  while (Date.now() - started < timeoutMs) {
    if (await evaluate(expression)) return true;
    await sleep(25);
  }
  return false;
}

async function main() {
  await waitForDevtools();
  const target = await fetch(`http://127.0.0.1:${port}/json/new?about:blank`, {
    method: 'PUT',
  }).then((response) => response.json());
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
    } else if (message.method) events.push(message);
  });

  await send('Page.enable');
  await send('Runtime.enable');
  await send('Performance.enable');
  await send('Page.addScriptToEvaluateOnNewDocument', {
    source: `
      window.__long = [];
      try {
        new PerformanceObserver((list) => {
          window.__long.push(...list.getEntries().map((e) => Math.round(e.duration)));
        }).observe({ entryTypes: ['longtask'] });
      } catch {}
    `,
  });
  await send('Emulation.setDeviceMetricsOverride', {
    width: 1280,
    height: 900,
    deviceScaleFactor: 1,
    mobile: false,
  });
  await send('Page.navigate', { url });
  const loaded = await waitFor(`!!document.querySelector('[data-tab="browse"]')`);
  if (!loaded) throw new Error('the application never rendered');
  await sleep(300);

  const result = { label, url };

  await evaluate(`window.__t = performance.now(); document.querySelector('[data-tab="browse"]').click(); true`);
  await waitFor(`document.querySelectorAll('.doc-row').length > 0`);
  result.navigateToFilesMs = await evaluate(`Math.round(performance.now() - window.__t)`);
  result.fileRows = await evaluate(`document.querySelectorAll('.doc-row').length`);

  const projectsReady = await waitFor(`[...document.querySelectorAll('.doc-row')].some((r) => r.textContent.includes('Projects'))`);
  if (!projectsReady) throw new Error('the Projects folder never appeared');
  await evaluate(`window.__t = performance.now();
    [...document.querySelectorAll('.doc-row')].find((r) => r.textContent.includes('Projects'))
      .dispatchEvent(new MouseEvent('dblclick', { bubbles: true, view: window })); true`);
  await waitFor(`document.querySelector('.crumb-current')?.textContent?.includes('Projects') || [...document.querySelectorAll('.doc-row')].some((r) => r.textContent.includes('Kickoff'))`);
  result.openFolderMs = await evaluate(`Math.round(performance.now() - window.__t)`);

  const kickoffReady = await waitFor(`[...document.querySelectorAll('.doc-row')].some((r) => r.textContent.includes('Kickoff.md'))`);
  if (!kickoffReady) throw new Error('Kickoff.md never appeared');
  await evaluate(`window.__t = performance.now();
    const row = [...document.querySelectorAll('.doc-row')].find((r) => r.textContent.includes('Kickoff.md'));
    row.dispatchEvent(new MouseEvent('dblclick', { bubbles: true, view: window })); true`);
  const editorReady = await waitFor(`!!document.querySelector('textarea.editor')`);
  result.openDocumentMs = editorReady
    ? await evaluate(`Math.round(performance.now() - window.__t)`)
    : null;

  if (editorReady) {
    result.typing = await evaluate(`(async () => {
      const ta = document.querySelector('textarea.editor');
      const setter = Object.getOwnPropertyDescriptor(HTMLTextAreaElement.prototype, 'value').set;
      const big = 'word '.repeat(40000);
      const t = performance.now();
      setter.call(ta, big);
      ta.dispatchEvent(new Event('input', { bubbles: true }));
      const dispatchMs = performance.now() - t;
      await new Promise((r) => requestAnimationFrame(() => r()));
      await new Promise((r) => requestAnimationFrame(() => r()));
      const frameMs = performance.now() - t;
      const statsStart = performance.now();
      let statsText = document.querySelector('.editor-foot .small.faint')?.textContent ?? '';
      while (!/40000\\s+words/.test(statsText) && performance.now() - statsStart < 700) {
        await new Promise((r) => setTimeout(r, 25));
        statsText = document.querySelector('.editor-foot .small.faint')?.textContent ?? '';
      }
      const deferredStatsMs = /40000\\s+words/.test(statsText)
        ? performance.now() - statsStart
        : null;
      const t2 = performance.now();
      setter.call(ta, big + 'x');
      ta.dispatchEvent(new Event('input', { bubbles: true }));
      const keystrokeMs = performance.now() - t2;
      await new Promise((r) => requestAnimationFrame(() => r()));
      return {
        dispatch200kMs: Math.round(dispatchMs * 10) / 10,
        paint200kMs: Math.round(frameMs * 10) / 10,
        keystrokeMs: Math.round(keystrokeMs * 10) / 10,
        deferredStatsMs: deferredStatsMs == null ? null : Math.round(deferredStatsMs * 10) / 10,
        lines: statsText.slice(0, 40) || null,
      };
    })()`);
  }

  result.longTasks = await evaluate(`window.__long`);
  const metrics = await send('Performance.getMetrics');
  const values = Object.fromEntries(metrics.metrics.map((m) => [m.name, m.value]));
  result.metrics = {
    taskDurationMs: Math.round(values.TaskDuration * 1000),
    scriptDurationMs: Math.round(values.ScriptDuration * 1000),
    layoutDurationMs: Math.round(values.LayoutDuration * 1000),
    recalcStyleDurationMs: Math.round(values.RecalcStyleDuration * 1000),
  };
  const heap = await send('Runtime.getHeapUsage');
  const dom = await send('Memory.getDOMCounters').catch(() => null);
  result.heap = heap ? { used: heap.usedSize, total: heap.totalSize } : null;
  result.dom = dom;

  console.log(JSON.stringify(result, null, 2));
}

try {
  await main();
} finally {
  try { socket?.close(); } catch {}
  try { child.kill(); } catch {}
  await sleep(300);
  try { rmSync(profile, { recursive: true, force: true }); } catch {}
}
