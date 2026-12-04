import { describe, expect, it } from 'vitest';
import { TABS, setupComplete, setupSteps, tabForShortcut } from '../navigation';

describe('desktop navigation', () => {
  it('starts with Overview and keeps five destinations', () => {
    expect(TABS.map((tab) => tab.id)).toEqual([
      'overview',
      'browse',
      'activity',
      'devices',
      'settings',
    ]);
  });

  it('maps Ctrl+1 to Overview and Ctrl+5 to Settings', () => {
    expect(tabForShortcut(1)).toBe('overview');
    expect(tabForShortcut(5)).toBe('settings');
  });

  it('rejects shortcuts outside the visible tabs', () => {
    expect(tabForShortcut(0)).toBeNull();
    expect(tabForShortcut(6)).toBeNull();
    expect(tabForShortcut(1.5)).toBeNull();
  });

  it('follows the tab array when a shortcut is added or removed', () => {
    const shorter = TABS.slice(0, 3);
    expect(tabForShortcut(3, shorter)).toBe('activity');
    expect(tabForShortcut(4, shorter)).toBeNull();
  });
});

describe('setup checklist', () => {
  it('asks for a folder and a phone on a fresh install', () => {
    const steps = setupSteps({ roots: 0, devices: 0, files: 0 });
    expect(steps.map((step) => step.done)).toEqual([false, false, false]);
    expect(steps[0].action).toBe('browse');
    expect(steps[1].action).toBe('devices');
    expect(setupComplete(steps)).toBe(false);
  });

  it('does not call setup finished with folders but no phone', () => {
    const steps = setupSteps({ roots: 2, devices: 0, files: 8 });
    expect(steps[0].done).toBe(true);
    expect(steps[1].done).toBe(false);
    expect(setupComplete(steps)).toBe(false);
  });

  it('is complete once folders, a phone and documents exist', () => {
    const steps = setupSteps({ roots: 1, devices: 1, files: 4 });
    expect(setupComplete(steps)).toBe(true);
    expect(steps.slice(0, 2).every((step) => step.action === null)).toBe(true);
    // The last step keeps a useful shortcut into Files once everything is done.
    expect(steps[2].action).toBe('browse');
  });

  it('treats unknown device data as not paired rather than done', () => {
    const steps = setupSteps({ roots: 1, devices: null, files: 3 });
    expect(steps[1].done).toBe(false);
  });

  it('points at Files when a shared folder has no documents yet', () => {
    const steps = setupSteps({ roots: 1, devices: 1, files: 0 });
    expect(steps[2].done).toBe(false);
    expect(steps[2].action).toBe('browse');
    expect(steps[2].actionLabel).toBe('Open folder');
  });
});
