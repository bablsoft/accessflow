import { useMemo, useState } from 'react';
import { App, Button, Drawer, Input, List, Segmented, Space, Tag } from 'antd';
import { SearchOutlined } from '@ant-design/icons';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { StatusTag } from '@/components/layout';
import { EmptyState } from '@/components/common/EmptyState';
import { Popconfirm } from '@/components/common/Popconfirm';
import {
  deleteQueryTemplate,
  listQueryTemplates,
  queryTemplateKeys,
} from '@/api/queryTemplates';
import type { DbType, QueryTemplate, QueryTemplateVisibility } from '@/types/api';
import { adminErrorMessage } from '@/utils/apiErrors';
import { showApiError } from '@/utils/showApiError';
import { TemplateDetailDrawer } from './TemplateDetailDrawer';

type VisibilityFilter = 'ALL' | QueryTemplateVisibility;

interface QueryTemplatesDrawerProps {
  open: boolean;
  onClose: () => void;
  currentDatasourceId: string | null;
  dbType?: DbType;
  onOpen: (template: QueryTemplate) => void;
}

const PAGE_SIZE = 25;

export function QueryTemplatesDrawer({
  open,
  onClose,
  currentDatasourceId,
  dbType,
  onOpen,
}: QueryTemplatesDrawerProps) {
  const { t } = useTranslation();
  const { message } = App.useApp();
  const queryClient = useQueryClient();
  const [search, setSearch] = useState('');
  const [visibility, setVisibility] = useState<VisibilityFilter>('ALL');
  const [detail, setDetail] = useState<{ template: QueryTemplate; tab: 'details' | 'history' } | null>(
    null,
  );

  const filters = useMemo(
    () => ({
      page: 0,
      size: PAGE_SIZE,
      q: search.trim() || undefined,
      visibility: visibility === 'ALL' ? undefined : visibility,
    }),
    [search, visibility],
  );

  const templatesQuery = useQuery({
    queryKey: queryTemplateKeys.list(filters),
    queryFn: () => listQueryTemplates(filters),
    enabled: open,
  });

  const deleteMutation = useMutation({
    mutationFn: (id: string) => deleteQueryTemplate(id),
    onSuccess: () => {
      message.success(t('editor.templates.delete_success'));
      void queryClient.invalidateQueries({ queryKey: queryTemplateKeys.all });
    },
    onError: (err) => showApiError(message, err, adminErrorMessage),
  });

  const items = templatesQuery.data?.content ?? [];

  return (
    <Drawer
      title={t('editor.templates.drawer_title')}
      open={open}
      onClose={onClose}
      size="large"
      destroyOnHidden
    >
      <Space orientation="vertical" className="u-w-full" size="middle">
        <Input
          allowClear
          prefix={<SearchOutlined aria-hidden />}
          value={search}
          onChange={(e) => setSearch(e.target.value)}
          placeholder={t('editor.templates.search_placeholder')}
          aria-label={t('editor.templates.search_placeholder')}
        />
        <Segmented<VisibilityFilter>
          block
          value={visibility}
          onChange={(value) => setVisibility(value)}
          options={[
            { label: t('editor.templates.filter_all'), value: 'ALL' },
            { label: t('editor.templates.filter_private'), value: 'PRIVATE' },
            { label: t('editor.templates.filter_team'), value: 'TEAM' },
          ]}
        />
        {items.length === 0 && !templatesQuery.isLoading ? (
          <EmptyState size="sm" title={t('editor.templates.empty_state')} />
        ) : (
          <List<QueryTemplate>
            loading={templatesQuery.isLoading}
            dataSource={items}
            rowKey={(item) => item.id}
            renderItem={(item) => (
              <List.Item
                key={item.id}
                actions={[
                  <Button key="open" type="link" onClick={() => onOpen(item)}>
                    {t('editor.templates.open_button')}
                  </Button>,
                  <Button
                    key="history"
                    type="link"
                    onClick={() => setDetail({ template: item, tab: 'history' })}
                  >
                    {t('editor.templates.history.history_button')}
                  </Button>,
                  item.editable ? (
                    <Popconfirm
                      key="delete"
                      title={t('editor.templates.delete_confirm_title')}
                      description={t('editor.templates.delete_confirm_body', { name: item.name })}
                      okText={t('common.delete')}
                      okButtonProps={{ danger: true }}
                      cancelText={t('common.cancel')}
                      onConfirm={() => deleteMutation.mutate(item.id)}
                    >
                      <Button type="link" danger>
                        {t('editor.templates.delete_button')}
                      </Button>
                    </Popconfirm>
                  ) : null,
                ]}
              >
                <List.Item.Meta
                  title={
                    <Space size="small" wrap>
                      <Button
                        type="link"
                        className="u-p-0 u-fw-600" style={{ height: 'auto' }}
                        onClick={() => setDetail({ template: item, tab: 'details' })}
                      >
                        {item.name}
                      </Button>
                      <StatusTag tone={item.visibility === 'TEAM' ? 'info' : 'neutral'}>
                        {item.visibility === 'TEAM'
                          ? t('editor.templates.visibility_team')
                          : t('editor.templates.visibility_private')}
                      </StatusTag>
                      {item.datasource_id && item.datasource_id === currentDatasourceId ? (
                        <StatusTag tone="success">{t('editor.templates.pinned_to_current')}</StatusTag>
                      ) : null}
                    </Space>
                  }
                  description={
                    <Space orientation="vertical" size={2} className="u-w-full">
                      {item.description ? <span>{item.description}</span> : null}
                      {item.tags.length ? (
                        <Space size={4} wrap>
                          {item.tags.map((tag) => (
                            <Tag key={tag}>{tag}</Tag>
                          ))}
                        </Space>
                      ) : null}
                      <span className="muted u-text-2xs">
                        {t('editor.templates.owner_label', {
                          name: item.owner_display_name ?? '',
                        })}
                      </span>
                    </Space>
                  }
                />
              </List.Item>
            )}
          />
        )}
      </Space>
      <TemplateDetailDrawer
        open={detail !== null}
        onClose={() => setDetail(null)}
        template={detail?.template ?? null}
        currentDatasourceId={currentDatasourceId}
        dbType={dbType}
        defaultTab={detail?.tab ?? 'details'}
      />
    </Drawer>
  );
}
