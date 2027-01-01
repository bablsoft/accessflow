import { useEffect, useMemo, useState } from 'react';
import { App, Button, DatePicker, Form, Modal, Segmented, Select, Switch, Tag } from 'antd';
import { TeamOutlined } from '@ant-design/icons';
import dayjs, { type Dayjs } from 'dayjs';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { DataTable } from '@/components/layout';
import { useLoadFailure } from '@/hooks/useLoadFailure';
import {
  apiConnectorKeys,
  grantApiConnectorGroupPermission,
  grantApiConnectorPermission,
  listApiConnectorGroupPermissions,
  listApiConnectorPermissions,
  listApiOperations,
  revokeApiConnectorGroupPermission,
  revokeApiConnectorPermission,
  updateApiConnectorGroupPermission,
  updateApiConnectorPermission,
} from '@/api/apiConnectors';
import { listUserOptions, userKeys } from '@/api/admin';
import { groupKeys, listGroupOptions } from '@/api/groups';
import { apiErrorMessage } from '@/utils/apiErrors';
import { showApiError } from '@/utils/showApiError';
import type {
  ApiConnectorGroupPermission,
  ApiConnectorPermission,
  ApiOperation,
  UserOption,
} from '@/types/api';
import { userSelectOptions } from '@/utils/userOptions';
import { renderUserOption } from '@/components/common/renderUserOption';

type GrantTarget = 'user' | 'group';

interface PermissionCapabilityValues {
  can_read: boolean;
  can_write: boolean;
  can_break_glass: boolean;
  can_override_variables: boolean;
  expires_at?: Dayjs | null;
  allowed_operations?: string[];
  restricted_response_fields?: string[];
}

/** Capability fields shared by the grant form and the edit modal. */
function PermissionCapabilityFields({ operations }: { operations: ApiOperation[] }) {
  const { t } = useTranslation();
  return (
    <>
      <Form.Item name="can_read" label={t('apiGov.settings.canRead')} valuePropName="checked">
        <Switch size="small" />
      </Form.Item>
      <Form.Item name="can_write" label={t('apiGov.settings.canWrite')} valuePropName="checked">
        <Switch size="small" />
      </Form.Item>
      <Form.Item name="can_break_glass" label={t('apiGov.settings.canBreakGlass')} valuePropName="checked">
        <Switch size="small" />
      </Form.Item>
      <Form.Item
        name="can_override_variables"
        label={t('apiGov.settings.canOverrideVariables')}
        tooltip={t('apiGov.settings.canOverrideVariablesHint')}
        valuePropName="checked"
      >
        <Switch size="small" />
      </Form.Item>
      <Form.Item name="expires_at" label={t('apiGov.settings.expiresAt')}>
        <DatePicker showTime className="u-w-full" />
      </Form.Item>
      <Form.Item name="allowed_operations" label={t('apiGov.settings.allowedOperations')}>
        <Select<string[]>
          mode="multiple"
          allowClear
          showSearch={{ optionFilterProp: 'label' }}
          placeholder={t('apiGov.settings.allowedOperationsPlaceholder')}
          options={operations.map((op) => ({
            value: op.operation_id,
            label: `${op.verb} ${op.path}`,
          }))}
        />
      </Form.Item>
      <Form.Item name="restricted_response_fields" label={t('apiGov.settings.restrictedResponseFields')}>
        <Select<string[]>
          mode="tags"
          allowClear
          tokenSeparators={[',']}
          placeholder={t('apiGov.settings.restrictedResponseFieldsPlaceholder')}
        />
      </Form.Item>
    </>
  );
}

type EditTarget =
  | { kind: 'user'; permission: ApiConnectorPermission }
  | { kind: 'group'; permission: ApiConnectorGroupPermission };

