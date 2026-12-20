import { useCallback, useEffect, useState } from 'react';
import { QRCodeSVG } from 'qrcode.react';
import * as api from '../api';
import { Badge, Banner, Dialog, Empty, Icon, Spinner } from '../components';
import { routeKind, routeKindLabel, shortFingerprint, timeAgo } from '../format';
import type { Device, HostInfo, PairingSession, PowerState, RemoteAccessStatus, Root } from '../types';

interface Props {
  host: HostInfo | null;
}

/** What the last contact actually means, without overstating it. */
function connectionFor(device: Device): {
  label: string;
  tone: 'success' | 'warning' | 'neutral' | 'danger';
} {
  if (device.revoked) return { label: 'Access revoked', tone: 'danger' };
  if (!device.last_seen_at) return { label: 'Not connected yet', tone: 'neutral' };
  const age = Date.now() - device.last_seen_at;
  if (age < 2 * 60 * 1000) return { label: 'Connected now', tone: 'success' };
  if (age < 60 * 60 * 1000) return { label: 'Recently connected', tone: 'success' };
  if (age < 24 * 60 * 60 * 1000) return { label: 'Seen earlier today', tone: 'warning' };
  return { label: 'Not seen recently', tone: 'warning' };
}


function remotePresentation(status: RemoteAccessStatus | null): {
  badge: string;
  tone: 'success' | 'warning' | 'neutral';
  title: string;
  body: string;
} {
  if (!status) {
    return {
      badge: 'Checking setup',
      tone: 'neutral',
      title: 'Checking this PC',
      body: 'DocWorkspace is checking whether a private network route is already available.',
    };
  }
  switch (status.state) {
    case 'ready':
      return {
        badge: 'Private route available',
        tone: 'success',
        title: 'This PC has a private-network route',
        body:
          'The phone still needs the same private network. A successful pinned connection is the proof; the address alone is not.',
      };
    case 'sign_in':
      return {
        badge: 'Sign in needed',
        tone: 'warning',
        title: 'Tailscale needs sign-in',
        body:
          'Tailscale is installed but this PC is not signed in or the machine is not authorized. Open Tailscale on Windows and finish sign-in, then use the same tailnet on the phone.',
      };
    case 'start_tailscale':
      return {
        badge: 'Tailscale stopped',
        tone: 'warning',
        title: 'Start Tailscale',
        body:
          'Tailscale is installed but not running. Open it on Windows and connect; this checklist updates when the private address appears.',
      };
    case 'install_tailscale':
      return {
        badge: 'Not set up',
        tone: 'warning',
        title: 'Install a private network',
        body:
          'Local Wi-Fi pairing does not by itself make this PC reachable away from home. Tailscale is the simplest supported path: install it here and on the phone, then sign both into the same tailnet.',
      };
    default:
      return {
        badge: 'Setup unknown',
        tone: 'neutral',
        title: 'Remote access needs checking',
        body:
          'DocWorkspace could not inspect Tailscale. If it is installed, open it and connect; otherwise install it here and on the phone and sign both into the same tailnet.',
      };
  }
}


function privateNetworkLabel(status: RemoteAccessStatus | null): 'Tailscale' | 'WireGuard' | 'private network' {
  if (!status) return 'private network';
  const interfaceEvidence = status.overlay_routes.map((route) => route.interface.toLowerCase()).join(' ');
  const urlEvidence = status.overlay_routes.map((route) => route.url.toLowerCase()).join(' ');
  if (
    status.tailscale_ips.length > 0 ||
    interfaceEvidence.includes('tailscale') ||
    urlEvidence.includes('.ts.net') ||
    /https:\/\/100\.(6[4-9]|[7-9]\d|1[01]\d|12[0-7])\./.test(urlEvidence)
  ) {
    return 'Tailscale';
  }
  if (interfaceEvidence.includes('wireguard') || /(^|\s)wg/.test(interfaceEvidence)) return 'WireGuard';
  return 'private network';
}

/* Title badges carry the status. The full identity is only needed when
 * copying it for support, so it lives on the Copy button, not in the
 * reading path. */

