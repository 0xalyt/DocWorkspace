import {
  forwardRef,
  useCallback,
  useDeferredValue,
  useEffect,
  useImperativeHandle,
  useLayoutEffect,
  useMemo,
  useRef,
  useState,
} from 'react';
import * as api from '../api';
import { Badge, Banner, Dialog, Empty, Icon, Spinner } from '../components';
import { formatBytes, formatTime, textStats } from '../format';
import {
  findMatches,
  formatJson,
  jsonIssueLabel,
  replaceAllMatches,
  replaceRange,
  validateJson,
} from '../editorTools';
import { mergeTextareaEdit, preferredLineEnding, textareaValue } from '../lineEndings';
import { MarkdownView } from '../markdown';
import type { DocumentView, EditorJournal, VersionInfo } from '../types';

/** Past this size the built-in textarea is the wrong instrument, and the
 *  editor says so rather than stalling on every keystroke. */
const LARGE_DOCUMENT_BYTES = 2 * 1024 * 1024;
/* Painting every match in a very repetitive document would create thousands
   of DOM nodes. Past this point the active match remains truthful and the
   count still reports every match. */
const MAX_PAINTED_MATCHES = 200;
/* Matches the phone's quiet autosave rhythm: long enough to batch a sentence,
   short enough that closing or a crash does not depend on a manual Ctrl+S. */
const AUTOSAVE_IDLE_MS = 1800;

interface Props {
  doc: DocumentView | null;
  onUpdate: (doc: DocumentView) => void;
  onDirtyChange: (dirty: boolean, needsDecision: boolean) => void;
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
  const [autosaveBlockedText, setAutosaveBlockedText] = useState<string | null>(null);
  const [recoveredJournal, setRecoveredJournal] = useState<EditorJournal | null>(null);
  const [journalWarning, setJournalWarning] = useState<string | null>(null);
  const [journalReady, setJournalReady] = useState(false);
  const [journalBlocked, setJournalBlocked] = useState(false);
  const [findOpen, setFindOpen] = useState(false);
  const [findQuery, setFindQuery] = useState('');
  const [replacement, setReplacement] = useState('');
  const [matchCase, setMatchCase] = useState(false);
  const [findIndex, setFindIndex] = useState(0);
  const [replaceNote, setReplaceNote] = useState<string | null>(null);
  const [jsonNote, setJsonNote] = useState<string | null>(null);
  const textareaRef = useRef<HTMLTextAreaElement | null>(null);
  const highlightRef = useRef<HTMLPreElement | null>(null);
  const findInputRef = useRef<HTMLInputElement | null>(null);
  const textRef = useRef(text);
  textRef.current = text;
  const journalGeneration = useRef(Date.now());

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
    setAutosaveBlockedText(null);
    setRecoveredJournal(null);
    setJournalWarning(null);
    setJournalReady(false);
    setJournalBlocked(false);
    setFindOpen(false);
    setFindQuery('');
    setReplacement('');
    setMatchCase(false);
    setFindIndex(0);
    setReplaceNote(null);
    setJsonNote(null);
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

  const writeJournal = useCallback(
    (content: string, baseRev: number): Promise<boolean> => {
      if (!docId || readOnly || tooLarge) return Promise.resolve(false);
      journalGeneration.current += 1;
      const generation = journalGeneration.current;
      return api
        .writeEditorJournal(docId, baseRev, content, generation)
        .then((written) => {
          if (written) setJournalWarning(null);
          return written;
        })
        .catch((journalError) => {
          setJournalWarning(api.errorText(journalError));
          return false;
        });
    },
    [docId, readOnly, tooLarge],
  );

  const clearJournal = useCallback((): Promise<boolean> => {
    if (!docId) return Promise.resolve(false);
    journalGeneration.current += 1;
    const generation = journalGeneration.current;
    return api
      .clearEditorJournal(docId, generation)
      .then((cleared) => {
        if (cleared) setJournalWarning(null);
        return cleared;
      })
      .catch((journalError) => {
        setJournalWarning(api.errorText(journalError));
        return false;
      });
  }, [docId]);

