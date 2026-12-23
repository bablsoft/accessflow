import { apiClient } from './client';
import type {
  ApiCallTemplate,
  ApiCallTemplateFilters,
  ApiCallTemplateInput,
  ApiCallTemplatePage,
  ApiCallTemplateVersion,
  ApiCallTemplateVersionPage,
} from '@/types/api';

const BASE = '/api/v1/api-call-templates';

export const apiCallTemplateKeys = {
  all: ['apiCallTemplates'] as const,
  lists: () => ['apiCallTemplates', 'list'] as const,
  list: (filters: ApiCallTemplateFilters = {}) => ['apiCallTemplates', 'list', filters] as const,
  detail: (id: string) => ['apiCallTemplates', 'detail', id] as const,
  versions: (id: string) => ['apiCallTemplates', 'detail', id, 'versions'] as const,
  version: (id: string, versionId: string) =>
    ['apiCallTemplates', 'detail', id, 'versions', versionId] as const,
};

export interface ApiCallTemplateVersionFilters {
  page?: number;
  size?: number;
}

export async function listApiCallTemplates(
  filters: ApiCallTemplateFilters = {},
): Promise<ApiCallTemplatePage> {
  const params: Record<string, string | number> = {};
  if (typeof filters.page === 'number') params.page = filters.page;
  if (typeof filters.size === 'number') params.size = filters.size;
  if (filters.connectorId) params.connector_id = filters.connectorId;
  if (filters.tag) params.tag = filters.tag;
  if (filters.visibility) params.visibility = filters.visibility;
  if (filters.q) params.q = filters.q;
  const { data } = await apiClient.get<ApiCallTemplatePage>(BASE, { params });
  return data;
}

export async function getApiCallTemplate(id: string): Promise<ApiCallTemplate> {
  const { data } = await apiClient.get<ApiCallTemplate>(`${BASE}/${id}`);
  return data;
}

export async function createApiCallTemplate(
  input: ApiCallTemplateInput,
): Promise<ApiCallTemplate> {
  const { data } = await apiClient.post<ApiCallTemplate>(BASE, input);
  return data;
}

export async function updateApiCallTemplate(
  id: string,
  input: ApiCallTemplateInput,
): Promise<ApiCallTemplate> {
  const { data } = await apiClient.put<ApiCallTemplate>(`${BASE}/${id}`, input);
  return data;
}

export async function deleteApiCallTemplate(id: string): Promise<void> {
  await apiClient.delete(`${BASE}/${id}`);
}

export async function listApiCallTemplateVersions(
  id: string,
  filters: ApiCallTemplateVersionFilters = {},
): Promise<ApiCallTemplateVersionPage> {
  const params: Record<string, number> = {};
  if (typeof filters.page === 'number') params.page = filters.page;
  if (typeof filters.size === 'number') params.size = filters.size;
  const { data } = await apiClient.get<ApiCallTemplateVersionPage>(`${BASE}/${id}/versions`, {
    params,
  });
  return data;
}

export async function getApiCallTemplateVersion(
  id: string,
  versionId: string,
): Promise<ApiCallTemplateVersion> {
  const { data } = await apiClient.get<ApiCallTemplateVersion>(
    `${BASE}/${id}/versions/${versionId}`,
  );
  return data;
}

export async function restoreApiCallTemplateVersion(
  id: string,
  versionId: string,
): Promise<ApiCallTemplate> {
  const { data } = await apiClient.post<ApiCallTemplate>(
    `${BASE}/${id}/versions/${versionId}/restore`,
  );
  return data;
}
