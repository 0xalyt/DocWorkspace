import { describe, expect, it } from 'vitest';
import { FILTERS, matchesFilter } from '../fileFilters';
import type { Entry } from '../types';

function entry(kind: Entry['kind'], capability: string): Pick<Entry, 'kind' | 'capability'> {
  return { kind, capability };
}

describe('file type filters', () => {
  it('keeps folders visible under every filter', () => {
    for (const filter of FILTERS) {
      expect(matchesFilter(entry('folder', 'folder'), filter.id)).toBe(true);
    }
  });

  it('separates editable text from documents and media', () => {
    expect(matchesFilter(entry('file', 'markdown'), 'text')).toBe(true);
    expect(matchesFilter(entry('file', 'markdown'), 'docs')).toBe(false);
    expect(matchesFilter(entry('file', 'pdf'), 'docs')).toBe(true);
    expect(matchesFilter(entry('file', 'spreadsheet'), 'docs')).toBe(true);
    expect(matchesFilter(entry('file', 'presentation'), 'docs')).toBe(true);
    expect(matchesFilter(entry('file', 'pdf'), 'text')).toBe(false);
    expect(matchesFilter(entry('file', 'image'), 'media')).toBe(true);
    expect(matchesFilter(entry('file', 'video'), 'docs')).toBe(false);
  });

  it('places unknown formats under Other instead of hiding them', () => {
    expect(matchesFilter(entry('file', 'binary'), 'other')).toBe(true);
    expect(matchesFilter(entry('file', 'binary'), 'all')).toBe(true);
    expect(matchesFilter(entry('file', 'binary'), 'media')).toBe(false);
  });

  it('has one All option and no duplicate labels', () => {
    expect(FILTERS[0].id).toBe('all');
    expect(new Set(FILTERS.map((item) => item.label)).size).toBe(FILTERS.length);
  });
});
