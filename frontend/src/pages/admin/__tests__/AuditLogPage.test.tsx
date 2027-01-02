import { beforeEach, describe, expect, it, vi } from 'vitest';
import { act, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { App as AntdApp } from 'antd';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import type { ReactNode } from 'react';
import '@/i18n';
import { usePreferencesStore } from '@/store/preferencesStore';
import type { AuditEvent, SavedView } from '@/types/api';

const AGENT = '11111111-1111-4111-8111-111111111111';
const ALICE = '22222222-2222-4222-8222-222222222222';

const listAuditEvents = vi.fn();

vi.mock('@/api/admin', async () => {
  const actual = await vi.importActual<typeof import('@/api/admin')>('@/api/admin');
  return { ...actual, listAuditEvents: (...args: unknown[]) => listAuditEvents(...args) };
});

const { listSavedViewsMock } = vi.hoisted(() => ({
  listSavedViewsMock: vi.fn(() => Promise.resolve([] as SavedView[])),
}));
vi.mock('@/api/savedViews', async () => ({
  ...(await vi.importActual<typeof import('@/api/savedViews')>('@/api/savedViews')),
  listSavedViews: listSavedViewsMock,
}));

const { AuditLogPage } = await import('../AuditLogPage');

function event(partial: Partial<AuditEvent>): AuditEvent {
  return {
    id: 'a-1',
    organization_id: 'org-1',
    actor_id: 'sa-1',
    actor_email: 'ci-bot@example.com',
    actor_display_name: 'CI bot',
    action: 'QUERY_SUBMITTED',
    resource_type: 'query_request',
    resource_id: 'q-1',
    metadata: {},
    ip_address: null,
    user_agent: null,
    created_at: '2026-09-16T08:11:02Z',
    ...partial,
  };
}

function wrap(node: ReactNode, entry = '/admin/audit-log') {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  return (
    <QueryClientProvider client={client}>
      <MemoryRouter initialEntries={[entry]}>
        <AntdApp>
          <Routes>
            <Route path="/admin/audit-log" element={node} />
          </Routes>
        </AntdApp>
      </MemoryRouter>
    </QueryClientProvider>
  );
}

describe('AuditLogPage — on-behalf-of attribution (#874, #875)', () => {
  beforeEach(() => {
    listAuditEvents.mockReset();
    listAuditEvents.mockResolvedValue({
      content: [
        event({
          on_behalf_of_email: 'alice@example.com',
          metadata: {
            on_behalf_of_user_id: 'u-alice',
            service_account: true,
            api_key_id: 'k-1',
            application_name: 'reporting-service',
            application_name_source: 'header',
          },
        }),
        event({ id: 'a-2', actor_id: 'u-bob', actor_email: 'bob@example.com', actor_display_name: 'Bob' }),
      ],
      page: 0,
      size: 50,
      total_elements: 2,
      total_pages: 1,
    });
  });

  it('renders the chip beside the actor only on attributed rows', async () => {
    render(wrap(<AuditLogPage />));

    const botRow = (await screen.findByText('CI bot')).closest('tr');
    expect(within(botRow!).getByTestId('on-behalf-of-tag')).toHaveTextContent('on behalf of alice@example.com');
    expect(within(botRow!).getByText('via service account')).toBeInTheDocument();
    const bobRow = screen.getByText('Bob').closest('tr');
    expect(within(bobRow!).queryByTestId('on-behalf-of-tag')).not.toBeInTheDocument();
  });

  it('seeds the actor and on-behalf-of filters from the URL and sends them to the API', async () => {
    render(wrap(<AuditLogPage />, `/admin/audit-log?actor_id=${AGENT}&on_behalf_of_user_id=${ALICE}`));

    await screen.findByText('CI bot');
    expect(listAuditEvents).toHaveBeenCalledWith(
      expect.objectContaining({ actor_id: AGENT, on_behalf_of_user_id: ALICE }),
    );
  });

  it('shows the calling application with an untrusted marker for a header source (#938)', async () => {
    render(wrap(<AuditLogPage />));

    const botRow = (await screen.findByText('CI bot')).closest('tr');
    expect(within(botRow!).getByTestId('audit-application-a-1')).toHaveTextContent('reporting-service');
    expect(within(botRow!).getByTestId('audit-application-a-1-untrusted')).toBeInTheDocument();
    const bobRow = screen.getByText('Bob').closest('tr');
    expect(within(bobRow!).queryByText('reporting-service')).not.toBeInTheDocument();
  });

  it('shows the application in the detail drawer, or a dash when the row has none', async () => {
    render(wrap(<AuditLogPage />));

    fireEvent.click((await screen.findByText('CI bot')).closest('tr')!);
    expect(await screen.findByTestId('audit-detail-application')).toHaveTextContent('reporting-service');
    expect(screen.getByTestId('audit-detail-application-untrusted')).toBeInTheDocument();
  });

  it('seeds and applies the application filter', async () => {
    render(wrap(<AuditLogPage />, '/admin/audit-log?application_name=etl'));
    await screen.findByText('CI bot');
    expect(listAuditEvents).toHaveBeenCalledWith(expect.objectContaining({ application_name: 'etl' }));

    fireEvent.change(screen.getByLabelText('Filter by application'), {
      target: { value: ' billing ' },
    });

    await waitFor(() =>
      expect(listAuditEvents).toHaveBeenLastCalledWith(
        expect.objectContaining({ application_name: 'billing', page: 0 }),
      ),
    );
  });

  it('applies a typed on-behalf-of filter', async () => {
    render(wrap(<AuditLogPage />));
    await screen.findByText('CI bot');

    fireEvent.change(screen.getByLabelText('On behalf of (user id)'), { target: { value: ALICE } });

    await waitFor(() =>
      expect(listAuditEvents).toHaveBeenLastCalledWith(
        expect.objectContaining({ on_behalf_of_user_id: ALICE, page: 0 }),
      ),
    );
  });
});

describe('AuditLogPage — list state in the URL and columns (#1506)', () => {
  const page = (total = 100) => ({
    content: [event({})],
    page: 0,
    size: 20,
    total_elements: total,
    total_pages: Math.ceil(total / 20),
  });

  beforeEach(() => {
    usePreferencesStore.setState({ listColumns: {} });
    listAuditEvents.mockReset();
    listAuditEvents.mockResolvedValue(page());
  });

  it('restores every filter, the sort and the page', async () => {
    render(
      wrap(
        <AuditLogPage />,
        `/admin/audit-log?action=USER_LOGIN&resource_type=user&actor_id=${AGENT}` +
          `&on_behalf_of_user_id=${ALICE}&application_name=etl&resource_id=${AGENT}` +
          '&from=2026-05-01T10:00:00.000Z&to=2026-05-02T10:00:00.000Z&sort=createdAt,asc&page=3',
      ),
    );
    await screen.findByText('CI bot');
    expect(listAuditEvents.mock.calls).toEqual([
      [
        {
          action: 'USER_LOGIN',
          resource_type: 'user',
          actor_id: AGENT,
          on_behalf_of_user_id: ALICE,
          application_name: 'etl',
          resource_id: AGENT,
          from: '2026-05-01T10:00:00.000Z',
          to: '2026-05-02T10:00:00.000Z',
          sort: 'createdAt,asc',
          page: 3,
          size: 20,
        },
      ],
    ]);
    expect(screen.getByLabelText('Actor user id')).toHaveValue(AGENT);
  });

  it('opens unfiltered for malformed values', async () => {
    render(
      wrap(
        <AuditLogPage />,
        '/admin/audit-log?action=NOPE&resource_type=x&actor_id=sa-1&from=soon&sort=id,asc&page=x',
      ),
    );
    await screen.findByText('CI bot');
    expect(listAuditEvents).toHaveBeenCalledWith({ page: 0, size: 20, sort: 'createdAt,desc' });
  });

  it.each([
    'CHANGE_LEDGER_SETTINGS_UPDATED',
    'CHANGE_LEDGER_SETTINGS_UPDATE_REVERTED',
    'DATA_CHANGE_VALUES_READ',
    'DATA_CHANGE_VALUES_PURGED',
    'DATA_CHANGE_VALUES_PURGE_REVERTED',
  ])('filters by the change ledger action %s (#1689)', async (action) => {
    render(wrap(<AuditLogPage />, `/admin/audit-log?action=${action}`));
    await screen.findByText('CI bot');
    expect(listAuditEvents).toHaveBeenCalledWith(expect.objectContaining({ action }));
  });

  it('keeps a link by an action and a resource type of any module', async () => {
    render(
      wrap(
        <AuditLogPage />,
        '/admin/audit-log?action=ROUTING_POLICY_UPDATED&resource_type=routing_policy',
      ),
    );
    await screen.findByText('CI bot');
    expect(listAuditEvents).toHaveBeenCalledWith(
      expect.objectContaining({
        action: 'ROUTING_POLICY_UPDATED',
        resource_type: 'routing_policy',
      }),
    );
  });

  it('offers the change ledger settings action in the filter (#1689)', async () => {
    render(wrap(<AuditLogPage />));
    await screen.findByText('CI bot');
    const filter = screen.getByLabelText('Action');
    fireEvent.mouseDown(filter);
    fireEvent.change(filter, { target: { value: 'CHANGE_LEDGER_SETTINGS_UPDATED' } });
    fireEvent.click(await screen.findByTitle('CHANGE_LEDGER_SETTINGS_UPDATED'));
    await waitFor(() =>
      expect(listAuditEvents).toHaveBeenLastCalledWith(
        expect.objectContaining({ action: 'CHANGE_LEDGER_SETTINGS_UPDATED', page: 0 }),
      ),
    );
  });

  it('flags an id that is not one instead of sending it', async () => {
    render(wrap(<AuditLogPage />));
    await screen.findByText('CI bot');
    const actor = screen.getByLabelText('Actor user id');
    fireEvent.change(actor, { target: { value: 'sa-1' } });
    fireEvent.blur(actor);
    expect(actor).toHaveAttribute('aria-invalid', 'true');
    expect(actor).toHaveAccessibleDescription('Not a valid ID, so this filter is not applied');
    expect(listAuditEvents).toHaveBeenCalledTimes(1);
  });

  it('switches between newest and oldest from the When header and keeps the table mounted', async () => {
    const { container } = render(wrap(<AuditLogPage />, '/admin/audit-log?page=2'));
    await screen.findByText('CI bot');
    const header = container.querySelector('.ant-table-column-has-sorters')!;
    fireEvent.click(header);
    await waitFor(() =>
      expect(listAuditEvents).toHaveBeenLastCalledWith({ page: 0, size: 20, sort: 'createdAt,asc' }),
    );
    expect(header).toBeInTheDocument();
    fireEvent.click(header);
    await waitFor(() => expect(header).toHaveAttribute('aria-sort', 'descending'));
  });

  it('goes to the last page when the one in the URL is past the end', async () => {
    listAuditEvents.mockImplementation(({ page: p }: { page: number }) =>
      Promise.resolve(p > 1 ? { ...page(40), content: [] } : page(40)),
    );
    render(wrap(<AuditLogPage />, '/admin/audit-log?page=9'));
    await screen.findByText('CI bot');
    expect(listAuditEvents.mock.calls.map(([f]) => (f as { page: number }).page)).toEqual([9, 1]);
  });

  it('leaves out a hidden column but always shows When', async () => {
    const { container } = render(wrap(<AuditLogPage />));
    await screen.findByText('CI bot');
    const titles = () => container.querySelector('thead')!.textContent;
    expect(titles()).toContain('IP');
    act(() =>
      usePreferencesStore.getState().setHiddenColumns('audit_log', ['ip_address', 'created_at']),
    );
    expect(titles()).not.toContain('IP');
    expect(titles()).toContain('When');
  });

  describe('with a default view (#1507)', () => {
    beforeEach(() => {
      listSavedViewsMock.mockReset().mockResolvedValue([
        {
          id: 'v-1',
          list: 'audit_log',
          name: 'Sign-ins',
          is_default: true,
          state: { v: 1, filters: { action: 'USER_LOGIN' }, sort: 'createdAt,asc', hidden_columns: ['ip_address'] },
          created_at: '',
          updated_at: '',
        },
      ]);
    });

    it('opens a bare visit with it, after a skeleton rather than "no events"', async () => {
      const { container } = render(wrap(<AuditLogPage />));
      expect(container.querySelector('.ant-skeleton')).not.toBeNull();
      await screen.findByText('CI bot');
      expect(listAuditEvents.mock.calls).toEqual([
        [expect.objectContaining({ action: 'USER_LOGIN', sort: 'createdAt,asc' })],
      ]);
      expect(container.querySelector('thead')!.textContent).not.toContain('IP');
    });

    it('never overrides a link to one actor', async () => {
      render(wrap(<AuditLogPage />, `/admin/audit-log?actor_id=${AGENT}`));
      await screen.findByText('CI bot');
      expect(listAuditEvents.mock.calls).toEqual([
        [{ actor_id: AGENT, sort: 'createdAt,desc', page: 0, size: 20 }],
      ]);
    });
  });
});
