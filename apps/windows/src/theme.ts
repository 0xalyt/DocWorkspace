/**
 * Appearance.
 *
 * The OS preference is the default, but a person may pin light or dark. The
 * resolved value is written to `<html data-theme>` so CSS never has to guess,
 * and a system change is only followed while the choice is "system".
 */
export type Appearance = 'system' | 'light' | 'dark';

const KEY = 'docworkspace.appearance';

function stored(): Appearance {
  try {
    const value = localStorage.getItem(KEY);
    if (value === 'light' || value === 'dark' || value === 'system') return value;
  } catch {
    // Private mode or a locked profile: fall back to the system.
  }
  return 'system';
}

function systemPrefersDark(): boolean {
  return window.matchMedia?.('(prefers-color-scheme: dark)').matches ?? false;
}

export function resolved(mode: Appearance): 'light' | 'dark' {
  if (mode === 'system') return systemPrefersDark() ? 'dark' : 'light';
  return mode;
}

function apply(mode: Appearance) {
  const theme = resolved(mode);
  const root = document.documentElement;
  root.dataset.theme = theme;
  root.style.colorScheme = theme;
}

export function getAppearance(): Appearance {
  return stored();
}

export function setAppearance(mode: Appearance) {
  try {
    localStorage.setItem(KEY, mode);
  } catch {
    // Persisting is best-effort; the current session still changes.
  }
  apply(mode);
  window.dispatchEvent(new CustomEvent('docworkspace:appearance', { detail: mode }));
}

/** Call once before the first render. */
export function installAppearance() {
  apply(stored());
  const media = window.matchMedia?.('(prefers-color-scheme: dark)');
  media?.addEventListener('change', () => {
    if (stored() === 'system') apply('system');
  });
}
