import { useEffect, useMemo, useState } from 'react';
import { App, Button, DatePicker, Form, Input, InputNumber, Modal, Segmented, Select, Skeleton, Switch, Tag, Tooltip } from 'antd';
import {
  ArrowLeftOutlined,
  CheckOutlined,
  DeleteOutlined,
  LoadingOutlined,
  PlayCircleOutlined,
  PlusOutlined,
  TeamOutlined,
} from '@ant-design/icons';
import { isAxiosError } from 'axios';
import dayjs, { type Dayjs } from 'dayjs';
import { useNavigate, useParams } from 'react-router-dom';
import { useUrlTab } from '@/hooks/useUrlTab';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { DataTable, GroupedTabs, Page, Section, StatusTag, groupedTabId, UnsavedChangesGuard, useDirtyState } from '@/components/layout';
import type { TFunction } from 'i18next';
import { BytesInput } from '@/components/common/BytesInput';
import { PageHeader } from '@/components/common/PageHeader';
import { Avatar } from '@/components/common/Avatar';
import { EmptyState } from '@/components/common/EmptyState';
import { StatusPill } from '@/components/common/StatusPill';
import { QueryTypePill } from '@/components/common/QueryTypePill';
import { SchemaObjectTree } from '@/components/datasources/SchemaObjectTree';
import { SampleDataDrawer } from '@/components/datasources/SampleDataDrawer';
import { EffectivePermissionExplorer } from '@/components/access/EffectivePermissionExplorer';
import { usePermission } from '@/utils/permissions';
import { fmtDate, fmtNum, timeAgo } from '@/utils/dateFormat';
import { formatDurationCompact, remainingTtlMs } from '@/utils/accessTtl';
import { formatBytes } from '@/utils/queryPlan';
import {
  apiErrorMessage,
  connectionTestFailure,
  datasourceGrantErrorMessage,
  datasourceSecretRequired,
} from '@/utils/apiErrors';
import {
  QUERY_SHAPES,
  aiProviderLabel,
  dbTypeLabel,
  enumOptions,
  queryShapeLabel,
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
import { flattenSchemaToColumns } from '@/utils/schemaColumns';
import {
  DENIED_COLUMNS_MAX,
  isQualifiedColumnRef,
  supportsDeniedColumns,
} from '@/utils/deniedColumns';
import {
  DENIED_SCHEMAS_MAX,
  DENIED_TABLES_MAX,
  deniedTableEntries,
  hasBlankEntry,
  isValidDeniedSchema,
  isValidDeniedTable,
} from '@/utils/deniedTables';
import {
  DENIED_SHAPES_MAX,
  deniedShapesPayload,
  supportsDeniedShapes,
} from '@/utils/deniedShapes';
import { userDisplay } from '@/utils/userDisplay';
import {
  datasourceKeys,
  deleteDatasource,
  getDatasource,
  getDatasourceSchema,
  grantGroupPermission,
  grantPermission,
  listGroupPermissions,
  listPermissions,
  revokeGroupPermission,
  revokePermission,
  testConnection,
  testReplicaConnection,
  updateDatasource,
} from '@/api/datasources';
import { groupKeys, listAllGroups } from '@/api/groups';
import { ConnectionFailureAlert } from '@/components/datasources/ConnectionFailureAlert';
import { ConnectionTester } from '@/components/datasources/ConnectionTester';
import type { ConnectionTestFailure, ConnectionTestResult } from '@/types/api';
import { aiConfigKeys, listAiConfigs, listUsers, userKeys } from '@/api/admin';
import { listQueries, queryKeys, type QueryListFilters } from '@/api/queries';
import { listReviewPlans, reviewPlanKeys } from '@/api/reviewPlans';
import { ErDiagramTab } from '@/components/datasources/ErDiagramTab';
import { MaskingTab } from '@/components/datasources/MaskingTab';
import { listMaskingPolicies, maskingPolicyKeys } from '@/api/maskingPolicies';
import { ExportPolicyTab } from '@/components/datasources/ExportPolicyTab';
import { exportPolicyKeys, listExportPolicies } from '@/api/exportPolicies';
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
import type {
  CreateGroupPermissionInput,
  CreatePermissionInput,
  DataClassification,
  Datasource,
  DbType,
  DatasourceGroupPermission,
  DatasourcePermission,
  QueryShape,
  UpdateDatasourceInput,
  User,
} from '@/types/api';
import { userSelectOptions } from '@/utils/userOptions';
import { renderUserOption } from '@/components/common/renderUserOption';
import { noUrlCredentialsRule } from '@/utils/jdbcUrlCredentials';

const SETTINGS_TABS = [
  'config',
  'permissions',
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
  const canExplainAccess = usePermission('DATASOURCE_PERMISSION_MANAGE');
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
                ...(canExplainAccess
                  ? [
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
          <PermissionMatrix dsId={ds.id} dbType={ds.db_type} maxRowsPerQuery={ds.max_rows_per_query} />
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
        {tab === 'effective-access' && canExplainAccess && (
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
    require_review_writes: ds.require_review_writes,
    require_review_reads: ds.require_review_reads,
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
              label={t('datasources.settings.label_require_writes')}
              name="require_review_writes"
              valuePropName="checked"
            >
              <Switch />
            </Form.Item>
            <Form.Item
              label={t('datasources.settings.label_require_reads')}
              name="require_review_reads"
              valuePropName="checked"
            >
              <Switch />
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

/** The bytes-scanned cap column (#941), shared by the user and group grant tables. */
function bytesCapColumns(
  dbType: DbType,
  t: TFunction,
): { title: string; width: number; render: (v: unknown, p: GrantCapRow) => React.ReactNode }[] {
  if (!supportsBytesCap(dbType)) {
    return [];
  }
  return [
    {
      title: t('datasources.settings.perm_col_bytes_cap'),
      width: 130,
      render: (_v, p) =>
        p.bytes_scanned_limit_override != null ? (
          <span className="mono">{formatBytes(p.bytes_scanned_limit_override)}</span>
        ) : (
          <span className="muted">{t('datasources.settings.perm_bytes_cap_none')}</span>
        ),
    },
  ];
}

type GrantCapRow = Pick<DatasourcePermission, 'bytes_scanned_limit_override'>;

/**
 * The configured override, marked when the datasource cap is lower — an override can only ever
 * lower the effective cap (#933), so a larger value is silently clamped at execution (#946).
 */
function rowLimitColumn(
  maxRowsPerQuery: number,
  t: TFunction,
): { title: string; width: number; render: (v: unknown, p: GrantRowLimitRow) => React.ReactNode } {
  return {
    title: t('datasources.settings.perm_col_row_limit'),
    width: 130,
    render: (_v, p) =>
      p.row_limit_override != null ? (
        <span>
          <span className="mono">{fmtNum(p.row_limit_override)}</span>
          {p.row_limit_override > maxRowsPerQuery && (
            <div className="muted u-text-2xs" data-testid="row-limit-clamped">
              {t('datasources.settings.perm_row_limit_clamped', { cap: fmtNum(maxRowsPerQuery) })}
            </div>
          )}
        </span>
      ) : (
        <span className="muted">{t('datasources.settings.perm_row_limit_default')}</span>
      ),
  };
}

type GrantRowLimitRow = { row_limit_override?: number | null };

function PermissionMatrix({
  dsId,
  dbType,
  maxRowsPerQuery,
}: {
  dsId: string;
  dbType: DbType;
  maxRowsPerQuery: number;
}) {
  const { t } = useTranslation();
  const { message, modal } = App.useApp();
  const queryClient = useQueryClient();
  const [grantOpen, setGrantOpen] = useState(false);

  const permissionsQuery = useQuery({
    queryKey: datasourceKeys.permissions(dsId),
    queryFn: () => listPermissions(dsId),
  });
  const permissions = permissionsQuery.data ?? [];

  const groupPermissionsQuery = useQuery({
    queryKey: datasourceKeys.groupPermissions(dsId),
    queryFn: () => listGroupPermissions(dsId),
  });
  const groupPermissions = groupPermissionsQuery.data ?? [];

  const revokeMutation = useMutation({
    mutationFn: (permId: string) => revokePermission(dsId, permId),
    onSuccess: () => {
      void queryClient.invalidateQueries({ queryKey: datasourceKeys.permissions(dsId) });
      message.success(t('datasources.settings.revoke_success'));
    },
    onError: (err) => {
      showApiError(message, err, (e) => apiErrorMessage(e, () => t('datasources.settings.revoke_error')));
    },
  });

  const revokeGroupMutation = useMutation({
    mutationFn: (permId: string) => revokeGroupPermission(dsId, permId),
    onSuccess: () => {
      void queryClient.invalidateQueries({ queryKey: datasourceKeys.groupPermissions(dsId) });
      message.success(t('datasources.settings.revoke_success'));
    },
    onError: (err) => {
      showApiError(message, err, (e) => apiErrorMessage(e, () => t('datasources.settings.revoke_error')));
    },
  });

  const onRevoke = (perm: DatasourcePermission) => {
    modal.confirm({
      title: t('datasources.settings.revoke_confirm_title'),
      content: perm.user_display_name,
      okType: 'danger',
      okText: t('datasources.settings.perm_revoke'),
      cancelText: t('common.cancel'),
      onOk: () => revokeMutation.mutateAsync(perm.id),
    });
  };

  const onRevokeGroup = (perm: DatasourceGroupPermission) => {
    modal.confirm({
      title: t('datasources.settings.revoke_confirm_title'),
      content: perm.group_name,
      okType: 'danger',
      okText: t('datasources.settings.perm_revoke'),
      cancelText: t('common.cancel'),
      onOk: () => revokeGroupMutation.mutateAsync(perm.id),
    });
  };

  return (
    <div className="u-p-gutter">
      <div
        className="u-flex u-justify-between u-items-center u-mb-4"
      >
        <div>
          <div className="u-fw-600">{t('datasources.settings.permissions_title')}</div>
          <div className="muted u-text-xs">
            {t('datasources.settings.permissions_subtitle')}
          </div>
        </div>
        <Button
          type="primary"
          icon={<PlusOutlined />}
          onClick={() => setGrantOpen(true)}
        >
          {t('datasources.settings.grant_access')}
        </Button>
      </div>
      <GrantAccessModal
        open={grantOpen}
        dsId={dsId}
        dbType={dbType}
        maxRowsPerQuery={maxRowsPerQuery}
        existingUserIds={permissions.map((p) => p.user_id)}
        existingGroupIds={groupPermissions.map((p) => p.group_id)}
        onClose={() => setGrantOpen(false)}
      />
      <DataTable<DatasourcePermission>
        rowKey="id"
        size="middle"
        loading={permissionsQuery.isLoading}
        dataSource={permissions}
        pagination={false}
        scroll={{ x: 'max-content' }}
        columns={[
          {
            title: t('datasources.settings.perm_col_user'),
            dataIndex: 'user_display_name',
            render: (_v, p) => {
              const label = userDisplay(p.user_display_name, p.user_email);
              return (
                <div className="u-flex u-items-center u-gap-2">
                  <Avatar name={label} size={24} />
                  <div>
                    <div className="u-text-sm">{label}</div>
                    <div className="mono muted u-text-2xs">{p.user_email}</div>
                  </div>
                </div>
              );
            },
          },
          {
            title: t('datasources.settings.perm_col_read'),
            width: 70,
            align: 'center',
            render: (_v, p) => <PermCell on={p.can_read} />,
          },
          {
            title: t('datasources.settings.perm_col_write'),
            width: 70,
            align: 'center',
            render: (_v, p) => <PermCell on={p.can_write} />,
          },
          {
            title: t('datasources.settings.perm_col_ddl'),
            width: 70,
            align: 'center',
            render: (_v, p) => <PermCell on={p.can_ddl} />,
          },
          {
            title: t('datasources.settings.perm_col_break_glass'),
            width: 90,
            align: 'center',
            render: (_v, p) => <PermCell on={p.can_break_glass} />,
          },
          rowLimitColumn(maxRowsPerQuery, t),
          ...bytesCapColumns(dbType, t),
          {
            title: t('datasources.settings.perm_col_schemas'),
            render: (_v, p) => (
              <span className="mono u-text-xs">
                {p.allowed_schemas ? p.allowed_schemas.join(', ') : <span className="muted">all</span>}
              </span>
            ),
          },
          {
            title: t('datasources.settings.perm_col_restricted_columns'),
            render: (_v, p) => {
              const cols = p.restricted_columns ?? [];
              if (cols.length === 0) {
                return <span className="muted">{t('datasources.settings.perm_no_restrictions')}</span>;
              }
              return (
                <Tooltip title={cols.join(', ')}>
                  <span className="u-text-xs">
                    {t('datasources.settings.perm_restricted_count', { count: cols.length })}
                  </span>
                </Tooltip>
              );
            },
          },
          {
            title: t('datasources.settings.perm_col_denied_columns'),
            render: (_v, p) => <DeniedColumnsCell columns={p.denied_columns} />,
          },
          {
            title: t('datasources.settings.perm_col_denied_tables'),
            render: (_v, p) => (
              <DeniedTablesCell schemas={p.denied_schemas} tables={p.denied_tables} />
            ),
          },
          {
            title: t('datasources.settings.perm_col_denied_shapes'),
            render: (_v, p) => <DeniedShapesCell shapes={p.denied_shapes} />,
          },
          {
            title: t('datasources.settings.perm_col_expires'),
            width: 170,
            render: (_v, p) => {
              if (!p.expires_at) {
                return (
                  <span className="muted u-text-xs">
                    {t('datasources.settings.perm_never_expires')}
                  </span>
                );
              }
              const ms = remainingTtlMs(p.expires_at);
              return (
                <span className="muted u-text-xs">
                  {fmtDate(p.expires_at)}
                  {ms !== null && (
                    <StatusTag tone={ms > 0 ? 'success' : 'neutral'} className="u-ml-2">
                      {ms > 0
                        ? t('access.ttl.remaining', { value: formatDurationCompact(ms) })
                        : t('access.ttl.expired')}
                    </StatusTag>
                  )}
                </span>
              );
            },
          },
          {
            title: t('datasources.settings.perm_col_actions'),
            width: 100,
            align: 'right',
            render: (_v, p) => (
              <Button
                size="small"
                danger
                onClick={() => onRevoke(p)}
                disabled={revokeMutation.isPending}
              >
                {t('datasources.settings.perm_revoke')}
              </Button>
            ),
          },
        ]}
      />
      {(groupPermissions.length > 0 || groupPermissionsQuery.isLoading) && (
        <>
          <div className="u-fw-600" style={{ margin: '28px 0 12px' }}>
            {t('datasources.settings.group_permissions_title')}
          </div>
          <DataTable<DatasourceGroupPermission>
            rowKey="id"
            size="middle"
            loading={groupPermissionsQuery.isLoading}
            dataSource={groupPermissions}
            pagination={false}
            scroll={{ x: 'max-content' }}
            columns={[
              {
                title: t('datasources.settings.perm_col_group'),
                dataIndex: 'group_name',
                render: (_v, p) => (
                  <div className="u-flex u-items-center u-gap-2">
                    <Tag icon={<TeamOutlined />} color="blue">
                      {t('datasources.settings.perm_group_tag')}
                    </Tag>
                    <div>
                      <div className="u-text-sm">{p.group_name}</div>
                      <div className="muted u-text-2xs">
                        {t('datasources.settings.perm_member_count', { count: p.member_count })}
                      </div>
                    </div>
                  </div>
                ),
              },
              {
                title: t('datasources.settings.perm_col_read'),
                width: 70,
                align: 'center',
                render: (_v, p) => <PermCell on={p.can_read} />,
              },
              {
                title: t('datasources.settings.perm_col_write'),
                width: 70,
                align: 'center',
                render: (_v, p) => <PermCell on={p.can_write} />,
              },
              {
                title: t('datasources.settings.perm_col_ddl'),
                width: 70,
                align: 'center',
                render: (_v, p) => <PermCell on={p.can_ddl} />,
              },
              {
                title: t('datasources.settings.perm_col_break_glass'),
                width: 90,
                align: 'center',
                render: (_v, p) => <PermCell on={p.can_break_glass} />,
              },
              rowLimitColumn(maxRowsPerQuery, t),
              ...bytesCapColumns(dbType, t),
              {
                title: t('datasources.settings.perm_col_schemas'),
                render: (_v, p) => (
                  <span className="mono u-text-xs">
                    {p.allowed_schemas ? (
                      p.allowed_schemas.join(', ')
                    ) : (
                      <span className="muted">all</span>
                    )}
                  </span>
                ),
              },
              {
                title: t('datasources.settings.perm_col_denied_columns'),
                render: (_v, p) => <DeniedColumnsCell columns={p.denied_columns} />,
              },
              {
                title: t('datasources.settings.perm_col_denied_tables'),
                render: (_v, p) => (
                  <DeniedTablesCell schemas={p.denied_schemas} tables={p.denied_tables} />
                ),
              },
              {
                title: t('datasources.settings.perm_col_denied_shapes'),
                render: (_v, p) => <DeniedShapesCell shapes={p.denied_shapes} />,
              },
              {
                title: t('datasources.settings.perm_col_expires'),
                width: 170,
                render: (_v, p) =>
                  p.expires_at ? (
                    <span className="muted u-text-xs">
                      {fmtDate(p.expires_at)}
                    </span>
                  ) : (
                    <span className="muted u-text-xs">
                      {t('datasources.settings.perm_never_expires')}
                    </span>
                  ),
              },
              {
                title: t('datasources.settings.perm_col_actions'),
                width: 100,
                align: 'right',
                render: (_v, p) => (
                  <Button
                    size="small"
                    danger
                    onClick={() => onRevokeGroup(p)}
                    disabled={revokeGroupMutation.isPending}
                  >
                    {t('datasources.settings.perm_revoke')}
                  </Button>
                ),
              },
            ]}
          />
        </>
      )}
    </div>
  );
}

function DeniedColumnsCell({ columns }: { columns: string[] | null | undefined }) {
  const { t } = useTranslation();
  const cols = columns ?? [];
  if (cols.length === 0) {
    return <span className="muted">{t('datasources.settings.perm_no_denied')}</span>;
  }
  return (
    <Tooltip title={cols.join(', ')}>
      <StatusTag tone="danger" className="u-text-xs">
        {t('datasources.settings.perm_denied_count', { count: cols.length })}
      </StatusTag>
    </Tooltip>
  );
}

function DeniedTablesCell({
  schemas,
  tables,
}: {
  schemas: string[] | null | undefined;
  tables: string[] | null | undefined;
}) {
  const { t } = useTranslation();
  const entries = deniedTableEntries(schemas, tables);
  if (entries.length === 0) {
    return <span className="muted">{t('datasources.settings.perm_no_denied')}</span>;
  }
  return (
    <Tooltip title={entries.join(', ')}>
      <StatusTag tone="danger" className="u-text-xs">
        {t('datasources.settings.perm_denied_tables_count', { count: entries.length })}
      </StatusTag>
    </Tooltip>
  );
}

function DeniedShapesCell({ shapes }: { shapes: QueryShape[] | null | undefined }) {
  const { t } = useTranslation();
  const entries = shapes ?? [];
  if (entries.length === 0) {
    return <span className="muted">{t('datasources.settings.perm_no_denied')}</span>;
  }
  return (
    <Tooltip title={entries.map((shape) => queryShapeLabel(t, shape)).join(', ')}>
      <StatusTag tone="danger" className="u-text-xs">
        {t('datasources.settings.perm_denied_shapes_count', { count: entries.length })}
      </StatusTag>
    </Tooltip>
  );
}

type GrantTarget = 'user' | 'group';

interface GrantFormValues {
  target: GrantTarget;
  user_id?: string;
  group_id?: string;
  can_read: boolean;
  can_write: boolean;
  can_ddl: boolean;
  can_break_glass: boolean;
  row_limit_override?: number | null;
  bytes_scanned_limit_override?: number | null;
  allowed_schemas?: string[];
  allowed_tables?: string[];
  restricted_columns?: string[];
  denied_columns?: string[];
  denied_schemas?: string[];
  denied_tables?: string[];
  denied_shapes?: QueryShape[];
  expires_at?: Dayjs | null;
}

interface GrantAccessModalProps {
  open: boolean;
  dsId: string;
  dbType: DbType;
  maxRowsPerQuery: number;
  existingUserIds: string[];
  existingGroupIds: string[];
  onClose: () => void;
}

function GrantAccessModal({
  open,
  dsId,
  dbType,
  maxRowsPerQuery,
  existingUserIds,
  existingGroupIds,
  onClose,
}: GrantAccessModalProps) {
  const { t } = useTranslation();
  const { message } = App.useApp();
  const queryClient = useQueryClient();
  const [form] = Form.useForm<GrantFormValues>();
  const selectedSchemas = Form.useWatch('allowed_schemas', form);
  const target: GrantTarget = Form.useWatch('target', form) ?? 'user';
  const rowLimit = Form.useWatch('row_limit_override', form);
  // Non-blocking: the value is valid, it just cannot take effect (#946).
  const rowLimitHasNoEffect = typeof rowLimit === 'number' && rowLimit >= maxRowsPerQuery;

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

  const schemaQuery = useQuery({
    queryKey: datasourceKeys.schema(dsId),
    queryFn: () => getDatasourceSchema(dsId),
    enabled: open,
    staleTime: 5 * 60_000,
    retry: false,
  });

  useEffect(() => {
    if (open) {
      form.resetFields();
    }
  }, [open, form]);

  const taken = useMemo(() => new Set(existingUserIds), [existingUserIds]);
  const eligible: User[] = useMemo(
    () =>
      (usersQuery.data?.content ?? []).filter((u) => u.active && !taken.has(u.id)),
    [usersQuery.data, taken],
  );

  const takenGroups = useMemo(() => new Set(existingGroupIds), [existingGroupIds]);
  const eligibleGroups = useMemo(
    () => (groupsQuery.data ?? []).filter((g) => !takenGroups.has(g.id)),
    [groupsQuery.data, takenGroups],
  );

  const schemaOptions = useMemo(
    () =>
      (schemaQuery.data?.schemas ?? []).map((s) => ({
        value: s.name,
        label: s.name,
      })),
    [schemaQuery.data],
  );

  const tableOptions = useMemo(() => {
    const schemas = schemaQuery.data?.schemas ?? [];
    const filter =
      selectedSchemas && selectedSchemas.length > 0
        ? new Set(selectedSchemas)
        : null;
    const seen = new Set<string>();
    const opts: { value: string; label: string }[] = [];
    for (const s of schemas) {
      if (filter && !filter.has(s.name)) continue;
      for (const tb of s.tables) {
        if (seen.has(tb.name)) continue;
        seen.add(tb.name);
        opts.push({ value: tb.name, label: tb.name });
      }
    }
    return opts;
  }, [schemaQuery.data, selectedSchemas]);

  // Deny entries are schema-qualified: a bare name would deny that table in every schema.
  const deniedTableOptions = useMemo(() => {
    const schemas = schemaQuery.data?.schemas ?? [];
    const filter =
      selectedSchemas && selectedSchemas.length > 0 ? new Set(selectedSchemas) : null;
    return schemas
      .filter((s) => !filter || filter.has(s.name))
      .flatMap((s) =>
        s.tables.map((tb) => ({ value: `${s.name}.${tb.name}`, label: `${s.name}.${tb.name}` })),
      );
  }, [schemaQuery.data, selectedSchemas]);

  const denyListRule = (
    max: number,
    isValid: (entry: string) => boolean,
    messages: { tooMany: string; blank: string; invalid: string },
  ) => ({
    validator: (_rule: unknown, value: string[] | undefined) => {
      const entries = value ?? [];
      if (entries.length > max) {
        return Promise.reject(new Error(messages.tooMany));
      }
      if (hasBlankEntry(entries)) {
        return Promise.reject(new Error(messages.blank));
      }
      if (entries.some((entry) => !isValid(entry))) {
        return Promise.reject(new Error(messages.invalid));
      }
      return Promise.resolve();
    },
  });

  const restrictedColumnOptions = useMemo(
    () => flattenSchemaToColumns(schemaQuery.data?.schemas ?? []),
    [schemaQuery.data],
  );

  const grantMutation = useMutation<
    DatasourcePermission | DatasourceGroupPermission,
    Error,
    GrantFormValues
  >({
    mutationFn: (values: GrantFormValues) => {
      const shared = {
        can_read: values.can_read,
        can_write: values.can_write,
        can_ddl: values.can_ddl,
        can_break_glass: values.can_break_glass,
        row_limit_override:
          typeof values.row_limit_override === 'number' ? values.row_limit_override : null,
        bytes_scanned_limit_override:
          supportsBytesCap(dbType) && typeof values.bytes_scanned_limit_override === 'number'
            ? values.bytes_scanned_limit_override
            : null,
        allowed_schemas:
          values.allowed_schemas && values.allowed_schemas.length > 0
            ? values.allowed_schemas
            : null,
        allowed_tables:
          values.allowed_tables && values.allowed_tables.length > 0
            ? values.allowed_tables
            : null,
        restricted_columns:
          values.restricted_columns && values.restricted_columns.length > 0
            ? values.restricted_columns
            : null,
        denied_columns:
          values.denied_columns && values.denied_columns.length > 0
            ? values.denied_columns
            : null,
        denied_schemas:
          values.denied_schemas && values.denied_schemas.length > 0
            ? values.denied_schemas
            : null,
        denied_tables:
          values.denied_tables && values.denied_tables.length > 0 ? values.denied_tables : null,
        denied_shapes: deniedShapesPayload(values.denied_shapes),
        expires_at: values.expires_at ? values.expires_at.toISOString() : null,
      };
      if (values.target === 'group') {
        const payload: CreateGroupPermissionInput = { group_id: values.group_id!, ...shared };
        return grantGroupPermission(dsId, payload);
      }
      const payload: CreatePermissionInput = { user_id: values.user_id!, ...shared };
      return grantPermission(dsId, payload);
    },
    onSuccess: (_data, values) => {
      void queryClient.invalidateQueries({
        queryKey:
          values.target === 'group'
            ? datasourceKeys.groupPermissions(dsId)
            : datasourceKeys.permissions(dsId),
      });
      message.success(t('datasources.settings.grant_success'));
      onClose();
    },
    onError: (err) => {
      showApiError(message, err, datasourceGrantErrorMessage);
    },
  });

  const onFinish = (values: GrantFormValues) => {
    if (!values.can_read && !values.can_write && !values.can_ddl) {
      message.error(t('datasources.settings.grant_at_least_one_perm'));
      return;
    }
    if (values.can_break_glass && !values.expires_at) {
      message.warning(t('datasources.settings.grant_break_glass_no_expiry_hint'));
    }
    grantMutation.mutate(values);
  };

  return (
    <Modal
      open={open}
      title={t('datasources.settings.grant_modal_title')}
      onCancel={onClose}
      onOk={() => form.submit()}
      okText={t('datasources.settings.grant_submit')}
      cancelText={t('common.cancel')}
      confirmLoading={grantMutation.isPending}
      destroyOnHidden
      width={520}
    >
      <Form<GrantFormValues>
        form={form}
        layout="vertical"
        initialValues={{
          target: 'user',
          can_read: true,
          can_write: false,
          can_ddl: false,
          can_break_glass: false,
        }}
        onFinish={onFinish}
      >
        <Form.Item name="target" label={t('datasources.settings.grant_target_label')}>
          <Segmented<GrantTarget>
            block
            options={[
              { value: 'user', label: t('datasources.settings.grant_target_user') },
              { value: 'group', label: t('datasources.settings.grant_target_group') },
            ]}
          />
        </Form.Item>
        {target === 'group' ? (
          <Form.Item
            name="group_id"
            label={t('datasources.settings.grant_group_label')}
            rules={[
              { required: true, message: t('datasources.settings.grant_group_required') },
            ]}
          >
            <Select<string>
              showSearch={{ optionFilterProp: 'label' }}
              placeholder={t('datasources.settings.grant_group_placeholder')}
              loading={groupsQuery.isLoading}
              notFoundContent={
                groupsQuery.isLoading
                  ? t('datasources.settings.grant_user_loading')
                  : t('datasources.settings.grant_group_empty')
              }
              options={eligibleGroups.map((g) => ({
                value: g.id,
                label: g.name,
              }))}
            />
          </Form.Item>
        ) : (
          <Form.Item
            name="user_id"
            label={t('datasources.settings.grant_user_label')}
            rules={[
              { required: true, message: t('datasources.settings.grant_user_required') },
            ]}
          >
            <Select<string>
              showSearch={{ optionFilterProp: 'label' }}
              placeholder={t('datasources.settings.grant_user_placeholder')}
              loading={usersQuery.isLoading}
              notFoundContent={
                usersQuery.isLoading
                  ? t('datasources.settings.grant_user_loading')
                  : t('datasources.settings.grant_user_empty')
              }
              options={userSelectOptions(eligible)}
              optionRender={renderUserOption}
            />
          </Form.Item>
        )}
        <div className="u-grid u-gap-4 u-cols-3">
          <Form.Item
            name="can_read"
            label={t('datasources.settings.grant_perm_read_label')}
            valuePropName="checked"
          >
            <Switch />
          </Form.Item>
          <Form.Item
            name="can_write"
            label={t('datasources.settings.grant_perm_write_label')}
            valuePropName="checked"
          >
            <Switch />
          </Form.Item>
          <Form.Item
            name="can_ddl"
            label={t('datasources.settings.grant_perm_ddl_label')}
            valuePropName="checked"
          >
            <Switch />
          </Form.Item>
        </div>
        <Form.Item
          name="can_break_glass"
          label={t('datasources.settings.grant_perm_break_glass_label')}
          extra={t('datasources.settings.grant_perm_break_glass_help')}
          valuePropName="checked"
        >
          <Switch />
        </Form.Item>
        <Form.Item
          name="row_limit_override"
          label={t('datasources.settings.grant_row_limit_label')}
          extra={t('datasources.settings.grant_row_limit_help')}
          validateStatus={rowLimitHasNoEffect ? 'warning' : undefined}
          help={
            rowLimitHasNoEffect ? (
              <span data-testid="grant-row-limit-no-effect">
                {t('datasources.settings.grant_row_limit_no_effect', {
                  cap: fmtNum(maxRowsPerQuery),
                })}
              </span>
            ) : undefined
          }
          rules={[
            {
              type: 'number',
              min: 1,
              message: t('datasources.settings.grant_row_limit_min'),
            },
          ]}
        >
          <InputNumber
            min={1}
            className="u-w-full"
            placeholder={t('datasources.settings.grant_row_limit_placeholder')}
          />
        </Form.Item>
        {supportsBytesCap(dbType) && (
          <Form.Item
            name="bytes_scanned_limit_override"
            label={t('datasources.settings.grant_bytes_cap_label')}
            extra={t('datasources.settings.grant_bytes_cap_help')}
            rules={[
              {
                type: 'number',
                min: BYTES_CAP_MIN,
                message: t('datasources.settings.grant_bytes_cap_min'),
              },
            ]}
          >
            <BytesInput placeholder={t('datasources.settings.grant_bytes_cap_placeholder')} />
          </Form.Item>
        )}
        <Form.Item
          name="allowed_schemas"
          label={t('datasources.settings.grant_schemas_label')}
          extra={t('datasources.settings.grant_schemas_help')}
        >
          <Select
            mode="tags"
            tokenSeparators={[',', ' ']}
            placeholder={t('datasources.settings.grant_schemas_placeholder')}
            loading={schemaQuery.isLoading}
            options={schemaOptions}
            showSearch={{ optionFilterProp: 'label' }}
          />
        </Form.Item>
        <Form.Item
          name="allowed_tables"
          label={t('datasources.settings.grant_tables_label')}
          extra={t('datasources.settings.grant_tables_help')}
        >
          <Select
            mode="tags"
            tokenSeparators={[',', ' ']}
            placeholder={t('datasources.settings.grant_tables_placeholder')}
            loading={schemaQuery.isLoading}
            options={tableOptions}
            showSearch={{ optionFilterProp: 'label' }}
          />
        </Form.Item>
        <Form.Item
          name="denied_schemas"
          label={t('datasources.settings.grant_denied_schemas_label')}
          extra={t('datasources.settings.grant_denied_schemas_help')}
          rules={[
            denyListRule(DENIED_SCHEMAS_MAX, isValidDeniedSchema, {
              tooMany: t('datasources.settings.grant_denied_schemas_too_many'),
              blank: t('datasources.settings.grant_denied_schemas_blank'),
              invalid: t('datasources.settings.grant_denied_schemas_invalid'),
            }),
          ]}
        >
          <Select
            mode="tags"
            tokenSeparators={[',', ' ']}
            placeholder={t('datasources.settings.grant_denied_schemas_placeholder')}
            loading={schemaQuery.isLoading}
            options={schemaOptions}
            showSearch={{ optionFilterProp: 'label' }}
            allowClear
          />
        </Form.Item>
        <Form.Item
          name="denied_tables"
          label={t('datasources.settings.grant_denied_tables_label')}
          extra={t('datasources.settings.grant_denied_tables_help')}
          rules={[
            denyListRule(DENIED_TABLES_MAX, isValidDeniedTable, {
              tooMany: t('datasources.settings.grant_denied_tables_too_many'),
              blank: t('datasources.settings.grant_denied_tables_blank'),
              invalid: t('datasources.settings.grant_denied_tables_invalid'),
            }),
          ]}
        >
          <Select
            mode="tags"
            tokenSeparators={[',', ' ']}
            placeholder={t('datasources.settings.grant_denied_tables_placeholder')}
            loading={schemaQuery.isLoading}
            options={deniedTableOptions}
            showSearch={{ optionFilterProp: 'label' }}
            allowClear
          />
        </Form.Item>
        <Form.Item
          name="restricted_columns"
          label={t('datasources.settings.grant_columns_label')}
          extra={t('datasources.settings.grant_columns_help')}
        >
          <Select
            mode="tags"
            tokenSeparators={[',', ' ']}
            placeholder={t('datasources.settings.grant_columns_placeholder')}
            loading={schemaQuery.isLoading}
            options={restrictedColumnOptions}
            showSearch={{ optionFilterProp: 'label' }}
            allowClear
          />
        </Form.Item>
        {supportsDeniedColumns(dbType) && (
          <Form.Item
            name="denied_columns"
            label={t('datasources.settings.grant_denied_columns_label')}
            extra={t('datasources.settings.grant_denied_columns_help')}
            rules={[
              {
                validator: (_rule, value: string[] | undefined) => {
                  const entries = value ?? [];
                  if (entries.length > DENIED_COLUMNS_MAX) {
                    return Promise.reject(
                      new Error(t('datasources.settings.grant_denied_columns_too_many')),
                    );
                  }
                  if (entries.some((entry) => !isQualifiedColumnRef(entry))) {
                    return Promise.reject(
                      new Error(t('datasources.settings.grant_denied_columns_invalid')),
                    );
                  }
                  return Promise.resolve();
                },
              },
            ]}
          >
            <Select
              mode="tags"
              tokenSeparators={[',', ' ']}
              placeholder={t('datasources.settings.grant_denied_columns_placeholder')}
              loading={schemaQuery.isLoading}
              options={restrictedColumnOptions}
              showSearch={{ optionFilterProp: 'label' }}
              allowClear
            />
          </Form.Item>
        )}
        {supportsDeniedShapes(dbType) && (
          <Form.Item
            name="denied_shapes"
            label={t('datasources.settings.grant_denied_shapes_label')}
            extra={t('datasources.settings.grant_denied_shapes_help')}
            rules={[
              {
                type: 'array',
                max: DENIED_SHAPES_MAX,
                message: t('datasources.settings.grant_denied_shapes_too_many'),
              },
            ]}
          >
            <Select
              mode="multiple"
              placeholder={t('datasources.settings.grant_denied_shapes_placeholder')}
              options={enumOptions(QUERY_SHAPES, queryShapeLabel, t)}
              allowClear
            />
          </Form.Item>
        )}
        <Form.Item
          name="expires_at"
          label={t('datasources.settings.grant_expires_label')}
          extra={t('datasources.settings.grant_expires_help')}
          rules={[
            {
              validator: (_rule, value: Dayjs | null | undefined) => {
                if (value && value.isBefore(dayjs())) {
                  return Promise.reject(
                    new Error(t('datasources.settings.grant_expires_future')),
                  );
                }
                return Promise.resolve();
              },
            },
          ]}
        >
          <DatePicker
            showTime
            className="u-w-full"
            placeholder={t('datasources.settings.grant_expires_placeholder')}
          />
        </Form.Item>
      </Form>
    </Modal>
  );
}

function PermCell({ on }: { on: boolean }) {
  return on ? (
    <span
      className="u-inline-flex u-fg-success u-items-center u-justify-center u-rounded-sm" style={{ width: 20, height: 20, background: 'var(--risk-low-bg)' }}
    >
      <CheckOutlined className="u-text-xs" />
    </span>
  ) : (
    <span
      className="u-inline-block" style={{ width: 12, height: 2, background: 'var(--border-strong)', borderRadius: 1 }}
    />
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