  /* The editor's own crash recovery is host-backed rather than a browser-only
     hope. Recovery is checked before writing begins so a damaged or newer
     journal cannot be trampled by the fresh document load itself. */
  useEffect(() => {
    if (!doc) return;
    let cancelled = false;
    setJournalReady(false);
    setJournalBlocked(false);
    setJournalWarning(null);
    setRecoveredJournal(null);
    api
      .readEditorJournal(doc.file_id)
      .then((state) => {
        if (cancelled) return;
        journalGeneration.current = Math.max(journalGeneration.current, state.generation);
        const journal = state.journal;
        if (!journal) {
          // Nothing to recover.
        } else if (journal.content === doc.content) {
          // The write reached the PC before the crash; the journal is only a
          // stale witness and can retire quietly.
          void clearJournal();
        } else {
          setBaseline(doc.content);
          setText(journal.content);
          setRev(journal.base_rev);
          setRecoveredJournal(journal);
          setSavedAt(null);
          notify('Recovered unsaved edits from before the app closed.', 'warning');
        }
        setJournalReady(true);
      })
      .catch((journalError) => {
        if (cancelled) return;
        setJournalBlocked(true);
        setJournalWarning(api.errorText(journalError));
        setJournalReady(true);
      });
    return () => {
      cancelled = true;
    };
  }, [docId]); // eslint-disable-line react-hooks/exhaustive-deps

  /* Every visible dirty state gets a durable host-side witness. Small documents
     journal immediately; very large ones coalesce briefly so typing cannot turn
     into continuous multi-megabyte disk writes. Generations protect ordering. */
  useEffect(() => {
    if (!docId || !journalReady || journalBlocked || readOnly || tooLarge || !dirty) return undefined;
    const snapshot = text;
    const baseRev = rev;
    const delayMs = snapshot.length > 128_000 ? 250 : 0;
    const timer = window.setTimeout(() => {
      void writeJournal(snapshot, baseRev);
    }, delayMs);
    return () => window.clearTimeout(timer);
  }, [dirty, docId, journalBlocked, journalReady, readOnly, rev, text, tooLarge, writeJournal]);

  useEffect(() => {
    // Ordinary dirty text is already moving toward the PC through autosave;
    // hiding the window must not interrupt the person for it. Conflicts,
    // explicit recovery and rejected saves are different: they need a decision.
    const needsDecision = dirty && Boolean(conflict || recoveredJournal || autosaveBlockedText === text);
    onDirtyChange(dirty, needsDecision);
  }, [autosaveBlockedText, conflict, dirty, onDirtyChange, recoveredJournal, text]);

  // The text area is controlled by `text`, so keystrokes stay urgent. Counting
  // waits for React to have spare time; a 200k-character document no longer
  // makes every key press walk the whole document before it can paint.
  const counted = useDeferredValue(text);
  const { words, lines } = useMemo(() => textStats(counted), [counted]);
  // HTML textareas canonicalise CRLF to LF. The model keeps the document's
  // bytes; only this derived value is allowed to be LF-only.
  const editorValue = useMemo(() => textareaValue(text), [text]);
  const json = doc?.name.toLowerCase().endsWith('.json') ?? false;
  const matches = useMemo(
    () => (findOpen ? findMatches(editorValue, findQuery, matchCase) : []),
    [editorValue, findOpen, findQuery, matchCase],
  );
  const activeMatchIndex = matches.length === 0 ? 0 : Math.min(findIndex, matches.length - 1);
  const highlightSegments = useMemo(() => {
    if (!findOpen || matches.length === 0) return [];
    const parts: Array<{ key: string; text: string; match: boolean; active: boolean }> = [];
    const activeMatch = matches[activeMatchIndex];
    const painted = matches.length <= MAX_PAINTED_MATCHES ? matches : activeMatch ? [activeMatch] : [];
    let cursor = 0;
    painted.forEach((match, index) => {
      if (match.start > cursor) {
        parts.push({ key: `plain-${index}`, text: editorValue.slice(cursor, match.start), match: false, active: false });
      }
      parts.push({
        key: `match-${index}`,
        text: editorValue.slice(match.start, match.end),
        match: true,
        active: match === activeMatch,
      });
      cursor = match.end;
    });
    // A zero-width tail keeps the mirror height honest when the document ends
    // in a newline; it is invisible and starts after every real match.
    parts.push({ key: 'tail', text: `${editorValue.slice(cursor)}\u200b`, match: false, active: false });
    return parts;
  }, [activeMatchIndex, editorValue, findOpen, matches]);
  const jsonIssue = useMemo(() => (json ? validateJson(counted) : null), [counted, json]);
  const jsonChecking = json && counted !== text;

