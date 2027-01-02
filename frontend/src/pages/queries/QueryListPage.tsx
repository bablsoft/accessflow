import { useCallback, useMemo } from 'react';
import { App, Button, DatePicker, Select, Tooltip } from 'antd';
import type { TableColumnsType } from 'antd';
import dayjs from 'dayjs';
import {
  ClockCircleOutlined,
  DownloadOutlined,
  SyncOutlined,
} from '@ant-design/icons';
import { useNavigate } from 'react-router-dom';
import { useMutation, useQuery } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { PageHeader } from '@/components/common/PageHeader';
import {
  ColumnChooser,
  DataTable,
  FilterBar,
  FilterInput,
  Page,
  PageBody,
  SavedViewsPicker,
} from '@/components/layout';
import { StatusPill } from '@/components/common/StatusPill';
import { RiskPill } from '@/components/common/RiskPill';
import { QueryTypePill } from '@/components/common/QueryTypePill';
import { Avatar } from '@/components/common/Avatar';
import { datasourceKeys, listDatasources } from '@/api/datasources';
import { exportQueriesCsv, listQueries, queryKeys } from '@/api/queries';
import { useCompactTable } from '@/hooks/useCompactTable';
import { useColumnVisibility } from '@/hooks/useColumnVisibility';
import { useLastPageFallback } from '@/hooks/useLastPageFallback';
import { useListUrlState } from '@/hooks/useListUrlState';
import { useLoadFailure } from '@/hooks/useLoadFailure';
import { useDefaultView } from '@/hooks/useSavedViews';
import { fmtDate, timeAgo } from '@/utils/dateFormat';
import {
  enumOptions,
  queryStatusLabel,
  queryTypeLabel,
  riskLevelLabel,
} from '@/utils/enumLabels';
import {
  clientSide,
  enumParam,
  instantParam,
  pageParam,
  textParam,
  uuidParam,
} from '@/utils/listUrlParams';
import { userDisplay } from '@/utils/userDisplay';
import { apiErrorMessage } from '@/utils/apiErrors';
import { usePermission } from '@/utils/permissions';
import { showApiError } from '@/utils/showApiError';
import type {
  QueryListItem,
  QueryStatus,
  QueryType,
  RiskLevel,
} from '@/types/api';

const STATUSES: QueryStatus[] = [
  'PENDING_AI', 'PENDING_REVIEW', 'APPROVED', 'EXECUTED', 'REJECTED', 'TIMED_OUT', 'FAILED', 'CANCELLED',
];
const TYPES: QueryType[] = ['SELECT', 'INSERT', 'UPDATE', 'DELETE', 'DDL'];
const RISKS: RiskLevel[] = ['LOW', 'MEDIUM', 'HIGH', 'CRITICAL'];

const PAGE_SIZE = 20;
const DATASOURCE_PAGE = { page: 0, size: 100 };

const URL_PARAMS = {
  status: enumParam(STATUSES),
  query_type: enumParam(TYPES),
  risk: clientSide(enumParam(RISKS)),
  datasource_id: uuidParam(),
  application_name: textParam(),
  q: clientSide(textParam()),
  from: instantParam(),
  to: instantParam(),
  page: pageParam(),
};

const LOCKED_COLUMNS = ['id'];

