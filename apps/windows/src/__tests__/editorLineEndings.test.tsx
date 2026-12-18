import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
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
  content: 'alpha\r\nbeta\r\n',
  rev: 2,
  size: 14,
  content_hash: 'initial-hash',
  editable: true,
};

afterEach(() => {
  cleanup();
  vi.clearAllMocks();
});

describe('Editor newline preservation', () => {
  it('saves CRLF bytes after typing into a CRLF document', async () => {
    api.saveDocument.mockResolvedValue({
      status: 'APPLIED',
      op_id: 'op-1',
      file_id: 'file-1',
      new_rev: 3,
      content_hash: 'saved-hash',
      size: 20,
    });

    render(
      <Editor
        doc={documentView}
        onUpdate={vi.fn()}
        onDirtyChange={vi.fn()}
        notify={vi.fn()}
        onClose={vi.fn()}
      />,
    );

    const area = screen.getByLabelText('Contents of notes.txt') as HTMLTextAreaElement;
    expect(area.value).toBe('alpha\nbeta\n');
    fireEvent.change(area, { target: { value: 'alpha\nbeta\n\ngamma' } });
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));

    await waitFor(() => expect(api.saveDocument).toHaveBeenCalled());
    expect(api.saveDocument).toHaveBeenCalledWith(
      'file-1',
      'alpha\r\nbeta\r\n\r\ngamma',
      2,
    );
  });
});
