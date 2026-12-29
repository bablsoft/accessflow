import { useCallback, useMemo, useRef, useState } from 'react';
import { Alert, Button, Space } from 'antd';
import type { TableColumnsType } from 'antd';
import { useQuery, type UseQueryResult } from '@tanstack/react-query';
import { useNavigate } from 'react-router-dom';
import { useTranslation } from 'react-i18next';
import { DataTable, FilterBar, Page, PageBody, StatusTag } from '@/components/layout';
import { PageHeader } from '@/components/common/PageHeader';
import { EmptyState } from '@/components/common/EmptyState';
import { MyAccessDetailDrawer } from '@/components/access/MyAccessDetailDrawer';
import { CapabilityTags, ExpiryTag } from '@/components/access/MyAccessTags';
import {
  accessRequestKeys,
  listMyAccessRequests,
  listRequestableDatasources,
} from '@/api/accessRequests';
import { getMyAccess, myAccessKeys } from '@/api/myAccess';
import type { MyDatasourceAccess, RequestableDatasource } from '@/types/api';
import { apiErrorMessage } from '@/utils/apiErrors';
import { dbTypeLabel, myAccessSourceLabel } from '@/utils/enumLabels';
import { someAccessEndsSooner } from '@/utils/myAccess';
import { buildRequestAccessUrl } from './accessRequestPrefill';

const PENDING_FILTERS = { status: 'PENDING', size: 50 } as const;
const PAGE_SIZE = 20;

function LoadError({
  title,
  query,
  testId,
}: {
  title: string;
  query: Pick<UseQueryResult, 'refetch' | 'error'>;
  testId: string;
}) {
  const { t } = useTranslation();
  return (
    <Alert
      type="error"
      showIcon
      data-testid={testId}
      title={title}
      description={apiErrorMessage(query.error, () => '')}
      action={
        <Button size="small" onClick={() => void query.refetch()}>
          {t('common.retry')}
        </Button>
      }
    />
  );
}

