import { useEffect, useMemo, useState, type ReactNode } from 'react';
import { App, Button, Checkbox, Dropdown, Skeleton, Space, Switch, Tooltip } from 'antd';
import {
  AlertOutlined,
  ApiOutlined,
  AuditOutlined,
  BulbOutlined,
  CloudServerOutlined,
  ConsoleSqlOutlined,
  DeploymentUnitOutlined,
  DownloadOutlined,
  ReloadOutlined,
  RocketOutlined,
  SettingOutlined,
  UndoOutlined,
} from '@ant-design/icons';
import {
  DndContext,
  KeyboardSensor,
  PointerSensor,
  closestCenter,
  useSensor,
  useSensors,
  type DragEndEvent,
} from '@dnd-kit/core';
import {
  SortableContext,
  arrayMove,
  rectSortingStrategy,
  sortableKeyboardCoordinates,
} from '@dnd-kit/sortable';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useNavigate } from 'react-router-dom';
import { useTranslation } from 'react-i18next';
import { Page, PageBody } from '@/components/layout';
import { PageHeader } from '@/components/common/PageHeader';
import { GettingStartedCard } from '@/components/onboarding/GettingStartedCard';
import { WhatsNewCard } from '@/components/onboarding/WhatsNewCard';
import { tourAnchor } from '@/components/tour/tourAnchor';
import { DashboardWidgetCard } from '@/components/dashboard/DashboardWidgetCard';
import { StatTile, type StatTileTone } from '@/components/dashboard/StatTile';
import { StatusBreakdown } from '@/components/dashboard/StatusBreakdown';
import { WidgetError } from '@/components/dashboard/WidgetError';
import { NeedsAttentionWidget } from '@/components/dashboard/NeedsAttentionWidget';
import { PendingApprovalsWidget } from '@/components/dashboard/PendingApprovalsWidget';
import { RecentQueriesWidget } from '@/components/dashboard/RecentQueriesWidget';
import { TrendsWidget } from '@/components/dashboard/TrendsWidget';
import { RiskRingWidget } from '@/components/dashboard/RiskRingWidget';
import { ActivityHeatmapWidget } from '@/components/dashboard/ActivityHeatmapWidget';
import { SuggestionBacklogWidget } from '@/components/dashboard/SuggestionBacklogWidget';
import { AnomalyAlertsWidget } from '@/components/dashboard/AnomalyAlertsWidget';
import { RecentApiRequestsWidget } from '@/components/dashboard/RecentApiRequestsWidget';
import { PendingApiApprovalsWidget } from '@/components/dashboard/PendingApiApprovalsWidget';
import { PendingDeploymentApprovalsWidget } from '@/components/dashboard/PendingDeploymentApprovalsWidget';
import { MyDeploymentsWidget } from '@/components/dashboard/MyDeploymentsWidget';
import { DeploymentVersionsWidget } from '@/components/dashboard/DeploymentVersionsWidget';
import { ConfigurationHealthWidget } from '@/components/dashboard/ConfigurationHealthWidget';
import { AttestationsDueWidget } from '@/components/dashboard/AttestationsDueWidget';
import { MyAccessRequestsWidget } from '@/components/dashboard/MyAccessRequestsWidget';
import { MyRequestGroupsWidget } from '@/components/dashboard/MyRequestGroupsWidget';
import {
  dashboardKeys,
  exportDashboardSummary,
  fetchDashboardSummary,
  fetchDigestSubscription,
  fetchMyApiRequestTrends,
  fetchMyQueryTrends,
  setDigestSubscription,
  type DashboardExportFormat,
} from '@/api/dashboard';
import { dailyTotals, halfWindowDelta, trendsFiltersForRange } from '@/utils/trendSeries';
import type { StatTileTrend } from '@/components/dashboard/StatTile';
import {
  effectiveWidgetSize,
  nextWidgetSize,
  packWidgetRows,
  tileSpans,
  widgetSpan,
  type DashboardTier,
} from '@/utils/dashboardLayout';
import { useMediaQuery } from '@/hooks/useMediaQuery';
import { configurationCheckupKeys } from '@/api/admin';
import { anomalyKeys } from '@/api/anomalies';
import { deploymentVersionKeys } from '@/api/deploymentVersions';
import { attestationKeys } from '@/api/attestation';
import { accessRequestKeys } from '@/api/accessRequests';
import { apiRequestKeys } from '@/api/apiRequests';
import { datasourceKeys } from '@/api/datasources';
import { deploymentKeys } from '@/api/deploymentRequests';
import { queryKeys } from '@/api/queries';
import { requestGroupKeys } from '@/api/requestGroups';
import {
  DASHBOARD_WIDGET_IDS,
  usePreferencesStore,
  widgetSize,
  type DashboardTrendsRange,
  type DashboardWidgetId,
} from '@/store/preferencesStore';
import { useAuthStore } from '@/store/authStore';
import { useWebSocket } from '@/hooks/useWebSocket';
import {
  useGovernanceDomains,
  type GovernanceDomain,
  type GovernanceDomains,
} from '@/hooks/useGovernanceDomains';
import type { AuthUser } from '@/api/auth';
import { hasAnyPermission, type Permission } from '@/utils/permissions';
import { apiErrorMessage, dashboardErrorMessage } from '@/utils/apiErrors';
import { showApiError } from '@/utils/showApiError';
import { fmtDate, fmtNum } from '@/utils/dateFormat';
import type { DashboardSummary, MyQueryTrends, MyQueryTrendsFilters } from '@/types/api';
import './dashboard.css';
import { reviewHubPath } from '@/utils/reviewHubTabs';

