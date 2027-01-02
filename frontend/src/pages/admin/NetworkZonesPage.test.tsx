import { describe, expect, it, vi, beforeEach } from 'vitest';
import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { App } from 'antd';
import { AxiosError, AxiosHeaders } from 'axios';
import type { ReactNode } from 'react';
import i18n from '@/i18n';
import type { NetworkZoneSettings, NetworkZoneStatus } from '@/types/api';
import { useAuthStore } from '@/store/authStore';
import type { AuthUser } from '@/api/auth';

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

function renderPage() {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  const wrapper = ({ children }: { children: ReactNode }) => (
    <QueryClientProvider client={client}>
      <App>
        <MemoryRouter>{children}</MemoryRouter>
      </App>
    </QueryClientProvider>
  );
  return { client, ...render(<NetworkZonesPage />, { wrapper }) };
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
  version: 3,
};

function problem(status: number, data: Record<string, unknown>) {
  return new AxiosError('bad', String(status), undefined, undefined, {
    status,
    statusText: 'Error',
    headers: {},
    config: { headers: new AxiosHeaders() },
    data,
  });
}

const me: NetworkZoneStatus = {
  enabled: true,
  restricted: true,
  remote_address: '10.0.0.5',
  client_ip: '172.20.0.7',
  zone: 'dev',
  allowed_environments: ['DEVELOPMENT'],
  forwarded_for_ignored: false,
};

