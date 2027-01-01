import { useCallback, useState } from 'react';
import { Alert, App, Button, Dropdown, Select, Skeleton } from 'antd';
import type { TableColumnsType } from 'antd';
import { MailOutlined, MoreOutlined, PlusOutlined, SearchOutlined, StopOutlined } from '@ant-design/icons';
import { keepPreviousData, useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { DataTable, FilterBar, FilterInput, useConfirm } from '@/components/layout';
import { EmptyState } from '@/components/common/EmptyState';
import { LoadError } from '@/components/common/LoadError';
import { Pill } from '@/components/common/Pill';
import { RolePill } from '@/components/common/RolePill';
import {
  bulkInvitationAction,
  invitationKeys,
  listInvitations,
  resendInvitation,
  revokeInvitation,
  type InvitationListFilters,
} from '@/api/admin';
import { useLastPageFallback } from '@/hooks/useLastPageFallback';
import { useListUrlState } from '@/hooks/useListUrlState';
import { useLoadFailure } from '@/hooks/useLoadFailure';
import { apiErrorMessage } from '@/utils/apiErrors';
import { fmtDate } from '@/utils/dateFormat';
import { enumOptions, invitationStatusLabel } from '@/utils/enumLabels';
import { enumParam, pageParam, textParam } from '@/utils/listUrlParams';
import { showApiError } from '@/utils/showApiError';
import { invitationStatusColor } from '@/utils/statusColors';
import type { BulkInvitationAction, InvitationStatus, UserInvitation } from '@/types/api';

const STATUS_VALUES: readonly InvitationStatus[] = ['PENDING', 'EXPIRED', 'ACCEPTED', 'REVOKED'];
const PAGE_SIZE = 20;
/** The longest `q` that `GET /admin/users/invitations` takes. */
const MAX_SEARCH_LENGTH = 255;

const URL_PARAMS = {
  status: enumParam(STATUS_VALUES),
  q: textParam(MAX_SEARCH_LENGTH),
  page: pageParam(),
};

/** An accepted or revoked invitation is settled: the server refuses to resend it. */
const isOpen = (invitation: UserInvitation) =>
  invitation.status === 'PENDING' || invitation.status === 'EXPIRED';

interface BulkOutcome {
  action: BulkInvitationAction;
  done: number;
  failures: { id: string; email: string; error: string }[];
}

interface InvitationsTabProps {
  onInvite: () => void;
}

/** The `?tab=invitations` panel of `/admin/users` (#1493). */
export function InvitationsTab({ onInvite }: InvitationsTabProps) {
  const { t } = useTranslation();
  const { message } = App.useApp();
  const confirm = useConfirm();
  const queryClient = useQueryClient();
  const { values, set } = useListUrlState(URL_PARAMS);
  const { status, q, page } = values;
  const [selectedIds, setSelectedIds] = useState<string[]>([]);
  const [outcome, setOutcome] = useState<BulkOutcome | null>(null);

  // No sort: the server's own order is newest first with a tie-breaker, and a sort replaces both.
  const filters: InvitationListFilters = {
    page,
    size: PAGE_SIZE,
    ...(status ? { status } : {}),
    ...(q ? { q } : {}),
  };
  const invitationsQuery = useQuery({
    queryKey: invitationKeys.list(filters),
    queryFn: () => listInvitations(filters),
    placeholderData: keepPreviousData,
  });
  const { data, isPending, isPlaceholderData } = invitationsQuery;
  const failure = useLoadFailure(invitationsQuery);
  const setPage = useCallback((next: number) => set({ page: next }), [set]);
  const pastEnd = useLastPageFallback(
    page,
    isPlaceholderData ? undefined : data?.total_pages,
    setPage,
  );

  // While another page loads `data` is still the previous one, whose rows must not be acted on.
  const rows = isPlaceholderData ? [] : (data?.content ?? []);
  // A bulk action covers only what is on screen and can still be resent or revoked.
  const selected = rows.filter((row) => selectedIds.includes(row.id) && isOpen(row));

  const applyFilter = (patch: Parameters<typeof set>[0]) => {
    set(patch);
    setSelectedIds([]);
    setOutcome(null);
  };

  const refetchList = () =>
    void queryClient.invalidateQueries({ queryKey: invitationKeys.all });
  const showError = (err: unknown) =>
    showApiError(message, err, (e) => apiErrorMessage(e, () => t('errors.admin_generic')));

  const resendMutation = useMutation({
    mutationFn: (id: string) => resendInvitation(id),
    onSuccess: () => {
      message.success(t('admin.users.invite_resend_success'));
    },
    onError: showError,
    onSettled: refetchList,
  });
  const revokeMutation = useMutation({
    mutationFn: (id: string) => revokeInvitation(id),
    onSuccess: () => {
      message.success(t('admin.users.invite_revoke_success'));
    },
    onError: showError,
    onSettled: refetchList,
  });

  const bulkMutation = useMutation({
    mutationFn: ({ action, targets }: { action: BulkInvitationAction; targets: UserInvitation[] }) =>
      bulkInvitationAction({ invitation_ids: targets.map((row) => row.id), action }),
    onMutate: () => setOutcome(null),
    onSuccess: (results, { action, targets }) => {
      const failures = results
        .filter((result) => result.status !== 'SUCCESS')
        .map((result) => ({
          id: result.invitation_id,
          email: targets.find((row) => row.id === result.invitation_id)?.email ?? '',
          error: result.error ?? t('errors.admin_generic'),
        }));
      const done = results.length - failures.length;
      setSelectedIds(failures.map((row) => row.id));
      if (failures.length === 0) {
        message.success(
          t(
            action === 'RESEND'
              ? 'admin.users.invitations.bulk_resent'
              : 'admin.users.invitations.bulk_revoked',
            { count: done },
          ),
        );
      } else {
        setOutcome({ action, done, failures });
      }
    },
    onError: showError,
    // Also after a failed call: a proxy may give up on a slow batch that the server completes.
    onSettled: refetchList,
  });

  const confirmRevoke = (invitation: UserInvitation) =>
    confirm({
      title: t('admin.users.invite_revoke_confirm_title'),
      content: t('admin.users.invite_revoke_confirm_body', { email: invitation.email }),
      okText: t('admin.users.invite_revoke'),
      onOk: () => revokeMutation.mutateAsync(invitation.id).catch(() => undefined),
    });
  const confirmBulkRevoke = () =>
    confirm({
      title: t('admin.users.invitations.bulk_revoke_confirm_title', { count: selected.length }),
      content: t('admin.users.invitations.bulk_revoke_confirm_body'),
      okText: t('admin.users.invite_revoke'),
      onOk: () =>
        bulkMutation.mutateAsync({ action: 'REVOKE', targets: selected }).catch(() => undefined),
    });

  const columns: TableColumnsType<UserInvitation> = [
    { title: t('admin.users.label_email'), dataIndex: 'email' },
    {
      title: t('admin.users.label_role'),
      key: 'role',
      render: (_v, invitation) => {
        const name = invitation.role_name ?? invitation.role;
        return name ? <RolePill role={name} size="sm" /> : <span className="muted">—</span>;
      },
    },
    {
      title: t('admin.users.invitations.label_groups'),
      key: 'groups',
      render: (_v, invitation) =>
        invitation.groups.length > 0 ? (
          invitation.groups.map((group) => group.name).join(', ')
        ) : (
          <span className="muted">—</span>
        ),
    },
    {
      title: t('admin.users.invite_status'),
      dataIndex: 'status',
      width: 120,
      render: (value: InvitationStatus) => (
        <Pill {...invitationStatusColor(value)} withDot size="sm">
          {invitationStatusLabel(t, value)}
        </Pill>
      ),
    },
    {
      title: t('admin.users.invite_expires_at'),
      dataIndex: 'expires_at',
      render: (value: string) => <span className="muted">{fmtDate(value)}</span>,
    },
    {
      title: t('admin.users.invitations.col_invited_on'),
      dataIndex: 'created_at',
      render: (value: string) => <span className="muted">{fmtDate(value)}</span>,
    },
    {
      title: '',
      key: 'actions',
      width: 60,
      render: (_v, invitation) => (
        <Dropdown
          menu={{
            items: [
              {
                key: 'resend',
                label: t('admin.users.invite_resend'),
                disabled: !isOpen(invitation),
                onClick: () => resendMutation.mutate(invitation.id),
              },
              {
                key: 'revoke',
                danger: true,
                label: t('admin.users.invite_revoke'),
                disabled: !isOpen(invitation),
                onClick: () => confirmRevoke(invitation),
              },
            ],
          }}
          trigger={['click']}
        >
          <Button
            size="small"
            type="text"
            icon={<MoreOutlined />}
            aria-label={t('admin.users.invitations.row_actions', { email: invitation.email })}
          />
        </Dropdown>
      ),
    },
  ];

  const filtered = status !== null || q !== '';
  const isEmpty = !isPlaceholderData && rows.length === 0;

  return (
    <>
      <FilterBar>
        <FilterInput
          prefix={<SearchOutlined className="u-fg-faint" />}
          placeholder={t('admin.users.invitations.search_placeholder')}
          aria-label={t('admin.users.invitations.search_placeholder')}
          maxLength={MAX_SEARCH_LENGTH}
          value={q}
          onCommit={(next) => applyFilter({ q: next })}
          className="u-w-xl"
        />
        <Select<InvitationStatus | 'all'>
          aria-label={t('admin.users.invitations.filter_status')}
          value={status ?? 'all'}
          onChange={(value) => applyFilter({ status: value === 'all' ? null : value })}
          className="u-w-sm"
          options={[
            { value: 'all', label: t('admin.users.invitations.filter_all_statuses') },
            ...enumOptions(STATUS_VALUES, invitationStatusLabel, t),
          ]}
        />
        {data && !isPlaceholderData && (
          <FilterBar.Count>
            {t('admin.users.invitations.count', { count: data.total_elements })}
          </FilterBar.Count>
        )}
      </FilterBar>

      {failure && (
        <div className="u-p-4">
          <LoadError
            title={t('admin.users.invitations.load_error')}
            error={failure.error}
            onRetry={failure.retry}
            retrying={failure.retrying}
            testId="invitations-load-error"
          />
        </div>
      )}
      {outcome && (
        <div className="u-p-4">
          <Alert
            type="warning"
            showIcon
            data-testid="invitations-bulk-outcome"
            closable={{ onClose: () => setOutcome(null), 'aria-label': t('common.close') }}
            title={t(
              outcome.action === 'RESEND'
                ? 'admin.users.invitations.bulk_resend_summary'
                : 'admin.users.invitations.bulk_revoke_summary',
              { done: outcome.done, skipped: outcome.failures.length },
            )}
            description={
              <ul className="u-m-0">
                {outcome.failures.map((row) => (
                  <li key={row.id}>
                    <strong>{row.email}</strong> — {row.error}
                  </li>
                ))}
              </ul>
            }
          />
        </div>
      )}
      {selected.length > 0 && (
        <div
          role="toolbar"
          aria-label={t('admin.users.invitations.selected', { count: selected.length })}
          className="u-flex u-items-center u-gap-3 u-p-4"
        >
          <strong>{t('admin.users.invitations.selected', { count: selected.length })}</strong>
          <Button
            size="small"
            icon={<MailOutlined />}
            loading={bulkMutation.isPending && bulkMutation.variables.action === 'RESEND'}
            disabled={bulkMutation.isPending}
            onClick={() => bulkMutation.mutate({ action: 'RESEND', targets: selected })}
          >
            {t('admin.users.invitations.resend_selected')}
          </Button>
          <Button
            size="small"
            danger
            icon={<StopOutlined />}
            disabled={bulkMutation.isPending}
            onClick={confirmBulkRevoke}
          >
            {t('admin.users.invitations.revoke_selected')}
          </Button>
          <Button size="small" type="link" onClick={() => setSelectedIds([])}>
            {t('admin.users.invitations.clear_selection')}
          </Button>
        </div>
      )}

      {/* A failed refresh keeps the rows already loaded; without any, the list is not known to be empty. */}
      {failure && rows.length === 0 ? null : isPending || pastEnd ? (
        <Skeleton active paragraph={{ rows: 6 }} className="u-p-6" />
      ) : isEmpty && !filtered ? (
        <EmptyState
          title={t('admin.users.invitations.empty_title')}
          description={t('admin.users.invitations.empty_description')}
          action={
            <Button type="primary" icon={<PlusOutlined />} onClick={onInvite}>
              {t('admin.users.invite_via_email')}
            </Button>
          }
        />
      ) : (
        <DataTable<UserInvitation>
          rowKey="id"
          dataSource={rows}
          columns={columns}
          loading={isPlaceholderData}
          scroll={{ x: 'max-content' }}
          emptyTitle={t('admin.users.invitations.empty_filtered')}
          page={page}
          pageSize={PAGE_SIZE}
          total={data?.total_elements ?? 0}
          onPageChange={(next) => applyFilter({ page: next })}
          rowSelection={{
            selectedRowKeys: selected.map((row) => row.id),
            onChange: (keys) => setSelectedIds(keys as string[]),
            getCheckboxProps: (row) => ({
              disabled: !isOpen(row) || bulkMutation.isPending,
              'aria-label': t('admin.users.invitations.select_row', { email: row.email }),
            }),
          }}
        />
      )}
    </>
  );
}
