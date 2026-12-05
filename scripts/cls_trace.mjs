/**
 * Why does the Files page shift? (fix-layout-shift, root-cause step)
 *
 * The probe reports *what* moved; this trace reports *why*: it samples the DOM
 * every 100 ms while the page settles — skeleton rows, real rows, the footer's
 * position, whether storage already remembers a count — and prints the series.
 * A shift caused by row growth shows a rising row count; a shift caused by an
 * element being replaced shows a footer that jumps to 0,0 and back.
 *
 *   node scripts/cls_trace.mjs http://127.0.0.1:4173/#/files
 *
 * Optional: SHIFT_PROFILE_DIR to reuse a browser profile (the warm case).
 */
import { spawn } from 'node:child_process';
import { existsSync, mkdirSync, mkdtempSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';

const URL_ARG = process.argv[2] || 'http://127.0.0.1:4173/#/files';
const WIDTH = Number(process.argv[3] || 1440);
const PORT = 9377;
const EDGE_CANDIDATES = [
  'C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe',
  'C:/Program Files/Microsoft/Edge/Application/msedge.exe',
  'C:/Program Files/Google/Chrome/Application/chrome.exe',
];
const EDGE = EDGE_CANDIDATES.find((p) => existsSync(p));
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

async function open() {
  if (!EDGE) throw new Error('no Chromium-based browser');
  let profile;
  if (process.env.SHIFT_PROFILE_DIR) {
    mkdirSync(process.env.SHIFT_PROFILE_DIR, { recursive: true });
    profile = process.env.SHIFT_PROFILE_DIR;
  } else {
    profile = mkdtempSync(join(tmpdir(), 'cls-'));
  }
  const child = spawn(
    EDGE,
    [
      '--headless=new',
      `--remote-debugging-port=${PORT}`,
      `--user-data-dir=${profile}`,
      '--no-first-run',
      '--no-default-browser-check',
      '--hide-scrollbars',
      '--force-device-scale-factor=1',
      'about:blank',
    ],
    { stdio: 'ignore' },
  );
  for (let i = 0; i < 60; i += 1) {
    try {
      // Attach to a *page* target, not the browser target: page sessions need
      // no sessionId, and `Page.enable` only exists on a page.
      const res = await fetch(`http://127.0.0.1:${PORT}/json/list`);
      const targets = await res.json();
      const page = targets.find((t) => t.type === 'page');
      if (page) return { child, wsUrl: page.webSocketDebuggerUrl };
    } catch {
      await sleep(250);
    }
  }
  child.kill();
  throw new Error('browser did not open a debugging port');
}

class Session {
  constructor(ws) {
    this.ws = ws;
    this.id = 0;
    this.pending = new Map();
    this.listeners = new Map();
    ws.addEventListener('message', (event) => {
      const msg = JSON.parse(event.data);
      if (msg.id && this.pending.has(msg.id)) {
        const { resolve, reject } = this.pending.get(msg.id);
        this.pending.delete(msg.id);
        msg.error ? reject(new Error(msg.error.message)) : resolve(msg.result);
      } else if (msg.method) {
        (this.listeners.get(msg.method) || []).forEach((fn) => fn(msg.params));
      }
    });
  }

  send(method, params = {}) {
    const id = ++this.id;
    this.ws.send(JSON.stringify({ id, method, params }));
    return new Promise((resolve, reject) => this.pending.set(id, { resolve, reject }));
  }

  on(method, fn) {
    if (!this.listeners.has(method)) this.listeners.set(method, []);
    this.listeners.get(method).push(fn);
  }
}

const SAMPLE = `(() => {
  const list = document.querySelector('.list');
  const rows = list ? list.children.length : 0;
  const skeleton = document.querySelectorAll('.skeleton-row').length;
  const rowClass = list && list.children[0] ? list.children[0].className : '';
  const foot = document.querySelector('.page-foot, .page-footnote');
  const rect = foot ? foot.getBoundingClientRect() : null;
  return {
    t: Math.round(performance.now()),
    rows: rows.length,
    skeleton,
    footTop: rect ? Math.round(rect.top) : null,
    bodyH: Math.round(document.body.scrollHeight),
    rowClass: String(rowClass).slice(0, 40),
    storage: Object.keys(localStorage).filter((k) => k.startsWith('dw.rows.')).map((k) => k + '=' + localStorage.getItem(k)),
  };
})()`;

const { child, wsUrl } = await open();
const ws = new WebSocket(wsUrl);
await new Promise((resolve) => ws.addEventListener('open', resolve, { once: true }));
const session = new Session(ws);
await session.send('Page.enable');
await session.send('Runtime.enable');
await session.send('Emulation.setDeviceMetricsOverride', {
  width: WIDTH,
  height: 900,
  deviceScaleFactor: 1,
  mobile: WIDTH < 700,
});
await session.send('Network.enable');
await session.send('Network.setCacheDisabled', { cacheDisabled: true });
await session.send('Emulation.setCPUThrottlingRate', { rate: 4 });

const shifts = [];
await session.send('Page.addScriptToEvaluateOnNewDocument', {
  source: `window.__cls = [];
    new PerformanceObserver((list) => {
      for (const e of list.getEntries()) {
        if (e.hadRecentInput) continue;
        window.__cls.push({
          t: Math.round(e.startTime),
          value: Number(e.value.toFixed(5)),
          sources: e.sources.map((s) => ({
            node: s.node ? (s.node.tagName + '.' + (s.node.className || '')).slice(0, 60) : 'unknown',
            from: s.previousRect ? [Math.round(s.previousRect.x), Math.round(s.previousRect.y), Math.round(s.previousRect.width), Math.round(s.previousRect.height)] : null,
            to: s.currentRect ? [Math.round(s.currentRect.x), Math.round(s.currentRect.y), Math.round(s.currentRect.width), Math.round(s.currentRect.height)] : null,
          })),
        });
      }
    }).observe({ type: 'layout-shift', buffered: true });`,
});
await session.send('Page.navigate', { url: URL_ARG });

const series = [];
for (let i = 0; i < 70; i += 1) {
  await sleep(100);
  try {
    const result = await session.send('Runtime.evaluate', {
      expression: SAMPLE,
      returnByValue: true,
    });
    if (result.result && result.result.value) series.push(result.result.value);
  } catch {
    /* navigation in flight */
  }
}
const collected = await session.send('Runtime.evaluate', {
  expression: 'window.__cls || []',
  returnByValue: true,
});
shifts.push(...(collected.result.value || []));

console.log(`URL: ${URL_ARG}  width: ${WIDTH}  profile: ${process.env.SHIFT_PROFILE_DIR || 'fresh'}`);
console.log('\n t(ms)  rows  skeleton  footTop  bodyH  storage');
for (const s of series.filter((s, i) => i === 0 || JSON.stringify(s) !== JSON.stringify(series[i - 1]))) {
  console.log(
    `${String(s.t).padStart(6)}  ${String(s.rows).padStart(4)}  ${String(s.skeleton).padStart(8)}  ${String(s.footTop).padStart(7)}  ${String(s.bodyH).padStart(5)}  ${s.storage.join(',') || '—'}`,
  );
}
console.log('\nlayout shifts:');
if (!shifts.length) console.log('  none');
for (const s of shifts) {
  console.log(`  ${s.t} ms  value ${s.value}`);
  for (const source of s.sources) {
    console.log(`    ${source.node}  ${JSON.stringify(source.from)} -> ${JSON.stringify(source.to)}`);
  }
}
ws.close();
child.kill();
