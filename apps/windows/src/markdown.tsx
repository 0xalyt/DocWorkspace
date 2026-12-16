import { useMemo } from 'react';

/**
 * A deliberately small Markdown preview, matching the Android editor's
 * supported constructs. Unknown or malformed markup remains literal text: the
 * preview never rewrites the document and never injects HTML.
 */
export type MdBlock =
  | { type: 'heading'; level: number; text: string }
  | { type: 'paragraph'; text: string }
  | { type: 'bullets'; items: string[] }
  | { type: 'numbered'; items: string[] }
  | { type: 'quote'; lines: string[] }
  | { type: 'code'; text: string }
  | { type: 'rule' };

export interface MdInlinePart {
  text: string;
  bold?: boolean;
  italic?: boolean;
  strike?: boolean;
  code?: boolean;
  linkUrl?: string;
  raw?: string;
}

const BULLET = /^[-*+]\s+/;
const NUMBERED = /^\d{1,3}[.)]\s+/;
const HEADING = /^#{1,6}\s+/;

export function parseMarkdown(source: string): MdBlock[] {
  const blocks: MdBlock[] = [];
  const lines = source.replace(/\r\n/g, '\n').replace(/\r/g, '\n').split('\n');
  const paragraph: string[] = [];
  let i = 0;

  const flushParagraph = () => {
    if (paragraph.length > 0) {
      blocks.push({ type: 'paragraph', text: paragraph.join(' ').trim() });
      paragraph.length = 0;
    }
  };

  while (i < lines.length) {
    const trimmed = lines[i].trim();
    if (trimmed.startsWith('```')) {
      flushParagraph();
      i += 1;
      const code: string[] = [];
      while (i < lines.length && !lines[i].trim().startsWith('```')) {
        code.push(lines[i]);
        i += 1;
      }
      if (i < lines.length) i += 1;
      blocks.push({ type: 'code', text: code.join('\n') });
    } else if (trimmed.length === 0) {
      flushParagraph();
      i += 1;
    } else if (HEADING.test(trimmed)) {
      flushParagraph();
      const level = trimmed.match(/^#+/)?.[0].length ?? 1;
      blocks.push({ type: 'heading', level, text: trimmed.slice(level).trim() });
      i += 1;
    } else if (trimmed === '---' || trimmed === '***' || trimmed === '___') {
      flushParagraph();
      blocks.push({ type: 'rule' });
      i += 1;
    } else if (trimmed.startsWith('>')) {
      flushParagraph();
      const quote: string[] = [];
      while (i < lines.length && lines[i].trim().startsWith('>')) {
        quote.push(lines[i].trim().replace(/^>/, '').trim());
        i += 1;
      }
      blocks.push({ type: 'quote', lines: quote });
    } else if (BULLET.test(trimmed)) {
      flushParagraph();
      const items: string[] = [];
      while (i < lines.length && BULLET.test(lines[i].trim())) {
        items.push(lines[i].trim().replace(BULLET, '').trim());
        i += 1;
      }
      blocks.push({ type: 'bullets', items });
    } else if (NUMBERED.test(trimmed)) {
      flushParagraph();
      const items: string[] = [];
      while (i < lines.length && NUMBERED.test(lines[i].trim())) {
        items.push(lines[i].trim().replace(NUMBERED, '').trim());
        i += 1;
      }
      blocks.push({ type: 'numbered', items });
    } else {
      paragraph.push(trimmed);
      i += 1;
    }
  }
  flushParagraph();
  return blocks;
}

function pushLiteral(parts: MdInlinePart[], text: string) {
  if (!text) return;
  const last = parts[parts.length - 1];
  if (last && !last.bold && !last.italic && !last.strike && !last.code && !last.linkUrl) {
    last.text += text;
  } else {
    parts.push({ text });
  }
}

/** Parses the small inline span vocabulary used by the Android preview. */
export function parseInlineMarkdown(text: string): MdInlinePart[] {
  const parts: MdInlinePart[] = [];
  let i = 0;
  while (i < text.length) {
    if (text.startsWith('**', i) || text.startsWith('__', i)) {
      const marker = text.slice(i, i + 2);
      const end = text.indexOf(marker, i + 2);
      if (end > i + 2) {
        parts.push({ text: text.slice(i + 2, end), bold: true });
        i = end + 2;
      } else {
        pushLiteral(parts, text[i]);
        i += 1;
      }
    } else if (text.startsWith('~~', i)) {
      const end = text.indexOf('~~', i + 2);
      if (end > i + 2) {
        parts.push({ text: text.slice(i + 2, end), strike: true });
        i = end + 2;
      } else {
        pushLiteral(parts, text[i]);
        i += 1;
      }
    } else if (text[i] === '`') {
      const end = text.indexOf('`', i + 1);
      if (end > i + 1) {
        parts.push({ text: text.slice(i + 1, end), code: true });
        i = end + 1;
      } else {
        pushLiteral(parts, text[i]);
        i += 1;
      }
    } else if (text[i] === '[') {
      const close = text.indexOf('](', i);
      const end = close > i ? text.indexOf(')', close + 2) : -1;
      if (close > i && end > close) {
        const label = text.slice(i + 1, close);
        const url = text.slice(close + 2, end);
        parts.push({ text: label, linkUrl: url, raw: text.slice(i, end + 1) });
        i = end + 1;
      } else {
        pushLiteral(parts, text[i]);
        i += 1;
      }
    } else if (text[i] === '*' && i + 1 < text.length) {
      const end = text.indexOf('*', i + 1);
      if (end > i + 1) {
        parts.push({ text: text.slice(i + 1, end), italic: true });
        i = end + 1;
      } else {
        pushLiteral(parts, text[i]);
        i += 1;
      }
    } else {
      pushLiteral(parts, text[i]);
      i += 1;
    }
  }
  return parts;
}

function safeLink(url: string): boolean {
  return /^(https?:\/\/|mailto:)[^\s<>"']+$/i.test(url.trim());
}

function Inline({ text }: { text: string }) {
  const parts = useMemo(() => parseInlineMarkdown(text), [text]);
  return (
    <>
      {parts.map((part, index) => {
        if (part.code) return <code key={index}>{part.text}</code>;
        if (part.linkUrl) {
          if (!safeLink(part.linkUrl)) return <span key={index}>{part.raw ?? part.text}</span>;
          return (
            <a key={index} href={part.linkUrl.trim()} target="_blank" rel="noopener noreferrer">
              {part.text}
            </a>
          );
        }
        if (part.bold) return <strong key={index}>{part.text}</strong>;
        if (part.italic) return <em key={index}>{part.text}</em>;
        if (part.strike) return <s key={index}>{part.text}</s>;
        return <span key={index}>{part.text}</span>;
      })}
    </>
  );
}

export function MarkdownView({ source }: { source: string }) {
  const blocks = useMemo(() => parseMarkdown(source), [source]);
  if (blocks.length === 0) {
    return <div className="editor markdown-preview markdown-empty">Nothing to preview yet.</div>;
  }
  return (
    <div className="editor markdown-preview" role="document" aria-label="Markdown preview">
      {blocks.map((block, index) => {
        switch (block.type) {
          case 'heading': {
            const Tag = (`h${Math.min(block.level, 4)}`) as 'h1' | 'h2' | 'h3' | 'h4';
            return (
              <Tag key={index} className={`md-h${block.level}`}>
                <Inline text={block.text} />
              </Tag>
            );
          }
          case 'paragraph':
            return (
              <p key={index}>
                <Inline text={block.text} />
              </p>
            );
          case 'bullets':
            return (
              <ul key={index}>
                {block.items.map((item, itemIndex) => (
                  <li key={itemIndex}>
                    <Inline text={item} />
                  </li>
                ))}
              </ul>
            );
          case 'numbered':
            return (
              <ol key={index}>
                {block.items.map((item, itemIndex) => (
                  <li key={itemIndex}>
                    <Inline text={item} />
                  </li>
                ))}
              </ol>
            );
          case 'quote':
            return (
              <blockquote key={index}>
                {block.lines.filter((line) => line.length > 0).map((line, lineIndex) => (
                  <p key={lineIndex}>
                    <Inline text={line} />
                  </p>
                ))}
              </blockquote>
            );
          case 'code':
            return (
              <pre key={index}>
                <code>{block.text}</code>
              </pre>
            );
          case 'rule':
            return <hr key={index} />;
        }
      })}
    </div>
  );
}
