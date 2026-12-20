import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { Entry, Root } from '../types';

const api = vi.hoisted(() => ({
  listRoots: vi.fn(),
  listDir: vi.fn(),
  indexState: vi.fn(),
  shareFiles: vi.fn(),
  searchShare: vi.fn(),
  indexRoots: vi.fn(),
  pickFiles: vi.fn(),
  pickFolder: vi.fn(),
  addFiles: vi.fn(),
  addFolder: vi.fn(),
  listVersions: vi.fn(),
  fileTextPreview: vi.fn().mockResolvedValue({ status: 'empty', text: '', truncated: false }),
  listDeletedRecovery: vi.fn(),
  listFolderRecovery: vi.fn(),
  restoreFolderRecovery: vi.fn(),
  purgeFolderRecovery: vi.fn(),
  readVersion: vi.fn(),
  restoreVersion: vi.fn(),
  purgeDeletedRecovery: vi.fn(),
  openExternal: vi.fn(() => Promise.resolve()),
  imageThumbnail: vi.fn(),
  revealDocument: vi.fn(),
  renameEntry: vi.fn(),
  moveEntry: vi.fn(),
  copyEntry: vi.fn(),
  deleteEntry: vi.fn(),
  createEntry: vi.fn(),
  errorText: (error: unknown) => String(error),
}));

vi.mock('../api', () => api);

import { Browse } from '../views/Browse';

const root: Root = {
  root_id: 'root-1',
  name: 'Docs',
  path: 'C:\\Docs',
  kind: 'folder',
  access_mode: 'EDIT',
  recursive: true,
  paused: false,
  missing: false,
  file_count: 2,
  granted_at: 0,
  verified_at: null,
};

const folder: Entry = {
  kind: 'folder',
  name: 'Notes',
  rel_path: 'Notes',
  file_id: null,
  size: 0,
  rev: 0,
  content_hash: null,
  mtime: 0,
  editable: false,
  capability: 'folder',
  mime: '',
  missing: false,
};

const photo: Entry = {
  kind: 'file',
  name: 'site-photo.png',
  rel_path: 'site-photo.png',
  file_id: 'file-photo-test',
  size: 2400,
  rev: 1,
  content_hash: 'photohash',
  mtime: Date.now() - 60_000,
  editable: false,
  capability: 'image',
  mime: 'image/png',
  missing: false,
};

const photoTwo: Entry = {
  ...photo,
  name: 'second-photo.png',
  rel_path: 'second-photo.png',
  file_id: 'file-photo-two-test',
  rev: 2,
};

const report: Entry = {
  kind: 'file',
  name: 'report.txt',
  rel_path: 'report.txt',
  file_id: 'file-1',
  size: 24,
  rev: 3,
  content_hash: 'abc123',
  mtime: Date.now() - 60_000,
  editable: true,
  capability: 'text',
  mime: 'text/plain',
  missing: false,
};

function renderBrowse() {
  const notify = vi.fn();
  render(
    <Browse
      onOpen={vi.fn()}
      notify={notify}
      onOpenSettings={vi.fn()}
      onOpenDevices={vi.fn()}
      host={null}
      stats={{
        roots: 1,
        files: 2,
        total_bytes: 24,
        pending_ops: 0,
        conflicts: 0,
        versions: 2,
        backups_bytes: 0,
        db_bytes: 0,
        index_snapshot_bytes: 0,
        index_snapshot_mtime: null,
        data_dir: 'C:\\Data',
      }}
      deviceCount={1}
    />,
  );
  return { notify };
}

async function openDetails() {
  fireEvent.click(await screen.findByRole('button', { name: 'Show details pane' }, FIND));
  return screen.findByRole('complementary', { name: 'Selection details' }, FIND);
}

afterEach(cleanup);

beforeEach(() => {
  vi.clearAllMocks();
  api.listRoots.mockResolvedValue([root]);
  api.listDir.mockResolvedValue([folder, report]);
  api.indexState.mockResolvedValue({ root_id: 'root-1', files: 2, updated_at: 1, bytes: 24, revision_sum: 4, mtime_sum: 8 });
  api.shareFiles.mockResolvedValue({ root_id: 'root-1', total: 1, total_bytes: 12, files: [] });
  api.searchShare.mockResolvedValue({
    root_id: 'root-1',
    query: '',
    total: 0,
    truncated: false,
    eligible_files: 0,
    indexed_files: 0,
    unreadable_files: 0,
    index_complete: true,
    results: [],
  });
  api.indexRoots.mockResolvedValue({ roots: 1, files: 2, changed: 0, removed: 0, errors: [] });
  api.listDeletedRecovery.mockResolvedValue([]);
  api.listFolderRecovery.mockResolvedValue([]);
});

