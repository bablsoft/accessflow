import { beforeEach, describe, expect, it, vi } from 'vitest';
import { fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { App as AntdApp } from 'antd';
import { AxiosError, type AxiosResponse } from 'axios';
import { MemoryRouter } from 'react-router-dom';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import '@/i18n';
import { myAccessKeys } from '@/api/myAccess';
import { useAuthStore } from '@/store/authStore';
import { accessDetail, accessSource, datasourceAccess, hoursFromNow } from '@/mocks/myAccess';

const getMyDatasourceAccess = vi.fn();

vi.mock('@/api/myAccess', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@/api/myAccess')>()),
  getMyDatasourceAccess: (...args: unknown[]) => getMyDatasourceAccess(...args),
}));

const { MyAccessDetailDrawer } = await import('./MyAccessDetailDrawer');

const SECTIONS_HIDDEN_WHEN_EMPTY = [
  'denied-schemas',
  'denied-tables',
  'denied-columns',
  'denied-shapes',
  'restricted-columns',
  'masked',
  'row-filter',
  'row-cap',
  'bytes-limit',
  'table-limits',
];

function httpError(status: number, detail: string): AxiosError {
  const response = {
    data: { detail },
    status,
    statusText: '',
    headers: {},
    config: {} as never,
  } as AxiosResponse;
  return new AxiosError('Request failed', undefined, undefined, undefined, response);
}

function open(onClose = vi.fn(), { client = new QueryClient(), queryAdmin = false } = {}) {
  const invalidate = vi.spyOn(client, 'invalidateQueries');
  const view = render(
    <QueryClientProvider client={client}>
      <MemoryRouter>
        <AntdApp>
          <MyAccessDetailDrawer
            access={datasourceAccess()}
            queryAdmin={queryAdmin}
            onClose={onClose}
          />
        </AntdApp>
      </MemoryRouter>
    </QueryClientProvider>,
  );
  return { onClose, invalidate, view };
}

