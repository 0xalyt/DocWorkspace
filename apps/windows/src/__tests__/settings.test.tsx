import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { AutoBackupState } from '../types';

const api = vi.hoisted(() => ({
  addFiles: vi.fn(),
  addFolder: vi.fn(),
  automaticBackupState: vi.fn(),
  autostartEnabled: vi.fn(),
  configureAutomaticBackup: vi.fn(),
  errorText: (error: unknown) => String(error),
  exportDiagnostics: vi.fn(),
  exportIndexBackup: vi.fn(),
  exportWorkspaceBackup: vi.fn(),
  extractWorkspaceDocuments: vi.fn(),
  indexRoots: vi.fn(),
  inspectWorkspaceBackup: vi.fn(),
  listResourceDevices: vi.fn(),
  listRoots: vi.fn(),
  pickBackupFolder: vi.fn(),
  pickDiagnosticsDestination: vi.fn(),
  pickDocumentRecoveryDestination: vi.fn(),
  pickFiles: vi.fn(),
  pickFolders: vi.fn(),
  pickIndexBackupFile: vi.fn(),
  pickWorkspaceBackupDestination: vi.fn(),
  pickWorkspaceBackupFolder: vi.fn(),
  powerState: vi.fn(),
  removeRoots: vi.fn(),
  runAutomaticBackupNow: vi.fn(),
  setAutomaticBackupEnabled: vi.fn(),
  setAutomaticBackupRetention: vi.fn(),
  setAutostart: vi.fn(),
  setKeepAwake: vi.fn(),
  setResourceDevice: vi.fn(),
  setRootAccess: vi.fn(),
  setRootPaused: vi.fn(),
  stageIndexRestore: vi.fn(),
  stageWorkspaceRestore: vi.fn(),
  workspaceStats: vi.fn(),
}));

vi.mock('../api', () => api);

import { Settings } from '../views/Settings';

const state: AutoBackupState = {
  enabled: true,
  directory: 'D:\\DocWorkspace Backups',
  interval_hours: 24,
  retention_count: 3,
  running: false,
  next_due_at: Date.now() + 60_000,
  last_attempt_at: Date.now() - 60_000,
  last_success_at: Date.now() - 60_000,
  last_error_at: 0,
  last_error: null,
  last_warning: null,
  last_path: 'D:\\DocWorkspace Backups\\DocWorkspace-backup-2026-12-16-083000',
  last_bytes: 42 * 1024 * 1024,
  documents: 48,
  versions: 137,
  settings_error: null,
};

afterEach(cleanup);

beforeEach(() => {
  vi.clearAllMocks();
  api.listRoots.mockResolvedValue([]);
  api.workspaceStats.mockResolvedValue({
    roots: 0,
    files: 0,
    total_bytes: 0,
    pending_ops: 0,
    conflicts: 0,
    versions: 0,
    backups_bytes: 0,
    db_bytes: 0,
    index_snapshot_bytes: 0,
    index_snapshot_mtime: null,
    data_dir: 'C:\\Data',
  });
  api.automaticBackupState.mockResolvedValue(state);
  api.autostartEnabled.mockResolvedValue(false);
  api.powerState.mockResolvedValue({ supported: true, enabled: false, settings_error: null, error: null });
  api.setKeepAwake.mockImplementation(async (enabled: boolean) => ({ supported: true, enabled, settings_error: null, error: null }));
  api.setAutomaticBackupEnabled.mockImplementation(async (enabled: boolean) => ({ ...state, enabled }));
});


describe('Settings availability surface', () => {
  it('turns system sleep prevention on through the explicit power control', async () => {
    const notify = vi.fn();
    render(<Settings host={null} notify={notify} onChanged={vi.fn()} />);

    const control = await screen.findByRole('switch', { name: 'Keep this PC awake while DocWorkspace runs' });
    expect(screen.getByText(/Off — sleep or shutdown makes every route unreachable/)).toBeTruthy();
    fireEvent.click(control);

    await waitFor(() => expect(api.setKeepAwake).toHaveBeenCalledWith(true));
    expect(await screen.findByText(/On — system sleep is prevented; the display may still sleep/)).toBeTruthy();
    expect(screen.getByText(/it does not wake a PC that is already off/)).toBeTruthy();
    expect(notify).toHaveBeenCalledWith('This PC will stay awake while DocWorkspace is running.', 'success');
  });

  it('does not offer power control where the platform cannot provide it', async () => {
    api.powerState.mockResolvedValue({ supported: false, enabled: false, settings_error: null, error: null });
    render(<Settings host={null} notify={vi.fn()} onChanged={vi.fn()} />);

    const control = await screen.findByRole('switch', { name: 'Keep this PC awake while DocWorkspace runs' });
    expect((control as HTMLButtonElement).disabled).toBe(true);
    expect(screen.getByText('Not available on this system')).toBeTruthy();
  });
});

describe('Settings automatic backup surface', () => {
  it('shows the configured destination, latest backup and retention honestly', async () => {
    render(<Settings host={null} notify={vi.fn()} onChanged={vi.fn()} />);

    expect(await screen.findByText('Automatic backups')).toBeTruthy();
    expect(screen.getByText('D:\\DocWorkspace Backups')).toBeTruthy();
    expect(screen.getByText(/48 documents · 42(?:\.0)? MB/)).toBeTruthy();
    expect((screen.getByLabelText('Automatic backups to keep') as HTMLSelectElement).value).toBe('3');
    expect(screen.getByText(/Older automatic backups from this PC are removed only after a newer verified backup exists/)).toBeTruthy();
  });

  it('pauses automatic backups through the explicit control', async () => {
    render(<Settings host={null} notify={vi.fn()} onChanged={vi.fn()} />);

    fireEvent.click(await screen.findByRole('button', { name: 'Pause future backups' }));
    expect(api.setAutomaticBackupEnabled).toHaveBeenCalledWith(false);
  });
});


describe('Settings diagnostics export', () => {
  it('exports diagnostics only after the user chooses a folder', async () => {
    const notify = vi.fn();
    api.pickDiagnosticsDestination.mockResolvedValue('D:\Support');
    api.exportDiagnostics.mockResolvedValue({ path: 'D:\Support\docworkspace-diagnostics.txt', bytes: 18_432, events: 37 });
    render(<Settings host={null} notify={notify} onChanged={vi.fn()} />);

    fireEvent.click(await screen.findByRole('button', { name: 'Export diagnostics…' }));
    await waitFor(() => expect(api.exportDiagnostics).toHaveBeenCalledWith('D:\Support'));
    expect(await screen.findByText('Diagnostics saved to D:\Support\docworkspace-diagnostics.txt')).toBeTruthy();
    expect(screen.getByText(/never includes document contents, file listings, device tokens/)).toBeTruthy();
    expect(notify).toHaveBeenCalledWith('Diagnostics exported · 37 events · 18 KB', 'success');
  });

  it('does not export when the folder choice is cancelled', async () => {
    api.pickDiagnosticsDestination.mockResolvedValue(null);
    render(<Settings host={null} notify={vi.fn()} onChanged={vi.fn()} />);

    fireEvent.click(await screen.findByRole('button', { name: 'Export diagnostics…' }));
    await waitFor(() => expect(api.pickDiagnosticsDestination).toHaveBeenCalled());
    expect(api.exportDiagnostics).not.toHaveBeenCalled();
  });
});
