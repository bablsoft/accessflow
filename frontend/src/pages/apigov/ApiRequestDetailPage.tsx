import { useState } from 'react';
import { hasPermission } from '@/utils/permissions';
import { Alert, App, Button, Card, Descriptions, Input, Modal, Skeleton } from 'antd';
import type { TableColumnsType } from 'antd';
import {
  DownloadOutlined,
  EditOutlined,
  ExperimentOutlined,
  ThunderboltOutlined,
} from '@ant-design/icons';
import { useNavigate, useParams } from 'react-router-dom';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { DataTable, Page, StatusTag, useConfirm } from '@/components/layout';
import { PageHeader } from '@/components/common/PageHeader';
import { DetailLoadError, DetailRefreshError } from '@/components/common/DetailLoadError';
import { useLoadFailure } from '@/hooks/useLoadFailure';
import { DetailCard } from '@/components/common/DetailCard';
import { StatusPill } from '@/components/common/StatusPill';
import { RiskPill } from '@/components/common/RiskPill';
import {
  apiRequestKeys,
  approveApiReview,
  cancelApiRequest,
  downloadApiResponse,
  executeApiRequest,
  getApiRequest,
  rejectApiReview,
  replayApiRequest,
} from '@/api/apiRequests';
import { useAuthStore } from '@/store/authStore';
import {
  apiLimitKindLabel,
  apiPaginationStopReasonLabel,
  reviewDecisionTypeLabel,
  roleLabel,
  submissionReasonLabel,
} from '@/utils/enumLabels';
import { ApprovalTimeline, type TimelineStage } from '@/components/review/ApprovalTimeline';
import { NudgeReviewersButton } from '@/components/review/NudgeReviewersButton';
import { ResubmissionLinks } from '@/components/review/ResubmissionLinks';
import { isResubmittable } from '@/utils/resubmission';
import { decidedApprover, pendingApprovers, pendingWho } from '@/utils/reviewApprovers';
import { pendingAiPoll } from '@/utils/pendingAiPoll';
import { userDisplay } from '@/utils/userDisplay';
import { fmtDate } from '@/utils/dateFormat';
import {
  apiErrorMessage,
  apiQuotaWarning,
  apiReplayErrorMessage,
} from '@/utils/apiErrors';
import { showApiError } from '@/utils/showApiError';
import { apiSeriesState, canExecuteManually, recurrenceRuleLabel } from '@/utils/recurrence';
import type { ApiReviewDecision, QueryStatus } from '@/types/api';
import { OnBehalfOfTag } from '@/components/common/OnBehalfOfTag';
import {
  ApiRequestOccurrencesCard,
  SERIES_REFETCH_MS,
} from '@/components/apigov/ApiRequestOccurrencesCard';
import { ApiSeriesBanner } from '@/components/apigov/ApiSeriesBanner';
import { ApiResponseDiffCard } from './ApiResponseDiffCard';

// A replay (#886) clones a finished call; the server answers 409 for anything still in flight.
const REPLAYABLE_STATUSES: ReadonlySet<QueryStatus> = new Set([
  'EXECUTED',
  'FAILED',
  'REJECTED',
  'TIMED_OUT',
  'CANCELLED',
]);

