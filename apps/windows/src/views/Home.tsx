import { useCallback, useEffect, useState } from 'react';
import * as api from '../api';
import { Banner, DocumentCard, Empty, Icon, ProgressBar, SkeletonRows } from '../components';
import { formatBytes, plural, timeAgo } from '../format';
import { setupComplete, setupSteps } from '../navigation';
import type { HostInfo, RecentFile, Tab, WorkspaceStats } from '../types';

interface Props {
  host: HostInfo | null;
  stats: WorkspaceStats | null;
  deviceCount: number | null;
  onNavigate: (tab: Tab) => void;
  onOpenFile: (fileId: string) => void;
}

/**
 * The desktop answer to "is the workspace healthy, and what do I do next?".
 * Pairing and file work stay in their own sections; this page only surfaces
 * real counts, real setup gaps and documents that actually changed.
 */
export function Home({ host, stats, deviceCount, onNavigate, onOpenFile }: Props) {
  const [recent, setRecent] = useState<RecentFile[] | null>(null);
  const [recentError, setRecentError] = useState<string | null>(null);

  const loadRecent = useCallback(async () => {
    try {
      setRecent(await api.recentFiles(6));
      setRecentError(null);
    } catch (e) {
      setRecentError(api.errorText(e));
    }
  }, []);

  useEffect(() => {
    void loadRecent();
  }, [loadRecent, stats?.files, stats?.roots]);

  const serving = Boolean(host && host.port > 0);
  const hostName = host?.host_name || 'This PC';
  const roots = stats?.roots ?? 0;
  const files = stats?.files ?? 0;
  const conflicts = stats?.conflicts ?? 0;
  const pending = stats?.pending_ops ?? 0;
  const steps = setupSteps({ roots, devices: deviceCount, files });
  const complete = setupComplete(steps);
  const done = steps.filter((step) => step.done).length;

  return (
    <div className="page">
      <div className="page-head">
        <div>
          <h1>Overview</h1>
          <p className="subtitle">
            {complete
              ? 'Your PC is the workspace. Phones you approve can open these documents from your local network.'
              : 'Three small steps turn this PC into a workspace your phone can use.'}
          </p>
        </div>
        <button className="btn btn-primary" onClick={() => onNavigate('browse')}>
          <Icon name="files" size={16} />
          Open Files
        </button>
      </div>

      <section className="card home-hero">
        <div className="home-status">
          <span className={`dot ${serving ? '' : 'offline'}`} aria-hidden />
          <div className="grow">
            <h2>{serving ? `${hostName} is ready` : 'Starting the local server'}</h2>
            <p className="muted">
              {serving
                ? `Sharing over Wi-Fi at ${host?.url.replace('https://', '')}. Nothing leaves your network.`
                : 'DocWorkspace is opening its secure local server. Pairing and file access appear as soon as it listens.'}
            </p>
          </div>
        </div>

        <div className="home-facts">
          <div className="home-fact">
            <strong>{stats ? roots : '—'}</strong>
            <span>{roots === 1 ? 'shared folder' : 'shared folders'}</span>
          </div>
          <div className="home-fact">
            <strong>{stats ? files : '—'}</strong>
            <span>{files === 1 ? 'document' : 'documents'}</span>
          </div>
          <div className="home-fact">
            <strong>{deviceCount === null ? '—' : deviceCount}</strong>
            <span>{deviceCount === 1 ? 'paired phone' : 'paired phones'}</span>
          </div>
          <div className="home-fact">
            <strong>{stats ? pending : '—'}</strong>
            <span>{pending === 1 ? 'change in flight' : 'changes in flight'}</span>
          </div>
        </div>

        <div className="row home-actions">
          <button className="btn" onClick={() => onNavigate('browse')}>
            <Icon name="folder" size={15} />
            {roots === 0 ? 'Share a folder' : 'Manage folders'}
          </button>
          <button className="btn" onClick={() => onNavigate('devices')}>
            <Icon name="devices" size={15} />
            {deviceCount ? 'Manage phones' : 'Pair a phone'}
          </button>
          <button className="btn btn-ghost" onClick={() => onNavigate('activity')}>
            <Icon name="activity" size={15} />
            Activity
          </button>
          {host?.url ? (
            <span className="home-address" title={host.fingerprint}>
              {host.url.replace('https://', '')}
            </span>
          ) : null}
        </div>
      </section>

      {conflicts > 0 ? (
        <div style={{ marginTop: 14 }}>
          <Banner
            tone="warning"
            actions={
              <button className="btn btn-sm" onClick={() => onNavigate('activity')}>
                Review
              </button>
            }
          >
            <strong>
              {plural(conflicts, 'document')} with two versions
            </strong>
            <p className="small">
              Both versions are safe. Activity shows what changed and lets you keep the one you want.
            </p>
          </Banner>
        </div>
      ) : null}

      {pending > 0 ? (
        <div style={{ marginTop: 14 }}>
          <Banner
            tone="neutral"
            actions={
              <button className="btn btn-sm" onClick={() => onNavigate('activity')}>
                View activity
              </button>
            }
          >
            <strong>{plural(pending, 'change')} still being written</strong>
            <p className="small">
              The phone waits for this PC to confirm each one. Nothing has been discarded.
            </p>
          </Banner>
        </div>
      ) : null}

      {!complete ? (
        <section className="card card-pad home-setup">
          <div className="home-setup-head">
            <div>
              <h2>Finish setting up</h2>
              <p className="small muted">
                {done} of {steps.length} done. You can leave and come back at any point.
              </p>
            </div>
            <div className="home-progress">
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

      <section className="card home-recent">
        <div className="section-head card-pad" style={{ paddingBottom: 6 }}>
          <div>
            <h2>Recently changed</h2>
            <div className="small faint">Documents indexed on this PC, newest first.</div>
          </div>
          <button className="btn btn-ghost btn-sm" onClick={() => onNavigate('browse')}>
            All files
          </button>
        </div>

        {recentError ? (
          <div className="card-pad">
            <Banner
              tone="danger"
              actions={
                <button className="btn btn-sm" onClick={() => void loadRecent()}>
                  Try again
                </button>
              }
            >
              <p>{recentError}</p>
            </Banner>
          </div>
        ) : recent === null ? (
          <div className="card-pad" style={{ paddingTop: 0 }}>
            <SkeletonRows rows={4} />
          </div>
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
          <div className="doc-cards">
            {recent.map((file) => (
              <DocumentCard
                key={file.file_id}
                name={file.name}
                path={`${file.root_name}${
                  file.rel_path.includes('/')
                    ? ` / ${file.rel_path.slice(0, file.rel_path.lastIndexOf('/'))}`
                    : ''
                }`}
                meta={
                  <>
                    <span>{formatBytes(file.size)}</span>
                    <span className="spacer" />
                    <span>{timeAgo(file.updated_at)}</span>
                  </>
                }
                onClick={() => onOpenFile(file.file_id)}
              />
            ))}
          </div>
        )}
      </section>

      <p className="small faint" style={{ marginTop: 16, paddingLeft: 4 }}>
        The PC holds the originals. Your phone keeps copies and sends edits back only when this
        computer confirms them.
      </p>
    </div>
  );
}
