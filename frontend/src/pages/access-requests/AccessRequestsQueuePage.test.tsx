import { describe, expect, it, vi, beforeEach } from 'vitest';
import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { App as AntdApp } from 'antd';
import { MemoryRouter } from 'react-router-dom';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import type { ReactNode } from 'react';
import '@/i18n';
import type { PendingAccessRequestItem } from '@/types/api';

const listPendingAccessRequests = vi.fn();
const approveAccessRequest = vi.fn();
const rejectAccessRequest = vi.fn();

vi.mock('@/api/accessRequests', () => ({
  listPendingAccessRequests: (...args: unknown[]) => listPendingAccessRequests(...args),
  approveAccessRequest: (...args: unknown[]) => approveAccessRequest(...args),
  rejectAccessRequest: (...args: unknown[]) => rejectAccessRequest(...args),
  accessRequestKeys: {
    all: ['access-requests'] as const,
    queue: () => ['access-requests', 'queue'] as const,
    queueFor: (filters: unknown) => ['access-requests', 'queue', filters] as const,
  },
}));

const { AccessRequestsQueuePage } = await import('./AccessRequestsQueuePage');

function wrap(node: ReactNode) {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  return (
    <QueryClientProvider client={client}>
      <MemoryRouter>
        <AntdApp>{node}</AntdApp>
      </MemoryRouter>
    </QueryClientProvider>
  );
}

function pending(overrides: Partial<PendingAccessRequestItem>): PendingAccessRequestItem {
  return {
    id: 'req-1',
    resource_kind: 'DATASOURCE',
    datasource: { id: 'ds-1', name: 'analytics' },
    connector: null,
    requested_by: { id: 'u-1', email: 'analyst@x.io' },
    can_read: true,
    can_write: false,
    can_ddl: false,
    allowed_schemas: null,
    allowed_tables: null,
    allowed_operations: null,
    requested_duration: 'PT4H',
    justification: 'need it',
    pre_approve_queries: false,
    current_stage: 0,
    created_at: '2026-07-14T10:00:00Z',
    ...overrides,
  };
}

describe('AccessRequestsQueuePage — mixed resource kinds (AF-567)', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    listPendingAccessRequests.mockResolvedValue({
      content: [
        pending({}),
        pending({
          id: 'req-2',
          resource_kind: 'API_CONNECTOR',
          datasource: null,
          connector: { id: 'conn-1', name: 'billing-api' },
          allowed_operations: ['getPets'],
        }),
      ],
      page: 0,
      size: 50,
      total_elements: 2,
      total_pages: 1,
    });
  });

  it('renders both kinds with a kind tag and the resource name', async () => {
    render(wrap(<AccessRequestsQueuePage />));

    expect(await screen.findByText('analytics')).toBeInTheDocument();
    expect(screen.getByText('billing-api')).toBeInTheDocument();
    const table = screen.getByRole('table');
    expect(table).toHaveTextContent('API Connection');
    expect(table).toHaveTextContent('Datasource');
    expect(table).toHaveTextContent('Operations');
    expect(screen.getByText('getPets')).toBeInTheDocument();
  });

  it('approves a connector request from the queue', async () => {
    approveAccessRequest.mockResolvedValue({
      access_request_id: 'req-2',
      decision_id: 'd-1',
      decision: 'APPROVED',
      resulting_status: 'APPROVED',
      idempotent_replay: false,
    });

    render(wrap(<AccessRequestsQueuePage />));
    await screen.findByText('billing-api');

    const approveButtons = screen.getAllByRole('button', { name: /Approve/ });
    fireEvent.click(approveButtons[1]!);

    await waitFor(() => expect(approveAccessRequest).toHaveBeenCalled());
    expect(approveAccessRequest.mock.calls[0]?.[0]).toBe('req-2');
  });
});

describe('AccessRequestsQueuePage — requested schemas and tables', () => {
  beforeEach(() => {
    vi.clearAllMocks();
  });

  function queueOf(...items: PendingAccessRequestItem[]) {
    listPendingAccessRequests.mockResolvedValue({
      content: items,
      page: 0,
      size: 50,
      total_elements: items.length,
      total_pages: 1,
    });
    render(wrap(<AccessRequestsQueuePage />));
  }

  it.each([
    ['null', null],
    ['empty', []],
    ['missing', undefined],
  ])('says the whole database is requested when both lists are %s', async (_label, value) => {
    const scope = value as string[] | null;
    queueOf(pending({ allowed_schemas: scope, allowed_tables: scope }));

    expect(await screen.findByText('All tables')).toBeInTheDocument();
    expect(screen.queryByText('Tables')).not.toBeInTheDocument();
  });

  it('names a single requested table', async () => {
    queueOf(pending({ allowed_tables: ['public.users'] }));

    expect(await screen.findByText('public.users')).toBeInTheDocument();
    expect(screen.getByText('Tables')).toBeInTheDocument();
    expect(screen.queryByText('All tables')).not.toBeInTheDocument();
    expect(screen.queryByText('Schemas (all tables)')).not.toBeInTheDocument();
  });

  it('lists schemas and tables separately when both are requested', async () => {
    queueOf(pending({ allowed_schemas: ['sales'], allowed_tables: ['public.users'] }));

    expect(await screen.findByText('Schemas (all tables)')).toBeInTheDocument();
    expect(screen.getByText('sales')).toBeInTheDocument();
    expect(screen.getByText('public.users')).toBeInTheDocument();
  });

  it('expands and collapses a long list', async () => {
    queueOf(pending({ allowed_tables: ['t1', 't2', 't3', 't4', 't5'] }));

    const more = await screen.findByRole('button', { name: '+2 more' });
    expect(more).toHaveAttribute('aria-expanded', 'false');
    expect(screen.queryByText('t4')).not.toBeInTheDocument();

    fireEvent.click(more);
    expect(screen.getByText('t5')).toBeInTheDocument();

    fireEvent.click(screen.getByRole('button', { name: 'Show less' }));
    expect(screen.queryByText('t4')).not.toBeInTheDocument();
  });

  it('keeps focus on the toggle when the list expands and collapses', async () => {
    const user = userEvent.setup();
    queueOf(pending({ allowed_tables: ['t1', 't2', 't3', 't4', 't5'] }));

    const toggle = await screen.findByRole('button', { name: '+2 more' });
    await user.click(toggle);
    expect(screen.getByRole('button', { name: 'Show less' })).toBe(toggle);
    expect(document.activeElement).toBe(toggle);

    await user.keyboard('{Enter}');
    expect(screen.getByRole('button', { name: '+2 more' })).toBe(toggle);
    expect(document.activeElement).toBe(toggle);
  });

  it('names the operations of a connector request behind the same toggle', async () => {
    const user = userEvent.setup();
    queueOf(
      pending({
        resource_kind: 'API_CONNECTOR',
        datasource: null,
        connector: { id: 'conn-1', name: 'billing-api' },
        allowed_operations: ['listA', 'listB', 'listC', 'listD'],
      }),
    );

    expect(await screen.findByText('listA')).toBeInTheDocument();
    expect(screen.queryByText('listD')).not.toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: '+1 more' }));
    expect(screen.getByText('listD')).toBeInTheDocument();
  });

  it('shows no table scope for a connector request', async () => {
    queueOf(
      pending({
        resource_kind: 'API_CONNECTOR',
        datasource: null,
        connector: { id: 'conn-1', name: 'billing-api' },
      }),
    );

    expect(await screen.findByText('billing-api')).toBeInTheDocument();
    expect(screen.queryByText('All tables')).not.toBeInTheDocument();
  });
});
