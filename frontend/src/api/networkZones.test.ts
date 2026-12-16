import { describe, expect, it, vi, beforeEach } from 'vitest';
import { apiClient } from './client';
import {
  getMyNetworkZone,
  getNetworkZoneSettings,
  networkZoneKeys,
  updateNetworkZoneSettings,
} from './networkZones';
import type { NetworkZoneSettings } from '@/types/api';

vi.mock('./client', () => ({
  apiClient: { get: vi.fn(), put: vi.fn() },
}));

const settings: NetworkZoneSettings = {
  enabled: true,
  restrict_admins: true,
  trusted_proxies: ['10.0.0.5'],
  zones: [{ name: 'dev', cidrs: ['172.20.0.0/16'], environments: ['DEVELOPMENT'] }],
  unmatched_environments: [],
};

describe('networkZones api', () => {
  beforeEach(() => vi.clearAllMocks());

  it('reads the settings', async () => {
    vi.mocked(apiClient.get).mockResolvedValue({ data: settings });
    await expect(getNetworkZoneSettings()).resolves.toEqual(settings);
    expect(apiClient.get).toHaveBeenCalledWith('/api/v1/admin/network-zones');
  });

  it('replaces the settings', async () => {
    vi.mocked(apiClient.put).mockResolvedValue({ data: settings });
    await expect(updateNetworkZoneSettings(settings)).resolves.toEqual(settings);
    expect(apiClient.put).toHaveBeenCalledWith('/api/v1/admin/network-zones', settings);
  });

  it('reads the caller status', async () => {
    vi.mocked(apiClient.get).mockResolvedValue({ data: { client_ip: '1.2.3.4' } });
    await expect(getMyNetworkZone()).resolves.toEqual({ client_ip: '1.2.3.4' });
    expect(apiClient.get).toHaveBeenCalledWith('/api/v1/network-zone/me');
  });

  it('exposes stable query keys', () => {
    expect(networkZoneKeys.settings()).toEqual(['networkZones', 'settings']);
    expect(networkZoneKeys.me()).toEqual(['networkZones', 'me']);
  });
});
