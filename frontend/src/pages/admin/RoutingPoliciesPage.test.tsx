import { describe, expect, it, vi } from 'vitest';
import { render, screen } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { App } from 'antd';
import type { ReactNode } from 'react';
import '@/i18n';
import { useAuthStore } from '@/store/authStore';
import type { AuthUser } from '@/api/auth';

vi.mock('@/api/routingPolicies', async () => {
  const actual =
    await vi.importActual<typeof import('@/api/routingPolicies')>('@/api/routingPolicies');
  return { ...actual, listRoutingPolicies: vi.fn().mockResolvedValue([]) };
});

const { RoutingPoliciesPage } = await import('./RoutingPoliciesPage');

function wrap(node: ReactNode) {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  return (
    <QueryClientProvider client={client}>
      <MemoryRouter>
        <App>{node}</App>
      </MemoryRouter>
    </QueryClientProvider>
  );
}

describe('RoutingPoliciesPage', () => {
  it('points an empty page at the governance presets, only with all three permissions (#1436)', async () => {
    const holder = (permissions: string[]) =>
      useAuthStore.setState({ user: { permissions } as AuthUser, accessToken: 't' });

    holder(['REVIEW_PLAN_MANAGE', 'ROUTING_POLICY_MANAGE', 'SQL_REVIEW_MANAGE']);
    const { unmount } = render(wrap(<RoutingPoliciesPage />));
    expect((await screen.findByText('Use a governance preset')).closest('a')).toHaveAttribute(
      'href',
      '/admin/governance-presets',
    );
    unmount();

    holder(['REVIEW_PLAN_MANAGE', 'SQL_REVIEW_MANAGE']);
    render(wrap(<RoutingPoliciesPage />));
    await screen.findByText(/No routing policies yet/);
    expect(screen.queryByText('Use a governance preset')).toBeNull();
    useAuthStore.setState({ user: null, accessToken: null });
  });
});
