import { apiClient } from './client';
import type { MyAccessOverview, MyDatasourceAccessDetail } from '@/types/api';

const BASE = '/api/v1/me/access';

export const myAccessKeys = {
  all: ['my-access'] as const,
  overview: () => ['my-access', 'overview'] as const,
  datasource: (datasourceId: string) => ['my-access', 'datasource', datasourceId] as const,
};

/** Every datasource the caller holds an unexpired grant on. */
export async function getMyAccess(): Promise<MyAccessOverview> {
  const { data } = await apiClient.get<MyAccessOverview>(BASE);
  return data;
}

/** The caller's own access on one datasource; 404 when they hold no grant on it. */
export async function getMyDatasourceAccess(
  datasourceId: string,
): Promise<MyDatasourceAccessDetail> {
  const { data } = await apiClient.get<MyDatasourceAccessDetail>(
    `${BASE}/datasources/${datasourceId}`,
  );
  return data;
}
