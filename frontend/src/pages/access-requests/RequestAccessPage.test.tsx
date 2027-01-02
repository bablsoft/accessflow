import { describe, expect, it, vi, beforeEach } from 'vitest';
import { act, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { App as AntdApp } from 'antd';
import { Link, MemoryRouter, RouterProvider, createMemoryRouter } from 'react-router-dom';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import type { ReactNode } from 'react';
import '@/i18n';
import { matchMediaAt } from '@/mocks/matchMedia';
import { AxiosError, type AxiosResponse } from 'axios';
import type { AccessRequest, MyDatasourceAccessDetail } from '@/types/api';

const listRequestableDatasources = vi.fn();
const listRequestableConnectors = vi.fn();
const listRequestableConnectorOperations = vi.fn();
const listMyAccessRequests = vi.fn();
const submitAccessRequest = vi.fn();
const cancelAccessRequest = vi.fn();
const getRequestableDatasourceSchema = vi.fn();
const getMyDatasourceAccess = vi.fn();

vi.mock('@/api/myAccess', () => ({
  getMyDatasourceAccess: (...args: unknown[]) => getMyDatasourceAccess(...args),
  myAccessKeys: {
    all: ['my-access'] as const,
    datasource: (id: string) => ['my-access', 'datasource', id] as const,
  },
}));

vi.mock('@/api/accessRequests', () => ({
  listRequestableDatasources: (...args: unknown[]) => listRequestableDatasources(...args),
  listRequestableConnectors: (...args: unknown[]) => listRequestableConnectors(...args),
  listRequestableConnectorOperations: (...args: unknown[]) =>
    listRequestableConnectorOperations(...args),
  listMyAccessRequests: (...args: unknown[]) => listMyAccessRequests(...args),
  submitAccessRequest: (...args: unknown[]) => submitAccessRequest(...args),
  cancelAccessRequest: (...args: unknown[]) => cancelAccessRequest(...args),
  getRequestableDatasourceSchema: (...args: unknown[]) => getRequestableDatasourceSchema(...args),
  accessRequestKeys: {
    all: ['access-requests'] as const,
    mine: (filters: unknown) => ['access-requests', 'mine', filters] as const,
    datasources: () => ['access-requests', 'datasources'] as const,
    schema: (id: string) => ['access-requests', 'datasources', id, 'schema'] as const,
    connectors: () => ['access-requests', 'connectors'] as const,
    connectorOperations: (id: string) =>
      ['access-requests', 'connectors', id, 'operations'] as const,
  },
}));

const { RequestAccessPage } = await import('./RequestAccessPage');

function wrap(node: ReactNode, url = '/access-requests') {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  return (
    <QueryClientProvider client={client}>
      <MemoryRouter initialEntries={[url]}>
        <AntdApp>{node}</AntdApp>
      </MemoryRouter>
    </QueryClientProvider>
  );
}

function baseRequest(overrides: Partial<AccessRequest>): AccessRequest {
  return {
    id: 'req-1',
    resource_kind: 'DATASOURCE',
    datasource_id: 'ds-1',
    datasource_name: 'analytics',
    connector_id: null,
    connector_name: null,
    requester_id: 'u-1',
    requester_email: 'u@x.io',
    can_read: true,
    can_write: false,
    can_ddl: false,
    allowed_schemas: null,
    allowed_tables: null,
    allowed_operations: null,
    requested_duration: 'PT4H',
    justification: 'need it',
    pre_approve_queries: false,
    status: 'PENDING',
    expires_at: null,
    granted_permission_id: null,
    created_at: '2026-07-14T10:00:00Z',
    updated_at: '2026-07-14T10:00:00Z',
    ...overrides,
  };
}

const emptyPage = { content: [], page: 0, size: 50, total_elements: 0, total_pages: 0 };

function httpError(status: number): AxiosError {
  const response = { data: {}, status, statusText: '', headers: {}, config: {} as never } as AxiosResponse;
  return new AxiosError('Request failed', undefined, undefined, undefined, response);
}

const DS_ID = '3b1c2d4e-0000-4000-8000-000000000001';
const OTHER_DS_ID = '3b1c2d4e-0000-4000-8000-000000000009';
const CONN_ID = '3b1c2d4e-0000-4000-8000-000000000002';

function access(overrides: Partial<MyDatasourceAccessDetail>): MyDatasourceAccessDetail {
  return {
    datasource_id: DS_ID,
    name: 'analytics',
    db_type: 'POSTGRESQL',
    can_read: true,
    can_write: false,
    can_ddl: false,
    can_break_glass: false,
    jit_requestable: true,
    sources: [],
    allowed_schemas: { unrestricted: true, entries: [] },
    allowed_tables: { unrestricted: true, entries: [] },
    denied_schemas: [],
    denied_tables: [],
    denied_columns: [],
    restricted_columns: [],
    denied_shapes: [],
    table_row_limits: [],
    masked_columns: [],
    row_filtered_tables: [],
    ...overrides,
  };
}

/** Two days from now: longer than the form's default duration. */
const IN_TWO_DAYS = new Date(Date.now() + 48 * 3_600_000).toISOString();

/** A read + DDL grant on `public.orders` that expires — the kind an approved request replaces. */
const timeBoxedGrant = access({
  expires_at: IN_TWO_DAYS,
  can_ddl: true,
  sources: [
    {
      kind: 'DIRECT',
      can_read: true,
      can_write: false,
      can_ddl: true,
      can_break_glass: false,
      expires_at: IN_TWO_DAYS,
    },
  ],
  allowed_tables: {
    unrestricted: false,
    entries: [{ value: 'public.orders', source_indexes: [0] }],
  },
});

/** The same kind of grant with no allow-list: it covers every table. */
const timeBoxedGrantOnEverything = access({
  expires_at: IN_TWO_DAYS,
  sources: [
    {
      kind: 'DIRECT',
      can_read: true,
      can_write: false,
      can_ddl: false,
      can_break_glass: false,
      expires_at: IN_TWO_DAYS,
    },
  ],
});

const standingGrant = access({
  jit_requestable: false,
  sources: [
    { kind: 'DIRECT', can_read: true, can_write: false, can_ddl: false, can_break_glass: false },
  ],
});

describe('RequestAccessPage — resource type selector (AF-567)', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    listRequestableDatasources.mockResolvedValue([{ id: 'ds-1', name: 'analytics' }]);
    listRequestableConnectors.mockResolvedValue([
      { id: 'conn-1', name: 'billing-api', protocol: 'REST' },
    ]);
    listRequestableConnectorOperations.mockResolvedValue([
      { operation_id: 'getPets', verb: 'GET', path: '/pets', summary: 'List pets', write: false },
    ]);
    listMyAccessRequests.mockResolvedValue(emptyPage);
    getRequestableDatasourceSchema.mockResolvedValue({ schemas: [] });
    getMyDatasourceAccess.mockRejectedValue(httpError(404));
  });

  it('defaults to the datasource form with a DDL capability', async () => {
    render(wrap(<RequestAccessPage />));

    expect(await screen.findByRole('combobox', { name: 'Datasource' })).toBeInTheDocument();
    expect(screen.getByRole('checkbox', { name: 'DDL' })).toBeInTheDocument();
    expect(screen.queryByRole('combobox', { name: 'API Connection' })).not.toBeInTheDocument();
  });

  it('switching to API Connection swaps the picker, drops DDL, and offers operations', async () => {
    render(wrap(<RequestAccessPage />));
    await screen.findByRole('combobox', { name: 'Datasource' });

    fireEvent.click(screen.getByRole('radio', { name: 'API Connection' }));

    expect(await screen.findByRole('combobox', { name: 'API Connection' })).toBeInTheDocument();
    expect(screen.queryByRole('combobox', { name: 'Datasource' })).not.toBeInTheDocument();
    expect(screen.queryByRole('checkbox', { name: 'DDL' })).not.toBeInTheDocument();
    expect(screen.queryByText('Pre-approve queries under this grant')).not.toBeInTheDocument();
    expect(screen.getByRole('combobox', { name: 'Allowed operations (optional)' })).toBeInTheDocument();
    await waitFor(() => expect(listRequestableConnectors).toHaveBeenCalled());
  });

  it('submits a connector request with connector_id and no DDL', async () => {
    submitAccessRequest.mockResolvedValue(baseRequest({}));
    render(wrap(<RequestAccessPage />));
    await screen.findByRole('combobox', { name: 'Datasource' });

    fireEvent.click(screen.getByRole('radio', { name: 'API Connection' }));

    const connectorSelect = await screen.findByRole('combobox', { name: 'API Connection' });
    fireEvent.mouseDown(connectorSelect);
    fireEvent.click(await screen.findByText('billing-api (REST)'));

    fireEvent.change(screen.getByLabelText('Justification'), {
      target: { value: 'temporary access' },
    });

    fireEvent.click(screen.getByRole('button', { name: 'Submit request' }));

    await waitFor(() => expect(submitAccessRequest).toHaveBeenCalled());
    expect(submitAccessRequest.mock.calls[0]?.[0]).toEqual({
      connector_id: 'conn-1',
      can_read: true,
      can_write: false,
      can_ddl: false,
      allowed_operations: null,
      requested_duration: 'PT4H',
      justification: 'temporary access',
    });
  });

  it('renders connector requests in the list with a kind tag and operations count', async () => {
    listMyAccessRequests.mockResolvedValue({
      ...emptyPage,
      content: [
        baseRequest({
          id: 'req-2',
          resource_kind: 'API_CONNECTOR',
          datasource_id: null,
          datasource_name: null,
          connector_id: 'conn-1',
          connector_name: 'billing-api',
          allowed_operations: ['getPets', 'addPet'],
          status: 'REJECTED',
        }),
      ],
      total_elements: 1,
    });

    render(wrap(<RequestAccessPage />));

    expect(await screen.findByText('billing-api')).toBeInTheDocument();
    const table = screen.getByRole('table');
    expect(table).toHaveTextContent('API Connection');
    expect(table).toHaveTextContent('2 operations');
  });
});

