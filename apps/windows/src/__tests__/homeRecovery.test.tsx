import { cleanup, fireEvent, render, screen } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import type { HostInfo, WorkspaceStats } from '../types';

const api = vi.hoisted(() => ({
  recentFiles: vi.fn().mockResolvedValue([]),
  listEditorRecoveries: vi.fn().mockResolvedValue([]),
  errorText: (error: unknown) => String(error),
}));

vi.mock('../api', () => api);

import { Home } from '../views/Home';

const host: HostInfo = {
  host_id: 'host-1',
  host_name: 'STUDIO-PC',
  port: 47822,
  url: 'https://192.168.1.24:47822',
  fingerprint: 'AA',
  proto_version: '1',
  sealed: false,
};

const stats: WorkspaceStats = {
  roots: 1,
  files: 10,
  total_bytes: 1000,
  pending_ops: 0,
  conflicts: 0,
  versions: 4,
  backups_bytes: 0,
  db_bytes: 0,
  index_snapshot_bytes: 0,
  index_snapshot_mtime: null,
  data_dir: 'C:\\Users\\Ada\\AppData\\Roaming\\DocWorkspace',
};

function renderHome(onOpenFile = vi.fn(), onNavigate = vi.fn()) {
  render(
    <Home host={host} stats={stats} deviceCount={1} onNavigate={onNavigate} onOpenFile={onOpenFile} />,
  );
  return { onOpenFile, onNavigate };
}

afterEach(() => {
  cleanup();
  vi.clearAllMocks();
  api.recentFiles.mockResolvedValue([]);
  api.listEditorRecoveries.mockResolvedValue([]);
});

describe('Home editor recovery attention', () => {
  it('opens a document with ready recovered edits directly', async () => {
    api.listEditorRecoveries.mockResolvedValue([
      {
        file_id: 'file-1',
        name: 'notes.txt',
        rel_path: 'notes.txt',
        size: 42,
        updated_at: 100,
        status: 'ready',
      },
    ]);
    const { onOpenFile } = renderHome();

    expect(await screen.findByText('notes.txt has recovered unsaved edits')).toBeTruthy();
    fireEvent.click(screen.getByRole('button', { name: 'Open' }));
    expect(onOpenFile).toHaveBeenCalledWith('file-1');
  });

  it('sends missing-original recovery to Files instead of a dead editor open', async () => {
    api.listEditorRecoveries.mockResolvedValue([
      {
        file_id: 'file-missing',
        name: 'deleted.txt',
        rel_path: 'deleted.txt',
        size: 42,
        updated_at: 100,
        status: 'missing',
      },
    ]);
    const { onOpenFile, onNavigate } = renderHome();

    expect(await screen.findByText('deleted.txt has recovered edits, but the original is unavailable')).toBeTruthy();
    const openFilesButtons = screen.getAllByRole('button', { name: 'Open files' });
    fireEvent.click(openFilesButtons[openFilesButtons.length - 1]);
    expect(onNavigate).toHaveBeenCalledWith('browse');
    expect(onOpenFile).not.toHaveBeenCalled();
  });

  it('surfaces a failure to check crash recovery instead of staying silent', async () => {
    api.listEditorRecoveries.mockRejectedValue(new Error('journal directory cannot be read'));
    renderHome();

    expect(await screen.findByText('Crash recovery could not be checked')).toBeTruthy();
    expect(screen.getByText(/journal directory cannot be read/)).toBeTruthy();
  });
});