// Each widget is shown only to users holding a permission for which it is meaningful (mirrors
// the sidebar nav model, AF-522): a non-reviewer never sees the reviewer queue, etc.
const WIDGET_PERMISSIONS: Record<DashboardWidgetId, Permission[]> = {
  needsAttention: ['QUERY_SUBMIT_SELECT'],
  pendingApprovals: ['QUERY_REVIEW'],
  attestationsDue: ['ATTESTATION_REVIEW'],
  recentQueries: ['QUERY_SUBMIT_SELECT'],
  myAccessRequests: ['QUERY_SUBMIT_SELECT'],
  myRequestGroups: ['QUERY_SUBMIT_SELECT'],
  trends: ['QUERY_SUBMIT_SELECT'],
  riskMix: ['QUERY_SUBMIT_SELECT'],
  activityHeatmap: ['QUERY_SUBMIT_SELECT'],
  suggestions: ['QUERY_SUBMIT_DML'],
  anomalies: ['ANOMALY_MANAGE'],
  recentApiRequests: ['QUERY_SUBMIT_SELECT'],
  apiRequestTrends: ['QUERY_SUBMIT_SELECT'],
  pendingApiApprovals: ['API_REQUEST_REVIEW'],
  pendingDeploymentApprovals: ['DEPLOYMENT_REVIEW'],
  myDeployments: ['QUERY_SUBMIT_SELECT'],
  deploymentVersions: ['DEPLOYMENT_PIPELINE_MANAGE', 'DEPLOYMENT_REVIEW', 'QUERY_ADMIN'],
  configurationHealth: ['SETUP_PROGRESS_VIEW'],
};

// The governance domain (#926) or self-service surface each widget belongs to; absent means the
// always-on database domain. Visibility only — an enabled domain grants nothing, and a disabled
// one merely stops offering a widget the permission check already allowed.
const WIDGET_DOMAIN: Partial<Record<DashboardWidgetId, GovernanceDomain>> = {
  recentApiRequests: 'apis',
  apiRequestTrends: 'apis',
  pendingApiApprovals: 'apis',
  pendingDeploymentApprovals: 'deployments',
  myDeployments: 'deployments',
  deploymentVersions: 'deployments',
  myAccessRequests: 'accessRequests',
};

