import { useEffect, useMemo, useState } from 'react';
import { Alert, App, Button, Form, Modal, Segmented, Select } from 'antd';
import { DeleteOutlined, PlusOutlined } from '@ant-design/icons';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { Link } from 'react-router-dom';
import { DataTable, StatusTag, useConfirm } from '@/components/layout';
import { EmptyState } from '@/components/common/EmptyState';
import { LoadError } from '@/components/common/LoadError';
import { renderUserOption } from '@/components/common/renderUserOption';
import { listUsers, userKeys } from '@/api/admin';
import {
  addReviewer,
  datasourceReviewerKeys,
  listReviewers,
  removeReviewer,
} from '@/api/datasourceReviewers';
import { groupKeys, listAllGroups } from '@/api/groups';
import { reviewKeys } from '@/api/reviews';
import { apiErrorMessage } from '@/utils/apiErrors';
import { fmtDate } from '@/utils/dateFormat';
import { usePermission } from '@/utils/permissions';
import { showApiError } from '@/utils/showApiError';
import { userDisplay } from '@/utils/userDisplay';
import { userSelectOptions } from '@/utils/userOptions';
import type { DatasourceReviewer } from '@/types/api';

function reviewerName(reviewer: DatasourceReviewer): string {
  return reviewer.group_name ?? userDisplay(reviewer.user_display_name, reviewer.user_email);
}

/** The assignment decides who sees this datasource's requests, so the review queue changes too. */
function useRefreshReviewers(dsId: string) {
  const queryClient = useQueryClient();
  return () => {
    void queryClient.invalidateQueries({ queryKey: datasourceReviewerKeys.list(dsId) });
    void queryClient.invalidateQueries({ queryKey: reviewKeys.all });
  };
}

interface ReviewersTabProps {
  dsId: string;
  /** Without a plan, assignments leave query review alone, so the tab must not claim otherwise. */
  hasReviewPlan: boolean;
}

