import { App, Button, List, Skeleton, Tag } from 'antd';
import { BulbOutlined, CloseOutlined, EditOutlined } from '@ant-design/icons';
import { useNavigate } from 'react-router-dom';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { EmptyState } from '@/components/common/EmptyState';
import { WidgetError } from '@/components/dashboard/WidgetError';
import { RiskPill } from '@/components/common/RiskPill';
import {
  dashboardKeys,
  dismissDashboardSuggestion,
  fetchDashboardSuggestions,
} from '@/api/dashboard';
import { optimizationTypeLabel } from '@/utils/enumLabels';
import { dashboardErrorMessage } from '@/utils/apiErrors';
import { showApiError } from '@/utils/showApiError';
import type { DashboardSuggestion } from '@/types/api';

/** Actionable AI optimization suggestions drawn from the user's analyses; dismissable (AF-498). */
export function SuggestionBacklogWidget() {
  const { t } = useTranslation();
  const navigate = useNavigate();
  const { message } = App.useApp();
  const queryClient = useQueryClient();

  const suggestionsQuery = useQuery({
    queryKey: dashboardKeys.suggestions(),
    queryFn: fetchDashboardSuggestions,
  });

  const dismissMutation = useMutation({
    mutationFn: (id: string) => dismissDashboardSuggestion(id),
    onSuccess: () => {
      void queryClient.invalidateQueries({ queryKey: dashboardKeys.suggestions() });
      void queryClient.invalidateQueries({ queryKey: dashboardKeys.summary() });
      message.success(t('dashboard.suggestions.dismissed'));
    },
    onError: (err) => showApiError(message, err, dashboardErrorMessage),
  });

  const openInEditor = (s: DashboardSuggestion) => {
    navigate('/editor', { state: { presetSql: s.sql, datasourceId: s.datasource_id } });
  };

  if (suggestionsQuery.isLoading) {
    return <Skeleton active paragraph={{ rows: 3 }} />;
  }
  if (suggestionsQuery.isError || !suggestionsQuery.data) {
    return (
      <WidgetError
        error={suggestionsQuery.error}
        onRetry={() => void suggestionsQuery.refetch()}
      />
    );
  }
  const items = suggestionsQuery.data.suggestions;
  if (items.length === 0) {
    return (
      <EmptyState
        size="sm"
        icon={<BulbOutlined className="u-text-lg" />}
        title={t('dashboard.suggestions.empty')}
      />
    );
  }
  return (
    <List
      size="small"
      dataSource={items}
      rowKey={(s) => s.id}
      renderItem={(s) => (
        <List.Item
          actions={[
            <Button
              key="open"
              size="small"
              icon={<EditOutlined />}
              onClick={() => openInEditor(s)}
            >
              {t('dashboard.suggestions.open_in_editor')}
            </Button>,
            <Button
              key="dismiss"
              size="small"
              type="text"
              icon={<CloseOutlined />}
              aria-label={t('dashboard.suggestions.dismiss')}
              loading={dismissMutation.isPending && dismissMutation.variables === s.id}
              onClick={() => dismissMutation.mutate(s.id)}
            />,
          ]}
        >
          <List.Item.Meta
            title={
              <div className="u-flex u-items-center u-gap-2">
                <Tag className="u-m-0">{optimizationTypeLabel(t, s.type)}</Tag>
                <span className="af-clamp-1 u-flex-1 u-min-w-0" title={s.title}>
                  {s.title}
                </span>
                <RiskPill level={s.risk_level} size="sm" />
              </div>
            }
            description={
              <span className="muted u-text-xs af-clamp-1" title={s.rationale}>
                {s.datasource_name ?? '—'} · {s.rationale}
              </span>
            }
          />
        </List.Item>
      )}
    />
  );
}
