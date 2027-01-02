import { useState } from 'react';
import { App, Button, Form, Modal, Space } from 'antd';
import type { FormInstance } from 'antd';
import { DeleteOutlined, EditOutlined, PlusOutlined } from '@ant-design/icons';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { DataTable } from '@/components/layout';
import { Link } from 'react-router-dom';
import { PageHeader } from '@/components/common/PageHeader';
import { Popconfirm } from '@/components/common/Popconfirm';
import { useLastPageFallback } from '@/hooks/useLastPageFallback';
import { useLoadFailure } from '@/hooks/useLoadFailure';
import {
  createGroup,
  deleteGroup,
  groupKeys,
  listGroups,
  updateGroup,
} from '@/api/groups';
import { apiErrorMessage, groupDefaultConflict } from '@/utils/apiErrors';
import { showApiError } from '@/utils/showApiError';
import { fmtDate } from '@/utils/dateFormat';
import type {
  CreateUserGroupInput,
  UpdateUserGroupInput,
  UserGroup,
} from '@/types/api';
import { DefaultGroupTag } from './DefaultGroupTag';
import { toGroupInput, toGroupUpdate, type GroupFormValues } from './groupForm';
import { GroupFormFields } from './GroupFormFields';

export function GroupsListPage() {
  const { t } = useTranslation();
  const { message } = App.useApp();
  const queryClient = useQueryClient();
  const [page, setPage] = useState(0);
  const [size, setSize] = useState(20);
  const [createOpen, setCreateOpen] = useState(false);
  const [editingGroup, setEditingGroup] = useState<UserGroup | null>(null);
  const [createForm] = Form.useForm<GroupFormValues>();
  const [editForm] = Form.useForm<GroupFormValues>();

  const groupsQuery = useQuery({
    queryKey: groupKeys.list({ page, size }),
    queryFn: () => listGroups({ page, size }),
  });
  const failure = useLoadFailure(groupsQuery);
  const pastEnd = useLastPageFallback(page, groupsQuery.data?.total_pages, setPage);

  const showError = (error: unknown) =>
    showApiError(message, error, (e) => apiErrorMessage(e, () => t('errors.admin_generic')));
  const showSaveError = (form: FormInstance<GroupFormValues>, error: unknown) => {
    const defaultConflict = groupDefaultConflict(error);
    if (defaultConflict) {
      form.setFields([{ name: 'default_for_new_users', errors: [defaultConflict] }]);
      return;
    }
    showError(error);
  };

  const createMutation = useMutation({
    mutationFn: (input: CreateUserGroupInput) => createGroup(input),
    onSuccess: () => {
      message.success(t('admin.groups.created'));
      void queryClient.invalidateQueries({ queryKey: groupKeys.all });
      setCreateOpen(false);
      createForm.resetFields();
    },
    onError: (error) => showSaveError(createForm, error),
  });

  const updateMutation = useMutation({
    mutationFn: ({ id, input }: { id: string; input: UpdateUserGroupInput }) =>
      updateGroup(id, input),
    onSuccess: () => {
      message.success(t('admin.groups.updated'));
      void queryClient.invalidateQueries({ queryKey: groupKeys.all });
      setEditingGroup(null);
      editForm.resetFields();
    },
    onError: (error) => showSaveError(editForm, error),
  });

  const deleteMutation = useMutation({
    mutationFn: (id: string) => deleteGroup(id),
    onSuccess: () => {
      message.success(t('admin.groups.deleted'));
      void queryClient.invalidateQueries({ queryKey: groupKeys.all });
    },
    onError: showError,
  });

  const columns = [
    {
      title: t('admin.groups.columns.name'),
      dataIndex: 'name',
      key: 'name',
      render: (name: string, group: UserGroup) => (
        <span className="u-inline-flex u-items-center u-gap-2">
          <Link to={`/admin/groups/${group.id}`}>{name}</Link>
          {group.default_for_new_users && <DefaultGroupTag />}
        </span>
      ),
    },
    {
      title: t('admin.groups.columns.description'),
      dataIndex: 'description',
      key: 'description',
      render: (desc: string | null) => desc ?? '—',
    },
    {
      title: t('admin.groups.columns.member_count'),
      dataIndex: 'member_count',
      key: 'member_count',
      width: 120,
    },
    {
      title: t('admin.groups.columns.created_at'),
      dataIndex: 'created_at',
      key: 'created_at',
      render: (val: string) => fmtDate(val),
      width: 180,
    },
    {
      title: t('admin.groups.columns.actions'),
      key: 'actions',
      width: 160,
      render: (_: unknown, group: UserGroup) => (
        <Space>
          <Button
            type="text"
            size="small"
            icon={<EditOutlined />}
            aria-label={t('admin.groups.edit')}
            onClick={() => {
              setEditingGroup(group);
              editForm.setFieldsValue({
                name: group.name,
                description: group.description ?? undefined,
                default_for_new_users: group.default_for_new_users,
              });
            }}
          />
          <Popconfirm
            title={t('admin.groups.delete_confirm', { name: group.name })}
            okText={t('common.delete')}
            cancelText={t('common.cancel')}
            okButtonProps={{ danger: true, loading: deleteMutation.isPending }}
            onConfirm={() => deleteMutation.mutate(group.id)}
          >
            <Button
              type="text"
              size="small"
              danger
              icon={<DeleteOutlined />}
              aria-label={t('admin.groups.delete')}
            />
          </Popconfirm>
        </Space>
      ),
    },
  ];

  return (
    <>
      <PageHeader
        docsAnchor="cfg-groups"
        title={t('admin.groups.title')}
        subtitle={t('admin.groups.description')}
        actions={
          <Button
            type="primary"
            icon={<PlusOutlined />}
            onClick={() => setCreateOpen(true)}
          >
            {t('admin.groups.create')}
          </Button>
        }
      />

      <DataTable
        rowKey="id"
        skeleton={groupsQuery.isPending || pastEnd}
        failure={failure}
        errorTitle={t('admin.groups.load_error')}
        emptyTitle={t('admin.groups.empty.title')}
        emptyDescription={t('admin.groups.empty.description')}
        emptyAction={
          <Button type="primary" icon={<PlusOutlined />} onClick={() => setCreateOpen(true)}>
            {t('admin.groups.create')}
          </Button>
        }
        dataSource={groupsQuery.data?.content ?? []}
        columns={columns}
        pagination={{
          current: page + 1,
          pageSize: size,
          total: groupsQuery.data?.total_elements ?? 0,
          onChange: (newPage, newSize) => {
            setPage(newPage - 1);
            setSize(newSize);
          },
          showSizeChanger: true,
          pageSizeOptions: ['10', '20', '50', '100'],
        }}
      />

      <Modal
        title={t('admin.groups.create_modal_title')}
        open={createOpen}
        destroyOnHidden
        onCancel={() => {
          // Not while saving: a refusal belongs to this form.
          if (createMutation.isPending) return;
          setCreateOpen(false);
          createForm.resetFields();
        }}
        cancelButtonProps={{ disabled: createMutation.isPending }}
        onOk={() => {
          createForm
            .validateFields()
            .then((values) => createMutation.mutate(toGroupInput(values)))
            .catch(() => {});
        }}
        okButtonProps={{ loading: createMutation.isPending }}
        okText={t('common.create')}
        cancelText={t('common.cancel')}
      >
        <Form layout="vertical" form={createForm} preserve={false}>
          <GroupFormFields />
        </Form>
      </Modal>

      <Modal
        title={t('admin.groups.edit_modal_title')}
        open={!!editingGroup}
        destroyOnHidden
        onCancel={() => {
          // Not while saving: a refusal belongs to this form.
          if (updateMutation.isPending) return;
          setEditingGroup(null);
          editForm.resetFields();
        }}
        cancelButtonProps={{ disabled: updateMutation.isPending }}
        onOk={() => {
          editForm
            .validateFields()
            .then((values) => {
              if (!editingGroup) return;
              updateMutation.mutate({ id: editingGroup.id, input: toGroupUpdate(values) });
            })
            .catch(() => {});
        }}
        okButtonProps={{ loading: updateMutation.isPending }}
        okText={t('common.save')}
        cancelText={t('common.cancel')}
      >
        <Form layout="vertical" form={editForm} preserve={false}>
          <GroupFormFields />
        </Form>
      </Modal>
    </>
  );
}
