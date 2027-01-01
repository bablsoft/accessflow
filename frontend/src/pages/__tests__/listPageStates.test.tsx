import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { onlineManager, QueryClient, QueryClientProvider } from '@tanstack/react-query';
import type { AxiosAdapter } from 'axios';
import { MemoryRouter, Outlet, useLocation } from 'react-router-dom';
import '@/i18n';
import type { AuthUser } from '@/api/auth';
import { apiClient } from '@/api/client';
import { App } from '@/App';
import { answering, broken, refusal, type Answers } from '@/mocks/listReads';
import { SYSTEM_ROLE_PERMISSIONS } from '@/mocks/systemRolePermissions';
import { useAuthStore } from '@/store/authStore';
import { useSetupStore } from '@/store/setupStore';

/** Every list page, opened through the real routes: failed, empty and filtered to nothing. */

vi.mock('@ant-design/charts', () => ({ Bar: () => null, Column: () => null, Line: () => null, Pie: () => null }));
vi.mock('@/layouts/AppLayout', () => ({ AppLayout: () => <Outlet /> }));
vi.mock('@/api/queryClient', () => ({
  createQueryClient: () => new QueryClient({ defaultOptions: { queries: { retry: false } } }),
}));

interface ListPage {
  path: string;
  /** The end of the URL that the list is read from. */
  url: string;
  /** What that URL answers without rows, when it is not a page. */
  none?: unknown;
  /** The other reads that the page cannot do without. */
  also?: Answers;
  failed: string;
  empty: string;
  /** The next step that an empty list offers to this user, who may do everything. */
  action?: string;
}

const PAGE = { content: [], roles: [], total_elements: 0, total_pages: 0 };

const DATASOURCE = {
  id: 'd-1',
  name: 'Orders',
  db_type: 'POSTGRESQL',
  host: 'db.internal',
  port: 5432,
  database_name: 'app',
  username: 'svc',
  ssl_mode: 'REQUIRE',
  connection_pool_size: 10,
  max_rows_per_query: 1000,
  read_replicas: [],
  active: true,
  created_at: '2026-05-01T00:00:00Z',
};
const CONNECTOR = {
  id: 'c-1',
  name: 'Billing',
  protocol: 'REST',
  base_url: 'https://api.internal',
  auth_method: 'NONE',
  default_headers: {},
  active: true,
  created_at: '2026-05-01T00:00:00Z',
};

