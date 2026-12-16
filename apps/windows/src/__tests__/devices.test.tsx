import { cleanup, render, screen } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { HostInfo } from '../types';

const api = vi.hoisted(() => ({
  createPairingSession: vi.fn(),
  listDevices: vi.fn(),
  listRoots: vi.fn(),
  revokeDevice: vi.fn(),
  renameDevice: vi.fn(),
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

afterEach(cleanup);

beforeEach(() => {
  vi.clearAllMocks();
  api.listDevices.mockResolvedValue([]);
  api.listRoots.mockResolvedValue([]);
});

describe('Devices remote access truth', () => {
  it('shows an advertised private-network route without claiming it was externally proven', async () => {
    render(<Devices host={host} />);

    expect(await screen.findByText('Private route available')).toBeTruthy();
    expect(screen.getByText(/100\.64\.1\.2:47821/)).toBeTruthy();
    expect(screen.getByText(/does not claim outside connectivity/)).toBeTruthy();
  });

  it('uses PC interface evidence to recognise a WireGuard route', async () => {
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
  });

  it('says remote access is not set up when only local routes exist', async () => {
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
});
