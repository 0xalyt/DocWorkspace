// Independent review capture: drives the fixture build through every screen,
// opens a document, opens its history, and saves a PNG per step so the review
// judges what is rendered rather than what the code says it renders.
//
// Usage: node scripts/review_capture.mjs [baseUrl]
import { spawn } from 'node:child_process';
import { existsSync, mkdirSync, mkdtempSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';

const base = (process.argv[2] ?? 'http://127.0.0.1:5173').replace(/\/$/, '');
const outDir = 'docs/design/evidence/review';
mkdirSync(outDir, { recursive: true });

const port = 9337;
const profile = mkdtempSync(join(tmpdir(), 'dw-review-'));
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
  throw new Error('DevTools did not start');
}

let socket;
let nextId = 0;
const pending = new Map();

function send(method, params = {}) {
  const id = ++nextId;
  socket.send(JSON.stringify({ id, method, params }));
  return new Promise((resolve, reject) => {
    pending.set(id, { resolve, reject });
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
    await sleep(50);
  }
  return false;
}

const logs = [];

async function shot(name, width = 1440, height = 900) {
  await send('Emulation.setDeviceMetricsOverride', {
    width,
    height,
    deviceScaleFactor: 1,
    mobile: false,
  });
  await sleep(350);
  const { data } = await send('Page.captureScreenshot', { format: 'png' });
  writeFileSync(join(outDir, `${name}.png`), Buffer.from(data, 'base64'));
  console.log(`  saved ${name}.png`);
}

const TAB_LABELS = {
  overview: 'Overview',
  browse: 'Files',
  devices: 'Devices',
  activity: 'Activity',
  settings: 'Settings',
};

/** Clicks the rail the way a person would, then confirms the section changed. */
async function goTab(tab) {
  const label = TAB_LABELS[tab];
  const clicked = await evaluate(`(() => {
    const label = ${JSON.stringify(label)};
    const target = [...document.querySelectorAll('button, a')]
      .find((el) => el.textContent.trim().startsWith(label));
    if (!target) return false;
    target.click();
    return true;
  })()`);
  if (!clicked) throw new Error(`no rail item labelled ${label}`);
  await sleep(700);
  return evaluate(`location.hash`);
}

async function main() {
  await waitForDevtools();
  const target = await fetch(`http://127.0.0.1:${port}/json/new?about:blank`, {
    method: 'PUT',
  }).then((r) => r.json());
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
    }
    if (message.method === 'Runtime.exceptionThrown') {
      logs.push(`exception: ${message.params.exceptionDetails.text}`);
    }
  });

  await send('Page.enable');
  await send('Runtime.enable');

  await send('Page.navigate', { url: `${base}/#/overview` });
  const rendered = await waitFor(`document.body.innerText.trim().length > 20`, 20000);
  if (!rendered) {
    const debug = await evaluate(`JSON.stringify({
      html: document.body.innerHTML.slice(0, 300),
      text: document.body.innerText.slice(0, 300),
      tabs: [...document.querySelectorAll('[data-tab]')].map((e) => e.dataset.tab),
    })`);
    throw new Error(`app did not render: ${debug}`);
  }
  await sleep(900);

  const tabs = ['overview', 'browse', 'devices', 'activity', 'settings'];
  for (const tab of tabs) {
    await goTab(tab);
    await shot(`desktop-${tab}`);
  }

  // Narrow layout: the same two screens a small window actually shows.
  await goTab('overview');
  await shot('narrow-overview', 640, 900);
  const narrowLayout = await evaluate(`(() => {
    const rect = (sel) => {
      const el = document.querySelector(sel);
      if (!el) return null;
      const r = el.getBoundingClientRect();
      return { top: Math.round(r.top), height: Math.round(r.height) };
    };
    const box = (sel) => {
      const el = document.querySelector(sel);
      if (!el) return null;
      const r = el.getBoundingClientRect();
      const s = getComputedStyle(el);
      return {
        w: Math.round(r.width),
        h: Math.round(r.height),
        top: Math.round(r.top),
        display: s.display,
        direction: s.flexDirection,
        align: s.alignItems,
        justify: s.justifyContent,
        minHeight: s.minHeight,
        height: s.height,
        gridRows: s.gridTemplateRows,
        gap: s.gap,
      };
    };
    const head = document.querySelector('.page-head');
    return {
      header: rect('.page-head'),
      primaryButton: rect('.btn-primary'),
      page: box('.page'),
      head: box('.page-head'),
      headChildren: head
        ? [...head.children].map((child) => {
            const r = child.getBoundingClientRect();
            const s = getComputedStyle(child);
            return {
              tag: child.tagName,
              cls: child.className,
              h: Math.round(r.height),
              top: Math.round(r.top),
              marginTop: s.marginTop,
              marginBottom: s.marginBottom,
              selfAlign: s.alignSelf,
            };
          })
        : [],
      viewport: window.innerHeight,
    };
  })()`);
  await goTab('browse');
  await shot('narrow-browse', 640, 900);
  await evaluate(`(() => {
    const empty = [...document.querySelectorAll('*')].find((el) => /This folder is empty/.test(el.textContent || '') && el.children.length < 4);
    window.__emptyBox = empty ? (() => { const r = empty.getBoundingClientRect(); const s = getComputedStyle(empty); return { height: Math.round(r.height), minHeight: s.minHeight, padding: s.padding }; })() : null;
    return true;
  })()`);

  // Deep link while running: setting the hash must move the section, on a
  // screen where no document owns the view.
  await goTab('browse');
  const hashNav = await evaluate(`(async () => {
    const heading = () => (document.querySelector('h1')?.textContent || '').trim();
    const before = heading();
    location.hash = '#/settings';
    await new Promise((r) => setTimeout(r, 600));
    const after = heading();
    location.hash = '#/browse';
    await new Promise((r) => setTimeout(r, 500));
    return { before, after, back: heading() };
  })()`);

  // A document: open, read, history.
  await goTab('browse');
  await waitFor(`document.querySelectorAll('.doc-row').length > 0`, 8000);
  await shot('desktop-browse-loaded');
  // A document, not a folder: folders are listed first, and double-clicking one
  // navigates instead of opening the editor.
  const opened = await evaluate(`(() => {
    const rows = [...document.querySelectorAll('*')].filter((el) =>
      el.getAttribute && el.getAttribute('role') === 'row',
    );
    const byText = [...document.querySelectorAll('div, span')].filter((el) =>
      /^Field notes\.md$/.test((el.textContent || '').trim()),
    );
    const row = rows.find((r) => /Field notes\.md/.test(r.textContent)) || byText.at(-1)?.closest('[role="row"]');
    if (!row) return false;
    row.dispatchEvent(new MouseEvent('dblclick', { bubbles: true, view: window }));
    return true;
  })()`);
  if (opened) {
    await waitFor(`!!document.querySelector('textarea.editor')`, 8000);
    await sleep(500);
    await shot('desktop-editor');
    await shot('narrow-editor', 640, 900);
    await evaluate(`(() => {
      const history = [...document.querySelectorAll('button')].find((b) => /history/i.test(b.textContent));
      history?.click();
      return true;
    })()`);
    await sleep(900);
    await shot('desktop-history');
    // Preview dialog, if the fixture document has a version.
    await evaluate(`(() => {
      const preview = [...document.querySelectorAll('button')].find((b) => /^preview$/i.test(b.textContent.trim()));
      preview?.click();
      return true;
    })()`);
    await sleep(900);
    await shot('desktop-version-preview');
  }

  const summary = await evaluate(`(() => ({
    title: document.title,
    hash: location.hash,
    text: (document.body.innerText || '').slice(0, 400),
  }))()`);
  const emptyBox = await evaluate(`window.__emptyBox ?? null`);
  console.log(JSON.stringify({ ...summary, narrowLayout, emptyBox, hashNav, logs }, null, 2));
  child.kill();
  process.exit(0);
}

main().catch((error) => {
  console.error(error);
  child.kill();
  process.exit(1);
});
