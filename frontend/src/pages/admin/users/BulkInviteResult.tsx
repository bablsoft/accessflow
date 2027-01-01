import { useState } from 'react';
import { App, Button, Select } from 'antd';
import type { TableColumnsType } from 'antd';
import { CopyOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import { DataTable, WizardStep } from '@/components/layout';
import { Pill } from '@/components/common/Pill';
import { BULK_INVITE_STATUSES, bulkInviteStatusLabel, enumOptions } from '@/utils/enumLabels';
import { bulkInviteStatusColor } from '@/utils/statusColors';
import type { BulkInviteRowResult, BulkInviteRowStatus } from '@/types/api';

/** The server's answer to one row, with the address that was sent in that position. */
export type SentInviteRow = BulkInviteRowResult & { key: number; email: string };

/** The server's answer per invitation, in the order they were sent (#1494). */
export function BulkInviteResult({ rows }: { rows: SentInviteRow[] }) {
  const { t } = useTranslation();
  const { message } = App.useApp();
  const [status, setStatus] = useState<BulkInviteRowStatus | 'all'>('all');
  const invited = rows.filter((row) => row.status === 'INVITED').length;
  const failed = rows.filter((row) => row.status === 'INVALID' || row.status === 'FAILED');

  const copyFailed = async () => {
    try {
      await navigator.clipboard.writeText(failed.map((row) => row.email).join('\n'));
      message.success(t('admin.users.bulk_invite.copied', { count: failed.length }));
    } catch {
      // Without HTTPS the browser offers no clipboard.
      message.error(t('admin.users.bulk_invite.copy_error'));
    }
  };

  const columns: TableColumnsType<SentInviteRow> = [
    {
      title: t('admin.users.label_email'),
      dataIndex: 'email',
      render: (email: string) => <span className="u-break-all">{email}</span>,
    },
    {
      title: t('admin.users.invite_status'),
      dataIndex: 'status',
      render: (value: BulkInviteRowStatus) => (
        <Pill {...bulkInviteStatusColor(value)} withDot size="sm">
          {bulkInviteStatusLabel(t, value)}
        </Pill>
      ),
    },
    {
      title: t('admin.users.bulk_invite.col_details'),
      dataIndex: 'error',
      render: (error?: string) => <span className="u-break-word">{error ?? '—'}</span>,
    },
  ];

  return (
    <WizardStep title={t('admin.users.bulk_invite.result_title')}>
      <div className="u-flex u-col u-gap-3">
        <div className="u-flex u-wrap u-items-center u-gap-3">
          <strong role="status">
            {t('admin.users.bulk_invite.result_summary', { invited, total: rows.length })}
          </strong>
          <Select<BulkInviteRowStatus | 'all'>
            aria-label={t('admin.users.invitations.filter_status')}
            className="u-w-md u-ml-auto"
            value={status}
            onChange={setStatus}
            options={[
              { value: 'all', label: t('admin.users.invitations.filter_all_statuses') },
              ...enumOptions(BULK_INVITE_STATUSES, bulkInviteStatusLabel, t),
            ]}
          />
          {failed.length > 0 && (
            <Button icon={<CopyOutlined />} onClick={() => void copyFailed()}>
              {t('admin.users.bulk_invite.copy_failed')}
            </Button>
          )}
        </div>
        <DataTable<SentInviteRow>
          rowKey="key"
          size="small"
          dataSource={status === 'all' ? rows : rows.filter((row) => row.status === status)}
          columns={columns}
          pagination={false}
          emptyTitle={t('admin.users.bulk_invite.result_empty')}
        />
      </div>
    </WizardStep>
  );
}
