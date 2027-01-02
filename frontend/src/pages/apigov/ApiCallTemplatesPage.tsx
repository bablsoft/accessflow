import { useState } from 'react';
import { App, Button, Segmented, Select, Tag } from 'antd';
import type { TableColumnsType } from 'antd';
import { useNavigate } from 'react-router-dom';
import { keepPreviousData, useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { DataTable, FilterBar, Page, PageBody, StatusTag } from '@/components/layout';
import { useLastPageFallback } from '@/hooks/useLastPageFallback';
import { useLoadFailure } from '@/hooks/useLoadFailure';
import { PageHeader } from '@/components/common/PageHeader';
import { Popconfirm } from '@/components/common/Popconfirm';
import {
  ApiCallTemplateDetailDrawer,
  type ApiCallTemplateDrawerTab,
} from '@/components/apigov/ApiCallTemplateDetailDrawer';
import {
  apiCallTemplateKeys,
  deleteApiCallTemplate,
  listApiCallTemplates,
} from '@/api/apiCallTemplates';
import { apiConnectorKeys, listApiConnectors } from '@/api/apiConnectors';
import { useDebouncedValue } from '@/hooks/useDebouncedValue';
import {
  API_CALL_TEMPLATE_VISIBILITIES,
  apiCallTemplateVisibilityLabel,
  enumOptions,
} from '@/utils/enumLabels';
import { timeAgo } from '@/utils/dateFormat';
import { apiErrorMessage } from '@/utils/apiErrors';
import { showApiError } from '@/utils/showApiError';
import type { ApiCallTemplate, ApiCallTemplateVisibility } from '@/types/api';

const PAGE_SIZE = 20;
const SEARCH_DEBOUNCE_MS = 300;

/** The library of saved API calls (#978): the caller's own plus the ones shared with the team. */
export default function ApiCallTemplatesPage() {
  const { t } = useTranslation();
  const { message } = App.useApp();
  const navigate = useNavigate();
  const queryClient = useQueryClient();

  const [search, setSearch] = useState('');
  const [visibility, setVisibility] = useState<ApiCallTemplateVisibility | 'all'>('all');
  const [connectorId, setConnectorId] = useState<string | 'all'>('all');
  const [page, setPage] = useState(0);
  const [detail, setDetail] = useState<ApiCallTemplate | null>(null);
  const [detailOpen, setDetailOpen] = useState(false);
  const [detailTab, setDetailTab] = useState<ApiCallTemplateDrawerTab>('details');
  const q = useDebouncedValue(search.trim(), SEARCH_DEBOUNCE_MS);

  const filters = {
    q: q || undefined,
    visibility: visibility === 'all' ? undefined : visibility,
    connectorId: connectorId === 'all' ? undefined : connectorId,
    page,
    size: PAGE_SIZE,
  };
  const templatesQuery = useQuery({
    queryKey: apiCallTemplateKeys.list(filters),
    queryFn: () => listApiCallTemplates(filters),
    placeholderData: keepPreviousData,
  });
  const failure = useLoadFailure(templatesQuery);
  const pastEnd = useLastPageFallback(page, templatesQuery.data?.total_pages, setPage);
  const connectorsQuery = useQuery({
    queryKey: apiConnectorKeys.list({ size: 100 }),
    queryFn: () => listApiConnectors({ size: 100 }),
  });
  const connectors = connectorsQuery.data?.content ?? [];
  const connectorLabel = (id: string) =>
    connectors.find((c) => c.id === id)?.name ??
    (connectorsQuery.isLoading ? '…' : t('apiGov.templates.connectorUnavailable'));

  const deleteMutation = useMutation({
    mutationFn: (id: string) => deleteApiCallTemplate(id),
    onSuccess: () => {
      message.success(t('apiGov.templates.deleted'));
      void queryClient.invalidateQueries({ queryKey: apiCallTemplateKeys.lists() });
    },
    onError: (err) => showApiError(message, err, (e) => apiErrorMessage(e, () => t('apiGov.error'))),
  });

  const openDetail = (template: ApiCallTemplate, tab: ApiCallTemplateDrawerTab) => {
    setDetail(template);
    setDetailTab(tab);
    setDetailOpen(true);
  };

  const filtering = !!q || visibility !== 'all' || connectorId !== 'all';

  const columns: TableColumnsType<ApiCallTemplate> = [
    {
      title: t('apiGov.templates.name'),
      key: 'name',
      render: (_v, row) => (
        <div>
          <div>{row.name}</div>
          {row.description && <div className="muted u-text-xs">{row.description}</div>}
          {row.tags.length > 0 && (
            <div className="u-mt-1">
              {row.tags.map((tag) => (
                <Tag key={tag}>{tag}</Tag>
              ))}
            </div>
          )}
        </div>
      ),
    },
    {
      title: t('apiGov.templates.call'),
      key: 'call',
      ellipsis: true,
      render: (_v, row) => (
        <span className="mono u-text-xs">
          {row.verb} {row.request_path}
        </span>
      ),
    },
    {
      title: t('apiGov.templates.connector'),
      key: 'connector',
      width: 170,
      render: (_v, row) =>
        row.connector_id ? connectorLabel(row.connector_id) : <span className="muted">—</span>,
    },
    {
      title: t('apiGov.templates.visibility'),
      dataIndex: 'visibility',
      width: 110,
      render: (v: ApiCallTemplateVisibility) => (
        <StatusTag tone={v === 'TEAM' ? 'info' : 'neutral'}>
          {apiCallTemplateVisibilityLabel(t, v)}
        </StatusTag>
      ),
    },
    {
      title: t('apiGov.templates.owner'),
      key: 'owner',
      width: 150,
      render: (_v, row) => row.owner_display_name ?? '—',
    },
    {
      title: t('apiGov.templates.updated'),
      dataIndex: 'updated_at',
      width: 110,
      render: (v: string) => <span className="muted u-text-xs">{timeAgo(v)}</span>,
    },
    {
      title: t('apiGov.templates.actions'),
      key: 'actions',
      width: 260,
      render: (_v, row) => (
        // React bubbles a click inside the confirmation popup up to the row, which would open it.
        <span role="presentation" className="u-flex u-gap-2" onClick={(e) => e.stopPropagation()}>
          <Button
            size="small"
            type="primary"
            aria-label={`${t('apiGov.templates.use')}: ${row.name}`}
            onClick={() => navigate(`/api-editor?template=${encodeURIComponent(row.id)}`)}
          >
            {t('apiGov.templates.use')}
          </Button>
          <Button
            size="small"
            aria-label={`${t('apiGov.templates.history')}: ${row.name}`}
            onClick={() => openDetail(row, 'history')}
          >
            {t('apiGov.templates.history')}
          </Button>
          {row.editable && (
            <Popconfirm
              title={t('apiGov.templates.deleteConfirm', { name: row.name })}
              description={t('apiGov.templates.deleteBody')}
              okText={t('common.delete')}
              cancelText={t('common.cancel')}
              okButtonProps={{ danger: true }}
              onConfirm={() => deleteMutation.mutate(row.id)}
            >
              <Button
                size="small"
                danger
                aria-label={`${t('common.delete')}: ${row.name}`}
                loading={deleteMutation.isPending && deleteMutation.variables === row.id}
              >
                {t('common.delete')}
              </Button>
            </Popconfirm>
          )}
        </span>
      ),
    },
  ];

  const openEditor = (
    <Button onClick={() => navigate('/api-editor')}>{t('apiGov.templates.openEditor')}</Button>
  );

  return (
    <Page>
      <PageHeader
        title={t('apiGov.templates.title')}
        subtitle={t('apiGov.templates.subtitle')}
        actions={openEditor}
      />
      <FilterBar>
        <FilterBar.Search
          placeholder={t('apiGov.templates.searchPlaceholder')}
          aria-label={t('apiGov.templates.searchPlaceholder')}
          value={search}
          onChange={(e) => {
            setSearch(e.target.value);
            setPage(0);
          }}
        />
        <Segmented<ApiCallTemplateVisibility | 'all'>
          value={visibility}
          onChange={(v) => {
            setVisibility(v);
            setPage(0);
          }}
          aria-label={t('apiGov.templates.visibility')}
          options={[
            { value: 'all', label: t('apiGov.templates.filterAll') },
            ...enumOptions(API_CALL_TEMPLATE_VISIBILITIES, apiCallTemplateVisibilityLabel, t),
          ]}
        />
        <Select
          value={connectorId}
          onChange={(v) => {
            setConnectorId(v);
            setPage(0);
          }}
          aria-label={t('apiGov.templates.connector')}
          className="u-w-md"
          options={[
            { value: 'all', label: t('apiGov.requests.filterAllConnectors') },
            ...connectors.map((c) => ({ value: c.id, label: c.name })),
          ]}
        />
        {templatesQuery.data && (
          <FilterBar.Count>
            {t('apiGov.templates.total', { total: templatesQuery.data.total_elements })}
          </FilterBar.Count>
        )}
      </FilterBar>
      <PageBody flush>
        <DataTable<ApiCallTemplate>
          rowKey="id"
          skeleton={templatesQuery.isPending || pastEnd}
          failure={failure}
          errorTitle={t('apiGov.templates.loadFailed')}
          filtered={filtering}
          onClearFilters={() => {
            setSearch('');
            setVisibility('all');
            setConnectorId('all');
            setPage(0);
          }}
          emptyTitle={t('apiGov.templates.empty')}
          emptyDescription={t('apiGov.templates.emptyHint')}
          emptyAction={openEditor}
          dataSource={templatesQuery.data?.content ?? []}
          columns={columns}
          scroll={{ x: 'max-content' }}
          page={page}
          pageSize={PAGE_SIZE}
          total={templatesQuery.data?.total_elements ?? 0}
          onPageChange={setPage}
          onRowActivate={(row) => openDetail(row, 'details')}
        />
      </PageBody>
      <ApiCallTemplateDetailDrawer
        template={detail}
        open={detailOpen}
        tab={detailTab}
        onTabChange={setDetailTab}
        onClose={() => setDetailOpen(false)}
        connectorLabel={connectorLabel}
        onRestored={setDetail}
      />
    </Page>
  );
}
