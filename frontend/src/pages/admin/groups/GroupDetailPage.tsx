import { useState } from 'react';
import { App, Button, Form, Modal, Select, Skeleton, Space, Tag } from 'antd';
import { DeleteOutlined, PlusOutlined } from '@ant-design/icons';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { DataTable } from '@/components/layout';
import { useParams, useNavigate } from 'react-router-dom';
import { PageHeader } from '@/components/common/PageHeader';
import { DetailLoadErrorPage, DetailRefreshError } from '@/components/common/DetailLoadError';
import { LoadError } from '@/components/common/LoadError';
import { useLoadFailure } from '@/hooks/useLoadFailure';
import { EmptyState } from '@/components/common/EmptyState';
import { Popconfirm } from '@/components/common/Popconfirm';
import {
  addGroupMember,
  getGroup,
  groupKeys,
  listGroupMembers,
  removeGroupMember,
} from '@/api/groups';
import { listUserOptions, userKeys } from '@/api/admin';
import { adminErrorMessage } from '@/utils/apiErrors';
import { showApiError } from '@/utils/showApiError';
import { fmtDate } from '@/utils/dateFormat';
import type { GroupMembershipSource, UserGroupMember } from '@/types/api';
import { DefaultGroupTag } from './DefaultGroupTag';
import { userSelectOptions } from '@/utils/userOptions';
import { renderUserOption } from '@/components/common/renderUserOption';
import { PrincipalTypeTag } from '@/components/common/PrincipalTypeTag';

const SOURCE_TAG_COLOR: Record<GroupMembershipSource, string> = {
  MANUAL: 'blue',
  IDP: 'gold',
  SCIM: 'purple',
};

