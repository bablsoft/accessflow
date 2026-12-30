import { apiClient } from './client';
import type { ListKey, SavedView, SaveSavedViewInput } from '@/types/api';

const BASE = '/api/v1/me/saved-views';

export const savedViewKeys = {
  all: ['saved-views'] as const,
  list: (list: ListKey) => ['saved-views', list] as const,
};

export async function listSavedViews(list: ListKey): Promise<SavedView[]> {
  const { data } = await apiClient.get<SavedView[]>(BASE, { params: { list } });
  return data;
}

export async function createSavedView(list: ListKey, input: SaveSavedViewInput): Promise<SavedView> {
  const { data } = await apiClient.post<SavedView>(BASE, { list, ...input });
  return data;
}

export async function updateSavedView(id: string, input: SaveSavedViewInput): Promise<SavedView> {
  const { data } = await apiClient.put<SavedView>(`${BASE}/${id}`, input);
  return data;
}

export async function deleteSavedView(id: string): Promise<void> {
  await apiClient.delete(`${BASE}/${id}`);
}