function widgetAllowed(
  id: DashboardWidgetId,
  user: AuthUser | null,
  domains: GovernanceDomains,
): boolean {
  const domain = WIDGET_DOMAIN[id];
  return (
    hasAnyPermission(user, WIDGET_PERMISSIONS[id]) && (domain === undefined || domains[domain])
  );
}

/** Sparkline + delta payload for a stat tile, from a day-bucketed trends window. */
function tileTrend(
  data: MyQueryTrends | undefined,
  filters: MyQueryTrendsFilters,
): StatTileTrend | undefined {
  if (!data) return undefined;
  const totals = dailyTotals(data.status_by_day, filters.from ?? '', filters.to ?? '');
  if (!totals.some((d) => d.value > 0)) return undefined;
  const { delta, previous } = halfWindowDelta(totals);
  return { spark: totals.map((d) => ({ date: d.date, value: d.value })), delta, previous };
}

/** The widget grid drops to two columns, then one, as the viewport narrows. */
function useDashboardTier(): DashboardTier {
  const mobile = useMediaQuery('(max-width: 760px)');
  const tablet = useMediaQuery('(max-width: 1180px)');
  if (mobile) return 'mobile';
  return tablet ? 'tablet' : 'desktop';
}

export default function DashboardPage() {
  const { t } = useTranslation();
  const tier = useDashboardTier();
  const { message } = App.useApp();
  const queryClient = useQueryClient();
  const { subscribe } = useWebSocket();

  const user = useAuthStore((s) => s.user);
  const domains = useGovernanceDomains();
  const widgets = usePreferencesStore((s) => s.dashboardWidgets);
  const toggleVisibility = usePreferencesStore((s) => s.toggleWidgetVisibility);
  const toggleCollapsed = usePreferencesStore((s) => s.toggleWidgetCollapsed);
  const reorderWidgets = usePreferencesStore((s) => s.reorderWidgets);
  const setWidgetSizePref = usePreferencesStore((s) => s.setWidgetSize);
  const resetDashboardWidgets = usePreferencesStore((s) => s.resetDashboardWidgets);

  const [customizeOpen, setCustomizeOpen] = useState(false);

  // Only the widgets the current user's permissions can use *and* whose governance domain the
  // organization enabled are eligible for the layout.
  const availableIds = useMemo<DashboardWidgetId[]>(
    () => DASHBOARD_WIDGET_IDS.filter((id) => widgetAllowed(id, user, domains)),
    [user, domains],
  );

  const summaryQuery = useQuery({
    queryKey: dashboardKeys.summary(),
    queryFn: fetchDashboardSummary,
  });

  // Tile sparklines share the trends cache with TrendsWidget (same key), gated to roles whose
  // tiles can actually show them.
  const trendsRange = usePreferencesStore((s) => s.dashboardTrendsRange);
  const tileFilters = useMemo(() => trendsFiltersForRange(trendsRange, new Date()), [trendsRange]);
  const queryTrendsQuery = useQuery({
    queryKey: dashboardKeys.trends(tileFilters),
    queryFn: () => fetchMyQueryTrends(tileFilters),
    enabled: availableIds.includes('recentQueries'),
  });
  const apiTrendsQuery = useQuery({
    queryKey: dashboardKeys.apiRequestTrends(tileFilters),
    queryFn: () => fetchMyApiRequestTrends(tileFilters),
    enabled: availableIds.includes('recentApiRequests'),
  });
  const digestQuery = useQuery({
    queryKey: dashboardKeys.digestSubscription(),
    queryFn: fetchDigestSubscription,
  });

  const digestMutation = useMutation({
    mutationFn: (enabled: boolean) => setDigestSubscription(enabled),
    onSuccess: (data) => {
      queryClient.setQueryData(dashboardKeys.digestSubscription(), data);
    },
    onError: (err) => message.error(dashboardErrorMessage(err)),
  });

  const exportMutation = useMutation({
    mutationFn: (format: DashboardExportFormat) => exportDashboardSummary(format),
    onSuccess: ({ blob, filename }) => {
      const url = URL.createObjectURL(blob);
      const a = document.createElement('a');
      a.href = url;
      a.download = filename;
      a.rel = 'noopener noreferrer';
      document.body.appendChild(a);
      a.click();
      a.remove();
      URL.revokeObjectURL(url);
    },
    onError: (err) => showApiError(message, err, (e) => apiErrorMessage(e, () => t('dashboard.export_failed'))),
  });

  // WS events are invalidation hints only (frontend-page.md): the widgets re-fetch via REST.
  useEffect(
    () =>
      subscribe('anomaly.detected', () => {
        void queryClient.invalidateQueries({ queryKey: anomalyKeys.all });
        void queryClient.invalidateQueries({ queryKey: dashboardKeys.summary() });
      }),
    [subscribe, queryClient],
  );
  useEffect(
    () =>
      subscribe('query.status_changed', () => {
        void queryClient.invalidateQueries({ queryKey: dashboardKeys.summary() });
      }),
    [subscribe, queryClient],
  );
  useEffect(
    () =>
      subscribe('review.new_request', () => {
        void queryClient.invalidateQueries({ queryKey: dashboardKeys.summary() });
      }),
    [subscribe, queryClient],
  );

  // Reconcile persisted order/visibility with the role-available widget set (forward-compatible: a
  // widget unknown to the persisted prefs is appended and shown by default; widgets the role can't
  // use are dropped entirely).
  const orderedIds = useMemo<DashboardWidgetId[]>(() => {
    const available = new Set(availableIds);
    const fromPrefs = widgets.order.filter((id) => available.has(id));
    const missing = availableIds.filter((id) => !fromPrefs.includes(id));
    return [...fromPrefs, ...missing];
  }, [widgets.order, availableIds]);

  // Deny-list visibility (prefs v1): everything is visible unless explicitly hidden, so widgets
  // shipped after the prefs were first persisted show up and can be hidden right away.
  const isVisible = (id: DashboardWidgetId) => !widgets.hidden.includes(id);

  const sensors = useSensors(
    useSensor(PointerSensor, { activationConstraint: { distance: 5 } }),
    useSensor(KeyboardSensor, { coordinateGetter: sortableKeyboardCoordinates }),
  );

  const onDragEnd = (event: DragEndEvent) => {
    const { active, over } = event;
    if (!over || active.id === over.id) return;
    const oldIndex = orderedIds.indexOf(active.id as DashboardWidgetId);
    const newIndex = orderedIds.indexOf(over.id as DashboardWidgetId);
    if (oldIndex < 0 || newIndex < 0) return;
    reorderWidgets(arrayMove(orderedIds, oldIndex, newIndex));
  };

  const refreshAll = () => {
    void queryClient.invalidateQueries({ queryKey: dashboardKeys.all });
    void queryClient.invalidateQueries({ queryKey: anomalyKeys.all });
    void queryClient.invalidateQueries({ queryKey: attestationKeys.worklist() });
    void queryClient.invalidateQueries({ queryKey: accessRequestKeys.all });
    void queryClient.invalidateQueries({ queryKey: requestGroupKeys.lists() });
    // Needs your attention reads these three lists besides the two above.
    void queryClient.invalidateQueries({ queryKey: queryKeys.lists() });
    void queryClient.invalidateQueries({ queryKey: apiRequestKeys.lists() });
    void queryClient.invalidateQueries({ queryKey: deploymentKeys.lists() });
    void queryClient.invalidateQueries({ queryKey: deploymentVersionKeys.lists() });
    void queryClient.invalidateQueries({ queryKey: configurationCheckupKeys.all });
    // The getting-started card asks whether the user has a datasource.
    void queryClient.invalidateQueries({ queryKey: datasourceKeys.lists() });
  };

  // The suggestions stat tile has no dedicated page: it reveals the widget instead.
  const revealSuggestions = () => {
    if (widgets.hidden.includes('suggestions')) toggleVisibility('suggestions');
    if (widgets.collapsed.suggestions) toggleCollapsed('suggestions');
    window.setTimeout(() => {
      document
        .querySelector('[data-testid="dashboard-widget-suggestions"]')
        ?.scrollIntoView({ behavior: 'smooth', block: 'start' });
    }, 100);
  };

  const summary = summaryQuery.data;
  const visibleIds = orderedIds.filter(isVisible);
  // Rows are packed here rather than in CSS so the last card of a short row can be widened to
  // close it: a hidden or unavailable widget never leaves a hole.
  const packed = packWidgetRows(
    visibleIds.map((id) => ({ id, span: widgetSpan(widgetSize(widgets, id), tier) })),
  );

  const customizeMenu = {
    items: [
      ...availableIds.map((id) => ({
        key: id,
        label: (
          // pointer-events: none keeps the checkbox purely presentational — the whole row is the
          // hit target and the menu's onClick is the single toggle path (no double-toggling).
          <span style={{ pointerEvents: 'none' }}>
            <Checkbox checked={isVisible(id)}>{t(`dashboard.widgets.${id}`)}</Checkbox>
          </span>
        ),
      })),
      { type: 'divider' as const },
      {
        key: 'reset',
        icon: <UndoOutlined />,
        label: t('dashboard.reset_layout'),
      },
    ],
    onClick: ({ key }: { key: string }) => {
      if (key === 'reset') {
        resetDashboardWidgets();
        setCustomizeOpen(false);
        return;
      }
      toggleVisibility(key as DashboardWidgetId);
    },
  };

  const digestTooltip =
    digestQuery.data?.last_sent_at != null
      ? t('dashboard.digest_last_sent', { time: fmtDate(digestQuery.data.last_sent_at) })
      : t('dashboard.digest_never_sent');

  return (
    <Page>
      <PageHeader
        title={t('dashboard.title')}
        subtitle={t('dashboard.subtitle')}
        actions={
          <Space wrap>
            <Tooltip title={digestTooltip}>
              <Space size={6}>
                <Switch
                  checked={digestQuery.data?.enabled ?? false}
                  loading={digestQuery.isLoading || digestMutation.isPending}
                  onChange={(checked) => digestMutation.mutate(checked)}
                  aria-label={t('dashboard.weekly_digest')}
                />
                <span className="muted u-text-xs">
                  {t('dashboard.weekly_digest')}
                </span>
              </Space>
            </Tooltip>
            <Dropdown
              trigger={['click']}
              menu={{
                items: [
                  {
                    key: 'pdf',
                    label: t('dashboard.export_pdf'),
                    onClick: () => exportMutation.mutate('PDF'),
                  },
                  {
                    key: 'csv',
                    label: t('dashboard.export_csv'),
                    onClick: () => exportMutation.mutate('CSV'),
                  },
                ],
              }}
            >
              <Button icon={<DownloadOutlined />} loading={exportMutation.isPending}>
                {t('dashboard.export')}
              </Button>
            </Dropdown>
            <Dropdown
              menu={customizeMenu}
              trigger={['click']}
              open={customizeOpen}
              onOpenChange={(open, info) => {
                // Keep the menu open while the user toggles widgets; only trigger/outside closes it.
                if (info.source === 'menu') return;
                setCustomizeOpen(open);
              }}
            >
              <Button {...tourAnchor('dashboard-customize')} icon={<SettingOutlined />}>
                {t('dashboard.customize')}
              </Button>
            </Dropdown>
            <Button icon={<ReloadOutlined />} onClick={refreshAll}>
              {t('common.refresh')}
            </Button>
          </Space>
        }
      />
      <PageBody>
        <div className="af-dashboard">
          <GettingStartedCard />
          <WhatsNewCard />
          <SummaryCounts
            summary={summary}
            loading={summaryQuery.isLoading}
            error={summaryQuery.isError ? summaryQuery.error : undefined}
            onRetry={() => void summaryQuery.refetch()}
            available={availableIds}
            tier={tier}
            range={trendsRange}
            onOpenSuggestions={revealSuggestions}
            openQueriesTrend={tileTrend(queryTrendsQuery.data, tileFilters)}
            apiRequestsTrend={tileTrend(apiTrendsQuery.data, tileFilters)}
          />
          <DndContext sensors={sensors} collisionDetection={closestCenter} onDragEnd={onDragEnd}>
            <SortableContext items={visibleIds} strategy={rectSortingStrategy}>
              <div {...tourAnchor('dashboard-widgets')} className="af-dashboard-grid">
                {packed.map(({ id, span }) => {
                  const size = widgetSize(widgets, id);
                  return (
                    <DashboardWidgetCard
                      key={id}
                      id={id}
                      title={t(`dashboard.widgets.${id}`)}
                      badge={badgeFor(id, summary)}
                      collapsed={!!widgets.collapsed[id]}
                      span={span}
                      // Named by how the next width renders here: on a tablet "wide" is the full row.
                      nextSize={
                        tier === 'mobile'
                          ? undefined
                          : effectiveWidgetSize(nextWidgetSize(size, tier), tier)
                      }
                      onToggleCollapsed={() => toggleCollapsed(id)}
                      onResize={() => setWidgetSizePref(id, nextWidgetSize(size, tier))}
                    >
                      {renderWidget(id, summaryQuery)}
                    </DashboardWidgetCard>
                  );
                })}
              </div>
            </SortableContext>
          </DndContext>
        </div>
      </PageBody>
    </Page>
  );
}

