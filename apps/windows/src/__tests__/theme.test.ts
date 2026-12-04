import { beforeEach, describe, expect, it, vi } from 'vitest';
import { getAppearance, resolved, setAppearance } from '../theme';

const store = new Map<string, string>();

beforeEach(() => {
  store.clear();
  vi.stubGlobal('localStorage', {
    getItem: (key: string) => store.get(key) ?? null,
    setItem: (key: string, value: string) => void store.set(key, value),
    removeItem: (key: string) => void store.delete(key),
  });
  vi.stubGlobal('matchMedia', (query: string) => ({
    matches: query.includes('dark'),
    addEventListener: () => {},
    removeEventListener: () => {},
  }));
  document.documentElement.removeAttribute('data-theme');
});

describe('appearance', () => {
  it('follows the OS when the choice is system', () => {
    expect(resolved('system')).toBe('dark');
  });

  it('pins an explicit theme and records it', () => {
    setAppearance('light');
    expect(document.documentElement.dataset.theme).toBe('light');
    expect(getAppearance()).toBe('light');

    setAppearance('dark');
    expect(document.documentElement.dataset.theme).toBe('dark');
    expect(getAppearance()).toBe('dark');
  });

  it('never honours an unrecognised stored value', () => {
    store.set('docworkspace.appearance', 'sepia');
    expect(getAppearance()).toBe('system');
  });
});
