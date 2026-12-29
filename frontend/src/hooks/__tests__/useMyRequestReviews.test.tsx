import { beforeEach, describe, expect, it, vi } from 'vitest';
import { renderHook, waitFor } from '@testing-library/react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import type { ReactNode } from 'react';
import i18n from '@/i18n';
import {
  accessItem,
  apiRequestItem,
  deploymentItem,
  groupItem,
  queryItem,
} from '@/mocks/myRequests';
import type { ReviewProgress } from '@/types/api';
import {
  accessRequestToRow,
  apiRequestToRow,
  deploymentToRow,
  queryToRow,
  requestGroupToRow,
  type MyRequestRow,
} from '@/utils/myRequests';

const mocks = vi.hoisted(() => ({
  query: vi.fn(),
  api: vi.fn(),
  deployment: vi.fn(),
  group: vi.fn(),
}));

vi.mock('@/api/queries', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@/api/queries')>()),
  getQuery: mocks.query,
}));
vi.mock('@/api/apiRequests', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@/api/apiRequests')>()),
  getApiRequest: mocks.api,
}));
vi.mock('@/api/deploymentRequests', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@/api/deploymentRequests')>()),
  getDeploymentRequest: mocks.deployment,
}));
vi.mock('@/api/requestGroups', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@/api/requestGroups')>()),
  getRequestGroup: mocks.group,
}));

const { useMyRequestReviews } = await import('../useMyRequestReviews');
const { queryKeys } = await import('@/api/queries');

const t = i18n.t;
const progress: ReviewProgress = { current_stage: 1, required_approvals: 1, stages: [] };
const pending = { status: 'PENDING_REVIEW' as const };

function setup(rows: MyRequestRow[]) {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  const wrapper = ({ children }: { children: ReactNode }) => (
    <QueryClientProvider client={client}>{children}</QueryClientProvider>
  );
  return { client, ...renderHook(() => useMyRequestReviews(rows), { wrapper }) };
}

describe('useMyRequestReviews (#1457)', () => {
  beforeEach(() => {
    mocks.query.mockReset().mockResolvedValue({
      ...pending,
      review_progress: progress,
      review_decisions: [],
    });
    mocks.api.mockReset().mockResolvedValue({ ...pending, review_progress: progress });
    mocks.deployment.mockReset().mockResolvedValue({ ...pending, review_progress: progress });
    mocks.group.mockReset().mockResolvedValue(pending);
  });

  it('reads the detail of each row in review, by kind', async () => {
    const { client, result } = setup([
      queryToRow(queryItem(pending), t),
      apiRequestToRow(apiRequestItem(pending)),
      deploymentToRow(deploymentItem(pending)),
      requestGroupToRow(groupItem(pending), t),
    ]);
    expect(result.current.get('query:q-1')).toEqual({ state: 'loading' });
    const ready = { state: 'ready', progress, changesRequested: false, nudgeAvailableAt: null };
    await waitFor(() => expect(result.current.get('query:q-1')).toEqual(ready));
    await waitFor(() => expect(result.current.get('api:a-1')).toEqual(ready));
    await waitFor(() => expect(result.current.get('deployment:d-1')).toEqual(ready));
    await waitFor(() =>
      expect(result.current.get('group:g-1')).toEqual({ ...ready, progress: null }),
    );
    expect(mocks.query).toHaveBeenCalledWith('q-1');
    expect(mocks.api).toHaveBeenCalledWith('a-1');
    expect(mocks.deployment).toHaveBeenCalledWith('d-1');
    expect(mocks.group).toHaveBeenCalledWith('g-1');
    // The detail page reads the same entry.
    expect(client.getQueryData(queryKeys.detail('q-1'))).toBeDefined();
  });

  it('requests nothing for any other row', async () => {
    const { result } = setup([
      queryToRow(queryItem({ status: 'EXECUTED' }), t),
      queryToRow(queryItem({ id: 'q-2', status: 'PENDING_AI' }), t),
      apiRequestToRow(apiRequestItem({ status: 'REJECTED' })),
      requestGroupToRow(groupItem({ status: 'DRAFT' }), t),
      accessRequestToRow(accessItem({ status: 'PENDING' }), t),
    ]);
    await Promise.resolve();
    expect(result.current.size).toBe(0);
    for (const read of Object.values(mocks)) expect(read).not.toHaveBeenCalled();
  });

  it('flags a query a reviewer asked to change', async () => {
    mocks.query.mockResolvedValue({
      ...pending,
      review_progress: progress,
      review_decisions: [{ decision: 'REQUESTED_CHANGES' }],
    });
    const { result } = setup([queryToRow(queryItem(pending), t)]);
    await waitFor(() =>
      expect(result.current.get('query:q-1')).toMatchObject({ changesRequested: true }),
    );
  });

  it('passes on when the reviewers may be nudged', async () => {
    const nudge_available_at = '2026-12-29T12:00:00Z';
    mocks.deployment.mockResolvedValue({ ...pending, nudge_available_at });
    const { result } = setup([deploymentToRow(deploymentItem(pending))]);
    await waitFor(() =>
      expect(result.current.get('deployment:d-1')).toMatchObject({
        nudgeAvailableAt: nudge_available_at,
      }),
    );
  });

  it('waits on nobody once the detail shows the request was decided', async () => {
    mocks.api.mockResolvedValue({ status: 'APPROVED' });
    const { result } = setup([apiRequestToRow(apiRequestItem(pending))]);
    expect(result.current.get('api:a-1')).toEqual({ state: 'loading' });
    await waitFor(() => expect(result.current.has('api:a-1')).toBe(false));
  });

  it('reports a failed read on its own row only', async () => {
    mocks.api.mockRejectedValue(new Error('down'));
    const { result } = setup([
      queryToRow(queryItem(pending), t),
      apiRequestToRow(apiRequestItem(pending)),
    ]);
    await waitFor(() => expect(result.current.get('api:a-1')).toEqual({ state: 'error' }));
    await waitFor(() => expect(result.current.get('query:q-1')).toMatchObject({ state: 'ready' }));
  });
});