function badgeFor(id: DashboardWidgetId, summary: DashboardSummary | undefined): number | undefined {
  if (!summary) return undefined;
  if (id === 'pendingApprovals') return summary.pending_approvals_count;
  if (id === 'suggestions') return summary.open_suggestions_count;
  if (id === 'anomalies') return summary.open_anomalies_count;
  if (id === 'pendingApiApprovals') return summary.pending_api_approvals_count;
  if (id === 'pendingDeploymentApprovals') return summary.pending_deployment_approvals_count;
  return undefined;
}

interface SummaryQueryLike {
  data: DashboardSummary | undefined;
  isLoading: boolean;
  isError: boolean;
  error: unknown;
  refetch: () => unknown;
}

function renderWidget(id: DashboardWidgetId, summaryQuery: SummaryQueryLike) {
  const summary = summaryQuery.data;
  const loading = summaryQuery.isLoading;
  const error = summaryQuery.isError ? summaryQuery.error : undefined;
  const onRetry = () => void summaryQuery.refetch();
  switch (id) {
    case 'needsAttention':
      return <NeedsAttentionWidget />;
    case 'pendingApprovals':
      return (
        <PendingApprovalsWidget
          items={summary?.recent_pending_approvals ?? []}
          loading={loading}
          error={error}
          onRetry={onRetry}
        />
      );
    case 'attestationsDue':
      return <AttestationsDueWidget />;
    case 'recentQueries':
      return (
        <RecentQueriesWidget
          items={summary?.recent_queries ?? []}
          loading={loading}
          error={error}
          onRetry={onRetry}
        />
      );
    case 'myAccessRequests':
      return <MyAccessRequestsWidget />;
    case 'myRequestGroups':
      return <MyRequestGroupsWidget />;
    case 'trends':
      return <TrendsWidget kind="queries" />;
    case 'riskMix':
      return <RiskRingWidget />;
    case 'activityHeatmap':
      return <ActivityHeatmapWidget />;
    case 'suggestions':
      return <SuggestionBacklogWidget />;
    case 'anomalies':
      return <AnomalyAlertsWidget />;
    case 'recentApiRequests':
      return (
        <RecentApiRequestsWidget
          items={summary?.recent_api_requests ?? []}
          loading={loading}
          error={error}
          onRetry={onRetry}
        />
      );
    case 'apiRequestTrends':
      return <TrendsWidget kind="apiRequests" />;
    case 'pendingApiApprovals':
      return (
        <PendingApiApprovalsWidget
          items={summary?.recent_pending_api_approvals ?? []}
          loading={loading}
          error={error}
          onRetry={onRetry}
        />
      );
    case 'pendingDeploymentApprovals':
      return (
        <PendingDeploymentApprovalsWidget
          items={summary?.recent_pending_deployment_approvals ?? []}
          loading={loading}
          error={error}
          onRetry={onRetry}
        />
      );
    case 'myDeployments':
      return (
        <MyDeploymentsWidget
          items={summary?.recent_deployments ?? []}
          loading={loading}
          error={error}
          onRetry={onRetry}
        />
      );
    case 'deploymentVersions':
      return <DeploymentVersionsWidget />;
    case 'configurationHealth':
      return <ConfigurationHealthWidget />;
    default:
      return null;
  }
}

