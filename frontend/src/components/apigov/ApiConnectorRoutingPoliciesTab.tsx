import { useEffect, useState } from 'react';
import { Alert, App, Button, Form, Input, InputNumber, Modal, Select, Switch } from 'antd';
import type { TableColumnsType } from 'antd';
import { PlusOutlined } from '@ant-design/icons';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { DataTable, StatusTag, useDirtyClose } from '@/components/layout';
import { useLoadFailure } from '@/hooks/useLoadFailure';
import {
  apiRoutingPolicyKeys,
  createApiRoutingPolicy,
  deleteApiRoutingPolicy,
  listApiRoutingPolicies,
  updateApiRoutingPolicy,
} from '@/api/apiRoutingPolicies';
import { apiConnectorKeys, listApiOperations } from '@/api/apiConnectors';
import { Popconfirm } from '@/components/common/Popconfirm';
import {
  RISK_LEVELS,
  ROUTING_ACTIONS,
  enumOptions,
  riskLevelLabel,
  routingActionLabel,
} from '@/utils/enumLabels';
import { HTTP_VERBS } from '@/utils/httpVerbs';
import { apiErrorMessage } from '@/utils/apiErrors';
import { showApiError } from '@/utils/showApiError';
import {
  CREATE_DEFAULTS,
  MAX_OPERATIONS,
  MAX_OPERATION_LENGTH,
  MAX_VERBS,
  MAX_VERB_LENGTH,
  actionRequiresApprovals,
  conditionsSummary,
  toFormValues,
  toInput,
  type ApiRoutingPolicyFormValues,
} from './apiRoutingPolicyForm';
import type { ApiRoutingPolicy, RoutingAction } from '@/types/api';

interface Props {
  connectorId: string;
  /** Jumps to the Simulate tab, where a policy can be checked against a hypothetical call. */
  onOpenSimulate: () => void;
}

