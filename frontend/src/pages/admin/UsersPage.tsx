import { useEffect, useMemo, useState } from 'react';
import { App, Button, Dropdown, Form, Input, Modal, Select, Tabs } from 'antd';
import { PlusOutlined, ReloadOutlined } from '@ant-design/icons';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { useSearchParams } from 'react-router-dom';
import { Page, PageBody } from '@/components/layout';
import { PageHeader } from '@/components/common/PageHeader';
import { createUser, invitationKeys, userKeys } from '@/api/admin';
import { listRoles, roleKeys } from '@/api/roles';
import { adminErrorMessage } from '@/utils/apiErrors';
import { defaultRoleId, roleSelectOptions, type RoleOption } from '@/utils/roleOptions';
import { showApiError } from '@/utils/showApiError';
import type { CreateUserInput } from '@/types/api';
import { BulkInviteDrawer } from './users/BulkInviteDrawer';
import { InvitationsTab } from './users/InvitationsTab';
import { InviteByEmailModal } from './users/InviteByEmailModal';
import { UsersTab } from './users/UsersTab';
import { useInvitationBulkAction } from './users/useInvitationBulkAction';

const TAB_KEYS = ['users', 'invitations'] as const;
type TabKey = (typeof TAB_KEYS)[number];

interface InviteFormValues {
  email: string;
  password: string;
  display_name?: string;
  role_id: string;
}

/** `/admin/users`: the people of the organization and, on `?tab=invitations`, who was invited. */
export function UsersPage() {
  const { t } = useTranslation();
  const { message } = App.useApp();
  const queryClient = useQueryClient();
  const [searchParams, setSearchParams] = useSearchParams();
  const requestedTab = searchParams.get('tab');
  const activeTab: TabKey = TAB_KEYS.find((key) => key === requestedTab) ?? 'users';
  const [inviting, setInviting] = useState(false);
  const [invitingByEmail, setInvitingByEmail] = useState(false);
  const [invitingMany, setInvitingMany] = useState(false);
  const bulk = useInvitationBulkAction();

  const rolesQuery = useQuery({
    queryKey: roleKeys.lists(),
    queryFn: listRoles,
  });
  const roles = useMemo(() => rolesQuery.data ?? [], [rolesQuery.data]);
  const roleIdOptions = useMemo(() => roleSelectOptions(roles, t, 'id'), [roles, t]);

  const createMutation = useMutation({
    mutationFn: (payload: CreateUserInput) => createUser(payload),
    onSuccess: () => {
      void queryClient.invalidateQueries({ queryKey: userKeys.all });
      message.success(t('admin.users.create_success'));
      setInviting(false);
    },
    onError: (err) => showApiError(message, err, adminErrorMessage),
  });

  const refresh = () =>
    queryClient.invalidateQueries({
      queryKey: activeTab === 'users' ? userKeys.lists() : invitationKeys.lists(),
    });

  return (
    <Page>
      <PageHeader
        docsAnchor="cfg-users"
        title={t('admin.users.title')}
        actions={
          <>
            <Button icon={<ReloadOutlined />} onClick={() => void refresh()}>
              {t('common.refresh')}
            </Button>
            <Dropdown.Button
              type="primary"
              icon={<PlusOutlined />}
              menu={{
                items: [
                  {
                    key: 'bulk',
                    label: t('admin.users.bulk_invite.title'),
                    onClick: () => setInvitingMany(true),
                  },
                  {
                    key: 'password',
                    label: t('admin.users.create_with_password'),
                    onClick: () => setInviting(true),
                  },
                ],
              }}
              onClick={() => setInvitingByEmail(true)}
            >
              {t('admin.users.invite_via_email')}
            </Dropdown.Button>
          </>
        }
      />
      <PageBody flush>
        <Tabs
          activeKey={activeTab}
          // Both lists keep `q` and `page` in the URL, so only the open one is mounted and a switch
          // drops the other one's parameters.
          destroyOnHidden
          onChange={(key) =>
            setSearchParams(key === 'users' ? {} : { tab: key }, { replace: true })
          }
          tabBarStyle={{ padding: '0 var(--gutter)', marginBottom: 0 }}
          items={[
            {
              key: 'users',
              label: t('admin.users.tab_users'),
              children: <UsersTab onInvite={() => setInvitingByEmail(true)} />,
            },
            {
              key: 'invitations',
              label: t('admin.users.invitations.tab'),
              children: (
                <InvitationsTab
                  onInvite={() => setInvitingByEmail(true)}
                  onInviteMany={() => setInvitingMany(true)}
                  bulk={bulk}
                />
              ),
            },
          ]}
        />
      </PageBody>

      <InviteUserModal
        open={inviting}
        onClose={() => setInviting(false)}
        onSubmit={(values) => createMutation.mutate(values)}
        loading={createMutation.isPending}
        roleOptions={roleIdOptions}
        rolesLoading={rolesQuery.isLoading}
        defaultRoleId={defaultRoleId(roles)}
      />

      <InviteByEmailModal open={invitingByEmail} onClose={() => setInvitingByEmail(false)} />
      <BulkInviteDrawer open={invitingMany} onClose={() => setInvitingMany(false)} />
    </Page>
  );
}

function InviteUserModal({
  open,
  onClose,
  onSubmit,
  loading,
  roleOptions,
  rolesLoading,
  defaultRoleId: defaultId,
}: {
  open: boolean;
  onClose: () => void;
  onSubmit: (values: CreateUserInput) => void;
  loading: boolean;
  roleOptions: RoleOption[];
  rolesLoading: boolean;
  defaultRoleId: string | undefined;
}) {
  const { t } = useTranslation();
  const [form] = Form.useForm<InviteFormValues>();
  useEffect(() => {
    if (!open) return;
    form.resetFields();
    if (defaultId) form.setFieldsValue({ role_id: defaultId });
  }, [open, form, defaultId]);

  return (
    <Modal
      open={open}
      title={t('admin.users.invite_modal_title')}
      onCancel={onClose}
      onOk={() => form.submit()}
      okText={t('admin.users.save_invite')}
      cancelText={t('common.cancel')}
      confirmLoading={loading}
      destroyOnHidden
    >
      <Form<InviteFormValues>
        form={form}
        layout="vertical"
        onFinish={(values) =>
          onSubmit({
            email: values.email.trim(),
            password: values.password,
            display_name: values.display_name?.trim() || null,
            role_id: values.role_id,
          })
        }
      >
        <Form.Item
          name="email"
          label={t('admin.users.label_email')}
          rules={[
            { required: true, type: 'email', max: 255 },
          ]}
        >
          <Input maxLength={255} autoComplete="off" />
        </Form.Item>
        <Form.Item
          name="password"
          label={t('admin.users.label_password')}
          extra={t('admin.users.password_help')}
          rules={[{ required: true, min: 8, max: 128 }]}
        >
          <Input.Password maxLength={128} autoComplete="new-password" />
        </Form.Item>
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
      </Form>
    </Modal>
  );
}
