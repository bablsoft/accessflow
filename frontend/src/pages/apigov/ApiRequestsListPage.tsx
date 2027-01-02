import { useMemo, useState } from 'react';
import { App, Button, DatePicker, Input, Select, Tooltip } from 'antd';
import type { TableColumnsType } from 'antd';
import type { Dayjs } from 'dayjs';
import { ClockCircleOutlined, HourglassOutlined, SyncOutlined } from '@ant-design/icons';
import { useNavigate } from 'react-router-dom';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { DataTable, FilterBar, Page, PageBody } from '@/components/layout';
import { PageHeader } from '@/components/common/PageHeader';
import { useCompactTable } from '@/hooks/useCompactTable';
import { useLastPageFallback } from '@/hooks/useLastPageFallback';
import { useLoadFailure } from '@/hooks/useLoadFailure';
import { useMediaQuery } from '@/hooks/useMediaQuery';
import { StatusPill } from '@/components/common/StatusPill';
import { RiskPill } from '@/components/common/RiskPill';
import {
  apiRequestKeys,
  cancelApiRequest,
  executeApiRequest,
  listApiRequests,
} from '@/api/apiRequests';
import { apiConnectorKeys, listApiConnectors } from '@/api/apiConnectors';
import { apiLimitKindLabel, enumOptions, queryStatusLabel, riskLevelLabel } from '@/utils/enumLabels';
import { fmtDate, timeAgo } from '@/utils/dateFormat';
import { apiErrorMessage, apiQuotaWarning } from '@/utils/apiErrors';
import { showApiError } from '@/utils/showApiError';
import { usePermission } from '@/utils/permissions';
import { canExecuteManually, recurrenceRuleLabel } from '@/utils/recurrence';
import type { ApiRequest, QueryStatus, RiskLevel } from '@/types/api';

const STATUSES: QueryStatus[] = [
  'PENDING_AI', 'PENDING_REVIEW', 'APPROVED', 'EXECUTED', 'REJECTED', 'TIMED_OUT', 'FAILED', 'CANCELLED',
];
const RISKS: RiskLevel[] = ['LOW', 'MEDIUM', 'HIGH', 'CRITICAL'];
const VERBS = ['GET', 'POST', 'PUT', 'PATCH', 'DELETE'];

const PAGE_SIZE = 20;

