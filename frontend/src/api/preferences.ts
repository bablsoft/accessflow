import { apiClient } from './client';
import type { MePreferences } from '@/types/api';

const BASE = '/api/v1/me/preferences';

export const preferenceKeys = {
  all: ['preferences'] as const,
  me: () => ['preferences', 'me'] as const,
};

export async function getMyPreferences(): Promise<MePreferences> {
  const { data } = await apiClient.get<MePreferences>(BASE);
  return data;
}

/** Changes only the named keys. Each value replaces the stored one as a whole; `null` removes the key. */
export async function patchMyPreferences(changes: Record<string, unknown>): Promise<MePreferences> {
  const { data } = await apiClient.patch<MePreferences>(BASE, { preferences: changes });
  return data;
}

/** Replaces the whole document. */
export async function replaceMyPreferences(
  preferences: Record<string, unknown>,
): Promise<MePreferences> {
  const { data } = await apiClient.put<MePreferences>(BASE, { preferences });
  return data;
}
