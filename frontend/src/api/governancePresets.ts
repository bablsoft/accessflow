import { apiClient } from './client';
import type {
  GovernancePresetApplyResult,
  GovernancePresetKey,
  GovernancePresetList,
} from '@/types/api';

const BASE = '/api/v1/admin/governance-presets';

export const governancePresetKeys = {
  all: ['governancePresets'] as const,
  list: () => ['governancePresets', 'list'] as const,
};

/** Every preset with what applying it would create or skip in the caller's organization (#1434). */
export async function listGovernancePresets(): Promise<GovernancePresetList> {
  const { data } = await apiClient.get<GovernancePresetList>(BASE);
  return data;
}

/** Sends the key only: the server decides again what to create, so a stale preview is harmless. */
export async function applyGovernancePreset(
  key: GovernancePresetKey,
): Promise<GovernancePresetApplyResult> {
  const { data } = await apiClient.post<GovernancePresetApplyResult>(`${BASE}/${key}/apply`);
  return data;
}
