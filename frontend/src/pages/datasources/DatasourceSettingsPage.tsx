import { useMemo, useState } from 'react';
import { App, Button, Form, Input, InputNumber, Select, Skeleton, Switch } from 'antd';
import {
  ArrowLeftOutlined,
  CheckOutlined,
  CopyOutlined,
  DeleteOutlined,
  LoadingOutlined,
  PlayCircleOutlined,
  PlusOutlined,
} from '@ant-design/icons';
import { isAxiosError } from 'axios';
import { useNavigate, useParams } from 'react-router-dom';
import { useUrlTab } from '@/hooks/useUrlTab';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { DataTable, GroupedTabs, Page, Section, groupedTabId, UnsavedChangesGuard, useDirtyState } from '@/components/layout';
import { BytesInput } from '@/components/common/BytesInput';
import { PageHeader } from '@/components/common/PageHeader';
import { EmptyState } from '@/components/common/EmptyState';
import { StatusPill } from '@/components/common/StatusPill';
import { QueryTypePill } from '@/components/common/QueryTypePill';
import { SchemaObjectTree } from '@/components/datasources/SchemaObjectTree';
import { SampleDataDrawer } from '@/components/datasources/SampleDataDrawer';
import { PermissionMatrix } from '@/components/datasources/access/PermissionMatrix';
import { EffectivePermissionExplorer } from '@/components/access/EffectivePermissionExplorer';
import { usePermission } from '@/utils/permissions';
import { timeAgo } from '@/utils/dateFormat';
import {
  apiErrorMessage,
  connectionTestFailure,
  datasourceSecretRequired,
} from '@/utils/apiErrors';
import {
  aiProviderLabel,
  dbTypeLabel,
  BYTES_CAP_MISSING_ESTIMATE_ACTIONS,
  bytesCapMissingEstimateLabel,
} from '@/utils/enumLabels';
import {
  datasourceEnvironmentOptions,
  toEnvironmentFormValue,
  toEnvironmentUpdate,
  type DatasourceEnvironmentFormValue,
} from '@/utils/datasourceEnvironment';
import { showApiError } from '@/utils/showApiError';
import { BYTES_CAP_MIN, supportsBytesCap, toBytesCapUpdate } from '@/utils/bytesCap';
import { secretReferenceHelp, secretReferenceRule } from '@/utils/secretReference';
import { SEARCH_ENGINES } from '@/utils/dbTypeGroups';
import { useSecretProviders } from '@/hooks/useSecretProviders';
import { userDisplay } from '@/utils/userDisplay';
import {
  datasourceKeys,
  deleteDatasource,
  getDatasource,
  listPermissions,
  testConnection,
  testReplicaConnection,
  updateDatasource,
} from '@/api/datasources';
import { ConnectionFailureAlert } from '@/components/datasources/ConnectionFailureAlert';
import { ConnectionTester } from '@/components/datasources/ConnectionTester';
import type { ConnectionTestFailure, ConnectionTestResult } from '@/types/api';
import { aiConfigKeys, listAiConfigs } from '@/api/admin';
import { listQueries, queryKeys, type QueryListFilters } from '@/api/queries';
import { listReviewPlans, reviewPlanKeys } from '@/api/reviewPlans';
import { ErDiagramTab } from '@/components/datasources/ErDiagramTab';
import { MaskingTab } from '@/components/datasources/MaskingTab';
import { listMaskingPolicies, maskingPolicyKeys } from '@/api/maskingPolicies';
import { ExportPolicyTab } from '@/components/datasources/ExportPolicyTab';
import { exportPolicyKeys, listExportPolicies } from '@/api/exportPolicies';
import { ReviewersTab } from '@/components/datasources/ReviewersTab';
import { datasourceReviewerKeys, listReviewers } from '@/api/datasourceReviewers';
import { RowSecurityTab } from '@/components/datasources/RowSecurityTab';
import { RowLimitTab } from '@/components/datasources/RowLimitTab';
import { listRowLimitPolicies, rowLimitPolicyKeys } from '@/api/rowLimitPolicies';
import { DataBudgetTab } from '@/components/datasources/DataBudgetTab';
import { dataBudgetKeys, listDataBudgets } from '@/api/dataBudgets';
import {
  listRowSecurityPolicies,
  rowSecurityPolicyKeys,
} from '@/api/rowSecurityPolicies';
import { ChangeLedgerTab } from '@/components/datasources/ChangeLedgerTab';
import { ClassificationTab } from '@/components/datasources/ClassificationTab';
import { DiscoveryTab } from '@/components/datasources/DiscoveryTab';
import { discoveryKeys, fetchDiscoveryFindings } from '@/api/discovery';
import {
  dataClassificationKeys,
  listClassificationTags,
} from '@/api/dataClassifications';
import { useSchemaIntrospect } from '@/hooks/useSchemaIntrospect';
import type { DataClassification, Datasource, UpdateDatasourceInput } from '@/types/api';
import { noUrlCredentialsRule } from '@/utils/jdbcUrlCredentials';

const SETTINGS_TABS = [
  'config',
  'permissions',
  'reviewers',
  'effective-access',
  'schema',
  'masking',
  'row-security',
  'row-limits',
  'data-budgets',
  'export-policy',
  'classification',
  'discovery',
  'change-ledger',
  'er-diagram',
  'activity',
] as const;

const SETTINGS_PANEL_ID = 'datasource-settings-panel';

