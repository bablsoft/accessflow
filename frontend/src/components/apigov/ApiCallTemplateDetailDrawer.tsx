import { useState } from 'react';
import { App, Button, Descriptions, Drawer, Select, Tabs, Tag } from 'antd';
import type { TableColumnsType } from 'antd';
import { json } from '@codemirror/lang-json';
import { keepPreviousData, useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import {
  apiCallTemplateKeys,
  listApiCallTemplateVersions,
  restoreApiCallTemplateVersion,
} from '@/api/apiCallTemplates';
import { Popconfirm } from '@/components/common/Popconfirm';
import { MergeDiffView } from '@/components/editor/MergeDiffView';
import { DataTable, StatusTag, type StatusTone } from '@/components/layout';
import { apiCallTemplateText } from '@/utils/apiCallTemplateText';
import { apiCallTemplateChangeLabel, apiCallTemplateVisibilityLabel } from '@/utils/enumLabels';
import { fmtDate, timeAgo } from '@/utils/dateFormat';
import { apiErrorMessage } from '@/utils/apiErrors';
import { showApiError } from '@/utils/showApiError';
import type {
  ApiCallTemplate,
  ApiCallTemplateChangeType,
  ApiCallTemplateContent,
  ApiCallTemplateVersion,
} from '@/types/api';

export type ApiCallTemplateDrawerTab = 'details' | 'history';

const PAGE_SIZE = 20;
const JSON_EXTENSIONS = [json()];
const PREVIEW_MAX_HEIGHT = 420;

const CHANGE_TONES: Record<ApiCallTemplateChangeType, StatusTone> = {
  CREATED: 'success',
  UPDATED: 'info',
  RESTORED: 'warning',
};

interface ApiCallTemplateDetailDrawerProps {
  template: ApiCallTemplate | null;
  open: boolean;
  tab: ApiCallTemplateDrawerTab;
  onTabChange: (tab: ApiCallTemplateDrawerTab) => void;
  onClose: () => void;
  /** Resolves a connector id to its name, or to a note that the viewer cannot see it. */
  connectorLabel: (connectorId: string) => string;
  onRestored: (template: ApiCallTemplate) => void;
}

/** A saved API call and its version history: compare any two versions, restore an older one. */
export function ApiCallTemplateDetailDrawer({
  template,
  open,
  tab,
  onTabChange,
  onClose,
  connectorLabel,
  onRestored,
}: ApiCallTemplateDetailDrawerProps) {
  const { t } = useTranslation();
  return (
    <Drawer title={template?.name} open={open} onClose={onClose} size="large" destroyOnHidden>
      {template && (
        <Tabs
          activeKey={tab}
          onChange={(key) => onTabChange(key as ApiCallTemplateDrawerTab)}
          destroyOnHidden
          items={[
            {
              key: 'details',
              label: t('apiGov.templates.tabDetails'),
              children: <DetailsTab template={template} connectorLabel={connectorLabel} />,
            },
            {
              key: 'history',
              label: t('apiGov.templates.tabHistory'),
              children: <HistoryTab key={template.id} template={template} onRestored={onRestored} />,
            },
          ]}
        />
      )}
    </Drawer>
  );
}

function useTemplateText() {
  const { t } = useTranslation();
  return (content: ApiCallTemplateContent) =>
    apiCallTemplateText(content, (bytes, fingerprint) =>
      t('apiGov.templates.fileContent', { bytes, fingerprint }),
    );
}

function DetailsTab({
  template,
  connectorLabel,
}: Pick<ApiCallTemplateDetailDrawerProps, 'connectorLabel'> & { template: ApiCallTemplate }) {
  const { t } = useTranslation();
  const templateText = useTemplateText();
  return (
    <div className="u-flex u-col u-gap-4">
      <Descriptions
        column={1}
        size="small"
        bordered
        items={[
          {
            key: 'visibility',
            label: t('apiGov.templates.visibility'),
            children: (
              <StatusTag tone={template.visibility === 'TEAM' ? 'info' : 'neutral'}>
                {apiCallTemplateVisibilityLabel(t, template.visibility)}
              </StatusTag>
            ),
          },
          {
            key: 'owner',
            label: t('apiGov.templates.owner'),
            children: template.owner_display_name ?? '—',
          },
          {
            key: 'connector',
            label: t('apiGov.templates.connector'),
            children: template.connector_id ? connectorLabel(template.connector_id) : '—',
          },
          {
            key: 'tags',
            label: t('apiGov.templates.tags'),
            children: template.tags.length > 0 ? template.tags.map((tag) => <Tag key={tag}>{tag}</Tag>) : '—',
          },
          {
            key: 'description',
            label: t('apiGov.templates.description'),
            children: template.description ?? '—',
          },
          {
            key: 'updated',
            label: t('apiGov.templates.updated'),
            children: fmtDate(template.updated_at),
          },
        ]}
      />
      <pre
        className="u-p-3 u-m-0 u-text-xs u-bg-sunken u-border u-rounded-md u-overflow-auto u-pre-wrap u-break-word"
        style={{ maxHeight: PREVIEW_MAX_HEIGHT }}
        data-testid="api-call-template-text"
      >
        {templateText(template)}
      </pre>
    </div>
  );
}

function HistoryTab({
  template,
  onRestored,
}: Pick<ApiCallTemplateDetailDrawerProps, 'onRestored'> & { template: ApiCallTemplate }) {
  const { t } = useTranslation();
  const { message } = App.useApp();
  const queryClient = useQueryClient();
  const templateText = useTemplateText();
  const [page, setPage] = useState(0);
  const [baseId, setBaseId] = useState<string | null>(null);
  const [targetId, setTargetId] = useState<string | null>(null);

  const filters = { page, size: PAGE_SIZE };
  const versionsQuery = useQuery({
    queryKey: [...apiCallTemplateKeys.versions(template.id), filters],
    queryFn: () => listApiCallTemplateVersions(template.id, filters),
    placeholderData: keepPreviousData,
  });
  const versions = versionsQuery.data?.content ?? [];

  const restoreMutation = useMutation({
    mutationFn: (versionId: string) => restoreApiCallTemplateVersion(template.id, versionId),
    onSuccess: (restored) => {
      message.success(t('apiGov.templates.restored'));
      setPage(0);
      setBaseId(null);
      setTargetId(null);
      void queryClient.invalidateQueries({ queryKey: apiCallTemplateKeys.all });
      onRestored(restored);
    },
    onError: (err) => showApiError(message, err, (e) => apiErrorMessage(e, () => t('apiGov.error'))),
  });

  // Until the reader picks a pair, the two newest versions on the page are compared.
  const target = versions.find((v) => v.id === targetId) ?? versions[0];
  const base = versions.find((v) => v.id === baseId) ?? versions[1] ?? versions[0];

  const options = versions.map((v) => ({
    value: v.id,
    label: t('apiGov.templates.versionOption', {
      number: v.version_number,
      change: apiCallTemplateChangeLabel(t, v.change_type),
      when: timeAgo(v.created_at),
    }),
  }));

  const columns: TableColumnsType<ApiCallTemplateVersion> = [
    {
      title: t('apiGov.templates.version'),
      dataIndex: 'version_number',
      width: 90,
      render: (number: number) => t('apiGov.templates.versionLabel', { number }),
    },
    {
      title: t('apiGov.templates.change'),
      dataIndex: 'change_type',
      width: 120,
      render: (change: ApiCallTemplateChangeType) => (
        <StatusTag tone={CHANGE_TONES[change]}>{apiCallTemplateChangeLabel(t, change)}</StatusTag>
      ),
    },
    {
      title: t('apiGov.templates.author'),
      key: 'author',
      render: (_v, v) => v.author_display_name ?? '—',
    },
    {
      title: t('apiGov.templates.when'),
      dataIndex: 'created_at',
      render: (when: string) => fmtDate(when),
    },
    ...(template.editable
      ? [
          {
            title: t('apiGov.templates.actions'),
            key: 'actions',
            render: (_v: unknown, v: ApiCallTemplateVersion) =>
              v.version_number === template.version_number ? null : (
                <Popconfirm
                  title={t('apiGov.templates.restoreConfirm', { number: v.version_number })}
                  description={
                    v.visibility === 'TEAM' && template.visibility === 'PRIVATE'
                      ? t('apiGov.templates.restoreSharesAgain')
                      : t('apiGov.templates.restoreBody')
                  }
                  okText={t('apiGov.templates.restore')}
                  cancelText={t('common.cancel')}
                  onConfirm={() => restoreMutation.mutate(v.id)}
                >
                  <Button
                    size="small"
                    loading={restoreMutation.isPending && restoreMutation.variables === v.id}
                  >
                    {t('apiGov.templates.restore')}
                  </Button>
                </Popconfirm>
              ),
          },
        ]
      : []),
  ];

  return (
    <div className="u-flex u-col u-gap-4">
      {base && target && (
        <>
          <div className="u-flex u-gap-3 u-wrap u-items-center">
            <span className="u-inline-flex u-items-center u-gap-2">
              <span className="muted">{t('apiGov.templates.compareBase')}</span>
              <Select
                size="small"
                className="u-w-lg"
                value={base.id}
                options={options}
                onChange={setBaseId}
                aria-label={t('apiGov.templates.compareBaseAria')}
              />
            </span>
            <span className="u-inline-flex u-items-center u-gap-2">
              <span className="muted">{t('apiGov.templates.compareTarget')}</span>
              <Select
                size="small"
                className="u-w-lg"
                value={target.id}
                options={options}
                onChange={setTargetId}
                aria-label={t('apiGov.templates.compareTargetAria')}
              />
            </span>
          </div>
          <MergeDiffView
            oldValue={templateText(base)}
            newValue={templateText(target)}
            extensions={JSON_EXTENSIONS}
            oldLabel={t('apiGov.templates.versionLabel', { number: base.version_number })}
            newLabel={t('apiGov.templates.versionLabel', { number: target.version_number })}
            testId="api-call-template-diff"
          />
        </>
      )}
      <DataTable<ApiCallTemplateVersion>
        rowKey="id"
        size="small"
        skeleton={versionsQuery.isLoading}
        dataSource={versions}
        columns={columns}
        emptyTitle={
          versionsQuery.isError ? t('apiGov.templates.historyFailed') : t('apiGov.templates.noHistory')
        }
        emptyAction={
          versionsQuery.isError ? (
            <Button onClick={() => void versionsQuery.refetch()}>{t('common.retry')}</Button>
          ) : undefined
        }
        page={page}
        pageSize={PAGE_SIZE}
        total={versionsQuery.data?.total_elements ?? 0}
        onPageChange={setPage}
      />
    </div>
  );
}