describe('RequestAccessPage — prefill from the URL (#1450)', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    listRequestableDatasources.mockResolvedValue([
      { id: DS_ID, name: 'analytics' },
      { id: OTHER_DS_ID, name: 'warehouse' },
    ]);
    listRequestableConnectors.mockResolvedValue([
      { id: CONN_ID, name: 'billing-api', protocol: 'REST' },
    ]);
    listRequestableConnectorOperations.mockResolvedValue([
      { operation_id: 'getPets', verb: 'GET', path: '/pets', summary: 'List pets', write: false },
    ]);
    listMyAccessRequests.mockResolvedValue(emptyPage);
    getRequestableDatasourceSchema.mockResolvedValue({ schemas: [] });
    getMyDatasourceAccess.mockRejectedValue(httpError(404));
  });

  const form = () => document.querySelector<HTMLFormElement>('form#access-request')!;
  const justification = () => screen.getByLabelText<HTMLTextAreaElement>('Justification');

  it('opens with the datasource, capabilities and tables from the link', async () => {
    const url = `/access-requests?datasource_id=${DS_ID}&capabilities=read,write&tables=public.orders,public.users&reason=denied`;
    render(wrap(<RequestAccessPage />, url));

    await screen.findByRole('combobox', { name: 'Datasource' });
    expect(form()).toHaveTextContent('analytics');
    expect(screen.getByRole('checkbox', { name: 'Read' })).toBeChecked();
    expect(screen.getByRole('checkbox', { name: 'Write' })).toBeChecked();
    expect(screen.getByRole('checkbox', { name: 'DDL' })).not.toBeChecked();
    expect(form()).toHaveTextContent('public.orders');
    expect(form()).toHaveTextContent('public.users');
    expect(justification().value).toContain('Read, Write');
    expect(justification().value).toContain('public.orders, public.users');
    // No grant on the datasource is not an error and shows no notice.
    expect(screen.queryByTestId('access-replaces-current')).not.toBeInTheDocument();
    expect(screen.queryByTestId('access-standing-grant')).not.toBeInTheDocument();
    expect(screen.queryByTestId('access-current-unknown')).not.toBeInTheDocument();
  });

  it('submits an untouched prefill in the usual body shape and then clears the form', async () => {
    submitAccessRequest.mockResolvedValue(baseRequest({}));
    const url = `/access-requests?datasource_id=${DS_ID}&capabilities=read&tables=public.orders&reason=denied`;
    render(wrap(<RequestAccessPage />, url));
    await screen.findByRole('combobox', { name: 'Datasource' });
    const stub = justification().value;

    fireEvent.click(screen.getByRole('button', { name: 'Submit request' }));

    await waitFor(() => expect(submitAccessRequest).toHaveBeenCalled());
    expect(submitAccessRequest.mock.calls[0]?.[0]).toEqual({
      datasource_id: DS_ID,
      can_read: true,
      can_write: false,
      can_ddl: false,
      allowed_schemas: null,
      allowed_tables: ['public.orders'],
      requested_duration: 'PT4H',
      justification: stub,
      pre_approve_queries: false,
    });
    await waitFor(() => expect(justification().value).toBe(''));
    expect(form()).not.toHaveTextContent('public.orders');
    expect(form()).not.toHaveTextContent('analytics');
  });

  it('silently ignores a datasource the caller cannot request', async () => {
    const unknown = '3b1c2d4e-0000-4000-8000-0000000000ff';
    render(
      wrap(
        <RequestAccessPage />,
        `/access-requests?datasource_id=${unknown}&capabilities=write&tables=public.orders&reason=denied`,
      ),
    );

    await screen.findByRole('combobox', { name: 'Datasource' });
    expect(form()).not.toHaveTextContent('public.orders');
    expect(screen.getByRole('checkbox', { name: 'Read' })).toBeChecked();
    expect(screen.getByRole('checkbox', { name: 'Write' })).not.toBeChecked();
    expect(justification().value).toBe('');
    expect(getMyDatasourceAccess).not.toHaveBeenCalled();
  });

  it('says so when the requestable list cannot be loaded, and offers a retry', async () => {
    listRequestableDatasources.mockRejectedValue(httpError(500));
    render(wrap(<RequestAccessPage />, `/access-requests?datasource_id=${DS_ID}&tables=public.orders`));

    // A failed load is not the same as "you may not request this datasource".
    const notice = await screen.findByTestId('access-resources-error');
    expect(notice).toHaveTextContent('The list could not be loaded');
    expect(form()).not.toHaveTextContent('public.orders');

    listRequestableDatasources.mockResolvedValue([{ id: DS_ID, name: 'analytics' }]);
    fireEvent.click(screen.getByRole('button', { name: 'Retry' }));
    await waitFor(() =>
      expect(screen.queryByTestId('access-resources-error')).not.toBeInTheDocument(),
    );
  });

  it('carries a time-boxed grant into the prefill and says so', async () => {
    getMyDatasourceAccess.mockResolvedValue(timeBoxedGrant);
    render(
      wrap(
        <RequestAccessPage />,
        `/access-requests?datasource_id=${DS_ID}&capabilities=write&tables=public.users&reason=denied`,
      ),
    );

    const notice = await screen.findByTestId('access-replaces-current');
    expect(notice).toHaveTextContent(
      /what you have now is included below.*lasts for the duration you choose here/,
    );
    // Advice, not an error: it must not interrupt a screen reader.
    expect(notice).toHaveAttribute('role', 'status');
    expect(screen.getByRole('checkbox', { name: 'Read' })).toBeChecked();
    expect(screen.getByRole('checkbox', { name: 'Write' })).toBeChecked();
    expect(screen.getByRole('checkbox', { name: 'DDL' })).toBeChecked();
    expect(form()).toHaveTextContent('public.orders');
    expect(form()).toHaveTextContent('public.users');
    // The grant has two days left, so the request does not default to four hours.
    expect(form()).toHaveTextContent('3 days');
    expect(form()).not.toHaveTextContent('4 hours');
    expect(screen.queryByTestId('access-standing-grant')).not.toBeInTheDocument();
  });

  it('keeps the request unrestricted when the grant it replaces covers every table', async () => {
    getMyDatasourceAccess.mockResolvedValue(timeBoxedGrantOnEverything);
    render(
      wrap(
        <RequestAccessPage />,
        `/access-requests?datasource_id=${DS_ID}&capabilities=write&tables=public.users&reason=denied`,
      ),
    );

    expect(await screen.findByTestId('access-replaces-current')).toHaveTextContent(
      /already covers every table.*leave Schemas and Tables empty/,
    );
    // Naming the refused table would trade "every table" for that one table.
    expect(form()).toHaveTextContent('All tables');
    expect(screen.getByRole('checkbox', { name: 'Write' })).toBeChecked();
  });

  it('takes back what a grant filled in when another datasource is picked', async () => {
    getMyDatasourceAccess.mockImplementation((id: string) =>
      id === DS_ID ? Promise.resolve(timeBoxedGrant) : Promise.reject(httpError(404)),
    );
    render(
      wrap(
        <RequestAccessPage />,
        `/access-requests?datasource_id=${DS_ID}&capabilities=write&tables=public.users&reason=denied`,
      ),
    );
    await screen.findByTestId('access-replaces-current');
    expect(justification().value).toContain('public.users');

    fireEvent.mouseDown(screen.getByRole('combobox', { name: 'Datasource' }));
    fireEvent.click(await screen.findByText('warehouse'));

    await waitFor(() =>
      expect(screen.queryByTestId('access-replaces-current')).not.toBeInTheDocument(),
    );
    // Read and DDL came from the grant on the first datasource; Write was asked for.
    expect(screen.getByRole('checkbox', { name: 'Write' })).toBeChecked();
    expect(screen.getByRole('checkbox', { name: 'Read' })).not.toBeChecked();
    expect(screen.getByRole('checkbox', { name: 'DDL' })).not.toBeChecked();
    expect(form()).not.toHaveTextContent('public.orders');
    // The stub named the first datasource's table and was never edited.
    expect(justification().value).toBe('');
  });

  it('warns that a request cannot be approved next to a standing grant, and still submits', async () => {
    getMyDatasourceAccess.mockResolvedValue(standingGrant);
    submitAccessRequest.mockResolvedValue(baseRequest({}));
    render(wrap(<RequestAccessPage />, `/access-requests?datasource_id=${DS_ID}&reason=browse`));

    expect(await screen.findByTestId('access-standing-grant')).toHaveTextContent(
      /permanent permission/,
    );
    expect(screen.queryByTestId('access-replaces-current')).not.toBeInTheDocument();
    const submitButton = screen.getByRole('button', { name: 'Submit request' });
    expect(submitButton).toBeEnabled();
    fireEvent.click(submitButton);
    await waitFor(() => expect(submitAccessRequest).toHaveBeenCalled());
  });

  it('says when the current access could not be checked', async () => {
    getMyDatasourceAccess.mockRejectedValue(httpError(500));
    render(wrap(<RequestAccessPage />, `/access-requests?datasource_id=${DS_ID}`));

    expect(await screen.findByTestId('access-current-unknown')).toBeInTheDocument();
    expect(form()).toHaveTextContent('analytics');
  });

  it('carries the current grant when a datasource is picked by hand', async () => {
    getMyDatasourceAccess.mockImplementation((id: string) =>
      id === DS_ID ? Promise.resolve(timeBoxedGrant) : Promise.reject(httpError(404)),
    );
    render(wrap(<RequestAccessPage />));
    const select = await screen.findByRole('combobox', { name: 'Datasource' });

    fireEvent.click(screen.getByRole('checkbox', { name: 'Write' }));
    fireEvent.mouseDown(select);
    fireEvent.click(await screen.findByText('analytics'));

    expect(await screen.findByTestId('access-replaces-current')).toBeInTheDocument();
    await waitFor(() => expect(form()).toHaveTextContent('public.orders'));
    expect(screen.getByRole('checkbox', { name: 'Read' })).toBeChecked();
    expect(screen.getByRole('checkbox', { name: 'Write' })).toBeChecked();
    expect(screen.getByRole('checkbox', { name: 'DDL' })).toBeChecked();
    expect(form()).toHaveTextContent('3 days');

    // Moving to a datasource with no grant keeps what the user ticked and drops what the grant added.
    fireEvent.mouseDown(select);
    fireEvent.click(await screen.findByText('warehouse'));
    await waitFor(() =>
      expect(screen.queryByTestId('access-replaces-current')).not.toBeInTheDocument(),
    );
    expect(form()).not.toHaveTextContent('public.orders');
    expect(screen.getByRole('checkbox', { name: 'Write' })).toBeChecked();
    expect(screen.getByRole('checkbox', { name: 'DDL' })).not.toBeChecked();
  });

  it('puts the form first on a phone, and keeps what was typed when it is turned (#1515)', async () => {
    const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
    const tree = () => (
      <QueryClientProvider client={client}>
        <MemoryRouter initialEntries={['/access-requests']}>
          <AntdApp>
            <RequestAccessPage />
          </AntdApp>
        </MemoryRouter>
      </QueryClientProvider>
    );
    const sections = () =>
      screen.getAllByRole('heading', { level: 2 }).map((heading) => heading.textContent);

    const { rerender } = render(tree());
    expect(sections()).toEqual(['My access requests', 'New access request']);
    const reason = await screen.findByPlaceholderText('Why do you need this access?');
    fireEvent.change(reason, { target: { value: 'on call' } });

    const media = vi.spyOn(window, 'matchMedia').mockImplementation(matchMediaAt(375));
    try {
      rerender(tree());
      expect(sections()).toEqual(['New access request', 'My access requests']);
      expect(screen.getByPlaceholderText('Why do you need this access?')).toBe(reason);
      expect(reason).toHaveValue('on call');
    } finally {
      media.mockRestore();
    }
  });

  it('moves the duration under the resource where its column is dropped (#1515)', async () => {
    const media = vi.spyOn(window, 'matchMedia').mockImplementation(matchMediaAt(375));
    try {
      listMyAccessRequests.mockResolvedValue({ ...emptyPage, content: [baseRequest({})] });
      render(wrap(<RequestAccessPage />));
      expect(await screen.findByText('PT4H')).toBeInTheDocument();
      expect(screen.queryByRole('columnheader', { name: 'Duration' })).toBeNull();
    } finally {
      media.mockRestore();
    }
  });

  it('links to the My access page (#1451)', () => {
    render(wrap(<RequestAccessPage />));
    expect(screen.getByRole('link', { name: 'See my access' })).toHaveAttribute(
      'href',
      '/my-access',
    );
  });

  it('does not count an untouched prefill as unsaved changes', async () => {
    getMyDatasourceAccess.mockResolvedValue(timeBoxedGrant);
    render(
      wrap(
        <RequestAccessPage />,
        `/access-requests?datasource_id=${DS_ID}&capabilities=write&reason=denied`,
      ),
    );
    await screen.findByTestId('access-replaces-current');
    // The guard cancels `beforeunload` only while the form is dirty.
    const leaving = () => window.dispatchEvent(new Event('beforeunload', { cancelable: true }));

    expect(leaving()).toBe(true);
    fireEvent.change(justification(), { target: { value: 'edited by hand' } });
    await waitFor(() => expect(leaving()).toBe(false));
  });

  it('takes a second link while it is already open (#1479)', async () => {
    listRequestableDatasources.mockResolvedValue([
      { id: DS_ID, name: 'analytics' },
      { id: OTHER_DS_ID, name: 'ledger' },
    ]);
    render(
      wrap(
        <>
          <RequestAccessPage />
          <Link to={`/access-requests?datasource_id=${OTHER_DS_ID}`}>other</Link>
        </>,
        `/access-requests?datasource_id=${DS_ID}`,
      ),
    );
    expect(await screen.findByTitle('analytics')).toBeInTheDocument();
    fireEvent.click(screen.getByText('other'));
    expect(await screen.findByTitle('ledger')).toBeInTheDocument();
    expect(screen.queryByTitle('analytics')).toBeNull();
  });

  it('prefills an API connection with its operations', async () => {
    render(
      wrap(
        <RequestAccessPage />,
        `/access-requests?connector_id=${CONN_ID}&capabilities=write&operations=getPets`,
      ),
    );

    await screen.findByRole('combobox', { name: 'API Connection' });
    expect(form()).toHaveTextContent('billing-api (REST)');
    expect(screen.getByRole('checkbox', { name: 'Write' })).toBeChecked();
    expect(screen.getByRole('checkbox', { name: 'Read' })).not.toBeChecked();
    await waitFor(() => expect(form()).toHaveTextContent('GET /pets'));
    expect(getMyDatasourceAccess).not.toHaveBeenCalled();
  });
});

