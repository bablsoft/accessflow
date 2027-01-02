import { useCallback, useMemo, useState } from 'react';
import { Alert, App, Button, Dropdown, Segmented, Skeleton, Tooltip } from 'antd';
import { DownloadOutlined } from '@ant-design/icons';
import { useMutation, useQuery } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { getQueryResults, queryKeys } from '@/api/queries';
import {
  downloadResultExport,
  fetchExportDecision,
  resultExportKeys,
} from '@/api/resultExport';
import type { ResultExportFormat, TruncatedReason } from '@/types/api';
import { EMPTY_GRID_VIEW } from '@/utils/resultGrid';
import { documentsToJson } from '@/utils/resultDocuments';
import { downloadBlob } from '@/utils/downloadBlob';
import { apiErrorMessage } from '@/utils/apiErrors';
import { showApiError } from '@/utils/showApiError';
import { ResultGrid } from './ResultGrid';

type ResultView = 'table' | 'json';

interface Props {
  queryId: string;
  /** Default result view; MongoDB callers pass 'json'. */
  defaultView?: ResultView;
}

const DEFAULT_SIZE = 50;

/** Keyed by the query, so that paging, sorting and filters never carry over to another result. */
export function QueryResultsTable(props: Props) {
  return <QueryResults key={props.queryId} {...props} />;
}

function QueryResults({ queryId, defaultView = 'table' }: Props) {
  const { t } = useTranslation();
  const { message } = App.useApp();
  const [page, setPage] = useState(0);
  const [size, setSize] = useState(DEFAULT_SIZE);
  const [view, setView] = useState<ResultView>(defaultView);
  // Kept here: the grid unmounts while a page loads and in the JSON view.
  const [gridView, setGridView] = useState(EMPTY_GRID_VIEW);
  const { data, isLoading, isError, error } = useQuery({
    queryKey: queryKeys.results(queryId, page, size),
    queryFn: () => getQueryResults(queryId, page, size),
  });
  // Server-computed export decision (AF-626): drives the export button state. Not fatal when it
  // fails — the button simply hides, and the backend enforces the policy regardless. It also decides
  // whether rows and columns may be copied, which only the browser can enforce.
  const decisionQuery = useQuery({
    queryKey: resultExportKeys.decision(queryId),
    queryFn: () => fetchExportDecision(queryId),
    retry: false,
  });
  const exportMutation = useMutation({
    mutationFn: (format: ResultExportFormat) => downloadResultExport(queryId, format),
    onSuccess: (result) => {
      downloadBlob({ blob: result.blob, filename: result.filename });
      if (result.truncated) {
        message.warning(t('queries.detail.export_truncated'));
      }
    },
    onError: (err) => {
      showApiError(message, err, (e) =>
        apiErrorMessage(e, () => t('queries.detail.export_failed')),
      );
    },
  });
  // Stable, because the grid renders its table again whenever one of these changes.
  const rowCount = data?.row_count;
  const truncated = data?.truncated;
  const truncatedReason = data?.truncated_reason;
  const pagination = useMemo(
    () => ({
      current: page + 1,
      pageSize: size,
      total: rowCount,
      showSizeChanger: true,
      pageSizeOptions: [25, 50, 100, 250],
      onChange: (nextPage: number, nextSize: number) => {
        setPage(nextPage - 1);
        setSize(nextSize);
      },
    }),
    [page, size, rowCount],
  );
  const footer = useCallback(
    () =>
      truncated ? (
        <span className="muted u-text-2xs">
          {t(truncatedMessageKey(truncatedReason), { count: rowCount })}
        </span>
      ) : null,
    [truncated, truncatedReason, rowCount, t],
  );

  if (isLoading) {
    return <Skeleton active paragraph={{ rows: 6 }} />;
  }
  if (isError) {
    return (
      <Alert
        type="info"
        showIcon
        title={t('queries.detail.results_unavailable')}
        description={apiErrorMessage(error, () => '')}
      />
    );
  }
  if (!data) return null;

  const decision = decisionQuery.data;
  // An unstamped copy of a whole row or column must not sidestep a denied, stamped or capped export.
  // A decision that is being fetched again may be out of date.
  const canBulkCopy =
    decisionQuery.isSuccess &&
    !decisionQuery.isFetching &&
    decisionQuery.data.allowed === true &&
    decisionQuery.data.watermark === false &&
    decisionQuery.data.effective_mode === 'ALLOW';
  const exportDenied = decision != null && !decision.allowed;
  const deniedTooltip = exportDenied
    ? decision.classifications_present.length > 0
      ? t('queries.detail.export_denied_classified_tooltip', {
          classifications: decision.classifications_present.join(', '),
        })
      : t('queries.detail.export_denied_tooltip')
    : '';
  // AntD requires the Tooltip to wrap the disabled Button directly for the tooltip to fire,
  // so the denied state drops the Dropdown entirely (QueryEditorPage break-glass idiom).
  const exportButton = decision ? (
    exportDenied ? (
      <Tooltip title={deniedTooltip}>
        <Button size="small" icon={<DownloadOutlined />} disabled aria-label={deniedTooltip}>
          {t('queries.detail.export')}
        </Button>
      </Tooltip>
    ) : (
      <Dropdown
        trigger={['click']}
        menu={{
          items: [
            {
              key: 'csv',
              label: t('queries.detail.export_csv'),
              onClick: () => exportMutation.mutate('CSV'),
            },
            {
              key: 'pdf',
              label: t('queries.detail.export_pdf'),
              onClick: () => exportMutation.mutate('PDF'),
            },
          ],
        }}
      >
        <Button size="small" icon={<DownloadOutlined />} loading={exportMutation.isPending}>
          {t('queries.detail.export')}
        </Button>
      </Dropdown>
    )
  ) : null;

  const toggle = (
    <div
      className="u-mb-2 u-flex u-justify-between u-items-center u-gap-2"
    >
      <Segmented<ResultView>
        size="small"
        value={view}
        onChange={setView}
        aria-label={t('queries.detail.view_label')}
        options={[
          { label: t('queries.detail.view_table'), value: 'table' },
          { label: t('queries.detail.view_json'), value: 'json' },
        ]}
      />
      {exportButton}
    </div>
  );

  if (view === 'json') {
    return (
      <div>
        {toggle}
        <pre
          className="mono u-m-0 u-p-3 u-text-xs u-overflow-auto u-bg-code u-border u-rounded"
          style={{ maxHeight: 480 }}
        >
          {documentsToJson(data.columns, data.rows)}
        </pre>
        {data.truncated ? (
          <div className="muted u-text-2xs u-mt-2">
            {t(truncatedMessageKey(data.truncated_reason), { count: data.row_count })}
          </div>
        ) : null}
      </div>
    );
  }

  return (
    <div>
      {toggle}
      <ResultGrid
        columns={data.columns}
        rows={data.rows}
        canBulkCopy={canBulkCopy}
        view={gridView}
        onViewChange={setGridView}
        pagination={pagination}
        footer={footer}
      />
    </div>
  );
}

function truncatedMessageKey(reason: TruncatedReason | null | undefined) {
  if (reason === 'BYTE_LIMIT') return 'queries.detail.results_truncated_bytes' as const;
  if (reason === 'DATA_BUDGET') return 'queries.detail.results_truncated_budget' as const;
  return 'queries.detail.results_truncated' as const;
}
