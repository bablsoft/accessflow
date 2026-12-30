import { beforeEach, describe, expect, it, vi } from 'vitest';
import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { MemoryRouter, useLocation } from 'react-router-dom';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import '@/i18n';
import type { AuthUser } from '@/api/auth';
import { SYSTEM_ROLE_PERMISSIONS } from '@/mocks/systemRolePermissions';
import { usePreferencesStore } from '@/store/preferencesStore';

const { listQueriesMock, get } = vi.hoisted(() => ({ listQueriesMock: vi.fn(), get: vi.fn() }));

vi.mock('@/api/client', () => ({ apiClient: { get } }));

vi.mock('@/api/queries', async () => {
  const actual = await vi.importActual<typeof import('@/api/queries')>('@/api/queries');
  return { ...actual, listQueries: listQueriesMock };
});

const { CommandPalette } = await import('../CommandPalette');

/** An action row repeats its entity's name in the hint. */
const LABEL = { selector: '.af-cmd-label' };
const PLACEHOLDER = 'Search pages, queries, datasources…';

// cmdk scrolls the selected item into view; jsdom has no implementation.
Element.prototype.scrollIntoView = vi.fn();

const admin: AuthUser = {
  id: 'u1',
  email: 'admin@example.com',
  display_name: 'Ada Admin',
  role: 'ADMIN',
  role_id: null,
  permissions: SYSTEM_ROLE_PERMISSIONS.ADMIN,
  auth_provider: 'LOCAL',
  totp_enabled: false,
  platform_admin: false,
  preferred_language: null,
};

function Where() {
  const { pathname, search, state } = useLocation();
  return (
    <>
      <div data-testid="where">{pathname}</div>
      <div data-testid="where-search">{search}</div>
      <div data-testid="where-state">{JSON.stringify(state)}</div>
    </>
  );
}

/** Answers every list request from `lists`, by path; one that is not named is empty. */
const answer = (lists: Record<string, unknown[] | Error>) => (path: string) => {
  const rows = lists[path] ?? [];
  if (rows instanceof Error) return Promise.reject(rows);
  return Promise.resolve({
    data: path === '/api/v1/access-requests/datasources' ? rows : { content: rows },
  });
};

function renderPalette(user: AuthUser = admin, open = true) {
  const onClose = vi.fn();
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  render(
    <QueryClientProvider client={client}>
      <MemoryRouter initialEntries={['/dashboard']}>
        <Where />
        <CommandPalette open={open} onClose={onClose} user={user} />
      </MemoryRouter>
    </QueryClientProvider>,
  );
  return { onClose };
}

