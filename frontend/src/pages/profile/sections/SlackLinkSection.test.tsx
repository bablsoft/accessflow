import { expect, it, vi } from 'vitest';
import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { App } from 'antd';
import '@/i18n';
import { notificationPreferenceKeys } from '@/api/notificationPreferences';
import { SlackLinkSection } from './SlackLinkSection';

const { statusMock, unlinkMock } = vi.hoisted(() => ({ statusMock: vi.fn(), unlinkMock: vi.fn() }));

vi.mock('@/api/slack', async () => ({
  ...(await vi.importActual<object>('@/api/slack')),
  getSlackLinkStatus: statusMock,
  unlinkSlack: unlinkMock,
}));

it('reloads the notification settings after unlinking, so they stop offering Slack messages', async () => {
  statusMock.mockResolvedValue({ linked: true, slack_user_id: 'U1' });
  unlinkMock.mockResolvedValue(undefined);
  const client = new QueryClient();
  client.setQueryData(notificationPreferenceKeys.current(), { slack_dm_available: true });
  render(
    <QueryClientProvider client={client}>
      <App>
        <SlackLinkSection />
      </App>
    </QueryClientProvider>,
  );
  fireEvent.click(await screen.findByText('Unlink'));
  await screen.findByText('Unlink your Slack account?');
  fireEvent.click(document.querySelector('.ant-popconfirm-buttons .ant-btn-primary')!);
  await waitFor(() =>
    expect(client.getQueryState(notificationPreferenceKeys.current())?.isInvalidated).toBe(true),
  );
});
