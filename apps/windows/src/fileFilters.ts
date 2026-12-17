import type { Entry } from './types';

/** Type filters for the Files list. Folders always stay visible. */
export type FilterKey = 'all' | 'text' | 'docs' | 'media' | 'other';

export const FILTERS: { id: FilterKey; label: string }[] = [
  { id: 'all', label: 'All' },
  { id: 'text', label: 'Text' },
  { id: 'docs', label: 'PDF & Office' },
  { id: 'media', label: 'Media' },
  { id: 'other', label: 'Other' },
];

const TEXT = new Set(['text', 'markdown', 'json', 'xml']);
const DOCUMENTS = new Set(['pdf', 'word', 'spreadsheet', 'presentation', 'rtf']);
const MEDIA = new Set(['image', 'audio', 'video']);

/**
 * A filter answers "what kind of document is this", not "can the editor open
 * it": a PDF is a document even though DocWorkspace hands it to Windows.
 * Folders are never filtered out, so the way back up cannot disappear.
 */
export function matchesFilter(entry: Pick<Entry, 'kind' | 'capability'>, filter: FilterKey): boolean {
  if (filter === 'all' || entry.kind === 'folder') return true;
  if (TEXT.has(entry.capability)) return filter === 'text';
  if (DOCUMENTS.has(entry.capability)) return filter === 'docs';
  if (MEDIA.has(entry.capability)) return filter === 'media';
  return filter === 'other';
}
