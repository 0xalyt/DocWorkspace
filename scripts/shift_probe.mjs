/**
 * Layout-shift probe (fix-layout-shift skill, Phases 2–3 and 6).
 *
 * Loads each route twice — cold, cache disabled, throttled — at a phone and a
 * desktop width, and records every layout shift with what moved, using the
 * Layout Instability API plus the source nodes the browser reports. It also
 * drives the interactions the skills says measurement usually misses: typing
 * into the editor, opening a dialog, revealing the details pane, switching tabs.
 *
 *   node scripts/shift_probe.mjs http://127.0.0.1:5173 before
 *
 * Writes out/layout-shift/<label>/report.md and .json.
 */
import { spawn } from 'node:child_process';
import { existsSync, mkdirSync, mkdtempSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';

const BASE = process.argv[2] || 'http://127.0.0.1:5173';
const LABEL = process.argv[3] || 'run';
const OUT = join('out', 'layout-shift', LABEL);
const PORT = 9340;

const EDGE = [
  'C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe',
  'C:/Program Files/Microsoft/Edge/Application/msedge.exe',
  'C:/Program Files/Google/Chrome/Application/chrome.exe',
].find((p) => existsSync(p));

const ROUTES = [
  ['overview', '/#/overview'],
  ['files', '/#/browse'],
  ['activity', '/#/activity'],
  ['devices', '/#/devices'],
  ['settings', '/#/settings'],
];

const VIEWPORTS = [
  ['phone', 390, 844, 4],
  ['desktop', 1440, 900, 1],
];

const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

async function open() {
  if (!EDGE) throw new Error('No Chromium-based browser found.');
  // SHIFT_PROFILE_DIR lets a run reuse a profile. That is how the warm run is
  // measured: the same browser state twice, so a remembered value can be seen
  // doing its job instead of being reset by a fresh profile every time.
  let profile;
  if (process.env.SHIFT_PROFILE_DIR) {
    mkdirSync(process.env.SHIFT_PROFILE_DIR, { recursive: true });
    profile = process.env.SHIFT_PROFILE_DIR;
  } else {
    profile = mkdtempSync(join(tmpdir(), 'shift-'));
  }
  const child = spawn(
    EDGE,
    [
      '--headless=new',
      `--remote-debugging-port=${PORT}`,
      `--user-data-dir=${profile}`,
      '--no-first-run',
      '--no-default-browser-check',
      '--disable-extensions',
      '--hide-scrollbars',
      '--force-device-scale-factor=1',
      'about:blank',
    ],
    { stdio: 'ignore', detached: false },
  );

  for (let i = 0; i < 60; i += 1) {
    try {
      const res = await fetch(`http://127.0.0.1:${PORT}/json/version`);
      const info = await res.json();
      return { child, wsUrl: info.webSocketDebuggerUrl };
    } catch {
      await sleep(250);
    }
  }
  child.kill();
  throw new Error('Browser did not open a debugging port.');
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

  send(method, params = {}, sessionId) {
    const id = ++this.id;
    const payload = { id, method, params };
    if (sessionId) payload.sessionId = sessionId;
    this.ws.send(JSON.stringify(payload));
    return new Promise((resolve, reject) => this.pending.set(id, { resolve, reject }));
  }

  on(method, fn) {
    if (!this.listeners.has(method)) this.listeners.set(method, []);
    this.listeners.get(method).push(fn);
  }
}

const COLLECT = `(() => {
  if (window.__shifts) return;
  window.__shifts = [];
  new PerformanceObserver((list) => {
    for (const entry of list.getEntries()) {
      if (!entry.hadRecentInput) {
        window.__shifts.push({
          t: Math.round(entry.startTime),
          value: entry.value,
          sources: entry.sources.map((s) => ({
            node: s.node ? (s.node.tagName + '.' + (s.node.className || '')).slice(0, 80) : 'unknown',
            from: s.previousRect ? [Math.round(s.previousRect.x), Math.round(s.previousRect.y)] : null,
            to: s.currentRect ? [Math.round(s.currentRect.x), Math.round(s.currentRect.y)] : null,
          })),
        });
      }
    }
  }).observe({ type: 'layout-shift', buffered: true });
})()`;

async function main() {
  mkdirSync(OUT, { recursive: true });
  const { child, wsUrl } = await open();
  const ws = new WebSocket(wsUrl);
  await new Promise((r, j) => {
    ws.addEventListener('open', r);
    ws.addEventListener('error', j);
  });
  const session = new Session(ws);

  const { targetId } = await session.send('Target.createTarget', { url: 'about:blank' });
  const { sessionId } = await session.send('Target.attachToTarget', { targetId, flatten: true });
  const s = (m, p) => session.send(m, p, sessionId);

  await s('Page.enable');
  await s('Runtime.enable');
  await s('Network.enable');
  // Installed at document start, so shifts during first paint are recorded
  // rather than lost when the navigation commits.
  await s('Page.addScriptToEvaluateOnNewDocument', { source: COLLECT });
  await s('Network.setCacheDisabled', { cacheDisabled: true });
  // Slow 4G: 400 kbit/s down, 400 kbit/s up, 400 ms RTT.
  await s('Network.emulateNetworkConditions', {
    offline: false,
    latency: 400,
    downloadThroughput: (400 * 1024) / 8,
    uploadThroughput: (400 * 1024) / 8,
  });

  const results = [];

  for (const [vpName, width, height, cpu] of VIEWPORTS) {
    await s('Emulation.setDeviceMetricsOverride', {
      width,
      height,
      deviceScaleFactor: 1,
      mobile: vpName === 'phone',
    });
    await s('Emulation.setCPUThrottlingRate', { rate: cpu });

    for (const [name, path] of ROUTES) {
      // Cold: a new document each time, cache off, same throttling.
      await s('Page.navigate', { url: 'about:blank' });
      await sleep(120);
      await s('Page.navigate', { url: BASE + path });
      await sleep(7000);

      const { result } = await s('Runtime.evaluate', {
        expression: 'JSON.stringify({cls: (window.__shifts||[]).reduce((a,b)=>a+b.value,0), shifts: window.__shifts||[], heading: document.querySelector("h1")?.textContent||null, ready: document.readyState})',
        returnByValue: true,
      });
      const data = JSON.parse(result.value);
      results.push({ viewport: vpName, width, route: name, cls: data.cls, shifts: data.shifts, heading: data.heading });
    }

    if (vpName === 'desktop') {
      // Interaction pass: the shifts that happen after load.
      await s('Page.navigate', { url: 'about:blank' });
      await sleep(120);
      await s('Page.navigate', { url: BASE + '/#/browse' });
      await sleep(3500);

      const steps = [
        ['open first document', `document.querySelector('.doc-row')?.dispatchEvent(new MouseEvent('dblclick',{bubbles:true}))`],
        ['wait for editor', 'null'],
        ['type in the editor', `(() => { const t = document.querySelector('textarea.editor'); if (!t) return 'no editor'; t.focus(); t.value += 'x'; t.dispatchEvent(new Event('input',{bubbles:true})); return 'typed'; })()`],
        ['toggle details', `(() => { const b=[...document.querySelectorAll('button')].find(x=>/details/i.test(x.getAttribute('aria-label')||'')); b?.click(); return b?'toggled':'missing'; })()`],
        ['open history', `(() => { const b=[...document.querySelectorAll('button')].find(x=>/^history$/i.test(x.textContent.trim())); b?.click(); return b?'opened':'missing'; })()`],
      ];
      const trace = [];
      for (const [label, expr] of steps) {
        if (expr !== 'null') {
          const r = await s('Runtime.evaluate', { expression: expr, returnByValue: true });
          trace.push([label, r.result.value ?? null]);
        }
        await sleep(700);
      }
      const { result: after } = await s('Runtime.evaluate', {
        expression: 'JSON.stringify({cls: window.__shifts.reduce((a,b)=>a+b.value,0), shifts: window.__shifts})',
        returnByValue: true,
      });
      const data = JSON.parse(after.value);
      results.push({ viewport: 'desktop', width: 1440, route: 'interaction', cls: data.cls, shifts: data.shifts, trace });
    }
  }

  ws.close();
  child.kill();

  const lines = ['# Layout-shift probe', '', `Target: ${BASE}`, `Run: ${LABEL}`, ''];
  lines.push('| viewport | route | CLS | shifts | loaded heading |');
  lines.push('| --- | --- | --- | --- | --- |');
  for (const r of results) {
    lines.push(
      `| ${r.viewport} | ${r.route} | ${r.cls.toFixed(4)} | ${r.shifts.length} | ${r.heading ?? '—'} |`,
    );
  }
  lines.push('');
  for (const r of results.filter((x) => x.shifts.length)) {
    lines.push(`## ${r.viewport} · ${r.route} — ${r.cls.toFixed(4)}`);
    for (const sh of r.shifts) {
      const where = sh.sources.map((x) => `${x.node} ${x.from}→${x.to}`).join('; ') || 'no nodes reported';
      lines.push(`- ${sh.t} ms · ${sh.value.toFixed(4)} · ${where}`);
    }
    lines.push('');
  }
  const total = results.reduce((a, b) => a + b.cls, 0);
  lines.push(`Total CLS across routes: ${total.toFixed(4)}`);

  writeFileSync(join(OUT, 'report.md'), lines.join('\n'));
  writeFileSync(join(OUT, 'report.json'), JSON.stringify(results, null, 2));
  console.log(lines.join('\n'));
}

main().catch((e) => {
  console.error('probe failed:', e.message);
  process.exit(1);
});
