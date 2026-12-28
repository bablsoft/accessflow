import { useCallback, useRef, useState } from 'react';
import { flushSync } from 'react-dom';
import { Alert, App, Button, Form, Skeleton } from 'antd';
import { ArrowLeftOutlined, EditOutlined } from '@ant-design/icons';
import { useNavigate, useSearchParams } from 'react-router-dom';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import type { TFunction } from 'i18next';
import axios from 'axios';
import {
  UnsavedChangesGuard,
  WizardFooter,
  WizardLayout,
  WizardStep,
  WizardSteps,
  useConfirm,
  type WizardStepDef,
} from '@/components/layout';
import { PageHeader } from '@/components/common/PageHeader';
import { EmptyState } from '@/components/common/EmptyState';
import { TraceIdFooter } from '@/components/common/TraceIdFooter';
import {
  createDatasource,
  datasourceKeys,
  getDatasource,
  getDatasourceTypes,
  testConnection,
  updateDatasource,
} from '@/api/datasources';
import { setupProgressKeys } from '@/api/admin';
import {
  apiErrorTraceId,
  connectionTestFailure,
  datasourceCreateErrorMessage,
} from '@/utils/apiErrors';
import { supportsBytesCap, toBytesCapUpdate } from '@/utils/bytesCap';
import { toEnvironmentUpdate } from '@/utils/datasourceEnvironment';
import { useWizardStep } from '@/hooks/useWizardStep';
import type {
  ConnectionTestFailure,
  ConnectionTestResult,
  Datasource,
  DatasourceTypeOption,
  UpdateDatasourceInput,
} from '@/types/api';
import { DatasourceTypeSelector, optionKey } from '@/components/datasources/DatasourceTypeSelector';
import { ConnectionTester } from '@/components/datasources/ConnectionTester';
import { ConnectionStep } from '@/components/datasources/wizard/ConnectionStep';
import { DuplicateNotice } from '@/components/datasources/wizard/DuplicateNotice';
import { StartFromExisting } from '@/components/datasources/wizard/StartFromExisting';
import { ConnectionStringInput } from '@/components/datasources/wizard/ConnectionStringInput';
import {
  clearedValues,
  resolveConnectionString,
  type ConnectionStringField,
  type ConnectionStringOutcome,
} from '@/components/datasources/wizard/connectionStringFill';
import { acceptsConnectionString } from '@/utils/connectionString';
import {
  SettingsStep,
  type SettingsFormValues,
} from '@/components/datasources/wizard/SettingsStep';
import {
  AccessStep,
  type AccessFormValues,
} from '@/components/datasources/wizard/AccessStep';
import {
  duplicateName,
  findTypeOption,
  fromDatasource,
  toCreateInput,
  toUpdateInput,
  type ConnectionFormValues,
} from '@/components/datasources/wizard/connectionPayload';
import {
  connectionFieldLabel,
  failureField,
  type ConnectionFailureField,
} from '@/components/datasources/wizard/connectionFailure';
import { engineFlags } from '@/components/datasources/wizard/engineFlags';

type StepKey = 'type' | 'connection' | 'test' | 'settings' | 'access';
const STEP_KEYS: readonly StepKey[] = ['type', 'connection', 'test', 'settings', 'access'];
const CONNECTION_FORM_ID = 'datasource-wizard-connection';
const SETTINGS_FORM_ID = 'datasource-wizard-settings';
const ACCESS_FORM_ID = 'datasource-wizard-access';

interface SaveError {
  text: string;
  traceId: string | null;
}

/** What a duplicate starts from: the datasource to copy and the type it was created with. */
interface DuplicateSource {
  datasource: Datasource;
  type: DatasourceTypeOption;
}

function wizardSteps(t: TFunction): WizardStepDef<StepKey>[] {
  return [
    { key: 'type', title: t('datasources.create.step_type') },
    { key: 'connection', title: t('datasources.create.step_connection') },
    { key: 'test', title: t('datasources.create.step_test'), optional: true },
    { key: 'settings', title: t('datasources.create.step_settings') },
    { key: 'access', title: t('datasources.create.step_access') },
  ];
}

function WizardHeader() {
  const { t } = useTranslation();
  return (
    <PageHeader
      docsAnchor="cfg-datasources"
      title={t('datasources.create.title')}
      subtitle={t('datasources.create.subtitle')}
    />
  );
}

