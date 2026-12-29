import { useState, type ReactNode } from 'react';
import { Button, Select, Skeleton } from 'antd';
import type { TableColumnsType } from 'antd';
import {
  ApiOutlined,
  BlockOutlined,
  ConsoleSqlOutlined,
  EditOutlined,
  KeyOutlined,
  ReloadOutlined,
  RocketOutlined,
} from '@ant-design/icons';
import { Link, useNavigate, useSearchParams } from 'react-router-dom';
import { useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { accessRequestKeys } from '@/api/accessRequests';
import { apiRequestKeys } from '@/api/apiRequests';
import { deploymentKeys } from '@/api/deploymentRequests';
import { queryKeys } from '@/api/queries';
import { requestGroupKeys } from '@/api/requestGroups';
import { AccessStatusPill } from '@/components/common/AccessStatusPill';
import { LoadError } from '@/components/common/LoadError';
import { PageHeader } from '@/components/common/PageHeader';
import { RequestGroupStatusPill } from '@/components/common/RequestGroupStatusPill';
import { StatusPill } from '@/components/common/StatusPill';
import { NudgeReviewersButton } from '@/components/review/NudgeReviewersButton';
import { DataTable, FilterBar, Page, PageBody, StatusTag } from '@/components/layout';
import { useMyRequestReviews, type MyRequestReview } from '@/hooks/useMyRequestReviews';
import { useMyRequests } from '@/hooks/useMyRequests';
import { useAuthStore } from '@/store/authStore';
import { fmtDate, timeAgo } from '@/utils/dateFormat';
import {
  filterMyRequests,
  MY_REQUEST_STATUS_GROUPS,
  myRequestRowKey,
  parseMyRequestFilters,
  withMyRequestFilters,
  type MyRequestFilters,
  type MyRequestKind,
  type MyRequestRow,
  type MyRequestStatusGroup,
} from '@/utils/myRequests';
import { hasPermission } from '@/utils/permissions';
import { currentApproverNames, pendingWho } from '@/utils/reviewApprovers';

const PAGE_SIZE = 20;

const KIND_ICONS: Record<MyRequestKind, ReactNode> = {
  query: <ConsoleSqlOutlined aria-hidden />,
  api: <ApiOutlined aria-hidden />,
  deployment: <RocketOutlined aria-hidden />,
  group: <BlockOutlined aria-hidden />,
  access: <KeyOutlined aria-hidden />,
};

/** The page that lists one kind in full, with that kind's own filters. */
const KIND_LIST_PATHS: Record<MyRequestKind, string> = {
  query: '/queries',
  api: '/api-requests',
  deployment: '/deployments',
  group: '/request-groups',
  access: '/access-requests',
};

function RowStatus({ row }: { row: MyRequestRow }) {
  switch (row.kind) {
    case 'group':
      return <RequestGroupStatusPill status={row.status} size="sm" />;
    case 'access':
      return <AccessStatusPill status={row.status} size="sm" />;
    default:
      return <StatusPill status={row.status} size="sm" />;
  }
}

/** The approval progress and who can still approve; a dash for a row that waits on nobody. */
function WaitingOn({ review }: { review: MyRequestReview | undefined }) {
  const { t, i18n } = useTranslation();
  if (review === undefined) return <span className="muted">—</span>;
  if (review.state === 'loading') {
    return <Skeleton active title={false} paragraph={{ rows: 1, width: '60%' }} />;
  }
  if (review.state === 'error') {
    return <span className="muted">{t('myRequests.waiting_on_failed')}</span>;
  }
  if (review.changesRequested) {
    return <StatusTag tone="warning">{t('myRequests.changes_requested')}</StatusTag>;
  }
  const names = currentApproverNames(review.progress, t);
  return (
    <>
      <div className="u-text-xs">{pendingWho(review.progress, t)}</div>
      {names.length > 0 && (
        <div className="muted u-text-xs">
          {new Intl.ListFormat(i18n.language, { style: 'short', type: 'unit' }).format(names)}
        </div>
      )}
    </>
  );
}

/** The one thing the submitter can do about this row from here, if anything. */
function RowAction({ row, review }: { row: MyRequestRow; review: MyRequestReview | undefined }) {
  const { t } = useTranslation();
  const navigate = useNavigate();
  if (row.canResubmit) {
    const editor = row.kind === 'api' ? '/api-editor' : '/editor';
    return (
      <Button
        size="small"
        icon={<EditOutlined />}
        aria-label={t('resubmission.edit_and_resubmit_aria', { name: row.title })}
        onClick={() => navigate(`${editor}?resubmit=${row.id}`)}
      >
        {t('resubmission.edit_and_resubmit')}
      </Button>
    );
  }
  if (review?.state !== 'ready' || row.kind === 'group' || row.kind === 'access') return null;
  return (
    <NudgeReviewersButton
      kind={row.kind}
      id={row.id}
      availableAt={review.nudgeAvailableAt}
      size="small"
      requestName={row.title}
    />
  );
}

/** Everything the signed-in user submitted, across the five request kinds (#1457). */
export function MyRequestsPage() {
  const { t } = useTranslation();
  const navigate = useNavigate();
  const queryClient = useQueryClient();
  const canSubmitQuery = useAuthStore((s) => hasPermission(s.user, 'QUERY_SUBMIT_DML'));
  const [searchParams, setSearchParams] = useSearchParams();
  const [page, setPage] = useState(0);

  const requests = useMyRequests();
  const filters = parseMyRequestFilters(searchParams, requests.kinds);
  const rows = filterMyRequests(requests.rows, filters);
  // A refresh or a filter can leave fewer pages than the one selected.
  const currentPage = Math.min(page, Math.max(0, Math.ceil(rows.length / PAGE_SIZE) - 1));
  const visibleRows = rows.slice(currentPage * PAGE_SIZE, (currentPage + 1) * PAGE_SIZE);
  const reviews = useMyRequestReviews(visibleRows);
  // From every loaded row: the filters may hide the newer request that replaced this one.
  const replacedIds = new Set(requests.rows.map((row) => row.resubmissionOfId));

  const isFiltered = filters.kinds.length > 0 || filters.statusGroup !== null;
  const setFilters = (next: MyRequestFilters) => {
    setPage(0);
    setSearchParams((params) => withMyRequestFilters(params, next), { replace: true });
  };

  // The server pushes no event for API requests, so their rows need a way to be read again.
  const refresh = () => {
    for (const queryKey of [
      queryKeys.all,
      apiRequestKeys.all,
      deploymentKeys.all,
      requestGroupKeys.all,
      accessRequestKeys.all,
    ]) {
      void queryClient.invalidateQueries({ queryKey });
    }
  };

  const columns: TableColumnsType<MyRequestRow> = [
    {
      title: t('myRequests.col_kind'),
      dataIndex: 'kind',
      width: 170,
      render: (kind: MyRequestKind) => (
        <span className="u-inline-flex u-items-center u-gap-2 u-nowrap">
          {KIND_ICONS[kind]}
          {t(`myRequests.kind.${kind}`)}
        </span>
      ),
    },
    {
      title: t('myRequests.col_request'),
      key: 'request',
      render: (_v, row) => (
        <>
          <div className="u-fw-500">{row.title}</div>
          {row.subtitle && <div className="muted u-text-xs">{row.subtitle}</div>}
        </>
      ),
    },
    {
      title: t('myRequests.col_status'),
      key: 'status',
      width: 170,
      render: (_v, row) => (
        <span className="u-inline-flex u-items-center u-gap-2 u-wrap">
          <RowStatus row={row} />
          {replacedIds.has(row.id) && (
            <StatusTag size="sm">{t('myRequests.resubmitted')}</StatusTag>
          )}
        </span>
      ),
    },
    {
      title: t('myRequests.col_waiting_on'),
      key: 'waiting_on',
      render: (_v, row) => <WaitingOn review={reviews.get(myRequestRowKey(row))} />,
    },
    {
      title: t('myRequests.col_created'),
      dataIndex: 'createdAt',
      width: 120,
      render: (createdAt: string) => (
        <span className="muted u-nowrap" title={fmtDate(createdAt)}>
          {timeAgo(createdAt)}
        </span>
      ),
    },
    {
      title: t('myRequests.col_actions'),
      key: 'actions',
      render: (_v, row) => (
        // The row itself opens the request, and a disabled button lets the click through to it.
        <div onClick={(e) => e.stopPropagation()}>
          <RowAction row={row} review={reviews.get(myRequestRowKey(row))} />
        </div>
      ),
    },
  ];

  const loadOlder = requests.hasMore && (
    <Button onClick={requests.loadOlder} loading={requests.loadingOlder}>
      {t('myRequests.load_older')}
    </Button>
  );

  const emptyState = () => {
    if (requests.hasMore) {
      return {
        emptyTitle: t('myRequests.empty_loaded_title'),
        emptyDescription: t('myRequests.empty_loaded_description'),
      };
    }
    // "No matches" or "nothing submitted yet" would be a guess while a listed kind is unread.
    if (requests.errors.some(({ kind }) => !filters.kinds.length || filters.kinds.includes(kind))) {
      return { emptyTitle: t('myRequests.empty_partial_title') };
    }
    if (isFiltered) return { emptyTitle: t('myRequests.empty_filtered_title') };
    return {
      emptyTitle: t('myRequests.empty_title'),
      emptyDescription: t('myRequests.empty_description'),
      emptyAction: canSubmitQuery ? (
        <Button type="primary" onClick={() => navigate('/editor')}>
          {t('myRequests.empty_action')}
        </Button>
      ) : undefined,
    };
  };

  return (
    <Page>
      <PageHeader
        title={t('myRequests.title')}
        subtitle={t('myRequests.subtitle')}
        actions={
          <Button icon={<ReloadOutlined />} onClick={refresh}>
            {t('common.refresh')}
          </Button>
        }
      />
      <FilterBar>
        <Select<MyRequestKind[]>
          mode="multiple"
          className="u-w-xl"
          aria-label={t('myRequests.filter_kind')}
          placeholder={t('myRequests.filter_kind_all')}
          allowClear
          showSearch={false}
          value={filters.kinds}
          onChange={(kinds) => setFilters({ ...filters, kinds })}
          options={requests.kinds.map((kind) => ({
            value: kind,
            label: t(`myRequests.kind.${kind}`),
          }))}
        />
        <Select<MyRequestStatusGroup | 'all'>
          className="u-w-lg"
          aria-label={t('myRequests.filter_status')}
          value={filters.statusGroup ?? 'all'}
          onChange={(value) =>
            setFilters({ ...filters, statusGroup: value === 'all' ? null : value })
          }
          options={[
            { value: 'all', label: t('myRequests.filter_status_all') },
            ...MY_REQUEST_STATUS_GROUPS.map((group) => ({
              value: group,
              label: t(`myRequests.status_group.${group}`),
            })),
          ]}
        />
        {!requests.loading && (
          <FilterBar.Count>
            {t(requests.hasMore ? 'myRequests.count_so_far' : 'myRequests.count', {
              count: rows.length,
            })}
          </FilterBar.Count>
        )}
      </FilterBar>
      <PageBody flush>
        {requests.errors.length > 0 && (
          <div className="u-flex u-col u-gap-2 u-py-3">
            {requests.errors.map(({ kind, error, retrying, retry }) => (
              <LoadError
                key={kind}
                testId={`my-requests-error-${kind}`}
                title={t(`myRequests.load_failed.${kind}`)}
                error={error}
                onRetry={retry}
                retrying={retrying}
              />
            ))}
          </div>
        )}
        <DataTable<MyRequestRow>
          skeleton={requests.loading}
          rowKey={myRequestRowKey}
          columns={columns}
          dataSource={visibleRows}
          scroll={{ x: 'max-content' }}
          onRowActivate={(row) => navigate(row.detailPath)}
          page={currentPage}
          pageSize={PAGE_SIZE}
          total={rows.length}
          onPageChange={setPage}
          {...emptyState()}
        />
        {!requests.loading && loadOlder && (
          <div className="u-flex u-justify-center u-py-4">{loadOlder}</div>
        )}
        <nav
          aria-label={t('myRequests.full_lists')}
          className="u-flex u-wrap u-gap-4 u-px-2 u-py-4 u-text-sm"
        >
          <span className="muted">{t('myRequests.full_lists')}</span>
          {requests.kinds.map((kind) => (
            <Link key={kind} to={KIND_LIST_PATHS[kind]}>
              {t(`myRequests.all_of.${kind}`)}
            </Link>
          ))}
        </nav>
      </PageBody>
    </Page>
  );
}
