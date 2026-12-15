import { useTranslation } from 'react-i18next';
import { Link } from 'react-router-dom';
import type { ColumnsType } from 'antd/es/table';
import { DetailCard } from '@/components/common/DetailCard';
import { Pill } from '@/components/common/Pill';
import { QueryTypePill } from '@/components/common/QueryTypePill';
import { StatusPill } from '@/components/common/StatusPill';
import { DataTable } from '@/components/layout/DataTable';
import type { DeploymentLinkedQuery } from '@/types/api';
import { isLinkedQueryDeadEnd, isLinkedQueryReady } from './linkedQueries';

const shortId = (id: string) => id.slice(0, 8);

/**
 * The governed query requests a deployment ships (#1035), in trigger order. Renders nothing for a
 * deployment without links, so it never adds an empty card. The not-ready notes speak about the
 * gate, so they show only while the gate can still be asked (`gated`: in review or approved).
 */
export function LinkedChangesPanel({
  links,
  gated,
}: {
  links: DeploymentLinkedQuery[];
  gated: boolean;
}) {
  const { t } = useTranslation();
  if (links.length === 0) return null;

  const ordered = [...links].sort((a, b) => a.sequence_order - b.sequence_order);
  const notReady = ordered.filter((link) => !isLinkedQueryReady(link));
  const blocked = notReady.filter(isLinkedQueryDeadEnd);
  const pending = notReady.filter((link) => !isLinkedQueryDeadEnd(link));
  const readyCount = ordered.length - notReady.length;
  const ids = (links: DeploymentLinkedQuery[]) =>
    links.map((link) => shortId(link.query_request_id)).join(', ');

  const columns: ColumnsType<DeploymentLinkedQuery> = [
    {
      title: t('deploygov.linked.columnSequence'),
      dataIndex: 'sequence_order',
      width: 56,
      render: (order: number) => order + 1,
    },
    {
      title: t('deploygov.linked.columnType'),
      dataIndex: 'query_type',
      render: (_: unknown, link) => (link.query_type ? <QueryTypePill type={link.query_type} size="sm" /> : '—'),
    },
    {
      title: t('deploygov.linked.columnDatasource'),
      dataIndex: 'datasource_name',
      render: (_: unknown, link) => link.datasource_name ?? '—',
    },
    {
      title: t('deploygov.linked.columnStatus'),
      dataIndex: 'status',
      render: (_: unknown, link) =>
        link.status ? (
          <StatusPill status={link.status} size="sm" />
        ) : (
          <Pill fg="var(--fg-muted)" bg="var(--bg-sunken)" border="var(--border)" size="sm">
            {t('deploygov.linked.missing')}
          </Pill>
        ),
    },
    {
      title: t('deploygov.linked.columnQuery'),
      dataIndex: 'query_request_id',
      render: (id: string, link) =>
        link.status ? (
          <Link to={`/queries/${id}`} className="u-mono">
            {t('deploygov.linked.open', { id: shortId(id) })}
          </Link>
        ) : (
          <span className="u-mono muted">{shortId(id)}</span>
        ),
    },
  ];

  return (
    <DetailCard
      title={t('deploygov.linked.title')}
      extra={
        <span className="u-text-sm" data-testid="linked-changes-ready">
          {t('deploygov.linked.readyCount', { ready: readyCount, total: ordered.length })}
        </span>
      }
    >
      <div className="u-flex u-col u-gap-3 u-p-4">
        {gated && blocked.length > 0 && (
          <div className="u-text-xs u-fg-danger" data-testid="linked-changes-blocked">
            {t('deploygov.linked.blockedNote', { ids: ids(blocked) })}
          </div>
        )}
        {gated && pending.length > 0 && (
          <div className="muted u-text-xs" data-testid="linked-changes-pending">
            {t('deploygov.linked.pendingNote', { ids: ids(pending) })}
          </div>
        )}
        <DataTable<DeploymentLinkedQuery>
          rowKey="query_request_id"
          size="small"
          pagination={false}
          dataSource={ordered}
          columns={columns}
        />
      </div>
    </DetailCard>
  );
}
