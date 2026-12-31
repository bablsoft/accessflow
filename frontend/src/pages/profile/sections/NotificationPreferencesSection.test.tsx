import { beforeEach, describe, expect, it, vi } from 'vitest';
import { act, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { App, ConfigProvider } from 'antd';
import { AxiosError, AxiosHeaders } from 'axios';
import '@/i18n';
import { notificationPreferenceKeys } from '@/api/notificationPreferences';
import type {
  NotificationCategory,
  NotificationCategoryPreference,
  NotificationPreferences,
} from '@/types/api';
import { NotificationPreferencesSection } from './NotificationPreferencesSection';

const { getMock, updateMock, fetchDigestMock, setDigestMock, pushSupportedMock } = vi.hoisted(
  () => ({
    getMock: vi.fn(),
    updateMock: vi.fn(),
    fetchDigestMock: vi.fn(),
    setDigestMock: vi.fn(),
    pushSupportedMock: vi.fn(),
  }),
);

vi.mock('@/api/notificationPreferences', async () => ({
  ...(await vi.importActual<object>('@/api/notificationPreferences')),
  getNotificationPreferences: getMock,
  updateNotificationPreferences: updateMock,
}));
vi.mock('@/api/dashboard', async () => ({
  ...(await vi.importActual<object>('@/api/dashboard')),
  fetchDigestSubscription: fetchDigestMock,
  setDigestSubscription: setDigestMock,
}));
vi.mock('@/utils/push', async () => ({
  ...(await vi.importActual<object>('@/utils/push')),
  isPushSupported: pushSupportedMock,
}));
vi.mock('@/components/review/PushApprovalsToggle', () => ({
  PushApprovalsToggle: () => <span>push toggle</span>,
}));

const row = (
  category: NotificationCategory,
  overrides: Partial<NotificationCategoryPreference> = {},
): NotificationCategoryPreference => ({
  category,
  in_app: true,
  email_mode: 'IMMEDIATE',
  push: true,
  slack_dm: false,
  locked: false,
  digestible: true,
  push_supported: false,
  ...overrides,
});

const prefs = (overrides: Partial<NotificationPreferences> = {}): NotificationPreferences => ({
  digest_hour: 8,
  version: 0,
  slack_dm_available: false,
  categories: [
    row('REVIEW_REQUESTS', { digestible: false, push_supported: true }),
    row('REVIEW_REMINDERS'),
    row('MY_REQUESTS'),
    row('ACCESS_AND_LIMITS'),
    row('OPERATIONAL_ALERTS'),
    row('SECURITY_ALERTS', { locked: true, digestible: false }),
  ],
  ...overrides,
});

const withRow = (
  category: NotificationCategory,
  overrides: Partial<NotificationCategoryPreference>,
): NotificationCategoryPreference[] =>
  prefs().categories.map((c) => (c.category === category ? { ...c, ...overrides } : c));

const httpError = (status: number, detail: string) =>
  new AxiosError('failed', undefined, undefined, undefined, {
    status,
    statusText: '',
    headers: {},
    config: { headers: new AxiosHeaders() },
    data: { title: 'Generic title', detail },
  });

let client: QueryClient;

async function renderLoaded(preferences: NotificationPreferences = prefs()) {
  getMock.mockResolvedValue(preferences);
  renderSection();
  await screen.findByText('My requests');
}

function renderSection() {
  client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  return render(
    <QueryClientProvider client={client}>
      <ConfigProvider theme={{ token: { motion: false } }}>
        <App>
          <NotificationPreferencesSection />
        </App>
      </ConfigProvider>
    </QueryClientProvider>,
  );
}

const control = (name: string) => screen.getByLabelText(name);
const save = () => screen.getByText('Save').closest('button')!;

function openSelect(name: string): Element[] {
  fireEvent.mouseDown(control(name));
  return [...document.querySelectorAll('.ant-select-item-option')];
}

function setTime(label: string, value: string) {
  const input = control(label);
  fireEvent.mouseDown(input);
  fireEvent.change(input, { target: { value } });
  fireEvent.keyDown(input, { key: 'Enter', code: 'Enter', keyCode: 13 });
  fireEvent.blur(input);
}

describe('NotificationPreferencesSection', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    fetchDigestMock.mockResolvedValue({ enabled: false, last_sent_at: null });
    pushSupportedMock.mockReturnValue(true);
  });

  it('shows six categories with their defaults, and nothing to save', async () => {
    await renderLoaded();
    for (const label of [
      'Review requests',
      'Review reminders',
      'My requests',
      'Access and limits',
      'Operational alerts',
      'Security alerts',
    ]) {
      expect(control(`${label}: In-app`)).toBeChecked();
    }
    expect(save()).toBeDisabled();
    expect(screen.getByText(/managed by an administrator and are not affected/)).toBeInTheDocument();
  });

  it('locks security alerts and says why', async () => {
    await renderLoaded();
    expect(control('Security alerts: In-app')).toBeDisabled();
    expect(control('Security alerts: Email')).toBeDisabled();
    expect(control('My requests: In-app')).toBeEnabled();
    expect(screen.getByText(/always reach you in-app and by email/)).toBeInTheDocument();
  });

  it('offers push only for the category that sends one', async () => {
    await renderLoaded();
    expect(control('Review requests: Push')).toBeChecked();
    expect(screen.queryByLabelText('My requests: Push')).not.toBeInTheDocument();
    expect(screen.getAllByText('No push for this category')).toHaveLength(5);
  });

  it('hides the Slack column until Slack messages can be delivered', async () => {
    await renderLoaded();
    expect(screen.queryByText('Slack message')).not.toBeInTheDocument();
    expect(screen.getByText(/must be linked in the card above/)).toBeInTheDocument();
  });

  it('lets a locked category add Slack messages', async () => {
    await renderLoaded(prefs({ slack_dm_available: true }));
    expect(control('Security alerts: Slack message')).toBeEnabled();
    updateMock.mockResolvedValue(prefs({ version: 1, slack_dm_available: true }));
    fireEvent.click(control('Security alerts: Slack message'));
    fireEvent.click(save());
    await waitFor(() => expect(updateMock).toHaveBeenCalledTimes(1));
    expect(updateMock.mock.calls[0]![0].categories[5]).toEqual({
      category: 'SECURITY_ALERTS',
      in_app: true,
      email_mode: 'IMMEDIATE',
      push: true,
      slack_dm: true,
    });
  });

  it('saves everything in one PUT with the version, hidden choices included', async () => {
    const stored = prefs({
      version: 3,
      timezone: 'Europe/Berlin',
      categories: withRow('MY_REQUESTS', { slack_dm: true, push: false }),
    });
    await renderLoaded(stored);
    updateMock.mockResolvedValue({ ...stored, version: 4 });
    fireEvent.click(control('My requests: In-app'));
    expect(screen.getByText('Unsaved changes')).toBeInTheDocument();
    fireEvent.click(save());

    expect(await screen.findByText('Notification settings saved')).toBeInTheDocument();
    expect(updateMock).toHaveBeenCalledTimes(1);
    const input = updateMock.mock.calls[0]![0];
    expect(input).toMatchObject({
      version: 3,
      timezone: 'Europe/Berlin',
      quiet_hours: null,
      digest_hour: 8,
    });
    expect(input.categories).toHaveLength(6);
    expect(input.categories[2]).toEqual({
      category: 'MY_REQUESTS',
      in_app: false,
      email_mode: 'IMMEDIATE',
      push: false,
      slack_dm: true,
    });
    await waitFor(() => expect(save()).toBeDisabled());
  });

  it('never lets the bell and email both be off', async () => {
    await renderLoaded(prefs({ categories: withRow('MY_REQUESTS', { email_mode: 'OFF' }) }));
    expect(control('My requests: In-app')).toBeDisabled();

    fireEvent.click(control('Operational alerts: In-app'));
    openSelect('Operational alerts: Email');
    await waitFor(() =>
      expect(document.querySelector('.ant-select-item-option-disabled')).toHaveTextContent('Off'),
    );
  });

  it('offers no daily digest where the server refuses it', async () => {
    await renderLoaded();
    expect(openSelect('Review requests: Email').map((o) => o.textContent)).toEqual([
      'Immediately',
      'Off',
    ]);
  });

  it('enables the digest time only while a category uses the digest', async () => {
    await renderLoaded();
    expect(control('Daily digest time')).toBeDisabled();
    const digest = openSelect('My requests: Email').find((o) => o.textContent === 'Daily digest')!;
    fireEvent.click(digest);
    await waitFor(() => expect(control('Daily digest time')).toBeEnabled());
  });

  it('asks for both quiet-hour times, and for two different ones', async () => {
    await renderLoaded();
    expect(screen.queryByLabelText('From')).not.toBeInTheDocument();
    fireEvent.click(control('Quiet hours'));
    await screen.findByLabelText('From');
    fireEvent.click(save());
    await waitFor(() => expect(document.querySelectorAll('.ant-form-item-explain-error')).toHaveLength(2));
    expect(updateMock).not.toHaveBeenCalled();

    setTime('From', '22:00');
    setTime('To', '22:00');
    expect(
      await screen.findByText('Quiet hours cannot start and end at the same time'),
    ).toBeInTheDocument();

    updateMock.mockResolvedValue(prefs({ version: 1 }));
    setTime('To', '07:00');
    fireEvent.click(save());
    await waitFor(() => expect(updateMock).toHaveBeenCalledTimes(1));
    expect(updateMock.mock.calls[0]![0].quiet_hours).toEqual({ start: '22:00', end: '07:00' });
  });

  it('confirms a time with Enter without submitting the form', async () => {
    await renderLoaded(prefs({ quiet_hours: { start: '22:00', end: '07:00' } }));
    // fireEvent returns false when the default action, here the implicit submit, was prevented.
    expect(fireEvent.keyDown(control('From'), { key: 'Enter' })).toBe(false);
    expect(fireEvent.keyDown(control('To'), { key: 'Enter' })).toBe(false);
  });

  it('shows the server’s detail and keeps the edits when a save fails', async () => {
    await renderLoaded();
    updateMock.mockRejectedValue(httpError(422, 'The time zone is not known'));
    fireEvent.click(control('My requests: In-app'));
    fireEvent.click(save());
    expect(await screen.findByText('The time zone is not known')).toBeInTheDocument();
    expect(control('My requests: In-app')).not.toBeChecked();
    expect(save()).toBeEnabled();
  });

  it('shows the newer settings after a 409 and saves from their version', async () => {
    await renderLoaded();
    updateMock.mockRejectedValueOnce(httpError(409, 'Changed in the meantime'));
    getMock.mockResolvedValue(
      prefs({ version: 7, categories: withRow('ACCESS_AND_LIMITS', { in_app: false }) }),
    );
    fireEvent.click(control('My requests: In-app'));
    fireEvent.click(save());
    expect(await screen.findByText(/Make your changes again/)).toBeInTheDocument();
    expect(control('My requests: In-app')).toBeChecked();
    expect(control('Access and limits: In-app')).not.toBeChecked();
    expect(save()).toBeDisabled();

    updateMock.mockResolvedValue(prefs({ version: 8 }));
    fireEvent.click(control('My requests: In-app'));
    fireEvent.click(save());
    await waitFor(() => expect(updateMock).toHaveBeenCalledTimes(2));
    expect(updateMock.mock.calls[1]![0].version).toBe(7);
  });

  it('keeps the edits when the reload after a 409 fails', async () => {
    await renderLoaded();
    updateMock.mockRejectedValue(httpError(409, 'Changed in the meantime'));
    getMock.mockRejectedValue(httpError(500, 'Down'));
    fireEvent.click(control('My requests: In-app'));
    fireEvent.click(save());
    expect(await screen.findByText('Changed in the meantime')).toBeInTheDocument();
    expect(control('My requests: In-app')).not.toBeChecked();
    expect(save()).toBeEnabled();
  });

  it('never replaces unsaved edits with a newer copy, and saves from the old version', async () => {
    await renderLoaded();
    fireEvent.click(control('My requests: In-app'));
    act(() => {
      client.setQueryData(notificationPreferenceKeys.current(), prefs({ version: 5 }));
    });
    expect(control('My requests: In-app')).not.toBeChecked();
    updateMock.mockResolvedValue(prefs({ version: 6 }));
    fireEvent.click(save());
    await waitFor(() => expect(updateMock).toHaveBeenCalledTimes(1));
    expect(updateMock.mock.calls[0]![0].version).toBe(0);
  });

  it('takes a newer copy while there is nothing to lose', async () => {
    await renderLoaded();
    act(() => {
      client.setQueryData(
        notificationPreferenceKeys.current(),
        prefs({ version: 5, categories: withRow('MY_REQUESTS', { in_app: false }) }),
      );
    });
    await waitFor(() => expect(control('My requests: In-app')).not.toBeChecked());
    expect(save()).toBeDisabled();
  });

  it('ignores a read that started before the save and arrives after it', async () => {
    await renderLoaded();
    let answerRead: (value: NotificationPreferences) => void = () => undefined;
    getMock.mockReturnValue(new Promise((resolve) => (answerRead = resolve)));
    fireEvent.click(control('My requests: In-app'));
    // As unlinking Slack does.
    act(() => void client.invalidateQueries({ queryKey: notificationPreferenceKeys.all }));
    await waitFor(() => expect(getMock).toHaveBeenCalledTimes(2));

    updateMock.mockResolvedValue(
      prefs({ version: 1, categories: withRow('MY_REQUESTS', { in_app: false }) }),
    );
    fireEvent.click(save());
    await screen.findByText('Notification settings saved');
    await act(async () => answerRead(prefs()));
    expect(control('My requests: In-app')).not.toBeChecked();
    expect(client.getQueryData(notificationPreferenceKeys.current())).toMatchObject({ version: 1 });
  });

  it('locks every control while a save is running', async () => {
    await renderLoaded(
      prefs({ slack_dm_available: true, quiet_hours: { start: '22:00', end: '07:00' } }),
    );
    updateMock.mockReturnValue(new Promise(() => undefined));
    fireEvent.click(control('My requests: In-app'));
    fireEvent.click(save());
    await waitFor(() => expect(updateMock).toHaveBeenCalled());
    for (const name of [
      'My requests: In-app',
      'My requests: Email',
      'Review requests: Push',
      'My requests: Slack message',
      'Time zone',
      'Quiet hours',
      'From',
      'To',
      'Daily digest time',
    ]) {
      expect(control(name)).toBeDisabled();
    }
  });

  it('warns before leaving only while there are unsaved changes', async () => {
    await renderLoaded();
    // The guard cancels `beforeunload`, which makes dispatchEvent return false.
    const leaving = () => window.dispatchEvent(new Event('beforeunload', { cancelable: true }));
    expect(leaving()).toBe(true);
    fireEvent.click(control('My requests: In-app'));
    expect(leaving()).toBe(false);
  });

  it('says when the weekly digest cannot be loaded, instead of showing it as off', async () => {
    fetchDigestMock.mockRejectedValueOnce(httpError(500, 'The digest is down'));
    await renderLoaded();
    expect(await screen.findByText('The digest is down')).toBeInTheDocument();
    expect(screen.queryByLabelText('Weekly email digest')).not.toBeInTheDocument();
    fetchDigestMock.mockResolvedValue({ enabled: true, last_sent_at: null });
    fireEvent.click(screen.getByText('Retry'));
    expect(await screen.findByLabelText('Weekly email digest')).toBeChecked();
  });

  it('offers a retry when the settings cannot be loaded', async () => {
    getMock.mockRejectedValueOnce(httpError(500, 'The database is down'));
    renderSection();
    expect(await screen.findByText('The database is down')).toBeInTheDocument();
    getMock.mockResolvedValue(prefs());
    fireEvent.click(screen.getByText('Retry'));
    expect(await screen.findByText('My requests')).toBeInTheDocument();
  });

  it('switches the weekly digest at once', async () => {
    await renderLoaded();
    setDigestMock.mockResolvedValue({ enabled: true, last_sent_at: null });
    const digest = control('Weekly email digest');
    await waitFor(() => expect(digest).toBeEnabled());
    fireEvent.click(digest);
    await waitFor(() => expect(digest).toBeChecked());
    expect(setDigestMock).toHaveBeenCalledWith(true);
    expect(updateMock).not.toHaveBeenCalled();
    expect(save()).toBeDisabled();
  });

  it.each([
    [true, /switched on in each browser/],
    [false, /does not support push notifications/],
  ])('explains push where the browser supports it: %s', async (supported, text) => {
    pushSupportedMock.mockReturnValue(supported);
    await renderLoaded();
    expect(screen.getByText(text)).toBeInTheDocument();
  });
});
