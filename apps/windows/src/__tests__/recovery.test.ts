import { describe, expect, it } from 'vitest';
import { canPreviewRecovery } from '../recovery';

describe('recovery rules', () => {
  it('offers text previews only for plausible text formats', () => {
    expect(canPreviewRecovery('notes.md')).toBe(true);
    expect(canPreviewRecovery('ledger.csv')).toBe(true);
    expect(canPreviewRecovery('photo.png')).toBe(false);
    expect(canPreviewRecovery('archive.zip')).toBe(false);
  });
});
