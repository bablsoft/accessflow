import { useEffect, useState } from 'react';
import { App, Button, Form, Input, Modal, Select, Switch, Tag } from 'antd';
import { PlusOutlined } from '@ant-design/icons';
import { useNavigate } from 'react-router-dom';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { DataTable, Page, PageBody, StatusTag, useDirtyClose } from '@/components/layout';
import { PageHeader } from '@/components/common/PageHeader';
import { useLoadFailure } from '@/hooks/useLoadFailure';
import {
  apiConnectorKeys,
  createApiConnector,
  deleteApiConnector,
  listApiConnectors,
  testApiConnector,
} from '@/api/apiConnectors';
import { aiConfigKeys, listAiConfigs, setupProgressKeys } from '@/api/admin';
import { listReviewPlans, reviewPlanKeys } from '@/api/reviewPlans';
import {
  apiConnectorHealthStatusLabel,
  API_AUTH_METHODS,
  API_PROTOCOLS,
  aiProviderLabel,
  apiAuthMethodLabel,
  apiProtocolLabel,
  enumOptions,
} from '@/utils/enumLabels';
import { Oauth2ConnectorFields } from '@/components/apigov/Oauth2ConnectorFields';
import { ConnectorCredentialFields } from '@/components/apigov/ConnectorCredentialFields';
import { CredentialsStaleTag } from '@/components/apigov/CredentialsStaleTag';
import { buildCredentialsPayload, buildMtlsPayload } from '@/utils/connectorCredentials';
import { KeyValueEditor } from '@/components/apigov/KeyValueEditor';
import { ApiConnectorLimitsBadge } from '@/components/apigov/ApiConnectorLimitsBadge';
import { pairsToRecord, type KeyValuePair } from '@/utils/apiRequestComposition';
import { apiErrorMessage } from '@/utils/apiErrors';
import { showApiError } from '@/utils/showApiError';
import { Pill } from '@/components/common/Pill';
import { apiConnectorHealthColor } from '@/utils/statusColors';
import type {
  ApiConnector,
  ApiProtocol,
  ApiAuthMethod,
  CreateApiConnectorInput,
  Oauth2GrantType,
} from '@/types/api';

