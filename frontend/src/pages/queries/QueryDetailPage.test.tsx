import { describe, expect, it, vi, beforeEach } from 'vitest';
import { act, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { MemoryRouter, Route, Routes, useLocation } from 'react-router-dom';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { App } from 'antd';
import { AxiosError, type AxiosResponse } from 'axios';
import type { ReactNode } from 'react';
import type { QueryDetail } from '@/types/api';
import { SYSTEM_ROLE_PERMISSIONS } from '@/mocks/systemRolePermissions';
import '@/i18n';
import { matchMediaAt } from '@/mocks/matchMedia';
import { useAuthStore } from '@/store/authStore';

function buildAxiosError(status: number, data: unknown): AxiosError {
  const response = {
    data,
    status,
    statusText: '',
    headers: {},
    config: {} as never,
  } as AxiosResponse;
  return new AxiosError('Request failed', undefined, undefined, undefined, response);
}

const {
  getQueryMock,
  cancelQueryMock,
  executeQueryMock,
  reanalyzeQueryMock,
  getQueryDiffMock,
  replayQueryMock,
  listOccurrencesMock,
} = vi.hoisted(() => ({
  getQueryMock: vi.fn(),
  cancelQueryMock: vi.fn(),
  executeQueryMock: vi.fn(),
  reanalyzeQueryMock: vi.fn(),
  getQueryDiffMock: vi.fn(),
  replayQueryMock: vi.fn(),
  listOccurrencesMock: vi.fn(),
}));

vi.mock('@/api/queries', () => ({
  getQuery: getQueryMock,
  cancelQuery: cancelQueryMock,
  executeQuery: executeQueryMock,
  reanalyzeQuery: reanalyzeQueryMock,
  getQueryDiff: getQueryDiffMock,
  replayQuery: replayQueryMock,
  listOccurrences: listOccurrencesMock,
  queryKeys: {
    all: ['queries'] as const,
    lists: () => ['queries', 'list'] as const,
    list: (filters: unknown) => ['queries', 'list', filters] as const,
    details: () => ['queries', 'detail'] as const,
    detail: (id: string) => ['queries', 'detail', id] as const,
    results: (id: string, page: number, size: number) =>
      ['queries', 'detail', id, 'results', page, size] as const,
    diff: (id: string) => ['queries', 'detail', id, 'diff'] as const,
    occurrences: (id: string, page: number, size: number) =>
      ['queries', 'detail', id, 'occurrences', page, size] as const,
  },
}));

const { listDatasourcesMock } = vi.hoisted(() => ({
  listDatasourcesMock: vi.fn(),
}));

vi.mock('@/api/datasources', () => ({
  listDatasources: listDatasourcesMock,
  datasourceKeys: {
    list: (filters: unknown) => ['datasources', 'list', filters] as const,
  },
}));

const { approveQueryMock, rejectQueryMock, requestChangesMock } = vi.hoisted(
  () => ({
    approveQueryMock: vi.fn(),
    rejectQueryMock: vi.fn(),
    requestChangesMock: vi.fn(),
  }),
);

vi.mock('@/api/reviews', () => ({
  approveQuery: approveQueryMock,
  rejectQuery: rejectQueryMock,
  requestChanges: requestChangesMock,
  reviewKeys: { all: ['reviews'] as const },
}));

const { listDeploymentRequestsMock } = vi.hoisted(() => ({
  listDeploymentRequestsMock: vi.fn(() => Promise.resolve({ content: [] as unknown[] })),
}));

vi.mock('@/api/deploymentRequests', async (importOriginal) => {
  const actual = await importOriginal<typeof import('@/api/deploymentRequests')>();
  return { ...actual, listDeploymentRequests: listDeploymentRequestsMock };
});

vi.mock('./DataChangesCard', () => ({
  DataChangesCard: ({ queryId }: { queryId: string }) => (
    <div data-testid="data-changes-stub">{queryId}</div>
  ),
}));

vi.mock('@/components/queries/QueryResultsTable', () => ({
  QueryResultsTable: ({ defaultView }: { defaultView?: string }) => (
    <div data-testid="results-table-stub" data-view={defaultView} />
  ),
}));

const { QueryDetailPage } = await import('./QueryDetailPage');

function failedQuery(): QueryDetail {
  return {
    id: 'q-1',
    datasource: { id: 'ds-1', name: 'Prod PG' },
    db_type: 'POSTGRESQL',
    submitted_by: { id: 'u-submitter', email: 's@example.com', display_name: 'Submitter' },
    sql_text: 'SELECT 1',
    query_type: 'SELECT',
    status: 'PENDING_REVIEW',
    justification: 'ticket-42',
    ai_analysis: {
      id: 'ai-1',
      risk_level: 'CRITICAL',
      risk_score: 100,
      summary: 'AI analysis failed: provider unavailable',
      issues: [],
      optimizations: [],
      missing_indexes_detected: false,
      affects_row_estimate: null,
      ai_provider: 'ANTHROPIC',
      ai_model: 'unknown',
      prompt_tokens: 0,
      completion_tokens: 0,
      failed: true,
      error_message: 'provider unavailable',
    },
    cost_estimate: null,
    rows_affected: null,
    duration_ms: null,
    error_message: null,
    previous_run_id: null,
    review_plan_name: 'Prod plan',
    approval_timeout_hours: 24,
    matched_policy: null,
    approved_by_grant: null,
    review_decisions: [],
    linked_tickets: [],
    scheduled_for: null,
    recurrence_rule: null,
    recurrence_until: null,
    recurrence_next_run_at: null,
    recurrence_halted_reason: null,
    recurring_parent_id: null,
    created_at: '2026-05-01T10:00:00Z',
    updated_at: '2026-05-01T10:00:30Z',
  };
}

function setUser(role: keyof typeof SYSTEM_ROLE_PERMISSIONS, userId = 'u-reviewer') {
  useAuthStore.setState({
    user: {
      id: userId,
      email: `${role.toLowerCase()}@example.com`,
      display_name: role,
      role,
      role_id: null,
      permissions: SYSTEM_ROLE_PERMISSIONS[role],
      auth_provider: 'LOCAL',
      totp_enabled: false,
      platform_admin: false,
      preferred_language: 'en',
    },
    accessToken: 'token',
  });
}

function LocationProbe() {
  const { pathname, search } = useLocation();
  return <div data-testid="location">{`${pathname}${search}`}</div>;
}

function wrap(node: ReactNode) {
  const client = new QueryClient({
    defaultOptions: { queries: { retry: false } },
  });
  return (
    <QueryClientProvider client={client}>
      <MemoryRouter initialEntries={['/queries/q-1']}>
        <App>
          <Routes>
            <Route path="/queries/:id" element={node} />
            <Route path="/editor" element={<LocationProbe />} />
          </Routes>
        </App>
      </MemoryRouter>
    </QueryClientProvider>
  );
}

describe('QueryDetailPage — AI failure surface (AF-249)', () => {
  beforeEach(() => {
    getQueryMock.mockReset();
    cancelQueryMock.mockReset();
    executeQueryMock.mockReset();
    reanalyzeQueryMock.mockReset();
    useAuthStore.setState({ user: null, accessToken: null });
  });

  it('renders the warning banner and reason when AI failed', async () => {
    setUser('REVIEWER');
    getQueryMock.mockResolvedValue(failedQuery());

    render(wrap(<QueryDetailPage />));

    // Both the warning banner and the accordion title carry this label, so use findAllByText.
    const titles = await screen.findAllByText('AI analysis failed');
    expect(titles.length).toBeGreaterThanOrEqual(2);
    // Reason rendered inside the banner detail (interpolated via {{reason}}).
    expect(screen.getAllByText(/provider unavailable/).length).toBeGreaterThan(0);
  });

  it('watches the query over the WebSocket while the page is open (#1366)', async () => {
    const { websocketManager } = await import('@/realtime/websocketManager');
    const release = vi.fn();
    const watchSpy = vi.spyOn(websocketManager, 'watchQuery').mockReturnValue(release);
    setUser('ADMIN');
    getQueryMock.mockResolvedValue(failedQuery());

    try {
      const { unmount } = render(wrap(<QueryDetailPage />));
      await screen.findAllByText('AI analysis failed');

      expect(watchSpy.mock.calls[0]?.[0]).toBe('q-1');
      expect(release).not.toHaveBeenCalled();
      unmount();
      expect(release).toHaveBeenCalledTimes(1);
    } finally {
      watchSpy.mockRestore();
    }
  });

  it('renders the failure variant of the AI accordion with reason', async () => {
    setUser('REVIEWER');
    getQueryMock.mockResolvedValue(failedQuery());

    render(wrap(<QueryDetailPage />));

    // Accordion body renders the explainer string.
    expect(
      await screen.findByText(/no risk score is available/i),
    ).toBeInTheDocument();
    // Reason label appears in the accordion's reason chip (and may also surface elsewhere).
    expect(screen.getAllByText(/Reason:/).length).toBeGreaterThan(0);
  });

  it('shows "Re-analyze" for REVIEWER role and triggers the mutation', async () => {
    setUser('REVIEWER');
    getQueryMock.mockResolvedValue(failedQuery());
    reanalyzeQueryMock.mockResolvedValue(undefined);

    render(wrap(<QueryDetailPage />));

    // Wait for the page to render, then find one of the Re-analyze buttons.
    const buttons = await screen.findAllByRole('button', { name: /Re-analyze/i });
    expect(buttons.length).toBeGreaterThan(0);
    const firstButton = buttons[0];
    if (!firstButton) throw new Error('expected at least one Re-analyze button');

    await act(async () => {
      fireEvent.click(firstButton);
    });

    await waitFor(() => {
      expect(reanalyzeQueryMock).toHaveBeenCalledWith('q-1');
    });
  });

  it('hides "Re-analyze" for ANALYST role', async () => {
    setUser('ANALYST', 'u-submitter');
    getQueryMock.mockResolvedValue(failedQuery());

    render(wrap(<QueryDetailPage />));

    const titles = await screen.findAllByText('AI analysis failed');
    expect(titles.length).toBeGreaterThanOrEqual(1);
    expect(screen.queryByRole('button', { name: /Re-analyze/i })).toBeNull();
  });

  it('shows "Re-analyze" for ADMIN role', async () => {
    setUser('ADMIN');
    getQueryMock.mockResolvedValue(failedQuery());

    render(wrap(<QueryDetailPage />));

    expect(
      (await screen.findAllByRole('button', { name: /Re-analyze/i })).length,
    ).toBeGreaterThan(0);
  });

  it('shows the calling application and marks a header-supplied one untrusted (#938)', async () => {
    setUser('REVIEWER');
    getQueryMock.mockResolvedValue({
      ...failedQuery(),
      application_name: 'reporting-service',
      application_name_source: 'HEADER',
    });

    render(wrap(<QueryDetailPage />));

    expect(await screen.findByTestId('query-application')).toHaveTextContent('reporting-service');
    expect(screen.getByTestId('query-application-untrusted')).toBeInTheDocument();
  });

  it('explains a bytes-scanned cap refusal with the estimate, the limit and its source (#941)', async () => {
    setUser('REVIEWER');
    getQueryMock.mockResolvedValue({
      ...failedQuery(),
      status: 'REJECTED',
      db_type: 'BIGQUERY',
      cost_estimate: {
        id: 'est-1',
        engine_id: 'bigquery',
        query_type: 'SELECT',
        supported: true,
        estimated_rows: null,
        affected_row_count: null,
        scan_type: null,
        estimated_cost: null,
        plan: null,
        raw_plan: null,
        unsupported_reason: null,
        failed: false,
        error_message: null,
        duration_ms: 4,
        estimated_bytes_scanned: 2_000_000_000_000,
      },
      bytes_scanned_cap: { limit: 1_000_000_000_000, source: 'GRANT', outcome: 'EXCEEDED' },
    });

    render(wrap(<QueryDetailPage />));

    const banner = await screen.findByTestId('bytes-cap-banner');
    expect(banner).toHaveTextContent('Rejected: the estimate exceeds the bytes-scanned cap');
    expect(banner).toHaveTextContent('Estimated scan: 2 TB · Cap: 1 TB (Grant override)');
  });

  it('says no estimate existed when a cap held the query for review', async () => {
    setUser('REVIEWER');
    getQueryMock.mockResolvedValue({
      ...failedQuery(),
      bytes_scanned_cap: {
        limit: 5_000_000_000,
        source: 'DATASOURCE',
        outcome: 'NO_ESTIMATE_REVIEW',
      },
    });

    render(wrap(<QueryDetailPage />));

    const banner = await screen.findByTestId('bytes-cap-banner');
    expect(banner).toHaveTextContent('Held for review: no bytes estimate under the cap');
    expect(banner).toHaveTextContent('no estimate');
  });

  it('names the decision hook that escalated and hides the policy banner (#945)', async () => {
    setUser('REVIEWER');
    getQueryMock.mockResolvedValue({
      ...failedQuery(),
      matched_policy: {
        policy_id: null,
        policy_name: null,
        action: 'ESCALATE',
        reason: 'pii',
        source: 'DECISION_HOOK',
        decision_hook_id: 'dh-1',
      },
      decision_hook: {
        decision_hook_id: 'dh-1',
        decision_hook_name: 'OPA gate',
        outcome: 'ESCALATE',
        requested_approvals: 1,
        reason: 'pii outside hours',
        http_status: 200,
        latency_ms: 12,
        evaluated_at: '2026-09-28T10:00:00Z',
      },
    });

    render(wrap(<QueryDetailPage />));

    const alert = await screen.findByTestId('decision-hook-alert');
    expect(alert).toHaveTextContent('Decision hook "OPA gate": Escalate');
    expect(alert).toHaveTextContent('Reason: pii outside hours');
    expect(screen.queryByText(/Auto-decided by routing policy/)).not.toBeInTheDocument();
  });

  it('explains a failed decision hook sent the query to review (#945)', async () => {
    setUser('REVIEWER');
    getQueryMock.mockResolvedValue({
      ...failedQuery(),
      decision_hook: {
        decision_hook_id: 'dh-1',
        decision_hook_name: 'OPA gate',
        outcome: 'FAILED',
        failure: 'TIMEOUT',
        latency_ms: 2003,
        evaluated_at: '2026-09-28T10:00:00Z',
      },
    });

    render(wrap(<QueryDetailPage />));

    const alert = await screen.findByTestId('decision-hook-alert');
    expect(alert).toHaveTextContent('The hook failed (Timed out)');
  });

  it('falls back to "no reason given" for an answer without a reason (#945)', async () => {
    setUser('REVIEWER');
    getQueryMock.mockResolvedValue({
      ...failedQuery(),
      decision_hook: {
        decision_hook_id: 'dh-1',
        decision_hook_name: 'OPA gate',
        outcome: 'ALLOW',
        latency_ms: 3,
        evaluated_at: '2026-09-28T10:00:00Z',
      },
    });

    render(wrap(<QueryDetailPage />));

    expect(await screen.findByTestId('decision-hook-alert')).toHaveTextContent('no reason given');
  });

  it('does not render the failure banner when analysis succeeded', async () => {
    setUser('REVIEWER');
    const ok = failedQuery();
    ok.ai_analysis = {
      ...ok.ai_analysis!,
      risk_level: 'LOW',
      risk_score: 10,
      summary: 'looks fine',
      failed: false,
      error_message: null,
    };
    getQueryMock.mockResolvedValue(ok);

    render(wrap(<QueryDetailPage />));

    expect(await screen.findByText('looks fine')).toBeInTheDocument();
    expect(screen.queryByText(/Review is proceeding without an AI recommendation/i)).toBeNull();
  });

  it('renders optimization suggestions read-only (no Apply button)', async () => {
    setUser('REVIEWER');
    const ok = failedQuery();
    ok.ai_analysis = {
      ...ok.ai_analysis!,
      failed: false,
      error_message: null,
      optimizations: [
        {
          type: 'INDEX',
          title: 'Add index on users(email)',
          rationale: 'Speeds up the lookup.',
          sql: 'CREATE INDEX idx_users_email ON users(email)',
        },
      ],
    };
    getQueryMock.mockResolvedValue(ok);

    render(wrap(<QueryDetailPage />));

    expect(await screen.findByText('Add index on users(email)')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /Apply as draft/i })).toBeNull();
  });
});