export function DatasourceSettingsPage() {
  const { t } = useTranslation();
  const { id } = useParams<{ id: string }>();
  const navigate = useNavigate();
  const { message, modal } = App.useApp();
  const queryClient = useQueryClient();
  const [tab, setTab] = useUrlTab(SETTINGS_TABS, 'config');
  const canManageAccess = usePermission('DATASOURCE_PERMISSION_MANAGE');
  const canManageChangeLedger = usePermission('RETENTION_POLICY_MANAGE');

  const dsQuery = useQuery({
    queryKey: id ? datasourceKeys.detail(id) : ['datasources', 'detail', 'idle'],
    queryFn: () => getDatasource(id!),
    enabled: !!id,
    retry: false,
  });

  const permissionsQuery = useQuery({
    queryKey: id ? datasourceKeys.permissions(id) : ['datasources', 'permissions', 'idle'],
    queryFn: () => listPermissions(id!),
    enabled: !!id,
  });

  const reviewersQuery = useQuery({
    queryKey: id ? datasourceReviewerKeys.list(id) : ['datasourceReviewers', 'list', 'idle'],
    queryFn: () => listReviewers(id!),
    enabled: !!id && canManageAccess,
  });

  const maskingPoliciesQuery = useQuery({
    queryKey: id ? maskingPolicyKeys.list(id) : ['masking-policies', 'list', 'idle'],
    queryFn: () => listMaskingPolicies(id!),
    enabled: !!id,
  });
  const exportPoliciesQuery = useQuery({
    queryKey: id ? exportPolicyKeys.list(id) : ['export-policies', 'list', 'idle'],
    queryFn: () => listExportPolicies(id!),
    enabled: !!id,
  });

  const rowSecurityPoliciesQuery = useQuery({
    queryKey: id ? rowSecurityPolicyKeys.list(id) : ['row-security-policies', 'list', 'idle'],
    queryFn: () => listRowSecurityPolicies(id!),
    enabled: !!id,
  });

  const rowLimitPoliciesQuery = useQuery({
    queryKey: id ? rowLimitPolicyKeys.list(id) : ['row-limit-policies', 'list', 'idle'],
    queryFn: () => listRowLimitPolicies(id!),
    enabled: !!id,
  });

  const dataBudgetsQuery = useQuery({
    queryKey: id ? dataBudgetKeys.list(id) : ['data-budgets', 'list', 'idle'],
    queryFn: () => listDataBudgets(id!),
    enabled: !!id,
  });

  const classificationTagsQuery = useQuery({
    queryKey: id ? dataClassificationKeys.list(id) : ['data-classifications', 'list', 'idle'],
    queryFn: () => listClassificationTags(id!),
    enabled: !!id,
  });

  const discoveryPendingQuery = useQuery({
    queryKey: id
      ? discoveryKeys.findings(id, { status: 'PENDING', page: 0, size: 1 })
      : ['discovery', 'findings', 'idle'],
    queryFn: () => fetchDiscoveryFindings(id!, { status: 'PENDING', page: 0, size: 1 }),
    enabled: !!id,
  });

  const testMutation = useMutation({
    mutationFn: () => testConnection(id!),
    onSuccess: (result) => {
      if (result.ok) {
        message.success(t('datasources.settings.connection_ok', { ms: result.latency_ms }));
      }
    },
  });

  const deleteMutation = useMutation({
    mutationFn: () => deleteDatasource(id!),
    onSuccess: () => {
      void queryClient.invalidateQueries({ queryKey: datasourceKeys.lists() });
      message.success(t('datasources.settings.delete_success'));
      navigate('/datasources');
    },
    onError: (err) => {
      showApiError(message, err, (e) => apiErrorMessage(e, () => t('datasources.settings.delete_error')));
    },
  });

  const onTest = () => testMutation.mutate();

  const onDelete = () => {
    if (!dsQuery.data) return;
    modal.confirm({
      title: t('datasources.settings.delete_confirm_title'),
      content: t('datasources.settings.delete_confirm_body', { name: dsQuery.data.name }),
      okType: 'danger',
      okText: t('datasources.settings.soft_delete'),
      cancelText: t('common.cancel'),
      onOk: () => deleteMutation.mutateAsync(),
    });
  };

  if (dsQuery.isLoading) {
    return (
      <div className="u-p-10 u-text-center">
        <div className="muted">{t('datasources.settings.loading')}</div>
      </div>
    );
  }

  if (dsQuery.isError || !dsQuery.data) {
    const status = isAxiosError(dsQuery.error) ? dsQuery.error.response?.status : undefined;
    const isNotFound = status === 404;
    return (
      <div className="u-p-10 u-text-center">
        <div className="muted">
          {isNotFound
            ? t('datasources.settings.not_found_message')
            : t('datasources.settings.load_error')}
        </div>
        <Button onClick={() => navigate('/datasources')} className="u-mt-3">
          {t('datasources.settings.back_to_list')}
        </Button>
      </div>
    );
  }

  const ds = dsQuery.data;
  const permissionsCount = permissionsQuery.data?.length ?? 0;
  const reviewersCount = reviewersQuery.data?.length ?? 0;
  const maskingCount = maskingPoliciesQuery.data?.length ?? 0;
  const rowSecurityCount = rowSecurityPoliciesQuery.data?.length ?? 0;
  const exportPolicyCount = exportPoliciesQuery.data?.length ?? 0;
  const rowLimitCount = rowLimitPoliciesQuery.data?.length ?? 0;
  const dataBudgetCount = dataBudgetsQuery.data?.length ?? 0;
  const classificationCount = classificationTagsQuery.data?.length ?? 0;
  const discoveryPendingCount = discoveryPendingQuery.data?.total_elements ?? 0;
  let testFailure: ConnectionTestFailure | null = null;
  if (testMutation.isError) {
    testFailure = connectionTestFailure(testMutation.error, ds);
  } else if (testMutation.data && !testMutation.data.ok) {
    testFailure = {
      kind: 'OTHER',
      reason: null,
      detail: testMutation.data.message ?? '',
      traceId: null,
    };
  }
  const testIcon =
    testMutation.isPending ? (
      <LoadingOutlined />
    ) : testMutation.data?.ok ? (
      <CheckOutlined className="u-fg-success" />
    ) : (
      <PlayCircleOutlined />
    );

  return (
    <Page>
      <PageHeader
        docsAnchor="cfg-datasources"
        breadcrumbs={[t('datasources.list.title'), ds.name]}
        title={ds.name}
        subtitle={
          <>
            <span className="mono">{dbTypeLabel(t, ds.db_type)}</span> · {ds.host}:{ds.port} /{' '}
            {ds.database_name}
          </>
        }
        actions={
          <>
            <Button icon={<ArrowLeftOutlined />} onClick={() => navigate('/datasources')}>
              {t('datasources.settings.back_button')}
            </Button>
            <Button
              icon={<CopyOutlined />}
              onClick={() => navigate(`/datasources/new?from=${ds.id}`)}
            >
              {t('common.duplicate')}
            </Button>
            <Button icon={testIcon} onClick={onTest} disabled={testMutation.isPending}>
              {testMutation.data?.ok
                ? t('datasources.settings.connection_ok', { ms: testMutation.data.latency_ms })
                : t('datasources.settings.test_connection')}
            </Button>
          </>
        }
      />
      {testFailure && (
        <div className="u-px-gutter u-mt-4 u-mb-4">
          <ConnectionFailureAlert failure={testFailure} onClose={() => testMutation.reset()} />
        </div>
      )}
      <div className="af-split">
        <GroupedTabs
          ariaLabel={t('datasources.settings.tabs_label')}
          panelId={SETTINGS_PANEL_ID}
          activeKey={tab}
          onChange={setTab}
          groups={[
            {
              key: 'general',
              label: t('datasources.settings.group_general'),
              items: [
                { key: 'config', label: t('datasources.settings.tab_config') },
                { key: 'schema', label: t('datasources.settings.tab_schema') },
                { key: 'er-diagram', label: t('datasources.settings.tab_er_diagram') },
                { key: 'activity', label: t('datasources.settings.tab_activity') },
              ],
            },
            {
              key: 'access',
              label: t('datasources.settings.group_access'),
              items: [
                {
                  key: 'permissions',
                  label: t('datasources.settings.tab_permissions', { count: permissionsCount }),
                },
                ...(canManageAccess
                  ? [
                      {
                        key: 'reviewers',
                        label: t('datasources.settings.tab_reviewers', { count: reviewersCount }),
                      },
                      {
                        key: 'effective-access',
                        label: t('datasources.settings.tab_effective_access'),
                      },
                    ]
                  : []),
              ],
            },
            {
              key: 'protection',
              label: t('datasources.settings.group_protection'),
              items: [
                {
                  key: 'masking',
                  label: t('datasources.settings.tab_masking', { count: maskingCount }),
                },
                {
                  key: 'row-security',
                  label: t('datasources.settings.tab_row_security', { count: rowSecurityCount }),
                },
                {
                  key: 'classification',
                  label: t('datasources.settings.tab_classification', {
                    count: classificationCount,
                  }),
                },
                {
                  key: 'discovery',
                  label: t('datasources.settings.tab_discovery', { count: discoveryPendingCount }),
                },
                ...(canManageChangeLedger
                  ? [
                      {
                        key: 'change-ledger',
                        label: t('datasources.settings.tab_change_ledger'),
                      },
                    ]
                  : []),
              ],
            },
            {
              key: 'limits',
              label: t('datasources.settings.group_limits'),
              items: [
                {
                  key: 'row-limits',
                  label: t('datasources.settings.tab_row_limits', { count: rowLimitCount }),
                },
                {
                  key: 'data-budgets',
                  label: t('datasources.settings.tab_data_budgets', { count: dataBudgetCount }),
                },
                {
                  key: 'export-policy',
                  label: t('datasources.settings.tab_export_policy', { count: exportPolicyCount }),
                },
              ],
            },
          ]}
        />
      <div
        className="af-split-panel"
        role="tabpanel"
        id={SETTINGS_PANEL_ID}
        aria-labelledby={groupedTabId(SETTINGS_PANEL_ID, tab)}
      >
        {tab === 'config' && (
          <ConfigTab
            ds={ds}
            onDelete={onDelete}
            deletePending={deleteMutation.isPending}
            // The last test ran against the settings this save replaced.
            onSaved={() => testMutation.reset()}
          />
        )}
        {tab === 'permissions' && (
          <div className="u-p-gutter">
            <PermissionMatrix
              dsId={ds.id}
              dbType={ds.db_type}
              maxRowsPerQuery={ds.max_rows_per_query}
            />
          </div>
        )}
        {tab === 'reviewers' && canManageAccess && (
          <ReviewersTab dsId={ds.id} hasReviewPlan={Boolean(ds.review_plan_id)} />
        )}
        {tab === 'schema' && <SchemaTab dsId={ds.id} />}
        {tab === 'masking' && <MaskingTab dsId={ds.id} />}
        {tab === 'row-security' && <RowSecurityTab dsId={ds.id} />}
        {tab === 'row-limits' && <RowLimitTab dsId={ds.id} />}
        {tab === 'data-budgets' && <DataBudgetTab dsId={ds.id} />}
        {tab === 'export-policy' && <ExportPolicyTab dsId={ds.id} />}
        {tab === 'classification' && <ClassificationTab dsId={ds.id} />}
        {tab === 'discovery' && <DiscoveryTab dsId={ds.id} />}
        {tab === 'change-ledger' && canManageChangeLedger && <ChangeLedgerTab dsId={ds.id} />}
        {tab === 'er-diagram' && <ErDiagramTab dsId={ds.id} />}
        {tab === 'effective-access' && canManageAccess && (
          <div className="u-p-gutter">
            <EffectivePermissionExplorer datasourceId={ds.id} />
          </div>
        )}
        {tab === 'activity' && <ActivityTab dsId={ds.id} />}
      </div>
      </div>
    </Page>
  );
}

