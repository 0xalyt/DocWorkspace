import { render, screen } from '@testing-library/react';
import { describe, expect, it } from 'vitest';
import { MarkdownView, parseInlineMarkdown, parseMarkdown } from '../markdown';

describe('markdown blocks', () => {
  it('parses the document constructs shown by the Android preview', () => {
    const blocks = parseMarkdown(
      '# Title\n\nA paragraph\n\n- one\n- two\n\n1. first\n2. second\n\n> quoted\n\n```\ncode <unsafe>\n```\n\n---',
    );
    expect(blocks.map((block) => block.type)).toEqual([
      'heading',
      'paragraph',
      'bullets',
      'numbered',
      'quote',
      'code',
      'rule',
    ]);
    expect(blocks[5]).toEqual({ type: 'code', text: 'code <unsafe>' });
  });

  it('normalises Windows line endings before parsing', () => {
    const blocks = parseMarkdown('## Heading\r\n\r\nText');
    expect(blocks).toEqual([
      { type: 'heading', level: 2, text: 'Heading' },
      { type: 'paragraph', text: 'Text' },
    ]);
  });
});

describe('markdown inline spans', () => {
  it('parses bold italic strike code and links without HTML', () => {
    expect(parseInlineMarkdown('A **bold** *soft* ~~gone~~ `x = 1` [site](https://example.com)'))
      .toEqual([
        { text: 'A ' },
        { text: 'bold', bold: true },
        { text: ' ' },
        { text: 'soft', italic: true },
        { text: ' ' },
        { text: 'gone', strike: true },
        { text: ' ' },
        { text: 'x = 1', code: true },
        { text: ' ' },
        { text: 'site', linkUrl: 'https://example.com', raw: '[site](https://example.com)' },
      ]);
  });

  it('leaves malformed markup literal', () => {
    expect(parseInlineMarkdown('**not closed and [not a link](https://x')[0].text)
      .toContain('**not closed');
  });
});

describe('MarkdownView rendering', () => {
  it('renders markup as document elements with escaped content', () => {
    render(<MarkdownView source={'# Hello\n\nUse `pnpm test`.\n\n<script>alert(1)</script>'} />);
    expect(screen.getByRole('heading', { name: 'Hello' })).toBeTruthy();
    expect(screen.getByText('pnpm test').tagName).toBe('CODE');
    expect(screen.getByText('<script>alert(1)</script>')).toBeTruthy();
    expect(document.querySelector('script')).toBeNull();
  });

  it('makes safe links usable and refuses unsafe schemes', () => {
    render(<MarkdownView source={'[safe](https://example.com) [bad](javascript:alert(1))'} />);
    const safe = screen.getByRole('link', { name: 'safe' });
    expect(safe.getAttribute('href')).toBe('https://example.com');
    expect(safe.getAttribute('rel')).toContain('noopener');
    expect(screen.queryByRole('link', { name: 'bad' })).toBeNull();
    expect(screen.getByText((content) => content.includes('[bad](javascript:alert(1)'))).toBeTruthy();
  });

  it('renders empty markdown honestly', () => {
    render(<MarkdownView source="" />);
    expect(screen.getByText('Nothing to preview yet.')).toBeTruthy();
  });
});
