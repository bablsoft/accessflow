import { useEffect, useMemo } from 'react';
import { App, Form, Input, Modal, Select } from 'antd';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { createInvitation, invitationKeys } from '@/api/admin';
import { groupKeys, listAllGroups } from '@/api/groups';
import { listRoles, roleKeys } from '@/api/roles';
import { apiErrorMessage, invitationEmailConflict } from '@/utils/apiErrors';
import { usePermission } from '@/utils/permissions';
import { defaultRoleId, roleSelectOptions } from '@/utils/roleOptions';
import { showApiError } from '@/utils/showApiError';
import type { InviteUserInput } from '@/types/api';

/** What the server takes in `group_ids`. */
const MAX_GROUPS = 20;

interface InviteByEmailFormValues {
  email: string;
  display_name?: string;
  role_id: string;
  group_ids?: string[];
}

interface InviteByEmailModalProps {
  open: boolean;
  onClose: () => void;
}

/** Invites one person by email, optionally into user groups (#1493). */
export function InviteByEmailModal({ open, onClose }: InviteByEmailModalProps) {
  const { t } = useTranslation();
  const { message } = App.useApp();
  const queryClient = useQueryClient();
  // The server refuses groups from anyone else, and the group list is behind the same permission.
  const canManageGroups = usePermission('GROUP_MANAGE');
  const [form] = Form.useForm<InviteByEmailFormValues>();

  const rolesQuery = useQuery({ queryKey: roleKeys.lists(), queryFn: listRoles, enabled: open });
  const roles = useMemo(() => rolesQuery.data ?? [], [rolesQuery.data]);
  const groupsQuery = useQuery({
    queryKey: groupKeys.lists(),
    queryFn: () => listAllGroups(),
    enabled: open && canManageGroups,
  });
  const groups = (groupsQuery.data ?? []).toSorted((a, b) => a.name.localeCompare(b.name));
  const defaultGroups = groups.filter((g) => g.default_for_new_users).map((g) => g.name);

  // The roles may load after the admin started typing, so nothing but an empty role is touched.
  const defaultRole = defaultRoleId(roles);
  useEffect(() => {
    if (open && defaultRole && !form.getFieldValue('role_id')) {
      form.setFieldsValue({ role_id: defaultRole });
    }
  }, [open, form, defaultRole]);

  const inviteMutation = useMutation({
    mutationFn: (payload: InviteUserInput) => createInvitation(payload),
    onSuccess: () => {
      void queryClient.invalidateQueries({ queryKey: invitationKeys.all });
      message.success(t('admin.users.invite_email_success'));
      onClose();
    },
    onError: (err) => {
      const emailConflict = invitationEmailConflict(err);
      if (emailConflict) {
        form.setFields([{ name: 'email', errors: [emailConflict] }]);
        return;
      }
      showApiError(message, err, (e) => apiErrorMessage(e, () => t('errors.admin_generic')));
    },
  });

  return (
    <Modal
      open={open}
      title={t('admin.users.invite_email_modal_title')}
      // Not while saving: the answer belongs to this form.
      onCancel={inviteMutation.isPending ? undefined : onClose}
      cancelButtonProps={{ disabled: inviteMutation.isPending }}
      onOk={() => form.submit()}
      okText={t('admin.users.invite_email_submit')}
      cancelText={t('common.cancel')}
      confirmLoading={inviteMutation.isPending}
      destroyOnHidden
    >
      <Form<InviteByEmailFormValues>
        form={form}
        name="invite-by-email"
        clearOnDestroy
        layout="vertical"
        onFinish={(values) =>
          inviteMutation.mutate({
            email: values.email.trim(),
            display_name: values.display_name?.trim() || null,
            role_id: values.role_id,
            ...(values.group_ids?.length ? { group_ids: values.group_ids } : {}),
          })
        }
      >
        <Form.Item
          name="email"
          label={t('admin.users.label_email')}
          rules={[
            { required: true, message: t('validation.invite.email_required') },
            { type: 'email', message: t('validation.email_invalid') },
            { max: 255, message: t('validation.field_max_255') },
          ]}
        >
          <Input maxLength={255} autoComplete="off" />
        </Form.Item>
        <Form.Item
          name="display_name"
          label={t('admin.users.label_display_name')}
          rules={[{ max: 255, message: t('validation.field_max_255') }]}
        >
          <Input maxLength={255} />
        </Form.Item>
        <Form.Item
          name="role_id"
          label={t('admin.users.label_role')}
          rules={[{ required: true, message: t('validation.invite.role_required') }]}
        >
          <Select options={roleSelectOptions(roles, t, 'id')} loading={rolesQuery.isLoading} />
        </Form.Item>
        {canManageGroups && (
          <Form.Item
            name="group_ids"
            label={t('admin.users.invitations.label_groups')}
            rules={[
              {
                type: 'array',
                max: MAX_GROUPS,
                message: t('validation.invite.groups_max', { max: MAX_GROUPS }),
              },
            ]}
            extra={
              groupsQuery.isError
                ? t('admin.users.invitations.groups_load_error', {
                    reason: apiErrorMessage(groupsQuery.error, () => t('errors.admin_generic')),
                  })
                : defaultGroups.length > 0 &&
                  t('admin.users.invitations.groups_default_hint', {
                    groups: defaultGroups.join(', '),
                  })
            }
          >
            <Select<string[]>
              mode="multiple"
              allowClear
              showSearch={{ optionFilterProp: 'label' }}
              loading={groupsQuery.isLoading}
              placeholder={t('admin.users.invitations.groups_placeholder')}
              options={groups.map((g) => ({ value: g.id, label: g.name }))}
            />
          </Form.Item>
        )}
      </Form>
    </Modal>
  );
}