interface ConfigTabProps {
  ds: Datasource;
  onDelete: () => void;
  deletePending: boolean;
  onSaved: () => void;
}

interface ReplicaFormRow {
  id?: string;
  jdbc_url: string;
  username?: string;
  password?: string;
}

type SettingsFormValues = Omit<UpdateDatasourceInput, 'read_replicas' | 'environment'> & {
  read_replicas: ReplicaFormRow[];
  environment: DatasourceEnvironmentFormValue;
};

function ConfigTab({ ds, onDelete, deletePending, onSaved }: ConfigTabProps) {
  const { t } = useTranslation();
  const { dirty, markDirty, markClean } = useDirtyState();
  const { message } = App.useApp();
  const queryClient = useQueryClient();
  const [form] = Form.useForm<SettingsFormValues>();

  const reviewPlansQuery = useQuery({
    queryKey: reviewPlanKeys.lists(),
    queryFn: listReviewPlans,
  });

  const secretProviders = useSecretProviders();
  const secretRefHelp = secretReferenceHelp(secretProviders, t);
  const secretRefRule = secretReferenceRule(secretProviders, t);
  // Which connection fields exist is db_type-specific, and a required rule on a field the create
  // wizard never collects makes every save from this page fail validation. These flags mirror
  // DatasourceCreateWizardPage one-for-one:
  //   SNOWFLAKE  — account host; the port is always 443 and never stored, and the credential may
  //                be a multi-line PKCS#8 PEM, optionally passphrase-protected (#632)
  //   DATABRICKS — workspace host, no port; a PAT replaces the username, catalog is optional
  //   BIGQUERY   — cloud credentials: no host, no port, and a service-account JSON instead of a
  //                username (database_name is the GCP project)
  //   DYNAMODB   — cloud credentials: no host, no port (database_name is the AWS region and the
  //                username is the access key id, so both stay required)
  //   search     — API-key auth stores a blank username, and the index pattern is optional
  const isSnowflake = ds.db_type === 'SNOWFLAKE';
  const isDatabricks = ds.db_type === 'DATABRICKS';
  const isBigQuery = ds.db_type === 'BIGQUERY';
  const isDynamoDb = ds.db_type === 'DYNAMODB';
  const isSearchEngine = SEARCH_ENGINES.includes(ds.db_type);
  const hasHost = !isBigQuery && !isDynamoDb;
  const hasPort = !isSnowflake && !isDatabricks && !isBigQuery && !isDynamoDb;
  const hasUsername = !isBigQuery && !isDatabricks;
  const usernameRequired = !isSearchEngine;
  const databaseNameRequired = !isSearchEngine && !isDatabricks;

  const initialValues: SettingsFormValues = {
    name: ds.name,
    host: ds.host ?? undefined,
    port: ds.port ?? undefined,
    database_name: ds.database_name ?? undefined,
    // Blank for the cloud-credential dialects; undefined so it JSON-drops and the backend's
    // `command.username() != null` keeps the stored value (an empty string trips @Size(min = 1)).
    username: ds.username || undefined,
    ssl_mode: ds.ssl_mode,
    connection_pool_size: ds.connection_pool_size,
    max_rows_per_query: ds.max_rows_per_query,
    review_plan_id: ds.review_plan_id ?? null,
    ai_analysis_enabled: ds.ai_analysis_enabled,
    ai_config_id: ds.ai_config_id ?? null,
    text_to_sql_enabled: ds.text_to_sql_enabled,
    read_replicas: ds.read_replicas.map((r) => ({
      id: r.id,
      jdbc_url: r.jdbc_url,
      username: r.username ?? '',
      password: '',
    })),
    result_cache_enabled: ds.result_cache_enabled,
    result_cache_ttl_seconds: ds.result_cache_ttl_seconds ?? undefined,
    environment: toEnvironmentFormValue(ds.environment),
    max_bytes_scanned_per_query: ds.max_bytes_scanned_per_query ?? null,
    bytes_cap_missing_estimate: ds.bytes_cap_missing_estimate ?? 'REQUIRE_REVIEW',
    active: ds.active,
  };
  const bytesCapSupported = supportsBytesCap(ds.db_type);

  const [replicaResults, setReplicaResults] = useState<
    Record<number, { result?: ConnectionTestResult; failure?: ConnectionTestFailure }>
  >({});
  const testReplicaMutation = useMutation({
    mutationFn: (index: number) => {
      const rows = (form.getFieldValue('read_replicas') ?? []) as ReplicaFormRow[];
      const row = rows[index] ?? { jdbc_url: '' };
      const password = row.password?.trim() ? row.password : undefined;
      return testReplicaConnection(ds.id, {
        jdbc_url: row.jdbc_url ?? '',
        username: row.username ?? '',
        password,
        // Always name a saved endpoint: the server falls back to its stored password when none is
        // typed, and swaps its stored URL back in when the URL is the masked one it returned (#1520).
        replica_id: row.id || undefined,
      });
    },
    onMutate: (index: number) => {
      setReplicaResults((prev) => ({ ...prev, [index]: {} }));
    },
    onSuccess: (result, index) => {
      setReplicaResults((prev) => ({ ...prev, [index]: { result } }));
      if (result.ok) {
        message.success(t('datasources.settings.replica_connection_ok', { ms: result.latency_ms }));
      }
    },
    onError: (err: unknown, index) => {
      setReplicaResults((prev) => ({
        ...prev,
        [index]: { failure: connectionTestFailure(err, ds) },
      }));
    },
  });

  const aiConfigsQuery = useQuery({
    queryKey: aiConfigKeys.lists(),
    queryFn: listAiConfigs,
  });

  const updateMutation = useMutation({
    mutationFn: (values: UpdateDatasourceInput) => updateDatasource(ds.id, values),
    onSuccess: (updated) => {
      markClean();
      onSaved();
      queryClient.setQueryData(datasourceKeys.detail(ds.id), updated);
      void queryClient.invalidateQueries({ queryKey: datasourceKeys.lists() });
      message.success(t('datasources.settings.save_success'));
    },
    onError: (err) => {
      // A saved secret is not reused at a new address: show that on the box it must be typed in.
      const secret = datasourceSecretRequired(err);
      if (secret) {
        form.setFields([{ name: secret.namePath, errors: [secret.detail] }]);
        form.scrollToField(secret.namePath, { block: 'center' });
      }
      showApiError(message, err, (e) => apiErrorMessage(e, () => t('datasources.settings.save_error')));
    },
  });

  const onFinish = (values: SettingsFormValues) => {
    const {
      read_replicas: replicaRows,
      environment,
      max_bytes_scanned_per_query: bytesCap,
      bytes_cap_missing_estimate: bytesCapMissingEstimate,
      ...rest
    } = values;
    // "Not set" must clear explicitly: a null environment means "unchanged" to the API (#861).
    const body: UpdateDatasourceInput = { ...rest, ...toEnvironmentUpdate(environment) };
    // The cap fields exist only on bytes-reporting engines; anywhere else they are never sent (#941).
    if (bytesCapSupported) {
      Object.assign(body, toBytesCapUpdate(bytesCap, ds.max_bytes_scanned_per_query), {
        bytes_cap_missing_estimate: bytesCapMissingEstimate,
      });
    }
    if (!body.password || body.password.trim().length === 0) {
      delete body.password;
    }
    // The optional connection fields are NOT NULL, min-length-1 columns: blank means "unchanged"
    // here, never "clear it", so an emptied box must drop out of the body rather than 400.
    if (typeof body.username === 'string' && body.username.trim().length === 0) {
      delete body.username;
    }
    if (typeof body.database_name === 'string' && body.database_name.trim().length === 0) {
      delete body.database_name;
    }
    // Blank keeps the stored passphrase, exactly like the credential above. Note this is
    // deliberately NOT the API's blank-clears semantics: omitting the field is the only way to
    // express "leave it alone" from a form that cannot distinguish untouched from emptied. The
    // cost is that this page cannot clear a passphrase; a stale one is inert, since
    // SnowflakeConnectionFactory only reads it for a BEGIN ENCRYPTED PRIVATE KEY credential.
    if (!body.private_key_passphrase || body.private_key_passphrase.trim().length === 0) {
      delete body.private_key_passphrase;
    }
    // The AI config is shared by AI analysis and text-to-SQL; only unbind it when both are off.
    if (body.ai_analysis_enabled === false && body.text_to_sql_enabled === false) {
      body.clear_ai_config = true;
      body.ai_config_id = null;
    }
    // Full-list replacement: an empty list deletes every endpoint. A blank password on an
    // existing row keeps the stored secret (undefined), never clears it.
    body.read_replicas = (replicaRows ?? []).map((row) => ({
      id: row.id ?? undefined,
      jdbc_url: row.jdbc_url,
      username: row.username?.trim() ? row.username : undefined,
      password: row.password?.trim() ? row.password : undefined,
    }));
    if (body.result_cache_enabled === false) {
      delete body.result_cache_ttl_seconds;
    }
    updateMutation.mutate(body);
  };

  return (
    <div className="u-p-gutter u-max-w-form">
      <Form form={form} onValuesChange={markDirty} layout="vertical" initialValues={initialValues} onFinish={onFinish}>
        <UnsavedChangesGuard when={dirty} tabs />
        <Section title={t('datasources.settings.section_connection')}>
          <Grid>
            <Form.Item
              label={t('datasources.settings.label_name')}
              name="name"
              rules={[{ required: true, max: 255 }]}
            >
              <Input />
            </Form.Item>
            <Form.Item label={t('datasources.settings.label_db_type')}>
              <Input value={dbTypeLabel(t, ds.db_type)} disabled />
            </Form.Item>
            {hasHost && (
              <Form.Item
                label={t('datasources.settings.label_host')}
                name="host"
                rules={[{ required: true, max: 255 }]}
              >
                <Input />
              </Form.Item>
            )}
            {hasPort && (
              <Form.Item
                label={t('datasources.settings.label_port')}
                name="port"
                rules={[{ required: true, type: 'number', min: 1, max: 65535 }]}
              >
                <Input className="mono" type="number" />
              </Form.Item>
            )}
            <Form.Item
              label={t('datasources.settings.label_database_name')}
              name="database_name"
              rules={[{ required: databaseNameRequired, max: 255 }]}
            >
              <Input />
            </Form.Item>
            <Form.Item label={t('datasources.settings.label_ssl_mode')} name="ssl_mode">
              <Select
                options={[
                  { value: 'DISABLE' },
                  { value: 'REQUIRE' },
                  { value: 'VERIFY_CA' },
                  { value: 'VERIFY_FULL' },
                ]}
              />
            </Form.Item>
            {hasUsername && (
              <Form.Item
                label={t('datasources.settings.label_username')}
                name="username"
                rules={[{ required: usernameRequired, max: 255 }]}
              >
                <Input className="mono" />
              </Form.Item>
            )}
            <Form.Item
              label={
                isSnowflake
                  ? t('datasources.create.field_password_or_key')
                  : t('datasources.settings.label_password')
              }
              name="password"
              extra={secretRefHelp}
              rules={[secretRefRule]}
            >
              {/* A PKCS#8 PEM is multi-line — a password box cannot hold it. */}
              {isSnowflake ? (
                <Input.TextArea
                  rows={3}
                  className="mono"
                  placeholder={t('datasources.settings.password_placeholder')}
                />
              ) : (
                <Input.Password placeholder={t('datasources.settings.password_placeholder')} />
              )}
            </Form.Item>
            {isSnowflake && (
              <Form.Item
                label={t('datasources.create.field_private_key_passphrase')}
                name="private_key_passphrase"
                extra={
                  secretRefHelp
                    ? `${t('datasources.create.field_private_key_passphrase_help')} ${secretRefHelp}`
                    : t('datasources.create.field_private_key_passphrase_help')
                }
                rules={[{ max: 1024 }, secretRefRule]}
              >
                <Input.Password
                  placeholder={t('datasources.settings.private_key_passphrase_placeholder')}
                />
              </Form.Item>
            )}
          </Grid>
        </Section>
        <Section title={t('datasources.settings.section_read_replica')}>
          <p className="muted u-text-xs u-mt-0">
            {t('datasources.settings.replica_list_help')}
          </p>
          <Form.List name="read_replicas">
            {(fields, { add, remove }) => (
              <>
                {fields.map(({ key, name }) => (
                  <div
                    key={key}
                    className="u-p-4 u-mb-3 u-border u-rounded"
                  >
                    <Form.Item name={[name, 'id']} hidden>
                      <Input type="hidden" />
                    </Form.Item>
                    <Grid>
                      <Form.Item
                        label={t('datasources.settings.label_replica_jdbc_url')}
                        name={[name, 'jdbc_url']}
                        extra={t('datasources.settings.replica_jdbc_url_help')}
                        rules={[
                          {
                            required: true,
                            message: t('datasources.settings.replica_jdbc_url_required'),
                          },
                          { max: 2048 },
                          ({ getFieldValue }) =>
                            noUrlCredentialsRule(
                              t('datasources.create.url_contains_credentials'),
                              storedReplicaUrl(
                                ds,
                                getFieldValue(['read_replicas', name, 'id']) as string | undefined,
                              ),
                            ),
                        ]}
                      >
                        <Input
                          className="mono"
                          placeholder="jdbc:postgresql://replica-host:5432/db"
                        />
                      </Form.Item>
                      <div />
                      <Form.Item
                        label={t('datasources.settings.label_replica_username')}
                        name={[name, 'username']}
                        rules={[{ max: 255 }]}
                      >
                        <Input className="mono" />
                      </Form.Item>
                      <Form.Item
                        label={t('datasources.settings.label_replica_password')}
                        name={[name, 'password']}
                        extra={secretRefHelp}
                        rules={[secretRefRule]}
                      >
                        <Input.Password
                          placeholder={t('datasources.settings.replica_password_placeholder')}
                        />
                      </Form.Item>
                    </Grid>
                    <div className="u-flex u-gap-2 u-items-center">
                      <ConnectionTester
                        driverStatus="READY"
                        pending={
                          testReplicaMutation.isPending
                          && testReplicaMutation.variables === name
                        }
                        result={replicaResults[name]?.result ?? null}
                        failure={replicaResults[name]?.failure ?? null}
                        onRunTest={() => testReplicaMutation.mutate(name)}
                        buttonLabel={t('datasources.settings.test_replica_connection')}
                        successLabel={(ms) =>
                          t('datasources.settings.replica_connection_ok', { ms })
                        }
                      />
                      <div className="u-flex-1" />
                      <Button
                        danger
                        size="small"
                        icon={<DeleteOutlined />}
                        onClick={() => remove(name)}
                      >
                        {t('datasources.settings.replica_remove')}
                      </Button>
                    </div>
                  </div>
                ))}
                <Button
                  icon={<PlusOutlined />}
                  onClick={() => add({ jdbc_url: '', username: '', password: '' })}
                  disabled={fields.length >= 5}
                >
                  {t('datasources.settings.replica_add')}
                </Button>
              </>
            )}
          </Form.List>
        </Section>
        <Section title={t('datasources.settings.section_performance')}>
          <Grid>
            <Form.Item
              label={t('datasources.settings.label_cache_enabled')}
              name="result_cache_enabled"
              valuePropName="checked"
              extra={t('datasources.settings.cache_enabled_help')}
            >
              <Switch />
            </Form.Item>
            <Form.Item
              shouldUpdate={(prev, next) =>
                prev.result_cache_enabled !== next.result_cache_enabled
              }
              noStyle
            >
              {({ getFieldValue }) => (
                <Form.Item
                  label={t('datasources.settings.label_cache_ttl')}
                  name="result_cache_ttl_seconds"
                  extra={t('datasources.settings.cache_ttl_help')}
                  rules={[{ type: 'number', min: 1, max: 86_400 }]}
                >
                  <InputNumber
                    className="mono u-w-full"
                    min={1}
                    max={86_400}
                    disabled={getFieldValue('result_cache_enabled') !== true}
                    placeholder={t('datasources.settings.cache_ttl_placeholder')}
                  />
                </Form.Item>
              )}
            </Form.Item>
          </Grid>
        </Section>
        <Section title={t('datasources.settings.section_limits')}>
          <Grid>
            <Form.Item
              label={t('datasources.settings.label_pool_size')}
              name="connection_pool_size"
              rules={[{ required: true, type: 'number', min: 1, max: 200 }]}
            >
              <Input className="mono" type="number" />
            </Form.Item>
            <Form.Item
              label={t('datasources.settings.label_max_rows')}
              name="max_rows_per_query"
              rules={[{ required: true, type: 'number', min: 1, max: 1_000_000 }]}
            >
              <Input className="mono" type="number" />
            </Form.Item>
            <Form.Item
              label={t('datasources.settings.label_review_plan')}
              name="review_plan_id"
            >
              <Select
                allowClear
                loading={reviewPlansQuery.isLoading}
                placeholder={
                  reviewPlansQuery.isLoading
                    ? t('datasources.settings.review_plan_loading')
                    : t('datasources.settings.review_plan_placeholder')
                }
                options={(reviewPlansQuery.data ?? []).map((plan) => ({
                  value: plan.id,
                  label: plan.name,
                }))}
              />
            </Form.Item>
            {bytesCapSupported && (
              <>
                {/* Optional; mirrors the backend @Min(1) (#941). Empty = no cap. */}
                <Form.Item
                  label={t('datasources.settings.label_max_bytes_scanned')}
                  name="max_bytes_scanned_per_query"
                  extra={t('datasources.settings.max_bytes_scanned_help')}
                  rules={[
                    {
                      type: 'number',
                      min: BYTES_CAP_MIN,
                      message: t('datasources.settings.grant_bytes_cap_min'),
                    },
                  ]}
                >
                  <BytesInput placeholder={t('datasources.settings.max_bytes_scanned_placeholder')} />
                </Form.Item>
                <Form.Item
                  label={t('datasources.settings.label_bytes_cap_missing_estimate')}
                  name="bytes_cap_missing_estimate"
                  extra={t('datasources.settings.bytes_cap_missing_estimate_help')}
                >
                  <Select
                    options={BYTES_CAP_MISSING_ESTIMATE_ACTIONS.map((v) => ({
                      value: v,
                      label: bytesCapMissingEstimateLabel(t, v),
                    }))}
                  />
                </Form.Item>
              </>
            )}
            {/* Optional; no backend Bean Validation on the enum, so no client rule either (#865). */}
            <Form.Item
              label={t('datasources.settings.label_environment')}
              name="environment"
              extra={t('datasources.settings.environment_help')}
            >
              <Select
                options={datasourceEnvironmentOptions(
                  t,
                  t('datasources.settings.environment_not_set'),
                )}
              />
            </Form.Item>
            <Form.Item
              label={t('datasources.settings.label_ai_enabled')}
              name="ai_analysis_enabled"
              valuePropName="checked"
            >
              <Switch />
            </Form.Item>
            <Form.Item
              label={t('datasources.settings.label_text_to_sql_enabled')}
              name="text_to_sql_enabled"
              valuePropName="checked"
              extra={t('datasources.settings.text_to_sql_help')}
            >
              <Switch />
            </Form.Item>
            <Form.Item
              shouldUpdate={(prev, next) =>
                prev.ai_analysis_enabled !== next.ai_analysis_enabled ||
                prev.text_to_sql_enabled !== next.text_to_sql_enabled
              }
              noStyle
            >
              {({ getFieldValue }) => {
                const aiConfigNeeded =
                  getFieldValue('ai_analysis_enabled') === true ||
                  getFieldValue('text_to_sql_enabled') === true;
                return (
                  <Form.Item
                    label={t('datasources.settings.label_ai_config')}
                    name="ai_config_id"
                    rules={[
                      {
                        required: aiConfigNeeded,
                        message: t('datasources.settings.ai_config_required'),
                      },
                    ]}
                    extra={
                      <a href="/admin/ai-configs/new" target="_blank" rel="noopener noreferrer">
                        {t('datasources.settings.add_ai_config_link')}
                      </a>
                    }
                  >
                    <Select
                      allowClear
                      disabled={!aiConfigNeeded}
                      placeholder={t('datasources.settings.ai_config_placeholder')}
                      options={(aiConfigsQuery.data ?? []).map((c) => ({
                        value: c.id,
                        label: `${c.name} · ${aiProviderLabel(t, c.provider)}`,
                      }))}
                    />
                  </Form.Item>
                );
              }}
            </Form.Item>
            <Form.Item
              label={t('datasources.settings.label_active')}
              name="active"
              valuePropName="checked"
            >
              <Switch />
            </Form.Item>
          </Grid>
        </Section>
        <div
          className="u-flex u-gap-2 u-pt-4 u-border-t"
        >
          <Button
            type="primary"
            icon={updateMutation.isPending ? <LoadingOutlined /> : <CheckOutlined />}
            onClick={() => form.submit()}
            disabled={updateMutation.isPending}
          >
            {t('common.save_changes')}
          </Button>
          <Button onClick={() => form.resetFields()}>{t('common.cancel')}</Button>
          <div className="u-flex-1" />
          <Button danger icon={<DeleteOutlined />} onClick={onDelete} disabled={deletePending}>
            {t('datasources.settings.soft_delete')}
          </Button>
        </div>
      </Form>
    </div>
  );
}


