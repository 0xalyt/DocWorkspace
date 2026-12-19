import { cleanup, fireEvent, render, screen } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { HostInfo } from '../types';

const api = vi.hoisted(() => ({
  createPairingSession: vi.fn(),
  listDevices: vi.fn(),
  listRoots: vi.fn(),
  revokeDevice: vi.fn(),
  renameDevice: vi.fn(),
  remoteAccessStatus: vi.fn(),
  relayStatus: vi.fn(),
  setRelay: vi.fn(),
  clearRelay: vi.fn(),
  openTailscaleDownload: vi.fn(),
  openTailscaleApp: vi.fn(),
  autostartEnabled: vi.fn(),
  setAutostart: vi.fn(),
  powerState: vi.fn(),
  setKeepAwake: vi.fn(),
  errorText: (error: unknown) => String(error),
}));

vi.mock('../api', () => api);

import { Devices } from '../views/Devices';

const host: HostInfo = {
  host_id: 'host-1',
  host_name: 'Ada PC',
  port: 47821,
  url: 'https://192.168.1.20:47821',
  urls: ['https://192.168.1.20:47821', 'https://100.64.1.2:47821'],
  fingerprint: 'a'.repeat(64),
  proto_version: 'dw/1',
  sealed: true,
  discovery_advertising: true,
};

function remoteStatus(state: string, route = 'https://100.64.1.2:47821', interfaceName = 'Tailscale') {
  return {
    state,
    tailscale_installed: state === 'install_tailscale' ? false : true,
    tailscale_backend: state === 'ready' ? 'Running' : null,
    tailscale_ips: state === 'ready' && interfaceName === 'Tailscale' ? ['100.64.1.2'] : [],
    overlay_routes: state === 'ready' ? [{ url: route, interface: interfaceName }] : [],
    recommended_route: state === 'ready' ? route : null,
    tailscale_download_url: 'https://tailscale.com/download/windows',
    checked_at: Date.now(),
  };
}

afterEach(cleanup);

beforeEach(() => {
  vi.clearAllMocks();
  api.listDevices.mockResolvedValue([]);
  api.listRoots.mockResolvedValue([]);
  api.remoteAccessStatus.mockResolvedValue(remoteStatus('ready'));
  api.relayStatus.mockResolvedValue({ configured: false, address: '', source: 'none' });
  api.openTailscaleDownload.mockResolvedValue(undefined);
  api.openTailscaleApp.mockResolvedValue(undefined);
  api.autostartEnabled.mockResolvedValue(false);
  api.setAutostart.mockResolvedValue(true);
  api.powerState.mockResolvedValue({ supported: true, enabled: false, settings_error: null, error: null });
  api.setKeepAwake.mockImplementation(async (enabled: boolean) => ({ supported: true, enabled, settings_error: null, error: null }));
});

describe('Devices remote access truth', () => {
  it('shows an advertised private-network route without claiming it was externally proven', async () => {
    render(<Devices host={host} />);

    expect(await screen.findByText('Private route available')).toBeTruthy();
    expect(screen.getByText(/100\.64\.1\.2:47821/)).toBeTruthy();
    expect(screen.getByText(/address alone is not/)).toBeTruthy();
  });

  it('uses PC interface evidence to recognise a WireGuard route', async () => {
    api.remoteAccessStatus.mockResolvedValue(remoteStatus('ready', 'https://10.8.0.2:47821', 'wg0'));
    render(
      <Devices
        host={{
          ...host,
          urls: ['https://192.168.1.20:47821', 'https://10.8.0.2:47821'],
          route_info: [
            { url: 'https://192.168.1.20:47821', interface: 'Ethernet' },
            { url: 'https://10.8.0.2:47821', interface: 'wg0' },
          ],
        }}
      />,
    );

    expect(await screen.findByText('Private route available')).toBeTruthy();
    expect(screen.getByText(/10\.8\.0\.2:47821/)).toBeTruthy();
    expect(screen.getByText('Connect Android to the same WireGuard network.')).toBeTruthy();
    expect(screen.queryByText(/sign in to the same tailnet/)).toBeNull();
  });

  it('says remote access is not set up when only local routes exist', async () => {
    api.remoteAccessStatus.mockResolvedValue(remoteStatus('install_tailscale'));
    render(
      <Devices
        host={{
          ...host,
          url: 'https://192.168.1.20:47821',
          urls: ['https://192.168.1.20:47821'],
        }}
      />,
    );

    expect(await screen.findByText('Not set up')).toBeTruthy();
    expect(screen.getByText(/does not by itself make this PC reachable away from home/)).toBeTruthy();
  });

  it('opens the official Tailscale download from the install state', async () => {
    api.remoteAccessStatus.mockResolvedValue(remoteStatus('install_tailscale'));
    render(<Devices host={{ ...host, urls: ['https://192.168.1.20:47821'] }} />);

    fireEvent.click(await screen.findByRole('button', { name: 'Get Tailscale' }));

    expect(api.openTailscaleDownload).toHaveBeenCalledWith('https://tailscale.com/download/windows');
  });

  it('reveals a route QR for Android without exposing it by default', async () => {
    render(<Devices host={host} />);

    expect(await screen.findByText('Private route available')).toBeTruthy();
    expect(screen.queryByText(/Scan route QR/)).toBeNull();
    fireEvent.click(screen.getByRole('button', { name: 'Show route QR' }));
    expect(await screen.findByText(/Settings → Away from home → Add PC address → Scan route QR/)).toBeTruthy();
  });

  it('opens the Tailscale app when sign-in or connect is the next step', async () => {
    api.remoteAccessStatus.mockResolvedValue(remoteStatus('sign_in'));
    render(<Devices host={host} />);

    fireEvent.click(await screen.findByRole('button', { name: 'Open Tailscale' }));

    expect(api.openTailscaleApp).toHaveBeenCalled();
  });

  it('makes PC availability actionable without claiming powered-off access', async () => {
    render(<Devices host={host} />);

    expect(await screen.findByText('The PC stays available')).toBeTruthy();
    expect(screen.getByText(/sleep, shutdown or sign-in can stop every route/)).toBeTruthy();

    fireEvent.click(screen.getByRole('button', { name: 'Run at sign-in' }));
    expect(api.setAutostart).toHaveBeenCalledWith(true);
    fireEvent.click(await screen.findByRole('button', { name: 'Keep PC awake' }));
    expect(api.setKeepAwake).toHaveBeenCalledWith(true);
  });

  it('distinguishes sign-in from installation and avoids unnecessary re-pairing instructions', async () => {
    api.remoteAccessStatus.mockResolvedValue(remoteStatus('sign_in'));
    render(<Devices host={host} />);

    expect(await screen.findByText('Tailscale needs sign-in')).toBeTruthy();
    expect(screen.getByText(/finish sign-in/)).toBeTruthy();
    expect(screen.getByText(/do not need to pair again/)).toBeTruthy();
    expect(screen.queryByText(/generate a new pairing code so its address is carried/)).toBeNull();
  });
});