// `UnsavedChangesGuard` blocks only under a data router.
describe('RequestAccessPage — links to itself over unsaved input (#1479)', () => {
  const HERE = `/access-requests?datasource_id=${DS_ID}`;

  beforeEach(() => {
    vi.clearAllMocks();
    listRequestableDatasources.mockResolvedValue([
      { id: DS_ID, name: 'analytics' },
      { id: OTHER_DS_ID, name: 'ledger' },
    ]);
    listRequestableConnectors.mockResolvedValue([]);
    listMyAccessRequests.mockResolvedValue(emptyPage);
    getRequestableDatasourceSchema.mockResolvedValue({ schemas: [] });
    getMyDatasourceAccess.mockRejectedValue(httpError(404));
  });

  async function openEdited() {
    const router = createMemoryRouter(
      [
        {
          path: '*',
          element: (
            <AntdApp>
              <RequestAccessPage />
              <Link to={HERE}>same</Link>
              <Link to={`/access-requests?datasource_id=${OTHER_DS_ID}`}>other</Link>
              <Link to="/access-requests">plain</Link>
              <Link to={`${HERE}#main`}>skip</Link>
            </AntdApp>
          ),
        },
      ],
      { initialEntries: [HERE] },
    );
    render(
      <QueryClientProvider
        client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}
      >
        <RouterProvider router={router} />
      </QueryClientProvider>,
    );
    fireEvent.change(await screen.findByLabelText('Justification'), {
      target: { value: 'typed by hand' },
    });
    return router;
  }
  const text = () => screen.getByLabelText('Justification');
  const follow = (name: string) => act(async () => { fireEvent.click(screen.getByText(name)); });

  it.each(['same', 'other'])('asks before the %s prefill replaces it', async (link) => {
    await openEdited();
    await follow(link);
    expect((await screen.findAllByText('Discard unsaved changes?')).length).toBeGreaterThan(0);
    expect(text()).toHaveValue('typed by hand');
    await follow('Discard changes');
    await waitFor(() => expect(screen.getByLabelText('Justification')).toHaveValue(''));
  });

  it.each(['plain', 'skip'])('keeps it, without asking, on the %s link', async (link) => {
    await openEdited();
    await follow(link);
    expect(screen.queryByText('Discard unsaved changes?')).toBeNull();
    expect(text()).toHaveValue('typed by hand');
  });

  it('does not ask when a submitted request drops the prefill from the URL', async () => {
    submitAccessRequest.mockResolvedValue(baseRequest({}));
    const router = await openEdited();
    await follow('Submit request');
    await waitFor(() => expect(router.state.location.search).toBe(''));
    expect(screen.queryByText('Discard unsaved changes?')).toBeNull();
  });
});
