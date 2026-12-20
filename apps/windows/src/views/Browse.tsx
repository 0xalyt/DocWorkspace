import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { createPortal } from 'react-dom';
import type { DragEvent as ReactDragEvent, KeyboardEvent as ReactKeyboardEvent, MouseEvent as ReactMouseEvent } from 'react';
import * as api from '../api';
import {
  rememberRowCount,
  Badge,
  Banner,
  Dialog,
  Empty,
  Icon,
  IconButton,
  SearchField,
  SkeletonRows,
  Spinner,
} from '../components';
import { FILTERS, matchesFilter } from '../fileFilters';
import { PdfPages, usePdfDocument } from '../PdfReader';
import type { FilterKey } from '../fileFilters';
import { formatBytes, formatTime, plural, timeAgo } from '../format';
import { typeVisualFor } from '../typeVisual';
import { faceSnippet, TEXT_FACE_EXTS } from '../faceSnippet';
import { observeRow, useImageThumbnailState } from '../thumbnails';
import type { RowThumbnail } from '../thumbnails';
import { indexStateFingerprint } from '../freshness';
import { canPreviewRecovery } from '../recovery';
import type {
  DeleteResult,
  DeletedRecovery,
  Entry,
  EntryChange,
  FolderDeletionRecovery,
  HostInfo,
  Root,
  ShareSearchReport,
  VersionInfo,
  WorkspaceStats,
} from '../types';

function folderRecoveryContents(item: FolderDeletionRecovery): string {
  if (item.file_count < 0 || item.folder_count < 0 || item.total_bytes < 0 || item.link_count < 0) {
    return 'contents not counted';
  }
  if (item.file_count === 0 && item.folder_count === 0 && item.link_count === 0) return 'empty';
  const links = item.link_count > 0 ? ` · ${plural(item.link_count, 'link')}` : '';
  return `${plural(item.file_count, 'file')} · ${plural(item.folder_count, 'folder')}${links} · ${formatBytes(item.total_bytes)}`;
}

function folderRecoverySentence(item: FolderDeletionRecovery): string {
  if (item.file_count < 0 || item.folder_count < 0 || item.link_count < 0) {
    return 'Its exact contents were not counted, but the whole recovery tree returns.';
  }
  if (item.file_count === 0 && item.folder_count === 0 && item.link_count === 0) {
    return 'It was empty when deleted.';
  }
  const links = item.link_count > 0 ? ` and ${plural(item.link_count, 'link')}` : '';
  return `It contains ${plural(item.file_count, 'file')}, ${plural(item.folder_count, 'folder')}${links}.`;
}

interface Props {
  onOpen: (fileId: string) => void;
  notify: (text: string, tone?: 'success' | 'warning' | 'danger') => void;
  onOpenSettings: () => void;
  onOpenDevices: () => void;
  host: HostInfo | null;
  stats: WorkspaceStats | null;
  /** Null while the device list is still loading. */
  deviceCount: number | null;
}

type SortKey = 'name' | 'newest' | 'size';

const CAPABILITY_LABEL: Record<string, string> = {
  text: 'Text document',
  markdown: 'Markdown document',
  json: 'JSON document',
  xml: 'XML document',
  pdf: 'PDF document',
  word: 'Word document',
  spreadsheet: 'Spreadsheet',
  presentation: 'Presentation',
  rtf: 'Rich text document',
  image: 'Image',
  audio: 'Audio',
  video: 'Video',
  binary: 'Binary file',
  folder: 'Folder',
};

/** Last two segments, so a long path stays readable in a narrow rail. */
function tailPath(path: string): string {
  const parts = path.split(/[\\/]/).filter(Boolean);
  return parts.slice(-2).join('\\');
}

/**
 * Formats this window can display itself. They stay inside DocWorkspace even on a
 * View-only share, where the editor opens read-only — handing them to Notepad
 * would quietly turn a View-only grant into an editable file.
 */
const TEXT_CAPABILITIES = new Set(['text', 'markdown', 'json', 'xml']);

/** Short badge for formats that leave the app; the details pane says where to. */
/** What the row is, in a word the user already uses for it. */
function kindLabel(entry: Entry): string {
  if (entry.kind === 'folder') return 'Folder';
  return CAPABILITY_LABEL[entry.capability] ?? 'Document';
}




function useImageThumbnail(entry: Entry, active: boolean, edge = 192): RowThumbnail | null {
  return useImageThumbnailState(entry, active, edge).thumbnail;
}

/**
 * Derived host-rendered image preview. It loads only when the row approaches
 * the viewport, because a large folder must not decode hundreds of images just
 * because they exist in the list. Failure falls back to the quiet type glyph;
 * the preview is never document evidence.
 */
function RowVisual({ entry }: { entry: Entry }) {
  const element = useRef<HTMLSpanElement>(null);
  const [nearViewport, setNearViewport] = useState(false);
  const thumbnail = useImageThumbnail(entry, nearViewport);

  useEffect(() => {
    const node = element.current;
    if (!node || entry.capability !== 'image' || entry.missing) return;
    return observeRow(node, () => setNearViewport(true));
  }, [entry.capability, entry.missing]);

  const isImage = entry.kind === 'file' && entry.capability === 'image';
  return (
    <span ref={element} className={`icon-box tint-${typeVisualFor(entry.name, entry.capability, entry.kind === 'folder').family} ${isImage ? 'image-thumb' : ''}`}>
      {isImage && thumbnail ? (
        <img src={thumbnail.url} alt="" aria-hidden />
      ) : (
        <Icon name={typeVisualFor(entry.name, entry.capability, entry.kind === 'folder').icon} size={16} />
      )}
    </span>
  );
}

/**
 * The grid-face of a document: a large derived thumbnail for images, or the
 * family's tinted tile at reading distance. The tile is not decoration — in a
 * grid it is the only type signal the card has, so it carries the family
 * color the row glyph carries in the list. Loads lazily for the same reason
 * rows do; failure is the quiet tile, never a broken frame.
 */
function GridVisual({ entry }: { entry: Entry }) {
  const element = useRef<HTMLSpanElement>(null);
  const [nearViewport, setNearViewport] = useState(false);
  const thumbnail = useImageThumbnail(entry, nearViewport, 384);

  useEffect(() => {
    const node = element.current;
    if (!node || entry.missing) return;
    const ext = entry.name.includes('.') ? entry.name.split('.')!.pop()!.toLowerCase() : '';
    const usesViewport = entry.capability === 'image' || (entry.kind === 'file' && TEXT_FACE_EXTS.has(ext));
    if (!usesViewport) return;
    return observeRow(node, () => setNearViewport(true));
  }, [entry.capability, entry.missing, entry.name, entry.kind]);

  const isImage = entry.kind === 'file' && entry.capability === 'image';
  const visual = typeVisualFor(entry.name, entry.capability, entry.kind === 'folder');
  // A document's face is its content, here exactly as on the phone and on
  // the Overview: the first lines the indexer already extracted, noise
  // stripped, dissolving at the foot. Loaded only when the card nears the
  // viewport — a grid can hold hundreds of tiles.
  const ext = entry.name.includes('.') ? entry.name.split('.')!.pop()!.toLowerCase() : '';
  const wantsSnippet =
    entry.kind === 'file' && !isImage && !entry.missing && TEXT_FACE_EXTS.has(ext);
  const [snippet, setSnippet] = useState<string | null>(null);
  useEffect(() => {
    if (!wantsSnippet || !nearViewport || !entry.file_id) return undefined;
    let live = true;
    api
      .fileTextPreview(entry.file_id)
      .then((result) => {
        if (live && result.status === 'ready' && result.text.trim().length > 0) {
          setSnippet(faceSnippet(result.text));
        }
      })
      .catch(() => undefined);
    return () => {
      live = false;
    };
  }, [wantsSnippet, nearViewport, entry.file_id, entry.rev]);
  if (isImage && thumbnail) {
    return (
      <span ref={element} className="doc-card-face has-thumb" aria-hidden>
        <img src={thumbnail.url} alt="" aria-hidden />
      </span>
    );
  }
  return (
    <span ref={element} className={`doc-card-face tile-${visual.family}`} aria-hidden>
      {snippet ? (
        <span className="card-face-snippet">{snippet}</span>
      ) : (
        <Icon name={visual.icon} size={38} strokeWidth={1.4} />
      )}
    </span>
  );
}

/** A sharper derived preview in details, using the same verification/cache pipeline. */
function DetailsImagePreview({ entry }: { entry: Entry }) {
  const thumbnail = useImageThumbnail(entry, true, 384);
  if (!thumbnail) return null;
  return (
    <div className="details-image-preview" aria-hidden>
      <img src={thumbnail.url} width={thumbnail.width} height={thumbnail.height} alt="" />
    </div>
  );
}

/** Formats with a real extraction path on the host: text the indexer already
 * read, so previewing it in the inspector costs one local SQLite read. */
const TEXT_PREVIEW_CAPABILITIES = new Set([
  'text',
  'markdown',
  'json',
  'xml',
  'rtf',
  'word',
  'spreadsheet',
  'presentation',
  'pdf',
]);

// Formats the reading surface can honestly present as extracted text. The
// reader is presentation data only (DECISIONS A-89): the original bytes stay
// the document, and the layoutful original is one explicit action away.
const READER_CAPABILITIES = new Set(['rtf', 'word', 'spreadsheet', 'presentation', 'pdf']);

/**
 * Read-only document text in the inspector. Like the image preview, it is
 * presentation data only: the host caps it, and the original bytes still
 * belong to Open. Empty, pending or unreadable documents render nothing —
 * the inspector does not nag about a format detail.
 */
function DetailsTextPreview({ entry }: { entry: Entry }) {
  const [preview, setPreview] = useState<{ text: string; truncated: boolean; structure: string } | null>(null);
  useEffect(() => {
    let cancelled = false;
    setPreview(null);
    if (!entry.file_id) return;
    api
      .fileTextPreview(entry.file_id)
      .then((result) => {
        if (cancelled) return;
        if (result.status === 'ready' && result.text.trim().length > 0) {
          setPreview({ text: result.text, truncated: result.truncated, structure: result.structure ?? '' });
        }
      })
      .catch(() => undefined);
    return () => {
      cancelled = true;
    };
  }, [entry.file_id]);
  if (!preview) return null;
  return (
    <div className="details-text-preview">
      <span className="eyebrow">Preview</span>
      <StructuredDocumentText text={preview.text} structure={preview.structure} />
      {preview.truncated ? <span className="small faint">Shortened — open the document for the full text.</span> : null}
    </div>
  );
}

/** Full in-workspace image viewing. The large preview is still derived and
 * hash-checked; opening the original in another app remains an explicit action. */
function DocumentReaderDialog({
  entry,
  onClose,
  onOpenExternal,
}: {
  entry: Entry;
  onClose: () => void;
  onOpenExternal: () => void;
}) {
  const [state, setState] = useState<
    | { phase: 'loading' }
    | { phase: 'ready'; text: string; truncated: boolean; structure: string }
    | { phase: 'empty' }
    | { phase: 'failed'; message: string }
  >({ phase: 'loading' });
  // A PDF is more than its text: the pages render from the original bytes and
  // replace the reading once they exist. If rendering fails, the text below
  // remains the honest fallback rather than an empty stage.
  const pdf = usePdfDocument(entry.capability === 'pdf' ? entry.file_id : null);

  useEffect(() => {
    let cancelled = false;
    setState({ phase: 'loading' });
    if (!entry.file_id) return;
    api
      .fileTextPreview(entry.file_id)
      .then((result) => {
        if (cancelled) return;
        if (result.status === 'ready' && result.text.trim().length > 0) {
          setState({ phase: 'ready', text: result.text, truncated: result.truncated, structure: result.structure ?? '' });
        } else if (result.status === 'ready' || result.status === 'empty') {
          setState({ phase: 'empty' });
        } else {
          setState({ phase: 'failed', message: 'The PC could not read text out of this document.' });
        }
      })
      .catch((error) => {
        if (!cancelled) setState({ phase: 'failed', message: api.errorText(error) });
      });
    return () => {
      cancelled = true;
    };
  }, [entry.file_id, entry.rev]);

  return (
    <Dialog
      title={entry.name}
      onClose={onClose}
      wide
      className="document-reader-dialog"
      actions={
        <>
          <button className="btn" onClick={onOpenExternal}>
            Open in default app
          </button>
          <button className="btn btn-primary" data-autofocus="true" onClick={onClose}>
            Done
          </button>
        </>
      }
    >
      {state.phase === 'loading' ? (
        <div className="image-viewer-message">
          <Spinner />
          <span>Reading the document…</span>
        </div>
      ) : state.phase === 'ready' && pdf.phase === 'ready' ? (
        <div className="document-reader-body pdf-reader-body">
          <PdfPages doc={pdf.doc} />
        </div>
      ) : state.phase === 'ready' ? (
        <>
          <div className="document-reader-body">
            {parseTextSections(state.text, entry.capability === 'spreadsheet') ? (
              parseTextSections(state.text, entry.capability === 'spreadsheet')!.map((section, sectionIndex) => (
                <div key={sectionIndex} className="sheet-section">
                  {section.title ? <span className="eyebrow sheet-title">{section.title}</span> : null}
                  {section.tabular ? (
                    <table className="sheet-table">
                      <tbody>
                        {section.rows.map((row, rowIndex) => (
                          <tr key={rowIndex}>
                            {row.map((cell, cellIndex) =>
                              rowIndex === 0 ? (
                                <th key={cellIndex} scope="col">
                                  {cell}
                                </th>
                              ) : (
                                <td key={cellIndex}>{cell}</td>
                              ),
                            )}
                          </tr>
                        ))}
                      </tbody>
                    </table>
                  ) : (
                    <pre>{section.lines.join('\n')}</pre>
                  )}
                </div>
              ))
            ) : (
              <StructuredDocumentText text={state.text} structure={state.structure} />
            )}
          </div>
          <p className="small faint image-viewer-note">
            Text read out of the document — the layout is only in the original
            {state.truncated ? ' · shortened; open in the default app for the complete document' : ''}.
          </p>
        </>
      ) : state.phase === 'empty' ? (
        <div className="image-viewer-message">
          <Icon name="file" size={28} />
          <strong>No readable text in this document</strong>
          <span>The original may still hold images or layout. Open it in the default app to see it.</span>
        </div>
      ) : (
        <div className="image-viewer-message">
          <Icon name="file" size={28} />
          <strong>Could not read this document</strong>
          <span>{state.message}</span>
        </div>
      )}
    </Dialog>
  );
}

/** Extracted document text with its heading structure back. Marks are
 * `line:level` pairs from the extractor; lines without a mark render as
 * ordinary reading text. Unknown or absent marks degrade to the flat reading
 * rather than hiding anything. */
function StructuredDocumentText({ text, structure }: { text: string; structure: string }) {
  const marks = new Map<number, number>();
  if (structure) {
    for (const pair of structure.split(',')) {
      const [line, level] = pair.split(':').map(Number);
      if (Number.isFinite(line) && Number.isFinite(level) && level >= 1 && level <= 3) marks.set(line, level);
    }
  }
  if (marks.size === 0) return <pre>{text}</pre>;
  const lines = text.split('\n');
  return (
    <div className="structured-document">
      {lines.map((line, index) => {
        const level = marks.get(index);
        if (level && line.trim()) {
          const Tag = (`h${level + 1}`) as 'h2' | 'h3' | 'h4';
          return <Tag key={index} className={`structured-heading structured-h${level}`}>{line}</Tag>;
        }
        return <span key={index} className="structured-line">{line}</span>;
      })}
    </div>
  );
}

/** Sections separated by the extractor's marker line (control byte 0x01 +
 * a caption): workbook sheets, and now slides, notes and comments in decks.
 * A section whose rows carry tab cells renders as a table; a text section
 * reads as text. Returns null when no marker exists at all. */
type TextSection = { title: string | null; tabular: boolean; rows: string[][]; lines: string[] };

function parseTextSections(text: string, tabularFallback: boolean): TextSection[] | null {
  // Single-sheet workbooks carry no marker at all; they still read as a
  // table when the caller knows the format is a spreadsheet.
  if (!text.includes('\u0001')) {
    if (!tabularFallback || !text.includes('\t')) return null;
  }
  const lines = text.replace(/\n+$/, '').split('\n');
  const sections: TextSection[] = [];
  let title: string | null = null;
  let current: string[] = [];
  const flush = () => {
    const meaningful = current.filter((line) => line.trim().length > 0);
    if (meaningful.length === 0) {
      current = [];
      return;
    }
    const rows = meaningful.map((line) => line.split('\t'));
    const width = Math.max(...rows.map((row) => row.length));
    const tabular = rows.some((row) => row.length > 1);
    sections.push({
      title,
      tabular,
      rows: rows.map((row) => [...row, ...Array(width - row.length).fill('')]),
      lines: meaningful,
    });
    current = [];
  };
  for (const line of lines) {
    if (line.startsWith('\u0001')) {
      flush();
      title = line.slice(1);
      continue;
    }
    current.push(line);
  }
  flush();
  return sections.length > 0 ? sections : null;
}

/** Text-ish archive entries can be read in place; the list mirrors the
 * shared capability families. Everything else gets the honest notice rather
 * than binary noise. */
const ARCHIVE_TEXT_EXTENSIONS = new Set([
  'txt', 'md', 'markdown', 'mdx', 'json', 'jsonc', 'xml', 'html', 'htm', 'xhtml',
  'csv', 'tsv', 'log', 'yaml', 'yml', 'toml', 'ini', 'css', 'js', 'ts', 'jsx', 'tsx',
  'rs', 'py', 'java', 'kt', 'c', 'h', 'cpp', 'hpp', 'go', 'sh', 'sql', 'cfg', 'conf',
  'tex', 'rst',
]);

function archiveEntryIsText(path: string): boolean {
  const dot = path.lastIndexOf('.');
  if (dot <= 0 || dot === path.length - 1) return true;
  return ARCHIVE_TEXT_EXTENSIONS.has(path.slice(dot + 1).toLowerCase());
}

/** Read-only browsing of a zip archive. The listing is what the archive
 * itself records — never extraction, never a writable view — so the rule
 * about verified bytes stays intact: contents are presentation data. */
