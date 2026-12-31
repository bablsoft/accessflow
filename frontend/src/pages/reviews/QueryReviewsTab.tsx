import { App, Button, Skeleton, Space, Tooltip } from 'antd';
import type { TableColumnsType } from 'antd';
import { CheckOutlined, CloseOutlined, EditOutlined } from '@ant-design/icons';
import { useNavigate } from 'react-router-dom';
import { useCallback, useMemo, useState } from 'react';
import { keepPreviousData, useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { ColumnChooser, DataTable, SavedViewsPicker, StatusTag } from '@/components/layout';
import { EmptyState } from '@/components/common/EmptyState';
import { LoadError } from '@/components/common/LoadError';
import { QueryTypePill } from '@/components/common/QueryTypePill';
import { RiskPill } from '@/components/common/RiskPill';
import { Pill } from '@/components/common/Pill';
import { Avatar } from '@/components/common/Avatar';
import { ApprovalPredictionBadge } from '@/components/review/ApprovalPredictionBadge';
import { RejectModal } from '@/components/review/RejectModal';
import { ReviewProgressCell } from '@/components/review/ReviewProgressCell';
import { BulkDecisionModal } from '@/components/review/BulkDecisionModal';
import {
  QueryReviewPreview,
  TriageShortcuts,
  nextActiveId,
  useTriageKeys,
} from '@/components/review/triage';
import '@/components/review/triage/triage.css';
import { tourAnchor } from '@/components/tour/tourAnchor';
import { useTourOpen } from '@/components/tour/useTour';
import { useColumnVisibility } from '@/hooks/useColumnVisibility';
import { useLastPageFallback } from '@/hooks/useLastPageFallback';
import { useListUrlState } from '@/hooks/useListUrlState';
import { useLoadFailure } from '@/hooks/useLoadFailure';
import { useMediaQuery } from '@/hooks/useMediaQuery';
import { useDefaultView } from '@/hooks/useSavedViews';
import { useAuthStore } from '@/store/authStore';
import { createdSortColumn, onCreatedSort } from '@/utils/createdSort';
import { timeAgo } from '@/utils/dateFormat';
import { createdSortParam, pageParam, type CreatedSort } from '@/utils/listUrlParams';
import { queryKeys } from '@/api/queries';
import {
  approveQuery,
  bulkDecideReviews,
  listPendingReviews,
  rejectQuery,
  reviewKeys,
  type PendingReviewsFilters,
} from '@/api/reviews';
import { reviewErrorMessage } from '@/utils/apiErrors';
import { sqlReviewSeverityColor } from '@/utils/riskColors';
import { showApiError } from '@/utils/showApiError';
import type {
  BulkReviewRowStatus,
  PendingReviewItem,
  PendingReviewsPage,
  ReviewDecisionType,
} from '@/types/api';

type BulkAction = ReviewDecisionType | null;

const PAGE_SIZE = 20;

const URL_PARAMS = { sort: createdSortParam(), page: pageParam() };

/**
 * What the server is asked for. Its own order is newest first with the id as tie-breaker, and a sort
 * in the request replaces all of it, so newest sends none and oldest names the id as well: paging
 * rows with equal timestamps would otherwise repeat or skip some.
 */
const SERVER_SORT: Record<CreatedSort, string | undefined> = {
  'createdAt,desc': undefined,
  'createdAt,asc': 'createdAt,id,asc',
};

const LOCKED_COLUMNS = ['id', 'status', 'actions'];

/**
 * The Queries tab of the unified review hub (#772) — formerly the whole `/reviews` page. The
 * header (title, push-approvals toggle, refresh) now lives in `ReviewHubPage`.
 */
export function QueryReviewsTab() {
  const { t } = useTranslation();
  const user = useAuthStore((s) => s.user);
  const listState = useListUrlState(URL_PARAMS);
  const ready = useDefaultView('reviews_queries', listState);
  const { values, set } = listState;
  const { page, sort } = values;
  const [rejectTargetId, setRejectTargetId] = useState<string | null>(null);
  const [selectedRowKeys, setSelectedRowKeys] = useState<string[]>([]);
  const [bulkAction, setBulkAction] = useState<BulkAction>(null);
  const [rowStatuses, setRowStatuses] = useState<Record<string, BulkReviewRowStatus>>({});
  const [activeId, setActiveId] = useState<string | null>(null);
  // Wide enough for the list and a preview side by side; below it a row click opens the detail page.
  const split = useMediaQuery('(min-width: 1440px)');
  const { message } = App.useApp();
  const navigate = useNavigate();
  const queryClient = useQueryClient();

  const filters: PendingReviewsFilters = {
    page,
    size: PAGE_SIZE,
    ...(SERVER_SORT[sort] && { sort: SERVER_SORT[sort] }),
  };
  const queueQuery = useQuery({
    queryKey: reviewKeys.pendingFor(filters),
    queryFn: () => listPendingReviews(filters),
    enabled: ready,
    placeholderData: keepPreviousData,
  });
  const { data, isPending, isPlaceholderData } = queueQuery;
  const failure = useLoadFailure(queueQuery);

  // Deciding the last row of the last page leaves this page past the end: fall back to the new
  // last page rather than report an empty queue.
  const setPage = useCallback((next: number) => set({ page: next }), [set]);
  const pastEnd = useLastPageFallback(
    page,
    isPlaceholderData ? undefined : data?.total_pages,
    setPage,
  );

  // While the next page loads `data` is still the previous page (kept so the pager keeps its
  // total); those rows belong to another page, so they are not shown or acted on.
  const all = isPlaceholderData ? [] : (data?.content ?? []);
  // Defense-in-depth: backend already excludes the caller's own queries (self-approval is 403),
  // but we filter client-side too so a stale cache never offers an action that will fail.
  const list = all.filter((q) => q.submitted_by.id !== user?.id);
  // The server filters each page after loading it, so a page can come back empty while others
  // still hold rows. Only a queue with no further page is "all caught up"; otherwise the table
  // stays, pager included, so the reviewer can move on.
  const queueEmpty = list.length === 0 && !isPlaceholderData && (data?.total_pages ?? 0) <= 1;
  // A bulk decision only ever acts on rows in view: a refetch or a page change can move a ticked
  // row off this page, and it must not ride along unseen.
  const selected = selectedRowKeys.filter((id) => list.some((q) => q.id === id));

  const clearRowState = () => {
    setSelectedRowKeys([]);
    setRowStatuses({});
  };
  const changePage = (next: number) => {
    setPage(next - 1);
    clearRowState();
  };
  const changeSort = (next: CreatedSort) => {
    set({ sort: next });
    clearRowState();
  };

  const invalidateAfterDecision = (queryId: string) => {
    void queryClient.invalidateQueries({ queryKey: reviewKeys.all });
    void queryClient.invalidateQueries({ queryKey: queryKeys.detail(queryId) });
    void queryClient.invalidateQueries({ queryKey: queryKeys.lists() });
  };

  const queueKey = reviewKeys.pendingFor(filters);
  // The row a keyboard or preview action applies to: the stored one while it is still listed,
  // else the first — so the queue always has a selection without syncing state in an effect.
  const active = list.find((q) => q.id === activeId) ?? list[0] ?? null;

  // A decided row leaves the queue at once and the selection moves to its neighbour; if the
  // server refuses, the snapshot is restored and the error explains why.
  const removeOptimistically = async (id: string) => {
    await queryClient.cancelQueries({ queryKey: queueKey });
    const previous = queryClient.getQueryData<PendingReviewsPage>(queueKey);
    setActiveId(nextActiveId(list.map((q) => q.id), id));
    if (previous) {
      queryClient.setQueryData<PendingReviewsPage>(queueKey, {
        ...previous,
        content: previous.content.filter((q) => q.id !== id),
      });
    }
    // The key travels with the snapshot: by the time a refusal arrives the reviewer may be on
    // another page, and the snapshot belongs to this one.
    return { previous, id, key: queueKey };
  };
  const rollback = (
    err: unknown,
    context: { previous?: PendingReviewsPage; id: string; key: typeof queueKey } | undefined,
  ) => {
    if (context?.previous) queryClient.setQueryData(context.key, context.previous);
    if (context) setActiveId(context.id);
    showApiError(message, err, reviewErrorMessage);
  };

  const approve = useMutation({
    mutationFn: (id: string) => approveQuery(id),
    onMutate: (id) => removeOptimistically(id),
    onSuccess: () => message.success(t('reviews.on_approve')),
    onError: (err, _id, context) => rollback(err, context),
    onSettled: (_data, _err, id) => invalidateAfterDecision(id),
  });
  const reject = useMutation({
    mutationFn: ({ id, comment }: { id: string; comment: string }) =>
      rejectQuery(id, comment),
    onMutate: ({ id }) => {
      setRejectTargetId(null);
      return removeOptimistically(id);
    },
    // A completed rejection is a successful action, not an error.
    onSuccess: () => message.success(t('reviews.on_reject')),
    onError: (err, _vars, context) => rollback(err, context),
    onSettled: (_data, _err, vars) => invalidateAfterDecision(vars.id),
  });

  const tourOpen = useTourOpen();
  useTriageKeys({
    ids: list.map((q) => q.id),
    activeId: active?.id ?? null,
    onActiveChange: setActiveId,
    onOpen: (id) => navigate(`/queries/${id}`),
    onApprove: (id) => approve.mutate(id),
    onReject: setRejectTargetId,
    enabled: !tourOpen,
  });

  const bulk = useMutation({
    mutationFn: ({ decision, comment }: { decision: ReviewDecisionType; comment: string }) =>
      bulkDecideReviews({ queryIds: selected, decision, comment: comment || undefined }),
    onSuccess: (response) => {
      const failures: Record<string, BulkReviewRowStatus> = {};
      let success = 0;
      for (const row of response.results) {
        if (row.status === 'SUCCESS') {
          success += 1;
        } else {
          failures[row.query_request_id] = row.status;
        }
      }
      const failure = Object.keys(failures).length;
      // Keep failed rows selected so the user can retry; drop the successes.
      setSelectedRowKeys((prev) => prev.filter((id) => failures[id] !== undefined));
      setRowStatuses((prev) => ({ ...prev, ...failures }));
      void queryClient.invalidateQueries({ queryKey: reviewKeys.all });
      void queryClient.invalidateQueries({ queryKey: queryKeys.lists() });
      if (failure === 0) {
        message.success(
          t('reviews.bulk.toast_summary', { count: success, success, failure }),
        );
      } else {
        message.warning(t('reviews.bulk.toast_partial', { success, failure }));
      }
      setBulkAction(null);
    },
    onError: (err) => showApiError(message, err, reviewErrorMessage),
  });

  const rowStatusTag = (status: BulkReviewRowStatus) => {
    const labelKey =
      status === 'FORBIDDEN'
        ? 'reviews.bulk.row_status_forbidden'
        : status === 'INVALID_STATE'
          ? 'reviews.bulk.row_status_invalid_state'
          : 'reviews.bulk.row_status_not_found';
    const color = status === 'INVALID_STATE' ? 'warning' : 'danger';
    return <StatusTag tone={color}>{t(labelKey)}</StatusTag>;
  };

  const columns: TableColumnsType<PendingReviewItem> = useMemo(
    () => [
      {
        title: t('reviews.col_id'),
        dataIndex: 'id',
        key: 'id',
        width: 220,
        render: (id: string) => (
          <Tooltip title={id} placement="topLeft">
            <div className="mono u-text-2xs u-leading-normal">
              <div className="u-fw-500">{id.slice(0, 8)}</div>
              <div className="muted u-text-2xs">{id}</div>
            </div>
          </Tooltip>
        ),
      },
      {
        title: t('reviews.col_type'),
        dataIndex: 'query_type',
        key: 'query_type',
        width: 110,
        render: (_: unknown, item: PendingReviewItem) => (
          <QueryTypePill type={item.query_type} size="sm" />
        ),
      },
      {
        title: t('reviews.col_risk'),
        key: 'risk',
        width: 120,
        render: (_: unknown, item: PendingReviewItem) => {
          const ai = item.ai_analysis;
          const blocking = item.sql_review_blocking_count ?? 0;
          return (
            <div className="u-flex u-items-center u-gap-2">
              {ai ? <RiskPill level={ai.risk_level} score={ai.risk_score} size="sm" /> : '—'}
              {/* #865: a BLOCK rule fired — the reason this row could not auto-approve. */}
              {blocking > 0 && (
                <Tooltip title={t('reviews.sql_review_blocking_tooltip', { count: blocking })}>
                  <span>
                    <Pill
                      fg={sqlReviewSeverityColor('BLOCK').fg}
                      bg={sqlReviewSeverityColor('BLOCK').bg}
                      border={sqlReviewSeverityColor('BLOCK').border}
                      size="sm"
                      style={{ cursor: 'default' }}
                    >
                      <span data-testid="sql-review-blocking">
                        {t('reviews.sql_review_blocking_tag', { count: blocking })}
                      </span>
                    </Pill>
                  </span>
                </Tooltip>
              )}
            </div>
          );
        },
      },
      {
        title: t('reviews.col_approval_likelihood'),
        key: 'approval_likelihood',
        width: 150,
        render: (_: unknown, item: PendingReviewItem) =>
          item.approval_probability === null || item.approval_probability === undefined ? (
            // The queue payload carries no skip reason — only the detail page has it — so the
            // tooltip points there rather than guessing why the row is unscored.
            <Tooltip title={t('approval_prediction.queue_unscored_tooltip')}>
              <span className="muted" data-testid="approval-likelihood-empty">
                —
              </span>
            </Tooltip>
          ) : (
            <ApprovalPredictionBadge probability={item.approval_probability} size="sm" />
          ),
      },
      {
        title: t('reviews.col_progress'),
        key: 'progress',
        render: (_: unknown, item: PendingReviewItem) => (
          <ReviewProgressCell progress={item.review_progress} />
        ),
      },
      {
        title: t('reviews.col_datasource'),
        key: 'datasource',
        render: (_: unknown, item: PendingReviewItem) => (
          <span className="mono u-text-xs">{item.datasource.name}</span>
        ),
      },
      {
        title: t('reviews.col_submitter'),
        key: 'submitter',
        render: (_: unknown, item: PendingReviewItem) => (
          <div className="u-flex u-items-center u-gap-2">
            <Avatar name={item.submitted_by.email} size={22} />
            <span className="u-text-xs">{item.submitted_by.email}</span>
          </div>
        ),
      },
      {
        title: t('reviews.col_delegated'),
        key: 'delegated',
        render: (_: unknown, item: PendingReviewItem) =>
          item.delegated_for ? (
            <Tooltip title={t('reviews.delegated_tooltip')}>
              <StatusTag tone="info" data-testid="delegated-tag">
                {t('reviews.delegated')}
              </StatusTag>
            </Tooltip>
          ) : null,
      },
      {
        title: t('reviews.col_created'),
        dataIndex: 'created_at',
        key: 'created_at',
        ...createdSortColumn(sort, t),
        width: 140,
        render: (value: string) => (
          <span className="muted u-text-xs">{timeAgo(value)}</span>
        ),
      },
      {
        title: t('reviews.col_status'),
        key: 'status',
        width: 160,
        render: (_: unknown, item: PendingReviewItem) => {
          const s = rowStatuses[item.id];
          return s ? rowStatusTag(s) : null;
        },
      },
      {
        title: t('reviews.col_actions'),
        key: 'actions',
        width: 200,
        align: 'right' as const,
        render: (_: unknown, item: PendingReviewItem) => (
          <Space size="small">
            <Button
              size="small"
              danger
              icon={<CloseOutlined />}
              onClick={(e) => {
                e.stopPropagation();
                setRejectTargetId(item.id);
              }}
            >
              {t('common.reject')}
            </Button>
            <Button
              size="small"
              type="primary"
              icon={<CheckOutlined />}
              onClick={(e) => {
                e.stopPropagation();
                approve.mutate(item.id);
              }}
            >
              {t('common.approve')}
            </Button>
          </Space>
        ),
      },
    ],
    // eslint-disable-next-line react-hooks/exhaustive-deps
    [t, rowStatuses, sort],
  );
  const { visible, options: columnOptions } = useColumnVisibility(
    'reviews_queries',
    columns,
    LOCKED_COLUMNS,
  );

  const onRowClick = (item: PendingReviewItem) => ({
    onClick: () => (split ? setActiveId(item.id) : navigate(`/queries/${item.id}`)),
    onDoubleClick: () => navigate(`/queries/${item.id}`),
    style: { cursor: 'pointer' as const },
  });

  return (
    <div className="u-flex u-col u-flex-1 u-min-h-0">
      <div className="af-triage-toolbar">
        <SavedViewsPicker
          listKey="reviews_queries"
          listState={listState}
          columns={columnOptions}
          onApply={clearRowState}
        />
        <span className="af-triage-toolbar-spacer" />
        <ColumnChooser listKey="reviews_queries" columns={columnOptions} />
        <TriageShortcuts />
      </div>
      <div className={`af-triage${list.length > 0 ? ' af-triage--split' : ''}`}>
      <div {...tourAnchor('reviews-list')} className="af-triage-list">
        {selected.length > 0 && (
          <div
            role="toolbar"
            aria-label={t('reviews.bulk.action_bar_count', { count: selected.length })}
            className="af-box u-mb-3 u-flex u-items-center u-gap-3 u-py-2 u-px-4" style={{ position: 'sticky', top: 0, zIndex: 10 }}
          >
            <strong>{t('reviews.bulk.action_bar_count', { count: selected.length })}</strong>
            <div className="u-flex-1" />
            <Button
              size="small"
              icon={<EditOutlined />}
              onClick={() => setBulkAction('REQUESTED_CHANGES')}
            >
              {t('reviews.bulk.request_changes_selected')}
            </Button>
            <Button
              size="small"
              danger
              icon={<CloseOutlined />}
              onClick={() => setBulkAction('REJECTED')}
            >
              {t('reviews.bulk.reject_selected')}
            </Button>
            <Button
              size="small"
              type="primary"
              icon={<CheckOutlined />}
              onClick={() => setBulkAction('APPROVED')}
            >
              {t('reviews.bulk.approve_selected')}
            </Button>
            <Button size="small" type="link" onClick={() => setSelectedRowKeys([])}>
              {t('reviews.bulk.clear_selection')}
            </Button>
          </div>
        )}
        {failure && (
          <div className="u-mb-4">
            <LoadError
              title={t('reviews.load_error')}
              error={failure.error}
              onRetry={failure.retry}
              retrying={failure.retrying}
              testId="reviews-load-error"
            />
          </div>
        )}
        {/* A failed refresh keeps the rows already loaded; without any there is no telling whether
            the queue is empty. */}
        {failure && list.length === 0 ? null : isPending || pastEnd ? (
          <Skeleton active paragraph={{ rows: 6 }} />
        ) : queueEmpty ? (
          <EmptyState
            title={t('reviews.empty_title')}
            description={t('reviews.empty_description')}
          />
        ) : (
          <DataTable<PendingReviewItem>
            rowKey="id"
            dataSource={list}
            columns={visible}
            onChange={onCreatedSort<PendingReviewItem>(changeSort)}
            loading={isPlaceholderData}
            emptyTitle={t('reviews.empty_page_title')}
            emptyDescription={t('reviews.empty_page_description')}
            pagination={{
              current: page + 1,
              pageSize: PAGE_SIZE,
              total: data?.total_elements ?? 0,
              showSizeChanger: false,
              onChange: changePage,
            }}
            size="middle"
            scroll={{ x: 'max-content' }}
            onRow={onRowClick}
            rowClassName={(item) => (item.id === active?.id ? 'af-triage-row-active' : '')}
            rowSelection={{
              selectedRowKeys: selected,
              onChange: (keys) => setSelectedRowKeys(keys as string[]),
            }}
          />
        )}
      </div>
      {split && list.length > 0 && (
        <aside {...tourAnchor('reviews-preview')} className="af-triage-preview">
          <QueryReviewPreview
            item={active}
            onApprove={(id) => approve.mutate(id)}
            onReject={setRejectTargetId}
          />
        </aside>
      )}
      </div>
      <RejectModal
        open={rejectTargetId !== null}
        loading={reject.isPending}
        onCancel={() => setRejectTargetId(null)}
        onConfirm={(comment) => {
          if (!rejectTargetId || !comment) return;
          reject.mutate({ id: rejectTargetId, comment });
        }}
      />
      <BulkDecisionModal
        open={bulkAction !== null}
        decision={bulkAction ?? 'APPROVED'}
        selectedCount={selected.length}
        loading={bulk.isPending}
        onCancel={() => setBulkAction(null)}
        onConfirm={(comment) => {
          if (!bulkAction) return;
          bulk.mutate({ decision: bulkAction, comment });
        }}
      />
    </div>
  );
}