  const applyTextareaValue = useCallback((nextValue: string) => {
    setText((current) => mergeTextareaEdit(current, nextValue, preferredLineEnding(current)));
  }, []);

  const selectMatchWithoutStealingFocus = useCallback((match: { start: number; end: number }) => {
    const area = textareaRef.current;
    if (!area) return;
    // The visible highlight is painted by the mirror layer below; this DOM
    // selection remains the editing target when the user returns to the text.
    area.setSelectionRange(match.start, match.end);
  }, []);

  const selectMatch = useCallback(
    (index: number) => {
      const match = matches[index];
      if (!match) return;
      selectMatchWithoutStealingFocus(match);
    },
    [matches, selectMatchWithoutStealingFocus],
  );

  const showMatch = useCallback(
    (index: number) => {
      if (matches.length === 0) return;
      const wrapped = (index + matches.length) % matches.length;
      setFindIndex(wrapped);
      selectMatch(wrapped);
    },
    [matches.length, selectMatch],
  );

  const updateFindQuery = useCallback(
    (value: string) => {
      setFindQuery(value);
      setFindIndex(0);
      const first = findMatches(editorValue, value, matchCase)[0];
      if (first) selectMatchWithoutStealingFocus(first);
    },
    [editorValue, matchCase, selectMatchWithoutStealingFocus],
  );

  const updateMatchCase = useCallback(
    (next: boolean) => {
      setMatchCase(next);
      setFindIndex(0);
      const first = findMatches(editorValue, findQuery, next)[0];
      if (first) selectMatchWithoutStealingFocus(first);
    },
    [editorValue, findQuery, selectMatchWithoutStealingFocus],
  );

  const replaceCurrent = useCallback(() => {
    const match = matches[activeMatchIndex];
    if (!match || readOnly) return;
    const replaced = replaceRange(editorValue, match, replacement);
    applyTextareaValue(replaced.text);
    setReplaceNote('Replaced 1');
    setFindIndex(0);
    window.requestAnimationFrame(() => {
      const area = textareaRef.current;
      if (!area) return;
      area.focus();
      area.setSelectionRange(replaced.caret, replaced.caret);
    });
  }, [activeMatchIndex, applyTextareaValue, editorValue, matches, readOnly, replacement]);

  const replaceEveryMatch = useCallback(() => {
    if (readOnly || !findQuery) return;
    const result = replaceAllMatches(editorValue, findQuery, replacement, matchCase);
    if (result.replacements === 0) {
      setReplaceNote('No matches');
      return;
    }
    applyTextareaValue(result.text);
    setReplaceNote(`${result.replacements} replaced`);
    setFindIndex(0);
    window.requestAnimationFrame(() => {
      const area = textareaRef.current;
      if (!area) return;
      area.focus();
      area.setSelectionRange(result.caret, result.caret);
    });
  }, [applyTextareaValue, editorValue, findQuery, matchCase, readOnly, replacement]);

  const syncHighlight = useCallback(() => {
    const area = textareaRef.current;
    const layer = highlightRef.current;
    if (!area || !layer) return;
    layer.style.width = `${area.clientWidth}px`;
    layer.style.height = `${area.clientHeight}px`;
    layer.scrollTop = area.scrollTop;
    layer.scrollLeft = area.scrollLeft;
  }, []);