const LISTS: ListPage[] = [
  { path: '/queries', url: '/queries', failed: 'Could not load the queries', empty: 'No queries yet', action: 'Open the SQL editor' },
  { path: '/api-requests', url: '/api-requests', failed: 'Could not load the API requests', empty: 'No API requests yet', action: 'Open the API editor' },
  { path: '/deployments', url: '/deployment-requests', failed: 'Could not load the deployments', empty: 'No deployment requests yet', action: 'How to connect a pipeline' },
  { path: '/request-groups', url: '/request-groups', failed: 'Could not load the request groups', empty: 'No request groups yet.', action: 'New group' },
  { path: '/access-requests', url: '/access-requests', failed: 'Could not load your access requests', empty: 'You have no access requests yet' },
  { path: '/lifecycle/erasure', url: '/erasure-requests', failed: 'Could not load your erasure requests', empty: 'No erasure requests' },
  { path: '/admin/access-requests', url: '/access-requests', failed: 'Could not load the access requests', empty: 'No access requests awaiting your review' },
  { path: '/reviews?tab=api', url: '/api-reviews', failed: 'Could not load the review queue', empty: 'No API requests awaiting review' },
  { path: '/reviews?tab=deployments', url: '/deployment-reviews', failed: 'Could not load the review queue', empty: 'No deployments waiting for review' },
  { path: '/reviews?tab=rollbacks', url: '/deployment-rollback-reviews', failed: 'Could not load the rollback reviews', empty: 'No rollback reviews' },
  { path: '/reviews/attestations', url: '/attestations/items', failed: 'Could not load worklist', empty: 'Nothing to review' },
  { path: '/request-groups/reviews', url: '/request-groups/reviews', failed: 'Could not load the review queue', empty: 'No groups awaiting review.' },
  { path: '/datasources', url: '/datasources', failed: 'Failed to load datasources', empty: 'No datasources yet — add one to get started.', action: 'Add datasource' },
  { path: '/api-connectors', url: '/api-connectors', failed: 'Could not load the API connectors', empty: 'No API connectors yet', action: 'New connector' },
  { path: '/admin/deployment-pipelines', url: '/deployment-pipelines', failed: 'Could not load the deployment pipelines', empty: 'No deployment pipelines yet', action: 'Add pipeline' },
  { path: '/admin/users', url: '/admin/users', failed: 'Failed to load users', empty: 'No users yet.', action: 'Invite via email' },
  { path: '/admin/groups', url: '/admin/groups', failed: 'Could not load the groups', empty: 'No groups yet', action: 'Create group' },
  { path: '/admin/review-plans', url: '/review-plans', failed: 'Failed to load review plans', empty: 'No review plans yet — add one to start governing query review.', action: 'Add review plan' },
  { path: '/admin/routing-policies', url: '/routing-policies', none: [], failed: 'Could not load routing policies.', empty: 'No routing policies yet. Queries fall through to the datasource review plan.', action: 'Add policy' },
  { path: '/admin/roles', url: '/admin/roles', failed: 'Failed to load roles', empty: 'No roles yet.', action: 'Create role' },
  { path: '/admin/decision-hooks', url: '/decision-hooks', none: [], failed: 'Could not load decision hooks.', empty: 'No decision hooks yet. Queries that match no routing policy go straight to the grant fast path and the review plan.', action: 'Add hook' },
  { path: '/admin/lifecycle/policies', url: '/lifecycle/policies', failed: 'Could not load policies', empty: 'No retention policies', action: 'Create policy' },
  { path: '/admin/attestation', url: '/attestation-campaigns', failed: 'Could not load campaigns', empty: 'No attestation campaigns', action: 'Create campaign' },
  { path: '/admin/notifications', url: '/notification-channels', none: [], failed: 'Failed to load notification channels', empty: 'No notification channels yet — add one to start receiving alerts.', action: 'Add channel' },
  { path: '/admin/audit-sinks', url: '/audit-sinks', none: [], failed: 'Failed to load audit sinks', empty: 'No audit sinks yet — add one to stream the audit log to your SIEM or WORM storage.', action: 'Add sink' },
  { path: '/admin/data-classifications', url: '/data-classifications', failed: 'Could not load the data classifications', empty: 'No classification tags' },
  { path: '/admin/audit-log', url: '/audit-log', failed: 'Failed to load audit log', empty: 'No audit events yet' },
  { path: '/admin/organizations', url: '/platform/organizations', failed: 'Could not load organizations', empty: 'No organizations yet.', action: 'Add organization' },
  { path: '/admin/ai-configs', url: '/admin/ai-configs', none: [], failed: 'Failed to load AI configurations', empty: 'No AI configurations yet', action: 'Add AI configuration' },
  { path: '/admin/service-accounts', url: '/admin/service-accounts', failed: 'Could not load service accounts', empty: 'No service accounts yet', action: 'Create service account' },
  { path: '/admin/anomalies', url: '/admin/anomalies', failed: 'Could not load anomalies', empty: 'No anomalies' },
  { path: '/admin/break-glass', url: '/admin/break-glass', failed: 'Failed to load break-glass events', empty: 'No break-glass events' },
  { path: '/admin/drivers', url: '/datasources/drivers', none: { drivers: [] }, failed: 'Could not load custom drivers.', empty: 'No custom drivers yet', action: 'Upload driver' },
  { path: '/admin/connectors', url: '/datasources/connectors', none: { connectors: [] }, failed: 'Could not load connectors', empty: 'No connectors found' },
  { path: '/lifecycle/erasure-reviews', url: '/lifecycle/erasure-reviews', failed: 'Could not load the review queue', empty: 'Nothing to review' },
  { path: '/schema-change-sets', url: '/schema-change-sets', failed: 'Could not load change sets', empty: 'No schema change sets yet', action: 'New change set' },
  { path: '/schema-drift', url: '/schema-drift/findings', also: { '/schema-change-pipelines': [], '/schema-drift/scans': PAGE }, failed: 'Could not load schema drift', empty: 'No environment to scan' },
  { path: '/deployment-versions', url: '/deployment-environment-versions', failed: 'Could not load the deployed versions', empty: 'Nothing deployed yet' },
  { path: '/admin/jobs', url: '/platform/jobs', none: { scheduling_enabled: true, jobs: [] }, failed: 'Could not load the scheduled jobs', empty: 'No scheduled jobs are registered' },
  { path: '/admin/sql-review', url: '/sql-review-rulesets', none: [], also: { '/sql-review/rules': [] }, failed: 'Could not load SQL review rulesets.', empty: 'No rulesets yet. Queries run without deterministic rule checks until a ruleset is bound to an environment or set as the organization default.', action: 'Add ruleset' },
  { path: '/admin/sql-review?tab=rules', url: '/sql-review-rules', none: [], failed: 'Could not load custom rules', empty: 'No custom rules yet', action: 'Create rule' },
  { path: '/admin/over-provisioned-access', url: '/over-provisioned-access', failed: 'Could not load the over-provisioned access report', empty: 'No standing grants' },
  { path: '/admin/privileged-access', url: '/privileged-access', failed: 'Could not load the privileged-access report', empty: 'No privileged access' },
  { path: '/api-call-templates', url: '/api-call-templates', failed: 'The templates could not be loaded', empty: 'No call templates yet', action: 'Open API editor' },
  { path: '/admin/datasource-health', url: '/datasource-health', failed: "Couldn't load datasource health", empty: 'No datasources yet' },
  { path: '/datasources/d-1/settings?tab=activity', url: '/queries', also: { '/datasources/d-1': DATASOURCE }, failed: 'Failed to load recent queries', empty: 'No queries have been submitted against this datasource yet.' },
  { path: '/api-connectors/c-1/settings?tab=schema', url: '/schemas', none: [], also: { '/api-connectors/c-1': CONNECTOR }, failed: 'Could not load the schemas', empty: 'No schema yet' },
  { path: '/api-connectors/c-1/settings?tab=operations', url: '/operations', none: [], also: { '/api-connectors/c-1': CONNECTOR }, failed: 'Could not load the operations', empty: 'No operations — upload a schema' },
];

