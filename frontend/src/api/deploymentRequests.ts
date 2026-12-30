import { apiClient } from './client';
import type {
  DeploymentGateStatus,
  DeploymentRequest,
  DeploymentRequestListFilters,
  DeploymentRequestPage,
  DeploymentVerificationSample,
} from '@/types/api';

const BASE = '/api/v1/deployment-requests';

export const deploymentKeys = {
  all: ['deployments'] as const,
  lists: () => ['deployments', 'list'] as const,
  list: (filters: DeploymentRequestListFilters) => ['deployments', 'list', filters] as const,
  /** `useInfiniteQuery` data has another shape than one page, so it never shares `list`'s key. */
  infiniteList: (filters: DeploymentRequestListFilters) =>
    ['deployments', 'list', 'infinite', filters] as const,
  details: () => ['deployments', 'detail'] as const,
  detail: (id: string) => ['deployments', 'detail', id] as const,
  gate: (id: string) => ['deployments', 'detail', id, 'gate'] as const,
  verification: (id: string) => ['deployments', 'detail', id, 'verification'] as const,
  /** The deployments that ship one query request (#1035) — invalidated from the query page. */
  forQuery: (queryId: string) => ['deployments', 'for-query', queryId] as const,
};

export async function listDeploymentRequests(
  filters: DeploymentRequestListFilters = {},
): Promise<DeploymentRequestPage> {
  const params: Record<string, string | number> = {};
  if (filters.status) params.status = filters.status;
  if (filters.pipeline_id) params.pipeline_id = filters.pipeline_id;
  if (filters.environment) params.environment = filters.environment;
  if (filters.version) params.version = filters.version;
  if (filters.submitted_by) params.submitted_by = filters.submitted_by;
  if (filters.from) params.from = filters.from;
  if (filters.to) params.to = filters.to;
  if (filters.query_request_id) params.query_request_id = filters.query_request_id;
  if (typeof filters.page === 'number') params.page = filters.page;
  if (typeof filters.size === 'number') params.size = filters.size;
  const { data } = await apiClient.get<DeploymentRequestPage>(BASE, { params });
  return data;
}

export async function getDeploymentRequest(id: string): Promise<DeploymentRequest> {
  const { data } = await apiClient.get<DeploymentRequest>(`${BASE}/${id}`);
  return data;
}

export async function cancelDeploymentRequest(id: string): Promise<void> {
  await apiClient.post(`${BASE}/${id}/cancel`);
}

/** Reminds the people a review waits on (#1455); submitter only, at most once per cooldown. */
export async function nudgeDeploymentRequest(id: string): Promise<void> {
  await apiClient.post(`${BASE}/${id}/nudge`);
}

export async function getDeploymentGate(requestId: string): Promise<DeploymentGateStatus> {
  const { data } = await apiClient.get<DeploymentGateStatus>('/api/v1/deployment-gate', {
    params: { request_id: requestId },
  });
  return data;
}

/** Oldest first; `[]` for a request that was never verified (#1025). */
export async function getDeploymentVerificationSamples(
  id: string,
): Promise<DeploymentVerificationSample[]> {
  const { data } = await apiClient.get<DeploymentVerificationSample[]>(
    `${BASE}/${id}/verification-samples`,
  );
  return data;
}