function pendingReviewQuery(): QueryDetail {
  const q = failedQuery();
  q.status = 'PENDING_REVIEW';
  q.ai_analysis = {
    ...q.ai_analysis!,
    risk_level: 'LOW',
    risk_score: 10,
    summary: 'fine',
    failed: false,
    error_message: null,
  };
  return q;
}

describe('QueryDetailPage — submitter cancel (AF-266)', () => {
  beforeEach(() => {
    getQueryMock.mockReset();
    cancelQueryMock.mockReset();
    executeQueryMock.mockReset();
    reanalyzeQueryMock.mockReset();
    useAuthStore.setState({ user: null, accessToken: null });
  });

  it('submitter on PENDING_REVIEW confirms Popconfirm → cancelQuery is called', async () => {
    // failedQuery().submitted_by.id === 'u-submitter', so the auth user must match.
    setUser('ANALYST', 'u-submitter');
    getQueryMock.mockResolvedValue(pendingReviewQuery());
    cancelQueryMock.mockResolvedValue(undefined);

    render(wrap(<QueryDetailPage />));

    const cancelBtn = await screen.findByRole('button', { name: /Cancel query/i });
    await act(async () => {
      fireEvent.click(cancelBtn);
    });

    // AntD renders OK / Cancel into a portal under document.body — RTL finds it.
    const okBtn = await screen.findByRole('button', { name: /^OK$/i });
    await act(async () => {
      fireEvent.click(okBtn);
    });

    await waitFor(() => {
      expect(cancelQueryMock).toHaveBeenCalledWith('q-1');
    });
  });

  it('non-submitter on PENDING_REVIEW does not see the Cancel button', async () => {
    setUser('REVIEWER', 'u-reviewer');
    getQueryMock.mockResolvedValue(pendingReviewQuery());

    render(wrap(<QueryDetailPage />));

    // Wait for the page to render before asserting absence.
    await screen.findByRole('heading', { level: 1 });
    expect(screen.queryByRole('button', { name: /Cancel query/i })).toBeNull();
  });

  it('renders an error toast when cancel rejects with 409 QUERY_NOT_CANCELLABLE', async () => {
    setUser('ANALYST', 'u-submitter');
    getQueryMock.mockResolvedValue(pendingReviewQuery());
    cancelQueryMock.mockRejectedValue(
      buildAxiosError(409, {
        type: 'about:blank',
        title: 'Conflict',
        status: 409,
        detail: 'Query is not cancellable',
        error: 'QUERY_NOT_CANCELLABLE',
        currentStatus: 'APPROVED',
      }),
    );

    render(wrap(<QueryDetailPage />));

    const cancelBtn = await screen.findByRole('button', { name: /Cancel query/i });
    await act(async () => {
      fireEvent.click(cancelBtn);
    });
    const okBtn = await screen.findByRole('button', { name: /^OK$/i });
    await act(async () => {
      fireEvent.click(okBtn);
    });

    await waitFor(() => {
      expect(
        screen.getByText('This query can no longer be cancelled (it has already advanced).'),
      ).toBeInTheDocument();
    });
  });
});