export function ApiConnectorRoutingPoliciesTab({ connectorId, onOpenSimulate }: Props) {
  const { t } = useTranslation();
  const { message } = App.useApp();
  const queryClient = useQueryClient();
  const [modalFor, setModalFor] = useState<'create' | ApiRoutingPolicy | null>(null);
  const [form] = Form.useForm<ApiRoutingPolicyFormValues>();
  const action: RoutingAction = Form.useWatch('action', form) ?? 'REQUIRE_APPROVALS';

  const policiesQuery = useQuery({
    queryKey: apiRoutingPolicyKeys.forConnector(connectorId),
    queryFn: () => listApiRoutingPolicies(connectorId),
    enabled: !!connectorId,
  });
  const failure = useLoadFailure(policiesQuery);
  const operationsQuery = useQuery({
    queryKey: apiConnectorKeys.operations(connectorId),
    queryFn: () => listApiOperations(connectorId),
    enabled: !!connectorId,
  });

  useEffect(() => {
    if (modalFor === null) return;
    form.setFieldsValue(modalFor === 'create' ? CREATE_DEFAULTS : toFormValues(modalFor));
  }, [modalFor, form]);

  // An org-wide policy shows on every connector's tab, so the whole family is invalidated.
  const invalidate = () => queryClient.invalidateQueries({ queryKey: apiRoutingPolicyKeys.all });
  const onError = (err: unknown) => {
    showApiError(message, err, (e) => apiErrorMessage(e, () => t('apiGov.error')));
    // A 409 means the list on screen is stale; refetch so reopening the policy gets its new version.
    void invalidate();
  };

  const saveMutation = useMutation({
    // The target travels with the call, so the toast names what was saved even if the modal
    // state has moved on by the time the request returns.
    mutationFn: ({ values, target }: { values: ApiRoutingPolicyFormValues; target: 'create' | ApiRoutingPolicy }) => {
      const input = toInput(values, connectorId);
      return target === 'create'
        ? createApiRoutingPolicy(input)
        : updateApiRoutingPolicy(target.id, { ...input, version: target.version });
    },
    onSuccess: (_saved, { target }) => {
      message.success(
        target === 'create' ? t('apiGov.routingPolicies.created') : t('apiGov.routingPolicies.updated'),
      );
      setModalFor(null);
      void invalidate();
    },
    onError,
  });

  const deleteMutation = useMutation({
    mutationFn: (id: string) => deleteApiRoutingPolicy(id),
    onSuccess: () => {
      message.success(t('apiGov.routingPolicies.deleted'));
      void invalidate();
    },
    onError,
  });

  const columns: TableColumnsType<ApiRoutingPolicy> = [
    { title: t('apiGov.routingPolicies.priority'), dataIndex: 'priority', width: 90 },
    {
      title: t('apiGov.routingPolicies.name'),
      dataIndex: 'name',
      width: 220,
      render: (name: string, p) => (
        <span className="u-inline-flex u-items-center u-gap-2">
          {name}
          {p.connector_id == null && (
            <StatusTag tone="info">{t('apiGov.routingPolicies.scopeGlobal')}</StatusTag>
          )}
          {p.unknown_condition_keys.length > 0 && (
            <StatusTag tone="warning">{t('apiGov.routingPolicies.unknownKeysTag')}</StatusTag>
          )}
        </span>
      ),
    },
    {
      title: t('apiGov.routingPolicies.conditions'),
      key: 'conditions',
      render: (_v, p) => <span className="u-text-xs">{conditionsSummary(t, p.conditions)}</span>,
    },
    {
      title: t('apiGov.routingPolicies.action'),
      dataIndex: 'action',
      width: 180,
      render: (a: RoutingAction, p) => (
        <span>
          {routingActionLabel(t, a)}
          {p.required_approvals != null && (
            <span className="mono muted u-text-2xs u-ml-2">×{p.required_approvals}</span>
          )}
        </span>
      ),
    },
    {
      title: t('apiGov.routingPolicies.enabled'),
      dataIndex: 'enabled',
      width: 100,
      align: 'center' as const,
      render: (v: boolean) =>
        v ? '✓' : <span className="muted">{t('apiGov.routingPolicies.disabled')}</span>,
    },
    {
      title: '',
      key: 'actions',
      width: 160,
      render: (_v, row) => (
        <span className="u-flex u-gap-2">
          <Button size="small" onClick={() => setModalFor(row)}>
            {t('common.edit')}
          </Button>
          <Popconfirm
            title={t('apiGov.routingPolicies.deleteConfirm')}
            okText={t('common.delete')}
            cancelText={t('common.cancel')}
            onConfirm={() => deleteMutation.mutate(row.id)}
          >
            <Button size="small" danger>
              {t('common.delete')}
            </Button>
          </Popconfirm>
        </span>
      ),
    },
  ];

  const editing = modalFor !== null && modalFor !== 'create' ? modalFor : null;
  const discardGuard = useDirtyClose(modalFor !== null);
  const addButton = (
    <Button type="primary" icon={<PlusOutlined />} onClick={() => setModalFor('create')}>
      {t('apiGov.routingPolicies.add')}
    </Button>
  );

  return (
    <div className="u-flex u-col u-gap-3">
      <div className="muted u-text-xs u-leading-normal u-max-w-reading">
        {t('apiGov.routingPolicies.hint')}{' '}
        <Button type="link" size="small" className="u-p-0" onClick={onOpenSimulate}>
          {t('apiGov.routingPolicies.openSimulate')}
        </Button>
      </div>
      <div>
        {addButton}
      </div>
      <DataTable<ApiRoutingPolicy>
        rowKey="id"
        size="small"
        pagination={false}
        skeleton={policiesQuery.isPending}
        failure={failure}
        errorTitle={t('apiGov.routingPolicies.loadError')}
        dataSource={policiesQuery.data ?? []}
        emptyTitle={t('apiGov.routingPolicies.empty')}
        emptyDescription={t('apiGov.routingPolicies.emptyDescription')}
        emptyAction={addButton}
        columns={columns}
      />
      <Modal
        open={modalFor !== null}
        title={
          modalFor === 'create'
            ? t('apiGov.routingPolicies.createTitle')
            : t('apiGov.routingPolicies.editTitle')
        }
        onCancel={() => discardGuard.close(() => setModalFor(null))}
        okText={
          modalFor === 'create' ? t('apiGov.routingPolicies.create') : t('apiGov.routingPolicies.save')
        }
        confirmLoading={saveMutation.isPending}
        onOk={() => form.submit()}
        destroyOnHidden
      >
        {editing && editing.unknown_condition_keys.length > 0 && (
          <Alert
            type="warning"
            showIcon
            className="u-mb-3"
            title={t('apiGov.routingPolicies.unknownKeysTitle')}
            description={t('apiGov.routingPolicies.unknownKeysBody', {
              keys: editing.unknown_condition_keys.join(', '),
            })}
          />
        )}
        {/* Named because the always-mounted Configuration tab also declares a `name` field. */}
        <Form<ApiRoutingPolicyFormValues>
          form={form}
          onValuesChange={discardGuard.markDirty}
          name="api_routing_policy"
          layout="vertical"
          onFinish={(values) => saveMutation.mutate({ values, target: modalFor ?? 'create' })}
        >
          {/* Parity with Create/UpdateApiRoutingPolicyRequest: name @NotBlank @Size(max 255),
              action @NotNull, required_approvals @Min(1), priority @NotNull @Min(0),
              operations @Size(max 100) of @Size(max 255), verbs @Size(max 50) of @Size(max 255),
              min_budget_used_percent @Min(1). */}
          <Form.Item
            name="name"
            label={t('apiGov.routingPolicies.labelName')}
            rules={[{ required: true, whitespace: true, max: 255 }]}
          >
            <Input />
          </Form.Item>
          <Form.Item
            name="scoped"
            label={t('apiGov.routingPolicies.labelScope')}
            valuePropName="checked"
            extra={t('apiGov.routingPolicies.scopeHelp')}
          >
            <Switch
              size="small"
              checkedChildren={t('apiGov.routingPolicies.scopeThisConnector')}
              unCheckedChildren={t('apiGov.routingPolicies.scopeGlobal')}
            />
          </Form.Item>
          <Form.Item
            name="action"
            label={t('apiGov.routingPolicies.labelAction')}
            rules={[{ required: true }]}
          >
            <Select options={enumOptions(ROUTING_ACTIONS, routingActionLabel, t)} />
          </Form.Item>
          {actionRequiresApprovals(action) && (
            <Form.Item
              name="required_approvals"
              label={t('apiGov.routingPolicies.labelRequiredApprovals')}
              rules={[{ required: true, type: 'number', min: 1 }]}
            >
              <InputNumber min={1} precision={0} className="u-w-full" />
            </Form.Item>
          )}
          <Form.Item
            name="priority"
            label={t('apiGov.routingPolicies.labelPriority')}
            extra={t('apiGov.routingPolicies.priorityHelp')}
            rules={[{ required: true, type: 'number', min: 0 }]}
          >
            <InputNumber min={0} precision={0} className="u-w-full" />
          </Form.Item>
          <Form.Item name="call_kind" label={t('apiGov.routingPolicies.labelCallKind')}>
            <Select
              allowClear
              placeholder={t('apiGov.routingPolicies.any')}
              options={[
                { value: 'write', label: t('apiGov.routingPolicies.callKindWrite') },
                { value: 'read', label: t('apiGov.routingPolicies.callKindRead') },
              ]}
            />
          </Form.Item>
          <Form.Item
            name="verbs"
            label={t('apiGov.routingPolicies.labelVerbs')}
            extra={t('apiGov.routingPolicies.verbsHelp')}
            rules={[
              {
                validator: (_rule, value: string[] | undefined) => {
                  const verbs = value ?? [];
                  if (verbs.length > MAX_VERBS) {
                    return Promise.reject(new Error(t('apiGov.routingPolicies.tooManyVerbs')));
                  }
                  if (verbs.some((v) => v.length > MAX_VERB_LENGTH)) {
                    return Promise.reject(new Error(t('apiGov.routingPolicies.verbTooLong')));
                  }
                  return Promise.resolve();
                },
              },
            ]}
          >
            <Select
              mode="tags"
              allowClear
              tokenSeparators={[',']}
              placeholder={t('apiGov.routingPolicies.any')}
              options={HTTP_VERBS.map((v) => ({ value: v, label: v }))}
            />
          </Form.Item>
          <Form.Item
            name="operations"
            label={t('apiGov.routingPolicies.labelOperations')}
            extra={t('apiGov.routingPolicies.operationsHelp')}
            rules={[
              {
                validator: (_rule, value: string[] | undefined) => {
                  const operations = value ?? [];
                  if (operations.length > MAX_OPERATIONS) {
                    return Promise.reject(new Error(t('apiGov.routingPolicies.tooManyOperations')));
                  }
                  if (operations.some((o) => o.length > MAX_OPERATION_LENGTH)) {
                    return Promise.reject(new Error(t('apiGov.routingPolicies.operationTooLong')));
                  }
                  return Promise.resolve();
                },
              },
            ]}
          >
            <Select
              mode="tags"
              allowClear
              tokenSeparators={[',']}
              placeholder={t('apiGov.routingPolicies.any')}
              options={(operationsQuery.data ?? []).map((o) => ({
                value: o.operation_id,
                label: o.operation_id,
              }))}
            />
          </Form.Item>
          <Form.Item
            name="min_risk_level"
            label={t('apiGov.routingPolicies.labelMinRisk')}
            extra={t('apiGov.routingPolicies.minRiskHelp')}
          >
            <Select
              allowClear
              placeholder={t('apiGov.routingPolicies.any')}
              options={enumOptions(RISK_LEVELS, riskLevelLabel, t)}
            />
          </Form.Item>
          <Form.Item
            name="budget_state"
            label={t('apiGov.routingPolicies.labelBudgetState')}
            extra={t('apiGov.routingPolicies.budgetHelp')}
          >
            <Select
              allowClear
              placeholder={t('apiGov.routingPolicies.any')}
              options={[
                { value: 'exhausted', label: t('apiGov.routingPolicies.budgetExhausted') },
                { value: 'available', label: t('apiGov.routingPolicies.budgetAvailable') },
              ]}
            />
          </Form.Item>
          <Form.Item
            name="min_budget_used_percent"
            label={t('apiGov.routingPolicies.labelBudgetPercent')}
            rules={[{ type: 'number', min: 1 }]}
          >
            <InputNumber min={1} precision={0} suffix="%" className="u-w-full" />
          </Form.Item>
          <Form.Item
            name="enabled"
            label={t('apiGov.routingPolicies.labelEnabled')}
            valuePropName="checked"
          >
            <Switch size="small" />
          </Form.Item>
        </Form>
      </Modal>
    </div>
  );
}
