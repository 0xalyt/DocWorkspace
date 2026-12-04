import type { IconName } from './components';
import type { Tab } from './types';

export interface TabSpec {
  id: Tab;
  label: string;
  icon: IconName;
}

/**
 * Desktop destinations. Overview comes first because a host has two jobs:
 * know the workspace is healthy, then get into the files. Ctrl+1…5 follows this
 * array, so the shortcut and the visible order can never drift apart.
 */
export const TABS: TabSpec[] = [
  { id: 'overview', label: 'Overview', icon: 'home' },
  { id: 'browse', label: 'Files', icon: 'files' },
  { id: 'activity', label: 'Activity', icon: 'activity' },
  { id: 'devices', label: 'Devices', icon: 'devices' },
  { id: 'settings', label: 'Settings', icon: 'settings' },
];

/** 1-based position used by Ctrl+number; null outside the visible range. */
export function tabForShortcut(position: number, tabs: TabSpec[] = TABS): Tab | null {
  if (!Number.isInteger(position) || position < 1 || position > tabs.length) return null;
  return tabs[position - 1].id;
}

export interface SetupInput {
  roots: number;
  devices: number | null;
  files: number;
}

export interface SetupStep {
  id: 'share' | 'pair' | 'try';
  title: string;
  detail: string;
  done: boolean;
  action: Tab | null;
  actionLabel: string | null;
}

/**
 * The three real states between installing DocWorkspace and daily use. Derived
 * only from the host's own counts, so the checklist cannot claim a step is done
 * that the app has not actually observed.
 */
export function setupSteps(input: SetupInput): SetupStep[] {
  const shared = input.roots > 0;
  const paired = (input.devices ?? 0) > 0;
  const hasDocuments = input.files > 0;
  return [
    {
      id: 'share',
      title: 'Share a folder',
      detail: shared
        ? `${input.roots} folder${input.roots === 1 ? '' : 's'} approved on this PC.`
        : 'Choose a folder on this PC. Phones only see what you add here.',
      done: shared,
      action: shared ? null : 'browse',
      actionLabel: shared ? null : 'Choose a folder',
    },
    {
      id: 'pair',
      title: 'Pair your phone',
      detail: paired
        ? `${input.devices} phone${input.devices === 1 ? '' : 's'} paired. You can revoke one any time.`
        : 'Show a QR code in Devices, then scan it with DocWorkspace on Android.',
      done: paired,
      action: paired ? null : 'devices',
      actionLabel: paired ? null : 'Pair a phone',
    },
    {
      id: 'try',
      title: 'Add documents',
      detail: hasDocuments
        ? `${input.files} document${input.files === 1 ? '' : 's'} indexed and ready. Open Files to confirm editing and sync.`
        : 'Once a folder has documents, open one here to confirm editing and sync.',
      done: shared && hasDocuments,
      action: shared ? 'browse' : null,
      actionLabel: shared ? (hasDocuments ? 'Open Files' : 'Open folder') : null,
    },
  ];
}

export function setupComplete(steps: SetupStep[]): boolean {
  return steps.every((step) => step.done);
}