const listAt = (path: string) =>
  LISTS.find((list) => list.path === path) ??
  LISTS.find((list) => list.path === path.split('?')[0])!;

/** Finds nothing in the list. */
const nothing = ({ url, none = PAGE, also }: ListPage) => answering({ [url]: none, ...also });

/** The first visit to a page also loads its code. */
const LAZY = { timeout: 10_000 };

function Location() {
  return <span data-testid="location">{useLocation().pathname}</span>;
}

const open = (path: string) =>
  render(
    <QueryClientProvider client={new QueryClient()}>
      <MemoryRouter initialEntries={[path]}>
        <App />
        <Location />
      </MemoryRouter>
    </QueryClientProvider>,
  );

const emptyState = (title: string) =>
  within(screen.getByText(title).closest<HTMLElement>('.af-empty')!);

const signIn = (permissions: AuthUser['permissions']) =>
  useAuthStore.setState({
    accessToken: 'token',
    user: {
      id: 'u-1',
      email: 'admin@example.com',
      display_name: 'Admin',
      role: 'ADMIN',
      role_id: null,
      permissions,
      auth_provider: 'LOCAL',
      totp_enabled: false,
      platform_admin: true,
      preferred_language: null,
    } satisfies AuthUser,
  });

const realAdapter = apiClient.defaults.adapter;

beforeEach(() => {
  useSetupStore.setState({ setupRequired: false });
  signIn(SYSTEM_ROLE_PERMISSIONS.ADMIN);
});