describe('CommandPalette', () => {
  beforeEach(() => {
    get.mockReset().mockImplementation(answer({}));
    listQueriesMock.mockReset();
    listQueriesMock.mockResolvedValue({ content: [], page: 0, size: 5, total_elements: 0, total_pages: 0 });
    usePreferencesStore.setState({ navRecent: [], theme: 'light' });
  });

  it('renders nothing and fetches nothing while closed', () => {
    renderPalette(admin, false);
    expect(screen.queryByPlaceholderText(PLACEHOLDER)).toBeNull();
    expect(listQueriesMock).not.toHaveBeenCalled();
  });

  it('lists the pages the user can see and navigates on select', () => {
    const { onClose } = renderPalette();
    const users = screen.getByText('Users').closest('[cmdk-item]') as HTMLElement;
    expect(users).toHaveTextContent('Identity & access › Identity');
    fireEvent.click(users);
    expect(onClose).toHaveBeenCalled();
    expect(screen.getByTestId('where')).toHaveTextContent('/admin/users');
  });

  it('offers the settings hub only to a user it has cards for (#1465)', () => {
    renderPalette({ ...admin, role: 'READONLY', permissions: SYSTEM_ROLE_PERMISSIONS.READONLY });
    expect(screen.queryByText('Settings')).toBeNull();
    cleanup();

    renderPalette();
    fireEvent.click(screen.getByText('Settings'));
    expect(screen.getByTestId('where')).toHaveTextContent(/^\/admin$/);
  });

  it('filters by typed text and shows the empty state', async () => {
    renderPalette();
    const input = screen.getByPlaceholderText(PLACEHOLDER);
    fireEvent.change(input, { target: { value: 'audit log' } });
    expect(screen.getByText('Audit log')).toBeInTheDocument();
    expect(screen.queryByText('Datasources')).toBeNull();
    fireEvent.change(input, { target: { value: 'zzzzzz' } });
    // Not before the lists have answered.
    expect(screen.queryByText('No results')).toBeNull();
    expect(await screen.findByText('No results')).toBeInTheDocument();
  });

  it('drops the self-service request pages the organization does not offer', () => {
    renderPalette({ ...admin, offers_access_requests: false, offers_erasure_requests: false });
    expect(screen.queryByText('Request access')).toBeNull();
    expect(screen.queryByText('Access requests')).toBeNull();
    expect(screen.queryByText('Request erasure')).toBeNull();
    expect(screen.queryByText('Erasure review')).toBeNull();
    expect(screen.getByText('Users')).toBeInTheDocument();
  });

  it('lists the self-service request pages for a session that predates the flags', () => {
    renderPalette();
    expect(screen.getByText('Request access')).toBeInTheDocument();
    expect(screen.getByText('Request erasure')).toBeInTheDocument();
  });

  it('shows recent pages first and skips ids no longer visible', () => {
    usePreferencesStore.setState({ navRecent: ['audit', 'gone'] });
    renderPalette();
    const recent = screen.getByText('Recent').closest('[cmdk-group]') as HTMLElement;
    expect(within(recent).getByText('Audit log')).toBeInTheDocument();
    expect(within(recent).getAllByRole('option')).toHaveLength(1);
  });

  it('runs the theme and profile actions', () => {
    const { onClose } = renderPalette();
    fireEvent.click(screen.getByText('Switch theme'));
    expect(usePreferencesStore.getState().theme).toBe('dark');
    fireEvent.click(screen.getByText('Open profile'));
    expect(screen.getByTestId('where')).toHaveTextContent('/profile');
    expect(onClose).toHaveBeenCalledTimes(2);
  });

  it('opens the editor from New query, and hides it without the permission', () => {
    renderPalette();
    fireEvent.click(screen.getByText('New query'));
    expect(screen.getByTestId('where')).toHaveTextContent('/editor');
  });

  it('offers recent queries and opens one', async () => {
    listQueriesMock.mockResolvedValue({
      content: [{ id: 'abcdef1234567890', status: 'EXECUTED', datasource: { id: 'd', name: 'orders-db' } }],
      page: 0, size: 5, total_elements: 1, total_pages: 1,
    });
    renderPalette();
    fireEvent.click(await screen.findByText('abcdef12'));
    expect(screen.getByTestId('where')).toHaveTextContent('/queries/abcdef1234567890');
  });

  it('skips New query and the query list for a user without those permissions', () => {
    renderPalette({ ...admin, role: 'READONLY', permissions: [] });
    expect(screen.queryByText('New query')).toBeNull();
    expect(listQueriesMock).not.toHaveBeenCalled();
  });
});

