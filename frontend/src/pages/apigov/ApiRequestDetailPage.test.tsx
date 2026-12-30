import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { act, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { MemoryRouter, Route, Routes, useLocation } from 'react-router-dom';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { App as AntdApp } from 'antd';
import { AxiosError, type AxiosResponse } from 'axios';
import type { ReactNode } from 'react';
import '@/i18n';
import { SYSTEM_ROLE_PERMISSIONS } from '@/mocks/systemRolePermissions';
import { useAuthStore } from '@/store/authStore';
import type { ApiRequest, QueryStatus } from '@/types/api';

const mocks = vi.hoisted(() => ({
  getApiRequest: vi.fn(),
  replayApiRequest: vi.fn(),
  executeApiRequest: vi.fn(),
  cancelApiRequest: vi.fn(),
  approveApiReview: vi.fn(),
  rejectApiReview: vi.fn(),
  downloadApiResponse: vi.fn(),
  listApiRequestOccurrences: vi.fn(),
}));

vi.mock('@/api/apiRequests', async () => {
  const actual = await vi.importActual<typeof import('@/api/apiRequests')>('@/api/apiRequests');
  return { ...actual, ...mocks };
});

vi.mock('./ApiResponseDiffCard', () => ({
  ApiResponseDiffCard: ({ request }: { request: ApiRequest }) => (
    <div data-testid="diff-card">{request.id}</div>
  ),
}));

const { default: ApiRequestDetailPage } = await import('./ApiRequestDetailPage');

function request(overrides: Partial<ApiRequest> = {}): ApiRequest {
  return {
    id: 'r-1',
    connector_id: 'c-1',
    connector_name: 'Payments API',
    submitted_by: 'u-me',
    submitted_by_email: 'me@example.com',
    operation_id: null,
    verb: 'GET',
    request_path: '/v1/charges',
    write: false,
    status: 'EXECUTED',
    submission_reason: 'USER_SUBMITTED',
    justification: 'audit',
    ai_analysis_id: null,
    ai_risk_level: 'LOW',
    ai_risk_score: 5,
    ai_summary: 'Reads charges',
    variable_overrides: { tenant: 'acme' },
    body_type: null,
    scheduled_for: null,
    trace_id: null,
    span_id: null,
    response_status_code: 200,
    response_duration_ms: 30,
    response_bytes: 12,
    response_truncated: true,
    response_snapshot: '{"ok":true}',
    response_snapshot_preview_truncated: true,
    response_content_type: 'application/json',
    error_message: null,
    created_at: '2026-11-01T10:00:00Z',
    decisions: [],
    ...overrides,
  };
}

function setUser(role: keyof typeof SYSTEM_ROLE_PERMISSIONS, id = 'u-me') {
  useAuthStore.setState({
    user: {
      id,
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

function axiosError(status: number, data: unknown): AxiosError {
  const response = { data, status, statusText: '', headers: {}, config: {} as never } as AxiosResponse;
  return new AxiosError('Request failed', undefined, undefined, undefined, response);
}

function LocationProbe() {
  const { pathname, search } = useLocation();
  return <div data-testid="location">{`${pathname}${search}`}</div>;
}

function wrap(node: ReactNode) {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  return (
    <QueryClientProvider client={client}>
      <MemoryRouter initialEntries={['/api-requests/r-1']}>
        <AntdApp>
          <Routes>
            <Route path="/api-requests/:id" element={<>{node}<LocationProbe /></>} />
            <Route path="/api-requests" element={<LocationProbe />} />
            <Route path="/api-editor" element={<LocationProbe />} />
          </Routes>
        </AntdApp>
      </MemoryRouter>
    </QueryClientProvider>
  );
}

async function openReplay() {
  fireEvent.click(await screen.findByText('Replay'));
  const dialog = await screen.findByRole('dialog');
  fireEvent.click(within(dialog).getByText('Replay'));
}

describe('ApiRequestDetailPage', () => {
  beforeEach(() => {
    for (const m of Object.values(mocks)) m.mockReset();
    setUser('ANALYST');
  });

  afterEach(() => {
    useAuthStore.setState({ user: null, accessToken: null });
  });

  it.each([
    ['PENDING_AI', 'Awaiting analysis…'],
    ['PENDING_REVIEW', 'No AI analysis is available for this request.'],
  ] as const)('says why a %s request has no AI summary (#580)', async (status, text) => {
    mocks.getApiRequest.mockResolvedValue(
      request({ status, ai_summary: undefined, ai_risk_level: undefined, ai_risk_score: undefined }),
    );
    render(wrap(<ApiRequestDetailPage />));

    expect(await screen.findByText(text)).toBeInTheDocument();
  });

  it('leaves PENDING_AI without a push (#580)', async () => {
    const waiting = { ai_summary: undefined, ai_risk_level: undefined, ai_risk_score: undefined };
    mocks.getApiRequest.mockResolvedValueOnce(request({ ...waiting, status: 'PENDING_AI' }));
    mocks.getApiRequest.mockResolvedValue(request({ ...waiting, status: 'PENDING_REVIEW' }));
    vi.useFakeTimers({ shouldAdvanceTime: true });
    try {
      render(wrap(<ApiRequestDetailPage />));
      await screen.findByText('Awaiting analysis…');
      await act(() => vi.advanceTimersByTimeAsync(3_500));
      expect(await screen.findByText('No AI analysis is available for this request.')).toBeInTheDocument();
    } finally {
      vi.useRealTimers();
    }
  });

  it('renders the request, its cards and the diff card for an executed call', async () => {
    mocks.getApiRequest.mockResolvedValue(request());
    render(wrap(<ApiRequestDetailPage />));
    expect(await screen.findByText('GET /v1/charges')).toBeInTheDocument();
    expect(screen.getByText('Reads charges')).toBeInTheDocument();
    expect(screen.getByText('acme')).toBeInTheDocument();
    expect(screen.getByTestId('diff-card')).toHaveTextContent('r-1');
    expect(screen.getByText('Truncated')).toBeInTheDocument();
  });

  it('shows the not-found state', async () => {
    mocks.getApiRequest.mockRejectedValue(axiosError(404, {}));
    render(wrap(<ApiRequestDetailPage />));
    expect(await screen.findByText('Request not found')).toBeInTheDocument();
  });

  describe('nudge and resubmission (#1458)', () => {
    it.each<QueryStatus>(['REJECTED', 'TIMED_OUT', 'FAILED', 'CANCELLED'])(
      'offers Edit and resubmit to the submitter of a %s request',
      async (status) => {
        mocks.getApiRequest.mockResolvedValue(request({ status }));
        render(wrap(<ApiRequestDetailPage />));
        fireEvent.click(await screen.findByText('Edit and resubmit'));
        expect(screen.getByTestId('location')).toHaveTextContent('/api-editor?resubmit=r-1');
      },
    );

    it.each<[string, Partial<ApiRequest>]>([
      ['a pending request', { status: 'PENDING_REVIEW' }],
      ['an executed request', { status: 'EXECUTED' }],
      ['a run of a series', { status: 'FAILED', recurring_parent_id: 'r-0' }],
      ["someone else's request", { status: 'REJECTED', submitted_by: 'u-other' }],
    ])('does not offer it for %s', async (_name, overrides) => {
      mocks.getApiRequest.mockResolvedValue(request(overrides));
      render(wrap(<ApiRequestDetailPage />));
      await screen.findByText('GET /v1/charges');
      expect(screen.queryByText('Edit and resubmit')).toBeNull();
    });

    it('offers the nudge only when the server says so', async () => {
      mocks.getApiRequest.mockResolvedValue(
        request({ status: 'PENDING_REVIEW', nudge_available_at: '2026-01-01T00:00:00Z' }),
      );
      const { unmount } = render(wrap(<ApiRequestDetailPage />));
      expect((await screen.findByText('Nudge reviewers')).closest('button')).toBeEnabled();
      unmount();

      mocks.getApiRequest.mockResolvedValue(request({ status: 'PENDING_REVIEW' }));
      render(wrap(<ApiRequestDetailPage />));
      await screen.findByText('GET /v1/charges');
      expect(screen.queryByText('Nudge reviewers')).toBeNull();
    });

    it('links both ways between a request and its resubmission', async () => {
      mocks.getApiRequest.mockResolvedValue(
        request({
          resubmission_of: { id: 'older-request', status: 'REJECTED' },
          resubmitted_as_id: 'newer-request',
        }),
      );
      render(wrap(<ApiRequestDetailPage />));
      const older = await screen.findByTestId('resubmission-link-of');
      expect(within(older).getByRole('link')).toHaveAttribute('href', '/api-requests/older-request');
      const newer = screen.getByTestId('resubmission-link-as');
      expect(within(newer).getByRole('link')).toHaveAttribute('href', '/api-requests/newer-request');
    });
  });

  describe('replay', () => {
    it.each<QueryStatus>(['EXECUTED', 'FAILED', 'REJECTED', 'TIMED_OUT', 'CANCELLED'])(
      'offers Replay to the submitter of a %s request',
      async (status) => {
        mocks.getApiRequest.mockResolvedValue(request({ status, response_snapshot: null }));
        render(wrap(<ApiRequestDetailPage />));
        expect(await screen.findByText('Replay')).toBeInTheDocument();
        expect(screen.queryByTestId('diff-card')).toBeNull();
      },
    );

    it.each<QueryStatus>(['PENDING_AI', 'PENDING_REVIEW', 'APPROVED'])(
      'hides Replay while the request is %s',
      async (status) => {
        mocks.getApiRequest.mockResolvedValue(request({ status }));
        render(wrap(<ApiRequestDetailPage />));
        await screen.findByText('GET /v1/charges');
        expect(screen.queryByText('Replay')).toBeNull();
      },
    );

    it('hides Replay from someone who did not submit the request', async () => {
      setUser('ADMIN', 'u-admin');
      mocks.getApiRequest.mockResolvedValue(request());
      render(wrap(<ApiRequestDetailPage />));
      await screen.findByText('GET /v1/charges');
      expect(screen.queryByText('Replay')).toBeNull();
    });

    it('confirms, then navigates to the new request', async () => {
      mocks.getApiRequest.mockResolvedValue(request());
      mocks.replayApiRequest.mockResolvedValue({ ...request({ id: 'r-9', status: 'PENDING_AI' }), dropped_variable_override_count: 0 });
      render(wrap(<ApiRequestDetailPage />));
      await openReplay();
      await waitFor(() => expect(screen.getByTestId('location')).toHaveTextContent('/api-requests/r-9'));
      expect(mocks.replayApiRequest.mock.calls[0]?.[0]).toBe('r-1');
      expect(await screen.findByText('Replay submitted')).toBeInTheDocument();
    });

    it('warns when variable overrides were dropped', async () => {
      mocks.getApiRequest.mockResolvedValue(request());
      mocks.replayApiRequest.mockResolvedValue({ ...request({ id: 'r-9' }), dropped_variable_override_count: 2 });
      render(wrap(<ApiRequestDetailPage />));
      await openReplay();
      expect(await screen.findByText(/2 variable override\(s\) you can no longer set/)).toBeInTheDocument();
    });

    it('maps a 422 operation-unavailable error', async () => {
      mocks.getApiRequest.mockResolvedValue(request());
      mocks.replayApiRequest.mockRejectedValue(axiosError(422, { error: 'API_REPLAY_OPERATION_UNAVAILABLE' }));
      render(wrap(<ApiRequestDetailPage />));
      await openReplay();
      expect(await screen.findByText(/no longer in the connector's catalog/)).toBeInTheDocument();
      expect(screen.getByTestId('location')).toHaveTextContent('/api-requests/r-1');
    });

    it('maps a 409 invalid-state error', async () => {
      mocks.getApiRequest.mockResolvedValue(request());
      mocks.replayApiRequest.mockRejectedValue(axiosError(409, { error: 'API_REQUEST_INVALID_STATE' }));
      render(wrap(<ApiRequestDetailPage />));
      await openReplay();
      expect(await screen.findByText('Only finished requests can be replayed.')).toBeInTheDocument();
    });

    it('does not replay when the modal is cancelled', async () => {
      mocks.getApiRequest.mockResolvedValue(request());
      render(wrap(<ApiRequestDetailPage />));
      fireEvent.click(await screen.findByText('Replay'));
      const dialog = await screen.findByRole('dialog');
      fireEvent.click(within(dialog).getByText('Cancel'));
      expect(mocks.replayApiRequest).not.toHaveBeenCalled();
    });
  });

  describe('reviewers and approval progress (#1360)', () => {
    const bob = { id: 'u-bob', email: 'bob@example.com', display_name: 'Bob', role: 'REVIEWER' };
    const carol = { id: 'u-carol', email: 'carol@example.com', display_name: 'Carol', role: 'ADMIN' };

    it('names decided and awaited approvers while the request is in review', async () => {
      mocks.getApiRequest.mockResolvedValue(
        request({
          status: 'PENDING_REVIEW',
          decisions: [
            {
              id: 'd-1',
              reviewer_id: 'u-bob',
              reviewer: bob,
              decision: 'APPROVED',
              comment: 'looks fine',
              stage: 1,
              decided_at: '2026-11-01T11:00:00Z',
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
                pending_approvers: [{ user: carol }, { role: 'REVIEWER' }],
              },
            ],
          },
        }),
      );
      const { container } = render(wrap(<ApiRequestDetailPage />));

      expect(await screen.findByText('1 of 2 approvals')).toBeInTheDocument();
      const rows = Array.from(container.querySelectorAll('.af-timeline-approvers li')).map(
        (li) => li.textContent,
      );
      // The decided row also carries when it was decided and the comment left with it (#1367).
      expect(rows[0]).toMatch(/^Bob \(Reviewer\) — Approved · .+"looks fine"$/);
      expect(rows.slice(1)).toEqual(['Carol (Admin) — Pending', 'Any Reviewer — Pending']);
      // The decisions table names the reviewer too.
      const table = screen.getByText('looks fine').closest('table') as HTMLElement;
      expect(within(table).getByText('Bob')).toBeInTheDocument();
      expect(within(table).getByText('(Reviewer)')).toBeInTheDocument();
      expect(within(table).getByText('looks fine')).toBeInTheDocument();
    });

    it('shows the count alone when no approver is named', async () => {
      mocks.getApiRequest.mockResolvedValue(
        request({
          status: 'PENDING_REVIEW',
          review_progress: {
            current_stage: 1,
            required_approvals: 1,
            stages: [{ stage: 1, approvals_granted: 0, state: 'CURRENT', pending_approvers: [] }],
          },
        }),
      );
      const { container } = render(wrap(<ApiRequestDetailPage />));

      expect(await screen.findByText('0 of 1 approvals')).toBeInTheDocument();
      expect(container.querySelector('.af-timeline-approvers')).toBeNull();
    });

    it('keeps reviewer identity in the table after review, with no progress timeline', async () => {
      mocks.getApiRequest.mockResolvedValue(
        request({
          status: 'REJECTED',
          decisions: [
            {
              id: 'd-1',
              reviewer_id: 'u-bob',
              reviewer: bob,
              on_behalf_of: carol,
              decision: 'REJECTED',
              comment: null,
              stage: 1,
              decided_at: '2026-11-01T11:00:00Z',
            },
            {
              id: 'd-2',
              reviewer_id: 'u-gone',
              decision: 'REQUESTED_CHANGES',
              comment: null,
              stage: 1,
              decided_at: '2026-11-01T12:00:00Z',
            },
          ],
        }),
      );
      const { container } = render(wrap(<ApiRequestDetailPage />));

      expect(await screen.findByText('Bob')).toBeInTheDocument();
      expect(screen.getByTestId('on-behalf-of-tag')).toHaveTextContent('Carol');
      // A reviewer who no longer resolves falls back to the id.
      expect(screen.getByText('u-gone')).toBeInTheDocument();
      expect(container.querySelector('.af-timeline-approvers')).toBeNull();
      expect(screen.queryByText(/of \d+ approvals/)).not.toBeInTheDocument();
    });
  });

  it('executes an approved request', async () => {
    mocks.getApiRequest.mockResolvedValue(request({ status: 'APPROVED', response_snapshot: null }));
    mocks.executeApiRequest.mockResolvedValue(request());
    render(wrap(<ApiRequestDetailPage />));
    fireEvent.click(await screen.findByText('Execute'));
    expect(await screen.findByText('Request executed')).toBeInTheDocument();
  });

  describe('connector rate limit (#974)', () => {
    const throttled = () =>
      request({
        status: 'APPROVED',
        response_snapshot: null,
        throttled_until: '2026-11-10T10:01:00Z',
        throttle_count: 3,
      });

    it('shows the queued item with the throttle count, and the status stays Approved', async () => {
      mocks.getApiRequest.mockResolvedValue(throttled());
      render(wrap(<ApiRequestDetailPage />));
      const item = await screen.findByTestId('api-request-throttled');
      expect(item).toHaveTextContent(/Queued — retries at/);
      expect(item).toHaveTextContent('throttled 3 times');
      expect(screen.getAllByText('Approved').length).toBeGreaterThan(0);
    });

    it('omits the throttle count on a first throttle', async () => {
      mocks.getApiRequest.mockResolvedValue(
        request({ status: 'APPROVED', response_snapshot: null, throttled_until: '2026-11-10T10:01:00Z', throttle_count: 1 }),
      );
      render(wrap(<ApiRequestDetailPage />));
      expect(await screen.findByTestId('api-request-throttled')).not.toHaveTextContent('throttled');
    });

    it('lets the submitter cancel a throttled approved request', async () => {
      mocks.getApiRequest.mockResolvedValue(throttled());
      mocks.cancelApiRequest.mockResolvedValue(undefined);
      render(wrap(<ApiRequestDetailPage />));
      fireEvent.click(await screen.findByText('Cancel'));
      expect(await screen.findByText('Request cancelled')).toBeInTheDocument();
    });

    it('lets the submitter cancel a scheduled approved request', async () => {
      mocks.getApiRequest.mockResolvedValue(
        request({ status: 'APPROVED', response_snapshot: null, scheduled_for: '2026-11-11T09:00:00Z' }),
      );
      render(wrap(<ApiRequestDetailPage />));
      expect(await screen.findByText('Cancel')).toBeInTheDocument();
    });

    it('offers no cancel on an immediate approved request or to someone else', async () => {
      mocks.getApiRequest.mockResolvedValue(request({ status: 'APPROVED', response_snapshot: null }));
      const { unmount } = render(wrap(<ApiRequestDetailPage />));
      await screen.findByText('Execute');
      expect(screen.queryByText('Cancel')).not.toBeInTheDocument();
      unmount();

      setUser('ANALYST', 'u-other');
      mocks.getApiRequest.mockResolvedValue(throttled());
      render(wrap(<ApiRequestDetailPage />));
      await screen.findByText('Execute');
      expect(screen.queryByText('Cancel')).not.toBeInTheDocument();
    });

    it('warns on a 429 and refetches so the queued state appears', async () => {
      mocks.getApiRequest
        .mockResolvedValueOnce(request({ status: 'APPROVED', response_snapshot: null }))
        .mockResolvedValue(throttled());
      mocks.executeApiRequest.mockRejectedValue(
        axiosError(429, {
          error: 'API_CONNECTOR_QUOTA_EXCEEDED',
          detail: 'Rate limit reached; queued for retry',
          limitKind: 'MINUTE',
          retryAfterSeconds: 30,
          throttledUntil: '2026-11-10T10:01:00Z',
          queuedForRetry: true,
        }),
      );
      render(wrap(<ApiRequestDetailPage />));
      fireEvent.click(await screen.findByText('Execute'));
      expect(
        await screen.findByText('Rate limit reached; queued for retry (Calls per minute)'),
      ).toBeInTheDocument();
      expect(await screen.findByTestId('api-request-throttled')).toBeInTheDocument();
      expect(mocks.getApiRequest).toHaveBeenCalledTimes(2);
    });

    it('keeps the error path for any other execute failure', async () => {
      mocks.getApiRequest.mockResolvedValue(request({ status: 'APPROVED', response_snapshot: null }));
      mocks.executeApiRequest.mockRejectedValue(axiosError(502, { detail: 'Upstream failed' }));
      render(wrap(<ApiRequestDetailPage />));
      fireEvent.click(await screen.findByText('Execute'));
      expect(await screen.findByText('Upstream failed')).toBeInTheDocument();
      expect(mocks.getApiRequest).toHaveBeenCalledTimes(1);
    });
  });

  it('lets the submitter cancel a pending request and surfaces failures', async () => {
    mocks.getApiRequest.mockResolvedValue(request({ status: 'PENDING_REVIEW', response_snapshot: null }));
    mocks.cancelApiRequest.mockRejectedValueOnce(axiosError(409, { detail: 'already decided' }));
    render(wrap(<ApiRequestDetailPage />));
    fireEvent.click(await screen.findByText('Cancel'));
    expect(await screen.findByText('already decided')).toBeInTheDocument();
    mocks.cancelApiRequest.mockResolvedValueOnce(undefined);
    fireEvent.click(screen.getByText('Cancel'));
    expect(await screen.findByText('Request cancelled')).toBeInTheDocument();
  });

  it('lets a reviewer approve a request they did not submit', async () => {
    setUser('REVIEWER', 'u-reviewer');
    mocks.getApiRequest.mockResolvedValue(request({ status: 'PENDING_REVIEW', response_snapshot: null }));
    mocks.approveApiReview.mockResolvedValue({});
    render(wrap(<ApiRequestDetailPage />));
    fireEvent.click(await screen.findByText('Approve'));
    const dialog = await screen.findByRole('dialog');
    fireEvent.change(within(dialog).getByPlaceholderText('Comment'), { target: { value: ' fine ' } });
    fireEvent.click(within(dialog).getByText('OK'));
    await waitFor(() => expect(mocks.approveApiReview).toHaveBeenCalledWith('r-1', 'fine'));
    expect(await screen.findByText('Approved')).toBeInTheDocument();
  });

  it('lets a reviewer reject without a comment', async () => {
    setUser('REVIEWER', 'u-reviewer');
    mocks.getApiRequest.mockResolvedValue(request({ status: 'PENDING_REVIEW', response_snapshot: null }));
    mocks.rejectApiReview.mockResolvedValue({});
    render(wrap(<ApiRequestDetailPage />));
    fireEvent.click(await screen.findByText('Reject'));
    const dialog = await screen.findByRole('dialog');
    fireEvent.click(within(dialog).getByText('OK'));
    await waitFor(() => expect(mocks.rejectApiReview).toHaveBeenCalledWith('r-1', undefined));
  });

  it('downloads the full response and reports a failure', async () => {
    mocks.getApiRequest.mockResolvedValue(request());
    const createUrl = vi.fn(() => 'blob:x');
    const revokeUrl = vi.fn();
    Object.assign(URL, { createObjectURL: createUrl, revokeObjectURL: revokeUrl });
    mocks.downloadApiResponse.mockResolvedValueOnce({ blob: new Blob(['{}']), filename: 'r.json', contentType: 'application/json' });
    render(wrap(<ApiRequestDetailPage />));
    fireEvent.click(await screen.findByText('Download full response'));
    await waitFor(() => expect(revokeUrl).toHaveBeenCalledWith('blob:x'));
    mocks.downloadApiResponse.mockRejectedValueOnce(new Error('disk full'));
    fireEvent.click(screen.getByText('Download full response'));
    expect(await screen.findByText('disk full')).toBeInTheDocument();
  });

  it('navigates back to the list', async () => {
    mocks.getApiRequest.mockResolvedValue(request({ error_message: 'upstream 500' }));
    render(wrap(<ApiRequestDetailPage />));
    expect(await screen.findByText('upstream 500')).toBeInTheDocument();
    fireEvent.click(screen.getByText('Back'));
    await waitFor(() => expect(screen.getByTestId('location')).toHaveTextContent(/^\/api-requests$/));
  });

  describe('recurring series (#981)', () => {
    const series = (overrides: Partial<ApiRequest> = {}) =>
      request({
        status: 'APPROVED',
        response_snapshot: null,
        recurrence_rule: 'PT1H',
        recurrence_until: '2027-01-01T10:00:00Z',
        recurrence_next_run_at: '2026-12-24T10:00:00Z',
        ...overrides,
      });
    const occurrences = (content: ApiRequest[]) => ({
      content,
      page: 0,
      size: 10,
      total_elements: content.length,
      total_pages: 1,
    });

    beforeEach(() => {
      mocks.listApiRequestOccurrences.mockResolvedValue(
        occurrences([
          request({ id: 'run-0001-x', recurring_parent_id: 'r-1', pages_fetched: 3 }),
          request({ id: 'run-0002-x', recurring_parent_id: 'r-1', status: 'FAILED', error_message: 'Upstream 500' }),
        ]),
      );
    });

    it('shows an active series with its runs and no Execute', async () => {
      mocks.getApiRequest.mockResolvedValue(series());
      render(wrap(<ApiRequestDetailPage />));
      const banner = await screen.findByTestId('recurrence-banner');
      expect(banner).toHaveTextContent('Recurring series active');
      expect(banner).toHaveTextContent('Every hour');
      const run = await screen.findByText('run-0001');
      expect(run.closest('a')).toHaveAttribute('href', '/api-requests/run-0001-x');
      expect(screen.getByText('Upstream 500')).toBeInTheDocument();
      expect(screen.queryByText('Execute')).toBeNull();
      expect(mocks.listApiRequestOccurrences).toHaveBeenCalledWith('r-1', 0, 10);
    });

    // The server sets the cursor at submission and leaves it on a rejected or timed-out series.
    it.each([
      ['APPROVED' as const, true],
      ['REJECTED' as const, false],
      ['TIMED_OUT' as const, false],
    ])('polls a %s series: %s', async (status, polls) => {
      vi.useFakeTimers({ shouldAdvanceTime: true });
      try {
        mocks.getApiRequest.mockResolvedValue(series({ status }));
        render(wrap(<ApiRequestDetailPage />));
        await screen.findByText('GET /v1/charges');
        await act(() => vi.advanceTimersByTimeAsync(16_000));
        expect(mocks.getApiRequest.mock.calls.length > 1).toBe(polls);
      } finally {
        vi.useRealTimers();
      }
    });

    it('explains why a series was halted', async () => {
      mocks.getApiRequest.mockResolvedValue(
        series({ recurrence_next_run_at: null, recurrence_halted_reason: 'PERMISSION_EXPIRED' }),
      );
      render(wrap(<ApiRequestDetailPage />));
      const banner = await screen.findByTestId('recurrence-banner');
      expect(banner).toHaveTextContent('Recurring series halted');
      expect(banner).toHaveTextContent('access has expired');
      expect(screen.queryByText('Cancel series')).toBeNull();
    });

    it.each([
      ['completed', { recurrence_next_run_at: null }],
      ['cancelled', { status: 'CANCELLED' as const, recurrence_next_run_at: null }],
    ])('shows a %s series', async (state, overrides) => {
      mocks.getApiRequest.mockResolvedValue(series(overrides));
      render(wrap(<ApiRequestDetailPage />));
      expect(await screen.findByTestId('recurrence-banner')).toHaveTextContent(
        `Recurring series ${state}`,
      );
    });

    it('shows the rule but no banner or runs while the series is in review', async () => {
      mocks.getApiRequest.mockResolvedValue(
        series({ status: 'PENDING_REVIEW' }),
      );
      render(wrap(<ApiRequestDetailPage />));
      expect(await screen.findByText('Every hour')).toBeInTheDocument();
      expect(screen.queryByTestId('recurrence-banner')).toBeNull();
      expect(screen.queryByTestId('api-occurrences-card')).toBeNull();
    });

    it('links an occurrence back to its series', async () => {
      mocks.getApiRequest.mockResolvedValue(
        request({ status: 'APPROVED', recurring_parent_id: 'r-0', submission_reason: 'RECURRING' }),
      );
      render(wrap(<ApiRequestDetailPage />));
      const banner = await screen.findByTestId('occurrence-banner');
      expect(within(banner).getByText('View series').closest('a')).toHaveAttribute(
        'href',
        '/api-requests/r-0',
      );
      expect(screen.queryByText('Execute')).toBeNull();
    });

    it('lets a reviewer who did not submit it cancel the series after a confirmation', async () => {
      setUser('REVIEWER', 'u-reviewer');
      mocks.cancelApiRequest.mockResolvedValue(undefined);
      mocks.getApiRequest.mockResolvedValue(series());
      render(wrap(<ApiRequestDetailPage />));
      fireEvent.click(await screen.findByText('Cancel series'));
      expect(await screen.findByText(/A cancelled series cannot be resumed/)).toBeInTheDocument();
      expect(mocks.cancelApiRequest).not.toHaveBeenCalled();
      const buttons = screen.getAllByText('Cancel series');
      fireEvent.click(buttons[buttons.length - 1]!);
      await waitFor(() => expect(mocks.cancelApiRequest).toHaveBeenCalledWith('r-1'));
    });

    it('offers no cancel to a reader who neither submitted nor reviews', async () => {
      setUser('ANALYST', 'u-other');
      mocks.getApiRequest.mockResolvedValue(series());
      render(wrap(<ApiRequestDetailPage />));
      await screen.findByTestId('recurrence-banner');
      expect(screen.queryByText('Cancel series')).toBeNull();
    });

    it('warns the approver that one approval covers every run', async () => {
      setUser('REVIEWER', 'u-reviewer');
      mocks.getApiRequest.mockResolvedValue(
        series({ status: 'PENDING_REVIEW' }),
      );
      render(wrap(<ApiRequestDetailPage />));
      fireEvent.click(await screen.findByText('Approve'));
      expect(await screen.findByText(/Approving it approves every run/)).toBeInTheDocument();
    });

    it('reports runs that cannot be loaded', async () => {
      mocks.listApiRequestOccurrences.mockRejectedValue(new Error('boom'));
      mocks.getApiRequest.mockResolvedValue(series());
      render(wrap(<ApiRequestDetailPage />));
      expect(await screen.findByText('The runs could not be loaded')).toBeInTheDocument();
    });
  });

  describe('paginated fetch (#981)', () => {
    it('shows how many pages were merged and why it stopped', async () => {
      mocks.getApiRequest.mockResolvedValue(
        request({ pages_fetched: 2, pagination_stop_reason: 'END' }),
      );
      render(wrap(<ApiRequestDetailPage />));
      expect(await screen.findByTestId('api-request-pages')).toHaveTextContent('2 · No further page');
    });

    it('says nothing about pages for a single call', async () => {
      mocks.getApiRequest.mockResolvedValue(request());
      render(wrap(<ApiRequestDetailPage />));
      await screen.findByText('GET /v1/charges');
      expect(screen.queryByText('Pages fetched')).toBeNull();
    });
  });
});
