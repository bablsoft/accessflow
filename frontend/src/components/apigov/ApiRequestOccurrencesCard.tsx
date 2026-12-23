import { useState } from 'react';
import { Button, type TableColumnsType } from 'antd';
import { Link } from 'react-router-dom';
import { keepPreviousData, useQuery } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { apiRequestKeys, listApiRequestOccurrences } from '@/api/apiRequests';
import { DetailCard } from '@/components/common/DetailCard';
import { StatusPill } from '@/components/common/StatusPill';
import { DataTable } from '@/components/layout';
import { fmtDate } from '@/utils/dateFormat';
import type { ApiRequest, QueryStatus } from '@/types/api';

const PAGE_SIZE = 10;

/** How often a page showing a live series asks for news. */
export const SERIES_REFETCH_MS = 15_000;

interface ApiRequestOccurrencesCardProps {
  seriesId: string;
  /** The series' cursor: each run moves it, and the end of the series clears it. */
  nextRunAt: string | null;
}

/** The runs of a recurring API request series (#979), newest first. */
export function ApiRequestOccurrencesCard({ seriesId, nextRunAt }: ApiRequestOccurrencesCardProps) {
  const { t } = useTranslation();
  const [page, setPage] = useState(0);
  const occurrencesQuery = useQuery({
    // The cursor is part of the key, so the last run is fetched too when it goes away.
    queryKey: [...apiRequestKeys.occurrences(seriesId, page), nextRunAt],
    queryFn: () => listApiRequestOccurrences(seriesId, page, PAGE_SIZE),
    placeholderData: keepPreviousData,
    refetchInterval: (query) => {
      const running = query.state.data?.content.some((run) => run.status === 'APPROVED');
      return nextRunAt || running ? SERIES_REFETCH_MS : false;
    },
  });

  const columns: TableColumnsType<ApiRequest> = [
    {
      title: t('apiGov.recurrence.run'),
      dataIndex: 'id',
      width: 110,
      render: (id: string) => (
        <Link to={`/api-requests/${id}`} className="mono u-text-xs">
          {id.slice(0, 8)}
        </Link>
      ),
    },
    {
      title: t('apiGov.requests.status'),
      dataIndex: 'status',
      width: 140,
      render: (status: QueryStatus) => <StatusPill status={status} />,
    },
    {
      title: t('apiGov.recurrence.started'),
      dataIndex: 'created_at',
      width: 180,
      render: (at: string) => fmtDate(at),
    },
    {
      title: t('apiGov.requests.responseCode'),
      key: 'code',
      width: 130,
      render: (_v, run) => run.response_status_code ?? '—',
    },
    {
      title: t('apiGov.pagination.pagesFetched'),
      key: 'pages',
      width: 120,
      render: (_v, run) => run.pages_fetched ?? '—',
    },
    {
      title: t('apiGov.requests.error'),
      key: 'error',
      ellipsis: true,
      render: (_v, run) =>
        run.error_message ? <span className="u-fg-risk-high">{run.error_message}</span> : '—',
    },
  ];

  return (
    <DetailCard title={t('apiGov.recurrence.occurrences')}>
      <div className="u-p-4" data-testid="api-occurrences-card">
        <DataTable<ApiRequest>
          rowKey="id"
          size="small"
          loading={occurrencesQuery.isLoading}
          dataSource={occurrencesQuery.data?.content ?? []}
          columns={columns}
          emptyTitle={
            occurrencesQuery.isError
              ? t('apiGov.recurrence.occurrencesFailed')
              : t('apiGov.recurrence.noOccurrences')
          }
          emptyAction={
            occurrencesQuery.isError ? (
              <Button onClick={() => void occurrencesQuery.refetch()}>{t('common.retry')}</Button>
            ) : undefined
          }
          page={page}
          pageSize={PAGE_SIZE}
          total={occurrencesQuery.data?.total_elements ?? 0}
          onPageChange={setPage}
        />
      </div>
    </DetailCard>
  );
}
