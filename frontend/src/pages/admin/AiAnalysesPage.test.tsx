import { describe, expect, it, vi, beforeEach } from 'vitest';
import { act, render, screen, waitFor, fireEvent } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { App } from 'antd';
import type { ReactNode } from 'react';
import '@/i18n';
import { usePreferencesStore } from '@/store/preferencesStore';
import type { AiAnalysisStats, DatasourcePage } from '@/types/api';

const { fetchAiAnalysisStatsMock, listDatasourcesMock } = vi.hoisted(() => ({
  fetchAiAnalysisStatsMock: vi.fn(),
  listDatasourcesMock: vi.fn(),
}));

vi.mock('@/api/admin', async () => {
  const actual = await vi.importActual<typeof import('@/api/admin')>('@/api/admin');
  return {
    ...actual,
    fetchAiAnalysisStats: fetchAiAnalysisStatsMock,
  };
});

vi.mock('@/api/datasources', async () => {
  const actual = await vi.importActual<typeof import('@/api/datasources')>(
    '@/api/datasources',
  );
  return {
    ...actual,
    listDatasources: listDatasourcesMock,
  };
});

interface BarProps {
  data: unknown[];
  theme?: string;
  xField: string;
  yField: string;
  sort?: { by: string; reverse: boolean };
  axis: { x: { title: string }; y: { title: string } };
}

// Charts library is mocked so tests stay deterministic and don't try to render canvas.
vi.mock('@ant-design/charts', () => ({
  Line: ({ data, theme }: { data: unknown[]; theme?: string }) => (
    <div data-testid="ant-line-chart" data-points={data.length} data-theme={theme} />
  ),
  Bar: ({ data, theme, xField, yField, axis, sort }: BarProps) => (
    <div
      data-testid="ant-bar-chart"
      data-points={data.length}
      data-theme={theme}
      data-fields={`${xField}/${yField}`}
      data-sort={sort && `${sort.by}/${sort.reverse}`}
      data-titles={`${axis.x.title}/${axis.y.title}`}
    />
  ),
}));

const { default: AiAnalysesPage } = await import('./AiAnalysesPage');

function emptyStats(): AiAnalysisStats {
  return {
    risk_score_over_time: [],
    top_issue_categories: [],
    top_submitters: [],
    per_model_stats: [],
  };
}

function fullStats(): AiAnalysisStats {
  return {
    risk_score_over_time: [
      { date: '2026-05-10', success_avg_risk_score: 50, total_count: 4, success_count: 4 },
      { date: '2026-05-11', success_avg_risk_score: 75, total_count: 2, success_count: 2 },
    ],
    top_issue_categories: [
      { category: 'performance', count: 8 },
      { category: 'security', count: 3 },
    ],
    top_submitters: [
      { user_id: 'u1', email: 'a@x.test', display_name: 'Alice', count: 5 },
      { user_id: 'u2', email: 'b@x.test', display_name: null, count: 2 },
    ],
    per_model_stats: [
      {
        provider: 'ANTHROPIC',
        model: 'claude-sonnet-4',
        analysis_count: 6,
        total_prompt_tokens: 1200,
        total_completion_tokens: 400,
        avg_latency_ms: 850,
        avg_risk_score: 60,
      },
      {
        provider: 'OLLAMA',
        model: 'llama3',
        analysis_count: 6,
        total_prompt_tokens: 1100,
        total_completion_tokens: 300,
        avg_latency_ms: 220,
        avg_risk_score: 55,
      },
    ],
  };
}

function emptyDatasources(): DatasourcePage {
  return { content: [], page: 0, size: 100, total_elements: 0, total_pages: 0, last: true };
}

function wrap(node: ReactNode) {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  return (
    <QueryClientProvider client={client}>
      <MemoryRouter>
        <App>{node}</App>
      </MemoryRouter>
    </QueryClientProvider>
  );
}

