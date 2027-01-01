import { useEffect, useState } from 'react';
import { Alert, App, Button, Checkbox, Collapse, Form, Input, InputNumber, Modal, Segmented, Select, Skeleton, Space, Switch, Tabs, Tag, Typography, Upload } from 'antd';
import { InboxOutlined } from '@ant-design/icons';
import { useNavigate, useParams, useSearchParams } from 'react-router-dom';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { DataTable, Page, PageBody, Section, StatusTag, UnsavedChangesGuard, useDirtyState } from '@/components/layout';
import { ApiConnectorSimulateTab } from '@/components/apigov/ApiConnectorSimulateTab';
import { ApiConnectorRoutingPoliciesTab } from '@/components/apigov/ApiConnectorRoutingPoliciesTab';
import { HTTP_VERBS } from '@/utils/httpVerbs';
import { ApiConnectorLimitsTab } from '@/components/apigov/ApiConnectorLimitsTab';
import { ApiConnectorDriftTab } from '@/components/apigov/ApiConnectorDriftTab';
import { ApiConnectorHealthBadge } from '@/components/apigov/ApiConnectorHealthBadge';
import { PageHeader } from '@/components/common/PageHeader';
import { DetailLoadError, DetailRefreshError } from '@/components/common/DetailLoadError';
import { useLoadFailure } from '@/hooks/useLoadFailure';
import {
  apiConnectorKeys,
  deleteApiSchema,
  getApiConnector,
  listApiOperations,
  listApiSchemas,
  previewApiSchemaFilter,
  updateApiConnector,
  updateApiSchemaFilter,
  updateApiSchemaRefreshPolicy,
  uploadApiSchema,
} from '@/api/apiConnectors';
import { aiConfigKeys, listAiConfigs } from '@/api/admin';
import { listReviewPlans, reviewPlanKeys } from '@/api/reviewPlans';
import {
  API_AUTH_METHODS,
  API_SCHEMA_TYPES,
  aiProviderLabel,
  apiAuthMethodLabel,
  apiPaginationSourceLabel,
  apiPaginationStrategyLabel,
  apiSchemaTypeLabel,
  enumOptions,
} from '@/utils/enumLabels';
import { Oauth2ConnectorFields } from '@/components/apigov/Oauth2ConnectorFields';
import { ConnectorCredentialFields } from '@/components/apigov/ConnectorCredentialFields';
import { CredentialsStaleTag } from '@/components/apigov/CredentialsStaleTag';
import { RotateCredentialsModal } from '@/components/apigov/RotateCredentialsModal';
import { buildCredentialsPayload, buildMtlsPayload } from '@/utils/connectorCredentials';
import { KeyValueEditor } from '@/components/apigov/KeyValueEditor';
import { ApiConnectorMaskingTab } from '@/components/apigov/ApiConnectorMaskingTab';
import { ApiConnectorClassificationTab } from '@/components/apigov/ApiConnectorClassificationTab';
import { ApiConnectorPermissionsTab } from '@/components/apigov/ApiConnectorPermissionsTab';
import { ApiConnectorVariablesTab } from '@/components/apigov/ApiConnectorVariablesTab';
import { ApiOperationPaginationModal } from '@/components/apigov/ApiOperationPaginationModal';
import { ApiPaginationFields } from '@/components/apigov/ApiPaginationFields';
import {
  paginationDefaultsPatch,
  toPaginationFormValues,
} from '@/components/apigov/apiPaginationForm';
import {
  pairsToRecord,
  recordToPairs,
  type KeyValuePair,
} from '@/utils/apiRequestComposition';
import { apiErrorMessage } from '@/utils/apiErrors';
import { showApiError } from '@/utils/showApiError';
import { fmtDate } from '@/utils/dateFormat';
import type {
  ApiAuthMethod,
  ApiConnector,
  ApiOperation,
  ApiOperationFilter,
  ApiSchema,
  ApiSchemaFilterPreview,
  ApiSchemaType,
  Oauth2GrantType,
  UpdateApiConnectorInput,
} from '@/types/api';

const TAB_KEYS = [
  'config',
  'schema',
  'operations',
  'drift',
  'permissions',
  'variables',
  'masking',
  'classification',
  'routing',
  'simulate',
  'limits',
] as const;
type TabKey = (typeof TAB_KEYS)[number];

