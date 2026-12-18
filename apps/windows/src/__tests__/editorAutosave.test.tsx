import { createRef } from 'react';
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

import { Editor, type EditorHandle } from '../views/Editor';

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
    ref: createRef<EditorHandle>(),
    ...render(
      <Editor doc={documentView} onUpdate={vi.fn()} onDirtyChange={vi.fn()} notify={notify} onClose={vi.fn()} />,
    ),
  };
}

afterEach(() => {
  cleanup();
  vi.clearAllMocks();
});

describe('Windows editor autosave', () => {
  it('waits for the typing pause instead of saving on the keystroke', async () => {
    vi.useFakeTimers();
    try {
      api.saveDocument.mockResolvedValue(saveResult());
      renderEditor(vi.fn());
      const area = screen.getByLabelText('Contents of notes.txt') as HTMLTextAreaElement;
      fireEvent.change(area, { target: { value: 'alpha\ndebounced' } });

      await act(async () => {
        vi.advanceTimersByTime(1799);
      });
      expect(api.saveDocument).not.toHaveBeenCalled();
      await act(async () => {
        vi.advanceTimersByTime(1);
      });
      expect(api.saveDocument).toHaveBeenCalledWith('file-1', 'alpha\ndebounced', 2);
    } finally {
      vi.useRealTimers();
    }
  });

  it('saves automatically after typing pauses without a success interruption', async () => {
    api.saveDocument.mockResolvedValue(saveResult());
    const notify = vi.fn();
    renderEditor(notify);

    const area = screen.getByLabelText('Contents of notes.txt') as HTMLTextAreaElement;
    fireEvent.change(area, { target: { value: 'alpha\nautosaved' } });
    expect(screen.getByText('Will save automatically')).toBeTruthy();

    await waitFor(() => expect(api.saveDocument).toHaveBeenCalledTimes(1), { timeout: 2600 });
    expect(api.saveDocument).toHaveBeenCalledWith('file-1', 'alpha\nautosaved', 2);
    await waitFor(() => expect(screen.getByText(/Saved on PC/)).toBeTruthy());
    expect(notify).not.toHaveBeenCalledWith(expect.stringContaining('Saved on PC'), 'success');
  }, 5000);

  it('does not report the visible text as fully saved when typing continues during a write', async () => {
    let finishSave: (value: ReturnType<typeof saveResult>) => void = () => undefined;
    api.saveDocument.mockImplementation(
      () => new Promise((resolve) => {
        finishSave = resolve;
      }),
    );
    const notify = vi.fn();
    const ref = createRef<EditorHandle>();
    render(
      <Editor ref={ref} doc={documentView} onUpdate={vi.fn()} onDirtyChange={vi.fn()} notify={notify} onClose={vi.fn()} />,
    );

    const area = screen.getByLabelText('Contents of notes.txt') as HTMLTextAreaElement;
    fireEvent.change(area, { target: { value: 'alpha\nfirst' } });

    let resultPromise: Promise<boolean> = Promise.resolve(false);
    await act(async () => {
      resultPromise = ref.current!.save();
    });
    await waitFor(() => expect(api.saveDocument).toHaveBeenCalledTimes(1));
    fireEvent.change(area, { target: { value: 'alpha\nfirst plus newer' } });
    finishSave(saveResult());

    await expect(resultPromise).resolves.toBe(false);
    await waitFor(() => expect(screen.getByText('Will save automatically')).toBeTruthy());
  });

  it('marks ordinary dirty text as autosave-safe rather than a close decision', async () => {
    const onDirtyChange = vi.fn();
    render(
      <Editor doc={documentView} onUpdate={vi.fn()} onDirtyChange={onDirtyChange} notify={vi.fn()} onClose={vi.fn()} />,
    );

    const area = screen.getByLabelText('Contents of notes.txt') as HTMLTextAreaElement;
    fireEvent.change(area, { target: { value: 'alpha\nordinary' } });

    await waitFor(() => expect(onDirtyChange).toHaveBeenLastCalledWith(true, false));
  });

  it('marks a conflicted dirty edit as needing a close decision', async () => {
    api.saveDocument.mockResolvedValue({
      status: 'CONFLICT',
      conflict_name: 'notes (conflict).txt',
      reason: 'base revision changed',
      current_rev: 4,
    });
    const onDirtyChange = vi.fn();
    const ref = createRef<EditorHandle>();
    render(
      <Editor ref={ref} doc={documentView} onUpdate={vi.fn()} onDirtyChange={onDirtyChange} notify={vi.fn()} onClose={vi.fn()} />,
    );

    const area = screen.getByLabelText('Contents of notes.txt') as HTMLTextAreaElement;
    fireEvent.change(area, { target: { value: 'alpha\nconflicted' } });
    await act(async () => {
      await ref.current!.save();
    });

    await waitFor(() => expect(onDirtyChange).toHaveBeenLastCalledWith(true, true));
  });

  it('saves and closes without a farewell confirmation while autosave is available', async () => {
    api.saveDocument.mockResolvedValue(saveResult());
    const onClose = vi.fn();
    render(
      <Editor doc={documentView} onUpdate={vi.fn()} onDirtyChange={vi.fn()} notify={vi.fn()} onClose={onClose} />,
    );

    const area = screen.getByLabelText('Contents of notes.txt') as HTMLTextAreaElement;
    fireEvent.change(area, { target: { value: 'alpha\nclose cleanly' } });
    fireEvent.click(screen.getByRole('button', { name: 'Files' }));

    await waitFor(() => expect(api.saveDocument).toHaveBeenCalledWith('file-1', 'alpha\nclose cleanly', 2));
    await waitFor(() => expect(onClose).toHaveBeenCalledTimes(1));
    expect(screen.queryByText('Keep editing')).toBeNull();
  });

});