describe('AiAnalysesPage', () => {
  beforeEach(() => {
    usePreferencesStore.setState({ theme: 'light' });
    fetchAiAnalysisStatsMock.mockReset();
    listDatasourcesMock.mockReset();
    listDatasourcesMock.mockResolvedValue(emptyDatasources());
  });

  it('renders the page title and all chart cards when data is present', async () => {
    fetchAiAnalysisStatsMock.mockResolvedValue(fullStats());

    render(wrap(<AiAnalysesPage />));

    expect(screen.getByText('AI analyses')).toBeInTheDocument();

    await waitFor(() => {
      expect(screen.getByTestId('ai-analyses-risk-chart')).toBeInTheDocument();
    });
    expect(screen.getByTestId('ai-analyses-categories-chart')).toBeInTheDocument();
    expect(screen.getByTestId('ai-analyses-submitters-chart')).toBeInTheDocument();
    expect(screen.getByTestId('ai-analyses-cost-per-model-chart')).toBeInTheDocument();
    expect(screen.getByTestId('ai-analyses-latency-per-model-chart')).toBeInTheDocument();
    // Line series with two metrics × two days = 4 points.
    expect(screen.getByTestId('ant-line-chart')).toHaveAttribute('data-points', '4');
    // Four bar charts: categories(2), submitters(2), cost-per-model(2 models × 2 series = 4),
    // latency-per-model(2).
    const bars = screen.getAllByTestId('ant-bar-chart');
    expect(bars).toHaveLength(4);
    expect(bars[0]).toHaveAttribute('data-points', '2');
    expect(bars[1]).toHaveAttribute('data-points', '2');
    expect(bars[2]).toHaveAttribute('data-points', '4');
    expect(bars[3]).toHaveAttribute('data-points', '2');
  });

  it('gives every bar chart its category as xField and its value as yField', async () => {
    fetchAiAnalysisStatsMock.mockResolvedValue(fullStats());

    render(wrap(<AiAnalysesPage />));

    const bars = await screen.findAllByTestId('ant-bar-chart');
    expect(bars.map((b) => b.dataset.fields)).toEqual([
      'category/count',
      'submitter/count',
      'model/value',
      'model/latency',
    ]);
    expect(bars.map((b) => b.dataset.titles)).toEqual([
      'Category/Analyses',
      'Submitter/Analyses',
      'Model/Tokens',
      'Model/Avg latency (ms)',
    ]);
    // Largest first; the stacked token chart keeps the server's order.
    expect(bars.map((b) => b.dataset.sort)).toEqual(['y/true', 'y/true', undefined, 'y/true']);
  });

  it('draws the charts in the app theme and follows a change', async () => {
    fetchAiAnalysisStatsMock.mockResolvedValue(fullStats());
    usePreferencesStore.setState({ theme: 'dark' });

    render(wrap(<AiAnalysesPage />));

    const charts = [
      await screen.findByTestId('ant-line-chart'),
      ...screen.getAllByTestId('ant-bar-chart'),
    ];
    charts.forEach((c) => expect(c).toHaveAttribute('data-theme', 'dark'));

    act(() => usePreferencesStore.setState({ theme: 'light' }));
    charts.forEach((c) => expect(c).toHaveAttribute('data-theme', 'light'));
  });

  it('shows an empty state when every series is empty', async () => {
    fetchAiAnalysisStatsMock.mockResolvedValue(emptyStats());

    render(wrap(<AiAnalysesPage />));

    await waitFor(() => {
      expect(screen.getByText('No AI analyses in this window')).toBeInTheDocument();
    });
    expect(screen.queryByTestId('ai-analyses-risk-chart')).not.toBeInTheDocument();
  });

  it('refetches when the refresh button is clicked', async () => {
    fetchAiAnalysisStatsMock.mockResolvedValue(emptyStats());

    render(wrap(<AiAnalysesPage />));

    await waitFor(() => {
      expect(fetchAiAnalysisStatsMock).toHaveBeenCalledTimes(1);
    });

    fireEvent.click(screen.getByRole('button', { name: /refresh/i }));

    await waitFor(() => {
      expect(fetchAiAnalysisStatsMock).toHaveBeenCalledTimes(2);
    });
  });

  it('sends datasource_id only when a specific datasource is selected', async () => {
    fetchAiAnalysisStatsMock.mockResolvedValue(emptyStats());
    listDatasourcesMock.mockResolvedValue({
      content: [
        {
          id: 'ds-1',
          organization_id: 'org-1',
          name: 'Prod',
          db_type: 'POSTGRESQL',
          host: 'h',
          port: 5432,
          database_name: 'db',
          username: 'u',
          ssl_mode: 'PREFER',
          ai_analysis_enabled: true,
          active: true,
          created_at: '2026-05-01T00:00:00Z',
          connection_pool_size: 5,
          max_rows_per_query: 10000,
        },
      ],
      page: 0,
      size: 100,
      total_elements: 1,
      total_pages: 1,
      last: true,
    });

    render(wrap(<AiAnalysesPage />));

    await waitFor(() => {
      expect(fetchAiAnalysisStatsMock).toHaveBeenCalledWith(
        expect.objectContaining({ datasource_id: undefined }),
      );
    });
  });
});
