import { useMemo, useState } from 'react';
import { Button, Card, DatePicker, Select, Skeleton, Space } from 'antd';
import { Bar, Line } from '@ant-design/charts';
import dayjs, { type Dayjs } from 'dayjs';
import { BarChartOutlined, ReloadOutlined } from '@ant-design/icons';
import { useQuery } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { FilterBar, Page, PageBody } from '@/components/layout';
import { PageHeader } from '@/components/common/PageHeader';
import { EmptyState } from '@/components/common/EmptyState';
import { aiAnalysesKeys, fetchAiAnalysisStats } from '@/api/admin';
import { datasourceKeys, listDatasources } from '@/api/datasources';
import { useChartTheme } from '@/hooks/useChartTheme';
import type {
  AiAnalysisIssueCategory,
  AiAnalysisModelStat,
  AiAnalysisRiskScorePoint,
  AiAnalysisStatsFilters,
  AiAnalysisTopSubmitter,
} from '@/types/api';

const DEFAULT_WINDOW_DAYS = 30;

export default function AiAnalysesPage() {
  const { t } = useTranslation();
  const [range, setRange] = useState<[Dayjs, Dayjs]>(() => [
    dayjs().subtract(DEFAULT_WINDOW_DAYS, 'day'),
    dayjs(),
  ]);
  const [datasourceId, setDatasourceId] = useState<string>('all');

  const filters: AiAnalysisStatsFilters = useMemo(
    () => ({
      from: range[0].toISOString(),
      to: range[1].toISOString(),
      datasource_id: datasourceId === 'all' ? undefined : datasourceId,
    }),
    [range, datasourceId],
  );

  const statsQuery = useQuery({
    queryKey: aiAnalysesKeys.stats(filters),
    queryFn: () => fetchAiAnalysisStats(filters),
  });

  // Reuse the existing datasource list endpoint (admin role only — same page guard).
  const datasourcesQuery = useQuery({
    queryKey: datasourceKeys.list({ page: 0, size: 100 }),
    queryFn: () => listDatasources({ page: 0, size: 100 }),
  });

  const stats = statsQuery.data;
  const hasNoData =
    !statsQuery.isLoading &&
    !!stats &&
    stats.risk_score_over_time.length === 0 &&
    stats.top_issue_categories.length === 0 &&
    stats.top_submitters.length === 0 &&
    (stats.per_model_stats?.length ?? 0) === 0;

  return (
    <Page>
      <PageHeader
        docsAnchor="cfg-ai-analyses"
        title={t('admin.ai_analyses.title')}
        subtitle={t('admin.ai_analyses.subtitle')}
        actions={
          <Space>
            <Button icon={<ReloadOutlined />} onClick={() => statsQuery.refetch()}>
              {t('common.refresh')}
            </Button>
          </Space>
        }
      />
      <FilterBar>
        <span className="mono muted u-text-2xs">
          {t('admin.ai_analyses.filter_range_label')}
        </span>
        <div data-testid="ai-analyses-range">
          <DatePicker.RangePicker
            showTime
            value={range}
            allowClear={false}
            onChange={(v) => {
              if (v && v[0] && v[1]) {
                setRange([v[0], v[1]]);
              }
            }}
          />
        </div>
        <span className="mono muted u-text-2xs u-ml-3">
          {t('admin.ai_analyses.filter_datasource_label')}
        </span>
        <div data-testid="ai-analyses-datasource">
          <Select
            value={datasourceId}
            onChange={setDatasourceId}
            className="u-w-lg"
            showSearch={{ optionFilterProp: 'label' }}
            loading={datasourcesQuery.isLoading}
            options={[
              { value: 'all', label: t('admin.ai_analyses.filter_datasource_all') },
              ...(datasourcesQuery.data?.content ?? []).map((d) => ({
                value: d.id,
                label: d.name,
              })),
            ]}
          />
        </div>
      </FilterBar>
      <PageBody>
        {statsQuery.isLoading || !stats ? (
          <Space orientation="vertical" size={20} className="u-w-full">
            <Skeleton active paragraph={{ rows: 6 }} />
            <Skeleton active paragraph={{ rows: 4 }} />
            <Skeleton active paragraph={{ rows: 4 }} />
          </Space>
        ) : hasNoData ? (
          <EmptyState
            icon={<BarChartOutlined className="u-text-xl" />}
            title={t('admin.ai_analyses.empty_title')}
            description={t('admin.ai_analyses.empty_description')}
          />
        ) : (
          <Space orientation="vertical" size={20} className="u-w-full">
            <Card
              title={t('admin.ai_analyses.chart_risk_score_title')}
              data-testid="ai-analyses-risk-chart"
            >
              <RiskScoreChart points={stats.risk_score_over_time} />
            </Card>
            <Card
              title={t('admin.ai_analyses.chart_categories_title')}
              data-testid="ai-analyses-categories-chart"
            >
              <IssueCategoriesChart rows={stats.top_issue_categories} />
            </Card>
            <Card
              title={t('admin.ai_analyses.chart_submitters_title')}
              data-testid="ai-analyses-submitters-chart"
            >
              <TopSubmittersChart rows={stats.top_submitters} />
            </Card>
            <Card
              title={t('admin.ai_analyses.chart_cost_per_model_title')}
              data-testid="ai-analyses-cost-per-model-chart"
            >
              <CostPerModelChart rows={stats.per_model_stats ?? []} />
            </Card>
            <Card
              title={t('admin.ai_analyses.chart_latency_per_model_title')}
              data-testid="ai-analyses-latency-per-model-chart"
            >
              <LatencyPerModelChart rows={stats.per_model_stats ?? []} />
            </Card>
          </Space>
        )}
      </PageBody>
    </Page>
  );
}

