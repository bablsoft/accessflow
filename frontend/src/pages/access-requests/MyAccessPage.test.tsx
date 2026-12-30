import { beforeEach, describe, expect, it, vi } from 'vitest';
import { fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { App as AntdApp } from 'antd';
import { MemoryRouter, Route, Routes, useLocation } from 'react-router-dom';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import '@/i18n';
import {
  accessDetail,
  accessSource,
  datasourceAccess,
  hoursFromNow,
} from '@/mocks/myAccess';
import type { MyDatasourceAccess } from '@/types/api';
import type { AuthUser } from '@/api/auth';
import { useAuthStore } from '@/store/authStore';

const getMyAccess = vi.fn();
const getMyDatasourceAccess = vi.fn();
const listRequestableDatasources = vi.fn();
const listMyAccessRequests = vi.fn();

vi.mock('@/api/myAccess', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@/api/myAccess')>()),
  getMyAccess: (...args: unknown[]) => getMyAccess(...args),
  getMyDatasourceAccess: (...args: unknown[]) => getMyDatasourceAccess(...args),
}));

vi.mock('@/api/accessRequests', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@/api/accessRequests')>()),
  listRequestableDatasources: (...args: unknown[]) => listRequestableDatasources(...args),
  listMyAccessRequests: (...args: unknown[]) => listMyAccessRequests(...args),
}));

const { MyAccessPage } = await import('./MyAccessPage');

const DS_ID = '3b1c2d4e-0000-4000-8000-000000000001';
const OTHER_ID = '3b1c2d4e-0000-4000-8000-000000000002';
const THIRD_ID = '3b1c2d4e-0000-4000-8000-000000000003';

function LocationProbe() {
  const { pathname, search } = useLocation();
  return <div data-testid="location">{`${pathname}${search}`}</div>;
}

function renderPage() {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  return render(
    <QueryClientProvider client={client}>
      <MemoryRouter initialEntries={['/my-access']}>
        <AntdApp>
          <Routes>
            <Route path="/my-access" element={<MyAccessPage />} />
            <Route path="/access-requests" element={<LocationProbe />} />
          </Routes>
        </AntdApp>
      </MemoryRouter>
    </QueryClientProvider>,
  );
}

const held = (overrides: Partial<MyDatasourceAccess> = {}) =>
  datasourceAccess({ datasource_id: DS_ID, name: 'orders', ...overrides });

const heldSection = () => within(screen.getByRole('region', { name: 'Your access' }));
const availableSection = () => within(screen.getByRole('region', { name: 'Available to request' }));