function ArchiveDialog({
  entry,
  onClose,
  onOpenExternal,
}: {
  entry: Entry;
  onClose: () => void;
  onOpenExternal: () => void;
}) {
  const [state, setState] = useState<
    | { phase: 'loading' }
    | {
        phase: 'ready';
        entries: { path: string; size: number; is_dir: boolean }[];
        entryCount: number;
        shortened: boolean;
        totalSize: number;
      }
    | { phase: 'too_large'; size: number }
    | { phase: 'failed'; message: string }
  >({ phase: 'loading' });
  const [reading, setReading] = useState<
    | { phase: 'loading'; path: string }
    | { phase: 'ready'; path: string; text: string; truncated: boolean; size: number }
    | { phase: 'failed'; path: string; message: string }
    | null
  >(null);

  useEffect(() => {
    let cancelled = false;
    setState({ phase: 'loading' });
    if (!entry.file_id) return;
    api
      .archiveListing(entry.file_id)
      .then((result) => {
        if (cancelled) return;
        if (result.status === 'too_large') {
          setState({ phase: 'too_large', size: result.size ?? entry.size });
          return;
        }
        if (result.status !== 'ready' || !result.entries) {
          setState({ phase: 'failed', message: 'The archive could not be read.' });
          return;
        }
        setState({
          phase: 'ready',
          entries: result.entries,
          entryCount: result.entry_count ?? result.entries.length,
          shortened: result.shortened ?? false,
          totalSize: result.total_size ?? 0,
        });
      })
      .catch((error) => {
        if (!cancelled) setState({ phase: 'failed', message: api.errorText(error) });
      });
    return () => {
      cancelled = true;
    };
  }, [entry.file_id, entry.rev, entry.size]);

  const openEntry = (item: { path: string; size: number }) => {
    if (!entry.file_id) return;
    if (!archiveEntryIsText(item.path)) {
      setReading({
        phase: 'failed',
        path: item.path,
        message: 'This entry is not text, so it cannot be read in place. Open the original archive instead.',
      });
      return;
    }
    setReading({ phase: 'loading', path: item.path });
    api
      .archiveEntryText(entry.file_id, item.path)
      .then((result) => {
        if (result.status === 'too_large') {
          setReading({
            phase: 'failed',
            path: item.path,
            message: 'This entry is too large to read in place. Open the original archive instead.',
          });
          return;
        }
        if (result.status !== 'ready' || result.text == null) {
          setReading({ phase: 'failed', path: item.path, message: 'This entry could not be read.' });
          return;
        }
        setReading({
          phase: 'ready',
          path: item.path,
          text: result.text,
          truncated: result.truncated ?? false,
          size: result.size ?? item.size,
        });
      })
      .catch((error) => {
        setReading({ phase: 'failed', path: item.path, message: api.errorText(error) });
      });
  };

  return (
    <Dialog
      title={entry.name}
      onClose={onClose}
      actions={
        <>
          <button type="button" className="btn" onClick={onOpenExternal}>
            Open in default app
          </button>
          <button type="button" className="btn btn-primary" onClick={onClose} autoFocus>
            Done
          </button>
        </>
      }
    >
      {state.phase === 'loading' ? (
        <div className="image-viewer-message">
          <span className="spinner" aria-hidden />
          <span>Reading the archive…</span>
        </div>
      ) : state.phase === 'too_large' ? (
        <div className="image-viewer-message">
          <Icon name="file" size={28} />
          <strong>This archive is too large to list here</strong>
          <span>
            At {formatBytes(state.size)} it is beyond what the window reads comfortably. Open it in
            the default app instead.
          </span>
        </div>
      ) : state.phase === 'failed' ? (
        <div className="image-viewer-message">
          <Icon name="file" size={28} />
          <strong>Could not read this archive</strong>
          <span>{state.message}</span>
        </div>
      ) : state.phase === 'ready' && state.entries.length === 0 ? (
        <div className="image-viewer-message">
          <Icon name="file" size={28} />
          <strong>This archive is empty</strong>
          <span>Nothing is packed inside it.</span>
        </div>
      ) : state.phase === 'ready' && reading != null ? (
        <div className="archive-reading">
          <button type="button" className="archive-back" onClick={() => setReading(null)}>
            ← Archive contents
          </button>
          <div className="archive-reading-path" title={reading.path}>
            {reading.path}
          </div>
          {reading.phase === 'loading' ? (
            <div className="image-viewer-message">
              <span className="spinner" aria-hidden />
              <span>Reading inside the archive…</span>
            </div>
          ) : reading.phase === 'failed' ? (
            <div className="image-viewer-message">
              <Icon name="file" size={28} />
              <span>{reading.message}</span>
            </div>
          ) : (
            <>
              <pre className="archive-reading-text">{reading.text}</pre>
              <p className="small faint image-viewer-note">
                Read-only inside the archive
                {reading.truncated ? ' · shortened here, the archive holds the rest' : ''}
              </p>
            </>
          )}
        </div>
      ) : state.phase === 'ready' ? (
        <>
          <div className="archive-list" role="list" aria-label="Archive contents">
            {state.entries.map((item) => (
              <div className="archive-row" role="listitem" key={item.path}>
                <span className={`tint-${typeVisualFor(item.path, '', item.is_dir).family} archive-row-icon`} aria-hidden>
                  <Icon name={typeVisualFor(item.path, '', item.is_dir).icon} size={15} />
                </span>
                {item.is_dir ? (
                  <span className="archive-row-path" title={item.path}>
                    {item.path}
                  </span>
                ) : (
                  <button
                    type="button"
                    className="archive-row-path archive-row-open"
                    title={`Read ${item.path} inside the archive`}
                    onClick={() => openEntry(item)}
                  >
                    {item.path}
                  </button>
                )}
                <span className="archive-row-size">{item.is_dir ? '' : formatBytes(item.size)}</span>
              </div>
            ))}
          </div>
          <p className="small faint image-viewer-note">
            {state.entryCount} {state.entryCount === 1 ? 'item' : 'items'} ·{' '}
            {formatBytes(state.totalSize)} unpacked
            {state.shortened ? ' · listing shortened; open in the default app for everything' : ''}
            {' '}· contents are read-only here
          </p>
        </>
      ) : null}
    </Dialog>
  );
}

/** In-window playback reads the original bytes through the IPC bridge and
 * hands them to the element as a blob. The cap is honest: very large files
 * say their size instead of pretending, and the default player stays one
 * action away. Nothing is written anywhere — playback changes no bytes. */
function MediaPlayerDialog({
  entry,
  onClose,
  onOpenExternal,
}: {
  entry: Entry;
  onClose: () => void;
  onOpenExternal: () => void;
}) {
  const [state, setState] = useState<
    | { phase: 'loading' }
    | { phase: 'ready'; url: string }
    | { phase: 'too_large'; size: number }
    | { phase: 'failed'; message: string }
  >({ phase: 'loading' });
  const isVideo = entry.capability === 'video';

  useEffect(() => {
    let cancelled = false;
    let objectUrl: string | null = null;
    setState({ phase: 'loading' });
    if (!entry.file_id) return;
    (async () => {
      try {
        const info = await api.readMediaInfo(entry.file_id as string);
        if (cancelled) return;
        if (info.status === 'too_large') {
          setState({ phase: 'too_large', size: info.size ?? entry.size });
          return;
        }
        if (info.status !== 'ready' || !info.mime) {
          setState({ phase: 'failed', message: 'The file could not be read for playback.' });
          return;
        }
        const bytes = await api.readMediaBytes(entry.file_id as string);
        if (cancelled) return;
        objectUrl = URL.createObjectURL(new Blob([bytes], { type: info.mime }));
        setState({ phase: 'ready', url: objectUrl });
      } catch (error) {
        if (!cancelled) setState({ phase: 'failed', message: api.errorText(error) });
      }
    })();
    return () => {
      cancelled = true;
      if (objectUrl) URL.revokeObjectURL(objectUrl);
    };
  }, [entry.file_id, entry.rev]);

  return (
    <Dialog
      title={entry.name}
      onClose={onClose}
      wide
      className="media-player-dialog"
      actions={
        <>
          <button className="btn" onClick={onOpenExternal}>
            Open in default app
          </button>
          <button className="btn btn-primary" data-autofocus="true" onClick={onClose}>
            Done
          </button>
        </>
      }
    >
      <div className={`media-player-stage ${isVideo ? 'is-video' : 'is-audio'}`}>
        {state.phase === 'loading' ? (
          <div className="image-viewer-message">
            <Spinner />
            <span>Reading the original…</span>
          </div>
        ) : state.phase === 'too_large' ? (
          <div className="image-viewer-message">
            <Icon name="file" size={28} />
            <strong>Too large to play inside the window</strong>
            <span>
              This {isVideo ? 'video' : 'audio'} is {formatBytes(state.size)}. It plays in the
              default app instead — nothing about the file changes.
            </span>
          </div>
        ) : state.phase === 'failed' ? (
          <div className="image-viewer-message">
            <Icon name="file" size={28} />
            <strong>This media cannot play inside the window</strong>
            <span>{state.message} The file itself was not changed.</span>
          </div>
        ) : isVideo ? (
          <video
            key={state.url}
            controls
            playsInline
            preload="auto"
            src={state.url}
            aria-label={`Play ${entry.name}`}
          />
        ) : (
          <div className="media-audio-face">
            <Icon name="file" size={30} />
            <span className="media-audio-name">{entry.name}</span>
            <audio key={state.url} controls preload="auto" src={state.url} aria-label={`Play ${entry.name}`} />
          </div>
        )}
      </div>
    </Dialog>
  );
}

function ImageViewerDialog({
  entry,
  position,
  canPrevious,
  canNext,
  onPrevious,
  onNext,
  onClose,
  onOpenExternal,
}: {
  entry: Entry;
  position: { index: number; total: number } | null;
  canPrevious: boolean;
  canNext: boolean;
  onPrevious: () => void;
  onNext: () => void;
  onClose: () => void;
  onOpenExternal: () => void;
}) {
  const { thumbnail, failed } = useImageThumbnailState(entry, true, 1280);
  const [zoomed, setZoomed] = useState(false);

  useEffect(() => {
    setZoomed(false);
  }, [entry.file_id, entry.rev]);

  useEffect(() => {
    const handler = (event: KeyboardEvent) => {
      if (event.key === 'ArrowLeft' && canPrevious) {
        event.preventDefault();
        onPrevious();
      } else if (event.key === 'ArrowRight' && canNext) {
        event.preventDefault();
        onNext();
      }
    };
    window.addEventListener('keydown', handler);
    return () => window.removeEventListener('keydown', handler);
  }, [canNext, canPrevious, onNext, onPrevious]);

  return (
    <Dialog
      title={entry.name}
      onClose={onClose}
      wide
      className="image-viewer-dialog"
      actions={
        <>
          <button
            className="btn"
            disabled={!thumbnail}
            aria-pressed={zoomed}
            onClick={() => setZoomed((value) => !value)}
          >
            {zoomed ? 'Fit preview' : 'Zoom preview'}
          </button>
          <button className="btn" onClick={onOpenExternal}>
            Open in default app
          </button>
          <button className="btn btn-primary" data-autofocus="true" onClick={onClose}>
            Done
          </button>
        </>
      }
    >
      <div className={`image-viewer-stage ${zoomed ? 'is-zoomed' : ''}`}>
        {thumbnail ? (
          <img
            src={thumbnail.url}
            width={thumbnail.width}
            height={thumbnail.height}
            alt={`Preview of ${entry.name}`}
          />
        ) : failed ? (
          <div className="image-viewer-message">
            <Icon name="file" size={28} />
            <strong>Could not verify or decode this preview</strong>
            <span>The file itself was not changed. You can still open it in another app.</span>
          </div>
        ) : (
          <div className="image-viewer-message">
            <Spinner />
            <span>Rendering the verified preview…</span>
          </div>
        )}
        {position && position.total > 1 ? (
          <>
            <button
              className="image-viewer-nav is-previous"
              aria-label="Previous image"
              disabled={!canPrevious}
              onClick={onPrevious}
            >
              ‹
            </button>
            <button
              className="image-viewer-nav is-next"
              aria-label="Next image"
              disabled={!canNext}
              onClick={onNext}
            >
              ›
            </button>
          </>
        ) : null}
      </div>
      <p className="small faint image-viewer-note">
        {position && position.total > 1 ? `Image ${position.index + 1} of ${position.total} · ` : ''}
        {failed
          ? `The preview could not be produced · revision ${entry.rev} · ${formatBytes(entry.size)}. The original file is unchanged.`
          : `Derived preview · revision ${entry.rev} · ${formatBytes(entry.size)}. The original file is unchanged.`}
      </p>
    </Dialog>
  );
}

function parentOf(relPath: string): string {
  return relPath.includes('/') ? relPath.slice(0, relPath.lastIndexOf('/')) : '';
}

type EntryBatchOperation = 'move' | 'copy';

// HTML5 drag events cannot read their payload during dragover, only on drop.
// The payload lives module-side for the duration of the drag instead — only
// one drag can be active in a window, and dragend always clears it.
type EntryDragPayload = {
  rootId: string;
  items: { relPath: string; name: string; kind: Entry['kind'] }[];
};
let activeEntryDrag: EntryDragPayload | null = null;

type EntryBatchResult = {
  changes: EntryChange[];
  failures: { relPath: string; name: string; error: string }[];
};

/** Copying beside the source needs a distinct duplicate name; copying to
 * another folder can keep the original name because its path is distinct. */
function copyNameForDestination(
  originalName: string,
  sourceDir: string,
  destinationDir: string,
  isFolder: boolean,
): string {
  if (sourceDir !== destinationDir) return originalName;
  if (isFolder) return `${originalName} copy`;
  const dot = originalName.lastIndexOf('.');
  return dot > 0
    ? `${originalName.slice(0, dot)} copy${originalName.slice(dot)}`
    : `${originalName} copy`;
}

/**
 * First run is a short, honest setup: choose what to share, then pair a phone.
 * Once a folder is shared the same route becomes the daily workspace.
 */
function searchHitToEntry(hit: ShareSearchReport['results'][number]): Entry {
  return {
    kind: 'file',
    file_id: hit.file_id,
    rel_path: hit.rel_path,
    name: hit.name,
    size: hit.size,
    rev: hit.rev,
    content_hash: hit.content_hash,
    mtime: hit.mtime,
    editable: hit.editable,
    capability: hit.capability,
    mime: hit.mime,
    missing: false,
    search_snippet: hit.snippet,
    match_kind: hit.match_kind,
  };
}

