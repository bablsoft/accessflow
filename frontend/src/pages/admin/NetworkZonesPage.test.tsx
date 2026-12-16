import { describe, expect, it, vi, beforeEach } from 'vitest';
import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { App } from 'antd';
import { AxiosError, AxiosHeaders } from 'axios';
import type { ReactNode } from 'react';
import i18n from '@/i18n';
import type { NetworkZoneSettings, NetworkZoneStatus } from '@/types/api';

const { getSettings, updateSettings, getMe } = vi.hoisted(() => ({
  getSettings: vi.fn(),
  updateSettings: vi.fn(),
  getMe: vi.fn(),
}));

vi.mock('@/api/networkZones', async () => {
  const actual = await vi.importActual<typeof import('@/api/networkZones')>('@/api/networkZones');
  return {
    ...actual,
    getNetworkZoneSettings: getSettings,
    updateNetworkZoneSettings: updateSettings,
    getMyNetworkZone: getMe,
  };
});

const { NetworkZonesPage } = await import('./NetworkZonesPage');
const { isAddressOrCidr } = await import('./routingPolicyForm');

function renderPage() {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  const wrapper = ({ children }: { children: ReactNode }) => (
    <QueryClientProvider client={client}>
      <App>
        <MemoryRouter>{children}</MemoryRouter>
      </App>
    </QueryClientProvider>
  );
  return render(<NetworkZonesPage />, { wrapper });
}

const saved: NetworkZoneSettings = {
  enabled: true,
  restrict_admins: true,
  trusted_proxies: ['10.0.0.5'],
  zones: [
    { name: 'dev', cidrs: ['172.20.0.0/16'], environments: ['DEVELOPMENT'] },
    { name: 'prod', cidrs: ['172.30.0.0/16'], environments: ['PRODUCTION'] },
  ],
  unmatched_environments: [],
  updated_at: null,
};

const me: NetworkZoneStatus = {
  enabled: true,
  restricted: true,
  remote_address: '10.0.0.5',
  client_ip: '172.20.0.7',
  zone: 'dev',
  allowed_environments: ['DEVELOPMENT'],
};

