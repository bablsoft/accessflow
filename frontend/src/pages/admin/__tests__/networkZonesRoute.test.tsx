import { describe, expect, it, vi, beforeEach } from 'vitest';
import { render, screen } from '@testing-library/react';
import { MemoryRouter, Outlet, useLocation } from 'react-router-dom';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { useAuthStore } from '@/store/authStore';
import { useSetupStore } from '@/store/setupStore';
import type { AuthUser } from '@/api/auth';
import { App } from '@/App';
import '@/i18n';

vi.mock('@/layouts/AppLayout', () => ({ AppLayout: () => <Outlet /> }));
vi.mock('@/pages/admin/NetworkZonesPage', () => ({
  default: () => <p>network zones page</p>,
  NetworkZonesPage: () => <p>network zones page</p>,
}));


function Location() {
  return <output data-testid="location">{useLocation().pathname}</output>;
}

function renderAt(path: string) {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  return render(
    <QueryClientProvider client={client}>
      <MemoryRouter initialEntries={[path]}>
        <App />
        <Location />
      </MemoryRouter>
    </QueryClientProvider>,
  );
}

const user = (permissions: string[]): AuthUser => ({
  id: 'u1',
  email: 'admin@example.com',
  display_name: 'Admin',
  role: 'CUSTOM',
  role_id: null,
  permissions,
  auth_provider: 'LOCAL',
  totp_enabled: false,
  platform_admin: false,
  preferred_language: null,
});

describe('network zones route', () => {
  beforeEach(() => {
    useSetupStore.setState({ setupRequired: false });
  });

  it('opens for a NETWORK_ZONE_MANAGE holder, the permission the backend checks', async () => {
    useAuthStore.setState({ user: user(['NETWORK_ZONE_MANAGE']) });
    renderAt('/admin/network-zones');

    expect(await screen.findByText('network zones page')).toBeInTheDocument();
    expect(screen.getByTestId('location')).toHaveTextContent('/admin/network-zones');
  });

  it('shows anyone else the no-access screen, including an SSO_CONFIGURE holder', async () => {
    useAuthStore.setState({ user: user(['SSO_CONFIGURE']) });
    renderAt('/admin/network-zones');

    expect(await screen.findByText("You don't have access to this page")).toBeInTheDocument();
    expect(screen.getByTestId('location')).toHaveTextContent('/admin/network-zones');
    expect(screen.queryByText('network zones page')).not.toBeInTheDocument();
  });
});