export function Browse({
  onOpen,
  notify,
  onOpenSettings,
  onOpenDevices,
  host,
  stats,
  deviceCount,
}: Props) {
  const [roots, setRoots] = useState<Root[]>([]);
  const [rootId, setRootId] = useState<string | null>(null);
  const [dir, setDir] = useState('');
  const [entries, setEntries] = useState<Entry[]>([]);
  const [loadingRoots, setLoadingRoots] = useState(true);
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [scanning, setScanning] = useState(false);
  const [lastScan, setLastScan] = useState<string | null>(null);
  const [adding, setAdding] = useState(false);
  const [restoring, setRestoring] = useState<string | null>(null);
  const [recoveryRows, setRecoveryRows] = useState<DeletedRecovery[]>([]);
  const [folderRecoveryRows, setFolderRecoveryRows] = useState<FolderDeletionRecovery[]>([]);
  const [recoveryError, setRecoveryError] = useState<string | null>(null);
  const [recoveryOpen, setRecoveryOpen] = useState(false);
  const [confirmRecovery, setConfirmRecovery] = useState<DeletedRecovery | null>(null);
  const [confirmPurge, setConfirmPurge] = useState<DeletedRecovery | null>(null);
  const [confirmFolderRecovery, setConfirmFolderRecovery] = useState<FolderDeletionRecovery | null>(null);
  const [confirmFolderPurge, setConfirmFolderPurge] = useState<FolderDeletionRecovery | null>(null);
  const [purging, setPurging] = useState<string | null>(null);
  const [restoringFolder, setRestoringFolder] = useState<string | null>(null);
  const [purgingFolder, setPurgingFolder] = useState<string | null>(null);
  const [recoveryPreviewFor, setRecoveryPreviewFor] = useState<string | null>(null);
  const [recoveryPreview, setRecoveryPreview] = useState<{
    id: string;
    text: string;
    structure: string;
    matches: boolean;
  } | null>(null);
  const [recoveryPreviewError, setRecoveryPreviewError] = useState<string | null>(null);
  const [recoveryPreviewLoading, setRecoveryPreviewLoading] = useState(false);
  const [historyFor, setHistoryFor] = useState<string | null>(null);
  const [historyRows, setHistoryRows] = useState<VersionInfo[]>([]);
  const [historyError, setHistoryError] = useState<string | null>(null);
  const [historyLoading, setHistoryLoading] = useState(false);
  const [historyPreviewFor, setHistoryPreviewFor] = useState<string | null>(null);
  const [historyPreview, setHistoryPreview] = useState<{
    id: string;
    text: string;
    structure: string;
    matches: boolean;
  } | null>(null);
  const [historyPreviewError, setHistoryPreviewError] = useState<string | null>(null);
  const [historyPreviewLoading, setHistoryPreviewLoading] = useState(false);
  const [confirmHistoryRestore, setConfirmHistoryRestore] = useState<{
    entry: Entry;
    version: VersionInfo;
  } | null>(null);
  const [query, setQuery] = useState('');
  const [searchScope, setSearchScope] = useState<'folder' | 'share'>('folder');
  const [shareInventory, setShareInventory] = useState<{
    rootId: string;
    files: Entry[];
  } | null>(null);
  const [shareInventoryError, setShareInventoryError] = useState<string | null>(null);
  const [shareContentSearch, setShareContentSearch] = useState<{
    rootId: string;
    query: string;
    entries: Entry[];
    truncated: boolean;
    indexComplete: boolean;
    indexedFiles: number;
    unreadableFiles: number;
    eligibleFiles: number;
  } | null>(null);
  const [shareContentError, setShareContentError] = useState<string | null>(null);
  const [sort, setSort] = useState<SortKey>('name');
  const [filter, setFilter] = useState<FilterKey>('all');
  const [selected, setSelected] = useState<string[]>([]);
  // List or grid: the user's spatial preference for this screen, remembered
  // across sessions. Grid is how visual collections want to be seen; list is
  // how dense working sets want to be scanned.
  const [viewMode, setViewMode] = useState<'list' | 'grid'>(() => {
    try {
      return localStorage.getItem('dw-view-mode') === 'grid' ? 'grid' : 'list';
    } catch {
      return 'list';
    }
  });
  const chooseViewMode = useCallback((mode: 'list' | 'grid') => {
    setViewMode(mode);
    try {
      localStorage.setItem('dw-view-mode', mode);
    } catch {
      /* private mode: the preference simply does not persist */
    }
  }, []);
  const [anchor, setAnchor] = useState<string | null>(null);
  const [primary, setPrimary] = useState<string | null>(null);
  /* Selection alone must not reshuffle the workspace. Details opens from its
     explicit control, or when a deliberate show/create action asks for it;
     once the person has chosen, that choice wins for the rest of the session. */
  const [showDetails, setShowDetails] = useState(false);
  const [detailsPinned, setDetailsPinned] = useState(false);
  const [reloadKey, setReloadKey] = useState(0);
  const [menu, setMenu] = useState<{ x: number; y: number; entry: Entry } | null>(null);
  const [viewingImage, setViewingImage] = useState<Entry | null>(null);
  const [playingMedia, setPlayingMedia] = useState<Entry | null>(null);
  const [browsingArchive, setBrowsingArchive] = useState<Entry | null>(null);
  const [readingEntry, setReadingEntry] = useState<Entry | null>(null);
  const [renaming, setRenaming] = useState<Entry | null>(null);
  const [moving, setMoving] = useState<Entry[] | null>(null);
  const [copying, setCopying] = useState<Entry[] | null>(null);
  const [deleting, setDeleting] = useState<Entry[] | null>(null);
  const [creating, setCreating] = useState(false);
  const firstScan = useRef(false);
  const searchRef = useRef<HTMLInputElement>(null);

  const clearSelection = useCallback(() => {
    setSelected([]);
    setAnchor(null);
    setPrimary(null);
    setShowDetails((shown) => (detailsPinned ? shown : false));
  }, [detailsPinned]);

  const finishEntryBatch = useCallback(
    (operation: EntryBatchOperation, result: EntryBatchResult) => {
      setReloadKey((value) => value + 1);
      const acted = operation === 'move' ? 'Moved' : 'Copied';
      if (result.failures.length === 0) {
        clearSelection();
        if (result.changes.length === 1) {
          notify(`${acted} to ${result.changes[0].rel_path}`, 'success');
        } else {
          notify(`${acted} ${plural(result.changes.length, 'item')}`, 'success');
        }
        return;
      }
      const failedPaths = result.failures.map((failure) => failure.relPath);
      setSelected(failedPaths);
      setAnchor(failedPaths[0] ?? null);
      setPrimary(failedPaths[failedPaths.length - 1] ?? null);
      const first = result.failures[0];
      notify(
        `${acted} ${plural(result.changes.length, 'item')} · ${plural(result.failures.length, 'failure')} — ${first.name}: ${first.error}`,
        'warning',
      );
    },
    [clearSelection, notify],
  );

  const loadRoots = useCallback(async () => {
    try {
      const list = await api.listRoots();
      setRoots(list);
      setRootId((current) =>
        current && list.some((r) => r.root_id === current) ? current : list[0]?.root_id ?? null,
      );
      setError(null);
    } catch (e) {
      setError(api.errorText(e));
    } finally {
      setLoadingRoots(false);
    }
  }, []);

  const scan = useCallback(
    async (quiet = false) => {
      setScanning(true);
      try {
        const summary = await api.indexRoots();
        const detail = [
          `${summary.files} file${summary.files === 1 ? '' : 's'}`,
          summary.changed ? `${summary.changed} updated` : null,
          summary.removed ? `${summary.removed} removed` : null,
        ]
          .filter(Boolean)
          .join(' · ');
        setLastScan(detail);
        if (summary.errors.length) setError(summary.errors.join(' · '));
        setReloadKey((value) => value + 1);
        if (!quiet) notify(`Index updated · ${detail}`, 'success');
      } catch (e) {
        setError(api.errorText(e));
      } finally {
        setScanning(false);
      }
    },
    [notify],
  );

  useEffect(() => {
    void loadRoots();
  }, [loadRoots]);

  useEffect(() => {
    if (roots.length && !firstScan.current) {
      firstScan.current = true;
      void scan(true);
    }
  }, [roots, scan]);


  // The host filesystem watcher updates the index within a second or two of
  // an external change. This very small aggregate poll is how the open window
  // notices that without downloading the visible folder again every few
  // seconds. Errors stay quiet: a manual Refresh/Rescan remains available and
  // the next successful poll resumes automatically.
  useEffect(() => {
    if (!rootId) return;
    let cancelled = false;
    let baseline: string | null = null;
    let inFlight = false;
    const check = async () => {
      if (inFlight) return;
      inFlight = true;
      try {
        const state = await api.indexState(rootId);
        if (cancelled) return;
        const fingerprint = indexStateFingerprint(state);
        if (baseline === null) {
          baseline = fingerprint;
        } else if (baseline !== fingerprint) {
          baseline = fingerprint;
          setLastScan(
            `${state.files} file${state.files === 1 ? '' : 's'} · index updated`,
          );
          setReloadKey((value) => value + 1);
          void loadRoots();
        }
      } catch {
        // The existing visible folder stays authoritative until a fresh state
        // can be read; background polling must never flash an error over it.
      } finally {
        inFlight = false;
      }
    };
    void check();
    const timer = window.setInterval(() => void check(), 4_000);
    return () => {
      cancelled = true;
      window.clearInterval(timer);
    };
  }, [rootId, loadRoots]);

  useEffect(() => {
    if (!rootId) {
      setEntries([]);
      return;
    }
    let cancelled = false;
    setLoading(true);
    api
      .listDir(rootId, dir)
      .then((list) => {
        if (!cancelled) {
          setEntries(list);
          setError(null);
        }
      })
      .catch((e) => {
        if (!cancelled) setError(api.errorText(e));
      })
      .finally(() => {
        if (!cancelled) setLoading(false);
      });
    return () => {
      cancelled = true;
    };
  }, [rootId, dir, lastScan, reloadKey]);

  useEffect(() => {
    setShareInventory(null);
    setShareInventoryError(null);
    setShareContentSearch(null);
    setShareContentError(null);
  }, [rootId, lastScan, reloadKey]);

  const shareSearching = searchScope === 'share' && query.trim().length > 0;

  useEffect(() => {
    // Indexed search already matches names and paths. The flat inventory is
    // only a fallback when that indexed pass cannot run, so ordinary typing
    // does not first pay for copying every indexed row into the interface.
    if (!shareSearching || !rootId || shareInventory?.rootId === rootId || !shareContentError) return;
    let cancelled = false;
    api
      .shareFiles(rootId)
      .then((inventory) => {
        if (!cancelled) {
          setShareInventory({
            rootId,
            files: inventory.files,
          });
          setShareInventoryError(null);
        }
      })
      .catch((e) => {
        if (!cancelled) setShareInventoryError(api.errorText(e));
      });
    return () => {
      cancelled = true;
    };
  }, [rootId, shareInventory?.rootId, shareSearching, shareContentError]);

  // Content search is deliberately debounced: one bounded indexed request after
  // typing pauses, never one filesystem scan per keystroke. Results are keyed by
  // the exact query/root so a slow earlier response cannot masquerade as a newer one.
  useEffect(() => {
    if (!shareSearching || !rootId) {
      setShareContentSearch(null);
      setShareContentError(null);
      return;
    }
    const needle = query.trim();
    // An indexed-search failure belongs to the query that produced it. Clear it
    // while the next debounced attempt is pending so stale failure evidence does
    // not start the expensive filename-inventory fallback for a newer query.
    setShareContentError(null);
    let cancelled = false;
    const timer = window.setTimeout(() => {
      api
        .searchShare(rootId, needle)
        .then((report) => {
          if (cancelled) return;
          setShareContentSearch({
            rootId,
            query: needle,
            entries: report.results.map(searchHitToEntry),
            truncated: report.truncated,
            indexComplete: report.index_complete,
            indexedFiles: report.indexed_files,
            unreadableFiles: report.unreadable_files,
            eligibleFiles: report.eligible_files,
          });
          setShareContentError(null);
        })
        .catch((error) => {
          if (!cancelled) {
            setShareContentSearch(null);
            setShareContentError(api.errorText(error));
          }
        })
    }, 300);
    return () => {
      cancelled = true;
      window.clearTimeout(timer);
    };
  }, [query, rootId, shareSearching, reloadKey]);

  useEffect(() => {
    if (!rootId) {
      setRecoveryRows([]);
      setFolderRecoveryRows([]);
      setRecoveryError(null);
      return;
    }
    let cancelled = false;
    Promise.all([api.listDeletedRecovery(rootId), api.listFolderRecovery(rootId)])
      .then(([rows, folderRows]) => {
        if (!cancelled) {
          setRecoveryRows(rows);
          setFolderRecoveryRows(folderRows);
          setRecoveryError(null);
        }
      })
      .catch((e) => {
        if (!cancelled) {
          setRecoveryRows([]);
          setFolderRecoveryRows([]);
          setRecoveryError(api.errorText(e));
        }
      });
    return () => {
      cancelled = true;
    };
  }, [rootId, lastScan, reloadKey]);

  const addFilesNow = useCallback(async () => {
    try {
      const paths = await api.pickFiles();
      if (paths.length === 0) return;
      setAdding(true);
      const report = await api.addFiles(paths);
      await loadRoots();
      if (report.added[0]) setRootId(report.added[0].root_id);
      setDir('');
      clearSelection();
      await scan(true);
      if (report.added.length > 0) {
        notify(
          report.added.length === 1
            ? 'File shared · only that document is visible'
            : `${report.added.length} files shared · their folders stay private`,
          'success',
        );
      }
      if (report.skipped.length > 0) {
        setError(
          `${report.skipped.length} ${report.skipped.length === 1 ? 'file was' : 'files were'} not added. ${report.skipped[0].path} — ${report.skipped[0].reason}`,
        );
      }
    } catch (e) {
      setError(api.errorText(e));
    } finally {
      setAdding(false);
    }
  }, [clearSelection, loadRoots, notify, scan]);

  /** A folder is indexed recursively by default; Settings can narrow a grant later. */
  const addFolderNow = useCallback(async () => {
    try {
      const path = await api.pickFolder();
      if (!path) return;
      setAdding(true);
      const report = await api.addFolder(path, true);
      await loadRoots();
      if (report.added[0]) setRootId(report.added[0].root_id);
      setDir('');
      clearSelection();
      await scan(true);
      if (report.added.length > 0) {
        notify('Folder shared and indexed, including nested folders', 'success');
      }
      if (report.skipped.length > 0) {
        setError(report.skipped[0].reason);
      }
    } catch (e) {
      setError(api.errorText(e));
    } finally {
      setAdding(false);
    }
  }, [clearSelection, loadRoots, notify, scan]);

  const restoreMissing = useCallback(
    async (entry: Entry) => {
      if (!entry.file_id || restoring) return;
      setRestoring(entry.file_id);
      try {
        const versions = await api.listVersions(entry.file_id);
        if (!versions.length) {
          setError(`${entry.name} is gone from this PC and no saved version exists to restore.`);
          return;
        }
        const result = await api.restoreVersion(versions[0].version_id);
        if (result.outcome.status === 'APPLIED') {
          notify(`${entry.name} restored from revision ${versions[0].rev}`, 'success');
          setReloadKey((value) => value + 1);
        } else if (result.outcome.status === 'REJECTED') {
          setError(
            result.outcome.error === 'EXTERNAL_MODIFIED'
              ? `${entry.name} changed outside DocWorkspace. Scan again, then restore.`
              : `Could not restore ${entry.name}. Nothing was overwritten.`,
          );
        }
      } catch (e) {
        setError(api.errorText(e));
      } finally {
        setRestoring(null);
      }
    },
    [notify, restoring],
  );

  const restoreDeleted = useCallback(
    async (item: DeletedRecovery) => {
      if (!item.backup_available || restoring) return;
      setRestoring(item.file_id);
      try {
        const result = await api.restoreVersion(item.version_id);
        if (result.outcome.status === 'APPLIED') {
          notify(`${item.name} restored to ${item.rel_path}`, 'success');
          setRecoveryPreview(null);
          setRecoveryPreviewFor(null);
          setReloadKey((value) => value + 1);
        } else if (result.outcome.status === 'UNKNOWN') {
          setError(
            result.outcome.detail ??
              'The PC cannot prove whether the restore finished. Check the file before trying again.',
          );
        } else if (result.outcome.status === 'REJECTED') {
          setError(result.outcome.detail || result.outcome.error);
        } else if (result.outcome.status === 'CONFLICT') {
          setError(`Could not restore ${item.name}. Both versions were kept.`);
        } else {
          setError(`The PC is still applying the restore. Check ${item.name} before trying again.`);
        }
      } catch (e) {
        setError(api.errorText(e));
      } finally {
        setRestoring(null);
      }
    },
    [notify, restoring],
  );

  const purgeDeleted = useCallback(
    async (item: DeletedRecovery) => {
      if (purging) return;
      setPurging(item.file_id);
      try {
        const result = await api.purgeDeletedRecovery(item.file_id);
        notify(
          `${item.name} is no longer recoverable; ${formatBytes(result.freed_bytes)} released`,
          'success',
        );
        setRecoveryPreview(null);
        setRecoveryPreviewFor(null);
        setReloadKey((value) => value + 1);
      } catch (e) {
        setError(api.errorText(e));
      } finally {
        setPurging(null);
      }
    },
    [notify, purging],
  );

  const restoreFolder = useCallback(
    async (item: FolderDeletionRecovery) => {
      if (!item.backup_available || restoringFolder) return;
      setRestoringFolder(item.deletion_id);
      try {
        const result = await api.restoreFolderRecovery(item.deletion_id);
        if (result.status === 'APPLIED') {
          notify(`${item.name} restored to ${item.rel_path}`, 'success');
          setReloadKey((value) => value + 1);
        } else {
          setError(`The PC did not restore ${item.name}. Check the folder before trying again.`);
        }
      } catch (e) {
        setError(api.errorText(e));
      } finally {
        setRestoringFolder(null);
      }
    },
    [notify, restoringFolder],
  );

  const purgeFolder = useCallback(
    async (item: FolderDeletionRecovery) => {
      if (purgingFolder) return;
      setPurgingFolder(item.deletion_id);
      try {
        const result = await api.purgeFolderRecovery(item.deletion_id);
        notify(
          result.freed_bytes >= 0
            ? `${item.name} is no longer recoverable; ${formatBytes(result.freed_bytes)} released`
            : `${item.name} is no longer recoverable; recovery storage released`,
          'success',
        );
        setReloadKey((value) => value + 1);
      } catch (e) {
        setError(api.errorText(e));
      } finally {
        setPurgingFolder(null);
      }
    },
    [notify, purgingFolder],
  );

  const loadHistory = useCallback(async (entry: Entry) => {
    if (!entry.file_id) return;
    setHistoryLoading(true);
    setHistoryError(null);
    try {
      setHistoryRows(await api.listVersions(entry.file_id));
    } catch (e) {
      setHistoryRows([]);
      setHistoryError(api.errorText(e));
    } finally {
      setHistoryLoading(false);
    }
  }, []);

  const toggleHistory = useCallback(
    async (entry: Entry) => {
      if (!entry.file_id) return;
      if (historyFor === entry.file_id) {
        setHistoryFor(null);
        return;
      }
      setHistoryFor(entry.file_id);
      setHistoryRows([]);
      setHistoryPreviewFor(null);
      setHistoryPreview(null);
      await loadHistory(entry);
    },
    [historyFor, loadHistory],
  );

  // A restore rewrites the file the panel is watching. The direct reload in
  // restoreHistory alone once proved stale — the panel still showed the
  // pre-restore count until reopened — so the open panel follows the same
  // reload signal the file list does, resolving against the freshest entries
  // in case the restore moved the file to a new index identity.
  useEffect(() => {
    if (!historyFor || entries.length === 0) return;
    const current = entries.find((entry) => entry.file_id === historyFor);
    if (current) void loadHistory(current);
    // Entries arriving are the signal; reloadKey covers restores that do not
    // change the visible list. loadHistory is stable.
  }, [entries, reloadKey]); // eslint-disable-line react-hooks/exhaustive-deps

  const loadHistoryPreview = useCallback(async (item: VersionInfo) => {
    setHistoryPreviewLoading(true);
    setHistoryPreviewError(null);
    try {
      const result = await api.readVersion(item.version_id);
      setHistoryPreview({
        id: item.version_id,
        text: result.text,
        structure: result.structure ?? '',
        matches: result.matches_recorded !== false,
      });
    } catch (e) {
      setHistoryPreview(null);
      setHistoryPreviewError(api.errorText(e));
    } finally {
      setHistoryPreviewLoading(false);
    }
  }, []);

  const toggleHistoryPreview = useCallback(
    async (item: VersionInfo) => {
      if (historyPreviewFor === item.version_id) {
        setHistoryPreviewFor(null);
        return;
      }
      setHistoryPreviewFor(item.version_id);
      if (historyPreview?.id !== item.version_id) await loadHistoryPreview(item);
    },
    [historyPreview?.id, historyPreviewFor, loadHistoryPreview],
  );

  const restoreHistory = useCallback(
    async (entry: Entry, item: VersionInfo) => {
      if (restoring) return;
      setRestoring(item.version_id);
      try {
        const result = await api.restoreVersion(item.version_id);
        if (result.outcome.status === 'APPLIED') {
          notify(`${entry.name} restored from revision ${item.rev}`, 'success');
          setReloadKey((value) => value + 1);
          await loadHistory(entry);
        } else if (result.outcome.status === 'UNKNOWN') {
          setError(
            result.outcome.detail ??
              'The PC cannot prove whether the restore finished. Check the file before trying again.',
          );
        } else if (result.outcome.status === 'REJECTED') {
          setError(result.outcome.detail || result.outcome.error);
        } else if (result.outcome.status === 'CONFLICT') {
          setError(`Could not restore ${entry.name}. Both versions were kept.`);
        } else {
          setError(`The PC is still applying the restore. Check ${entry.name} before trying again.`);
        }
      } catch (e) {
        setError(api.errorText(e));
      } finally {
        setRestoring(null);
      }
    },
    [loadHistory, notify, restoring],
  );

  const loadRecoveryPreview = useCallback(async (item: DeletedRecovery) => {
    setRecoveryPreviewLoading(true);
    setRecoveryPreviewError(null);
    try {
      const result = await api.readVersion(item.version_id);
      setRecoveryPreview({
        id: item.version_id,
        text: result.text,
        structure: result.structure ?? '',
        matches: result.matches_recorded !== false,
      });
    } catch (e) {
      setRecoveryPreview(null);
      setRecoveryPreviewError(api.errorText(e));
    } finally {
      setRecoveryPreviewLoading(false);
    }
  }, []);

  const toggleRecoveryPreview = useCallback(
    async (item: DeletedRecovery) => {
      if (recoveryPreviewFor === item.version_id) {
        setRecoveryPreviewFor(null);
        return;
      }
      setRecoveryPreviewFor(item.version_id);
      if (recoveryPreview?.id !== item.version_id) await loadRecoveryPreview(item);
    },
    [loadRecoveryPreview, recoveryPreview?.id, recoveryPreviewFor],
  );

  const openEntry = useCallback(
    async (entry: Entry) => {
      setSelected([entry.rel_path]);
      setAnchor(entry.rel_path);
      setPrimary(entry.rel_path);
      if (entry.missing) {
        void restoreMissing(entry);
        return;
      }
      if (entry.kind === 'folder') {
        setDir(entry.rel_path);
        setQuery('');
        clearSelection();
        return;
      }
      if (!entry.file_id) {
        notify('This file is not indexed yet. Rescan to include it.', 'warning');
        return;
      }
      if (entry.capability === 'image') {
        setViewingImage(entry);
        return;
      }
      if (entry.capability === 'video' || entry.capability === 'audio') {
        setPlayingMedia(entry);
        return;
      }
      if (entry.name.toLowerCase().endsWith('.zip')) {
        setBrowsingArchive(entry);
        return;
      }
      if (!entry.editable && !TEXT_CAPABILITIES.has(entry.capability)) {
        if (READER_CAPABILITIES.has(entry.capability)) {
          // Read in-app first: the extracted text is presentation data, and the
          // layoutful original stays one explicit action away inside the reader.
          setReadingEntry(entry);
          return;
        }
        // Formats this window cannot display are handed to the app Windows has
        // for them; the indexed path is re-checked for containment inside.
        try {
          await api.openExternal(entry.file_id);
        } catch (e) {
          notify(api.errorText(e), 'danger');
        }
        return;
      }
      onOpen(entry.file_id);
    },
    [clearSelection, notify, onOpen, restoreMissing],
  );

  const revealEntry = useCallback(
    async (entry: Entry) => {
      if (!entry.file_id) return;
      try {
        await api.revealDocument(entry.file_id);
      } catch (e) {
        notify(api.errorText(e), 'danger');
      }
    },
    [notify],
  );

  /** Leave search and land on the result inside its real folder, with the row selected. */
  const showInFolder = useCallback(
    (entry: Entry) => {
      setDir(parentOf(entry.rel_path));
      setQuery('');
      setSearchScope('folder');
      setSelected([entry.rel_path]);
      setAnchor(entry.rel_path);
      setPrimary(entry.rel_path);
      if (!detailsPinned) setShowDetails(true);
    },
    [detailsPinned],
  );

  /** Up one folder: the same move for the button and for Backspace. */
  const goUp = useCallback(() => {
    setDir((current) => (current.includes('/') ? current.slice(0, current.lastIndexOf('/')) : ''));
    setQuery('');
    clearSelection();
  }, [clearSelection]);

  // A new folder starts at the top. Keeping the previous offset makes a short
  // folder look empty, which reads as loss.
  useEffect(() => {
    document.querySelector('main')?.scrollTo({ top: 0 });
  }, [rootId, dir]);

  // The skeleton on the next visit is the size of this list, not a guess.
  useEffect(() => {
    rememberRowCount('files', entries.length);
  }, [entries.length]);

  const activeContentSearch =
    shareSearching &&
    rootId &&
    shareContentSearch?.rootId === rootId &&
    shareContentSearch.query === query.trim()
      ? shareContentSearch
      : null;
  const contentSearchActive = Boolean(activeContentSearch) && !shareContentError;
  const searchEntries = shareSearching
    ? contentSearchActive
      ? activeContentSearch?.entries ?? []
      : shareInventory?.files ?? []
    : entries;
  // Loading is derived from missing data, never from a boolean left behind by
  // a cancelled debounce. A successful empty result is a result; it is not
  // evidence that the search is still running.
  const shareSearchLoading = Boolean(
    shareSearching &&
      !activeContentSearch &&
      shareInventory?.rootId !== rootId &&
      !shareInventoryError,
  );
  const visible = useMemo(() => {
    const needle = query.trim().toLowerCase();
    const filtered = searchEntries
      .filter(
        (entry) =>
          contentSearchActive ||
          !needle ||
          entry.name.toLowerCase().includes(needle) ||
          (shareSearching && entry.rel_path.toLowerCase().includes(needle)),
      )
      .filter((entry) => matchesFilter(entry, filter));
    if (contentSearchActive) return filtered;
    return filtered.slice().sort((a, b) => {
      if (a.kind !== b.kind) return a.kind === 'folder' ? -1 : 1;
      if (sort === 'newest') return b.mtime - a.mtime;
      if (sort === 'size') return b.size - a.size;
      return a.name.localeCompare(b.name, undefined, { numeric: true, sensitivity: 'base' });
    });
  }, [searchEntries, filter, query, shareSearching, sort, contentSearchActive]);

  const imageSequence = useMemo(
    () =>
      visible.filter(
        (entry) =>
          entry.kind === 'file' && entry.capability === 'image' && !entry.missing && Boolean(entry.file_id),
      ),
    [visible],
  );

  const selectedSet = useMemo(() => new Set(selected), [selected]);
  const selectedEntries = useMemo(
    () => visible.filter((entry) => selectedSet.has(entry.rel_path)),
    [selectedSet, visible],
  );
  const primaryEntry = useMemo(
    () => visible.find((entry) => entry.rel_path === primary) ?? null,
    [primary, visible],
  );
  const navigateImage = useCallback(
    (delta: -1 | 1) => {
      setViewingImage((current) => {
        if (!current) return current;
        const index = imageSequence.findIndex((entry) => entry.rel_path === current.rel_path);
        if (index < 0) return current;
        return imageSequence[index + delta] ?? current;
      });
    },
    [imageSequence],
  );
  const previousImage = useCallback(() => navigateImage(-1), [navigateImage]);
  const nextImage = useCallback(() => navigateImage(1), [navigateImage]);
  const viewingImageIndex = viewingImage
    ? imageSequence.findIndex((entry) => entry.rel_path === viewingImage.rel_path)
    : -1;
  const viewingImagePosition =
    viewingImageIndex >= 0 ? { index: viewingImageIndex, total: imageSequence.length } : null;

  const currentRoot = roots.find((root) => root.root_id === rootId) ?? null;
  const editableRoot = Boolean(
    currentRoot && currentRoot.access_mode === 'EDIT' && !currentRoot.paused && !currentRoot.missing,
  );

  const [dropTarget, setDropTarget] = useState<string | null>(null);

  // Drag move goes through the same batch completion path as the Move dialog:
  // partial failures stay selected and visible instead of vanishing.
  const performDragMove = useCallback(
    async (payload: EntryDragPayload, destDir: string) => {
      const changes: EntryChange[] = [];
      const failures: EntryBatchResult['failures'] = [];
      for (const item of payload.items) {
        if (parentOf(item.relPath) === destDir) continue;
        if (
          item.kind === 'folder' &&
          (destDir === item.relPath || destDir.startsWith(`${item.relPath}/`))
        ) {
          failures.push({
            relPath: item.relPath,
            name: item.name,
            error: 'A folder cannot move into itself.',
          });
          continue;
        }
        try {
          changes.push(await api.moveEntry(payload.rootId, item.relPath, destDir));
        } catch (e) {
          failures.push({ relPath: item.relPath, name: item.name, error: api.errorText(e) });
        }
      }
      if (changes.length > 0 || failures.length > 0) {
        finishEntryBatch('move', { changes, failures });
      }
    },
    [finishEntryBatch],
  );

  const dropAccepts = useCallback(
    (destDir: string) => {
      if (!activeEntryDrag || activeEntryDrag.rootId !== rootId || !editableRoot) return false;
      return activeEntryDrag.items.some(
        (item) =>
          parentOf(item.relPath) !== destDir &&
          !(
            item.kind === 'folder' &&
            (destDir === item.relPath || destDir.startsWith(`${item.relPath}/`))
          ),
      );
    },
    [rootId, editableRoot],
  );

  // Drag events fire enter/leave pairs for every child boundary inside a
  // row, and relatedTarget is always null during a drag in Chromium, so the
  // highlight tracks enter/leave depth per target instead.
  const dragDepth = useRef<Record<string, number>>({});

  const dropPropsFor = useCallback(
    (key: string, destDir: string) => ({
      onDragEnter: () => {
        if (!dropAccepts(destDir)) return;
        dragDepth.current[key] = (dragDepth.current[key] ?? 0) + 1;
        if (dropTarget !== key) setDropTarget(key);
      },
      onDragOver: (event: ReactDragEvent) => {
        if (!dropAccepts(destDir)) return;
        event.preventDefault();
        event.dataTransfer.dropEffect = 'move';
        if (dropTarget !== key) setDropTarget(key);
      },
      onDragLeave: () => {
        dragDepth.current[key] = Math.max(0, (dragDepth.current[key] ?? 0) - 1);
        if (dragDepth.current[key] === 0) {
          setDropTarget((current) => (current === key ? null : current));
        }
      },
      onDrop: (event: ReactDragEvent) => {
        if (!activeEntryDrag) return;
        event.preventDefault();
        const payload = activeEntryDrag;
        activeEntryDrag = null;
        dragDepth.current = {};
        setDropTarget(null);
        void performDragMove(payload, destDir);
      },
    }),
    [dropAccepts, dropTarget, performDragMove],
  );

  const startEntryDrag = useCallback(
    (entry: Entry, isSelected: boolean, event: ReactDragEvent) => {
      if (!rootId || !editableRoot || entry.missing) {
        event.preventDefault();
        return;
      }
      const dragEntries =
        isSelected && selectedEntries.length > 1 ? selectedEntries : [entry];
      activeEntryDrag = {
        rootId,
        items: dragEntries.map((item) => ({
          relPath: item.rel_path,
          name: item.name,
          kind: item.kind,
        })),
      };
      event.dataTransfer.effectAllowed = 'move';
      event.dataTransfer.setData(
        'text/plain',
        dragEntries.length === 1 ? entry.name : `${dragEntries.length} items`,
      );
    },
    [rootId, editableRoot, selectedEntries],
  );

  const endEntryDrag = useCallback(() => {
    activeEntryDrag = null;
    dragDepth.current = {};
    setDropTarget(null);
  }, []);


  const selectRow = (entry: Entry, index: number, event: ReactMouseEvent<HTMLButtonElement>) => {
    if (event.shiftKey && anchor) {
      const anchorIndex = visible.findIndex((item) => item.rel_path === anchor);
      const start = anchorIndex < 0 ? index : Math.min(anchorIndex, index);
      const end = anchorIndex < 0 ? index : Math.max(anchorIndex, index);
      setSelected(visible.slice(start, end + 1).map((item) => item.rel_path));
      setPrimary(entry.rel_path);
      return;
    }
    if (event.ctrlKey || event.metaKey) {
      const removing = selected.includes(entry.rel_path);
      const next = removing
        ? selected.filter((path) => path !== entry.rel_path)
        : [...selected, entry.rel_path];
      setSelected(next);
      if (removing) {
        setAnchor((current) => (current && next.includes(current) ? current : next[0] ?? null));
        setPrimary((current) =>
          current && next.includes(current) ? current : next[next.length - 1] ?? null,
        );
      } else {
        setAnchor(entry.rel_path);
        setPrimary(entry.rel_path);
      }
      return;
    }
    setSelected([entry.rel_path]);
    setAnchor(entry.rel_path);
    setPrimary(entry.rel_path);
  };

  const openMenu = useCallback((entry: Entry, x: number, y: number) => {
    if (!selectedSet.has(entry.rel_path)) {
      setSelected([entry.rel_path]);
      setAnchor(entry.rel_path);
      setPrimary(entry.rel_path);
    }
    setMenu({ x, y, entry });
  }, [selectedSet]);

  const startRename = useCallback((entry: Entry) => {
    setMenu(null);
    setRenaming(entry);
  }, []);

  // Desktop file-manager keys. None of them take a key away from a text field:
  // a search term or a rename never loses a character.
  useEffect(() => {
    const handler = (event: KeyboardEvent) => {
      if (document.querySelector('[role="alertdialog"], [role="dialog"]')) return;
      const target = event.target as HTMLElement | null;
      const inField =
        target instanceof HTMLInputElement ||
        target instanceof HTMLTextAreaElement ||
        Boolean(target?.isContentEditable);

      if ((event.ctrlKey || event.metaKey) && !event.altKey && event.key.toLowerCase() === 'f') {
        event.preventDefault();
        searchRef.current?.focus();
        searchRef.current?.select();
        return;
      }
      if ((event.ctrlKey || event.metaKey) && !event.altKey && event.key.toLowerCase() === 'r') {
        event.preventDefault();
        setReloadKey((value) => value + 1);
        return;
      }
      if ((event.ctrlKey || event.metaKey) && !event.altKey && event.key.toLowerCase() === 'a' && !inField) {
        event.preventDefault();
        setSelected(visible.map((entry) => entry.rel_path));
        setPrimary(visible[0]?.rel_path ?? null);
        return;
      }
      if (event.key === 'F2' && !inField) {
        const focusedPath = target?.closest?.('[data-row-path]')?.getAttribute('data-row-path');
        const entry =
          visible.find((item) => item.rel_path === primary) ??
          visible.find((item) => item.rel_path === focusedPath);
        if (entry) {
          event.preventDefault();
          startRename(entry);
        }
        return;
      }
      if (event.key === 'Delete' && !inField && selected.length > 0) {
        event.preventDefault();
        const items = visible.filter((entry) => selectedSet.has(entry.rel_path));
        if (items.length) setDeleting(items);
        return;
      }
      if (event.key === 'Escape') {
        if (selected.length) {
          clearSelection();
          event.preventDefault();
          return;
        }
        if (query) setQuery('');
        if (inField) target?.blur();
        if (query || inField) event.preventDefault();
        return;
      }
      if (event.key === 'Backspace' && !inField && !query && dir) {
        event.preventDefault();
        goUp();
      }
    };
    window.addEventListener('keydown', handler);
    return () => window.removeEventListener('keydown', handler);
  }, [
    clearSelection,
    dir,
    goUp,
    primary,
    query,
    selected.length,
    selectedSet,
    startRename,
    visible,
  ]);

  /** Arrow keys walk the list like a desktop file view; Enter commits. */
  const onRowKey = (event: ReactKeyboardEvent<HTMLButtonElement>, index: number) => {
    if (event.key === 'Enter') {
      event.preventDefault();
      void openEntry(visible[index]);
      return;
    }
    if (
      event.key !== 'ArrowDown' &&
      event.key !== 'ArrowUp' &&
      event.key !== 'Home' &&
      event.key !== 'End'
    ) {
      return;
    }
    event.preventDefault();
    let nextIndex = index;
    if (event.key === 'ArrowDown') nextIndex = Math.min(visible.length - 1, index + 1);
    if (event.key === 'ArrowUp') nextIndex = Math.max(0, index - 1);
    if (event.key === 'Home') nextIndex = 0;
    if (event.key === 'End') nextIndex = visible.length - 1;
    const next = visible[nextIndex];
    if (!next) return;
    setSelected([next.rel_path]);
    setAnchor(next.rel_path);
    setPrimary(next.rel_path);
    const node = document.querySelector<HTMLElement>(
      `[data-row-path="${CSS.escape(next.rel_path)}"]`,
    );
    node?.focus();
  };

  const copyPath = async (entry: Entry) => {
    const full = currentRoot
      ? `${currentRoot.path}\\${entry.rel_path.replace(/\//g, '\\')}`
      : entry.rel_path;
    try {
      await navigator.clipboard.writeText(full);
      notify('Path copied', 'success');
    } catch {
      setError('Windows did not allow the clipboard. The path is shown above.');
    }
  };

  const segments = dir ? dir.split('/') : [];
  const fileCount = stats?.files ?? 0;
  const filtered = Boolean(query.trim()) || filter !== 'all';

  if (loadingRoots) {
    return (
      <div className="page">
        <div className="card">
          {/* The state that actually shifts is this one: it renders before the
              first listing exists, so it is the skeleton whose length matters.
              Without the key it always drew four rows and the list grew past it
              on every visit, including the second one. */}
          <SkeletonRows rows={4} countKey="files" />
        </div>
      </div>
    );
  }

  if (roots.length === 0) {
    return (
      <div className="page onboard">
        <div className="onboard-head">
          <div className="eyebrow">Set up in three steps</div>
          <h1 className="hero-title">Your documents stay on this PC.</h1>
          <p className="hero-lede">
            DocWorkspace turns this computer into the home of your files and your phone into the
            place you read and edit them. Nothing is uploaded, and nothing outside the folder you
            approve is ever reachable.
          </p>
        </div>

        <ol className="wizard" aria-label="Setup progress">
          <li className="wizard-step is-current">
            <span className="wizard-dot" aria-hidden>
              1
            </span>
            <span className="wizard-text">
              <strong>Share a folder</strong>
              <span>Only this location becomes visible</span>
            </span>
          </li>
          <li className="wizard-step">
            <span className="wizard-dot" aria-hidden>
              2
            </span>
            <span className="wizard-text">
              <strong>Pair a phone</strong>
              <span>One scan, then it stays trusted</span>
            </span>
          </li>
          <li className="wizard-step">
            <span className="wizard-dot" aria-hidden>
              3
            </span>
            <span className="wizard-text">
              <strong>Add documents</strong>
              <span>Open one from Files to confirm editing and sync</span>
            </span>
          </li>
        </ol>

        <div className="onboard-grid">
          <section className="card onboard-panel">
            <div className="section-head">
              <div>
                <h2>Choose what to share</h2>
                <div className="small faint">
                  A folder is indexed in place — files are never copied or moved.
                </div>
              </div>
            </div>

            <div className="row" style={{ flexWrap: 'wrap' }}>
              <button
                className="btn btn-primary btn-lg"
                onClick={() => void addFolderNow()}
                disabled={adding}
              >
                <Icon name="folder" size={17} />
                {adding ? 'Opening…' : 'Add a folder'}
              </button>
              <button className="btn btn-lg" onClick={() => void addFilesNow()} disabled={adding}>
                <Icon name="file" size={16} />
                Add files
              </button>
            </div>

            <div className="onboard-boundary">
              <div className="check-row">
                <span className="tick">
                  <Icon name="check" size={11} strokeWidth={2.4} />
                </span>
                <span>
                  <strong>Everything else stays private.</strong> Your desktop, other drives and the
                  rest of your user folder are never listed.
                </span>
              </div>
              <div className="check-row">
                <span className="tick">
                  <Icon name="check" size={11} strokeWidth={2.4} />
                </span>
                <span>
                  <strong>Files keep their place.</strong> Editing from the phone writes back to the
                  original file with a durable backup of the previous bytes.
                </span>
              </div>
              <div className="check-row">
                <span className="tick">
                  <Icon name="check" size={11} strokeWidth={2.4} />
                </span>
                <span>
                  <strong>No DocWorkspace account or cloud copy.</strong> The phone talks to this PC directly
                  with a pinned certificate; optional remote access uses your own private network.
                </span>
              </div>
            </div>

            <div className="divider" />
            <div className="row">
              <button className="btn btn-sm btn-ghost" onClick={onOpenDevices} disabled={adding}>
                <Icon name="devices" size={15} />
                Pair a phone
              </button>
              <button className="btn btn-sm btn-ghost" onClick={onOpenSettings}>
                Storage and security
              </button>
            </div>
          </section>

          <div className="stack">
            <section className="card card-pad">
              <div className="section-head">
                <h2>This PC</h2>
                <Badge tone={host?.port ? 'success' : 'warning'}>
                  {host?.port ? 'Host ready' : 'Starting'}
                </Badge>
              </div>
              <dl className="detail-rows">
                <div className="detail-row">
                  <dt>Approved folders</dt>
                  <dd>None yet</dd>
                </div>
                <div className="detail-row">
                  <dt>Paired devices</dt>
                  <dd>{deviceCount === null ? '—' : deviceCount || 'None yet'}</dd>
                </div>
                <div className="detail-row">
                  <dt>Address</dt>
                  <dd className="mono">{host?.url?.replace('https://', '') ?? '—'}</dd>
                </div>
              </dl>
              <p className="small faint" style={{ marginTop: 10 }}>
                {host?.port
                  ? 'Listening on private networks only. Windows may ask once to allow it.'
                  : 'The local service starts with the app and stops when you quit it.'}
              </p>
            </section>

            <section className="card card-pad">
              <h2>What the phone can do</h2>
              <div className="stack" style={{ gap: 8, marginTop: 10 }}>
                <div className="detail-row">
                  <dt>Browse and open</dt>
                  <dd>Any indexed document</dd>
                </div>
                <div className="detail-row">
                  <dt>Edit</dt>
                  <dd>Text, Markdown and JSON</dd>
                </div>
                <div className="detail-row">
                  <dt>Keep offline</dt>
                  <dd>Only verified downloads</dd>
                </div>
              </div>
            </section>
          </div>
        </div>
      </div>
    );
  }

  return (
    <div className="page files-page">
      <div className="page-head">
        <div style={{ minWidth: 0 }}>
          <h1 style={{ overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}>
            Files
          </h1>
          <p className="subtitle">
            {plural(fileCount, 'document')} ·{' '}
            {roots.length === 1 ? 'one shared location' : `${roots.length} shared locations`}
          </p>
        </div>
        {scanning ? <Spinner label="Indexing…" /> : null}
      </div>

      {deviceCount === 0 ? (
        <div className="nudge">
          <span className="nudge-glyph">
            <Icon name="devices" size={17} />
          </span>
          <div className="grow">
            <strong>No phone paired yet.</strong>{' '}
            <span className="small muted">
              Pair once and the phone reconnects to this PC on its own — until you revoke it.
            </span>
          </div>
          <button className="btn btn-sm" onClick={onOpenDevices}>
            Show pairing code
          </button>
        </div>
      ) : null}

      {error ? (
        <div style={{ marginBottom: 14 }}>
          <Banner
            tone="danger"
            actions={
              <button className="btn btn-sm" onClick={() => setError(null)}>
                Dismiss
              </button>
            }
          >
            <p>{error}</p>
          </Banner>
        </div>
      ) : null}

      <div
        className={`workspace${showDetails ? ' has-details' : ''}${roots.length <= 1 ? ' no-rail' : ''}`}
      >
        {/* One root means nothing to switch between: the rail's whole reason
            is choosing a share, and the crumb already names it. The add
            actions move into the file bar instead of holding a column. */}
        {roots.length > 1 ? (
        <aside className="card" aria-label="Shared locations">
          <div className="section-head" style={{ padding: '14px 14px 6px', marginBottom: 0 }}>
            <span className="eyebrow">Shared here</span>
          </div>
          <div className="roots">
            {roots.map((root) => (
              <button
                key={root.root_id}
                className="root-item"
                aria-pressed={root.root_id === rootId}
                onClick={() => {
                  setRootId(root.root_id);
                  setDir('');
                  setQuery('');
                  clearSelection();
                }}
                title={root.path}
              >
                <Icon name={root.kind === 'file' ? 'file' : 'folder'} size={16} />
                <span className="root-label">
                  <span className="root-name">{root.name}</span>
                  {/* Badges sit beside the path, not beside the name: a name
                      squeezed to "B… Fin…" to fit two chips is unreadable,
                      and the path is the part that can afford to truncate. */}
                  <span className="root-meta">
                    <span className="root-path">{tailPath(root.path)}</span>
                    {root.paused ? <Badge tone="warning">Paused</Badge> : null}
                    {root.access_mode === 'VIEW' ? <Badge>View</Badge> : null}
                  </span>
                </span>
              </button>
            ))}
          </div>
          <div className="roots-actions">
            <button
              className="btn btn-sm"
              onClick={() => void addFolderNow()}
              disabled={adding}
            >
              <Icon name="folder" size={15} />
              <span className="btn-label">Add folder</span>
            </button>
            <button
              className="btn btn-sm"
              onClick={() => void addFilesNow()}
              disabled={adding}
              aria-label="Add files"
            >
              <Icon name="file" size={15} />
              <span className="btn-label">Add files</span>
            </button>
            <IconButton
              icon="refresh"
              label="Rescan shared folders"
              title="Force a fresh scan; automatic watching already checks files changed outside DocWorkspace"
              small
              onClick={() => void scan()}
              disabled={scanning}
            />
          </div>
        </aside>
        ) : null}

        <section
          className={`${currentRoot?.kind === 'file' ? 'files-panel is-single' : 'files-panel'}${
            roots.length > 1 ? ' has-root-switcher' : ''
          }`}
          aria-label="Documents"
          style={{ overflow: 'clip' }}
        >
          {/* Narrow windows lose the roots rail. Tablet widths use a compact
              strip; phone widths use one native select because pills clip the
              current location. One root needs no switcher: the breadcrumb
              already names it. */}
          {roots.length > 1 ? (
            <label className="root-select-field">
              <span className="visually-hidden">Shared location</span>
              <select
                className="root-select"
                value={rootId ?? ''}
                onChange={(event) => {
                  setRootId(event.target.value);
                  setDir('');
                  setQuery('');
                  setSearchScope('folder');
                  clearSelection();
                }}
              >
                {roots.map((root) => (
                  <option key={root.root_id} value={root.root_id}>
                    {root.name}
                    {root.paused ? ' · Paused' : root.access_mode === 'VIEW' ? ' · View only' : ''}
                  </option>
                ))}
              </select>
              <Icon name="chevron-down" size={13} />
            </label>
          ) : null}
          {roots.length > 1 ? (
            <div className="root-strip" role="group" aria-label="Shared locations">
              {roots.map((root) => (
                <button
                  key={root.root_id}
                  className="chip"
                  aria-pressed={root.root_id === rootId}
                  onClick={() => {
                    setRootId(root.root_id);
                    setDir('');
                    setQuery('');
                    setSearchScope('folder');
                    clearSelection();
                  }}
                  title={root.path}
                >
                  <Icon name={root.kind === 'file' ? 'file' : 'folder'} size={14} />
                  <span>{root.name}</span>
                </button>
              ))}
                        {roots.length > 1 ? (
              <span className="strip-actions">
                <IconButton
                  icon="folder"
                  label="Add folder"
                  title="Share another folder from this PC"
                  small
                  onClick={() => void addFolderNow()}
                  disabled={adding}
                />
                <IconButton
                  icon="file"
                  label="Add files"
                  title="Share files from this PC"
                  small
                  onClick={() => void addFilesNow()}
                  disabled={adding}
                />
                <IconButton
                  icon="refresh"
                  label="Rescan shared folders"
                  title="Force a fresh scan; automatic watching already checks files changed outside DocWorkspace"
                  small
                  onClick={() => void scan()}
                  disabled={scanning}
                />
              </span>
            ) : null}
          </div>
          ) : null}
          <div className="file-bar toolbar" role="toolbar" aria-label="File actions">
            <div className={`file-nav-row ${dir ? '' : 'is-root'}`}>
              <div className="crumbs">
              <button
                onClick={() => setDir('')}
                title="Top of this shared location"
                className={dropTarget === 'crumb:' ? 'drop-target' : ''}
                {...dropPropsFor('crumb:', '')}
              >
                <span className="row" style={{ gap: 6 }}>
                  <Icon name="folder" size={14} />
                  {currentRoot?.name ?? 'Home'}
                </span>
              </button>
              {segments.map((segment, index) => {
                const path = segments.slice(0, index + 1).join('/');
                return (
                  <span key={path} className="row" style={{ gap: 0 }}>
                    <span className="sep" aria-hidden>
                      ›
                    </span>
                    <button
                      onClick={() => setDir(path)}
                      className={dropTarget === `crumb:${path}` ? 'drop-target' : ''}
                      {...dropPropsFor(`crumb:${path}`, path)}
                    >
                      {segment}
                    </button>
                  </span>
                );
              })}
            </div>
            <div className="spacer" />
            <button
              className="btn btn-sm"
              aria-label="New"
              onClick={() => setCreating(true)}
              disabled={!editableRoot || currentRoot?.kind === 'file'}
              title={
                currentRoot?.kind === 'file'
                  ? 'A single-file share has no folder to create inside'
                  : editableRoot
                    ? 'Create an empty text file or folder here'
                    : 'This share is View only or paused'
              }
            >
              <Icon name="plus" size={14} />
              <span className="btn-label">New</span>
            </button>

            <IconButton
              icon="refresh"
              label="Refresh this folder"
              title="Refresh this folder (Ctrl+R)"
              small
              onClick={() => setReloadKey((value) => value + 1)}
              disabled={loading}
            />
            {roots.length <= 1 ? (
              <>
                <IconButton
                  icon="refresh"
                  label="Rescan shared folders"
                  title="Force a fresh scan — refreshing the listing is not scanning: a file added outside DocWorkspace can appear before the index knows it"
                  small
                  onClick={() => void scan()}
                  disabled={scanning}
                />
                <button
                  className="btn btn-sm"
                  onClick={() => void addFolderNow()}
                  disabled={adding}
                  title="Share another folder from this PC"
                >
                  <Icon name="folder" size={14} />
                  <span className="btn-label">Add folder</span>
                </button>
                <button
                  className="btn btn-sm"
                  onClick={() => void addFilesNow()}
                  disabled={adding}
                  title="Share files from this PC"
                  aria-label="Add files"
                >
                  <Icon name="file" size={14} />
                  <span className="btn-label">Add files</span>
                </button>
              </>
            ) : null}
            <span className="view-switch" role="group" aria-label="View as">
              <IconButton
                icon="list"
                label="View as a list"
                title="List view"
                small
                pressed={viewMode === 'list'}
                onClick={() => chooseViewMode('list')}
              />
              <IconButton
                icon="grid"
                label="View as a grid"
                title="Grid view"
                small
                pressed={viewMode === 'grid'}
                onClick={() => chooseViewMode('grid')}
              />
            </span>
            <IconButton
              icon="info"
              label={showDetails ? 'Hide details pane' : 'Show details pane'}
              title={showDetails ? 'Hide details' : 'Show details'}
              small
              pressed={showDetails}
              onClick={() => {
                setDetailsPinned(true);
                setShowDetails((value) => !value);
              }}
            />
            <label className="sort-field scope-field file-query-item">
                <span className="visually-hidden">Search scope</span>
                <select
                  className="sort-select scope-select"
                  value={searchScope}
                  onChange={(e) => setSearchScope(e.target.value as 'folder' | 'share')}
                >
                  <option value="folder">This folder</option>
                  <option value="share">Whole share</option>
                </select>
                <Icon name="chevron" size={13} />
              </label>
            {/* The conditional filter stays before the auto-right-aligned search:
                it consumes slack when it appears instead of pushing search sideways. */}
            {entries.length > 1 ? (
              <label
                className={
                  filter === 'all' ? 'type-filter-select-field' : 'type-filter-select-field is-active'
                }
              >
                <span className="visually-hidden">Filter by type</span>
                <select
                  className="type-filter-select"
                  value={filter}
                  onChange={(event) => setFilter(event.target.value as FilterKey)}
                >
                  {FILTERS.map((item) => (
                    <option key={item.id} value={item.id}>
                      {item.id === 'all' ? 'All types' : item.label}
                    </option>
                  ))}
                </select>
                <span className="type-filter-compact-icon" aria-hidden>
                  <Icon name="filter" size={14} />
                </span>
                <Icon name="chevron-down" size={13} />
              </label>
            ) : null}
            <SearchField
              label={searchScope === 'share' ? 'Search this share' : 'Search this folder'}
              value={query}
              onChange={setQuery}
              hotkey=""
              inputRef={searchRef}
            />
            {/* In list view the column headers carry sorting; the dropdown
                only earns its space in grid view, where no headers exist. */}
            {viewMode === 'grid' ? (
            <label className="sort-field">
              <span className="visually-hidden">Sort documents</span>
              <select
                className="sort-select"
                value={sort}
                onChange={(e) => setSort(e.target.value as SortKey)}
              >
                <option value="name">Name A–Z</option>
                <option value="newest">Recent first</option>
                <option value="size">Largest first</option>
              </select>
              <span className="sort-compact-icon" aria-hidden>
                <Icon name="sort" size={15} />
              </span>
              <Icon name="chevron" size={13} />
            </label>
            ) : null}
            </div>
          </div>

          {shareSearching && shareInventoryError ? (
            <Banner tone="warning">The whole share could not be searched. {shareInventoryError}</Banner>
          ) : null}
          {shareSearching && shareContentError ? (
            <Banner tone="warning">
              Document contents could not be searched, so only file names and paths are being matched. {shareContentError}
            </Banner>
          ) : null}
          {shareSearching && activeContentSearch && !activeContentSearch.indexComplete ? (
            <Banner tone="warning">
              The PC is still preparing text search ({activeContentSearch.indexedFiles} of {activeContentSearch.eligibleFiles} documents). Newly changed documents may be missing yet.
            </Banner>
          ) : null}
          {shareSearching && activeContentSearch && activeContentSearch.unreadableFiles > 0 ? (
            <Banner tone="warning">
              {plural(activeContentSearch.unreadableFiles, 'document')} could not be text-read. {activeContentSearch.unreadableFiles === 1 ? 'It is' : 'They are'} still matched by name and path.
            </Banner>
          ) : null}
          {shareSearching && activeContentSearch?.truncated ? (
            <Banner tone="warning">
              Many documents match. Showing the first {activeContentSearch.entries.length}; make the search more specific.
            </Banner>
          ) : null}

          {recoveryError ? (
            <Banner tone="warning">
              Recovery copies could not be checked. {recoveryError}
            </Banner>
          ) : null}

          {recoveryRows.length > 0 || folderRecoveryRows.length > 0 ? (
            <section
              className="recovery-panel"
              aria-label={folderRecoveryRows.length > 0 ? 'Recover deleted items' : 'Recover deleted files'}
            >
              <div className="recovery-head">
                <div>
                  <span className="eyebrow">Recovery</span>
                  <h2>
                    {[
                      recoveryRows.length > 0 ? plural(recoveryRows.length, 'deleted file') : null,
                      folderRecoveryRows.length > 0
                        ? plural(folderRecoveryRows.length, 'deleted folder')
                        : null,
                    ]
                      .filter(Boolean)
                      .join(' and ')}{' '}
                    can be restored
                  </h2>
                </div>
                <button
                  className="btn btn-sm btn-ghost"
                  aria-expanded={recoveryOpen}
                  onClick={() => setRecoveryOpen((open) => !open)}
                >
                  {recoveryOpen ? 'Hide' : 'Show'}
                </button>
              </div>

              {recoveryOpen ? (
                <div className="recovery-list">
                  <p className="small muted recovery-note">
                    Deleted items stay out of this folder. The verified copies below remain in PC recovery.
                  </p>
                  {recoveryRows.map((item) => {
                    const previewOpen = recoveryPreviewFor === item.version_id;
                    const canPreview = canPreviewRecovery(item.name);
                    return (
                      <article className="recovery-item" key={`${item.file_id}:${item.version_id}`}>
                        <div className="recovery-row">
                          <span className="icon-box file" aria-hidden>
                            <Icon name="restore" size={15} />
                          </span>
                          <div className="recovery-main">
                            <strong>{item.name}</strong>
                            <span className="small faint">
                              Revision {item.version_rev} · {timeAgo(item.deleted_at)} ·{' '}
                              {formatBytes(item.version_size)}
                            </span>
                            <span className="small faint mono recovery-path">{item.rel_path}</span>
                            {!item.backup_available ? (
                              <span className="small warn-text">
                                The backup file is missing, so this copy cannot be restored.
                              </span>
                            ) : null}
                          </div>
                          <div className="recovery-actions">
                            {canPreview && item.backup_available ? (
                              <button
                                className="btn btn-sm btn-ghost"
                                aria-expanded={previewOpen}
                                onClick={() => void toggleRecoveryPreview(item)}
                              >
                                {previewOpen ? 'Hide preview' : 'Preview'}
                              </button>
                            ) : null}
                            <button
                              className="btn btn-sm"
                              disabled={
                                !item.backup_available ||
                                  !editableRoot ||
                                  restoring === item.file_id ||
                                  purging === item.file_id
                              }
                              title={
                                !editableRoot
                                  ? 'This share is View only or paused'
                                  : item.backup_available
                                    ? `Restore ${item.name}`
                                    : 'The backup file is missing'
                              }
                              onClick={() => setConfirmRecovery(item)}
                            >
                              {restoring === item.file_id ? 'Restoring…' : 'Restore'}
                            </button>
                            <button
                              className="btn btn-sm btn-ghost btn-danger-text"
                              disabled={
                                !editableRoot || purging === item.file_id || restoring === item.file_id
                              }
                              title={
                                !editableRoot
                                  ? 'This share is View only or paused'
                                  : `Delete every preserved copy of ${item.name}`
                              }
                              onClick={() => setConfirmPurge(item)}
                            >
                              {purging === item.file_id ? 'Removing…' : 'Delete forever'}
                            </button>
                          </div>
                        </div>
                        {previewOpen ? (
                          <div className="recovery-preview">
                            {recoveryPreviewLoading ? (
                              <Spinner label="Reading the saved copy…" />
                            ) : recoveryPreview?.id === item.version_id ? (
                              <>
                                {!recoveryPreview.matches ? (
                                  <p className="small warn-text">
                                    This copy does not match the recorded checksum. Restore is
                                    blocked until the backup is repaired.
                                  </p>
                                ) : null}
                                <StructuredDocumentText text={recoveryPreview.text} structure={recoveryPreview.structure ?? ''} />
                              </>
                            ) : (
                              <div className="row" style={{ gap: 10, alignItems: 'center' }}>
                                <p className="small warn-text" style={{ margin: 0 }}>
                                  {recoveryPreviewError ?? 'The saved copy could not be read.'}
                                </p>
                                <button
                                  className="btn btn-sm btn-ghost"
                                  onClick={() => void loadRecoveryPreview(item)}
                                >
                                  Try again
                                </button>
                              </div>
                            )}
                          </div>
                        ) : null}
                      </article>
                    );
                  })}
                  {folderRecoveryRows.map((item) => (
                    <article className="recovery-item" key={item.deletion_id}>
                      <div className="recovery-row">
                        <span className="icon-box folder" aria-hidden>
                          <Icon name="folder" size={15} />
                        </span>
                        <div className="recovery-main">
                          <strong>{item.name}</strong>
                          <span className="small faint">
                            {folderRecoveryContents(item)} · {timeAgo(item.deleted_at)}
                          </span>
                          <span className="small faint mono recovery-path">{item.rel_path}</span>
                          {!item.backup_available ? (
                            <span className="small warn-text">
                              The recovery folder is missing or incomplete, so this copy cannot be restored.
                            </span>
                          ) : null}
                        </div>
                        <div className="recovery-actions">
                          <button
                            className="btn btn-sm"
                            disabled={
                              !item.backup_available ||
                              !editableRoot ||
                              restoringFolder === item.deletion_id ||
                              purgingFolder === item.deletion_id
                            }
                            title={
                              !editableRoot
                                ? 'This share is View only or paused'
                                : item.backup_available
                                  ? `Restore folder ${item.name}`
                                  : 'The recovery folder is missing or incomplete'
                            }
                            onClick={() => setConfirmFolderRecovery(item)}
                          >
                            {restoringFolder === item.deletion_id ? 'Restoring…' : 'Restore'}
                          </button>
                          <button
                            className="btn btn-sm btn-ghost btn-danger-text"
                            disabled={
                              !editableRoot ||
                              purgingFolder === item.deletion_id ||
                              restoringFolder === item.deletion_id
                            }
                            title={
                              !editableRoot
                                ? 'This share is View only or paused'
                                : `Delete the recovery copy of ${item.name}`
                            }
                            onClick={() => setConfirmFolderPurge(item)}
                          >
                            {purgingFolder === item.deletion_id ? 'Removing…' : 'Delete forever'}
                          </button>
                        </div>
                      </div>
                    </article>
                  ))}
                </div>
              ) : null}
            </section>
          ) : null}

          {!loading && currentRoot?.kind === 'file' && entries.length > 0 ? (
            /* A single-file share is not a folder with one row in it. Showing a
               table, a search field and type filters for one document is the
               screen promising a workspace it does not have. */
            <div className="single-share">
              <span className="eyebrow">Shared file</span>
              <h2 className="single-share-name">{entries[0].name}</h2>
              <p className="mono small muted single-share-path">{currentRoot.path}</p>
              <p className="small muted single-share-note">
                Only this file is shared. Its folder and the files beside it stay private on this
                PC.
              </p>
              <div className="row single-share-actions">
                <button className="btn btn-primary" onClick={() => void openEntry(entries[0])}>
                  <Icon name="file" size={16} />
                  Open document
                </button>
                <button className="btn" onClick={() => void addFolderNow()} disabled={adding}>
                  <Icon name="folder" size={16} />
                  Share its folder instead
                </button>
                <button className="btn btn-ghost" onClick={() => void revealEntry(entries[0])}>
                  <Icon name="external" size={15} />
                  Show in Explorer
                </button>
              </div>
              <dl className="single-share-facts">
                <div>
                  <dt>Size</dt>
                  <dd>{formatBytes(entries[0].size)}</dd>
                </div>
                <div>
                  <dt>Version</dt>
                  <dd>{entries[0].rev}</dd>
                </div>
                <div>
                  <dt>Updated</dt>
                  <dd>{timeAgo(entries[0].mtime)}</dd>
                </div>
                <div>
                  <dt>Access</dt>
                  <dd>{currentRoot.access_mode === 'VIEW' ? 'View only' : 'Read and write'}</dd>
                </div>
              </dl>
            </div>
          ) : loading ? (
            <SkeletonRows rows={5} countKey="files" />
          ) : shareSearching && shareSearchLoading ? (
            <div className="share-search-loading" role="status">
              <Spinner />
              Searching every folder in this share…
            </div>
          ) : visible.length === 0 ? (
            <Empty
              icon={filtered ? 'search' : 'folder'}
              title={filtered ? 'Nothing matches' : 'This folder is empty'}
              action={
                filtered ? (
                  <button
                    className="btn btn-sm"
                    onClick={() => {
                      setQuery('');
                      setFilter('all');
                    }}
                  >
                    Clear search and filters
                  </button>
                ) : (
                  <button className="btn btn-sm" onClick={() => void scan()}>
                    Scan again
                  </button>
                )
              }
            >
              {filtered
                ? 'Try a different word or type, or clear the filters to see everything here.'
                : 'Documents added here are indexed automatically. Hidden files and dependency folders are skipped.'}
            </Empty>
          ) : viewMode === 'grid' ? (
            <div className="doc-grid" role="list" aria-label={shareSearching ? "Documents in this share" : "Documents in this folder"}>
              {visible.map((entry, index) => {
                const isSelected = selectedSet.has(entry.rel_path);
                return (
                  <button
                    key={entry.rel_path}
                    role="listitem"
                    data-row-path={entry.rel_path}
                    className={`doc-card ${isSelected ? 'is-selected' : ''} ${dropTarget === `folder:${entry.rel_path}` ? 'drop-target' : ''}`}
                    draggable={editableRoot && !entry.missing}
                    onDragStart={(event) => startEntryDrag(entry, isSelected, event)}
                    onDragEnd={endEntryDrag}
                    {...(entry.kind === 'folder' ? dropPropsFor(`folder:${entry.rel_path}`, entry.rel_path) : {})}
                    onClick={(event) => selectRow(entry, index, event)}
                    onDoubleClick={() => void openEntry(entry)}
                    onContextMenu={(event) => {
                      event.preventDefault();
                      openMenu(entry, event.clientX, event.clientY);
                    }}
                    onKeyDown={(event) => {
                      if ((event.key === 'F10' && event.shiftKey) || event.key === 'ContextMenu') {
                        event.preventDefault();
                        const rect = event.currentTarget.getBoundingClientRect();
                        openMenu(entry, rect.left + 24, rect.top + 18);
                        return;
                      }
                      onRowKey(event, index);
                    }}
                    aria-selected={isSelected}
                    aria-label={`${entry.name}${shareSearching && parentOf(entry.rel_path) ? `, in ${parentOf(entry.rel_path)}` : ''}, ${kindLabel(entry)}${isSelected ? ', selected' : ''}`}
                    title={shareSearching ? `${entry.rel_path} · double-click or press Enter to open` : 'Double-click or press Enter to open · Right-click for actions'}
                  >
                    <GridVisual entry={entry} />
                    <span className="doc-card-name">{entry.name}</span>
                    <span className="doc-card-sub">
                      {entry.missing ? (
                        <span className="warn-text">Missing · open to restore</span>
                      ) : entry.kind === 'file' && !entry.file_id ? (
                        'Indexing…'
                      ) : (
                        <>
                          {kindLabel(entry)}
                          {entry.kind === 'file' ? ` · ${formatBytes(entry.size)}` : ''}
                        </>
                      )}
                    </span>
                  </button>
                );
              })}
            </div>
          ) : (
            <div role="table" aria-label={shareSearching ? "Documents in this share" : "Documents in this folder"} aria-rowcount={visible.length}>
              <div className="doc-head" role="row">
                <button
                  role="columnheader"
                  className={`col-sort ${sort === 'name' ? 'is-active' : ''}`}
                  aria-sort={sort === 'name' ? 'ascending' : undefined}
                  onClick={() => setSort('name')}
                  title="Sort by name"
                >
                  Name{sort === 'name' ? ' ↓' : ''}
                </button>
                <span className="num" role="columnheader">
                  Type
                </span>
                <button
                  role="columnheader"
                  className={`num col-sort ${sort === 'size' ? 'is-active' : ''}`}
                  aria-sort={sort === 'size' ? 'descending' : undefined}
                  onClick={() => setSort('size')}
                  title="Sort by size, largest first"
                >
                  Size{sort === 'size' ? ' ↓' : ''}
                </button>
                <button
                  role="columnheader"
                  className={`num col-sort ${sort === 'newest' ? 'is-active' : ''}`}
                  aria-sort={sort === 'newest' ? 'descending' : undefined}
                  onClick={() => setSort('newest')}
                  title="Sort by updated, recent first"
                >
                  Updated{sort === 'newest' ? ' ↓' : ''}
                </button>
                <span className="num" role="columnheader">
                  State
                </span>
              </div>
              {visible.map((entry, index) => {
                const isSelected = selectedSet.has(entry.rel_path);
                return (
                  <button
                    key={entry.rel_path}
                    role="row"
                    data-row-path={entry.rel_path}
                    className={`doc-row ${isSelected ? 'is-selected' : ''} ${entry.search_snippet ? 'has-snippet' : ''} ${dropTarget === `folder:${entry.rel_path}` ? 'drop-target' : ''}`}
                    draggable={editableRoot && !entry.missing}
                    onDragStart={(event) => startEntryDrag(entry, isSelected, event)}
                    onDragEnd={endEntryDrag}
                    {...(entry.kind === 'folder' ? dropPropsFor(`folder:${entry.rel_path}`, entry.rel_path) : {})}
                    onClick={(event) => selectRow(entry, index, event)}
                    onDoubleClick={() => void openEntry(entry)}
                    onContextMenu={(event) => {
                      event.preventDefault();
                      openMenu(entry, event.clientX, event.clientY);
                    }}
                    onKeyDown={(event) => {
                      if (event.key === 'F10' && event.shiftKey) {
                        event.preventDefault();
                        const rect = event.currentTarget.getBoundingClientRect();
                        openMenu(entry, rect.left + 24, rect.top + 18);
                        return;
                      }
                      if (event.key === 'ContextMenu') {
                        event.preventDefault();
                        const rect = event.currentTarget.getBoundingClientRect();
                        openMenu(entry, rect.left + 24, rect.top + 18);
                        return;
                      }
                      onRowKey(event, index);
                    }}
                    aria-selected={isSelected}
                    aria-label={`${entry.name}${shareSearching && parentOf(entry.rel_path) ? `, in ${parentOf(entry.rel_path)}` : ''}, ${kindLabel(entry)}${isSelected ? ', selected' : ''}`}
                    title={shareSearching ? `${entry.rel_path} · double-click or press Enter to open` : 'Double-click or press Enter to open · Right-click for actions'}
                  >
                    <span className="doc-name" role="cell">
                      <span className={`row-check ${isSelected ? 'is-on' : ''}`} aria-hidden>
                        {isSelected ? <Icon name="check" size={10} strokeWidth={2.4} /> : null}
                      </span>
                      <RowVisual entry={entry} />
                      <span className="item-main">
                        <span className="item-title">{entry.name}</span>
                        {entry.missing ? (
                          <span className="item-sub warn-text">
                            {restoring === entry.file_id
                              ? 'Restoring the last saved version…'
                              : 'Missing from this PC · open to restore'}
                          </span>
                        ) : entry.kind === 'file' && !entry.file_id ? (
                          <span className="item-sub">Indexing…</span>
                        ) : (
                          <>
                            <span className={`item-sub row-purpose ${shareSearching ? 'share-path' : ''}`}>
                              {shareSearching && parentOf(entry.rel_path)
                                ? `${parentOf(entry.rel_path)} · `
                                : ''}
                              {kindLabel(entry)} · {timeAgo(entry.mtime)}
                            </span>
                            {entry.search_snippet ? (
                              <span className="item-sub search-snippet">{entry.search_snippet}</span>
                            ) : null}
                          </>
                        )}
                      </span>
                    </span>
                    <span className="cell cell-type" role="cell">
                      {entry.kind === 'folder' ? 'Folder' : kindLabel(entry)}
                    </span>
                    <span className="cell num" role="cell">
                      {entry.kind === 'file' ? formatBytes(entry.size) : '—'}
                    </span>
                    <span className="cell num" role="cell">
                      {entry.mtime > 0 ? timeAgo(entry.mtime) : '—'}
                    </span>
                    <span className="cell cell-end" role="cell">
                      {entry.missing ? (
                        <Badge tone="warning">Missing</Badge>
                      ) : entry.kind === 'folder' ? (
                        <Icon name="chevron" size={15} />
                      ) : !entry.file_id ? (
                        <Badge tone="warning">Not indexed</Badge>
                      ) : TEXT_CAPABILITIES.has(entry.capability) && !entry.editable ? (
                        <Badge>View only</Badge>
                      ) : null}
                    </span>
                  </button>
                );
              })}
            </div>
          )}
        </section>

        {selectedEntries.length > 0 && !shareSearching ? (
          <div className="selection-bar" role="toolbar" aria-label="Actions for the selected items">
            <span className="selection-count">
              {selectedEntries.length === 1
                ? (selectedEntries[0].kind === 'folder' ? '1 folder' : '1 document')
                : `${selectedEntries.length} items`}
            </span>
            <span className="selection-actions">
              <button
                className="btn btn-sm"
                onClick={() => setMoving(selectedEntries)}
                disabled={!editableRoot}
                title={editableRoot ? 'Move the selection' : 'This share is View only or paused'}
              >
                <Icon name="move" size={14} />
                <span className="btn-label">Move</span>
              </button>
              <button
                className="btn btn-sm"
                onClick={() => setCopying(selectedEntries)}
                disabled={!editableRoot}
                title={editableRoot ? 'Copy the selection' : 'This share is View only or paused'}
              >
                <Icon name="copy" size={14} />
                <span className="btn-label">Copy</span>
              </button>
              <button
                className="btn btn-sm btn-danger-quiet"
                onClick={() => setDeleting(selectedEntries)}
                disabled={!editableRoot}
                title={editableRoot ? 'Delete the selection' : 'This share is View only or paused'}
              >
                <Icon name="trash" size={14} />
                <span className="btn-label">Delete</span>
              </button>
              <button className="icon-btn selection-close" aria-label="Clear selection" onClick={clearSelection}>
                <Icon name="close" size={14} />
              </button>
            </span>
          </div>
        ) : null}

        {showDetails ? (
          <aside className="details" aria-label="Selection details">
            <div className="details-head">
              <span className="eyebrow">Details</span>
              <button
                className="btn btn-icon btn-ghost btn-sm"
                aria-label="Hide details pane"
                title="Hide details"
                onClick={() => setShowDetails(false)}
              >
                <Icon name="close" size={14} />
              </button>
            </div>

            {selectedEntries.length > 1 ? (
              <div className="details-multi">
                <div className="details-main">
                  <span className="details-glyph">
                    <Icon name="files" size={20} />
                  </span>
                  <div className="details-title">
                    <span className="details-name">
                      {selectedEntries.length} items selected
                    </span>
                    <span className="small faint">
                      {[
                        selectedEntries.filter((entry) => entry.kind === 'file').length > 0
                          ? plural(
                              selectedEntries.filter((entry) => entry.kind === 'file').length,
                              'document',
                            )
                          : null,
                        selectedEntries.filter((entry) => entry.kind === 'folder').length > 0
                          ? plural(
                              selectedEntries.filter((entry) => entry.kind === 'folder').length,
                              'folder',
                            )
                          : null,
                      ]
                        .filter(Boolean)
                        .join(' · ')}
                    </span>
                  </div>
                </div>
                <div className="details-action-list" aria-label="Actions for the selected items">
                  <button className="detail-action" onClick={clearSelection}>
                    <span className="detail-action-icon"><Icon name="close" size={15} /></span>
                    <span>Clear selection</span>
                  </button>
                  <button
                    className="detail-action"
                    onClick={() => setMoving(selectedEntries)}
                    disabled={!editableRoot}
                  >
                    <span className="detail-action-icon"><Icon name="move" size={16} /></span>
                    <span>Move selected</span>
                  </button>
                  <button
                    className="detail-action"
                    onClick={() => setCopying(selectedEntries)}
                    disabled={!editableRoot}
                  >
                    <span className="detail-action-icon"><Icon name="copy" size={16} /></span>
                    <span>Copy selected</span>
                  </button>
                  {editableRoot ? <div className="detail-action-separator" /> : null}
                  <button
                    className="detail-action is-danger"
                    onClick={() => setDeleting(selectedEntries)}
                    disabled={!editableRoot}
                  >
                    <span className="detail-action-icon"><Icon name="trash" size={16} /></span>
                    <span>Delete selected</span>
                  </button>
                </div>
                <p className="small faint details-hint">
                  Ctrl-click adds · Shift-click selects a range
                </p>
              </div>
            ) : primaryEntry ? (
              <>
                <div className="details-main">
                  <span
                    className={`details-glyph ${primaryEntry.kind === 'folder' ? 'folder' : 'file'}`}
                  >
                    <Icon name={primaryEntry.kind === 'folder' ? 'folder' : 'file'} size={22} />
                  </span>
                  <div className="details-title">
                    <span className="details-name">{primaryEntry.name}</span>
                    <span className="small faint">{kindLabel(primaryEntry)}</span>
                  </div>
                </div>

                {primaryEntry.kind === 'file' && primaryEntry.capability === 'image' && !primaryEntry.missing ? (
                  <DetailsImagePreview entry={primaryEntry} />
                ) : null}
                {primaryEntry.kind === 'file' &&
                TEXT_PREVIEW_CAPABILITIES.has(primaryEntry.capability) &&
                !primaryEntry.missing ? (
                  <DetailsTextPreview entry={primaryEntry} />
                ) : null}

                <dl className="detail-rows">
                  <div className="detail-row">
                    <dt>Location</dt>
                    <dd>
                      {currentRoot?.name}
                      {primaryEntry.rel_path.includes('/')
                        ? `\\${parentOf(primaryEntry.rel_path).replace(/\//g, '\\')}`
                        : ''}
                    </dd>
                  </div>
                  <div className="detail-row">
                    <dt>Type</dt>
                    <dd>{kindLabel(primaryEntry)}</dd>
                  </div>
                  {primaryEntry.kind === 'file' ? (
                    <>
                      <div className="detail-row">
                        <dt>Size</dt>
                        <dd>{formatBytes(primaryEntry.size)}</dd>
                      </div>
                      <div className="detail-row">
                        <dt>Version</dt>
                        <dd>{primaryEntry.rev}</dd>
                      </div>
                      <div className="detail-row">
                        <dt>Updated</dt>
                        <dd>{timeAgo(primaryEntry.mtime)}</dd>
                      </div>
                    </>
                  ) : null}
                  <div className="detail-row">
                    <dt>State</dt>
                    <dd>
                      {primaryEntry.missing
                        ? 'Missing from this PC'
                        : primaryEntry.kind === 'folder'
                          ? 'Shared folder'
                          : !primaryEntry.file_id
                            ? 'Indexing…'
                            : editableRoot
                              ? 'View and edit'
                              : 'View only'}
                    </dd>
                  </div>
                </dl>

                <div className="details-action-list" aria-label={`Actions for ${primaryEntry.name}`}>
                  <button
                    className="detail-action is-primary"
                    onClick={() => void openEntry(primaryEntry)}
                  >
                    <span className="detail-action-icon">
                      <Icon name={primaryEntry.kind === 'folder' ? 'folder' : 'file'} size={16} />
                    </span>
                    <span>
                      {primaryEntry.kind === 'folder'
                        ? 'Open folder'
                        : primaryEntry.editable ||
                            TEXT_CAPABILITIES.has(primaryEntry.capability) ||
                            primaryEntry.capability === 'image'
                          ? 'Open'
                          : 'Open in default app'}
                    </span>
                  </button>
                  {primaryEntry.kind === 'file' && primaryEntry.file_id ? (
                    <button className="detail-action" onClick={() => void revealEntry(primaryEntry)}>
                      <span className="detail-action-icon"><Icon name="folder" size={16} /></span>
                      <span>Show in folder</span>
                    </button>
                  ) : null}
                  {primaryEntry.kind === 'file' && primaryEntry.file_id ? (
                    <button
                      className="detail-action"
                      onClick={() => void toggleHistory(primaryEntry)}
                      aria-expanded={historyFor === primaryEntry.file_id}
                    >
                      <span className="detail-action-icon"><Icon name="clock" size={16} /></span>
                      <span>{historyFor === primaryEntry.file_id ? 'Hide version history' : 'Version history'}</span>
                    </button>
                  ) : null}
                  <button
                    className="detail-action"
                    onClick={() => setCopying([primaryEntry])}
                    disabled={!editableRoot}
                    title={editableRoot ? 'Copy to another folder' : 'This share is View only or paused'}
                  >
                    <span className="detail-action-icon"><Icon name="copy" size={16} /></span>
                    <span>Copy to…</span>
                  </button>
                  <button className="detail-action" onClick={() => void copyPath(primaryEntry)}>
                    <span className="detail-action-icon"><Icon name="copy" size={16} /></span>
                    <span>Copy path</span>
                  </button>
                  {editableRoot ? <div className="detail-action-separator" /> : null}
                  <button
                    className="detail-action"
                    onClick={() => startRename(primaryEntry)}
                    disabled={!editableRoot}
                    title={editableRoot ? 'Rename (F2)' : 'This share is View only or paused'}
                  >
                    <span className="detail-action-icon"><Icon name="pen" size={16} /></span>
                    <span>Rename</span>
                  </button>
                  <button
                    className="detail-action"
                    onClick={() => setMoving([primaryEntry])}
                    disabled={!editableRoot}
                    title={editableRoot ? 'Move to another folder' : 'This share is View only or paused'}
                  >
                    <span className="detail-action-icon"><Icon name="move" size={16} /></span>
                    <span>Move</span>
                  </button>
                  <button
                    className="detail-action is-danger"
                    onClick={() => setDeleting([primaryEntry])}
                    disabled={!editableRoot}
                    title={editableRoot ? 'Delete' : 'This share is View only or paused'}
                  >
                    <span className="detail-action-icon"><Icon name="trash" size={16} /></span>
                    <span>Delete</span>
                  </button>
                </div>
                {historyFor === primaryEntry.file_id ? (
                  <section
                    className="details-history"
                    aria-label={`Version history for ${primaryEntry.name}`}
                  >
                    <div className="details-history-head">
                      <span className="eyebrow">Version history</span>
                      <span className="small faint">
                        {historyLoading ? 'Loading…' : plural(historyRows.length, 'saved copy', 'saved copies')}
                      </span>
                    </div>
                    {historyError ? (
                      <p className="small danger-text">{historyError}</p>
                    ) : null}
                    {!historyLoading && !historyError && historyRows.length === 0 ? (
                      <p className="small muted">
                        No earlier copy is saved yet. Versions appear before verified changes and
                        deletion.
                      </p>
                    ) : null}
                    {historyRows.map((item) => {
                      const previewOpen = historyPreviewFor === item.version_id;
                      return (
                        <article className="history-row" key={item.version_id}>
                          <div className="history-main">
                            <span className="history-title">Revision {item.rev}</span>
                            <span className="small faint" title={formatTime(item.created_at)}>
                              {Date.now() - item.created_at < 24 * 60 * 60 * 1000
                                // Today reads as rhythm; anything older needs
                                // its date. The audit caught rows that said
                                // only "7 min ago" — fine for minutes, blind
                                // for days. The exact moment stays one hover
                                // away regardless.
                                ? timeAgo(item.created_at)
                                : formatTime(item.created_at)} · {formatBytes(item.size)} ·{' '}
                              {item.device_name || 'Unknown device'}
                            </span>
                          </div>
                          <div className="history-actions">
                            {canPreviewRecovery(primaryEntry.name) ? (
                              <button
                                className="btn btn-sm btn-ghost"
                                onClick={() => void toggleHistoryPreview(item)}
                              >
                                {previewOpen ? 'Hide' : 'Preview'}
                              </button>
                            ) : null}
                            <button
                              className="btn btn-sm"
                              disabled={
                                !editableRoot ||
                                restoring !== null ||
                                (historyPreview?.id === item.version_id && !historyPreview.matches)
                              }
                              title={
                                historyPreview?.id === item.version_id && !historyPreview.matches
                                  ? 'This copy no longer matches its recorded hash'
                                  : editableRoot
                                    ? 'Restore this verified copy'
                                    : 'This share is View only or paused'
                              }
                              onClick={() =>
                                setConfirmHistoryRestore({ entry: primaryEntry, version: item })
                              }
                            >
                              {restoring === item.version_id ? 'Restoring…' : 'Restore'}
                            </button>
                          </div>
                          {previewOpen ? (
                            <div className="history-preview">
                              {historyPreviewLoading ? (
                                <p className="small muted">Reading the saved copy…</p>
                              ) : historyPreviewError ? (
                                <p className="small danger-text">{historyPreviewError}</p>
                              ) : historyPreview?.id === item.version_id ? (
                                <>
                                  {!historyPreview.matches ? (
                                    <p className="small danger-text">
                                      This copy no longer matches its recorded hash. Do not restore
                                      it.
                                    </p>
                                  ) : null}
                                  <StructuredDocumentText text={historyPreview.text} structure={historyPreview.structure ?? ''} />
                                </>
                              ) : null}
                            </div>
                          ) : null}
                        </article>
                      );
                    })}
                  </section>
                ) : null}
              </>
            ) : (
              <div className="details-blank">
                <span className="details-glyph">
                  <Icon name="info" size={20} />
                </span>
                <p className="small muted">
                  Select a document to see its location, revision and state.
                </p>
              </div>
            )}
          </aside>
        ) : null}
      </div>

      {lastScan ? <p className="page-foot small faint">Index: {lastScan}</p> : null}

      {viewingImage ? (
        <ImageViewerDialog
          entry={viewingImage}
          position={viewingImagePosition}
          canPrevious={viewingImageIndex > 0}
          canNext={viewingImageIndex >= 0 && viewingImageIndex < imageSequence.length - 1}
          onPrevious={previousImage}
          onNext={nextImage}
          onClose={() => setViewingImage(null)}
          onOpenExternal={() => {
            if (!viewingImage.file_id) return;
            void api.openExternal(viewingImage.file_id).catch((error) => {
              notify(api.errorText(error), 'danger');
            });
          }}
        />
      ) : null}

      {browsingArchive ? (
        <ArchiveDialog
          entry={browsingArchive}
          onClose={() => setBrowsingArchive(null)}
          onOpenExternal={() => {
            if (browsingArchive.file_id) void api.openExternal(browsingArchive.file_id);
          }}
        />
      ) : null}
      {playingMedia ? (
        <MediaPlayerDialog
          entry={playingMedia}
          onClose={() => setPlayingMedia(null)}
          onOpenExternal={() => {
            if (!playingMedia.file_id) return;
            void api.openExternal(playingMedia.file_id).catch((error) => {
              notify(api.errorText(error), 'danger');
            });
          }}
        />
      ) : null}

      {readingEntry ? (
        <DocumentReaderDialog
          entry={readingEntry}
          onClose={() => setReadingEntry(null)}
          onOpenExternal={() => {
            if (!readingEntry.file_id) return;
            void api.openExternal(readingEntry.file_id).catch((error) => {
              notify(api.errorText(error), 'danger');
            });
          }}
        />
      ) : null}

      {menu ? (
        <ContextMenu
          x={menu.x}
          y={menu.y}
          entry={menu.entry}
          count={selectedEntries.length}
          editable={editableRoot}
          onClose={() => setMenu(null)}
          onOpen={() => {
            setMenu(null);
            void openEntry(menu.entry);
          }}
          onRename={() => startRename(menu.entry)}
          onMove={() => {
            setMenu(null);
            setMoving(selectedEntries.length ? selectedEntries : [menu.entry]);
          }}
          onCopyEntry={() => {
            setMenu(null);
            setCopying(selectedEntries.length ? selectedEntries : [menu.entry]);
          }}
          onReveal={() => {
            setMenu(null);
            void revealEntry(menu.entry);
          }}
          onShowInFolder={
            shareSearching
              ? () => {
                  setMenu(null);
                  showInFolder(menu.entry);
                }
              : null
          }
          onCopy={() => {
            setMenu(null);
            void copyPath(menu.entry);
          }}
          onDelete={() => {
            setMenu(null);
            setDeleting(
              selectedEntries.length ? selectedEntries : [menu.entry],
            );
          }}
        />
      ) : null}

      {creating && rootId ? (
        <CreateDialog
          rootId={rootId}
          dir={dir}
          onClose={() => setCreating(false)}
          onDone={(result) => {
            setCreating(false);
            const relPath = dir ? `${dir}/${result.name}` : result.name;
            setReloadKey((value) => value + 1);
            if (result.kind === 'create_folder') {
              clearSelection();
              setDir(relPath);
              notify(`Folder created · ${result.name}`, 'success');
            } else {
              setSelected([relPath]);
              setAnchor(relPath);
              setPrimary(relPath);
              if (!detailsPinned) setShowDetails(true);
              notify(`Empty text file created · ${result.name}`, 'success');
            }
          }}
        />
      ) : null}

      {renaming && rootId ? (
        <RenameDialog
          entry={renaming}
          rootId={rootId}
          onClose={() => setRenaming(null)}
          onDone={(change) => {
            setRenaming(null);
            setSelected([change.rel_path]);
            setAnchor(change.rel_path);
            setPrimary(change.rel_path);
            setReloadKey((value) => value + 1);
            notify(`Renamed to ${change.name}`, 'success');
          }}
        />
      ) : null}

      {moving && rootId ? (
        <EntryBatchDialog
          operation="move"
          sources={moving}
          rootId={rootId}
          onClose={() => setMoving(null)}
          onDone={(result) => {
            setMoving(null);
            finishEntryBatch('move', result);
          }}
        />
      ) : null}

      {copying && rootId ? (
        <EntryBatchDialog
          operation="copy"
          sources={copying}
          rootId={rootId}
          onClose={() => setCopying(null)}
          onDone={(result) => {
            setCopying(null);
            finishEntryBatch('copy', result);
          }}
        />
      ) : null}

      {confirmRecovery ? (
        <Dialog
          title={`Restore “${confirmRecovery.name}”?`}
          onClose={() => setConfirmRecovery(null)}
          actions={
            <>
              <button className="btn btn-ghost" onClick={() => setConfirmRecovery(null)}>
                Cancel
              </button>
              <button
                className="btn btn-primary"
                onClick={() => {
                  const item = confirmRecovery;
                  setConfirmRecovery(null);
                  void restoreDeleted(item);
                }}
              >
                Restore
              </button>
            </>
          }
        >
          <p className="small muted">
            The verified copy kept as revision {confirmRecovery.version_rev} returns to{' '}
            <span className="mono">{confirmRecovery.rel_path}</span>. The restore is written as a
            new revision rather than rewinding history.
          </p>
        </Dialog>
      ) : null}

      {confirmHistoryRestore ? (
        <Dialog
          title={`Restore revision ${confirmHistoryRestore.version.rev}?`}
          onClose={() => setConfirmHistoryRestore(null)}
          actions={
            <>
              <button className="btn btn-ghost" onClick={() => setConfirmHistoryRestore(null)}>
                Cancel
              </button>
              <button
                className="btn btn-primary"
                onClick={() => {
                  const pending = confirmHistoryRestore;
                  setConfirmHistoryRestore(null);
                  void restoreHistory(pending.entry, pending.version);
                }}
              >
                Restore
              </button>
            </>
          }
        >
          <p className="small muted">
            {confirmHistoryRestore.entry.name} returns to the verified contents of revision{' '}
            {confirmHistoryRestore.version.rev}. The restore is written as a new revision, so the
            current state is preserved in history rather than erased.
          </p>
        </Dialog>
      ) : null}

      {confirmPurge ? (
        <Dialog
          title={`Delete “${confirmPurge.name}” forever?`}
          onClose={() => setConfirmPurge(null)}
          actions={
            <>
              <button className="btn btn-ghost" onClick={() => setConfirmPurge(null)}>
                Cancel
              </button>
              <button
                className="btn btn-danger"
                onClick={() => {
                  const item = confirmPurge;
                  setConfirmPurge(null);
                  void purgeDeleted(item);
                }}
              >
                Delete forever
              </button>
            </>
          }
        >
          <p className="small muted">
            Every preserved copy of {confirmPurge.name} is removed from version history. The file is
            already gone from its folder. This cannot be undone.
          </p>
        </Dialog>
      ) : null}

      {confirmFolderRecovery ? (
        <Dialog
          title={`Restore folder “${confirmFolderRecovery.name}”?`}
          onClose={() => setConfirmFolderRecovery(null)}
          actions={
            <>
              <button className="btn btn-ghost" onClick={() => setConfirmFolderRecovery(null)}>
                Cancel
              </button>
              <button
                className="btn btn-primary"
                onClick={() => {
                  const item = confirmFolderRecovery;
                  setConfirmFolderRecovery(null);
                  void restoreFolder(item);
                }}
              >
                Restore folder
              </button>
            </>
          }
        >
          <p className="small muted">
            The whole folder returns to <span className="mono">{confirmFolderRecovery.rel_path}</span>.{' '}
            {folderRecoverySentence(confirmFolderRecovery)} If something new already uses that
            place, the PC refuses rather than replacing it.
          </p>
        </Dialog>
      ) : null}

      {confirmFolderPurge ? (
        <Dialog
          title={`Delete folder “${confirmFolderPurge.name}” forever?`}
          onClose={() => setConfirmFolderPurge(null)}
          actions={
            <>
              <button className="btn btn-ghost" onClick={() => setConfirmFolderPurge(null)}>
                Cancel
              </button>
              <button
                className="btn btn-danger"
                onClick={() => {
                  const item = confirmFolderPurge;
                  setConfirmFolderPurge(null);
                  void purgeFolder(item);
                }}
              >
                Delete forever
              </button>
            </>
          }
        >
          <p className="small muted">
            The recovery copy of {confirmFolderPurge.name} is removed permanently. The folder is
            already gone from its Windows folder. This cannot be undone.
          </p>
        </Dialog>
      ) : null}

      {deleting && rootId ? (
        <DeleteDialog
          entries={deleting}
          rootId={rootId}
          onClose={() => setDeleting(null)}
          onDone={(result) => {
            setDeleting(null);
            clearSelection();
            setReloadKey((value) => value + 1);
            if (result.failures.length) {
              setError(result.failures.join(' · '));
            }
            if (result.deleted > 0) {
              const restorable = result.restorable;
              notify(
                `${plural(result.deleted, 'item')} deleted${
                  restorable > 0 ? ` · ${restorable} restorable from history` : ''
                }`,
                'success',
              );
            }
          }}
        />
      ) : null}
    </div>
  );
}

/* ------------------------------------------------------------------ */
/* Dialogs and the context menu                                        */
/* ------------------------------------------------------------------ */

function CreateDialog({
  rootId,
  dir,
  onClose,
  onDone,
}: {
  rootId: string;
  dir: string;
  onClose: () => void;
  onDone: (result: { kind: 'create_file' | 'create_folder'; name: string }) => void;
}) {
  const [kind, setKind] = useState<'create_file' | 'create_folder'>('create_file');
  const [name, setName] = useState('New note.md');
  const [nameEdited, setNameEdited] = useState(false);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const inputRef = useRef<HTMLInputElement>(null);

  useEffect(() => {
    const node = inputRef.current;
    if (!node) return;
    node.focus();
    const dot = kind === 'create_file' ? name.lastIndexOf('.') : -1;
    node.setSelectionRange(0, dot > 0 ? dot : name.length);
  }, [kind]);

  const chooseKind = (next: 'create_file' | 'create_folder') => {
    setKind(next);
    if (!nameEdited) setName(next === 'create_file' ? 'New note.md' : 'New folder');
  };

  const submit = async () => {
    if (busy) return;
    const trimmed = name.trim();
    if (!trimmed) {
      setError('Enter a name.');
      return;
    }
    setBusy(true);
    setError(null);
    try {
      const result = await api.createEntry(rootId, dir, trimmed, kind);
      if (result.status === 'APPLIED') {
        onDone({ kind, name: trimmed });
      } else {
        setError(result.detail || result.error || 'The item could not be created.');
      }
    } catch (e) {
      setError(api.errorText(e));
    } finally {
      setBusy(false);
    }
  };

  return (
    <Dialog
      title="Create here"
      onClose={onClose}
      actions={
        <>
          <button className="btn btn-ghost" onClick={onClose} disabled={busy}>
            Cancel
          </button>
          <button className="btn btn-primary" onClick={() => void submit()} disabled={busy}>
            {busy ? 'Creating…' : 'Create'}
          </button>
        </>
      }
    >
      <form
        onSubmit={(event) => {
          event.preventDefault();
          void submit();
        }}
      >
        <div className="segmented" role="group" aria-label="Item type">
          <button
            type="button"
            aria-pressed={kind === 'create_file'}
            onClick={() => chooseKind('create_file')}
          >
            Text file
          </button>
          <button
            type="button"
            aria-pressed={kind === 'create_folder'}
            onClick={() => chooseKind('create_folder')}
          >
            Folder
          </button>
        </div>
        <label className="field-label" htmlFor="create-entry" style={{ marginTop: 14 }}>
          Name
        </label>
        <input
          id="create-entry"
          ref={inputRef}
          data-autofocus
          className="field field-block"
          value={name}
          onChange={(event) => {
            setName(event.target.value);
            setNameEdited(true);
          }}
          spellCheck={false}
          autoComplete="off"
        />
        <p className="small faint form-note">
          {kind === 'create_file'
            ? 'An empty text file is created here and selected. Nothing existing is overwritten.'
            : 'The folder is created here and opened. Nothing existing is overwritten.'}
          {dir ? <span className="mono"> Destination: {dir}</span> : null}
        </p>
        {error ? <p className="form-error">{error}</p> : null}
      </form>
    </Dialog>
  );
}

function RenameDialog({
  entry,
  rootId,
  onClose,
  onDone,
}: {
  entry: Entry;
  rootId: string;
  onClose: () => void;
  onDone: (change: EntryChange) => void;
}) {
  const [text, setText] = useState(entry.name);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const inputRef = useRef<HTMLInputElement>(null);

  useEffect(() => {
    const node = inputRef.current;
    if (!node) return;
    node.focus();
    // Explorer selects the stem, not the extension, so typing a new name does
    // not silently change the file type.
    const dot = entry.kind === 'file' ? entry.name.lastIndexOf('.') : -1;
    node.setSelectionRange(0, dot > 0 ? dot : entry.name.length);
  }, [entry.kind, entry.name]);

  const submit = async () => {
    if (busy) return;
    const next = text.trim();
    if (!next) {
      setError('Enter a name.');
      return;
    }
    if (next === entry.name) {
      onClose();
      return;
    }
    setBusy(true);
    setError(null);
    try {
      const change = await api.renameEntry(rootId, entry.rel_path, next);
      onDone(change);
    } catch (e) {
      setError(api.errorText(e));
    } finally {
      setBusy(false);
    }
  };

  return (
    <Dialog
      title={`Rename ${entry.kind === 'folder' ? 'folder' : 'file'}`}
      onClose={onClose}
      actions={
        <>
          <button className="btn btn-ghost" onClick={onClose} disabled={busy}>
            Cancel
          </button>
          <button className="btn btn-primary" onClick={() => void submit()} disabled={busy}>
            {busy ? 'Renaming…' : 'Rename'}
          </button>
        </>
      }
    >
      <form
        onSubmit={(event) => {
          event.preventDefault();
          void submit();
        }}
      >
        <label className="field-label" htmlFor="rename-entry">
          New name
        </label>
        <input
          id="rename-entry"
          ref={inputRef}
          data-autofocus
          className="field field-block"
          value={text}
          onChange={(event) => setText(event.target.value)}
          spellCheck={false}
          autoComplete="off"
        />
        {entry.kind === 'file' ? (
          <p className="small faint form-note">
            The extension is part of the name. Changing it changes how the file opens.
          </p>
        ) : null}
        {error ? <p className="form-error">{error}</p> : null}
      </form>
    </Dialog>
  );
}

function EntryBatchDialog({
  operation,
  sources,
  rootId,
  onClose,
  onDone,
}: {
  operation: EntryBatchOperation;
  sources: Entry[];
  rootId: string;
  onClose: () => void;
  onDone: (result: EntryBatchResult) => void;
}) {
  const [path, setPath] = useState('');
  const [folders, setFolders] = useState<Entry[] | null>(null);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);

  useEffect(() => {
    let cancelled = false;
    setFolders(null);
    api
      .listDir(rootId, path)
      .then((list) => {
        if (!cancelled) setFolders(list.filter((entry) => entry.kind === 'folder'));
      })
      .catch((e) => {
        if (!cancelled) setError(api.errorText(e));
      });
    return () => {
      cancelled = true;
    };
  }, [path, rootId]);

  const insideSource = (candidate: string) =>
    sources.some(
      (source) =>
        source.kind === 'folder' &&
        (candidate === source.rel_path || candidate.startsWith(`${source.rel_path}/`)),
    );
  const samePlace =
    operation === 'move' && sources.every((source) => path === parentOf(source.rel_path));
  const segments = path ? path.split('/') : [];
  const action = operation === 'move' ? 'Move' : 'Copy';
  const acting = operation === 'move' ? 'Moving' : 'Copying';
  const title = sources.length === 1 ? `${action} “${sources[0].name}”` : `${action} ${sources.length} items`;
  const singleCopyName =
    operation === 'copy' && sources.length === 1
      ? copyNameForDestination(
          sources[0].name,
          parentOf(sources[0].rel_path),
          path,
          sources[0].kind === 'folder',
        )
      : null;
  const copyingBesideSource =
    operation === 'copy' && sources.some((source) => path === parentOf(source.rel_path));

  const submit = async () => {
    if (busy || samePlace) return;
    setBusy(true);
    setError(null);
    const changes: EntryChange[] = [];
    const failures: EntryBatchResult['failures'] = [];
    for (const source of sources) {
      try {
        const change =
          operation === 'move'
            ? await api.moveEntry(rootId, source.rel_path, path)
            : await api.copyEntry(
                rootId,
                source.rel_path,
                path,
                copyNameForDestination(
                  source.name,
                  parentOf(source.rel_path),
                  path,
                  source.kind === 'folder',
                ),
              );
        changes.push(change);
      } catch (e) {
        failures.push({
          relPath: source.rel_path,
          name: source.name,
          error: api.errorText(e),
        });
      }
    }
    setBusy(false);
    onDone({ changes, failures });
  };

  return (
    <Dialog
      title={title}
      onClose={onClose}
      wide
      actions={
        <>
          <button className="btn btn-ghost" onClick={onClose} disabled={busy}>
            Cancel
          </button>
          <button
            className="btn btn-primary"
            onClick={() => void submit()}
            disabled={busy || samePlace}
            title={samePlace ? 'This is already its folder' : `${action} here`}
          >
            {busy ? `${acting}…` : `${action} here`}
          </button>
        </>
      }
    >
      <div className="move-crumbs">
        <button className="btn btn-sm btn-ghost" onClick={() => setPath('')} disabled={!path}>
          <Icon name="folder" size={14} />
          Shared folder
        </button>
        {segments.map((segment, index) => {
          const next = segments.slice(0, index + 1).join('/');
          return (
            <span key={next} className="row" style={{ gap: 0 }}>
              <span className="crumb-sep" aria-hidden>
                /
              </span>
              <button className="btn btn-sm btn-ghost" onClick={() => setPath(next)}>
                {segment}
              </button>
            </span>
          );
        })}
        {path ? (
          <button
            className="btn btn-sm btn-ghost"
            onClick={() =>
              setPath(path.includes('/') ? path.slice(0, path.lastIndexOf('/')) : '')
            }
          >
            Up
          </button>
        ) : null}
      </div>

      <div className="move-list" role="listbox" aria-label="Destination folders">
        {folders === null ? (
          <div className="card-pad">
            <Spinner label="Reading folders…" />
          </div>
        ) : folders.length === 0 ? (
          <p className="small faint card-pad" style={{ paddingTop: 4 }}>
            No folders inside this one. Choose this folder, or go back up.
          </p>
        ) : (
          folders.map((folder) => (
            <button
              key={folder.rel_path}
              role="option"
              aria-selected={false}
              className="move-folder"
              disabled={insideSource(folder.rel_path)}
              title={
                insideSource(folder.rel_path) ? `A folder cannot ${operation} inside itself` : folder.name
              }
              onClick={() => setPath(folder.rel_path)}
            >
              <Icon name="folder" size={16} />
              <span>{folder.name}</span>
              <Icon name="chevron" size={14} />
            </button>
          ))
        )}
      </div>

      {samePlace ? (
        <p className="small faint form-note">
          {sources.length === 1 ? 'This item is already in that folder.' : 'These items are already in that folder.'}
        </p>
      ) : null}
      {copyingBesideSource ? (
        <p className="small faint form-note">
          {singleCopyName
            ? `The copy will be named “${singleCopyName}”.`
            : 'Copies made beside their source use “copy” in the name.'}
        </p>
      ) : null}
      {error ? <p className="form-error">{error}</p> : null}
    </Dialog>
  );
}

