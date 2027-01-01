import { useEffect, useMemo, useState } from 'react';
import { App, Button, DatePicker, Form, Input, Modal, Select } from 'antd';
import type { Dayjs } from 'dayjs';
import { PlusOutlined, ReloadOutlined } from '@ant-design/icons';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useNavigate } from 'react-router-dom';
import { useTranslation } from 'react-i18next';
import { DataTable, FilterBar, Page, PageBody } from '@/components/layout';
import { PageHeader } from '@/components/common/PageHeader';
import { useLastPageFallback } from '@/hooks/useLastPageFallback';
import { useLoadFailure } from '@/hooks/useLoadFailure';
import { Pill } from '@/components/common/Pill';
import {
  attestationKeys,
  createCampaign,
  listCampaigns,
  type CampaignListFilters,
} from '@/api/attestation';
import { listDatasources } from '@/api/datasources';
import { apiConnectorKeys, listApiConnectors } from '@/api/apiConnectors';
import { adminErrorMessage } from '@/utils/apiErrors';
import { showApiError } from '@/utils/showApiError';
import { fmtDate } from '@/utils/dateFormat';
import {
  ATTESTATION_CAMPAIGN_SCOPES,
  ATTESTATION_CAMPAIGN_STATUSES,
  ATTESTATION_PENDING_DEFAULTS,
  attestationCampaignScopeLabel,
  attestationCampaignStatusLabel,
  attestationPendingDefaultLabel,
  enumOptions,
} from '@/utils/enumLabels';
import { attestationCampaignStatusColor } from '@/utils/statusColors';
import type {
  AttestationCampaign,
  AttestationCampaignScope,
  AttestationCampaignStatus,
  AttestationPendingDefault,
  CreateAttestationCampaignRequest,
} from '@/types/api';

const PAGE_SIZE = 20;

export interface CampaignFormValues {
  name: string;
  description?: string;
  scope: AttestationCampaignScope;
  datasource_id?: string;
  connector_id?: string;
  pending_default: AttestationPendingDefault;
  scheduled_open_at: Dayjs;
  due_at: Dayjs;
}

/**
 * Maps the create form onto the request body. Only the target field of the chosen scope is sent;
 * the other is null, so a scope switch never leaks a stale datasource or connector id (#1328).
 */
export function toCreateCampaignRequest(values: CampaignFormValues): CreateAttestationCampaignRequest {
  return {
    name: values.name.trim(),
    description: values.description?.trim() || null,
    scope: values.scope,
    datasource_id: values.scope === 'DATASOURCE' ? (values.datasource_id ?? null) : null,
    connector_id: values.scope === 'CONNECTOR' ? (values.connector_id ?? null) : null,
    pending_default: values.pending_default,
    scheduled_open_at: values.scheduled_open_at.toISOString(),
    due_at: values.due_at.toISOString(),
  };
}

