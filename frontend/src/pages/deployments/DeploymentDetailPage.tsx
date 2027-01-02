import { Alert, App, Button, Card, Descriptions, Input, Modal, Progress, Skeleton, Tag } from 'antd';
import type { TableColumnsType } from 'antd';
import { useEffect, useRef, useState } from 'react';
import { ThunderboltOutlined } from '@ant-design/icons';
import { useNavigate, useParams } from 'react-router-dom';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { DataTable, Page, StatusTag } from '@/components/layout';
import { PageHeader } from '@/components/common/PageHeader';
import { DetailLoadError, DetailRefreshError } from '@/components/common/DetailLoadError';
import { useLoadFailure } from '@/hooks/useLoadFailure';
import { DetailCard } from '@/components/common/DetailCard';
import { StatusPill } from '@/components/common/StatusPill';
import { RiskPill } from '@/components/common/RiskPill';
import { ApprovalTimeline } from '@/components/review/ApprovalTimeline';
import { NudgeReviewersButton } from '@/components/review/NudgeReviewersButton';
import {
  cancelDeploymentRequest,
  deploymentKeys,
  getDeploymentGate,
  getDeploymentRequest,
  getDeploymentVerificationSamples,
} from '@/api/deploymentRequests';
import {
  deploymentVersionKeys,
  listPipelineEnvironmentVersions,
} from '@/api/deploymentVersions';
import {
  approveDeployment,
  deploymentReviewKeys,
  rejectDeployment,
} from '@/api/deploymentReviews';
import { DriftChip } from '@/components/deployments/versionMatrixCells';
import { ChangeTicketLink } from '@/components/deployments/ChangeTicketLink';
import { LinkedChangesPanel } from '@/components/deployments/LinkedChangesPanel';
import { useAuthStore } from '@/store/authStore';
import {
  channelTypeLabel,
  pipelineProviderLabel,
  reviewDecisionTypeLabel,
  roleLabel,
  submissionReasonLabel,
  verificationSampleSourceLabel,
  verificationStatusLabel,
} from '@/utils/enumLabels';
import { verificationStatusColor } from '@/utils/statusColors';
import { isoDurationSeconds } from '@/components/deployments/verificationForm';
import { pendingAiPoll } from '@/utils/pendingAiPoll';
import { fmtDate } from '@/utils/dateFormat';
import { apiErrorMessage } from '@/utils/apiErrors';
import { showApiError } from '@/utils/showApiError';
import {
  buildDeploymentTimelineStages,
  verificationDetailText,
} from './buildDeploymentTimelineStages';
import type {
  DeploymentDecision,
  DeploymentRequest,
  DeploymentVerificationSample,
  VerificationSampleSource,
  VerificationStatus,
} from '@/types/api';
import { OnBehalfOfTag } from '@/components/common/OnBehalfOfTag';
import { Avatar } from '@/components/common/Avatar';
import { Popconfirm } from '@/components/common/Popconfirm';
import { userDisplay } from '@/utils/userDisplay';

/**
 * Mirrors DefaultDeploymentRequestService.cancel: PENDING_REVIEW always, and APPROVED only while
 * a deferred run is still in the future — once it has passed the deploy may already be releasable.
 */
function isCancellable(request: DeploymentRequest): boolean {
  if (request.status === 'PENDING_REVIEW') return true;
  if (request.status !== 'APPROVED' || request.scheduled_for == null) return false;
  return new Date(request.scheduled_for).getTime() > Date.now();
}

/** How often a running verification window is re-read; the job samples every 30 s by default. */
const VERIFICATION_POLL_MS = 10_000;

function VerificationTag({ status }: { status: VerificationStatus }) {
  const { t } = useTranslation();
  const color = verificationStatusColor(status);
  return (
    <Tag style={{ color: color.fg, background: color.bg, borderColor: color.border }}>
      {verificationStatusLabel(t, status)}
    </Tag>
  );
}

function durationText(t: ReturnType<typeof useTranslation>['t'], iso: string | null | undefined) {
  const seconds = isoDurationSeconds(iso);
  if (seconds == null) return iso ?? '—';
  return seconds % 60 === 0
    ? t('deploygov.detail.verificationMinutesValue', { n: seconds / 60 })
    : t('deploygov.detail.verificationSecondsValue', { n: seconds });
}