export default function ApiConnectorSettingsPage() {
  const { t } = useTranslation();
  const { id = '' } = useParams();
  const navigate = useNavigate();
  const [searchParams, setSearchParams] = useSearchParams();
  // The active tab lives in the URL so a drift notification can deep-link ?tab=drift.
  const requestedTab = searchParams.get('tab');
  const activeTab: TabKey = TAB_KEYS.find((key) => key === requestedTab) ?? 'config';
  const selectTab = (key: string) =>
    setSearchParams(
      (previous) => {
        const next = new URLSearchParams(previous);
        if (key === 'config') next.delete('tab');
        else next.set('tab', key);
        return next;
      },
      { replace: true },
    );
  const connectorQuery = useQuery({
    queryKey: apiConnectorKeys.detail(id),
    queryFn: () => getApiConnector(id),
    enabled: !!id,
  });
  const connector = connectorQuery.data;
  const loadFailure = useLoadFailure(connectorQuery);

  return (
    <Page>
      <PageHeader
        docsAnchor="cfg-api-connectors"
        title={connector?.name ?? t('apiGov.settings.title')}
        subtitle={connector?.base_url}
        actions={
          <Space>
            {connector && <CredentialsStaleTag connector={connector} />}
            {connector && <ApiConnectorHealthBadge connectorId={id} />}
            <Button onClick={() => navigate('/api-connectors')}>{t('common.back')}</Button>
          </Space>
        }
      />
      {connector && loadFailure && (
        <div className="u-px-gutter u-pt-4">
          <DetailRefreshError failure={loadFailure} />
        </div>
      )}
      <PageBody>
        {!connector && !loadFailure && <Skeleton active paragraph={{ rows: 8 }} />}
        {!connector && loadFailure && (
          <DetailLoadError failure={loadFailure} backTo="/api-connectors" />
        )}
        {connector && (
          <Tabs
            activeKey={activeTab}
            onChange={selectTab}
            items={[
              { key: 'config', label: t('apiGov.settings.tabConfig'), children: <ConfigTab connector={connector} /> },
              { key: 'schema', label: t('apiGov.settings.tabSchema'), children: <SchemaTab connectorId={id} /> },
              { key: 'operations', label: t('apiGov.settings.tabOperations'), children: <OperationsTab connectorId={id} /> },
              {
                key: 'drift',
                label: t('apiGov.settings.tabDrift'),
                children: (
                  <ApiConnectorDriftTab connectorId={id} onOpenPermissions={() => selectTab('permissions')} />
                ),
              },
              { key: 'permissions', label: t('apiGov.settings.tabPermissions'), children: <ApiConnectorPermissionsTab connectorId={id} /> },
              { key: 'variables', label: t('apiGov.settings.tabVariables'), children: <ApiConnectorVariablesTab connectorId={id} /> },
              { key: 'masking', label: t('apiGov.settings.tabMasking'), children: <ApiConnectorMaskingTab connectorId={id} /> },
              { key: 'classification', label: t('apiGov.settings.tabClassification'), children: <ApiConnectorClassificationTab connectorId={id} /> },
              {
                key: 'routing',
                label: t('apiGov.settings.tabRouting'),
                children: (
                  <ApiConnectorRoutingPoliciesTab connectorId={id} onOpenSimulate={() => selectTab('simulate')} />
                ),
              },
              { key: 'simulate', label: t('apiGov.settings.tabSimulate'), children: <ApiConnectorSimulateTab connectorId={id} /> },
              { key: 'limits', label: t('apiGov.settings.tabLimits'), children: <ApiConnectorLimitsTab connectorId={id} /> },
            ]}
          />
        )}
      </PageBody>
    </Page>
  );
}