type StatKey =
  | 'pending'
  | 'pendingApiApprovals'
  | 'pendingDeploymentApprovals'
  | 'anomalies'
  | 'open'
  | 'openApiRequests'
  | 'openDeployments'
  | 'suggestions';

// What is waiting on the viewer comes first, then their own activity. Each tile is tied to a
// widget so it only shows when that widget is available to the role.
const STAT_TILES: Array<{ key: StatKey; widget: DashboardWidgetId; tone: StatTileTone }> = [
  { key: 'pending', widget: 'pendingApprovals', tone: 'attention' },
  { key: 'pendingApiApprovals', widget: 'pendingApiApprovals', tone: 'attention' },
  { key: 'pendingDeploymentApprovals', widget: 'pendingDeploymentApprovals', tone: 'attention' },
  { key: 'anomalies', widget: 'anomalies', tone: 'attention' },
  { key: 'open', widget: 'recentQueries', tone: 'neutral' },
  { key: 'openApiRequests', widget: 'recentApiRequests', tone: 'neutral' },
  { key: 'openDeployments', widget: 'myDeployments', tone: 'neutral' },
  { key: 'suggestions', widget: 'suggestions', tone: 'neutral' },
];

const STAT_ICONS: Record<StatKey, ReactNode> = {
  pending: <AuditOutlined />,
  pendingApiApprovals: <ApiOutlined />,
  pendingDeploymentApprovals: <RocketOutlined />,
  anomalies: <AlertOutlined />,
  open: <ConsoleSqlOutlined />,
  openApiRequests: <CloudServerOutlined />,
  openDeployments: <DeploymentUnitOutlined />,
  suggestions: <BulbOutlined />,
};