/** `/datasources/new`, or `/datasources/new?from=<id>` to start from a copy of a datasource. */
export default function DatasourceCreateWizardPage() {
  const [searchParams] = useSearchParams();
  const from = searchParams.get('from');
  return from ? <DuplicateLoader key={from} from={from} /> : <DatasourceWizard key="empty" />;
}

/** Loads what a duplicate needs before the wizard mounts, so its forms can start from it. */
function DuplicateLoader({ from }: { from: string }) {
  const { t } = useTranslation();
  const navigate = useNavigate();
  const [, setSearchParams] = useSearchParams();
  const [source, setSource] = useState<DuplicateSource | null>(null);
  const datasourceQuery = useQuery({
    queryKey: datasourceKeys.detail(from),
    queryFn: () => getDatasource(from),
    retry: false,
    refetchOnMount: 'always',
  });
  const typesQuery = useQuery({
    queryKey: datasourceKeys.types(),
    queryFn: getDatasourceTypes,
  });
  // Only what was fetched for this copy: a cached row may be outdated, or deleted since.
  const datasource =
    datasourceQuery.isFetchedAfterMount && !datasourceQuery.isError
      ? datasourceQuery.data
      : undefined;
  const types = typesQuery.data?.types;
  const type = datasource && types ? findTypeOption(types, datasource) : null;

  // Kept from the first load on: a later refetch must not take a half-filled form away.
  if (!source && datasource && type) setSource({ datasource, type });
  if (source) return <DatasourceWizard source={source} />;

  const startEmpty = (
    <Button onClick={() => setSearchParams({}, { replace: true })}>
      {t('datasources.create.duplicate_start_empty')}
    </Button>
  );
  let content = <Skeleton active paragraph={{ rows: 8 }} />;
  if (datasourceQuery.isError && isMissing(datasourceQuery.error)) {
    content = (
      <EmptyState
        title={t('datasources.create.duplicate_source_missing')}
        description={t('datasources.create.duplicate_source_missing_body')}
        action={startEmpty}
      />
    );
  } else if (datasource && types && !type) {
    content = (
      <EmptyState
        title={t('datasources.create.duplicate_type_missing')}
        description={t('datasources.create.duplicate_type_missing_body', { name: datasource.name })}
        action={startEmpty}
      />
    );
  } else if (datasourceQuery.isError || (!types && typesQuery.isError)) {
    content = (
      <EmptyState
        title={
          datasourceQuery.isError
            ? t('datasources.settings.load_error')
            : t('datasources.create.types_error_title')
        }
        description={extractDetail(datasourceQuery.error ?? typesQuery.error) ?? undefined}
        action={
          <div className="u-flex u-gap-2">
            <Button
              type="primary"
              onClick={() => {
                if (datasourceQuery.isError) void datasourceQuery.refetch();
                if (typesQuery.isError) void typesQuery.refetch();
              }}
            >
              {t('common.retry')}
            </Button>
            {startEmpty}
          </div>
        }
      />
    );
  }

  return (
    <WizardLayout
      stepKey="connection"
      header={<WizardHeader />}
      steps={
        <WizardSteps
          ariaLabel={t('datasources.create.steps_label')}
          steps={wizardSteps(t)}
          current="connection"
        />
      }
      footer={
        <WizardFooter
          start={
            <Button type="text" onClick={() => navigate('/datasources')}>
              {t('common.cancel')}
            </Button>
          }
        />
      }
    >
      {content}
    </WizardLayout>
  );
}

/** A malformed id is a 400; for the reader it is a datasource that does not exist, like a 404. */
function isMissing(err: unknown): boolean {
  const status = axios.isAxiosError(err) ? err.response?.status : undefined;
  return status === 404 || status === 400;
}