  useLayoutEffect(() => {
    syncHighlight();
    const area = textareaRef.current;
    if (!area || typeof ResizeObserver === 'undefined') return undefined;
    const observer = new ResizeObserver(syncHighlight);
    observer.observe(area);
    return () => observer.disconnect();
  }, [docId, markdownPreview, syncHighlight, tooLarge]);

  useLayoutEffect(() => {
    syncHighlight();
  }, [editorValue, findOpen, findIndex, matches, syncHighlight]);

  const formatDocumentJson = useCallback(() => {
    if (!json || readOnly) return;
    const result = formatJson(text);
    if (!result.formatted) {
      setJsonNote('Fix the JSON before formatting');
      return;
    }
    const newline = preferredLineEnding(text);
    setText(result.formatted.replace(/\n/g, newline));
    setJsonNote('Formatted');
  }, [json, readOnly, text]);

  const save = useCallback(
    async (baseRevOverride?: number, options?: { automatic?: boolean }): Promise<boolean> => {
      if (!doc || saving || readOnly) return false;
      const snapshot = text;
      setSaving(true);
      setError(null);
      try {
        const result = await api.saveDocument(doc.file_id, snapshot, baseRevOverride ?? rev);
        if (result.status === 'APPLIED') {
          setRev(result.new_rev);
          setBaseline(snapshot);
          setSavedAt(Date.now());
          setConflict(null);
          setAutosaveBlockedText(null);
          setRecoveredJournal(null);
          onUpdate({ ...doc, content: snapshot, rev: result.new_rev, size: result.size, content_hash: result.content_hash });
          if (textRef.current === snapshot) {
            void clearJournal();
          } else {
            // Text typed during the write is rebased onto the revision the PC
            // just committed, exactly as the next save will treat it.
            void writeJournal(textRef.current, result.new_rev);
          }
          if (!options?.automatic) {
            notify(`Saved on PC · revision ${result.new_rev}`, 'success');
          }
          // True means everything visible now is saved. If typing continued
          // while the write was in flight, the newer text is still dirty and
          // must not let a close/navigation treat it as committed.
          return textRef.current === snapshot;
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
          setAutosaveBlockedText(snapshot);
        } else {
          setError('The save is still in progress. Try again in a moment.');
          setAutosaveBlockedText(snapshot);
        }
        return false;
      } catch (e) {
        setError(api.errorText(e));
        setAutosaveBlockedText(snapshot);
        return false;
      } finally {
        setSaving(false);
      }
    },
    [clearJournal, doc, notify, onUpdate, rev, saving, text, writeJournal],
  );

  const saveRef = useRef(save);
  saveRef.current = save;
  useImperativeHandle(ref, () => ({ save: () => save() }), [save]);

  /* The default interface is no interface: pausing is enough. Conflicts and
     rejected writes stop automatic retry for those exact bytes; the next
     keystroke re-arms it, while explicit Save/Ctrl+S remains available. */
  useEffect(() => {
    if (!docId || readOnly || tooLarge || saving || !dirty || conflict || recoveredJournal) return undefined;
    if (autosaveBlockedText === text) return undefined;
    const timer = window.setTimeout(() => {
      void saveRef.current(undefined, { automatic: true });
    }, AUTOSAVE_IDLE_MS);
    return () => window.clearTimeout(timer);
  }, [autosaveBlockedText, conflict, dirty, docId, readOnly, recoveredJournal, saving, text, tooLarge]);

  const saveAndClose = useCallback(async () => {
    if (closing) return;
    setClosing(true);
    const ok = await save();
    setClosing(false);
    if (ok) onClose();
  }, [closing, onClose, save]);

