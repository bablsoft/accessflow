import { beforeEach, describe, expect, it, vi } from 'vitest';
import { fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { App as AntdApp } from 'antd';
import { MemoryRouter, Route, Routes, useLocation } from 'react-router-dom';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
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
import type { ReviewProgress } from '@/types/api';

const mocks = vi.hoisted(() => ({
  queries: vi.fn(),
  apis: vi.fn(),
  deployments: vi.fn(),
  groups: vi.fn(),
  access: vi.fn(),
  getQuery: vi.fn(),
  getGroup: vi.fn(),
  nudgeQuery: vi.fn(),
}));

vi.mock('@/api/queries', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@/api/queries')>()),
  listQueries: mocks.queries,
  getQuery: mocks.getQuery,
  nudgeQuery: mocks.nudgeQuery,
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
  getRequestGroup: mocks.getGroup,
}));
vi.mock('@/api/accessRequests', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@/api/accessRequests')>()),
  listMyAccessRequests: mocks.access,
}));

const { useAuthStore } = await import('@/store/authStore');
const { MyRequestsPage } = await import('./MyRequestsPage');

const signIn = (overrides: Partial<AuthUser> = {}) =>
  useAuthStore.setState({
    user: {
      id: 'u-1',
      permissions: ['QUERY_SUBMIT_SELECT', 'QUERY_SUBMIT_DML'],
      ...overrides,
    } as AuthUser,
    accessToken: 't',
  });

function LocationProbe() {
  const { pathname, search } = useLocation();
  return <div data-testid="location">{`${pathname}${search}`}</div>;
}
const location = () => screen.getByTestId('location').textContent;

function renderPage(url = '/my-requests') {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  return render(
    <QueryClientProvider client={client}>
      <MemoryRouter initialEntries={[url]}>
        <AntdApp>
          <LocationProbe />
          <Routes>
            <Route path="/my-requests" element={<MyRequestsPage />} />
            <Route path="*" element={null} />
          </Routes>
        </AntdApp>
      </MemoryRouter>
    </QueryClientProvider>,
  );
}

const rowOf = (text: string) => screen.getByText(text).closest('tr') as HTMLElement;

function pick(selectLabel: string, option: string) {
  fireEvent.mouseDown(screen.getByLabelText(selectLabel));
  const popup = [...document.querySelectorAll('.ant-select-dropdown')].at(-1) as HTMLElement;
  fireEvent.click(within(popup).getByText(option, { selector: '.ant-select-item-option-content' }));
}

const progress: ReviewProgress = {
  current_stage: 1,
  required_approvals: 2,
  stages: [
    {
      stage: 1,
      approvals_granted: 1,
      state: 'CURRENT',
      pending_approvers: [
        { user: { id: 'u-bob', email: 'bob@example.com', display_name: 'Bob' } },
      ],
    },
  ],
};