afterEach(() => {
  apiClient.defaults.adapter = realAdapter;
  useAuthStore.setState({ user: null, accessToken: null });
});

describe('a list that cannot be read, and is then empty', () => {
  it.each(LISTS)('$path', async (list) => {
    const { path, url, also, failed, empty, action } = list;
    apiClient.defaults.adapter = broken(url, also);
    open(path);

    const error = within(await screen.findByTestId('list-load-error', {}, LAZY));
    expect(error.getByText(failed)).toBeInTheDocument();
    expect(error.getByText('database is on fire')).toBeInTheDocument();
    expect(screen.queryByText(empty)).toBeNull();

    apiClient.defaults.adapter = nothing(list);
    fireEvent.click(error.getByRole('button', { name: /Retry/ }));
    await screen.findByText(empty);
    expect(screen.queryByTestId('list-load-error')).toBeNull();

    const shown = emptyState(empty);
    expect(shown.queryByRole('button', { name: 'Clear filters' })).toBeNull();
    if (action) {
      expect(shown.getByText(action)).toBeInTheDocument();
    } else {
      expect(shown.queryByRole('button')).toBeNull();
      expect(shown.queryByRole('link')).toBeNull();
    }
  });
});

describe('a list whose first read waits for the network', () => {
  afterEach(() => onlineManager.setOnline(true));

  // A settings page waits for its own item first, so its tabs are not there yet.
  const pages = LISTS.filter((list) => !list.path.includes('/settings'));

  it.each(pages)('$path is not called empty', async (list) => {
    const { path, empty } = list;
    apiClient.defaults.adapter = nothing(list);
    onlineManager.setOnline(false);
    open(path);
    await waitFor(
      () => expect(document.querySelector('.af-list-loading')).not.toBeNull(),
      LAZY,
    );
    expect(screen.queryByText(empty)).toBeNull();
  });
});

describe('the next step from an empty list', () => {
  it.each([
    ['/queries', '/editor'],
    ['/api-requests', '/api-editor'],
  ])('%s leads to the editor only a user who may submit', async (path, editor) => {
    const list = listAt(path);
    const { empty, action = '' } = list;
    apiClient.defaults.adapter = nothing(list);
    signIn(SYSTEM_ROLE_PERMISSIONS.ADMIN.filter((p) => p !== 'QUERY_SUBMIT_DML'));
    const { unmount } = open(path);
    await screen.findByText(empty, {}, LAZY);
    expect(screen.queryByText(action)).toBeNull();
    unmount();

    signIn(SYSTEM_ROLE_PERMISSIONS.ADMIN);
    open(path);
    fireEvent.click(await screen.findByText(action, {}, LAZY));
    await waitFor(() => expect(screen.getByTestId('location')).toHaveTextContent(editor));
  });

  it.each([
    '/admin/users',
    '/admin/groups',
    '/admin/review-plans',
    '/admin/routing-policies',
    '/admin/roles',
    '/admin/decision-hooks',
    '/admin/lifecycle/policies',
    '/admin/attestation',
    '/admin/notifications',
    '/admin/audit-sinks',
    '/admin/deployment-pipelines',
    '/api-connectors',
    '/admin/organizations',
    '/admin/service-accounts',
    '/admin/drivers',
    '/schema-change-sets',
    '/admin/sql-review',
    '/admin/sql-review?tab=rules',
  ])('%s opens the form that the header button opens', async (path) => {
    const list = listAt(path);
    const { empty, action = '' } = list;
    apiClient.defaults.adapter = nothing(list);
    open(path);
    await screen.findByText(empty, {}, LAZY);
    expect(screen.queryByRole('dialog')).toBeNull();
    fireEvent.click(emptyState(empty).getByText(action));
    expect(await screen.findByRole('dialog')).toBeInTheDocument();
  });
});