describe('MyAccessDetailDrawer', () => {
  beforeEach(() => {
    getMyDatasourceAccess.mockReset();
  });

  it('requests nothing while closed', () => {
    render(
      <QueryClientProvider client={new QueryClient()}>
        <MemoryRouter>
          <AntdApp>
            <MyAccessDetailDrawer access={null} onClose={vi.fn()} />
          </AntdApp>
        </MemoryRouter>
      </QueryClientProvider>,
    );
    expect(getMyDatasourceAccess).not.toHaveBeenCalled();
    expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
  });

  it('keeps the link back to the request history with Request access switched off', async () => {
    // It shows only on access a request already granted: history, never an invitation to ask.
    const before = useAuthStore.getState().user;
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
      },
    });
    try {
      getMyDatasourceAccess.mockResolvedValue(
        accessDetail({ sources: [accessSource({ access_request_id: 'req-1' })] }),
      );
      open();

      const sources = await screen.findByTestId('my-access-sources');
      expect(within(sources).getByRole('link', { name: 'View my requests' })).toHaveAttribute(
        'href',
        '/access-requests',
      );
    } finally {
      useAuthStore.setState({ user: before });
    }
  });

  it('lists each source with its own capabilities and expiry', async () => {
    getMyDatasourceAccess.mockResolvedValue(
      accessDetail({
        sources: [
          accessSource({
            can_write: true,
            expires_at: hoursFromNow(5),
            access_request_id: 'req-1',
          }),
          accessSource({ kind: 'GROUP', group_name: 'analysts', can_ddl: true }),
        ],
      }),
    );
    open();

    const sources = await screen.findByTestId('my-access-sources');
    expect(getMyDatasourceAccess).toHaveBeenCalledWith('ds-1');
    expect(screen.getByText('Your access — orders')).toBeInTheDocument();
    expect(within(sources).getByText('Temporary')).toBeInTheDocument();
    expect(within(sources).getByText('Write')).toBeInTheDocument();
    expect(within(sources).getByText('5h left')).toBeInTheDocument();
    expect(within(sources).getByText('Group: analysts')).toBeInTheDocument();
    expect(within(sources).getByText('DDL')).toBeInTheDocument();
    expect(within(sources).getByText('No expiry')).toBeInTheDocument();
    // Only the grant that came from a request links back to it.
    expect(within(sources).getAllByRole('link')).toHaveLength(1);
    expect(within(sources).getByRole('link', { name: 'View my requests' })).toHaveAttribute(
      'href',
      '/access-requests',
    );
  });

  it('says "Every table" when both allow-lists are open and hides every empty section', async () => {
    getMyDatasourceAccess.mockResolvedValue(accessDetail());
    open();

    expect(await screen.findByText('Every table')).toBeInTheDocument();
    for (const id of SECTIONS_HIDDEN_WHEN_EMPTY) {
      expect(screen.queryByTestId(`my-access-${id}`)).not.toBeInTheDocument();
    }
  });

  it('does not claim every table when only the schema list is open', async () => {
    getMyDatasourceAccess.mockResolvedValue(
      accessDetail({
        allowed_tables: {
          unrestricted: false,
          entries: [{ value: 'public.orders', source_indexes: [0] }],
        },
      }),
    );
    open();

    const scope = await screen.findByTestId('my-access-scope');
    expect(within(scope).getByText('public.orders')).toBeInTheDocument();
    expect(within(scope).queryByText('Every table')).not.toBeInTheDocument();
    expect(within(scope).queryByText('Allowed schemas')).not.toBeInTheDocument();
    expect(within(scope).queryByText(/either list/)).not.toBeInTheDocument();
  });

  it('explains how the two allow-lists combine when both are set', async () => {
    getMyDatasourceAccess.mockResolvedValue(
      accessDetail({
        allowed_schemas: {
          unrestricted: false,
          entries: [{ value: 'sales', source_indexes: [0] }],
        },
        allowed_tables: {
          unrestricted: false,
          entries: [{ value: 'public.orders', source_indexes: [0] }],
        },
      }),
    );
    open();

    const scope = await screen.findByTestId('my-access-scope');
    expect(within(scope).getByText('sales')).toBeInTheDocument();
    expect(within(scope).getByText('public.orders')).toBeInTheDocument();
    expect(within(scope).getByText(/either list/)).toBeInTheDocument();
  });

  it('shows denials, restrictions and limits', async () => {
    const entry = (value: string) => ({ value, source_indexes: [0] });
    getMyDatasourceAccess.mockResolvedValue(
      accessDetail({
        denied_schemas: [entry('hr')],
        denied_tables: [entry('public.audit_log')],
        denied_columns: [entry('public.users.ssn')],
        denied_shapes: [entry('CTE'), entry('SOMETHING_NEW')],
        restricted_columns: [entry('public.users.phone')],
        masked_columns: ['public.users.email'],
        row_filtered_tables: ['public.invoices'],
        row_cap: { value: 50, source_indexes: [0] },
        bytes_scanned_limit: { value: 10_500_000, source_indexes: [0] },
        table_row_limits: [
          { schema: 'public', table: 'orders', max_rows: 10 },
          { table: 'events', max_rows: 5 },
        ],
      }),
    );
    open();

    const section = async (id: string) => within(await screen.findByTestId(`my-access-${id}`));
    expect((await section('denied-schemas')).getByText('hr')).toBeInTheDocument();
    expect((await section('denied-tables')).getByText('public.audit_log')).toBeInTheDocument();
    expect((await section('denied-columns')).getByText('public.users.ssn')).toBeInTheDocument();
    const shapes = await section('denied-shapes');
    expect(shapes.queryByText('CTE')).not.toBeInTheDocument();
    // A shape this client does not know is still shown, by its raw name.
    expect(shapes.getByText('SOMETHING_NEW')).toBeInTheDocument();
    const restricted = await section('restricted-columns');
    expect(restricted.getByText('public.users.phone')).toBeInTheDocument();
    expect(restricted.getByText(/come back as \*\*\*/)).toBeInTheDocument();
    const masked = await section('masked');
    expect(masked.getByText('public.users.email')).toBeInTheDocument();
    expect(masked.getByText(/hidden or changed/)).toBeInTheDocument();
    const filtered = await section('row-filter');
    expect(filtered.getByText('public.invoices')).toBeInTheDocument();
    expect(filtered.getByText(/only some of the rows/)).toBeInTheDocument();
    expect((await section('row-cap')).getByText('at most 50 rows')).toBeInTheDocument();
    expect((await section('bytes-limit')).getByText('10.5 MB')).toBeInTheDocument();
    const limits = await section('table-limits');
    expect(limits.getByText('public.orders — at most 10 rows')).toBeInTheDocument();
    expect(limits.getByText('events — at most 5 rows')).toBeInTheDocument();
  });

  it('on a 404 shows the server message, closes, and refreshes the list', async () => {
    getMyDatasourceAccess.mockRejectedValue(httpError(404, 'Datasource not found'));
    const { onClose, invalidate } = open();

    expect(await screen.findByText('Datasource not found')).toBeInTheDocument();
    await waitFor(() => expect(onClose).toHaveBeenCalledTimes(1));
    expect(invalidate).toHaveBeenCalledWith({ queryKey: myAccessKeys.overview() });
    expect(getMyDatasourceAccess).toHaveBeenCalledTimes(1);
  });

  it('opens again after a 404 once access is back', async () => {
    const client = new QueryClient();
    getMyDatasourceAccess.mockResolvedValueOnce(accessDetail());
    const first = open(vi.fn(), { client });
    await screen.findByText('Every table');
    first.view.unmount();

    // The grant ends while its details are still cached.
    await client.invalidateQueries({ queryKey: myAccessKeys.all });
    getMyDatasourceAccess.mockRejectedValueOnce(httpError(404, 'Datasource not found'));
    const second = open(vi.fn(), { client });
    await waitFor(() => expect(second.onClose).toHaveBeenCalledTimes(1));
    second.view.unmount();

    getMyDatasourceAccess.mockResolvedValueOnce(accessDetail({ masked_columns: ['public.a.b'] }));
    const third = open(vi.fn(), { client });
    expect(await screen.findByText('public.a.b')).toBeInTheDocument();
    expect(third.onClose).not.toHaveBeenCalled();
  });

  it('says that denied tables are left out of "every table"', async () => {
    getMyDatasourceAccess.mockResolvedValue(
      accessDetail({ denied_tables: [{ value: 'public.salaries', source_indexes: [0] }] }),
    );
    open();
    expect(await screen.findByText('Every table except those denied below')).toBeInTheDocument();
    expect(screen.queryByText('Every table')).not.toBeInTheDocument();
  });

  it('tells a query admin that the grants do not bind their queries', async () => {
    getMyDatasourceAccess.mockResolvedValue(accessDetail());
    open(vi.fn(), { queryAdmin: true });
    expect(await screen.findByTestId('my-access-detail-query-admin')).toBeInTheDocument();
  });

  it('on any other failure stays open and offers a retry', async () => {
    getMyDatasourceAccess.mockRejectedValueOnce(httpError(500, 'Something broke'));
    getMyDatasourceAccess.mockResolvedValueOnce(accessDetail());
    const { onClose } = open();

    const error = await screen.findByTestId('my-access-detail-error');
    expect(error).toHaveTextContent('Something broke');
    expect(onClose).not.toHaveBeenCalled();
    fireEvent.click(within(error).getByRole('button', { name: 'Retry' }));
    expect(await screen.findByText('Every table')).toBeInTheDocument();
  });
});
