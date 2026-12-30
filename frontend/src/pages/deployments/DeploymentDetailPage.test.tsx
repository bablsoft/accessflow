import { describe, expect, it, vi, beforeEach } from 'vitest';
import { act, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { App as AntdApp } from 'antd';
import type { ReactNode } from 'react';
import '@/i18n';
import { useAuthStore } from '@/store/authStore';
import type {
  DeploymentEnvironmentVersion,
  DeploymentGateStatus,
  DeploymentRequest,
} from '@/types/api';

const {
  getDeploymentRequestMock,
  getDeploymentGateMock,
  cancelDeploymentRequestMock,
  listPipelineEnvironmentVersionsMock,
  approveDeploymentMock,
  rejectDeploymentMock,
  getDeploymentVerificationSamplesMock,
} = vi.hoisted(() => ({
  getDeploymentVerificationSamplesMock: vi.fn(),
  getDeploymentRequestMock: vi.fn(),
  getDeploymentGateMock: vi.fn(),
  cancelDeploymentRequestMock: vi.fn(),
  listPipelineEnvironmentVersionsMock: vi.fn(),
  approveDeploymentMock: vi.fn(),
  rejectDeploymentMock: vi.fn(),
}));

vi.mock('@/api/deploymentReviews', () => ({
  approveDeployment: approveDeploymentMock,
  rejectDeployment: rejectDeploymentMock,
  deploymentReviewKeys: {
    all: ['deployment-reviews'] as const,
    lists: () => ['deployment-reviews', 'list'] as const,
  },
}));

vi.mock('@/api/deploymentVersions', () => ({
  listPipelineEnvironmentVersions: listPipelineEnvironmentVersionsMock,
  deploymentVersionKeys: {
    matrix: (pipelineId: string) => ['deployment-versions', 'matrix', pipelineId] as const,
  },
}));

vi.mock('@/api/deploymentRequests', () => ({
  getDeploymentRequest: getDeploymentRequestMock,
  getDeploymentGate: getDeploymentGateMock,
  cancelDeploymentRequest: cancelDeploymentRequestMock,
  getDeploymentVerificationSamples: getDeploymentVerificationSamplesMock,
  deploymentKeys: {
    all: ['deployments'] as const,
    lists: () => ['deployments', 'list'] as const,
    list: (filters: unknown) => ['deployments', 'list', filters] as const,
    details: () => ['deployments', 'detail'] as const,
    detail: (id: string) => ['deployments', 'detail', id] as const,
    gate: (id: string) => ['deployments', 'detail', id, 'gate'] as const,
    verification: (id: string) => ['deployments', 'detail', id, 'verification'] as const,
  },
}));

const DeploymentDetailPage = (await import('./DeploymentDetailPage')).default;

const baseRequest: DeploymentRequest = {
  id: 'req-1',
  pipeline_id: 'pipe-1',
  pipeline_name: 'Checkout Service',
  provider: 'GITHUB_ACTIONS',
  environment_id: 'env-1',
  environment_name: 'production',
  submitted_by: 'u-me',
  submitted_by_email: 'dev@example.com',
  version: '2.4.1',
  commit_sha: 'abc123def456',
  artifact_ref: 'ghcr.io/acme/checkout:2.4.1',
  run_url: 'https://ci.example.com/runs/42',
  external_run_id: 'run-42',
  metadata: { branch: 'main' },
  status: 'APPROVED',
  submission_reason: 'USER_SUBMITTED',
  justification: 'Ship the checkout fix',
  ai_analysis_id: 'ai-1',
  ai_risk_level: 'MEDIUM',
  ai_risk_score: 45,
  ai_summary: 'Routine service deployment.',
  required_approvals: 2,
  scheduled_for: null,
  outcome: null,
  outcome_reported_at: null,
  outcome_detail: null,
  verification_status: 'PENDING',
  linked_queries: [],
  created_at: '2026-05-01T10:00:00Z',
  can_review: false,
  decisions: [
    {
      id: 'dec-1',
      reviewer_id: 'u-reviewer',
      reviewer_email: 'rita@example.com',
      reviewer_display_name: 'Rita Reviewer',
      reviewer: {
        id: 'u-reviewer',
        email: 'rita@example.com',
        display_name: 'Rita Reviewer',
        role: 'REVIEWER',
      },
      decision: 'APPROVED',
      comment: 'Looks safe',
      stage: 1,
      decided_at: '2026-05-01T11:00:00Z',
    },
  ],
};

const releasableGate: DeploymentGateStatus = {
  request_id: 'req-1',
  status: 'APPROVED',
  releasable: true,
  approvals: { required: 2, granted: 2 },
  decisions: [],
  frozen: false,
  freeze_reason: null,
  scheduled_for: null,
  ai_risk_level: 'MEDIUM',
};

const liveVersion: DeploymentEnvironmentVersion = {
  pipeline_id: 'pipe-1',
  pipeline_name: 'Checkout Service',
  environment: { id: 'env-1', name: 'production', tags: ['prod'], sort_order: 10 },
  current_version: '2.4.1',
  current_request_id: 'req-1',
  deployed_at: '2026-05-01T10:00:00Z',
  previous_version: '2.3.9',
  last_outcome: 'SUCCEEDED',
  drift: {
    latest_version: '2.5.0',
    latest_deployed_at: '2026-05-05T10:00:00Z',
    drifted: true,
    days_behind: 4,
    deployments_behind: 2,
  },
};

function seedUser(id: string) {
  useAuthStore.setState({
    user: {
      id,
      email: 'me@example.com',
      display_name: 'Me',
      role: 'DEVELOPER',
      role_id: null,
      permissions: [],
      auth_provider: 'LOCAL',
      totp_enabled: false,
      platform_admin: false,
      preferred_language: 'en',
    },
    accessToken: 'token',
  });
}

function wrap(node: ReactNode) {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  return (
    <QueryClientProvider client={client}>
      <MemoryRouter initialEntries={['/deployments/req-1']}>
        <AntdApp>
          <Routes>
            <Route path="/deployments/:id" element={node} />
          </Routes>
        </AntdApp>
      </MemoryRouter>
    </QueryClientProvider>
  );
}

describe('DeploymentDetailPage', () => {
  beforeEach(() => {
    getDeploymentRequestMock.mockReset();
    getDeploymentGateMock.mockReset();
    cancelDeploymentRequestMock.mockReset();
    listPipelineEnvironmentVersionsMock.mockReset();
    listPipelineEnvironmentVersionsMock.mockResolvedValue([]);
    approveDeploymentMock.mockReset();
    rejectDeploymentMock.mockReset();
    getDeploymentVerificationSamplesMock.mockReset();
    getDeploymentVerificationSamplesMock.mockResolvedValue([]);
    seedUser('u-me');
  });

  it('renders the request metadata and the decisions table', async () => {
    getDeploymentRequestMock.mockResolvedValue(baseRequest);
    getDeploymentGateMock.mockResolvedValue(releasableGate);

    render(wrap(<DeploymentDetailPage />));

    // Pipeline name appears both as the page title and in the descriptions card.
    expect((await screen.findAllByText('Checkout Service')).length).toBeGreaterThan(0);
    expect(screen.getAllByText('2.4.1').length).toBeGreaterThan(0);
    expect(screen.getAllByText(/production/).length).toBeGreaterThan(0);
    expect(screen.getByText('dev@example.com')).toBeInTheDocument();
    // The decisions table and the timeline both name the reviewer, never the raw id.
    expect(screen.getAllByText('Rita Reviewer').length).toBeGreaterThan(0);
    expect(screen.queryByText('u-reviewer')).not.toBeInTheDocument();
    expect(screen.getByText('Looks safe')).toBeInTheDocument();
    // Rendered in both the approvals card and the timeline stage.
    expect(screen.getAllByText('1 of 2 approvals').length).toBeGreaterThan(0);
  });

  it('falls back to the email, then to the id, when the reviewer has no name', async () => {
    getDeploymentRequestMock.mockResolvedValue({
      ...baseRequest,
      decisions: [
        {
          id: 'dec-1',
          reviewer_id: 'u-no-name',
          reviewer_email: 'noname@example.com',
          reviewer_display_name: ' ',
          reviewer: { id: 'u-no-name', email: 'noname@example.com', display_name: ' ' },
          decision: 'APPROVED',
          comment: null,
          stage: 1,
          decided_at: '2026-05-01T11:00:00Z',
        },
        {
          id: 'dec-2',
          reviewer_id: 'u-deleted',
          decision: 'APPROVED',
          comment: null,
          stage: 1,
          decided_at: '2026-05-01T11:05:00Z',
        },
      ],
    });
    getDeploymentGateMock.mockResolvedValue(releasableGate);

    render(wrap(<DeploymentDetailPage />));

    expect((await screen.findAllByText('noname@example.com')).length).toBeGreaterThan(0);
    expect(screen.queryByText('u-no-name')).not.toBeInTheDocument();
    expect(screen.getAllByText('u-deleted').length).toBeGreaterThan(0);
  });

  describe('approver rows (#1361)', () => {
    // "Name (Role) — Status" only: a decided row also carries its time and comment (#1367).
    const approverRows = (container: HTMLElement) =>
      Array.from(container.querySelectorAll('.af-timeline-approvers li')).map(
        (li) => (li.textContent ?? '').split(' · ')[0],
      );

    it('names decided and awaited approvers while the request is in review', async () => {
      getDeploymentRequestMock.mockResolvedValue({
        ...baseRequest,
        status: 'PENDING_REVIEW',
        review_progress: {
          current_stage: 1,
          required_approvals: 2,
          stages: [
            {
              stage: 1,
              approvals_granted: 1,
              state: 'CURRENT',
              pending_approvers: [
                {
                  user: {
                    id: 'u-carol',
                    email: 'carol@example.com',
                    display_name: 'Carol',
                    role: 'ADMIN',
                  },
                },
                { role: 'REVIEWER' },
              ],
            },
          ],
        },
      });
      getDeploymentGateMock.mockResolvedValue(releasableGate);

      const { container } = render(wrap(<DeploymentDetailPage />));

      await screen.findAllByText('Rita Reviewer');
      expect(approverRows(container)).toEqual([
        'Rita Reviewer (Reviewer) — Approved',
        'Carol (Admin) — Pending',
        'Any Reviewer — Pending',
      ]);
      // The timeline row carries the decision's time and comment (#1367).
      const decided = container.querySelector('.af-timeline-approvers li') as HTMLElement;
      expect(decided.querySelector('time')).not.toBeNull();
      expect(decided).toHaveTextContent('"Looks safe"');
      // The decisions table carries the reviewer's role too.
      const table = screen.getByText('Looks safe').closest('table') as HTMLElement;
      expect(table).toHaveTextContent('Rita Reviewer(Reviewer)');
    });

    it('lists only what was decided once the request has left review', async () => {
      getDeploymentRequestMock.mockResolvedValue({ ...baseRequest, status: 'APPROVED' });
      getDeploymentGateMock.mockResolvedValue(releasableGate);

      const { container } = render(wrap(<DeploymentDetailPage />));

      await screen.findAllByText('Rita Reviewer');
      expect(approverRows(container)).toEqual(['Rita Reviewer (Reviewer) — Approved']);
    });
  });

  it('shows the releasable banner for an APPROVED request with an open gate', async () => {
    getDeploymentRequestMock.mockResolvedValue(baseRequest);
    getDeploymentGateMock.mockResolvedValue(releasableGate);

    render(wrap(<DeploymentDetailPage />));

    expect(
      await screen.findByText(/Approved and releasable/),
    ).toBeInTheDocument();
    expect(getDeploymentGateMock).toHaveBeenCalledWith('req-1');
  });

  it('does not ask the gate while the request is still PENDING_REVIEW', async () => {
    getDeploymentRequestMock.mockResolvedValue({
      ...baseRequest,
      status: 'PENDING_REVIEW',
    });

    render(wrap(<DeploymentDetailPage />));

    await screen.findByText('dev@example.com');
    expect(getDeploymentGateMock).not.toHaveBeenCalled();
    expect(screen.queryByText(/Approved and releasable/)).toBeNull();
    expect(screen.queryByText(/Held by a freeze window/)).toBeNull();
  });

  it('shows the frozen banner with the freeze reason', async () => {
    getDeploymentRequestMock.mockResolvedValue(baseRequest);
    getDeploymentGateMock.mockResolvedValue({
      ...releasableGate,
      releasable: false,
      frozen: true,
      freeze_reason: 'Prod change freeze',
    });

    render(wrap(<DeploymentDetailPage />));

    expect(
      await screen.findByText('Held by a freeze window: Prod change freeze'),
    ).toBeInTheDocument();
    expect(screen.queryByText(/Approved and releasable/)).toBeNull();
  });

  it('shows the linked change ticket with its system, status and decision', async () => {
    getDeploymentRequestMock.mockResolvedValue({
      ...baseRequest,
      status: 'PENDING_REVIEW',
      change_ticket_required: true,
      change_ticket: {
        system: 'SERVICENOW',
        external_key: 'CHG0030001',
        url: 'https://acme.service-now.com/change_request.do?sys_id=abc',
        status: 'Scheduled',
        resolution: 'Approved',
        decision: 'APPROVED',
      },
    });

    render(wrap(<DeploymentDetailPage />));

    const link = await screen.findByRole('link', { name: 'CHG0030001' });
    expect(link).toHaveAttribute('href', 'https://acme.service-now.com/change_request.do?sys_id=abc');
    expect(link).toHaveAttribute('target', '_blank');
    expect(link).toHaveAttribute('rel', 'noopener noreferrer');
    expect(screen.getByText('ServiceNow')).toBeInTheDocument();
    expect(screen.getByText('Status: Scheduled (Approved)')).toBeInTheDocument();
    expect(screen.getByText('approved')).toBeInTheDocument();
  });

  it('renders a ticket without a URL as plain text and without a decision tag', async () => {
    getDeploymentRequestMock.mockResolvedValue({
      ...baseRequest,
      status: 'PENDING_REVIEW',
      change_ticket_required: true,
      change_ticket: { system: 'JIRA', external_key: 'OPS-7', status: 'To Do' },
    });

    render(wrap(<DeploymentDetailPage />));

    expect(await screen.findByText('OPS-7')).toBeInTheDocument();
    expect(screen.queryByRole('link', { name: 'OPS-7' })).toBeNull();
    expect(screen.getByText('Status: To Do')).toBeInTheDocument();
    expect(screen.queryByText('approved')).toBeNull();
  });

  it('says no change ticket is linked yet on a flagged environment', async () => {
    getDeploymentRequestMock.mockResolvedValue({ ...baseRequest, change_ticket_required: true });
    getDeploymentGateMock.mockResolvedValue({
      ...releasableGate,
      releasable: false,
      change_ticket_required: true,
    });

    render(wrap(<DeploymentDetailPage />));

    expect(await screen.findByText(/No change ticket linked yet/)).toBeInTheDocument();
    expect(await screen.findByText(/waiting for the change ticket/)).toBeInTheDocument();
  });

  it('says the gate waits for linked queries instead of blaming a freeze window', async () => {
    getDeploymentRequestMock.mockResolvedValue(baseRequest);
    getDeploymentGateMock.mockResolvedValue({
      ...releasableGate,
      releasable: false,
      linked_queries_ready: false,
    });

    render(wrap(<DeploymentDetailPage />));

    expect(await screen.findByText(/waiting for its linked queries/)).toBeInTheDocument();
    expect(screen.queryByText(/Held by a freeze window/)).not.toBeInTheDocument();
  });

  it('lists the linked changes the deployment ships', async () => {
    getDeploymentRequestMock.mockResolvedValue({
      ...baseRequest,
      linked_queries: [
        {
          query_request_id: 'aaaaaaaa-0000-0000-0000-000000000001',
          sequence_order: 0,
          status: 'PENDING_REVIEW',
          query_type: 'DDL',
          datasource_id: 'ds-1',
          datasource_name: 'orders-db',
        },
      ],
    });
    getDeploymentGateMock.mockResolvedValue({ ...releasableGate, releasable: false });

    render(wrap(<DeploymentDetailPage />));

    expect(await screen.findByText('Linked changes')).toBeInTheDocument();
    expect(screen.getByText('0 of 1 ready')).toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'Open aaaaaaaa' })).toHaveAttribute(
      'href',
      '/queries/aaaaaaaa-0000-0000-0000-000000000001',
    );
  });

  it('renders no linked-changes card for a deployment without links', async () => {
    getDeploymentRequestMock.mockResolvedValue(baseRequest);
    getDeploymentGateMock.mockResolvedValue(releasableGate);

    render(wrap(<DeploymentDetailPage />));

    await screen.findAllByText('Checkout Service');
    expect(screen.queryByText('Linked changes')).toBeNull();
  });

  it('hides the change-ticket card when the environment does not require one', async () => {
    getDeploymentRequestMock.mockResolvedValue(baseRequest);
    getDeploymentGateMock.mockResolvedValue(releasableGate);

    render(wrap(<DeploymentDetailPage />));

    await screen.findByText(/Approved and releasable/);
    expect(screen.queryByText('Change ticket')).toBeNull();
  });

  it('explains a rejected change ticket in the banner', async () => {
    const rejected = {
      system: 'JIRA' as const,
      external_key: 'OPS-9',
      status: 'Declined',
      decision: 'REJECTED' as const,
    };
    getDeploymentRequestMock.mockResolvedValue({
      ...baseRequest,
      change_ticket_required: true,
      change_ticket: rejected,
    });
    getDeploymentGateMock.mockResolvedValue({
      ...releasableGate,
      releasable: false,
      change_ticket_required: true,
      change_ticket: rejected,
    });

    render(wrap(<DeploymentDetailPage />));

    expect(await screen.findByText(/the change ticket was rejected/)).toBeInTheDocument();
    expect(screen.getByText('rejected')).toBeInTheDocument();
  });

  it("hides the cancel button on someone else's request", async () => {
    // Cancellable by state (deferred run still ahead) — only ownership withholds the button.
    getDeploymentRequestMock.mockResolvedValue({
      ...baseRequest,
      submitted_by: 'u-someone-else',
      scheduled_for: new Date(Date.now() + 3_600_000).toISOString(),
    });
    getDeploymentGateMock.mockResolvedValue(releasableGate);

    render(wrap(<DeploymentDetailPage />));

    await screen.findByText('dev@example.com');
    expect(screen.queryByRole('button', { name: 'Cancel deployment' })).toBeNull();
  });

  it('hides cancel on an APPROVED request with no pending deferred run', async () => {
    // The backend only allows cancelling APPROVED while scheduled_for is still in the future.
    getDeploymentRequestMock.mockResolvedValue({ ...baseRequest, scheduled_for: null });
    getDeploymentGateMock.mockResolvedValue(releasableGate);

    render(wrap(<DeploymentDetailPage />));

    await screen.findByText('dev@example.com');
    expect(screen.queryByRole('button', { name: 'Cancel deployment' })).toBeNull();
  });

  it('cancels the request through the Popconfirm when the submitter clicks cancel', async () => {
    // APPROVED is cancellable only while its deferred run is still ahead.
    getDeploymentRequestMock.mockResolvedValue({
      ...baseRequest,
      scheduled_for: new Date(Date.now() + 3_600_000).toISOString(),
    });
    getDeploymentGateMock.mockResolvedValue(releasableGate);
    cancelDeploymentRequestMock.mockResolvedValue(undefined);

    render(wrap(<DeploymentDetailPage />));

    const trigger = await screen.findByRole('button', { name: 'Cancel deployment' });
    await act(async () => {
      fireEvent.click(trigger);
    });

    expect(await screen.findByText('Cancel this deployment?')).toBeInTheDocument();

    // The Popconfirm ok button carries the same text as the trigger — the
    // portal-rendered confirm is the last one in the tree.
    const buttons = screen.getAllByRole('button', { name: 'Cancel deployment' });
    const confirm = buttons[buttons.length - 1]!;
    expect(confirm).not.toBe(trigger);
    await act(async () => {
      fireEvent.click(confirm);
    });

    await waitFor(() => {
      expect(cancelDeploymentRequestMock).toHaveBeenCalledWith('req-1');
    });
  });

  it('offers approve and reject when the server says the viewer may decide', async () => {
    getDeploymentRequestMock.mockResolvedValue({
      ...baseRequest,
      status: 'PENDING_REVIEW',
      submitted_by: 'u-someone-else',
      can_review: true,
    });
    seedUser('u-reviewer');

    render(wrap(<DeploymentDetailPage />));

    expect(await screen.findByRole('button', { name: 'Approve' })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Reject' })).toBeInTheDocument();
    // The gate is an APPROVED-only concern; a pending request must not ask for it.
    expect(getDeploymentGateMock).not.toHaveBeenCalled();
  });

  it('offers no decision at all when the server says the viewer may not decide', async () => {
    // A DEPLOYMENT_REVIEW holder whom the resolved review plan does not name: the permission
    // alone would have rendered a button that the backend then refuses with a 403.
    getDeploymentRequestMock.mockResolvedValue({
      ...baseRequest,
      status: 'PENDING_REVIEW',
      submitted_by: 'u-someone-else',
      can_review: false,
    });
    seedUser('u-ineligible');

    render(wrap(<DeploymentDetailPage />));

    await screen.findByText('dev@example.com');
    expect(screen.queryByRole('button', { name: 'Approve' })).toBeNull();
    expect(screen.queryByRole('button', { name: 'Reject' })).toBeNull();
    expect(
      screen.queryByText('You submitted this deployment — someone else must review it'),
    ).toBeNull();
  });

  it('explains to the submitter why their own pending deployment has no decision buttons', async () => {
    getDeploymentRequestMock.mockResolvedValue({
      ...baseRequest,
      status: 'PENDING_REVIEW',
      submitted_by: 'u-me',
      can_review: false,
    });

    render(wrap(<DeploymentDetailPage />));

    expect(
      await screen.findByText('You submitted this deployment — someone else must review it'),
    ).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Approve' })).toBeNull();
    // Cancel is still theirs to use.
    expect(screen.getByRole('button', { name: 'Cancel deployment' })).toBeInTheDocument();
  });

  it('offers the nudge only when the server says so (#1458)', async () => {
    getDeploymentRequestMock.mockResolvedValue({
      ...baseRequest,
      status: 'PENDING_REVIEW',
      nudge_available_at: '2026-01-01T00:00:00Z',
    });
    const { unmount } = render(wrap(<DeploymentDetailPage />));
    expect((await screen.findByText('Nudge reviewers')).closest('button')).toBeEnabled();
    unmount();

    getDeploymentRequestMock.mockResolvedValue({ ...baseRequest, status: 'PENDING_REVIEW' });
    render(wrap(<DeploymentDetailPage />));
    await screen.findByText('Cancel deployment');
    expect(screen.queryByText('Nudge reviewers')).toBeNull();
  });

  it('approves with the comment typed into the modal', async () => {
    getDeploymentRequestMock.mockResolvedValue({
      ...baseRequest,
      status: 'PENDING_REVIEW',
      submitted_by: 'u-someone-else',
      can_review: true,
    });
    approveDeploymentMock.mockResolvedValue({
      decision_id: 'dec-9',
      decision: 'APPROVED',
      resulting_status: 'APPROVED',
      duplicate: false,
    });
    seedUser('u-reviewer');

    render(wrap(<DeploymentDetailPage />));

    await act(async () => {
      fireEvent.click(await screen.findByRole('button', { name: 'Approve' }));
    });

    const comment = await screen.findByPlaceholderText('Optional comment for the submitter');
    fireEvent.change(comment, { target: { value: 'ship it' } });

    // The trigger and the modal's ok button share a label — scope to the dialog.
    const dialog = screen.getByRole('dialog');
    await act(async () => {
      fireEvent.click(within(dialog).getByRole('button', { name: 'Approve' }));
    });

    await waitFor(() => {
      expect(approveDeploymentMock).toHaveBeenCalledWith('req-1', 'ship it');
    });
    expect(rejectDeploymentMock).not.toHaveBeenCalled();
  });

  it('rejects without a comment', async () => {
    getDeploymentRequestMock.mockResolvedValue({
      ...baseRequest,
      status: 'PENDING_REVIEW',
      submitted_by: 'u-someone-else',
      can_review: true,
    });
    rejectDeploymentMock.mockResolvedValue({
      decision_id: 'dec-9',
      decision: 'REJECTED',
      resulting_status: 'REJECTED',
      duplicate: false,
    });
    seedUser('u-reviewer');

    render(wrap(<DeploymentDetailPage />));

    await act(async () => {
      fireEvent.click(await screen.findByRole('button', { name: 'Reject' }));
    });

    const dialog = await screen.findByRole('dialog');
    await act(async () => {
      fireEvent.click(within(dialog).getByRole('button', { name: 'Reject' }));
    });

    await waitFor(() => {
      expect(rejectDeploymentMock).toHaveBeenCalledWith('req-1', undefined);
    });
  });

  it('clears the comment draft when the modal is dismissed', async () => {
    // Without the setComment('') in onCancel, a rejection rationale typed and abandoned would be
    // posted as the approval comment on the next open — destroyOnHidden drops the DOM, not state.
    getDeploymentRequestMock.mockResolvedValue({
      ...baseRequest,
      status: 'PENDING_REVIEW',
      submitted_by: 'u-someone-else',
      can_review: true,
    });
    seedUser('u-reviewer');

    render(wrap(<DeploymentDetailPage />));

    await act(async () => {
      fireEvent.click(await screen.findByRole('button', { name: 'Reject' }));
    });
    fireEvent.change(await screen.findByPlaceholderText('Optional comment for the submitter'), {
      target: { value: 'not this quarter' },
    });
    await act(async () => {
      fireEvent.click(within(screen.getByRole('dialog')).getByRole('button', { name: 'Cancel' }));
    });

    await act(async () => {
      fireEvent.click(screen.getByRole('button', { name: 'Approve' }));
    });

    expect(await screen.findByPlaceholderText('Optional comment for the submitter')).toHaveValue('');
  });

  it('shows the environment drift when this request is the live deploy', async () => {
    getDeploymentRequestMock.mockResolvedValue(baseRequest);
    getDeploymentGateMock.mockResolvedValue(releasableGate);
    listPipelineEnvironmentVersionsMock.mockResolvedValue([liveVersion]);
    seedUser('u-me');

    render(wrap(<DeploymentDetailPage />));

    expect(await screen.findByText('2 versions / 4 days behind')).toBeInTheDocument();
    expect(listPipelineEnvironmentVersionsMock).toHaveBeenCalledWith('pipe-1');
  });

  it('says the request is superseded when it ran and the environment has moved on', async () => {
    getDeploymentRequestMock.mockResolvedValue({ ...baseRequest, status: 'EXECUTED' });
    getDeploymentGateMock.mockResolvedValue(releasableGate);
    listPipelineEnvironmentVersionsMock.mockResolvedValue([
      { ...liveVersion, current_request_id: 'req-newer', current_version: '2.5.0' },
    ]);
    seedUser('u-me');

    render(wrap(<DeploymentDetailPage />));

    expect(
      await screen.findByText('Superseded — production now runs 2.5.0'),
    ).toBeInTheDocument();
  });

  it('hides the drift row entirely when the matrix is not visible to this caller', async () => {
    getDeploymentRequestMock.mockResolvedValue(baseRequest);
    getDeploymentGateMock.mockResolvedValue(releasableGate);
    listPipelineEnvironmentVersionsMock.mockRejectedValue(new Error('404'));
    seedUser('u-me');

    render(wrap(<DeploymentDetailPage />));

    await screen.findByText('Ship the checkout fix');
    await waitFor(() => expect(listPipelineEnvironmentVersionsMock).toHaveBeenCalled());
    expect(screen.queryByText('Drift')).not.toBeInTheDocument();
  });

  it('shows no drift row for a request that never reached the environment', async () => {
    // APPROVED but not yet released: it was never on the environment, so "superseded" would be
    // an outright false claim rather than merely unhelpful.
    getDeploymentRequestMock.mockResolvedValue(baseRequest);
    getDeploymentGateMock.mockResolvedValue(releasableGate);
    listPipelineEnvironmentVersionsMock.mockResolvedValue([
      { ...liveVersion, current_request_id: 'req-newer', current_version: '2.5.0' },
    ]);
    seedUser('u-me');

    render(wrap(<DeploymentDetailPage />));

    await screen.findByText('Ship the checkout fix');
    await waitFor(() => expect(listPipelineEnvironmentVersionsMock).toHaveBeenCalled());
    expect(screen.queryByText(/^Superseded/)).not.toBeInTheDocument();
    expect(screen.queryByText('Drift')).not.toBeInTheDocument();
  });

  describe('post-deployment verification (#1027)', () => {
    const breached: DeploymentRequest = {
      ...baseRequest,
      status: 'FAILED',
      outcome: 'SUCCEEDED',
      outcome_reported_at: '2026-05-01T12:00:00Z',
      verification_status: 'FAILED',
      verification_started_at: '2026-05-01T12:00:00Z',
      verification_finished_at: '2026-05-01T12:01:00Z',
      verification_detail: 'health: 1/1 failed samples',
      verification_snapshot: {
        window: 'PT15M',
        sample_interval: 'PT30S',
        failure_threshold: 1,
        check_count: 1,
      },
    };
    const sample = {
      id: 's-1',
      deployment_request_id: 'req-1',
      check_name: 'health',
      check_kind: 'HTTP_HEALTH' as const,
      sampled_at: '2026-05-01T12:00:30Z',
      passed: false,
      observed_value: '503',
      detail: 'expected status 200, got 503',
    };

    it('tells pipeline-pushed samples apart from scheduled ones (#1331)', async () => {
      getDeploymentRequestMock.mockResolvedValue({
        ...breached,
        verification_detail: 'pipeline: 1/1 failed samples',
        verification_snapshot: { ...breached.verification_snapshot!, pipeline_failure_threshold: 1 },
      });
      getDeploymentVerificationSamplesMock.mockResolvedValue([
        { ...sample, source: 'JOB' as const },
        {
          id: 's-2',
          deployment_request_id: 'req-1',
          check_name: 'canary',
          sampled_at: '2026-05-01T12:00:40Z',
          passed: false,
          observed_value: 'step 2 of 4',
          detail: '5xx spike',
          source: 'PIPELINE' as const,
          step_key: 'canary-2',
        },
      ]);

      render(wrap(<DeploymentDetailPage />));

      expect(await screen.findByText('step canary-2')).toBeInTheDocument();
      // "Pipeline" is also the header card's label, so pin the source tag to the sample's row.
      const pushedRow = screen.getByText('step canary-2').closest('tr')!;
      expect(within(pushedRow).getByText('Pipeline')).toBeInTheDocument();
      expect(screen.getByText('Scheduled check')).toBeInTheDocument();
      expect(screen.getByText('step 2 of 4')).toBeInTheDocument();
      expect(screen.getByText('Pipeline failure threshold')).toBeInTheDocument();
      expect(screen.getByRole('columnheader', { name: 'Source' })).toBeInTheDocument();
    });

    it('labels a sample with no source as a scheduled check and hides an absent pipeline threshold', async () => {
      getDeploymentRequestMock.mockResolvedValue(breached);
      getDeploymentVerificationSamplesMock.mockResolvedValue([sample]);

      render(wrap(<DeploymentDetailPage />));

      expect(await screen.findByText('Scheduled check')).toBeInTheDocument();
      expect(screen.queryByText('Pipeline failure threshold')).toBeNull();
      expect(screen.queryByText(/^step /)).toBeNull();
    });

    it('shows the samples, the snapshot and the did-not-roll-back callout on a breach', async () => {
      getDeploymentRequestMock.mockResolvedValue(breached);
      getDeploymentVerificationSamplesMock.mockResolvedValue([sample]);

      render(wrap(<DeploymentDetailPage />));

      expect(
        await screen.findByText('Verification failed — the release is still running'),
      ).toBeInTheDocument();
      expect(screen.getByText(/AccessFlow did not roll back/)).toBeInTheDocument();
      expect(await screen.findByText('expected status 200, got 503')).toBeInTheDocument();
      expect(screen.getByText('503')).toBeInTheDocument();
      expect(screen.getByText('15 min')).toBeInTheDocument();
      expect(screen.getByText('30 s')).toBeInTheDocument();
      expect(screen.getAllByText('health: 1/1 failed samples').length).toBeGreaterThan(0);
      expect(getDeploymentVerificationSamplesMock).toHaveBeenCalledWith('req-1');
      // Never a rollback: the release stage stays "released", not an execution failure.
      expect(screen.queryByText(/rolled back/i)).toBeNull();
    });

    it('stops advising a rollback once the pipeline has reported ROLLED_BACK', async () => {
      getDeploymentRequestMock.mockResolvedValue({ ...breached, outcome: 'ROLLED_BACK' });

      render(wrap(<DeploymentDetailPage />));

      expect(
        await screen.findByText('Verification failed — the pipeline reported a rollback'),
      ).toBeInTheDocument();
      expect(screen.queryByText('Verification failed — the release is still running')).toBeNull();
      expect(screen.queryByText(/Decide whether to roll back/)).toBeNull();
    });

    it('shows a translated reason and no samples card for an unverified environment', async () => {
      getDeploymentRequestMock.mockResolvedValue({
        ...baseRequest,
        status: 'EXECUTED',
        outcome: 'SUCCEEDED',
        outcome_reported_at: '2026-05-01T12:00:00Z',
        verification_status: 'SKIPPED',
        verification_detail: 'no verification configured',
      });

      render(wrap(<DeploymentDetailPage />));

      expect(
        (await screen.findAllByText('No verification configured on this environment')).length,
      ).toBeGreaterThan(0);
      expect(screen.queryByText('no verification configured')).toBeNull();
      expect(screen.queryByText('No samples yet')).toBeNull();
      expect(getDeploymentVerificationSamplesMock).not.toHaveBeenCalled();
    });

    it('fetches the samples once more when the window closes', async () => {
      getDeploymentRequestMock.mockResolvedValueOnce({
        ...breached,
        status: 'EXECUTED',
        verification_status: 'RUNNING',
        verification_finished_at: null,
      });
      getDeploymentRequestMock.mockResolvedValue(breached);
      vi.useFakeTimers({ shouldAdvanceTime: true });
      try {
        render(wrap(<DeploymentDetailPage />));
        await screen.findByText('No samples yet');
        getDeploymentVerificationSamplesMock.mockResolvedValue([sample]);
        await act(async () => {
          await vi.advanceTimersByTimeAsync(10_500);
        });
        expect(
          await screen.findByText('Verification failed — the release is still running'),
        ).toBeInTheDocument();
        expect(await screen.findByText('expected status 200, got 503')).toBeInTheDocument();
      } finally {
        vi.useRealTimers();
      }
    });

    it('leaves PENDING_AI without a push (#580)', async () => {
      getDeploymentRequestMock.mockResolvedValueOnce({ ...baseRequest, status: 'PENDING_AI' });
      getDeploymentRequestMock.mockResolvedValue({ ...baseRequest, status: 'PENDING_REVIEW' });
      vi.useFakeTimers({ shouldAdvanceTime: true });
      try {
        render(wrap(<DeploymentDetailPage />));
        await screen.findByText('Ship the checkout fix');
        await act(() => vi.advanceTimersByTimeAsync(3_500));
        expect(getDeploymentRequestMock).toHaveBeenCalledTimes(2);
        await act(() => vi.advanceTimersByTimeAsync(3_500));
        expect(getDeploymentRequestMock).toHaveBeenCalledTimes(2);
      } finally {
        vi.useRealTimers();
      }
    });

    it('fetches no samples and shows no card while verification is PENDING', async () => {
      getDeploymentRequestMock.mockResolvedValue(baseRequest);
      getDeploymentGateMock.mockResolvedValue(releasableGate);

      render(wrap(<DeploymentDetailPage />));

      await screen.findByText('Ship the checkout fix');
      expect(getDeploymentVerificationSamplesMock).not.toHaveBeenCalled();
      expect(screen.queryByText('No samples yet')).toBeNull();
      expect(screen.queryByText(/Verification failed/)).toBeNull();
    });

    it('polls the request and the samples only while RUNNING', async () => {
      vi.useFakeTimers({ shouldAdvanceTime: true });
      try {
        getDeploymentRequestMock.mockResolvedValue({
          ...breached,
          status: 'EXECUTED',
          verification_status: 'RUNNING',
          verification_finished_at: null,
          verification_detail: null,
          verification_snapshot: null,
        });

        render(wrap(<DeploymentDetailPage />));

        expect(await screen.findByText('No samples yet')).toBeInTheDocument();
        expect(screen.queryByText(/Verification failed/)).toBeNull();
        const requestCalls = getDeploymentRequestMock.mock.calls.length;
        const sampleCalls = getDeploymentVerificationSamplesMock.mock.calls.length;
        await act(async () => {
          await vi.advanceTimersByTimeAsync(10_500);
        });
        await waitFor(() =>
          expect(getDeploymentVerificationSamplesMock.mock.calls.length).toBeGreaterThan(sampleCalls),
        );
        expect(getDeploymentRequestMock.mock.calls.length).toBeGreaterThan(requestCalls);
      } finally {
        vi.useRealTimers();
      }
    });

    it('does not poll once the verification has finished', async () => {
      vi.useFakeTimers({ shouldAdvanceTime: true });
      try {
        getDeploymentRequestMock.mockResolvedValue({ ...breached, verification_status: 'PASSED' });

        render(wrap(<DeploymentDetailPage />));

        await screen.findByText('No samples yet');
        const sampleCalls = getDeploymentVerificationSamplesMock.mock.calls.length;
        await act(async () => {
          await vi.advanceTimersByTimeAsync(10_500);
        });
        expect(getDeploymentVerificationSamplesMock.mock.calls.length).toBe(sampleCalls);
        expect(screen.queryByText(/Verification failed/)).toBeNull();
      } finally {
        vi.useRealTimers();
      }
    });
  });
});