describe('MyAccessPage', () => {
  beforeEach(() => {
    getMyAccess.mockReset().mockResolvedValue({ query_admin: false, datasources: [held()] });
    getMyDatasourceAccess.mockReset().mockResolvedValue(accessDetail());
    listRequestableDatasources.mockReset().mockResolvedValue([
      { id: DS_ID, name: 'orders' },
      { id: OTHER_ID, name: 'billing' },
      { id: THIRD_ID, name: 'warehouse' },
    ]);
    listMyAccessRequests.mockReset().mockResolvedValue({ content: [] });
    useAuthStore.setState({ user: null });
  });

  it('shows capabilities, sources and expiry for each datasource held', async () => {
    getMyAccess.mockResolvedValue({
      query_admin: false,
      datasources: [
        held({
          can_write: true,
          expires_at: hoursFromNow(50),
          sources: [
            accessSource({
              can_write: true,
              expires_at: hoursFromNow(2),
              access_request_id: 'req-1',
            }),
            accessSource({
              kind: 'GROUP',
              group_name: 'analysts',
              expires_at: hoursFromNow(50),
            }),
          ],
        }),
        held({ datasource_id: THIRD_ID, name: 'warehouse', db_type: 'SNOWFLAKE' }),
      ],
    });
    renderPage();

    const row = within((await screen.findByText('orders')).closest('tr') as HTMLElement);
    expect(row.getByText('PostgreSQL')).toBeInTheDocument();
    expect(row.getByText('Read')).toBeInTheDocument();
    expect(row.getByText('Write')).toBeInTheDocument();
    expect(row.queryByText('DDL')).not.toBeInTheDocument();
    expect(row.getByText('Temporary, Group: analysts')).toBeInTheDocument();
    expect(row.getByText('2d 2h left')).toBeInTheDocument();
    // Write access ends with the temporary grant, two days before the row does.
    expect(row.getByText('Some access ends sooner')).toBeInTheDocument();

    const standing = within(screen.getByText('warehouse').closest('tr') as HTMLElement);
    expect(standing.getByText('Direct')).toBeInTheDocument();
    expect(standing.getByText('No expiry')).toBeInTheDocument();
    expect(standing.queryByText('Some access ends sooner')).not.toBeInTheDocument();
  });

  it('marks a grant that ended after the page was loaded', async () => {
    getMyAccess.mockResolvedValue({
      query_admin: false,
      datasources: [held({ expires_at: hoursFromNow(-2) })],
    });
    renderPage();
    expect(await screen.findByText('Expired')).toBeInTheDocument();
  });

  it('offers "Request more" only where a request could be approved', async () => {
    getMyAccess.mockResolvedValue({
      query_admin: false,
      datasources: [
        held({ jit_requestable: true }),
        held({ datasource_id: THIRD_ID, name: 'warehouse', jit_requestable: false }),
      ],
    });
    renderPage();

    await screen.findByText('orders');
    expect(screen.queryByRole('button', { name: 'Request more: warehouse' })).toBeNull();
    fireEvent.click(screen.getByRole('button', { name: 'Request more: orders' }));
    expect(await screen.findByTestId('location')).toHaveTextContent(
      `/access-requests?datasource_id=${DS_ID}&reason=browse`,
    );
  });

  it('lists what else can be requested, without what is already held', async () => {
    renderPage();

    await screen.findByText('billing');
    expect(availableSection().getByText('warehouse')).toBeInTheDocument();
    expect(availableSection().queryByText('orders')).not.toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: 'Request access: billing' }));
    expect(await screen.findByTestId('location')).toHaveTextContent(
      `/access-requests?datasource_id=${OTHER_ID}&reason=browse`,
    );
  });

  it('tags the datasources with a pending request', async () => {
    listMyAccessRequests.mockResolvedValue({
      content: [
        { id: 'req-1', datasource_id: OTHER_ID },
        { id: 'req-2', datasource_id: null, connector_id: 'conn-1' },
      ],
    });
    renderPage();

    const pending = await screen.findByText('Request pending');
    expect(pending.closest('tr')).toHaveTextContent('billing');
    expect(listMyAccessRequests).toHaveBeenCalledWith({ status: 'PENDING', size: 50 });
  });

  it('filters the requestable list by name', async () => {
    renderPage();
    await screen.findByText('billing');

    const filter = screen.getByRole('textbox', { name: 'Filter by name' });
    fireEvent.change(filter, { target: { value: ' WARE ' } });
    expect(screen.queryByText('billing')).not.toBeInTheDocument();
    expect(screen.getByText('warehouse')).toBeInTheDocument();
    // The filter belongs to the second list only.
    expect(heldSection().getByText('orders')).toBeInTheDocument();

    fireEvent.change(filter, { target: { value: 'nothing' } });
    expect(screen.getByText('No datasource matches this name')).toBeInTheDocument();
  });

  it('says so when everything requestable is already held', async () => {
    listRequestableDatasources.mockResolvedValue([{ id: DS_ID, name: 'orders' }]);
    renderPage();
    expect(
      await screen.findByText('There is no other datasource to request'),
    ).toBeInTheDocument();
  });

  it('explains the role bypass to a query admin only', async () => {
    const { unmount } = renderPage();
    await screen.findByText('orders');
    expect(screen.queryByTestId('my-access-query-admin')).not.toBeInTheDocument();
    unmount();

    getMyAccess.mockResolvedValue({ query_admin: true, datasources: [] });
    renderPage();
    expect(await screen.findByTestId('my-access-query-admin')).toBeInTheDocument();
    // Without grants of their own an admin can still query, so "no access" would be false.
    expect(screen.getByText('You have no grants of your own')).toBeInTheDocument();
    expect(screen.queryByText('You have no datasource access yet')).not.toBeInTheDocument();
  });

  it('shows skeletons until the lists arrive', () => {
    getMyAccess.mockReturnValue(new Promise(() => {}));
    listRequestableDatasources.mockResolvedValue([{ id: DS_ID, name: 'orders' }]);
    const { container } = renderPage();
    expect(container.querySelectorAll('[aria-busy="true"]')).toHaveLength(2);
    expect(screen.queryByRole('table')).not.toBeInTheDocument();
  });

  it('invites no new request when the organization switched Request access off', async () => {
    useAuthStore.setState({
      user: {
        id: 'u-1',
        email: 'dev@example.com',
        display_name: 'Dev',
        role: 'ANALYST',
        role_id: null,
        permissions: ['QUERY_SUBMIT_SELECT'],
        auth_provider: 'LOCAL',
        totp_enabled: false,
        platform_admin: false,
        preferred_language: null,
        offers_access_requests: false,
      } satisfies AuthUser,
    });
    getMyAccess.mockResolvedValue({ query_admin: false, datasources: [held({ jit_requestable: true })] });
    renderPage();

    expect(await heldSection().findByText('orders')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Request more: orders' })).toBeNull();
    expect(screen.queryByRole('region', { name: 'Available to request' })).toBeNull();
    expect(listRequestableDatasources).not.toHaveBeenCalled();
    expect(listMyAccessRequests).not.toHaveBeenCalled();
  });

  it('offers no way to the request list from the empty state when Request access is off', async () => {
    useAuthStore.setState({
      user: {
        id: 'u-1',
        email: 'dev@example.com',
        display_name: 'Dev',
        role: 'ANALYST',
        role_id: null,
        permissions: ['QUERY_SUBMIT_SELECT'],
        auth_provider: 'LOCAL',
        totp_enabled: false,
        platform_admin: false,
        preferred_language: null,
        offers_access_requests: false,
      } satisfies AuthUser,
    });
    getMyAccess.mockResolvedValue({ query_admin: false, datasources: [] });
    renderPage();

    expect(await screen.findByText('You have no datasource access yet')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'See what you can request' })).toBeNull();
  });

  it('leads from the empty state to the second section', async () => {
    getMyAccess.mockResolvedValue({ query_admin: false, datasources: [] });
    renderPage();

    expect(await screen.findByText('You have no datasource access yet')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: 'See what you can request' }));
    expect(screen.getByRole('heading', { name: 'Available to request' })).toHaveFocus();
    expect(await screen.findByText('orders')).toBeInTheDocument();
  });

  it('withholds the second list when the held access is unknown, and recovers on retry', async () => {
    getMyAccess.mockRejectedValueOnce(new Error('down'));
    renderPage();

    const error = await screen.findByTestId('my-access-error');
    expect(screen.queryByRole('region', { name: 'Available to request' })).toBeNull();
    fireEvent.click(within(error).getByRole('button', { name: 'Retry' }));
    expect(await screen.findByText('orders')).toBeInTheDocument();
    expect(screen.getByRole('region', { name: 'Available to request' })).toBeInTheDocument();
  });

  it('keeps the held access when only the requestable list fails', async () => {
    listRequestableDatasources.mockRejectedValueOnce(new Error('down'));
    renderPage();

    const error = await screen.findByTestId('my-access-available-error');
    expect(await screen.findByText('orders')).toBeInTheDocument();
    fireEvent.click(within(error).getByRole('button', { name: 'Retry' }));
    expect(await screen.findByText('billing')).toBeInTheDocument();
  });

  it('says when pending requests could not be checked', async () => {
    listMyAccessRequests.mockRejectedValue(new Error('down'));
    renderPage();
    expect(await screen.findByTestId('my-access-pending-unknown')).toBeInTheDocument();
    expect(await screen.findByText('billing')).toBeInTheDocument();
  });

  it('loads the detail only when Details is opened', async () => {
    renderPage();
    await screen.findByText('orders');
    expect(getMyDatasourceAccess).not.toHaveBeenCalled();

    fireEvent.click(screen.getByRole('button', { name: 'Details: orders' }));
    const drawer = await screen.findByRole('dialog');
    expect(await within(drawer).findByText('Every table')).toBeInTheDocument();
    expect(getMyDatasourceAccess).toHaveBeenCalledWith(DS_ID);

    fireEvent.click(within(drawer).getByRole('button', { name: 'Close' }));
    await waitFor(() => expect(screen.queryByText('Every table')).not.toBeInTheDocument());
  });
});
