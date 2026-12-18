import { apiClient } from './client';
import type { NetworkZoneSettings, NetworkZoneStatus } from '@/types/api';

const ADMIN_BASE = '/api/v1/admin/network-zones';
const ME = '/api/v1/network-zone/me';

export const networkZoneKeys = {
  all: ['networkZones'] as const,
  settings: () => ['networkZones', 'settings'] as const,
  me: () => ['networkZones', 'me'] as const,
};

export async function getNetworkZoneSettings(): Promise<NetworkZoneSettings> {
  const { data } = await apiClient.get<NetworkZoneSettings>(ADMIN_BASE);
  return data;
}

export async function updateNetworkZoneSettings(
  input: NetworkZoneSettings,
): Promise<NetworkZoneSettings> {
  const { data } = await apiClient.put<NetworkZoneSettings>(ADMIN_BASE, input);
  return data;
}

export async function getMyNetworkZone(): Promise<NetworkZoneStatus> {
  const { data } = await apiClient.get<NetworkZoneStatus>(ME);
  return data;
}
