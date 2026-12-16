/** Pure editor operations shared by the Windows document editor and tests. */

export interface TextMatch {
  start: number;
  end: number;
}

export interface ReplaceAllResult {
  text: string;
  replacements: number;
  caret: number;
}

export interface JsonIssue {
  message: string;
  offset: number;
  line: number;
  column: number;
}

export interface JsonFormatResult {
  formatted: string | null;
  issue: JsonIssue | null;
}

export function jsonIssueLabel(issue: JsonIssue): string {
  return `Line ${issue.line}, column ${issue.column} · ${issue.message}`;
}

/** Non-overlapping plain-text matches in textarea coordinates. */
export function findMatches(text: string, query: string, matchCase = false): TextMatch[] {
  if (!query) return [];
  const haystack = matchCase ? text : text.toLowerCase();
  const needle = matchCase ? query : query.toLowerCase();
  const matches: TextMatch[] = [];
  let from = 0;
  while (from <= haystack.length - needle.length) {
    const at = haystack.indexOf(needle, from);
    if (at < 0) break;
    matches.push({ start: at, end: at + needle.length });
    from = at + needle.length;
  }
  return matches;
}

export function replaceRange(
  text: string,
  match: TextMatch,
  replacement: string,
): { text: string; caret: number } {
  const start = Math.max(0, Math.min(match.start, text.length));
  const end = Math.max(start, Math.min(match.end, text.length));
  const next = text.slice(0, start) + replacement + text.slice(end);
  return { text: next, caret: start + replacement.length };
}

export function replaceAllMatches(
  text: string,
  query: string,
  replacement: string,
  matchCase = false,
): ReplaceAllResult {
  const matches = findMatches(text, query, matchCase);
  if (matches.length === 0) return { text, replacements: 0, caret: 0 };
  let out = '';
  let cursor = 0;
  let lastEnd = 0;
  for (const match of matches) {
    out += text.slice(cursor, match.start) + replacement;
    cursor = match.end;
    lastEnd = out.length;
  }
  out += text.slice(cursor);
  return { text: out, replacements: matches.length, caret: lastEnd };
}

type JsonValue =
  | { type: 'object'; members: Array<[string, JsonValue]> }
  | { type: 'array'; items: JsonValue[] }
  | { type: 'string' | 'number' | 'literal'; raw: string };

class JsonFailure extends Error {
  constructor(readonly issue: JsonIssue) {
    super(issue.message);
  }
}

function lineColumn(text: string, offset: number): { line: number; column: number } {
  const safe = Math.max(0, Math.min(offset, text.length));
  let line = 1;
  let lineStart = 0;
  for (let i = 0; i < safe; i += 1) {
    if (text[i] === '\n') {
      line += 1;
      lineStart = i + 1;
    }
  }
  return { line, column: safe - lineStart + 1 };
}

class Parser {
  private i = 0;

  constructor(private readonly source: string) {}

  parse(): JsonValue {
    this.skipWhitespace();
    if (this.i >= this.source.length) this.fail('Document is empty; expected a value');
    const value = this.readValue();
    this.skipWhitespace();
    if (this.i < this.source.length) {
      this.fail(`Unexpected character '${this.source[this.i]}' after the value`);
    }
    return value;
  }

  private readValue(): JsonValue {
    this.skipWhitespace();
    if (this.i >= this.source.length) this.fail('Expected a value');
    const c = this.source[this.i];
    if (c === '{') return this.readObject();
    if (c === '[') return this.readArray();
    if (c === '"') return { type: 'string', raw: this.readString() };
    if (c === 't') return this.readLiteral('true');
    if (c === 'f') return this.readLiteral('false');
    if (c === 'n') return this.readLiteral('null');
    if (c === '-' || (c >= '0' && c <= '9')) return this.readNumber();
    this.fail(`Unexpected character '${c}'; expected a value`);
  }

  private readObject(): JsonValue {
    const start = this.i;
    this.i += 1;
    const members: Array<[string, JsonValue]> = [];
    this.skipWhitespace();
    if (this.peek('}')) {
      this.i += 1;
      return { type: 'object', members };
    }
    for (;;) {
      this.skipWhitespace();
      if (this.peek('}')) this.fail("Trailing comma before '}'");
      if (!this.peek('"')) this.fail('Expected a quoted property name');
      const keyRaw = this.readString();
      this.skipWhitespace();
      if (!this.peek(':')) this.fail("Expected ':' after the property name");
      this.i += 1;
      const value = this.readValue();
      members.push([keyRaw, value]);
      this.skipWhitespace();
      if (this.peek(',')) {
        this.i += 1;
        this.skipWhitespace();
        if (this.peek('}')) this.fail("Trailing comma before '}'");
      } else if (this.peek('}')) {
        this.i += 1;
        return { type: 'object', members };
      } else if (this.i >= this.source.length) {
        this.fail("Unterminated object; expected '}'", start);
      } else {
        this.fail("Expected ',' or '}' after the property value");
      }
    }
  }

  private readArray(): JsonValue {
    const start = this.i;
    this.i += 1;
    const items: JsonValue[] = [];
    this.skipWhitespace();
    if (this.peek(']')) {
      this.i += 1;
      return { type: 'array', items };
    }
    for (;;) {
      this.skipWhitespace();
      if (this.peek(']')) this.fail("Trailing comma before ']'");
      items.push(this.readValue());
      this.skipWhitespace();
      if (this.peek(',')) {
        this.i += 1;
        this.skipWhitespace();
        if (this.peek(']')) this.fail("Trailing comma before ']'");
      } else if (this.peek(']')) {
        this.i += 1;
        return { type: 'array', items };
      } else if (this.i >= this.source.length) {
        this.fail("Unterminated array; expected ']'", start);
      } else {
        this.fail("Expected ',' or ']' after the array item");
      }
    }
  }