export function GroupDetailPage() {
  const { t } = useTranslation();
  const { message } = App.useApp();
  const navigate = useNavigate();
  const queryClient = useQueryClient();
  const { id } = useParams<{ id: string }>();
  const [addOpen, setAddOpen] = useState(false);
  const [addForm] = Form.useForm<{ userId: string }>();

  const groupQuery = useQuery({
    queryKey: groupKeys.detail(id ?? ''),
    queryFn: () => getGroup(id!),
    enabled: !!id,
  });

  const loadFailure = useLoadFailure(groupQuery);

  const membersQuery = useQuery({
    queryKey: groupKeys.members(id ?? ''),
    queryFn: () => listGroupMembers(id!),
    enabled: !!id,
  });
  const membersFailure = useLoadFailure(membersQuery);

  const usersQuery = useQuery({
    queryKey: userKeys.options(),
    queryFn: listUserOptions,
    enabled: addOpen,
  });

  const addMutation = useMutation({
    mutationFn: (userId: string) => addGroupMember(id!, userId),
    onSuccess: () => {
      message.success(t('admin.groups.member_added'));
      void queryClient.invalidateQueries({ queryKey: groupKeys.members(id!) });
      void queryClient.invalidateQueries({ queryKey: groupKeys.detail(id!) });
      void queryClient.invalidateQueries({ queryKey: groupKeys.lists() });
      setAddOpen(false);
      addForm.resetFields();
    },
    onError: (error) => showApiError(message, error, adminErrorMessage),
  });

  const removeMutation = useMutation({
    mutationFn: (userId: string) => removeGroupMember(id!, userId),
    onSuccess: () => {
      message.success(t('admin.groups.member_removed'));
      void queryClient.invalidateQueries({ queryKey: groupKeys.members(id!) });
      void queryClient.invalidateQueries({ queryKey: groupKeys.detail(id!) });
      void queryClient.invalidateQueries({ queryKey: groupKeys.lists() });
    },
    onError: (error) => showApiError(message, error, adminErrorMessage),
  });

  const memberUserIds = new Set(membersQuery.data?.map((m) => m.user_id) ?? []);
  const availableUsers = (usersQuery.data ?? []).filter((u) => !memberUserIds.has(u.id));

  const columns = [
    {
      title: t('admin.groups.members_columns.email'),
      dataIndex: 'email',
      key: 'email',
    },
    {
      title: t('admin.groups.members_columns.display_name'),
      dataIndex: 'display_name',
      key: 'display_name',
      render: (val: string | null, member: UserGroupMember) => (
        <span className="u-inline-flex u-items-center u-gap-2">
          {val ?? '—'}
          <PrincipalTypeTag principalType={member.principal_type} />
        </span>
      ),
    },
    {
      title: t('admin.groups.members_columns.source'),
      dataIndex: 'source',
      key: 'source',
      width: 100,
      render: (source: GroupMembershipSource) => (
        <Tag color={SOURCE_TAG_COLOR[source]}>
          {t(`admin.groups.source.${source}`)}
        </Tag>
      ),
    },
    {
      title: t('admin.groups.members_columns.joined_at'),
      dataIndex: 'joined_at',
      key: 'joined_at',
      render: (val: string) => fmtDate(val),
      width: 180,
    },
    {
      title: t('admin.groups.members_columns.actions'),
      key: 'actions',
      width: 100,
      render: (_: unknown, member: UserGroupMember) => (
        <Popconfirm
          title={t('admin.groups.remove_member_confirm', { email: member.email })}
          okText={t('common.remove')}
          cancelText={t('common.cancel')}
          okButtonProps={{ danger: true, loading: removeMutation.isPending }}
          onConfirm={() => removeMutation.mutate(member.user_id)}
        >
          <Button
            type="text"
            size="small"
            danger
            icon={<DeleteOutlined />}
            aria-label={t('admin.groups.remove_member')}
          />
        </Popconfirm>
      ),
    },
  ];

  if (!groupQuery.data && loadFailure) {
    return (
      <DetailLoadErrorPage
        docsAnchor="cfg-groups"
        title={t('admin.groups.title')}
        failure={loadFailure}
        backTo="/admin/groups"
      />
    );
  }

  return (
    <>
      <PageHeader
        docsAnchor="cfg-groups"
        documentTitle={groupQuery.data?.name ?? t('admin.groups.title')}
        title={
          groupQuery.data?.default_for_new_users ? (
            <span className="u-inline-flex u-items-center u-gap-3">
              {groupQuery.data.name}
              <DefaultGroupTag />
            </span>
          ) : (
            (groupQuery.data?.name ?? t('admin.groups.title'))
          )
        }
        subtitle={groupQuery.data?.description ?? undefined}
        breadcrumbs={[t('admin.groups.title'), groupQuery.data?.name ?? '']}
        actions={
          <Space>
            <Button onClick={() => navigate('/admin/groups')}>
              {t('common.back')}
            </Button>
            {groupQuery.data && (
              <Button
                type="primary"
                icon={<PlusOutlined />}
                onClick={() => setAddOpen(true)}
              >
                {t('admin.groups.add_member')}
              </Button>
            )}
          </Space>
        }
      />
      {loadFailure && (
        <div className="u-px-gutter u-pt-4">
          <DetailRefreshError failure={loadFailure} />
        </div>
      )}

      {groupQuery.data && membersFailure && (
        <div className="u-px-gutter u-pt-4">
          <LoadError
            title={t('admin.groups.members_load_error')}
            error={membersFailure.error}
            retrying={membersFailure.retrying}
            onRetry={membersFailure.retry}
          />
        </div>
      )}
      {!groupQuery.data || (!membersQuery.data && !membersFailure) ? (
        <Skeleton active />
      ) : !membersQuery.data ? null : membersQuery.data.length === 0 ? (
        <EmptyState
          title={t('admin.groups.members_empty.title')}
          description={t('admin.groups.members_empty.description')}
          action={
            <Button
              type="primary"
              icon={<PlusOutlined />}
              onClick={() => setAddOpen(true)}
            >
              {t('admin.groups.add_member')}
            </Button>
          }
        />
      ) : (
        <DataTable
          rowKey="user_id"
          dataSource={membersQuery.data}
          columns={columns}
          pagination={false}
        />
      )}

      <Modal
        title={t('admin.groups.add_member_modal_title')}
        open={addOpen}
        destroyOnHidden
        onCancel={() => {
          setAddOpen(false);
          addForm.resetFields();
        }}
        onOk={() => {
          addForm
            .validateFields()
            .then((values) => addMutation.mutate(values.userId))
            .catch(() => {});
        }}
        okButtonProps={{ loading: addMutation.isPending }}
        okText={t('common.add')}
        cancelText={t('common.cancel')}
      >
        <Form layout="vertical" form={addForm} preserve={false}>
          <Form.Item
            name="userId"
            label={t('admin.groups.fields.user')}
            rules={[
              { required: true, message: t('admin.groups.validation.user_required') },
            ]}
          >
            <Select
              loading={usersQuery.isLoading}
              showSearch={{
                filterOption: (input, option) =>
                String(option?.label ?? '').toLowerCase().includes(input.toLowerCase()),
              }}
              placeholder={t('admin.groups.fields.user_placeholder')}
              options={userSelectOptions(availableUsers)}
              optionRender={renderUserOption}
            />
          </Form.Item>
        </Form>
      </Modal>
    </>
  );
}