function EditPermissionModal({
  connectorId,
  target,
  operations,
  onClose,
}: {
  connectorId: string;
  target: EditTarget | null;
  operations: ApiOperation[];
  onClose: () => void;
}) {
  const { t } = useTranslation();
  const { message } = App.useApp();
  const queryClient = useQueryClient();
  const [form] = Form.useForm<PermissionCapabilityValues>();

  useEffect(() => {
    if (!target) return;
    const { permission } = target;
    form.setFieldsValue({
      can_read: permission.can_read,
      can_write: permission.can_write,
      can_break_glass: permission.can_break_glass,
      can_override_variables: permission.can_override_variables,
      expires_at: permission.expires_at ? dayjs(permission.expires_at) : null,
      allowed_operations: permission.allowed_operations,
      restricted_response_fields: permission.restricted_response_fields,
    });
  }, [target, form]);

  const updateMutation = useMutation<
    ApiConnectorPermission | ApiConnectorGroupPermission,
    Error,
    PermissionCapabilityValues
  >({
    mutationFn: (values: PermissionCapabilityValues) => {
      const payload = {
        can_read: values.can_read,
        can_write: values.can_write,
        can_break_glass: values.can_break_glass,
        can_override_variables: values.can_override_variables,
        expires_at: values.expires_at ? values.expires_at.toISOString() : null,
        allowed_operations: values.allowed_operations ?? [],
        restricted_response_fields: values.restricted_response_fields ?? [],
      };
      if (target!.kind === 'group') {
        return updateApiConnectorGroupPermission(connectorId, target!.permission.id, payload);
      }
      return updateApiConnectorPermission(connectorId, target!.permission.id, payload);
    },
    onSuccess: () => {
      message.success(t('apiGov.settings.updated'));
      queryClient.invalidateQueries({
        queryKey:
          target!.kind === 'group'
            ? apiConnectorKeys.groupPermissions(connectorId)
            : apiConnectorKeys.permissions(connectorId),
      });
      onClose();
    },
    onError: (err) => showApiError(message, err, (e) => apiErrorMessage(e, () => t('apiGov.error'))),
  });

  let title = '';
  if (target?.kind === 'group') {
    title = t('apiGov.settings.editGroupPermission', { group: target.permission.group_name });
  } else if (target?.kind === 'user') {
    const p = target.permission;
    const subject = p.user_display_name
      ? `${p.user_display_name} (${p.user_email ?? p.user_id})`
      : p.user_email ?? p.user_id;
    title = t('apiGov.settings.editPermission', { user: subject });
  }

  return (
    <Modal
      open={!!target}
      title={title}
      onCancel={onClose}
      onOk={() => form.submit()}
      okText={t('apiGov.settings.save')}
      confirmLoading={updateMutation.isPending}
      destroyOnHidden
    >
      <Form form={form} layout="vertical" onFinish={(values) => updateMutation.mutate(values)}>
        <PermissionCapabilityFields operations={operations} />
      </Form>
    </Modal>
  );
}

type GrantFormValues = PermissionCapabilityValues & {
  target: GrantTarget;
  user_id?: string;
  group_id?: string;
};

