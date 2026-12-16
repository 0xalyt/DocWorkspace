import { describe, expect, it } from 'vitest';
import { formatBytes, fileKind, routeKind, saveStatusLabel, shortFingerprint, textStats, timeAgo } from '../format';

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


  it('classifies routes without treating them as identity', () => {
    expect(routeKind('https://192.168.1.20:47821')).toBe('local');
    expect(routeKind('https://100.64.1.2:47821')).toBe('private');
    expect(routeKind('https://garv-pc.tailnet.ts.net:47821')).toBe('private');
    expect(routeKind('https://pc.example.com:47821')).toBe('custom');
    expect(routeKind('https://10.8.0.2:47821')).toBe('local');
    expect(routeKind('https://10.8.0.2:47821', 'wg0')).toBe('private');
  });

  it('counts words and lines without splitting the document', () => {
    expect(textStats('')).toEqual({ words: 0, lines: 0 });
    expect(textStats('one')).toEqual({ words: 1, lines: 1 });
    expect(textStats('one two\nthree\tfour')).toEqual({ words: 4, lines: 2 });
    expect(textStats('  spaced\n\n  out  ')).toEqual({ words: 2, lines: 3 });
  });
});
