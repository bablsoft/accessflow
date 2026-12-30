import { beforeEach, describe, expect, it, vi } from 'vitest';
import { act, renderHook, waitFor } from '@testing-library/react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import type { ReactNode } from 'react';
import '@/i18n';
import type { AuthUser } from '@/api/auth';
import {
  accessItem,
  apiRequestItem,
  deploymentItem,
  groupItem,
  minutesAgo,
  pageOf,
  queryItem,
} from '@/mocks/myRequests';

const mocks = vi.hoisted(() => ({
  queries: vi.fn(),
  apis: vi.fn(),
  deployments: vi.fn(),
  groups: vi.fn(),
  access: vi.fn(),
}));

vi.mock('@/api/queries', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@/api/queries')>()),
  listQueries: mocks.queries,
}));
vi.mock('@/api/apiRequests', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@/api/apiRequests')>()),
  listApiRequests: mocks.apis,
}));
vi.mock('@/api/deploymentRequests', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@/api/deploymentRequests')>()),
  listDeploymentRequests: mocks.deployments,
}));
vi.mock('@/api/requestGroups', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@/api/requestGroups')>()),
  listRequestGroups: mocks.groups,
}));
vi.mock('@/api/accessRequests', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@/api/accessRequests')>()),
  listMyAccessRequests: mocks.access,
}));

const { useAuthStore } = await import('@/store/authStore');
const { useMyRequests } = await import('../useMyRequests');
const { queryKeys } = await import('@/api/queries');

const signIn = (overrides: Partial<AuthUser> = {}) =>
  useAuthStore.setState({
    user: { id: 'u-1', permissions: ['QUERY_ADMIN'], ...overrides } as AuthUser,
    accessToken: 't',
  });

function setup() {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  const wrapper = ({ children }: { children: ReactNode }) => (
    <QueryClientProvider client={client}>{children}</QueryClientProvider>
  );
  return { client, ...renderHook(() => useMyRequests(), { wrapper }) };
}

