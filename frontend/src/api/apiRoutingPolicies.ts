import { apiClient } from './client';
import type { ApiRoutingPolicy, ApiRoutingPolicyInput, UpdateApiRoutingPolicyInput } from '@/types/api';

const BASE = '/api/v1/admin/api-routing-policies';

export const apiRoutingPolicyKeys = {
  all: ['api-routing-policies'] as const,
  /** A connector's policies plus the organization-wide ones — what routing evaluates for it. */
  forConnector: (connectorId: string) => ['api-routing-policies', 'connector', connectorId] as const,
};

export async function listApiRoutingPolicies(connectorId: string): Promise<ApiRoutingPolicy[]> {
  const { data } = await apiClient.get<ApiRoutingPolicy[]>(BASE, {
    params: { connector_id: connectorId },
  });
  return data;
}

export async function createApiRoutingPolicy(input: ApiRoutingPolicyInput): Promise<ApiRoutingPolicy> {
  const { data } = await apiClient.post<ApiRoutingPolicy>(BASE, input);
  return data;
}

export async function updateApiRoutingPolicy(
  id: string,
  input: UpdateApiRoutingPolicyInput,
): Promise<ApiRoutingPolicy> {
  const { data } = await apiClient.put<ApiRoutingPolicy>(`${BASE}/${id}`, input);
  return data;
}

export async function deleteApiRoutingPolicy(id: string): Promise<void> {
  await apiClient.delete(`${BASE}/${id}`);
}
