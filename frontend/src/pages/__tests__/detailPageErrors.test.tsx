import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { fireEvent, render, screen, waitFor } from '@testing-library/react';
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
vi.mock('@/api/queryClient', () => ({
  createQueryClient: () => new QueryClient({ defaultOptions: { queries: { retry: false } } }),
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
