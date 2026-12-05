export function plural(count: number, singular: string, pluralForm = `${singular}s`): string {
  return `${count} ${count === 1 ? singular : pluralForm}`;
}

export function formatBytes(bytes: number): string {
  if (!Number.isFinite(bytes) || bytes < 0) return '—';
  if (bytes < 1024) return `${bytes} B`;
  const units = ['KB', 'MB', 'GB', 'TB'];
  let value = bytes / 1024;
  let unit = 0;
  while (value >= 1024 && unit < units.length - 1) {
    value /= 1024;
    unit += 1;
  }
  return `${value < 10 ? value.toFixed(1) : Math.round(value)} ${units[unit]}`;
}

/**
 * Word and line counts in one allocation-free pass. The previous implementation
 * created a 200k-element array on every keystroke. Counts match the visible
 * convention: whitespace separates words, and an empty document has no lines.
 */
export function textStats(text: string): { words: number; lines: number } {
  if (!text) return { words: 0, lines: 0 };
  let words = 0;
  let lines = 1;
  let inWord = false;
  for (let i = 0; i < text.length; i += 1) {
    const ch = text.charCodeAt(i);
    if (ch === 10) lines += 1;
    const separator = ch === 32 || ch === 9 || ch === 10 || ch === 13 || ch === 12 || ch === 11;
    if (separator) {
      inWord = false;
    } else if (!inWord) {
      words += 1;
      inWord = true;
    }
  }
  return { words, lines };
}

export function formatTime(ms: number | null | undefined): string {
  if (!ms) return 'Never';
  const date = new Date(ms);
  return date.toLocaleString(undefined, {
    month: 'short',
    day: 'numeric',
    hour: '2-digit',
    minute: '2-digit',
  });
}

export function timeAgo(ms: number | null | undefined): string {
  if (!ms) return 'never';
  const seconds = Math.max(0, Math.round((Date.now() - ms) / 1000));
  if (seconds < 45) return 'just now';
  if (seconds < 90) return 'a minute ago';
  const minutes = Math.round(seconds / 60);
  if (minutes < 60) return `${minutes} min ago`;
  const hours = Math.round(minutes / 60);
  if (hours < 24) return `${hours} h ago`;
  const days = Math.round(hours / 24);
  return `${days} d ago`;
}

export function shortFingerprint(fingerprint: string): string {
  if (!fingerprint) return '—';
  return fingerprint.slice(0, 8).toUpperCase() + ' · ' + fingerprint.slice(-8).toUpperCase();
}

export function fileKind(name: string): string {
  const dot = name.lastIndexOf('.');
  if (dot <= 0) return 'file';
  return name.slice(dot + 1).toLowerCase();
}

/**
 * The chip that stands where a row's file icon used to: the format, not the
 * file. Three or four characters, so a mixed list scans by shape before any
 * word is read.
 */
const FILE_CHIPS: Record<string, string> = {
  markdown: 'MD',
  txt: 'TXT',
  json: 'JSON',
  csv: 'CSV',
  doc: 'DOC',
  docx: 'DOC',
  xls: 'XLS',
  xlsx: 'XLS',
  ppt: 'PPT',
  pptx: 'PPT',
  png: 'IMG',
  jpg: 'IMG',
  jpeg: 'IMG',
  gif: 'IMG',
  webp: 'IMG',
  heic: 'IMG',
  svg: 'SVG',
  mp4: 'VID',
  mov: 'VID',
  mp3: 'AUD',
  wav: 'AUD',
};

export function fileChip(name: string): string {
  const kind = fileKind(name);
  if (kind === 'file') return 'FILE';
  return FILE_CHIPS[kind] ?? kind.slice(0, 4).toUpperCase();
}

export function saveStatusLabel(status: string): string {
  switch (status) {
    case 'APPLIED':
      return 'Saved on PC';
    case 'CONFLICT':
      return 'Conflict — both versions kept';
    case 'REJECTED':
      return 'Not saved';
    case 'IN_PROGRESS':
      return 'Still saving…';
    default:
      return status;
  }
}
