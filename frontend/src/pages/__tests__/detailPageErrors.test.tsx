import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { act, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { AxiosError, type AxiosAdapter, type AxiosResponse } from 'axios';
import { MemoryRouter, Outlet, useLocation } from 'react-router-dom';
import '@/i18n';
import type { AuthUser } from '@/api/auth';
import { apiClient } from '@/api/client';
import { App } from '@/App';
import { SYSTEM_ROLE_PERMISSIONS } from '@/mocks/systemRolePermissions';
import { useAuthStore } from '@/store/authStore';
import { useSetupStore } from '@/store/setupStore';

/** Every page about one item, opened through the real routes while the server refuses every read. */

vi.mock('@/layouts/AppLayout', () => ({ AppLayout: () => <Outlet /> }));
const app = vi.hoisted(() => ({ client: null as unknown }));
vi.mock('@/api/queryClient', () => ({
  createQueryClient: () =>
    (app.client = new QueryClient({ defaultOptions: { queries: { retry: false } } })),
}));

const ID = '3f2b8c1e-5d4a-4f6b-9c7d-0a1b2c3d4e5f';

const DETAIL_PAGES: [path: string, list: string][] = [
  [`/queries/${ID}`, '/queries'],
  [`/reviews/${ID}/decide`, '/reviews'],
  [`/datasources/${ID}/settings`, '/datasources'],
  [`/api-requests/${ID}`, '/api-requests'],
  [`/api-connectors/${ID}/settings`, '/api-connectors'],
  [`/deployments/${ID}`, '/deployments'],
  [`/deployment-versions/${ID}`, '/deployments'],
  [`/deployment-metrics/${ID}`, '/deployments'],
  [`/request-groups/${ID}`, '/request-groups'],
  [`/request-groups/${ID}/edit`, '/request-groups'],
  [`/schema-change-sets/${ID}`, '/schema-change-sets'],
  [`/admin/deployment-pipelines/${ID}`, '/admin/deployment-pipelines'],
  [`/admin/groups/${ID}`, '/admin/groups'],
  [`/admin/organizations/${ID}`, '/admin/organizations'],
  [`/admin/attestation/${ID}`, '/admin/attestation'],
  [`/admin/service-accounts/${ID}`, '/admin/service-accounts'],
  [`/admin/ai-configs/${ID}`, '/admin/ai-configs'],
];

const refuse =
  (status: number, detail: string): AxiosAdapter =>
  (config) =>
    Promise.reject(
      new AxiosError('failed', 'ERR_BAD_RESPONSE', config, undefined, {
        status,
        data: { detail },
        headers: {},
        config,
      } as AxiosResponse),
    );

/** Answers the read of the item at `url` with `body`, and every other read with nothing. */
const answer =
  (url: string, body: unknown): AxiosAdapter =>
  (config) =>
    Promise.resolve({
      status: 200,
      statusText: 'OK',
      headers: {},
      config,
      data: config.url?.endsWith(url)
        ? body
        : { content: [], members: [], total_elements: 0 },
    });

const refetch = () => act(() => (app.client as QueryClient).refetchQueries());

function Location() {
  return <span data-testid="location">{useLocation().pathname}</span>;
}

/** The first visit to a page also loads its code. */
const LAZY = { timeout: 10_000 };

const at = () => screen.getByTestId('location').textContent;

const open = (path: string) =>
  render(
    <QueryClientProvider client={new QueryClient()}>
      <MemoryRouter initialEntries={[path]}>
        <App />
        <Location />
      </MemoryRouter>
    </QueryClientProvider>,
  );

const realAdapter = apiClient.defaults.adapter;

beforeEach(() => {
  useSetupStore.setState({ setupRequired: false });
  useAuthStore.setState({
    accessToken: 'token',
    user: {
      id: 'u-1',
      email: 'admin@example.com',
      display_name: 'Admin',
      role: 'ADMIN',
      role_id: null,
      permissions: SYSTEM_ROLE_PERMISSIONS.ADMIN,
      auth_provider: 'LOCAL',
      totp_enabled: false,
      platform_admin: true,
      preferred_language: null,
    } satisfies AuthUser,
  });
});

afterEach(() => {
  apiClient.defaults.adapter = realAdapter;
  useAuthStore.setState({ user: null, accessToken: null });
});

describe('a detail page whose item cannot be read', () => {
  it.each(DETAIL_PAGES)('%s shows the shared wording for a 404', async (path, list) => {
    apiClient.defaults.adapter = refuse(404, 'server wording');
    open(path);

    expect(await screen.findByText('Not found', {}, LAZY)).toBeInTheDocument();
    expect(
      screen.getByText('This item does not exist, or you do not have access to it.'),
    ).toBeInTheDocument();
    expect(screen.queryByText('server wording')).toBeNull();
    expect(document.querySelectorAll('h1')).toHaveLength(1);
    expect(at()).toBe(path);

    fireEvent.click(screen.getByText('Back to list'));
    await waitFor(() => expect(at()).toBe(list), LAZY);
  });

  it.each(DETAIL_PAGES)('%s shows any other failure with Retry', async (path) => {
    apiClient.defaults.adapter = refuse(500, 'database is on fire');
    open(path);

    expect(await screen.findByText('Could not load this page', {}, LAZY)).toBeInTheDocument();
    expect(screen.getByText('database is on fire')).toBeInTheDocument();
    expect(screen.queryByText('Not found')).toBeNull();

    // A different answer proves that Retry reads again.
    apiClient.defaults.adapter = refuse(404, '');
    fireEvent.click(screen.getByText('Retry'));
    expect(await screen.findByText('Not found')).toBeInTheDocument();
  });
});

/** [path, url of the item, item, a text that only the loaded page has] */
const LOADED: [path: string, url: string, item: unknown, text: string][] = [
  [
    `/admin/groups/${ID}`,
    `/groups/${ID}`,
    { id: ID, name: 'Data stewards', description: 'Own the data', member_count: 0 },
    'Own the data',
  ],
  [
    `/admin/attestation/${ID}`,
    `/attestation-campaigns/${ID}`,
    { id: ID, name: 'Q4 review', scope: 'ORGANIZATION', status: 'OPEN', total_items: 4711 },
    '4711',
  ],
  [
    `/deployment-versions/${ID}`,
    `/environment-versions`,
    [
      {
        pipeline_id: ID,
        pipeline_name: 'Checkout',
        environment: { id: 'env-1', name: 'staging-eu', tags: [], sort_order: 1 },
        current_version: '2.4.0',
        drift: { latest_version: '2.4.0', drifted: false },
      },
    ],
    'staging-eu',
  ],
];

describe('a detail page that fails to refresh', () => {
  it.each(LOADED)('%s keeps the item, says so, and recovers', async (path, url, item, text) => {
    apiClient.defaults.adapter = answer(url, item);
    open(path);
    expect(await screen.findByText(text, {}, LAZY)).toBeInTheDocument();
    expect(screen.queryByText('Could not refresh this page')).toBeNull();

    apiClient.defaults.adapter = (config) =>
      config.url?.endsWith(url)
        ? refuse(500, 'database is on fire')(config)
        : answer(url, item)(config);
    await refetch();
    // Exactly one: a page and a tab that read the same query must not both say it.
    expect(await screen.findAllByText('Could not refresh this page')).toHaveLength(1);
    expect(screen.getByText('database is on fire')).toBeInTheDocument();
    expect(screen.getByText(text)).toBeInTheDocument();

    apiClient.defaults.adapter = answer(url, item);
    fireEvent.click(screen.getByText('Retry'));
    await waitFor(() => expect(screen.queryByText('Could not refresh this page')).toBeNull());
    expect(screen.getByText(text)).toBeInTheDocument();
  });

  it('says that the item is gone when the refresh answers 404, without losing a draft', async () => {
    const url = `/request-groups/${ID}`;
    apiClient.defaults.adapter = answer(url, {
      id: ID,
      name: 'Nightly batch',
      status: 'DRAFT',
      submitted_by_user_id: 'u-1',
      continue_on_error: false,
      items: [],
    });
    open(`/request-groups/${ID}/edit`);
    fireEvent.change(await screen.findByDisplayValue('Nightly batch', {}, LAZY), {
      target: { value: 'Renamed batch' },
    });

    apiClient.defaults.adapter = refuse(404, 'server wording');
    await refetch();
    expect(
      await screen.findByText('This item does not exist, or you do not have access to it.'),
    ).toBeInTheDocument();
    expect(screen.queryByText('server wording')).toBeNull();
    expect(screen.getByDisplayValue('Renamed batch')).toBeInTheDocument();
  });
});

/** [path, url of the item, item, url of its list, list, title of the failure, text of an empty list, text of a read list] */
const SECONDARY = [
  [
    `/admin/groups/${ID}`,
    `/groups/${ID}`,
    { id: ID, name: 'Data stewards', description: null, member_count: 1 },
    '/members',
    { members: [{ user_id: 'u-2', group_id: ID, email: 'bo@example.com', display_name: null, source: 'MANUAL' }] },
    'Could not load the group members',
    'No members yet',
    'bo@example.com',
  ],
  [
    `/admin/attestation/${ID}`,
    `/attestation-campaigns/${ID}`,
    { id: ID, name: 'Q4 review', scope: 'ORGANIZATION', status: 'OPEN', total_items: 1 },
    '/items',
    {
      content: [
        {
          id: 'i-1',
          subject_user_email: 'bo@example.com',
          subject_user_display_name: 'Bo',
          decision: 'PENDING',
          usage_recommendation: null,
        },
      ],
      total_elements: 1,
    },
    'Could not load the campaign items',
    'This campaign has no items yet.',
    'bo@example.com',
  ],
  [
    `/admin/organizations/${ID}`,
    `/organizations/${ID}`,
    { id: ID, name: 'Acme', slug: 'acme' },
    '/usage',
    { datasource_count: 7, max_datasources: 10, user_count: 1, max_users: 10, queries_last_24h: 1, max_queries_per_day: 10 },
    'Could not load the usage',
    null,
    '7 / 10',
  ],
] as const;

describe('a detail page whose item loads but whose list does not', () => {
  it.each(SECONDARY)(
    '%s says so instead of showing nothing, and recovers',
    async (path, url, item, listUrl, list, title, empty, text) => {
      const broken: AxiosAdapter = (config) =>
        config.url?.endsWith(listUrl)
          ? refuse(500, 'database is on fire')(config)
          : answer(url, item)(config);
      const working: AxiosAdapter = (config) =>
        config.url?.endsWith(listUrl) ? answer(listUrl, list)(config) : answer(url, item)(config);

      apiClient.defaults.adapter = broken;
      open(path);
      expect(await screen.findByText(title, {}, LAZY)).toBeInTheDocument();
      expect(screen.getByText('database is on fire')).toBeInTheDocument();
      if (empty) expect(screen.queryByText(empty)).toBeNull();
      expect(document.querySelector('.ant-skeleton')).toBeNull();

      apiClient.defaults.adapter = working;
      fireEvent.click(screen.getByText('Retry'));
      expect(await screen.findByText(text)).toBeInTheDocument();
      expect(screen.queryByText(title)).toBeNull();

      // What was read stays when a later read fails.
      apiClient.defaults.adapter = broken;
      await refetch();
      expect(await screen.findByText(title)).toBeInTheDocument();
      expect(screen.getByText(text)).toBeInTheDocument();
    },
  );
});

describe('a path with no route', () => {
  it('shows the not-found page where the user is', async () => {
    open('/no/such/page');
    expect(await screen.findByRole('heading', { level: 1, name: 'Page not found' })).toBeInTheDocument();
    expect(at()).toBe('/no/such/page');
  });

  it('leads to /login when signed out', () => {
    apiClient.defaults.adapter = refuse(500, '');
    useAuthStore.setState({ user: null, accessToken: null });
    open('/no/such/page');
    expect(at()).toBe('/login');
  });
});
