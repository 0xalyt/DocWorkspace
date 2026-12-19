import { lazy, Suspense, useCallback, useEffect, useRef, useState } from 'react';
import { listen } from '@tauri-apps/api/event';
import { getCurrentWindow } from '@tauri-apps/api/window';
import * as api from './api';
import brandMark from './assets/brand-256.png';
import { Home } from './views/Home';
import { Icon, SkeletonRows, SyncStatus } from './components';
import { TABS } from './navigation';
import type { EditorHandle } from './views/Editor';
import type { DocumentView, HostInfo, Tab, WorkspaceStats } from './types';

// Overview is the first screen and stays in the initial bundle. Everything a
// person may never open arrives on demand, so cold startup parses less code.
const loadBrowse = () => import('./views/Browse');
const loadEditor = () => import('./views/Editor');
const loadDevices = () => import('./views/Devices');
const loadActivity = () => import('./views/Activity');
const loadSettings = () => import('./views/Settings');

const Browse = lazy(() => loadBrowse().then((m) => ({ default: m.Browse })));
const Editor = lazy(() => loadEditor().then((m) => ({ default: m.Editor })));
const Devices = lazy(() => loadDevices().then((m) => ({ default: m.Devices })));
const Activity = lazy(() => loadActivity().then((m) => ({ default: m.Activity })));
const Settings = lazy(() => loadSettings().then((m) => ({ default: m.Settings })));

/** Hover or keyboard focus warms the chunk for a destination before the click. */
function prefetchTab(tab: Tab) {
  if (tab === 'browse') void loadBrowse();
  else if (tab === 'devices') void loadDevices();
  else if (tab === 'activity') void loadActivity();
  else if (tab === 'settings') void loadSettings();
}

/** Route code is still arriving: show the shape of a page, not a bare word. */
function RouteLoading() {
  return (
    <div className="page route-loading" role="status">
      <span className="sr-only">Loading section</span>
      <div className="route-loading-head" aria-hidden>
        <span className="skeleton route-loading-title" />
        <span className="skeleton route-loading-subtitle" />
      </div>
      <SkeletonRows rows={6} />
    </div>
  );
}

type ToastTone = 'success' | 'warning' | 'danger' | 'neutral';
interface Toast {
  id: number;
  text: string;
  tone: ToastTone;
}

/** Navigation that would discard unsaved text waits for an explicit answer. */
type Guard = { kind: 'tab'; tab: Tab } | { kind: 'file'; fileId: string } | { kind: 'close' };
type GuardAction = 'save' | 'discard' | 'stay';

const TAB_KEY = 'docworkspace.tab';

/**
 * Where the app opens. A `#/files` link wins because that is how a shortcut or
 * an external command targets a section; otherwise the section the user left
 * is restored, so closing the window is not a reset. The value is validated
 * against the real destinations, so an old or hand-edited value falls back to
 * Overview instead of rendering nothing.
 */