export default function CampaignListPage() {
  const { t } = useTranslation();
  const { message } = App.useApp();
  const navigate = useNavigate();
  const queryClient = useQueryClient();

  const [page, setPage] = useState(0);
  const [statusFilter, setStatusFilter] = useState<'all' | AttestationCampaignStatus>('all');
  const [creating, setCreating] = useState(false);

  const filters: CampaignListFilters = useMemo(
    () => ({
      page,
      size: PAGE_SIZE,
      status: statusFilter === 'all' ? undefined : statusFilter,
    }),
    [page, statusFilter],
  );

  const campaignsQuery = useQuery({
    queryKey: attestationKeys.campaignList(filters),
    queryFn: () => listCampaigns(filters),
  });
  const failure = useLoadFailure(campaignsQuery);
  const pastEnd = useLastPageFallback(page, campaignsQuery.data?.total_pages, setPage);

  const createMutation = useMutation({
    mutationFn: (body: CreateAttestationCampaignRequest) => createCampaign(body),
    onSuccess: () => {
      void queryClient.invalidateQueries({ queryKey: attestationKeys.campaigns() });
      message.success(t('attestation.create.success'));
      setCreating(false);
    },
    onError: (err) => showApiError(message, err, adminErrorMessage),
  });

  const campaigns = campaignsQuery.data?.content ?? [];

  return (
    <Page>
      <PageHeader
        docsAnchor="cfg-attestation"
        title={t('attestation.list.title')}
        subtitle={t('attestation.list.subtitle_count', {
          count: campaignsQuery.data?.total_elements ?? 0,
        })}
        actions={
          <>
            <Button icon={<ReloadOutlined />} onClick={() => campaignsQuery.refetch()}>
              {t('common.refresh')}
            </Button>
            <Button type="primary" icon={<PlusOutlined />} onClick={() => setCreating(true)}>
              {t('attestation.list.create')}
            </Button>
          </>
        }
      />
      <FilterBar>
        <Select
          value={statusFilter}
          onChange={(v) => {
            setStatusFilter(v);
            setPage(0);
          }}
          className="u-w-md"
          options={[
            { value: 'all', label: t('attestation.list.filter_all_statuses') },
            ...enumOptions(ATTESTATION_CAMPAIGN_STATUSES, attestationCampaignStatusLabel, t),
          ]}
        />
      </FilterBar>
      <PageBody flush>
        <DataTable<AttestationCampaign>
          rowKey="id"
          skeleton={campaignsQuery.isPending || pastEnd}
          failure={failure}
          errorTitle={t('attestation.list.load_error')}
          filtered={statusFilter !== 'all'}
          onClearFilters={() => {
            setStatusFilter('all');
            setPage(0);
          }}
          emptyTitle={t('attestation.list.empty_title')}
          emptyDescription={t('attestation.list.empty_description')}
          emptyAction={
            <Button type="primary" icon={<PlusOutlined />} onClick={() => setCreating(true)}>
              {t('attestation.list.create')}
            </Button>
          }
          dataSource={campaigns}
          scroll={{ x: 'max-content' }}
          onRowActivate={(record) => navigate(`/admin/attestation/${record.id}`)}
          pagination={{
            pageSize: PAGE_SIZE,
            current: page + 1,
            total: campaignsQuery.data?.total_elements ?? 0,
            onChange: (p) => setPage(p - 1),
          }}
          columns={[
            {
              title: t('attestation.list.col_name'),
              dataIndex: 'name',
              render: (name: string, c) => (
                <div>
                  <div className="u-text-sm u-fw-500">{name}</div>
                  {(c.datasource_name ?? c.connector_name) && (
                    <div className="mono muted u-text-2xs">
                      {c.datasource_name ?? c.connector_name}
                    </div>
                  )}
                </div>
              ),
            },
            {
              title: t('attestation.list.col_scope'),
              dataIndex: 'scope',
              width: 130,
              render: (scope: AttestationCampaignScope) => (
                <span className="u-text-xs">{attestationCampaignScopeLabel(t, scope)}</span>
              ),
            },
            {
              title: t('attestation.list.col_status'),
              dataIndex: 'status',
              width: 130,
              render: (status: AttestationCampaignStatus) => {
                const c = attestationCampaignStatusColor(status);
                return (
                  <Pill fg={c.fg} bg={c.bg} border={c.border} withDot size="sm">
                    {attestationCampaignStatusLabel(t, status)}
                  </Pill>
                );
              },
            },
            {
              title: t('attestation.list.col_due'),
              dataIndex: 'due_at',
              width: 170,
              render: (v: string) => <span className="muted">{fmtDate(v)}</span>,
            },
            {
              title: t('attestation.list.col_items'),
              dataIndex: 'total_items',
              width: 90,
              align: 'right' as const,
              render: (v: number) => <span className="mono">{v}</span>,
            },
            {
              title: t('attestation.list.col_actions'),
              key: 'actions',
              width: 90,
              align: 'right' as const,
              render: (_v, c) => (
                <Button
                  size="small"
                  onClick={(e) => {
                    e.stopPropagation();
                    navigate(`/admin/attestation/${c.id}`);
                  }}
                >
                  {t('attestation.list.view')}
                </Button>
              ),
            },
          ]}
        />
      </PageBody>

      <CreateCampaignModal
        open={creating}
        onClose={() => setCreating(false)}
        onSubmit={(values) => createMutation.mutate(values)}
        loading={createMutation.isPending}
      />
    </Page>
  );
}

