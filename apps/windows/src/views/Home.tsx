import { useCallback, useEffect, useState } from 'react';
import * as api from '../api';
import { Empty, Icon, ProgressBar, rememberRowCount, SkeletonRows } from '../components';
import { typeVisualFor } from '../typeVisual';
import { useImageThumbnailState } from '../thumbnails';
import type { Entry } from '../types';
import { plural } from '../format';
import { setupComplete, setupSteps } from '../navigation';
import type { EditorRecovery, HostInfo, RecentFile, Tab, WorkspaceStats } from '../types';

interface Props {
  host: HostInfo | null;
  stats: WorkspaceStats | null;
  deviceCount: number | null;
  onNavigate: (tab: Tab) => void;
  onOpenFile: (fileId: string) => void;
}

/** One line of attention: what is wrong, and the single thing to do about it. */
interface Attention {
  key: string;
  tone: 'warning' | 'neutral';
  title: string;
  detail: string;
  action: string;
  tab: Tab;
  fileId?: string;
}

/**
 * The desktop answer to "is the workspace healthy, and what do I do next?".
 *
 * The machine is the workspace, so the machine's name is the page title and a
 * single status line answers "is it ready". Everything that needs a decision is
 * collected into one list that is absent when there is nothing to decide, and
 * documents are rows with a real hierarchy rather than cards of equal weight.
 */
/** A recent document as a face, not a row — memory is visual. Images paint
 * their real derived preview through the same verified pipeline as Files;
 * everything else wears its family tile. The folder line stays because here it
 * is context, not repetition: recents gather from every share. */
const TEXT_FACE_EXTS = new Set([
  'txt', 'md', 'markdown', 'mdx', 'json', 'jsonc', 'xml', 'html', 'htm', 'csv', 'tsv', 'log',
  'yaml', 'yml', 'toml', 'ini', 'css', 'js', 'ts', 'jsx', 'tsx', 'py', 'java', 'kt', 'rs',
  'c', 'h', 'cpp', 'go', 'sh', 'sql', 'tex', 'rst', 'docx', 'xlsx', 'pptx', 'pdf', 'rtf',
]);

