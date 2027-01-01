import { useState } from 'react';
import { App, Button, Tag, Tooltip } from 'antd';
import { CheckOutlined, PlusOutlined, TeamOutlined } from '@ant-design/icons';
import { useMutation, useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import type { TFunction } from 'i18next';
import { DataTable, StatusTag } from '@/components/layout';
import { useLoadFailure } from '@/hooks/useLoadFailure';
import { Avatar } from '@/components/common/Avatar';
import { GrantAccessModal } from '@/components/datasources/access/GrantAccessModal';
import { useDatasourceGrants } from '@/components/datasources/access/useDatasourceGrants';
import {
  datasourceKeys,
  revokeGroupPermission,
  revokePermission,
} from '@/api/datasources';
import { formatDurationCompact, remainingTtlMs } from '@/utils/accessTtl';
import { apiErrorMessage } from '@/utils/apiErrors';
import { supportsBytesCap } from '@/utils/bytesCap';
import { fmtDate, fmtNum } from '@/utils/dateFormat';
import { deniedTableEntries } from '@/utils/deniedTables';
import { queryShapeLabel } from '@/utils/enumLabels';
import { formatBytes } from '@/utils/queryPlan';
import { showApiError } from '@/utils/showApiError';
import { userDisplay } from '@/utils/userDisplay';
import type {
  DatasourceGroupPermission,
  DatasourcePermission,
  DbType,
  QueryShape,
} from '@/types/api';

/** The bytes-scanned cap column (#941), shared by the user and group grant tables. */
function bytesCapColumns(
  dbType: DbType,
  t: TFunction,
): { title: string; width: number; render: (v: unknown, p: GrantCapRow) => React.ReactNode }[] {
  if (!supportsBytesCap(dbType)) {
    return [];
  }
  return [
    {
      title: t('datasources.settings.perm_col_bytes_cap'),
      width: 130,
      render: (_v, p) =>
        p.bytes_scanned_limit_override != null ? (
          <span className="mono">{formatBytes(p.bytes_scanned_limit_override)}</span>
        ) : (
          <span className="muted">{t('datasources.settings.perm_bytes_cap_none')}</span>
        ),
    },
  ];
}

type GrantCapRow = Pick<DatasourcePermission, 'bytes_scanned_limit_override'>;

/**
 * The configured override, marked when the datasource cap is lower — an override can only ever
 * lower the effective cap (#933), so a larger value is silently clamped at execution (#946).
 */
function rowLimitColumn(
  maxRowsPerQuery: number,
  t: TFunction,
): { title: string; width: number; render: (v: unknown, p: GrantRowLimitRow) => React.ReactNode } {
  return {
    title: t('datasources.settings.perm_col_row_limit'),
    width: 130,
    render: (_v, p) =>
      p.row_limit_override != null ? (
        <span>
          <span className="mono">{fmtNum(p.row_limit_override)}</span>
          {p.row_limit_override > maxRowsPerQuery && (
            <div className="muted u-text-2xs" data-testid="row-limit-clamped">
              {t('datasources.settings.perm_row_limit_clamped', { cap: fmtNum(maxRowsPerQuery) })}
            </div>
          )}
        </span>
      ) : (
        <span className="muted">{t('datasources.settings.perm_row_limit_default')}</span>
      ),
  };
}

type GrantRowLimitRow = { row_limit_override?: number | null };

export function PermissionMatrix({
  dsId,
  dbType,
  maxRowsPerQuery,
}: {
  dsId: string;
  dbType: DbType;
  maxRowsPerQuery: number;
}) {
  const { t } = useTranslation();
  const { message, modal } = App.useApp();
  const queryClient = useQueryClient();
  const [grantOpen, setGrantOpen] = useState(false);

  const { users: permissionsQuery, groups: groupPermissionsQuery } = useDatasourceGrants(dsId);
  const failure = useLoadFailure(permissionsQuery);
  const groupFailure = useLoadFailure(groupPermissionsQuery);
  const permissions = permissionsQuery.data ?? [];
  const groupPermissions = groupPermissionsQuery.data ?? [];

  const revokeMutation = useMutation({
    mutationFn: (permId: string) => revokePermission(dsId, permId),
    onSuccess: () => {
      void queryClient.invalidateQueries({ queryKey: datasourceKeys.permissions(dsId) });
      message.success(t('datasources.settings.revoke_success'));
    },
    onError: (err) => {
      showApiError(message, err, (e) => apiErrorMessage(e, () => t('datasources.settings.revoke_error')));
    },
  });

  const revokeGroupMutation = useMutation({
    mutationFn: (permId: string) => revokeGroupPermission(dsId, permId),
    onSuccess: () => {
      void queryClient.invalidateQueries({ queryKey: datasourceKeys.groupPermissions(dsId) });
      message.success(t('datasources.settings.revoke_success'));
    },
    onError: (err) => {
      showApiError(message, err, (e) => apiErrorMessage(e, () => t('datasources.settings.revoke_error')));
    },
  });

  const onRevoke = (perm: DatasourcePermission) => {
    modal.confirm({
      title: t('datasources.settings.revoke_confirm_title'),
      content: perm.user_display_name,
      okType: 'danger',
      okText: t('datasources.settings.perm_revoke'),
      cancelText: t('common.cancel'),
      onOk: () => revokeMutation.mutateAsync(perm.id),
    });
  };

  const onRevokeGroup = (perm: DatasourceGroupPermission) => {
    modal.confirm({
      title: t('datasources.settings.revoke_confirm_title'),
      content: perm.group_name,
      okType: 'danger',
      okText: t('datasources.settings.perm_revoke'),
      cancelText: t('common.cancel'),
      onOk: () => revokeGroupMutation.mutateAsync(perm.id),
    });
  };

  const grantButton = (
    <Button type="primary" icon={<PlusOutlined />} onClick={() => setGrantOpen(true)}>
      {t('datasources.settings.grant_access')}
    </Button>
  );

  return (
    <div>
      <div
        className="u-flex u-justify-between u-items-center u-mb-4"
      >
        <div>
          <div className="u-fw-600">{t('datasources.settings.permissions_title')}</div>
          <div className="muted u-text-xs">
            {t('datasources.settings.permissions_subtitle')}
          </div>
        </div>
        {grantButton}
      </div>
      <GrantAccessModal
        open={grantOpen}
        dsId={dsId}
        dbType={dbType}
        maxRowsPerQuery={maxRowsPerQuery}
        existingUserIds={permissions.map((p) => p.user_id)}
        existingGroupIds={groupPermissions.map((p) => p.group_id)}
        onClose={() => setGrantOpen(false)}
      />
      <DataTable<DatasourcePermission>
        rowKey="id"
        size="middle"
        skeleton={permissionsQuery.isPending}
        failure={failure}
        errorTitle={t('datasources.settings.permissions_load_error')}
        emptyTitle={t('datasources.settings.permissions_empty_title')}
        emptyDescription={t('datasources.settings.permissions_empty_description')}
        emptyAction={grantButton}
        dataSource={permissions}
        pagination={false}
        scroll={{ x: 'max-content' }}
        columns={[
          {
            title: t('datasources.settings.perm_col_user'),
            dataIndex: 'user_display_name',
            render: (_v, p) => {
              const label = userDisplay(p.user_display_name, p.user_email);
              return (
                <div className="u-flex u-items-center u-gap-2">
                  <Avatar name={label} size={24} />
                  <div>
                    <div className="u-text-sm">{label}</div>
                    <div className="mono muted u-text-2xs">{p.user_email}</div>
                  </div>
                </div>
              );
            },
          },
          {
            title: t('datasources.settings.perm_col_read'),
            width: 70,
            align: 'center',
            render: (_v, p) => <PermCell on={p.can_read} />,
          },
          {
            title: t('datasources.settings.perm_col_write'),
            width: 70,
            align: 'center',
            render: (_v, p) => <PermCell on={p.can_write} />,
          },
          {
            title: t('datasources.settings.perm_col_ddl'),
            width: 70,
            align: 'center',
            render: (_v, p) => <PermCell on={p.can_ddl} />,
          },
          {
            title: t('datasources.settings.perm_col_break_glass'),
            width: 90,
            align: 'center',
            render: (_v, p) => <PermCell on={p.can_break_glass} />,
          },
          rowLimitColumn(maxRowsPerQuery, t),
          ...bytesCapColumns(dbType, t),
          {
            title: t('datasources.settings.perm_col_schemas'),
            render: (_v, p) => (
              <span className="mono u-text-xs">
                {p.allowed_schemas ? p.allowed_schemas.join(', ') : <span className="muted">all</span>}
              </span>
            ),
          },
          {
            title: t('datasources.settings.perm_col_restricted_columns'),
            render: (_v, p) => {
              const cols = p.restricted_columns ?? [];
              if (cols.length === 0) {
                return <span className="muted">{t('datasources.settings.perm_no_restrictions')}</span>;
              }
              return (
                <Tooltip title={cols.join(', ')}>
                  <span className="u-text-xs">
                    {t('datasources.settings.perm_restricted_count', { count: cols.length })}
                  </span>
                </Tooltip>
              );
            },
          },
          {
            title: t('datasources.settings.perm_col_denied_columns'),
            render: (_v, p) => <DeniedColumnsCell columns={p.denied_columns} />,
          },
          {
            title: t('datasources.settings.perm_col_denied_tables'),
            render: (_v, p) => (
              <DeniedTablesCell schemas={p.denied_schemas} tables={p.denied_tables} />
            ),
          },
          {
            title: t('datasources.settings.perm_col_denied_shapes'),
            render: (_v, p) => <DeniedShapesCell shapes={p.denied_shapes} />,
          },
          {
            title: t('datasources.settings.perm_col_expires'),
            width: 170,
            render: (_v, p) => {
              if (!p.expires_at) {
                return (
                  <span className="muted u-text-xs">
                    {t('datasources.settings.perm_never_expires')}
                  </span>
                );
              }
              const ms = remainingTtlMs(p.expires_at);
              return (
                <span className="muted u-text-xs">
                  {fmtDate(p.expires_at)}
                  {ms !== null && (
                    <StatusTag tone={ms > 0 ? 'success' : 'neutral'} className="u-ml-2">
                      {ms > 0
                        ? t('access.ttl.remaining', { value: formatDurationCompact(ms) })
                        : t('access.ttl.expired')}
                    </StatusTag>
                  )}
                </span>
              );
            },
          },
          {
            title: t('datasources.settings.perm_col_actions'),
            width: 100,
            align: 'right',
            render: (_v, p) => (
              <Button
                size="small"
                danger
                onClick={() => onRevoke(p)}
                disabled={revokeMutation.isPending}
              >
                {t('datasources.settings.perm_revoke')}
              </Button>
            ),
          },
        ]}
      />
      {(groupPermissions.length > 0 || groupPermissionsQuery.isPending || groupFailure) && (
        <>
          <div className="u-fw-600" style={{ margin: '28px 0 12px' }}>
            {t('datasources.settings.group_permissions_title')}
          </div>
          <DataTable<DatasourceGroupPermission>
            rowKey="id"
            size="middle"
            skeleton={groupPermissionsQuery.isPending}
            failure={groupFailure}
            errorTitle={t('datasources.settings.group_permissions_load_error')}
            dataSource={groupPermissions}
            pagination={false}
            scroll={{ x: 'max-content' }}
            columns={[
              {
                title: t('datasources.settings.perm_col_group'),
                dataIndex: 'group_name',
                render: (_v, p) => (
                  <div className="u-flex u-items-center u-gap-2">
                    <Tag icon={<TeamOutlined />} color="blue">
                      {t('datasources.settings.perm_group_tag')}
                    </Tag>
                    <div>
                      <div className="u-text-sm">{p.group_name}</div>
                      <div className="muted u-text-2xs">
                        {t('datasources.settings.perm_member_count', { count: p.member_count })}
                      </div>
                    </div>
                  </div>
                ),
              },
              {
                title: t('datasources.settings.perm_col_read'),
                width: 70,
                align: 'center',
                render: (_v, p) => <PermCell on={p.can_read} />,
              },
              {
                title: t('datasources.settings.perm_col_write'),
                width: 70,
                align: 'center',
                render: (_v, p) => <PermCell on={p.can_write} />,
              },
              {
                title: t('datasources.settings.perm_col_ddl'),
                width: 70,
                align: 'center',
                render: (_v, p) => <PermCell on={p.can_ddl} />,
              },
              {
                title: t('datasources.settings.perm_col_break_glass'),
                width: 90,
                align: 'center',
                render: (_v, p) => <PermCell on={p.can_break_glass} />,
              },
              rowLimitColumn(maxRowsPerQuery, t),
              ...bytesCapColumns(dbType, t),
              {
                title: t('datasources.settings.perm_col_schemas'),
                render: (_v, p) => (
                  <span className="mono u-text-xs">
                    {p.allowed_schemas ? (
                      p.allowed_schemas.join(', ')
                    ) : (
                      <span className="muted">all</span>
                    )}
                  </span>
                ),
              },
              {
                title: t('datasources.settings.perm_col_denied_columns'),
                render: (_v, p) => <DeniedColumnsCell columns={p.denied_columns} />,
              },
              {
                title: t('datasources.settings.perm_col_denied_tables'),
                render: (_v, p) => (
                  <DeniedTablesCell schemas={p.denied_schemas} tables={p.denied_tables} />
                ),
              },
              {
                title: t('datasources.settings.perm_col_denied_shapes'),
                render: (_v, p) => <DeniedShapesCell shapes={p.denied_shapes} />,
              },
              {
                title: t('datasources.settings.perm_col_expires'),
                width: 170,
                render: (_v, p) =>
                  p.expires_at ? (
                    <span className="muted u-text-xs">
                      {fmtDate(p.expires_at)}
                    </span>
                  ) : (
                    <span className="muted u-text-xs">
                      {t('datasources.settings.perm_never_expires')}
                    </span>
                  ),
              },
              {
                title: t('datasources.settings.perm_col_actions'),
                width: 100,
                align: 'right',
                render: (_v, p) => (
                  <Button
                    size="small"
                    danger
                    onClick={() => onRevokeGroup(p)}
                    disabled={revokeGroupMutation.isPending}
                  >
                    {t('datasources.settings.perm_revoke')}
                  </Button>
                ),
              },
            ]}
          />
        </>
      )}
    </div>
  );
}

function DeniedColumnsCell({ columns }: { columns: string[] | null | undefined }) {
  const { t } = useTranslation();
  const cols = columns ?? [];
  if (cols.length === 0) {
    return <span className="muted">{t('datasources.settings.perm_no_denied')}</span>;
  }
  return (
    <Tooltip title={cols.join(', ')}>
      <StatusTag tone="danger" className="u-text-xs">
        {t('datasources.settings.perm_denied_count', { count: cols.length })}
      </StatusTag>
    </Tooltip>
  );
}

function DeniedTablesCell({
  schemas,
  tables,
}: {
  schemas: string[] | null | undefined;
  tables: string[] | null | undefined;
}) {
  const { t } = useTranslation();
  const entries = deniedTableEntries(schemas, tables);
  if (entries.length === 0) {
    return <span className="muted">{t('datasources.settings.perm_no_denied')}</span>;
  }
  return (
    <Tooltip title={entries.join(', ')}>
      <StatusTag tone="danger" className="u-text-xs">
        {t('datasources.settings.perm_denied_tables_count', { count: entries.length })}
      </StatusTag>
    </Tooltip>
  );
}

function DeniedShapesCell({ shapes }: { shapes: QueryShape[] | null | undefined }) {
  const { t } = useTranslation();
  const entries = shapes ?? [];
  if (entries.length === 0) {
    return <span className="muted">{t('datasources.settings.perm_no_denied')}</span>;
  }
  return (
    <Tooltip title={entries.map((shape) => queryShapeLabel(t, shape)).join(', ')}>
      <StatusTag tone="danger" className="u-text-xs">
        {t('datasources.settings.perm_denied_shapes_count', { count: entries.length })}
      </StatusTag>
    </Tooltip>
  );
}

function PermCell({ on }: { on: boolean }) {
  return on ? (
    <span
      className="u-inline-flex u-fg-success u-items-center u-justify-center u-rounded-sm" style={{ width: 20, height: 20, background: 'var(--risk-low-bg)' }}
    >
      <CheckOutlined className="u-text-xs" />
    </span>
  ) : (
    <span
      className="u-inline-block" style={{ width: 12, height: 2, background: 'var(--border-strong)', borderRadius: 1 }}
    />
  );
}
