import { Alert, Skeleton, Tooltip } from 'antd';
import type { TableColumnsType } from 'antd';
import { LockOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import { DataTable } from '@/components/layout';
import { useTableSample } from '@/hooks/useTableSample';
import type { TruncatedReason } from '@/types/api';
import { apiErrorMessage } from '@/utils/apiErrors';

interface SampleDataPreviewProps {
  datasourceId: string;
  schema?: string;
  table: string;
}

/**
 * Read-only preview of a bounded, RLS- and masking-aware sample of a table's rows (AF-443). Masked
 * columns are badged and only ever render the masked value the backend returned — never the raw one.
 */
export function SampleDataPreview({ datasourceId, schema, table }: SampleDataPreviewProps) {
  const { t } = useTranslation();
  const { data, isLoading, isError, error } = useTableSample(datasourceId, table, schema);

  if (isLoading) {
    return <Skeleton active paragraph={{ rows: 6 }} />;
  }
  if (isError) {
    return (
      <Alert
        type="info"
        showIcon
        title={t('datasources.settings.sample_error')}
        description={apiErrorMessage(error, () => '')}
      />
    );
  }
  if (!data) return null;

  const columns: TableColumnsType<Record<string, unknown>> = data.columns.map((col, idx) => ({
    title: (
      <span className="u-mono u-text-2xs">
        {col.name} <span className="muted">{col.type}</span>
        {col.restricted ? (
          <Tooltip title={t('datasources.settings.sample_masked_tooltip')}>
            <LockOutlined
              aria-label={t('datasources.settings.sample_masked_tooltip')}
              className="u-fg-warning u-ml-2"
            />
          </Tooltip>
        ) : null}
      </span>
    ),
    dataIndex: String(idx),
    key: String(idx),
    ellipsis: true,
    render: (value: unknown) =>
      col.restricted ? <span className="muted mono">{formatCell(value)}</span> : formatCell(value),
  }));

  const dataSource = data.rows.map((row, rowIdx) => {
    const record: Record<string, unknown> = { __key: rowIdx };
    row.forEach((cell, cellIdx) => {
      record[String(cellIdx)] = cell;
    });
    return record;
  });

  return (
    <div>
      <Alert
        type="info"
        showIcon
        className="u-mb-3"
        title={t('datasources.settings.sample_governed_note')}
      />
      <DataTable
        rowKey="__key"
        columns={columns}
        dataSource={dataSource}
        size="small"
        scroll={{ x: 'max-content' }}
        pagination={false}
        emptyTitle={t('datasources.settings.sample_empty')}
        footer={() =>
          data.truncated ? (
            <span className="muted u-text-2xs">
              {t(sampleTruncatedKey(data.truncated_reason), { count: data.row_count })}
            </span>
          ) : (
            <span className="muted u-text-2xs">
              {t('datasources.settings.sample_row_count', { count: data.row_count })}
            </span>
          )
        }
      />
    </div>
  );
}

function formatCell(value: unknown): string {
  if (value === null || value === undefined) return 'NULL';
  if (typeof value === 'object') return JSON.stringify(value);
  return String(value);
}

function sampleTruncatedKey(reason: TruncatedReason | null | undefined) {
  if (reason === 'BYTE_LIMIT') return 'datasources.settings.sample_truncated_bytes' as const;
  if (reason === 'DATA_BUDGET') return 'datasources.settings.sample_truncated_budget' as const;
  return 'datasources.settings.sample_truncated' as const;
}