const pick = (select: number, option: number) => async () => {
  const box = document.querySelectorAll('.af-filter-bar .ant-select')[select]!;
  fireEvent.mouseDown(box.querySelector('input')!);
  await waitFor(() =>
    expect(document.querySelectorAll('.ant-select-item-option').length).toBeGreaterThan(option),
  );
  fireEvent.click(document.querySelectorAll('.ant-select-item-option')[option]!);
};
const search = async () => {
  fireEvent.change(textFilters()[0]!, { target: { value: 'zzz' } });
};
const alreadyFiltered = async () => {};

const FILTERED: [path: string, filter: () => Promise<void>][] = [
  ['/queries?status=TIMED_OUT&risk=HIGH', alreadyFiltered],
  ['/admin/audit-log?resource_type=datasource&from=2026-05-01', alreadyFiltered],
  ['/admin/users?q=zzz', alreadyFiltered],
  ['/admin/users', pick(1, 1)],
  ['/api-requests', pick(0, 1)],
  ['/deployments', pick(0, 1)],
  ['/request-groups', pick(0, 1)],
  ['/request-groups', search],
  ['/admin/attestation', pick(0, 1)],
  ['/reviews?tab=api', search],
  ['/reviews?tab=deployments', search],
  ['/reviews?tab=rollbacks', pick(0, 2)],
  ['/datasources', search],
  ['/schema-change-sets', pick(1, 1)],
  ['/deployment-versions', search],
  ['/api-call-templates', search],
];

describe('a list whose filters match nothing', () => {
  it.each(FILTERED)('%s is not called empty, and can be cleared', async (path, filter) => {
    const list = listAt(path);
    const { empty } = list;
    apiClient.defaults.adapter = nothing(list);
    open(path);
    if (filter !== alreadyFiltered) await screen.findByText(empty, {}, LAZY);
    await filter();

    expect(await screen.findByText('No matches', {}, LAZY)).toBeInTheDocument();
    expect(screen.queryByText(empty)).toBeNull();

    fireEvent.click(screen.getByRole('button', { name: 'Clear filters' }));
    expect(await screen.findByText(empty)).toBeInTheDocument();
    expect(screen.queryByText('No matches')).toBeNull();
  });
});

/** Finds nothing at `url`, on any of its three pages, and has one thing to pick in every other list. */
const threePages =
  (url: string, seen: unknown[]): AxiosAdapter =>
  (config) => {
    if (config.url?.endsWith('/schema-change-pipelines')) {
      return answering({ [config.url]: [{ id: 'x-1', name: 'Thing', environments: [] }] })(config);
    }
    const own = config.url?.endsWith(url);
    if (own) seen.push(config.params);
    if (config.url?.endsWith('/saved-views')) return refusal(config, 404, '');
    return Promise.resolve({
      status: 200,
      statusText: 'OK',
      headers: {},
      config,
      data: {
        content: own ? [] : [{ id: 'x-1', name: 'Thing' }],
        roles: [{ id: 'x-1', name: 'Thing' }],
        total_elements: 60,
        total_pages: 3,
      },
    });
  };

const textFilters = () =>
  document.querySelectorAll<HTMLInputElement>('.af-filter-bar input:not([role="combobox"], [type="radio"], [date-range])');
const choiceFilters = () => document.querySelectorAll('.af-filter-bar .ant-select');