function skippedQuery(): QueryDetail {
  const q = failedQuery();
  q.status = 'PENDING_REVIEW';
  q.ai_analysis = null;
  return q;
}

function pendingAiQuery(): QueryDetail {
  const q = failedQuery();
  q.status = 'PENDING_AI';
  q.ai_analysis = null;
  return q;
}

function rejectedQuery(): QueryDetail {
  const q = pendingReviewQuery();
  q.status = 'REJECTED';
  q.review_decisions = [
    {
      id: 'd-1',
      reviewer: {
        id: 'u-reviewer',
        email: 'reviewer@example.com',
        display_name: 'Rev McReviewer',
      },
      decision: 'REJECTED',
      comment: 'narrow the WHERE clause',
      stage: 1,
      decided_at: '2026-05-01T10:05:00Z',
    },
  ];
  return q;
}

function changesRequestedQuery(): QueryDetail {
  const q = pendingReviewQuery();
  q.review_decisions = [
    {
      id: 'd-2',
      reviewer: {
        id: 'u-reviewer',
        email: 'reviewer@example.com',
        display_name: 'Rev McReviewer',
      },
      decision: 'REQUESTED_CHANGES',
      comment: 'add LIMIT 100',
      stage: 1,
      decided_at: '2026-05-01T10:06:00Z',
    },
  ];
  return q;
}

describe('QueryDetailPage — reviewer decision panel (AF-269)', () => {
  beforeEach(() => {
    getQueryMock.mockReset();
    cancelQueryMock.mockReset();
    executeQueryMock.mockReset();
    reanalyzeQueryMock.mockReset();
    approveQueryMock.mockReset();
    rejectQueryMock.mockReset();
    requestChangesMock.mockReset();
    useAuthStore.setState({ user: null, accessToken: null });
  });

  it('disables the Reject button when the comment textarea is empty', async () => {
    setUser('REVIEWER');
    getQueryMock.mockResolvedValue(pendingReviewQuery());

    render(wrap(<QueryDetailPage />));

    const rejectButton = await screen.findByRole('button', { name: /Reject/ });
    expect(rejectButton).toBeDisabled();
  });

  it('enables Reject once a non-empty comment is typed and fires rejectQuery', async () => {
    setUser('REVIEWER');
    getQueryMock.mockResolvedValue(pendingReviewQuery());
    rejectQueryMock.mockResolvedValue({
      query_request_id: 'q-1',
      decision_id: 'd-1',
      decision: 'REJECTED',
      resulting_status: 'REJECTED',
      idempotent_replay: false,
    });

    render(wrap(<QueryDetailPage />));

    const textarea = await screen.findByPlaceholderText(/Optional comment/);
    await act(async () => {
      fireEvent.change(textarea, { target: { value: 'too risky' } });
    });

    const rejectButton = screen.getAllByRole('button').find((b) => /Reject/.test(b.textContent ?? ''))!;
    expect(rejectButton).not.toBeDisabled();
    await act(async () => {
      fireEvent.click(rejectButton);
    });
    await waitFor(() => {
      expect(rejectQueryMock).toHaveBeenCalledWith('q-1', 'too risky');
    });
  });

  it('renders the "Changes requested" banner when the latest decision is REQUESTED_CHANGES and status is PENDING_REVIEW', async () => {
    // Submitter view — must NOT be the reviewer that decided.
    setUser('ANALYST', 'u-submitter');
    getQueryMock.mockResolvedValue(changesRequestedQuery());

    render(wrap(<QueryDetailPage />));

    // Twice: the banner title and the reviewer's row in the timeline (#1312).
    expect(await screen.findAllByText('Changes requested')).toHaveLength(2);
    // Twice as well: the banner body and the comment on that timeline row (#1367).
    expect(screen.getAllByText(/add LIMIT 100/)).toHaveLength(2);
  });

  it('does NOT render the banner when the latest decision is APPROVED', async () => {
    setUser('ANALYST', 'u-submitter');
    const q = changesRequestedQuery();
    q.review_decisions[0]!.decision = 'APPROVED';
    getQueryMock.mockResolvedValue(q);

    render(wrap(<QueryDetailPage />));

    await screen.findByRole('heading', { level: 1 });
    expect(screen.queryByText('Changes requested')).toBeNull();
  });

  it('surfaces the rejection comment in the timeline rejected stage', async () => {
    setUser('ANALYST', 'u-submitter');
    getQueryMock.mockResolvedValue(rejectedQuery());

    render(wrap(<QueryDetailPage />));

    // ApprovalTimeline wraps the comment in double quotes to opt into italic.
    expect(
      await screen.findByText('"narrow the WHERE clause"'),
    ).toBeInTheDocument();
  });
});

describe('QueryDetailPage — AI analysis skipped surface (AF-307)', () => {
  beforeEach(() => {
    getQueryMock.mockReset();
    cancelQueryMock.mockReset();
    executeQueryMock.mockReset();
    reanalyzeQueryMock.mockReset();
    useAuthStore.setState({ user: null, accessToken: null });
  });

  it('renders skipped card title, body, and timeline label when ai_analysis is null and status is past PENDING_AI', async () => {
    setUser('REVIEWER');
    getQueryMock.mockResolvedValue(skippedQuery());

    render(wrap(<QueryDetailPage />));

    expect(await screen.findByText('AI analysis (skipped)')).toBeInTheDocument();
    expect(
      screen.getByText(
        'AI analysis was skipped — this datasource has AI analysis disabled.',
      ),
    ).toBeInTheDocument();
    expect(screen.getByText('AI analysis skipped')).toBeInTheDocument();
    // The pending fallback must not appear when skipped.
    expect(screen.queryByText('Awaiting analysis…')).toBeNull();
  });

  it('leaves PENDING_AI without a push (#580)', async () => {
    setUser('REVIEWER');
    getQueryMock.mockResolvedValueOnce(pendingAiQuery());
    getQueryMock.mockResolvedValue(skippedQuery());
    vi.useFakeTimers({ shouldAdvanceTime: true });
    try {
      render(wrap(<QueryDetailPage />));
      await screen.findByText('Awaiting analysis…');
      await act(() => vi.advanceTimersByTimeAsync(3_500));
      expect(await screen.findByText('AI analysis (skipped)')).toBeInTheDocument();
    } finally {
      vi.useRealTimers();
    }
  });

  it('keeps the "Awaiting analysis…" fallback when status is still PENDING_AI', async () => {
    setUser('REVIEWER');
    getQueryMock.mockResolvedValue(pendingAiQuery());

    render(wrap(<QueryDetailPage />));

    expect(await screen.findByText('Awaiting analysis…')).toBeInTheDocument();
    expect(screen.queryByText('AI analysis (skipped)')).toBeNull();
    expect(screen.queryByText('AI analysis skipped')).toBeNull();
  });
});

function executedQuery(): QueryDetail {
  const q = failedQuery();
  q.status = 'EXECUTED';
  q.ai_analysis = {
    ...q.ai_analysis!,
    risk_level: 'LOW',
    risk_score: 10,
    summary: 'fine',
    failed: false,
    error_message: null,
  };
  q.rows_affected = 12;
  q.duration_ms = 30;
  q.previous_run_id = 'q-prev';
  return q;
}

describe('QueryDetailPage — query diff card (AF-361)', () => {
  beforeEach(() => {
    getQueryMock.mockReset();
    cancelQueryMock.mockReset();
    executeQueryMock.mockReset();
    reanalyzeQueryMock.mockReset();
    getQueryDiffMock.mockReset();
    useAuthStore.setState({ user: null, accessToken: null });
  });

  it('renders deltas when the diff endpoint returns a populated response', async () => {
    setUser('ANALYST', 'u-submitter');
    getQueryMock.mockResolvedValue(executedQuery());
    getQueryDiffMock.mockResolvedValue({
      current_run_id: 'q-1',
      previous_run_id: 'q-prev',
      rows_affected_delta: 2,
      execution_ms_delta: -20,
      row_count_delta: 2,
    });

    render(wrap(<QueryDetailPage />));

    expect(
      await screen.findByText('Compare to previous run'),
    ).toBeInTheDocument();
    // Two badges with +2 (rows_affected_delta and row_count_delta share the same magnitude).
    expect((await screen.findAllByText(/\+2$/)).length).toBeGreaterThanOrEqual(2);
    expect(await screen.findByText('-20 ms')).toBeInTheDocument();
    expect(screen.getByText(/View previous run/)).toBeInTheDocument();
  });

  it('renders the empty state when the diff endpoint returns 404', async () => {
    setUser('ANALYST', 'u-submitter');
    const q = executedQuery();
    q.previous_run_id = null;
    getQueryMock.mockResolvedValue(q);
    getQueryDiffMock.mockRejectedValue({
      isAxiosError: true,
      response: { status: 404, data: { error: 'QUERY_DIFF_NOT_AVAILABLE' } },
    });

    render(wrap(<QueryDetailPage />));

    expect(
      await screen.findByText('No previous run found to compare against'),
    ).toBeInTheDocument();
  });

  it('does not mount the diff card when the query has not yet executed', async () => {
    setUser('REVIEWER');
    getQueryMock.mockResolvedValue(pendingReviewQuery());

    render(wrap(<QueryDetailPage />));

    // Wait for the page to render — for an in-review query the SQL card is collaborative.
    await screen.findByText('SQL (collaborative)');
    expect(screen.queryByText('Compare to previous run')).toBeNull();
    expect(getQueryDiffMock).not.toHaveBeenCalled();
  });
});

