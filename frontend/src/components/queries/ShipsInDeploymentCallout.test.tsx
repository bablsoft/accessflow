import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { ReactNode } from 'react';
import { render, screen, waitFor } from '@testing-library/react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { MemoryRouter } from 'react-router-dom';
import '@/i18n';
import { useAuthStore } from '@/store/authStore';
import type { AuthUser } from '@/api/auth';
import type { DeploymentRequest } from '@/types/api';

const { listMock } = vi.hoisted(() => ({ listMock: vi.fn() }));

vi.mock('@/api/deploymentRequests', async (importOriginal) => {
  const actual = await importOriginal<typeof import('@/api/deploymentRequests')>();
  return { ...actual, listDeploymentRequests: listMock };
});

import { ShipsInDeploymentCallout } from './ShipsInDeploymentCallout';

function setUser(overrides: Partial<AuthUser> = {}) {
  useAuthStore.setState({
    user: {
      id: 'u-1',
      email: 'u@example.com',
      display_name: 'U',
      role: 'ANALYST',
      role_id: null,
      permissions: ['QUERY_SUBMIT_SELECT'],
      auth_provider: 'LOCAL',
      totp_enabled: false,
      platform_admin: false,
      preferred_language: 'en',
      ...overrides,
    } as AuthUser,
    accessToken: 'token',
  });
}

const deployment = (overrides: Partial<DeploymentRequest>) =>
  ({
    id: 'd-1',
    pipeline_name: 'payments-api',
    environment_name: 'production',
    version: '2.4.1',
    status: 'APPROVED',
    ...overrides,
  }) as DeploymentRequest;

function wrap(node: ReactNode) {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  return (
    <QueryClientProvider client={client}>
      <MemoryRouter>{node}</MemoryRouter>
    </QueryClientProvider>
  );
}

describe('ShipsInDeploymentCallout', () => {
  beforeEach(() => {
    listMock.mockReset();
    setUser();
  });
  afterEach(() => {
    useAuthStore.setState({ user: null, accessToken: null });
  });

  it('lists every deployment that ships the query, filtered by its id', async () => {
    listMock.mockResolvedValue({
      content: [
        deployment({}),
        deployment({ id: 'd-2', environment_name: 'staging', version: '2.5.0', status: 'EXECUTED' }),
      ],
    });

    render(wrap(<ShipsInDeploymentCallout queryId="q-1" />));

    expect(await screen.findByText('Ships in 2 deployments')).toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'payments-api · production · 2.4.1' })).toHaveAttribute(
      'href',
      '/deployments/d-1',
    );
    expect(screen.getByRole('link', { name: 'payments-api · staging · 2.5.0' })).toHaveAttribute(
      'href',
      '/deployments/d-2',
    );
    expect(screen.getByText('Executed')).toBeInTheDocument();
    expect(listMock).toHaveBeenCalledWith({ query_request_id: 'q-1', size: 20 });
  });

  it('counts every linking deployment in the title, not just the loaded page', async () => {
    listMock.mockResolvedValue({ content: [deployment({})], total_elements: 23 });

    render(wrap(<ShipsInDeploymentCallout queryId="q-1" />));

    expect(await screen.findByText('Ships in 23 deployments')).toBeInTheDocument();
  });

  it('renders placeholders for a deployment whose pipeline or environment is gone', async () => {
    listMock.mockResolvedValue({
      content: [deployment({ pipeline_name: null, environment_name: null })],
    });

    render(wrap(<ShipsInDeploymentCallout queryId="q-1" />));

    expect(await screen.findByText('Ships in 1 deployment')).toBeInTheDocument();
    expect(screen.getByRole('link', { name: '— · — · 2.4.1' })).toBeInTheDocument();
  });

  it('renders nothing when no deployment ships the query', async () => {
    listMock.mockResolvedValue({ content: [] });

    const { container } = render(wrap(<ShipsInDeploymentCallout queryId="q-1" />));

    await waitFor(() => expect(listMock).toHaveBeenCalled());
    expect(container).toBeEmptyDOMElement();
  });

  it('renders nothing on a visibility error', async () => {
    listMock.mockRejectedValue(Object.assign(new Error('forbidden'), { response: { status: 403 } }));

    const { container } = render(wrap(<ShipsInDeploymentCallout queryId="q-1" />));

    await waitFor(() => expect(listMock).toHaveBeenCalled());
    expect(container).toBeEmptyDOMElement();
  });

  it('does not ask when the organization does not govern deployments', () => {
    setUser({ governs_deployments: false });

    const { container } = render(wrap(<ShipsInDeploymentCallout queryId="q-1" />));

    expect(listMock).not.toHaveBeenCalled();
    expect(container).toBeEmptyDOMElement();
  });

  it('does not ask without the permission the deployments page needs', () => {
    setUser({ permissions: [] });

    render(wrap(<ShipsInDeploymentCallout queryId="q-1" />));

    expect(listMock).not.toHaveBeenCalled();
  });
});
