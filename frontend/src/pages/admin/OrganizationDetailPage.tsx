import { useEffect } from 'react';
import {
  App,
  Button,
  Card,
  Form,
  Input,
  InputNumber,
  Progress,
  Skeleton,
  Space,
  Switch,
} from 'antd';
import { ArrowLeftOutlined } from '@ant-design/icons';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useNavigate, useParams } from 'react-router-dom';
import { useTranslation } from 'react-i18next';
import { Page, UnsavedChangesGuard, useDirtyState } from '@/components/layout';
import { PageHeader } from '@/components/common/PageHeader';
import { DetailLoadErrorPage, DetailRefreshError } from '@/components/common/DetailLoadError';
import { LoadError } from '@/components/common/LoadError';
import { useLoadFailure } from '@/hooks/useLoadFailure';
import {
  getOrganization,
  getOrganizationUsage,
  organizationKeys,
  updateOrganization,
} from '@/api/organizations';
import { organizationErrorMessage } from '@/utils/apiErrors';
import { showApiError } from '@/utils/showApiError';
import { formatQuota } from '@/utils/formatQuota';
import type { OrganizationUsage, UpdateOrganizationInput } from '@/types/api';

interface EditFormValues {
  name: string;
  max_datasources?: number | null;
  max_users?: number | null;
  max_queries_per_day?: number | null;
  governs_apis: boolean;
  governs_deployments: boolean;
  offers_access_requests: boolean;
  offers_erasure_requests: boolean;
}