// A stored replica URL echoed back unchanged (masked by the server, #1520) passes the
// credential rule — the server keeps the stored value.
function storedReplicaUrl(ds: Datasource, id: string | undefined): string | undefined {
  return id ? ds.read_replicas.find((r) => r.id === id)?.jdbc_url : undefined;
}

function Grid({ children }: { children: React.ReactNode }) {
  return (
    <div className="u-grid u-cols-2 u-gap-4">{children}</div>
  );
}

function SchemaTab({ dsId }: { dsId: string }) {
  const { t } = useTranslation();
  const schemaQuery = useSchemaIntrospect(dsId);
  const [preview, setPreview] = useState<{ schema: string; table: string } | null>(null);

  const tagsQuery = useQuery({
    queryKey: dataClassificationKeys.list(dsId),
    queryFn: () => listClassificationTags(dsId),
  });
  const tagsByObject = useMemo(() => {
    const map = new Map<string, DataClassification[]>();
    for (const tag of tagsQuery.data ?? []) {
      const table = tag.table_name.toLowerCase().split('.').pop() ?? tag.table_name.toLowerCase();
      const key = tag.column_name ? `${table}.${tag.column_name.toLowerCase()}` : table;
      const list = map.get(key) ?? [];
      list.push(tag.classification);
      map.set(key, list);
    }
    return map;
  }, [tagsQuery.data]);

  if (schemaQuery.isLoading) {
    return (
      <div className="muted u-p-gutter">
        {t('datasources.settings.schema_loading')}
      </div>
    );
  }

  if (schemaQuery.isError || !schemaQuery.data) {
    return (
      <div className="u-p-gutter u-fg-risk-high">
        {t('datasources.settings.schema_error')}
      </div>
    );
  }

  return (
    <div className="u-p-gutter">
      <p className="muted u-text-xs u-mt-0 u-mb-3">
        {t('datasources.settings.sample_select_prompt')}
      </p>
      <div
        className="u-border u-rounded u-bg-sunken u-overflow-hidden" style={{ height: 520 }}
      >
        <SchemaObjectTree
          schemas={schemaQuery.data.schemas}
          selected={preview}
          onPreview={(schema, table) => setPreview({ schema, table })}
          tagsByObject={tagsByObject}
        />
      </div>
      <SampleDataDrawer datasourceId={dsId} target={preview} onClose={() => setPreview(null)} />
    </div>
  );
}