export function QueryListPage() {
  const { t } = useTranslation();
  const navigate = useNavigate();
  const { message } = App.useApp();
  const canSubmit = usePermission('QUERY_SUBMIT_DML');
  const compact = useCompactTable();

  const listState = useListUrlState(URL_PARAMS);
  const ready = useDefaultView('queries', listState);
  const { values, set, reset } = listState;
  const { status, query_type: type, risk, datasource_id: datasource, q, from, to, page } = values;

  const filters = useMemo(
    () => ({
      status: status ?? undefined,
      query_type: type ?? undefined,
      datasource_id: datasource ?? undefined,
      application_name: values.application_name || undefined,
      from: from ?? undefined,
      to: to ?? undefined,
      page,
      size: PAGE_SIZE,
    }),
    [status, type, datasource, values.application_name, from, to, page],
  );

  const activeCount = [
    status, type, risk, datasource, values.application_name, from || to,
  ].filter(Boolean).length;
  const isFiltered = activeCount > 0 || !!q;

  const listQuery = useQuery({
    queryKey: queryKeys.list(filters),
    queryFn: () => listQueries(filters),
    enabled: ready,
  });
  const { data } = listQuery;
  const failure = useLoadFailure(listQuery);
  const { data: datasources } = useQuery({
    queryKey: datasourceKeys.list(DATASOURCE_PAGE),
    queryFn: () => listDatasources(DATASOURCE_PAGE),
  });

  const setPage = useCallback((next: number) => set({ page: next }), [set]);
  const pastEnd = useLastPageFallback(page, data?.total_pages, setPage);

  const exportMutation = useMutation({
    mutationFn: () => exportQueriesCsv(filters),
    onSuccess: ({ blob, filename, truncated }) => {
      const url = URL.createObjectURL(blob);
      const a = document.createElement('a');
      a.href = url;
      a.download = filename;
      document.body.appendChild(a);
      a.click();
      document.body.removeChild(a);
      URL.revokeObjectURL(url);
      if (truncated) {
        message.warning(t('queries.list.export_truncated'));
      }
    },
    onError: (err) => {
      showApiError(message, err, (e) => apiErrorMessage(e, () => t('queries.list.export_failed')));
    },
  });

  const rows = useMemo(() => data?.content ?? [], [data]);

  // The rows add what the first page of datasources lacks. An id neither knows (a link to a
  // datasource this user cannot see) still needs an option, or the select would show nothing.
  const dsOpts = useMemo(() => {
    const m = new Map<string, string>();
    rows.forEach((qr) => m.set(qr.datasource.id, qr.datasource.name));
    datasources?.content.forEach((ds) => m.set(ds.id, ds.name));
    if (datasource && !m.has(datasource)) m.set(datasource, `${datasource.slice(0, 8)}…`);
    return [...m.entries()].sort((a, b) => a[1].localeCompare(b[1]));
  }, [rows, datasources, datasource]);

  // Free-text + risk filter happen client-side over the current page (the server's own `q` matches
  // the id prefix and the SQL, not the submitter or datasource; risk lives on the embedded
  // ai_analysis snapshot, which is not server-filterable yet). Both are in the URL like the other filters, but changing one keeps the page.
  const filtered = useMemo(
    () =>
      rows.filter((qr) => {
        if (risk && qr.risk_level !== risk) return false;
        if (q) {
          const n = q.toLowerCase();
          if (
            !qr.id.toLowerCase().includes(n) &&
            !qr.submitted_by.display_name.toLowerCase().includes(n) &&
            !qr.submitted_by.email.toLowerCase().includes(n) &&
            !qr.datasource.name.toLowerCase().includes(n)
          ) {
            return false;
          }
        }
        return true;
      }),
    [rows, q, risk],
  );

  const cols: TableColumnsType<QueryListItem> = useMemo(() => [
    {
      title: t('queries.list.col_id'),
      key: 'id',
      dataIndex: 'id',
      width: compact ? undefined : 130,
      render: (v: string, r) => (
        <span className="u-inline-flex u-items-center u-gap-2">
          <span className="mono muted u-text-xs">{v.slice(0, 8)}</span>
          {r.scheduled_for && (
            <Tooltip
              title={t('queries.list.scheduled_for_tooltip', { when: fmtDate(r.scheduled_for) })}
            >
              <ClockCircleOutlined
                aria-label={t('queries.list.scheduled_for_aria')}
                className="u-fg-accent u-text-xs"
              />
            </Tooltip>
          )}
          {r.recurring && (
            <Tooltip title={t('queries.list.recurring_tooltip')}>
              <SyncOutlined
                aria-label={t('queries.list.recurring_aria')}
                className="u-fg-accent u-text-xs"
              />
            </Tooltip>
          )}
        </span>
      ),
    },
    {
      title: t('queries.list.col_type'),
      key: 'query_type',
      dataIndex: 'query_type',
      responsive: ['md'],
      width: 80,
      render: (v: QueryType) => <QueryTypePill type={v} />,
    },
    {
      title: t('queries.list.col_status'),
      key: 'status',
      dataIndex: 'status',
      width: compact ? undefined : 130,
      render: (v: QueryStatus) => <StatusPill status={v} />,
    },
    {
      title: t('queries.list.col_risk'),
      key: 'risk',
      responsive: ['md'],
      width: 130,
      render: (_v, r) => {
        if (r.ai_failed) {
          return <RiskPill level="LOW" failed />;
        }
        if (r.risk_level != null && r.risk_score != null) {
          return <RiskPill level={r.risk_level} score={r.risk_score} />;
        }
        return <span className="muted u-text-2xs">—</span>;
      },
    },
    {
      title: t('queries.list.col_datasource'),
      key: 'datasource',
      width: compact ? undefined : 200,
      render: (_v, r) => {
        const name = <span className="mono u-text-xs">{r.datasource.name}</span>;
        if (!compact) return name;
        return (
          <div className="u-break-word">
            {name}
            <div className="muted u-text-2xs">{timeAgo(r.created_at)}</div>
          </div>
        );
      },
    },
    {
      title: t('queries.list.col_submitter'),
      key: 'submitter',
      responsive: ['md'],
      width: 180,
      render: (_v, r) => {
        const label = userDisplay(r.submitted_by.display_name, r.submitted_by.email);
        return (
          <div className="u-flex u-items-center u-gap-2">
            <Avatar name={label} size={20} />
            <span className="u-text-xs">{label}</span>
          </div>
        );
      },
    },
    {
      title: t('queries.list.col_created'),
      key: 'created_at',
      dataIndex: 'created_at',
      responsive: ['md'],
      width: 110,
      render: (v: string) => <span className="muted u-text-xs">{timeAgo(v)}</span>,
    },
  ], [t, compact]);
  const { visible, options: columnOptions } = useColumnVisibility('queries', cols, LOCKED_COLUMNS);

  return (
    <Page>
      <PageHeader
        title={t('queries.list.title')}
        subtitle={t('queries.list.subtitle')}
        actions={
          <Button
            icon={<DownloadOutlined />}
            loading={exportMutation.isPending}
            onClick={() => exportMutation.mutate()}
          >
            {t('common.export_csv')}
          </Button>
        }
      />
      <FilterBar activeCount={activeCount}>
        <SavedViewsPicker listKey="queries" listState={listState} columns={columnOptions} />
        <FilterInput
          search
          placeholder={t('queries.list.search_placeholder')}
          aria-label={t('queries.list.search_placeholder')}
          value={q}
          onCommit={(v) => set({ q: v })}
        />
        <Select<QueryStatus | 'all'>
          aria-label={t('queries.list.col_status')}
          value={status ?? 'all'}
          onChange={(v) => set({ status: v === 'all' ? null : v })}
          options={[
            { value: 'all', label: t('queries.list.filter_all_statuses') },
            ...enumOptions(STATUSES, queryStatusLabel, t),
          ]}
          className="u-w-sm"
        />
        <Select<QueryType | 'all'>
          aria-label={t('queries.list.col_type')}
          value={type ?? 'all'}
          onChange={(v) => set({ query_type: v === 'all' ? null : v })}
          options={[
            { value: 'all', label: t('queries.list.filter_all_types') },
            ...enumOptions(TYPES, queryTypeLabel, t),
          ]}
          className="u-w-xs"
        />
        <Select<RiskLevel | 'all'>
          aria-label={t('queries.list.col_risk')}
          value={risk ?? 'all'}
          onChange={(v) => set({ risk: v === 'all' ? null : v })}
          options={[
            { value: 'all', label: t('queries.list.filter_all_risk') },
            ...enumOptions(RISKS, riskLevelLabel, t),
          ]}
          className="u-w-xs"
        />
        <Select
          showSearch={{ optionFilterProp: 'label' }}
          aria-label={t('queries.list.col_datasource')}
          value={datasource ?? 'all'}
          onChange={(v) => set({ datasource_id: v === 'all' ? null : v })}
          options={[
            { value: 'all', label: t('queries.list.filter_all_datasources') },
            ...dsOpts.map(([id, name]) => ({ value: id, label: name })),
          ]}
          className="u-w-md"
        />
        <FilterInput
          placeholder={t('client_application.filter_placeholder')}
          aria-label={t('client_application.filter_aria')}
          value={values.application_name}
          onCommit={(v) => set({ application_name: v })}
          className="u-w-md"
        />
        <DatePicker.RangePicker
          value={[from ? dayjs(from) : null, to ? dayjs(to) : null]}
          onChange={(v) =>
            set({
              from: v?.[0]?.startOf('day').toISOString() ?? null,
              to: v?.[1]?.endOf('day').toISOString() ?? null,
            })
          }
        />
        <FilterBar.Count>
          {data &&
            t('queries.list.count_label', {
              filtered: filtered.length,
              total: data.total_elements,
            })}
        </FilterBar.Count>
        <ColumnChooser listKey="queries" columns={columnOptions} />
      </FilterBar>
      <PageBody flush>
        <DataTable
          rowKey="id"
          skeleton={listQuery.isPending || pastEnd}
          failure={failure}
          errorTitle={t('queries.list.load_error')}
          filtered={isFiltered}
          onClearFilters={reset}
          emptyTitle={t('queries.list.empty_title')}
          emptyDescription={t('queries.list.empty_description')}
          emptyAction={
            canSubmit && (
              <Button type="primary" onClick={() => navigate('/editor')}>
                {t('queries.list.empty_action')}
              </Button>
            )
          }
          scroll={{ x: compact || 'max-content' }}
          dataSource={filtered}
          columns={visible}
          page={page}
          pageSize={PAGE_SIZE}
          total={data?.total_elements ?? 0}
          onPageChange={setPage}
          onRowActivate={(record) => navigate(`/queries/${record.id}`)}
        />
      </PageBody>
    </Page>
  );
}