function initialTab(): Tab {
  const byHash = TABS.find((item) => item.id === window.location.hash.replace(/^#\/?/, ''));
  if (byHash) return byHash.id;
  try {
    const stored = window.localStorage.getItem(TAB_KEY);
    const byStore = TABS.find((item) => item.id === stored);
    if (byStore) return byStore.id;
  } catch {
    // No storage available: Overview is a correct, complete start.
  }
  return 'overview';
}

export default function App() {
  const [tab, setTab] = useState<Tab>(initialTab);
  const [navDir, setNavDir] = useState<'fwd' | 'back'>('fwd');
  const [host, setHost] = useState<HostInfo | null>(null);
  const [stats, setStats] = useState<WorkspaceStats | null>(null);
  const [deviceCount, setDeviceCount] = useState<number | null>(null);
  const [doc, setDoc] = useState<DocumentView | null>(null);
  const [docDirty, setDocDirty] = useState(false);
  const [docNeedsDecision, setDocNeedsDecision] = useState(false);
  const [guard, setGuard] = useState<Guard | null>(null);
  const [toast, setToast] = useState<Toast | null>(null);
  const [toastLeaving, setToastLeaving] = useState(false);
  const [guardSaving, setGuardSaving] = useState(false);
  const toastTimer = useRef<number | null>(null);
  /* The lifetime hairline is driven by its own element so that releasing a
     paused toast can restart it at the time actually left to read. */
  const [toastLife, setToastLife] = useState({ run: 0, ms: 5000 });
  const editorRef = useRef<EditorHandle>(null);
  const mainRef = useRef<HTMLElement>(null);
  const docDirtyRef = useRef(false);
  docDirtyRef.current = docDirty;
  const docNeedsDecisionRef = useRef(false);
  docNeedsDecisionRef.current = docNeedsDecision;

  const tabRef = useRef(tab);
  tabRef.current = tab;

  /* Touch has no hover, so hover prefetch alone leaves phone-sized windows
     staring at a route loader. Once the first shell is up, warm the small tab
     chunks in idle time; opening a file still loads its editor on demand. */
  useEffect(() => {
    const warm = () => {
      prefetchTab('browse');
      prefetchTab('activity');
      prefetchTab('devices');
      prefetchTab('settings');
    };
    const idleWindow = window as Window & {
      requestIdleCallback?: (callback: () => void, options?: { timeout: number }) => number;
      cancelIdleCallback?: (id: number) => void;
    };
    if (idleWindow.requestIdleCallback && idleWindow.cancelIdleCallback) {
      const id = idleWindow.requestIdleCallback(warm, { timeout: 2200 });
      return () => idleWindow.cancelIdleCallback?.(id);
    }
    const id = globalThis.setTimeout(warm, 1200);
    return () => globalThis.clearTimeout(id);
  }, []);

  /** Section changes animate from the side the rail implies. */
  const go = useCallback((next: Tab) => {
    const from = TABS.findIndex((item) => item.id === tabRef.current);
    const to = TABS.findIndex((item) => item.id === next);
    if (from !== to) setNavDir(to > from ? 'fwd' : 'back');
    setTab(next);
    try {
      window.localStorage.setItem(TAB_KEY, next);
    } catch {
      // Losing the memory of a section is not worth an error message.
    }
    if (window.location.hash !== `#/${next}`) {
      window.history.replaceState(null, '', `#/${next}`);
    }
  }, []);

  /* A `#/settings` link can arrive while the app is already open — from a
     support article, a desktop shortcut or a script. Without this listener only
     a fresh launch honours it, which makes a deep link a dead link in every
     case where it matters. */
  useEffect(() => {
    const onHashChange = () => {
      const wanted = window.location.hash.replace(/^#\/?/, '');
      const match = TABS.find((item) => item.id === wanted);
      if (!match || match.id === tabRef.current) return;
      setNavDir('fwd');
      setTab(match.id);
      try {
        window.localStorage.setItem(TAB_KEY, match.id);
      } catch {
        // Section memory is a convenience, never a requirement.
      }
    };
    window.addEventListener('hashchange', onHashChange);
    return () => window.removeEventListener('hashchange', onHashChange);
  }, []);

  const startDismiss = useCallback((delay = 5000) => {
    if (toastTimer.current) window.clearTimeout(toastTimer.current);
    toastTimer.current = window.setTimeout(() => setToastLeaving(true), delay);
  }, []);

  const notify = useCallback(
    (text: string, tone: ToastTone = 'neutral') => {
      if (toastTimer.current) window.clearTimeout(toastTimer.current);
      setToastLeaving(false);
      setToast({ id: Date.now(), text, tone });
      // Timers and bar start together, so they always describe the same wait.
      setToastLife((life) => ({ run: life.run + 1, ms: 5000 }));
      startDismiss(5000);
    },
    [startDismiss],
  );

  /** Reading a long message takes longer than five seconds; hovering pauses it. */
  const pauseToast = useCallback(() => {
    if (toastTimer.current) window.clearTimeout(toastTimer.current);
  }, []);

  const resumeToast = useCallback(() => {
    // Released early, so what is left is a shorter wait than the original: the
    // bar restarts at that remainder instead of resuming a stale animation.
    setToastLife((life) => ({ run: life.run + 1, ms: 2600 }));
    startDismiss(2600);
  }, [startDismiss]);

  const dismissToast = useCallback(() => {
    if (toastTimer.current) window.clearTimeout(toastTimer.current);
    setToastLeaving(true);
  }, []);

  // Leave enough time for the exit to finish before the node is removed.
  useEffect(() => {
    if (!toast || !toastLeaving) return;
    const timer = window.setTimeout(() => {
      setToast(null);
      setToastLeaving(false);
    }, 180);
    return () => window.clearTimeout(timer);
  }, [toast, toastLeaving]);

  const refresh = useCallback(async () => {
    try {
      const [nextHost, nextStats, devices] = await Promise.all([
        api.hostInfo(),
        api.workspaceStats(),
        api.listDevices(),
      ]);
      setHost(nextHost);
      setStats(nextStats);
      setDeviceCount(devices.filter((device) => !device.revoked).length);
    } catch {
      // The host is still starting; the shell stays usable.
    }
  }, []);

  useEffect(() => {
    void refresh();
    // A visible window refreshes on a calm cadence; a minimized or hidden one
    // does no periodic work at all. The host call is cheap now, but there is no
    // reason to wake the UI for data nobody can see.
    const timer = window.setInterval(() => {
      if (document.visibilityState === 'visible') void refresh();
    }, 15000);
    const onVisible = () => {
      if (document.visibilityState === 'visible') void refresh();
    };
    document.addEventListener('visibilitychange', onVisible);
    return () => {
      window.clearInterval(timer);
      document.removeEventListener('visibilitychange', onVisible);
    };
  }, [refresh]);

  useEffect(() => {
    const label = doc ? doc.name : (TABS.find((t) => t.id === tab)?.label ?? 'DocWorkspace');
    document.title = `${label} · DocWorkspace`;
  }, [tab, doc]);

  // Sections are independent destinations. Carrying the previous section's
  // scroll position into the next one can hide its title and make the rail feel
  // as if navigation did nothing; each destination starts at its own top.
  useEffect(() => {
    mainRef.current?.scrollTo({ top: 0, left: 0, behavior: 'auto' });
  }, [tab, doc?.file_id]);

  const closeDoc = useCallback(() => {
    setDoc(null);
    setDocDirty(false);
    setDocNeedsDecision(false);
  }, []);

  const navigate = useCallback(
    (next: Tab) => {
      if (doc && docDirty) {
        setGuard({ kind: 'tab', tab: next });
        return;
      }
      if (doc) closeDoc();
      go(next);
    },
    [closeDoc, doc, docDirty, go, tab],
  );

  // Ctrl+1…5 moves between sections; Tab/Shift+Tab keep working normally.
  useEffect(() => {
    const handler = (event: KeyboardEvent) => {
      if (!(event.ctrlKey || event.metaKey) || event.altKey || event.shiftKey) return;
      const index = Number(event.key);
      if (!Number.isInteger(index) || index < 1 || index > TABS.length) return;
      const target = TABS[index - 1];
      event.preventDefault();
      navigate(target.id);
      window.requestAnimationFrame(() => {
        document.querySelector<HTMLElement>(`[data-tab="${target.id}"]`)?.focus();
      });
    };
    window.addEventListener('keydown', handler);
    return () => window.removeEventListener('keydown', handler);
  }, [navigate]);

  const loadFile = useCallback(
    async (fileId: string) => {
      try {
        const next = await api.readDocument(fileId);
        setDoc(next);
        setDocDirty(false);
        setDocNeedsDecision(false);
        go('browse');
      } catch (e) {
        notify(api.errorText(e), 'danger');
        go('activity');
      }
    },
    [go, notify],
  );

  const openFile = useCallback(
    (fileId: string) => {
      if (doc && docDirty) {
        setGuard({ kind: 'file', fileId });
        return;
      }
      void loadFile(fileId);
    },
    [doc, docDirty, loadFile],
  );

  const resolveGuard = useCallback(
    async (action: GuardAction) => {
      if (guardSaving) return;
      const pending = guard;
      if (!pending || action === 'stay') {
        setGuard(null);
        return;
      }
      if (action === 'save') {
        setGuardSaving(true);
        const saved = await editorRef.current?.save();
        setGuardSaving(false);
        if (!saved) {
          setGuard(null);
          notify('Not saved — resolve the conflict or error before leaving.', 'warning');
          return;
        }
      }
      setGuard(null);
      setDocDirty(false);
      setDocNeedsDecision(false);
      if (pending.kind === 'close') {
        void getCurrentWindow().hide().catch(() => undefined);
      } else if (pending.kind === 'tab') {
        closeDoc();
        go(pending.tab);
      } else {
        void loadFile(pending.fileId);
      }
    },
    [closeDoc, go, guard, guardSaving, loadFile, notify],
  );

  // Closing the native window is the same decision as leaving the editor. Rust
  // suppresses and hides clean closes itself; closes with journal evidence are
  // emitted here so a decision-needing edit cannot be hidden behind the tray.
  useEffect(() => {
    let unlisten: (() => void) | undefined;
    let disposed = false;
    void listen('docworkspace-close-guarded', () => {
      if (docDirtyRef.current && docNeedsDecisionRef.current) {
        setGuard({ kind: 'close' });
      } else {
        // Ordinary dirty text is journaled and autosaving; hiding the window is
        // not a data-loss boundary and should be invisible. Clean closes use
        // the same tray behavior.
        void getCurrentWindow().hide().catch(() => undefined);
      }
    })
      .then((stop) => {
        if (disposed) stop();
        else unlisten = stop;
      })
      .catch(() => undefined);
    return () => {
      disposed = true;
      unlisten?.();
    };
  }, []);

  // A dialog that cannot be dismissed from the keyboard strands anyone not using
  // a mouse. Escape keeps editing (the safe answer), focus starts on that button,
  // Tab stays inside the dialog, and focus returns where it came from.
  useEffect(() => {
    if (!guard) return;
    const previous = document.activeElement as HTMLElement | null;
    const dialog = document.querySelector<HTMLElement>('[role="alertdialog"]');
    dialog?.querySelector<HTMLButtonElement>('[data-guard-stay]')?.focus();

    const handler = (event: KeyboardEvent) => {
      if (guardSaving) return;
      if (event.key === 'Escape') {
        event.preventDefault();
        void resolveGuard('stay');
        return;
      }
      if (event.key !== 'Tab' || !dialog) return;
      const items = Array.from(dialog.querySelectorAll<HTMLElement>('button'));
      if (items.length === 0) return;
      const first = items[0];
      const last = items[items.length - 1];
      if (event.shiftKey && document.activeElement === first) {
        event.preventDefault();
        last.focus();
      } else if (!event.shiftKey && document.activeElement === last) {
        event.preventDefault();
        first.focus();
      }
    };

    window.addEventListener('keydown', handler);
    return () => {
      window.removeEventListener('keydown', handler);
      if (previous?.isConnected) previous.focus();
    };
  }, [guard, guardSaving, resolveGuard]);

  const conflicts = stats?.conflicts ?? 0;
  const serving = Boolean(host && host.port);
  const showDoc = doc !== null;
  const closingApp = guard?.kind === 'close';

  return (
    <div className="app">
      <nav className="rail" aria-label="Main">
        <div className="rail-brand">
          <img className="brand-mark" src={brandMark} width={30} height={30} alt="" />
          <div>
            <div className="brand-name">DocWorkspace</div>
            <div className="brand-sub">Windows host</div>
          </div>
        </div>

        <div className="rail-nav">
          {TABS.map((item, index) => (
            <button
              key={item.id}
              className="rail-item"
              data-tab={item.id}
              aria-current={tab === item.id ? 'page' : undefined}
              aria-label={item.label}
              title={`${item.label} · Ctrl+${index + 1}`}
              onMouseEnter={() => prefetchTab(item.id)}
              onFocus={() => prefetchTab(item.id)}
              onClick={() => navigate(item.id)}
            >
              <Icon name={item.icon} />
              <span>{item.label}</span>
              {item.id === 'activity' && conflicts > 0 ? (
                <span className="count" aria-label={`${conflicts} needing review`}>
                  {conflicts}
                </span>
              ) : null}
            </button>
          ))}
        </div>

        <div className="rail-foot">
          <SyncStatus
            state={serving ? 'online' : 'pending'}
            label={serving ? 'Sharing over Wi-Fi' : 'Server starting'}
            meta={host && host.port ? host.url.replace('https://', '') : 'Not listening yet'}
            onClick={() => navigate('settings')}
            ariaLabel={serving ? `Sharing over Wi-Fi at ${host?.url}` : 'Server starting'}
            title={host?.url || 'Starting the local server'}
          />
        </div>
      </nav>

      <main ref={mainRef} data-dir={navDir}>
        <Suspense fallback={<RouteLoading />}>
        {showDoc ? (
          <Editor
            ref={editorRef}
            doc={doc}
            onUpdate={setDoc}
            onDirtyChange={(dirty, needsDecision) => {
              setDocDirty(dirty);
              setDocNeedsDecision(needsDecision);
            }}
            notify={notify}
            onClose={closeDoc}
          />
        ) : null}
        {!showDoc && tab === 'overview' ? (
          <Home
            host={host}
            stats={stats}
            deviceCount={deviceCount}
            onNavigate={navigate}
            onOpenFile={openFile}
          />
        ) : null}
        {!showDoc && tab === 'browse' ? (
          <Browse
            onOpen={openFile}
            notify={notify}
            onOpenSettings={() => navigate('settings')}
            onOpenDevices={() => navigate('devices')}
            host={host}
            stats={stats}
            deviceCount={deviceCount}
          />
        ) : null}
        {!showDoc && tab === 'activity' ? (
          <Activity onOpenFile={openFile} onChanged={() => void refresh()} />
        ) : null}
        {!showDoc && tab === 'devices' ? <Devices host={host} /> : null}
        {!showDoc && tab === 'settings' ? (
          <Settings host={host} notify={notify} onChanged={() => void refresh()} />
        ) : null}
        </Suspense>
      </main>

      {guard ? (
        <div
          className="dialog-backdrop"
          role="presentation"
          onClick={() => {
            if (!guardSaving) void resolveGuard('stay');
          }}
        >
          <div
            className="dialog"
            role="alertdialog"
            aria-modal="true"
            aria-busy={guardSaving}
            aria-labelledby="guard-title"
            onClick={(event) => event.stopPropagation()}
          >
            <h2 id="guard-title">
              {closingApp ? 'Save before closing?' : 'Keep these changes?'}
            </h2>
            <p className="small muted">
              “{doc?.name}” has edits that are not on this PC yet.{' '}
              {closingApp
                ? 'Save them before the window closes. DocWorkspace keeps running in the tray so your phone can still reach this workspace.'
                : 'Save before leaving, or keep editing.'}
            </p>
            <div className="row" style={{ justifyContent: 'flex-end', marginTop: 18 }}>
              <button
                className="btn btn-ghost"
                data-guard-stay
                disabled={guardSaving}
                onClick={() => void resolveGuard('stay')}
              >
                Keep editing
              </button>
              <button
                className="btn btn-primary"
                disabled={guardSaving}
                onClick={() => void resolveGuard('save')}
              >
                {guardSaving ? 'Saving…' : closingApp ? 'Save and close' : 'Save and leave'}
              </button>
              <button
                className="btn btn-danger"
                disabled={guardSaving}
                onClick={() => void resolveGuard('discard')}
              >
                {closingApp ? 'Keep draft and close' : 'Keep draft and leave'}
              </button>
            </div>
          </div>
        </div>
      ) : null}

      {toast ? (
        <div
          className={`toast tone-${toast.tone}${toastLeaving ? ' is-leaving' : ''}`}
          role="status"
          aria-live="polite"
          key={toast.id}
          onMouseEnter={pauseToast}
          onMouseLeave={resumeToast}
          onFocus={pauseToast}
          onBlur={resumeToast}
        >
          <Icon
            name={toast.tone === 'danger' ? 'alert' : toast.tone === 'success' ? 'check' : 'clock'}
            size={16}
          />
          <span>{toast.text}</span>
          <button className="toast-action" onClick={dismissToast}>
            Dismiss
          </button>
          <span
            className="toast-life"
            key={toastLife.run}
            style={{ animationDuration: `${toastLife.ms}ms` }}
            aria-hidden
          />
        </div>
      ) : null}
    </div>
  );
}
