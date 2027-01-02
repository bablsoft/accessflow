import { Fragment, useEffect, useMemo, useRef, useState } from 'react';
import axios from 'axios';
import { Alert, App, Button, Card, Checkbox, Form, Input, Segmented, Select, Skeleton, Space, Tag } from 'antd';
import type { TableColumnsType } from 'antd';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { Link, useSearchParams, type Location } from 'react-router-dom';
import { useTranslation } from 'react-i18next';
import { CheckboxGroup } from '@/components/common/CheckboxGroup';
import { DataTable, Page, PageBody, StatusTag, UnsavedChangesGuard, useDirtyState } from '@/components/layout';
import { PageHeader } from '@/components/common/PageHeader';
import { useCompactTable } from '@/hooks/useCompactTable';
import { useLoadFailure } from '@/hooks/useLoadFailure';
import { useMediaQuery } from '@/hooks/useMediaQuery';
import { AccessStatusPill } from '@/components/common/AccessStatusPill';
import { Popconfirm } from '@/components/common/Popconfirm';
import { usePresetKey } from '@/hooks/usePresetKey';
import { formatDurationCompact, remainingTtlMs } from '@/utils/accessTtl';
import { showApiError } from '@/utils/showApiError';
import { reviewErrorMessage } from '@/utils/apiErrors';
import {
  accessRequestKeys,
  cancelAccessRequest,
  getRequestableDatasourceSchema,
  listMyAccessRequests,
  listRequestableConnectorOperations,
  listRequestableConnectors,
  listRequestableDatasources,
  submitAccessRequest,
} from '@/api/accessRequests';
import { getMyDatasourceAccess, myAccessKeys } from '@/api/myAccess';
import type { AccessRequest, AccessResourceKind, MyDatasourceAccessDetail } from '@/types/api';
import {
  ACCESS_DURATIONS,
  DEFAULT_ACCESS_DURATION,
  durationCovering,
  justificationStub,
  mergeWithCurrentGrant,
  parsePrefill,
  prefillFormValues,
  prefillResourceKind,
  type AccessCapability,
} from './accessRequestPrefill';

interface RequestFormValues {
  resource_kind: AccessResourceKind;
  datasource_id?: string;
  connector_id?: string;
  capabilities: string[];
  allowed_schemas?: string[];
  allowed_tables?: string[];
  allowed_operations?: string[];
  requested_duration: string;
  justification: string;
  pre_approve_queries?: boolean;
}

const defaultValues = (): Partial<RequestFormValues> => ({
  resource_kind: 'DATASOURCE',
  capabilities: ['read'],
  requested_duration: DEFAULT_ACCESS_DURATION,
});

/** Every field a prefill may have set, back to the form's blank state. */
const blankValues = (): Partial<RequestFormValues> => ({
  ...defaultValues(),
  datasource_id: undefined,
  connector_id: undefined,
  allowed_schemas: undefined,
  allowed_tables: undefined,
  allowed_operations: undefined,
  justification: undefined,
  pre_approve_queries: undefined,
});

/** No grant on the datasource is the ordinary case for someone asking for access. */
function isNotFound(err: unknown): boolean {
  return axios.isAxiosError(err) && err.response?.status === 404;
}

/** An in-page anchor (the skip link) keeps the query string, but asks for nothing. */
const isPrefillLink = ({ search, hash }: Location) => search !== '' && hash === '';

/** A prefilled link followed from the page itself starts the form again (#1479). */
export function RequestAccessPage() {
  const { key, isReplacedBy } = usePresetKey(isPrefillLink);
  return <RequestAccess key={key} replacedBy={isReplacedBy} />;
}