describe('every filter of a list', () => {
  it.each([
    ['/api-requests', 3, 4, 0],
    ['/reviews?tab=api', 1, 3, 0],
    // Its first choice, the pipeline, offers only the pipelines of the loaded rows.
    ['/reviews?tab=deployments', 1, 2, 1],
    ['/deployments', 2, 2, 0],
    ['/request-groups', 1, 1, 0],
    ['/admin/attestation', 0, 1, 0],
    ['/admin/users', 1, 3, 0],
    ['/schema-change-sets', 0, 2, 0],
    ['/api-call-templates', 1, 1, 0],
  ])('%s counts as a filter and is cleared', async (path, texts, choices, firstChoice) => {
    const { url, empty } = listAt(path);
    apiClient.defaults.adapter = threePages(url, []);
    open(path);
    await screen.findByText(empty, {}, LAZY);
    expect([textFilters().length, choiceFilters().length]).toEqual([texts, choices]);

    const clear = async () => {
      await screen.findByText('No matches');
      fireEvent.click(screen.getByRole('button', { name: 'Clear filters' }));
      await screen.findByText(empty);
      expect(screen.queryByText('No matches')).toBeNull();
    };
    for (let i = 0; i < texts; i += 1) {
      fireEvent.change(textFilters()[i]!, { target: { value: 'zzz' } });
      await clear();
      expect(textFilters()[i]).toHaveValue('');
    }
    for (let i = firstChoice; i < choices; i += 1) {
      fireEvent.mouseDown(choiceFilters()[i]!.querySelector('input')!);
      const second = await waitFor(() => {
        const lists = document.querySelectorAll('.ant-select-dropdown');
        const option = lists[lists.length - 1]?.querySelectorAll('.ant-select-item-option')[1];
        expect(lists).toHaveLength(i - firstChoice + 1);
        expect(option).toBeDefined();
        return option!;
      });
      fireEvent.click(second);
      await clear();
    }
  });

  it.each([
    '/queries',
    '/api-requests',
    '/request-groups',
    '/reviews?tab=api',
    '/reviews?tab=deployments',
    '/deployment-versions',
    '/api-call-templates',
    '/admin/break-glass',
    '/admin/over-provisioned-access',
  ])(
    '%s goes back to the first page when its filters are cleared',
    async (path) => {
      const { url, empty } = listAt(path);
      const seen: { page?: number }[] = [];
      apiClient.defaults.adapter = threePages(url, seen);
      open(path);
      await screen.findByText(empty, {}, LAZY);
      // The search only narrows the loaded rows, so it does not change the page itself.
      await search();
      fireEvent.click(await screen.findByRole('button', { name: 'Page 3' }));
      await waitFor(() => expect(seen).toContainEqual(expect.objectContaining({ page: 2 })));
      fireEvent.click(await screen.findByRole('button', { name: 'Clear filters' }));
      await screen.findByText(empty);
      expect(screen.getByRole('button', { name: 'Page 1' })).toHaveAttribute('aria-current', 'page');
    },
  );
});

/** Chooses `option` in the choice at `index`, or types into the text field at `index`. */
const choose = (index: number, option: string) => async () => {
  fireEvent.mouseDown(screen.getAllByRole('combobox')[index]!);
  fireEvent.click((await screen.findAllByTitle(option)).at(-1)!);
};
const type = (index: number, value: string) => async () => {
  fireEvent.change(screen.getAllByRole('textbox')[index]!, { target: { value } });
};
const USER_ID = '11111111-1111-4111-8111-111111111111';

describe('a filter of a report or a worklist', () => {
  it.each([
    ['/admin/anomalies', choose(0, 'Dismissed')],
    ['/admin/anomalies', choose(1, 'Thing')],
    ['/admin/anomalies', type(0, USER_ID)],
    ['/admin/anomalies', type(1, 'rows')],
    ['/admin/break-glass', choose(0, 'Reviewed')],
    ['/admin/break-glass', choose(1, 'Thing')],
    ['/admin/break-glass', type(0, USER_ID)],
    ['/admin/over-provisioned-access', choose(0, 'Datasource')],
    ['/admin/over-provisioned-access', choose(1, 'Never used')],
    ['/admin/over-provisioned-access', type(0, USER_ID)],
    ['/admin/privileged-access', choose(0, 'Break-glass')],
    ['/admin/privileged-access', type(0, USER_ID)],
    ['/admin/service-accounts', choose(0, 'Bootstrap')],
    ['/admin/connectors', async () => {
      fireEvent.change(screen.getByRole('searchbox'), { target: { value: 'zzz' } });
    }],
    ['/deployment-versions', choose(0, 'Thing')],
    ['/deployment-versions', choose(2, 'Behind latest only')],
    ['/schema-drift', choose(0, 'Thing')],
  ])('%s counts and is cleared (case %#)', async (path, filter) => {
    const list = listAt(path);
    const answers = threePages(list.url, []);
    apiClient.defaults.adapter = (config) =>
      list.none && config.url?.endsWith(list.url) ? nothing(list)(config) : answers(config);
    open(path);
    await screen.findByText(list.empty, {}, LAZY);
    await filter();

    fireEvent.click(await screen.findByRole('button', { name: 'Clear filters' }));
    expect(await screen.findByText(list.empty)).toBeInTheDocument();
    expect(screen.queryByText('No matches')).toBeNull();
  });

  it.each([
    ['/admin/anomalies', choose(0, 'All statuses')],
    ['/admin/break-glass', choose(0, 'All statuses')],
    ['/schema-drift', choose(2, 'All statuses')],
    // Text that is not a user id is not sent.
    ['/admin/privileged-access', type(0, 'not an id')],
  ])('%s does not count what hides nothing', async (path, filter) => {
    const list = listAt(path);
    const seen: unknown[] = [];
    apiClient.defaults.adapter = threePages(list.url, seen);
    open(path);
    await screen.findByText(list.empty, {}, LAZY);
    await filter();

    await waitFor(() => expect(screen.getByText(list.empty)).toBeInTheDocument());
    expect(screen.queryByText('No matches')).toBeNull();
  });
});

