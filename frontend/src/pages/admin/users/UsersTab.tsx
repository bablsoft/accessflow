import { useCallback, useEffect, useMemo, useState } from 'react';
import { App, Button, Dropdown, Form, Input, Modal, Select, Skeleton, Switch } from 'antd';
import {
  DashboardOutlined,
  DeleteOutlined,
  EditOutlined,
  RobotOutlined,
  SafetyCertificateOutlined,
  MoreOutlined,
  PlusOutlined,
  SearchOutlined,
} from '@ant-design/icons';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { DataTable, FilterBar, FilterInput } from '@/components/layout';
import { useNavigate } from 'react-router-dom';
import { EmptyState } from '@/components/common/EmptyState';
import { Avatar } from '@/components/common/Avatar';
import { RolePill } from '@/components/common/RolePill';
import { Pill } from '@/components/common/Pill';
import { PrincipalTypeTag } from '@/components/common/PrincipalTypeTag';
import { UserDataBudgetDrawer } from '@/components/admin/UserDataBudgetDrawer';
import { UserEffectiveAccessDrawer } from '@/components/admin/UserEffectiveAccessDrawer';
import { usePermission } from '@/utils/permissions';
import { deactivateUser, getUserAttributes, listUsers, updateUser, userKeys } from '@/api/admin';
import { listRoles, roleKeys } from '@/api/roles';
import { adminErrorMessage } from '@/utils/apiErrors';
import { authProviderLabel, enumOptions } from '@/utils/enumLabels';
import { roleSelectOptions, type RoleOption } from '@/utils/roleOptions';
import { pageParam, textParam } from '@/utils/listUrlParams';
import { showApiError } from '@/utils/showApiError';
import { useLastPageFallback } from '@/hooks/useLastPageFallback';
import { isListLink, useListUrlState } from '@/hooks/useListUrlState';
import { usePresetKey } from '@/hooks/usePresetKey';
import { fmtDate, timeAgo } from '@/utils/dateFormat';
import { userDisplay } from '@/utils/userDisplay';
import type { AuthProvider, PrincipalType, RoleSummary, UpdateUserInput, User } from '@/types/api';

const AUTH_PROVIDER_VALUES: readonly AuthProvider[] = [
  'LOCAL',
  'SAML',
  'OAUTH2',
  'SCIM',
] as const;

/** Display name of a user's role — custom-role users carry it in role_name (AF-522). */
function roleNameOf(u: Pick<User, 'role' | 'role_name'>): string | null {
  return u.role_name ?? u.role;
}

interface EditFormValues {
  role_id: string;
  active: boolean;
  display_name?: string;
  attributes?: { key: string; value: string }[];
}

const PAGE_SIZE = 20;
/** The longest `q` that `GET /admin/users` takes. */
const MAX_SEARCH_LENGTH = 100;

const URL_PARAMS = { q: textParam(MAX_SEARCH_LENGTH), page: pageParam() };
const isSearchLink = isListLink('q');

