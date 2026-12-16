import {
  forwardRef,
  useCallback,
  useDeferredValue,
  useEffect,
  useImperativeHandle,
  useMemo,
  useRef,
  useState,
} from 'react';
import * as api from '../api';
import { Badge, Banner, Dialog, Empty, Icon, Spinner } from '../components';
import { formatBytes, formatTime, textStats } from '../format';
import { mergeTextareaEdit, preferredLineEnding, textareaValue } from '../lineEndings';
import { MarkdownView } from '../markdown';
import type { DocumentView, VersionInfo } from '../types';

/** Past this size the built-in textarea is the wrong instrument, and the
 *  editor says so rather than stalling on every keystroke. */
const LARGE_DOCUMENT_BYTES = 2 * 1024 * 1024;

interface Props {
  doc: DocumentView | null;
  onUpdate: (doc: DocumentView) => void;
  onDirtyChange: (dirty: boolean) => void;
  notify: (text: string, tone?: 'success' | 'warning' | 'danger') => void;
  onClose: () => void;
}

/** Lets the shell save before it navigates away from an unsaved document. */
export interface EditorHandle {
  save: () => Promise<boolean>;
}

interface ConflictNotice {
  name: string;
  reason: string;
  currentRev: number;
}

/** Prose formats get readable text; data and code stay on the mono grid. */
function isDataFormat(name: string): boolean {
  const ext = name.split('.').pop()?.toLowerCase() ?? '';
  return ext === 'json' || ext === 'js' || ext === 'ts' || ext === 'css' || ext === 'html';
}

function isMarkdownFormat(name: string): boolean {
  const ext = name.split('.').pop()?.toLowerCase() ?? '';
  return ext === 'md' || ext === 'markdown';
}