function CreateCampaignModal({
  open,
  onClose,
  onSubmit,
  loading,
}: {
  open: boolean;
  onClose: () => void;
  onSubmit: (values: CreateAttestationCampaignRequest) => void;
  loading: boolean;
}) {
  const { t } = useTranslation();
  const [form] = Form.useForm<CampaignFormValues>();
  const scope = Form.useWatch('scope', form);

  const datasourcesQuery = useQuery({
    queryKey: ['datasources', 'list', { page: 0, size: 100 }],
    queryFn: () => listDatasources({ page: 0, size: 100 }),
    enabled: open,
  });

  const connectorsQuery = useQuery({
    queryKey: apiConnectorKeys.list({ size: 100 }),
    queryFn: () => listApiConnectors({ size: 100 }),
    enabled: open && scope === 'CONNECTOR',
  });

  useEffect(() => {
    if (open) {
      form.resetFields();
    }
  }, [open, form]);

  const datasourceOptions = (datasourcesQuery.data?.content ?? []).map((d) => ({
    value: d.id,
    label: d.name,
  }));

  const connectorOptions = (connectorsQuery.data?.content ?? []).map((c) => ({
    value: c.id,
    label: c.name,
  }));

  return (
    <Modal
      open={open}
      title={t('attestation.create.modal_title')}
      onCancel={onClose}
      onOk={() => form.submit()}
      okText={t('attestation.create.submit')}
      cancelText={t('common.cancel')}
      confirmLoading={loading}
      destroyOnHidden
    >
      <Form<CampaignFormValues>
        form={form}
        layout="vertical"
        initialValues={{ scope: 'ORGANIZATION', pending_default: 'KEEP' }}
        onFinish={(values) => onSubmit(toCreateCampaignRequest(values))}
      >
        <Form.Item
          name="name"
          label={t('attestation.create.label_name')}
          rules={[
            { required: true, message: t('validation.attestation_name_required') },
            { min: 3, max: 100, message: t('validation.attestation_name_size') },
          ]}
        >
          <Input maxLength={100} />
        </Form.Item>
        <Form.Item
          name="description"
          label={t('attestation.create.label_description')}
          rules={[{ max: 2000, message: t('validation.attestation_description_max') }]}
        >
          <Input.TextArea rows={3} maxLength={2000} showCount />
        </Form.Item>
        <Form.Item
          name="scope"
          label={t('attestation.create.label_scope')}
          rules={[{ required: true, message: t('validation.attestation_scope_required') }]}
        >
          <Select options={enumOptions(ATTESTATION_CAMPAIGN_SCOPES, attestationCampaignScopeLabel, t)} />
        </Form.Item>
        {scope === 'DATASOURCE' && (
          <Form.Item
            name="datasource_id"
            label={t('attestation.create.label_datasource')}
            rules={[{ required: true, message: t('validation.attestation_datasource_required') }]}
          >
            <Select
              placeholder={t('attestation.create.datasource_placeholder')}
              loading={datasourcesQuery.isLoading}
              options={datasourceOptions}
              showSearch={{ optionFilterProp: 'label' }}
            />
          </Form.Item>
        )}
        {scope === 'CONNECTOR' && (
          <Form.Item
            name="connector_id"
            label={t('attestation.create.label_connector')}
            rules={[{ required: true, message: t('validation.attestation_connector_required') }]}
          >
            <Select
              placeholder={t('attestation.create.connector_placeholder')}
              loading={connectorsQuery.isLoading}
              options={connectorOptions}
              showSearch={{ optionFilterProp: 'label' }}
            />
          </Form.Item>
        )}
        <Form.Item
          name="pending_default"
          label={t('attestation.create.label_pending_default')}
          extra={t('attestation.create.pending_default_help')}
          rules={[{ required: true }]}
        >
          <Select
            options={enumOptions(ATTESTATION_PENDING_DEFAULTS, attestationPendingDefaultLabel, t)}
          />
        </Form.Item>
        <Form.Item
          name="scheduled_open_at"
          label={t('attestation.create.label_scheduled_open_at')}
          rules={[{ required: true, message: t('validation.attestation_scheduled_open_required') }]}
        >
          <DatePicker showTime className="u-w-full" />
        </Form.Item>
        <Form.Item
          name="due_at"
          label={t('attestation.create.label_due_at')}
          dependencies={['scheduled_open_at']}
          rules={[
            { required: true, message: t('validation.attestation_due_required') },
            ({ getFieldValue }) => ({
              validator(_, value: Dayjs | undefined) {
                const open = getFieldValue('scheduled_open_at') as Dayjs | undefined;
                if (!value || !open || value.isAfter(open)) {
                  return Promise.resolve();
                }
                return Promise.reject(new Error(t('validation.attestation_due_after_open')));
              },
            }),
          ]}
        >
          <DatePicker showTime className="u-w-full" />
        </Form.Item>
      </Form>
    </Modal>
  );
}
