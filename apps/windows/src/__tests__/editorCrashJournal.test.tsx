import { act, cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import type { DocumentView } from '../types';

const api = vi.hoisted(() => ({
  saveDocument: vi.fn(),
  readEditorJournal: vi.fn().mockResolvedValue({ generation: 0, journal: null }),
  writeEditorJournal: vi.fn().mockResolvedValue(true),
  clearEditorJournal: vi.fn().mockResolvedValue(true),
  errorText: (error: unknown) => String(error),
}));

vi.mock('../api', () => api);

import { Editor } from '../views/Editor';

const documentView: DocumentView = {
  file_id: 'file-1',
  name: 'notes.txt',
  rel_path: 'notes.txt',
  content: 'alpha\n',
  rev: 2,
  size: 6,
  content_hash: 'initial-hash',
  editable: true,
};

function saveResult(rev = 3) {
  return {
    status: 'APPLIED',
    op_id: 'op-1',
    file_id: 'file-1',
    new_rev: rev,
    content_hash: 'saved-hash',
    size: 20,
  };
}

function renderEditor(notify = vi.fn()) {
  return {
    notify,
    ...render(
      <Editor doc={documentView} onUpdate={vi.fn()} onDirtyChange={vi.fn()} notify={notify} onClose={vi.fn()} />,
    ),
  };
}

afterEach(() => {
  cleanup();
  vi.clearAllMocks();
  api.readEditorJournal.mockResolvedValue({ generation: 0, journal: null });
  api.writeEditorJournal.mockResolvedValue(true);
  api.clearEditorJournal.mockResolvedValue(true);
});

describe('Windows editor crash journal', () => {
  it('writes dirty text to durable recovery before autosave commits it', async () => {
    api.saveDocument.mockResolvedValue(saveResult());
    renderEditor();
    await waitFor(() => expect(api.readEditorJournal).toHaveBeenCalledWith('file-1'));

    const area = screen.getByLabelText('Contents of notes.txt') as HTMLTextAreaElement;
    fireEvent.change(area, { target: { value: 'alpha\ncrash-safe' } });

    await waitFor(() =>
      expect(api.writeEditorJournal).toHaveBeenCalledWith(
        'file-1',
        2,
        'alpha\ncrash-safe',
        expect.any(Number),
      ),
    );
  });

  it('recovers unmatched text but holds autosave until the person keeps it', async () => {
    vi.useFakeTimers();
    try {
      api.readEditorJournal.mockResolvedValue({
        generation: 10,
        journal: {
          file_id: 'file-1',
          base_rev: 2,
          content: 'alpha\nrecovered',
          generation: 10,
          updated_at: 100,
        },
      });
      api.saveDocument.mockResolvedValue(saveResult());
      renderEditor();

      await act(async () => Promise.resolve());
      expect((screen.getByLabelText('Contents of notes.txt') as HTMLTextAreaElement).value).toBe('alpha\nrecovered');
      expect(screen.getByText(/Unsaved edits were recovered/)).toBeTruthy();
      expect(screen.getByText('Recovery needs your decision')).toBeTruthy();

      await act(async () => {
        vi.advanceTimersByTime(2500);
      });
      expect(api.saveDocument).not.toHaveBeenCalled();

      fireEvent.click(screen.getByRole('button', { name: 'Keep recovered text' }));
      await act(async () => {
        vi.advanceTimersByTime(1800);
      });
      expect(api.saveDocument).toHaveBeenCalledWith('file-1', 'alpha\nrecovered', 2);
    } finally {
      vi.useRealTimers();
    }
  });

  it('discard recovery restores the PC copy and retires the journal', async () => {
    api.readEditorJournal.mockResolvedValue({
      generation: 10,
      journal: {
        file_id: 'file-1',
        base_rev: 2,
        content: 'alpha\nrecovered',
        generation: 10,
        updated_at: 100,
      },
    });
    api.saveDocument.mockResolvedValue(saveResult());
    renderEditor();
    await screen.findByText(/Unsaved edits were recovered/);

    fireEvent.click(screen.getByRole('button', { name: 'Discard recovery' }));

    await waitFor(() => expect(api.clearEditorJournal).toHaveBeenCalledWith('file-1', expect.any(Number)));
    expect((screen.getByLabelText('Contents of notes.txt') as HTMLTextAreaElement).value).toBe('alpha\n');
    await new Promise((resolve) => setTimeout(resolve, 2100));
    expect(api.saveDocument).not.toHaveBeenCalled();
  }, 5000);

  it('clears the journal after the exact visible text is committed', async () => {
    api.saveDocument.mockResolvedValue(saveResult());
    renderEditor();
    await waitFor(() => expect(api.readEditorJournal).toHaveBeenCalled());

    const area = screen.getByLabelText('Contents of notes.txt') as HTMLTextAreaElement;
    fireEvent.change(area, { target: { value: 'alpha\ncommit me' } });
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));

    await waitFor(() => expect(api.saveDocument).toHaveBeenCalledWith('file-1', 'alpha\ncommit me', 2));
    await waitFor(() => expect(api.clearEditorJournal).toHaveBeenCalledWith('file-1', expect.any(Number)));
  });

  it('rebases text typed during a successful write instead of clearing it', async () => {
    let finishSave: (value: ReturnType<typeof saveResult>) => void = () => undefined;
    api.saveDocument.mockImplementation(
      () => new Promise((resolve) => {
        finishSave = resolve;
      }),
    );
    renderEditor();
    await waitFor(() => expect(api.readEditorJournal).toHaveBeenCalled());

    const area = screen.getByLabelText('Contents of notes.txt') as HTMLTextAreaElement;
    fireEvent.change(area, { target: { value: 'alpha\nfirst' } });
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));
    await waitFor(() => expect(api.saveDocument).toHaveBeenCalledTimes(1));

    fireEvent.change(area, { target: { value: 'alpha\nfirst plus newer' } });
    await act(async () => {
      finishSave(saveResult());
      await Promise.resolve();
    });

    await waitFor(() =>
      expect(api.writeEditorJournal).toHaveBeenCalledWith(
        'file-1',
        3,
        'alpha\nfirst plus newer',
        expect.any(Number),
      ),
    );
    expect(api.clearEditorJournal).not.toHaveBeenCalled();
  });

  it('retires a stale journal quietly when the PC already contains those bytes', async () => {
    api.readEditorJournal.mockResolvedValue({
      generation: 10,
      journal: {
        file_id: 'file-1',
        base_rev: 2,
        content: 'alpha\n',
        generation: 10,
        updated_at: 100,
      },
    });
    renderEditor();

    await waitFor(() => expect(api.clearEditorJournal).toHaveBeenCalledWith('file-1', expect.any(Number)));
    expect(screen.queryByText(/Unsaved edits were recovered/)).toBeNull();
  });

  it('continues generations after a cleared journal so old writes cannot return', async () => {
    api.readEditorJournal.mockResolvedValue({ generation: 100, journal: null });
    renderEditor();
    await waitFor(() => expect(api.readEditorJournal).toHaveBeenCalled());

    const area = screen.getByLabelText('Contents of notes.txt') as HTMLTextAreaElement;
    fireEvent.change(area, { target: { value: 'alpha\nafter restart' } });

    await waitFor(() => expect(api.writeEditorJournal).toHaveBeenCalled());
    const generation = api.writeEditorJournal.mock.calls[api.writeEditorJournal.mock.calls.length - 1]?.[3] as number;
    expect(generation).toBeGreaterThan(100);
  });

  it('does not overwrite a damaged journal and explains the risk', async () => {
    api.readEditorJournal.mockRejectedValue(new Error('The crash recovery journal is damaged.'));
    renderEditor();
    await screen.findByText(/Crash recovery needs attention/);

    const area = screen.getByLabelText('Contents of notes.txt') as HTMLTextAreaElement;
    fireEvent.change(area, { target: { value: 'alpha\nnew edit' } });
    await new Promise((resolve) => setTimeout(resolve, 100));
    expect(api.writeEditorJournal).not.toHaveBeenCalled();
  });
});