export function Devices({ host }: Props) {
  const [session, setSession] = useState<PairingSession | null>(null);
  const [sessionBaseline, setSessionBaseline] = useState(0);
  const [devices, setDevices] = useState<Device[]>([]);
  const [roots, setRoots] = useState<Root[]>([]);
  const [error, setError] = useState<string | null>(null);
  const [creating, setCreating] = useState(false);
  const [now, setNow] = useState(Date.now());
  const [confirmRevoke, setConfirmRevoke] = useState<Device | null>(null);
  const [revoking, setRevoking] = useState(false);
  const [renaming, setRenaming] = useState<Device | null>(null);
  const [renameValue, setRenameValue] = useState('');
  const [renameError, setRenameError] = useState<string | null>(null);
  const [renameBusy, setRenameBusy] = useState(false);
  const [showDetails, setShowDetails] = useState(false);
  const [relay, setRelay] = useState<{ configured: boolean; address: string; source: string } | null>(null);
  const [relayDraft, setRelayDraft] = useState('');
  const [relayBusy, setRelayBusy] = useState(false);
  const [copied, setCopied] = useState('');
  const [remoteAccess, setRemoteAccess] = useState<RemoteAccessStatus | null>(null);
  const [remoteChecking, setRemoteChecking] = useState(false);
  const [showRemoteQr, setShowRemoteQr] = useState(false);
  const [power, setPower] = useState<PowerState | null>(null);
  const [autostart, setAutostart] = useState<boolean | null>(null);
  const [availabilityBusy, setAvailabilityBusy] = useState<'autostart' | 'power' | null>(null);
  const [openingTailscale, setOpeningTailscale] = useState(false);

  const openTailscale = async (url: string) => {
    try {
      await api.openTailscaleDownload(url);
    } catch {
      try {
        await navigator.clipboard.writeText(url);
        setError(`Windows would not open the browser. The official Tailscale download link was copied instead: ${url}`);
      } catch {
        setError(`Windows would not open the browser. Open this official Tailscale download link manually: ${url}`);
      }
    }
  };

  const openTailscaleUi = async () => {
    if (openingTailscale) return;
    setOpeningTailscale(true);
    try {
      await api.openTailscaleApp();
      window.setTimeout(() => void loadRemoteAccess(true), 1200);
    } catch (e) {
      setError(`Tailscale did not open: ${api.errorText(e)}`);
    } finally {
      setOpeningTailscale(false);
    }
  };

  const enableAutostart = async () => {
    if (availabilityBusy) return;
    setAvailabilityBusy('autostart');
    try {
      setAutostart(await api.setAutostart(true));
    } catch (e) {
      setError(api.errorText(e));
    } finally {
      setAvailabilityBusy(null);
    }
  };

  const enableKeepAwake = async () => {
    if (availabilityBusy) return;
    setAvailabilityBusy('power');
    try {
      setPower(await api.setKeepAwake(true));
    } catch (e) {
      setError(api.errorText(e));
    } finally {
      setAvailabilityBusy(null);
    }
  };

  const copy = async (value: string) => {
    try {
      await navigator.clipboard.writeText(value);
      setCopied(value);
      window.setTimeout(() => setCopied(''), 1600);
    } catch {
      setCopied('');
    }
  };

  /**
   * The host returns the whole list after a rename, so the row can never show a
   * name the host rejected and a stale poll cannot resurrect the old one.
   */
  const saveRename = async () => {
    if (!renaming || renameBusy) return;
    setRenameBusy(true);
    setRenameError(null);
    try {
      setDevices(await api.renameDevice(renaming.device_id, renameValue));
      setRenaming(null);
    } catch (e) {
      setRenameError(api.errorText(e));
    } finally {
      setRenameBusy(false);
    }
  };

  const loadDevices = useCallback(async () => {
    try {
      // Device rows name their authorized shares, so the IDs the host returns
      // are resolved against the user-facing names instead of being printed raw.
      const [nextDevices, nextRoots] = await Promise.all([api.listDevices(), api.listRoots()]);
      setDevices(nextDevices);
      setRoots(nextRoots);
    } catch (e) {
      setError(api.errorText(e));
    }
  }, []);

  const loadRemoteAccess = useCallback(async (showChecking = false) => {
    if (showChecking) setRemoteChecking(true);
    try {
      setRemoteAccess(await api.remoteAccessStatus());
    } catch {
      // The remote-access card must never make paired-device management look
      // broken; an unknown setup state is more truthful than an error banner.
      setRemoteAccess(null);
    }
    // The relay row is independent state: a failure here must not darken the
    // remote-access card, and the reverse is just as true.
    try {
      const status = await api.relayStatus();
      setRelay(status);
      setRelayDraft(status.address);
    } catch {
      setRelay(null);
    }
    if (showChecking) setRemoteChecking(false);
  }, []);

  useEffect(() => {
    void loadDevices();
    const timer = window.setInterval(() => void loadDevices(), 5000);
    return () => window.clearInterval(timer);
  }, [loadDevices]);

  useEffect(() => {
    void loadRemoteAccess();
    const timer = window.setInterval(() => void loadRemoteAccess(), 10_000);
    return () => window.clearInterval(timer);
  }, [loadRemoteAccess]);

  useEffect(() => {
    let cancelled = false;
    api.powerState()
      .then((state) => {
        if (!cancelled) setPower(state);
      })
      .catch(() => {
        if (!cancelled) setPower(null);
      });
    api.autostartEnabled()
      .then((enabled) => {
        if (!cancelled) setAutostart(enabled);
      })
      .catch(() => {
        if (!cancelled) setAutostart(null);
      });
    return () => {
      cancelled = true;
    };
  }, []);

  useEffect(() => {
    if (!session) return;
    const timer = window.setInterval(() => setNow(Date.now()), 1000);
    return () => window.clearInterval(timer);
  }, [session]);

  useEffect(() => {
    // A used code is done, not expiring: once the phone lands in the paired
    // list, keeping the code on screen offers something that no longer works.
    if (session && devices.length > sessionBaseline) setSession(null);
  }, [devices, session, sessionBaseline]);

  const startPairing = async () => {
    setCreating(true);
    setError(null);
    try {
      setSessionBaseline(devices.length);
      setSession(await api.createPairingSession());
      setNow(Date.now());
    } catch (e) {
      setError(api.errorText(e));
    } finally {
      setCreating(false);
    }
  };

  const revoke = async () => {
    if (!confirmRevoke) return;
    setRevoking(true);
    try {
      await api.revokeDevice(confirmRevoke.device_id);
      setConfirmRevoke(null);
      await loadDevices();
    } catch (e) {
      setError(api.errorText(e));
    } finally {
      setRevoking(false);
    }
  };

  const remaining = session ? Math.max(0, Math.floor((session.expires_at - now) / 1000)) : 0;
  const expired = session !== null && remaining === 0;
  const advertisedRoutes = host?.urls?.length ? host.urls : host?.url ? [host.url] : [];
  const routeInterfaces = new Map((host?.route_info ?? []).map((route) => [route.url, route.interface]));
  const kindOf = (url: string) => routeKind(url, routeInterfaces.get(url) ?? '');
  const privateRoutes = advertisedRoutes.filter((url) => kindOf(url) === 'private');
  const customRoutes = advertisedRoutes.filter((url) => kindOf(url) === 'custom');
  const active = devices.filter((d) => !d.revoked);
  const revoked = devices.filter((d) => d.revoked);
  const rootNames = new Map(roots.map((root) => [root.root_id, root.name]));
  const remote = remotePresentation(remoteAccess);
  const remoteNetwork = privateNetworkLabel(remoteAccess);
  const phoneNetworkInstruction = remoteNetwork === 'Tailscale'
    ? 'Install Tailscale on Android and sign in to the same tailnet.'
    : remoteNetwork === 'WireGuard'
      ? 'Connect Android to the same WireGuard network.'
      : 'Connect Android to the same private network.';
  const remoteRouteUrls = remoteAccess?.overlay_routes.map((route) => route.url) ?? privateRoutes;
  const recommendedRemoteRoute = remoteAccess?.recommended_route ?? remoteRouteUrls[0] ?? null;
  const displayedRemoteRoutes = [...remoteRouteUrls, ...customRoutes]
    .filter((url, index, all) => all.indexOf(url) === index);
  const pcAvailability = (() => {
    if (autostart === null || power === null) return 'Checking sign-in and sleep readiness…';
    const starts = autostart === true;
    const awake = power.supported && power.enabled;
    if (starts && awake) return 'Done — DocWorkspace starts at sign-in and this PC stays awake while it runs.';
    if (starts && !power.supported) return 'Starts at sign-in, but this system does not expose sleep control here.';
    if (starts) return 'Starts at sign-in, but sleep can still stop every route.';
    if (awake) return 'This PC stays awake now, but DocWorkspace still has to start after sign-in.';
    return 'Not ready — sleep, shutdown or sign-in can stop every route.';
  })();

  return (
    <div className="page flat-sections devices-page">
      <div className="page-head">
        <div>
          <h1>Devices</h1>
          <p className="subtitle">
            {active.length
              ? `${active.length} phone${active.length === 1 ? '' : 's'} paired with this PC.`
              : 'No phone paired yet. Pair one to browse these files from Android.'}
          </p>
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

      <div className="stack">
        {!host || host.port === 0 ? (
          <Banner tone="warning">
            <p>The local server is starting. Pairing becomes available as soon as it is listening.</p>
          </Banner>
        ) : null}

        {session ? (
          <section className="card card-pad">
            <div className="row" style={{ justifyContent: 'space-between', marginBottom: 14 }}>
              <div>
                <h2>Scan this with the Android app</h2>
                <div className="small faint">
                  Open DocWorkspace on the phone and tap “Open the scanner”.
                </div>
              </div>
              <Badge tone={expired ? 'warning' : 'success'}>
                {expired ? 'Expired' : `Expires in ${remaining}s`}
              </Badge>
            </div>

            <div className="qr-card">
              <div className="qr-frame" aria-label="Pairing QR code">
                {expired ? (
                  <div style={{ width: 208, height: 208, display: 'grid', placeItems: 'center' }}>
                    <button className="btn btn-sm" onClick={() => void startPairing()}>
                      Create a new code
                    </button>
                  </div>
                ) : (
                  <QRCodeSVG value={session.qr_payload} size={208} marginSize={1} level="L" />
                )}
              </div>

              {expired ? (
                <div className="stack" style={{ flex: 1, minWidth: 250, gap: 12 }}>
                  <div>
                    <div className="eyebrow">Code expired</div>
                    <p className="small faint" style={{ margin: '6px 0 0', maxWidth: '48ch' }}>
                      Pairing codes last five minutes. Create a new code when the phone is open on
                      the scanning screen; the old code is no longer accepted.
                    </p>
                  </div>
                  <div className="row">
                    <button className="btn btn-sm btn-ghost" onClick={() => setSession(null)}>
                      Hide
                    </button>
                  </div>
                </div>
              ) : (
              <div className="stack" style={{ flex: 1, minWidth: 250, gap: 12 }}>
                <div>
                  <div className="eyebrow">Or type this code</div>
                  <div className="code-display">{session.code}</div>
                </div>

                <div className="stack" style={{ gap: 8 }}>
                  <div className="check-row">
                    <span className="tick tick-step">1</span>
                    <span>Allow the camera on the phone.</span>
                  </div>
                  <div className="check-row">
                    <span className="tick tick-step">2</span>
                    <span>Point it at the code. Pairing completes on its own.</span>
                  </div>
                  <div className="check-row">
                    <span className="tick tick-step">3</span>
                    <span>The phone verifies this PC's fingerprint before pairing.</span>
                  </div>
                  {(session.urls?.length ?? 0) > 1 ? (
                    <div className="check-row">
                      <span className="tick tick-step">4</span>
                      <span>
                        This code carries {session.urls?.length} network addresses. The phone tries
                        them against the same pinned certificate, including a private-network
                        address when one is present.
                      </span>
                    </div>
                  ) : null}
                </div>

                <div className="row" style={{ marginTop: 2 }}>
                  <button className="btn btn-sm" onClick={() => void startPairing()}>
                    New code
                  </button>
                  <button className="btn btn-sm btn-ghost" onClick={() => setSession(null)}>
                    Hide
                  </button>
                </div>

                {/* Typing by hand needs all three values, so show them here
                    instead of hiding the fingerprint in Connection details. */}
                <details className="pair-hand">
                  <summary>Type it on the phone instead</summary>
                  <div className="pair-hand-body">
                    <div className="pair-hand-row">
                      <span className="pair-hand-label">Address</span>
                      <span className="mono pair-hand-value">
                        {session.url.replace('https://', '')}
                      </span>
                      <button
                        className="btn btn-sm btn-ghost btn-copy"
                        onClick={() => void copy(session.url)}
                      >
                        {copied === session.url ? 'Copied' : 'Copy'}
                      </button>
                    </div>
                    {(session.urls?.length ?? 0) > 1 ? (
                      <>
                        {session.urls
                          ?.filter((url) => url !== session.url)
                          .map((url) => (
                            <div className="pair-hand-row" key={url}>
                              <span className="pair-hand-label">{routeKindLabel(kindOf(url))}</span>
                              <span className="mono pair-hand-value">{url.replace('https://', '')}</span>
                              <button
                                className="btn btn-sm btn-ghost btn-copy"
                                onClick={() => void copy(url)}
                              >
                                {copied === url ? 'Copied' : 'Copy'}
                              </button>
                            </div>
                          ))}
                        <p className="small faint" style={{ marginTop: 0 }}>
                          Away from home, use the private-network route if one is listed. The
                          certificate check is the same on every route.
                        </p>
                      </>
                    ) : null}
                    <div className="pair-hand-row">
                      <span className="pair-hand-label">Code</span>
                      <span className="mono pair-hand-value">{session.code}</span>
                      <button
                        className="btn btn-sm btn-ghost btn-copy"
                        onClick={() => void copy(session.code)}
                      >
                        {copied === session.code ? 'Copied' : 'Copy'}
                      </button>
                    </div>
                    <div className="pair-hand-row">
                      <span className="pair-hand-label">Fingerprint</span>
                      <span className="mono pair-hand-value">{session.fingerprint}</span>
                      <button
                        className="btn btn-sm btn-ghost btn-copy"
                        onClick={() => void copy(session.fingerprint)}
                      >
                        {copied === session.fingerprint ? 'Copied' : 'Copy'}
                      </button>
                    </div>
                    <p className="small faint" style={{ marginTop: 2 }}>
                      If the phone reports a different certificate, this PC was reinstalled or is
                      running a second copy. Generate a new code here and pair again.
                    </p>
                  </div>
                </details>
              </div>
              )}
            </div>
          </section>
        ) : (
          <section className="card card-pad">
            <div className="row" style={{ alignItems: 'flex-start', gap: 14 }}>
              <span className="icon-box" style={{ width: 38, height: 38, borderRadius: 11 }}>
                <Icon name="devices" size={18} />
              </span>
              <div className="grow">
                <h2>Pair a phone</h2>
                <p className="small faint" style={{ marginTop: 3, maxWidth: '58ch' }}>
                  Codes work once for five minutes. Generate one when the phone is already open
                  on the scanning screen.
                </p>
                <button
                  className="btn btn-primary btn-sm"
                  style={{ marginTop: 11 }}
                  onClick={() => void startPairing()}
                  disabled={creating}
                >
                  {creating ? 'Preparing…' : 'Generate a code'}
                </button>
              </div>
            </div>
          </section>
        )}

        <section className="card" aria-label="Paired devices">
          <div className="section-head card-pad" style={{ paddingBottom: 8 }}>
            <div>
              <h2>Paired devices</h2>
              <div className="small faint">
                Revoking blocks the next request. Files already on the phone stay there.
              </div>
            </div>
            {devices.length ? <Badge>{active.length} active</Badge> : null}
          </div>

          {devices.length === 0 ? (
            <Empty compact icon="devices" title="No devices yet">
              A phone appears here the moment it finishes pairing.
            </Empty>
          ) : (
            <div className="list">
              {devices.map((device) => {
                const connection = connectionFor(device);
                const shared = device.revoked ? [] : device.access_roots;
                const accessNames = shared.map((rootId) => rootNames.get(rootId) ?? 'Shared location');
                const accessText =
                  accessNames.length > 4
                    ? `${accessNames.slice(0, 3).join(', ')} +${accessNames.length - 3} more`
                    : accessNames.join(', ');
                return (
                  <div key={device.device_id} className="device-row">
                    <span className={`device-glyph ${device.revoked ? 'is-revoked' : ''}`}>
                      <Icon name="devices" size={17} />
                    </span>
                    <div className="grow" style={{ minWidth: 0 }}>
                      <div className="device-head">
                        <span className="item-title">{device.name}</span>
                        <Badge tone={connection.tone}>{connection.label}</Badge>
                      </div>

                      <div className="device-facts">
                        <span>
                          Paired {timeAgo(device.paired_at)}
                          {device.last_seen_at
                            ? ` · last contact ${timeAgo(device.last_seen_at)}`
                            : ' · no contact yet'}
                        </span>
                      </div>

                      <div className="device-access">
                        {device.revoked ? (
                          <span className="small faint">Can open nothing. Requests are refused.</span>
                        ) : shared.length === 0 ? (
                          <span className="small faint">Nothing shared yet</span>
                        ) : (
                          <span className="small faint device-access-text" title={accessNames.join(', ')}>
                            Can open {accessText}
                          </span>
                        )}
                      </div>
                    </div>

                    <div className="device-actions">
                      {device.revoked ? null : (
                        <button
                          className="btn btn-sm btn-ghost"
                          onClick={() => {
                            setRenaming(device);
                            setRenameValue(device.name);
                            setRenameError(null);
                          }}
                          title="Give this phone a name you recognise"
                        >
                          Rename
                        </button>
                      )}
                      <button
                        className="btn btn-sm btn-ghost btn-copy"
                        onClick={() => void copy(device.device_id)}
                        title="Copy the full device identity"
                      >
                        {copied === device.device_id ? 'Copied' : 'Copy ID'}
                      </button>
                      {device.revoked ? null : (
                        <button
                          className="btn btn-sm btn-ghost btn-danger-text"
                          onClick={() => setConfirmRevoke(device)}
                        >
                          Revoke
                        </button>
                      )}
                    </div>
                  </div>
                );
              })}
            </div>
          )}
        </section>

        {revoked.length ? (
          <p className="small faint" style={{ marginTop: -4, paddingLeft: 4 }}>
            {revoked.length} revoked {revoked.length === 1 ? 'device is' : 'devices are'} kept for
            reference. Revoked devices cannot read, write or pair until they scan a new code.
          </p>
        ) : null}

        {host ? (
          <section className="card card-pad" aria-label="Remote access">
            <div className="row" style={{ alignItems: 'flex-start', gap: 14 }}>
              <span className="icon-box" style={{ width: 38, height: 38, borderRadius: 11 }}>
                <Icon name="devices" size={18} />
              </span>
              <div className="grow">
                <div className="row" style={{ justifyContent: 'space-between', alignItems: 'center', gap: 10 }}>
                  <h2>Remote access</h2>
                  <Badge tone={remote.tone}>{remote.badge}</Badge>
                </div>
                <h3 style={{ margin: '8px 0 0' }}>{remote.title}</h3>
                <p className="small faint" style={{ marginTop: 5, maxWidth: '68ch' }}>
                  {remote.body}
                </p>

                <ol className="remote-steps" aria-label="Remote access checklist">
                  <li className="remote-step">
                    <span className="remote-step-index" aria-hidden="true">1</span>
                    <div>
                      <strong>PC joins the private network</strong>
                      <span>
                        {remoteAccess?.state === 'ready'
                          ? 'Done — this PC has a private-network address.'
                          : 'Install or connect Tailscale on Windows.'}
                      </span>
                    </div>
                  </li>
                  <li className="remote-step">
                    <span className="remote-step-index" aria-hidden="true">2</span>
                    <div>
                      <strong>Phone joins the same network</strong>
                      <span>{phoneNetworkInstruction}</span>
                    </div>
                  </li>
                  <li className="remote-step">
                    <span className="remote-step-index" aria-hidden="true">3</span>
                    <div>
                      <strong>DocWorkspace proves the route</strong>
                      <span>
                        Accepted only after the pinned certificate and device token prove this PC.
                      </span>
                    </div>
                  </li>
                  <li className="remote-step">
                    <span className="remote-step-index" aria-hidden="true">4</span>
                    <div>
                      <strong>The PC stays available</strong>
                      <span>{pcAvailability}</span>
                    </div>
                  </li>
                </ol>

                {recommendedRemoteRoute ? (
                  <div className="pair-hand-row" style={{ marginTop: 10 }}>
                    <span className="pair-hand-label">Private route</span>
                    <span className="mono pair-hand-value">{recommendedRemoteRoute.replace('https://', '')}</span>
                    <button className="btn btn-sm btn-ghost btn-copy" onClick={() => void copy(recommendedRemoteRoute)}>
                      {copied === recommendedRemoteRoute ? 'Copied' : 'Copy'}
                    </button>
                  </div>
                ) : null}

                {recommendedRemoteRoute ? (
                  <div style={{ marginTop: 9 }}>
                    <button className="btn btn-sm" onClick={() => setShowRemoteQr((visible) => !visible)}>
                      {showRemoteQr ? 'Hide route QR' : 'Show route QR'}
                    </button>
                    {showRemoteQr ? (
                      <div className="remote-qr" aria-label="Private route QR code">
                        <QRCodeSVG value={recommendedRemoteRoute} size={126} marginSize={2} />
                        <span className="small faint">
                          On Android, open Settings → Away from home → Add PC address → Scan route QR.
                        </span>
                      </div>
                    ) : null}
                  </div>
                ) : null}

                {displayedRemoteRoutes.length ? (
                  <div className="stack" style={{ gap: 6, marginTop: 9 }}>
                    {displayedRemoteRoutes.filter((url) => url !== recommendedRemoteRoute).slice(0, 2).map((url) => (
                      <div className="pair-hand-row" key={url}>
                        <span className="pair-hand-label">{routeKindLabel(kindOf(url))}</span>
                        <span className="mono pair-hand-value">{url.replace('https://', '')}</span>
                        <button className="btn btn-sm btn-ghost btn-copy" onClick={() => void copy(url)}>
                          {copied === url ? 'Copied' : 'Copy'}
                        </button>
                      </div>
                    ))}
                  </div>
                ) : null}

                <div className="pair-hand-row" style={{ marginTop: 12, alignItems: 'center' }}>
                  <span className="pair-hand-label">Relay</span>
                  <span className="mono pair-hand-value grow">
                    {relay?.configured ? relay.address : 'Not configured'}
                  </span>
                  {relay?.configured ? <Badge tone="success">set up</Badge> : null}
                </div>
                <p className="small faint" style={{ marginTop: 5, maxWidth: '68ch' }}>
                  A relay carries the encrypted connection when no direct route exists; it can never read your files.
                  Pairing passes the address to the phone automatically.
                  {relay?.source === 'environment' ? ' This PC’s relay is set by an environment variable, which overrides what is saved here.' : ''}
                </p>
                {relay?.source !== 'environment' ? (
                  <div className="row" style={{ gap: 8, marginTop: 8, flexWrap: 'wrap' }}>
                    <input
                      className="field"
                      style={{ maxWidth: 320 }}
                      placeholder="relay.example.com:7900"
                      value={relayDraft}
                      onChange={(event) => setRelayDraft(event.target.value)}
                      aria-label="Relay address"
                    />
                    <button
                      className="btn btn-sm"
                      disabled={relayBusy || !relayDraft.trim()}
                      onClick={() => {
                        setRelayBusy(true);
                        void api.setRelay(relayDraft.trim())
                          .then(async () => {
                            const status = await api.relayStatus();
                            setRelay(status);
                            setRelayDraft(status.address);
                          })
                          .catch((e) => setError(api.errorText(e)))
                          .finally(() => setRelayBusy(false));
                      }}
                    >
                      {relayBusy ? 'Saving…' : 'Save relay'}
                    </button>
                    {relay?.configured && relay.source === 'settings' ? (
                      <button
                        className="btn btn-sm btn-ghost"
                        disabled={relayBusy}
                        onClick={() => {
                          setRelayBusy(true);
                          void api.clearRelay()
                            .then(async () => {
                              setRelay(await api.relayStatus());
                              setRelayDraft('');
                            })
                            .finally(() => setRelayBusy(false));
                        }}
                      >
                        Clear
                      </button>
                    ) : null}
                  </div>
                ) : null}

                <div className="row" style={{ gap: 8, marginTop: 12, flexWrap: 'wrap' }}>
                  {remoteAccess?.state === 'install_tailscale' ? (
                    <button
                      className="btn btn-primary btn-sm"
                      onClick={() => void openTailscale(remoteAccess.tailscale_download_url)}
                    >
                      Get Tailscale
                    </button>
                  ) : null}
                  {(remoteAccess?.state === 'sign_in' || remoteAccess?.state === 'start_tailscale') ? (
                    <button className="btn btn-sm" onClick={() => void openTailscaleUi()} disabled={openingTailscale}>
                      {openingTailscale ? 'Opening…' : 'Open Tailscale'}
                    </button>
                  ) : null}
                  {autostart === false ? (
                    <button className="btn btn-sm" onClick={() => void enableAutostart()} disabled={availabilityBusy !== null}>
                      {availabilityBusy === 'autostart' ? 'Turning on…' : 'Run at sign-in'}
                    </button>
                  ) : null}
                  {power?.supported === true && !power.enabled ? (
                    <button className="btn btn-sm" onClick={() => void enableKeepAwake()} disabled={availabilityBusy !== null}>
                      {availabilityBusy === 'power' ? 'Turning on…' : 'Keep PC awake'}
                    </button>
                  ) : null}
                  <button className="btn btn-sm" onClick={() => void loadRemoteAccess(true)} disabled={remoteChecking}>
                    {remoteChecking ? 'Checking…' : 'Check again'}
                  </button>
                </div>

                <p className="small faint" style={{ marginTop: 10, maxWidth: '68ch' }}>
                  Paired phones learn new routes automatically; they do not need to pair again. Routes are only addresses; identity stays the pinned certificate and device token.
                </p>
              </div>
            </div>
          </section>
        ) : null}


        <section className="card">
          <button
            className="list-item"
            aria-expanded={showDetails}
            onClick={() => setShowDetails((value) => !value)}
            style={{ borderTop: 0 }}
          >
            <span className="icon-box">
              <Icon name="lock" size={16} />
            </span>
            <span className="item-main">
              <span className="item-title">Connection details</span>
              <span className="item-sub">Address, fingerprint and protocol for troubleshooting</span>
            </span>
            <span className={showDetails ? 'chev is-open' : 'chev'} aria-hidden>
              <Icon name="chevron" size={15} strokeWidth={1.7} />
            </span>
          </button>
          {showDetails ? (
            <div className="card-pad reveal" style={{ borderTop: '1px solid var(--line)' }}>
              {host ? (
                <dl className="kv">
                  <dt>Host name</dt>
                  <dd>{host.host_name}</dd>
                  <dt>Address</dt>
                  <dd className="mono">{host.url || 'starting…'}</dd>
                  {(host.urls?.length ?? 0) > 1 ? (
                    <>
                      <dt>Other addresses</dt>
                      <dd>
                        <div style={{ display: 'grid', gap: 6 }}>
                          {host.urls
                            ?.filter((url) => url !== host.url)
                            .map((url) => (
                              <div
                                key={url}
                                style={{ display: 'flex', alignItems: 'center', gap: 8 }}
                              >
                                <span className="mono small">{url.replace('https://', '')}</span>
                                <button
                                  className="btn btn-ghost btn-sm btn-copy"
                                  onClick={() => void copy(url)}
                                >
                                  {copied === url ? 'Copied' : 'Copy'}
                                </button>
                              </div>
                            ))}
                        </div>
                        <p className="small faint" style={{ marginTop: 6 }}>
                          A private network such as Tailscale or WireGuard adds one of these.
                          Enter it on the phone to use this PC from another network; it pins
                          the certificate, so the address does not need to match a name.
                        </p>
                      </dd>
                    </>
                  ) : null}
                  <dt>Fingerprint</dt>
                  <dd className="mono">{shortFingerprint(host.fingerprint)}</dd>
                  <dt>Protocol</dt>
                  <dd className="mono">{host.proto_version}</dd>
                  <dt>Local discovery</dt>
                  <dd>
                    {host.discovery_advertising ? (
                      <Badge tone="success">Advertising</Badge>
                    ) : (
                      <Badge tone="warning">Unavailable</Badge>
                    )}
                  </dd>
                  <dt>Signing key</dt>
                  <dd>
                    {host.sealed ? (
                      <Badge tone="success">Sealed by Windows</Badge>
                    ) : (
                      <Badge tone="warning">Stored on disk</Badge>
                    )}
                  </dd>
                </dl>
              ) : (
                <Spinner label="Reading host identity…" />
              )}
            </div>
          ) : null}
        </section>
      </div>

      {renaming ? (
        <Dialog
          title="Rename this phone"
          onClose={() => setRenaming(null)}
          actions={
            <>
              <button className="btn btn-ghost" onClick={() => setRenaming(null)} disabled={renameBusy}>
                Cancel
              </button>
              <button
                className="btn btn-primary"
                onClick={() => void saveRename()}
                disabled={renameBusy || renameValue.trim().length === 0}
              >
                {renameBusy ? 'Saving…' : 'Save name'}
              </button>
            </>
          }
        >
          <p className="small muted">
            The name appears only in this app. It changes nothing on the phone, and access stays
            exactly as it is.
          </p>
          <div style={{ marginTop: 12 }}>
            <label className="field-label" htmlFor="device-name">
              Name
            </label>
            <input
              id="device-name"
              className="field"
              value={renameValue}
              maxLength={60}
              data-autofocus="true"
              aria-invalid={Boolean(renameError)}
              aria-describedby={renameError ? 'device-name-error' : undefined}
              onChange={(event) => setRenameValue(event.target.value)}
              onKeyDown={(event) => {
                if (event.key === 'Enter') void saveRename();
              }}
            />
            {renameError ? (
              <p className="small" id="device-name-error" role="alert" style={{ color: 'var(--danger)' }}>
                {renameError}
              </p>
            ) : null}
          </div>
          <p className="small faint" style={{ marginTop: 8 }}>
            Currently “{renaming.name}”.
          </p>
        </Dialog>
      ) : null}

      {confirmRevoke ? (
        <Dialog
          title={`Revoke “${confirmRevoke.name}”?`}
          onClose={() => setConfirmRevoke(null)}
          actions={
            <>
              <button
                className="btn btn-ghost"
                onClick={() => setConfirmRevoke(null)}
                disabled={revoking}
              >
                Keep access
              </button>
              <button className="btn btn-danger" onClick={() => void revoke()} disabled={revoking}>
                {revoking ? 'Revoking…' : 'Revoke access'}
              </button>
            </>
          }
        >
          <p className="small muted">
            This phone will be refused on its next request. Documents already downloaded to the
            phone stay there; this does not erase anything on the phone.
          </p>
          <dl className="kv" style={{ marginTop: 12 }}>
            <dt>Device</dt>
            <dd>{confirmRevoke.name}</dd>
            <dt>Identity</dt>
            <dd className="mono small">{confirmRevoke.device_id}</dd>
            <dt>Access</dt>
            <dd>
              {confirmRevoke.access_roots.length
                ? `${confirmRevoke.access_roots.length} shared folder${confirmRevoke.access_roots.length === 1 ? '' : 's'}`
                : 'No shared folders'}
            </dd>
          </dl>
          <p className="small faint" style={{ marginTop: 10 }}>
            To restore access, pair the phone again with a new code. A revoked device keeps its row
            here so you can see what was removed.
          </p>
        </Dialog>
      ) : null}
    </div>
  );
}
