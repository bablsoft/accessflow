import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { onlineManager, QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { AxiosError, type AxiosAdapter, type AxiosResponse } from 'axios';
import { MemoryRouter, Outlet, useLocation } from 'react-router-dom';
import '@/i18n';
import type { AuthUser } from '@/api/auth';
import { apiClient } from '@/api/client';
import { App } from '@/App';
import { SYSTEM_ROLE_PERMISSIONS } from '@/mocks/systemRolePermissions';
import { useAuthStore } from '@/store/authStore';
import { useSetupStore } from '@/store/setupStore';

/** Every list page, opened through the real routes: failed, empty and filtered to nothing. */

vi.mock('@/layouts/AppLayout', () => ({ AppLayout: () => <Outlet /> }));
vi.mock('@/api/queryClient', () => ({
  createQueryClient: () => new QueryClient({ defaultOptions: { queries: { retry: false } } }),
}));

interface ListPage {
  path: string;
  /** The end of the URL that the list is read from. */
  url: string;
  failed: string;
  empty: string;
  /** The next step that an empty list offers to this user, who may do everything. */
  action?: string;
}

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
  { path: '/admin/routing-policies', url: '/routing-policies', failed: 'Could not load routing policies.', empty: 'No routing policies yet. Queries fall through to the datasource review plan.', action: 'Add policy' },
  { path: '/admin/roles', url: '/admin/roles', failed: 'Failed to load roles', empty: 'No roles yet.', action: 'Create role' },
  { path: '/admin/decision-hooks', url: '/decision-hooks', failed: 'Could not load decision hooks.', empty: 'No decision hooks yet. Queries that match no routing policy go straight to the grant fast path and the review plan.', action: 'Add hook' },
  { path: '/admin/lifecycle/policies', url: '/lifecycle/policies', failed: 'Could not load policies', empty: 'No retention policies', action: 'Create policy' },
  { path: '/admin/attestation', url: '/attestation-campaigns', failed: 'Could not load campaigns', empty: 'No attestation campaigns', action: 'Create campaign' },
  { path: '/admin/notifications', url: '/notification-channels', failed: 'Failed to load notification channels', empty: 'No notification channels yet — add one to start receiving alerts.', action: 'Add channel' },
  { path: '/admin/audit-sinks', url: '/audit-sinks', failed: 'Failed to load audit sinks', empty: 'No audit sinks yet — add one to stream the audit log to your SIEM or WORM storage.', action: 'Add sink' },
  { path: '/admin/data-classifications', url: '/data-classifications', failed: 'Could not load the data classifications', empty: 'No classification tags' },
  { path: '/admin/audit-log', url: '/audit-log', failed: 'Failed to load audit log', empty: 'No audit events yet' },
];

/** The lists that are read as a bare array. */
const ARRAYS = ['/routing-policies', '/decision-hooks', '/notification-channels', '/audit-sinks'];

const refusal = (config: Parameters<AxiosAdapter>[0], status: number, detail: string) =>
  Promise.reject(
    new AxiosError('failed', 'ERR_BAD_RESPONSE', config, undefined, {
      status,
      data: { detail },
      headers: {},
      config,
    } as AxiosResponse),
  );

/** Fails the read of the list at `url`. Every other read of the page is refused in both cases. */
const broken =
  (url: string): AxiosAdapter =>
  (config) =>
    config.url?.endsWith(url) ? refusal(config, 500, 'database is on fire') : refusal(config, 404, '');

/** Finds nothing in the list at `url`. */
const nothing =
  (url: string): AxiosAdapter =>
  (config) =>
    config.url?.endsWith(url)
      ? Promise.resolve({
          status: 200,
          statusText: 'OK',
          headers: {},
          config,
          data: ARRAYS.includes(url)
            ? []
            : { content: [], roles: [], total_elements: 0, total_pages: 0 },
        })
      : refusal(config, 404, '');

const listAt = (path: string) =>
  LISTS.find((list) => list.path === path) ??
  LISTS.find((list) => list.path === path.split('?')[0])!;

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
  it.each(LISTS)('$path', async ({ path, url, failed, empty, action }) => {
    apiClient.defaults.adapter = broken(url);
    open(path);

    const error = within(await screen.findByTestId('list-load-error', {}, LAZY));
    expect(error.getByText(failed)).toBeInTheDocument();
    expect(error.getByText('database is on fire')).toBeInTheDocument();
    expect(screen.queryByText(empty)).toBeNull();

    apiClient.defaults.adapter = nothing(url);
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

  it.each(LISTS)('$path is not called empty', async ({ path, url, empty }) => {
    apiClient.defaults.adapter = nothing(url);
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
    const { url, empty, action = '' } = listAt(path);
    apiClient.defaults.adapter = nothing(url);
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
  ])('%s opens the form that the header button opens', async (path) => {
    const { url, empty, action = '' } = listAt(path);
    apiClient.defaults.adapter = nothing(url);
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
  fireEvent.change(document.querySelector('.af-filter-bar input')!, { target: { value: 'zzz' } });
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
];

describe('a list whose filters match nothing', () => {
  it.each(FILTERED)('%s is not called empty, and can be cleared', async (path, filter) => {
    const { url, empty } = listAt(path);
    apiClient.defaults.adapter = nothing(url);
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
  document.querySelectorAll<HTMLInputElement>('.af-filter-bar input:not([role="combobox"], [date-range])');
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

  it.each(['/queries', '/api-requests', '/request-groups', '/reviews?tab=api', '/reviews?tab=deployments'])(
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