// Portalled dialogs and the suspense fallback can take longer than the default
// 1s on a cold, loaded jsdom run. These are still bounded waits.
const FIND = { timeout: 4000 };

describe('Files workspace', () => {

  it('creates an empty text file in the visible folder without overwriting a taken name', async () => {
    api.createEntry.mockResolvedValue({
      status: 'APPLIED',
      op_id: 'op-create',
      file_id: 'file-created',
      new_rev: 1,
      content_hash: 'empty-hash',
      size: 0,
      name: 'Meeting notes.md',
      kind: 'create_file',
    });
    const { notify } = renderBrowse();
    await screen.findByRole('row', { name: /report\.txt/ }, FIND);

    fireEvent.click(screen.getByRole('button', { name: /^New$/ }));
    const dialog = await screen.findByRole('dialog', {}, FIND);
    const input = within(dialog).getByLabelText('Name') as HTMLInputElement;
    expect(input.value).toBe('New note.md');
    fireEvent.change(input, { target: { value: 'Meeting notes.md' } });
    fireEvent.click(within(dialog).getByRole('button', { name: 'Create' }));

    await waitFor(() =>
      expect(api.createEntry).toHaveBeenCalledWith('root-1', '', 'Meeting notes.md', 'create_file'),
    );
    await waitFor(() =>
      expect(notify).toHaveBeenCalledWith('Empty text file created · Meeting notes.md', 'success'),
    );
  });

  it('keeps a creation rejection visible instead of pretending the item exists', async () => {
    api.createEntry.mockResolvedValue({
      status: 'REJECTED',
      op_id: 'op-create',
      error: 'NAME_TAKEN',
      detail: 'a different file with that name already exists in the folder',
    });
    renderBrowse();
    await screen.findByRole('row', { name: /report\.txt/ }, FIND);

    fireEvent.click(screen.getByRole('button', { name: /^New$/ }));
    const dialog = await screen.findByRole('dialog', {}, FIND);
    fireEvent.click(within(dialog).getByRole('button', { name: 'Create' }));

    await waitFor(() => expect(api.createEntry).toHaveBeenCalled());
    expect(await within(dialog).findByText(/already exists/, {}, FIND)).toBeTruthy();
    expect(screen.getByRole('dialog')).toBeTruthy();
  });

  it('polls the small host index fingerprint for the open share', async () => {
    renderBrowse();
    await screen.findByRole('row', { name: /report\.txt/ }, FIND);
    await waitFor(() => expect(api.indexState).toHaveBeenCalledWith('root-1'));
  });

  it('selects with Ctrl-click and opens the rename dialog from the context menu', async () => {
    api.renameEntry.mockResolvedValue({ rel_path: 'summary.txt', name: 'summary.txt' });
    const { notify } = renderBrowse();

    const row = await screen.findByRole('row', { name: /report\.txt/ }, FIND);
    const firstRowTop = screen.getAllByRole('row')[0].getBoundingClientRect().top;
    fireEvent.click(row, { ctrlKey: true });
    // The selection bar floats at the foot of the list; it must never insert
    // space above the rows. The invariant that matters is positional: the row
    // under the pointer must not move when selection actions appear, or a
    // double-click lands on two different documents.
    await waitFor(() => expect(document.querySelector('.selection-bar')).toBeTruthy());
    expect(screen.getAllByRole('row')[0].getBoundingClientRect().top).toBe(firstRowTop);
    const details = await openDetails();
    await waitFor(() => expect(within(details).getByText('report.txt')).toBeTruthy());
    expect(within(details).getByRole('button', { name: 'Move' })).toBeTruthy();

    // The first folder load can be replaced by the scan refresh underneath the
    // test. Re-find the live row before opening the menu instead of sending the
    // event to a detached DOM node.
    fireEvent.contextMenu(await screen.findByRole('row', { name: /report\.txt/ }, FIND));
    fireEvent.click(await screen.findByRole('menuitem', { name: /Rename/ }, FIND));

    const dialog = await screen.findByRole('dialog', {}, FIND);
    const input = within(dialog).getByLabelText('New name') as HTMLInputElement;
    fireEvent.change(input, { target: { value: 'summary.txt' } });
    fireEvent.click(within(dialog).getByRole('button', { name: 'Rename' }));

    await waitFor(() =>
      expect(api.renameEntry).toHaveBeenCalledWith('root-1', 'report.txt', 'summary.txt'),
    );
    expect(notify).toHaveBeenCalledWith('Renamed to summary.txt', 'success');
  });

  it('copies a file beside its source with a distinct copy name', async () => {
    api.copyEntry.mockResolvedValue({ rel_path: 'report copy.txt', name: 'report copy.txt' });
    const { notify } = renderBrowse();

    const row = await screen.findByRole('row', { name: /report\.txt/ }, FIND);
    fireEvent.click(row);
    const details = await openDetails();
    fireEvent.click(within(details).getByRole('button', { name: 'Copy to…' }));

    const dialog = await screen.findByRole('dialog', {}, FIND);
    expect(within(dialog).getByText('Copy “report.txt”')).toBeTruthy();
    fireEvent.click(within(dialog).getByRole('button', { name: 'Copy here' }));

    await waitFor(() =>
      expect(api.copyEntry).toHaveBeenCalledWith('root-1', 'report.txt', '', 'report copy.txt'),
    );
    expect(notify).toHaveBeenCalledWith('Copied to report copy.txt', 'success');
  });

  it('moves a multi-file selection as one batch', async () => {
    const second: Entry = {
      ...report,
      name: 'minutes.txt',
      rel_path: 'minutes.txt',
      file_id: 'file-2',
    };
    api.listDir.mockImplementation(async (_rootId: string, dir: string) =>
      dir === '' ? [folder, report, second] : [folder, report, second],
    );
    api.moveEntry.mockImplementation(async (_rootId: string, relPath: string, destDir: string) => ({
      rel_path: `${destDir}/${relPath}`,
      name: relPath,
    }));
    const { notify } = renderBrowse();

    fireEvent.click(await screen.findByRole('row', { name: /report\.txt/ }, FIND));
    fireEvent.click(await screen.findByRole('row', { name: /minutes\.txt/ }, FIND), { ctrlKey: true });
    const details = await openDetails();
    fireEvent.click(within(details).getByRole('button', { name: 'Move selected' }));

    const dialog = await screen.findByRole('dialog', {}, FIND);
    expect(within(dialog).getByText('Move 2 items')).toBeTruthy();
    fireEvent.click(within(dialog).getByRole('option', { name: /Notes/ }));
    fireEvent.click(within(dialog).getByRole('button', { name: 'Move here' }));

    await waitFor(() => expect(api.moveEntry).toHaveBeenCalledTimes(2));
    expect(api.moveEntry.mock.calls).toEqual(
      expect.arrayContaining([
        ['root-1', 'report.txt', 'Notes'],
        ['root-1', 'minutes.txt', 'Notes'],
      ]),
    );
    expect(notify).toHaveBeenCalledWith('Moved 2 items', 'success');
  });

  it('moves a file by dragging it onto a folder row', async () => {
    api.moveEntry.mockImplementation(async (_rootId: string, relPath: string, destDir: string) => ({
      rel_path: `${destDir}/${relPath}`,
      name: relPath,
    }));
    const { notify } = renderBrowse();
    const fileRow = await screen.findByRole('row', { name: /report\.txt/ }, FIND);
    const folderRow = await screen.findByRole('row', { name: /Notes/ }, FIND);

    const dataTransfer = { effectAllowed: '', dropEffect: '', setData: vi.fn() };
    fireEvent.dragStart(fileRow, { dataTransfer });
    fireEvent.dragOver(folderRow, { dataTransfer });
    fireEvent.drop(folderRow, { dataTransfer });

    await waitFor(() => expect(api.moveEntry).toHaveBeenCalledWith('root-1', 'report.txt', 'Notes'));
    expect(notify).toHaveBeenCalledWith('Moved to Notes/report.txt', 'success');
  });

  it('dragging a file onto its current folder is a quiet no-op', async () => {
    const { notify } = renderBrowse();
    const fileRow = await screen.findByRole('row', { name: /report\.txt/ }, FIND);
    const dataTransfer = { effectAllowed: '', dropEffect: '', setData: vi.fn() };

    fireEvent.dragStart(fileRow, { dataTransfer });
    // report.txt already lives at the top of the share, so the root crumb
    // must not even accept the drag.
    const homeCrumb = screen.getByTitle('Top of this shared location');
    fireEvent.dragOver(homeCrumb, { dataTransfer });
    fireEvent.drop(homeCrumb, { dataTransfer });

    await new Promise((resolve) => setTimeout(resolve, 50));
    expect(api.moveEntry).not.toHaveBeenCalled();
    expect(notify).not.toHaveBeenCalled();
  });

  it('reads a Word document in-app instead of handing it away', async () => {
    const docx: Entry = {
      ...report,
      name: 'minutes.docx',
      rel_path: 'minutes.docx',
      file_id: 'file-docx',
      editable: false,
      capability: 'word',
      mime: 'application/vnd.openxmlformats-officedocument.wordprocessingml.document',
    };
    api.listDir.mockImplementation(async (_rootId: string, dir: string) =>
      dir === '' ? [folder, report, docx] : [folder, report, docx],
    );
    api.fileTextPreview.mockImplementation(async (fileId: string) =>
      fileId === 'file-docx'
        ? { status: 'ready', text: 'The migration starts on Monday morning.', truncated: false }
        : { status: 'empty', text: '', truncated: false },
    );
    renderBrowse();
    const row = await screen.findByRole('row', { name: /minutes\.docx/ }, FIND);

    fireEvent.doubleClick(row);

    const dialog = await screen.findByRole('dialog', {}, FIND);
    await within(dialog).findByText(/The migration starts on Monday morning/);
    expect(within(dialog).getByText(/layout is only in the original/)).toBeTruthy();
    expect(api.openExternal).not.toHaveBeenCalled();

    fireEvent.click(within(dialog).getByRole('button', { name: 'Open in default app' }));
    await waitFor(() => expect(api.openExternal).toHaveBeenCalledWith('file-docx'));
  });

  it('reads a spreadsheet as a table with a header row', async () => {
    const xlsx: Entry = {
      ...report,
      name: 'budget.xlsx',
      rel_path: 'budget.xlsx',
      file_id: 'file-xlsx',
      editable: false,
      capability: 'spreadsheet',
    };
    api.listDir.mockImplementation(async (_rootId: string, dir: string) =>
      dir === '' ? [folder, report, xlsx] : [folder, report, xlsx],
    );
    api.fileTextPreview.mockImplementation(async (fileId: string) =>
      fileId === 'file-xlsx'
        ? { status: 'ready', text: 'Item\tCost\nHost migration\t1200\n', truncated: false }
        : { status: 'empty', text: '', truncated: false },
    );
    renderBrowse();
    const row = await screen.findByRole('row', { name: /budget\.xlsx/ }, FIND);

    fireEvent.doubleClick(row);

    const dialog = await screen.findByRole('dialog', {}, FIND);
    expect(within(dialog).getByRole('columnheader', { name: 'Item' })).toBeTruthy();
    expect(within(dialog).getByRole('columnheader', { name: 'Cost' })).toBeTruthy();
    expect(within(dialog).getByRole('cell', { name: 'Host migration' })).toBeTruthy();
    expect(within(dialog).getByRole('cell', { name: '1200' })).toBeTruthy();
  });

  it('keeps folders visible when a type filter hides every file', async () => {
    renderBrowse();
    await screen.findByRole('row', { name: /report\.txt/ }, FIND);

    fireEvent.change(screen.getByLabelText('Filter by type'), { target: { value: 'media' } });

    expect(screen.getByRole('row', { name: /Notes/ })).toBeTruthy();
    // The file is hidden; the folder stays visible so navigation survives.
    expect(screen.queryByRole('row', { name: /report\.txt/ })).toBeNull();
  });

  it('searches the whole share and shows the containing folder in results', async () => {
    const deep: Entry = {
      ...report,
      name: 'Decisions.md',
      rel_path: 'Projects/Atlas/Decisions.md',
      file_id: 'file-deep',
      capability: 'markdown',
      mime: 'text/markdown',
    };
    api.shareFiles.mockResolvedValue({
      root_id: 'root-1',
      total: 1,
      total_bytes: 24,
      files: [deep],
    });
    api.searchShare.mockResolvedValue({
      root_id: 'root-1',
      query: 'atlas',
      total: 1,
      truncated: false,
      eligible_files: 1,
      indexed_files: 1,
      unreadable_files: 0,
      index_complete: true,
      results: [
        {
          file_id: deep.file_id,
          rel_path: deep.rel_path,
          name: deep.name,
          size: deep.size,
          rev: deep.rev,
          content_hash: deep.content_hash ?? '',
          mtime: deep.mtime,
          editable: deep.editable,
          capability: deep.capability,
          match_kind: 'name',
          snippet: null,
        },
      ],
    });
    renderBrowse();
    await screen.findByRole('row', { name: /report\.txt/ }, FIND);

    fireEvent.change(screen.getByRole('combobox', { name: 'Search scope' }), { target: { value: 'share' } });
    fireEvent.change(screen.getByLabelText('Search this share'), { target: { value: 'atlas' } });

    const row = await screen.findByRole('row', { name: /Decisions\.md/ }, FIND);
    expect(row.textContent).toContain('Projects/Atlas');
    expect(api.shareFiles).not.toHaveBeenCalled();

    fireEvent.contextMenu(row);
    fireEvent.click(await screen.findByRole('menuitem', { name: 'Show in folder' }, FIND));
    await waitFor(() => expect(api.listDir).toHaveBeenCalledWith('root-1', 'Projects/Atlas'));
    expect((screen.getByRole('combobox', { name: 'Search scope' }) as HTMLSelectElement).value).toBe('folder');
  });

  it('uses the complete filename inventory only when indexed search fails', async () => {
    const deep: Entry = {
      ...report,
      name: 'Fallback.md',
      rel_path: 'Projects/Atlas/Fallback.md',
      file_id: 'file-fallback',
      capability: 'markdown',
      mime: 'text/markdown',
    };
    api.shareFiles.mockResolvedValue({
      root_id: 'root-1',
      total: 1,
      total_bytes: 24,
      files: [deep],
    });
    api.searchShare.mockRejectedValue(new Error('text index unavailable'));
    renderBrowse();
    await screen.findByRole('row', { name: /report\.txt/ }, FIND);

    fireEvent.change(screen.getByRole('combobox', { name: 'Search scope' }), { target: { value: 'share' } });
    fireEvent.change(screen.getByLabelText('Search this share'), { target: { value: 'atlas' } });

    const row = await screen.findByRole('row', { name: /Fallback\.md/ }, FIND);
    expect(row.textContent).toContain('Projects/Atlas');
    await waitFor(() => expect(api.shareFiles).toHaveBeenCalledWith('root-1'));
    expect(screen.getByText(/only file names and paths are being matched/)).toBeTruthy();
  });

  it('finds text inside documents and shows the matching snippet', async () => {
    api.searchShare.mockResolvedValue({
      root_id: 'root-1',
      query: 'dashboard',
      total: 1,
      truncated: false,
      eligible_files: 2,
      indexed_files: 2,
      unreadable_files: 0,
      index_complete: true,
      results: [
        {
          file_id: 'file-content-hit',
          rel_path: 'Projects/Atlas/Decisions.md',
          name: 'Decisions.md',
          size: 128,
          rev: 4,
          content_hash: 'hash-hit',
          mtime: Date.now() - 60_000,
          editable: true,
          capability: 'markdown',
          match_kind: 'content',
          snippet: 'A quiet workspace should feel like a desk, not a dashboard.',
        },
      ],
    });
    renderBrowse();
    await screen.findByRole('row', { name: /report\.txt/ }, FIND);

    fireEvent.change(screen.getByRole('combobox', { name: 'Search scope' }), { target: { value: 'share' } });
    fireEvent.change(screen.getByLabelText('Search this share'), { target: { value: 'dashboard' } });

    const row = await screen.findByRole('row', { name: /Decisions\.md/ }, FIND);
    expect(row.textContent).toContain('A quiet workspace should feel like a desk, not a dashboard.');
    await waitFor(() => expect(api.searchShare).toHaveBeenCalledWith('root-1', 'dashboard'));
  });

  it('shows a recoverable deleted file and previews its saved copy before restore', async () => {
    api.listDeletedRecovery.mockResolvedValue([
      {
        file_id: 'deleted-1',
        rel_path: 'notes/deleted.txt',
        name: 'deleted.txt',
        size: 24,
        rev: 3,
        deleted_kind: 'api',
        version_id: 'version-1',
        version_rev: 3,
        version_size: 24,
        created_at: Date.now() - 60_000,
        device_name: 'This PC',
        backup_available: true,
        deleted_at: Date.now() - 60_000,
      },
    ]);
    api.readVersion.mockResolvedValue({
      version_id: 'version-1',
      rev: 3,
      text: 'the copy that comes back',
      matches_recorded: true,
    });
    renderBrowse();

    const region = await screen.findByRole('region', { name: 'Recover deleted files' }, FIND);
    expect(within(region).getByText('1 deleted file can be restored')).toBeTruthy();
    fireEvent.click(within(region).getByRole('button', { name: 'Show' }));
    fireEvent.click(await within(region).findByRole('button', { name: 'Preview' }, FIND));

    expect(await within(region).findByText('the copy that comes back', {}, FIND)).toBeTruthy();
    expect(api.readVersion).toHaveBeenCalledWith('version-1');
  });

  it('shows a recoverable folder and confirms whole-tree restore', async () => {
    api.listFolderRecovery.mockResolvedValue([
      {
        deletion_id: 'folder-delete-1',
        rel_path: 'Notes/Old drafts',
        name: 'Old drafts',
        file_count: 3,
        folder_count: 1,
        total_bytes: 512,
        link_count: 0,
        backup_available: true,
        state: 'HELD',
        deleted_at: Date.now() - 60_000,
        device_name: 'This PC',
      },
    ]);
    api.restoreFolderRecovery.mockResolvedValue({
      status: 'APPLIED',
      result: 'APPLIED',
      deletion_id: 'folder-delete-1',
      rel_path: 'Notes/Old drafts',
      name: 'Old drafts',
      file_count: 3,
      folder_count: 1,
      total_bytes: 512,
    });
    renderBrowse();

    const region = await screen.findByRole('region', { name: 'Recover deleted items' }, FIND);
    expect(within(region).getByText('1 deleted folder can be restored')).toBeTruthy();
    fireEvent.click(within(region).getByRole('button', { name: 'Show' }));
    expect(within(region).getByText('Old drafts')).toBeTruthy();
    fireEvent.click(within(region).getByRole('button', { name: 'Restore' }));

    const dialog = await screen.findByRole('dialog', { name: 'Restore folder “Old drafts”?' }, FIND);
    expect(dialog.textContent).toContain('The whole folder returns');
    fireEvent.click(within(dialog).getByRole('button', { name: 'Restore folder' }));
    await waitFor(() => expect(api.restoreFolderRecovery).toHaveBeenCalledWith('folder-delete-1'));
  });

  it('asks for confirmation before restoring a deleted file', async () => {
    api.listDeletedRecovery.mockResolvedValue([
      {
        file_id: 'deleted-1',
        rel_path: 'deleted.txt',
        name: 'deleted.txt',
        size: 24,
        rev: 3,
        deleted_kind: 'api',
        version_id: 'version-1',
        version_rev: 3,
        version_size: 24,
        created_at: Date.now() - 60_000,
        device_name: 'This PC',
        backup_available: true,
        deleted_at: Date.now() - 60_000,
      },
    ]);
    api.restoreVersion.mockResolvedValue({
      version_id: 'version-1',
      outcome: {
        status: 'APPLIED',
        op_id: 'op-1',
        file_id: 'deleted-1',
        new_rev: 4,
        content_hash: 'hash',
        size: 24,
      },
    });
    const { notify } = renderBrowse();

    const region = await screen.findByRole('region', { name: 'Recover deleted files' }, FIND);
    fireEvent.click(within(region).getByRole('button', { name: 'Show' }));
    fireEvent.click(await within(region).findByRole('button', { name: 'Restore' }, FIND));
    const dialog = await screen.findByRole('dialog', {}, FIND);
    fireEvent.click(within(dialog).getByRole('button', { name: 'Restore' }));

    await waitFor(() => expect(api.restoreVersion).toHaveBeenCalledWith('version-1'));
    expect(notify).toHaveBeenCalledWith('deleted.txt restored to deleted.txt', 'success');
  });

  it('shows extracted document text in the details pane', async () => {
    api.fileTextPreview.mockResolvedValue({
      status: 'ready',
      text: 'the quarterly plan text',
      truncated: true,
    });
    renderBrowse();
    const row = await screen.findByRole('row', { name: /report\.txt/ }, FIND);
    fireEvent.click(row, { ctrlKey: true });
    const details = await openDetails();
    expect(await within(details).findByText('the quarterly plan text', {}, FIND)).toBeTruthy();
    expect(api.fileTextPreview).toHaveBeenCalledWith('file-1');
    expect(within(details).getByText(/Shortened/)).toBeTruthy();
  });

  it('shows live-file history with preview and confirms restore', async () => {
    api.listVersions.mockResolvedValue([
      {
        version_id: 'version-live-1',
        rev: 2,
        size: 18,
        created_at: Date.now() - 120_000,
        device_name: 'This PC',
      },
    ]);
    api.readVersion.mockResolvedValue({
      version_id: 'version-live-1',
      rev: 2,
      text: 'the earlier verified text',
      matches_recorded: true,
    });
    api.restoreVersion.mockResolvedValue({
      version_id: 'version-live-1',
      outcome: {
        status: 'APPLIED',
        op_id: 'op-restore-live',
        file_id: 'file-1',
        new_rev: 4,
        content_hash: 'def456',
        size: 18,
      },
    });
    const { notify } = renderBrowse();

    fireEvent.click(await screen.findByRole('row', { name: /report\.txt/ }, FIND));
    await openDetails();
    fireEvent.click(await screen.findByRole('button', { name: 'Version history' }, FIND));
    await waitFor(() => expect(api.listVersions).toHaveBeenCalledWith('file-1'));

    const history = await screen.findByRole('region', { name: 'Version history for report.txt' }, FIND);
    expect(within(history).getByText('Revision 2')).toBeTruthy();
    fireEvent.click(within(history).getByRole('button', { name: 'Preview' }));
    expect(await within(history).findByText('the earlier verified text', {}, FIND)).toBeTruthy();

    fireEvent.click(within(history).getByRole('button', { name: 'Restore' }));
    const dialog = await screen.findByRole('dialog', {}, FIND);
    fireEvent.click(within(dialog).getByRole('button', { name: 'Restore' }));

    await waitFor(() => expect(api.restoreVersion).toHaveBeenCalledWith('version-live-1'));
    expect(notify).toHaveBeenCalledWith('report.txt restored from revision 2', 'success');
  });

  it('shows the verified image preview in selection details without leaking the previous image', async () => {
    api.listDir.mockResolvedValue([photo, photoTwo]);
    api.imageThumbnail.mockImplementation((fileId: string) => {
      if (fileId === 'file-photo-test') {
        return Promise.resolve({
          rev: 1,
          width: 192,
          height: 128,
          source_size: 2400,
          jpeg_base64: 'dGh1bWJuYWls',
        });
      }
      return new Promise(() => undefined);
    });
    renderBrowse();

    fireEvent.click(await screen.findByRole('row', { name: /site-photo\.png/ }, FIND));
    const details = await openDetails();
    await waitFor(() => expect(api.imageThumbnail).toHaveBeenCalledWith('file-photo-test', 384));

    const preview = details.querySelector('.details-image-preview img') as HTMLImageElement | null;
    expect(preview?.src).toContain('data:image/jpeg;base64,dGh1bWJuYWls');

    fireEvent.click(screen.getByRole('row', { name: /second-photo\.png/ }));
    const switched = details.querySelector('.details-image-preview img') as HTMLImageElement | null;
    expect(switched?.src ?? '').not.toContain('dGh1bWJuYWls');
  });

  it('double-clicking an image opens the in-workspace viewer instead of another app', async () => {
    api.listDir.mockResolvedValue([photo]);
    api.imageThumbnail.mockResolvedValue({
      rev: 1,
      width: 960,
      height: 640,
      source_size: 2400,
      jpeg_base64: 'dGh1bWJuYWls',
    });
    renderBrowse();

    fireEvent.click(await screen.findByRole('row', { name: /site-photo\.png/ }, FIND));
    const details = await openDetails();
    expect(within(details).getByRole('button', { name: 'Open' })).toBeTruthy();
    fireEvent.doubleClick(screen.getByRole('row', { name: /site-photo\.png/ }));
    const dialog = await screen.findByRole('dialog', { name: 'site-photo.png' }, FIND);
    expect(api.openExternal).not.toHaveBeenCalled();
    await waitFor(() => expect(api.imageThumbnail).toHaveBeenCalledWith('file-photo-test', 1280));

    const preview = within(dialog).getByAltText('Preview of site-photo.png') as HTMLImageElement;
    expect(preview.src).toContain('data:image/jpeg;base64,dGh1bWJuYWls');
    fireEvent.click(within(dialog).getByRole('button', { name: 'Zoom preview' }));
    expect(dialog.querySelector('.image-viewer-stage.is-zoomed')).toBeTruthy();
    fireEvent.click(within(dialog).getByRole('button', { name: 'Done' }));
    await waitFor(() => expect(screen.queryByRole('dialog', { name: 'site-photo.png' })).toBeNull());
  });

  it('moves between visible images with buttons and arrow keys', async () => {
    const first = { ...photo, file_id: 'file-nav-one', rel_path: 'nav-one.png', name: 'nav-one.png' };
    const second = { ...photoTwo, file_id: 'file-nav-two', rel_path: 'nav-two.png', name: 'nav-two.png' };
    api.listDir.mockResolvedValue([first, second]);
    api.imageThumbnail.mockImplementation((fileId: string) =>
      Promise.resolve({
        rev: 1,
        width: 960,
        height: 640,
        source_size: 2400,
        jpeg_base64: fileId === 'file-nav-one' ? 'Zmlyc3Q=' : 'c2Vjb25k',
      }),
    );
    renderBrowse();

    fireEvent.doubleClick(await screen.findByRole('row', { name: /nav-one\.png/ }, FIND));
    let dialog = await screen.findByRole('dialog', { name: 'nav-one.png' }, FIND);
    expect(within(dialog).getByText('Image 1 of 2 ·', { exact: false })).toBeTruthy();
    expect((within(dialog).getByRole('button', { name: 'Previous image' }) as HTMLButtonElement).disabled).toBe(true);

    fireEvent.click(within(dialog).getByRole('button', { name: 'Next image' }));
    dialog = await screen.findByRole('dialog', { name: 'nav-two.png' }, FIND);
    await waitFor(() => expect(api.imageThumbnail).toHaveBeenCalledWith('file-nav-two', 1280));
    const secondPreview = await within(dialog).findByAltText('Preview of nav-two.png', {}, FIND);
    expect((secondPreview as HTMLImageElement).src).toContain('c2Vjb25k');

    fireEvent.keyDown(window, { key: 'ArrowLeft' });
    dialog = await screen.findByRole('dialog', { name: 'nav-one.png' }, FIND);
    expect(within(dialog).getByText('Image 1 of 2 ·', { exact: false })).toBeTruthy();
  });

  it('shows an honest viewer failure instead of a permanent spinner', async () => {
    api.listDir.mockResolvedValue([photoTwo]);
    api.openExternal.mockResolvedValue(undefined);
    api.imageThumbnail.mockImplementation((_fileId: string, edge?: number) => {
      if (edge === 1280) return Promise.reject(new Error('decode failed'));
      return new Promise(() => undefined);
    });
    renderBrowse();

    fireEvent.doubleClick(await screen.findByRole('row', { name: /second-photo\.png/ }, FIND));
    const dialog = await screen.findByRole('dialog', { name: 'second-photo.png' }, FIND);
    expect(await within(dialog).findByText('Could not verify or decode this preview', {}, FIND)).toBeTruthy();
    fireEvent.click(within(dialog).getByRole('button', { name: 'Open in default app' }));
    expect(api.openExternal).toHaveBeenCalledWith('file-photo-two-test');
  });

  it('asks for confirmation before permanently removing a recovery copy', async () => {
    api.listDeletedRecovery.mockResolvedValue([
      {
        file_id: 'deleted-1',
        rel_path: 'deleted.txt',
        name: 'deleted.txt',
        size: 24,
        rev: 3,
        deleted_kind: 'api',
        version_id: 'version-1',
        version_rev: 3,
        version_size: 24,
        created_at: Date.now() - 60_000,
        device_name: 'This PC',
        backup_available: true,
        deleted_at: Date.now() - 60_000,
      },
    ]);
    api.purgeDeletedRecovery.mockResolvedValue({
      file_id: 'deleted-1',
      rel_path: 'deleted.txt',
      removed_versions: 1,
      freed_bytes: 24,
    });
    const { notify } = renderBrowse();

    const region = await screen.findByRole('region', { name: 'Recover deleted files' }, FIND);
    fireEvent.click(within(region).getByRole('button', { name: 'Show' }));
    fireEvent.click(await within(region).findByRole('button', { name: 'Delete forever' }, FIND));
    const dialog = await screen.findByRole('dialog', {}, FIND);
    expect(within(dialog).getByText(/This cannot be undone/)).toBeTruthy();
    fireEvent.click(within(dialog).getByRole('button', { name: 'Delete forever' }));

    await waitFor(() => expect(api.purgeDeletedRecovery).toHaveBeenCalledWith('deleted-1'));
    expect(notify).toHaveBeenCalledWith('deleted.txt is no longer recoverable; 24 B released', 'success');
  });

  it('asks for confirmation before deleting and reports a restorable file', async () => {
    api.deleteEntry.mockResolvedValue({ name: 'report.txt', kind: 'file', restorable: true });
    const { notify } = renderBrowse();

    const row = await screen.findByRole('row', { name: /report\.txt/ }, FIND);
    fireEvent.click(row);
    const details = await openDetails();
    fireEvent.click(within(details).getByRole('button', { name: 'Delete' }));

    const dialog = await screen.findByRole('dialog', {}, FIND);
    expect(within(dialog).getByText(/Delete “report\.txt”\?/)).toBeTruthy();
    fireEvent.click(within(dialog).getByRole('button', { name: 'Delete' }));

    await waitFor(() => expect(api.deleteEntry).toHaveBeenCalledWith('root-1', 'report.txt'));
    expect(notify).toHaveBeenCalledWith('1 item deleted · 1 restorable from history', 'success');
  });
});
