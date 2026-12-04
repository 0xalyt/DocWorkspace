import { describe, expect, it } from 'vitest';
import { formatBytes, fileKind, saveStatusLabel, shortFingerprint, textStats, timeAgo } from '../format';

describe('format helpers', () => {
  it('formats byte sizes', () => {
    expect(formatBytes(0)).toBe('0 B');
    expect(formatBytes(900)).toBe('900 B');
    expect(formatBytes(2048)).toBe('2.0 KB');
    expect(formatBytes(5 * 1024 * 1024)).toBe('5.0 MB');
  });

  it('describes save outcomes without overstating success', () => {
    expect(saveStatusLabel('APPLIED')).toBe('Saved on PC');
    expect(saveStatusLabel('CONFLICT')).toContain('Conflict');
    expect(saveStatusLabel('IN_PROGRESS')).not.toContain('Saved');
  });

  it('shortens fingerprints symmetrically', () => {
    const fp = 'abcdef0123456789abcdef0123456789abcdef0123456789abcdef0123456789';
    const short = shortFingerprint(fp);
    expect(short.startsWith('ABCDEF01')).toBe(true);
    expect(short.endsWith(fp.slice(-8).toUpperCase())).toBe(true);
    expect(short.length).toBeLessThan(fp.length);
  });

  it('derives file kinds', () => {
    expect(fileKind('notes.md')).toBe('md');
    expect(fileKind('README')).toBe('file');
  });

  it('uses relative time labels', () => {
    expect(timeAgo(null)).toBe('never');
    expect(timeAgo(Date.now())).toBe('just now');
  });

  it('counts words and lines without splitting the document', () => {
    expect(textStats('')).toEqual({ words: 0, lines: 0 });
    expect(textStats('one')).toEqual({ words: 1, lines: 1 });
    expect(textStats('one two\nthree\tfour')).toEqual({ words: 4, lines: 2 });
    expect(textStats('  spaced\n\n  out  ')).toEqual({ words: 2, lines: 3 });
  });
});