export default function DeploymentDetailPage() {
  const { t } = useTranslation();
  const { id = '' } = useParams();
  const { message } = App.useApp();
  const navigate = useNavigate();
  const queryClient = useQueryClient();
  const user = useAuthStore((s) => s.user);
  const [decisionFor, setDecisionFor] = useState<'approve' | 'reject' | null>(null);
  const [comment, setComment] = useState('');

  const requestQuery = useQuery({
    queryKey: deploymentKeys.detail(id),
    queryFn: () => getDeploymentRequest(id),
    enabled: !!id,
    // A breach flips the request to FAILED; only the submitter gets a WebSocket push, so poll
    // while the window is open.
    refetchInterval: (query) =>
      pendingAiPoll(query.state.data?.status) ||
      (query.state.data?.verification_status === 'RUNNING' ? VERIFICATION_POLL_MS : false),
  });
  const request = requestQuery.data;
  const loadFailure = useLoadFailure(requestQuery);
  const verificationStatus = request?.verification_status ?? 'PENDING';
  const verificationRunning = verificationStatus === 'RUNNING';

  // A SKIPPED request with no snapshot never opened a window: nothing was ever sampled.
  const verificationSampled =
    verificationStatus !== 'PENDING' &&
    !(verificationStatus === 'SKIPPED' && request?.verification_snapshot == null);

  const samplesQuery = useQuery({
    queryKey: deploymentKeys.verification(id),
    queryFn: () => getDeploymentVerificationSamples(id),
    enabled: !!id && verificationSampled,
    refetchInterval: verificationRunning ? VERIFICATION_POLL_MS : false,
  });

  // The two polls tick independently, so the render that sees the window close also stops the
  // samples poll — usually before it fetched the breaching sample. Fetch once more on the way out.
  const previousVerificationStatus = useRef(verificationStatus);
  useEffect(() => {
    if (previousVerificationStatus.current === 'RUNNING' && verificationStatus !== 'RUNNING') {
      void queryClient.invalidateQueries({ queryKey: deploymentKeys.verification(id) });
    }
    previousVerificationStatus.current = verificationStatus;
  }, [verificationStatus, queryClient, id]);
  const verificationDetail = request
    ? verificationDetailText(t, verificationStatus, request.verification_detail)
    : null;

  // Freeze state lives only on the gate; ask it just while the request is APPROVED.
  // A 404 (visibility) simply hides the banner — retry would never succeed.
  const gateQuery = useQuery({
    queryKey: deploymentKeys.gate(id),
    queryFn: () => getDeploymentGate(id),
    enabled: !!id && request?.status === 'APPROVED',
    retry: false,
  });
  const gate = gateQuery.data;

  // The environment's live version state, for the drift chip below. Same treatment as the gate:
  // a 404 (this caller may not see the pipeline's matrix) simply hides the row.
  const matrixQuery = useQuery({
    queryKey: deploymentVersionKeys.matrix(request?.pipeline_id ?? ''),
    queryFn: () => listPipelineEnvironmentVersions(request?.pipeline_id ?? ''),
    enabled: !!request?.pipeline_id,
    retry: false,
  });
  const environmentVersion = matrixQuery.data?.find(
    (row) => row.environment.id === request?.environment_id,
  );

  /**
   * Drift describes the environment as it stands now, so it only means something for a request
   * that actually reached the environment. The live deploy gets the chip; a request that ran and
   * has since been replaced says so; one that never ran — pending, approved-but-unreleased,
   * rejected, cancelled — was never on the environment and gets no row at all.
   */
  const driftRow = (() => {
    if (request == null || environmentVersion == null) return null;
    const label = t('deploygov.versions.drift');
    if (environmentVersion.current_request_id === request.id) {
      return {
        key: 'drift',
        label,
        children: (
          <DriftChip row={environmentVersion} note={t('deploygov.versions.driftOnCurrent')} />
        ),
      };
    }
    if (request.status !== 'EXECUTED' && request.status !== 'FAILED') return null;
    return {
      key: 'drift',
      label,
      children: (
        <span className="muted u-text-xs">
          {t('deploygov.versions.superseded', {
            environment: environmentVersion.environment.name,
            version: environmentVersion.current_version ?? '—',
          })}
        </span>
      ),
    };
  })();

  const cancelMutation = useMutation({
    mutationFn: () => cancelDeploymentRequest(id),
    onSuccess: () => {
      message.success(t('deploygov.detail.cancelled'));
      void queryClient.invalidateQueries({ queryKey: deploymentKeys.detail(id) });
      void queryClient.invalidateQueries({ queryKey: deploymentKeys.lists() });
      // A cancelled request leaves the reviewer queue, so the hub's Deployments tab and the
      // sidebar badge count (#772) must not keep it until the next poll.
      void queryClient.invalidateQueries({ queryKey: deploymentReviewKeys.lists() });
    },
    onError: (err) => showApiError(message, err, (e) => apiErrorMessage(e, () => t('deploygov.error'))),
  });

  const decideMutation = useMutation({
    mutationFn: (kind: 'approve' | 'reject') =>
      kind === 'approve'
        ? approveDeployment(id, comment.trim() || undefined)
        : rejectDeployment(id, comment.trim() || undefined),
    onSuccess: (_data, kind) => {
      message.success(
        kind === 'approve' ? t('deploygov.reviews.approved') : t('deploygov.reviews.rejected'),
      );
      setDecisionFor(null);
      setComment('');
      // detail(id) is a prefix of gate(id), so the releasability answer an approval flips is
      // refetched by this one invalidation too.
      void queryClient.invalidateQueries({ queryKey: deploymentKeys.detail(id) });
      void queryClient.invalidateQueries({ queryKey: deploymentKeys.lists() });
      // The decided request leaves the reviewer queue — same reasoning as the cancel mutation.
      void queryClient.invalidateQueries({ queryKey: deploymentReviewKeys.lists() });
    },
    onError: (err) => showApiError(message, err, (e) => apiErrorMessage(e, () => t('deploygov.error'))),
  });

  const canCancel = request != null && request.submitted_by === user?.id && isCancellable(request);
  // Eligibility is the server's answer (#770) — it is not derivable here (review_progress lists
  // the awaited rules but is advisory), so a client-side check would offer a refused decision.
  const canDecide = request?.can_review === true;
  const isOwnPendingRequest =
    request != null && request.submitted_by === user?.id && request.status === 'PENDING_REVIEW';

  const approvalsGranted =
    request?.decisions.filter((d) => d.decision === 'APPROVED').length ?? 0;

  const decisionColumns: TableColumnsType<DeploymentDecision> = [
    {
      title: t('deploygov.detail.reviewer'),
      dataIndex: 'reviewer_id',
      render: (_v: string, d) => {
        const label = userDisplay(d.reviewer_display_name, d.reviewer_email);
        // Only a reviewer whose user row is gone comes without a name or email.
        if (!label) {
          return <span className="mono u-text-xs">{d.reviewer_id}</span>;
        }
        return (
          <div className="u-flex u-items-center u-gap-2">
            <Avatar name={label} size={20} />
            <span className="u-text-xs">{label}</span>
            {d.reviewer?.role && (
              <span className="u-text-xs u-fg-muted">({roleLabel(t, d.reviewer.role)})</span>
            )}
          </div>
        );
      },
    },
    {
      title: t('deploygov.detail.decision'),
      dataIndex: 'decision',
      render: (d: DeploymentDecision['decision']) => (
        <StatusTag tone={d === 'APPROVED' ? 'success' : d === 'REJECTED' ? 'danger' : 'warning'}>
          {reviewDecisionTypeLabel(t, d)}
        </StatusTag>
      ),
    },
    { title: t('deploygov.detail.stage'), dataIndex: 'stage' },
    {
      title: t('deploygov.detail.comment'),
      dataIndex: 'comment',
      render: (c: string | null) => c ?? '—',
    },
    {
      title: t('deploygov.detail.decidedAt'),
      dataIndex: 'decided_at',
      render: (v: string) => fmtDate(v),
    },
  ];

  const sampleColumns: TableColumnsType<DeploymentVerificationSample> = [
    {
      title: t('deploygov.detail.verificationSampledAt'),
      dataIndex: 'sampled_at',
      render: (v: string) => fmtDate(v),
    },
    {
      title: t('deploygov.detail.verificationCheck'),
      dataIndex: 'check_name',
      render: (name: string, sample) => (
        <div className="u-flex u-col">
          <span>{name}</span>
          {sample.step_key && (
            <span className="mono muted u-text-xs u-nowrap">
              {t('deploygov.detail.verificationStepKey', { key: sample.step_key })}
            </span>
          )}
        </div>
      ),
    },
    {
      title: t('deploygov.detail.verificationSource'),
      dataIndex: 'source',
      render: (source: VerificationSampleSource | null | undefined) => (
        <StatusTag tone={source === 'PIPELINE' ? 'info' : 'neutral'}>
          {verificationSampleSourceLabel(t, source ?? 'JOB')}
        </StatusTag>
      ),
    },
    {
      title: t('deploygov.detail.verificationResult'),
      dataIndex: 'passed',
      render: (passed: boolean) => (
        <VerificationTag status={passed ? 'PASSED' : 'FAILED'} />
      ),
    },
    {
      title: t('deploygov.detail.verificationObserved'),
      dataIndex: 'observed_value',
      render: (v: string | null | undefined) => (
        <span className="mono u-text-xs">
          {v ?? '—'}
        </span>
      ),
    },
    {
      title: t('deploygov.detail.verificationSampleDetail'),
      dataIndex: 'detail',
      render: (v: string | null | undefined) => v ?? '—',
    },
  ];

  const metadataEntries = Object.keys(request?.metadata ?? {});

  return (
    <Page>
      <PageHeader
        title={request?.pipeline_name ?? t('deploygov.detail.title')}
        subtitle={
          request ? `${request.version} → ${request.environment_name ?? request.environment_id}` : undefined
        }
        actions={<Button onClick={() => navigate('/deployments')}>{t('common.back')}</Button>}
      />
      {request && loadFailure && (
        <div className="u-px-gutter u-pt-4">
          <DetailRefreshError failure={loadFailure} />
        </div>
      )}
      <div className="u-flex-1 u-p-6 u-flex u-col u-gap-4 u-overflow-auto">
        {!request && !loadFailure && <Skeleton active paragraph={{ rows: 8 }} />}
        {!request && loadFailure && <DetailLoadError failure={loadFailure} backTo="/deployments" />}
        {request && (
          <>
            {request.status === 'APPROVED' && gate && (
              <Alert
                showIcon
                type={
                  gate.frozen ||
                  (gate.change_ticket_required && gate.change_ticket?.decision === 'REJECTED')
                    ? 'warning'
                    : gate.releasable
                    ? 'success'
                    : 'info'
                }
                title={
                  gate.frozen
                    ? gate.freeze_reason
                      ? t('deploygov.detail.bannerFrozenReason', { reason: gate.freeze_reason })
                      : t('deploygov.detail.bannerFrozen')
                    : gate.releasable
                    ? t('deploygov.detail.bannerReleasable')
                    : gate.change_ticket_required && gate.change_ticket?.decision === 'REJECTED'
                    ? t('deploygov.detail.bannerTicketRejected')
                    : gate.change_ticket_required && gate.change_ticket?.decision !== 'APPROVED'
                    ? t('deploygov.detail.bannerWaitingTicket')
                    : gate.linked_queries_ready === false
                    ? t('deploygov.detail.bannerWaitingLinkedQueries')
                    : gate.scheduled_for
                    ? t('deploygov.detail.bannerScheduled', { when: fmtDate(gate.scheduled_for) })
                    : t('deploygov.detail.bannerFrozen')
                }
              />
            )}

            {/* FAILED + SUCCEEDED: the deploy ran and is still live. Never phrase this as a
                rollback — AccessFlow does not roll anything back. Once the pipeline reports
                ROLLED_BACK (accepted after a breach, #1025) the "still running" advice is stale. */}
            {verificationStatus === 'FAILED' && (
              <Alert
                showIcon
                type={request.outcome === 'ROLLED_BACK' ? 'warning' : 'error'}
                title={
                  request.outcome === 'ROLLED_BACK'
                    ? t('deploygov.detail.verificationFailedRolledBackTitle')
                    : t('deploygov.detail.verificationFailedTitle')
                }
                description={
                  <>
                    {request.verification_detail && (
                      <div className="mono u-text-xs u-mb-1">
                        {request.verification_detail}
                      </div>
                    )}
                    {request.outcome === 'ROLLED_BACK'
                      ? t('deploygov.detail.verificationFailedRolledBackBody')
                      : t('deploygov.detail.verificationFailedBody')}
                  </>
                }
              />
            )}

            <Card size="small">
              <Descriptions
                column={{ xs: 1, sm: 1, md: 2 }}
                size="small"
                items={[
                  {
                    key: 'pipeline',
                    label: t('deploygov.detail.pipeline'),
                    children: request.pipeline_name ?? request.pipeline_id,
                  },
                  {
                    key: 'status',
                    label: t('deploygov.detail.status'),
                    children: <StatusPill status={request.status} />,
                  },
                  {
                    key: 'environment',
                    label: t('deploygov.detail.environment'),
                    children: request.environment_name ?? request.environment_id,
                  },
                  {
                    key: 'provider',
                    label: t('deploygov.detail.provider'),
                    children: request.provider ? pipelineProviderLabel(t, request.provider) : '—',
                  },
                  {
                    key: 'version',
                    label: t('deploygov.detail.version'),
                    children: <span className="mono">{request.version}</span>,
                  },
                  ...(driftRow ? [driftRow] : []),
                  // Beside drift on purpose: the matrix's unchanged "current" says nothing about
                  // whether that version is healthy.
                  ...(verificationStatus !== 'PENDING'
                    ? [
                        {
                          key: 'verification',
                          label: t('deploygov.detail.verification'),
                          // With no card to carry it, an unsampled request's reason sits here.
                          children: (
                            <span className="u-inline-flex u-items-center u-gap-2">
                              <VerificationTag status={verificationStatus} />
                              {!verificationSampled && verificationDetail && (
                                <span className="muted u-text-xs">
                                  {verificationDetail}
                                </span>
                              )}
                            </span>
                          ),
                        },
                      ]
                    : []),
                  {
                    key: 'commit',
                    label: t('deploygov.detail.commit'),
                    children: request.commit_sha ? (
                      <span className="mono u-text-xs">
                        {request.commit_sha}
                      </span>
                    ) : (
                      '—'
                    ),
                  },
                  {
                    key: 'artifact',
                    label: t('deploygov.detail.artifact'),
                    children: request.artifact_ref ? (
                      <span className="mono u-text-xs">
                        {request.artifact_ref}
                      </span>
                    ) : (
                      '—'
                    ),
                  },
                  {
                    key: 'run',
                    label: t('deploygov.detail.runUrl'),
                    children: request.run_url ? (
                      <a href={request.run_url} target="_blank" rel="noreferrer">
                        {t('deploygov.detail.openRun')}
                      </a>
                    ) : (
                      '—'
                    ),
                  },
                  {
                    key: 'externalRun',
                    label: t('deploygov.detail.externalRunId'),
                    children: request.external_run_id ? (
                      <span className="mono u-text-xs">
                        {request.external_run_id}
                      </span>
                    ) : (
                      '—'
                    ),
                  },
                  {
                    key: 'submitter',
                    label: t('deploygov.detail.submitter'),
                    children: (
                      <span className="u-inline-flex u-items-center u-gap-2">
                        {request.submitted_by_email ?? request.submitted_by}
                        <OnBehalfOfTag
                          email={request.on_behalf_of_email}
                          userId={request.on_behalf_of_user_id}
                        />
                      </span>
                    ),
                  },
                  {
                    key: 'reason',
                    label: t('deploygov.detail.submissionReason'),
                    children: submissionReasonLabel(t, request.submission_reason),
                  },
                  {
                    key: 'scheduled',
                    label: t('deploygov.detail.scheduled'),
                    children: request.scheduled_for ? fmtDate(request.scheduled_for) : '—',
                  },
                  {
                    key: 'created',
                    label: t('deploygov.detail.created'),
                    children: fmtDate(request.created_at),
                  },
                ]}
              />
            </Card>

            {(canCancel || canDecide || request.nudge_available_at) && (
              <div className="u-flex u-gap-3 u-items-center u-wrap">
                {canDecide && (
                  <>
                    <Button type="primary" onClick={() => setDecisionFor('approve')}>
                      {t('deploygov.reviews.approve')}
                    </Button>
                    <Button danger onClick={() => setDecisionFor('reject')}>
                      {t('deploygov.reviews.reject')}
                    </Button>
                  </>
                )}
                <NudgeReviewersButton
                  kind="deployment"
                  id={request.id}
                  availableAt={request.nudge_available_at}
                />
                {canCancel && (
                  <Popconfirm
                    title={t('deploygov.detail.cancelConfirmTitle')}
                    description={t('deploygov.detail.cancelConfirmBody')}
                    onConfirm={() => cancelMutation.mutate()}
                    okText={t('deploygov.detail.cancel')}
                    cancelText={t('common.cancel')}
                  >
                    <Button danger loading={cancelMutation.isPending}>
                      {t('deploygov.detail.cancel')}
                    </Button>
                  </Popconfirm>
                )}
                {/* The submitter never gets decide buttons; say why rather than leave the
                    absence unexplained. */}
                {isOwnPendingRequest && (
                  <span className="muted u-text-xs">
                    {t('deploygov.reviews.selfSubmissionHint')}
                  </span>
                )}
              </div>
            )}

            <div className="u-flex u-gap-4 u-items-start u-wrap">
              <div className="u-flex u-col u-gap-4" style={{ flex: 2, minWidth: 320 }}>
                {request.justification && (
                  <DetailCard title={t('deploygov.detail.justification')}>
                    <div className="u-text-sm u-p-4 u-leading-normal">
                      {request.justification}
                    </div>
                  </DetailCard>
                )}

                {(request.ai_risk_level != null || request.ai_summary) && (
                  <DetailCard
                    title={t('deploygov.detail.aiSummary')}
                    icon={<ThunderboltOutlined className="u-fg-accent" />}
                    extra={
                      request.ai_risk_level != null && request.ai_risk_score != null ? (
                        <RiskPill level={request.ai_risk_level} score={request.ai_risk_score} />
                      ) : undefined
                    }
                  >
                    <div className="u-text-sm u-p-4 u-leading-normal">
                      {request.ai_summary ?? '—'}
                    </div>
                  </DetailCard>
                )}

                <DetailCard title={t('deploygov.detail.approvals')}>
                  <div className="u-flex u-col u-gap-3 u-p-4">
                    <div className="u-flex u-items-center u-gap-3">
                      <Progress
                        type="circle"
                        size={44}
                        percent={
                          request.required_approvals > 0
                            ? Math.min(100, (approvalsGranted / request.required_approvals) * 100)
                            : 100
                        }
                        format={() => `${approvalsGranted}/${request.required_approvals}`}
                      />
                      <span className="u-text-sm">
                        {t('deploygov.detail.approvalsProgress', {
                          granted: approvalsGranted,
                          required: request.required_approvals,
                        })}
                      </span>
                    </div>
                    <DataTable<DeploymentDecision>
                      rowKey="id"
                      size="small"
                      pagination={false}
                      dataSource={request.decisions}
                      columns={decisionColumns}
                      locale={{ emptyText: '—' }}
                    />
                  </div>
                </DetailCard>

                <LinkedChangesPanel
                  links={request.linked_queries}
                  gated={request.status === 'PENDING_REVIEW' || request.status === 'APPROVED'}
                />

                {verificationSampled && (
                  <DetailCard
                    title={t('deploygov.detail.verification')}
                    extra={<VerificationTag status={verificationStatus} />}
                  >
                    <div className="u-flex u-col u-gap-3 u-p-4">
                      <Descriptions
                        size="small"
                        column={{ xs: 1, sm: 2, md: 3 }}
                        items={[
                          ...(request.verification_snapshot
                            ? [
                                {
                                  key: 'window',
                                  label: t('deploygov.detail.verificationWindow'),
                                  children: durationText(t, request.verification_snapshot.window),
                                },
                                {
                                  key: 'interval',
                                  label: t('deploygov.detail.verificationInterval'),
                                  children: durationText(
                                    t,
                                    request.verification_snapshot.sample_interval,
                                  ),
                                },
                                {
                                  key: 'threshold',
                                  label: t('deploygov.detail.verificationThreshold'),
                                  children: request.verification_snapshot.failure_threshold,
                                },
                                ...(request.verification_snapshot.pipeline_failure_threshold != null
                                  ? [
                                      {
                                        key: 'pipeline-threshold',
                                        label: t('deploygov.detail.verificationPipelineThreshold'),
                                        children:
                                          request.verification_snapshot.pipeline_failure_threshold,
                                      },
                                    ]
                                  : []),
                              ]
                            : []),
                          {
                            key: 'started',
                            label: t('deploygov.detail.verificationStarted'),
                            children: request.verification_started_at
                              ? fmtDate(request.verification_started_at)
                              : '—',
                          },
                          {
                            key: 'finished',
                            label: t('deploygov.detail.verificationFinished'),
                            children: request.verification_finished_at
                              ? fmtDate(request.verification_finished_at)
                              : '—',
                          },
                          {
                            key: 'detail',
                            label: t('deploygov.detail.verificationDetail'),
                            children: verificationDetail ?? '—',
                          },
                        ]}
                      />
                      <DataTable<DeploymentVerificationSample>
                        rowKey="id"
                        size="small"
                        pagination={false}
                        loading={samplesQuery.isLoading}
                        dataSource={samplesQuery.data ?? []}
                        columns={sampleColumns}
                        emptyTitle={t('deploygov.detail.verificationNoSamples')}
                        scroll={{ x: true }}
                      />
                    </div>
                  </DetailCard>
                )}

                {(request.change_ticket_required || request.change_ticket) && (
                  <DetailCard title={t('deploygov.detail.changeTicket')}>
                    <div className="u-flex u-col u-text-sm u-p-4 u-gap-2">
                      {request.change_ticket ? (
                        <>
                          <div className="u-flex u-justify-between u-gap-2">
                            <ChangeTicketLink ticket={request.change_ticket} />
                            <span className="muted">
                              {channelTypeLabel(t, request.change_ticket.system)}
                            </span>
                          </div>
                          <div className="muted">
                            {request.change_ticket.resolution
                              ? t('deploygov.detail.changeTicketStatusResolution', {
                                  status: request.change_ticket.status,
                                  resolution: request.change_ticket.resolution,
                                })
                              : t('deploygov.detail.changeTicketStatus', {
                                  status: request.change_ticket.status,
                                })}
                          </div>
                        </>
                      ) : (
                        <span className="muted">{t('deploygov.detail.changeTicketNone')}</span>
                      )}
                    </div>
                  </DetailCard>
                )}

                {metadataEntries.length > 0 && (
                  <DetailCard title={t('deploygov.detail.metadataJson')}>
                    <div className="u-p-4">
                      <pre
                        className="u-p-3 u-m-0 u-text-xs u-bg-sunken u-border u-rounded-md u-overflow-auto u-pre-wrap u-break-word" style={{ maxHeight: 280 }}
                      >
                        {JSON.stringify(request.metadata, null, 2)}
                      </pre>
                    </div>
                  </DetailCard>
                )}
              </div>
              <div className="u-flex-1" style={{ minWidth: 260 }}>
                <DetailCard title={t('deploygov.detail.timelineTitle')}>
                  <div className="u-p-4">
                    <ApprovalTimeline stages={buildDeploymentTimelineStages(request, t)} />
                  </div>
                </DetailCard>
              </div>
            </div>
          </>
        )}
      </div>
      {/* Dismissing clears the draft — a comment typed for one decision must never be carried
          into the opposite one. */}
      <Modal
        open={decisionFor !== null}
        title={
          decisionFor === 'approve'
            ? t('deploygov.reviews.approve')
            : t('deploygov.reviews.reject')
        }
        onCancel={() => {
          setDecisionFor(null);
          setComment('');
        }}
        okText={
          decisionFor === 'approve'
            ? t('deploygov.reviews.approve')
            : t('deploygov.reviews.reject')
        }
        confirmLoading={decideMutation.isPending}
        onOk={() => decisionFor && decideMutation.mutate(decisionFor)}
        destroyOnHidden
      >
        <Input.TextArea
          rows={3}
          maxLength={2000}
          placeholder={t('deploygov.reviews.comment')}
          value={comment}
          onChange={(e) => setComment(e.target.value)}
        />
      </Modal>
    </Page>
  );
}