function DatasourceWizard({ source }: { source?: DuplicateSource }) {
  const { t } = useTranslation();
  const navigate = useNavigate();
  const queryClient = useQueryClient();
  const { message } = App.useApp();
  const confirm = useConfirm();
  const [selectedType, setSelectedType] = useState<DatasourceTypeOption | null>(
    source?.type ?? null,
  );
  const [connectionForm] = Form.useForm<ConnectionFormValues>();
  const [settingsForm] = Form.useForm<SettingsFormValues>();
  const [accessForm] = Form.useForm<AccessFormValues>();
  const [createdDatasource, setCreatedDatasource] = useState<Datasource | null>(null);
  const [testResult, setTestResult] = useState<ConnectionTestResult | null>(null);
  const [testFailure, setTestFailure] = useState<ConnectionTestFailure | null>(null);
  const [focusField, setFocusField] = useState<ConnectionFailureField | null>(null);
  // A copied value is unsaved until its step is. It also keeps Access closed until the copied
  // configuration is saved; finishing there would leave the copy with the default one.
  const [connectionDirty, setConnectionDirty] = useState(!!source);
  const [settingsDirty, setSettingsDirty] = useState(!!source);
  const [accessDirty, setAccessDirty] = useState(!!source);
  const [saveError, setSaveError] = useState<SaveError | null>(null);
  const [stringOutcome, setStringOutcome] = useState<ConnectionStringOutcome | null>(null);
  const filledByString = useRef<ConnectionStringField[]>([]);
  const dirty = connectionDirty || settingsDirty || accessDirty;

  // The database type is fixed once the datasource exists, so that step closes behind it. A step
  // with unsaved edits closes the steps that depend on it: the last one leaves the wizard, which
  // would drop them.
  const canShow = useCallback(
    (key: StepKey) => {
      if (key === 'type') return !createdDatasource && !source;
      if (key === 'connection') return !!selectedType;
      if (!createdDatasource || connectionDirty) return false;
      return key !== 'access' || !settingsDirty;
    },
    [connectionDirty, createdDatasource, selectedType, settingsDirty, source],
  );
  const [searchParams, setSearchParams] = useSearchParams();
  let fallbackStep: StepKey = createdDatasource || source ? 'connection' : 'type';
  if (searchParams.get('step') === 'access' && canShow('settings')) fallbackStep = 'settings';
  const [currentStep, goToStep] = useWizardStep(STEP_KEYS, fallbackStep, canShow);
  const openStep = useCallback(
    (key: StepKey, field: ConnectionFailureField | null = null) => {
      setSaveError(null);
      setFocusField(field);
      goToStep(key);
    },
    [goToStep],
  );

  const typesQuery = useQuery({
    queryKey: datasourceKeys.types(),
    queryFn: getDatasourceTypes,
  });

  const handleSelectType = useCallback(
    (option: DatasourceTypeOption) => {
      setSelectedType(option);
      setStringOutcome(null);
      if (option !== selectedType) {
        connectionForm.setFieldsValue(clearedValues(option, filledByString.current));
        filledByString.current = [];
      }
      connectionForm.setFieldsValue({
        port: option.default_port,
        ssl_mode: option.default_ssl_mode,
      });
      openStep('connection');
    },
    [connectionForm, openStep, selectedType],
  );

  // On the type step the string picks the type; after that it may only fill the chosen one.
  const applyConnectionString = (raw: string) => {
    const selected = currentStep === 'type' ? null : selectedType;
    const { outcome, fill } = resolveConnectionString(
      raw,
      typesQuery.data?.types ?? [],
      selected,
      filledByString.current,
    );
    if (fill) {
      if (!selected) handleSelectType(fill.type);
      connectionForm.setFieldsValue(fill.values);
      if (outcome.kind === 'applied') filledByString.current = outcome.fields;
      setConnectionDirty(true);
    }
    setStringOutcome(outcome);
  };

  const connectionStringInput = (
    <ConnectionStringInput
      outcome={stringOutcome}
      onApply={applyConnectionString}
      onDismiss={() => setStringOutcome(null)}
    />
  );

  // The guard below asks first when something was typed: changing `from` remounts the wizard.
  const startFrom = (datasourceId: string) => setSearchParams({ from: datasourceId });

  const reportSaveError = (err: unknown) => {
    const text =
      datasourceCreateErrorMessage(err) ?? extractDetail(err) ?? t('datasources.create.save_error');
    setSaveError({ text, traceId: apiErrorTraceId(err) ?? null });
  };

  const persistConnection = useMutation({
    mutationFn: async (values: ConnectionFormValues) => {
      if (!selectedType) {
        throw new Error('No datasource type selected');
      }
      return createdDatasource
        ? updateDatasource(createdDatasource.id, toUpdateInput(selectedType, values))
        : createDatasource(toCreateInput(selectedType, values));
    },
    onMutate: () => setSaveError(null),
    onSuccess: (saved) => {
      setCreatedDatasource(saved);
      setConnectionDirty(false);
      setStringOutcome(null);
      queryClient.setQueryData(datasourceKeys.detail(saved.id), saved);
      queryClient.invalidateQueries({ queryKey: datasourceKeys.lists() });
      queryClient.invalidateQueries({ queryKey: setupProgressKeys.current() });
      setTestResult(null);
      setTestFailure(null);
      openStep('test');
    },
    onError: (err: unknown) => {
      // A taken name belongs on the name field, where the fix is made.
      if (isNameConflict(err)) {
        connectionForm.setFields([
          { name: 'name', errors: [datasourceCreateErrorMessage(err) ?? ''] },
        ]);
        connectionForm.scrollToField('name');
        return;
      }
      reportSaveError(err);
    },
  });

  const testMutation = useMutation({
    mutationFn: async () => {
      if (!createdDatasource) {
        throw new Error('No persisted datasource id');
      }
      return testConnection(createdDatasource.id);
    },
    onMutate: () => {
      setTestResult(null);
      setTestFailure(null);
    },
    onSuccess: (result) => {
      setTestResult(result);
    },
    onError: (err: unknown) => 
      setTestFailure(connectionTestFailure(err, createdDatasource)),
  });

  const persistSettings = useMutation({
    mutationFn: async (values: SettingsFormValues) => {
      if (!createdDatasource) {
        throw new Error('No persisted datasource id');
      }
      const input: UpdateDatasourceInput = {
        connection_pool_size: values.connection_pool_size,
        max_rows_per_query: values.max_rows_per_query,
        ...toEnvironmentUpdate(values.environment),
        ai_analysis_enabled: values.ai_analysis_enabled,
        text_to_sql_enabled: values.text_to_sql_enabled,
        ai_config_id:
          values.ai_analysis_enabled || values.text_to_sql_enabled ? values.ai_config_id : null,
      };
      if (!values.ai_analysis_enabled && !values.text_to_sql_enabled) {
        input.clear_ai_config = true;
      }
      // The wizard has no field for the result cache, so a copy takes it over here.
      if (source) {
        input.result_cache_enabled = source.datasource.result_cache_enabled;
        const ttl = source.datasource.result_cache_ttl_seconds;
        if (ttl) input.result_cache_ttl_seconds = ttl;
      }
      // Bytes-scanned cap (#941): warehouse engines only, and never sent elsewhere.
      if (supportsBytesCap(createdDatasource.db_type)) {
        Object.assign(
          input,
          toBytesCapUpdate(
            values.max_bytes_scanned_per_query,
            createdDatasource.max_bytes_scanned_per_query,
          ),
        );
        if (values.bytes_cap_missing_estimate) {
          input.bytes_cap_missing_estimate = values.bytes_cap_missing_estimate;
        }
      }
      return updateDatasource(createdDatasource.id, input);
    },
    onMutate: () => setSaveError(null),
    onSuccess: (saved) => {
      setCreatedDatasource(saved);
      setSettingsDirty(false);
      queryClient.setQueryData(datasourceKeys.detail(saved.id), saved);
      queryClient.invalidateQueries({ queryKey: datasourceKeys.lists() });
      openStep('access');
    },
    onError: reportSaveError,
  });

  const persistAccess = useMutation({
    mutationFn: async (values: AccessFormValues) => {
      if (!createdDatasource) {
        throw new Error('No persisted datasource id');
      }
      return updateDatasource(createdDatasource.id, {
        review_plan_id: values.review_plan_id ?? null,
      });
    },
    onMutate: () => setSaveError(null),
    onSuccess: (saved) => {
      queryClient.setQueryData(datasourceKeys.detail(saved.id), saved);
      queryClient.invalidateQueries({ queryKey: datasourceKeys.lists() });
      message.success(t('datasources.create.save_success'));
      leave(`/datasources/${saved.id}/settings`);
    },
    onError: reportSaveError,
  });

  // The unsaved-changes guard reads `dirty` during navigation, so it has to be cleared first.
  const leave = (to: string) => {
    flushSync(() => {
      setConnectionDirty(false);
      setSettingsDirty(false);
      setAccessDirty(false);
    });
    navigate(to);
  };

  const cancel = () => {
    if (createdDatasource) {
      confirm({
        title: t('datasources.create.cancel_saved_title'),
        content: t('datasources.create.cancel_saved_body', { name: createdDatasource.name }),
        okText: t('datasources.create.cancel_leave'),
        onOk: () => leave('/datasources'),
      });
      return;
    }
    if (dirty) {
      confirm({
        title: t('common.unsaved_title'),
        content: t('common.unsaved_body'),
        okText: t('common.unsaved_discard'),
        onOk: () => leave('/datasources'),
      });
      return;
    }
    navigate('/datasources');
  };

  const steps = wizardSteps(t);

  const previousStep: StepKey | null =
    currentStep === 'access'
      ? 'settings'
      : currentStep === 'settings'
        ? 'test'
        : currentStep === 'test'
          ? 'connection'
          : currentStep === 'connection' && !createdDatasource && !source
            ? 'type'
            : null;

  const flags = selectedType ? engineFlags(selectedType) : null;
  const fieldToFix =
    flags && testFailure?.reason
      ? failureField(
          testFailure.reason,
          flags,
          connectionForm.getFieldsValue(true) as Partial<ConnectionFormValues>,
        )
      : null;

  let status: string | null = null;
  if (dirty) status = t('common.unsaved_hint');
  else if (createdDatasource) {
    status = t('datasources.create.saved_status', { name: createdDatasource.name });
  }

  const errorAlert = saveError && (
    <Alert
      type="error"
      showIcon
      closable={{ onClose: () => setSaveError(null) }}
      className="u-mb-4"
      title={saveError.text}
      description={saveError.traceId ? <TraceIdFooter traceId={saveError.traceId} /> : undefined}
    />
  );

  return (
    <WizardLayout
      stepKey={currentStep}
      width={currentStep === 'access' ? 'full' : 'form'}
      header={<WizardHeader />}
      steps={
        <WizardSteps
          ariaLabel={t('datasources.create.steps_label')}
          steps={steps}
          current={currentStep}
          canOpen={canShow}
          onOpen={openStep}
        />
      }
      footer={
        <WizardFooter
          start={
            <>
              {previousStep && (
                <Button icon={<ArrowLeftOutlined />} onClick={() => openStep(previousStep)}>
                  {t('datasources.create.back')}
                </Button>
              )}
              <Button type="text" onClick={cancel}>
                {t('common.cancel')}
              </Button>
            </>
          }
          status={status}
          end={
            <>
              {currentStep === 'connection' &&
                (createdDatasource && !connectionDirty ? (
                  <Button type="primary" onClick={() => openStep('test')}>
                    {t('datasources.create.next')}
                  </Button>
                ) : (
                  <Button
                    type="primary"
                    htmlType="submit"
                    form={CONNECTION_FORM_ID}
                    loading={persistConnection.isPending}
                  >
                    {createdDatasource
                      ? t('datasources.create.save_changes_and_retest')
                      : t('datasources.create.save_and_test')}
                  </Button>
                ))}
              {currentStep === 'test' && (
                <>
                  <Button onClick={() => openStep('settings')}>
                    {t('datasources.create.skip_test')}
                  </Button>
                  <Button
                    type="primary"
                    disabled={!testResult?.ok}
                    onClick={() => openStep('settings')}
                  >
                    {t('datasources.create.next')}
                  </Button>
                </>
              )}
              {currentStep === 'settings' && (
                <Button
                  type="primary"
                  htmlType="submit"
                  form={SETTINGS_FORM_ID}
                  loading={persistSettings.isPending}
                >
                  {t('datasources.create.save_and_continue')}
                </Button>
              )}
              {currentStep === 'access' && (
                <Button
                  type="primary"
                  htmlType="submit"
                  form={ACCESS_FORM_ID}
                  loading={persistAccess.isPending}
                >
                  {t('datasources.create.save_and_finish')}
                </Button>
              )}
            </>
          }
        />
      }
    >
      <UnsavedChangesGuard when={dirty} param="from" />
      {currentStep === 'type' && (
        <WizardStep
          title={t('datasources.create.step_type')}
          description={t('datasources.create.type_step_subtitle')}
        >
          {typesQuery.isLoading && (
            <div className="muted u-p-10 u-text-center">{t('datasources.create.types_loading')}</div>
          )}
          {!typesQuery.isLoading && (typesQuery.isError || !typesQuery.data) && (
            <EmptyState
              title={t('datasources.create.types_error_title')}
              description={t('datasources.create.types_error_body')}
            />
          )}
          {typesQuery.data && (
            <div className="u-flex u-col u-gap-4">
              {connectionStringInput}
              <StartFromExisting onSelect={startFrom} />
              <Alert
                type="info"
                showIcon
                closable={false}
                title={t('datasources.create.driver_policy_callout_title')}
                description={t('datasources.create.driver_policy_callout_body')}
              />
              <DatasourceTypeSelector
                types={typesQuery.data.types}
                selectedKey={selectedType ? optionKey(selectedType) : null}
                onSelect={handleSelectType}
              />
            </div>
          )}
        </WizardStep>
      )}
      {currentStep === 'connection' && selectedType && (
        <WizardStep
          title={t('datasources.create.step_connection')}
          description={t('datasources.create.connection_step_subtitle', {
            type: selectedType.display_name,
          })}
        >
          {errorAlert}
          {source && <DuplicateNotice source={source.datasource} />}
          <ConnectionStep
            form={connectionForm}
            formId={CONNECTION_FORM_ID}
            selectedType={selectedType}
            onFinish={(values) => persistConnection.mutate(values)}
            onValuesChange={() => setConnectionDirty(true)}
            focusField={focusField}
            initialValues={
              source && {
                ...fromDatasource(source.type, source.datasource),
                name: duplicateName(t, source.datasource.name),
              }
            }
            connectionStringInput={
              acceptsConnectionString(selectedType) ? connectionStringInput : null
            }
          />
        </WizardStep>
      )}
      {currentStep === 'test' && selectedType && createdDatasource && (
        <WizardStep
          title={t('datasources.create.step_test')}
          description={t('datasources.create.test_step_subtitle')}
        >
          <ConnectionTester
            driverStatus={selectedType.driver_status}
            pending={testMutation.isPending}
            result={testResult}
            failure={testFailure}
            action={
              <Button icon={<EditOutlined />} onClick={() => openStep('connection', fieldToFix)}>
                {flags && fieldToFix
                  ? t('datasources.create.fix_field', {
                      field: connectionFieldLabel(t, fieldToFix, flags),
                    })
                  : t('datasources.create.edit_connection')}
              </Button>
            }
            onRunTest={() => testMutation.mutate()}
          />
        </WizardStep>
      )}
      {currentStep === 'settings' && createdDatasource && (
        <WizardStep
          title={t('datasources.create.step_settings')}
          description={t('datasources.create.settings_step_subtitle')}
        >
          {errorAlert}
          <SettingsStep
            form={settingsForm}
            formId={SETTINGS_FORM_ID}
            createdDatasource={createdDatasource}
            defaults={source?.datasource}
            onFinish={(values) => persistSettings.mutate(values)}
            onValuesChange={() => setSettingsDirty(true)}
          />
        </WizardStep>
      )}
      {currentStep === 'access' && createdDatasource && (
        <WizardStep
          title={t('datasources.create.step_access')}
          description={t('datasources.create.access_step_subtitle')}
        >
          {errorAlert}
          <AccessStep
            form={accessForm}
            formId={ACCESS_FORM_ID}
            createdDatasource={createdDatasource}
            defaults={source?.datasource}
            onFinish={(values) => persistAccess.mutate(values)}
            onValuesChange={() => setAccessDirty(true)}
          />
        </WizardStep>
      )}
    </WizardLayout>
  );
}

function isNameConflict(err: unknown): boolean {
  return (
    axios.isAxiosError<{ error?: string }>(err) &&
    err.response?.data?.error === 'DATASOURCE_NAME_ALREADY_EXISTS'
  );
}

interface AxiosLikeError {
  response?: { data?: { detail?: string; title?: string } };
  message?: string;
}

function extractDetail(err: unknown): string | null {
  const axiosErr = err as AxiosLikeError;
  return (
    axiosErr?.response?.data?.detail ??
    axiosErr?.response?.data?.title ??
    axiosErr?.message ??
    null
  );
}