export default function ApiRequestDetailPage() {
  const { t } = useTranslation();
  const { id = '' } = useParams();
  const { message } = App.useApp();
  const navigate = useNavigate();
  const queryClient = useQueryClient();
  const user = useAuthStore((s) => s.user);
  const confirmDanger = useConfirm();
  const [decisionFor, setDecisionFor] = useState<'approve' | 'reject' | null>(null);
  const [comment, setComment] = useState('');
  const [replayOpen, setReplayOpen] = useState(false);

  const requestQuery = useQuery({
    queryKey: apiRequestKeys.detail(id),
    queryFn: () => getApiRequest(id),
    enabled: !!id,
    // An active series (#979) moves on the server with every run. The cursor alone does not say so:
    // it is set at submission and stays set on a rejected or timed-out series.
    refetchInterval: ({ state }) =>
      pendingAiPoll(state.data?.status) ||
      (state.data && apiSeriesState(state.data) === 'active' ? SERIES_REFETCH_MS : false),
  });

  const loadFailure = useLoadFailure(requestQuery);

  const refresh = () => {
    queryClient.invalidateQueries({ queryKey: apiRequestKeys.detail(id) });
    queryClient.invalidateQueries({ queryKey: apiRequestKeys.lists() });
  };

  const executeMutation = useMutation({
    mutationFn: () => executeApiRequest(id),
    onSuccess: () => {
      message.success(t('apiGov.requests.executed'));
      refresh();
    },
    onError: (err) => {
      // A connector rate limit (#972) queues the request for retry rather than failing it:
      // warn, and refetch so the queued state shows without a reload.
      const warning = apiQuotaWarning(err, (kind) => apiLimitKindLabel(t, kind));
      if (warning) {
        message.warning(warning);
        refresh();
        return;
      }
      showApiError(message, err, (e) => apiErrorMessage(e, () => t('apiGov.error')));
    },
  });

  const cancelMutation = useMutation({
    mutationFn: () => cancelApiRequest(id),
    onSuccess: () => {
      message.success(t('apiGov.requests.cancelled'));
      refresh();
    },
    onError: (err) => showApiError(message, err, (e) => apiErrorMessage(e, () => t('apiGov.error'))),
  });

  const downloadMutation = useMutation({
    mutationFn: () => downloadApiResponse(id),
    onSuccess: ({ blob, filename }) => {
      const url = URL.createObjectURL(blob);
      const a = document.createElement('a');
      a.href = url;
      a.download = filename;
      document.body.appendChild(a);
      a.click();
      document.body.removeChild(a);
      URL.revokeObjectURL(url);
    },
    onError: (err) => showApiError(message, err, (e) => apiErrorMessage(e, () => t('apiGov.requests.downloadFailed'))),
  });

  const decideMutation = useMutation({
    mutationFn: (kind: 'approve' | 'reject') =>
      kind === 'approve'
        ? approveApiReview(id, comment.trim() || undefined)
        : rejectApiReview(id, comment.trim() || undefined),
    onSuccess: (_data, kind) => {
      message.success(kind === 'approve' ? t('apiGov.reviews.approved') : t('apiGov.reviews.rejected'));
      setDecisionFor(null);
      setComment('');
      refresh();
      queryClient.invalidateQueries({ queryKey: apiRequestKeys.reviewQueues() });
    },
    onError: (err) => showApiError(message, err, (e) => apiErrorMessage(e, () => t('apiGov.error'))),
  });

  const replayMutation = useMutation({
    mutationFn: () => replayApiRequest(id),
    onSuccess: (data) => {
      setReplayOpen(false);
      queryClient.invalidateQueries({ queryKey: apiRequestKeys.lists() });
      message.success(t('apiGov.requests.replaySuccess'));
      if (data.dropped_variable_override_count > 0) {
        message.warning(
          t('apiGov.requests.replayDroppedOverrides', { dropped: data.dropped_variable_override_count }),
        );
      }
      navigate(`/api-requests/${data.id}`);
    },
    onError: (err) => showApiError(message, err, apiReplayErrorMessage),
  });

  const request = requestQuery.data;

  // Only the original submitter may replay (#886) — the stored headers and body are resent as-is.
  const canReplay =
    request != null && REPLAYABLE_STATUSES.has(request.status) && request.submitted_by === user?.id;

  const canResubmit =
    request != null && request.submitted_by === user?.id && isResubmittable(request);

  // A deferred (scheduled) or rate-limit-queued APPROVED request is still cancellable by its
  // submitter (#972) — it has not run yet.
  const cancellableApproved =
    request != null &&
    request.status === 'APPROVED' &&
    request.submitted_by === user?.id &&
    (request.scheduled_for != null || request.throttled_until != null);
  const seriesState = request ? apiSeriesState(request) : null;
  // Reviewers can stop an approved series too: one approval let every run through.
  const canCancelSeries =
    seriesState === 'active' &&
    (request?.submitted_by === user?.id || hasPermission(user, 'API_REQUEST_REVIEW'));
  const canDecide =
    request != null &&
    hasPermission(user, 'API_REQUEST_REVIEW') &&
    request.status === 'PENDING_REVIEW' &&
    request.submitted_by !== user?.id;

  // Who has decided and who is still awaited (#1360) — only while the request is in review.
  const reviewStages: TimelineStage[] =
    request?.review_progress != null
      ? [
          {
            label: t('queries.detail.timeline_review_label'),
            who: pendingWho(request.review_progress, t),
            active: true,
            approvers: [
              ...request.decisions.map((d) => decidedApprover(d, t)),
              ...pendingApprovers(request.review_progress, t),
            ],
          },
        ]
      : [];

  const decisionColumns: TableColumnsType<ApiReviewDecision> = [
    {
      title: t('apiGov.requests.reviewer'),
      key: 'reviewer',
      render: (_: unknown, d: ApiReviewDecision) => (
        <span className="u-flex u-items-center u-gap-2 u-wrap">
          <span>{userDisplay(d.reviewer?.display_name, d.reviewer?.email) || d.reviewer_id}</span>
          {d.reviewer?.role && (
            <span className="u-fg-muted">({roleLabel(t, d.reviewer.role)})</span>
          )}
          <OnBehalfOfTag
            email={d.on_behalf_of?.email}
            displayName={d.on_behalf_of?.display_name}
          />
        </span>
      ),
    },
    {
      title: t('apiGov.requests.decision'),
      dataIndex: 'decision',
      render: (d: ApiReviewDecision['decision']) => (
        <StatusTag tone={d === 'APPROVED' ? 'success' : d === 'REJECTED' ? 'danger' : 'warning'}>
          {reviewDecisionTypeLabel(t, d)}
        </StatusTag>
      ),
    },
    { title: t('apiGov.requests.stage'), dataIndex: 'stage' },
    {
      title: t('apiGov.requests.comment'),
      dataIndex: 'comment',
      render: (c: string | null) => c ?? '—',
    },
    {
      title: t('apiGov.requests.decidedAt'),
      dataIndex: 'decided_at',
      render: (v: string) => fmtDate(v),
    },
  ];

  return (
    <Page>
      <PageHeader
        title={request?.connector_name ?? t('apiGov.requests.title')}
        subtitle={request ? `${request.verb} ${request.request_path}` : undefined}
        actions={
          <>
            <Button onClick={() => navigate('/api-requests')}>{t('common.back')}</Button>
            {canResubmit && (
              <Button
                icon={<EditOutlined />}
                onClick={() => navigate(`/api-editor?resubmit=${id}`)}
              >
                {t('resubmission.edit_and_resubmit')}
              </Button>
            )}
            {canReplay && (
              <Button icon={<ExperimentOutlined />} onClick={() => setReplayOpen(true)}>
                {t('apiGov.requests.replayButton')}
              </Button>
            )}
          </>
        }
      />
      {request && loadFailure && (
        <div className="u-px-gutter u-pt-4">
          <DetailRefreshError failure={loadFailure} />
        </div>
      )}
      <div className="u-flex-1 u-p-6 u-flex u-col u-gap-4 u-overflow-auto">
        {!request && !loadFailure && <Skeleton active paragraph={{ rows: 8 }} />}
        {!request && loadFailure && <DetailLoadError failure={loadFailure} backTo="/api-requests" />}
        {request && (
          <>
            <Card size="small">
              <Descriptions
                column={{ xs: 1, sm: 1, md: 2 }}
                size="small"
                items={[
                  {
                    key: 'connector',
                    label: t('apiGov.requests.connector'),
                    children: request.connector_name ?? request.connector_id,
                  },
                  {
                    key: 'status',
                    label: t('apiGov.requests.status'),
                    children: <StatusPill status={request.status} />,
                  },
                  {
                    key: 'verb',
                    label: t('apiGov.requests.verb'),
                    children: <span className="mono">{request.verb}</span>,
                  },
                  {
                    key: 'path',
                    label: t('apiGov.requests.path'),
                    children: <span className="mono">{request.request_path}</span>,
                  },
                  {
                    key: 'risk',
                    label: t('apiGov.requests.risk'),
                    children:
                      request.ai_risk_level != null && request.ai_risk_score != null ? (
                        <RiskPill level={request.ai_risk_level} score={request.ai_risk_score} />
                      ) : (
                        '—'
                      ),
                  },
                  {
                    key: 'submitter',
                    label: t('apiGov.requests.submitter'),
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
                    label: t('apiGov.requests.submissionReason'),
                    children: submissionReasonLabel(t, request.submission_reason),
                  },
                  {
                    key: 'trace',
                    label: t('apiGov.requests.traceId'),
                    children: <span className="mono u-text-xs">{request.trace_id ?? '—'}</span>,
                  },
                  {
                    key: 'span',
                    label: t('apiGov.requests.spanId'),
                    children: <span className="mono u-text-xs">{request.span_id ?? '—'}</span>,
                  },
                  {
                    key: 'code',
                    label: t('apiGov.requests.responseCode'),
                    children: request.response_status_code ?? '—',
                  },
                  {
                    key: 'duration',
                    label: t('apiGov.requests.duration'),
                    children: request.response_duration_ms != null ? `${request.response_duration_ms} ms` : '—',
                  },
                  {
                    key: 'created',
                    label: t('apiGov.requests.created'),
                    children: fmtDate(request.created_at),
                  },
                  {
                    key: 'scheduled',
                    label: t('apiGov.requests.scheduled'),
                    children: request.scheduled_for ? fmtDate(request.scheduled_for) : '—',
                  },
                  ...(request.recurrence_rule
                    ? [
                        {
                          key: 'recurrence',
                          label: t('apiGov.recurrence.repeats'),
                          children: recurrenceRuleLabel(t, request.recurrence_rule),
                        },
                        {
                          key: 'recurrence-until',
                          label: t('apiGov.recurrence.until'),
                          children: request.recurrence_until ? fmtDate(request.recurrence_until) : '—',
                        },
                      ]
                    : []),
                  ...(request.pages_fetched != null
                    ? [
                        {
                          key: 'pages',
                          label: t('apiGov.pagination.pagesFetched'),
                          children: (
                            <span data-testid="api-request-pages">
                              {request.pages_fetched}
                              {request.pagination_stop_reason &&
                                ` · ${apiPaginationStopReasonLabel(t, request.pagination_stop_reason)}`}
                            </span>
                          ),
                        },
                      ]
                    : []),
                  ...(request.status === 'APPROVED' && request.throttled_until
                    ? [
                        {
                          key: 'throttled',
                          label: t('apiGov.requests.throttled'),
                          children: (
                            <span data-testid="api-request-throttled">
                              {t('apiGov.requests.throttledUntil', {
                                date: fmtDate(request.throttled_until),
                              })}
                              {(request.throttle_count ?? 0) > 1 &&
                                ` · ${t('apiGov.requests.throttleCount', {
                                  value: request.throttle_count,
                                })}`}
                            </span>
                          ),
                        },
                      ]
                    : []),
                ]}
              />
            </Card>

            {(request.resubmission_of || request.resubmitted_as_id) && (
              <div className="u-flex u-gap-4 u-wrap">
                <ResubmissionLinks
                  request={request}
                  pathFor={(target) => `/api-requests/${target}`}
                />
              </div>
            )}

            <ApiSeriesBanner request={request} />

            {(request.status === 'APPROVED' ||
              request.status === 'PENDING_AI' ||
              request.status === 'PENDING_REVIEW') && (
              <div className="u-flex u-gap-2">
                {canExecuteManually(request) && (
                  <Button type="primary" loading={executeMutation.isPending} onClick={() => executeMutation.mutate()}>
                    {t('apiGov.requests.execute')}
                  </Button>
                )}
                {canDecide && (
                  <>
                    <Button type="primary" onClick={() => setDecisionFor('approve')}>
                      {t('apiGov.reviews.approve')}
                    </Button>
                    <Button danger onClick={() => setDecisionFor('reject')}>
                      {t('apiGov.reviews.reject')}
                    </Button>
                  </>
                )}
                <NudgeReviewersButton
                  kind="api"
                  id={request.id}
                  availableAt={request.nudge_available_at}
                />
                {!canDecide &&
                  (request.status === 'PENDING_AI' ||
                    request.status === 'PENDING_REVIEW' ||
                    cancellableApproved) && (
                  <Button danger loading={cancelMutation.isPending} onClick={() => cancelMutation.mutate()}>
                    {t('apiGov.requests.cancel')}
                  </Button>
                )}
                {canCancelSeries && (
                  <Button
                    danger
                    loading={cancelMutation.isPending}
                    onClick={() =>
                      confirmDanger({
                        title: t('apiGov.recurrence.cancelConfirm'),
                        content: t('apiGov.recurrence.cancelBody'),
                        okText: t('apiGov.recurrence.cancelSeries'),
                        onOk: () => cancelMutation.mutate(),
                      })
                    }
                  >
                    {t('apiGov.recurrence.cancelSeries')}
                  </Button>
                )}
              </div>
            )}

            {seriesState && (
              <ApiRequestOccurrencesCard
                key={request.id}
                seriesId={request.id}
                nextRunAt={request.recurrence_next_run_at ?? null}
              />
            )}

            {request.justification && (
              <DetailCard title={t('apiGov.requests.justification')}>
                <div className="u-text-sm u-p-4 u-leading-normal">
                  {request.justification}
                </div>
              </DetailCard>
            )}

            {Object.keys(request.variable_overrides ?? {}).length > 0 && (
              <DetailCard title={t('apiGov.requests.variableOverrides')}>
                <div className="u-p-4">
                  {/* The signing *inputs* the submitter supplied. The resolved outputs (nonce,
                      signature) are execution-time only and are deliberately never surfaced. */}
                  <div className="muted u-text-xs u-mb-2">
                    {t('apiGov.requests.variableOverridesHint')}
                  </div>
                  <DataTable
                    rowKey="name"
                    size="small"
                    pagination={false}
                    dataSource={Object.entries(request.variable_overrides).map(([name, value]) => ({
                      name,
                      value,
                    }))}
                    columns={[
                      {
                        title: t('apiGov.requests.variableName'),
                        dataIndex: 'name',
                        width: 220,
                        render: (v: string) => (
                          <span className="mono u-text-xs">{`{{${v}}}`}</span>
                        ),
                      },
                      {
                        title: t('apiGov.requests.variableValue'),
                        dataIndex: 'value',
                        render: (v: string) => (
                          <span className="mono u-text-xs">
                            {v}
                          </span>
                        ),
                      },
                    ]}
                  />
                </div>
              </DetailCard>
            )}

            <DetailCard
              title={t('apiGov.requests.aiSummary')}
              icon={<ThunderboltOutlined className="u-fg-accent" />}
            >
              <div className="u-text-sm u-p-4 u-leading-normal">
                {request.ai_summary || (
                  <span className="muted">
                    {request.status === 'PENDING_AI'
                      ? t('apiGov.requests.aiAwaiting')
                      : t('apiGov.requests.aiNotPerformed')}
                  </span>
                )}
              </div>
            </DetailCard>

            {request.error_message && (
              <DetailCard title={t('apiGov.requests.error')}>
                <div className="u-p-4">
                  <span className="u-fg-risk-high">{request.error_message}</span>
                </div>
              </DetailCard>
            )}

            {request.response_snapshot && (
              <DetailCard
                title={t('apiGov.requests.snapshot')}
                extra={
                  <span className="u-inline-flex u-gap-2 u-items-center u-ml-auto">
                    {request.response_truncated && <StatusTag tone="warning">{t('apiGov.requests.truncated')}</StatusTag>}
                    <Button
                      size="small"
                      icon={<DownloadOutlined />}
                      loading={downloadMutation.isPending}
                      onClick={() => downloadMutation.mutate()}
                    >
                      {t('apiGov.requests.downloadResponse')}
                    </Button>
                  </span>
                }
              >
                <div className="u-p-4">
                  {request.response_snapshot_preview_truncated && (
                    <Alert
                      type="info"
                      showIcon
                      className="u-mb-2"
                      title={t('apiGov.requests.previewTruncated')}
                    />
                  )}
                  <pre
                    className="u-p-3 u-m-0 u-text-xs u-bg-sunken u-border u-rounded-md u-overflow-auto u-pre-wrap u-break-word" style={{ maxHeight: 360 }}
                  >
                    {request.response_snapshot}
                  </pre>
                </div>
              </DetailCard>
            )}

            {request.status === 'EXECUTED' && request.response_snapshot && (
              <ApiResponseDiffCard request={request} />
            )}

            {reviewStages.length > 0 && <ApprovalTimeline stages={reviewStages} />}

            <DetailCard title={t('apiGov.requests.decisions')}>
              <div className="u-p-4">
                <DataTable<ApiReviewDecision>
                  rowKey="id"
                  size="small"
                  pagination={false}
                  dataSource={request.decisions}
                  columns={decisionColumns}
                  locale={{ emptyText: '—' }}
                />
              </div>
            </DetailCard>
          </>
        )}
      </div>
      <Modal
        open={decisionFor !== null}
        title={decisionFor === 'approve' ? t('apiGov.reviews.approve') : t('apiGov.reviews.reject')}
        onCancel={() => setDecisionFor(null)}
        confirmLoading={decideMutation.isPending}
        onOk={() => decisionFor && decideMutation.mutate(decisionFor)}
      >
        {decisionFor === 'approve' && request?.recurrence_rule && (
          <Alert
            type="warning"
            showIcon
            className="u-mb-3"
            title={t('apiGov.recurrence.approveNotice')}
          />
        )}
        <Input.TextArea
          rows={3}
          placeholder={t('apiGov.reviews.comment')}
          value={comment}
          onChange={(e) => setComment(e.target.value)}
        />
      </Modal>
      <Modal
        open={replayOpen}
        title={t('apiGov.requests.replayModalTitle')}
        onCancel={() => setReplayOpen(false)}
        onOk={() => replayMutation.mutate()}
        okText={t('apiGov.requests.replaySubmit')}
        okButtonProps={{ loading: replayMutation.isPending }}
        cancelText={t('common.cancel')}
        destroyOnHidden
      >
        <p>{t('apiGov.requests.replayModalBody')}</p>
      </Modal>
    </Page>
  );
}
