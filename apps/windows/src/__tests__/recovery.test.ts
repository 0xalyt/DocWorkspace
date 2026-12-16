import { describe, expect, it } from 'vitest';
import { canPreviewRecovery, snapshotEligible, SNAPSHOT_MAX_BYTES } from '../recovery';

describe('recovery rules', () => {
  it('promises snapshots for empty and non-empty files within the host cap', () => {
    expect(snapshotEligible(0)).toBe(true);
    expect(snapshotEligible(1)).toBe(true);
    expect(snapshotEligible(SNAPSHOT_MAX_BYTES)).toBe(true);
    expect(snapshotEligible(SNAPSHOT_MAX_BYTES + 1)).toBe(false);
  });

  it('offers text previews only for plausible text formats', () => {
    expect(canPreviewRecovery('notes.md')).toBe(true);
    expect(canPreviewRecovery('ledger.csv')).toBe(true);
    expect(canPreviewRecovery('photo.png')).toBe(false);
    expect(canPreviewRecovery('archive.zip')).toBe(false);
  });
});
