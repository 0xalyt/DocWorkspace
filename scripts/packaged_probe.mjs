/**
 * Verify the packaged Windows app, not the dev server.
 *
 * Attaches to the running WebView2 (launched with
 * WEBVIEW2_ADDITIONAL_BROWSER_ARGUMENTS=--remote-debugging-port=9334), then:
 * records console errors and page exceptions, walks every route by hash,
 * checks the heading each route settles on, screenshots each, and reports the
 * document's own facts — URL scheme, asset origin, localStorage keys.
 *
 *   node scripts/packaged_probe.mjs [port] [outDir]
 */
import { writeFileSync, mkdirSync } from 'node:fs';
import { join } from 'node:path';

const PORT = Number(process.argv[2] || 9334);
const OUT = process.argv[3] || 'out/packaged';
const ROUTES = [
  ['overview', '#/overview', 'STUDIO-PC'],
  ['browse', '#/browse', null],
  ['activity', '#/activity', 'Activity'],
  ['devices', '#/devices', 'Devices'],
  ['settings', '#/settings', 'Settings'],
];

const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

const list = await (await fetch(`http://127.0.0.1:${PORT}/json/list`)).json();
const page = list.find((t) => t.type === 'page');
if (!page) throw new Error('no page target on the WebView2 debugging port');

const ws = new WebSocket(page.webSocketDebuggerUrl);
await new Promise((resolve, reject) => {
  ws.addEventListener('open', resolve, { once: true });
  ws.addEventListener('error', reject, { once: true });
});

let id = 0;
const pending = new Map();
const errors = [];
const logs = [];
ws.addEventListener('message', (event) => {
  const msg = JSON.parse(event.data);
  if (msg.id && pending.has(msg.id)) {
    const { resolve, reject } = pending.get(msg.id);
    pending.delete(msg.id);
    msg.error ? reject(new Error(`${msg.error.message}`)) : resolve(msg.result);
    return;
  }
  if (msg.method === 'Runtime.exceptionThrown') {
    errors.push(msg.params.exceptionDetails?.exception?.description || msg.params.exceptionDetails?.text);
  }
  if (msg.method === 'Runtime.consoleAPICalled' && ['error', 'warning'].includes(msg.params.type)) {
    logs.push(`${msg.params.type}: ${msg.params.args.map((a) => a.value ?? a.description ?? a.type).join(' ')}`);
  }
});
const send = (method, params = {}) => {
  const mid = ++id;
  ws.send(JSON.stringify({ id: mid, method, params }));
  return new Promise((resolve, reject) => pending.set(mid, { resolve, reject }));
};
const evaluate = async (expression) => {
  const { result } = await send('Runtime.evaluate', { expression, returnByValue: true, awaitPromise: true });
  return result.value;
};

await send('Runtime.enable');
await send('Page.enable');
await send('Log.enable');

mkdirSync(OUT, { recursive: true });
const facts = await evaluate(`({
  url: location.href,
  origin: location.origin,
  title: document.title,
  heading: document.querySelector('h1')?.textContent || null,
  textLength: document.body.innerText.length,
  buttons: document.querySelectorAll('button').length,
  unnamed: [...document.querySelectorAll('button,a[href]')].filter(
    (el) => !(el.getAttribute('aria-label') || el.textContent.trim() || el.title)
  ).length,
  storage: Object.keys(localStorage),
})`);

const results = [];
for (const [name, hash, expected] of ROUTES) {
  await evaluate(`location.hash = ${JSON.stringify(hash)}`);
  await sleep(1200);
  const state = await evaluate(`({
    hash: location.hash,
    heading: document.querySelector('h1')?.textContent || null,
    rows: document.querySelectorAll('.file-row, .doc-row, .card').length,
    textLength: document.body.innerText.length,
  })`);
  const shot = await send('Page.captureScreenshot', { format: 'png' });
  const path = join(OUT, `${name}.png`);
  writeFileSync(path, Buffer.from(shot.data, 'base64'));
  results.push({ name, hash, expected, ...state, screenshot: path });
  console.log(
    `${name.padEnd(9)} hash=${String(state.hash).padEnd(12)} heading=${String(state.heading).padEnd(18)} rows/cards=${String(state.rows).padStart(3)} text=${String(state.textLength).padStart(5)} ${expected && state.heading === expected ? 'OK' : expected ? 'MISMATCH' : '—'}`,
  );
}

// Restart recovery: after a relaunch, the document must still open with the
// bytes that were saved before the process ended.
await evaluate(`location.hash = '#/browse'`);
await sleep(1200);
const reopen = await evaluate(`(() => {
  const rows = [...document.querySelectorAll('.doc-row, .file-row')];
  const folder = rows.find((r) => r.textContent.trim().startsWith('notes'));
  if (!folder) return 'no notes folder';
  folder.dispatchEvent(new MouseEvent('dblclick', { bubbles: true }));
  return 'entered';
})()`);
await sleep(1400);
const reopened = await evaluate(`(() => {
  const rows = [...document.querySelectorAll('.doc-row, .file-row')];
  const doc = rows.find((r) => r.textContent.includes('field-notes'));
  if (!doc) return 'document not listed after restart';
  doc.dispatchEvent(new MouseEvent('dblclick', { bubbles: true }));
  return 'opened';
})()`);
await sleep(1600);
const content = await evaluate(`(() => {
  const t = document.querySelector('textarea.editor, textarea');
  return t ? t.value : null;
})()`);
console.log(`\nrestart recovery: ${reopen} / ${reopened}`);
console.log(`  editor text: ${content ? JSON.stringify(content.slice(0, 70)) : 'null'}`);
console.log(`  typed line survived: ${content ? content.includes('line two from the packaged app') : false}`);

console.log('\nfacts:', JSON.stringify(facts, null, 2));
console.log(`console errors: ${errors.length}, warnings/errors logged: ${logs.length}`);
for (const line of [...errors, ...logs].slice(0, 10)) console.log('  ' + String(line).slice(0, 200));
ws.close();