function failedExecutionQuery(): QueryDetail {
  const q = executedQuery();
  q.status = 'FAILED';
  q.rows_affected = null;
  q.duration_ms = 42;
  q.previous_run_id = null;
  q.error_message =
    'ERROR: invalid input value for enum query_status: "PENDING"';
  return q;
}

describe('QueryDetailPage — execution failure surface (AF-408)', () => {
  beforeEach(() => {
    getQueryMock.mockReset();
    cancelQueryMock.mockReset();
    executeQueryMock.mockReset();
    reanalyzeQueryMock.mockReset();
    getQueryDiffMock.mockReset();
    useAuthStore.setState({ user: null, accessToken: null });
  });

  it('renders the execution-failure card with the database error cause when FAILED', async () => {
    setUser('ANALYST', 'u-submitter');
    getQueryMock.mockResolvedValue(failedExecutionQuery());

    render(wrap(<QueryDetailPage />));

    expect(await screen.findByText('Error detail')).toBeInTheDocument();
    // The cause renders in the failure card and again in the timeline stage detail.
    expect(
      screen.getAllByText(
        'ERROR: invalid input value for enum query_status: "PENDING"',
      ).length,
    ).toBeGreaterThanOrEqual(1);
    expect(
      screen.getByText(
        'The query could not be executed. The database returned:',
      ),
    ).toBeInTheDocument();
    // The success-only diff/results cards never mount for a failed run.
    expect(screen.queryByText('Compare to previous run')).toBeNull();
  });

  it('renders the fallback line when FAILED but no error_message was captured', async () => {
    setUser('ANALYST', 'u-submitter');
    const q = failedExecutionQuery();
    q.error_message = null;
    getQueryMock.mockResolvedValue(q);

    render(wrap(<QueryDetailPage />));

    expect(
      await screen.findByText('No error detail was captured.'),
    ).toBeInTheDocument();
  });
});

describe('QueryDetailPage — results view default by engine mode (AF-418)', () => {
  beforeEach(() => {
    getQueryMock.mockReset();
    getQueryDiffMock.mockReset();
    useAuthStore.setState({ user: null, accessToken: null });
  });

  it('passes the table default view for SQL engines', async () => {
    setUser('ANALYST', 'u-submitter');
    getQueryMock.mockResolvedValue(executedQuery());
    getQueryDiffMock.mockRejectedValue(buildAxiosError(404, {}));

    render(wrap(<QueryDetailPage />));

    expect(await screen.findByTestId('results-table-stub')).toHaveAttribute(
      'data-view',
      'table',
    );
  });

  it('passes the JSON default view for MongoDB queries', async () => {
    setUser('ANALYST', 'u-submitter');
    const q = executedQuery();
    q.db_type = 'MONGODB';
    getQueryMock.mockResolvedValue(q);
    getQueryDiffMock.mockRejectedValue(buildAxiosError(404, {}));

    render(wrap(<QueryDetailPage />));

    expect(await screen.findByTestId('results-table-stub')).toHaveAttribute(
      'data-view',
      'json',
    );
  });
});

describe('QueryDetailPage — replay in test environment (AF-449)', () => {
  beforeEach(() => {
    getQueryMock.mockReset();
    getQueryDiffMock.mockReset();
    replayQueryMock.mockReset();
    listDatasourcesMock.mockReset();
    useAuthStore.setState({ user: null, accessToken: null });
    getQueryDiffMock.mockRejectedValue(buildAxiosError(404, {}));
  });

  function datasourcePage(content: unknown[]) {
    return { content, page: 0, size: 100, total_elements: content.length, total_pages: 1, last: true };
  }

  it('replays an executed query against a chosen same-type datasource', async () => {
    setUser('ANALYST', 'u-submitter');
    getQueryMock.mockResolvedValue(executedQuery());
    listDatasourcesMock.mockResolvedValue(
      datasourcePage([
        { id: 'ds-1', name: 'Prod PG', db_type: 'POSTGRESQL', active: true },
        { id: 'ds-test', name: 'Test PG', db_type: 'POSTGRESQL', active: true },
        { id: 'ds-mysql', name: 'Prod MySQL', db_type: 'MYSQL', active: true },
        { id: 'ds-off', name: 'Old PG', db_type: 'POSTGRESQL', active: false },
      ]),
    );
    replayQueryMock.mockResolvedValue({
      id: 'q-2',
      status: 'PENDING_AI',
      ai_analysis: null,
      review_plan: null,
      estimated_review_completion: null,
    });

    render(wrap(<QueryDetailPage />));

    const replayBtn = await screen.findByRole('button', {
      name: /Replay in test environment/i,
    });
    await act(async () => {
      fireEvent.click(replayBtn);
    });

    const dialog = await screen.findByRole('dialog');
    const combo = within(dialog).getByRole('combobox');
    await act(async () => {
      fireEvent.mouseDown(combo);
    });
    const option = await screen.findByText('Test PG');
    await act(async () => {
      fireEvent.click(option);
    });

    const okBtn = screen.getAllByRole('button').find((b) => b.textContent === 'Replay')!;
    await act(async () => {
      fireEvent.click(okBtn);
    });

    await waitFor(() => {
      expect(replayQueryMock).toHaveBeenCalledWith('q-1', 'ds-test');
    });
  });

  it('shows an empty state when no eligible target datasource exists', async () => {
    setUser('ANALYST', 'u-submitter');
    getQueryMock.mockResolvedValue(executedQuery());
    listDatasourcesMock.mockResolvedValue(
      datasourcePage([
        { id: 'ds-1', name: 'Prod PG', db_type: 'POSTGRESQL', active: true },
        { id: 'ds-mysql', name: 'Prod MySQL', db_type: 'MYSQL', active: true },
      ]),
    );

    render(wrap(<QueryDetailPage />));

    const replayBtn = await screen.findByRole('button', {
      name: /Replay in test environment/i,
    });
    await act(async () => {
      fireEvent.click(replayBtn);
    });

    expect(
      await screen.findByText(/No other active datasource of the same type/i),
    ).toBeInTheDocument();
    expect(replayQueryMock).not.toHaveBeenCalled();
  });

  it('does not show the replay button before the query has executed', async () => {
    setUser('ANALYST', 'u-submitter');
    getQueryMock.mockResolvedValue(pendingReviewQuery());

    render(wrap(<QueryDetailPage />));

    await screen.findByRole('heading', { level: 1 });
    expect(
      screen.queryByRole('button', { name: /Replay in test environment/i }),
    ).toBeNull();
  });
});

describe('QueryDetailPage — linked tickets (AF-453)', () => {
  beforeEach(() => {
    getQueryMock.mockReset();
    cancelQueryMock.mockReset();
    executeQueryMock.mockReset();
    reanalyzeQueryMock.mockReset();
    useAuthStore.setState({ user: null, accessToken: null });
  });

  it('renders the linked-tickets card with an external link and status', async () => {
    setUser('ANALYST', 'u-submitter');
    const q = pendingReviewQuery();
    q.linked_tickets = [
      {
        id: 't-1',
        system: 'SERVICENOW',
        trigger_event: 'QUERY_ESCALATED',
        external_key: 'INC0010023',
        url: 'https://sn.example.test/nav_to.do?uri=incident.do?sys_id=abc',
        status: 'In Progress',
        resolution: null,
        created_at: '2026-05-01T10:02:00Z',
        updated_at: '2026-05-01T10:05:00Z',
      },
      {
        id: 't-2',
        system: 'JIRA',
        trigger_event: 'QUERY_REJECTED',
        external_key: 'SEC-42',
        url: null,
        status: 'Done',
        resolution: 'Done',
        created_at: '2026-05-01T10:03:00Z',
        updated_at: '2026-05-01T10:06:00Z',
      },
    ];
    getQueryMock.mockResolvedValue(q);

    render(wrap(<QueryDetailPage />));

    expect(await screen.findByText('Linked tickets')).toBeInTheDocument();
    const link = screen.getByRole('link', { name: 'INC0010023' });
    expect(link).toHaveAttribute('href', 'https://sn.example.test/nav_to.do?uri=incident.do?sys_id=abc');
    expect(link).toHaveAttribute('target', '_blank');
    expect(link).toHaveAttribute('rel', 'noopener noreferrer');
    // The Jira ticket has no URL — rendered as plain text, with its resolution appended.
    expect(screen.getByText('SEC-42')).toBeInTheDocument();
    expect(screen.queryByRole('link', { name: 'SEC-42' })).toBeNull();
    expect(screen.getByText('Status: Done (Done)')).toBeInTheDocument();
  });

  it('renders no linked-tickets card when the list is empty', async () => {
    setUser('ANALYST', 'u-submitter');
    getQueryMock.mockResolvedValue(pendingReviewQuery());

    render(wrap(<QueryDetailPage />));

    await screen.findByRole('heading', { level: 1 });
    expect(screen.queryByText('Linked tickets')).toBeNull();
  });
});