export function OrganizationDetailPage() {
  const { t } = useTranslation();
  const { dirty, markDirty, markClean } = useDirtyState();
  const { id = '' } = useParams();
  const { message } = App.useApp();
  const queryClient = useQueryClient();
  const navigate = useNavigate();
  const [form] = Form.useForm<EditFormValues>();

  const orgQuery = useQuery({
    queryKey: organizationKeys.detail(id),
    queryFn: () => getOrganization(id),
    enabled: !!id,
  });

  const loadFailure = useLoadFailure(orgQuery);

  const usageQuery = useQuery({
    queryKey: organizationKeys.usage(id),
    queryFn: () => getOrganizationUsage(id),
    enabled: !!id,
  });
  const usageFailure = useLoadFailure(usageQuery);

  useEffect(() => {
    if (orgQuery.data) {
      form.setFieldsValue({
        name: orgQuery.data.name,
        max_datasources: orgQuery.data.max_datasources,
        max_users: orgQuery.data.max_users,
        max_queries_per_day: orgQuery.data.max_queries_per_day,
        governs_apis: orgQuery.data.governs_apis,
        governs_deployments: orgQuery.data.governs_deployments,
        offers_access_requests: orgQuery.data.offers_access_requests,
        offers_erasure_requests: orgQuery.data.offers_erasure_requests,
      });
    }
  }, [orgQuery.data, form]);

  const updateMutation = useMutation({
    mutationFn: (payload: UpdateOrganizationInput) => updateOrganization(id, payload),
    onSuccess: () => {
      markClean();
      void queryClient.invalidateQueries({ queryKey: organizationKeys.all });
      message.success(t('admin.organizations.update_success'));
    },
    onError: (err) => showApiError(message, err, organizationErrorMessage),
  });

  const onSave = (values: EditFormValues) => {
    updateMutation.mutate({
      name: values.name.trim(),
      max_datasources: values.max_datasources ?? 0,
      max_users: values.max_users ?? 0,
      max_queries_per_day: values.max_queries_per_day ?? 0,
      governs_apis: values.governs_apis,
      governs_deployments: values.governs_deployments,
      offers_access_requests: values.offers_access_requests,
      offers_erasure_requests: values.offers_erasure_requests,
    });
  };

  if (!orgQuery.data && loadFailure) {
    return (
      <DetailLoadErrorPage
        docsAnchor="cfg-organizations"
        title={t('admin.organizations.title')}
        failure={loadFailure}
        backTo="/admin/organizations"
      />
    );
  }
  if (!orgQuery.data) {
    return <Skeleton active paragraph={{ rows: 8 }} className="u-p-6" />;
  }

  const org = orgQuery.data;

  return (
    <Page>
      <PageHeader
        docsAnchor="cfg-organizations"
        title={org.name}
        subtitle={org.slug}
        actions={
          <Button icon={<ArrowLeftOutlined />} onClick={() => navigate('/admin/organizations')}>
            {t('admin.organizations.back_to_list')}
          </Button>
        }
      />
      {loadFailure && (
        <div className="u-px-gutter u-pt-4">
          <DetailRefreshError failure={loadFailure} />
        </div>
      )}
      <div className="u-flex-1 u-overflow-auto u-py-0 u-px-3 u-max-w-form">
        <Card title={t('admin.organizations.usage_title')} className="u-mb-4">
          {usageFailure && (
            <div className={usageQuery.data ? 'u-mb-4' : undefined}>
              <LoadError
                title={t('admin.organizations.usage_load_error')}
                error={usageFailure.error}
                retrying={usageFailure.retrying}
                onRetry={usageFailure.retry}
              />
            </div>
          )}
          {!usageQuery.data ? (
            !usageFailure && <Skeleton active paragraph={{ rows: 3 }} />
          ) : (
            <Space orientation="vertical" className="u-w-full" size="middle">
              <UsageBar
                label={t('admin.organizations.usage_datasources')}
                used={usageQuery.data.datasource_count}
                limit={usageQuery.data.max_datasources}
                unlimitedLabel={formatQuota(t, usageQuery.data.max_datasources)}
              />
              <UsageBar
                label={t('admin.organizations.usage_users')}
                used={usageQuery.data.user_count}
                limit={usageQuery.data.max_users}
                unlimitedLabel={formatQuota(t, usageQuery.data.max_users)}
              />
              <UsageBar
                label={t('admin.organizations.usage_queries')}
                used={usageQuery.data.queries_last_24h}
                limit={usageQuery.data.max_queries_per_day}
                unlimitedLabel={formatQuota(t, usageQuery.data.max_queries_per_day)}
              />
            </Space>
          )}
        </Card>

        <Card title={t('admin.organizations.settings_title')}>
          <Form<EditFormValues> form={form} onValuesChange={markDirty} layout="vertical" onFinish={onSave}>
            <UnsavedChangesGuard when={dirty} />
            <Form.Item
              name="name"
              label={t('admin.organizations.label_name')}
              rules={[{ required: true, min: 1, max: 255, whitespace: true }]}
            >
              <Input maxLength={255} />
            </Form.Item>
            <div className="u-grid u-cols-2 u-gap-3">
              <Form.Item
                name="max_datasources"
                label={t('admin.organizations.label_max_datasources')}
                rules={[{ type: 'number', min: 0 }]}
                extra={t('admin.organizations.quota_help')}
              >
                <InputNumber min={0} className="u-w-full" />
              </Form.Item>
              <Form.Item
                name="max_users"
                label={t('admin.organizations.label_max_users')}
                rules={[{ type: 'number', min: 0 }]}
              >
                <InputNumber min={0} className="u-w-full" />
              </Form.Item>
              <Form.Item
                name="max_queries_per_day"
                label={t('admin.organizations.label_max_queries')}
                rules={[{ type: 'number', min: 0 }]}
              >
                <InputNumber min={0} className="u-w-full" />
              </Form.Item>
            </div>
            <Form.Item
              name="governs_apis"
              label={t('admin.organizations.label_governs_apis')}
              valuePropName="checked"
              extra={t('admin.organizations.governs_help')}
            >
              <Switch />
            </Form.Item>
            <Form.Item
              name="governs_deployments"
              label={t('admin.organizations.label_governs_deployments')}
              valuePropName="checked"
            >
              <Switch />
            </Form.Item>
            <Form.Item
              name="offers_access_requests"
              label={t('admin.organizations.label_offers_access_requests')}
              valuePropName="checked"
              extra={t('admin.organizations.offers_help')}
            >
              <Switch />
            </Form.Item>
            <Form.Item
              name="offers_erasure_requests"
              label={t('admin.organizations.label_offers_erasure_requests')}
              valuePropName="checked"
            >
              <Switch />
            </Form.Item>
            <Button type="primary" htmlType="submit" loading={updateMutation.isPending}>
              {t('admin.organizations.save_update')}
            </Button>
          </Form>
        </Card>
      </div>
    </Page>
  );
}

function UsageBar({
  label, used, limit, unlimitedLabel,
}: {
  label: string;
  used: OrganizationUsage['datasource_count'];
  limit: number | null;
  unlimitedLabel: string;
}) {
  const hasLimit = limit !== null && limit > 0;
  const percent = hasLimit ? Math.min(100, Math.round((used / limit) * 100)) : 0;
  return (
    <div>
      <div className="u-flex u-justify-between u-mb-1">
        <span>{label}</span>
        <span className="mono muted">
          {used} / {unlimitedLabel}
        </span>
      </div>
      <Progress
        percent={percent}
        showInfo={false}
        status={hasLimit && percent >= 100 ? 'exception' : 'normal'}
      />
    </div>
  );
}