describe('CommandPalette — entity search (#1479)', () => {
  const DATASOURCES = '/api/v1/datasources';
  const TEMPLATES = '/api/v1/query-templates';
  const CONNECTORS = '/api/v1/api-connectors';
  const USERS = '/api/v1/admin/users';
  const orders = { id: 'ds-1', name: 'orders-prod', db_type: 'POSTGRESQL', active: true };
  const as = (...permissions: string[]): AuthUser =>
    ({ ...admin, role: 'CUSTOM', permissions } as unknown as AuthUser);

  const type = (value: string) =>
    fireEvent.change(screen.getByPlaceholderText(PLACEHOLDER), { target: { value } });
  const group = async (heading: string) =>
    within((await screen.findByText(heading)).closest('[cmdk-group]') as HTMLElement);
  const went = () => ({
    to: `${screen.getByTestId('where').textContent}${screen.getByTestId('where-search').textContent}`,
    state: JSON.parse(screen.getByTestId('where-state').textContent || 'null') as unknown,
  });
  const asked = () => get.mock.calls.map((call) => call[0] as string);

  beforeEach(() => {
    get.mockReset().mockImplementation(answer({}));
    listQueriesMock.mockReset().mockResolvedValue({ content: [] });
    usePreferencesStore.setState({ navRecent: [], theme: 'light' });
  });

  it('opens a datasource, its settings, or a new query on it', async () => {
    get.mockImplementation(answer({ [DATASOURCES]: [orders] }));
    renderPalette();
    type('orders');
    const rows = await group('Datasources');
    expect(rows.getAllByRole('option')).toHaveLength(3);
    expect(screen.queryByText('No results')).toBeNull();
    fireEvent.click(rows.getByText('Open settings'));
    expect(went()).toEqual({ to: '/datasources/ds-1/settings', state: null });
    fireEvent.click(rows.getByText('New query on orders-prod'));
    expect(went()).toEqual({ to: '/editor', state: { datasourceId: 'ds-1' } });
  });

  it('sends Enter to the first result', async () => {
    get.mockImplementation(answer({ [DATASOURCES]: [orders] }));
    renderPalette();
    type('orders');
    await screen.findByText('New query on orders-prod');
    fireEvent.keyDown(screen.getByPlaceholderText(PLACEHOLDER), { key: 'Enter' });
    expect(went().to).toBe('/datasources/ds-1/settings');
  });

  it('selects the first row whichever list answers first, unless the user moved', async () => {
    const lists = answer({ [DATASOURCES]: [orders], [USERS]: [{ id: 'u2', email: 'orders@x.io' }] });
    let release = () => {};
    get.mockImplementation((path: string) =>
      path === DATASOURCES
        ? new Promise((resolve) => { release = () => resolve(lists(path)); })
        : lists(path),
    );
    const selected = () => document.querySelector('[cmdk-item][aria-selected="true"]');
    renderPalette();
    type('orders');
    await screen.findByText('orders@x.io');
    expect(selected()).toHaveTextContent('orders@x.io');
    release();
    await screen.findByText('New query on orders-prod');
    await waitFor(() => expect(selected()).toHaveTextContent('orders-prodPostgreSQL'));
    expect(await screen.findByText('Results: 4')).toBeInTheDocument();
    cleanup();

    get.mockClear();
    renderPalette();
    type('orders');
    await screen.findByText('orders@x.io');
    fireEvent.keyDown(screen.getByPlaceholderText(PLACEHOLDER), { key: 'End' });
    release();
    await screen.findByText('New query on orders-prod');
    expect(selected()).toHaveTextContent('orders@x.io');
  });

  it('offers only a new query to a user who cannot manage datasources', async () => {
    get.mockImplementation(answer({ [DATASOURCES]: [orders] }));
    renderPalette(as('QUERY_SUBMIT_DML'));
    type('orders');
    const rows = await group('Datasources');
    expect(rows.queryByText('Open settings')).toBeNull();
    fireEvent.click(rows.getByText('orders-prod', LABEL));
    expect(went()).toEqual({ to: '/editor', state: { datasourceId: 'ds-1' } });
    expect(asked()).not.toContain(USERS);
  });

  it('offers no new query on an inactive datasource', async () => {
    get.mockImplementation(answer({ [DATASOURCES]: [{ ...orders, active: false }] }));
    renderPalette();
    type('orders');
    const rows = await group('Datasources');
    expect(rows.getByText('Open settings')).toBeInTheDocument();
    expect(rows.queryByText(/New query on/)).toBeNull();
  });

  it('finds a query by its SQL and drops the recent ones while searching', async () => {
    const query = (id: string) => ({ id, status: 'EXECUTED', datasource: { id: 'd', name: 'db' } });
    listQueriesMock.mockImplementation((filters: { q?: string }) =>
      Promise.resolve({ content: [query(filters.q ? 'found123456' : 'recent12345')] }),
    );
    renderPalette();
    expect(await screen.findByText('recent12')).toBeInTheDocument();
    type('from orders where');
    fireEvent.click(await screen.findByText('found123'));
    expect(went().to).toBe('/queries/found123456');
    expect(screen.queryByText('recent12')).toBeNull();
    expect(screen.queryByText('No results')).toBeNull();
  });

  it('opens a template in the editor', async () => {
    get.mockImplementation(
      answer({ [TEMPLATES]: [{ id: 't1', name: 'Daily', body: 'select 1', datasource_id: 'ds-1' }] }),
    );
    renderPalette();
    type('daily');
    fireEvent.click(await screen.findByText('Use template'));
    expect(went()).toEqual({ to: '/editor', state: { presetSql: 'select 1', datasourceId: 'ds-1' } });
  });

  it('asks for the values of a template that has placeholders', async () => {
    get.mockImplementation(
      answer({ [TEMPLATES]: [{ id: 't1', name: 'By id', body: 'select :id', datasource_id: null }] }),
    );
    const { onClose } = renderPalette();
    type('by id');
    fireEvent.click(await screen.findByText('Use template'));
    expect(onClose).toHaveBeenCalled();
    expect(went().to).toBe('/dashboard');
    fireEvent.change(await screen.findByLabelText(':id'), { target: { value: '42' } });
    fireEvent.click(screen.getByRole('button', { name: 'Load' }));
    await waitFor(() => expect(went().to).toBe('/editor'));
    expect(went().state).toEqual({ presetSql: expect.stringContaining('42') as unknown });
  });

  it('opens a connector where the user can use it', async () => {
    const connector = { id: 'c1', name: 'billing', protocol: 'REST', active: true };
    get.mockImplementation(answer({ [CONNECTORS]: [connector] }));
    renderPalette();
    type('billing');
    fireEvent.click((await group('API connectors')).getByText('billing', LABEL));
    expect(went().to).toBe('/api-connectors/c1/settings');
    cleanup();

    renderPalette(as('QUERY_SUBMIT_DML'));
    type('billing');
    const rows = await group('API connectors');
    expect(rows.queryByText('Open settings')).toBeNull();
    fireEvent.click(rows.getByText('billing', LABEL));
    expect(went()).toEqual({ to: '/api-editor', state: { connectorId: 'c1' } });
  });

  it('opens a person in the filtered users list and a service account on its own page', async () => {
    get.mockImplementation(
      answer({
        [USERS]: [
          { id: 'u2', email: 'bob+qa@example.com', display_name: 'Bob', principal_type: 'HUMAN' },
          { id: 'u3', email: 'ci@example.com', display_name: 'CI bot', principal_type: 'SERVICE_ACCOUNT' },
        ],
      }),
    );
    renderPalette();
    type('example');
    fireEvent.click(await screen.findByText('Bob'));
    expect(went().to).toBe('/admin/users?q=bob%2Bqa%40example.com');
    fireEvent.click(screen.getByText('CI bot'));
    expect(went().to).toBe('/admin/service-accounts/u3');
    cleanup();

    renderPalette(as('USER_MANAGE'));
    type('example');
    fireEvent.click(await screen.findByText('CI bot'));
    expect(went().to).toBe('/admin/users?q=ci%40example.com');
  });

  it('opens a pipeline, a group and the prefilled access request', async () => {
    get.mockImplementation(
      answer({
        '/api/v1/deployment-pipelines': [{ id: 'p1', name: 'web app', provider: 'GITHUB_ACTIONS' }],
        '/api/v1/admin/groups': [{ id: 'g1', name: 'web team' }],
        '/api/v1/access-requests/datasources': [{ id: 'ds-9', name: 'web-db' }],
      }),
    );
    renderPalette();
    type('web');
    fireEvent.click(await screen.findByText('web app'));
    expect(went().to).toBe('/admin/deployment-pipelines/p1');
    fireEvent.click(screen.getByText('web team'));
    expect(went().to).toBe('/admin/groups/g1');
    fireEvent.click(screen.getByText('Request access to web-db'));
    expect(went().to).toBe('/access-requests?datasource_id=ds-9');
  });

  it('neither searches nor offers access requests when the organization switched them off', async () => {
    get.mockImplementation(
      answer({
        '/api/v1/admin/groups': [{ id: 'g1', name: 'web team' }],
        '/api/v1/access-requests/datasources': [{ id: 'ds-9', name: 'web-db' }],
      }),
    );
    renderPalette({ ...admin, offers_access_requests: false });
    type('web');
    expect(await screen.findByText('web team')).toBeInTheDocument();
    expect(screen.queryByText('Request access to web-db')).toBeNull();
    expect(get.mock.calls.map(([path]) => path)).not.toContain('/api/v1/access-requests/datasources');
  });

  it('opens the review queue, and only for a reviewer', () => {
    renderPalette();
    fireEvent.click(screen.getByText('Open review queue'));
    expect(went().to).toBe('/reviews');
    cleanup();
    renderPalette(as('QUERY_SUBMIT_DML'));
    expect(screen.queryByText('Open review queue')).toBeNull();
  });

  it('says why nothing is found yet, and when part of the search failed', async () => {
    get.mockImplementation(answer({ [DATASOURCES]: [orders], [USERS]: new Error('boom') }));
    renderPalette();
    const status = () => within(screen.getByRole('dialog')).getByRole('status');
    expect(status()).toBeEmptyDOMElement();
    type('~');
    expect(status()).toHaveTextContent('2');
    expect(screen.queryByText('No results')).toBeNull();
    type('orders');
    expect(status()).toHaveTextContent('Searching');
    await screen.findByText('New query on orders-prod');
    await waitFor(() => expect(status()).toHaveTextContent('Some results could not be loaded'));
  });

  it('opens blank again after it was closed', () => {
    const client = new QueryClient();
    const tree = (open: boolean) => (
      <QueryClientProvider client={client}>
        <MemoryRouter>
          <CommandPalette open={open} onClose={vi.fn()} user={admin} />
        </MemoryRouter>
      </QueryClientProvider>
    );
    const { rerender } = render(tree(true));
    const selected = () => document.querySelector('[cmdk-item][aria-selected="true"]');
    const first = selected()?.textContent;
    fireEvent.keyDown(screen.getByPlaceholderText(PLACEHOLDER), { key: 'End' });
    expect(selected()?.textContent).not.toBe(first);
    type('orders');
    fireEvent.keyDown(screen.getByPlaceholderText(PLACEHOLDER), { key: 'End' });
    rerender(tree(false));
    rerender(tree(true));
    expect(selected()?.textContent).toBe(first);
    expect(screen.getByPlaceholderText(PLACEHOLDER)).toHaveValue('');
    expect(screen.getByPlaceholderText(PLACEHOLDER)).toHaveAttribute('maxlength', '100');
  });
});