describe('QueryDetailPage — approval prediction card (AF-645)', () => {
  beforeEach(() => {
    getQueryMock.mockReset();
    cancelQueryMock.mockReset();
    executeQueryMock.mockReset();
    reanalyzeQueryMock.mockReset();
    useAuthStore.setState({ user: null, accessToken: null });
  });

  it('renders the likelihood and the advisory note when a prediction is present', async () => {
    setUser('REVIEWER');
    const q = pendingReviewQuery();
    q.approval_prediction = {
      id: 'ap-1',
      probability: 0.78,
      skipped: false,
      skipped_reason: null,
      failed: false,
      created_at: '2026-05-01T10:00:20Z',
    };
    getQueryMock.mockResolvedValue(q);

    render(wrap(<QueryDetailPage />));

    expect(await screen.findByText('Approval likelihood')).toBeInTheDocument();
    expect(screen.getByTestId('approval-prediction-badge')).toHaveTextContent('78%');
    expect(screen.getByText(/Advisory only/)).toBeInTheDocument();
  });

  it('explains the cold-start skip instead of showing a number', async () => {
    setUser('REVIEWER');
    const q = pendingReviewQuery();
    q.approval_prediction = {
      id: 'ap-2',
      probability: null,
      skipped: true,
      skipped_reason: 'MODEL_NOT_SERVING',
      failed: false,
      created_at: '2026-05-01T10:00:20Z',
    };
    getQueryMock.mockResolvedValue(q);

    render(wrap(<QueryDetailPage />));

    expect(await screen.findByText('Not enough review history yet.')).toBeInTheDocument();
    expect(screen.queryByTestId('approval-prediction-badge')).toBeNull();
  });

  it('falls back to the pending copy during the async scoring gap', async () => {
    setUser('REVIEWER');
    const q = pendingReviewQuery();
    q.updated_at = new Date(Date.now() - 3_000).toISOString();
    getQueryMock.mockResolvedValue(q);

    render(wrap(<QueryDetailPage />));

    expect(await screen.findByText('Computing the approval likelihood…')).toBeInTheDocument();
  });

  it('says unavailable rather than pending for a query that predates the feature', async () => {
    setUser('REVIEWER');
    getQueryMock.mockResolvedValue(pendingReviewQuery());

    render(wrap(<QueryDetailPage />));

    expect(
      await screen.findByText('No approval likelihood is available for this query.'),
    ).toBeInTheDocument();
  });

  it('hides the card from a submitter who cannot review', async () => {
    setUser('ANALYST', 'u-submitter');
    const q = pendingReviewQuery();
    q.approval_prediction = {
      id: 'ap-3',
      probability: 0.12,
      skipped: false,
      skipped_reason: null,
      failed: false,
      created_at: '2026-05-01T10:00:20Z',
    };
    getQueryMock.mockResolvedValue(q);

    render(wrap(<QueryDetailPage />));

    await screen.findByRole('heading', { level: 1 });
    expect(screen.queryByText('Approval likelihood')).toBeNull();
    expect(screen.queryByTestId('approval-prediction-badge')).toBeNull();
  });

  // The anti-gaming rule is about the submitter, not the role: a reviewer reading their own
  // request must not learn the likely verdict on it either. The backend drops the block for them,
  // so this asserts the client agrees rather than rendering whatever it is handed.
  it('hides the card from a reviewer reading a query they submitted themselves', async () => {
    setUser('REVIEWER', 'u-submitter');
    const q = pendingReviewQuery();
    q.approval_prediction = {
      id: 'ap-4',
      probability: 0.91,
      skipped: false,
      skipped_reason: null,
      failed: false,
      created_at: '2026-05-01T10:00:20Z',
    };
    getQueryMock.mockResolvedValue(q);

    render(wrap(<QueryDetailPage />));

    await screen.findByRole('heading', { level: 1 });
    expect(screen.queryByText('Approval likelihood')).toBeNull();
    expect(screen.queryByTestId('approval-prediction-badge')).toBeNull();
  });
});

describe('QueryDetailPage — recurring series (#627)', () => {
  beforeEach(() => {
    getQueryMock.mockReset();
    cancelQueryMock.mockReset();
    executeQueryMock.mockReset();
    listOccurrencesMock.mockReset();
    useAuthStore.setState({ user: null, accessToken: null });
  });

  function recurringParent(overrides: Partial<QueryDetail> = {}): QueryDetail {
    return {
      ...failedQuery(),
      ai_analysis: null,
      status: 'APPROVED',
      submitted_by: { id: 'u-submitter', email: 's@example.com', display_name: 'Submitter' },
      recurrence_rule: 'PT6H',
      recurrence_until: '2026-09-01T00:00:00Z',
      recurrence_next_run_at: '2026-08-11T18:00:00Z',
      recurrence_halted_reason: null,
      recurring_parent_id: null,
      ...overrides,
    };
  }

  const emptyOccurrences = {
    items: [],
    page: 0,
    size: 10,
    total_elements: 0,
    total_pages: 0,
  };

  it('shows the active series banner, occurrences card, and hides Execute for the submitter', async () => {
    setUser('ANALYST', 'u-submitter');
    getQueryMock.mockResolvedValue(recurringParent());
    listOccurrencesMock.mockResolvedValue({
      ...emptyOccurrences,
      items: [
        {
          id: 'occ-1234567890',
          status: 'EXECUTED',
          rows_affected: 12,
          execution_duration_ms: 240,
          executed_at: '2026-08-11T08:00:03Z',
          error_message: null,
          created_at: '2026-08-11T08:00:02Z',
        },
      ],
      total_elements: 1,
      total_pages: 1,
    });

    render(wrap(<QueryDetailPage />));

    expect(await screen.findByTestId('recurrence-banner')).toBeInTheDocument();
    expect(screen.getByText('Recurring series active')).toBeInTheDocument();
    const card = await screen.findByTestId('occurrences-card');
    expect(await within(card).findByText('occ-1234')).toBeInTheDocument();
    // A recurring parent must never be manually executable.
    expect(screen.queryByRole('button', { name: /Execute now/i })).toBeNull();
    // The submitter sees the series kill-switch label.
    expect(screen.getByRole('button', { name: /Cancel series/i })).toBeInTheDocument();
  });

  it('shows the halted banner with the fail-closed reason', async () => {
    setUser('ANALYST', 'u-submitter');
    getQueryMock.mockResolvedValue(
      recurringParent({
        recurrence_next_run_at: null,
        recurrence_halted_reason: 'permission revoked',
      }),
    );
    listOccurrencesMock.mockResolvedValue(emptyOccurrences);

    render(wrap(<QueryDetailPage />));

    expect(await screen.findByText('Recurring series halted')).toBeInTheDocument();
    // The reason surfaces in both the banner and the timeline stage detail.
    expect(screen.getAllByText(/permission revoked/).length).toBeGreaterThanOrEqual(1);
  });

  it('shows the completed banner once the cursor is cleared without a halt reason', async () => {
    setUser('ANALYST', 'u-submitter');
    getQueryMock.mockResolvedValue(recurringParent({ recurrence_next_run_at: null }));
    listOccurrencesMock.mockResolvedValue(emptyOccurrences);

    render(wrap(<QueryDetailPage />));

    expect(await screen.findByText('Recurring series completed')).toBeInTheDocument();
  });

  it('offers Cancel series to a reviewer who is not the submitter', async () => {
    setUser('REVIEWER', 'u-reviewer');
    getQueryMock.mockResolvedValue(recurringParent());
    listOccurrencesMock.mockResolvedValue(emptyOccurrences);
    cancelQueryMock.mockResolvedValue(undefined);

    render(wrap(<QueryDetailPage />));

    const cancelButton = await screen.findByRole('button', { name: /Cancel series/i });
    await act(async () => {
      fireEvent.click(cancelButton);
    });
    const confirm = await screen.findByRole('button', { name: 'OK' });
    await act(async () => {
      fireEvent.click(confirm);
    });
    await waitFor(() => {
      expect(cancelQueryMock).toHaveBeenCalledWith('q-1');
    });
  });

  it('links an occurrence row back to its series parent', async () => {
    setUser('ANALYST', 'u-submitter');
    getQueryMock.mockResolvedValue({
      ...failedQuery(),
      ai_analysis: null,
      status: 'EXECUTED',
      submitted_by: { id: 'u-submitter', email: 's@example.com', display_name: 'Submitter' },
      recurring_parent_id: 'parent-1',
    });

    render(wrap(<QueryDetailPage />));

    expect(await screen.findByTestId('occurrence-banner')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: /View series/i })).toBeInTheDocument();
    // An occurrence carries no series definition, so no occurrences card renders.
    expect(screen.queryByTestId('occurrences-card')).toBeNull();
  });
});

