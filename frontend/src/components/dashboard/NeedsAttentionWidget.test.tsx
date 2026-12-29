import type { ReactNode } from 'react';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { act, fireEvent, render, renderHook, screen, waitFor, within } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import '@/i18n';
import type { AuthUser } from '@/api/auth';
import { apiRequestItem, deploymentItem, groupItem, pageOf, queryItem } from '@/mocks/myRequests';

const mocks = vi.hoisted(() => ({
  queries: vi.fn(),
  apis: vi.fn(),
  deployments: vi.fn(),
  groups: vi.fn(),
  access: vi.fn(),
  getQuery: vi.fn(),
  getApiRequest: vi.fn(),
  getDeploymentRequest: vi.fn(),
  getRequestGroup: vi.fn(),
}));

vi.mock('@/api/queries', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@/api/queries')>()),
  listQueries: mocks.queries,
  getQuery: mocks.getQuery,
}));
vi.mock('@/api/apiRequests', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@/api/apiRequests')>()),
  listApiRequests: mocks.apis,
  getApiRequest: mocks.getApiRequest,
}));
vi.mock('@/api/deploymentRequests', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@/api/deploymentRequests')>()),
  listDeploymentRequests: mocks.deployments,
  getDeploymentRequest: mocks.getDeploymentRequest,
}));
vi.mock('@/api/requestGroups', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@/api/requestGroups')>()),
  listRequestGroups: mocks.groups,
  getRequestGroup: mocks.getRequestGroup,
}));
vi.mock('@/api/accessRequests', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@/api/accessRequests')>()),
  listMyAccessRequests: mocks.access,
}));

const { useAuthStore } = await import('@/store/authStore');
const { useMyRequests } = await import('@/hooks/useMyRequests');
const { NeedsAttentionWidget } = await import('./NeedsAttentionWidget');

const HOUR = 3_600_000;
const hoursAgo = (n: number) => new Date(Date.now() - n * HOUR).toISOString();
const EMPTY_TITLE = 'Nothing needs you right now';

const newClient = () =>
  new QueryClient({ defaultOptions: { queries: { retry: false, staleTime: 30_000 } } });

function wrapperFor(client: QueryClient) {
  return ({ children }: { children: ReactNode }) => (
    <QueryClientProvider client={client}>
      <MemoryRouter>{children}</MemoryRouter>
    </QueryClientProvider>
  );
}

const renderWidget = (client = newClient()) =>
  render(<NeedsAttentionWidget />, { wrapper: wrapperFor(client) });

const linksIn = (el: HTMLElement) =>
  [...el.querySelectorAll('a')].map((a) => [a.textContent, a.getAttribute('href')]);

