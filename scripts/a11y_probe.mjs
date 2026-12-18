// Headless accessibility probe for the production-shaped fixture build.
//
// Usage: node scripts/a11y_probe.mjs <url> [label]
// Checks accessible names, target sizes, contrast, reduced motion, keyboard
// focus in the unsaved-changes dialog and a 200%-equivalent narrow layout.
import { spawn } from 'node:child_process';
import { existsSync, mkdtempSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { delimiter, join } from 'node:path';

const url = process.argv[2];
if (!url) throw new Error('usage: node scripts/a11y_probe.mjs <url>');
const label = process.argv[3] ?? 'audit';
const port = 9335;
const profile = mkdtempSync(join(tmpdir(), 'dw-a11y-'));
const onPath = (command) => (process.env.PATH ?? '')
  .split(delimiter)
  .map((dir) => join(dir, command))
  .find((candidate) => existsSync(candidate));
const chrome = process.env.CHROME_BIN ?? [
  'C:/Program Files/Google/Chrome/Application/chrome.exe',
  'C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe',
  '/usr/bin/google-chrome',
  '/usr/bin/chromium',
  '/usr/bin/chromium-browser',
  '/opt/google/chrome/chrome',
  '/Applications/Google Chrome.app/Contents/MacOS/Google Chrome',
].find((candidate) => existsSync(candidate)) ??
  onPath('google-chrome') ?? onPath('chrome') ?? onPath('chromium');
if (!chrome) throw new Error('Chrome/Edge was not found; set CHROME_BIN');
const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms));

