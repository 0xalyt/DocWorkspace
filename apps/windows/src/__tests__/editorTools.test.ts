import { describe, expect, it } from 'vitest';
import { findMatches, formatJson, replaceAllMatches, replaceRange, validateJson } from '../editorTools';

describe('editor find and replace', () => {
  it('finds case-insensitive non-overlapping matches', () => {
    expect(findMatches('One one ONE', 'one')).toEqual([
      { start: 0, end: 3 },
      { start: 4, end: 7 },
      { start: 8, end: 11 },
    ]);
    expect(findMatches('aaaa', 'aa')).toEqual([
      { start: 0, end: 2 },
      { start: 2, end: 4 },
    ]);
    expect(findMatches('One one', 'one', true)).toEqual([{ start: 4, end: 7 }]);
  });

  it('replaces one range and places the caret after the replacement', () => {
    expect(replaceRange('alpha beta', { start: 0, end: 5 }, 'gamma')).toEqual({
      text: 'gamma beta',
      caret: 5,
    });
  });

  it('replaces every match without re-matching replacement text', () => {
    expect(replaceAllMatches('aa aa', 'aa', 'aaaa')).toEqual({
      text: 'aaaa aaaa',
      replacements: 2,
      caret: 9,
    });
  });
});

describe('strict JSON tools', () => {
  it('formats objects in source order with raw scalar spelling', () => {
    const source = '{"2":1e+00,"1":"\\u0041","nested":[{"x":true}],"z":null}';
    expect(formatJson(source)).toEqual({
      issue: null,
      formatted: '{\n  "2": 1e+00,\n  "1": "\\u0041",\n  "nested": [\n    {\n      "x": true\n    }\n  ],\n  "z": null\n}',
    });
  });

  it('keeps whether the source document ended in a newline', () => {
    expect(formatJson('{"a":1}\n').formatted).toBe('{\n  "a": 1\n}\n');
    expect(formatJson('{"a":1}').formatted).toBe('{\n  "a": 1\n}');
  });

  it('accepts scalar JSON documents', () => {
    expect(validateJson('123')).toBeNull();
    expect(formatJson('"text"').formatted).toBe('"text"');
  });

  it('reports a trailing comma with line and column', () => {
    const issue = validateJson('{\n  "a": 1,\n}');
    expect(issue?.message).toBe("Trailing comma before '}'");
    expect(issue?.line).toBe(3);
    expect(issue?.column).toBe(1);
  });

  it('rejects invalid escapes and malformed numbers', () => {
    expect(validateJson('"\\q"')?.message).toContain('Invalid escape');
    expect(validateJson('01')?.message).toContain('leading zero');
    expect(validateJson('[1,]')?.message).toBe("Trailing comma before ']'");
  });
});