/** The caller's own access, and what else they can ask for (#1451). Reads nothing admin-scoped. */
export function MyAccessPage() {
  const { t } = useTranslation();
  const navigate = useNavigate();
  const [detailOf, setDetailOf] = useState<MyDatasourceAccess | null>(null);
  const [nameFilter, setNameFilter] = useState('');
  const closeDetail = useCallback(() => setDetailOf(null), []);
  const availableHeading = useRef<HTMLHeadingElement>(null);

  const overview = useQuery({ queryKey: myAccessKeys.overview(), queryFn: getMyAccess });
  const requestable = useQuery({
    queryKey: accessRequestKeys.datasources(),
    queryFn: listRequestableDatasources,
  });
  const pending = useQuery({
    queryKey: accessRequestKeys.mine(PENDING_FILTERS),
    queryFn: () => listMyAccessRequests(PENDING_FILTERS),
  });

  const held = overview.data?.datasources;
  const queryAdmin = overview.data?.query_admin ?? false;
  const available = useMemo(() => {
    const heldIds = new Set((held ?? []).map((d) => d.datasource_id));
    return (requestable.data ?? []).filter((d) => !heldIds.has(d.id));
  }, [held, requestable.data]);
  const pendingIds = useMemo(
    () => new Set((pending.data?.content ?? []).map((r) => r.datasource_id)),
    [pending.data],
  );
  const needle = nameFilter.trim().toLowerCase();
  const shown = needle
    ? available.filter((d) => d.name.toLowerCase().includes(needle))
    : available;

  const requestAccess = (datasourceId: string) =>
    navigate(buildRequestAccessUrl({ datasource_id: datasourceId, reason: 'browse' }));
  // Rows repeat the same buttons, so each one's accessible name also says which datasource.
  const named = (label: string, name: string) => t('myAccess.row_action', { label, name });

  const heldColumns: TableColumnsType<MyDatasourceAccess> = [
    {
      title: t('access.request.datasource'),
      dataIndex: 'name',
      render: (name: string) => <span className="u-fw-500">{name}</span>,
    },
    { title: t('myAccess.col_engine'), render: (_v, d) => dbTypeLabel(t, d.db_type) },
    { title: t('access.request.capabilities'), render: (_v, d) => <CapabilityTags access={d} /> },
    {
      title: t('myAccess.col_sources'),
      render: (_v, d) => d.sources.map((s) => myAccessSourceLabel(t, s)).join(', '),
    },
    {
      title: t('access.columns.expires'),
      render: (_v, d) => (
        <>
          <ExpiryTag expiresAt={d.expires_at} />
          {someAccessEndsSooner(d) && (
            <div className="muted u-text-xs">{t('myAccess.ends_sooner')}</div>
          )}
        </>
      ),
    },
    {
      title: '',
      key: 'actions',
      align: 'right',
      render: (_v, d) => (
        <Space size={8} wrap>
          <Button
            size="small"
            aria-label={named(t('myAccess.details'), d.name)}
            onClick={() => setDetailOf(d)}
          >
            {t('myAccess.details')}
          </Button>
          {d.jit_requestable && (
            <Button
              size="small"
              aria-label={named(t('myAccess.request_more'), d.name)}
              onClick={() => requestAccess(d.datasource_id)}
            >
              {t('myAccess.request_more')}
            </Button>
          )}
        </Space>
      ),
    },
  ];

  const availableColumns: TableColumnsType<RequestableDatasource> = [
    {
      title: t('access.request.datasource'),
      dataIndex: 'name',
      render: (name: string, d) => (
        <Space size={8} wrap>
          <span>{name}</span>
          {pendingIds.has(d.id) && (
            <StatusTag tone="info">{t('myAccess.request_pending')}</StatusTag>
          )}
        </Space>
      ),
    },
    {
      title: '',
      key: 'actions',
      align: 'right',
      render: (_v, d) => (
        <Button
          size="small"
          aria-label={named(t('access.request.title'), d.name)}
          onClick={() => requestAccess(d.id)}
        >
          {t('access.request.title')}
        </Button>
      ),
    },
  ];

  return (
    <Page>
      <PageHeader title={t('myAccess.title')} subtitle={t('myAccess.subtitle')} />
      <PageBody>
        <section aria-labelledby="my-access-held" className="u-mb-8">
          <h2 id="my-access-held" className="u-text-lg u-mt-0 u-mb-3">
            {t('myAccess.held_heading')}
          </h2>
          {queryAdmin && (
            <Alert
              type="info"
              showIcon
              role="status"
              className="u-mb-4"
              data-testid="my-access-query-admin"
              title={t('myAccess.query_admin')}
            />
          )}
          {overview.isLoadingError ? (
            <LoadError
              title={t('myAccess.load_failed')}
              query={overview}
              testId="my-access-error"
            />
          ) : held?.length === 0 ? (
            <EmptyState
              title={queryAdmin ? t('myAccess.empty_admin_title') : t('myAccess.empty_title')}
              description={
                queryAdmin
                  ? t('myAccess.empty_admin_description')
                  : t('myAccess.empty_description')
              }
              action={
                // Focusing the heading also scrolls it into view.
                <Button onClick={() => availableHeading.current?.focus()}>
                  {t('myAccess.see_available')}
                </Button>
              }
            />
          ) : (
            <DataTable
              rowKey="datasource_id"
              skeleton={overview.isPending}
              columns={heldColumns}
              dataSource={held}
              pagination={{ pageSize: PAGE_SIZE, hideOnSinglePage: true, showSizeChanger: false }}
            />
          )}
        </section>

        {/* Without the caller's own access there is no telling what to leave out of this list. */}
        {!overview.isLoadingError && (
          <section aria-labelledby="my-access-available">
            <h2
              id="my-access-available"
              ref={availableHeading}
              tabIndex={-1}
              className="u-text-lg u-mt-0 u-mb-1"
            >
              {t('myAccess.available_heading')}
            </h2>
            <p className="muted u-mt-0 u-mb-3">{t('myAccess.available_hint')}</p>
            {pending.isLoadingError && (
              <Alert
                type="warning"
                showIcon
                role="status"
                className="u-mb-4"
                data-testid="my-access-pending-unknown"
                title={t('myAccess.pending_unknown')}
              />
            )}
            {requestable.isLoadingError ? (
              <LoadError
                title={t('myAccess.available_load_failed')}
                query={requestable}
                testId="my-access-available-error"
              />
            ) : (
              <>
                <div className="u-mb-3">
                  <FilterBar.Search
                    aria-label={t('myAccess.filter_label')}
                    placeholder={t('myAccess.filter_label')}
                    value={nameFilter}
                    onChange={(e) => setNameFilter(e.target.value)}
                  />
                </div>
                <DataTable
                  rowKey="id"
                  skeleton={requestable.isPending || overview.isPending}
                  columns={availableColumns}
                  dataSource={shown}
                  emptyTitle={
                    needle ? t('myAccess.available_no_match') : t('myAccess.available_empty')
                  }
                  pagination={{
                    pageSize: PAGE_SIZE,
                    hideOnSinglePage: true,
                    showSizeChanger: false,
                  }}
                />
              </>
            )}
          </section>
        )}
      </PageBody>

      <MyAccessDetailDrawer access={detailOf} queryAdmin={queryAdmin} onClose={closeDetail} />
    </Page>
  );
}