const child = spawn(chrome, [
  '--headless=new',
  '--disable-gpu',
  '--no-first-run',
  '--no-default-browser-check',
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
  const result = await send('Runtime.evaluate', { expression, awaitPromise: true, returnByValue: true });
  if (result.exceptionDetails) {
    throw new Error(result.exceptionDetails.exception?.description ?? result.exceptionDetails.text);
  }
  return result.result?.value;
}

async function waitFor(expression, timeoutMs = 8000) {
  const started = Date.now();
  while (Date.now() - started < timeoutMs) {
    if (await evaluate(expression)) return true;
    await sleep(40);
  }
  return false;
}

const auditExpression = `(() => {
  const visible = (el) => {
    const style = getComputedStyle(el);
    const rect = el.getBoundingClientRect();
    return rect.width > 0 && rect.height > 0 && style.visibility !== 'hidden' && style.display !== 'none';
  };
  const nameOf = (el) => (el.getAttribute('aria-label') || el.getAttribute('title') || el.innerText || el.value || '').trim().replace(/\\s+/g, ' ');
  const tabbable = [...document.querySelectorAll('button, a[href], input, select, textarea, [tabindex]:not([tabindex="-1"])')].filter(visible);
  const unnamed = tabbable.filter((el) => !nameOf(el)).map((el) => ({ tag: el.tagName, cls: el.className, html: el.outerHTML.slice(0, 120) }));
  const small = tabbable
    .map((el) => ({ name: nameOf(el).slice(0, 48), w: Math.round(el.getBoundingClientRect().width), h: Math.round(el.getBoundingClientRect().height), tag: el.tagName }))
    .filter((item) => item.w < 24 || item.h < 24);

  const parse = (text) => {
    const nums = (text.match(/[\\d.]+/g) || []).map(Number);
    return { r: nums[0] || 0, g: nums[1] || 0, b: nums[2] || 0, a: nums.length > 3 ? nums[3] : 1 };
  };
  const lum = ({ r, g, b }) => {
    const f = (v) => { v /= 255; return v <= 0.03928 ? v / 12.92 : ((v + 0.055) / 1.055) ** 2.4; };
    return 0.2126 * f(r) + 0.7152 * f(g) + 0.0722 * f(b);
  };
  const ratio = (a, b) => { const x = lum(a); const y = lum(b); return (Math.max(x, y) + 0.05) / (Math.min(x, y) + 0.05); };
  const background = (el) => {
    let node = el;
    while (node) {
      const bg = parse(getComputedStyle(node).backgroundColor);
      if (bg.a >= 0.99) return bg;
      node = node.parentElement;
    }
    return { r: 10, g: 12, b: 16, a: 1 };
  };
  const contrast = [];
  for (const el of document.querySelectorAll('body *')) {
    if (!visible(el)) continue;
    const ownText = [...el.childNodes].filter((n) => n.nodeType === 3).map((n) => n.textContent).join(' ').trim();
    if (!ownText) continue;
    const style = getComputedStyle(el);
    if (Number(style.opacity) < 0.99) continue;
    const fg = parse(style.color);
    const bg = background(el);
    const size = Number.parseFloat(style.fontSize);
    const bold = Number(style.fontWeight) >= 600;
    const need = size >= 24 || (bold && size >= 18.66) ? 3 : 4.5;
    const r = ratio(fg, bg);
    if (r + 0.01 < need) {
      contrast.push({ text: ownText.replace(/\\s+/g, ' ').slice(0, 60), ratio: Math.round(r * 100) / 100, need, px: Math.round(size), color: style.color, bg: 'rgb(' + bg.r + ',' + bg.g + ',' + bg.b + ')' });
    }
  }
  return { unnamed, small, contrast, tabbable: tabbable.map((el) => nameOf(el).slice(0, 44)).slice(0, 40), headings: [...document.querySelectorAll('h1,h2,h3')].filter(visible).map((h) => h.tagName + ' ' + h.innerText.trim().slice(0, 50)) };
})()`;

async function main() {
  await waitForDevtools();
  const target = await fetch(`http://127.0.0.1:${port}/json/new?about:blank`, { method: 'PUT' }).then((r) => r.json());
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
  });

  await send('Page.enable');
  await send('Runtime.enable');
  await send('Accessibility.enable');
  await send('Emulation.setDeviceMetricsOverride', { width: 1280, height: 900, deviceScaleFactor: 1, mobile: false });
  await send('Page.navigate', { url });
  if (!(await waitFor(`!!document.querySelector('[data-tab="browse"]')`))) throw new Error('app did not render');
  await sleep(400);
  await evaluate(`document.querySelector('[data-tab="browse"]').click(); true`);
  await waitFor(`document.querySelectorAll('.doc-row').length > 0`);
  await sleep(250);

  const result = { label, url };
  result.files = await evaluate(auditExpression);
  const ax = await send('Accessibility.getFullAXTree');
  result.axInteractiveWithoutName = ax.nodes
    .filter((node) => ['button', 'link', 'textbox', 'combobox', 'checkbox', 'tab'].includes(node.role?.value) && !node.ignored)
    .filter((node) => !(node.name?.value || '').trim())
    .map((node) => node.role.value)
    .slice(0, 30);

  await send('Emulation.setEmulatedMedia', { features: [{ name: 'prefers-reduced-motion', value: 'reduce' }] });
  result.reducedMotion = await evaluate(`(() => {
    const row = document.querySelector('.doc-row');
    const rail = document.querySelector('.rail-item');
    const s = getComputedStyle(row);
    const r = getComputedStyle(rail);
    return { rowAnimation: s.animationName, rowDuration: s.animationDuration, railTransition: r.transitionDuration };
  })()`);

  // Unsaved-changes dialog: role, name, initial focus, Escape and focus return.
  await evaluate(`(() => {
    const row = [...document.querySelectorAll('.doc-row')].find((r) => r.textContent.includes('Field notes.md'));
    row.dispatchEvent(new MouseEvent('dblclick', { bubbles: true, view: window }));
    return true;
  })()`);
  await waitFor(`!!document.querySelector('textarea.editor')`);
  const dialog = await evaluate(`(async () => {
    const ta = document.querySelector('textarea.editor');
    const setter = Object.getOwnPropertyDescriptor(HTMLTextAreaElement.prototype, 'value').set;
    setter.call(ta, ta.value + 'x');
    ta.dispatchEvent(new Event('input', { bubbles: true }));
    await new Promise((r) => setTimeout(r, 60));
    const openedFrom = document.activeElement;
    document.querySelector('[data-tab="overview"]').click();
    await new Promise((r) => setTimeout(r, 100));
    const node = document.querySelector('[role="alertdialog"]');
    const beforeEscape = {
      present: !!node,
      ariaModal: node?.getAttribute('aria-modal') ?? null,
      labelledBy: node?.getAttribute('aria-labelledby') ?? null,
      title: node?.querySelector('h2')?.innerText ?? null,
      focused: document.activeElement?.innerText?.trim() ?? null,
    };
    window.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true }));
    await new Promise((r) => setTimeout(r, 120));
    return { ...beforeEscape, closedByEscape: !document.querySelector('[role="alertdialog"]'), focusReturned: document.activeElement === openedFrom };
  })()`);
  result.unsavedDialog = dialog;

  await send('Emulation.setDeviceMetricsOverride', { width: 640, height: 900, deviceScaleFactor: 1, mobile: false });
  await sleep(250);
  result.narrow = await evaluate(`({
    width: innerWidth,
    scrollWidth: document.documentElement.scrollWidth,
    overflowX: document.documentElement.scrollWidth > document.documentElement.clientWidth + 1,
    railVisible: !!document.querySelector('.rail')?.getBoundingClientRect().width,
  })`);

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