export const Editor = forwardRef<EditorHandle, Props>(function Editor(
  { doc, onUpdate, onDirtyChange, notify, onClose },
  ref,
) {
  const [baseline, setBaseline] = useState(doc?.content ?? '');
  const [text, setText] = useState(doc?.content ?? '');
  const [rev, setRev] = useState(doc?.rev ?? 0);
  const [saving, setSaving] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [conflict, setConflict] = useState<ConflictNotice | null>(null);
  const [savedAt, setSavedAt] = useState<number | null>(null);
  const [versions, setVersions] = useState<VersionInfo[] | null>(null);
  const [busyVersion, setBusyVersion] = useState<string | null>(null);
  const [preview, setPreview] = useState<{
    version: VersionInfo;
    text: string;
    matches: boolean;
  } | null>(null);
  const [previewBusy, setPreviewBusy] = useState(false);
  const [markdownPreview, setMarkdownPreview] = useState(false);
  const [confirmClose, setConfirmClose] = useState(false);
  const [confirmConflict, setConfirmConflict] = useState<'reload' | 'mine' | null>(null);
  const [closing, setClosing] = useState(false);

  const docId = doc?.file_id ?? null;

  useEffect(() => {
    if (!doc) return;
    setBaseline(doc.content);
    setText(doc.content);
    setRev(doc.rev);
    setConflict(null);
    setError(null);
    setSavedAt(null);
    setVersions(null);
    setMarkdownPreview(false);
    setConfirmClose(false);
    setConfirmConflict(null);
  }, [docId]); // eslint-disable-line react-hooks/exhaustive-deps

  /* Looking before restoring. The old button restored blind, which made version
     history a bet rather than a repair. */
  const openPreview = useCallback(
    async (version: VersionInfo) => {
      setPreviewBusy(true);
      try {
        const result = await api.readVersion(version.version_id);
        // A host that answers with nothing is a broken reply, not an empty
        // document: say so instead of throwing inside the click handler.
        if (!result || typeof result.text !== 'string') {
          throw new Error('The PC did not return this version. Nothing was changed.');
        }
        setPreview({ version, text: result.text, matches: result.matches_recorded !== false });
      } catch (e) {
        notify(api.errorText(e), 'danger');
      } finally {
        setPreviewBusy(false);
      }
    },
    [notify],
  );

  const reveal = useCallback(async (fileId: string) => {
    try {
      await api.revealDocument(fileId);
    } catch (e) {
      notify(api.errorText(e), 'danger');
    }
  }, [notify]);

  const readOnly = doc ? doc.editable === false : false;
  const dirty = Boolean(doc) && !readOnly && text !== baseline;
  /* A textarea is the wrong instrument for a multi-megabyte file: every
     keystroke would walk the whole document. Past this size the editor says so
     instead of pretending, and points at the two things that still work. */
  const tooLarge = doc !== null && doc.size > LARGE_DOCUMENT_BYTES;

  useEffect(() => {
    onDirtyChange(dirty);
  }, [dirty, onDirtyChange]);

  // The text area is controlled by `text`, so keystrokes stay urgent. Counting
  // waits for React to have spare time; a 200k-character document no longer
  // makes every key press walk the whole document before it can paint.
  const counted = useDeferredValue(text);
  const { words, lines } = useMemo(() => textStats(counted), [counted]);
  // HTML textareas canonicalise CRLF to LF. The model keeps the document's
  // bytes; only this derived value is allowed to be LF-only.
  const editorValue = useMemo(() => textareaValue(text), [text]);

  const save = useCallback(
    async (baseRevOverride?: number): Promise<boolean> => {
      if (!doc || saving || readOnly) return false;
      setSaving(true);
      setError(null);
      try {
        const result = await api.saveDocument(doc.file_id, text, baseRevOverride ?? rev);
        if (result.status === 'APPLIED') {
          setRev(result.new_rev);
          setBaseline(text);
          setSavedAt(Date.now());
          setConflict(null);
          onUpdate({ ...doc, content: text, rev: result.new_rev, size: result.size, content_hash: result.content_hash });
          notify(`Saved on PC · revision ${result.new_rev}`, 'success');
          return true;
        }
        if (result.status === 'CONFLICT') {
          setConflict({
            name: result.conflict_name,
            reason: result.reason,
            currentRev: result.current_rev,
          });
          notify('Conflict — your version was kept as a separate file.', 'warning');
        } else if (result.status === 'REJECTED') {
          setError(result.detail || result.error);
        } else {
          setError('The save is still in progress. Try again in a moment.');
        }
        return false;
      } catch (e) {
        setError(api.errorText(e));
        return false;
      } finally {
        setSaving(false);
      }
    },
    [doc, notify, onUpdate, rev, saving, text],
  );

  const saveRef = useRef(save);
  saveRef.current = save;
  useImperativeHandle(ref, () => ({ save: () => save() }), [save]);

  const saveAndClose = useCallback(async () => {
    if (closing) return;
    setClosing(true);
    const ok = await save();
    setClosing(false);
    if (ok) onClose();
  }, [closing, onClose, save]);

  useEffect(() => {
    const handler = (event: KeyboardEvent) => {
      if ((event.metaKey || event.ctrlKey) && event.key.toLowerCase() === 's') {
        event.preventDefault();
        void saveRef.current();
      }
    };
    window.addEventListener('keydown', handler);
    return () => window.removeEventListener('keydown', handler);
  }, []);

  const requestClose = () => {
    if (dirty) {
      setConfirmClose(true);
      return;
    }
    onClose();
  };

  const reload = async () => {
    if (!doc) return;
    try {
      const fresh = await api.readDocument(doc.file_id);
      setBaseline(fresh.content);
      setText(fresh.content);
      setRev(fresh.rev);
      setConflict(null);
      setSavedAt(null);
      onUpdate(fresh);
      notify(`Reloaded revision ${fresh.rev}`, 'success');
    } catch (e) {
      setError(api.errorText(e));
    }
  };

  const keepMine = async () => {
    if (!doc) return;
    try {
      const latest = await api.readDocument(doc.file_id);
      await save(latest.rev);
    } catch (e) {
      setError(api.errorText(e));
    }
  };

  const loadVersions = async () => {
    if (!doc) return;
    try {
      setVersions(await api.listVersions(doc.file_id));
    } catch (e) {
      setError(api.errorText(e));
    }
  };

  const restore = async (versionId: string, versionRev: number) => {
    if (!doc) return;
    setBusyVersion(versionId);
    try {
      const result = await api.restoreVersion(versionId);
      if (result.outcome.status === 'APPLIED') {
        await reload();
        notify(`Restored revision ${versionRev}`, 'success');
      } else if (result.outcome.status === 'CONFLICT') {
        notify('The file changed while restoring. Both versions were kept.', 'warning');
      } else {
        notify('Restore failed — the file was left untouched.', 'danger');
      }
    } catch (e) {
      setError(api.errorText(e));
    } finally {
      setBusyVersion(null);
    }
  };

  if (!doc) return null;

  const data = isDataFormat(doc.name);
  const markdown = isMarkdownFormat(doc.name);
  const ext = doc.name.split('.').pop()?.toUpperCase() ?? 'TEXT';
  // One sentence for the save state, rendered once: in the footer, where it
  // reports rather than competes with the document's name.
  const saveLabel = saving
    ? 'Saving…'
    : conflict
      ? 'Not saved — conflict'
      : readOnly
        ? 'View only'
        : dirty
          ? 'Unsaved changes'
          : savedAt
            ? `Saved on PC ${formatTime(savedAt)}`
            : 'No unsaved changes';
  const saveTone = conflict || error ? 'danger' : readOnly ? '' : dirty ? 'dirty' : savedAt ? 'saved' : '';

  return (
    <div className="page doc-page">
      <div className="doc-crumbs">
        <button className="btn btn-ghost btn-sm" onClick={requestClose}>
          <Icon name="arrow-left" size={15} />
          Files
        </button>
        <span className="crumb-sep" aria-hidden>
          /
        </span>
        <span className="small faint mono doc-path">{doc.rel_path}</span>
      </div>

      <div className="page-head doc-head-row">
        <div style={{ minWidth: 0 }}>
          <h1 className="doc-title">{doc.name}</h1>
          <p className="subtitle">
            Revision {rev} · {formatBytes(doc.size)} · {doc.content_hash.slice(0, 12)}
          </p>
        </div>
        <div className="row" style={{ flexWrap: 'wrap' }}>
          {markdown && !tooLarge ? (
            <div className="segmented editor-mode" role="group" aria-label="Editor mode">
              <button
                type="button"
                aria-pressed={!markdownPreview}
                onClick={() => setMarkdownPreview(false)}
              >
                Write
              </button>
              <button
                type="button"
                aria-pressed={markdownPreview}
                onClick={() => setMarkdownPreview(true)}
              >
                Preview
              </button>
            </div>
          ) : null}
          <button className="btn" onClick={() => void loadVersions()} disabled={saving}>
            History
          </button>
          <button
            className="btn btn-primary"
            onClick={() => void save()}
            disabled={saving || readOnly || tooLarge || (!dirty && !conflict)}
          >
            {saving ? 'Saving…' : 'Save'}
          </button>
        </div>
      </div>

      <div className="stack">
        {confirmClose ? (
          <Banner
            tone="warning"
            actions={
              <>
                <button className="btn btn-sm" onClick={() => setConfirmClose(false)} disabled={closing}>
                  Keep editing
                </button>
                <button
                  className="btn btn-sm btn-primary"
                  onClick={() => void saveAndClose()}
                  disabled={closing || saving || Boolean(conflict)}
                >
                  {closing || saving ? 'Saving…' : 'Save and close'}
                </button>
                <button
                  className="btn btn-sm btn-danger"
                  onClick={() => {
                    setConfirmClose(false);
                    onDirtyChange(false);
                    onClose();
                  }}
                  disabled={closing}
                >
                  Discard and close
                </button>
              </>
            }
          >
            <p>
              <strong>These edits are not on this PC yet.</strong> Save before closing, or close
              and lose the changes since revision {rev}.
            </p>
          </Banner>
        ) : null}

        {error ? (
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
        ) : null}

        {conflict ? (
          <Banner
            tone="warning"
            actions={
              <>
                <button className="btn btn-sm" onClick={() => setConfirmConflict('reload')}>
                  Use PC version
                </button>
                <button className="btn btn-sm" onClick={() => setConfirmConflict('mine')}>
                  Use my version
                </button>
              </>
            }
          >
            <p>
              <strong>This file changed elsewhere.</strong>{' '}
              {conflict.reason === 'DELETED_ON_HOST'
                ? 'It was deleted on this PC.'
                : `This PC is now at revision ${conflict.currentRev}.`}{' '}
              Your version was written to <span className="mono">{conflict.name}</span> — nothing
              was overwritten. Pick the version you want to keep working on.
            </p>
          </Banner>
        ) : null}

        {readOnly ? (
          <Banner tone="warning">
            <p>
              <strong>View only.</strong> This resource is shared with devices as View only, so
              DocWorkspace will not write edits here. Change its access to “View and edit” in Access
              to unlock the editor.
            </p>
          </Banner>
        ) : null}

        <div className="card editor-wrap">
          {tooLarge ? (
            <div className="card-pad">
              <Banner tone="warning">
                <strong>Too large to edit here.</strong>
                <p className="small">
                  This document is {formatBytes(doc.size)}. Opening it in the built-in editor would
                  make every keystroke slow, so DocWorkspace will not pretend otherwise. Open it in
                  the app that made it, and the change will be picked up on the next scan.
                </p>
                <div className="row" style={{ marginTop: 8 }}>
                  <button className="btn btn-sm" onClick={() => void reveal(doc.file_id)}>
                    Show in folder
                  </button>
                  <button className="btn btn-sm" onClick={() => void loadVersions()}>
                    Version history
                  </button>
                </div>
              </Banner>
            </div>
          ) : (
            <div className={`editor-body ${data ? 'is-data' : 'is-prose'}`}>
              {markdown && markdownPreview ? (
                <MarkdownView source={text} />
              ) : (
                <textarea
                  className={`editor ${data ? 'editor-mono' : 'editor-prose'}`}
                  value={editorValue}
                  onChange={(event) => {
                    const next = event.target.value;
                    setText((current) =>
                      mergeTextareaEdit(current, next, preferredLineEnding(current)),
                    );
                  }}
                  readOnly={readOnly}
                  spellCheck={!data}
                  placeholder="Start typing…"
                  aria-label={`Contents of ${doc.name}`}
                />
              )}
            </div>
          )}

          {/* Chrome belongs under the page, not over it: format, measure and
              save state report here so the document is the only thing above. */}
          <div className="editor-foot">
            <Badge tone="accent">{ext}</Badge>
            <span className="small faint">
              {lines} {lines === 1 ? 'line' : 'lines'} · {words} {words === 1 ? 'word' : 'words'} ·{' '}
              UTF-8
            </span>
            <div className="spacer" />
            <span className={`save-state ${saveTone}`}>
              <span className="dot" aria-hidden />
              {saveLabel}
            </span>
            <span
              className="small faint editor-note"
              title="Writes are atomic: the file is replaced in one step and never left half-written."
            >
              Ctrl+S saves
            </span>
          </div>
        </div>

        {versions ? (
          <div className="card">
            <div className="card-pad" style={{ paddingBottom: 0 }}>
              <div className="row" style={{ justifyContent: 'space-between' }}>
                <h2 style={{ marginBottom: 0 }}>Version history</h2>
                <button className="btn btn-sm btn-ghost" onClick={() => setVersions(null)}>
                  Close
                </button>
              </div>
            </div>
            {versions.length === 0 ? (
              <Empty title="No earlier versions yet">A backup is kept on every save.</Empty>
            ) : (
              <div className="list" style={{ marginTop: 8 }}>
                {versions.map((version) => (
                  <div key={version.version_id} className="list-item">
                    <span className="icon-box">v{version.rev}</span>
                    <span className="item-main">
                      <span className="item-title">Revision {version.rev}</span>
                      <span className="item-sub">
                        {formatBytes(version.size)} · {formatTime(version.created_at)}
                        {version.device_name ? ` · ${version.device_name}` : ''}
                      </span>
                    </span>
                    <button
                      className="btn btn-sm"
                      onClick={() => void openPreview(version)}
                      disabled={previewBusy}
                    >
                      Preview
                    </button>
                    <button
                      className="btn btn-sm"
                      onClick={() => void restore(version.version_id, version.rev)}
                      disabled={busyVersion === version.version_id}
                    >
                      {busyVersion === version.version_id ? 'Restoring…' : 'Restore'}
                    </button>
                  </div>
                ))}
              </div>
            )}
          </div>
        ) : null}

        {preview ? (
          <Dialog
            title={`Revision ${preview.version.rev} · ${formatTime(preview.version.created_at)}`}
            onClose={() => setPreview(null)}
            actions={
              <>
                <button className="btn" onClick={() => setPreview(null)}>
                  Close
                </button>
                <button
                  className="btn btn-primary"
                  disabled={!preview.matches || busyVersion !== null}
                  onClick={() => {
                    const version = preview.version;
                    setPreview(null);
                    void restore(version.version_id, version.rev);
                  }}
                >
                  Restore this revision
                </button>
              </>
            }
          >
            {!preview.matches ? (
              <Banner tone="danger">
                <strong>This backup is damaged.</strong>
                <p className="small">
                  Its bytes no longer match what was recorded when it was kept, so restoring it is
                  disabled. The document is unchanged. An older or newer revision may still be
                  intact.
                </p>
              </Banner>
            ) : (
              <p className="small muted">
                Saved from {preview.version.device_name}. Restoring replaces{' '}
                <span className="mono">{doc.rel_path}</span>; the current version is kept in history
                first, so the restore is reversible.
              </p>
            )}
            <pre className="version-preview">{preview.text}</pre>
          </Dialog>
        ) : null}

        {confirmConflict && conflict ? (
          <Dialog
            title={confirmConflict === 'reload' ? 'Load the PC version?' : 'Overwrite the PC copy?'}
            onClose={() => setConfirmConflict(null)}
            actions={
              <>
                <button className="btn" onClick={() => setConfirmConflict(null)}>
                  Cancel
                </button>
                <button
                  className={confirmConflict === 'mine' ? 'btn btn-danger' : 'btn btn-primary'}
                  onClick={() => {
                    const action = confirmConflict;
                    setConfirmConflict(null);
                    if (action === 'reload') void reload();
                    else void keepMine();
                  }}
                >
                  {confirmConflict === 'reload' ? 'Load PC version' : 'Overwrite with mine'}
                </button>
              </>
            }
          >
            <p>
              {confirmConflict === 'reload'
                ? `The editor will show the PC's current revision. Your attempted version is already kept as ${conflict.name}.`
                : `Your editor text will replace the PC's current revision. The PC keeps a backup in version history first.`}
            </p>
          </Dialog>
        ) : null}

        {saving ? <Spinner label="Writing to disk…" /> : null}
      </div>
    </div>
  );
});

Editor.displayName = 'Editor';