function RiskScoreChart({ points }: { points: AiAnalysisRiskScorePoint[] }) {
  const { t } = useTranslation();
  const theme = useChartTheme();
  if (points.length === 0) {
    return (
      <EmptyState
        icon={<BarChartOutlined className="u-text-xl" />}
        title={t('admin.ai_analyses.empty_title')}
      />
    );
  }
  // Build two series so the chart renders a single Line with seriesField.
  const data = points.flatMap((p) => [
    {
      date: p.date,
      series: t('admin.ai_analyses.series_success_avg_risk'),
      value: p.success_avg_risk_score ?? 0,
    },
    {
      date: p.date,
      series: t('admin.ai_analyses.series_total_count'),
      value: p.total_count,
    },
  ]);
  return (
    <Line
      theme={theme}
      data={data}
      xField="date"
      yField="value"
      colorField="series"
      height={280}
      point={{ shapeField: 'circle', sizeField: 4 }}
      legend={{ color: { position: 'top' } }}
      axis={{
        x: { title: t('admin.ai_analyses.axis_date') },
        y: { title: t('admin.ai_analyses.axis_value') },
      }}
    />
  );
}

// A Bar is a transposed Column: xField is the category (drawn down the side), yField the value.
function IssueCategoriesChart({ rows }: { rows: AiAnalysisIssueCategory[] }) {
  const { t } = useTranslation();
  const theme = useChartTheme();
  if (rows.length === 0) {
    return (
      <EmptyState
        icon={<BarChartOutlined className="u-text-xl" />}
        title={t('admin.ai_analyses.empty_title')}
      />
    );
  }
  return (
    <Bar
      theme={theme}
      data={rows}
      xField="category"
      yField="count"
      height={Math.max(220, rows.length * 32 + 40)}
      sort={{ by: 'y', reverse: true }}
      axis={{
        x: { title: t('admin.ai_analyses.axis_category') },
        y: { title: t('admin.ai_analyses.axis_count') },
      }}
    />
  );
}

function CostPerModelChart({ rows }: { rows: AiAnalysisModelStat[] }) {
  const { t } = useTranslation();
  const theme = useChartTheme();
  if (rows.length === 0) {
    return (
      <EmptyState
        icon={<BarChartOutlined className="u-text-xl" />}
        title={t('admin.ai_analyses.empty_title')}
      />
    );
  }
  // Stacked prompt + completion tokens per model.
  const data = rows.flatMap((r) => [
    {
      model: r.model,
      series: t('admin.ai_analyses.series_prompt_tokens'),
      value: r.total_prompt_tokens,
    },
    {
      model: r.model,
      series: t('admin.ai_analyses.series_completion_tokens'),
      value: r.total_completion_tokens,
    },
  ]);
  return (
    <Bar
      theme={theme}
      data={data}
      xField="model"
      yField="value"
      colorField="series"
      stack
      height={Math.max(220, rows.length * 40 + 40)}
      legend={{ color: { position: 'top' } }}
      axis={{
        x: { title: t('admin.ai_analyses.axis_model') },
        y: { title: t('admin.ai_analyses.axis_tokens') },
      }}
    />
  );
}

function LatencyPerModelChart({ rows }: { rows: AiAnalysisModelStat[] }) {
  const { t } = useTranslation();
  const theme = useChartTheme();
  if (rows.length === 0) {
    return (
      <EmptyState
        icon={<BarChartOutlined className="u-text-xl" />}
        title={t('admin.ai_analyses.empty_title')}
      />
    );
  }
  const data = rows.map((r) => ({
    model: r.model,
    latency: Math.round(r.avg_latency_ms ?? 0),
  }));
  return (
    <Bar
      theme={theme}
      data={data}
      xField="model"
      yField="latency"
      height={Math.max(220, rows.length * 40 + 40)}
      sort={{ by: 'y', reverse: true }}
      axis={{
        x: { title: t('admin.ai_analyses.axis_model') },
        y: { title: t('admin.ai_analyses.axis_latency_ms') },
      }}
    />
  );
}

function TopSubmittersChart({ rows }: { rows: AiAnalysisTopSubmitter[] }) {
  const { t } = useTranslation();
  const theme = useChartTheme();
  if (rows.length === 0) {
    return (
      <EmptyState
        icon={<BarChartOutlined className="u-text-xl" />}
        title={t('admin.ai_analyses.empty_title')}
      />
    );
  }
  const data = rows.map((r) => ({
    submitter: r.display_name ?? r.email,
    count: r.count,
  }));
  return (
    <Bar
      theme={theme}
      data={data}
      xField="submitter"
      yField="count"
      height={Math.max(220, rows.length * 32 + 40)}
      sort={{ by: 'y', reverse: true }}
      axis={{
        x: { title: t('admin.ai_analyses.axis_submitter') },
        y: { title: t('admin.ai_analyses.axis_count') },
      }}
    />
  );
}