function sparkTotal(trend: StatTileTrend | undefined): number {
  return (trend?.spark ?? []).reduce((sum, row) => sum + (Number(row.value) || 0), 0);
}

function SummaryCounts({
  summary,
  loading,
  error,
  onRetry,
  available,
  tier,
  range,
  onOpenSuggestions,
  openQueriesTrend,
  apiRequestsTrend,
}: {
  summary: DashboardSummary | undefined;
  loading: boolean;
  error?: unknown;
  onRetry: () => void;
  available: DashboardWidgetId[];
  tier: DashboardTier;
  range: DashboardTrendsRange;
  onOpenSuggestions: () => void;
  openQueriesTrend?: StatTileTrend;
  apiRequestsTrend?: StatTileTrend;
}) {
  const { t } = useTranslation();
  const navigate = useNavigate();
  const tiles = STAT_TILES.filter((tile) => available.includes(tile.widget));
  if (tiles.length === 0) {
    return null;
  }
  const spans = tileSpans(tiles.length, tier === 'desktop' ? 4 : 2);
  if (loading) {
    return (
      <div className="af-dashboard-stats" aria-busy="true">
        {tiles.map((tile, i) => (
          <div key={tile.key} className={`af-stat-tile af-stat-tile--loading af-span-${spans[i]}`}>
            <Skeleton active title={false} paragraph={{ rows: 2 }} />
          </div>
        ))}
      </div>
    );
  }
  if (error !== undefined || !summary) {
    return <WidgetError error={error} onRetry={onRetry} />;
  }
  const waiting = (value: number) =>
    value > 0 ? t('dashboard.tile.needs_you') : t('dashboard.tile.all_clear');
  const inFlight = (value: number) =>
    value > 0 ? t('dashboard.tile.in_flight') : t('dashboard.tile.none_open');
  const windowTotal = (trend: StatTileTrend | undefined, value: number) =>
    trend
      ? t('dashboard.tile.window_total', {
          count: fmtNum(sparkTotal(trend)),
          range: t(`dashboard.trends.range_${range}`),
        })
      : inFlight(value);
  // The whole tile links where the number leads.
  const cards: Record<
    StatKey,
    { label: string; value: number; onOpen: () => void; hint: string; trend?: StatTileTrend }
  > = {
    pending: {
      label: t('dashboard.summary.pending_approvals'),
      value: summary.pending_approvals_count,
      onOpen: () => navigate('/reviews'),
      hint: waiting(summary.pending_approvals_count),
    },
    pendingApiApprovals: {
      label: t('dashboard.summary.pending_api_approvals'),
      value: summary.pending_api_approvals_count,
      onOpen: () => navigate(reviewHubPath('api')),
      hint: waiting(summary.pending_api_approvals_count),
    },
    pendingDeploymentApprovals: {
      label: t('dashboard.summary.pending_deployment_approvals'),
      value: summary.pending_deployment_approvals_count,
      onOpen: () => navigate(reviewHubPath('deployments')),
      hint: waiting(summary.pending_deployment_approvals_count),
    },
    anomalies: {
      label: t('dashboard.summary.open_anomalies'),
      value: summary.open_anomalies_count,
      onOpen: () => navigate('/admin/anomalies'),
      hint: waiting(summary.open_anomalies_count),
    },
    open: {
      label: t('dashboard.summary.open_queries'),
      value: summary.open_queries_count,
      onOpen: () => navigate('/queries'),
      hint: windowTotal(openQueriesTrend, summary.open_queries_count),
      ...(openQueriesTrend ? { trend: openQueriesTrend } : {}),
    },
    openApiRequests: {
      label: t('dashboard.summary.open_api_requests'),
      value: summary.open_api_requests_count,
      onOpen: () => navigate('/api-requests'),
      hint: windowTotal(apiRequestsTrend, summary.open_api_requests_count),
      ...(apiRequestsTrend ? { trend: apiRequestsTrend } : {}),
    },
    openDeployments: {
      label: t('dashboard.summary.open_deployments'),
      value: summary.open_deployments_count,
      onOpen: () => navigate('/deployments'),
      hint: inFlight(summary.open_deployments_count),
    },
    suggestions: {
      label: t('dashboard.summary.open_suggestions'),
      value: summary.open_suggestions_count,
      onOpen: onOpenSuggestions,
      hint:
        summary.open_suggestions_count > 0
          ? t('dashboard.tile.suggestions_ready')
          : t('dashboard.tile.all_clear'),
    },
  };
  const hasBreakdown = summary.status_counts.some((c) => c.count > 0);
  return (
    <div {...tourAnchor('dashboard-tiles')} className="af-dashboard-stats">
      {tiles.map((tile, i) => {
        const card = cards[tile.key];
        return (
          <div key={tile.key} className={`af-span-${spans[i]} u-flex`}>
            <StatTile
              label={card.label}
              value={card.value}
              testId={`dashboard-stat-${tile.key}`}
              onOpen={card.onOpen}
              icon={STAT_ICONS[tile.key]}
              tone={tile.tone}
              trend={card.trend}
              hint={card.hint}
            >
              {tile.key === 'open' && hasBreakdown ? (
                <StatusBreakdown counts={summary.status_counts} />
              ) : undefined}
            </StatTile>
          </div>
        );
      })}
    </div>
  );
}