function ActivityTab({ dsId }: { dsId: string }) {
  const { t } = useTranslation();
  const filters: QueryListFilters = { datasource_id: dsId, size: 20 };
  const queriesQuery = useQuery({
    queryKey: queryKeys.list(filters),
    queryFn: () => listQueries(filters),
  });
  const rows = queriesQuery.data?.content ?? [];
  return (
    <div className="u-p-gutter">
      {queriesQuery.isLoading ? (
        <Skeleton active paragraph={{ rows: 6 }} />
      ) : queriesQuery.isError ? (
        <EmptyState title={t('datasources.settings.activity_load_error')} />
      ) : rows.length === 0 ? (
        <EmptyState title={t('datasources.settings.activity_empty')} />
      ) : (
        <DataTable
          rowKey="id"
          size="middle"
          dataSource={rows}
          pagination={false}
          columns={[
            { title: t('datasources.settings.activity_col_id'), dataIndex: 'id', render: (v: string) => <span className="mono muted">{v}</span> },
            { title: t('datasources.settings.activity_col_type'), dataIndex: 'query_type', render: (v) => <QueryTypePill type={v} size="sm" /> },
            { title: t('datasources.settings.activity_col_status'), dataIndex: 'status', render: (v) => <StatusPill status={v} size="sm" /> },
            {
              title: t('datasources.settings.activity_col_submitter'),
              render: (_v, row) => userDisplay(row.submitted_by.display_name, row.submitted_by.email),
            },
            {
              title: t('datasources.settings.activity_col_when'),
              dataIndex: 'created_at',
              render: (v: string) => <span className="muted">{timeAgo(v)}</span>,
            },
          ]}
        />
      )}
    </div>
  );
}
