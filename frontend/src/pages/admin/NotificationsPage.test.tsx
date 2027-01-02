import { describe, expect, it, vi, beforeEach } from 'vitest';
import { fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { App } from 'antd';
import type { ReactNode } from 'react';
import '@/i18n';
import type { NotificationChannel } from '@/types/api';

const { listChannelsMock, updateChannelMock, getSystemSmtpMock } = vi.hoisted(() => ({
  listChannelsMock: vi.fn(),
  updateChannelMock: vi.fn(),
  getSystemSmtpMock: vi.fn(),
}));

vi.mock('@/api/admin', async () => {
  const actual = await vi.importActual<typeof import('@/api/admin')>('@/api/admin');
  return {
    ...actual,
    listChannels: listChannelsMock,
    updateChannel: updateChannelMock,
    getSystemSmtp: getSystemSmtpMock,
  };
});

const { NotificationsPage } = await import('./NotificationsPage');

const LONG_TOKEN = '0123456789abcdef0123456789abcdef';

function jiraChannel(config: Record<string, unknown> = {}): NotificationChannel {
  return {
    id: 'ch-1',
    organization_id: 'org-1',
    channel_type: 'JIRA',
    name: 'Jira approvals',
    active: true,
    config: {
      base_url: 'https://example.atlassian.net',
      user_email: 'bot@example.com',
      api_token: '********',
      project_key: 'OPS',
      triggers: ['QUERY_ESCALATED'],
      bidirectional_sync: true,
      webhook_secret: '********',
      ...config,
    },
    created_at: '2027-01-02T10:00:00Z',
  };
}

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

async function openEdit(channel: NotificationChannel) {
  listChannelsMock.mockResolvedValue([channel]);
  render(wrap(<NotificationsPage />));
  fireEvent.click(await screen.findByRole('button', { name: /Edit/ }));
  const dialog = await screen.findByRole('dialog');
  await within(dialog).findByText('Webhook verification');
  return dialog;
}

function save(dialog: HTMLElement) {
  fireEvent.click(within(dialog).getByRole('button', { name: 'Save changes' }));
}

describe('NotificationsPage ticketing webhook verification (#1878)', () => {
  beforeEach(() => {
    listChannelsMock.mockReset();
    updateChannelMock.mockReset();
    updateChannelMock.mockResolvedValue(jiraChannel());
    getSystemSmtpMock.mockReset();
    getSystemSmtpMock.mockResolvedValue(null);
  });

  it('keeps HMAC for a channel saved before the option existed', async () => {
    const dialog = await openEdit(jiraChannel());

    expect(within(dialog).getByText('HMAC signature (X-AccessFlow-Signature)')).toBeInTheDocument();
    save(dialog);

    await waitFor(() => expect(updateChannelMock).toHaveBeenCalled());
    const payload = updateChannelMock.mock.calls[0]![1] as { config: Record<string, unknown> };
    expect(payload.config.webhook_auth).toBe('HMAC');
    expect(payload.config.webhook_secret).toBe('********');
  });

  it('refuses a short token and saves a long one', async () => {
    const dialog = await openEdit(jiraChannel({ webhook_auth: 'token' }));

    expect(
      within(dialog).getByText('Token in a header (X-AccessFlow-Webhook-Token)'),
    ).toBeInTheDocument();
    const secret = within(dialog).getByLabelText('Webhook secret');
    fireEvent.change(secret, { target: { value: 'short' } });
    save(dialog);

    expect(
      await within(dialog).findByText('The token must be at least 32 characters'),
    ).toBeInTheDocument();
    expect(updateChannelMock).not.toHaveBeenCalled();

    fireEvent.change(secret, { target: { value: LONG_TOKEN } });
    save(dialog);

    await waitFor(() => expect(updateChannelMock).toHaveBeenCalled());
    const payload = updateChannelMock.mock.calls[0]![1] as { config: Record<string, unknown> };
    expect(payload.config.webhook_auth).toBe('TOKEN');
    expect(payload.config.webhook_secret).toBe(LONG_TOKEN);
  });

  it('accepts the masked secret in token mode and leaves the check to the server', async () => {
    const dialog = await openEdit(jiraChannel({ webhook_auth: 'TOKEN' }));

    save(dialog);

    await waitFor(() => expect(updateChannelMock).toHaveBeenCalled());
    const payload = updateChannelMock.mock.calls[0]![1] as { config: Record<string, unknown> };
    expect(payload.config.webhook_auth).toBe('TOKEN');
  });
});
