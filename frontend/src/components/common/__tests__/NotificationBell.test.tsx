import { afterEach, describe, expect, it, vi, beforeEach } from 'vitest';
import { act, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { ConfigProvider } from 'antd';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import type { ReactNode } from 'react';
import type {
  UserNotification,
  UserNotificationPage,
  UserNotificationPayload,
} from '@/types/api';
import i18n, { SUPPORTED_LANGUAGES } from '@/i18n';

const {
  fetchUnreadCountMock,
  listNotificationsMock,
  markNotificationReadMock,
  markAllReadMock,
  deleteNotificationMock,
  deleteAllNotificationsMock,
} = vi.hoisted(() => ({
  fetchUnreadCountMock: vi.fn(),
  listNotificationsMock: vi.fn(),
  markNotificationReadMock: vi.fn(),
  markAllReadMock: vi.fn(),
  deleteNotificationMock: vi.fn(),
  deleteAllNotificationsMock: vi.fn(),
}));

vi.mock('@/api/notifications', () => ({
  fetchUnreadCount: fetchUnreadCountMock,
  listNotifications: listNotificationsMock,
  markNotificationRead: markNotificationReadMock,
  markAllNotificationsRead: markAllReadMock,
  deleteNotification: deleteNotificationMock,
  deleteAllNotifications: deleteAllNotificationsMock,
  notificationKeys: {
    all: ['notifications'],
    list: () => ['notifications', 'list'],
    unreadCount: () => ['notifications', 'unread-count'],
  },
}));

/** The bell's name also carries the unread count. */
const BELL = /^Notifications/;

const navigateMock = vi.fn();
vi.mock('react-router-dom', async () => {
  const actual = await vi.importActual<typeof import('react-router-dom')>('react-router-dom');
  return { ...actual, useNavigate: () => navigateMock };
});

const { NotificationBell, routeForNotification } = await import('../NotificationBell');

function wrap(node: ReactNode) {
  const client = new QueryClient({
    defaultOptions: { queries: { retry: false } },
  });
  return (
    <QueryClientProvider client={client}>
      <MemoryRouter>{node}</MemoryRouter>
    </QueryClientProvider>
  );
}

function page(content: UserNotificationPage['content']): UserNotificationPage {
  return {
    content,
    page: 0,
    size: 20,
    total_elements: content.length,
    total_pages: content.length ? 1 : 0,
  };
}

// A row's main area: the button that holds the message, beside the row's delete button.
function rowOf(text: HTMLElement): HTMLButtonElement {
  const row = text.closest('button');
  if (!row) throw new Error('row button not found');
  return row;
}

// Old enough that the relative time reads the same for the whole run.
const threeHoursAgo = () => new Date(Date.now() - 3 * 3_600_000).toISOString();

function notification(fields: Partial<UserNotification> & { id: string }): UserNotification {
  return {
    event_type: 'QUERY_APPROVED',
    query_request_id: `q-${fields.id}`,
    api_request_id: null,
    deployment_request_id: null,
    payload: { datasource: fields.id },
    read: false,
    created_at: threeHoursAgo(),
    read_at: null,
    ...fields,
  };
}

// No page to open: a terminal API event that lost its request id.
const noTarget = (fields: Partial<UserNotification> & { id: string }) =>
  notification({ event_type: 'API_REQUEST_FAILED', query_request_id: null, ...fields });

// Opens the bell on the given inbox and returns the bell plus each row's two buttons, in order.
// Motion is off: Ant Design's enter and leave animations never finish in jsdom, which leaves a
// popup neither shown nor hidden. Without them it is one or the other, and toBeVisible can tell.
async function openBell(content: UserNotification[], extra?: ReactNode) {
  fetchUnreadCountMock.mockResolvedValue({ count: content.filter((n) => !n.read).length });
  listNotificationsMock.mockResolvedValue(page(content));
  markNotificationReadMock.mockResolvedValue(undefined);
  deleteNotificationMock.mockResolvedValue(undefined);
  render(
    <ConfigProvider theme={{ token: { motion: false } }}>
      {wrap(
        <>
          <NotificationBell />
          {extra}
        </>,
      )}
    </ConfigProvider>,
  );
  const bell = screen.getByLabelText(BELL);
  fireEvent.click(bell);
  const rows = await Promise.all(
    content.map(async (n) => {
      const main = rowOf(await screen.findByText(new RegExp(`on ${n.id} `)));
      const item = main.closest('li');
      if (!item) throw new Error('row is not a list item');
      return { main, item, remove: within(item).getByLabelText('Delete notification') };
    }),
  );
  return { bell, rows };
}

// jsdom does not carry out a button's keyboard activation, so this does what a browser does:
// Enter clicks on keydown and Space on keyup, unless a handler cancelled the key. The real key
// presses run in e2e/tests/notifications-bell.spec.ts.
function press(el: HTMLElement, key: 'Enter' | ' ') {
  act(() => el.focus());
  const down = fireEvent.keyDown(el, { key });
  const up = fireEvent.keyUp(el, { key });
  const activates = key === 'Enter' ? down : down && up;
  if (el instanceof HTMLButtonElement && !el.disabled && activates) {
    fireEvent.click(el);
  }
}

const TAB = { key: 'Tab', keyCode: 9 };
const ESCAPE = { key: 'Escape', keyCode: 27 };

// A mutation reaches its mock a few microtasks after the click that starts it, so "was not
// called" says nothing until those have run.
const settle = () => act(() => new Promise<void>((resolve) => setTimeout(resolve, 0)));

// What Tab visits inside the bell's wrapper, in document order: jsdom cannot press Tab, but this
// is the order a browser follows.
function tabStops(bell: HTMLElement): HTMLElement[] {
  const anchor = bell.parentElement;
  if (!anchor) throw new Error('the bell has no wrapper');
  return [...anchor.querySelectorAll<HTMLElement>('button, a[href], [tabindex]')].filter(
    (el) => el.tabIndex >= 0 && !el.hasAttribute('disabled'),
  );
}
const stopNames = (stops: HTMLElement[]) =>
  stops.map((el) => el.getAttribute('aria-label') ?? el.textContent);

const CONFIRM_QUESTION = 'Delete all notifications? This cannot be undone.';

describe('NotificationBell', () => {
  beforeEach(() => {
    fetchUnreadCountMock.mockReset();
    listNotificationsMock.mockReset();
    markNotificationReadMock.mockReset();
    markAllReadMock.mockReset();
    deleteNotificationMock.mockReset();
    deleteAllNotificationsMock.mockReset();
    navigateMock.mockReset();
  });

  it('shows the unread count badge', async () => {
    fetchUnreadCountMock.mockResolvedValue({ count: 3 });
    listNotificationsMock.mockResolvedValue(page([]));

    render(wrap(<NotificationBell />));

    await waitFor(() => expect(screen.getByText('3')).toBeInTheDocument());
  });

  it('renders empty state when the list is empty after opening', async () => {
    fetchUnreadCountMock.mockResolvedValue({ count: 0 });
    listNotificationsMock.mockResolvedValue(page([]));

    render(wrap(<NotificationBell />));
    fireEvent.click(screen.getByLabelText(BELL));

    await waitFor(() => {
      expect(screen.getByText('No notifications yet.')).toBeInTheDocument();
    });
  });

  it('clicking a QUERY_SUBMITTED row navigates to /reviews, not /queries/{id}', async () => {
    fetchUnreadCountMock.mockResolvedValue({ count: 1 });
    markNotificationReadMock.mockResolvedValue(undefined);
    listNotificationsMock.mockResolvedValue(
      page([
        {
          id: 'n2',
          event_type: 'QUERY_SUBMITTED',
          query_request_id: 'q-99',
          api_request_id: null,
          deployment_request_id: null,
          payload: { datasource: 'orders-prod', submitter: 'alice@acme.com' },
          read: false,
          created_at: new Date().toISOString(),
          read_at: null,
        },
      ]),
    );

    render(wrap(<NotificationBell />));
    fireEvent.click(screen.getByLabelText(BELL));
    const text = await screen.findByText(/orders-prod/);
    fireEvent.click(rowOf(text));

    await waitFor(() => expect(markNotificationReadMock).toHaveBeenCalledWith('n2'));
    expect(navigateMock).toHaveBeenCalledWith('/reviews?tab=queries');
    expect(navigateMock).not.toHaveBeenCalledWith('/queries/q-99');
  });

  it('renders a REVIEW_STAGE_ADVANCED row and routes it to the review queue (#1365)', async () => {
    fetchUnreadCountMock.mockResolvedValue({ count: 1 });
    markNotificationReadMock.mockResolvedValue(undefined);
    listNotificationsMock.mockResolvedValue(
      page([
        {
          id: 'n-stage',
          event_type: 'REVIEW_STAGE_ADVANCED',
          query_request_id: 'q-42',
          api_request_id: null,
          deployment_request_id: null,
          payload: { datasource: 'orders-prod', submitter: 'alice@acme.com' },
          read: false,
          created_at: new Date().toISOString(),
          read_at: null,
        },
      ]),
    );

    render(wrap(<NotificationBell />));
    fireEvent.click(screen.getByLabelText(BELL));
    const text = await screen.findByText('A query on orders-prod has reached your review stage');
    fireEvent.click(rowOf(text));

    await waitFor(() => expect(navigateMock).toHaveBeenCalledWith('/reviews?tab=queries'));
  });

  it.each([
    ['REVIEW_ESCALATED' as const, null, '/reviews?tab=queries'],
    ['REVIEW_ESCALATED' as const, 'api-77', '/reviews?tab=api'],
    ['REVIEW_NUDGE' as const, null, '/reviews?tab=queries'],
    ['REVIEW_NUDGE' as const, 'api-88', '/reviews?tab=api'],
  ])(
    'routes a %s row by request kind, not by event name (api_request_id=%s)',
    async (eventType, apiRequestId, expected) => {
      // #622 — these are the only two event types raised for BOTH queries and API requests, so
      // the event name alone cannot pick the queue. Sending a stalled API request to /reviews
      // lands the reviewer where it does not appear.
      fetchUnreadCountMock.mockResolvedValue({ count: 1 });
      markNotificationReadMock.mockResolvedValue(undefined);
      listNotificationsMock.mockResolvedValue(
        page([
          {
            id: 'n-esc',
            event_type: eventType,
            query_request_id: apiRequestId ? null : 'q-55',
            api_request_id: apiRequestId,
            deployment_request_id: null,
            payload: { datasource: 'orders-prod' },
            read: false,
            created_at: new Date().toISOString(),
            read_at: null,
          },
        ]),
      );

      render(wrap(<NotificationBell />));
      fireEvent.click(screen.getByLabelText(BELL));
      const text = await screen.findByText(/orders-prod/);
      fireEvent.click(rowOf(text));

      await waitFor(() => expect(navigateMock).toHaveBeenCalledWith(expected));
    },
  );

  it.each([
    ['REVIEW_ESCALATED' as const, /No decision yet on payments-pipeline/],
    ['REVIEW_NUDGE' as const, /Reminder: a deployment on payments-pipeline awaits your review/],
  ])(
    'renders a deployment %s and routes it to the deployments tab (#985)',
    async (eventType, expectedText) => {
      fetchUnreadCountMock.mockResolvedValue({ count: 1 });
      markNotificationReadMock.mockResolvedValue(undefined);
      listNotificationsMock.mockResolvedValue(
        page([
          {
            id: 'n-dep',
            event_type: eventType,
            query_request_id: null,
            api_request_id: null,
            deployment_request_id: 'd-31',
            payload: { datasource: 'payments-pipeline' },
            read: false,
            created_at: new Date().toISOString(),
            read_at: null,
          },
        ]),
      );

      render(wrap(<NotificationBell />));
      fireEvent.click(screen.getByLabelText(BELL));
      const text = await screen.findByText(expectedText);
      fireEvent.click(rowOf(text));

      await waitFor(() => expect(navigateMock).toHaveBeenCalledWith('/reviews?tab=deployments'));
    },
  );

  it('clicking an unread row marks it read and navigates to the linked query', async () => {
    fetchUnreadCountMock.mockResolvedValue({ count: 1 });
    markNotificationReadMock.mockResolvedValue(undefined);
    listNotificationsMock.mockResolvedValue(
      page([
        {
          id: 'n1',
          event_type: 'QUERY_APPROVED',
          query_request_id: 'q-42',
          api_request_id: null,
          deployment_request_id: null,
          payload: { datasource: 'orders-prod' },
          read: false,
          created_at: new Date().toISOString(),
          read_at: null,
        },
      ]),
    );

    render(wrap(<NotificationBell />));
    fireEvent.click(screen.getByLabelText(BELL));
    const text = await screen.findByText(/orders-prod/);
    fireEvent.click(rowOf(text));

    await waitFor(() => expect(markNotificationReadMock).toHaveBeenCalledWith('n1'));
    expect(navigateMock).toHaveBeenCalledWith('/queries/q-42');
  });

  it('mark-all-read button calls markAllNotificationsRead when there are unread items', async () => {
    fetchUnreadCountMock.mockResolvedValue({ count: 2 });
    markAllReadMock.mockResolvedValue(undefined);
    listNotificationsMock.mockResolvedValue(
      page([
        {
          id: 'n1',
          event_type: 'QUERY_APPROVED',
          query_request_id: null,
          api_request_id: null,
          deployment_request_id: null,
          payload: { datasource: 'A' },
          read: false,
          created_at: new Date().toISOString(),
          read_at: null,
        },
      ]),
    );

    render(wrap(<NotificationBell />));
    fireEvent.click(screen.getByLabelText(BELL));
    await waitFor(() => screen.getByText('Mark all as read'));

    fireEvent.click(screen.getByText('Mark all as read'));
    await waitFor(() => expect(markAllReadMock).toHaveBeenCalled());
  });

  it('renders an API_REQUEST_SUBMITTED body and navigates to the API tab of the review queue', async () => {
    fetchUnreadCountMock.mockResolvedValue({ count: 1 });
    markNotificationReadMock.mockResolvedValue(undefined);
    listNotificationsMock.mockResolvedValue(
      page([
        {
          id: 'a1',
          event_type: 'API_REQUEST_SUBMITTED',
          query_request_id: null,
          api_request_id: 'api-11',
          deployment_request_id: null,
          payload: { datasource: 'payments-api', submitter: 'bob@acme.com' },
          read: false,
          created_at: new Date().toISOString(),
          read_at: null,
        },
      ]),
    );

    render(wrap(<NotificationBell />));
    fireEvent.click(screen.getByLabelText(BELL));
    const text = await screen.findByText(/submitted an API request on payments-api/);
    fireEvent.click(rowOf(text));

    await waitFor(() => expect(markNotificationReadMock).toHaveBeenCalledWith('a1'));
    expect(navigateMock).toHaveBeenCalledWith('/reviews?tab=api');
    expect(navigateMock).not.toHaveBeenCalledWith('/api-requests/api-11');
  });

  it('renders a terminal API event body and navigates to the API-request detail page', async () => {
    fetchUnreadCountMock.mockResolvedValue({ count: 1 });
    markNotificationReadMock.mockResolvedValue(undefined);
    listNotificationsMock.mockResolvedValue(
      page([
        {
          id: 'a2',
          event_type: 'API_REQUEST_EXECUTED',
          query_request_id: null,
          api_request_id: 'api-22',
          deployment_request_id: null,
          payload: { datasource: 'payments-api' },
          read: false,
          created_at: new Date().toISOString(),
          read_at: null,
        },
      ]),
    );

    render(wrap(<NotificationBell />));
    fireEvent.click(screen.getByLabelText(BELL));
    const text = await screen.findByText(/API request on payments-api was executed/);
    fireEvent.click(rowOf(text));

    await waitFor(() => expect(markNotificationReadMock).toHaveBeenCalledWith('a2'));
    expect(navigateMock).toHaveBeenCalledWith('/api-requests/api-22');
  });

  it('renders an ACCESS_REQUEST_SUBMITTED body and navigates to /admin/access-requests', async () => {
    fetchUnreadCountMock.mockResolvedValue({ count: 1 });
    markNotificationReadMock.mockResolvedValue(undefined);
    listNotificationsMock.mockResolvedValue(
      page([
        {
          id: 'ar1',
          event_type: 'ACCESS_REQUEST_SUBMITTED',
          query_request_id: null,
          api_request_id: null,
          deployment_request_id: null,
          payload: {
            access_request_id: 'req-1',
            datasource: 'orders-prod',
            requester: 'carol@acme.com',
            requested_duration: 'PT4H',
            status: 'PENDING',
          },
          read: false,
          created_at: new Date().toISOString(),
          read_at: null,
        },
      ]),
    );

    render(wrap(<NotificationBell />));
    fireEvent.click(screen.getByLabelText(BELL));
    const text = await screen.findByText(/carol@acme\.com requested access to orders-prod/);
    fireEvent.click(rowOf(text));

    await waitFor(() => expect(markNotificationReadMock).toHaveBeenCalledWith('ar1'));
    expect(navigateMock).toHaveBeenCalledWith('/admin/access-requests');
  });

  it('renders the no-requester variant when the ACCESS_REQUEST_SUBMITTED payload has no requester', async () => {
    fetchUnreadCountMock.mockResolvedValue({ count: 1 });
    listNotificationsMock.mockResolvedValue(
      page([
        {
          id: 'ar2',
          event_type: 'ACCESS_REQUEST_SUBMITTED',
          query_request_id: null,
          api_request_id: null,
          deployment_request_id: null,
          payload: { access_request_id: 'req-2', datasource: 'orders-prod' },
          read: true,
          created_at: new Date().toISOString(),
          read_at: new Date().toISOString(),
        },
      ]),
    );

    render(wrap(<NotificationBell />));
    fireEvent.click(screen.getByLabelText(BELL));

    await waitFor(() => {
      expect(
        screen.getByText('New access request awaiting review on orders-prod'),
      ).toBeInTheDocument();
    });
  });

  it.each([
    ['ACCESS_GRANT_EXPIRED', /access request for hr-db expired, but you still have access/],
    ['ACCESS_GRANT_REVOKED', /access request for hr-db was revoked, but you still have access/],
  ] as const)('says that access stays when %s retained the permission', async (eventType, expected) => {
    fetchUnreadCountMock.mockResolvedValue({ count: 1 });
    listNotificationsMock.mockResolvedValue(
      page([
        {
          id: 'ar4',
          event_type: eventType,
          query_request_id: null,
          api_request_id: null,
          deployment_request_id: null,
          payload: { access_request_id: 'req-4', datasource: 'hr-db', permission_retained: true },
          read: false,
          created_at: new Date().toISOString(),
          read_at: null,
        },
      ]),
    );

    render(wrap(<NotificationBell />));
    fireEvent.click(screen.getByLabelText(BELL));
    expect(await screen.findByText(expected)).toBeInTheDocument();
  });

  it.each([
    ['ACCESS_REQUEST_APPROVED', /access request for hr-db was approved/],
    ['ACCESS_REQUEST_REJECTED', /access request for hr-db was rejected/],
    ['ACCESS_GRANT_EXPIRED', /access grant on hr-db expired/],
    ['ACCESS_GRANT_REVOKED', /access grant on hr-db was revoked/],
  ] as const)('renders %s and navigates to /access-requests', async (eventType, expected) => {
    fetchUnreadCountMock.mockResolvedValue({ count: 1 });
    markNotificationReadMock.mockResolvedValue(undefined);
    listNotificationsMock.mockResolvedValue(
      page([
        {
          id: 'ar3',
          event_type: eventType,
          query_request_id: null,
          api_request_id: null,
          deployment_request_id: null,
          payload: { access_request_id: 'req-3', datasource: 'hr-db' },
          read: false,
          created_at: new Date().toISOString(),
          read_at: null,
        },
      ]),
    );

    render(wrap(<NotificationBell />));
    fireEvent.click(screen.getByLabelText(BELL));
    const text = await screen.findByText(expected);
    fireEvent.click(rowOf(text));

    await waitFor(() => expect(markNotificationReadMock).toHaveBeenCalledWith('ar3'));
    expect(navigateMock).toHaveBeenCalledWith('/access-requests');
  });

  it('renders SENSITIVE_RESULT_EXPORTED with classifications and navigates to the query', async () => {
    fetchUnreadCountMock.mockResolvedValue({ count: 1 });
    markNotificationReadMock.mockResolvedValue(undefined);
    listNotificationsMock.mockResolvedValue(
      page([
        {
          id: 'sre1',
          event_type: 'SENSITIVE_RESULT_EXPORTED',
          query_request_id: 'q-626',
          api_request_id: null,
          deployment_request_id: null,
          payload: {
            datasource: 'billing-prod',
            submitter: 'analyst@acme.com',
            export_classifications: 'PCI, PHI',
            export_format: 'CSV',
          },
          read: false,
          created_at: new Date().toISOString(),
          read_at: null,
        },
      ]),
    );

    render(wrap(<NotificationBell />));
    fireEvent.click(screen.getByLabelText(BELL));
    const text = await screen.findByText(/Sensitive data \(PCI, PHI\) exported from billing-prod/);
    fireEvent.click(rowOf(text));

    await waitFor(() => expect(markNotificationReadMock).toHaveBeenCalledWith('sre1'));
    expect(navigateMock).toHaveBeenCalledWith('/queries/q-626');
  });

  it.each([
    [
      'the display name',
      { datasource: 'orders-prod', submitter: 'ana@acme.com', submitter_name: 'Ana Flagged' },
      'Behavioral anomaly detected for Ana Flagged on orders-prod',
    ],
    [
      'the display name when the payload has no email',
      { datasource: 'orders-prod', submitter_name: 'Ana Flagged' },
      'Behavioral anomaly detected for Ana Flagged on orders-prod',
    ],
    [
      'the email when there is no display name',
      { datasource: 'orders-prod', submitter: 'ana@acme.com' },
      'Behavioral anomaly detected for ana@acme.com on orders-prod',
    ],
    [
      'the email when the display name is blank',
      { datasource: 'orders-prod', submitter: 'ana@acme.com', submitter_name: '  ' },
      'Behavioral anomaly detected for ana@acme.com on orders-prod',
    ],
    [
      'no user when the payload names none',
      { datasource: 'orders-prod' },
      'Behavioral anomaly detected on orders-prod',
    ],
    [
      'no user when the name and the email are both blank',
      { datasource: 'orders-prod', submitter: ' ', submitter_name: '' },
      'Behavioral anomaly detected on orders-prod',
    ],
    [
      'a placeholder when the payload names no datasource',
      { submitter: 'ana@acme.com' },
      'Behavioral anomaly detected for ana@acme.com on —',
    ],
    ['only a placeholder when the payload is empty', {}, 'Behavioral anomaly detected on —'],
  ])(
    'renders ANOMALY_DETECTED with %s and opens the anomalies page (AF-383)',
    async (_case, payload, expected) => {
      // The row links to nothing but the list: the payload carries no anomaly id, and the
      // notification has no query, API request or deployment behind it.
      fetchUnreadCountMock.mockResolvedValue({ count: 1 });
      markNotificationReadMock.mockResolvedValue(undefined);
      listNotificationsMock.mockResolvedValue(
        page([
          {
            id: 'anomaly1',
            event_type: 'ANOMALY_DETECTED',
            query_request_id: null,
            api_request_id: null,
            deployment_request_id: null,
            payload,
            read: false,
            created_at: new Date().toISOString(),
            read_at: null,
          },
        ]),
      );

      render(wrap(<NotificationBell />));
      fireEvent.click(screen.getByLabelText(BELL));
      const text = await screen.findByText(expected);
      fireEvent.click(rowOf(text));

      await waitFor(() => expect(markNotificationReadMock).toHaveBeenCalledWith('anomaly1'));
      expect(navigateMock).toHaveBeenCalledWith('/admin/anomalies');
    },
  );

  it.each(SUPPORTED_LANGUAGES)(
    'names the flagged user and the datasource in the %s ANOMALY_DETECTED strings',
    (lng) => {
      // The locale parity test compares key sets only, so a mistyped placeholder in one
      // translation would pass it and reach the bell as literal braces.
      const t = i18n.getFixedT(lng);
      const named = t('notifications.events.ANOMALY_DETECTED', {
        user: 'Ana Flagged',
        datasource: 'orders-prod',
      });
      const unnamed = t('notifications.events.ANOMALY_DETECTED_no_user', {
        datasource: 'orders-prod',
      });

      expect(named).toContain('Ana Flagged');
      expect(named).toContain('orders-prod');
      expect(unnamed).toContain('orders-prod');
      expect(unnamed).not.toContain('Ana Flagged');
      expect(`${named}${unnamed}`).not.toContain('{{');
    },
  );

  it.each([
    [
      'the display name',
      { datasource: 'orders-prod', submitter: 'ana@acme.com', submitter_name: 'Ana Admin' },
      'Ana Admin used break-glass access on orders-prod',
    ],
    [
      'the email when there is no display name',
      { datasource: 'orders-prod', submitter: 'ana@acme.com' },
      'ana@acme.com used break-glass access on orders-prod',
    ],
    [
      'the email when the display name is blank',
      { datasource: 'orders-prod', submitter: 'ana@acme.com', submitter_name: '  ' },
      'ana@acme.com used break-glass access on orders-prod',
    ],
    [
      'no user when the payload names none',
      { datasource: 'orders-prod' },
      'Break-glass access was used on orders-prod',
    ],
    [
      'a placeholder when the payload names no datasource',
      { submitter: 'ana@acme.com' },
      'ana@acme.com used break-glass access on —',
    ],
    ['only a placeholder when the payload is empty', {}, 'Break-glass access was used on —'],
  ])(
    'renders BREAK_GLASS_EXECUTED with %s and opens the break-glass log (AF-385)',
    async (_case, payload, expected) => {
      // The row is query-backed, so without a route of its own it would open /queries/{id} —
      // a page with no way to the retro-review the notification is about.
      fetchUnreadCountMock.mockResolvedValue({ count: 1 });
      markNotificationReadMock.mockResolvedValue(undefined);
      listNotificationsMock.mockResolvedValue(
        page([
          {
            id: 'bg1',
            event_type: 'BREAK_GLASS_EXECUTED',
            query_request_id: 'q-bg-1',
            api_request_id: null,
            deployment_request_id: null,
            payload,
            read: false,
            created_at: new Date().toISOString(),
            read_at: null,
          },
        ]),
      );

      render(wrap(<NotificationBell />));
      fireEvent.click(screen.getByLabelText(BELL));
      const text = await screen.findByText(expected);
      fireEvent.click(rowOf(text));

      await waitFor(() => expect(markNotificationReadMock).toHaveBeenCalledWith('bg1'));
      expect(navigateMock).toHaveBeenCalledWith('/admin/break-glass');
    },
  );

  const DIGEST_COUNTS = {
    total_queries: 12,
    pending_approvals: 2,
    open_anomalies: 1,
    open_suggestions: 3,
  };

  const digestCases: [string, UserNotificationPayload, string][] = [
    [
      'its four counts',
      DIGEST_COUNTS,
      'Your weekly digest — queries submitted: 12, pending approvals: 2, open anomalies: 1, open suggestions: 3',
    ],
    [
      'zeros as counts, not as missing values',
      { total_queries: 0, pending_approvals: 0, open_anomalies: 0, open_suggestions: 0 },
      'Your weekly digest — queries submitted: 0, pending approvals: 0, open anomalies: 0, open suggestions: 0',
    ],
    [
      'only the sentence for a row recorded before the counts were sent',
      { submitter: 'me@acme.com', submitter_name: 'Me' },
      'Your weekly digest is ready',
    ],
    ['only the sentence when the payload is empty', {}, 'Your weekly digest is ready'],
    ...(Object.keys(DIGEST_COUNTS) as (keyof typeof DIGEST_COUNTS)[]).map(
      (missing): [string, UserNotificationPayload, string] => [
        `only the sentence when ${missing} is missing`,
        { ...DIGEST_COUNTS, [missing]: undefined },
        'Your weekly digest is ready',
      ],
    ),
  ];

  it.each(digestCases)(
    'renders WEEKLY_DIGEST with %s and opens the dashboard (AF-498)',
    async (_case, payload, expected) => {
      fetchUnreadCountMock.mockResolvedValue({ count: 1 });
      markNotificationReadMock.mockResolvedValue(undefined);
      listNotificationsMock.mockResolvedValue(
        page([
          {
            id: 'digest1',
            event_type: 'WEEKLY_DIGEST',
            query_request_id: null,
            api_request_id: null,
            deployment_request_id: null,
            payload,
            read: false,
            created_at: new Date().toISOString(),
            read_at: null,
          },
        ]),
      );

      render(wrap(<NotificationBell />));
      fireEvent.click(screen.getByLabelText(BELL));
      const text = await screen.findByText(expected);
      fireEvent.click(rowOf(text));

      await waitFor(() => expect(markNotificationReadMock).toHaveBeenCalledWith('digest1'));
      expect(navigateMock).toHaveBeenCalledWith('/dashboard');
    },
  );

  // The expected text is built with the formatter the bell uses: the day and the hour an instant
  // falls on depend on the time zone the tests happen to run in.
  const CAMPAIGN_DUE = '2027-01-15T12:00:00Z';
  const dueIn = (lng: string) =>
    new Intl.DateTimeFormat(lng, { dateStyle: 'medium', timeStyle: 'short' }).format(
      new Date(CAMPAIGN_DUE),
    );

  it.each([
    [
      'the campaign and its due date',
      { campaign: 'Q4 access review', due_at: CAMPAIGN_DUE },
      `Attestation campaign “Q4 access review” is open for review until ${dueIn('en')}`,
    ],
    [
      'the campaign alone when the payload has no due date',
      { campaign: 'Q4 access review' },
      'Attestation campaign “Q4 access review” is open for review',
    ],
    [
      'the campaign alone when the due date cannot be parsed',
      { campaign: 'Q4 access review', due_at: 'soon' },
      'Attestation campaign “Q4 access review” is open for review',
    ],
    [
      'no campaign for a row recorded before the name was sent',
      {},
      'An attestation campaign is open for review',
    ],
    [
      'no campaign when the name is blank',
      { campaign: '   ', due_at: CAMPAIGN_DUE },
      'An attestation campaign is open for review',
    ],
  ])(
    'renders ATTESTATION_CAMPAIGN_OPENED with %s and opens the worklist (AF-384)',
    async (_case, payload, expected) => {
      fetchUnreadCountMock.mockResolvedValue({ count: 1 });
      markNotificationReadMock.mockResolvedValue(undefined);
      listNotificationsMock.mockResolvedValue(
        page([
          {
            id: 'campaign1',
            event_type: 'ATTESTATION_CAMPAIGN_OPENED',
            query_request_id: null,
            api_request_id: null,
            deployment_request_id: null,
            payload,
            read: false,
            created_at: new Date().toISOString(),
            read_at: null,
          },
        ]),
      );

      render(wrap(<NotificationBell />));
      fireEvent.click(screen.getByLabelText(BELL));
      const text = await screen.findByText(expected);
      fireEvent.click(rowOf(text));

      await waitFor(() => expect(markNotificationReadMock).toHaveBeenCalledWith('campaign1'));
      expect(navigateMock).toHaveBeenCalledWith('/reviews/attestations');
    },
  );

  it('writes the campaign deadline in the active language, with its time of day', async () => {
    // The time is not decoration: the campaign closes at that instant and settles what is left.
    expect(dueIn('en')).toMatch(/^Jan 1[456], 2027, \d{1,2}:\d{2}\s[AP]M$/);
    expect(dueIn('de')).not.toBe(dueIn('en'));
    fetchUnreadCountMock.mockResolvedValue({ count: 0 });
    listNotificationsMock.mockResolvedValue(
      page([
        {
          id: 'campaign2',
          event_type: 'ATTESTATION_CAMPAIGN_OPENED',
          query_request_id: null,
          api_request_id: null,
          deployment_request_id: null,
          payload: { campaign: 'Q4 access review', due_at: CAMPAIGN_DUE },
          read: true,
          created_at: new Date().toISOString(),
          read_at: new Date().toISOString(),
        },
      ]),
    );

    await i18n.changeLanguage('de');
    try {
      render(wrap(<NotificationBell />));
      fireEvent.click(screen.getByLabelText(i18n.t('notifications.title')));

      expect(
        await screen.findByText(
          `Attestierungskampagne „Q4 access review“ ist bis ${dueIn('de')} zur Prüfung geöffnet`,
        ),
      ).toBeInTheDocument();
    } finally {
      await i18n.changeLanguage('en');
    }
  });

  it.each([
    [
      'the datasource the request was filed on',
      { datasource: 'orders-prod' },
      'Your erasure request on orders-prod was approved',
    ],
    ['no datasource when the payload names none', {}, 'Your erasure request was approved'],
    [
      'no datasource when the name is blank',
      { datasource: '   ' },
      'Your erasure request was approved',
    ],
  ])(
    'renders ERASURE_APPROVED with %s and opens the submitter’s erasure requests (AF-499)',
    async (_case, payload, expected) => {
      fetchUnreadCountMock.mockResolvedValue({ count: 1 });
      markNotificationReadMock.mockResolvedValue(undefined);
      listNotificationsMock.mockResolvedValue(
        page([
          {
            id: 'erasure1',
            event_type: 'ERASURE_APPROVED',
            query_request_id: null,
            api_request_id: null,
            deployment_request_id: null,
            payload,
            read: false,
            created_at: new Date().toISOString(),
            read_at: null,
          },
        ]),
      );

      render(wrap(<NotificationBell />));
      fireEvent.click(screen.getByLabelText(BELL));
      const text = await screen.findByText(expected);
      fireEvent.click(rowOf(text));

      await waitFor(() => expect(markNotificationReadMock).toHaveBeenCalledWith('erasure1'));
      expect(navigateMock).toHaveBeenCalledWith('/lifecycle/erasure');
    },
  );

  it.each(SUPPORTED_LANGUAGES)(
    'fills every placeholder of the %s break-glass, digest, campaign and erasure strings',
    (lng) => {
      // Parity compares key sets only: a mistyped placeholder, or an English sentence pasted into
      // another locale, passes it. Each shorter variant is given the same values as its full one,
      // so a placeholder it should not have comes out as text and fails below.
      const breakGlass = { submitter: 'Ana Admin', datasource: 'orders-prod' };
      const counts = { totalQueries: 41, pendingApprovals: 52, openAnomalies: 63, openSuggestions: 74 };
      const campaign = { campaign: 'Q4 access review', due: '15.01.2027' };
      const erasure = { datasource: 'orders-prod' };
      const strings = (t: ReturnType<typeof i18n.getFixedT>) => ({
        breakGlass: t('notifications.events.BREAK_GLASS_EXECUTED', breakGlass),
        breakGlassUnnamed: t('notifications.events.BREAK_GLASS_EXECUTED_no_submitter', breakGlass),
        digest: t('notifications.events.WEEKLY_DIGEST', counts),
        digestBare: t('notifications.events.WEEKLY_DIGEST_no_counts', counts),
        campaign: t('notifications.events.ATTESTATION_CAMPAIGN_OPENED', campaign),
        campaignUndated: t('notifications.events.ATTESTATION_CAMPAIGN_OPENED_no_due', campaign),
        campaignBare: t('notifications.events.ATTESTATION_CAMPAIGN_OPENED_no_campaign', campaign),
        erasure: t('notifications.events.ERASURE_APPROVED', erasure),
        erasureBare: t('notifications.events.ERASURE_APPROVED_no_datasource', erasure),
      });
      const s = strings(i18n.getFixedT(lng));

      expect(s.breakGlass).toContain('Ana Admin');
      expect(s.breakGlass).toContain('orders-prod');
      expect(s.breakGlassUnnamed).toContain('orders-prod');
      expect(s.breakGlassUnnamed).not.toContain('Ana Admin');
      // In the order the labels are written, so a count under the wrong label fails too.
      const positions = ['41', '52', '63', '74'].map((count) => s.digest.indexOf(count));
      expect(positions.every((at) => at >= 0)).toBe(true);
      expect(positions).toEqual([...positions].sort((a, b) => a - b));
      expect(s.digestBare).not.toMatch(/\d/);
      expect(s.campaign).toContain('Q4 access review');
      expect(s.campaign).toContain('15.01.2027');
      expect(s.campaignUndated).toContain('Q4 access review');
      expect(s.campaignUndated).not.toContain('15.01.2027');
      expect(s.campaignBare).not.toContain('Q4 access review');
      expect(s.erasure).toContain('orders-prod');
      expect(s.erasureBare).not.toContain('orders-prod');
      expect(Object.values(s).join('')).not.toContain('{{');
      if (lng !== 'en') {
        const english = strings(i18n.getFixedT('en'));
        for (const key of Object.keys(s) as (keyof typeof s)[]) {
          expect(s[key], `${lng} ${key} is still the English sentence`).not.toBe(english[key]);
        }
      }
    },
  );

  it('delete button calls deleteNotification and does not navigate', async () => {
    fetchUnreadCountMock.mockResolvedValue({ count: 0 });
    deleteNotificationMock.mockResolvedValue(undefined);
    listNotificationsMock.mockResolvedValue(
      page([
        {
          id: 'n7',
          event_type: 'QUERY_REJECTED',
          query_request_id: 'q-7',
          api_request_id: null,
          deployment_request_id: null,
          payload: { datasource: 'sales' },
          read: true,
          created_at: new Date().toISOString(),
          read_at: new Date().toISOString(),
        },
      ]),
    );

    render(wrap(<NotificationBell />));
    fireEvent.click(screen.getByLabelText(BELL));
    await waitFor(() => screen.getByText(/sales/));

    fireEvent.click(screen.getByLabelText('Delete notification'));

    await waitFor(() => expect(deleteNotificationMock).toHaveBeenCalledWith('n7'));
    expect(navigateMock).not.toHaveBeenCalled();
  });

  it('hides the delete-all button when the list is empty', async () => {
    fetchUnreadCountMock.mockResolvedValue({ count: 0 });
    listNotificationsMock.mockResolvedValue(page([]));

    render(wrap(<NotificationBell />));
    fireEvent.click(screen.getByLabelText(BELL));

    await waitFor(() => expect(screen.getByText('No notifications yet.')).toBeInTheDocument());
    expect(screen.queryByText('Delete all')).not.toBeInTheDocument();
  });

  it('delete-all confirms, calls deleteAllNotifications, and refetches the list', async () => {
    fetchUnreadCountMock.mockResolvedValue({ count: 1 });
    deleteAllNotificationsMock.mockResolvedValue(undefined);
    listNotificationsMock.mockResolvedValue(
      page([
        {
          id: 'n8',
          event_type: 'QUERY_APPROVED',
          query_request_id: 'q-8',
          api_request_id: null,
          deployment_request_id: null,
          payload: { datasource: 'sales' },
          read: false,
          created_at: new Date().toISOString(),
          read_at: null,
        },
      ]),
    );

    render(wrap(<NotificationBell />));
    fireEvent.click(screen.getByLabelText(BELL));
    await waitFor(() => screen.getByText('Delete all'));

    // The mutation only fires after the Popconfirm is confirmed.
    fireEvent.click(screen.getByText('Delete all'));
    expect(deleteAllNotificationsMock).not.toHaveBeenCalled();

    const confirmButtons = await screen.findAllByRole('button', { name: 'Delete all' });
    const confirmButton = confirmButtons.at(-1);
    if (!confirmButton) throw new Error('confirm button not found');
    fireEvent.click(confirmButton);

    await waitFor(() => expect(deleteAllNotificationsMock).toHaveBeenCalledTimes(1));
    // The list is refetched off the invalidated key rather than trusting the mutation result.
    await waitFor(() => expect(listNotificationsMock.mock.calls.length).toBeGreaterThan(1));
  });

  it.each([
    [
      'DEPLOYMENT_SUBMITTED' as const,
      { datasource: 'payments-pipeline', submitter: 'dev@acme.com', submitter_name: 'Dev',
        environment: 'production', version: '2.4.1' },
      /Dev submitted a deployment of 2\.4\.1 to production on payments-pipeline/,
      '/reviews?tab=deployments',
    ],
    [
      'DEPLOYMENT_APPROVED' as const,
      { datasource: 'payments-pipeline', environment: 'production', version: '2.4.1' },
      /deployment of 2\.4\.1 to production was approved/,
      '/deployments/dr-1',
    ],
    [
      'DEPLOYMENT_REJECTED' as const,
      { datasource: 'payments-pipeline', environment: 'production', version: '2.4.1' },
      /deployment of 2\.4\.1 to production was rejected/,
      '/deployments/dr-1',
    ],
    [
      'DEPLOYMENT_OUTCOME_FAILED' as const,
      { datasource: 'payments-pipeline', outcome: 'ROLLED_BACK' as const },
      /deployment you approved on payments-pipeline reported rolled back/,
      '/reviews?tab=rollbacks',
    ],
    [
      'DEPLOYMENT_VERIFICATION_FAILED' as const,
      {
        datasource: 'payments-pipeline',
        environment: 'production',
        version: '2.4.1',
        verification_detail: 'health: 3/3 failed samples',
      },
      /Verification failed for 2\.4\.1 on payments-pipeline \/ production \(health: 3\/3 failed samples\)/,
      '/deployments/dr-1',
    ],
    [
      'DEPLOYMENT_BREAK_GLASS_EXECUTED' as const,
      { datasource: 'payments-pipeline', submitter: 'dev@acme.com' },
      /dev@acme.com released a break-glass deployment on payments-pipeline/,
      '/deployments/dr-1',
    ],
  ])('renders %s and routes into the deploygov UI (#696)', async (
    eventType,
    payload,
    expected,
    expectedRoute,
  ) => {
    fetchUnreadCountMock.mockResolvedValue({ count: 1 });
    markNotificationReadMock.mockResolvedValue(undefined);
    listNotificationsMock.mockResolvedValue(
      page([
        {
          id: 'dep1',
          event_type: eventType,
          query_request_id: null,
          api_request_id: null,
          deployment_request_id: 'dr-1',
          payload,
          read: false,
          created_at: new Date().toISOString(),
          read_at: null,
        },
      ]),
    );

    render(wrap(<NotificationBell />));
    fireEvent.click(screen.getByLabelText(BELL));
    const text = await screen.findByText(expected);
    fireEvent.click(rowOf(text));

    await waitFor(() => expect(markNotificationReadMock).toHaveBeenCalledWith('dep1'));
    expect(navigateMock).toHaveBeenCalledWith(expectedRoute);
  });

  it.each([
    [
      'SCHEMA_CHANGE_PROMOTION_SUBMITTED' as const,
      { datasource: 'billing', change_set: 'add-invoice-index', environment: 'staging' },
      /schema change add-invoice-index → staging is awaiting your review/,
      '/request-groups/reviews',
    ],
    [
      'SCHEMA_CHANGE_PROMOTION_APPLIED' as const,
      { datasource: 'billing', change_set: 'add-invoice-index', environment: 'staging' },
      /add-invoice-index was applied to staging/,
      '/request-groups',
    ],
    [
      'SCHEMA_CHANGE_PROMOTION_FAILED' as const,
      {
        datasource: 'billing',
        change_set: 'add-invoice-index',
        environment: 'staging',
        promotion_status: 'FAILED' as const,
      },
      /add-invoice-index failed on staging/,
      '/request-groups',
    ],
    [
      'SCHEMA_CHANGE_PROMOTION_FAILED' as const,
      {
        datasource: 'billing',
        change_set: 'add-invoice-index',
        environment: 'staging',
        promotion_status: 'PARTIALLY_APPLIED' as const,
      },
      /add-invoice-index was only partly applied to staging/,
      '/request-groups',
    ],
  ])('renders %s and routes into the request-group UI (#882)', async (
    eventType,
    payload,
    expected,
    expectedRoute,
  ) => {
    fetchUnreadCountMock.mockResolvedValue({ count: 1 });
    markNotificationReadMock.mockResolvedValue(undefined);
    listNotificationsMock.mockResolvedValue(
      page([
        {
          id: 'sc1',
          event_type: eventType,
          query_request_id: null,
          api_request_id: null,
          deployment_request_id: null,
          schema_change_promotion_id: 'scp-1',
          payload,
          read: false,
          created_at: new Date().toISOString(),
          read_at: null,
        },
      ]),
    );

    render(wrap(<NotificationBell />));
    fireEvent.click(screen.getByLabelText(BELL));
    const text = await screen.findByText(expected);
    fireEvent.click(rowOf(text));

    await waitFor(() => expect(markNotificationReadMock).toHaveBeenCalledWith('sc1'));
    expect(navigateMock).toHaveBeenCalledWith(expectedRoute);
  });

  it('renders drift with a pluralised count and opens the drift page (#882, #883)', async () => {
    fetchUnreadCountMock.mockResolvedValue({ count: 2 });
    markNotificationReadMock.mockResolvedValue(undefined);
    listNotificationsMock.mockResolvedValue(
      page([
        {
          id: 'drift-many',
          event_type: 'SCHEMA_DRIFT_DETECTED',
          query_request_id: null,
          api_request_id: null,
          deployment_request_id: null,
          payload: { datasource: 'billing', environment: 'prod', new_finding_count: 3 },
          read: false,
          created_at: new Date().toISOString(),
          read_at: null,
        },
        {
          id: 'drift-one',
          event_type: 'SCHEMA_DRIFT_DETECTED',
          query_request_id: null,
          api_request_id: null,
          deployment_request_id: null,
          payload: { datasource: 'billing', environment: 'staging', new_finding_count: 1 },
          read: false,
          created_at: new Date().toISOString(),
          read_at: null,
        },
      ]),
    );

    render(wrap(<NotificationBell />));
    fireEvent.click(screen.getByLabelText(BELL));
    await screen.findByText('1 new schema drift finding on billing / staging');
    const text = await screen.findByText('3 new schema drift findings on billing / prod');
    fireEvent.click(rowOf(text));

    await waitFor(() => expect(markNotificationReadMock).toHaveBeenCalledWith('drift-many'));
    expect(navigateMock).toHaveBeenCalledWith('/schema-drift');
  });

  it.each([
    [
      'DATA_BUDGET_THRESHOLD_REACHED' as const,
      { datasource: 'warehouse', datasource_id: 'ds-1', budget: 'daily-reads', used_percent: 80 },
      'You have used 80% of your data budget daily-reads on warehouse',
    ],
    [
      'DATA_BUDGET_EXHAUSTED' as const,
      {
        datasource: 'warehouse',
        datasource_id: 'ds-1',
        budget: 'daily-reads',
        used_percent: 100,
        submitter: 'ana@example.com',
        submitter_name: 'Ana',
      },
      'Data budget daily-reads for Ana on warehouse is used up',
    ],
  ])('renders %s and opens the query editor (#942)', async (eventType, payload, expected) => {
    fetchUnreadCountMock.mockResolvedValue({ count: 1 });
    markNotificationReadMock.mockResolvedValue(undefined);
    listNotificationsMock.mockResolvedValue(
      page([
        {
          id: 'budget1',
          event_type: eventType,
          query_request_id: null,
          api_request_id: null,
          deployment_request_id: null,
          payload,
          read: false,
          created_at: new Date().toISOString(),
          read_at: null,
        },
      ]),
    );

    render(wrap(<NotificationBell />));
    fireEvent.click(screen.getByLabelText(BELL));
    const text = await screen.findByText(expected);
    fireEvent.click(rowOf(text));

    await waitFor(() => expect(markNotificationReadMock).toHaveBeenCalledWith('budget1'));
    expect(navigateMock).toHaveBeenCalledWith('/editor');
  });

  it.each([
    [
      'API_CONNECTOR_OAUTH2_TOKEN_FAILED' as const,
      { datasource: 'Stripe', connector_id: 'c-1' },
      'OAuth2 token keeps failing on API connector Stripe',
      '/api-connectors/c-1/settings',
    ],
    [
      'API_CONNECTOR_DRIFT' as const,
      { datasource: 'Stripe', connector_id: 'c-1', detail: '4' },
      '4 schema drift findings on API connector Stripe',
      '/api-connectors/c-1/settings?tab=drift',
    ],
    [
      'API_CONNECTOR_DRIFT' as const,
      { datasource: 'Stripe', connector_id: 'c-1', detail: '1' },
      '1 schema drift finding on API connector Stripe',
      '/api-connectors/c-1/settings?tab=drift',
    ],
    [
      'API_CONNECTOR_DRIFT' as const,
      { datasource: 'Stripe', connector_id: 'c-1', detail: '2', auto_accepted: true },
      'New read operations on API connector Stripe were auto-accepted into its catalog',
      '/api-connectors/c-1/settings?tab=drift',
    ],
    [
      'API_CONNECTOR_UNHEALTHY' as const,
      { datasource: 'Stripe', connector_id: 'c-1', detail: 'Connection refused' },
      'API connector Stripe is unhealthy',
      '/api-connectors/c-1/settings',
    ],
    [
      'API_CONNECTOR_BUDGET_EXCEEDED' as const,
      { datasource: 'Stripe', connector_id: 'c-1', detail: '12.5 / 10' },
      'API connector Stripe reached its monthly budget (12.5 / 10)',
      '/api-connectors/c-1/settings',
    ],
    [
      'API_CONNECTOR_SECRET_STALE' as const,
      { datasource: 'Stripe', connector_id: 'c-1', detail: '2026-01-02' },
      'API connector Stripe has credentials that are due for rotation (last rotated 2026-01-02)',
      '/api-connectors/c-1/settings',
    ],
    [
      'API_CONNECTOR_SECRET_STALE' as const,
      { datasource: 'Stripe', connector_id: 'c-1' },
      'API connector Stripe has credentials that are due for rotation (last rotated —)',
      '/api-connectors/c-1/settings',
    ],
  ])(
    'renders %s with a label and opens the connector settings (#895)',
    async (eventType, payload, expected, expectedRoute) => {
      fetchUnreadCountMock.mockResolvedValue({ count: 1 });
      markNotificationReadMock.mockResolvedValue(undefined);
      listNotificationsMock.mockResolvedValue(
        page([
          {
            id: 'conn1',
            event_type: eventType,
            query_request_id: null,
            api_request_id: null,
            deployment_request_id: null,
            payload,
            read: false,
            created_at: new Date().toISOString(),
            read_at: null,
          },
        ]),
      );

      render(wrap(<NotificationBell />));
      fireEvent.click(screen.getByLabelText(BELL));
      const text = await screen.findByText(expected);
      expect(screen.queryByText('New notification')).toBeNull();
      fireEvent.click(rowOf(text));

      await waitFor(() => expect(markNotificationReadMock).toHaveBeenCalledWith('conn1'));
      expect(navigateMock).toHaveBeenCalledWith(expectedRoute);
    },
  );

  it('falls back to the connector list when a connector event has no id (#895)', () => {
    expect(
      routeForNotification({
        id: 'conn2',
        event_type: 'API_CONNECTOR_UNHEALTHY',
        query_request_id: null,
        api_request_id: null,
        deployment_request_id: null,
        payload: { datasource: 'Stripe' },
        read: false,
        created_at: new Date().toISOString(),
        read_at: null,
      }),
    ).toBe('/api-connectors');
  });

  it('routes a plain FAILED outcome to the deployment, not the rollback worklist', async () => {
    // A rollback review only exists for ROLLED_BACK; a FAILED deploy would never appear there.
    fetchUnreadCountMock.mockResolvedValue({ count: 1 });
    markNotificationReadMock.mockResolvedValue(undefined);
    listNotificationsMock.mockResolvedValue(
      page([
        {
          id: 'dep-failed',
          event_type: 'DEPLOYMENT_OUTCOME_FAILED',
          query_request_id: null,
          api_request_id: null,
          deployment_request_id: 'dr-9',
          payload: { datasource: 'payments-pipeline', outcome: 'FAILED' },
          read: false,
          created_at: new Date().toISOString(),
          read_at: null,
        },
      ]),
    );

    render(wrap(<NotificationBell />));
    fireEvent.click(screen.getByLabelText(BELL));
    const text = await screen.findByText(/reported failed/);
    fireEvent.click(rowOf(text));

    await waitFor(() => expect(navigateMock).toHaveBeenCalledWith('/deployments/dr-9'));
  });

  it('renders the no-submitter deployment variants', async () => {
    fetchUnreadCountMock.mockResolvedValue({ count: 2 });
    listNotificationsMock.mockResolvedValue(
      page([
        {
          id: 'dep2',
          event_type: 'DEPLOYMENT_SUBMITTED',
          query_request_id: null,
          api_request_id: null,
          deployment_request_id: 'dr-2',
          payload: { datasource: 'payments-pipeline' },
          read: false,
          created_at: new Date().toISOString(),
          read_at: null,
        },
        {
          id: 'dep3',
          event_type: 'DEPLOYMENT_BREAK_GLASS_EXECUTED',
          query_request_id: null,
          api_request_id: null,
          deployment_request_id: 'dr-3',
          payload: { datasource: 'payments-pipeline' },
          read: false,
          created_at: new Date().toISOString(),
          read_at: null,
        },
      ]),
    );

    render(wrap(<NotificationBell />));
    fireEvent.click(screen.getByLabelText(BELL));
    await waitFor(() => {
      expect(
        screen.getByText('New deployment awaiting review on payments-pipeline'),
      ).toBeInTheDocument();
      expect(
        screen.getByText('A break-glass deployment was released on payments-pipeline'),
      ).toBeInTheDocument();
    });
  });

  describe('keyboard and screen readers', () => {
    afterEach(async () => {
      await i18n.changeLanguage('en');
    });

    it('renders the inbox as a list of buttons, not a menu', async () => {
      const { rows } = await openBell([notification({ id: 'alpha' }), notification({ id: 'beta' })]);
      const [first] = rows;
      if (!first) throw new Error('no rows');

      expect(document.querySelector('[role="menu"], [role="menuitem"]')).toBeNull();
      const list = first.item.parentElement;
      expect(list?.tagName).toBe('UL');
      expect(list).toHaveAttribute('role', 'list');
      expect(list?.children).toHaveLength(2);

      // The row's main area is a real button; the delete button is beside it, not inside it.
      expect(first.main.tagName).toBe('BUTTON');
      expect(first.main).toHaveAttribute('type', 'button');
      expect(first.remove.tagName).toBe('BUTTON');
      expect(first.main).not.toContainElement(first.remove);
      expect(first.main.parentElement).toBe(first.item);
      expect(first.remove.parentElement).toBe(first.item);
    });

    it('says on the bell whether the panel is open and which element it is', async () => {
      fetchUnreadCountMock.mockResolvedValue({ count: 1 });
      listNotificationsMock.mockResolvedValue(page([notification({ id: 'alpha' })]));
      render(wrap(<NotificationBell />));
      const bell = screen.getByLabelText(BELL);
      expect(bell).toHaveAttribute('aria-expanded', 'false');
      expect(bell).not.toHaveAttribute('aria-controls');

      fireEvent.click(bell);
      const row = rowOf(await screen.findByText(/on alpha /));
      expect(bell).toHaveAttribute('aria-expanded', 'true');
      const panel = document.getElementById(bell.getAttribute('aria-controls') ?? '');
      expect(panel).toContainElement(row);

      fireEvent.click(bell);
      expect(bell).toHaveAttribute('aria-expanded', 'false');
      expect(bell).not.toHaveAttribute('aria-controls');
    });

    it('puts the panel after the bell, so Tab reaches each row and then its delete button', async () => {
      const { bell, rows } = await openBell([
        notification({ id: 'alpha' }),
        notification({ id: 'beta', read: true }),
      ]);
      const stops = tabStops(bell);
      expect(stopNames(stops)).toEqual([
        'Notifications, 1 unread',
        'Mark all as read',
        'Delete all',
        expect.stringContaining('on alpha '),
        'Delete notification',
        expect.stringContaining('on beta '),
        'Delete notification',
      ]);
      expect(stops[3]).toBe(rows[0]?.main);
      expect(stops[5]).toBe(rows[1]?.main);
      // The scrolling panel can take focus from a click, but is no stop of its own.
      expect(document.getElementById(bell.getAttribute('aria-controls') ?? '')).toHaveAttribute(
        'tabindex',
        '-1',
      );
    });

    it('keeps the panel open when Tab is pressed on the bell or inside the panel', async () => {
      const { bell, rows } = await openBell([notification({ id: 'alpha' })]);
      const [row] = rows;
      if (!row) throw new Error('no rows');

      fireEvent.keyDown(bell, TAB);
      fireEvent.keyDown(row.main, TAB);
      fireEvent.keyDown(row.remove, { ...TAB, shiftKey: true });
      expect(bell).toHaveAttribute('aria-expanded', 'true');
    });

    it('would lose the panel to a Tab that Ant Design sees', async () => {
      // Why Tab is kept from the Dropdown: its own handler reads Tab as leaving a menu. This pins
      // that behaviour, so an Ant Design upgrade that changes it fails here and the Tab branch of
      // the component's onKeyDown gets another look.
      const { bell } = await openBell([notification({ id: 'alpha' })]);

      fireEvent.keyDown(document.body, TAB); // Its first Tab moves the focus into the popup,
      expect(bell).toHaveAttribute('aria-expanded', 'true');
      fireEvent.keyDown(document.body, TAB); // and the next one closes the popup.
      expect(bell).toHaveAttribute('aria-expanded', 'false');
    });

    it('closes on Escape and returns the focus to the bell', async () => {
      const { bell, rows } = await openBell([notification({ id: 'alpha' })]);
      const [row] = rows;
      if (!row) throw new Error('no rows');
      act(() => row.main.focus());

      fireEvent.keyDown(row.main, ESCAPE);

      expect(bell).toHaveAttribute('aria-expanded', 'false');
      expect(bell).toHaveFocus();
      expect(navigateMock).not.toHaveBeenCalled();
    });

    it.each([
      ['Enter', 'Enter'],
      ['Space', ' '],
    ] as const)('opens a row with %s', async (_name, key) => {
      const { bell, rows } = await openBell([notification({ id: 'alpha' })]);
      const [row] = rows;
      if (!row) throw new Error('no rows');

      press(row.main, key);

      await waitFor(() => expect(markNotificationReadMock).toHaveBeenCalledWith('alpha'));
      expect(navigateMock).toHaveBeenCalledWith('/queries/q-alpha');
      expect(bell).toHaveAttribute('aria-expanded', 'false');
      expect(bell).toHaveFocus();
    });

    it('does not mark an already read row again when it is opened', async () => {
      const { rows } = await openBell([notification({ id: 'alpha', read: true })]);
      const [row] = rows;
      if (!row) throw new Error('no rows');

      press(row.main, 'Enter');
      await settle();

      expect(navigateMock).toHaveBeenCalledWith('/queries/q-alpha');
      expect(markNotificationReadMock).not.toHaveBeenCalled();
    });

    it.each([
      ['unread', false, 1],
      ['read', true, 0],
    ] as const)(
      'keeps a row with no page to open a button that only closes the panel (%s)',
      async (_state, read, markReadCalls) => {
        const { bell, rows } = await openBell([noTarget({ id: 'alpha', read })]);
        const [row] = rows;
        if (!row) throw new Error('no rows');
        expect(routeForNotification(noTarget({ id: 'alpha', read }))).toBeNull();
        expect(row.main.tagName).toBe('BUTTON');

        press(row.main, 'Enter');
        await settle();

        expect(markNotificationReadMock).toHaveBeenCalledTimes(markReadCalls);
        expect(navigateMock).not.toHaveBeenCalled();
        expect(bell).toHaveAttribute('aria-expanded', 'false');
        expect(bell).toHaveFocus();
      },
    );

    it.each([
      ['Enter', 'Enter'],
      ['Space', ' '],
    ] as const)('deletes with %s on the delete button without opening the row', async (_name, key) => {
      const { bell, rows } = await openBell([notification({ id: 'alpha' }), notification({ id: 'beta' })]);
      const [first, second] = rows;
      if (!first || !second) throw new Error('no rows');

      press(first.remove, key);

      await waitFor(() => expect(deleteNotificationMock).toHaveBeenCalledWith('alpha'));
      expect(navigateMock).not.toHaveBeenCalled();
      expect(markNotificationReadMock).not.toHaveBeenCalled();
      expect(bell).toHaveAttribute('aria-expanded', 'true');
      // The deleted row's focus goes to the row that takes its place.
      expect(second.main).toHaveFocus();
    });

    it('moves the focus to the row above when the last row is deleted', async () => {
      const { rows } = await openBell([notification({ id: 'alpha' }), notification({ id: 'beta' })]);
      const [first, second] = rows;
      if (!first || !second) throw new Error('no rows');

      press(second.remove, 'Enter');
      expect(first.main).toHaveFocus();
    });

    it('moves the focus to the bell when the only row is deleted', async () => {
      const { bell, rows } = await openBell([notification({ id: 'alpha' })]);
      const [row] = rows;
      if (!row) throw new Error('no rows');

      press(row.remove, 'Enter');

      await waitFor(() => expect(deleteNotificationMock).toHaveBeenCalledWith('alpha'));
      expect(bell).toHaveFocus();
      expect(bell).toHaveAttribute('aria-expanded', 'true');
    });

    it('hands the focus to the bell when "Mark all as read" is used', async () => {
      markAllReadMock.mockResolvedValue(undefined);
      const { bell } = await openBell([notification({ id: 'alpha' })]);

      press(screen.getByRole('button', { name: 'Mark all as read' }), 'Enter');

      await waitFor(() => expect(markAllReadMock).toHaveBeenCalledTimes(1));
      expect(bell).toHaveFocus();
      expect(bell).toHaveAttribute('aria-expanded', 'true');
    });

    it('puts the delete-all confirmation right after its button in the Tab order', async () => {
      const { bell } = await openBell([notification({ id: 'alpha', read: true })]);
      const trigger = screen.getByRole('button', { name: 'Delete all' });

      press(trigger, 'Enter');
      await screen.findByText(CONFIRM_QUESTION);

      expect(stopNames(tabStops(bell))).toEqual([
        'Notifications',
        'Delete all',
        'Cancel',
        'Delete all',
        expect.stringContaining('on alpha '),
        'Delete notification',
      ]);
      expect(tabStops(bell)[1]).toBe(trigger);
    });

    it('hands the focus to the bell when the delete-all confirmation is confirmed', async () => {
      deleteAllNotificationsMock.mockResolvedValue(undefined);
      const { bell } = await openBell([notification({ id: 'alpha' })]);
      const trigger = screen.getByRole('button', { name: 'Delete all' });

      press(trigger, 'Enter');
      await screen.findByText(CONFIRM_QUESTION);
      const confirm = screen.getAllByRole('button', { name: 'Delete all' }).at(-1);
      if (!confirm || confirm === trigger) throw new Error('confirm button not found');
      press(confirm, 'Enter');

      await waitFor(() => expect(deleteAllNotificationsMock).toHaveBeenCalledTimes(1));
      expect(bell).toHaveFocus();
    });

    it('returns the focus to "Delete all" when its confirmation is cancelled', async () => {
      const { bell } = await openBell([notification({ id: 'alpha' })]);
      const trigger = screen.getByRole('button', { name: 'Delete all' });

      press(trigger, 'Enter');
      const question = await screen.findByText(CONFIRM_QUESTION);
      await waitFor(() => expect(question).toBeVisible());
      press(screen.getByRole('button', { name: 'Cancel' }), 'Enter');
      await settle();

      expect(trigger).toHaveFocus();
      expect(question).not.toBeVisible();
      expect(bell).toHaveAttribute('aria-expanded', 'true');
      expect(deleteAllNotificationsMock).not.toHaveBeenCalled();
    });

    it('closes the delete-all confirmation with the panel, and does not bring it back', async () => {
      const { bell, rows } = await openBell([notification({ id: 'alpha', read: true })]);
      const [row] = rows;
      if (!row) throw new Error('no rows');

      press(screen.getByRole('button', { name: 'Delete all' }), 'Enter');
      const question = await screen.findByText(CONFIRM_QUESTION);
      await waitFor(() => expect(question).toBeVisible());

      // The panel closes under the open confirmation, here because a row is opened.
      press(row.main, 'Enter');
      expect(bell).toHaveAttribute('aria-expanded', 'false');
      await waitFor(() => expect(row.main).not.toBeVisible());

      fireEvent.click(bell);
      await waitFor(() => expect(row.main).toBeVisible());
      expect(question).not.toBeVisible();
    });

    it('closes a cancelled confirmation at once, without a fade', async () => {
      // Motion on, as in the app: in jsdom a fade never ends.
      fetchUnreadCountMock.mockResolvedValue({ count: 0 });
      listNotificationsMock.mockResolvedValue(page([notification({ id: 'alpha', read: true })]));
      render(wrap(<NotificationBell />));
      fireEvent.click(screen.getByLabelText(BELL));
      await screen.findByText(/on alpha /);

      fireEvent.click(screen.getByRole('button', { name: 'Delete all' }));
      const popup = (await screen.findByText(CONFIRM_QUESTION)).closest('.ant-popconfirm');
      expect(popup).not.toHaveClass('ant-popover-hidden');

      fireEvent.click(screen.getByRole('button', { name: 'Cancel' }));
      // Still in the document, and no longer a place Tab can stop.
      expect(popup).toBeInTheDocument();
      expect(popup).toHaveClass('ant-popover-hidden');
    });

    it('hides a closed panel at once, while Ant Design is still fading it out', async () => {
      // Motion on, as in the app: until the fade ends the panel's controls would still be Tab stops.
      fetchUnreadCountMock.mockResolvedValue({ count: 1 });
      listNotificationsMock.mockResolvedValue(page([notification({ id: 'alpha' })]));
      render(wrap(<NotificationBell />));
      const bell = screen.getByLabelText(BELL);
      fireEvent.click(bell);
      const row = rowOf(await screen.findByText(/on alpha /));
      const popup = row.closest('.ant-dropdown');
      expect(popup).not.toHaveStyle({ visibility: 'hidden' });

      fireEvent.keyDown(row, ESCAPE);
      expect(bell).toHaveAttribute('aria-expanded', 'false');
      expect(popup).toBeInTheDocument();
      expect(popup).toHaveStyle({ visibility: 'hidden' });

      fireEvent.click(bell);
      expect(popup).not.toHaveStyle({ visibility: 'hidden' });
    });

    it('ignores a held Enter, so the repeat does not press what just took the focus', async () => {
      const { bell, rows } = await openBell([notification({ id: 'alpha' }), notification({ id: 'beta' })]);
      const [first, second] = rows;
      if (!first || !second) throw new Error('no rows');

      // The first keydown deletes and moves the focus to the next row; the repeats land there.
      press(first.remove, 'Enter');
      expect(second.main).toHaveFocus();
      const repeatOnRow = fireEvent.keyDown(second.main, { key: 'Enter', repeat: true });
      // Cancelled, so the browser clicks nothing.
      expect(repeatOnRow).toBe(false);

      // The same after a row is opened: the repeats land on the bell.
      press(second.main, 'Enter');
      expect(bell).toHaveFocus();
      expect(fireEvent.keyDown(bell, { key: 'Enter', repeat: true })).toBe(false);

      // A first press is never cancelled, and neither is Space, which acts on keyup.
      expect(fireEvent.keyDown(bell, { key: 'Enter' })).toBe(true);
      expect(fireEvent.keyDown(bell, { key: ' ', repeat: true })).toBe(true);
    });

    it('closes when the focus moves to a control outside the bell and its panel', async () => {
      const { bell, rows } = await openBell(
        [notification({ id: 'alpha' })],
        <button type="button">Elsewhere</button>,
      );
      const [row] = rows;
      if (!row) throw new Error('no rows');

      // From one control of the panel to another, and to nowhere at all: still open.
      act(() => row.main.focus());
      act(() => row.remove.focus());
      fireEvent.blur(row.remove);
      expect(bell).toHaveAttribute('aria-expanded', 'true');

      act(() => screen.getByRole('button', { name: 'Elsewhere' }).focus());
      expect(bell).toHaveAttribute('aria-expanded', 'false');
    });

    it('names an unread row as unread and leaves the dot to sighted users', async () => {
      const { rows } = await openBell([
        notification({ id: 'alpha' }),
        notification({ id: 'beta', read: true }),
      ]);
      const [unread, read] = rows;
      if (!unread || !read) throw new Error('no rows');

      expect(unread.main).toHaveAccessibleName('Unread Your query on alpha was approved 3 hours ago');
      expect(read.main).toHaveAccessibleName('Your query on beta was approved 3 hours ago');
      expect(unread.main.querySelector('.af-notif-dot')).toHaveAttribute('aria-hidden', 'true');
      expect(read.main.querySelector('.af-notif-dot')).toBeNull();
      expect(unread.remove).toHaveAccessibleName('Delete notification');
    });

    it.each(SUPPORTED_LANGUAGES)('has its own word for an unread row in %s', (lng) => {
      const label = i18n.getFixedT(lng)('notifications.unread');
      expect(label.trim()).not.toBe('');
      expect(label).not.toBe('notifications.unread');
      if (lng !== 'en') expect(label).not.toBe('Unread');
    });

    it('renders the unread word in the current language', async () => {
      await i18n.changeLanguage('de');
      fetchUnreadCountMock.mockResolvedValue({ count: 1 });
      listNotificationsMock.mockResolvedValue(page([notification({ id: 'alpha' })]));
      render(wrap(<NotificationBell />));
      fireEvent.click(screen.getByLabelText('Benachrichtigungen'));

      const row = rowOf(await screen.findByText(/alpha/));
      expect(within(row).getByText('Ungelesen')).toBeInTheDocument();
    });
  });
});