describe('NeedsAttentionWidget (#1459)', () => {
  beforeEach(() => {
    for (const mock of Object.values(mocks)) mock.mockReset().mockResolvedValue(pageOf([]));
    useAuthStore.setState({
      user: { id: 'u-1', permissions: ['QUERY_SUBMIT_SELECT'] } as unknown as AuthUser,
      accessToken: 't',
    });
  });

  it('shows the three buckets with counts, three newest rows each, and reads lists only', async () => {
    mocks.queries.mockResolvedValue(
      pageOf([
        ...[1, 2, 3, 4].map((n) =>
          queryItem({
            id: `q-${n}`,
            datasource: { id: `ds-${n}`, name: `db-${n}` },
            status: 'REJECTED',
            created_at: hoursAgo(n),
          }),
        ),
        queryItem({ id: 'q-9', status: 'PENDING_REVIEW', created_at: hoursAgo(50) }),
      ]),
    );
    mocks.apis.mockResolvedValue(
      pageOf([apiRequestItem({ status: 'APPROVED', created_at: hoursAgo(5) })]),
    );
    mocks.groups.mockResolvedValue(
      pageOf([groupItem({ status: 'APPROVED', created_at: hoursAgo(1) })]),
    );
    mocks.deployments.mockResolvedValue(
      pageOf([deploymentItem({ status: 'APPROVED', created_at: hoursAgo(1) })]),
    );
    renderWidget();

    const declined = await screen.findByTestId('needs-attention-declined');
    expect(within(declined).getByRole('heading', { level: 3 })).toHaveTextContent(
      'Declined or failed',
    );
    expect(within(declined).getByText('4')).toBeInTheDocument();
    expect(linksIn(declined)).toEqual([
      ['db-1', '/queries/q-1'],
      ['db-2', '/queries/q-2'],
      ['db-3', '/queries/q-3'],
    ]);
    expect(within(declined).getByText('1h ago')).toBeInTheDocument();
    expect(within(declined).getAllByRole('img', { name: 'Query' })).toHaveLength(3);

    expect(linksIn(screen.getByTestId('needs-attention-readyToRun'))).toEqual([
      ['Month-end close', '/request-groups/g-1'],
      ['POST /refunds', '/api-requests/a-1'],
    ]);
    expect(linksIn(screen.getByTestId('needs-attention-waitingLong'))).toEqual([
      ['orders-db', '/queries/q-9'],
    ]);

    expect(screen.getByText('From your recent requests:')).toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'All declined or failed' })).toHaveAttribute(
      'href',
      '/my-requests?status=declined',
    );
    expect(screen.getByRole('link', { name: 'My requests' })).toHaveAttribute(
      'href',
      '/my-requests',
    );

    for (const list of [mocks.queries, mocks.apis, mocks.deployments, mocks.groups, mocks.access]) {
      expect(list).toHaveBeenCalledTimes(1);
    }
    for (const detail of [
      mocks.getQuery,
      mocks.getApiRequest,
      mocks.getDeploymentRequest,
      mocks.getRequestGroup,
    ]) {
      expect(detail).not.toHaveBeenCalled();
    }
  });

  it('leaves out an empty bucket and, without declined requests, their link', async () => {
    mocks.queries.mockResolvedValue(pageOf([queryItem({ status: 'APPROVED' })]));
    renderWidget();
    expect(await screen.findByTestId('needs-attention-readyToRun')).toBeInTheDocument();
    expect(screen.queryByTestId('needs-attention-declined')).not.toBeInTheDocument();
    expect(screen.queryByTestId('needs-attention-waitingLong')).not.toBeInTheDocument();
    expect(screen.queryByRole('link', { name: 'All declined or failed' })).not.toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'My requests' })).toBeInTheDocument();
  });

  it('shows a skeleton first, then says so when nothing needs the user', async () => {
    mocks.queries.mockResolvedValue(pageOf([queryItem()]));
    const { container } = renderWidget();
    expect(container.querySelector('.ant-skeleton')).not.toBeNull();
    expect(screen.queryByText(EMPTY_TITLE)).not.toBeInTheDocument();
    expect(await screen.findByText(EMPTY_TITLE)).toBeInTheDocument();
    expect(container.querySelector('.ant-skeleton')).toBeNull();
    expect(screen.getByRole('link', { name: 'My requests' })).toHaveAttribute(
      'href',
      '/my-requests',
    );
  });

  it('never claims nothing needs the user while a kind is unread, and retries every failed one', async () => {
    mocks.queries.mockRejectedValueOnce(new Error('down'));
    mocks.apis.mockRejectedValueOnce(new Error('down'));
    renderWidget();
    expect(await screen.findByRole('alert')).toHaveTextContent("Couldn't load this");
    expect(screen.queryByText(EMPTY_TITLE)).not.toBeInTheDocument();

    fireEvent.click(screen.getByRole('button', { name: /retry/i }));
    expect(await screen.findByText(EMPTY_TITLE)).toBeInTheDocument();
    expect(mocks.queries).toHaveBeenCalledTimes(2);
    expect(mocks.apis).toHaveBeenCalledTimes(2);
    expect(mocks.groups).toHaveBeenCalledTimes(1);
  });

  it('shows that a retry is under way when there is no bucket to show', async () => {
    mocks.queries.mockRejectedValueOnce(new Error('down'));
    const { container } = renderWidget();
    await screen.findByRole('alert');

    let answer: (page: unknown) => void = () => {};
    mocks.queries.mockReturnValueOnce(new Promise((resolve) => (answer = resolve)));
    fireEvent.click(screen.getByRole('button', { name: /retry/i }));
    await waitFor(() => expect(container.querySelector('.ant-skeleton')).not.toBeNull());
    expect(screen.queryByRole('alert')).not.toBeInTheDocument();

    act(() => answer(pageOf([])));
    expect(await screen.findByText(EMPTY_TITLE)).toBeInTheDocument();
  });

  it('does not report a Load older that failed on the My requests page before', async () => {
    mocks.queries.mockImplementation(({ page }: { page: number }) =>
      page === 0
        ? Promise.resolve(pageOf([queryItem({ status: 'APPROVED' })], 0, 2))
        : Promise.reject(new Error('down')),
    );
    const client = newClient();
    const inbox = renderHook(() => useMyRequests(), { wrapper: wrapperFor(client) });
    await waitFor(() => expect(inbox.result.current.loading).toBe(false));
    act(() => inbox.result.current.loadOlder());
    await waitFor(() => expect(inbox.result.current.errors).toHaveLength(1));
    inbox.unmount();

    // A failed read makes the kind stale, so the widget reads it again; that read stays open here.
    mocks.queries.mockReset().mockReturnValue(new Promise(() => {}));
    renderWidget(client);
    expect(await screen.findByTestId('needs-attention-readyToRun')).toBeInTheDocument();
    expect(mocks.queries).toHaveBeenCalledTimes(1);
    expect(screen.queryByTestId('needs-attention-error-query')).not.toBeInTheDocument();
  });

  it('keeps the buckets when one kind fails, and names that kind', async () => {
    mocks.apis.mockRejectedValueOnce(new Error('down'));
    mocks.queries.mockResolvedValue(pageOf([queryItem({ status: 'APPROVED' })]));
    renderWidget();
    const error = await screen.findByTestId('needs-attention-error-api');
    expect(error).toHaveTextContent('Your API requests could not be loaded.');
    expect(screen.getByTestId('needs-attention-readyToRun')).toBeInTheDocument();

    fireEvent.click(within(error).getByRole('button', { name: /retry/i }));
    await waitFor(() =>
      expect(screen.queryByTestId('needs-attention-error-api')).not.toBeInTheDocument(),
    );
    expect(mocks.queries).toHaveBeenCalledTimes(1);
  });
});