export function ReviewersTab({ dsId, hasReviewPlan }: ReviewersTabProps) {
  const { t } = useTranslation();
  const { message } = App.useApp();
  const confirmDanger = useConfirm();
  const refresh = useRefreshReviewers(dsId);
  const canManageGroups = usePermission('GROUP_MANAGE');
  const [modalOpen, setModalOpen] = useState(false);

  const reviewersQuery = useQuery({
    queryKey: datasourceReviewerKeys.list(dsId),
    queryFn: () => listReviewers(dsId),
  });
  const reviewers = reviewersQuery.data ?? [];

  const removeMutation = useMutation({
    mutationFn: (reviewerId: string) => removeReviewer(dsId, reviewerId),
    onSuccess: () => {
      message.success(t('datasources.settings.reviewers.remove_success'));
    },
    onError: (err) => {
      showApiError(message, err, (e) =>
        apiErrorMessage(e, () => t('datasources.settings.reviewers.remove_error')),
      );
    },
    onSettled: refresh,
  });

  const removeEffect = (): string => {
    if (!hasReviewPlan) return t('datasources.settings.reviewers.remove_confirm_no_plan');
    return reviewers.length === 1
      ? t('datasources.settings.reviewers.remove_confirm_last')
      : t('datasources.settings.reviewers.remove_confirm_body');
  };

  const onRemove = (reviewer: DatasourceReviewer) => {
    confirmDanger({
      title: t('datasources.settings.reviewers.remove_confirm_title', {
        name: reviewerName(reviewer),
      }),
      content: removeEffect(),
      okText: t('datasources.settings.reviewers.remove'),
      // onError has already shown the failure; swallowing it here only closes the dialog.
      onOk: () => removeMutation.mutateAsync(reviewer.id).catch(() => undefined),
    });
  };

  const addButton = (
    <Button type="primary" icon={<PlusOutlined />} onClick={() => setModalOpen(true)}>
      {t('datasources.settings.reviewers.add')}
    </Button>
  );

  return (
    <div className="u-p-gutter">
      <div className="u-flex u-justify-between u-items-start u-mb-4 u-gap-4">
        <div>
          <div className="u-fw-600">{t('datasources.settings.reviewers.title')}</div>
          {hasReviewPlan && (
            <div className="muted u-text-xs u-max-w-text">
              {t('datasources.settings.reviewers.description')}
            </div>
          )}
          <div className="muted u-text-xs u-max-w-text u-mt-1">
            {t('datasources.settings.reviewers.description_other')}
          </div>
        </div>
        {reviewersQuery.isSuccess && addButton}
      </div>

      {!hasReviewPlan && (
        <Alert
          type="info"
          showIcon
          className="u-mb-4"
          title={t('datasources.settings.reviewers.no_plan_title')}
          description={t('datasources.settings.reviewers.no_plan_body')}
        />
      )}

      {reviewersQuery.isError ? (
        <LoadError
          title={t('datasources.settings.reviewers.load_error')}
          error={reviewersQuery.error}
          onRetry={() => void reviewersQuery.refetch()}
          retrying={reviewersQuery.isFetching}
        />
      ) : reviewersQuery.isSuccess && reviewers.length === 0 ? (
        <EmptyState
          title={t('datasources.settings.reviewers.empty_title')}
          description={
            hasReviewPlan
              ? t('datasources.settings.reviewers.empty_description')
              : t('datasources.settings.reviewers.empty_description_no_plan')
          }
        />
      ) : (
        <DataTable<DatasourceReviewer>
          rowKey="id"
          skeleton={reviewersQuery.isLoading}
          dataSource={reviewers}
          pagination={false}
          scroll={{ x: 'max-content' }}
          columns={[
            {
              title: t('datasources.settings.reviewers.col_reviewer'),
              render: (_v, r) => {
                const name = reviewerName(r);
                if (r.group_id) {
                  return canManageGroups ? (
                    <Link to={`/admin/groups/${r.group_id}`}>{name}</Link>
                  ) : (
                    name
                  );
                }
                return (
                  <>
                    <div>{name}</div>
                    {r.user_email && r.user_email !== name && (
                      <div className="muted u-text-xs">{r.user_email}</div>
                    )}
                  </>
                );
              },
            },
            {
              title: t('datasources.settings.reviewers.col_type'),
              width: 120,
              render: (_v, r) => (
                <StatusTag tone={r.group_id ? 'info' : 'neutral'}>
                  {r.group_id
                    ? t('datasources.settings.reviewers.type_group')
                    : t('datasources.settings.reviewers.type_user')}
                </StatusTag>
              ),
            },
            {
              title: t('datasources.settings.reviewers.col_added'),
              width: 180,
              render: (_v, r) => (
                <span className="mono muted u-text-xs">{fmtDate(r.created_at)}</span>
              ),
            },
            {
              title: t('datasources.settings.reviewers.col_actions'),
              width: 90,
              align: 'right',
              render: (_v, r) => (
                <Button
                  size="small"
                  type="text"
                  danger
                  icon={<DeleteOutlined />}
                  aria-label={t('datasources.settings.reviewers.remove_named', {
                    name: reviewerName(r),
                  })}
                  onClick={() => onRemove(r)}
                  disabled={removeMutation.isPending}
                />
              ),
            },
          ]}
        />
      )}

      <AddReviewerModal
        open={modalOpen}
        dsId={dsId}
        hasReviewPlan={hasReviewPlan}
        reviewers={reviewers}
        onClose={() => setModalOpen(false)}
      />
    </div>
  );
}

type ReviewerTarget = 'user' | 'group';

interface AddReviewerFormValues {
  target: ReviewerTarget;
  user_id?: string;
  group_id?: string;
}

interface AddReviewerModalProps {
  open: boolean;
  dsId: string;
  hasReviewPlan: boolean;
  reviewers: DatasourceReviewer[];
  onClose: () => void;
}