describe('QueryDetailPage — escalation banner (#622)', () => {
  beforeEach(() => {
    getQueryMock.mockReset();
    useAuthStore.setState({ user: null, accessToken: null });
    setUser('REVIEWER');
  });

  function escalated(status: QueryDetail['status']): QueryDetail {
    const q = pendingReviewQuery();
    q.status = status;
    q.escalated_at = '2026-08-17T09:00:00Z';
    q.escalation_after_hours = 4;
    return q;
  }

  it('shows the banner while the request is still awaiting a decision', async () => {
    getQueryMock.mockResolvedValue(escalated('PENDING_REVIEW'));

    render(wrap(<QueryDetailPage />));

    expect(await screen.findByTestId('escalation-banner')).toBeInTheDocument();
    // The copy must not imply a decision was made — escalation is advisory only.
    expect(screen.getByText(/does not change who may decide/i)).toBeInTheDocument();
  });

  it('hides the banner once the request has been decided', async () => {
    getQueryMock.mockResolvedValue(escalated('APPROVED'));

    render(wrap(<QueryDetailPage />));

    await waitFor(() => expect(getQueryMock).toHaveBeenCalled());
    expect(screen.queryByTestId('escalation-banner')).toBeNull();
  });

  it('shows nothing for a request that was never escalated', async () => {
    getQueryMock.mockResolvedValue(pendingReviewQuery());

    render(wrap(<QueryDetailPage />));

    await waitFor(() => expect(getQueryMock).toHaveBeenCalled());
    expect(screen.queryByTestId('escalation-banner')).toBeNull();
  });
});

describe('QueryDetailPage — timeout notice (#1517)', () => {
  beforeEach(() => {
    getQueryMock.mockReset();
    useAuthStore.setState({ user: null, accessToken: null });
    setUser('REVIEWER');
  });

  function timedOut(plan: string | null, hours: number | null): QueryDetail {
    const q = pendingReviewQuery();
    q.status = 'TIMED_OUT';
    q.review_plan_name = plan;
    q.approval_timeout_hours = hours;
    return q;
  }

  it('names the plan and its window when the datasource has a review plan', async () => {
    getQueryMock.mockResolvedValue(timedOut('Prod plan', 8));

    render(wrap(<QueryDetailPage />));

    expect(await screen.findByText(/Plan "Prod plan" requires approval within 8h/)).toBeInTheDocument();
  });

  it('explains the default window, with no unknown hours, when the datasource has no plan', async () => {
    getQueryMock.mockResolvedValue(timedOut(null, null));

    render(wrap(<QueryDetailPage />));

    expect(await screen.findByText(/has no review plan, and no administrator decided/)).toBeInTheDocument();
    expect(screen.queryByText(/\?h/)).toBeNull();
  });
});

describe('QueryDetailPage — SQL review findings (#865)', () => {
  beforeEach(() => {
    getQueryMock.mockReset();
    useAuthStore.setState({ user: null, accessToken: null });
  });

  it('renders the findings card with the escalation note when a BLOCK rule fired', async () => {
    setUser('REVIEWER');
    getQueryMock.mockResolvedValue({
      ...failedQuery(),
      sql_review_findings: [
        { rule_id: 'select_star', severity: 'BLOCK', statement_index: 0, line_number: 1, message: 'Star' },
        { rule_id: 'missing_limit_on_select', severity: 'WARN', statement_index: 0, message: 'Limit' },
      ],
    });

    render(wrap(<QueryDetailPage />));

    const card = await screen.findByTestId('sql-review-findings-card');
    expect(card).toHaveTextContent('1 blocking rule fired at submission');
    expect(screen.getAllByTestId('sql-review-finding')).toHaveLength(2);
    expect(card).toHaveTextContent('Star');
    expect(card).toHaveTextContent('Statement 1');
  });

  it('omits the card entirely for a clean query', async () => {
    setUser('REVIEWER');
    getQueryMock.mockResolvedValue({ ...failedQuery(), sql_review_findings: [] });

    render(wrap(<QueryDetailPage />));

    await screen.findAllByText('AI analysis failed');
    expect(screen.queryByTestId('sql-review-findings-card')).not.toBeInTheDocument();
  });
});

describe('QueryDetailPage — notice placement', () => {
  beforeEach(() => {
    getQueryMock.mockReset();
    setUser('REVIEWER');
  });

  const policy = {
    policy_id: 'p-1',
    policy_name: 'Weekend freeze',
    action: 'ESCALATE' as const,
    reason: 'outside business hours',
    source: 'POLICY' as const,
    decision_hook_id: null,
  };

  it('keeps a problem as a banner and moves context into the side card', async () => {
    const q = pendingReviewQuery();
    q.escalated_at = '2026-08-17T09:00:00Z';
    q.escalation_after_hours = 4;
    getQueryMock.mockResolvedValue({ ...q, matched_policy: policy } as QueryDetail);

    const { container } = render(wrap(<QueryDetailPage />));

    const escalation = await screen.findByTestId('escalation-banner');
    expect(escalation).toHaveClass('ant-alert');
    expect(escalation.closest('.qd-main')).not.toBeNull();

    const card = container.querySelector('.qd-side .qd-notices') as HTMLElement;
    expect(card).toHaveTextContent('Weekend freeze');
    expect(card).toHaveTextContent('outside business hours');
    expect(card.querySelector('.ant-alert')).toBeNull();
    expect(screen.getByText('How this request was handled')).toBeInTheDocument();
  });

  it('puts the decision before the SQL and the context after it where the columns stack (#1515)', async () => {
    const q = pendingReviewQuery();
    getQueryMock.mockResolvedValue({ ...q, matched_policy: policy } as QueryDetail);
    const columns = (view: HTMLElement) =>
      [...view.querySelectorAll('.qd-main, .qd-decision, .qd-notices')].map(
        (el) => el.className.split(' ')[0],
      );

    const desktop = render(wrap(<QueryDetailPage />));
    await screen.findByText('How this request was handled');
    expect(columns(desktop.container)).toEqual(['qd-main', 'qd-decision', 'qd-notices']);
    expect(desktop.container.querySelectorAll('.qd-side')).toHaveLength(1);
    desktop.unmount();

    const media = vi.spyOn(window, 'matchMedia').mockImplementation(matchMediaAt(375));
    try {
      const phone = render(wrap(<QueryDetailPage />));
      await screen.findByText('How this request was handled');
      expect(columns(phone.container)).toEqual(['qd-decision', 'qd-main', 'qd-notices']);
    } finally {
      media.mockRestore();
    }
  });

  it('keeps a warning above the decision on a narrow screen (#1515)', async () => {
    getQueryMock.mockResolvedValue({
      ...pendingReviewQuery(),
      decision_hook: {
        decision_hook_id: 'dh-1',
        decision_hook_name: 'OPA gate',
        outcome: 'FAILED',
        failure: 'TIMEOUT',
        reason: null,
      },
    } as QueryDetail);
    const media = vi.spyOn(window, 'matchMedia').mockImplementation(matchMediaAt(375));
    try {
      const { container } = render(wrap(<QueryDetailPage />));
      const warning = await screen.findByText(/OPA gate/);
      const decision = container.querySelector('.qd-decision')!;
      expect(
        warning.compareDocumentPosition(decision) & Node.DOCUMENT_POSITION_FOLLOWING,
      ).toBeTruthy();
    } finally {
      media.mockRestore();
    }
  });

  it('shows no side card when there is nothing to explain', async () => {
    getQueryMock.mockResolvedValue(pendingReviewQuery());
    const { container } = render(wrap(<QueryDetailPage />));
    await waitFor(() => expect(getQueryMock).toHaveBeenCalled());
    await screen.findAllByText(/Approve/);
    expect(container.querySelector('.qd-notices')).toBeNull();
    expect(screen.queryByText('How this request was handled')).toBeNull();
  });

  it('keeps a failed decision hook as a banner but lists a successful one as context', async () => {
    const hook = {
      decision_hook_id: 'dh-1',
      decision_hook_name: 'OPA gate',
      outcome: 'FAILED' as const,
      failure: 'TIMEOUT' as const,
      reason: null,
    };
    getQueryMock.mockResolvedValue({ ...pendingReviewQuery(), decision_hook: hook } as QueryDetail);
    const first = render(wrap(<QueryDetailPage />));
    expect(await screen.findByTestId('decision-hook-alert')).toHaveClass('ant-alert');
    first.unmount();

    getQueryMock.mockResolvedValue({
      ...pendingReviewQuery(),
      decision_hook: { ...hook, outcome: 'ESCALATE', failure: null, reason: 'pii' },
    } as QueryDetail);
    render(wrap(<QueryDetailPage />));
    const row = await screen.findByTestId('decision-hook-alert');
    expect(row).toHaveClass('qd-notice');
    expect(row).toHaveTextContent('pii');
  });
});

