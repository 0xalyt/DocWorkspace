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

function renderEditor(doc: DocumentView) {
  return render(
    <Editor doc={doc} onUpdate={vi.fn()} onDirtyChange={vi.fn()} notify={vi.fn()} onClose={vi.fn()} />,
  );
}

function saveResult() {
  return {
    status: 'APPLIED',
    op_id: 'op-1',
    file_id: 'file-1',
    new_rev: 3,
    content_hash: 'saved-hash',
    size: 20,
  };
}

afterEach(() => {
  cleanup();
  vi.clearAllMocks();
});

describe('Windows editor power tools', () => {
  it('finds and replaces one match without rewriting CRLF bytes', async () => {
    api.saveDocument.mockResolvedValue(saveResult());
    renderEditor({
      file_id: 'file-1',
      name: 'notes.txt',
      rel_path: 'notes.txt',
      content: 'alpha\r\nbeta alpha\r\n',
      rev: 2,
      size: 20,
      content_hash: 'initial-hash',
      editable: true,
    });

    fireEvent.keyDown(window, { key: 'f', ctrlKey: true });
    const find = screen.getByLabelText('Find in document') as HTMLInputElement;
    fireEvent.change(find, { target: { value: 'alpha' } });
    expect(screen.getByText('1 of 2')).toBeTruthy();
    const area = screen.getByLabelText('Contents of notes.txt') as HTMLTextAreaElement;
    expect(area.selectionStart).toBe(0);
    expect(area.selectionEnd).toBe(5);
    expect(document.activeElement).toBe(find);
    expect(document.querySelectorAll('.editor-highlight mark')).toHaveLength(2);
    expect(document.querySelectorAll('.editor-highlight mark.is-active')).toHaveLength(1);

    fireEvent.change(screen.getByLabelText('Replace with'), { target: { value: 'gamma' } });
    fireEvent.click(screen.getByRole('button', { name: 'Replace' }));
    await waitFor(() => expect(area.value).toBe('gamma\nbeta alpha\n'));
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));

    await waitFor(() => expect(api.saveDocument).toHaveBeenCalled());
    expect(api.saveDocument).toHaveBeenCalledWith('file-1', 'gamma\r\nbeta alpha\r\n', 2);
  });

  it('formats valid JSON in source order and keeps the document newline style', async () => {
    api.saveDocument.mockResolvedValue(saveResult());
    renderEditor({
      file_id: 'file-1',
      name: 'settings.json',
      rel_path: 'settings.json',
      content: '{"z":true,\r\n"2":1e+00,\r\n"1":"\\u0041"}\r\n',
      rev: 2,
      size: 42,
      content_hash: 'initial-hash',
      editable: true,
    });

    expect(await screen.findByText('Valid JSON')).toBeTruthy();
    fireEvent.click(screen.getByRole('button', { name: 'Format JSON' }));
    const area = screen.getByLabelText('Contents of settings.json') as HTMLTextAreaElement;
    await waitFor(() => expect(area.value).toContain('"z": true'));
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));

    await waitFor(() => expect(api.saveDocument).toHaveBeenCalled());
    expect(api.saveDocument).toHaveBeenCalledWith(
      'file-1',
      '{\r\n  "z": true,\r\n  "2": 1e+00,\r\n  "1": "\\u0041"\r\n}\r\n',
      2,
    );
  });

  it('shows the exact JSON error and leaves invalid text unchanged', async () => {
    renderEditor({
      file_id: 'file-1',
      name: 'broken.json',
      rel_path: 'broken.json',
      content: '{\n  "a": 1,\n}',
      rev: 2,
      size: 14,
      content_hash: 'initial-hash',
      editable: true,
    });

    expect(await screen.findByText(/JSON · Line 3, column 1/)).toBeTruthy();
    fireEvent.click(screen.getByRole('button', { name: 'Format JSON' }));
    expect(await screen.findByText('Fix the JSON before formatting')).toBeTruthy();
    const area = screen.getByLabelText('Contents of broken.json') as HTMLTextAreaElement;
    expect(area.value).toBe('{\n  "a": 1,\n}');
  });
});
