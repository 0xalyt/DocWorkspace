import { useCallback, useEffect, useState } from 'react';
import * as api from '../api';
import { Badge, Banner, Empty, ErrorState, Icon, SkeletonRows } from '../components';
import { formatTime, timeAgo } from '../format';
import type { ActivityData, RecentOp } from '../types';

interface Props {
  onOpenFile: (fileId: string) => void;
  onChanged: () => void;
}

/** Plain language for the state the ledger recorded. */
function stateLabel(state: string): string {
  switch (state) {
    case 'INTENT_RECEIVED':
      return 'Received from the phone';
    case 'PREPARING':
      return 'Preparing to write';
    case 'APPLYING':
      return 'Writing to disk';
    case 'UNKNOWN_RECOVERY':
      return 'Outcome unconfirmed';
    default:
      return 'Waiting for the phone';
  }
}

/** Technical codes are for logs; this is what a person can act on. */
function reasonText(error: string | null | undefined): string | null {
  if (!error) return null;
  const known: Record<string, string> = {
    EXTERNAL_MODIFIED:
      'The file changed in another program while the phone was editing it. Both versions were kept.',
    DELETED_ON_HOST:
      'The file was deleted on this PC while the phone had edits. The phone copy was kept.',
    PERMISSION_DENIED:
      'Windows refused the write because the file is open or locked. Close the file and try again from the phone.',
    PATH_NOT_ALLOWED:
      'That destination is outside the approved share, so nothing was written.',
    NAME_TAKEN: 'A file with that name already exists. Nothing was overwritten.',
    INVALID_NAME: 'Windows does not allow that name. Nothing was written.',
    NOT_EDITABLE: 'This format cannot be edited here. Nothing was overwritten.',
    OP_ID_REUSED: 'The same change arrived twice. It was applied once.',
  };
  for (const [code, sentence] of Object.entries(known)) {
    if (error.includes(code)) return sentence;
  }
  return 'The write did not finish. Nothing was discarded, and the preserved copies are listed below this message.';
}

function outcome(op: RecentOp): { label: string; tone: 'success' | 'warning' | 'danger' } {
  if (op.state === 'COMMITTED') return { label: 'Saved to disk', tone: 'success' };
  if (op.state === 'CONFLICT') return { label: 'Conflict kept', tone: 'warning' };
  return { label: 'Refused', tone: 'danger' };
}