  useEffect(() => {
    const handler = (event: KeyboardEvent) => {
      const key = event.key.toLowerCase();
      if ((event.metaKey || event.ctrlKey) && key === 's') {
        event.preventDefault();
        void saveRef.current();
        return;
      }
      if ((event.metaKey || event.ctrlKey) && (key === 'f' || key === 'h') && !tooLarge && !markdownPreview) {
        event.preventDefault();
        setFindOpen(true);
      }
    };
    window.addEventListener('keydown', handler);
    return () => window.removeEventListener('keydown', handler);
  }, [markdownPreview, tooLarge]);

  useEffect(() => {
    if (!findOpen) return;
    findInputRef.current?.focus();
    findInputRef.current?.select();
  }, [findOpen]);

  useEffect(() => {
    if (replaceNote === null) return;
    const timer = window.setTimeout(() => setReplaceNote(null), 1800);
    return () => window.clearTimeout(timer);
  }, [replaceNote]);

  useEffect(() => {
    if (jsonNote === null) return;
    const timer = window.setTimeout(() => setJsonNote(null), 1800);
    return () => window.clearTimeout(timer);
  }, [jsonNote]);

  const discardRecoveredJournal = () => {
    setText(baseline);
    if (doc) setRev(doc.rev);
    setRecoveredJournal(null);
    void clearJournal();
  };

