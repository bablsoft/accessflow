import { useMemo, useState } from 'react';
import { App, Button, Pagination, Skeleton, Space } from 'antd';
import {
  ArrowLeftOutlined,
  CloseCircleOutlined,
  DownloadOutlined,
  PlayCircleOutlined,
  ReloadOutlined,
} from '@ant-design/icons';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useNavigate, useParams } from 'react-router-dom';
import { useTranslation } from 'react-i18next';
import { DataTable, Page, PageBody } from '@/components/layout';
import { PageHeader } from '@/components/common/PageHeader';
import { DetailLoadErrorPage, DetailRefreshError } from '@/components/common/DetailLoadError';
import { LoadError } from '@/components/common/LoadError';
import { useLoadFailure } from '@/hooks/useLoadFailure';
import { EmptyState } from '@/components/common/EmptyState';
import { Pill } from '@/components/common/Pill';
import { Avatar } from '@/components/common/Avatar';
import {
  attestationKeys,
  cancelCampaign,
  exportEvidenceCsv,
  getCampaign,
  listCampaignItems,
  openCampaign,
  type CampaignItemsFilters,
  type EvidenceExportResult,
} from '@/api/attestation';
import { adminErrorMessage, apiErrorMessage } from '@/utils/apiErrors';
import { showApiError } from '@/utils/showApiError';
import { fmtDate } from '@/utils/dateFormat';
import {
  attestationCampaignScopeLabel,
  attestationCampaignStatusLabel,
  attestationItemDecisionLabel,
} from '@/utils/enumLabels';
import {
  attestationCampaignStatusColor,
  attestationItemDecisionColor,
} from '@/utils/statusColors';
import type { AttestationItem, AttestationItemDecision } from '@/types/api';
import { downloadBlob } from '@/utils/downloadBlob';
import { AttestationResourceCell } from '@/components/attestation/AttestationResourceCell';
import { AttestationCapabilities } from '@/components/attestation/AttestationCapabilities';
import { AttestationUsageCell } from '@/components/attestation/AttestationUsageCell';
import { PrincipalTypeTag } from '@/components/common/PrincipalTypeTag';

const PAGE_SIZE = 20;