/** The default tab of `/admin/users`: people and service accounts. */
export function UsersTab() {
  const { t } = useTranslation();
  const { message, modal } = App.useApp();
  const queryClient = useQueryClient();

  const { values, set } = useListUrlState(URL_PARAMS);
  const { q, page } = values;
  const setPage = useCallback((next: number) => set({ page: next }), [set]);
  const [roleFilter, setRoleFilter] = useState<'all' | string>('all');
  const [providerFilter, setProviderFilter] = useState<'all' | AuthProvider>('all');
  // Service accounts are listed alongside people by default, badged (#875); the filter is
  // server-side because a service account can sit on any page.
  const [principalFilter, setPrincipalFilter] = useState<'all' | PrincipalType>('all');
  // A link to one person (search, #1479) must find them whatever was filtered here before.
  const { key: linkKey } = usePresetKey(isSearchLink);
  const [appliedLink, setAppliedLink] = useState(linkKey);
  if (linkKey !== appliedLink) {
    setAppliedLink(linkKey);
    setRoleFilter('all');
    setProviderFilter('all');
    setPrincipalFilter('all');
  }
  const narrowed =
    !!q || roleFilter !== 'all' || providerFilter !== 'all' || principalFilter !== 'all';
  const navigate = useNavigate();
  const [editing, setEditing] = useState<User | null>(null);
  const [usageOf, setUsageOf] = useState<User | null>(null);
  const [accessOf, setAccessOf] = useState<User | null>(null);
  const canExplainAccess = usePermission('DATASOURCE_PERMISSION_MANAGE');

  const filters = useMemo(
    () => ({
      page,
      size: PAGE_SIZE,
      sort: 'email,asc' as const,
      ...(q ? { q } : {}),
      ...(principalFilter === 'all' ? {} : { principal_type: principalFilter }),
    }),
    [page, q, principalFilter],
  );
  const usersQuery = useQuery({
    queryKey: userKeys.list(filters),
    queryFn: () => listUsers(filters),
  });
  const pastEnd = useLastPageFallback(page, usersQuery.data?.total_pages, setPage);

  const rolesQuery = useQuery({
    queryKey: roleKeys.lists(),
    queryFn: listRoles,
  });
  const roles = useMemo(() => rolesQuery.data ?? [], [rolesQuery.data]);
  const roleIdOptions = useMemo(() => roleSelectOptions(roles, t, 'id'), [roles, t]);
  const roleNameOptions = useMemo(() => roleSelectOptions(roles, t, 'name'), [roles, t]);

  const updateMutation = useMutation({
    mutationFn: (vars: { id: string; payload: UpdateUserInput }) =>
      updateUser(vars.id, vars.payload),
    onSuccess: () => {
      void queryClient.invalidateQueries({ queryKey: userKeys.all });
      message.success(t('admin.users.update_success'));
      setEditing(null);
    },
    onError: (err) => showApiError(message, err, adminErrorMessage),
  });

  const deactivateMutation = useMutation({
    mutationFn: (id: string) => deactivateUser(id),
    onSuccess: () => {
      void queryClient.invalidateQueries({ queryKey: userKeys.all });
      message.success(t('admin.users.deactivate_success'));
    },
    onError: (err) => showApiError(message, err, adminErrorMessage),
  });

  // `GET /admin/users` filters by text and principal; role and provider narrow the loaded page here.
  const filtered = useMemo(() => {
    const all = usersQuery.data?.content ?? [];
    return all.filter((u) => {
      if (roleFilter !== 'all' && roleNameOf(u) !== roleFilter) return false;
      if (providerFilter !== 'all' && u.auth_provider !== providerFilter) return false;
      return true;
    });
  }, [usersQuery.data, roleFilter, providerFilter]);

  const onConfirmDeactivate = (user: User) =>
    modal.confirm({
      title: t('admin.users.deactivate_confirm_title'),
      content: t('admin.users.deactivate_confirm_body', { email: user.email }),
      okType: 'danger',
      okText: t('admin.users.deactivate_action'),
      cancelText: t('common.cancel'),
      onOk: () => deactivateMutation.mutateAsync(user.id),
    });

  return (
    <>
      <FilterBar>
        <FilterInput
          prefix={<SearchOutlined className="u-fg-faint" />}
          placeholder={t('admin.users.search_placeholder')}
          aria-label={t('admin.users.search_placeholder')}
          maxLength={MAX_SEARCH_LENGTH}
          value={q}
          onCommit={(next) => set({ q: next })}
          className="u-w-xl"
        />
        <Select
          value={roleFilter}
          onChange={setRoleFilter}
          className="u-w-sm"
          loading={rolesQuery.isLoading}
          options={[
            { value: 'all', label: t('admin.users.filter_all_roles') },
            ...roleNameOptions,
          ]}
        />
        <Select
          value={providerFilter}
          onChange={setProviderFilter}
          className="u-w-sm"
          options={[
            { value: 'all', label: t('admin.users.filter_all_providers') },
            ...enumOptions(AUTH_PROVIDER_VALUES, authProviderLabel, t),
          ]}
        />
        <Select<'all' | PrincipalType>
          aria-label={t('admin.users.filter_all_principals')}
          value={principalFilter}
          onChange={(value) => {
            setPrincipalFilter(value);
            setPage(0);
          }}
          style={{ width: 220 }}
          options={[
            { value: 'all', label: t('admin.users.filter_all_principals') },
            { value: 'HUMAN', label: t('admin.users.filter_principal_humans') },
            { value: 'SERVICE_ACCOUNT', label: t('admin.users.filter_principal_service_accounts') },
          ]}
        />
        {usersQuery.data && (
          <FilterBar.Count>
            {t(q ? 'admin.users.subtitle_matches' : 'admin.users.subtitle_count', {
              count: usersQuery.data.total_elements,
            })}
          </FilterBar.Count>
        )}
      </FilterBar>
      {usersQuery.isLoading || pastEnd ? (
        <Skeleton active paragraph={{ rows: 6 }} className="u-p-6" />
      ) : usersQuery.isError ? (
        <EmptyState
          title={t('admin.users.load_error')}
          description={adminErrorMessage(usersQuery.error)}
        />
      ) : filtered.length === 0 ? (
        <EmptyState
          title={t('admin.users.title')}
          description={t(narrowed ? 'admin.users.empty_filtered' : 'admin.users.empty')}
        />
      ) : (
        <DataTable<User>
          rowKey="id"
          size="middle"
          dataSource={filtered}
          scroll={{ x: 'max-content' }}
          pagination={{
            pageSize: PAGE_SIZE,
            current: page + 1,
            total: usersQuery.data?.total_elements ?? 0,
            onChange: (p) => setPage(p - 1),
          }}
          columns={[
            {
              title: t('admin.users.col_user'),
              render: (_v, u) => {
                const label = userDisplay(u.display_name, u.email);
                return (
                  <div className="u-flex u-items-center u-gap-2">
                    <Avatar name={label} size={28} />
                    <div>
                      <div className="u-text-sm u-flex u-items-center u-gap-2">
                        {label}
                        <PrincipalTypeTag principalType={u.principal_type} />
                      </div>
                      <div className="mono muted u-text-2xs">
                        {u.email}
                      </div>
                    </div>
                  </div>
                );
              },
            },
            {
              title: t('admin.users.col_role'),
              key: 'role',
              width: 110,
              render: (_v, u) => {
                const name = roleNameOf(u);
                return name ? <RolePill role={name} size="sm" /> : <span className="muted">—</span>;
              },
            },
            {
              title: t('admin.users.col_auth'),
              dataIndex: 'auth_provider',
              width: 110,
              render: (v: AuthProvider) => (
                <span className="mono u-text-2xs">
                  {authProviderLabel(t, v)}
                </span>
              ),
            },
            {
              title: t('admin.users.col_status'),
              dataIndex: 'active',
              width: 90,
              render: (v) =>
                v ? (
                  <Pill
                    fg="var(--risk-low)"
                    bg="var(--risk-low-bg)"
                    border="var(--risk-low-border)"
                    withDot
                    size="sm"
                  >
                    {t('admin.users.status_active')}
                  </Pill>
                ) : (
                  <Pill
                    fg="var(--fg-muted)"
                    bg="var(--status-neutral-bg)"
                    border="var(--status-neutral-border)"
                    withDot
                    size="sm"
                  >
                    {t('admin.users.status_inactive')}
                  </Pill>
                ),
            },
            {
              title: t('admin.users.col_last_login'),
              dataIndex: 'last_login_at',
              width: 140,
              render: (v: string | null) =>
                v ? <span className="muted">{timeAgo(v)}</span> : <span className="muted">—</span>,
            },
            {
              title: t('admin.users.col_created'),
              dataIndex: 'created_at',
              width: 140,
              render: (v) => <span className="muted">{fmtDate(v).split(',')[0]}</span>,
            },
            {
              title: t('admin.users.col_actions'),
              width: 60,
              render: (_v, u) => (
                <Dropdown
                  menu={{
                    items: [
                      // A service account's identity lives on its own page: the users
                      // endpoint does not know about bootstrap-declared fields (#875).
                      ...(u.principal_type === 'SERVICE_ACCOUNT'
                        ? [
                            {
                              key: 'service-account',
                              icon: <RobotOutlined />,
                              label: t('admin.users.service_account_hint'),
                              onClick: () => navigate(`/admin/service-accounts/${u.id}`),
                            },
                          ]
                        : [
                            {
                              key: 'edit',
                              icon: <EditOutlined />,
                              label: t('common.edit'),
                              onClick: () => setEditing(u),
                            },
                          ]),
                      {
                        key: 'data-usage',
                        icon: <DashboardOutlined />,
                        label: t('dataBudgets.usage.action'),
                        onClick: () => setUsageOf(u),
                      },
                      ...(canExplainAccess
                        ? [
                            {
                              key: 'effective-access',
                              icon: <SafetyCertificateOutlined />,
                              label: t('access.explorer.action'),
                              onClick: () => setAccessOf(u),
                            },
                          ]
                        : []),
                      // DELETE /admin/users/{id} refuses a service account (#1130); it is
                      // deactivated from its own page.
                      ...(u.principal_type === 'SERVICE_ACCOUNT'
                        ? []
                        : [
                            {
                              key: 'deactivate',
                              icon: <DeleteOutlined />,
                              danger: true,
                              label: t('admin.users.deactivate_action'),
                              disabled: !u.active,
                              onClick: () => onConfirmDeactivate(u),
                            },
                          ]),
                    ],
                  }}
                  trigger={['click']}
                >
                  <Button size="small" type="text" icon={<MoreOutlined />} aria-label={t('common.edit')} />
                </Dropdown>
              ),
            },
          ]}
        />
      )}

      <UserDataBudgetDrawer user={usageOf} onClose={() => setUsageOf(null)} />
      <UserEffectiveAccessDrawer user={accessOf} onClose={() => setAccessOf(null)} />

      <EditUserModal
        user={editing}
        onClose={() => setEditing(null)}
        onSubmit={(values) =>
          editing &&
          updateMutation.mutate({
            id: editing.id,
            payload: values,
          })
        }
        loading={updateMutation.isPending}
        roleOptions={roleIdOptions}
        rolesLoading={rolesQuery.isLoading}
        roles={roles}
      />
    </>
  );
}

