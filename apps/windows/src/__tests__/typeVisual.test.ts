import { describe, expect, it } from 'vitest';
import { typeVisualFor } from '../typeVisual';

describe('typeVisualFor', () => {
  it('folders are places, not formats', () => {
    expect(typeVisualFor('anything.pdf', 'pdf', true).family).toBe('folder');
  });

  it('capability wins over extension', () => {
    expect(typeVisualFor('budget.xlsx', 'spreadsheet', false).family).toBe('sheet');
    expect(typeVisualFor('deck.pptx', 'presentation', false).family).toBe('slides');
    expect(typeVisualFor('letter.docx', 'word', false).family).toBe('doc');
  });

  it('extension is the fallback when no capability rides along', () => {
    expect(typeVisualFor('packed.zip', '', false)).toMatchObject({ family: 'archive', icon: 'type-archive' });
    expect(typeVisualFor('script.py', '', false).family).toBe('code');
    expect(typeVisualFor('photo.heic', '', false).family).toBe('image');
    expect(typeVisualFor('song.flac', '', false).family).toBe('media');
    expect(typeVisualFor('contract.pdf', '', false).family).toBe('pdf');
  });

  it('the truly unknown stays quiet', () => {
    expect(typeVisualFor('fixture.bin', 'binary', false).family).toBe('other');
  });

  it('shape and color always arrive together', () => {
    // Every family has its own glyph, so the signal never depends on hue alone.
    const families = new Map<string, string>();
    for (const probe of ['a.pdf', 'a.docx', 'a.xlsx', 'a.pptx', 'a.png', 'a.mp3', 'a.py', 'a.zip']) {
      const v = typeVisualFor(probe, '', false);
      families.set(v.family, v.icon);
    }
    expect(new Set(families.values()).size).toBe(families.size);
  });
});