  const requestClose = () => {
    if (!dirty) {
      onClose();
      return;
    }
    // Clean autosave candidates do not need a farewell dialog. The close is
    // conditional on the exact visible bytes being committed; continued typing,
    // a conflict, or a failed write leaves the editor open instead of dropping
    // the newest work.
    if (!conflict && !recoveredJournal && autosaveBlockedText !== text) {
      void saveAndClose();
      return;
    }
    setConfirmClose(true);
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
      void clearJournal();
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
          ? recoveredJournal
            ? 'Recovery needs your decision'
            : autosaveBlockedText === text
              ? 'Unsaved changes'
              : 'Will save automatically'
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
          {!tooLarge && !(markdown && markdownPreview) ? (
            <button
              className="btn"
              onClick={() => setFindOpen((open) => !open)}
              aria-pressed={findOpen}
              title="Find and replace (Ctrl+F)"
            >
              Find
            </button>
          ) : null}
          {json && !tooLarge ? (
            <button
              className="btn"
              onClick={formatDocumentJson}
              disabled={readOnly}
              title="Validate and format this JSON with two-space indentation"
            >
              Format JSON
            </button>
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
        {recoveredJournal ? (
          <Banner
            tone="warning"
            actions={
              <>
                <button className="btn btn-sm btn-primary" onClick={() => setRecoveredJournal(null)}>
                  Keep recovered text
                </button>
                <button className="btn btn-sm btn-danger" onClick={discardRecoveredJournal}>
                  Discard recovery
                </button>
              </>
            }
          >
            <p>
              <strong>Unsaved edits were recovered.</strong> They are visible here but have not been
              written to this PC yet. Choose what to do before autosave resumes.
            </p>
          </Banner>
        ) : null}

        {journalWarning ? (
          <Banner tone="warning">
            <p>
              <strong>Crash recovery needs attention.</strong> {journalWarning}
            </p>
          </Banner>
        ) : null}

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
                    void clearJournal();
                    onDirtyChange(false, false);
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
          {findOpen && !tooLarge ? (
            <div className="editor-find" role="search" aria-label="Find and replace">
              <label className="editor-find-field">
                <span>Find</span>
                <input
                  ref={findInputRef}
                  value={findQuery}
                  onChange={(event) => updateFindQuery(event.target.value)}
                  onKeyDown={(event) => {
                    if (event.key === 'Enter') {
                      event.preventDefault();
                      showMatch(activeMatchIndex + (event.shiftKey ? -1 : 1));
                    } else if (event.key === 'Escape') {
                      event.preventDefault();
                      setFindOpen(false);
                      textareaRef.current?.focus();
                    }
                  }}
                  aria-label="Find in document"
                  autoComplete="off"
                  spellCheck={false}
                />
              </label>
              <span className="small faint editor-find-count" aria-live="polite">
                {findQuery
                  ? matches.length > 0
                    ? `${activeMatchIndex + 1} of ${matches.length}`
                    : 'No matches'
                  : 'Type to find'}
              </span>
              <button className="btn btn-sm" onClick={() => showMatch(activeMatchIndex - 1)} disabled={matches.length === 0}>
                Previous
              </button>
              <button className="btn btn-sm" onClick={() => showMatch(activeMatchIndex + 1)} disabled={matches.length === 0}>
                Next
              </button>
              <button
                className="btn btn-sm"
                aria-pressed={matchCase}
                aria-label="Match case"
                onClick={() => updateMatchCase(!matchCase)}
                title="Match case"
              >
                Aa
              </button>
              <label className="editor-find-field editor-replace-field">
                <span>Replace</span>
                <input
                  value={replacement}
                  onChange={(event) => setReplacement(event.target.value)}
                  onKeyDown={(event) => {
                    if (event.key === 'Enter') {
                      event.preventDefault();
                      replaceCurrent();
                    } else if (event.key === 'Escape') {
                      event.preventDefault();
                      setFindOpen(false);
                      textareaRef.current?.focus();
                    }
                  }}
                  aria-label="Replace with"
                  autoComplete="off"
                  spellCheck={false}
                  disabled={readOnly}
                />
              </label>
              <button className="btn btn-sm" onClick={replaceCurrent} disabled={readOnly || matches.length === 0}>
                Replace
              </button>
              <button className="btn btn-sm" onClick={replaceEveryMatch} disabled={readOnly || matches.length === 0}>
                Replace all
              </button>
              {replaceNote ? <span className="small muted">{replaceNote}</span> : null}
              <button
                className="btn btn-sm btn-ghost editor-find-close"
                onClick={() => {
                  setFindOpen(false);
                  textareaRef.current?.focus();
                }}
                aria-label="Close find and replace"
              >
                ×
              </button>
            </div>
          ) : null}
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
                <div className="editor-shell">
                  {highlightSegments.length > 0 ? (
                    <pre
                      ref={highlightRef}
                      className={`editor editor-highlight ${data ? 'editor-mono' : 'editor-prose'}`}
                      aria-hidden="true"
                    >
                      {highlightSegments.map((part) =>
                        part.match ? (
                          <mark key={part.key} className={part.active ? 'is-active' : undefined}>
                            {part.text}
                          </mark>
                        ) : (
                          <span key={part.key}>{part.text}</span>
                        ),
                      )}
                    </pre>
                  ) : null}
                  <textarea
                    ref={textareaRef}
                    className={`editor ${data ? 'editor-mono' : 'editor-prose'}`}
                    value={editorValue}
                    onChange={(event) => applyTextareaValue(event.target.value)}
                    onScroll={syncHighlight}
                    onKeyDown={(event) => {
                      if (event.key === 'Escape' && findOpen) {
                        event.preventDefault();
                        setFindOpen(false);
                      }
                    }}
                    readOnly={readOnly || !journalReady}
                    spellCheck={!data}
                    placeholder="Start typing…"
                    aria-label={`Contents of ${doc.name}`}
                  />
                </div>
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
            {json ? (
              <span
                className={`small json-state ${jsonChecking ? '' : jsonIssue ? 'is-invalid' : 'is-valid'}`}
                title={jsonIssue ? jsonIssueLabel(jsonIssue) : undefined}
              >
                {jsonChecking ? 'Checking JSON…' : jsonIssue ? `JSON · ${jsonIssueLabel(jsonIssue)}` : 'Valid JSON'}
              </span>
            ) : null}
            {jsonNote ? <span className="small muted">{jsonNote}</span> : null}
            <div className="spacer" />
            <span className={`save-state ${saveTone}`}>
              <span className="dot" aria-hidden />
              {saveLabel}
            </span>
            <span
              className="small faint editor-note"
              title="Writes are atomic: the file is replaced in one step and never left half-written."
            >
              Autosaves when you pause · Ctrl+S saves now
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
