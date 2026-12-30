import type {
  AccessRequest,
  ApiRequest,
  DeploymentRequest,
  PageEnvelope,
  QueryListItem,
  RequestGroup,
  RequestGroupItem,
} from '@/types/api';

/** `n` minutes before a fixed instant, so rows built from it have a known order. */
export const minutesAgo = (n: number): string =>
  new Date(Date.parse('2026-12-29T12:00:00Z') - n * 60_000).toISOString();

export function pageOf<T>(content: T[], page = 0, totalPages = 1): PageEnvelope<T> {
  return {
    content,
    page,
    size: 50,
    total_elements: totalPages > 1 ? totalPages * 50 : content.length,
    total_pages: content.length === 0 ? 0 : totalPages,
  };
}

export const queryItem = (overrides: Partial<QueryListItem> = {}): QueryListItem => ({
  id: 'q-1',
  datasource: { id: 'ds-1', name: 'orders-db' },
  submitted_by: { id: 'u-1', email: 'u@example.com', display_name: 'U' },
  query_type: 'SELECT',
  status: 'EXECUTED',
  risk_level: null,
  risk_score: null,
  ai_failed: false,
  scheduled_for: null,
  recurring: false,
  recurring_parent_id: null,
  created_at: minutesAgo(1),
  ...overrides,
});

export const apiRequestItem = (overrides: Partial<ApiRequest> = {}): ApiRequest =>
  ({
    id: 'a-1',
    connector_id: 'c-1',
    connector_name: 'Billing API',
    verb: 'POST',
    request_path: '/refunds',
    status: 'EXECUTED',
    created_at: minutesAgo(2),
    ...overrides,
  }) as ApiRequest;

export const deploymentItem = (overrides: Partial<DeploymentRequest> = {}): DeploymentRequest =>
  ({
    id: 'd-1',
    pipeline_id: 'p-1',
    pipeline_name: 'payments',
    environment_name: 'production',
    version: '2.4.1',
    status: 'EXECUTED',
    created_at: minutesAgo(3),
    ...overrides,
  }) as DeploymentRequest;

export const groupItem = (overrides: Partial<RequestGroup> = {}): RequestGroup =>
  ({
    id: 'g-1',
    name: 'Month-end close',
    status: 'EXECUTED',
    created_at: minutesAgo(4),
    items: [{ id: 'i-1' }, { id: 'i-2' }] as RequestGroupItem[],
    ...overrides,
  }) as RequestGroup;

export const accessItem = (overrides: Partial<AccessRequest> = {}): AccessRequest =>
  ({
    id: 'x-1',
    resource_kind: 'DATASOURCE',
    datasource_name: 'warehouse',
    connector_name: null,
    can_read: true,
    can_write: true,
    can_ddl: false,
    status: 'APPROVED',
    created_at: minutesAgo(5),
    ...overrides,
  }) as AccessRequest;