export default function CampaignDetailPage() {
  const { t } = useTranslation();
  const { id = '' } = useParams<{ id: string }>();
  const { message, modal } = App.useApp();
  const navigate = useNavigate();
  const queryClient = useQueryClient();
  const [page, setPage] = useState(0);

  const campaignQuery = useQuery({
    queryKey: attestationKeys.campaignDetail(id),
    queryFn: () => getCampaign(id),
    enabled: !!id,
  });

  const loadFailure = useLoadFailure(campaignQuery);

  const itemFilters: CampaignItemsFilters = useMemo(
    () => ({ page, size: PAGE_SIZE }),
    [page],
  );
  const itemsQuery = useQuery({
    queryKey: attestationKeys.campaignItems(id, itemFilters),
    queryFn: () => listCampaignItems(id, itemFilters),
    enabled: !!id,
  });
  const itemsFailure = useLoadFailure(itemsQuery);

  const invalidate = () => {
    void queryClient.invalidateQueries({ queryKey: attestationKeys.campaigns() });
    void queryClient.invalidateQueries({ queryKey: attestationKeys.campaignDetail(id) });
  };

  const openMutation = useMutation({
    mutationFn: () => openCampaign(id),
    onSuccess: () => {
      invalidate();
      message.success(t('attestation.detail.open_success'));
    },
    onError: (err) => showApiError(message, err, adminErrorMessage),
  });

  const cancelMutation = useMutation({
    mutationFn: () => cancelCampaign(id),
    onSuccess: () => {
      invalidate();
      message.success(t('attestation.detail.cancel_success'));
    },
    onError: (err) => showApiError(message, err, adminErrorMessage),
  });

  const exportMutation = useMutation({
    mutationFn: () => exportEvidenceCsv(id),
    onSuccess: (result: EvidenceExportResult) => {
      downloadBlob(result);
      if (result.truncated) {
        message.warning(t('attestation.detail.export_truncated'));
      }
    },
    onError: (err) => showApiError(message, err, (e) => apiErrorMessage(e, () => t('attestation.detail.export_failed'))),
  });

  const campaign = campaignQuery.data;
  const items = itemsQuery.data?.content ?? [];

  if (!campaign && loadFailure) {
    return (
      <DetailLoadErrorPage
        docsAnchor="cfg-attestation"
        title={t('attestation.list.title')}
        failure={loadFailure}
        backTo="/admin/attestation"
      />
    );
  }
  if (!campaign) {
    return <Skeleton active paragraph={{ rows: 8 }} className="u-p-6" />;
  }

  const statusColor = attestationCampaignStatusColor(campaign.status);

  return (
    <Page>
      <PageHeader
        docsAnchor="cfg-attestation"
        breadcrumbs={[
          <a
            key="back"
            onClick={(e) => {
              e.preventDefault();
              navigate('/admin/attestation');
            }}
            href="/admin/attestation"
          >
            <ArrowLeftOutlined /> {t('attestation.list.title')}
          </a>,
          campaign.name,
        ]}
        title={campaign.name}
        subtitle={t('attestation.detail.subtitle')}
        actions={
          <Space>
            <Button icon={<ReloadOutlined />} onClick={() => campaignQuery.refetch()}>
              {t('common.refresh')}
            </Button>
            {campaign.status === 'SCHEDULED' && (
              <>
                <Button
                  danger
                  icon={<CloseCircleOutlined />}
                  loading={cancelMutation.isPending}
                  onClick={() =>
                    modal.confirm({
                      title: t('attestation.detail.cancel_confirm_title'),
                      content: t('attestation.detail.cancel_confirm_body'),
                      okType: 'danger',
                      okText: t('attestation.detail.cancel'),
                      cancelText: t('common.cancel'),
                      onOk: () => cancelMutation.mutateAsync(),
                    })
                  }
                >
                  {t('attestation.detail.cancel')}
                </Button>
                <Button
                  type="primary"
                  icon={<PlayCircleOutlined />}
                  loading={openMutation.isPending}
                  onClick={() => openMutation.mutate()}
                >
                  {t('attestation.detail.open_now')}
                </Button>
              </>
            )}
            <Button
              icon={<DownloadOutlined />}
              loading={exportMutation.isPending}
              onClick={() => exportMutation.mutate()}
            >
              {t('attestation.detail.export_evidence')}
            </Button>
          </Space>
        }
      />
      {loadFailure && (
        <div className="u-px-gutter u-pt-4">
          <DetailRefreshError failure={loadFailure} />
        </div>
      )}
      <div
        className="u-flex u-wrap u-items-center u-border-b u-bg-elev" style={{ padding: '16px var(--gutter)', gap: 28 }}
      >
        <Pill fg={statusColor.fg} bg={statusColor.bg} border={statusColor.border} withDot>
          {attestationCampaignStatusLabel(t, campaign.status)}
        </Pill>
        <Stat label={t('attestation.detail.section_scope')}>
          {attestationCampaignScopeLabel(t, campaign.scope)}
          {campaign.datasource_name ? ` · ${campaign.datasource_name}` : ''}
          {campaign.connector_name ? ` · ${campaign.connector_name}` : ''}
        </Stat>
        <Stat label={t('attestation.detail.section_due')}>{fmtDate(campaign.due_at)}</Stat>
        <Stat label={t('attestation.detail.section_total')}>{campaign.total_items}</Stat>
        <Stat label={t('attestation.detail.section_pending')}>{campaign.pending_items}</Stat>
        <Stat label={t('attestation.detail.section_certified')}>{campaign.certified_items}</Stat>
        <Stat label={t('attestation.detail.section_revoked')}>{campaign.revoked_items}</Stat>
      </div>
      <PageBody flush>
        <div className="u-fw-600 u-text-sm" style={{ padding: '14px 16px 6px' }}>
          {t('attestation.detail.items_title')}
        </div>
        {itemsFailure && (
          <div className="u-p-4">
            <LoadError
              title={t('attestation.detail.items_load_error')}
              error={itemsFailure.error}
              retrying={itemsFailure.retrying}
              onRetry={itemsFailure.retry}
            />
          </div>
        )}
        {/* A later page that fails has no table, so its pager is the only way back. */}
        {!itemsQuery.data && itemsFailure && page > 0 && (
          <Pagination
            className="u-px-4"
            align="end"
            pageSize={PAGE_SIZE}
            showSizeChanger={false}
            current={page + 1}
            total={campaign.total_items}
            onChange={(p) => setPage(p - 1)}
          />
        )}
        {!itemsQuery.data ? (
          !itemsFailure && <Skeleton active paragraph={{ rows: 6 }} className="u-p-6" />
        ) : items.length === 0 ? (
          <EmptyState
            title={t('attestation.detail.items_title')}
            description={t('attestation.detail.items_empty')}
          />
        ) : (
          <DataTable<AttestationItem>
            rowKey="id"
            size="middle"
            dataSource={items}
            scroll={{ x: 'max-content' }}
            pagination={{
              pageSize: PAGE_SIZE,
              current: page + 1,
              total: itemsQuery.data.total_elements,
              onChange: (p) => setPage(p - 1),
            }}
            columns={[
              {
                title: t('attestation.detail.col_subject'),
                key: 'subject',
                render: (_v, item) => (
                  <div className="u-flex u-items-center u-gap-2">
                    <Avatar name={item.subject_user_email} size={24} />
                    <div>
                      <div className="u-text-sm u-flex u-items-center u-gap-2">
                        {item.subject_user_display_name}
                        <PrincipalTypeTag principalType={item.subject_principal_type} />
                      </div>
                      <div className="mono muted u-text-2xs">
                        {item.subject_user_email}
                      </div>
                    </div>
                  </div>
                ),
              },
              {
                title: t('attestation.detail.col_resource'),
                key: 'resource',
                render: (_v, item) => <AttestationResourceCell item={item} />,
              },
              {
                title: t('attestation.detail.col_capabilities'),
                key: 'capabilities',
                render: (_v, item) => <AttestationCapabilities item={item} />,
              },
              {
                title: t('attestation.detail.col_usage'),
                key: 'usage',
                width: 210,
                render: (_v, item) => <AttestationUsageCell item={item} />,
              },
              {
                title: t('attestation.detail.col_decision'),
                dataIndex: 'decision',
                width: 130,
                render: (decision: AttestationItemDecision) => {
                  const c = attestationItemDecisionColor(decision);
                  return (
                    <Pill fg={c.fg} bg={c.bg} border={c.border} withDot size="sm">
                      {attestationItemDecisionLabel(t, decision)}
                    </Pill>
                  );
                },
              },
              {
                title: t('attestation.detail.col_decided_at'),
                dataIndex: 'decided_at',
                width: 170,
                render: (v: string | null) =>
                  v ? <span className="muted">{fmtDate(v)}</span> : <span className="muted">—</span>,
              },
            ]}
          />
        )}
      </PageBody>
    </Page>
  );
}


function Stat({ label, children }: { label: string; children: React.ReactNode }) {
  return (
    <div>
      <div
        className="muted u-text-2xs u-uppercase u-tracking-wide"
      >
        {label}
      </div>
      <div className="u-text-md u-fw-500">{children}</div>
    </div>
  );
}