describe('NetworkZonesPage', () => {
  beforeEach(async () => {
    getSettings.mockReset();
    updateSettings.mockReset();
    getMe.mockReset();
    await i18n.changeLanguage('en');
  });

  it('shows the current connection and the saved zones', async () => {
    getSettings.mockResolvedValue(saved);
    getMe.mockResolvedValue(me);
    renderPage();

    expect(await screen.findByText('172.20.0.7')).toBeInTheDocument();
    expect(screen.getByText('dev', { selector: '.ant-descriptions-item-content' })).toBeInTheDocument();
    expect(screen.getAllByTestId('network-zone-row')).toHaveLength(2);
    expect(screen.getByDisplayValue('prod')).toBeInTheDocument();
    expect(screen.getByText('Applies to you', { selector: '.ant-tag' })).toBeInTheDocument();
  });

  it('hints at the proxy when the client IP is the proxy itself', async () => {
    getSettings.mockResolvedValue(saved);
    getMe.mockResolvedValue({
      ...me,
      client_ip: '10.0.0.5',
      zone: null,
      allowed_environments: [],
      restricted: false,
    });
    renderPage();

    expect(await screen.findByText(/add the "Connected via" address/)).toBeInTheDocument();
    expect(screen.getByText('No zone matched')).toBeInTheDocument();
    expect(screen.getByText('None')).toBeInTheDocument();
    expect(screen.getByText('Not restricted')).toBeInTheDocument();
  });

  it('saves the form as entered', async () => {
    getSettings.mockResolvedValue(saved);
    getMe.mockResolvedValue(me);
    updateSettings.mockResolvedValue(saved);
    renderPage();

    fireEvent.click(await screen.findByRole('button', { name: /Save/ }));

    await waitFor(() => expect(updateSettings).toHaveBeenCalled());
    expect(updateSettings.mock.calls[0]?.[0]).toEqual({
      enabled: true,
      restrict_admins: true,
      trusted_proxies: ['10.0.0.5'],
      zones: saved.zones,
      unmatched_environments: [],
    });
    expect(await screen.findByText('Network zone settings saved')).toBeInTheDocument();
  });

  it('adds and removes zones, and requires a name', async () => {
    getSettings.mockResolvedValue({ ...saved, zones: [] });
    getMe.mockResolvedValue(me);
    renderPage();

    fireEvent.click(await screen.findByRole('button', { name: /Add zone/ }));
    expect(screen.getAllByTestId('network-zone-row')).toHaveLength(1);
    fireEvent.click(screen.getByRole('button', { name: /Save/ }));
    expect(await screen.findAllByText('Required')).not.toHaveLength(0);
    expect(updateSettings).not.toHaveBeenCalled();

    fireEvent.click(screen.getByRole('button', { name: 'Remove zone' }));
    expect(screen.queryAllByTestId('network-zone-row')).toHaveLength(0);
  });

  it('falls back to a generic message for an unrecognized 422', async () => {
    getSettings.mockResolvedValue(saved);
    getMe.mockResolvedValue(me);
    updateSettings.mockRejectedValue(
      new AxiosError('bad', '422', undefined, undefined, {
        status: 422,
        statusText: 'Unprocessable',
        headers: {},
        config: { headers: new AxiosHeaders() },
        data: { error: 'SOMETHING_ELSE' },
      }),
    );
    renderPage();

    fireEvent.click(await screen.findByRole('button', { name: /Save/ }));

    expect(await screen.findByText('Could not save network zone settings')).toBeInTheDocument();
  });

  it('localizes a rejected setting from its reason code', async () => {
    getSettings.mockResolvedValue(saved);
    getMe.mockResolvedValue(me);
    updateSettings.mockRejectedValue(
      new AxiosError('bad', '422', undefined, undefined, {
        status: 422,
        statusText: 'Unprocessable',
        headers: {},
        config: { headers: new AxiosHeaders() },
        data: { error: 'NETWORK_ZONE_SETTINGS_INVALID', reason: 'INVALID_CIDR', value: '1.2.3.4/99' },
      }),
    );
    renderPage();

    fireEvent.click(await screen.findByRole('button', { name: /Save/ }));

    expect(await screen.findByText('Not a valid IP address or CIDR block: 1.2.3.4/99')).toBeInTheDocument();
  });

  it('shows a load error', async () => {
    getSettings.mockRejectedValue(new Error('boom'));
    getMe.mockResolvedValue(me);
    renderPage();

    expect(await screen.findByText('Could not load network zone settings')).toBeInTheDocument();
  });

  it('renders in Korean', async () => {
    await i18n.changeLanguage('ko');
    getSettings.mockResolvedValue(saved);
    getMe.mockResolvedValue(me);
    renderPage();

    expect(await screen.findByText('지금 접속 정보')).toBeInTheDocument();
  });
});

describe('isAddressOrCidr', () => {
  it('accepts what the server parser accepts', () => {
    expect(isAddressOrCidr('172.20.0.0/16')).toBe(true);
    expect(isAddressOrCidr(' 10.0.0.5 ')).toBe(true);
    expect(isAddressOrCidr('fd00::/8')).toBe(true);
    expect(isAddressOrCidr('fd00::1')).toBe(true);
    expect(isAddressOrCidr('172.20.0.1/33')).toBe(false);
    expect(isAddressOrCidr('256.1.1.1')).toBe(false);
    expect(isAddressOrCidr('fd00::/129')).toBe(false);
    expect(isAddressOrCidr('host.example')).toBe(false);
    expect(isAddressOrCidr('1.2.3.4/x')).toBe(false);
    expect(isAddressOrCidr('1.2.3.4/8/8')).toBe(false);
    expect(isAddressOrCidr('')).toBe(false);
  });
});