export function Activity({ onOpenFile, onChanged }: Props) {
  const [data, setData] = useState<ActivityData | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState<string | null>(null);

  const load = useCallback(async () => {
    try {
      setData(await api.activity());
      setError(null);
    } catch (e) {
      setError(api.errorText(e));
    }
  }, []);

  useEffect(() => {
    void load();
    const timer = window.setInterval(() => void load(), 8000);
    return () => window.clearInterval(timer);
  }, [load]);

  const acknowledge = async (id: string) => {
    setBusy(id);
    try {
      await api.acknowledgeConflict(id);
      await load();
      onChanged();
    } catch (e) {
      setError(api.errorText(e));
    } finally {
      setBusy(null);
    }
  };

  if (!data) {
    return (
      <div className="page flat-sections">
        <div className="page-head">
          <div>
            <h1>Activity</h1>
            <p className="subtitle">What is waiting, and what was kept aside.</p>
          </div>
        </div>
        <div className="card">
          {error ? (
            <div className="card-pad">
              <ErrorState title="Activity could not be read" onRetry={() => void load()}>
                {error}
              </ErrorState>
            </div>
          ) : (
            <SkeletonRows rows={4} />
          )}
        </div>
      </div>
    );
  }

  const recovery = data.recovery ?? {};
  const repaired =
    (recovery.completed ?? 0) + (recovery.rolled_back ?? 0) + (recovery.unknown ?? 0) > 0;
  const attention = data.conflicts.length + data.pending_ops.length;
  const recent = data.recent_ops ?? [];

  return (
    <div className="page flat-sections activity-page">
      <div className="page-head">
        <div>
          <h1>Activity</h1>
          <p className="subtitle">
            Every change from a phone, with the document, the device and the result.
          </p>
        </div>
        <div className="row">
          <Badge tone={attention > 0 ? 'warning' : 'success'}>
            {attention > 0 ? `${attention} needing attention` : 'Nothing waiting'}
          </Badge>
          <button className="btn" onClick={() => void load()}>
            <Icon name="refresh" size={15} />
            Refresh
          </button>
        </div>
      </div>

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

      <div className="split">
        <section className="card card-pad">
          <div className="section-head">
            <div>
              <h2>Needs review</h2>
              <div className="small faint">
                Both versions exist. Nothing was merged or overwritten.
              </div>
            </div>
            <Badge tone={data.conflicts.length ? 'warning' : 'success'}>
              {data.conflicts.length ? `${data.conflicts.length} open` : 'Clear'}
            </Badge>
          </div>

          {data.conflicts.length === 0 ? (
            <Empty compact icon="check" title="All clear">
              Edits from your phone and from this PC agree.
            </Empty>
          ) : (
            <div className="timeline">
              {data.conflicts.map((conflict) => (
                <div key={conflict.id} className="tl-item">
                  <span className="tl-dot warn">
                    <Icon name="alert" size={13} />
                  </span>
                  <div style={{ minWidth: 0 }}>
                    <div className="tl-title">{conflict.file_name ?? 'Unknown document'}</div>
                    <div className="tl-sub">
                      From <strong>{conflict.device_name}</strong>
                      {conflict.file_rel_path && conflict.file_rel_path !== conflict.file_name
                        ? ` · ${conflict.file_rel_path}`
                        : ''}
                    </div>
                    <div className="tl-sub">
                      {reasonText(conflict.reason) ??
                        'Edited from an older revision. Both versions were kept.'}
                    </div>
                    <div className="tl-sub">
                      Your version was kept as{' '}
                      <span className="mono">{conflict.conflict_name ?? 'a separate copy'}</span>.
                    </div>
                    <div className="row" style={{ marginTop: 8 }}>
                      {conflict.conflict_file_id ? (
                        <button
                          className="btn btn-sm"
                          onClick={() => onOpenFile(conflict.conflict_file_id)}
                        >
                          Open my version
                        </button>
                      ) : null}
                      <button
                        className="btn btn-sm btn-ghost"
                        disabled={busy === conflict.id}
                        onClick={() => void acknowledge(conflict.id)}
                      >
                        {busy === conflict.id ? 'Saving…' : 'Mark reviewed'}
                      </button>
                    </div>
                  </div>
                  <span className="tl-meta" title={formatTime(conflict.created_at)}>
                    {timeAgo(conflict.created_at)}
                  </span>
                </div>
              ))}
            </div>
          )}
        </section>

        <section className="card card-pad">
          <div className="section-head">
            <div>
              <h2>In flight</h2>
              <div className="small faint">A write leaves this list only with a proven result.</div>
            </div>
            <Badge tone={data.pending_ops.length ? 'accent' : 'neutral'}>
              {data.pending_ops.length}
            </Badge>
          </div>

          {data.pending_ops.length === 0 ? (
            <Empty compact icon="check" title="Nothing queued">
              Every write reached a final state.
            </Empty>
          ) : (
            <div className="timeline">
              {data.pending_ops.map((op) => {
                const reason = reasonText(op.error);
                return (
                  <div key={op.op_id} className="tl-item">
                    <span className="tl-dot accent">
                      <Icon name="clock" size={13} />
                    </span>
                    <div style={{ minWidth: 0 }}>
                      <div className="tl-title">{op.file_name ?? 'A document'}</div>
                      <div className="tl-sub">
                        {op.rel_path ?? 'Location unavailable'} · from{' '}
                        <strong>{op.device_name}</strong>
                      </div>
                      <div className="tl-sub">
                        {stateLabel(op.state)} · started {formatTime(op.created_at)} · based on
                        revision {op.base_rev}
                      </div>
                      {reason ? <div className="tl-sub warn-text">{reason}</div> : null}
                      {op.state === 'UNKNOWN_RECOVERY' ? (
                        <button
                          className="btn btn-sm"
                          style={{ marginTop: 8 }}
                          onClick={async () => {
                            await api.resolveUnknownOp(op.op_id);
                            await load();
                            onChanged();
                          }}
                        >
                          Keep the version on disk
                        </button>
                      ) : null}
                    </div>
                    <span className="tl-meta" title={`Support reference ${op.op_id}`}>
                      {timeAgo(op.created_at)}
                    </span>
                  </div>
                );
              })}
            </div>
          )}
        </section>
      </div>

      <section className="card card-pad" style={{ marginTop: 14 }}>
        <div className="section-head">
          <div>
            <h2>Recent changes</h2>
            <div className="small faint">
              Completed writes, newest first. Only changes a phone initiated appear here.
            </div>
          </div>
          <Badge>{recent.length}</Badge>
        </div>

        {recent.length === 0 ? (
          <Empty compact icon="clock" title="No completed changes yet">
            Once a phone saves a document, its result appears here.
          </Empty>
        ) : (
          <div className="timeline">
            {recent.map((op) => {
              const result = outcome(op);
              return (
                <div key={op.op_id} className="tl-item">
                  <span className={`tl-dot ${result.tone === 'success' ? 'ok' : 'warn'}`}>
                    <Icon name={result.tone === 'success' ? 'check' : 'alert'} size={13} />
                  </span>
                  <div style={{ minWidth: 0 }}>
                    <div className="tl-title">{op.file_name ?? 'Unknown document'}</div>
                    <div className="tl-sub">
                      {op.root_name ?? 'Shared folder'}
                      {op.rel_path ? ` / ${op.rel_path}` : ''} · from{' '}
                      <strong>{op.device_name}</strong>
                    </div>
                    {reasonText(op.error) ? (
                      <div className="tl-sub warn-text">{reasonText(op.error)}</div>
                    ) : null}
                  </div>
                  <div className="activity-end">
                    <Badge tone={result.tone}>{result.label}</Badge>
                    <span className="tl-meta" title={formatTime(op.updated_at)}>
                      {timeAgo(op.updated_at)}
                    </span>
                  </div>
                </div>
              );
            })}
          </div>
        )}
      </section>

      <section className="card card-pad" style={{ marginTop: 14 }}>
        <div className="section-head">
          <div>
            <h2>Startup check</h2>
            <div className="small faint">
              Every write is preceded by a durable note and a backup of the previous bytes.
            </div>
          </div>
          <Badge tone={repaired ? 'accent' : 'success'}>
            {repaired ? 'Repaired this session' : 'Nothing to repair'}
          </Badge>
        </div>
        <dl className="detail-rows">
          <div className="detail-row">
            <dt>Interrupted writes completed</dt>
            <dd>{recovery.completed ?? 0}</dd>
          </div>
          <div className="detail-row">
            <dt>Unapplied intents cleared</dt>
            <dd>{recovery.rolled_back ?? 0}</dd>
          </div>
          <div className="detail-row">
            <dt>Outcomes needing review</dt>
            <dd>{recovery.unknown ?? 0} — never guessed</dd>
          </div>
          <div className="detail-row">
            <dt>Temporary files removed</dt>
            <dd>{recovery.temp_files_removed ?? 0}</dd>
          </div>
        </dl>
        {recovery.notes && recovery.notes.length ? (
          <div className="stack" style={{ gap: 6, marginTop: 10 }}>
            {recovery.notes.map((note) => (
              <div key={note} className="small faint mono">
                {note}
              </div>
            ))}
          </div>
        ) : null}
      </section>
    </div>
  );
}
