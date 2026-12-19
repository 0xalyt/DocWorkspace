import type { IconName } from './components';

export interface TypeVisual {
  icon: IconName;
  family: string;
}

const ARCHIVE_EXT = new Set(['zip', 'rar', '7z', 'tar', 'gz']);
const DOC_EXT = new Set(['doc', 'docx', 'odt', 'txt', 'md', 'rtf']);
const SHEET_EXT = new Set(['xls', 'xlsx', 'csv', 'ods']);
const SLIDES_EXT = new Set(['ppt', 'pptx', 'odp', 'key']);
const IMAGE_EXT = new Set(['png', 'jpg', 'jpeg', 'gif', 'webp', 'bmp', 'tiff', 'svg', 'heic']);
const MEDIA_EXT = new Set(['mp4', 'mkv', 'mov', 'avi', 'webm', 'mp3', 'flac', 'wav', 'ogg', 'm4a']);
const CODE_EXT = new Set(['py', 'js', 'ts', 'html', 'css', 'java', 'kt', 'rs', 'c', 'cpp', 'h', 'sh', 'sql']);

/**
 * The family a file belongs to, as a glyph and a tint. Folders are places, not
 * formats, and keep their own identity. Color never carries meaning alone —
 * the glyph shape differs per family too. Capability wins; the extension is
 * the fallback for rows that do not carry one (the indexer classifies browse
 * entries, but recent-file rows only carry a name).
 */
export function typeVisualFor(name: string, capability: string, isFolder: boolean): TypeVisual {
  if (isFolder) return { icon: 'folder', family: 'folder' };
  const ext = name.includes('.') ? name.split('.').pop()!.toLowerCase() : '';
  if (capability === 'pdf' || ext === 'pdf') return { icon: 'file', family: 'pdf' };
  if (capability === 'image' || IMAGE_EXT.has(ext)) return { icon: 'type-image', family: 'image' };
  if (capability === 'audio' || capability === 'video' || MEDIA_EXT.has(ext))
    return { icon: 'type-media', family: 'media' };
  if (capability === 'json' || capability === 'xml' || CODE_EXT.has(ext))
    return { icon: 'type-code', family: 'code' };
  if (capability === 'spreadsheet' || SHEET_EXT.has(ext)) return { icon: 'type-sheet', family: 'sheet' };
  if (capability === 'presentation' || SLIDES_EXT.has(ext)) return { icon: 'type-slides', family: 'slides' };
  if (['word', 'rtf', 'text', 'markdown'].includes(capability) || DOC_EXT.has(ext))
    return { icon: 'type-doc', family: 'doc' };
  if (ARCHIVE_EXT.has(ext)) return { icon: 'type-archive', family: 'archive' };
  return { icon: 'file', family: 'other' };
}