function RequestAccess({ replacedBy }: { replacedBy: (next: Location) => boolean }) {
  const { t } = useTranslation();
  const phone = useMediaQuery('(max-width: 720px)');
  const compact = useCompactTable();
  const { dirty, markDirty, markClean } = useDirtyState();
  const { message } = App.useApp();
  const queryClient = useQueryClient();
  const [form] = Form.useForm<RequestFormValues>();
  const [searchParams, setSearchParams] = useSearchParams();
  // The link that opened the page (#1450) — read once; later edits belong to the form.
  const [prefill] = useState(() => parsePrefill(searchParams));
  const [openedAt] = useState(() => Date.now());
  // Capabilities the last merge ticked for the selected datasource; null until one ran by hand.
  const carried = useRef<AccessCapability[] | null>(null);

  // Undefined until the form has mounted: a prefilled form waits for its lookups first.
  const watchedKind = Form.useWatch('resource_kind', form);
  const formMounted = watchedKind !== undefined;
  const resourceKind = watchedKind ?? prefillResourceKind(prefill);
  const isConnector = resourceKind === 'API_CONNECTOR';

  const datasources = useQuery({
    queryKey: accessRequestKeys.datasources(),
    queryFn: listRequestableDatasources,
    enabled: !isConnector,
  });

  const connectors = useQuery({
    queryKey: accessRequestKeys.connectors(),
    queryFn: listRequestableConnectors,
    enabled: isConnector,
  });

  const resourceList = isConnector ? connectors : datasources;
  const selectedDatasource = Form.useWatch('datasource_id', form);
  const selectedConnector = Form.useWatch('connector_id', form);
  const selectedSchemas = Form.useWatch('allowed_schemas', form);

  // A prefilled id counts only if the caller may request it; anything else is ignored silently.
  const prefillList = prefill.connector_id ? connectors : datasources;
  const prefillId = prefill.datasource_id ?? prefill.connector_id;
  const prefillListSettled = !prefillId || prefillList.isSuccess || prefillList.isError;
  const prefillKnown =
    !!prefillId && (prefillList.data ?? []).some((resource) => resource.id === prefillId);
  const prefillDatasource = prefillKnown ? prefill.datasource_id : undefined;

  // What the caller already holds on the datasource: an approved request replaces a time-boxed
  // direct grant, and cannot be approved at all next to a standing one.
  const accessTarget = formMounted ? selectedDatasource : prefillDatasource;
  const currentAccess = useQuery({
    queryKey: myAccessKeys.datasource(accessTarget ?? ''),
    queryFn: () => getMyDatasourceAccess(accessTarget as string),
    enabled: !isConnector && !!accessTarget,
    // A 404 means "no grant on this datasource", which a retry cannot change.
    retry: false,
  });
  const currentGrant = mergeWithCurrentGrant({}, currentAccess.data);
  const standingGrant = currentAccess.data?.jit_requestable === false;
  const currentAccessUnknown = currentAccess.isError && !isNotFound(currentAccess.error);

  const prefillSettled =
    prefillListSettled &&
    (!prefillDatasource || currentAccess.isSuccess || currentAccess.isError);
  const showForm = formMounted || prefillSettled;
  // Read by the form when it mounts, never again.
  const initialValues: Partial<RequestFormValues> = prefillKnown
    ? { ...defaultValues(), ...prefillFormValues(prefill, currentAccess.data, t, openedAt) }
    : defaultValues();

  // Leaving a datasource takes back what was filled in for it: the capabilities its grant added
  // and a justification that still names its tables. What the user ticked or wrote stays.
  const leaveDatasource = () => {
    const added =
      carried.current ??
      (prefillDatasource
        ? mergeWithCurrentGrant(
            prefill,
            queryClient.getQueryData<MyDatasourceAccessDetail>(
              myAccessKeys.datasource(prefillDatasource),
            ),
          ).carriedCapabilities
        : []);
    carried.current = [];
    const kept = (form.getFieldValue('capabilities') ?? []).filter(
      (c: string) => !(added as string[]).includes(c),
    );
    const stub = prefill.reason === 'denied' ? justificationStub(prefill, t) : '';
    form.setFieldsValue({
      capabilities: kept.length > 0 ? kept : ['read'],
      allowed_schemas: undefined,
      allowed_tables: undefined,
      ...(stub && form.getFieldValue('justification') === stub ? { justification: undefined } : {}),
    });
  };

  // Picking a datasource by hand starts the request from the grant it would replace as well.
  const carryCurrentGrant = async (datasourceId: string) => {
    let detail: MyDatasourceAccessDetail;
    try {
      detail = await queryClient.query({
        queryKey: myAccessKeys.datasource(datasourceId),
        queryFn: () => getMyDatasourceAccess(datasourceId),
        retry: false,
      });
    } catch {
      // No grant (404) leaves nothing to carry; any other failure is shown by the notice below.
      return;
    }
    if (form.getFieldValue('datasource_id') !== datasourceId) return;
    const merged = mergeWithCurrentGrant(
      {
        capabilities: form.getFieldValue('capabilities'),
        schemas: form.getFieldValue('allowed_schemas'),
        tables: form.getFieldValue('allowed_tables'),
      },
      detail,
    );
    if (!merged.replacesCurrent) return;
    carried.current = merged.carriedCapabilities;
    form.setFieldsValue({
      requested_duration: durationCovering(
        merged.currentExpiresAt,
        Date.now(),
        form.getFieldValue('requested_duration'),
      ),
      capabilities: merged.prefill.capabilities,
      allowed_schemas: merged.prefill.schemas?.length ? merged.prefill.schemas : undefined,
      allowed_tables: merged.prefill.tables?.length ? merged.prefill.tables : undefined,
    });
  };

  const schema = useQuery({
    queryKey: accessRequestKeys.schema(selectedDatasource ?? ''),
    queryFn: () => getRequestableDatasourceSchema(selectedDatasource as string),
    enabled: !isConnector && !!selectedDatasource,
    staleTime: 5 * 60_000,
    retry: false,
  });

  const operations = useQuery({
    queryKey: accessRequestKeys.connectorOperations(selectedConnector ?? ''),
    queryFn: () => listRequestableConnectorOperations(selectedConnector as string),
    enabled: isConnector && !!selectedConnector,
    staleTime: 5 * 60_000,
    retry: false,
  });

  const schemaOptions = useMemo(
    () => (schema.data?.schemas ?? []).map((s) => ({ value: s.name, label: s.name })),
    [schema.data],
  );

  const tableOptions = useMemo(() => {
    const schemas = schema.data?.schemas ?? [];
    const filter =
      selectedSchemas && selectedSchemas.length > 0 ? new Set(selectedSchemas) : null;
    const seen = new Set<string>();
    const opts: { value: string; label: string }[] = [];
    for (const s of schemas) {
      if (filter && !filter.has(s.name)) continue;
      for (const tb of s.tables) {
        if (seen.has(tb)) continue;
        seen.add(tb);
        opts.push({ value: tb, label: tb });
      }
    }
    return opts;
  }, [schema.data, selectedSchemas]);

  const operationOptions = useMemo(
    () =>
      (operations.data ?? []).map((op) => ({
        value: op.operation_id,
        label: op.summary ? `${op.verb} ${op.path} — ${op.summary}` : `${op.verb} ${op.path}`,
      })),
    [operations.data],
  );

  const mine = useQuery({
    queryKey: accessRequestKeys.mine({ size: 50 }),
    queryFn: () => listMyAccessRequests({ size: 50 }),
  });
  const mineFailure = useLoadFailure(mine);

  // The single most relevant request to surface above the form: the newest one
  // that is still pending approval or an approved grant that hasn't expired yet.
  const activeRequest = useMemo(() => {
    const items = mine.data?.content ?? [];
    return (
      [...items]
        .sort((a, b) => b.created_at.localeCompare(a.created_at))
        .find(
          (r) =>
            r.status === 'PENDING' ||
            (r.status === 'APPROVED' && (remainingTtlMs(r.expires_at) ?? 0) > 0),
        ) ?? null
    );
  }, [mine.data]);

  // Keep the highlighted TTL countdown fresh while an active grant is shown,
  // without re-fetching: a 1-minute tick re-renders the compact remaining time.
  const [, forceTick] = useState(0);
  const hasActiveTtl = activeRequest?.status === 'APPROVED';
  useEffect(() => {
    if (!hasActiveTtl) return;
    const id = setInterval(() => forceTick((n) => n + 1), 60_000);
    return () => clearInterval(id);
  }, [hasActiveTtl]);

  const invalidateMine = () =>
    void queryClient.invalidateQueries({ queryKey: accessRequestKeys.all });

  const submit = useMutation({
    mutationFn: (values: RequestFormValues) =>
      submitAccessRequest(
        values.resource_kind === 'API_CONNECTOR'
          ? {
              connector_id: values.connector_id,
              can_read: values.capabilities.includes('read'),
              can_write: values.capabilities.includes('write'),
              can_ddl: false,
              allowed_operations: values.allowed_operations?.length
                ? values.allowed_operations
                : null,
              requested_duration: values.requested_duration,
              justification: values.justification,
            }
          : {
              datasource_id: values.datasource_id,
              can_read: values.capabilities.includes('read'),
              can_write: values.capabilities.includes('write'),
              can_ddl: values.capabilities.includes('ddl'),
              allowed_schemas: values.allowed_schemas?.length ? values.allowed_schemas : null,
              allowed_tables: values.allowed_tables?.length ? values.allowed_tables : null,
              requested_duration: values.requested_duration,
              justification: values.justification,
              pre_approve_queries: values.pre_approve_queries === true,
            },
      ),
    onSuccess: () => {
      invalidateMine();
      markClean();
      // Back to a blank form: resetFields alone would restore the prefill the page opened with.
      form.resetFields();
      form.setFieldsValue(blankValues());
      carried.current = [];
      if ([...searchParams.keys()].length > 0) setSearchParams({}, { replace: true });
      message.success(t('access.request.submit_success'));
    },
    onError: (err) => showApiError(message, err, reviewErrorMessage),
  });

  const cancel = useMutation({
    mutationFn: (id: string) => cancelAccessRequest(id),
    onSuccess: () => {
      invalidateMine();
      message.success(t('access.request.cancel_success'));
    },
    onError: (err) => showApiError(message, err, reviewErrorMessage),
  });

  const kindTag = (r: AccessRequest) =>
    r.resource_kind === 'API_CONNECTOR' ? (
      <StatusTag tone="info">{t('access.kind.api_connector')}</StatusTag>
    ) : (
      <Tag>{t('access.kind.datasource')}</Tag>
    );

  const resourceName = (r: AccessRequest) =>
    r.connector_name ?? r.datasource_name ?? r.connector_id ?? r.datasource_id;

  const capabilityTags = (r: AccessRequest) => (
    <Space size={4} wrap>
      {r.can_read && <Tag>{t('access.request.can_read')}</Tag>}
      {r.can_write && <StatusTag tone="warning">{t('access.request.can_write')}</StatusTag>}
      {r.can_ddl && <StatusTag tone="danger">{t('access.request.can_ddl')}</StatusTag>}
      {r.pre_approve_queries && <StatusTag tone="info">{t('access.request.pre_approve_tag')}</StatusTag>}
      {(r.allowed_operations?.length ?? 0) > 0 && (
        <StatusTag tone="accent">
          {t('access.request.operations_tag', { count: r.allowed_operations?.length ?? 0 })}
        </StatusTag>
      )}
    </Space>
  );

  const expiresCell = (r: AccessRequest) => {
    if (!r.expires_at) return <span className="muted">—</span>;
    const ms = remainingTtlMs(r.expires_at);
    if (ms === null) return <span className="muted">—</span>;
    if (r.status !== 'APPROVED' || ms <= 0) {
      return <span className="muted">{t('access.ttl.expired')}</span>;
    }
    return <StatusTag tone="success">{t('access.ttl.remaining', { value: formatDurationCompact(ms) })}</StatusTag>;
  };

  const columns: TableColumnsType<AccessRequest> = [
    {
      title: t('access.request.resource'),
      render: (_v, r) => (
        <>
          <Space size={6} wrap>
            {kindTag(r)}
            <span>{resourceName(r)}</span>
          </Space>
          {/* There is no detail page to look these up on, so they move here with their columns. */}
          {compact && (
            <div className="muted u-text-xs">
              {t('access.request.duration')}: <span className="mono">{r.requested_duration}</span>{' '}
              {r.expires_at && expiresCell(r)}
            </div>
          )}
        </>
      ),
    },
    { title: t('access.request.capabilities'), render: (_v, r) => capabilityTags(r) },
    {
      title: t('access.request.duration'),
      dataIndex: 'requested_duration',
      responsive: ['md'],
      render: (v: string) => <span className="mono">{v}</span>,
    },
    {
      title: t('access.columns.status'),
      dataIndex: 'status',
      render: (_v, r) => <AccessStatusPill status={r.status} size="sm" />,
    },
    { title: t('access.columns.expires'), responsive: ['md'], render: (_v, r) => expiresCell(r) },
    {
      title: '',
      key: 'actions',
      align: 'right',
      render: (_v, r) =>
        r.status === 'PENDING' ? (
          <Popconfirm
            title={t('access.request.cancel_confirm')}
            onConfirm={() => cancel.mutate(r.id)}
            okText={t('common.yes')}
            cancelText={t('common.no')}
          >
            <Button size="small" danger loading={cancel.isPending}>
              {t('access.request.cancel')}
            </Button>
          </Popconfirm>
        ) : null,
    },
  ];

  // Keyed, so that turning the phone moves the form instead of starting it again.
  const myRequests = (
    <Fragment key="mine">
      <h2 className="u-text-lg" style={{ margin: phone ? '32px 0 12px' : '0 0 12px' }}>{t('access.request.my_requests')}</h2>
      <DataTable
        rowKey="id"
        skeleton={mine.isPending}
        failure={mineFailure}
        errorTitle={t('access.request.load_error')}
        emptyTitle={t('access.request.empty')}
        emptyDescription={t('access.request.empty_description')}
        columns={columns}
        dataSource={mine.data?.content ?? []}
        pagination={false}
        scroll={compact ? { x: true } : undefined}
      />
    </Fragment>
  );
  const newRequest = (
    <Fragment key="new">
      <h2 className="u-text-lg" style={{ margin: phone ? '0 0 12px' : '32px 0 12px' }}>{t('access.request.new_heading')}</h2>
      <Card className="u-mb-6 u-max-w-text">
        {!showForm ? (
          <Skeleton active />
        ) : (
        <Form<RequestFormValues>
          form={form}
          name="access-request"
          onValuesChange={markDirty}
          layout="vertical"
          onFinish={(values) => submit.mutate(values)}
          initialValues={initialValues}
        >
          <UnsavedChangesGuard when={dirty} replacedBy={replacedBy} />
          <Form.Item name="resource_kind" label={t('access.request.resource_type')}>
            <Segmented
              options={[
                { value: 'DATASOURCE', label: t('access.kind.datasource') },
                { value: 'API_CONNECTOR', label: t('access.kind.api_connector') },
              ]}
              onChange={() => {
                carried.current = [];
                form.setFieldsValue({
                  datasource_id: undefined,
                  connector_id: undefined,
                  capabilities: ['read'],
                  allowed_schemas: undefined,
                  allowed_tables: undefined,
                  allowed_operations: undefined,
                  pre_approve_queries: undefined,
                });
              }}
            />
          </Form.Item>

          {resourceList.isError && (
            <Alert
              type="error"
              showIcon
              className="u-mb-4"
              data-testid="access-resources-error"
              title={t('access.request.resources_load_failed')}
              action={
                <Button size="small" onClick={() => void resourceList.refetch()}>
                  {t('common.retry')}
                </Button>
              }
            />
          )}
          {isConnector ? (
            <Form.Item
              name="connector_id"
              label={t('access.request.connector')}
              rules={[{ required: true, message: t('access.request.validation.connector_required') }]}
            >
              <Select
                placeholder={t('access.request.connector_placeholder')}
                loading={connectors.isLoading}
                options={(connectors.data ?? []).map((c) => ({
                  value: c.id,
                  label: `${c.name} (${c.protocol})`,
                }))}
                showSearch={{ optionFilterProp: 'label' }}
                onChange={() => form.setFieldsValue({ allowed_operations: undefined })}
              />
            </Form.Item>
          ) : (
            <Form.Item
              name="datasource_id"
              label={t('access.request.datasource')}
              rules={[{ required: true, message: t('access.request.validation.datasource_required') }]}
            >
              <Select
                placeholder={t('access.request.datasource_placeholder')}
                loading={datasources.isLoading}
                options={(datasources.data ?? []).map((d) => ({ value: d.id, label: d.name }))}
                showSearch={{ optionFilterProp: 'label' }}
                onChange={(id?: string) => {
                  leaveDatasource();
                  if (id) void carryCurrentGrant(id);
                }}
              />
            </Form.Item>
          )}

          {!isConnector && standingGrant && (
            <Alert
              type="warning"
              showIcon
              className="u-mb-4"
              data-testid="access-standing-grant"
              title={t('access.request.standing_grant')}
            />
          )}
          {!isConnector && currentGrant.replacesCurrent && (
            <Alert
              type="info"
              showIcon
              // Advice, not an error: it must not interrupt a screen reader on every pick.
              role="status"
              className="u-mb-4"
              data-testid="access-replaces-current"
              title={
                currentGrant.currentUnrestricted
                  ? t('access.request.replaces_current_all_tables')
                  : t('access.request.replaces_current')
              }
            />
          )}
          {!isConnector && currentAccessUnknown && (
            <Alert
              type="warning"
              showIcon
              className="u-mb-4"
              data-testid="access-current-unknown"
              title={t('access.request.current_access_unknown')}
            />
          )}

          <Form.Item
            name="capabilities"
            label={t('access.request.capabilities')}
            rules={[{ required: true, message: t('access.request.validation.capability_required') }]}
          >
            <CheckboxGroup
              options={
                isConnector
                  ? [
                      { value: 'read', label: t('access.request.can_read') },
                      { value: 'write', label: t('access.request.can_write') },
                    ]
                  : [
                      { value: 'read', label: t('access.request.can_read') },
                      { value: 'write', label: t('access.request.can_write') },
                      { value: 'ddl', label: t('access.request.can_ddl') },
                    ]
              }
            />
          </Form.Item>

          {isConnector ? (
            <Form.Item
              name="allowed_operations"
              label={t('access.request.operations')}
              extra={t('access.request.operations_hint')}
            >
              <Select
                mode="multiple"
                placeholder={t('access.request.operations_placeholder')}
                options={operationOptions}
                loading={operations.isLoading}
                showSearch={{ optionFilterProp: 'label' }}
              />
            </Form.Item>
          ) : (
            <>
              <Form.Item name="allowed_schemas" label={t('access.request.schemas')}>
                <Select
                  mode="tags"
                  placeholder={t('access.request.schemas_placeholder')}
                  tokenSeparators={[',']}
                  options={schemaOptions}
                  loading={schema.isLoading}
                  showSearch={{ optionFilterProp: 'label' }}
                />
              </Form.Item>

              <Form.Item name="allowed_tables" label={t('access.request.tables')}>
                <Select
                  mode="tags"
                  placeholder={t('access.request.tables_placeholder')}
                  tokenSeparators={[',']}
                  options={tableOptions}
                  loading={schema.isLoading}
                  showSearch={{ optionFilterProp: 'label' }}
                />
              </Form.Item>

              <Form.Item
                name="pre_approve_queries"
                valuePropName="checked"
                extra={t('access.request.pre_approve_hint')}
                className="u-mb-3"
              >
                <Checkbox>{t('access.request.pre_approve_label')}</Checkbox>
              </Form.Item>
            </>
          )}

          <Form.Item
            name="requested_duration"
            label={t('access.request.duration')}
            rules={[{ required: true, message: t('access.request.validation.duration_required') }]}
          >
            <Select
              options={ACCESS_DURATIONS.map((d) => ({ value: d, label: t(`access.request.durations.${d}` as const) }))}
            />
          </Form.Item>

          <Form.Item
            name="justification"
            label={t('access.request.justification')}
            rules={[
              { required: true, message: t('access.request.validation.justification_required') },
              { max: 4000, message: t('access.request.validation.justification_max') },
            ]}
          >
            <Input.TextArea
              rows={3}
              maxLength={4000}
              placeholder={t('access.request.justification_placeholder')}
            />
          </Form.Item>

          <Button type="primary" htmlType="submit" loading={submit.isPending}>
            {t('access.request.submit')}
          </Button>
        </Form>
        )}
      </Card>
    </Fragment>
  );

  return (
    <Page>
      <PageHeader
        title={t('access.request.title')}
        subtitle={t('access.request.subtitle')}
        actions={<Link to="/my-access">{t('access.request.see_my_access')}</Link>}
      />

      <PageBody>
        {activeRequest && (
          <Card
            title={t('access.request.active_title')}
            className="u-mb-6 u-max-w-text" style={{ borderLeft: '3px solid var(--accent)' }}
          >
            <Space orientation="vertical" size={8} className="u-w-full">
              <div className="u-flex u-items-center u-gap-3 u-wrap">
                {kindTag(activeRequest)}
                <span className="u-fw-600">{resourceName(activeRequest)}</span>
                <AccessStatusPill status={activeRequest.status} size="sm" />
              </div>
              {capabilityTags(activeRequest)}
              {activeRequest.status === 'APPROVED' ? (
                <div>{expiresCell(activeRequest)}</div>
              ) : (
                <span className="muted">{t('access.request.awaiting_approval')}</span>
              )}
            </Space>
          </Card>
        )}

        {phone ? [newRequest, myRequests] : [myRequests, newRequest]}
      </PageBody>
    </Page>
  );
}
