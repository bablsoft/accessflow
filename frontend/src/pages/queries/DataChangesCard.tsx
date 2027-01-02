import { useId, useState } from 'react';
import { Button, Skeleton, Switch, Tag, Tooltip } from 'antd';
import { HistoryOutlined } from '@ant-design/icons';
import { keepPreviousData, useQuery, useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import type { ColumnsType } from 'antd/es/table';
import { DetailCard } from '@/components/common/DetailCard';
import { LoadError } from '@/components/common/LoadError';
import { DataTable } from '@/components/layout';
import { useLoadFailure } from '@/hooks/useLoadFailure';
import { changeLedgerKeys, getDataChangeRows, listDataChanges } from '@/api/changeLedger';
import { fmtDate, fmtNum } from '@/utils/dateFormat';
import {
  dataChangeAfterStateLabel,
  dataChangeOperationLabel,
  dataChangeUnrecordedReasonLabel,
} from '@/utils/enumLabels';
import type { DataChangeEntry, DataChangeRow, DataChangeRowsPage } from '@/types/api';

const PAGE_SIZE = 20;
/** How long a page is kept after it was last shown: loading it again spends the data budget again. */
const KEEP_ROWS_MS = 60 * 60 * 1000;

/** What the data change ledger recorded for this query (#1656); nothing when it recorded nothing. */
export function DataChangesCard({ queryId }: { queryId: string }) {
  const { t } = useTranslation();
  const changesQuery = useQuery({
    queryKey: changeLedgerKeys.changes(queryId),
    queryFn: () => listDataChanges(queryId),
    retry: false,
  });
  const failure = useLoadFailure(changesQuery);
  const log = changesQuery.data;
  if (!failure && !log?.entries.length) return null;

  return (
    <DetailCard title={t('queries.data_changes.title')} icon={<HistoryOutlined />}>
      <div className="u-flex u-col u-gap-4 u-p-4" data-testid="data-changes-card">
        {failure && (
          <LoadError
            title={t('queries.data_changes.load_error')}
            error={failure.error}
            onRetry={failure.retry}
            retrying={failure.retrying}
          />
        )}
        {log && !log.values_readable && (
          <div className="muted u-text-sm">{t('queries.data_changes.values_hidden')}</div>
        )}
        {log?.entries.map((entry) => (
          <RecordedStatement
            key={entry.id}
            queryId={queryId}
            entry={entry}
            valuesReadable={log.values_readable}
          />
        ))}
      </div>
    </DetailCard>
  );
}

function RecordedStatement({
  queryId,
  entry,
  valuesReadable,
}: {
  queryId: string;
  entry: DataChangeEntry;
  valuesReadable: boolean;
}) {
  const { t } = useTranslation();
  const [open, setOpen] = useState(false);
  const rowsId = useId();
  const hasRows = valuesReadable && !entry.unrecorded_reason && !entry.purged_at;
  return (
    <div className="u-flex u-col u-gap-2" data-testid="data-change-entry">
      <div className="u-flex u-gap-2 u-items-center" style={{ flexWrap: 'wrap' }}>
        <Tag>{dataChangeOperationLabel(t, entry.operation)}</Tag>
        <code>{entry.table_name}</code>
        <span className="u-text-sm">
          {t('queries.data_changes.rows', { rows: fmtNum(entry.row_count) })}
        </span>
        {entry.unrecorded_reason && (
          <Tag color="warning">{t('queries.data_changes.not_recorded')}</Tag>
        )}
        {entry.state === 'PENDING' && (
          <Tooltip title={t('queries.data_changes.unconfirmed_help')}>
            <Tag color="warning" tabIndex={0}>
              {t('queries.data_changes.unconfirmed')}
            </Tag>
          </Tooltip>
        )}
        <span className="muted u-text-xs">
          {entry.purged_at
            ? t('queries.data_changes.values_deleted', { date: fmtDate(entry.purged_at) })
            : t('queries.data_changes.kept_until', { date: fmtDate(entry.expires_at) })}
        </span>
        {hasRows && (
          <Button
            size="small"
            type="link"
            aria-label={
              open
                ? undefined
                : t('queries.data_changes.show_rows_of', { number: entry.statement_index + 1 })
            }
            aria-expanded={open}
            aria-controls={open ? rowsId : undefined}
            onClick={() => setOpen(!open)}
          >
            {t(open ? 'queries.data_changes.hide_rows' : 'queries.data_changes.show_rows')}
          </Button>
        )}
      </div>
      {entry.unrecorded_reason && (
        <div className="muted u-text-xs">
          {dataChangeUnrecordedReasonLabel(t, entry.unrecorded_reason)}
        </div>
      )}
      {entry.after_state && entry.after_state !== 'RECORDED' && (
        <div className="muted u-text-xs">{dataChangeAfterStateLabel(t, entry.after_state)}</div>
      )}
      {open && hasRows && (
        <div id={rowsId}>
          <RecordedRows queryId={queryId} entry={entry} />
        </div>
      )}
    </div>
  );
}

function RecordedRows({ queryId, entry }: { queryId: string; entry: DataChangeEntry }) {
  const { t } = useTranslation();
  const queryClient = useQueryClient();
  const [page, setPage] = useState(0);
  const [loadedPage, setLoadedPage] = useState(0);
  const comparable = entry.after_state === 'RECORDED';
  const [changedOnly, setChangedOnly] = useState(comparable);
  const rowsQuery = useQuery({
    queryKey: changeLedgerKeys.rows(queryId, entry.id, page, PAGE_SIZE),
    queryFn: () => getDataChangeRows(queryId, entry.id, page, PAGE_SIZE),
    placeholderData: keepPreviousData,
    retry: false,
    // Recorded values are only ever deleted, and every fetch spends the submitter's data budget.
    staleTime: Infinity,
    gcTime: KEEP_ROWS_MS,
  });
  const failure = useLoadFailure(rowsQuery);
  const error = failure && (
    <LoadError
      title={t('queries.data_changes.load_error')}
      error={failure.error}
      onRetry={failure.retry}
      retrying={failure.retrying}
    />
  );
  // A page that fails leaves the one before it on screen: loading that again would cost again.
  const data =
    rowsQuery.data ??
    queryClient.getQueryData<DataChangeRowsPage>(
      changeLedgerKeys.rows(queryId, entry.id, loadedPage, PAGE_SIZE),
    );
  const goTo = (next: number) => {
    if (next === page) {
      void rowsQuery.refetch();
      return;
    }
    if (rowsQuery.isSuccess && !rowsQuery.isPlaceholderData) setLoadedPage(page);
    setPage(next);
  };
  if (!data && error) return error;
  if (!data) return <Skeleton active title={false} paragraph={{ rows: 3 }} />;

  // Deleted after this page listed the changes.
  if (data.entry.purged_at) {
    return (
      <div role="status" className="muted u-text-sm">
        {t('queries.data_changes.values_deleted', { date: fmtDate(data.entry.purged_at) })}
      </div>
    );
  }

  // What happened to a row without values after is unknown, so hiding its other columns would
  // suggest that they did not change.
  const allRowsComparable = comparable && data.rows.every((row) => row.after);
  const columns: ColumnsType<DataChangeRow & { key: number }> = data.columns
    .map((column, index) => ({ column, index }))
    .filter(
      ({ column, index }) =>
        !(changedOnly && allRowsComparable) ||
        column.primary_key ||
        data.rows.some((row) => row.changed[index]),
    )
    .map(({ column, index }, position) => ({
      key: index,
      title: (
        <span className="u-inline-flex u-items-center u-gap-2">
          {column.name}
          {column.masked && <Tag>{t('queries.data_changes.masked')}</Tag>}
        </span>
      ),
      render: (_value: unknown, row: DataChangeRow) => (
        <>
          <ChangedValue row={row} index={index} />
          {position === 0 && comparable && !row.after && (
            <div className="muted u-text-xs">{t('queries.data_changes.not_found_again')}</div>
          )}
        </>
      ),
    }));

  return (
    <div className="u-flex u-col u-gap-2">
      {error}
      {allRowsComparable && (
        <label className="u-inline-flex u-items-center u-gap-2 u-text-sm">
          <Switch size="small" checked={changedOnly} onChange={setChangedOnly} />
          {t('queries.data_changes.changed_only')}
        </label>
      )}
      {data.readable_rows < entry.row_count && (
        <div className="muted u-text-xs">
          {t('queries.data_changes.row_limited', { rows: fmtNum(data.readable_rows) })}
        </div>
      )}
      {data.cut_by_budget && (
        <div className="muted u-text-xs">{t('queries.data_changes.cut_by_budget')}</div>
      )}
      <DataTable<DataChangeRow & { key: number }>
        rowKey="key"
        size="small"
        scroll={{ x: 'max-content' }}
        columns={columns}
        dataSource={data.rows.map((row, i) => ({ ...row, key: data.page * PAGE_SIZE + i }))}
        loading={rowsQuery.isFetching}
        page={rowsQuery.isError ? data.page : page}
        pageSize={PAGE_SIZE}
        total={data.readable_rows}
        onPageChange={goTo}
      />
    </div>
  );
}

function ChangedValue({ row, index }: { row: DataChangeRow; index: number }) {
  const { t } = useTranslation();
  if (!row.after || !row.changed[index]) return <RecordedValue value={row.before[index]} />;
  return (
    <span>
      <del className="u-fg-danger">
        <span className="u-sr-only">{t('queries.data_changes.before')} </span>
        <RecordedValue value={row.before[index]} />
      </del>
      <span aria-hidden="true"> → </span>
      <ins className="u-fg-success">
        <span className="u-sr-only">{t('queries.data_changes.after')} </span>
        <RecordedValue value={row.after[index]} />
      </ins>
    </span>
  );
}

/**
 * A tag, so that a missing, empty or blank value is not mistaken for the text "NULL" or for nothing.
 * Other text keeps its spaces and is cut when it is long; the title has all of it.
 */
function RecordedValue({ value }: { value: string | null | undefined }) {
  const { t } = useTranslation();
  if (value == null) return <Tag>{t('queries.data_changes.null_value')}</Tag>;
  if (value === '') return <Tag>{t('queries.data_changes.empty_value')}</Tag>;
  if (value.trim() === '') {
    return <Tag>{t('queries.data_changes.blank_value', { count: value.length })}</Tag>;
  }
  return (
    <span className="u-value-cut" title={value}>
      {value}
    </span>
  );
}