describe('useMyRequests (#1457)', () => {
  beforeEach(() => {
    mocks.queries.mockReset().mockResolvedValue(pageOf([queryItem()]));
    mocks.apis.mockReset().mockResolvedValue(pageOf([apiRequestItem()]));
    mocks.deployments.mockReset().mockResolvedValue(pageOf([deploymentItem()]));
    mocks.groups.mockReset().mockResolvedValue(pageOf([groupItem()]));
    mocks.access.mockReset().mockResolvedValue(pageOf([accessItem()]));
    signIn();
  });

  it("asks every organization-wide list for the caller's own rows only, with no sort", async () => {
    const { result } = setup();
    expect(result.current.loading).toBe(true);
    await waitFor(() => expect(result.current.loading).toBe(false));
    const mine = { submitted_by: 'u-1', page: 0, size: 50 };
    for (const list of [mocks.apis, mocks.deployments, mocks.groups]) {
      expect(list).toHaveBeenCalledTimes(1);
      expect(list).toHaveBeenCalledWith(mine);
    }
    expect(mocks.queries).toHaveBeenCalledTimes(1);
    expect(mocks.queries).toHaveBeenCalledWith({ ...mine, exclude_occurrences: true });
    expect(mocks.access).toHaveBeenCalledWith({ page: 0, size: 50 });
    expect(result.current.rows.map((r) => r.kind)).toEqual([
      'query',
      'api',
      'deployment',
      'group',
      'access',
    ]);
    expect(result.current.hasMore).toBe(false);
    expect(result.current.errors).toEqual([]);
  });

  it('fetches nothing before the user is known', async () => {
    useAuthStore.setState({ user: null, accessToken: null });
    const { result } = setup();
    await Promise.resolve();
    expect(result.current.loading).toBe(true);
    for (const list of Object.values(mocks)) expect(list).not.toHaveBeenCalled();
  });

  it('neither fetches nor offers a kind whose governance domain is off', async () => {
    signIn({ governs_apis: false, governs_deployments: false });
    const { result } = setup();
    await waitFor(() => expect(result.current.loading).toBe(false));
    expect(result.current.kinds).toEqual(['query', 'group', 'access']);
    expect(result.current.rows.map((r) => r.kind)).toEqual(['query', 'group', 'access']);
    expect(result.current.recentRows.map((r) => r.kind)).toEqual(['query', 'group', 'access']);
    expect(mocks.apis).not.toHaveBeenCalled();
    expect(mocks.deployments).not.toHaveBeenCalled();
  });

  it('keeps access requests the user already filed when the surface is switched off', async () => {
    signIn({ offers_access_requests: false });
    const { result } = setup();
    await waitFor(() => expect(result.current.loading).toBe(false));
    expect(mocks.access).toHaveBeenCalled();
    expect(result.current.kinds).toContain('access');
    expect(result.current.recentRows.map((r) => r.kind)).toContain('access');
  });

  it('offers no access filter when the surface is off and the user filed none', async () => {
    mocks.access.mockResolvedValue(pageOf([]));
    signIn({ offers_access_requests: false });
    const { result } = setup();
    await waitFor(() => expect(result.current.loading).toBe(false));
    expect(result.current.kinds).not.toContain('access');
  });

  it('keeps the other kinds when one fails, and retries that one', async () => {
    mocks.apis.mockRejectedValueOnce(new Error('down'));
    const { result } = setup();
    await waitFor(() => expect(result.current.loading).toBe(false));
    expect(result.current.errors).toMatchObject([{ kind: 'api', affectsRecentRows: true }]);
    expect(result.current.rows.map((r) => r.kind)).toEqual([
      'query',
      'deployment',
      'group',
      'access',
    ]);

    act(() => result.current.errors[0]?.retry());
    await waitFor(() => expect(result.current.errors).toEqual([]));
    expect(result.current.rows.map((r) => r.kind)).toContain('api');
    expect(mocks.queries).toHaveBeenCalledTimes(1);
  });

  it('keeps a failed kind listed while it is being read again', async () => {
    mocks.apis.mockRejectedValueOnce(new Error('down'));
    const { result } = setup();
    await waitFor(() => expect(result.current.loading).toBe(false));
    expect(result.current.errors).toMatchObject([{ kind: 'api', retrying: false }]);

    let answer: (page: unknown) => void = () => {};
    mocks.apis.mockReturnValueOnce(new Promise((resolve) => (answer = resolve)));
    act(() => result.current.errors[0]?.retry());
    await waitFor(() =>
      expect(result.current.errors).toMatchObject([{ kind: 'api', retrying: true }]),
    );
    expect(result.current.loading).toBe(false);

    act(() => answer(pageOf([apiRequestItem()])));
    await waitFor(() => expect(result.current.errors).toEqual([]));
  });

  it('loads the next page of the kinds that have one, releasing the rows it was hiding', async () => {
    mocks.queries.mockImplementation(({ page }: { page: number }) =>
      Promise.resolve(
        page === 0
          ? pageOf([queryItem({ id: 'q-1', created_at: minutesAgo(3) })], 0, 2)
          : pageOf([queryItem({ id: 'q-2', created_at: minutesAgo(30) })], 1, 2),
      ),
    );
    const { result } = setup();
    await waitFor(() => expect(result.current.loading).toBe(false));
    // The group (4 min) and access (5 min) rows are older than the oldest loaded query.
    expect(result.current.rows.map((r) => r.id)).toEqual(['a-1', 'q-1', 'd-1']);
    expect(result.current.hasMore).toBe(true);
    // The newest page of each kind is all there, whatever the watermark hides.
    expect(result.current.recentRows.map((r) => r.id)).toEqual(['q-1', 'a-1', 'd-1', 'g-1', 'x-1']);

    act(() => result.current.loadOlder());
    await waitFor(() => expect(result.current.hasMore).toBe(false));
    expect(result.current.recentRows.map((r) => r.id)).toEqual(['q-1', 'a-1', 'd-1', 'g-1', 'x-1']);
    expect(result.current.rows.map((r) => r.id)).toEqual(['a-1', 'q-1', 'd-1', 'g-1', 'x-1', 'q-2']);
    expect(mocks.queries).toHaveBeenLastCalledWith({
      submitted_by: 'u-1',
      exclude_occurrences: true,
      page: 1,
      size: 50,
    });
    expect(mocks.apis).toHaveBeenCalledTimes(1);
  });

  it('keeps the loaded rows and the watermark when a later page fails, and retries that page', async () => {
    let failing = true;
    mocks.queries.mockImplementation(({ page }: { page: number }) => {
      if (page === 0) {
        return Promise.resolve(pageOf([queryItem({ created_at: minutesAgo(3) })], 0, 2));
      }
      return failing
        ? Promise.reject(new Error('down'))
        : Promise.resolve(pageOf([queryItem({ id: 'q-2', created_at: minutesAgo(30) })], 1, 2));
    });
    const { result } = setup();
    await waitFor(() => expect(result.current.loading).toBe(false));
    act(() => result.current.loadOlder());
    await waitFor(() =>
      expect(result.current.errors).toMatchObject([{ kind: 'query', affectsRecentRows: false }]),
    );
    expect(result.current.rows.map((r) => r.id)).toEqual(['a-1', 'q-1', 'd-1']);
    expect(result.current.hasMore).toBe(true);

    failing = false;
    mocks.queries.mockClear();
    act(() => result.current.errors[0]?.retry());
    await waitFor(() => expect(result.current.errors).toEqual([]));
    expect(result.current.rows.map((r) => r.id)).toContain('q-2');
    expect(mocks.queries.mock.calls.map(([filters]) => filters.page)).toEqual([1]);
  });

  it('is refreshed by the invalidation the WebSocket sends for the query list', async () => {
    const { client, result } = setup();
    await waitFor(() => expect(result.current.loading).toBe(false));
    mocks.queries.mockResolvedValue(pageOf([queryItem({ status: 'FAILED' })]));
    await act(() => client.invalidateQueries({ queryKey: queryKeys.lists() }));
    await waitFor(() => expect(result.current.rows[0]?.status).toBe('FAILED'));
    expect(mocks.apis).toHaveBeenCalledTimes(1);
  });
});