describe('MyRequestsPage (#1457)', () => {
  beforeEach(() => {
    mocks.queries.mockReset().mockResolvedValue(pageOf([queryItem()]));
    mocks.apis.mockReset().mockResolvedValue(pageOf([apiRequestItem()]));
    mocks.deployments.mockReset().mockResolvedValue(pageOf([deploymentItem()]));
    mocks.groups.mockReset().mockResolvedValue(pageOf([groupItem()]));
    mocks.access.mockReset().mockResolvedValue(pageOf([accessItem()]));
    mocks.getQuery.mockReset();
    signIn();
  });

  it('lists all five kinds, newest first, and asks for no detail when nothing is in review', async () => {
    const { container } = renderPage();
    await screen.findByText('orders-db');
    const kinds = [...container.querySelectorAll('tbody tr.ant-table-row')].map(
      (row) => row.querySelector('td')?.textContent,
    );
    expect(kinds).toEqual([
      'Query',
      'API request',
      'Deployment',
      'Request group',
      'Access request',
    ]);
    expect(within(rowOf('POST /refunds')).getByText('Billing API')).toBeInTheDocument();
    expect(within(rowOf('payments')).getByText('2.4.1 → production')).toBeInTheDocument();
    expect(within(rowOf('Month-end close')).getByText('2 steps')).toBeInTheDocument();
    expect(within(rowOf('warehouse')).getByText('Read, Write')).toBeInTheDocument();
    expect(within(rowOf('orders-db')).getByText('—')).toBeInTheDocument();
    expect(screen.getByText('5 requests')).toBeInTheDocument();
    expect(screen.queryByText('Load older requests')).not.toBeInTheDocument();
    expect(mocks.getQuery).not.toHaveBeenCalled();
  });

  it('says who a request in review is waiting on, reading that one detail only', async () => {
    mocks.queries.mockResolvedValue(
      pageOf([
        queryItem({ id: 'q-p', status: 'PENDING_REVIEW', datasource: { id: 'd', name: 'ledger' } }),
        queryItem({ id: 'q-e' }),
      ]),
    );
    mocks.getQuery.mockResolvedValue({
      status: 'PENDING_REVIEW',
      review_progress: progress,
      review_decisions: [],
    });
    renderPage();
    expect(await screen.findByText('1 of 2 approvals')).toBeInTheDocument();
    expect(within(rowOf('ledger')).getByText('Bob')).toBeInTheDocument();
    expect(mocks.getQuery.mock.calls).toEqual([['q-p']]);
  });

  it('shows "Changes requested" instead of the approvers', async () => {
    mocks.queries.mockResolvedValue(pageOf([queryItem({ status: 'PENDING_REVIEW' })]));
    mocks.getQuery.mockResolvedValue({
      status: 'PENDING_REVIEW',
      review_progress: progress,
      review_decisions: [{ decision: 'REQUESTED_CHANGES' }],
    });
    renderPage();
    expect(await screen.findByText('Changes requested')).toBeInTheDocument();
    expect(screen.queryByText('Bob')).not.toBeInTheDocument();
  });

  it('says so when who a request waits on could not be read', async () => {
    mocks.queries.mockResolvedValue(pageOf([queryItem({ status: 'PENDING_REVIEW' })]));
    mocks.getQuery.mockRejectedValue(new Error('down'));
    renderPage();
    expect(await screen.findByText('Could not be loaded')).toBeInTheDocument();
  });

  it('reads details for the visible table page only', async () => {
    mocks.queries.mockResolvedValue(
      pageOf(
        Array.from({ length: 25 }, (_, i) =>
          queryItem({ id: `q-${i}`, status: 'PENDING_REVIEW', created_at: minutesAgo(i) }),
        ),
      ),
    );
    signIn({ governs_apis: false, governs_deployments: false });
    mocks.groups.mockResolvedValue(pageOf([]));
    mocks.access.mockResolvedValue(pageOf([]));
    mocks.getQuery.mockResolvedValue({ status: 'PENDING_REVIEW', review_decisions: [] });
    renderPage();
    await screen.findByText('25 requests');
    await waitFor(() => expect(mocks.getQuery).toHaveBeenCalledTimes(20));
    expect(mocks.getQuery).not.toHaveBeenCalledWith('q-20');
    fireEvent.click(screen.getByLabelText('Page 2'));
    await waitFor(() => expect(mocks.getQuery).toHaveBeenCalledTimes(25));

    // A filter starts from the first page again.
    pick('Filter by status', 'In review');
    await waitFor(() => expect(location()).toBe('/my-requests?status=in_review'));
    expect(screen.getByLabelText('Page 1')).toHaveAttribute('aria-current', 'page');
  });

  it('filters by type and status, keeping both in the URL', async () => {
    mocks.apis.mockResolvedValue(pageOf([apiRequestItem({ status: 'REJECTED' })]));
    renderPage();
    await screen.findByText('orders-db');
    pick('Filter by status', 'Declined or failed');
    await waitFor(() => expect(screen.queryByText('orders-db')).not.toBeInTheDocument());
    expect(screen.getByText('POST /refunds')).toBeInTheDocument();
    expect(location()).toBe('/my-requests?status=declined');

    pick('Filter by status', 'All statuses');
    await waitFor(() => expect(location()).toBe('/my-requests'));
    pick('Filter by type', 'Deployment');
    await waitFor(() => expect(location()).toBe('/my-requests?kind=deployment'));
    expect(screen.getByText('payments')).toBeInTheDocument();
    expect(screen.queryByText('POST /refunds')).not.toBeInTheDocument();
  });

  it('starts from the filters in the URL and ignores unknown ones', async () => {
    renderPage('/my-requests?kind=api,group,nope&status=done');
    await screen.findByText('POST /refunds');
    expect(screen.getByText('Month-end close')).toBeInTheDocument();
    expect(screen.queryByText('orders-db')).not.toBeInTheDocument();
    expect(screen.getByText('2 requests')).toBeInTheDocument();
  });

  it('loads older requests, also when nothing loaded so far matches the filter', async () => {
    mocks.queries.mockImplementation(({ page }: { page: number }) =>
      Promise.resolve(
        page === 0
          ? pageOf([queryItem({ created_at: minutesAgo(10) })], 0, 2)
          : pageOf(
              [
                queryItem({
                  id: 'q-old',
                  status: 'FAILED',
                  datasource: { id: 'd', name: 'archive' },
                  created_at: minutesAgo(90),
                }),
              ],
              1,
              2,
            ),
      ),
    );
    renderPage('/my-requests?status=declined');
    expect(
      await screen.findByText('No matches among the requests loaded so far'),
    ).toBeInTheDocument();
    expect(screen.getByText('Found so far: 0')).toBeInTheDocument();
    fireEvent.click(screen.getByText('Load older requests'));
    expect(await screen.findByText('archive')).toBeInTheDocument();
    expect(screen.queryByText('Load older requests')).not.toBeInTheDocument();
  });

  it('says that no request matches once everything is loaded', async () => {
    renderPage('/my-requests?status=draft');
    expect(await screen.findByText('No requests match these filters')).toBeInTheDocument();
  });

  it('opens the detail page of a row', async () => {
    renderPage();
    await screen.findByText('orders-db');
    fireEvent.click(rowOf('payments'));
    expect(location()).toBe('/deployments/d-1');
  });

  it('shows a failed kind inline with Retry and still renders the rest', async () => {
    mocks.apis.mockRejectedValueOnce(new Error('down'));
    renderPage();
    const error = await screen.findByTestId('my-requests-error-api');
    expect(error).toHaveTextContent('Your API requests could not be loaded.');
    expect(screen.getByText('orders-db')).toBeInTheDocument();
    fireEvent.click(within(error).getByText('Retry'));
    expect(await screen.findByText('POST /refunds')).toBeInTheDocument();
    expect(screen.queryByTestId('my-requests-error-api')).not.toBeInTheDocument();
  });

  it('does not claim "no matches" for a kind that could not be read', async () => {
    mocks.apis.mockRejectedValue(new Error('down'));
    renderPage('/my-requests?kind=api');
    expect(await screen.findByText('No requests to show')).toBeInTheDocument();
    expect(screen.queryByText('No requests match these filters')).not.toBeInTheDocument();
  });

  it('still says "no matches" when only a filtered-out kind failed', async () => {
    mocks.apis.mockRejectedValue(new Error('down'));
    renderPage('/my-requests?kind=query&status=draft');
    expect(await screen.findByText('No requests match these filters')).toBeInTheDocument();
  });

  it('refreshes every kind on demand', async () => {
    renderPage();
    await screen.findByText('orders-db');
    fireEvent.click(screen.getByText('Refresh'));
    await waitFor(() => {
      for (const list of [mocks.queries, mocks.apis, mocks.deployments, mocks.groups, mocks.access]) {
        expect(list).toHaveBeenCalledTimes(2);
      }
    });
  });

  it('links to the full lists of the kinds the organization governs', async () => {
    signIn({ governs_apis: false });
    renderPage();
    await screen.findByText('orders-db');
    expect(screen.getByText('All queries')).toHaveAttribute('href', '/queries');
    expect(screen.getByText('All access requests')).toHaveAttribute('href', '/access-requests');
    expect(screen.queryByText('All API requests')).not.toBeInTheDocument();
  });

  describe('row actions (#1458)', () => {
    const inReview = { status: 'PENDING_REVIEW', review_decisions: [] };

    it('nudges the reviewers of a request in review without opening it', async () => {
      mocks.queries.mockResolvedValue(pageOf([queryItem({ status: 'PENDING_REVIEW' })]));
      mocks.getQuery.mockResolvedValue({ ...inReview, nudge_available_at: '2026-01-01T00:00:00Z' });
      mocks.nudgeQuery.mockReset().mockResolvedValue(undefined);
      renderPage();
      fireEvent.click(await screen.findByLabelText('Nudge reviewers: orders-db'));
      expect(await screen.findByText('The reviewers have been reminded')).toBeInTheDocument();
      expect(mocks.nudgeQuery.mock.calls).toEqual([['q-1']]);
      expect(location()).toBe('/my-requests');
    });

    it('does not open the row when the button is still disabled', async () => {
      mocks.queries.mockResolvedValue(pageOf([queryItem({ status: 'PENDING_REVIEW' })]));
      mocks.getQuery.mockResolvedValue({ ...inReview, nudge_available_at: '2999-01-01T00:00:00Z' });
      renderPage();
      const nudge = await screen.findByLabelText('Nudge reviewers: orders-db');
      expect(nudge).toBeDisabled();
      // What the browser delivers for a click on a disabled button: the event of its wrapper.
      fireEvent.click(nudge.parentElement!);
      expect(location()).toBe('/my-requests');
    });

    it('offers no nudge where the server gives none, nor for a request group', async () => {
      mocks.queries.mockResolvedValue(pageOf([queryItem({ status: 'PENDING_REVIEW' })]));
      mocks.getQuery.mockResolvedValue(inReview);
      mocks.groups.mockResolvedValue(pageOf([groupItem({ status: 'PENDING_REVIEW' })]));
      mocks.getGroup.mockReset().mockResolvedValue(inReview);
      renderPage();
      await waitFor(() => expect(screen.getAllByText('awaiting reviewer')).toHaveLength(2));
      expect(screen.queryByText('Nudge reviewers')).toBeNull();
    });

    it('opens the editor of the kind with the declined request', async () => {
      mocks.queries.mockResolvedValue(pageOf([queryItem({ status: 'CANCELLED' })]));
      mocks.apis.mockResolvedValue(pageOf([apiRequestItem({ status: 'REJECTED' })]));
      mocks.deployments.mockResolvedValue(pageOf([deploymentItem({ status: 'REJECTED' })]));
      const { unmount } = renderPage();
      await screen.findByText('orders-db');
      expect(within(rowOf('payments')).queryByText('Edit and resubmit')).toBeNull();
      fireEvent.click(screen.getByLabelText('Edit and resubmit: orders-db'));
      expect(location()).toBe('/editor?resubmit=q-1');
      unmount();

      renderPage();
      fireEvent.click(await screen.findByLabelText('Edit and resubmit: POST /refunds'));
      expect(location()).toBe('/api-editor?resubmit=a-1');
    });

    it('offers no resubmission for one run of a recurring series', async () => {
      mocks.queries.mockResolvedValue(
        pageOf([queryItem({ status: 'FAILED', recurring_parent_id: 'q-series' })]),
      );
      renderPage();
      await screen.findByText('orders-db');
      expect(screen.queryByText('Edit and resubmit')).toBeNull();
    });

    it('tags a declined request that was resubmitted, even when the newer one is filtered out', async () => {
      mocks.queries.mockResolvedValue(
        pageOf([
          queryItem({
            id: 'q-2',
            datasource: { id: 'd', name: 'newer' },
            resubmission_of_id: 'q-1',
          }),
          queryItem({ status: 'REJECTED', created_at: minutesAgo(9) }),
        ]),
      );
      renderPage('/my-requests?status=declined');
      await screen.findByText('orders-db');
      expect(screen.queryByText('newer')).toBeNull();
      expect(within(rowOf('orders-db')).getByText('Resubmitted')).toBeInTheDocument();
    });
  });

  describe('with nothing submitted', () => {
    beforeEach(() => {
      for (const list of [mocks.queries, mocks.apis, mocks.deployments, mocks.groups, mocks.access]) {
        list.mockResolvedValue(pageOf([]));
      }
    });

    it('offers the editor to a user who can use it', async () => {
      renderPage();
      await screen.findByText('You have not submitted anything yet');
      fireEvent.click(screen.getByText('Open the SQL editor'));
      expect(location()).toBe('/editor');
    });

    it('does not offer the editor to a read-only user', async () => {
      signIn({ permissions: ['QUERY_SUBMIT_SELECT'] });
      renderPage();
      await screen.findByText('You have not submitted anything yet');
      expect(screen.queryByText('Open the SQL editor')).not.toBeInTheDocument();
    });

    it('does not claim nothing was submitted while a kind has failed', async () => {
      mocks.groups.mockRejectedValue(new Error('down'));
      renderPage();
      await screen.findByText('No requests to show');
      expect(screen.queryByText('You have not submitted anything yet')).not.toBeInTheDocument();
    });

    it('nor while that kind is being read again', async () => {
      mocks.groups.mockRejectedValueOnce(new Error('down'));
      renderPage();
      const error = await screen.findByTestId('my-requests-error-group');
      mocks.groups.mockReturnValue(new Promise(() => {}));
      const retry = within(error).getByText('Retry').closest('button')!;
      fireEvent.click(retry);
      await waitFor(() => expect(retry).toHaveClass('ant-btn-loading'));
      expect(screen.getByTestId('my-requests-error-group')).toBeInTheDocument();
      expect(screen.getByText('No requests to show')).toBeInTheDocument();
      expect(screen.queryByText('You have not submitted anything yet')).not.toBeInTheDocument();
    });
  });
});
