import type { IndexState } from './types';

/**
 * Compact comparison key for the host's indexed-state aggregate. The values
 * are deliberately explicit: adding a field server-side must not silently
 * change what freshness means here.
 */
export function indexStateFingerprint(state: IndexState): string {
  return [
    state.files,
    state.updated_at,
    state.bytes,
    state.revision_sum,
    state.mtime_sum,
    state.epoch ?? 0,
  ].join(':');
}
