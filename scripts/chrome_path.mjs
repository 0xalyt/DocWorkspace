// Locate a Chromium-family browser without assuming the development machine's OS.
import { existsSync } from 'node:fs';
import { delimiter, join } from 'node:path';

const onPath = (command) => (process.env.PATH ?? '')
  .split(delimiter)
  .filter(Boolean)
  .map((dir) => join(dir, command))
  .find((candidate) => existsSync(candidate));

export function findChrome() {
  const found = process.env.CHROME_BIN ?? [
    'C:/Program Files/Google/Chrome/Application/chrome.exe',
    'C:/Program Files (x86)/Google/Chrome/Application/chrome.exe',
    'C:/Program Files/Microsoft/Edge/Application/msedge.exe',
    'C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe',
    '/usr/bin/google-chrome',
    '/usr/bin/chromium',
    '/usr/bin/chromium-browser',
    '/opt/google/chrome/chrome',
    '/Applications/Google Chrome.app/Contents/MacOS/Google Chrome',
  ].find((candidate) => existsSync(candidate)) ??
    onPath('google-chrome') ?? onPath('chrome') ?? onPath('chromium') ?? onPath('msedge');
  if (!found) throw new Error('Chrome/Edge/Chromium was not found; set CHROME_BIN');
  return found;
}