function DeleteDialog({
  entries,
  rootId,
  onClose,
  onDone,
}: {
  entries: Entry[];
  rootId: string;
  onClose: () => void;
  onDone: (result: { deleted: number; restorable: number; failures: string[] }) => void;
}) {
  const [busy, setBusy] = useState(false);
  const folders = entries.filter((entry) => entry.kind === 'folder').length;
  const files = entries.length - folders;

  const submit = async () => {
    if (busy) return;
    setBusy(true);
    const outcomes: DeleteResult[] = [];
    const failures: string[] = [];
    for (const entry of entries) {
      try {
        outcomes.push(await api.deleteEntry(rootId, entry.rel_path));
      } catch (e) {
        failures.push(`${entry.name}: ${api.errorText(e)}`);
      }
    }
    setBusy(false);
    onDone({
      deleted: outcomes.length,
      restorable: outcomes.filter((outcome) => outcome.restorable).length,
      failures,
    });
  };

  return (
    <Dialog
      title={
        entries.length === 1 ? `Delete “${entries[0].name}”?` : `Delete ${entries.length} items?`
      }
      onClose={onClose}
      actions={
        <>
          <button className="btn btn-ghost" onClick={onClose} disabled={busy}>
            Cancel
          </button>
          <button className="btn btn-danger" onClick={() => void submit()} disabled={busy}>
            {busy ? 'Deleting…' : entries.length === 1 ? 'Delete' : 'Delete all'}
          </button>
        </>
      }
    >
      <p className="small muted">
        {files > 0
          ? 'Deleted files leave this folder. Each selected file keeps a restorable copy in version history; if that copy cannot be written, the delete is refused instead.'
          : 'This removes the selected folders.'}
        {folders > 0
          ? ' Folders are moved into recovery first, including everything inside them; if that move cannot be made safely, the delete is refused instead.'
          : ''}
      </p>
      {entries.length > 1 ? (
        <ul className="delete-list">
          {entries.slice(0, 6).map((entry) => (
            <li key={entry.rel_path}>
              <Icon name={entry.kind === 'folder' ? 'folder' : 'file'} size={13} />
              <span>{entry.name}</span>
            </li>
          ))}
          {entries.length > 6 ? <li className="small faint">and {entries.length - 6} more</li> : null}
        </ul>
      ) : null}
    </Dialog>
  );
}

