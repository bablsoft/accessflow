import { useEffect, useRef } from 'react';
import { Alert, Button } from 'antd';
import type { TableColumnsType } from 'antd';
import { DeleteOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import { DataTable, WizardStep } from '@/components/layout';
import { Pill } from '@/components/common/Pill';
import { RolePill } from '@/components/common/RolePill';
import { apiErrorMessage, isInviteSmtpMissing } from '@/utils/apiErrors';
import { usePermission } from '@/utils/permissions';
import { bulkInviteStatusColor } from '@/utils/statusColors';
import { MAX_INVITE_ROWS, type ResolvedInviteRow } from './bulkInviteParse';
import { isUncertain } from './useInvitationBulkAction';

const PAGE_SIZE = 100;

interface BulkInvitePreviewProps {
  rows: ResolvedInviteRow[];
  unknownColumns: string[];
  /** Why the last attempt to send failed as a whole. */
  error: unknown;
  sending: boolean;
  onRemove: (key: number) => void;
}

/** What was understood from the list, before anything is sent (#1494). */
export function BulkInvitePreview({
  rows,
  unknownColumns,
  error,
  sending,
  onRemove,
}: BulkInvitePreviewProps) {
  const { t } = useTranslation();
  const ready = rows.filter((row) => row.state === 'ready').length;
  const over = Math.max(0, ready - MAX_INVITE_ROWS);
  const bodyRef = useRef<HTMLDivElement>(null);

  const remove = (key: number) => {
    const index = rows.findIndex((row) => row.key === key);
    const next = rows[index + 1] ?? rows[index - 1];
    onRemove(key);
    // The focused button goes away with its row, so the keyboard continues at the next one.
    requestAnimationFrame(() => {
      const button = next && bodyRef.current?.querySelector(`[data-remove-row="${next.key}"]`);
      (button instanceof HTMLElement ? button : bodyRef.current)?.focus();
    });
  };

  const columns: TableColumnsType<ResolvedInviteRow> = [
    {
      title: t('admin.users.label_email'),
      key: 'email',
      render: (_v, row) => <span className="u-break-all">{row.email || '—'}</span>,
    },
    {
      title: t('admin.users.label_display_name'),
      key: 'name',
      render: (_v, row) => <span className="u-break-word">{row.displayName || '—'}</span>,
    },
    {
      title: t('admin.users.label_role'),
      key: 'role',
      render: (_v, row) => <RolePill role={row.roleName} size="sm" />,
    },
    {
      title: t('admin.users.invitations.label_groups'),
      key: 'groups',
      render: (_v, row) => row.groupNames.join(', ') || '—',
    },
    {
      title: t('admin.users.bulk_invite.col_check'),
      key: 'state',
      render: (_v, row) =>
        row.state === 'ready' ? (
          <Pill {...bulkInviteStatusColor('INVITED')} withDot size="sm">
            {t('admin.users.bulk_invite.ready')}
          </Pill>
        ) : (
          <>
            <Pill {...bulkInviteStatusColor('INVALID')} withDot size="sm">
              {t('admin.users.bulk_invite.problem')}
            </Pill>
            <div className="u-text-xs u-fg-muted u-mt-1 u-break-word">
              {t(`admin.users.bulk_invite.problems.${row.problem}` as const, {
                names: row.detail,
              })}
            </div>
          </>
        ),
    },
    {
      title: '',
      key: 'remove',
      width: 48,
      render: (_v, row) => (
        <Button
          type="text"
          size="small"
          icon={<DeleteOutlined />}
          disabled={sending}
          data-remove-row={row.key}
          aria-label={t('admin.users.bulk_invite.remove_row', { email: row.email || '—' })}
          onClick={() => remove(row.key)}
        />
      ),
    },
  ];

  return (
    <WizardStep
      title={t('admin.users.bulk_invite.preview_title')}
      description={t('admin.users.bulk_invite.preview_description')}
    >
      <div ref={bodyRef} tabIndex={-1} className="u-flex u-col u-gap-3">
        {error !== null && <SendError error={error} />}
        {unknownColumns.length > 0 && (
          <Alert
            type="warning"
            showIcon
            title={t('admin.users.bulk_invite.unknown_columns', {
              columns: unknownColumns.join(', '),
            })}
          />
        )}
        {over > 0 && (
          <Alert
            type="warning"
            showIcon
            title={t('admin.users.bulk_invite.over_limit', { max: MAX_INVITE_ROWS })}
          />
        )}
        <div role="status" className="u-flex u-wrap u-gap-4" data-testid="bulk-invite-counts">
          <span>{t('admin.users.bulk_invite.count_ready', { count: ready })}</span>
          <span>
            {t('admin.users.bulk_invite.count_problems', { count: rows.length - ready })}
          </span>
          {over > 0 && (
            <strong className="u-fg-danger">
              {t('admin.users.bulk_invite.count_over', { count: over })}
            </strong>
          )}
        </div>
        <DataTable<ResolvedInviteRow>
          rowKey="key"
          size="small"
          dataSource={rows}
          columns={columns}
          pagination={{ pageSize: PAGE_SIZE, hideOnSinglePage: true, showSizeChanger: false }}
          scroll={{ x: 'max-content' }}
          emptyTitle={t('admin.users.bulk_invite.preview_empty')}
        />
      </div>
    </WizardStep>
  );
}

function SendError({ error }: { error: unknown }) {
  // The page is behind the first permission, the SMTP card on it behind the second.
  const canOpenPage = usePermission('NOTIFICATION_CHANNEL_MANAGE');
  const canSetUpSmtp = usePermission('SMTP_CONFIGURE') && canOpenPage;
  const ref = useRef<HTMLDivElement>(null);
  // The list may be scrolled past the message, and the send button is in the footer.
  useEffect(() => ref.current?.focus(), []);

  return (
    <div ref={ref} tabIndex={-1}>
      <SendErrorAlert error={error} canSetUpSmtp={canSetUpSmtp} />
    </div>
  );
}

function SendErrorAlert({ error, canSetUpSmtp }: { error: unknown; canSetUpSmtp: boolean }) {
  const { t } = useTranslation();
  if (isUncertain(error)) {
    return <Alert type="warning" showIcon title={t('admin.users.bulk_invite.send_uncertain')} />;
  }
  return (
    <Alert
      type="error"
      showIcon
      title={t('admin.users.bulk_invite.send_failed')}
      description={
        <>
          <div>{apiErrorMessage(error, () => t('errors.admin_generic'))}</div>
          {isInviteSmtpMissing(error) && canSetUpSmtp && (
            // A new tab, so that the checked list is not lost.
            <a href="/admin/notifications" target="_blank" rel="noopener noreferrer">
              {t('admin.users.bulk_invite.set_up_smtp')}
            </a>
          )}
        </>
      }
    />
  );
}