describe('the scheduled jobs of a server whose scheduler is off', () => {
  it('say so instead of "none registered"', async () => {
    const list = { ...listAt('/admin/jobs'), none: { scheduling_enabled: false, jobs: [] } };
    apiClient.defaults.adapter = nothing(list);
    open(list.path);
    expect(await screen.findByText('Scheduler disabled', {}, LAZY)).toBeInTheDocument();
    expect(screen.queryByText(list.empty)).toBeNull();
  });
});

describe('the schema tree of a datasource', () => {
  it('shows why it cannot be read, and is then there', async () => {
    const also = { '/datasources/d-1': DATASOURCE };
    apiClient.defaults.adapter = broken('/schema', also);
    open('/datasources/d-1/settings?tab=schema');

    const error = within(await screen.findByTestId('list-load-error', {}, LAZY));
    expect(error.getByText('Failed to load schema')).toBeInTheDocument();
    expect(error.getByText('database is on fire')).toBeInTheDocument();

    const schemas = [{ name: 'public', tables: [] }];
    apiClient.defaults.adapter = answering({ '/schema': { schemas }, ...also });
    fireEvent.click(error.getByRole('button', { name: /Retry/ }));
    expect(await screen.findByText('public')).toBeInTheDocument();
    expect(screen.queryByTestId('list-load-error')).toBeNull();
  });
});

describe('a list built from several reads', () => {
  it('reports the rule catalog that the rulesets need', async () => {
    const list = listAt('/admin/sql-review');
    apiClient.defaults.adapter = broken('/sql-review/rules', { [list.url]: [] });
    open(list.path);

    const error = within(await screen.findByTestId('list-load-error', {}, LAZY));
    expect(error.getByText('Could not load the rule catalog.')).toBeInTheDocument();
    expect(error.getByText('database is on fire')).toBeInTheDocument();
    apiClient.defaults.adapter = nothing(list);
    fireEvent.click(error.getByRole('button', { name: /Retry/ }));
    expect(await screen.findByText(list.empty)).toBeInTheDocument();
  });

  it.each(['/schema-change-pipelines', '/schema-drift/scans'])(
    'reports schema drift without %s',
    async (url) => {
      const list = listAt('/schema-drift');
      apiClient.defaults.adapter = broken(url, { [list.url]: PAGE, ...list.also });
      open(list.path);

      const error = within(await screen.findByTestId('list-load-error', {}, LAZY));
      expect(error.getByText('database is on fire')).toBeInTheDocument();
      apiClient.defaults.adapter = nothing(list);
      fireEvent.click(error.getByRole('button', { name: /Retry/ }));
      expect(await screen.findByText(list.empty)).toBeInTheDocument();
    },
  );
});