/** A face reads like the document, not its source: markup noise is stripped. */
function faceSnippet(raw: string): string {
  return raw
    .trim()
    .replace(/^\s{0,3}#{1,6}\s+/gm, '')
    .replace(/^\s*[-*+]\s+/gm, '\u00b7 ')
    .replace(/\n{2,}/g, '\n')
    .slice(0, 600);
}

function RecentCard({ file, onOpen }: { file: RecentFile; onOpen: () => void }) {
  const ext = file.name.includes('.') ? file.name.split('.')!.pop()!.toLowerCase() : '';
  const isImageExt = ['png', 'jpg', 'jpeg', 'gif', 'webp', 'bmp', 'tiff', 'heic'].includes(ext);
  const probe = {
    file_id: file.file_id,
    rev: file.rev,
    capability: isImageExt ? 'image' : 'binary',
    missing: false,
  } as Entry;
  const thumbnail = useImageThumbnailState(probe, true, 192).thumbnail;
  const visual = typeVisualFor(file.name, '', false);
  // A document's face is its content, not a glyph that could be any file —
  // the same truth the phone's tiles carry. The PC already extracts the text
  // while indexing; showing the first lines is what makes a wall of cards a
  // wall of documents.
  const [snippet, setSnippet] = useState<string | null>(null);
  useEffect(() => {
    if (thumbnail || !TEXT_FACE_EXTS.has(ext)) return undefined;
    let live = true;
    api
      .fileTextPreview(file.file_id)
      .then((result) => {
        if (live && result.text) setSnippet(faceSnippet(result.text));
      })
      .catch(() => {});
    return () => {
      live = false;
    };
  }, [file.file_id, file.rev, ext, thumbnail]);
  const folder = file.rel_path.includes('/')
    ? `${file.root_name} / ${file.rel_path.slice(0, file.rel_path.lastIndexOf('/'))}`
    : file.root_name;
  return (
    <button className="recent-card" onClick={onOpen} title={`Open ${file.name}`}>
      <span className={`recent-card-face tile-${visual.family} ${thumbnail ? 'has-thumb' : ''}`} aria-hidden>
        {thumbnail ? (
          <img src={thumbnail.url} alt="" aria-hidden />
        ) : snippet ? (
          <span className="card-face-snippet">{snippet}</span>
        ) : (
          <Icon name={visual.icon} size={30} strokeWidth={1.5} />
        )}
      </span>
      <span className="recent-card-name">{file.name}</span>
      <span className="recent-card-sub">{folder}</span>
    </button>
  );
}

export function Home({ host, stats, deviceCount, onNavigate, onOpenFile }: Props) {
  const [recent, setRecent] = useState<RecentFile[] | null>(null);
  const [recentError, setRecentError] = useState<string | null>(null);
  const [editorRecoveries, setEditorRecoveries] = useState<EditorRecovery[]>([]);
  const [editorRecoveryError, setEditorRecoveryError] = useState<string | null>(null);

  const loadRecent = useCallback(async () => {
    try {
      const files = await api.recentFiles(8);
      rememberRowCount('recent', files.length);
      setRecent(files);
      setRecentError(null);
    } catch (e) {
      setRecentError(api.errorText(e));
    }
  }, []);

  useEffect(() => {
    void loadRecent();
  }, [loadRecent, stats?.files, stats?.roots]);

  useEffect(() => {
    let cancelled = false;
    api
      .listEditorRecoveries()
      .then((rows) => {
        if (cancelled) return;
        setEditorRecoveries(rows);
        setEditorRecoveryError(null);
      })
      .catch((error) => {
        if (cancelled) return;
        setEditorRecoveries([]);
        setEditorRecoveryError(api.errorText(error));
      });
    return () => {
      cancelled = true;
    };
  }, []);

  const serving = Boolean(host && host.port > 0);
  const hostName = host?.host_name || 'This PC';
  const roots = stats?.roots ?? 0;
  const files = stats?.files ?? 0;
  const conflicts = stats?.conflicts ?? 0;
  const pending = stats?.pending_ops ?? 0;
  const steps = setupSteps({ roots, devices: deviceCount, files });
  const complete = setupComplete(steps);
  const done = steps.filter((step) => step.done).length;

  const attention: Attention[] = [];
  for (const recovery of editorRecoveries) {
    if (recovery.status === 'ready') {
      attention.push({
        key: `editor-recovery-${recovery.file_id}`,
        tone: 'warning',
        title: `${recovery.name} has recovered unsaved edits`,
        detail: 'They have not been written yet. Open the document to keep or discard them.',
        action: 'Open',
        tab: 'browse',
        fileId: recovery.file_id,
      });
    } else if (recovery.status === 'missing') {
      attention.push({
        key: `editor-recovery-${recovery.file_id}`,
        tone: 'warning',
        title: `${recovery.name} has recovered edits, but the original is unavailable`,
        detail: 'Restore the document from Files first. The unsaved recovery is still preserved.',
        action: 'Open files',
        tab: 'browse',
      });
    } else {
      attention.push({
        key: `editor-recovery-damaged-${recovery.file_id}`,
        tone: 'warning',
        title: 'A crash recovery journal is damaged',
        detail: 'The PC preserved the evidence instead of overwriting it. Export diagnostics if you need help.',
        action: 'Diagnostics',
        tab: 'settings',
      });
    }
  }
  if (editorRecoveryError) {
    attention.push({
      key: 'editor-recovery-error',
      tone: 'warning',
      title: 'Crash recovery could not be checked',
      detail: editorRecoveryError,
      action: 'Open files',
      tab: 'browse',
    });
  }
  if (conflicts > 0) {
    attention.push({
      key: 'conflicts',
      tone: 'warning',
      title: `${plural(conflicts, 'document')} with two versions`,
      detail: 'Both versions are safe. Pick the one you want to keep.',
      action: 'Review',
      tab: 'activity',
    });
  }
  if (pending > 0) {
    attention.push({
      key: 'pending',
      tone: 'neutral',
      title: `${plural(pending, 'change')} waiting for this PC`,
      detail: 'Nothing is lost. Activity shows each one until it is confirmed.',
      action: 'View activity',
      tab: 'activity',
    });
  }

  return (
    <div className="page page-home">
      <header className="page-head home-head">
        <div>
          <p className="wl-eyebrow">Workspace</p>
          <h1 className="home-title">{hostName}</h1>
          {serving ? null : (
            <p className="subtitle">
              Opening the secure local server. Pairing and file access start as soon as it listens.
            </p>
          )}
        </div>
        <div className="row">
          <button className="btn" onClick={() => onNavigate('devices')}>
            Pair a phone
          </button>
          <button className="btn btn-primary" onClick={() => onNavigate('browse')}>
            Open files
          </button>
        </div>
      </header>

      <div className="home-columns">
      <div className="home-lead">
      <div className="status-strip" data-state={serving ? 'ready' : 'starting'}>
        <span className="status-dot" aria-hidden />
        <strong className="status-word">{serving ? 'Ready' : 'Starting'}</strong>
        <span className="status-facts">
          <span>
            <b>{stats ? roots : '—'}</b> {roots === 1 ? 'folder' : 'folders'}
          </span>
          <span>
            <b>{stats ? files : '—'}</b> {files === 1 ? 'document' : 'documents'}
          </span>
          <span>
            <b>{deviceCount ?? '—'}</b> {deviceCount === 1 ? 'phone' : 'phones'}
          </span>
        </span>
      </div>

      {attention.length > 0 ? (
        <section className="attention" aria-labelledby="needs-you">
          <div className="section-head">
            <div>
              <h2 id="needs-you">Needs you</h2>
              <p className="small faint">
                {attention.length === 1 ? 'One decision' : `${attention.length} decisions`}
              </p>
            </div>
          </div>
          <ul>
            {attention.map((item) => (
              <li key={item.key} className="attention-row" data-tone={item.tone}>
                <div className="attention-copy">
                  <strong>{item.title}</strong>
                  <p className="small">{item.detail}</p>
                </div>
                <button
                  className="btn btn-sm"
                  onClick={() => (item.fileId ? onOpenFile(item.fileId) : onNavigate(item.tab))}
                >
                  {item.action}
                </button>
              </li>
            ))}
          </ul>
        </section>
      ) : null}

      {!complete ? (
        <section className="section setup-block">
          <div className="section-head">
            <div>
              <h2>Finish setting up</h2>
              <p className="small faint">
                {done} of {steps.length} done — you can leave and come back at any point.
              </p>
            </div>
            <div className="setup-progress">
              <ProgressBar
                value={(done / steps.length) * 100}
                label={`${done} of ${steps.length} setup steps complete`}
              />
            </div>
          </div>
          <ol className="setup-list">
            {steps.map((step) => (
              <li key={step.id} className={step.done ? 'setup-step is-done' : 'setup-step'}>
                <span className="setup-mark" aria-hidden>
                  {step.done ? <Icon name="check" size={14} /> : null}
                </span>
                <div className="grow">
                  <div className="setup-title">{step.title}</div>
                  <p className="small faint">{step.detail}</p>
                </div>
                {step.action && step.actionLabel ? (
                  <button className="btn btn-sm" onClick={() => onNavigate(step.action!)}>
                    {step.actionLabel}
                  </button>
                ) : null}
              </li>
            ))}
          </ol>
        </section>
      ) : null}

      </div>
      <div className="home-side">
      <section className="wl-section">
        <div className="section-head">
          <div>
            <h2>Recently changed</h2>
            <p className="small faint">Newest first.</p>
          </div>
          <button className="btn btn-ghost btn-sm" onClick={() => onNavigate('browse')}>
            All files
            <Icon name="chevron" size={14} />
          </button>
        </div>

        {recentError ? (
          <div className="inline-error" role="alert">
            <Icon name="alert" size={16} />
            <p>{recentError}</p>
            <button className="btn btn-sm" onClick={() => void loadRecent()}>
              Try again
            </button>
          </div>
        ) : recent === null ? (
          <SkeletonRows rows={5} countKey="recent" />
        ) : recent.length === 0 ? (
          <Empty
            icon="files"
            title={roots === 0 ? 'No folder shared yet' : 'No documents indexed yet'}
            action={
              <button className="btn" onClick={() => onNavigate('browse')}>
                {roots === 0 ? 'Choose a folder' : 'Scan folders'}
              </button>
            }
          >
            {roots === 0
              ? 'Share a folder and its documents appear here, ready to open on this PC or your phone.'
              : 'The folder is shared but no supported documents are inside it yet.'}
          </Empty>
        ) : (
          <div className="recent-strip">
            {recent.map((file) => (
              <RecentCard key={file.file_id} file={file} onOpen={() => onOpenFile(file.file_id)} />
            ))}
          </div>
        )}
      </section>
      </div>
      </div>

    </div>
  );
}