function ConfigTab({ connector: c }: { connector: ApiConnector }) {
  const connectorId = c.id;
  const { t } = useTranslation();
  const { dirty, markDirty, markClean } = useDirtyState();
  const { message } = App.useApp();
  const queryClient = useQueryClient();
  const [form] = Form.useForm();
  const authMethod = Form.useWatch('auth_method', form) as ApiAuthMethod | undefined;
  const grantType = Form.useWatch('oauth2_grant_type', form) as Oauth2GrantType | undefined;
  const aiAnalysisEnabled = Form.useWatch('ai_analysis_enabled', form) as boolean | undefined;
  const textToApiEnabled = Form.useWatch('text_to_api_enabled', form) as boolean | undefined;
  const aiRequired = aiAnalysisEnabled === true || textToApiEnabled === true;
  const [headers, setHeaders] = useState<KeyValuePair[]>([]);
  const [traceMapping, setTraceMapping] = useState<KeyValuePair[]>([]);
  const [rotateOpen, setRotateOpen] = useState(false);
  useEffect(() => {
    setHeaders(recordToPairs(c.default_headers));
    setTraceMapping(recordToPairs(c.trace_header_mapping));
  }, [c]);
  const aiConfigsQuery = useQuery({
    queryKey: aiConfigKeys.lists(),
    queryFn: listAiConfigs,
  });
  const reviewPlansQuery = useQuery({
    queryKey: reviewPlanKeys.lists(),
    queryFn: listReviewPlans,
  });
  const mutation = useMutation({
    mutationFn: (input: UpdateApiConnectorInput) => updateApiConnector(connectorId, input),
    onSuccess: () => {
      markClean();
      message.success(t('apiGov.connectors.updated'));
      // detail(id) is the prefix of health(id) and operations(id), whose rows show which
      // pagination applies; the list feeds the Health column.
      queryClient.invalidateQueries({ queryKey: apiConnectorKeys.detail(connectorId) });
      queryClient.invalidateQueries({ queryKey: apiConnectorKeys.lists() });
    },
    onError: (err) => showApiError(message, err, (e) => apiErrorMessage(e, () => t('apiGov.error'))),
  });
  return (
    <>
      <RotateCredentialsModal connector={c} open={rotateOpen} onClose={() => setRotateOpen(false)} />
      <Form
        form={form}
        onValuesChange={markDirty}
        layout="vertical"
        style={{ maxWidth: 560 }}
        initialValues={{
          name: c.name,
          base_url: c.base_url,
          timeout_ms: c.timeout_ms,
          max_response_bytes: c.max_response_bytes,
          auth_method: c.auth_method,
          oauth2_token_uri: c.oauth2_token_uri ?? undefined,
          oauth2_client_id: c.oauth2_client_id ?? undefined,
          oauth2_scopes: c.oauth2_scopes ?? undefined,
          oauth2_audience: c.oauth2_audience ?? undefined,
          oauth2_username: c.oauth2_username ?? undefined,
          oauth2_grant_type: c.oauth2_grant_type,
          oauth2_client_auth: c.oauth2_client_auth,
          ai_analysis_enabled: c.ai_analysis_enabled,
          ai_config_id: c.ai_config_id ?? null,
          review_plan_id: c.review_plan_id ?? null,
          text_to_api_enabled: c.text_to_api_enabled,
          require_review_reads: c.require_review_reads,
          require_review_writes: c.require_review_writes,
          health_check_interval_minutes: c.health_check_interval_minutes ?? null,
          active: c.active,
          pagination: toPaginationFormValues(c.pagination_defaults),
        }}
        onFinish={({ credentials, mtls_client_cert_pem, mtls_client_key, pagination, ...values }) =>
          mutation.mutate({
            ...values,
            // Blank secrets are omitted: the server would otherwise replace (or clear) the stored ones.
            credentials: buildCredentialsPayload(values.auth_method, credentials),
            ...(values.auth_method === 'MTLS'
              ? buildMtlsPayload(mtls_client_cert_pem, mtls_client_key)
              : {}),
            default_headers: pairsToRecord(headers),
            trace_header_mapping: pairsToRecord(traceMapping),
            // review_plan_id: null means "unchanged" on the update endpoint, so an
            // explicit clear rides the dedicated flag (same as datasource clear_ai_config).
            clear_review_plan: values.review_plan_id == null,
            // Same "null = unchanged" rule: an emptied interval turns monitoring off explicitly.
            clear_health_check: values.health_check_interval_minutes == null,
            ...(c.protocol === 'REST'
              ? paginationDefaultsPatch(pagination, c.pagination_defaults)
              : {}),
          })
        }
      >
        <UnsavedChangesGuard when={dirty} />
        <Form.Item name="name" label={t('apiGov.connectors.name')} rules={[{ required: true, min: 3, max: 255 }]}>
          <Input />
        </Form.Item>
        <Form.Item name="base_url" label={t('apiGov.connectors.baseUrl')} rules={[{ required: true, max: 2048 }]}>
          <Input />
        </Form.Item>
        <Form.Item name="auth_method" label={t('apiGov.connectors.authMethod')}>
          <Select options={enumOptions(API_AUTH_METHODS, apiAuthMethodLabel, t)} />
        </Form.Item>
        {authMethod === 'OAUTH2_CLIENT_CREDENTIALS' && (
          <Oauth2ConnectorFields
            grantType={grantType ?? c.oauth2_grant_type}
            clientSecretConfigured={c.oauth2_client_secret_configured}
            refreshTokenConfigured={c.oauth2_refresh_token_configured}
            passwordConfigured={c.oauth2_password_configured}
          />
        )}
        <ConnectorCredentialFields
        authMethod={authMethod}
        // The stored map belongs to the stored method: after a switch there is nothing to keep.
        configured={authMethod === c.auth_method ? c.has_credentials : undefined}
        connector={c}
      />
        {c.auth_method !== 'NONE' && (
          <Form.Item label={t('apiGov.connectors.credentialFields.sectionTitle')}>
            <Space wrap>
              <Typography.Text type="secondary" data-testid="credentials-rotated-at">
                {t('apiGov.connectors.credentialFields.lastRotated', {
                  date: c.credentials_rotated_at
                    ? fmtDate(c.credentials_rotated_at)
                    : t('apiGov.connectors.credentialFields.neverRotated'),
                })}
              </Typography.Text>
              <CredentialsStaleTag connector={c} />
              <Button onClick={() => setRotateOpen(true)}>{t('apiGov.connectors.credentialFields.rotate')}</Button>
            </Space>
          </Form.Item>
        )}
        <Form.Item label={t('apiGov.settings.defaultHeaders')} extra={t('apiGov.settings.defaultHeadersHint')}>
          <KeyValueEditor pairs={headers} onChange={setHeaders} />
        </Form.Item>
        <Form.Item label={t('apiGov.settings.traceHeaderMapping')} extra={t('apiGov.settings.traceHeaderMappingHint')}>
          <KeyValueEditor pairs={traceMapping} onChange={setTraceMapping} />
        </Form.Item>
        <Form.Item name="timeout_ms" label={t('apiGov.connectors.timeoutMs')} rules={[{ type: 'number', min: 1 }]}>
          <InputNumber className="u-w-full" />
        </Form.Item>
        <Form.Item name="max_response_bytes" label={t('apiGov.connectors.maxResponseBytes')} rules={[{ type: 'number', min: 1 }]}>
          <InputNumber className="u-w-full" />
        </Form.Item>
        <Form.Item name="ai_analysis_enabled" label={t('apiGov.connectors.aiAnalysis')} valuePropName="checked">
          <Switch />
        </Form.Item>
        <Form.Item name="text_to_api_enabled" label={t('apiGov.connectors.textToApi')} valuePropName="checked">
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
            options={(aiConfigsQuery.data ?? []).map((cfg) => ({
              value: cfg.id,
              label: `${cfg.name} · ${aiProviderLabel(t, cfg.provider)}`,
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
        <Form.Item name="require_review_reads" label={t('apiGov.connectors.requireReviewReads')} valuePropName="checked">
          <Switch />
        </Form.Item>
        <Form.Item name="require_review_writes" label={t('apiGov.connectors.requireReviewWrites')} valuePropName="checked">
          <Switch />
        </Form.Item>
        <Form.Item
          name="health_check_interval_minutes"
          label={t('apiGov.settings.healthCheckInterval')}
          extra={t('apiGov.settings.healthCheckIntervalHint')}
          rules={[{ type: 'number', min: 1, message: t('apiGov.settings.intervalMin') }]}
        >
          <InputNumber
            className="u-w-full"
            precision={0}
            placeholder={t('apiGov.settings.notMonitoredPlaceholder')}
          />
        </Form.Item>
        <Form.Item name="active" label={t('apiGov.connectors.active')} valuePropName="checked">
          <Switch />
        </Form.Item>
        {/* The server applies a connector default to REST reads only. */}
        {c.protocol === 'REST' && (
          <Section
            title={t('apiGov.pagination.defaultTitle')}
            description={t('apiGov.pagination.defaultHint')}
          >
            <ApiPaginationFields prefix="pagination" optional />
          </Section>
        )}
        <Button type="primary" htmlType="submit" loading={mutation.isPending}>
          {t('common.save')}
        </Button>
      </Form>
    </>
  );
}

const MAX_FILTER_LIST = 100;
const MAX_FILTER_PATTERN = 200;
// Mirrors the backend's 5 MiB document bound so an oversized file fails before the round-trip.
const MAX_SCHEMA_FILE_BYTES = 5 * 1024 * 1024;

const EMPTY_FILTER: ApiOperationFilter = {
  include_paths: [],
  exclude_paths: [],
  include_verbs: [],
  exclude_verbs: [],
  include_operation_ids: [],
  exclude_operation_ids: [],
  include_tags: [],
  exclude_tags: [],
  exclude_deprecated: false,
};

function filterIsEmpty(f: ApiOperationFilter): boolean {
  return (
    !f.exclude_deprecated &&
    !f.include_paths?.length &&
    !f.exclude_paths?.length &&
    !f.include_verbs?.length &&
    !f.exclude_verbs?.length &&
    !f.include_operation_ids?.length &&
    !f.exclude_operation_ids?.length &&
    !f.include_tags?.length &&
    !f.exclude_tags?.length
  );
}

/** Returns a validation-error i18n key when the filter breaks the size caps, else null. */
function filterViolation(f: ApiOperationFilter): string | null {
  const lists = [
    f.include_paths,
    f.exclude_paths,
    f.include_verbs,
    f.exclude_verbs,
    f.include_operation_ids,
    f.exclude_operation_ids,
    f.include_tags,
    f.exclude_tags,
  ];
  for (const list of lists) {
    if ((list?.length ?? 0) > MAX_FILTER_LIST) return 'apiGov.settings.filterTooManyPatterns';
    if (list?.some((v) => v.length > MAX_FILTER_PATTERN)) return 'apiGov.settings.filterPatternTooLong';
  }
  return null;
}

interface FilterFieldsProps {
  value: ApiOperationFilter;
  onChange: (next: ApiOperationFilter) => void;
}

function OperationFilterFields({ value, onChange }: FilterFieldsProps) {
  const { t } = useTranslation();
  const set = (patch: Partial<ApiOperationFilter>) => onChange({ ...value, ...patch });
  const tagsInput = (
    field: keyof ApiOperationFilter,
    label: string,
    placeholder?: string,
  ) => (
    <label className="u-flex u-col u-gap-1">
      <span>{label}</span>
      <Select<string[]>
        mode="tags"
        allowClear
        tokenSeparators={[',', ' ']}
        open={false}
        suffix={null}
        value={(value[field] as string[] | undefined) ?? []}
        onChange={(v) => set({ [field]: v } as Partial<ApiOperationFilter>)}
        placeholder={placeholder}
        aria-label={label}
      />
    </label>
  );
  return (
    <Space orientation="vertical" className="u-w-full" size={12}>
      {tagsInput('exclude_paths', t('apiGov.settings.filterExcludePaths'), t('apiGov.settings.filterPathPlaceholder'))}
      {tagsInput('include_paths', t('apiGov.settings.filterIncludePaths'), t('apiGov.settings.filterPathPlaceholder'))}
      <label className="u-flex u-col u-gap-1">
        <span>{t('apiGov.settings.filterExcludeVerbs')}</span>
        <Select<string[]>
          mode="multiple"
          allowClear
          value={value.exclude_verbs ?? []}
          onChange={(v) => set({ exclude_verbs: v })}
          options={HTTP_VERBS.map((v) => ({ value: v, label: v }))}
          aria-label={t('apiGov.settings.filterExcludeVerbs')}
        />
      </label>
      {tagsInput('exclude_operation_ids', t('apiGov.settings.filterExcludeOperationIds'), t('apiGov.settings.filterOperationIdPlaceholder'))}
      {tagsInput('exclude_tags', t('apiGov.settings.filterExcludeTags'), t('apiGov.settings.filterTagPlaceholder'))}
      <Checkbox
        checked={value.exclude_deprecated ?? false}
        onChange={(e) => set({ exclude_deprecated: e.target.checked })}
      >
        {t('apiGov.settings.filterExcludeDeprecated')}
      </Checkbox>
    </Space>
  );
}

function EditFilterModal({
  connectorId,
  schema,
  onClose,
}: {
  connectorId: string;
  schema: ApiSchema | null;
  onClose: () => void;
}) {
  const { t } = useTranslation();
  const { message } = App.useApp();
  const queryClient = useQueryClient();
  const [filter, setFilter] = useState<ApiOperationFilter>(EMPTY_FILTER);
  useEffect(() => {
    setFilter({ ...EMPTY_FILTER, ...(schema?.operation_filter ?? {}) });
  }, [schema]);
  const mutation = useMutation({
    mutationFn: () => updateApiSchemaFilter(connectorId, schema!.id, filter),
    onSuccess: () => {
      message.success(t('apiGov.settings.filterUpdated'));
      queryClient.invalidateQueries({ queryKey: apiConnectorKeys.schemas(connectorId) });
      queryClient.invalidateQueries({ queryKey: apiConnectorKeys.operations(connectorId) });
      onClose();
    },
    onError: (err) => showApiError(message, err, (e) => apiErrorMessage(e, () => t('apiGov.error'))),
  });
  const submit = () => {
    const violation = filterViolation(filter);
    if (violation) {
      message.error(t(violation));
      return;
    }
    mutation.mutate();
  };
  return (
    <Modal
      open={schema !== null}
      title={t('apiGov.settings.filterEdit')}
      onCancel={onClose}
      onOk={submit}
      confirmLoading={mutation.isPending}
      okText={t('common.save')}
      destroyOnHidden
    >
      <OperationFilterFields value={filter} onChange={setFilter} />
    </Modal>
  );
}

/** Shared by the URL upload and the policy editor: parity with the backend @Min(1). */
function RefreshIntervalField() {
  const { t } = useTranslation();
  return (
    <Form.Item
      name="refresh_interval_minutes"
      label={t('apiGov.settings.refreshInterval')}
      extra={t('apiGov.settings.refreshIntervalHint')}
      rules={[{ type: 'number', min: 1, message: t('apiGov.settings.intervalMin') }]}
    >
      <InputNumber
        className="u-w-full"
        precision={0}
        placeholder={t('apiGov.settings.autoRefreshOffPlaceholder')}
      />
    </Form.Item>
  );
}

function AutoRefreshSummary({ schema }: { schema: ApiSchema }) {
  const { t } = useTranslation();
  return (
    <div>
      <Typography.Text>
        {schema.refresh_interval_minutes != null
          ? t('apiGov.settings.autoRefreshEvery', { minutes: schema.refresh_interval_minutes })
          : t('apiGov.settings.autoRefreshOff')}
        {schema.auto_accept_additions && ` · ${t('apiGov.settings.autoAcceptOn')}`}
        {schema.last_refresh_at &&
          ` · ${t('apiGov.settings.lastRefreshed', { time: fmtDate(schema.last_refresh_at) })}`}
      </Typography.Text>
      {schema.last_refresh_error && (
        <Typography.Text type="danger" className="u-block">
          {schema.last_refresh_error}
        </Typography.Text>
      )}
    </div>
  );
}

interface RefreshPolicyValues {
  refresh_interval_minutes: number | null;
  auto_accept_additions: boolean;
}

function EditRefreshPolicyModal({
  connectorId,
  schema,
  onClose,
}: {
  connectorId: string;
  schema: ApiSchema | null;
  onClose: () => void;
}) {
  const { t } = useTranslation();
  const { message } = App.useApp();
  const queryClient = useQueryClient();
  const [form] = Form.useForm<RefreshPolicyValues>();
  const autoAccept = Form.useWatch('auto_accept_additions', form);
  const mutation = useMutation({
    mutationFn: (values: RefreshPolicyValues) =>
      updateApiSchemaRefreshPolicy(
        connectorId,
        schema!.id,
        values.refresh_interval_minutes ?? null,
        values.auto_accept_additions ?? false,
      ),
    onSuccess: () => {
      message.success(t('apiGov.settings.autoRefreshUpdated'));
      queryClient.invalidateQueries({ queryKey: apiConnectorKeys.schemas(connectorId) });
      onClose();
    },
    onError: (err) => showApiError(message, err, (e) => apiErrorMessage(e, () => t('apiGov.error'))),
  });
  return (
    <Modal
      open={schema !== null}
      title={t('apiGov.settings.autoRefreshEdit')}
      onCancel={onClose}
      onOk={() =>
        form
          .validateFields()
          .then((values) => mutation.mutate(values))
          .catch(() => undefined)
      }
      confirmLoading={mutation.isPending}
      okText={t('common.save')}
      destroyOnHidden
    >
      <Form
        form={form}
        name="schema-refresh-policy"
        layout="vertical"
        clearOnDestroy
        initialValues={{
          refresh_interval_minutes: schema?.refresh_interval_minutes ?? null,
          auto_accept_additions: schema?.auto_accept_additions ?? false,
        }}
      >
        <RefreshIntervalField />
        <Form.Item
          name="auto_accept_additions"
          valuePropName="checked"
          extra={t('apiGov.settings.autoAcceptAdditionsHint')}
        >
          <Checkbox>{t('apiGov.settings.autoAcceptAdditions')}</Checkbox>
        </Form.Item>
        {autoAccept && (
          <Alert type="warning" showIcon title={t('apiGov.settings.autoAcceptAdditionsWarning')} />
        )}
      </Form>
    </Modal>
  );
}

function SchemaTab({ connectorId }: { connectorId: string }) {
  const { t } = useTranslation();
  const { message } = App.useApp();
  const queryClient = useQueryClient();
  const [schemaType, setSchemaType] = useState<ApiSchemaType>('OPENAPI');
  const [source, setSource] = useState<'paste' | 'upload' | 'url'>('paste');
  const [content, setContent] = useState('');
  const [fileName, setFileName] = useState('');
  const [fileError, setFileError] = useState<string | null>(null);
  const [sourceUrl, setSourceUrl] = useState('');
  const [filter, setFilter] = useState<ApiOperationFilter>(EMPTY_FILTER);
  const [preview, setPreview] = useState<ApiSchemaFilterPreview | null>(null);
  const [imported, setImported] = useState<{ kept: number; total: number } | null>(null);
  const [editing, setEditing] = useState<ApiSchema | null>(null);
  const [editingRefresh, setEditingRefresh] = useState<ApiSchema | null>(null);
  const [refreshForm] = Form.useForm<{ refresh_interval_minutes: number | null }>();
  const schemasQuery = useQuery({
    queryKey: apiConnectorKeys.schemas(connectorId),
    queryFn: () => listApiSchemas(connectorId),
  });
  const failure = useLoadFailure(schemasQuery);
  const invalidate = () => {
    queryClient.invalidateQueries({ queryKey: apiConnectorKeys.schemas(connectorId) });
    queryClient.invalidateQueries({ queryKey: apiConnectorKeys.operations(connectorId) });
    queryClient.invalidateQueries({ queryKey: apiConnectorKeys.detail(connectorId) });
  };
  const payload = () => ({
    schema_type: schemaType,
    raw_content: source === 'url' ? '' : content,
    source_url: source === 'url' ? sourceUrl.trim() : null,
    filter: filterIsEmpty(filter) ? null : filter,
  });
  const uploadMutation = useMutation({
    mutationFn: (refreshIntervalMinutes: number | null) =>
      uploadApiSchema(connectorId, {
        ...payload(),
        // Scheduled refresh is only valid for a URL source (backend 422 otherwise).
        ...(source === 'url' ? { refresh_interval_minutes: refreshIntervalMinutes } : {}),
      }),
    onSuccess: (schema) => {
      message.success(t('apiGov.settings.uploaded'));
      setImported({ kept: schema.operation_count, total: schema.total_operation_count });
      setContent('');
      setFileName('');
      setFileError(null);
      setSourceUrl('');
      setPreview(null);
      if (source === 'url') refreshForm.resetFields();
      invalidate();
    },
    onError: (err) => showApiError(message, err, (e) => apiErrorMessage(e, () => t('apiGov.error'))),
  });
  const previewMutation = useMutation({
    mutationFn: () => previewApiSchemaFilter(connectorId, payload()),
    onSuccess: (result) => setPreview(result),
    onError: (err) => showApiError(message, err, (e) => apiErrorMessage(e, () => t('apiGov.error'))),
  });
  const runUpload = async () => {
    const violation = filterViolation(filter);
    if (violation) {
      message.error(t(violation));
      return;
    }
    let refreshIntervalMinutes: number | null = null;
    if (source === 'url') {
      try {
        const values = await refreshForm.validateFields();
        refreshIntervalMinutes = values.refresh_interval_minutes ?? null;
      } catch {
        return; // the Form.Item renders the validation message
      }
    }
    uploadMutation.mutate(refreshIntervalMinutes);
  };
  const runPreview = () => {
    const violation = filterViolation(filter);
    if (violation) {
      message.error(t(violation));
      return;
    }
    previewMutation.mutate();
  };
  const canUpload = source === 'url' ? !!sourceUrl.trim() : !!content.trim();
  const deleteMutation = useMutation({
    mutationFn: (schemaId: string) => deleteApiSchema(connectorId, schemaId),
    onSuccess: () => {
      message.success(t('apiGov.settings.schemaDeleted'));
      invalidate();
    },
    onError: (err) => showApiError(message, err, (e) => apiErrorMessage(e, () => t('apiGov.error'))),
  });
  return (
    <div className="u-flex u-col u-gap-4 u-max-w-form">
      <Select<ApiSchemaType>
        style={{ width: 240 }}
        value={schemaType}
        onChange={setSchemaType}
        options={enumOptions(API_SCHEMA_TYPES, apiSchemaTypeLabel, t)}
        aria-label={t('apiGov.settings.schemaType')}
      />
      {schemaType === 'POSTMAN_COLLECTION' && (
        <Alert
          type="warning"
          showIcon
          title={t('apiGov.settings.postmanCaveatTitle')}
          description={
            <>
              <div>{t('apiGov.settings.postmanInferredSchemas')}</div>
              <div>{t('apiGov.settings.postmanCredentialsIgnored')}</div>
            </>
          }
        />
      )}
      <Segmented
        value={source}
        onChange={(v) => setSource(v as 'paste' | 'upload' | 'url')}
        options={[
          { value: 'paste', label: t('apiGov.settings.schemaSourcePaste') },
          { value: 'upload', label: t('apiGov.settings.schemaSourceUpload') },
          { value: 'url', label: t('apiGov.settings.schemaSourceUrl') },
        ]}
      />
      {source === 'paste' && (
        <Input.TextArea
          rows={8}
          value={content}
          onChange={(e) => setContent(e.target.value)}
          placeholder={t('apiGov.settings.schemaContent')}
        />
      )}
      {source === 'upload' && (
        <>
          <Upload.Dragger
            multiple={false}
            maxCount={1}
            showUploadList={false}
            accept=".json,.yaml,.yml,.wsdl,.xml,.graphql,.graphqls,.proto,.postman_collection.json"
            beforeUpload={(file) => {
              setFileError(null);
              if (file.size > MAX_SCHEMA_FILE_BYTES) {
                setFileError(t('apiGov.settings.schemaFileTooLarge'));
                return Upload.LIST_IGNORE;
              }
              void file.text().then((text) => {
                setContent(text);
                setFileName(file.name);
              });
              return false; // read client-side; the document is POSTed as raw_content
            }}
          >
            <p className="ant-upload-drag-icon">
              <InboxOutlined />
            </p>
            <p className="ant-upload-text">{fileName || t('apiGov.settings.schemaFileDragHint')}</p>
            <p className="ant-upload-hint">{t('apiGov.settings.schemaFileFormats')}</p>
          </Upload.Dragger>
          {fileError && <Alert type="error" showIcon title={fileError} />}
        </>
      )}
      {source === 'url' && (
        <Input
          value={sourceUrl}
          onChange={(e) => setSourceUrl(e.target.value)}
          placeholder={t('apiGov.settings.schemaUrlPlaceholder')}
          aria-label={t('apiGov.settings.schemaUrl')}
        />
      )}
      {source === 'url' && (
        <Form form={refreshForm} name="schema-refresh-interval" layout="vertical">
          <RefreshIntervalField />
        </Form>
      )}
      <Collapse
        ghost
        items={[
          {
            key: 'filter',
            label: t('apiGov.settings.filterSection'),
            children: <OperationFilterFields value={filter} onChange={setFilter} />,
          },
        ]}
      />
      {preview && (
        <div style={{ borderLeft: '3px solid var(--accent)', paddingLeft: 12 }}>
          <Typography.Text strong>
            {t('apiGov.settings.filterKeepsOf', { kept: preview.kept_count, total: preview.total_count })}
          </Typography.Text>
          {preview.excluded.length > 0 && (
            <DataTable<ApiOperation>
              rowKey="operation_id"
              size="small"
              pagination={false}
              style={{ marginTop: 8 }}
              dataSource={preview.excluded}
              columns={[
                { title: t('apiGov.settings.operationId'), dataIndex: 'operation_id' },
                { title: t('apiGov.settings.verb'), dataIndex: 'verb' },
                { title: t('apiGov.settings.path'), dataIndex: 'path' },
              ]}
            />
          )}
        </div>
      )}
      {imported && (
        <Typography.Text type="secondary">
          {t('apiGov.settings.filterImportedOf', { kept: imported.kept, total: imported.total })}
        </Typography.Text>
      )}
      <Space>
        <Button
          type="primary"
          disabled={!canUpload}
          loading={uploadMutation.isPending}
          onClick={() => void runUpload()}
        >
          {t('apiGov.settings.uploadSchema')}
        </Button>
        <Button disabled={!canUpload} loading={previewMutation.isPending} onClick={runPreview}>
          {t('apiGov.settings.filterPreview')}
        </Button>
      </Space>
      <DataTable<ApiSchema>
        rowKey="id"
        size="small"
        pagination={false}
        skeleton={schemasQuery.isPending}
        failure={failure}
        errorTitle={t('apiGov.settings.schemasLoadError')}
        emptyTitle={t('apiGov.settings.noSchemas')}
        emptyDescription={t('apiGov.settings.noSchemasDescription')}
        dataSource={schemasQuery.data ?? []}
        columns={[
          { title: t('apiGov.settings.schemaType'), dataIndex: 'schema_type', render: (s: ApiSchemaType) => apiSchemaTypeLabel(t, s) },
          {
            title: t('apiGov.settings.operations'),
            key: 'ops',
            render: (_: unknown, row: ApiSchema) =>
              row.operation_filter
                ? t('apiGov.settings.filterKeepsOf', { kept: row.operation_count, total: row.total_operation_count })
                : row.operation_count,
          },
          {
            title: t('apiGov.settings.autoRefresh'),
            key: 'auto_refresh',
            render: (_: unknown, row: ApiSchema) =>
              row.source_url ? <AutoRefreshSummary schema={row} /> : '—',
          },
          {
            title: t('apiGov.settings.detectedAuth'),
            key: 'detected_auth',
            render: (_: unknown, row: ApiSchema) =>
              row.detected_auth_method ? (
                <Tag>{apiAuthMethodLabel(t, row.detected_auth_method)}</Tag>
              ) : (
                <Typography.Text type="secondary">
                  {t('apiGov.settings.detectedAuthNone')}
                </Typography.Text>
              ),
          },
          { title: '', key: 'a', render: (_: unknown, row: ApiSchema) => (
            <Space>
              <Button size="small" onClick={() => setEditing(row)}>
                {t('apiGov.settings.filterEdit')}
              </Button>
              {row.source_url && (
                <Button size="small" onClick={() => setEditingRefresh(row)}>
                  {t('apiGov.settings.autoRefreshEdit')}
                </Button>
              )}
              <Button size="small" danger loading={deleteMutation.isPending} onClick={() => deleteMutation.mutate(row.id)}>
                {t('common.delete')}
              </Button>
            </Space>
          ) },
        ]}
      />
      <EditFilterModal connectorId={connectorId} schema={editing} onClose={() => setEditing(null)} />
      <EditRefreshPolicyModal
        connectorId={connectorId}
        schema={editingRefresh}
        onClose={() => setEditingRefresh(null)}
      />
    </div>
  );
}

function OperationsTab({ connectorId }: { connectorId: string }) {
  const { t } = useTranslation();
  const opsQuery = useQuery({
    queryKey: apiConnectorKeys.operations(connectorId),
    queryFn: () => listApiOperations(connectorId),
  });
  const failure = useLoadFailure(opsQuery);
  const [editing, setEditing] = useState<ApiOperation | null>(null);
  return (
    <>
      <DataTable<ApiOperation>
        rowKey="operation_id"
        size="small"
        pagination={false}
        skeleton={opsQuery.isPending}
        failure={failure}
        errorTitle={t('apiGov.settings.operationsLoadError')}
        dataSource={opsQuery.data ?? []}
        emptyTitle={t('apiGov.settings.noOperations')}
        columns={[
          { title: t('apiGov.settings.operationId'), dataIndex: 'operation_id' },
          { title: t('apiGov.settings.verb'), dataIndex: 'verb' },
          { title: t('apiGov.settings.path'), dataIndex: 'path' },
          {
            title: t('apiGov.settings.readWrite'),
            dataIndex: 'write',
            render: (write: boolean) =>
              write ? <StatusTag tone="warning">{t('apiGov.settings.write')}</StatusTag> : <StatusTag tone="success">{t('apiGov.settings.read')}</StatusTag>,
          },
          {
            title: t('apiGov.pagination.column'),
            key: 'pagination',
            render: (_: unknown, row) => (
              <Space>
                {row.pagination && row.pagination_source ? (
                  <>
                    <StatusTag tone={row.pagination_source === 'OPERATION' ? 'info' : 'neutral'}>
                      {apiPaginationStrategyLabel(t, row.pagination.strategy)}
                    </StatusTag>
                    <span className="muted u-text-xs">
                      {apiPaginationSourceLabel(t, row.pagination_source)}
                    </span>
                  </>
                ) : (
                  <span className="muted">—</span>
                )}
                <Button
                  size="small"
                  aria-label={t('apiGov.pagination.configureAria', { operation: row.operation_id })}
                  onClick={() => setEditing(row)}
                >
                  {t('apiGov.pagination.configure')}
                </Button>
              </Space>
            ),
          },
        ]}
      />
      <ApiOperationPaginationModal
        connectorId={connectorId}
        operation={editing}
        onClose={() => setEditing(null)}
      />
    </>
  );
}