function EditUserModal({
  user,
  onClose,
  onSubmit,
  loading,
  roleOptions,
  rolesLoading,
  roles,
}: {
  user: User | null;
  onClose: () => void;
  onSubmit: (values: UpdateUserInput) => void;
  loading: boolean;
  roleOptions: RoleOption[];
  rolesLoading: boolean;
  roles: RoleSummary[];
}) {
  const { t } = useTranslation();
  const [form] = Form.useForm<EditFormValues>();
  const attributesQuery = useQuery({
    queryKey: ['user-attributes', user?.id ?? 'none'],
    queryFn: () => getUserAttributes(user!.id),
    enabled: !!user,
  });
  useEffect(() => {
    if (!user) return;
    form.setFieldsValue({
      role_id:
        user.role_id ?? roles.find((r) => r.name === (user.role_name ?? user.role))?.id,
      active: user.active,
      display_name: user.display_name,
      attributes: Object.entries(attributesQuery.data ?? {}).map(([key, value]) => ({
        key,
        value,
      })),
    });
  }, [user, attributesQuery.data, form, roles]);

  return (
    <Modal
      open={!!user}
      title={user ? t('admin.users.edit_modal_title', { email: user.email }) : ''}
      onCancel={onClose}
      onOk={() => form.submit()}
      okText={t('admin.users.save_update')}
      cancelText={t('common.cancel')}
      confirmLoading={loading}
      destroyOnHidden
    >
      <Form<EditFormValues>
        form={form}
        layout="vertical"
        onFinish={(values) => {
          const attributes: Record<string, string> = {};
          for (const row of values.attributes ?? []) {
            const key = row?.key?.trim();
            if (key) attributes[key] = (row.value ?? '').trim();
          }
          onSubmit({
            role_id: values.role_id,
            active: values.active,
            display_name: values.display_name?.trim() || null,
            attributes,
          });
        }}
      >
        <Form.Item
          name="display_name"
          label={t('admin.users.label_display_name')}
          rules={[{ max: 255 }]}
        >
          <Input maxLength={255} />
        </Form.Item>
        <Form.Item name="role_id" label={t('admin.users.label_role')} rules={[{ required: true }]}>
          <Select options={roleOptions} loading={rolesLoading} />
        </Form.Item>
        <Form.Item name="active" label={t('admin.users.label_active')} valuePropName="checked">
          <Switch />
        </Form.Item>
        <Form.Item
          label={t('admin.users.label_attributes')}
          tooltip={t('admin.users.attributes_hint')}
        >
          <Form.List name="attributes">
            {(fields, { add, remove }) => (
              <>
                {fields.map((field) => (
                  <div key={field.key} className="u-flex u-gap-2 u-mb-2">
                    <Form.Item
                      name={[field.name, 'key']}
                      noStyle
                      rules={[{ max: 128 }]}
                    >
                      <Input placeholder={t('admin.users.attribute_key')} />
                    </Form.Item>
                    <Form.Item
                      name={[field.name, 'value']}
                      noStyle
                      rules={[{ max: 512 }]}
                    >
                      <Input placeholder={t('admin.users.attribute_value')} />
                    </Form.Item>
                    <Button
                      type="text"
                      danger
                      icon={<DeleteOutlined />}
                      aria-label={t('admin.users.attribute_remove')}
                      onClick={() => remove(field.name)}
                    />
                  </div>
                ))}
                <Button
                  type="dashed"
                  icon={<PlusOutlined />}
                  onClick={() => add({ key: '', value: '' })}
                  disabled={fields.length >= 50}
                  block
                >
                  {t('admin.users.attribute_add')}
                </Button>
              </>
            )}
          </Form.List>
        </Form.Item>
      </Form>
    </Modal>
  );
}
