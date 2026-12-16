import { describe, expect, it } from 'vitest';
import { mergeTextareaEdit, preferredLineEnding, textareaValue } from '../lineEndings';

describe('line-ending fidelity', () => {
  it('normalises model text only for the textarea representation', () => {
    expect(textareaValue('a\r\nb\rc\n')).toBe('a\nb\nc\n');
  });

  it('chooses the dominant document newline style', () => {
    expect(preferredLineEnding('one\r\ntwo\r\n')).toBe('\r\n');
    expect(preferredLineEnding('one\r\ntwo\nthree\r\n')).toBe('\r\n');
    expect(preferredLineEnding('one\ntwo\n')).toBe('\n');
    expect(preferredLineEnding('plain')).toBe('\n');
  });

  it('keeps unchanged CRLF bytes when ordinary text is inserted', () => {
    expect(mergeTextareaEdit('a\r\nz', 'ax\nz', '\r\n')).toBe('ax\r\nz');
  });

  it('turns a newly typed newline into CRLF in a CRLF document', () => {
    const before = 'alpha\r\nbeta\r\n';
    const textarea = 'alpha\nbeta\n\n';
    expect(mergeTextareaEdit(before, textarea, '\r\n')).toBe('alpha\r\nbeta\r\n\r\n');
  });

  it('turns pasted LF blocks into CRLF without rewriting unchanged suffix bytes', () => {
    const before = 'a\r\nz';
    const textarea = 'a\none\ntwo\nz';
    expect(mergeTextareaEdit(before, textarea, '\r\n')).toBe('a\r\none\r\ntwo\r\nz');
  });

  it('keeps LF newlines in an LF document', () => {
    const before = 'alpha\nbeta\n';
    const textarea = 'alpha\nbeta\n\ngamma';
    expect(mergeTextareaEdit(before, textarea, '\n')).toBe('alpha\nbeta\n\ngamma');
  });

  it('preserves a lone CR when it is outside the edited span', () => {
    const before = 'mac\ra\r\nend';
    const textarea = 'mac\na\nend!';
    expect(mergeTextareaEdit(before, textarea, '\r\n')).toBe('mac\ra\r\nend!');
  });

  it('defensively normalises a raw CRLF paste before applying the preferred newline', () => {
    expect(mergeTextareaEdit('a\r\nz', 'a\r\nx\r\nz', '\r\n')).toBe('a\r\nx\r\nz');
  });

  it('uses the preferred newline for a wholesale replacement', () => {
    expect(mergeTextareaEdit('a\r\nb', 'x\ny\n', '\r\n')).toBe('x\r\ny\r\n');
  });

  it('returns the exact original bytes when the logical textarea text is unchanged', () => {
    const before = 'mixed\r\na\nlone\rend';
    expect(mergeTextareaEdit(before, textareaValue(before), '\r\n')).toBe(before);
  });
});
