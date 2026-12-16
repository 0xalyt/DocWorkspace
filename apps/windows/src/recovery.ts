/** Host snapshot boundary mirrored for honest delete/recovery copy. */
export const SNAPSHOT_MAX_BYTES = 8 * 1024 * 1024;

const TEXT_PREVIEW_EXTENSIONS = new Set([
  'txt',
  'md',
  'markdown',
  'mdx',
  'json',
  'jsonc',
  'xml',
  'html',
  'htm',
  'xhtml',
  'csv',
  'tsv',
  'log',
  'yaml',
  'yml',
  'toml',
  'ini',
  'css',
  'js',
  'ts',
  'jsx',
  'tsx',
  'rs',
  'py',
  'java',
  'kt',
  'c',
  'h',
  'cpp',
  'hpp',
  'go',
  'sh',
  'sql',
  'cfg',
  'conf',
  'tex',
  'rst',
]);

export function snapshotEligible(sizeBytes: number): boolean {
  return sizeBytes >= 0 && sizeBytes <= SNAPSHOT_MAX_BYTES;
}

export function canPreviewRecovery(name: string): boolean {
  const dot = name.lastIndexOf('.');
  if (dot <= 0 || dot === name.length - 1) return true;
  return TEXT_PREVIEW_EXTENSIONS.has(name.slice(dot + 1).toLowerCase());
}
