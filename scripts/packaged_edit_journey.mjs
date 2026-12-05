/**
 * The packaged-app journey: open a document in the real window, type, save with
 * Ctrl+S, then verify the bytes on disk and that history recorded a version.
 *
 * Nothing here trusts a UI message. The save is judged by reading the file from
 * Node, and history is judged by asking the host's own database through the UI.
 *
 *   node scripts/packaged_edit_journey.mjs <port> <workspaceRoot> <fileName>
 */
import { readFileSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import { createHash } from 'node:crypto';

const PORT = Number(process.argv[2] || 9334);
const ROOT = process.argv[3];
const FILE = process.argv[4] || 'notes/field-notes.md';
const TARGET = join(ROOT, FILE);
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

const list = await (await fetch(`http://127.0.0.1:${PORT}/json/list`)).json();
const page = list.find((t) => t.type === 'page');
const ws = new WebSocket(page.webSocketDebuggerUrl);
await new Promise((r) => ws.addEventListener('open', r, { once: true }));

let id = 0;
const pending = new Map();
const errors = [];
ws.addEventListener('message', (event) => {
  const msg = JSON.parse(event.data);
  if (msg.id && pending.has(msg.id)) {
    const { resolve, reject } = pending.get(msg.id);
    pending.delete(msg.id);
    msg.error ? reject(new Error(msg.error.message)) : resolve(msg.result);
    return;
  }
  if (msg.method === 'Runtime.exceptionThrown') {
    errors.push(msg.params.exceptionDetails?.exception?.description || msg.params.exceptionDetails?.text);
  }
});
const send = (method, params = {}) => {
  const mid = ++id;
  ws.send(JSON.stringify({ id: mid, method, params }));
  return new Promise((resolve, reject) => pending.set(mid, { resolve, reject }));
};
const evaluate = async (expression) => {
  const { result, exceptionDetails } = await send('Runtime.evaluate', {
    expression,
    returnByValue: true,
    awaitPromise: true,
  });
  if (exceptionDetails) throw new Error(exceptionDetails.text + ': ' + (exceptionDetails.exception?.description || ''));
  return result.value;
};
const step = (name, result) => console.log(`${name.padEnd(26)} ${result}`);

await send('Runtime.enable');
await send('Page.enable');

const sha = (path) => createHash('sha256').update(readFileSync(path)).digest('hex').slice(0, 16);
const before = sha(TARGET);
step('file sha256 before', before);

// Files section, then open the document by double-click, as a person would.
await evaluate(`location.hash = '#/browse'`);
await sleep(1200);
// The document lives one folder down, so descend the way a person does.
const entered = await evaluate(`(() => {
  const rows = [...document.querySelectorAll('.doc-row, .file-row')];
  const folder = rows.find((r) => r.textContent.trim().startsWith('notes'));
  if (!folder) return 'no notes folder: ' + rows.map((r) => r.textContent.trim().slice(0, 24)).join(' | ');
  folder.dispatchEvent(new MouseEvent('dblclick', { bubbles: true }));
  return 'dblclick folder';
})()`);
step('enter notes folder', entered);
await sleep(1400);

const opened = await evaluate(`(() => {
  const rows = [...document.querySelectorAll('.doc-row, .file-row')];
  const name = ${JSON.stringify(FILE.split('/').pop())};
  const row = rows.find((r) => r.textContent.includes(name.replace('.md', '')));
  if (!row) return 'row not found: ' + rows.map((r) => r.textContent.trim().slice(0, 24)).join(' | ');
  row.dispatchEvent(new MouseEvent('dblclick', { bubbles: true }));
  return 'dblclick ' + row.className;
})()`);
step('open document', opened);
await sleep(1600);

const editor = await evaluate(`(() => {
  const t = document.querySelector('textarea.editor, textarea');
  if (!t) return { ok: false, hint: document.body.innerText.slice(0, 200) };
  return { ok: true, value: t.value, heading: document.querySelector('h1')?.textContent || null };
})()`);
step('editor state', JSON.stringify(editor).slice(0, 200));

// Real typing, not `value =`: a controlled React textarea ignores a value set
// from outside its own tracker, so the editor would never see the edit and the
// save would legitimately write unchanged bytes. That made the first attempt at
// this test prove nothing.
const marker = `\nline two from the packaged app\n`;
await evaluate(`(() => {
  const t = document.querySelector('textarea.editor, textarea');
  t.focus();
  t.setSelectionRange(t.value.length, t.value.length);
  return t.value.length;
})()`);
await send('Input.insertText', { text: marker });
await sleep(500);
step('editor value after typing', JSON.stringify(await evaluate(
  `document.querySelector('textarea.editor, textarea').value.slice(-46)`,
)));
const dirty = await evaluate(`document.body.innerText.includes('Unsaved') || document.body.innerText.includes('not saved')`);
step('dirty indicator', String(dirty));

// Ctrl+S through real key events, not a synthetic click on Save.
for (const type of ['keyDown', 'keyUp']) {
  await send('Input.dispatchKeyEvent', {
    type,
    modifiers: 2,
    key: 's',
    code: 'KeyS',
    windowsVirtualKeyCode: 83,
    nativeVirtualKeyCode: 83,
    text: type === 'keyDown' ? 's' : undefined,
  });
}
await sleep(1800);

const after = sha(TARGET);
const savedText = readFileSync(TARGET, 'utf8');
step('file sha256 after', after);
step('changed on disk', String(before !== after));
step('contains typed line', String(savedText.includes('line two from the packaged app')));
step('save indicator', await evaluate(`(() => {
  const lines = [...document.querySelectorAll('p, span, div')].map((n) => n.textContent.trim()).filter(Boolean);
  return lines.find((t) => /saved|saving|not saved/i.test(t) && t.length < 60) || 'no indicator found';
})()`));

// History: open the panel and read the versions the host reports.
const history = await evaluate(`(() => {
  const b = [...document.querySelectorAll('button')].find((x) => /^history$/i.test(x.textContent.trim()));
  if (!b) return 'no History button';
  b.click();
  return 'clicked';
})()`);
step('open history', history);
await sleep(1200);
step('history rows', await evaluate(`(() => {
  const dialog = document.querySelector('[role=dialog], .dialog');
  const text = dialog ? dialog.innerText : document.body.innerText;
  const rows = (text.match(/v\\d+/g) || []).length;
  return rows + ' version markers';
})()`));

// Activity should record the save as a host-side event.
await evaluate(`location.hash = '#/activity'`);
await sleep(1200);
step('activity mentions file', String(await evaluate(`document.body.innerText.includes('field-notes')`)));

console.log(`page exceptions: ${errors.length}`);
for (const e of errors.slice(0, 5)) console.log('  ' + String(e).slice(0, 200));
ws.close();
