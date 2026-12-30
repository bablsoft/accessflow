import { Skeleton } from 'antd';
import { CheckCircleOutlined } from '@ant-design/icons';
import { Link } from 'react-router-dom';
import { useTranslation } from 'react-i18next';
import { EmptyState } from '@/components/common/EmptyState';
import { LoadError } from '@/components/common/LoadError';
import { Pill } from '@/components/common/Pill';
import { RequestKindIcon } from '@/components/common/RequestKindIcon';
import { ActivityList } from '@/components/dashboard/ActivityList';
import { WidgetError } from '@/components/dashboard/WidgetError';
import { useMyRequests } from '@/hooks/useMyRequests';
import type { QueryStatus } from '@/types/api';
import { fmtDate, fmtNum, timeAgo } from '@/utils/dateFormat';
import { attentionItems, myRequestRowKey, type AttentionItems } from '@/utils/myRequests';
import { statusColor } from '@/utils/statusColors';

const MAX_ROWS = 3;

/** In display order, each with the status whose colour its count wears. */
const BUCKETS: ReadonlyArray<{ id: keyof AttentionItems; status: QueryStatus }> = [
  { id: 'declined', status: 'REJECTED' },
  { id: 'readyToRun', status: 'APPROVED' },
  { id: 'waitingLong', status: 'PENDING_REVIEW' },
];

/**
 * The submitter's to-do list (#1459): which of their own recent requests need them to do something.
 * Reads the lists of the My requests page under the same query keys, and never a request's detail.
 */
export function NeedsAttentionWidget() {
  const { t } = useTranslation();
  const { loading, recentRows, errors } = useMyRequests();
  const items = attentionItems(recentRows, new Date().getTime());
  const failed = errors.filter(({ affectsRecentRows }) => affectsRecentRows);
  const buckets = BUCKETS.filter(({ id }) => items[id].length > 0);

  // With no bucket to show, a retry has nothing else to tell the user that it is under way.
  if (loading || (buckets.length === 0 && failed.some(({ retrying }) => retrying))) {
    return <Skeleton active paragraph={{ rows: 3 }} />;
  }

  if (buckets.length === 0) {
    const [firstFailure] = failed;
    // "Nothing needs you" would be a guess while a kind is unread.
    return firstFailure ? (
      <WidgetError
        error={firstFailure.error}
        onRetry={() => failed.forEach(({ retry }) => retry())}
      />
    ) : (
      <EmptyState
        size="sm"
        icon={<CheckCircleOutlined className="u-text-lg" />}
        title={t('dashboard.needs_attention.empty')}
        description={t('dashboard.needs_attention.empty_description')}
        action={<Link to="/my-requests">{t('dashboard.needs_attention.view_all')}</Link>}
      />
    );
  }

  return (
    <div className="af-attention">
      {failed.map(({ kind, error, retrying, retry }) => (
        <LoadError
          key={kind}
          testId={`needs-attention-error-${kind}`}
          title={t(`myRequests.load_failed.${kind}`)}
          error={error}
          onRetry={retry}
          retrying={retrying}
        />
      ))}
      {buckets.map(({ id, status }) => {
        const { fg, bg, border } = statusColor(status);
        return (
          <div key={id} data-testid={`needs-attention-${id}`}>
            <div className="af-attention-head">
              <h3 className="af-attention-title">{t(`dashboard.needs_attention.${id}`)}</h3>
              <Pill fg={fg} bg={bg} border={border} size="sm">
                {fmtNum(items[id].length)}
              </Pill>
            </div>
            <ActivityList
              items={items[id]}
              loading={false}
              emptyTitle=""
              maxRows={MAX_ROWS}
              rowKey={myRequestRowKey}
              renderRow={(row) => ({
                pills: <RequestKindIcon kind={row.kind} label={t(`myRequests.kind.${row.kind}`)} />,
                primary: (
                  <>
                    <Link to={row.detailPath}>{row.title}</Link>{' '}
                    <span className="muted">{row.subtitle}</span>
                  </>
                ),
                meta: <span title={fmtDate(row.createdAt)}>{timeAgo(row.createdAt)}</span>,
              })}
            />
          </div>
        );
      })}
      <div className="af-activity-footer af-attention-footer">
        <span className="muted">{t('dashboard.needs_attention.footer')}</span>
        {items.declined.length > 0 && (
          <Link to="/my-requests?status=declined">
            {t('dashboard.needs_attention.view_declined')}
          </Link>
        )}
        <Link to="/my-requests">{t('dashboard.needs_attention.view_all')}</Link>
      </div>
    </div>
  );
}