export default function ApiRequestsListPage() {
  const { t } = useTranslation();
  const { message } = App.useApp();
  const navigate = useNavigate();
  const queryClient = useQueryClient();

  const [q, setQ] = useState('');
  const [status, setStatus] = useState<QueryStatus | 'all'>('all');
  const [connector, setConnector] = useState<string | 'all'>('all');
  const [verb, setVerb] = useState<string | 'all'>('all');
  const [risk, setRisk] = useState<RiskLevel | 'all'>('all');
  const [traceId, setTraceId] = useState('');
  const [spanId, setSpanId] = useState('');
  const [range, setRange] = useState<[Dayjs | null, Dayjs | null] | null>(null);
  const [page, setPage] = useState(0);
  const canSubmit = usePermission('QUERY_SUBMIT_DML');
  const phone = useMediaQuery('(max-width: 720px)');
  const compact = useCompactTable();
  const activeCount =
    [traceId, spanId, range].filter(Boolean).length +
    [status, connector, verb, risk].filter((value) => value !== 'all').length;
  const isFiltered = activeCount > 0 || !!q;
  const clearFilters = () => {
    setQ('');
    setStatus('all');
    setConnector('all');
    setVerb('all');
    setRisk('all');
    setTraceId('');
    setSpanId('');
    setRange(null);
    setPage(0);
  };

  const filters = useMemo(
    () => ({
      status: status === 'all' ? undefined : status,
      connector_id: connector === 'all' ? undefined : connector,
      verb: verb === 'all' ? undefined : verb,
      trace_id: traceId.trim() || undefined,
      span_id: spanId.trim() || undefined,
      from: range?.[0] ? range[0].toISOString() : undefined,
      to: range?.[1] ? range[1].endOf('day').toISOString() : undefined,
      page,
      size: PAGE_SIZE,
    }),
    [status, connector, verb, traceId, spanId, range, page],
  );

  const requestsQuery = useQuery({
    queryKey: apiRequestKeys.list(filters),
    queryFn: () => listApiRequests(filters),
  });
  const failure = useLoadFailure(requestsQuery);
  const pastEnd = useLastPageFallback(page, requestsQuery.data?.total_pages, setPage);

  const connectorsQuery = useQuery({
    queryKey: apiConnectorKeys.list({ size: 100 }),
    queryFn: () => listApiConnectors({ size: 100 }),
  });

  const invalidate = () => queryClient.invalidateQueries({ queryKey: apiRequestKeys.lists() });

  const cancelMutation = useMutation({
    mutationFn: cancelApiRequest,
    onSuccess: () => {
      message.success(t('apiGov.requests.cancelled'));
      invalidate();
    },
    onError: (err) => showApiError(message, err, (e) => apiErrorMessage(e, () => t('apiGov.error'))),
  });

  const executeMutation = useMutation({
    mutationFn: executeApiRequest,
    onSuccess: () => {
      message.success(t('apiGov.requests.executed'));
      invalidate();
    },
    onError: (err) => {
      // A connector rate limit (#972) queues the request rather than failing it (#974).
      const warning = apiQuotaWarning(err, (kind) => apiLimitKindLabel(t, kind));
      if (warning) {
        message.warning(warning);
        invalidate();
        return;
      }
      showApiError(message, err, (e) => apiErrorMessage(e, () => t('apiGov.error')));
    },
  });

  const rows = useMemo(() => requestsQuery.data?.content ?? [], [requestsQuery.data]);

  // Free-text + risk filter happen client-side over the current page (the server has no full-text
  // filter, and risk lives on the embedded ai_analysis snapshot, which is not server-filterable).
  const filtered = useMemo(
    () =>
      rows.filter((r) => {
        if (risk !== 'all' && r.ai_risk_level !== risk) return false;
        if (q) {
          const n = q.toLowerCase();
          if (
            !r.id.toLowerCase().includes(n) &&
            !(r.connector_name ?? '').toLowerCase().includes(n) &&
            !(r.submitted_by_email ?? '').toLowerCase().includes(n) &&
            !r.request_path.toLowerCase().includes(n)
          ) {
            return false;
          }
        }
        return true;
      }),
    [rows, q, risk],
  );

  const cols: TableColumnsType<ApiRequest> = [
    {
      title: t('apiGov.requests.id'),
      dataIndex: 'id',
      width: compact ? undefined : 90,
      render: (v: string) => <span className="mono muted u-text-xs">{v.slice(0, 8)}</span>,
    },
    {
      title: t('apiGov.requests.connector'),
      width: compact ? undefined : 160,
      render: (_v, r) => {
        const connectorCell = (
          <span className="u-inline-flex u-items-center u-gap-2">
            <span className="u-text-sm">{r.connector_name ?? r.connector_id.slice(0, 8)}</span>
            {r.scheduled_for && (
              <Tooltip title={t('apiGov.requests.scheduledFor', { when: fmtDate(r.scheduled_for) })}>
                <ClockCircleOutlined
                  aria-label={t('apiGov.requests.scheduledForAria')}
                  className="u-fg-accent u-text-xs"
                />
              </Tooltip>
            )}
            {r.recurrence_rule && (
              <Tooltip
                title={t('apiGov.recurrence.tooltip', { rule: recurrenceRuleLabel(t, r.recurrence_rule) })}
              >
                <SyncOutlined
                  aria-label={t('apiGov.recurrence.recurring')}
                  className="u-fg-accent u-text-xs"
                />
              </Tooltip>
            )}
            {r.status === 'APPROVED' && r.throttled_until && (
              <Tooltip title={t('apiGov.requests.throttledTooltip', { when: fmtDate(r.throttled_until) })}>
                <HourglassOutlined
                  aria-label={t('apiGov.requests.throttledAria')}
                  className="u-fg-warning u-text-xs"
                />
              </Tooltip>
            )}
          </span>
        );
        if (!compact) return connectorCell;
        return (
          <div className="u-break-word">
            {connectorCell}
            <div className="muted u-text-2xs">{timeAgo(r.created_at)}</div>
          </div>
        );
      },
    },
    { title: t('apiGov.requests.verb'), dataIndex: 'verb', responsive: ['md'], width: 80, render: (v: string) => <span className="mono u-text-xs">{v}</span> },
    {
      title: t('apiGov.requests.path'),
      dataIndex: 'request_path',
      responsive: ['md'],
      ellipsis: true,
      render: (v: string) => <span className="mono u-text-xs">{v}</span>,
    },
    {
      title: t('apiGov.requests.status'),
      dataIndex: 'status',
      width: compact ? undefined : 130,
      render: (v: QueryStatus) => <StatusPill status={v} />,
    },
    {
      title: t('apiGov.requests.risk'),
      responsive: ['md'],
      width: 120,
      render: (_v, r) =>
        r.ai_risk_level != null && r.ai_risk_score != null ? (
          <RiskPill level={r.ai_risk_level} score={r.ai_risk_score} />
        ) : (
          <span className="muted u-text-2xs">—</span>
        ),
    },
    {
      title: t('apiGov.requests.submitter'),
      responsive: ['md'],
      width: 160,
      ellipsis: true,
      render: (_v, r) => (
        <span className="u-text-xs">{r.submitted_by_email ?? r.submitted_by.slice(0, 8)}</span>
      ),
    },
    {
      title: t('apiGov.requests.created'),
      dataIndex: 'created_at',
      responsive: ['md'],
      width: 110,
      render: (v: string) => <span className="muted u-text-xs">{timeAgo(v)}</span>,
    },
    {
      title: t('apiGov.requests.actions'),
      key: 'actions',
      // The detail page, one tap away, has the same actions.
      responsive: ['md'],
      width: 160,
      render: (_v, r) => (
        <span role="presentation" className="u-flex u-gap-2" onClick={(e) => e.stopPropagation()}>
          <Button size="small" onClick={() => navigate(`/api-requests/${r.id}`)}>
            {t('apiGov.requests.view')}
          </Button>
          {canExecuteManually(r) && (
            <Button
              size="small"
              type="primary"
              loading={executeMutation.isPending && executeMutation.variables === r.id}
              onClick={() => executeMutation.mutate(r.id)}
            >
              {t('apiGov.requests.execute')}
            </Button>
          )}
          {(r.status === 'PENDING_AI' || r.status === 'PENDING_REVIEW') && (
            <Button
              size="small"
              danger
              loading={cancelMutation.isPending && cancelMutation.variables === r.id}
              onClick={() => cancelMutation.mutate(r.id)}
            >
              {t('apiGov.requests.cancel')}
            </Button>
          )}
        </span>
      ),
    },
  ];

  const countLabel = t('apiGov.requests.countLabel', {
    filtered: filtered.length,
    total: requestsQuery.data?.total_elements ?? 0,
  });

  return (
    <Page>
      <PageHeader title={t('apiGov.requests.title')} subtitle={t('apiGov.requests.subtitle')} />
      <FilterBar activeCount={activeCount}>
        <FilterBar.Search
          placeholder={t('apiGov.requests.searchPlaceholder')}
          value={q}
          onChange={(e) => setQ(e.target.value)}
          className="u-w-lg"
          allowClear={false}
        />
        <Select
          value={status}
          onChange={(v) => { setStatus(v); setPage(0); }}
          options={[
            { value: 'all', label: t('apiGov.requests.filterAllStatuses') },
            ...enumOptions(STATUSES, queryStatusLabel, t),
          ]}
          className="u-w-sm"
        />
        <Select
          value={connector}
          onChange={(v) => { setConnector(v); setPage(0); }}
          options={[
            { value: 'all', label: t('apiGov.requests.filterAllConnectors') },
            ...(connectorsQuery.data?.content ?? []).map((c) => ({ value: c.id, label: c.name })),
          ]}
          className="u-w-md"
        />
        <Select
          value={verb}
          onChange={(v) => { setVerb(v); setPage(0); }}
          options={[
            { value: 'all', label: t('apiGov.requests.filterAllVerbs') },
            ...VERBS.map((v) => ({ value: v, label: v })),
          ]}
          className="u-w-xs"
        />
        <Select
          value={risk}
          onChange={(v) => setRisk(v)}
          options={[
            { value: 'all', label: t('apiGov.requests.filterAllRisk') },
            ...enumOptions(RISKS, riskLevelLabel, t),
          ]}
          className="u-w-xs"
        />
        <Input
          placeholder={t('apiGov.requests.filterTraceId')}
          value={traceId}
          onChange={(e) => { setTraceId(e.target.value); setPage(0); }}
          className="u-w-sm"
          aria-label={t('apiGov.requests.traceId')}
        />
        <Input
          placeholder={t('apiGov.requests.filterSpanId')}
          value={spanId}
          onChange={(e) => { setSpanId(e.target.value); setPage(0); }}
          className="u-w-xs"
          aria-label={t('apiGov.requests.spanId')}
        />
        <DatePicker.RangePicker
          value={range as [Dayjs | null, Dayjs | null]}
          onChange={(v) => {
            setRange(v as [Dayjs | null, Dayjs | null] | null);
            setPage(0);
          }}
        />
        {phone ? (
          <FilterBar.Count>{countLabel}</FilterBar.Count>
        ) : (
          // Not `FilterBar.Count`: where the count wraps, that would move it to the other end.
          <>
            <div className="u-flex-1" />
            <span className="mono muted u-text-2xs">{countLabel}</span>
          </>
        )}
      </FilterBar>
      <PageBody flush>
        <DataTable<ApiRequest>
          rowKey="id"
          skeleton={requestsQuery.isPending || pastEnd}
          failure={failure}
          errorTitle={t('apiGov.requests.loadError')}
          filtered={isFiltered}
          onClearFilters={clearFilters}
          emptyTitle={t('apiGov.requests.empty')}
          emptyDescription={t('apiGov.requests.emptyDescription')}
          emptyAction={
            canSubmit && (
              <Button type="primary" onClick={() => navigate('/api-editor')}>
                {t('apiGov.requests.emptyAction')}
              </Button>
            )
          }
          dataSource={filtered}
          columns={cols}
          scroll={{ x: compact || 'max-content' }}
          pagination={{
            current: page + 1,
            pageSize: PAGE_SIZE,
            total: requestsQuery.data?.total_elements ?? 0,
            showSizeChanger: false,
            onChange: (p) => setPage(p - 1),
          }}
          onRowActivate={(record) => navigate(`/api-requests/${record.id}`)}
        />
      </PageBody>
    </Page>
  );
}
