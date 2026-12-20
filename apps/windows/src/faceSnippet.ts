/**
 * A face reads like the document, not its source: markup noise is stripped,
 * paragraph breaks collapse, and the result is capped small — it is a face,
 * not a reader. Shared by every surface that presents a document as a tile:
 * the Overview's recents and the browsing grid. The phone carries the same
 * rule in its own code.
 */
export function faceSnippet(raw: string): string {
  return raw
    .trim()
    .replace(/^\s{0,3}#{1,6}\s+/gm, '')
    .replace(/^\s*[-*+]\s+/gm, '\u00b7 ')
    .replace(/\n{2,}/g, '\n')
    .slice(0, 600);
}

/** Extensions whose text the host can honestly extract while indexing. */
export const TEXT_FACE_EXTS = new Set([
  'txt', 'md', 'markdown', 'mdx', 'json', 'jsonc', 'xml', 'html', 'htm', 'csv', 'tsv', 'log',
  'yaml', 'yml', 'toml', 'ini', 'css', 'js', 'ts', 'jsx', 'tsx', 'py', 'java', 'kt', 'rs',
  'c', 'h', 'cpp', 'hpp', 'go', 'sh', 'sql', 'cfg', 'conf', 'tex', 'rst', 'docx', 'xlsx', 'pptx', 'pdf', 'rtf',
]);