describe('QueryDetailPage — why this outcome (#1452)', () => {
  beforeEach(() => {
    getQueryMock.mockReset();
    setUser('REVIEWER');
  });

  it('explains the outcome above the timeline and leaves the existing notices in place', async () => {
    getQueryMock.mockResolvedValue({
      ...pendingReviewQuery(),
      status: 'APPROVED',
      decision_explanation: { cause: 'ROUTING_POLICY_APPROVED', factors: [] },
      matched_policy: {
        policy_id: 'p-1',
        policy_name: 'Trusted reads',
        action: 'AUTO_APPROVE',
        reason: 'low risk',
        source: 'POLICY',
        decision_hook_id: null,
      },
      approved_by_grant: {
        grant_id: 'g-1',
        approver_id: 'u-9',
        approver_email: 'gina@example.com',
        approved_at: '2026-12-01T10:00:00Z',
        expires_at: '2027-01-01T10:00:00Z',
      },
    } as QueryDetail);

    const { container } = render(wrap(<QueryDetailPage />));

    const card = await screen.findByTestId('query-outcome');
    expect(card).toHaveTextContent('Routing policy "Trusted reads" approved this query automatically.');
    expect(card).not.toHaveTextContent('gina@example.com');
    const timelineStage = screen.getByText('Human review');
    expect(
      card.compareDocumentPosition(timelineStage) & Node.DOCUMENT_POSITION_FOLLOWING,
    ).toBeTruthy();

    const notices = container.querySelector('.qd-notices') as HTMLElement;
    expect(notices).toHaveTextContent('Auto-decided by routing policy (Auto-approve)');
    expect(notices).toHaveTextContent('Policy "Trusted reads" — low risk');
    expect(notices).toHaveTextContent('Auto-approved under an access grant');
    expect(getQueryMock).toHaveBeenCalledOnce();
  });

  it('moves the reader and the focus to the SQL review findings', async () => {
    getQueryMock.mockResolvedValue({
      ...pendingReviewQuery(),
      decision_explanation: {
        cause: 'REVIEW_PLAN_REQUIRES_REVIEW',
        factors: ['SQL_REVIEW_BLOCK'],
      },
      sql_review_findings: [
        {
          rule_id: 'select_star',
          severity: 'BLOCK',
          statement_index: 0,
          line_number: 1,
          message: 'SELECT * returns every column',
        },
      ],
    } as QueryDetail);
    const scrollIntoView = vi.fn();
    Element.prototype.scrollIntoView = scrollIntoView;
    try {
      render(wrap(<QueryDetailPage />));
      fireEvent.click(await screen.findByRole('button', { name: 'Show the findings' }));
      expect(scrollIntoView).toHaveBeenCalledOnce();
      expect(document.activeElement).toContainElement(
        screen.getByTestId('sql-review-findings-card'),
      );
    } finally {
      Reflect.deleteProperty(Element.prototype, 'scrollIntoView');
    }
  });

  it('renders no card for a query without an explanation', async () => {
    getQueryMock.mockResolvedValue(pendingReviewQuery());
    render(wrap(<QueryDetailPage />));
    await screen.findAllByText(/Approve/);
    expect(screen.queryByTestId('query-outcome')).toBeNull();
  });
});

describe('QueryDetailPage — ships in deployment (#1035)', () => {
  beforeEach(() => {
    getQueryMock.mockReset();
    useAuthStore.setState({ user: null, accessToken: null });
  });

  it('names the deployments that ship the query', async () => {
    setUser('REVIEWER');
    getQueryMock.mockResolvedValue(pendingReviewQuery());
    listDeploymentRequestsMock.mockResolvedValueOnce({
      content: [
        {
          id: 'd-1',
          pipeline_name: 'payments-api',
          environment_name: 'production',
          version: '2.4.1',
          status: 'APPROVED',
        },
      ],
    });

    render(wrap(<QueryDetailPage />));

    expect(await screen.findByTestId('ships-in-deployment')).toHaveTextContent(
      'payments-api · production · 2.4.1',
    );
    expect(listDeploymentRequestsMock).toHaveBeenCalledWith({ query_request_id: 'q-1', size: 20 });
  });
});

describe('QueryDetailPage — results-first layout', () => {
  beforeEach(() => {
    getQueryMock.mockReset();
    getQueryDiffMock.mockReset();
    executeQueryMock.mockReset();
    getQueryDiffMock.mockRejectedValue(buildAxiosError(404, {}));
    useAuthStore.setState({ user: null, accessToken: null });
  });

  function toggle(name: string) {
    return screen.getByRole('button', { name });
  }

  it('puts the results of an executed read ahead of the cards that led up to the run', async () => {
    setUser('ANALYST', 'u-submitter');
    getQueryMock.mockResolvedValue(executedQuery());

    render(wrap(<QueryDetailPage />));

    const results = await screen.findByTestId('results-table-stub');
    const ai = toggle('AI analysis');
    expect(
      results.compareDocumentPosition(ai) & Node.DOCUMENT_POSITION_FOLLOWING,
    ).toBeTruthy();
    // The run's numbers live in the summary strip, so the stat card is not repeated.
    const summary = screen.getByTestId('query-summary');
    expect(summary).toHaveTextContent('Select');
    expect(summary).toHaveTextContent('duration');
    expect(screen.queryByText('Execution result')).toBeNull();
  });

  it('folds the pre-run cards once the query has run and opens one on demand', async () => {
    setUser('ANALYST', 'u-submitter');
    getQueryMock.mockResolvedValue(executedQuery());

    render(wrap(<QueryDetailPage />));
    await screen.findByTestId('results-table-stub');

    for (const name of ['Justification', 'AI analysis', 'Cost estimate']) {
      expect(toggle(name)).toHaveAttribute('aria-expanded', 'false');
    }
    // The folded justification still says what it was.
    const justification = toggle('Justification');
    const header = justification.parentElement as HTMLElement;
    expect(within(header).getByText('ticket-42')).toBeInTheDocument();
    const body = document.getElementById(justification.getAttribute('aria-controls')!);
    expect(body).not.toBeVisible();

    fireEvent.click(justification);

    expect(justification).toHaveAttribute('aria-expanded', 'true');
    expect(body).toBeVisible();
    expect(within(header).queryByText('ticket-42')).toBeNull();
  });

  it('leaves the cards open while the query is still in review', async () => {
    setUser('REVIEWER');
    getQueryMock.mockResolvedValue(pendingReviewQuery());

    render(wrap(<QueryDetailPage />));
    await screen.findByText('fine');

    for (const name of ['Justification', 'AI analysis', 'Cost estimate']) {
      expect(toggle(name)).toHaveAttribute('aria-expanded', 'true');
    }
    // No run yet: the summary carries type and risk only.
    expect(screen.getByTestId('query-summary')).not.toHaveTextContent('duration');
  });

  it('folds the cards when an open page sees the query execute', async () => {
    setUser('ANALYST', 'u-submitter');
    const approved = pendingReviewQuery();
    approved.status = 'APPROVED';
    getQueryMock.mockResolvedValueOnce(approved).mockResolvedValue(executedQuery());
    executeQueryMock.mockResolvedValue({ status: 'EXECUTED' });

    render(wrap(<QueryDetailPage />));
    expect(await screen.findByRole('button', { name: 'AI analysis' })).toHaveAttribute(
      'aria-expanded',
      'true',
    );

    fireEvent.click(screen.getByRole('button', { name: /Execute/ }));

    await screen.findByTestId('results-table-stub');
    expect(toggle('AI analysis')).toHaveAttribute('aria-expanded', 'false');
  });

  it('keeps the stat card for an executed write and shows no results table', async () => {
    setUser('ANALYST', 'u-submitter');
    const q = executedQuery();
    q.query_type = 'UPDATE';
    q.sql_text = 'UPDATE t SET a = 1 WHERE id = 2';
    getQueryMock.mockResolvedValue(q);

    render(wrap(<QueryDetailPage />));

    expect(await screen.findByText('Execution result')).toBeInTheDocument();
    expect(screen.queryByTestId('results-table-stub')).toBeNull();
    expect(screen.getByTestId('query-summary')).not.toHaveTextContent('duration');
  });

  it('counts the findings in the folded SQL review card', async () => {
    setUser('ANALYST', 'u-submitter');
    getQueryMock.mockResolvedValue({
      ...executedQuery(),
      sql_review_findings: [
        { rule_id: 'select_star', severity: 'WARN', statement_index: 0, message: 'Star' },
        { rule_id: 'missing_limit_on_select', severity: 'WARN', statement_index: 0, message: 'Limit' },
      ],
    });

    render(wrap(<QueryDetailPage />));
    await screen.findByTestId('results-table-stub');

    const review = toggle('SQL review findings');
    expect(review).toHaveAttribute('aria-expanded', 'false');
    expect(within(review.parentElement as HTMLElement).getByText('2 findings')).toBeInTheDocument();
  });

  it('caps a long statement after the run and expands it on request', async () => {
    setUser('ANALYST', 'u-submitter');
    const q = executedQuery();
    q.sql_text = Array.from({ length: 20 }, (_, i) => `SELECT ${i}`).join('\nUNION ALL\n');
    getQueryMock.mockResolvedValue(q);

    const { container } = render(wrap(<QueryDetailPage />));
    await screen.findByTestId('results-table-stub');

    const pre = container.querySelector('pre') as HTMLElement;
    expect(pre.style.maxHeight).toBe('270px');
    const more = screen.getByRole('button', { name: 'Show full SQL' });
    expect(more).toHaveAttribute('aria-expanded', 'false');

    fireEvent.click(more);

    expect(pre.style.maxHeight).toBe('');
    expect(screen.getByRole('button', { name: 'Show less' })).toHaveAttribute(
      'aria-expanded',
      'true',
    );
  });

  it('labels the row count of a read as rows returned, not rows affected', async () => {
    setUser('ANALYST', 'u-submitter');
    getQueryMock.mockResolvedValue(executedQuery());

    render(wrap(<QueryDetailPage />));
    await screen.findByTestId('results-table-stub');

    const summary = screen.getByTestId('query-summary');
    expect(summary).toHaveTextContent('rows returned 12');
    expect(summary).not.toHaveTextContent('rows affected');
  });

  it('treats a failed run like an executed one: failure card first, the rest folded', async () => {
    setUser('ANALYST', 'u-submitter');
    const q = failedExecutionQuery();
    q.sql_text = Array.from({ length: 20 }, (_, i) => `SELECT ${i}`).join('\nUNION ALL\n');
    getQueryMock.mockResolvedValue(q);

    const { container } = render(wrap(<QueryDetailPage />));

    const failure = await screen.findByText('Error detail');
    const ai = toggle('AI analysis');
    expect(
      failure.compareDocumentPosition(ai) & Node.DOCUMENT_POSITION_FOLLOWING,
    ).toBeTruthy();
    for (const name of ['Justification', 'AI analysis', 'Cost estimate']) {
      expect(toggle(name)).toHaveAttribute('aria-expanded', 'false');
    }
    expect((container.querySelector('pre') as HTMLElement).style.maxHeight).toBe('270px');
    // A failed run has no numbers worth a strip.
    expect(screen.getByTestId('query-summary')).not.toHaveTextContent('duration');
  });

  it('caps a statement that is long on a single line', async () => {
    setUser('ANALYST', 'u-submitter');
    const q = executedQuery();
    q.sql_text = `SELECT ${Array.from({ length: 400 }, (_, i) => `col_${i}`).join(', ')} FROM t`;
    getQueryMock.mockResolvedValue(q);

    const { container } = render(wrap(<QueryDetailPage />));
    await screen.findByTestId('results-table-stub');

    expect((container.querySelector('pre') as HTMLElement).style.maxHeight).toBe('270px');
  });

  it('does not carry an opened card or expanded SQL over to the next query', async () => {
    setUser('ANALYST', 'u-submitter');
    const longSql = Array.from({ length: 20 }, (_, i) => `SELECT ${i}`).join('\nUNION ALL\n');
    getQueryMock.mockImplementation((id: string) =>
      Promise.resolve({ ...executedQuery(), id, sql_text: longSql }),
    );
    getQueryDiffMock.mockReset();
    // Each query links to the other, so the reader can go there and come back.
    getQueryDiffMock.mockImplementation((id: string) =>
      Promise.resolve({
        current_run_id: id,
        previous_run_id: id === 'q-1' ? 'q-prev' : 'q-1',
        rows_affected_delta: 0,
        execution_ms_delta: 0,
        row_count_delta: 0,
      }),
    );

    const { container } = render(wrap(<QueryDetailPage />));
    await screen.findByTestId('results-table-stub');
    fireEvent.click(toggle('Justification'));
    fireEvent.click(screen.getByRole('button', { name: 'Show full SQL' }));
    expect(toggle('Justification')).toHaveAttribute('aria-expanded', 'true');

    fireEvent.click(await screen.findByText(/View previous run/));

    await waitFor(() => expect(getQueryMock).toHaveBeenCalledWith('q-prev'));
    await waitFor(() =>
      expect(toggle('Justification')).toHaveAttribute('aria-expanded', 'false'),
    );
    expect((container.querySelector('pre') as HTMLElement).style.maxHeight).toBe('270px');
    expect(screen.getByRole('button', { name: 'Show full SQL' })).toBeInTheDocument();

    // Back to the first query, which is cached: the page renders it without a loading state in
    // between, so only the per-query card keys keep the card opened here from arriving open.
    fireEvent.click(toggle('Justification'));
    expect(toggle('Justification')).toHaveAttribute('aria-expanded', 'true');
    await waitFor(() => expect(getQueryDiffMock).toHaveBeenCalledWith('q-prev'));
    fireEvent.click(await screen.findByText(/View previous run/));

    await waitFor(() => expect(screen.getAllByText('q-1').length).toBeGreaterThan(0));
    expect(toggle('Justification')).toHaveAttribute('aria-expanded', 'false');
  });

  it('never caps a short statement, or a long one that has not run', async () => {
    setUser('REVIEWER');
    const q = pendingReviewQuery();
    q.status = 'APPROVED';
    q.sql_text = Array.from({ length: 20 }, (_, i) => `SELECT ${i}`).join('\nUNION ALL\n');
    getQueryMock.mockResolvedValue(q);

    const { container } = render(wrap(<QueryDetailPage />));
    await screen.findByText('fine');

    expect((container.querySelector('pre') as HTMLElement).style.maxHeight).toBe('');
    expect(screen.queryByRole('button', { name: 'Show full SQL' })).toBeNull();
  });
});

