import { describe, expect, it, vi, beforeEach } from 'vitest';
import { act, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { App } from 'antd';
import { AxiosError, type AxiosResponse } from 'axios';
import '@/i18n';
import { useAuthStore } from '@/store/authStore';
import type { RequestGroup, RequestGroupItem } from '@/types/api';

const { getRequestGroupMock, approveRequestGroupMock } = vi.hoisted(() => ({
  getRequestGroupMock: vi.fn(),
  approveRequestGroupMock: vi.fn(),
}));

vi.mock('@/api/requestGroups', async () => {
  const actual = await vi.importActual<typeof import('@/api/requestGroups')>('@/api/requestGroups');
  return {
    ...actual,
    getRequestGroup: getRequestGroupMock,
    executeRequestGroup: vi.fn(),
    cancelRequestGroup: vi.fn(),
    approveRequestGroup: approveRequestGroupMock,
    rejectRequestGroup: vi.fn(),
  };
});

const RequestGroupDetailPage = (await import('./RequestGroupDetailPage')).default;

function item(overrides: Partial<RequestGroupItem> = {}): RequestGroupItem {
  return {
    id: 'i-1',
    sequence_order: 0,
    target_kind: 'QUERY',
    datasource_id: 'ds-1',
    datasource_name: 'prod-db',
    sql_text: 'SELECT * FROM users',
    query_type: 'SELECT',
    transactional: false,
    api_connector_id: null,
    api_connector_name: null,
    operation_id: null,
    verb: null,
    request_path: null,
    request_headers: null,
    query_params: null,
    body_type: null,
    request_content_type: null,
    request_body: null,
    form_fields: null,
    binary_filename: null,
    ai_analysis_id: null,
    ai_risk_level: 'MEDIUM',
    ai_risk_score: 40,
    ai_analysis: null,
    status: 'PENDING',
    response_status_code: null,
    rows_affected: null,
    error_message: null,
    duration_ms: null,
    executed_at: null,
    ...overrides,
  };
}

function group(items: RequestGroupItem[]): RequestGroup {
  return {
    id: 'g-1',
    organization_id: 'org-1',
    submitted_by_user_id: 'u-1',
    submitted_by_display_name: 'Dana',
    name: 'nightly bundle',
    description: null,
    status: 'PENDING_REVIEW',
    continue_on_error: false,
    scheduled_for: null,
    ai_risk_level: 'MEDIUM',
    ai_risk_score: 40,
    required_approvals: 1,
    current_review_stage: 1,
    error_message: null,
    execution_started_at: null,
    execution_completed_at: null,
    created_at: '2026-07-01T10:00:00Z',
    updated_at: '2026-07-01T10:00:00Z',
    items,
  };
}

function renderPage() {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  return render(
    <QueryClientProvider client={client}>
      <App>
        <MemoryRouter initialEntries={['/request-groups/g-1']}>
          <Routes>
            <Route path="/request-groups/:id" element={<RequestGroupDetailPage />} />
          </Routes>
        </MemoryRouter>
      </App>
    </QueryClientProvider>,
  );
}

function axiosError(status: number, data: unknown): AxiosError {
  const response = {
    data,
    status,
    statusText: '',
    headers: {},
    config: {} as never,
  } as AxiosResponse;
  return new AxiosError('Request failed', undefined, undefined, undefined, response);
}

describe('RequestGroupDetailPage', () => {
  beforeEach(() => {
    getRequestGroupMock.mockReset();
    approveRequestGroupMock.mockReset();
    useAuthStore.setState({
      user: {
        id: 'u-1',
        email: 'u@x.io',
        display_name: 'Dana',
        role: 'ANALYST',
        organization_id: 'org-1',
      } as never,
    });
  });

  it('renders member steps in sequence order with testids', async () => {
    getRequestGroupMock.mockResolvedValue(
      group([
        item({ id: 'i-2', sequence_order: 1, sql_text: 'SELECT 2' }),
        item({ id: 'i-1', sequence_order: 0, sql_text: 'SELECT 1' }),
      ]),
    );
    renderPage();

    await waitFor(() => {
      expect(screen.getByTestId('group-step-0')).toBeInTheDocument();
    });
    expect(screen.getByTestId('group-step-1')).toBeInTheDocument();
    expect(screen.getByText('nightly bundle')).toBeInTheDocument();
  });

  it('leaves PENDING_AI without a push (#580)', async () => {
    getRequestGroupMock.mockResolvedValueOnce({ ...group([item({})]), status: 'PENDING_AI' });
    getRequestGroupMock.mockResolvedValue(group([item({})]));
    vi.useFakeTimers({ shouldAdvanceTime: true });
    try {
      renderPage();
      await screen.findByText('nightly bundle');
      await act(() => vi.advanceTimersByTimeAsync(3_500));
      expect(getRequestGroupMock).toHaveBeenCalledTimes(2);
      await act(() => vi.advanceTimersByTimeAsync(3_500));
      expect(getRequestGroupMock).toHaveBeenCalledTimes(2);
    } finally {
      vi.useRealTimers();
    }
  });

  it('expanding a step surfaces its embedded AI analysis', async () => {
    getRequestGroupMock.mockResolvedValue(
      group([
        item({
          ai_analysis_id: 'a-1',
          ai_analysis: {
            id: 'a-1',
            risk_level: 'MEDIUM',
            risk_score: 40,
            summary: 'Reads all user rows.',
            issues: [],
            optimizations: [],
            missing_indexes_detected: false,
            affects_row_estimate: null,
            ai_provider: 'OPENAI',
            ai_model: 'gpt-4o',
            prompt_tokens: 12,
            completion_tokens: 7,
            failed: false,
            error_message: null,
          },
        }),
      ]),
    );
    renderPage();

    await waitFor(() => {
      expect(screen.getByTestId('group-step-0-toggle')).toBeInTheDocument();
    });
    fireEvent.click(screen.getByTestId('group-step-0-toggle'));

    expect(screen.getByTestId('group-step-0-ai')).toHaveTextContent('Reads all user rows.');
    expect(screen.getByTestId('group-step-0-body')).toHaveTextContent('SELECT * FROM users');
  });

  it('surfaces the backend detail when approving your own group fails', async () => {
    // Reviewer/admin sees the Approve button on a PENDING_REVIEW group (no client-side
    // self-approval gate); the server rejects self-approval with a localized detail.
    useAuthStore.setState({
      user: {
        id: 'u-1',
        email: 'u@x.io',
        display_name: 'Dana',
        role: 'ADMIN',
        organization_id: 'org-1',
      } as never,
    });
    getRequestGroupMock.mockResolvedValue(group([item()]));
    approveRequestGroupMock.mockRejectedValue(
      axiosError(403, {
        title: 'Forbidden',
        detail: 'You cannot approve your own request group',
        error: 'REQUEST_GROUP_SELF_APPROVAL',
      }),
    );
    renderPage();

    fireEvent.click(await screen.findByRole('button', { name: 'Approve' }));
    // The decision modal opens; confirm it.
    fireEvent.click(await screen.findByRole('button', { name: 'OK' }));

    await waitFor(() => {
      expect(screen.getByText('You cannot approve your own request group')).toBeInTheDocument();
    });
    // The generic fallback must NOT be shown when the envelope carries a detail.
    expect(screen.queryByText('Something went wrong. Please try again.')).not.toBeInTheDocument();
  });

  describe('review timeline (#1362)', () => {
    // "Name (Role) — Status" only: a decided row also carries its time and comment (#1367).
    const approverRows = (container: HTMLElement) =>
      Array.from(container.querySelectorAll('.af-timeline-approvers li')).map(
        (li) => (li.textContent ?? '').split(' · ')[0],
      );

    it('names decided and awaited approvers while the group is in review', async () => {
      getRequestGroupMock.mockResolvedValue({
        ...group([item()]),
        required_approvals: 2,
        decisions: [
          {
            id: 'd-1',
            reviewer_id: 'u-r',
            reviewer: { id: 'u-r', email: 'rita@x.io', display_name: 'Rita Reviewer', role: 'REVIEWER' },
            decision: 'APPROVED',
            stage: 1,
            decided_at: '2026-07-01T11:00:00Z',
          },
        ],
        review_progress: {
          current_stage: 1,
          required_approvals: 2,
          stages: [
            {
              stage: 1,
              approvals_granted: 1,
              state: 'CURRENT',
              pending_approvers: [
                { user: { id: 'u-c', email: 'carol@x.io', display_name: 'Carol', role: 'ADMIN' } },
                { role: 'REVIEWER' },
              ],
            },
          ],
        },
      });
      const { container } = renderPage();

      expect(await screen.findByText('1 of 2 approvals')).toBeInTheDocument();
      expect(approverRows(container)).toEqual([
        'Rita Reviewer (Reviewer) — Approved',
        'Carol (Admin) — Pending',
        'Any Reviewer — Pending',
      ]);
    });

    it('keeps the recorded decisions once review is over', async () => {
      getRequestGroupMock.mockResolvedValue({
        ...group([item()]),
        status: 'EXECUTED',
        decisions: [
          {
            id: 'd-1',
            reviewer_id: 'u-r',
            reviewer: { id: 'u-r', email: 'rita@x.io', display_name: 'Rita Reviewer', role: 'REVIEWER' },
            decision: 'APPROVED',
            stage: 1,
            decided_at: '2026-07-01T11:00:00Z',
          },
        ],
      });
      const { container } = renderPage();

      expect(await screen.findByText('Approvals: 1')).toBeInTheDocument();
      expect(approverRows(container)).toEqual(['Rita Reviewer (Reviewer) — Approved']);
    });

    it('shows no timeline for a group that was never reviewed', async () => {
      getRequestGroupMock.mockResolvedValue({ ...group([item()]), status: 'DRAFT' });
      renderPage();

      await screen.findByTestId('group-step-0');
      expect(screen.queryByText('Approval timeline')).not.toBeInTheDocument();
    });
  });

  it('offers a reviewer who did not submit the group only the review actions', async () => {
    useAuthStore.setState({
      user: {
        id: 'u-reviewer',
        email: 'r@x.io',
        display_name: 'Rita',
        role: 'REVIEWER',
        organization_id: 'org-1',
      } as never,
    });
    getRequestGroupMock.mockResolvedValue(group([item()]));
    renderPage();

    expect(await screen.findByRole('button', { name: 'Approve' })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Reject' })).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Cancel' })).not.toBeInTheDocument();
  });

  it('lets a QUERY_ADMIN holder, whatever their role, run an approved group they did not submit', async () => {
    // A custom role carries no system role name; the API authorises on the permission.
    useAuthStore.setState({
      user: {
        id: 'u-ops',
        email: 'o@x.io',
        display_name: 'Ola',
        role: null,
        organization_id: 'org-1',
        permissions: ['QUERY_ADMIN'],
      } as never,
    });
    getRequestGroupMock.mockResolvedValue({ ...group([item()]), status: 'APPROVED' });
    const first = renderPage();
    expect(await screen.findByRole('button', { name: 'Execute' })).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Cancel' })).not.toBeInTheDocument();
    first.unmount();

    useAuthStore.setState({
      user: {
        id: 'u-rev',
        email: 'r@x.io',
        display_name: 'Rita',
        role: 'REVIEWER',
        organization_id: 'org-1',
        permissions: ['QUERY_REVIEW'],
      } as never,
    });
    renderPage();
    await screen.findByTestId('group-step-0');
    expect(screen.queryByRole('button', { name: 'Execute' })).not.toBeInTheDocument();
  });

  it('keeps Execute and Cancel for the submitter, who holds no admin permission', async () => {
    getRequestGroupMock.mockResolvedValue({ ...group([item()]), status: 'APPROVED' });
    const first = renderPage();
    expect(await screen.findByRole('button', { name: 'Execute' })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Cancel' })).toBeInTheDocument();
    first.unmount();

    getRequestGroupMock.mockResolvedValue(group([item()]));
    renderPage();
    expect(await screen.findByRole('button', { name: 'Cancel' })).toBeInTheDocument();
  });
});