function AddReviewerModal({
  open,
  dsId,
  hasReviewPlan,
  reviewers,
  onClose,
}: AddReviewerModalProps) {
  const { t } = useTranslation();
  const { message } = App.useApp();
  const refresh = useRefreshReviewers(dsId);
  const [form] = Form.useForm<AddReviewerFormValues>();
  const target: ReviewerTarget = Form.useWatch('target', form) ?? 'user';

  const usersQuery = useQuery({
    queryKey: userKeys.list({ size: 100 }),
    queryFn: () => listUsers({ size: 100 }),
    enabled: open,
  });
  const groupsQuery = useQuery({
    queryKey: groupKeys.lists(),
    queryFn: () => listAllGroups(),
    enabled: open,
  });
  const sourceQuery = target === 'group' ? groupsQuery : usersQuery;

  const userOptions = useMemo(() => {
    const taken = new Set(reviewers.map((r) => r.user_id));
    return userSelectOptions(
      (usersQuery.data?.content ?? []).filter((u) => u.active && !taken.has(u.id)),
    );
  }, [usersQuery.data, reviewers]);
  const groupOptions = useMemo(() => {
    const taken = new Set(reviewers.map((r) => r.group_id));
    return (groupsQuery.data ?? [])
      .filter((g) => !taken.has(g.id))
      .map((g) => ({ value: g.id, label: g.name }));
  }, [groupsQuery.data, reviewers]);

  useEffect(() => {
    if (open) form.resetFields();
  }, [open, form]);

  const addMutation = useMutation({
    mutationFn: (values: AddReviewerFormValues) =>
      addReviewer(
        dsId,
        values.target === 'group' ? { groupId: values.group_id } : { userId: values.user_id },
      ),
    onSuccess: () => {
      message.success(t('datasources.settings.reviewers.add_success'));
      onClose();
    },
    onError: (err) => {
      showApiError(message, err, (e) =>
        apiErrorMessage(e, () => t('datasources.settings.reviewers.add_error')),
      );
    },
    onSettled: refresh,
  });

  return (
    <Modal
      open={open}
      title={t('datasources.settings.reviewers.add_title')}
      onCancel={onClose}
      onOk={() => form.submit()}
      okText={t('common.add')}
      cancelText={t('common.cancel')}
      confirmLoading={addMutation.isPending}
      destroyOnHidden
      width={480}
    >
      <Form<AddReviewerFormValues>
        form={form}
        name="datasource-reviewer"
        layout="vertical"
        initialValues={{ target: 'user' }}
        onFinish={(values) => addMutation.mutate(values)}
      >
        <Form.Item name="target" label={t('datasources.settings.reviewers.label_target')}>
          <Segmented<ReviewerTarget>
            block
            options={[
              { value: 'user', label: t('datasources.settings.reviewers.type_user') },
              { value: 'group', label: t('datasources.settings.reviewers.type_group') },
            ]}
          />
        </Form.Item>
        {sourceQuery.isError && (
          <div className="u-mb-4">
            <LoadError
              title={
                target === 'group'
                  ? t('datasources.settings.reviewers.groups_load_error')
                  : t('datasources.settings.reviewers.users_load_error')
              }
              error={sourceQuery.error}
              onRetry={() => void sourceQuery.refetch()}
              retrying={sourceQuery.isFetching}
            />
          </div>
        )}
        {target === 'group' ? (
          <Form.Item
            key="group"
            name="group_id"
            label={t('datasources.settings.reviewers.label_group')}
            extra={hasReviewPlan ? t('datasources.settings.reviewers.group_hint') : undefined}
            rules={[
              { required: true, message: t('datasources.settings.reviewers.group_required') },
            ]}
          >
            <Select<string>
              showSearch={{ optionFilterProp: 'label' }}
              placeholder={t('datasources.settings.reviewers.group_placeholder')}
              loading={groupsQuery.isLoading}
              options={groupOptions}
            />
          </Form.Item>
        ) : (
          <Form.Item
            key="user"
            name="user_id"
            label={t('datasources.settings.reviewers.label_user')}
            extra={hasReviewPlan ? t('datasources.settings.reviewers.user_hint') : undefined}
            rules={[
              { required: true, message: t('datasources.settings.reviewers.user_required') },
            ]}
          >
            <Select<string>
              showSearch={{ optionFilterProp: 'label' }}
              placeholder={t('datasources.settings.reviewers.user_placeholder')}
              loading={usersQuery.isLoading}
              options={userOptions}
              optionRender={renderUserOption}
            />
          </Form.Item>
        )}
      </Form>
    </Modal>
  );
}
