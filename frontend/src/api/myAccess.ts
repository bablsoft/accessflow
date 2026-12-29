import { apiClient } from './client';
import type { MyDatasourceAccessDetail } from '@/types/api';

const BASE = '/api/v1/me/access';

export const myAccessKeys = {
  all: ['my-access'] as const,
  datasource: (datasourceId: string) => ['my-access', 'datasource', datasourceId] as const,
};

/** The caller's own access on one datasource; 404 when they hold no grant on it. */
export async function getMyDatasourceAccess(
  datasourceId: string,
): Promise<MyDatasourceAccessDetail> {
  const { data } = await apiClient.get<MyDatasourceAccessDetail>(
    `${BASE}/datasources/${datasourceId}`,
  );
  return data;
}