describe('QueryDetailPage — data change ledger (#1656)', () => {
  beforeEach(() => {
    getQueryMock.mockReset();
    setUser('ANALYST', 'u-submitter');
  });

  async function renderQuery(patch: Partial<QueryDetail>) {
    getQueryMock.mockResolvedValue({ ...failedQuery(), ...patch });
    render(wrap(<QueryDetailPage />));
    // A query that ran folds its justification, which then shows in the summary as well.
    await screen.findAllByText(/ticket-42/);
  }

  it.each([
    ['UPDATE', 'EXECUTED'],
    ['DELETE', 'EXECUTED'],
    ['UPDATE', 'FAILED'],
    ['INSERT', 'EXECUTED'],
  ] as const)('asks for the recorded changes of an %s that %s', async (query_type, status) => {
    await renderQuery({ query_type, status });
    expect(screen.getByTestId('data-changes-stub')).toHaveTextContent('q-1');
  });

  it.each([
    ['UPDATE', 'APPROVED'],
    ['DDL', 'EXECUTED'],
    ['SELECT', 'EXECUTED'],
  ] as const)('does not for an %s that is %s', async (query_type, status) => {
    await renderQuery({ query_type, status });
    expect(screen.queryByTestId('data-changes-stub')).not.toBeInTheDocument();
  });
});

describe('QueryDetailPage — nudge and resubmission (#1458)', () => {
  beforeEach(() => {
    getQueryMock.mockReset();
    cancelQueryMock.mockReset();
    setUser('ANALYST', 'u-submitter');
  });

  const show = async (overrides: Partial<QueryDetail>) => {
    getQueryMock.mockResolvedValue({ ...pendingReviewQuery(), ...overrides });
    const view = render(wrap(<QueryDetailPage />));
    await screen.findByTestId('query-summary');
    return view;
  };

  it.each<QueryDetail['status']>(['REJECTED', 'TIMED_OUT', 'FAILED', 'CANCELLED'])(
    'opens the editor with a %s query of the viewer',
    async (status) => {
      await show({ status });
      fireEvent.click(screen.getByText('Edit and resubmit'));
      expect(screen.getByTestId('location')).toHaveTextContent('/editor?resubmit=q-1');
    },
  );

  it.each<[string, Partial<QueryDetail>]>([
    ['a query in review', { status: 'PENDING_REVIEW' }],
    ['an executed query', { status: 'EXECUTED' }],
    ['a run of a series', { status: 'FAILED', recurring_parent_id: 'q-0' }],
  ])('does not offer Edit and resubmit for %s', async (_name, overrides) => {
    await show(overrides);
    expect(screen.queryByText('Edit and resubmit')).toBeNull();
  });

  it('offers neither action to anyone but the submitter', async () => {
    setUser('ADMIN');
    const { unmount } = await show({ status: 'REJECTED' });
    expect(screen.queryByText('Edit and resubmit')).toBeNull();
    unmount();

    await show(changesRequestedQuery());
    expect(screen.queryByText('Cancel and edit')).toBeNull();
  });

  it('shows the nudge only when the server says so', async () => {
    const { unmount } = await show({ nudge_available_at: '2026-01-01T00:00:00Z' });
    expect(screen.getByText('Nudge reviewers').closest('button')).toBeEnabled();
    unmount();

    await show({});
    expect(screen.queryByText('Nudge reviewers')).toBeNull();
  });

  const cancelAndEdit = async () => {
    await show(changesRequestedQuery());
    fireEvent.click(screen.getByText('Cancel and edit'));
    await screen.findByText('Cancel this query and edit it?');
    expect(cancelQueryMock).not.toHaveBeenCalled();
    fireEvent.click(screen.getAllByText('Cancel and edit').at(-1)!);
  };

  it('cancels first, then opens the editor', async () => {
    cancelQueryMock.mockResolvedValue(undefined);
    await cancelAndEdit();
    expect(await screen.findByTestId('location')).toHaveTextContent('/editor?resubmit=q-1');
    expect(cancelQueryMock.mock.calls).toEqual([['q-1']]);
  });

  it('stays on the page when the query could not be cancelled', async () => {
    cancelQueryMock.mockRejectedValue(buildAxiosError(409, { detail: 'Already decided' }));
    await cancelAndEdit();
    await waitFor(() => expect(document.querySelector('.ant-message-error')).not.toBeNull());
    expect(screen.queryByTestId('location')).toBeNull();
  });

  it('links both ways between a query and its resubmission', async () => {
    await show({
      resubmission_of: { id: 'older-query', status: 'REJECTED' },
      resubmitted_as_id: 'newer-query',
    });
    expect(within(screen.getByTestId('resubmission-link-of')).getByRole('link')).toHaveAttribute(
      'href',
      '/queries/older-query',
    );
    expect(within(screen.getByTestId('resubmission-link-as')).getByRole('link')).toHaveAttribute(
      'href',
      '/queries/newer-query',
    );
  });
});