export function ApiConnectorPermissionsTab({ connectorId }: { connectorId: string }) {
  const { t } = useTranslation();
  const { message } = App.useApp();
  const queryClient = useQueryClient();
  const [form] = Form.useForm<GrantFormValues>();
  const target: GrantTarget = Form.useWatch('target', form) ?? 'user';
  const [editing, setEditing] = useState<EditTarget | null>(null);
  const permsQuery = useQuery({
    queryKey: apiConnectorKeys.permissions(connectorId),
    queryFn: () => listApiConnectorPermissions(connectorId),
  });
  const failure = useLoadFailure(permsQuery);
  const groupPermsQuery = useQuery({
    queryKey: apiConnectorKeys.groupPermissions(connectorId),
    queryFn: () => listApiConnectorGroupPermissions(connectorId),
  });
  const groupFailure = useLoadFailure(groupPermsQuery);
  const operationsQuery = useQuery({
    queryKey: apiConnectorKeys.operations(connectorId),
    queryFn: () => listApiOperations(connectorId),
  });
  const operations = operationsQuery.data ?? [];
  const usersQuery = useQuery({
    queryKey: userKeys.options(),
    queryFn: listUserOptions,
  });
  const groupsQuery = useQuery({
    queryKey: groupKeys.options(),
    queryFn: listGroupOptions,
  });
  const taken = useMemo(
    () => new Set((permsQuery.data ?? []).map((p) => p.user_id)),
    [permsQuery.data],
  );
  const eligible: UserOption[] = useMemo(
    () => (usersQuery.data ?? []).filter((u) => !taken.has(u.id)),
    [usersQuery.data, taken],
  );
  const takenGroups = useMemo(
    () => new Set((groupPermsQuery.data ?? []).map((p) => p.group_id)),
    [groupPermsQuery.data],
  );
  const eligibleGroups = useMemo(
    () => (groupsQuery.data ?? []).filter((g) => !takenGroups.has(g.id)),
    [groupsQuery.data, takenGroups],
  );
  const invalidate = () =>
    queryClient.invalidateQueries({ queryKey: apiConnectorKeys.permissions(connectorId) });
  const invalidateGroups = () =>
    queryClient.invalidateQueries({ queryKey: apiConnectorKeys.groupPermissions(connectorId) });
  const grantMutation = useMutation<
    ApiConnectorPermission | ApiConnectorGroupPermission,
    Error,
    GrantFormValues
  >({
    mutationFn: (values: GrantFormValues) => {
      const shared = {
        can_read: values.can_read,
        can_write: values.can_write,
        can_break_glass: values.can_break_glass,
        can_override_variables: values.can_override_variables,
        expires_at: values.expires_at ? values.expires_at.toISOString() : null,
        allowed_operations: values.allowed_operations ?? [],
        restricted_response_fields: values.restricted_response_fields ?? [],
      };
      if (values.target === 'group') {
        return grantApiConnectorGroupPermission(connectorId, {
          group_id: values.group_id!,
          ...shared,
        });
      }
      return grantApiConnectorPermission(connectorId, { user_id: values.user_id!, ...shared });
    },
    onSuccess: (_data, values) => {
      message.success(t('apiGov.settings.granted'));
      form.resetFields();
      if (values.target === 'group') invalidateGroups();
      else invalidate();
    },
    onError: (err) => showApiError(message, err, (e) => apiErrorMessage(e, () => t('apiGov.error'))),
  });
  const revokeMutation = useMutation({
    mutationFn: (permissionId: string) => revokeApiConnectorPermission(connectorId, permissionId),
    onSuccess: () => {
      message.success(t('apiGov.settings.revoked'));
      invalidate();
    },
    onError: (err) => showApiError(message, err, (e) => apiErrorMessage(e, () => t('apiGov.error'))),
  });
  const revokeGroupMutation = useMutation({
    mutationFn: (permissionId: string) =>
      revokeApiConnectorGroupPermission(connectorId, permissionId),
    onSuccess: () => {
      message.success(t('apiGov.settings.revoked'));
      invalidateGroups();
    },
    onError: (err) => showApiError(message, err, (e) => apiErrorMessage(e, () => t('apiGov.error'))),
  });
  const groupPerms = groupPermsQuery.data ?? [];
  return (
    <div className="u-flex u-col u-gap-4 u-max-w-form">
      <Form
        form={form}
        layout="vertical"
        initialValues={{
          target: 'user',
          can_read: true,
          can_write: false,
          can_break_glass: false,
          can_override_variables: false,
        }}
        onFinish={(values) => grantMutation.mutate(values)}
      >
        <Form.Item name="target" label={t('apiGov.settings.grantTarget')}>
          <Segmented<GrantTarget>
            options={[
              { value: 'user', label: t('apiGov.settings.grantTargetUser') },
              { value: 'group', label: t('apiGov.settings.grantTargetGroup') },
            ]}
          />
        </Form.Item>
        {target === 'group' ? (
          <Form.Item
            name="group_id"
            label={t('apiGov.settings.group')}
            rules={[{ required: true, message: t('apiGov.settings.groupRequired') }]}
          >
            <Select<string>
              showSearch={{ optionFilterProp: 'label' }}
              placeholder={t('apiGov.settings.groupPlaceholder')}
              style={{ maxWidth: 360 }}
              loading={groupsQuery.isLoading}
              notFoundContent={
                groupsQuery.isLoading
                  ? t('apiGov.settings.userLoading')
                  : t('apiGov.settings.groupEmpty')
              }
              options={eligibleGroups.map((g) => ({ value: g.id, label: g.name }))}
            />
          </Form.Item>
        ) : (
          <Form.Item
            name="user_id"
            label={t('apiGov.settings.user')}
            rules={[{ required: true, message: t('apiGov.settings.userRequired') }]}
          >
            <Select<string>
              showSearch={{ optionFilterProp: 'label' }}
              placeholder={t('apiGov.settings.userPlaceholder')}
              style={{ maxWidth: 360 }}
              loading={usersQuery.isLoading}
              notFoundContent={
                usersQuery.isLoading
                  ? t('apiGov.settings.userLoading')
                  : t('apiGov.settings.userEmpty')
              }
              options={userSelectOptions(eligible)}
              optionRender={renderUserOption}
            />
          </Form.Item>
        )}
        <PermissionCapabilityFields operations={operations} />
        <Button type="primary" htmlType="submit" loading={grantMutation.isPending}>
          {target === 'group' ? t('apiGov.settings.grantGroup') : t('apiGov.settings.grant')}
        </Button>
      </Form>
      <DataTable<ApiConnectorPermission>
        rowKey="id"
        size="small"
        pagination={false}
        skeleton={permsQuery.isPending}
        failure={failure}
        errorTitle={t('apiGov.settings.permissionsLoadError')}
        dataSource={permsQuery.data ?? []}
        emptyTitle={t('apiGov.settings.noPermissions')}
        emptyDescription={t('apiGov.settings.noPermissionsDescription')}
        columns={[
          { title: t('apiGov.settings.user'), dataIndex: 'user_email', render: (e: string | null, r: ApiConnectorPermission) => e ?? r.user_id },
          { title: t('apiGov.settings.canRead'), dataIndex: 'can_read', render: (v: boolean) => (v ? '✓' : '—') },
          { title: t('apiGov.settings.canWrite'), dataIndex: 'can_write', render: (v: boolean) => (v ? '✓' : '—') },
          { title: t('apiGov.settings.canBreakGlass'), dataIndex: 'can_break_glass', render: (v: boolean) => (v ? '✓' : '—') },
          { title: t('apiGov.settings.canOverrideVariables'), dataIndex: 'can_override_variables', render: (v: boolean) => (v ? '✓' : '—') },
          { title: t('apiGov.settings.expiresAt'), dataIndex: 'expires_at', render: (v: string | null) => (v ? dayjs(v).format('YYYY-MM-DD HH:mm') : '—') },
          { title: t('apiGov.settings.allowedOperations'), dataIndex: 'allowed_operations', render: (v: string[]) => (v.length ? v.length : t('apiGov.settings.allOperations')) },
          { title: t('apiGov.settings.restrictedResponseFields'), dataIndex: 'restricted_response_fields', render: (v: string[]) => (v.length ? v.length : '—') },
          { title: '', key: 'a', render: (_: unknown, row: ApiConnectorPermission) => (
            <div className="u-flex u-gap-2">
              <Button size="small" onClick={() => setEditing({ kind: 'user', permission: row })}>
                {t('apiGov.settings.edit')}
              </Button>
              <Button size="small" danger loading={revokeMutation.isPending} onClick={() => revokeMutation.mutate(row.id)}>
                {t('apiGov.settings.revoke')}
              </Button>
            </div>
          ) },
        ]}
      />
      {(groupPerms.length > 0 || groupPermsQuery.isPending || groupFailure) && (
        <DataTable<ApiConnectorGroupPermission>
          rowKey="id"
          size="small"
          pagination={false}
          skeleton={groupPermsQuery.isPending}
          failure={groupFailure}
          errorTitle={t('apiGov.settings.groupPermissionsLoadError')}
          dataSource={groupPerms}
          title={() => t('apiGov.settings.groupPermissionsTitle')}
          columns={[
            {
              title: t('apiGov.settings.group'),
              dataIndex: 'group_name',
              render: (name: string, r: ApiConnectorGroupPermission) => (
                <span className="u-inline-flex u-items-center u-gap-2">
                  <Tag icon={<TeamOutlined />} color="blue">
                    {t('apiGov.settings.groupTag')}
                  </Tag>
                  {name}
                  <span className="muted u-text-2xs">
                    {t('apiGov.settings.memberCount', { count: r.member_count })}
                  </span>
                </span>
              ),
            },
            { title: t('apiGov.settings.canRead'), dataIndex: 'can_read', render: (v: boolean) => (v ? '✓' : '—') },
            { title: t('apiGov.settings.canWrite'), dataIndex: 'can_write', render: (v: boolean) => (v ? '✓' : '—') },
            { title: t('apiGov.settings.canBreakGlass'), dataIndex: 'can_break_glass', render: (v: boolean) => (v ? '✓' : '—') },
            { title: t('apiGov.settings.canOverrideVariables'), dataIndex: 'can_override_variables', render: (v: boolean) => (v ? '✓' : '—') },
          { title: t('apiGov.settings.canOverrideVariables'), dataIndex: 'can_override_variables', render: (v: boolean) => (v ? '✓' : '—') },
            { title: t('apiGov.settings.expiresAt'), dataIndex: 'expires_at', render: (v: string | null) => (v ? dayjs(v).format('YYYY-MM-DD HH:mm') : '—') },
            { title: t('apiGov.settings.allowedOperations'), dataIndex: 'allowed_operations', render: (v: string[]) => (v.length ? v.length : t('apiGov.settings.allOperations')) },
            { title: t('apiGov.settings.restrictedResponseFields'), dataIndex: 'restricted_response_fields', render: (v: string[]) => (v.length ? v.length : '—') },
            { title: '', key: 'a', render: (_: unknown, row: ApiConnectorGroupPermission) => (
              <div className="u-flex u-gap-2">
                <Button size="small" onClick={() => setEditing({ kind: 'group', permission: row })}>
                  {t('apiGov.settings.edit')}
                </Button>
                <Button size="small" danger loading={revokeGroupMutation.isPending} onClick={() => revokeGroupMutation.mutate(row.id)}>
                  {t('apiGov.settings.revoke')}
                </Button>
              </div>
            ) },
          ]}
        />
      )}
      <EditPermissionModal
        connectorId={connectorId}
        target={editing}
        operations={operations}
        onClose={() => setEditing(null)}
      />
    </div>
  );
}