  private readString(): string {
    const start = this.i;
    this.i += 1;
    let out = '"';
    while (this.i < this.source.length) {
      const c = this.source[this.i];
      if (c === '"') {
        this.i += 1;
        return `${out}"`;
      }
      if (c === '\\') {
        if (this.i + 1 >= this.source.length) this.fail('Unterminated escape sequence', this.i);
        const escape = this.source[this.i + 1];
        if (!'"\\/bfnrtu'.includes(escape)) this.fail(`Invalid escape '\\${escape}'`, this.i);
        if (escape === 'u') {
          if (this.i + 5 >= this.source.length) this.fail('Incomplete unicode escape', this.i);
          const hex = this.source.slice(this.i + 2, this.i + 6);
          if (!/^[0-9a-fA-F]{4}$/.test(hex)) this.fail(`Invalid unicode escape '\\u${hex}'`, this.i);
          out += this.source.slice(this.i, this.i + 6);
          this.i += 6;
        } else {
          out += this.source.slice(this.i, this.i + 2);
          this.i += 2;
        }
      } else if (c < ' ') {
        this.fail('Control character in string', this.i);
      } else {
        out += c;
        this.i += 1;
      }
    }
    this.fail('Unterminated string; expected a closing quote', start);
  }

  private readNumber(): JsonValue {
    const start = this.i;
    if (this.peek('-')) this.i += 1;
    if (this.i >= this.source.length) this.fail('Expected a digit', start);
    if (this.source[this.i] === '0') {
      this.i += 1;
      if (this.i < this.source.length && /\d/.test(this.source[this.i])) {
        this.fail('Numbers cannot start with a leading zero', start);
      }
    } else if (this.source[this.i] >= '1' && this.source[this.i] <= '9') {
      while (this.i < this.source.length && /\d/.test(this.source[this.i])) this.i += 1;
    } else {
      this.fail('Expected a digit', this.i);
    }
    if (this.i < this.source.length && this.source[this.i] === '.') {
      this.i += 1;
      if (this.i >= this.source.length || !/\d/.test(this.source[this.i])) {
        this.fail("Expected a digit after '.'", this.i);
      }
      while (this.i < this.source.length && /\d/.test(this.source[this.i])) this.i += 1;
    }
    if (this.i < this.source.length && (this.source[this.i] === 'e' || this.source[this.i] === 'E')) {
      this.i += 1;
      if (this.i < this.source.length && (this.source[this.i] === '+' || this.source[this.i] === '-')) this.i += 1;
      if (this.i >= this.source.length || !/\d/.test(this.source[this.i])) {
        this.fail('Expected an exponent digit', this.i);
      }
      while (this.i < this.source.length && /\d/.test(this.source[this.i])) this.i += 1;
    }
    if (this.i < this.source.length && !' \t\r\n,]}'.includes(this.source[this.i])) {
      this.fail(`Unexpected character '${this.source[this.i]}' in number`, this.i);
    }
    return { type: 'number', raw: this.source.slice(start, this.i) };
  }

  private readLiteral(word: 'true' | 'false' | 'null'): JsonValue {
    if (!this.source.startsWith(word, this.i)) this.fail(`Expected '${word}'`, this.i);
    this.i += word.length;
    if (this.i < this.source.length && !' \t\r\n,]}'.includes(this.source[this.i])) {
      this.fail(`Unexpected character '${this.source[this.i]}' after '${word}'`, this.i);
    }
    return { type: 'literal', raw: word };
  }

  private skipWhitespace() {
    while (this.i < this.source.length && ' \t\r\n'.includes(this.source[this.i])) this.i += 1;
  }

  private peek(c: string): boolean {
    return this.i < this.source.length && this.source[this.i] === c;
  }

  private fail(message: string, at = this.i): never {
    const offset = Math.max(0, Math.min(at, this.source.length));
    const { line, column } = lineColumn(this.source, offset);
    throw new JsonFailure({ message, offset, line, column });
  }
}

function parseJson(text: string): { value: JsonValue | null; issue: JsonIssue | null } {
  if (!text.trim()) {
    return { value: null, issue: { message: 'Document is empty; expected a value', offset: 0, line: 1, column: 1 } };
  }
  try {
    return { value: new Parser(text).parse(), issue: null };
  } catch (error) {
    if (error instanceof JsonFailure) return { value: null, issue: error.issue };
    throw error;
  }
}

function renderJson(value: JsonValue, indent = 0): string {
  const pad = '  '.repeat(indent);
  const childPad = '  '.repeat(indent + 1);
  if (value.type === 'object') {
    if (value.members.length === 0) return '{}';
    return `{\n${value.members
      .map(([key, child]) => `${childPad}${key}: ${renderJson(child, indent + 1)}`)
      .join(',\n')}\n${pad}}`;
  }
  if (value.type === 'array') {
    if (value.items.length === 0) return '[]';
    return `[\n${value.items.map((child) => `${childPad}${renderJson(child, indent + 1)}`).join(',\n')}\n${pad}]`;
  }
  return value.raw;
}

/** Strict JSON validation. The parser is small because formatting must keep
 * property order and raw number/string spelling instead of round-tripping
 * through JavaScript object ordering or number coercion. */
export function validateJson(text: string): JsonIssue | null {
  return parseJson(text).issue;
}

/** Formats with two spaces, preserving member order and raw scalar spelling. */
export function formatJson(text: string): JsonFormatResult {
  const { value, issue } = parseJson(text);
  if (!value) return { formatted: null, issue };
  const trailingNewline = text.endsWith('\n') || text.endsWith('\r');
  return { formatted: renderJson(value) + (trailingNewline ? '\n' : ''), issue: null };
}