function ContextMenu({
  x,
  y,
  entry,
  count,
  editable,
  onClose,
  onOpen,
  onRename,
  onMove,
  onCopyEntry,
  onReveal,
  onShowInFolder,
  onCopy,
  onDelete,
}: {
  x: number;
  y: number;
  entry: Entry;
  count: number;
  editable: boolean;
  onClose: () => void;
  onOpen: () => void;
  onRename: () => void;
  onMove: () => void;
  onCopyEntry: () => void;
  onReveal: () => void;
  onShowInFolder: (() => void) | null;
  onCopy: () => void;
  onDelete: () => void;
}) {
  const panel = useRef<HTMLDivElement>(null);
  const close = useRef(onClose);
  const previousFocus = useRef<HTMLElement | null>(null);
  close.current = onClose;

  useEffect(() => {
    // Keep the trigger, not the menu item: StrictMode replays this effect and a
    // second pass would otherwise capture the item focused by the first.
    const focused = document.activeElement;
    if (focused instanceof HTMLElement && !panel.current?.contains(focused)) {
      previousFocus.current = focused;
    }
    panel.current?.querySelector<HTMLButtonElement>('button:not([disabled])')?.focus();
    const handler = (event: KeyboardEvent) => {
      if (event.key === 'Escape') {
        event.preventDefault();
        close.current();
        return;
      }
      if (event.key !== 'ArrowDown' && event.key !== 'ArrowUp') return;
      const items = Array.from(
        panel.current?.querySelectorAll<HTMLButtonElement>('button:not([disabled])') ?? [],
      );
      if (items.length === 0) return;
      event.preventDefault();
      const index = items.indexOf(document.activeElement as HTMLButtonElement);
      const next =
        event.key === 'ArrowDown'
          ? (index + 1) % items.length
          : (index - 1 + items.length) % items.length;
      items[next].focus();
    };
    window.addEventListener('keydown', handler);
    return () => {
      window.removeEventListener('keydown', handler);
      // Return to the row when the menu goes away. If the chosen action opens
      // a dialog or document instead, that destination's own focus management
      // runs afterwards and takes over.
      if (previousFocus.current?.isConnected) previousFocus.current.focus();
    };
  }, []);

  const left = Math.min(x, Math.max(8, window.innerWidth - 240));
  const top = Math.min(y, Math.max(8, window.innerHeight - 320));

  return createPortal(
    <div className="menu-scrim" role="presentation" onMouseDown={onClose}>
      <div
        ref={panel}
        className="context-menu"
        role="menu"
        aria-label={count > 1 ? `${count} selected items` : entry.name}
        style={{ left, top }}
        onMouseDown={(event) => event.stopPropagation()}
        onContextMenu={(event) => event.preventDefault()}
      >
        <div className="menu-label">
          {count > 1 ? `${count} items selected` : entry.name}
        </div>
        <button role="menuitem" onClick={onOpen}>
          <Icon name={entry.kind === 'folder' ? 'folder' : 'file'} size={15} />
          {entry.kind === 'folder' ? 'Open folder' : 'Open'}
        </button>
        {onShowInFolder ? (
          <button role="menuitem" onClick={onShowInFolder}>
            <Icon name="folder" size={15} />
            Show in folder
          </button>
        ) : null}
        <button role="menuitem" onClick={onReveal} disabled={!entry.file_id}>
          <Icon name="search" size={15} />
          Show in File Explorer
        </button>
        <button role="menuitem" onClick={onCopy}>
          <Icon name="files" size={15} />
          Copy path
        </button>
        <div className="menu-sep" role="separator" />
        <button role="menuitem" onClick={onRename} disabled={!editable || count > 1}>
          <Icon name="pen" size={15} />
          Rename<span className="menu-key">F2</span>
        </button>
        <button role="menuitem" onClick={onMove} disabled={!editable}>
          <Icon name="move" size={15} />
          Move to…
        </button>
        <button role="menuitem" onClick={onCopyEntry} disabled={!editable}>
          <Icon name="copy" size={15} />
          Copy to…
        </button>
        <div className="menu-sep" role="separator" />
        <button role="menuitem" className="menu-danger" onClick={onDelete} disabled={!editable}>
          <Icon name="trash" size={15} />
          Delete<span className="menu-key">Del</span>
        </button>
      </div>
    </div>,
    document.body,
  );
}
