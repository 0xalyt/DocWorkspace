import { useCallback, useEffect, useMemo, useState } from 'react';
import * as api from '../api';
import { Badge, Banner, Dialog, Empty, Icon, SkeletonRows } from '../components';
import { formatBytes, formatTime, plural, timeAgo } from '../format';
import { getAppearance, setAppearance, type Appearance } from '../theme';
import type { AutoBackupState, HostInfo, PowerState, ResourceDevice, Root, WorkspaceBackupSummary, WorkspaceStats } from '../types';
import fontLicense from '../assets/fonts/OFL.txt?raw';

interface Props {
  host: HostInfo | null;
  notify: (text: string, tone?: 'success' | 'warning' | 'danger') => void;
  onChanged: () => void;
}

type AccessFilter = 'all' | 'folder' | 'file' | 'view' | 'paused' | 'missing';

/** Human words for a grant's state, so no one has to read a filesystem. */
function availability(root: Root): { label: string; tone: 'neutral' | 'success' | 'warning' | 'danger' } {
  if (root.missing) return { label: 'Location unavailable', tone: 'danger' };
  if (root.paused) return { label: 'Paused', tone: 'warning' };
  if (root.access_mode === 'VIEW') return { label: 'View only', tone: 'neutral' };
  return { label: 'View and edit', tone: 'success' };
}

function detailLine(root: Root): string {
  const parts: string[] = [];
  if (root.kind === 'folder') {
    parts.push(root.recursive ? 'Nested folders included' : 'This folder only');
    parts.push(plural(root.file_count, 'file'));
  } else {
    const ext = root.name.split('.').pop();
    parts.push(ext && ext !== root.name ? `${ext.toUpperCase()} file` : 'Individual file');
  }
  if (root.verified_at) {
    parts.push(`Checked ${new Date(root.verified_at).toLocaleDateString()}`);
  } else {
    parts.push('Not checked yet');
  }
  return parts.join(' · ');
}

function AppearanceCard({
  mode,
  onChange,
}: {
  mode: Appearance;
  onChange: (next: Appearance) => void;
}) {
  return (
    <section className="card card-pad">
      <div className="section-head">
        <div>
          <h2>Appearance</h2>
          <div className="small faint">Follows Windows unless you pin one here.</div>
        </div>
      </div>
      <div className="theme-choices" role="radiogroup" aria-label="Appearance">
        {(
          [
            ['system', 'Use system', 'Matches Windows'],
            ['light', 'Light', 'Paper surfaces'],
            ['dark', 'Dark', 'Low-light workspace'],
          ] as const
        ).map(([id, label, note]) => (
          <button
            key={id}
            type="button"
            role="radio"
            aria-checked={mode === id}
            className={`theme-choice ${id}`}
            onClick={() => onChange(id)}
          >
            <span className="theme-preview" aria-hidden>
              <span className="tp-rail" />
              <span className="tp-surface" />
              <span className="tp-line" />
              <span className="tp-line short" />
            </span>
            <span className="theme-choice-text">
              <strong>{label}</strong>
              <span className="small faint">{note}</span>
            </span>
          </button>
        ))}
      </div>
    </section>
  );
}

/**
 * The two things that decide whether the workspace is there tomorrow: it keeps
 * running after the window closes, and it starts itself after a sign-in.
 */
function AvailabilityCard({ notify }: { notify: Props['notify'] }) {
  const [autostart, setAutostartState] = useState<boolean | null>(null);
  const [power, setPower] = useState<PowerState | null>(null);
  const [busy, setBusy] = useState(false);
  const [powerBusy, setPowerBusy] = useState(false);

  useEffect(() => {
    let cancelled = false;
    api
      .autostartEnabled()
      .then((value) => {
        if (!cancelled) setAutostartState(value);
      })
      .catch(() => {
        if (!cancelled) setAutostartState(null);
      });
    api
      .powerState()
      .then((value) => {
        if (!cancelled) setPower(value);
      })
      .catch(() => {
        if (!cancelled) setPower(null);
      });
    return () => {
      cancelled = true;
    };
  }, []);

  const toggle = async () => {
    if (autostart === null || busy) return;
    setBusy(true);
    try {
      const next = await api.setAutostart(!autostart);
      setAutostartState(next);
      notify(
        next
          ? 'DocWorkspace will start when you sign in.'
          : 'DocWorkspace will not start automatically.',
        'success',
      );
    } catch (e) {
      notify(api.errorText(e), 'danger');
    } finally {
      setBusy(false);
    }
  };

  const togglePower = async () => {
    if (!power?.supported || powerBusy) return;
    setPowerBusy(true);
    try {
      const next = await api.setKeepAwake(!power.enabled);
      setPower(next);
      notify(
        next.enabled
          ? 'This PC will stay awake while DocWorkspace is running.'
          : 'This PC can sleep normally again.',
        'success',
      );
    } catch (e) {
      notify(api.errorText(e), 'danger');
    } finally {
      setPowerBusy(false);
    }
  };

  return (
    <section className="card card-pad">
      <div className="section-head">
        <div>
          <h2>Keeping the workspace available</h2>
          <div className="small faint">
            Closing the window leaves DocWorkspace running in the tray, so your phone can still
            reach this workspace. Quit from the tray icon when you want it to stop.
          </div>
        </div>
      </div>
      <div className="row" style={{ alignItems: 'center', justifyContent: 'space-between', gap: 12 }}>
        <div>
          <strong>Start when I sign in</strong>
          <div className="small faint">
            {autostart === null
              ? 'Not available in this build'
              : autostart
                ? 'On — the workspace is available again after a restart'
                : 'Off — open DocWorkspace after signing in'}
          </div>
        </div>
        <button
          className="btn"
          role="switch"
          aria-checked={autostart === true}
          aria-label="Start DocWorkspace when I sign in"
          disabled={autostart === null || busy}
          onClick={() => void toggle()}
        >
          {busy ? 'Saving…' : autostart ? 'Turn off' : 'Turn on'}
        </button>
      </div>
      <div className="row" style={{ alignItems: 'center', justifyContent: 'space-between', gap: 12, marginTop: 14 }}>
        <div>
          <strong>Keep this PC awake while DocWorkspace runs</strong>
          <div className="small faint">
            {power === null
              ? 'Checking power control…'
              : !power.supported
                ? 'Not available on this system'
                : power.enabled
                  ? 'On — system sleep is prevented; the display may still sleep'
                  : 'Off — sleep or shutdown makes every route unreachable'}
          </div>
          {power?.error ? (
            <div className="small" style={{ color: 'var(--danger)', marginTop: 4 }}>{power.error}</div>
          ) : null}
          {power?.settings_error ? (
            <div className="small" style={{ color: 'var(--danger)', marginTop: 4 }}>{power.settings_error}</div>
          ) : null}
        </div>
        <button
          className="btn"
          role="switch"
          aria-checked={power?.enabled === true}
          aria-label="Keep this PC awake while DocWorkspace runs"
          disabled={!power?.supported || powerBusy}
          onClick={() => void togglePower()}
        >
          {powerBusy ? 'Saving…' : power?.enabled ? 'Turn off' : 'Turn on'}
        </button>
      </div>
      <div className="small faint" style={{ marginTop: 10 }}>
        Use this when you need access away from home. It affects only system sleep while this app is running; it does not wake a PC that is already off.
      </div>
    </section>
  );
}

