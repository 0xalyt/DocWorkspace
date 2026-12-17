import { describe, expect, it } from 'vitest';
import { indexStateFingerprint } from '../freshness';

describe('indexStateFingerprint', () => {
  const state = {
    root_id: 'root-1',
    files: 3,
    updated_at: 1234,
    bytes: 99,
    revision_sum: 8,
    mtime_sum: 4321,
    epoch: 17,
  };

  it('changes when any indexed aggregate changes', () => {
    const base = indexStateFingerprint(state);
    expect(indexStateFingerprint({ ...state })).toBe(base);
    expect(indexStateFingerprint({ ...state, files: 4 })).not.toBe(base);
    expect(indexStateFingerprint({ ...state, updated_at: 1235 })).not.toBe(base);
    expect(indexStateFingerprint({ ...state, bytes: 100 })).not.toBe(base);
    expect(indexStateFingerprint({ ...state, revision_sum: 9 })).not.toBe(base);
    expect(indexStateFingerprint({ ...state, mtime_sum: 4322 })).not.toBe(base);
    expect(indexStateFingerprint({ ...state, epoch: 18 })).not.toBe(base);
  });

  it('does not include the root id because callers scope the poller by root', () => {
    expect(indexStateFingerprint({ ...state, root_id: 'root-2' })).toBe(
      indexStateFingerprint(state),
    );
  });
});