describe('NetworkZonesPage', () => {
  beforeEach(async () => {
    getSettings.mockReset();
    updateSettings.mockReset();
    getMe.mockReset();
    useAuthStore.setState({ user: null });
    await i18n.changeLanguage('en');
  });

  it('links the page header to the network zones docs section', async () => {
    getSettings.mockResolvedValue(saved);
    getMe.mockResolvedValue(me);
    const { container } = renderPage();

    await screen.findByText('172.20.0.7');
    expect(container.querySelector('a.af-page-docs-link')).toHaveAttribute(
      'href',
      'https://accessflow.io/docs/configuration/users-roles/#cfg-network-zones',
    );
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

  it('hints at the proxy when a forwarded address was ignored', async () => {
    getSettings.mockResolvedValue(saved);
    getMe.mockResolvedValue({
      ...me,
      forwarded_for_ignored: true,
      client_ip: '10.0.0.5',
      zone: null,
      allowed_environments: [],
      restricted: false,
    });
    renderPage();

    expect(await screen.findByText(/add it to trusted proxies/)).toBeInTheDocument();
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
      version: 3,
    });
    expect(await screen.findByText('Network zone settings saved')).toBeInTheDocument();
  });

  it('does not hint at the proxy for a direct connection', async () => {
    getSettings.mockResolvedValue(saved);
    getMe.mockResolvedValue({ ...me, client_ip: '10.0.0.5' });
    renderPage();

    expect(await screen.findByText('Client IP')).toBeInTheDocument();
    expect(screen.queryByText(/add it to trusted proxies/)).not.toBeInTheDocument();
  });

  it('asks for confirmation before turning enforcement on', async () => {
    getSettings.mockResolvedValue({ ...saved, enabled: false });
    getMe.mockResolvedValue(me);
    updateSettings.mockResolvedValue(saved);
    renderPage();

    fireEvent.click(await screen.findByRole('switch', { name: 'Enforce network zones' }));
    fireEvent.click(screen.getByRole('button', { name: /Save/ }));

    expect(await screen.findAllByText('Turn on network zones?')).not.toHaveLength(0);
    expect(updateSettings).not.toHaveBeenCalled();
    fireEvent.click(screen.getByRole('button', { name: 'Turn on and save' }));
    await waitFor(() => expect(updateSettings).toHaveBeenCalled());
    expect(updateSettings.mock.calls[0]?.[0]).toMatchObject({ enabled: true });
  });

  it('saves without confirmation when enforcement stays off', async () => {
    getSettings.mockResolvedValue({ ...saved, enabled: false });
    getMe.mockResolvedValue(me);
    updateSettings.mockResolvedValue({ ...saved, enabled: false });
    renderPage();

    fireEvent.click(await screen.findByRole('button', { name: /Save/ }));

    await waitFor(() => expect(updateSettings).toHaveBeenCalled());
    expect(screen.queryByText('Turn on network zones?')).not.toBeInTheDocument();
  });

  it('describes the toggles by their current state', async () => {
    getSettings.mockResolvedValue({ ...saved, restrict_admins: false });
    getMe.mockResolvedValue(me);
    renderPage();

    expect(await screen.findByText(/^On: each request only reaches/)).toBeInTheDocument();
    expect(screen.getByText(/^Off: administrators see every datasource/)).toBeInTheDocument();

    fireEvent.click(screen.getByRole('switch', { name: 'Enforce network zones' }));
    fireEvent.click(screen.getByRole('switch', { name: 'Restrict administrators too' }));
    expect(await screen.findByText(/^Off: everyone sees every datasource/)).toBeInTheDocument();
    expect(screen.getByText(/^On: administrators are limited/)).toBeInTheDocument();
  });

  it('accepts a zone with no environments', async () => {
    getSettings.mockResolvedValue({
      ...saved,
      zones: [{ name: 'quarantine', cidrs: ['172.40.0.0/16'], environments: [] }],
    });
    getMe.mockResolvedValue(me);
    updateSettings.mockResolvedValue(saved);
    renderPage();

    expect(await screen.findByText(/clients in this zone see no datasource/)).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: /Save/ }));

    await waitFor(() => expect(updateSettings).toHaveBeenCalled());
    expect(updateSettings.mock.calls[0]?.[0].zones).toEqual([
      { name: 'quarantine', cidrs: ['172.40.0.0/16'], environments: [] },
    ]);
  });

  it('rejects an invalid CIDR before saving', async () => {
    getSettings.mockResolvedValue({
      ...saved,
      zones: [{ name: 'dev', cidrs: ['172.20.0.1/16'], environments: ['DEVELOPMENT'] }],
    });
    getMe.mockResolvedValue(me);
    renderPage();

    fireEvent.click(await screen.findByRole('button', { name: /Save/ }));

    expect(await screen.findByText('Not a valid IP address or CIDR block')).toBeInTheDocument();
    expect(updateSettings).not.toHaveBeenCalled();
  });

  it('rejects trusted proxies that together cover every address before saving', async () => {
    getSettings.mockResolvedValue({ ...saved, enabled: false, trusted_proxies: ['0.0.0.0/1', '128.0.0.0/1'] });
    getMe.mockResolvedValue(me);
    renderPage();

    fireEvent.click(await screen.findByRole('button', { name: /Save/ }));

    expect(
      await screen.findByText('Trusted proxies cannot together cover every IPv4 or every IPv6 address'),
    ).toBeInTheDocument();
    expect(updateSettings).not.toHaveBeenCalled();
  });

  it('warns about very broad trusted proxies the server reported', async () => {
    getSettings.mockResolvedValue({ ...saved, enabled: false, trusted_proxies: [] });
    getMe.mockResolvedValue(me);
    updateSettings.mockResolvedValue({
      ...saved,
      enabled: false,
      trusted_proxies: ['10.0.0.0/7'],
      version: 4,
      warnings: [{ code: 'TRUSTED_PROXY_BROAD', value: '10.0.0.0/7' }],
    });
    renderPage();

    await screen.findByText('172.20.0.7');
    expect(screen.queryByTestId('network-zone-proxy-warnings')).not.toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: /Save/ }));

    const alert = await screen.findByTestId('network-zone-proxy-warnings');
    expect(alert).toHaveTextContent('Very broad trusted proxies');
    expect(alert).toHaveTextContent('10.0.0.0/7 is a very wide range');
    expect(updateSettings.mock.calls[0]?.[0]).not.toHaveProperty('warnings');
  });

  it('reloads the settings after a concurrent update', async () => {
    getSettings.mockResolvedValueOnce(saved).mockResolvedValue({ ...saved, version: 4, trusted_proxies: [] });
    getMe.mockResolvedValue(me);
    updateSettings.mockRejectedValue(
      problem(409, {
        error: 'NETWORK_ZONE_SETTINGS_CONCURRENT_UPDATE',
        detail: 'Someone else changed these settings. Reload and try again.',
      }),
    );
    renderPage();

    fireEvent.click(await screen.findByRole('button', { name: /Save/ }));

    expect(
      await screen.findByText('Someone else changed these settings. Reload and try again.'),
    ).toBeInTheDocument();
    await waitFor(() => expect(getSettings).toHaveBeenCalledTimes(2));
    expect(await screen.findByText(/The form now shows their version/)).toBeInTheDocument();
    expect(screen.queryByText('10.0.0.5', { selector: '.ant-select-selection-item-content' })).toBeNull();
  });

  it('claims no other version when the reload after a conflict fails, until Retry brings it', async () => {
    getSettings
      .mockResolvedValueOnce(saved)
      .mockRejectedValueOnce(problem(503, { detail: 'Not reachable.' }))
      .mockResolvedValue({ ...saved, version: 4, trusted_proxies: ['10.0.0.9'] });
    getMe.mockResolvedValue(me);
    updateSettings.mockRejectedValue(
      problem(409, { error: 'NETWORK_ZONE_SETTINGS_CONCURRENT_UPDATE', detail: 'Changed elsewhere.' }),
    );
    renderPage();

    fireEvent.change(await screen.findByDisplayValue('prod'), { target: { value: 'production' } });
    fireEvent.click(screen.getByRole('button', { name: /Save/ }));

    expect(await screen.findByText('Not reachable.')).toBeInTheDocument();
    expect(screen.queryByText(/The form now shows their version/)).not.toBeInTheDocument();
    expect(screen.getByDisplayValue('production')).toBeInTheDocument();
    expect(screen.getByText('Unsaved changes')).toBeInTheDocument();

    fireEvent.click(screen.getByRole('button', { name: 'Retry' }));
    expect(await screen.findByText(/Another administrator saved these settings/)).toBeInTheDocument();
    expect(screen.queryByText('Not reachable.')).not.toBeInTheDocument();
    expect(screen.getByDisplayValue('production')).toBeInTheDocument();

    fireEvent.click(screen.getByRole('button', { name: 'Reload' }));
    expect(await screen.findByText('10.0.0.9')).toBeInTheDocument();
    expect(screen.getByDisplayValue('prod')).toBeInTheDocument();
  });

  it('keeps what was typed when the reload after a conflict brings the version the form already has', async () => {
    getSettings.mockResolvedValue(saved);
    getMe.mockResolvedValue(me);
    updateSettings.mockRejectedValue(
      problem(409, { error: 'NETWORK_ZONE_SETTINGS_CONCURRENT_UPDATE', detail: 'Changed elsewhere.' }),
    );
    const { client } = renderPage();

    fireEvent.change(await screen.findByDisplayValue('prod'), { target: { value: 'production' } });
    fireEvent.click(screen.getByRole('button', { name: /Save/ }));

    expect(await screen.findByText('Changed elsewhere.')).toBeInTheDocument();
    await waitFor(() => expect(getSettings).toHaveBeenCalledTimes(2));
    await waitFor(() => expect(client.isFetching()).toBe(0));
    expect(screen.getByDisplayValue('production')).toBeInTheDocument();
    expect(screen.getByText('Unsaved changes')).toBeInTheDocument();
    expect(screen.queryByText(/The form now shows their version/)).not.toBeInTheDocument();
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

  it('falls back to a generic message for a 422 without a detail', async () => {
    getSettings.mockResolvedValue(saved);
    getMe.mockResolvedValue(me);
    updateSettings.mockRejectedValue(problem(422, { error: 'SOMETHING_ELSE' }));
    renderPage();

    fireEvent.click(await screen.findByRole('button', { name: /Save/ }));

    expect(await screen.findByText('Could not save network zone settings')).toBeInTheDocument();
  });

  it('shows the server detail for a rejected setting', async () => {
    getSettings.mockResolvedValue(saved);
    getMe.mockResolvedValue(me);
    updateSettings.mockRejectedValue(
      problem(422, {
        error: 'NETWORK_ZONE_SETTINGS_INVALID',
        reason: 'INVALID_CIDR',
        value: '1.2.3.4/99',
        detail: 'Not a valid IP address or CIDR block: 1.2.3.4/99',
      }),
    );
    renderPage();

    fireEvent.click(await screen.findByRole('button', { name: /Save/ }));

    expect(await screen.findByText('Not a valid IP address or CIDR block: 1.2.3.4/99')).toBeInTheDocument();
  });

  it('shows a load error, and loads the settings again on Retry', async () => {
    getSettings.mockRejectedValueOnce(new Error('boom')).mockResolvedValue(saved);
    getMe.mockResolvedValue(me);
    renderPage();

    expect(await screen.findByText('Could not load network zone settings')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: 'Retry' }));
    expect(await screen.findByDisplayValue('prod')).toBeInTheDocument();
    expect(screen.queryByText('Could not load network zone settings')).not.toBeInTheDocument();
  });

  it('tells the caller what their own address will reach when zones are turned on', async () => {
    getSettings.mockResolvedValue({ ...saved, enabled: false });
    getMe.mockResolvedValue(me);
    renderPage();

    fireEvent.click(await screen.findByRole('switch', { name: 'Enforce network zones' }));
    fireEvent.click(screen.getByRole('button', { name: /Save/ }));

    expect(await screen.findByTestId('network-zone-own-access')).toHaveTextContent(
      /Your address 172\.20\.0\.7 falls in zone "dev" and will reach: /,
    );
  });

  it('says when the caller falls in no zone or their address is unknown', async () => {
    getSettings.mockResolvedValue({ ...saved, enabled: false, unmatched_environments: [] });
    getMe.mockResolvedValue({ ...me, client_ip: '198.51.100.7' });
    const { unmount } = renderPage();

    fireEvent.click(await screen.findByRole('switch', { name: 'Enforce network zones' }));
    fireEvent.click(screen.getByRole('button', { name: /Save/ }));
    expect(await screen.findByTestId('network-zone-own-access')).toHaveTextContent(
      'Your address 198.51.100.7 falls in no zone and will reach: None.',
    );
    unmount();

    getMe.mockResolvedValue({ ...me, client_ip: null });
    renderPage();
    fireEvent.click(await screen.findByRole('switch', { name: 'Enforce network zones' }));
    fireEvent.click(screen.getByRole('button', { name: /Save/ }));
    expect(
      (await screen.findAllByTestId('network-zone-own-access')).some((el) =>
        /could not be read/.test(el.textContent ?? ''),
      ),
    ).toBe(true);
  });

  it('tells an exempt administrator that turning zones on does not limit them', async () => {
    useAuthStore.setState({ user: { role: 'ADMIN', platform_admin: false } as AuthUser });
    getSettings.mockResolvedValue({ ...saved, enabled: false, restrict_admins: false });
    getMe.mockResolvedValue(me);
    renderPage();

    fireEvent.click(await screen.findByRole('switch', { name: 'Enforce network zones' }));
    fireEvent.click(screen.getByRole('button', { name: /Save/ }));

    expect(await screen.findByTestId('network-zone-own-access')).toHaveTextContent(
      'Administrators are not restricted, so this does not limit you.',
    );
  });

  it('confirms removing the zone of the caller own address while zones are on', async () => {
    getSettings.mockResolvedValue(saved);
    getMe.mockResolvedValue(me);
    updateSettings.mockResolvedValue(saved);
    renderPage();

    fireEvent.click((await screen.findAllByRole('button', { name: 'Remove zone' }))[0]!);
    fireEvent.click(screen.getByRole('button', { name: /Save/ }));

    expect(await screen.findAllByText('Save changes that limit your own access?')).not.toHaveLength(0);
    expect(updateSettings).not.toHaveBeenCalled();
    fireEvent.click(screen.getByRole('button', { name: 'Save anyway' }));
    await waitFor(() => expect(updateSettings).toHaveBeenCalled());
  });

  it('confirms a trusted-proxy change while zones are on, without guessing the new address', async () => {
    getSettings.mockResolvedValue(saved);
    getMe.mockResolvedValue(me);
    updateSettings.mockResolvedValue(saved);
    const { container } = renderPage();

    await screen.findAllByRole('button', { name: 'Remove zone' });
    const removeProxy = container.querySelector('.ant-select-selection-item-remove');
    expect(removeProxy).not.toBeNull();
    fireEvent.click(removeProxy!);
    fireEvent.click(screen.getByRole('button', { name: /Save/ }));

    expect(await screen.findByTestId('network-zone-own-access')).toHaveTextContent(/could not be read/);
    expect(updateSettings).not.toHaveBeenCalled();
  });

  it('confirms any save while zones are on when the caller address is unknown', async () => {
    getSettings.mockResolvedValue(saved);
    getMe.mockResolvedValue({ ...me, client_ip: null });
    updateSettings.mockResolvedValue(saved);
    renderPage();

    await screen.findAllByRole('button', { name: 'Remove zone' });
    fireEvent.click(screen.getByRole('button', { name: /Save/ }));

    expect(await screen.findByTestId('network-zone-own-access')).toHaveTextContent(/could not be read/);
    expect(updateSettings).not.toHaveBeenCalled();
  });

  it('confirms binding administrators while zones are on', async () => {
    useAuthStore.setState({ user: { role: 'ADMIN', platform_admin: false } as AuthUser });
    getSettings.mockResolvedValue({ ...saved, restrict_admins: false });
    getMe.mockResolvedValue(me);
    renderPage();

    fireEvent.click(await screen.findByRole('switch', { name: 'Restrict administrators too' }));
    fireEvent.click(screen.getByRole('button', { name: /Save/ }));

    expect(await screen.findAllByText('Save changes that limit your own access?')).not.toHaveLength(0);
  });

  it('closes the confirmation after a failed save so a retry never resends a stale version', async () => {
    getSettings
      .mockResolvedValueOnce({ ...saved, enabled: false })
      .mockResolvedValue({ ...saved, enabled: false, version: 4, trusted_proxies: ['10.0.0.9'] });
    getMe.mockResolvedValue(me);
    updateSettings
      .mockRejectedValueOnce(
        problem(409, { error: 'NETWORK_ZONE_SETTINGS_CONCURRENT_UPDATE', detail: 'Changed elsewhere.' }),
      )
      .mockResolvedValue(saved);
    renderPage();

    fireEvent.click(await screen.findByRole('switch', { name: 'Enforce network zones' }));
    fireEvent.click(screen.getByRole('button', { name: /Save/ }));
    fireEvent.click(await screen.findByRole('button', { name: 'Turn on and save' }));

    expect(await screen.findByText(/The form now shows their version/)).toBeInTheDocument();
    await waitFor(() =>
      expect(screen.queryByRole('button', { name: 'Turn on and save' })).not.toBeInTheDocument(),
    );
    expect(await screen.findByText('10.0.0.9')).toBeInTheDocument();
    expect(screen.getByRole('switch', { name: 'Enforce network zones' })).not.toBeChecked();

    fireEvent.click(screen.getByRole('switch', { name: 'Enforce network zones' }));
    fireEvent.click(screen.getByRole('button', { name: /Save/ }));
    fireEvent.click(await screen.findByRole('button', { name: 'Turn on and save' }));
    await waitFor(() => expect(updateSettings).toHaveBeenCalledTimes(2));
    expect(updateSettings.mock.calls[0]?.[0]).toMatchObject({ version: 3 });
    expect(updateSettings.mock.calls[1]?.[0]).toMatchObject({ version: 4, trusted_proxies: ['10.0.0.9'] });
  });

  it('keeps unsaved edits when another admin saves, and reloads only on request', async () => {
    getSettings
      .mockResolvedValueOnce(saved)
      .mockResolvedValue({
        ...saved,
        version: 4,
        zones: [{ name: 'ops', cidrs: ['172.40.0.0/16'], environments: ['STAGING'] }],
      });
    getMe.mockResolvedValue(me);
    const { client } = renderPage();

    fireEvent.change(await screen.findByDisplayValue('prod'), { target: { value: 'production' } });
    await client.invalidateQueries({ queryKey: ['networkZones'] });

    expect(await screen.findByText(/Another administrator saved these settings/)).toBeInTheDocument();
    expect(screen.getByDisplayValue('production')).toBeInTheDocument();
    expect(screen.queryByDisplayValue('ops')).not.toBeInTheDocument();

    fireEvent.click(screen.getByRole('button', { name: 'Reload' }));

    expect(await screen.findByDisplayValue('ops')).toBeInTheDocument();
    expect(screen.queryByDisplayValue('production')).not.toBeInTheDocument();
    expect(screen.queryByText(/Another administrator saved these settings/)).not.toBeInTheDocument();
  });

  it('saves edits made before another admin saved with the version they were built on', async () => {
    getSettings
      .mockResolvedValueOnce({ ...saved, enabled: false })
      .mockResolvedValue({ ...saved, enabled: false, version: 4, trusted_proxies: ['10.0.0.9'] });
    getMe.mockResolvedValue(me);
    updateSettings.mockRejectedValueOnce(
      problem(409, { error: 'NETWORK_ZONE_SETTINGS_CONCURRENT_UPDATE', detail: 'Changed elsewhere.' }),
    );
    const { client } = renderPage();

    fireEvent.change(await screen.findByDisplayValue('prod'), { target: { value: 'production' } });
    await client.invalidateQueries({ queryKey: ['networkZones'] });
    expect(await screen.findByText(/Another administrator saved these settings/)).toBeInTheDocument();

    fireEvent.click(screen.getByRole('button', { name: /Save/ }));

    await waitFor(() => expect(updateSettings).toHaveBeenCalledTimes(1));
    expect(updateSettings.mock.calls[0]?.[0]).toMatchObject({ version: 3 });
    expect(await screen.findByText('10.0.0.9')).toBeInTheDocument();
    await waitFor(() =>
      expect(screen.queryByText(/Another administrator saved these settings/)).not.toBeInTheDocument(),
    );
  });

  it('applies a background refetch straight away while the form is clean', async () => {
    getSettings
      .mockResolvedValueOnce(saved)
      .mockResolvedValue({ ...saved, version: 4, trusted_proxies: ['10.0.0.9'] });
    getMe.mockResolvedValue(me);
    const { client } = renderPage();

    expect(await screen.findByDisplayValue('prod')).toBeInTheDocument();
    await client.invalidateQueries({ queryKey: ['networkZones'] });

    expect(await screen.findByText('10.0.0.9')).toBeInTheDocument();
    expect(screen.queryByText(/Another administrator saved these settings/)).not.toBeInTheDocument();
  });

  it('renders in Korean', async () => {
    await i18n.changeLanguage('ko');
    getSettings.mockResolvedValue(saved);
    getMe.mockResolvedValue(me);
    renderPage();

    expect(await screen.findByText('지금 접속 정보')).toBeInTheDocument();
  });
});