export function Settings({ host, notify, onChanged }: Props) {
  const [roots, setRoots] = useState<Root[]>([]);
  const [stats, setStats] = useState<WorkspaceStats | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const [query, setQuery] = useState('');
  const [filter, setFilter] = useState<AccessFilter>('all');
  const [selected, setSelected] = useState<Set<string>>(new Set());
  const [confirmRemove, setConfirmRemove] = useState<string[] | null>(null);
  const [confirmAccess, setConfirmAccess] = useState<{ root: Root; mode: 'VIEW' | 'EDIT' } | null>(
    null,
  );
  const [folderDraft, setFolderDraft] = useState<string[] | null>(null);
  const [recursive, setRecursive] = useState(true);
  const [deviceRoot, setDeviceRoot] = useState<Root | null>(null);
  const [devices, setDevices] = useState<ResourceDevice[] | null>(null);
  const [showAdvanced, setShowAdvanced] = useState(false);
  const [showLicenses, setShowLicenses] = useState(false);
  const [restoreCandidate, setRestoreCandidate] = useState<string | null>(null);
  const [workspaceBackup, setWorkspaceBackup] = useState<WorkspaceBackupSummary | null>(null);
  const [backupBusy, setBackupBusy] = useState(false);
  const [backupActivity, setBackupActivity] = useState<string | null>(null);
  const [backupOutcome, setBackupOutcome] = useState<string | null>(null);
  const [backupProblem, setBackupProblem] = useState<string | null>(null);
  const [diagnosticsBusy, setDiagnosticsBusy] = useState(false);
  const [diagnosticsOutcome, setDiagnosticsOutcome] = useState<string | null>(null);
  const [diagnosticsProblem, setDiagnosticsProblem] = useState<string | null>(null);
  const [autoBackup, setAutoBackup] = useState<AutoBackupState | null>(null);
  const [appearance, setAppearanceState] = useState<Appearance>(() => getAppearance());

  const chooseAppearance = (next: Appearance) => {
    setAppearance(next);
    setAppearanceState(next);
  };

  const load = useCallback(async () => {
    try {
      const [nextRoots, nextStats] = await Promise.all([api.listRoots(), api.workspaceStats()]);
      setRoots(nextRoots);
      setStats(nextStats);
      setSelected((current) => new Set([...current].filter((id) => nextRoots.some((r) => r.root_id === id))));
      setError(null);
    } catch (e) {
      setError(api.errorText(e));
    }
  }, []);

  useEffect(() => {
    void load();
  }, [load]);

  const loadAutoBackup = useCallback(async () => {
    try {
      setAutoBackup(await api.automaticBackupState());
    } catch {
      // Backup status must not make the rest of Settings unavailable.
    }
  }, []);

  useEffect(() => {
    void loadAutoBackup();
    const timer = window.setInterval(() => void loadAutoBackup(), 5_000);
    return () => window.clearInterval(timer);
  }, [loadAutoBackup]);

  const exportDiagnosticsFile = async () => {
    try {
      const directory = await api.pickDiagnosticsDestination();
      if (!directory) return;
      setDiagnosticsBusy(true);
      setDiagnosticsProblem(null);
      setDiagnosticsOutcome(null);
      const result = await api.exportDiagnostics(directory);
      setDiagnosticsOutcome(`Diagnostics saved to ${result.path}`);
      notify(`Diagnostics exported · ${plural(result.events, 'event')} · ${formatBytes(result.bytes)}`, 'success');
    } catch (e) {
      setDiagnosticsProblem(api.errorText(e));
    } finally {
      setDiagnosticsBusy(false);
    }
  };

  const configureAutomaticBackup = async () => {
    try {
      const directory = await api.pickWorkspaceBackupDestination();
      if (!directory) return;
      setBackupBusy(true);
      setBackupProblem(null);
      setBackupOutcome(null);
      const state = await api.configureAutomaticBackup(directory);
      setAutoBackup(state);
      notify('Automatic backups are on. The first backup starts shortly.', 'success');
    } catch (e) {
      setBackupProblem(api.errorText(e));
    } finally {
      setBackupBusy(false);
    }
  };

  const toggleAutomaticBackup = async () => {
    if (!autoBackup) return;
    try {
      setBackupBusy(true);
      setBackupProblem(null);
      setBackupOutcome(null);
      const state = await api.setAutomaticBackupEnabled(!autoBackup.enabled);
      setAutoBackup(state);
      notify(state.enabled ? 'Automatic backups resumed' : 'Automatic backups paused', 'success');
    } catch (e) {
      setBackupProblem(api.errorText(e));
    } finally {
      setBackupBusy(false);
    }
  };

  const changeAutomaticBackupRetention = async (retentionCount: number) => {
    try {
      setBackupProblem(null);
      setBackupOutcome(null);
      const state = await api.setAutomaticBackupRetention(retentionCount);
      setAutoBackup(state);
    } catch (e) {
      setBackupProblem(api.errorText(e));
    }
  };

  const runAutomaticBackupNow = async () => {
    try {
      setBackupBusy(true);
      setBackupProblem(null);
      setBackupOutcome(null);
      setBackupActivity('Copying and verifying the workspace backup…');
      const result = await api.runAutomaticBackupNow();
      await loadAutoBackup();
      setBackupOutcome(`Workspace backup saved to ${result.path}`);
      notify(
        `Workspace backup saved · ${plural(result.documents, 'document')} · ${plural(result.versions, 'revision')} · ${formatBytes(result.bytes)}`,
        'success',
      );
    } catch (e) {
      setBackupProblem(api.errorText(e));
      await loadAutoBackup();
    } finally {
      setBackupBusy(false);
      setBackupActivity(null);
    }
  };

  const exportWorkspaceBackup = async () => {
    try {
      const directory = await api.pickWorkspaceBackupDestination();
      if (!directory) return;
      setBackupBusy(true);
      setBackupProblem(null);
      setBackupOutcome(null);
      setBackupActivity('Copying and verifying the workspace backup…');
      const result = await api.exportWorkspaceBackup(directory);
      setBackupOutcome(`Workspace backup saved to ${result.path}`);
      notify(
        `Workspace backup saved · ${plural(result.documents, 'document')} · ${plural(result.versions, 'revision')} · ${formatBytes(result.bytes)}`,
        'success',
      );
    } catch (e) {
      setBackupProblem(api.errorText(e));
    } finally {
      setBackupBusy(false);
      setBackupActivity(null);
    }
  };

  const chooseWorkspaceBackup = async () => {
    try {
      const path = await api.pickWorkspaceBackupFolder();
      if (!path) return;
      setBackupBusy(true);
      setBackupProblem(null);
      setBackupOutcome(null);
      setBackupActivity('Checking every document and revision in the backup…');
      const summary = await api.inspectWorkspaceBackup(path);
      setWorkspaceBackup(summary);
    } catch (e) {
      setBackupProblem(api.errorText(e));
    } finally {
      setBackupBusy(false);
      setBackupActivity(null);
    }
  };

  const stageWorkspaceRestore = async () => {
    if (!workspaceBackup) return;
    try {
      setBackupBusy(true);
      setBackupProblem(null);
      setBackupOutcome(null);
      setBackupActivity('Preparing the verified workspace restore…');
      await api.stageWorkspaceRestore(workspaceBackup.path);
      setWorkspaceBackup(null);
      notify('Workspace restore ready. Restart DocWorkspace to use it.', 'success');
    } catch (e) {
      setBackupProblem(api.errorText(e));
    } finally {
      setBackupBusy(false);
      setBackupActivity(null);
    }
  };

  const extractWorkspaceDocuments = async () => {
    if (!workspaceBackup) return;
    try {
      const destination = await api.pickDocumentRecoveryDestination();
      if (!destination) return;
      setBackupBusy(true);
      setBackupProblem(null);
      setBackupOutcome(null);
      setBackupActivity('Recovering verified document copies…');
      const result = await api.extractWorkspaceDocuments(workspaceBackup.path, destination);
      setBackupOutcome(`Documents recovered to ${result.path}`);
      setWorkspaceBackup(null);
      notify(
        `Documents recovered · ${plural(result.documents, 'document')} · ${formatBytes(result.bytes)}`,
        'success',
      );
    } catch (e) {
      setBackupProblem(api.errorText(e));
    } finally {
      setBackupBusy(false);
      setBackupActivity(null);
    }
  };

  const exportIndexBackup = async () => {
    try {
      const directory = await api.pickBackupFolder();
      if (!directory) return;
      setBackupBusy(true);
      setBackupProblem(null);
      setBackupOutcome(null);
      const result = await api.exportIndexBackup(directory);
      notify(`Index backup saved · ${formatBytes(result.bytes)}`, 'success');
    } catch (e) {
      setBackupProblem(api.errorText(e));
    } finally {
      setBackupBusy(false);
    }
  };

  const chooseIndexRestore = async () => {
    try {
      setBackupProblem(null);
      setBackupOutcome(null);
      const path = await api.pickIndexBackupFile();
      if (path) setRestoreCandidate(path);
    } catch (e) {
      setBackupProblem(api.errorText(e));
    }
  };

  const stageIndexRestore = async () => {
    if (!restoreCandidate) return;
    try {
      setBackupBusy(true);
      setBackupProblem(null);
      setBackupOutcome(null);
      await api.stageIndexRestore(restoreCandidate);
      setRestoreCandidate(null);
      notify('Index restore ready. Restart DocWorkspace to use it.', 'success');
    } catch (e) {
      setBackupProblem(api.errorText(e));
    } finally {
      setBackupBusy(false);
    }
  };

  const reportGrants = useCallback(
    (added: number, skipped: { path: string; reason: string }[], label: string) => {
      if (added > 0) {
        notify(`${label} · ${plural(added, 'item')} approved`, 'success');
      }
      if (skipped.length > 0) {
        const first = skipped[0];
        setError(
          `${skipped.length} ${skipped.length === 1 ? 'item was' : 'items were'} not added. ${first.path} — ${first.reason}`,
        );
      }
    },
    [notify],
  );

  const addFiles = async () => {
    try {
      const paths = await api.pickFiles();
      if (paths.length === 0) return;
      setBusy(true);
      const report = await api.addFiles(paths);
      await api.indexRoots();
      await load();
      onChanged();
      reportGrants(report.added.length, report.skipped, 'Files approved');
    } catch (e) {
      setError(api.errorText(e));
    } finally {
      setBusy(false);
    }
  };

  const chooseFolders = async () => {
    try {
      const paths = await api.pickFolders();
      if (paths.length === 0) return;
      setFolderDraft(paths);
      setRecursive(true);
    } catch (e) {
      setError(api.errorText(e));
    }
  };

  const commitFolders = async () => {
    if (!folderDraft) return;
    setBusy(true);
    let added = 0;
    const skipped: { path: string; reason: string }[] = [];
    try {
      for (const path of folderDraft) {
        const report = await api.addFolder(path, recursive);
        added += report.added.length;
        skipped.push(...report.skipped);
      }
      await api.indexRoots();
      await load();
      onChanged();
      reportGrants(added, skipped, recursive ? 'Folders approved (with nested folders)' : 'Folders approved');
    } catch (e) {
      setError(api.errorText(e));
    } finally {
      setBusy(false);
      setFolderDraft(null);
    }
  };

  const changeAccess = async (root: Root, mode: 'VIEW' | 'EDIT') => {
    if (root.access_mode === mode) return;
    if (mode === 'VIEW') {
      setConfirmAccess({ root, mode });
      return;
    }
    try {
      setBusy(true);
      await api.setRootAccess(root.root_id, mode);
      await load();
      onChanged();
      notify(`${root.name} can now be edited from a trusted device`, 'success');
    } catch (e) {
      setError(api.errorText(e));
    } finally {
      setBusy(false);
    }
  };

  const applyAccess = async () => {
    if (!confirmAccess) return;
    try {
      setBusy(true);
      await api.setRootAccess(confirmAccess.root.root_id, 'VIEW');
      await load();
      onChanged();
      notify(`${confirmAccess.root.name} is now View only`, 'success');
    } catch (e) {
      setError(api.errorText(e));
    } finally {
      setBusy(false);
      setConfirmAccess(null);
    }
  };

  const togglePause = async (root: Root) => {
    try {
      setBusy(true);
      await api.setRootPaused(root.root_id, !root.paused);
      await load();
      onChanged();
      notify(
        root.paused
          ? `${root.name} is available to trusted devices again`
          : `${root.name} is paused — the phone cannot read it until you resume`,
        root.paused ? 'success' : 'warning',
      );
    } catch (e) {
      setError(api.errorText(e));
    } finally {
      setBusy(false);
    }
  };

  const removeSelected = async (ids: string[]) => {
    try {
      setBusy(true);
      await api.removeRoots(ids);
      setConfirmRemove(null);
      setSelected(new Set());
      if (deviceRoot && ids.includes(deviceRoot.root_id)) setDeviceRoot(null);
      await load();
      onChanged();
      notify(
        ids.length === 1
          ? 'Access removed. Nothing was deleted from disk.'
          : `${ids.length} approvals removed. Nothing was deleted from disk.`,
        'success',
      );
    } catch (e) {
      setError(api.errorText(e));
    } finally {
      setBusy(false);
    }
  };

  const bulkAccess = async (mode: 'VIEW' | 'EDIT') => {
    const targets = roots.filter((root) => selected.has(root.root_id) && root.access_mode !== mode);
    if (targets.length === 0) {
      notify(`Already ${mode === 'VIEW' ? 'View only' : 'View and edit'}`, 'warning');
      return;
    }
    try {
      setBusy(true);
      for (const root of targets) await api.setRootAccess(root.root_id, mode);
      await load();
      onChanged();
      notify(
        `${targets.length} ${targets.length === 1 ? 'resource is' : 'resources are'} now ${
          mode === 'VIEW' ? 'View only' : 'editable'
        }`,
        'success',
      );
    } catch (e) {
      setError(api.errorText(e));
    } finally {
      setBusy(false);
    }
  };

  const openDevices = async (root: Root) => {
    setDeviceRoot(root);
    setDevices(null);
    try {
      setDevices(await api.listResourceDevices(root.root_id));
    } catch (e) {
      setError(api.errorText(e));
      setDevices([]);
    }
  };

  const toggleDevice = async (device: ResourceDevice) => {
    if (!deviceRoot) return;
    try {
      await api.setResourceDevice(deviceRoot.root_id, device.device_id, !device.allowed);
      setDevices((current) =>
        current?.map((item) =>
          item.device_id === device.device_id ? { ...item, allowed: !item.allowed } : item,
        ) ?? current,
      );
      notify(
        device.allowed
          ? `${device.name} can no longer read ${deviceRoot.name}`
          : `${device.name} can read ${deviceRoot.name} again`,
        device.allowed ? 'warning' : 'success',
      );
    } catch (e) {
      setError(api.errorText(e));
    }
  };

  const toggleSelected = (id: string) => {
    setSelected((current) => {
      const next = new Set(current);
      if (next.has(id)) next.delete(id);
      else next.add(id);
      return next;
    });
  };

  const visible = useMemo(() => {
    const needle = query.trim().toLowerCase();
    return roots.filter((root) => {
      if (needle && !`${root.name} ${root.path}`.toLowerCase().includes(needle)) return false;
      if (filter === 'folder' && root.kind !== 'folder') return false;
      if (filter === 'file' && root.kind !== 'file') return false;
      if (filter === 'view' && root.access_mode !== 'VIEW') return false;
      if (filter === 'paused' && !root.paused) return false;
      if (filter === 'missing' && !root.missing) return false;
      return true;
    });
  }, [roots, query, filter]);

  const folders = visible.filter((root) => root.kind === 'folder');
  const files = visible.filter((root) => root.kind === 'file');
  const storageTotal = stats
    ? Math.max(1, stats.total_bytes + stats.backups_bytes + stats.db_bytes)
    : 1;
  const allVisibleSelected = visible.length > 0 && visible.every((root) => selected.has(root.root_id));

  const renderRow = (root: Root) => {
    const state = availability(root);
    return (
      <div key={root.root_id} className="approved-row">
        <button
          className={`select-dot ${selected.has(root.root_id) ? 'is-on' : ''}`}
          aria-pressed={selected.has(root.root_id)}
          aria-label={`${selected.has(root.root_id) ? 'Deselect' : 'Select'} ${root.name}`}
          onClick={() => toggleSelected(root.root_id)}
        >
          {selected.has(root.root_id) ? <Icon name="check" size={12} strokeWidth={2.4} /> : null}
        </button>
        <span className={`icon-box ${root.kind === 'folder' ? 'folder' : 'file'}`}>
          <Icon name={root.kind === 'folder' ? 'folder' : 'file'} size={16} />
        </span>
        <span className="item-main">
          <span className="item-title">
            {root.name}
            <span className="approved-badges">
              <Badge tone={state.tone}>{state.label}</Badge>
              {root.kind === 'file' ? <Badge>Single file</Badge> : null}
            </span>
          </span>
          <span className="item-sub mono">{root.path}</span>
          <span className="item-sub">{detailLine(root)}</span>
        </span>
        <span className="approved-actions">
          <label className="access-field">
            <span className="sr-only">Access for {root.name}</span>
            <select
              className="access-select"
              value={root.access_mode}
              disabled={busy}
              onChange={(event) => void changeAccess(root, event.target.value as 'VIEW' | 'EDIT')}
            >
              <option value="EDIT">View and edit</option>
              <option value="VIEW">View only</option>
            </select>
          </label>
          <button
            className="btn btn-sm btn-ghost"
            onClick={() => void togglePause(root)}
            disabled={busy}
            title={root.paused ? 'Resume access' : 'Pause access without removing the approval'}
          >
            {root.paused ? 'Resume' : 'Pause'}
          </button>
          <button
            className="btn btn-sm btn-ghost"
            onClick={() => void openDevices(root)}
            disabled={busy}
            title="Choose which trusted devices can read this resource"
          >
            Devices
          </button>
          <button
            className="btn btn-sm btn-ghost"
            onClick={() => setConfirmRemove([root.root_id])}
            disabled={busy}
          >
            Remove
          </button>
        </span>
      </div>
    );
  };

  return (
    <div className="page flat-sections">
      <div className="page-head">
        <div>
          <h1>Settings</h1>
          <p className="subtitle">
            What this PC shares, who may open it, and whether a device can send edits back.
          </p>
        </div>
        <div className="row">
          <button className="btn" onClick={() => void addFiles()} disabled={busy}>
            <Icon name="file" size={15} />
            Add files
          </button>
          <button className="btn btn-primary" onClick={() => void chooseFolders()} disabled={busy}>
            <Icon name="folder" size={15} />
            Add folders
          </button>
        </div>
      </div>

      {error ? (
        <div style={{ marginBottom: 14 }}>
          <Banner
            tone="warning"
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

      <div className="stack">
        <section className="card">
          <div className="card-pad" style={{ paddingBottom: 10 }}>
            <div className="section-head" style={{ marginBottom: 8 }}>
              <div>
                <h2>Approved content</h2>
                <div className="small faint">
                  Files and folders are read in place. A single file never exposes its folder or its
                  siblings.
                </div>
              </div>
              <Badge tone="neutral">
                {folders.length > 0 && files.length > 0
                  ? `${plural(folders.length, 'folder')} · ${plural(files.length, 'file')}`
                  : folders.length > 0
                    ? plural(folders.length, 'folder')
                    : plural(files.length, 'file')}
              </Badge>
            </div>

            <div className="approved-toolbar">
              <label className="search grow">
                <span className="sr-only">Search approved content</span>
                <Icon name="search" size={15} />
                <input
                  className="field"
                  type="search"
                  value={query}
                  onChange={(event) => setQuery(event.target.value)}
                  placeholder="Search approved content"
                />
              </label>
              <select
                className="filter-select"
                aria-label="Filter approved content"
                value={filter}
                onChange={(event) => setFilter(event.target.value as AccessFilter)}
              >
                <option value="all">All approved content</option>
                <option value="folder">Folders</option>
                <option value="file">Files</option>
                <option value="view">View only</option>
                <option value="paused">Paused</option>
                <option value="missing">Missing</option>
              </select>
              <div className="segmented" role="group" aria-label="Filter approved content">
                {(
                  [
                    ['all', 'All'],
                    ['folder', 'Folders'],
                    ['file', 'Files'],
                    ['view', 'View only'],
                    ['paused', 'Paused'],
                    ['missing', 'Missing'],
                  ] as const
                ).map(([id, label]) => (
                  <button key={id} aria-pressed={filter === id} onClick={() => setFilter(id)}>
                    {label}
                  </button>
                ))}
              </div>
            </div>

            {selected.size > 0 ? (
              <div className="bulk-bar">
                <strong>{selected.size} selected</strong>
                <span className="small faint">Bulk changes apply only to what you selected.</span>
                <div className="spacer" />
                <button className="btn btn-sm" onClick={() => void bulkAccess('VIEW')} disabled={busy}>
                  View only
                </button>
                <button className="btn btn-sm" onClick={() => void bulkAccess('EDIT')} disabled={busy}>
                  View and edit
                </button>
                <button
                  className="btn btn-sm btn-danger"
                  onClick={() => setConfirmRemove([...selected])}
                  disabled={busy}
                >
                  Remove
                </button>
                <button className="btn btn-sm btn-ghost" onClick={() => setSelected(new Set())}>
                  Clear
                </button>
              </div>
            ) : null}
          </div>

          {roots.length === 0 ? (
            <Empty
              icon="folder"
              title="Nothing approved yet"
              action={
                <div className="row">
                  <button className="btn btn-sm" onClick={() => void addFiles()}>
                    Add files
                  </button>
                  <button className="btn btn-sm" onClick={() => void chooseFolders()}>
                    Add folders
                  </button>
                </div>
              }
            >
              Add whole folders, individual documents, or both. The phone sees only what you approve
              here.
            </Empty>
          ) : visible.length === 0 ? (
            <Empty icon="search" title="Nothing matches" compact>
              Clear the search or choose a different filter. Nothing was removed.
            </Empty>
          ) : (
            <div className="approved-list">
              {folders.length > 0 ? (
                <div className="approved-group">
                  <div className="approved-group-head">
                    <span className="eyebrow">Folders</span>
                    <button
                      className="btn btn-sm btn-ghost"
                      onClick={() =>
                        setSelected(
                          allVisibleSelected ? new Set() : new Set(visible.map((r) => r.root_id)),
                        )
                      }
                    >
                      {allVisibleSelected ? 'Clear selection' : 'Select all'}
                    </button>
                  </div>
                  {folders.map(renderRow)}
                </div>
              ) : null}
              {files.length > 0 ? (
                <div className="approved-group">
                  <div className="approved-group-head">
                    <span className="eyebrow">Individual files</span>
                    <span className="small faint">
                      Each file is authorized on its own; the rest of its folder is not.
                    </span>
                  </div>
                  {files.map(renderRow)}
                </div>
              ) : null}
            </div>
          )}
        </section>

        <AppearanceCard mode={appearance} onChange={chooseAppearance} />

        <AvailabilityCard notify={notify} />

        <section className="card card-pad" aria-label="Diagnostics">
          <div className="section-head">
            <div>
              <h2>Diagnostics</h2>
              <div className="small faint">Local evidence you choose to share.</div>
            </div>
          </div>
          <div className="small muted" style={{ lineHeight: 1.55 }}>
            Export a plain-text support report with recent host events, workspace counts, backup state,
            server routes and version information. It never includes document contents, file listings,
            device tokens, private keys or pairing codes. Text that looks like a user path is redacted;
            the PC name and network routes remain because connectivity cannot be diagnosed without them.
          </div>
          <div className="row" style={{ marginTop: 12 }}>
            <button className="btn btn-sm" onClick={() => void exportDiagnosticsFile()} disabled={diagnosticsBusy}>
              {diagnosticsBusy ? 'Exporting…' : 'Export diagnostics…'}
            </button>
          </div>
          {diagnosticsOutcome ? (
            <div className="small muted" style={{ marginTop: 10, overflowWrap: 'anywhere' }}>{diagnosticsOutcome}</div>
          ) : null}
          {diagnosticsProblem ? (
            <div className="small" style={{ color: 'var(--danger)', marginTop: 10, overflowWrap: 'anywhere' }}>{diagnosticsProblem}</div>
          ) : null}
          <div className="small faint" style={{ marginTop: 10 }}>
            Nothing is sent automatically. Open the report and review it before sending it to anyone.
          </div>
        </section>

        <section className="card card-pad">
          <div className="section-head">
            <div>
              <h2>Backup and recovery</h2>
              <div className="small faint">Portable, verified, and never destructive.</div>
            </div>
          </div>
          <div className="small muted" style={{ lineHeight: 1.55 }}>
            A workspace backup contains the index, version history and a verified copy of every
            current shared document. It is not encrypted: keep it on a private drive. Restoring
            metadata never moves or deletes live documents; document copies are recovered explicitly
            into a fresh folder. Backups must live outside approved folders, so a later scan cannot copy
            older backups into a newer one. The private host key is not exported, so devices pair again on a replacement PC.
          </div>
          <div style={{ marginTop: 14, paddingTop: 13, borderTop: '1px solid var(--line)' }}>
            <div className="row" style={{ justifyContent: 'space-between', alignItems: 'center', gap: 10 }}>
              <div>
                <h3 style={{ margin: 0 }}>Automatic backups</h3>
                <div className="small faint" style={{ marginTop: 3 }}>
                  Once a day, in a private folder outside every shared folder.
                </div>
              </div>
              {!autoBackup ? (
                <Badge>Checking…</Badge>
              ) : autoBackup.settings_error ? (
                <Badge tone="danger">Needs attention</Badge>
              ) : !autoBackup.directory ? (
                <Badge tone="warning">Not set up</Badge>
              ) : autoBackup.running ? (
                <Badge>Running now</Badge>
              ) : autoBackup.enabled ? (
                <Badge tone="success">On</Badge>
              ) : (
                <Badge tone="warning">Paused</Badge>
              )}
            </div>

            {!autoBackup ? (
              <div className="small faint" style={{ marginTop: 9 }}>Checking automatic backup settings…</div>
            ) : !autoBackup.directory ? (
              <>
                <p className="small muted" style={{ marginTop: 9, maxWidth: '68ch' }}>
                  Choose where DocWorkspace keeps its own rolling disaster-recovery copies. Only backups
                  made by this automatic system count toward retention; manual exports are never removed.
                </p>
                {autoBackup?.settings_error ? (
                  <div className="small" style={{ color: 'var(--danger)', marginTop: 8, overflowWrap: 'anywhere' }}>
                    {autoBackup.settings_error}. Choose the backup folder again to repair the local settings.
                  </div>
                ) : null}
                <button className="btn btn-primary btn-sm" onClick={() => void configureAutomaticBackup()} disabled={backupBusy}>
                  Set up automatic backups…
                </button>
              </>
            ) : (
              <>
                <dl className="detail-rows" style={{ marginTop: 10 }}>
                  <div className="detail-row">
                    <dt>Destination</dt>
                    <dd className="mono small" style={{ overflowWrap: 'anywhere' }}>{autoBackup.directory}</dd>
                  </div>
                  <div className="detail-row">
                    <dt>Latest backup</dt>
                    <dd>
                      {autoBackup.last_success_at
                        ? `${timeAgo(autoBackup.last_success_at)} · ${plural(autoBackup.documents, 'document')} · ${formatBytes(autoBackup.last_bytes)}`
                        : 'Not completed yet'}
                    </dd>
                  </div>
                  <div className="detail-row">
                    <dt>Next backup</dt>
                    <dd>
                      {autoBackup.running
                        ? 'Running now'
                        : autoBackup.enabled
                          ? autoBackup.next_due_at
                            ? formatTime(autoBackup.next_due_at)
                            : 'Soon'
                          : 'Paused'}
                    </dd>
                  </div>
                </dl>
                {autoBackup.settings_error ? (
                  <div className="small" style={{ color: 'var(--danger)', marginTop: 8, overflowWrap: 'anywhere' }}>
                    {autoBackup.settings_error}. Choose the backup folder again to repair the local settings.
                  </div>
                ) : null}
                {autoBackup.last_error ? (
                  <div className="small" style={{ color: 'var(--danger)', marginTop: 8, overflowWrap: 'anywhere' }}>
                    Last automatic backup failed{autoBackup.last_error_at ? ` ${timeAgo(autoBackup.last_error_at)}` : ''}: {autoBackup.last_error}
                  </div>
                ) : null}
                {autoBackup.last_warning ? (
                  <div className="small" style={{ color: 'var(--warning)', marginTop: 8, overflowWrap: 'anywhere' }}>
                    {autoBackup.last_warning}
                  </div>
                ) : null}
                {autoBackup.last_path ? (
                  <div className="small faint" style={{ marginTop: 8, overflowWrap: 'anywhere' }}>
                    Latest copy: <span className="mono">{autoBackup.last_path}</span>
                  </div>
                ) : null}
                <div className="row" style={{ marginTop: 11, flexWrap: 'wrap', alignItems: 'center' }}>
                  <button className="btn btn-sm" onClick={() => void runAutomaticBackupNow()} disabled={backupBusy || !autoBackup.enabled || autoBackup.running}>
                    {autoBackup.running ? 'Backing up…' : 'Back up now'}
                  </button>
                  <button className="btn btn-ghost btn-sm" onClick={() => void configureAutomaticBackup()} disabled={backupBusy}>
                    Change folder…
                  </button>
                  <button
                    className="btn btn-ghost btn-sm"
                    onClick={() => void toggleAutomaticBackup()}
                    disabled={backupBusy}
                    aria-pressed={autoBackup.enabled}
                  >
                    {autoBackup.enabled ? 'Pause future backups' : 'Resume automatic backups'}
                  </button>
                  <label className="small faint" style={{ display: 'inline-flex', alignItems: 'center', gap: 7 }}>
                    Keep
                    <select
                      className="access-select"
                      value={autoBackup.retention_count}
                      onChange={(event) => void changeAutomaticBackupRetention(Number(event.target.value))}
                      aria-label="Automatic backups to keep"
                      disabled={backupBusy}
                    >
                      {[1, 2, 3, 5, 7, 10].map((count) => (
                        <option key={count} value={count}>{count}</option>
                      ))}
                    </select>
                  </label>
                </div>
                <div className="small faint" style={{ marginTop: 8 }}>
                  Older automatic backups from this PC are removed only after a newer verified backup exists.
                </div>
              </>
            )}
          </div>

          <div className="row" style={{ marginTop: 12, flexWrap: 'wrap' }}>
            <button className="btn btn-sm" onClick={() => void exportWorkspaceBackup()} disabled={backupBusy}>
              {backupBusy ? 'Working…' : 'Export workspace backup'}
            </button>
            <button className="btn btn-ghost btn-sm" onClick={() => void chooseWorkspaceBackup()} disabled={backupBusy}>
              Restore from backup…
            </button>
          </div>
          {backupActivity ? <div className="small muted" style={{ marginTop: 10 }}>{backupActivity}</div> : null}
          {backupOutcome ? (
            <div className="small muted" style={{ marginTop: 10, overflowWrap: 'anywhere' }}>{backupOutcome}</div>
          ) : null}
          {backupProblem ? (
            <div className="small" style={{ color: 'var(--danger)', marginTop: 10, overflowWrap: 'anywhere' }}>{backupProblem}</div>
          ) : null}
          <div className="small faint" style={{ marginTop: 10 }}>
            Every document and revision is checked against its recorded hash while exporting and
            again before recovery. A damaged backup says so instead of restoring uncertainty.
          </div>
        </section>

        <div className="split">
          <section className="card card-pad">
            <div className="section-head">
              <h2>Space on this PC</h2>
              <span className="small faint">local only</span>
            </div>

            {!stats ? (
              <SkeletonRows rows={3} />
            ) : (
              <>
                <div className="row" style={{ justifyContent: 'space-between', marginBottom: 7 }}>
                  <span className="small muted">
                    {plural(stats.files, 'document')} · {formatBytes(stats.total_bytes)} in approved
                    locations
                  </span>
                </div>
                <div className="meter is-stacked" aria-hidden>
                  <span
                    className="seg-docs"
                    style={{
                      width: `${Math.max(2, (stats.total_bytes / storageTotal) * 100)}%`,
                    }}
                  />
                  <span
                    className="seg-backups"
                    style={{ width: `${(stats.backups_bytes / storageTotal) * 100}%` }}
                  />
                  <span className="seg-db" style={{ width: `${(stats.db_bytes / storageTotal) * 100}%` }} />
                </div>
                <div className="legend">
                  <span>
                    <i className="swatch seg-docs" aria-hidden />
                    Documents
                  </span>
                  <span>
                    <i className="swatch seg-backups" aria-hidden />
                    Backups
                  </span>
                  <span>
                    <i className="swatch seg-db" aria-hidden />
                    Index
                  </span>
                </div>
                <dl className="detail-rows" style={{ marginTop: 12 }}>
                  <div className="detail-row">
                    <dt>Documents</dt>
                    <dd>{formatBytes(stats.total_bytes)}</dd>
                  </div>
                  <div className="detail-row">
                    <dt>Version backups</dt>
                    <dd>
                      {formatBytes(stats.backups_bytes)} · {plural(stats.versions, 'revision')}
                    </dd>
                  </div>
                  <div className="detail-row">
                    <dt>Index database</dt>
                    <dd>{formatBytes(stats.db_bytes)}</dd>
                  </div>
                  <div className="detail-row">
                    <dt>Index safety copy</dt>
                    <dd>
                      {stats.index_snapshot_mtime
                        ? `${formatBytes(stats.index_snapshot_bytes)} · updated ${timeAgo(stats.index_snapshot_mtime)}`
                        : 'Not created yet'}
                    </dd>
                  </div>
                  <div className="detail-row">
                    <dt>Data folder</dt>
                    <dd className="mono small">{stats.data_dir}</dd>
                  </div>
                </dl>
                <div className="small faint" style={{ marginTop: 10 }}>
                  Up to 20 revisions are kept per document. Removing an approval never deletes a file
                  from disk.
                </div>
                {/* The one thing a person must not misunderstand here: revisions
                    live on the same disk as the files they protect. */}
                <div className="small faint" style={{ marginTop: 6 }}>
                  Revisions protect you from a bad edit. A rolling index safety copy can recover
                  shares, pairing and history after index corruption. Both stay on this PC, so a
                  lost disk still takes them with it.
                </div>
                <div className="small faint" style={{ marginTop: 10 }}>
                  Advanced: an index-only backup preserves shares, pairing and history metadata, but
                  neither version payload bytes nor document copies.
                </div>
                <div className="row" style={{ marginTop: 8, flexWrap: 'wrap' }}>
                  <button className="btn btn-ghost btn-sm" onClick={() => void exportIndexBackup()} disabled={backupBusy}>
                    Export index only
                  </button>
                  <button className="btn btn-ghost btn-sm" onClick={() => void chooseIndexRestore()} disabled={backupBusy}>
                    Restore index only…
                  </button>
                </div>
              </>
            )}
          </section>

          <section className="card card-pad">
            <div className="section-head">
              <h2>Security</h2>
              <Badge tone={host?.sealed ? 'success' : 'warning'}>
                {host?.sealed ? 'Key sealed' : 'Key on disk'}
              </Badge>
            </div>
            <div className="stack" style={{ gap: 9 }}>
              <div className="check-row">
                <span className="tick">
                  <Icon name="check" size={11} strokeWidth={2.4} />
                </span>
                <span>TLS 1.3 or 1.2 with a certificate your phone pins at pairing.</span>
              </div>
              <div className="check-row">
                <span className="tick">
                  <Icon name="check" size={11} strokeWidth={2.4} />
                </span>
                <span>Every request is scoped to an approved resource, with escapes refused.</span>
              </div>
              <div className="check-row">
                <span className="tick">
                  <Icon name="check" size={11} strokeWidth={2.4} />
                </span>
                <span>Writes go through a temp file, a flush, and an atomic replace.</span>
              </div>
              <div className="check-row">
                <span className="tick">
                  <Icon name="check" size={11} strokeWidth={2.4} />
                </span>
                <span>One revocable token per device, hashed at rest. No DocWorkspace cloud copy or account.</span>
              </div>
            </div>
            <div className="divider" />
            <button
              className="btn btn-ghost btn-sm"
              aria-expanded={showAdvanced}
              onClick={() => setShowAdvanced((v) => !v)}
            >
              {showAdvanced ? 'Hide technical details' : 'Show technical details'}
            </button>
            {showAdvanced ? (
              <dl className="kv reveal" style={{ marginTop: 12 }}>
                <dt>Host ID</dt>
                <dd className="mono">{host?.host_id ?? '—'}</dd>
                <dt>Protocol</dt>
                <dd className="mono">{host?.proto_version ?? '—'}</dd>
                <dt>Certificate</dt>
                <dd className="mono small">{host?.fingerprint ?? '—'}</dd>
                <dt>Address</dt>
                <dd className="mono">{host?.url ?? '—'}</dd>
              </dl>
            ) : null}
          </section>
        </div>

        <section className="card card-pad">
          <h2>About</h2>
          <dl className="detail-rows" style={{ marginTop: 8 }}>
            <div className="detail-row">
              <dt>App</dt>
              <dd>DocWorkspace · Windows host {host?.app_version ?? 'development build'}</dd>
            </div>
            <div className="detail-row">
              <dt>Companion</dt>
              <dd>DocWorkspace for Android · same pinned-certificate protocol</dd>
            </div>
            <div className="detail-row">
              <dt>Where files live</dt>
              <dd>Only in the resources approved above</dd>
            </div>
          </dl>
          <button
            className="btn btn-ghost btn-sm"
            aria-expanded={showLicenses}
            style={{ marginTop: 12 }}
            onClick={() => setShowLicenses((value) => !value)}
          >
            {showLicenses ? 'Hide font license' : 'Show font license'}
          </button>
          {showLicenses ? <pre className="license-text">{fontLicense}</pre> : null}
        </section>
      </div>

      {folderDraft ? (
        <div
          className="dialog-backdrop"
          role="presentation"
          onClick={() => {
            if (!busy) setFolderDraft(null);
          }}
        >
          <div
            className="dialog"
            role="dialog"
            aria-modal="true"
            aria-labelledby="folder-title"
            onClick={(event) => event.stopPropagation()}
          >
            <h2 id="folder-title">
              Add {folderDraft.length === 1 ? 'folder' : `${folderDraft.length} folders`}
            </h2>
            <p className="small muted">
              {folderDraft.length === 1 ? (
                <span className="mono">{folderDraft[0]}</span>
              ) : (
                <span className="mono">{folderDraft.map((p) => p.split(/[\\/]/).pop()).join(', ')}</span>
              )}
            </p>
            <label className="check-row" style={{ marginTop: 14, cursor: 'pointer' }}>
              <input
                type="checkbox"
                checked={recursive}
                onChange={(event) => setRecursive(event.target.checked)}
              />
              <span>
                <strong>Include nested folders</strong>
                <span className="small faint" style={{ display: 'block' }}>
                  {recursive
                    ? 'Every file in every subfolder is indexed and readable by trusted devices.'
                    : 'Only files directly inside the chosen folder are indexed.'}
                </span>
              </span>
            </label>
            <p className="small faint" style={{ marginTop: 12 }}>
              The parent folder, other drives and everything outside this choice stay unauthorized.
            </p>
            <div className="row" style={{ justifyContent: 'flex-end', marginTop: 18 }}>
              <button className="btn btn-ghost" onClick={() => setFolderDraft(null)} disabled={busy}>
                Cancel
              </button>
              <button className="btn btn-primary" onClick={() => void commitFolders()} disabled={busy}>
                {busy ? 'Indexing…' : 'Approve'}
              </button>
            </div>
          </div>
        </div>
      ) : null}

      {confirmRemove ? (
        <div
          className="dialog-backdrop"
          role="presentation"
          onClick={() => {
            if (!busy) setConfirmRemove(null);
          }}
        >
          <div
            className="dialog"
            role="alertdialog"
            aria-modal="true"
            aria-labelledby="remove-title"
            onClick={(event) => event.stopPropagation()}
          >
            <h2 id="remove-title">
              Remove {confirmRemove.length === 1 ? 'this approval' : `${confirmRemove.length} approvals`}?
            </h2>
            <p className="small muted">
              Trusted devices will no longer see this content on the phone. Files on this PC are not
              deleted, and locally kept drafts stay on the phone until you remove them.
            </p>
            <div className="row" style={{ justifyContent: 'flex-end', marginTop: 18 }}>
              <button className="btn btn-ghost" onClick={() => setConfirmRemove(null)} disabled={busy}>
                Keep access
              </button>
              <button className="btn btn-danger" onClick={() => void removeSelected(confirmRemove)} disabled={busy}>
                {busy ? 'Removing…' : 'Remove access'}
              </button>
            </div>
          </div>
        </div>
      ) : null}

      {confirmAccess ? (
        <div
          className="dialog-backdrop"
          role="presentation"
          onClick={() => {
            if (!busy) setConfirmAccess(null);
          }}
        >
          <div
            className="dialog"
            role="alertdialog"
            aria-modal="true"
            aria-labelledby="access-title"
            onClick={(event) => event.stopPropagation()}
          >
            <h2 id="access-title">Switch “{confirmAccess.root.name}” to View only?</h2>
            <p className="small muted">
              Trusted devices can still open it, but the PC will refuse new edits. A draft already on
              the phone is preserved and marked as waiting; nothing is deleted.
            </p>
            <div className="row" style={{ justifyContent: 'flex-end', marginTop: 18 }}>
              <button className="btn btn-ghost" onClick={() => setConfirmAccess(null)} disabled={busy}>
                Cancel
              </button>
              <button className="btn btn-primary" onClick={() => void applyAccess()} disabled={busy}>
                {busy ? 'Applying…' : 'Make View only'}
              </button>
            </div>
          </div>
        </div>
      ) : null}

      {workspaceBackup ? (
        <Dialog
          title="Use this workspace backup?"
          onClose={() => setWorkspaceBackup(null)}
          actions={
            <>
              <button className="btn btn-ghost" onClick={() => setWorkspaceBackup(null)} disabled={backupBusy}>
                Cancel
              </button>
              <button className="btn btn-ghost" onClick={() => void extractWorkspaceDocuments()} disabled={backupBusy}>
                {backupBusy ? 'Working…' : 'Recover documents…'}
              </button>
              <button className="btn btn-primary" onClick={() => void stageWorkspaceRestore()} disabled={backupBusy}>
                {backupBusy ? 'Preparing…' : 'Prepare workspace restore'}
              </button>
            </>
          }
        >
          <dl className="detail-rows">
            <div className="detail-row">
              <dt>From</dt>
              <dd>{workspaceBackup.host_name}</dd>
            </div>
            <div className="detail-row">
              <dt>Created</dt>
              <dd>{workspaceBackup.created_at ? timeAgo(workspaceBackup.created_at) : 'Unknown'}</dd>
            </div>
            <div className="detail-row">
              <dt>Documents</dt>
              <dd>
                {plural(workspaceBackup.documents, 'document')} · {formatBytes(workspaceBackup.document_bytes)}
              </dd>
            </div>
            <div className="detail-row">
              <dt>Version history</dt>
              <dd>
                {plural(workspaceBackup.versions, 'revision')} · {formatBytes(workspaceBackup.version_bytes)}
              </dd>
            </div>
          </dl>
          <p className="small muted" style={{ marginTop: 12 }}>
            Recover documents copies the backed-up current files into a fresh folder you choose;
            nothing is overwritten. Prepare workspace restore stages shares, pairing metadata and
            version history for the next start, preserving the current index and backups first. On a replacement PC, devices pair again because the private host key is not exported.
          </p>
          <p className="mono small" style={{ overflowWrap: 'anywhere' }}>{workspaceBackup.path}</p>
        </Dialog>
      ) : null}

      {restoreCandidate ? (
        <Dialog
          title="Restore this index backup?"
          onClose={() => setRestoreCandidate(null)}
          actions={
            <>
              <button className="btn btn-ghost" onClick={() => setRestoreCandidate(null)} disabled={backupBusy}>
                Cancel
              </button>
              <button className="btn btn-primary" onClick={() => void stageIndexRestore()} disabled={backupBusy}>
                {backupBusy ? 'Preparing…' : 'Prepare restore'}
              </button>
            </>
          }
        >
          <p className="small muted">
            The backup is checked before use, then applied the next time DocWorkspace starts. The
            current index is preserved first. Documents are not moved or deleted.
          </p>
          <p className="mono small" style={{ overflowWrap: 'anywhere' }}>{restoreCandidate}</p>
        </Dialog>
      ) : null}

      {deviceRoot ? (
        <div
          className="dialog-backdrop"
          role="presentation"
          onClick={() => {
            setDeviceRoot(null);
          }}
        >
          <div
            className="dialog"
            role="dialog"
            aria-modal="true"
            aria-labelledby="devices-title"
            onClick={(event) => event.stopPropagation()}
          >
            <h2 id="devices-title">Devices that can read “{deviceRoot.name}”</h2>
            <p className="small muted">
              Every paired device starts with access. Turn one off to block it without revoking the
              pairing.
            </p>
            {devices === null ? (
              <SkeletonRows rows={2} />
            ) : devices.length === 0 ? (
              <p className="small faint" style={{ marginTop: 12 }}>
                No devices are paired yet. Pair a phone from Devices to grant access.
              </p>
            ) : (
              <div className="list" style={{ marginTop: 10 }}>
                {devices.map((device) => (
                  <div key={device.device_id} className="list-item" style={{ cursor: 'default' }}>
                    <span className="item-main">
                      <span className="item-title">
                        {device.name}
                        {device.revoked ? <Badge tone="danger">Revoked</Badge> : null}
                      </span>
                      <span className="item-sub">
                        {device.allowed ? 'Can read this resource' : 'Blocked for this resource'}
                      </span>
                    </span>
                    <button
                      className="btn btn-sm"
                      disabled={device.revoked}
                      onClick={() => void toggleDevice(device)}
                    >
                      {device.allowed ? 'Block' : 'Allow'}
                    </button>
                  </div>
                ))}
              </div>
            )}
            <div className="row" style={{ justifyContent: 'flex-end', marginTop: 16 }}>
              <button className="btn" onClick={() => setDeviceRoot(null)}>
                Done
              </button>
            </div>
          </div>
        </div>
      ) : null}
    </div>
  );
}