export default function ApiConnectorsListPage() {
  const { t } = useTranslation();
  const { message, modal } = App.useApp();
  const navigate = useNavigate();
  const queryClient = useQueryClient();
  const [open, setOpen] = useState(false);
  const [headers, setHeaders] = useState<KeyValuePair[]>([]);
  const [form] = Form.useForm<CreateApiConnectorInput>();
  const authMethod = Form.useWatch('auth_method', form) as ApiAuthMethod | undefined;
  const grantType = Form.useWatch('oauth2_grant_type', form) as Oauth2GrantType | undefined;
  const aiAnalysisEnabled = Form.useWatch('ai_analysis_enabled', form) as boolean | undefined;
  const textToApiEnabled = Form.useWatch('text_to_api_enabled', form) as boolean | undefined;
  const aiRequired = aiAnalysisEnabled === true || textToApiEnabled === true;

  const connectorsQuery = useQuery({
    queryKey: apiConnectorKeys.list({ size: 100 }),
    queryFn: () => listApiConnectors({ size: 100 }),
  });
  const failure = useLoadFailure(connectorsQuery);

  const aiConfigsQuery = useQuery({
    queryKey: aiConfigKeys.lists(),
    queryFn: listAiConfigs,
  });

  // Without an AI configuration to pick, the default "on" would block the form. The list is also
  // refused (403) to a role that manages connectors but not AI.
  const noAiConfigs = aiConfigsQuery.isError || aiConfigsQuery.data?.length === 0;
  useEffect(() => {
    if (open && noAiConfigs && !form.isFieldTouched('ai_analysis_enabled')) {
      form.setFieldValue('ai_analysis_enabled', false);
    }
  }, [open, noAiConfigs, form]);

  const reviewPlansQuery = useQuery({
    queryKey: reviewPlanKeys.lists(),
    queryFn: listReviewPlans,
  });

  const createMutation = useMutation({
    mutationFn: createApiConnector,
    onSuccess: (created) => {
      message.success(t('apiGov.connectors.created'));
      setOpen(false);
      form.resetFields();
      setHeaders([]);
      queryClient.invalidateQueries({ queryKey: apiConnectorKeys.lists() });
      queryClient.invalidateQueries({ queryKey: setupProgressKeys.current() });
      navigate(`/api-connectors/${created.id}/settings`);
    },
    onError: (err) => showApiError(message, err, (e) => apiErrorMessage(e, () => t('apiGov.error'))),
  });

  const testMutation = useMutation({
    mutationFn: testApiConnector,
    onSuccess: (result) =>
      result.success
        ? message.success(`${t('apiGov.connectors.testSuccess')}${result.message ? ` — ${result.message}` : ''}`)
        : message.error(`${t('apiGov.connectors.testFailed')}${result.message ? ` — ${result.message}` : ''}`),
    onError: (err) => showApiError(message, err, (e) => apiErrorMessage(e, () => t('apiGov.connectors.testFailed'))),
  });

  const deleteMutation = useMutation({
    mutationFn: deleteApiConnector,
    onSuccess: () => {
      message.success(t('apiGov.connectors.deleted'));
      queryClient.invalidateQueries({ queryKey: apiConnectorKeys.lists() });
    },
    onError: (err) => showApiError(message, err, (e) => apiErrorMessage(e, () => t('apiGov.error'))),
  });

  const columns = [
    {
      title: t('apiGov.connectors.name'),
      dataIndex: 'name',
      render: (name: string, row: ApiConnector) => (
        <a onClick={() => navigate(`/api-connectors/${row.id}/settings`)}>{name}</a>
      ),
    },
    {
      title: t('apiGov.connectors.protocol'),
      dataIndex: 'protocol',
      render: (p: ApiProtocol) => <Tag>{apiProtocolLabel(t, p)}</Tag>,
    },
    { title: t('apiGov.connectors.baseUrl'), dataIndex: 'base_url', ellipsis: true },
    {
      title: t('apiGov.connectors.authMethod'),
      dataIndex: 'auth_method',
      render: (a: ApiAuthMethod, row: ApiConnector) => (
        <span className="u-flex u-gap-2 u-items-center">
          {apiAuthMethodLabel(t, a)}
          <CredentialsStaleTag connector={row} />
        </span>
      ),
    },
    {
      title: t('apiGov.connectors.schema'),
      dataIndex: 'schema_present',
      render: (present: boolean) =>
        present ? (
          <StatusTag tone="success">{t('apiGov.connectors.schemaYes')}</StatusTag>
        ) : (
          <Tag>{t('apiGov.connectors.schemaNo')}</Tag>
        ),
    },
    {
      title: t('apiGov.connectors.health'),
      key: 'health',
      render: (_: unknown, row: ApiConnector) => {
        const status = row.last_probe_status ?? 'UNKNOWN';
        if (row.health_check_interval_minutes == null || status === 'UNKNOWN') return '—';
        const c = apiConnectorHealthColor(status);
        return (
          <Pill fg={c.fg} bg={c.bg} border={c.border} withDot size="sm">
            {apiConnectorHealthStatusLabel(t, status)}
          </Pill>
        );
      },
    },
    {
      title: t('apiGov.connectors.limits'),
      key: 'limits',
      render: (_: unknown, row: ApiConnector) => <ApiConnectorLimitsBadge connector={row} />,
    },
    {
      title: t('apiGov.connectors.active'),
      dataIndex: 'active',
      render: (active: boolean) =>
        active ? <StatusTag tone="success">{t('apiGov.connectors.active')}</StatusTag> : <Tag>—</Tag>,
    },
    {
      title: t('apiGov.connectors.actions'),
      key: 'actions',
      render: (_: unknown, row: ApiConnector) => (
        <span className="u-flex u-gap-2">
          <Button
            size="small"
            loading={testMutation.isPending && testMutation.variables === row.id}
            onClick={() => testMutation.mutate(row.id)}
          >
            {t('apiGov.connectors.test')}
          </Button>
          <Button
            size="small"
            danger
            onClick={() =>
              modal.confirm({
                title: t('apiGov.connectors.deleteConfirm'),
                okButtonProps: { danger: true },
                onOk: () => deleteMutation.mutateAsync(row.id),
              })
            }
          >
            {t('apiGov.connectors.delete')}
          </Button>
        </span>
      ),
    },
  ];

  const discardGuard = useDirtyClose(open);
  return (
    <Page>
      <PageHeader
        docsAnchor="cfg-api-connectors"
        title={t('apiGov.connectors.title')}
        subtitle={t('apiGov.connectors.subtitle')}
        actions={
          <Button type="primary" icon={<PlusOutlined />} onClick={() => setOpen(true)}>
            {t('apiGov.connectors.new')}
          </Button>
        }
      />
      <PageBody>
        <DataTable<ApiConnector>
          rowKey="id"
          skeleton={connectorsQuery.isLoading}
          failure={failure}
          errorTitle={t('apiGov.connectors.loadError')}
          dataSource={connectorsQuery.data?.content ?? []}
          columns={columns}
          pagination={false}
          emptyTitle={t('apiGov.connectors.empty')}
          emptyDescription={t('apiGov.connectors.emptyDesc')}
          emptyAction={
            <Button type="primary" icon={<PlusOutlined />} onClick={() => setOpen(true)}>
              {t('apiGov.connectors.new')}
            </Button>
          }
        />
      </PageBody>

      <Modal
        title={t('apiGov.connectors.new')}
        open={open}
        onCancel={() => discardGuard.close(() => setOpen(false))}
        onOk={() => form.submit()}
        confirmLoading={createMutation.isPending}
        okText={t('apiGov.connectors.save')}
      >
        <Form
          form={form}
          onValuesChange={discardGuard.markDirty}
          layout="vertical"
          initialValues={{
            protocol: 'REST',
            auth_method: 'NONE',
            oauth2_grant_type: 'CLIENT_CREDENTIALS',
            oauth2_client_auth: 'CLIENT_SECRET_BASIC',
            ai_analysis_enabled: true,
            text_to_api_enabled: false,
            ai_config_id: null,
            review_plan_id: null,
          }}
          onFinish={(values) => {
            const { credentials, mtls_client_cert_pem, mtls_client_key, ...rest } = values;
            createMutation.mutate({
              ...rest,
              default_headers: pairsToRecord(headers),
              credentials: buildCredentialsPayload(values.auth_method, credentials),
              ...(values.auth_method === 'MTLS'
                ? buildMtlsPayload(mtls_client_cert_pem, mtls_client_key)
                : {}),
            });
          }}
        >
          <Form.Item
            name="name"
            label={t('apiGov.connectors.name')}
            rules={[
              { required: true, message: t('apiGov.connectors.nameRequired') },
              { min: 3, max: 255 },
            ]}
          >
            <Input />
          </Form.Item>
          <Form.Item
            name="protocol"
            label={t('apiGov.connectors.protocol')}
            rules={[{ required: true, message: t('apiGov.connectors.protocolRequired') }]}
          >
            <Select options={enumOptions(API_PROTOCOLS, apiProtocolLabel, t)} />
          </Form.Item>
          <Form.Item
            name="base_url"
            label={t('apiGov.connectors.baseUrl')}
            rules={[
              { required: true, message: t('apiGov.connectors.baseUrlRequired') },
              { max: 2048 },
            ]}
          >
            <Input placeholder="https://api.example.com" />
          </Form.Item>
          <Form.Item name="auth_method" label={t('apiGov.connectors.authMethod')}>
            <Select options={enumOptions(API_AUTH_METHODS, apiAuthMethodLabel, t)} />
          </Form.Item>
          {authMethod === 'OAUTH2_CLIENT_CREDENTIALS' && (
            <Oauth2ConnectorFields grantType={grantType} />
          )}
          <ConnectorCredentialFields authMethod={authMethod} />
          <Form.Item label={t('apiGov.settings.defaultHeaders')} extra={t('apiGov.settings.defaultHeadersHint')}>
            <KeyValueEditor pairs={headers} onChange={setHeaders} />
          </Form.Item>
          <Form.Item
            name="ai_analysis_enabled"
            label={t('apiGov.connectors.aiAnalysis')}
            valuePropName="checked"
            extra={noAiConfigs ? t('apiGov.connectors.aiNoConfigs') : undefined}
          >
            <Switch />
          </Form.Item>
          <Form.Item
            name="text_to_api_enabled"
            label={t('apiGov.connectors.textToApi')}
            valuePropName="checked"
          >
            <Switch />
          </Form.Item>
          <Form.Item
            name="ai_config_id"
            label={t('apiGov.connectors.aiConfig')}
            dependencies={['ai_analysis_enabled', 'text_to_api_enabled']}
            rules={[{ required: aiRequired, message: t('apiGov.connectors.aiConfigRequired') }]}
            extra={
              <a href="/admin/ai-configs/new" target="_blank" rel="noopener noreferrer">
                {t('apiGov.connectors.addAiConfig')}
              </a>
            }
          >
            <Select
              allowClear
              disabled={!aiRequired}
              placeholder={t('apiGov.connectors.aiConfigPlaceholder')}
              options={(aiConfigsQuery.data ?? []).map((c) => ({
                value: c.id,
                label: `${c.name} · ${aiProviderLabel(t, c.provider)}`,
              }))}
            />
          </Form.Item>
          <Form.Item
            name="review_plan_id"
            label={t('apiGov.connectors.reviewPlan')}
            extra={t('apiGov.connectors.reviewPlanHint')}
          >
            <Select
              allowClear
              loading={reviewPlansQuery.isLoading}
              placeholder={
                reviewPlansQuery.isLoading
                  ? t('apiGov.connectors.reviewPlanLoading')
                  : t('apiGov.connectors.reviewPlanPlaceholder')
              }
              options={(reviewPlansQuery.data ?? []).map((plan) => ({
                value: plan.id,
                label: plan.name,
              }))}
            />
          </Form.Item>
        </Form>
      </Modal>
    </Page>
  );
}
