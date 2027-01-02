import { describe, expect, it, onTestFinished, vi, beforeEach } from 'vitest';
import { act, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { Link, MemoryRouter, useLocation, type NavigateOptions } from 'react-router-dom';
import { ShortcutProvider } from '@/shortcuts/ShortcutProvider';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { App, ConfigProvider } from 'antd';
import { useCallback, type ReactNode } from 'react';
import { AxiosError, type AxiosResponse } from 'axios';
import type { AiAnalysis, Datasource, PaginatedResponse, QueryDetail } from '@/types/api';
import { networkError, problemError } from '@/mocks/problemError';
import '@/i18n';
import type { AuthUser } from '@/api/auth';
import type { EditorTab } from './editorTabs';

const {
  listDatasourcesMock,
  getDatasourceMock,
  analyzeOnlyMock,
  submitQueryMock,
  evaluateSqlReviewMock,
  getQueryMock,
  breakGlassSubmitMock,
  breakGlassEligibilityMock,
} = vi.hoisted(
  () => ({
    getQueryMock: vi.fn(),
    breakGlassSubmitMock: vi.fn(),
    breakGlassEligibilityMock: vi.fn(),
    listDatasourcesMock: vi.fn(),
    getDatasourceMock: vi.fn(),
    analyzeOnlyMock: vi.fn(),
    submitQueryMock: vi.fn(),
    evaluateSqlReviewMock: vi.fn(),
  }),
);

const recordUseMock = vi.hoisted(() => vi.fn());
vi.mock('@/hooks/useDatasourceShortcuts', () => ({
  useDatasourceShortcuts: () => ({
    ready: false,
    favorites: [],
    recent: [],
    isFavorite: () => false,
    toggleFavorite: () => {},
    recordUse: recordUseMock,
  }),
}));

vi.mock('@/api/sqlReview', async () => {
  const actual = await vi.importActual<typeof import('@/api/sqlReview')>('@/api/sqlReview');
  return { ...actual, evaluateSqlReview: evaluateSqlReviewMock };
});

vi.mock('@/api/queries', () => ({
  analyzeOnly: analyzeOnlyMock,
  dryRunQuery: vi.fn(),
  submitQuery: submitQueryMock,
  breakGlassSubmit: breakGlassSubmitMock,
  getQuery: getQueryMock,
  queryKeys: {
    all: ['queries'] as const,
    lists: () => ['queries', 'list'] as const,
    list: (filters: unknown) => ['queries', 'list', filters] as const,
    details: () => ['queries', 'detail'] as const,
    detail: (id: string) => ['queries', 'detail', id] as const,
  },
}));

vi.mock('@/api/me', async () => {
  const actual = await vi.importActual<typeof import('@/api/me')>('@/api/me');
  return { ...actual, getBreakGlassEligibility: breakGlassEligibilityMock };
});

vi.mock('@/api/datasources', () => ({
  listDatasources: listDatasourcesMock,
  getDatasource: getDatasourceMock,
  datasourceKeys: {
    all: ['datasources'] as const,
    list: (filters: unknown) => ['datasources', 'list', filters] as const,
    detail: (id: string) => ['datasources', 'detail', id] as const,
  },
}));

const HISTORY_SUGGESTION_SQL = 'SELECT id, total FROM orders WHERE created_at > now() - interval 1 day';

vi.mock('@/api/querySuggestions', () => ({
  fetchQuerySuggestions: () =>
    Promise.resolve([
      {
        id: 'sugg-1',
        sql: HISTORY_SUGGESTION_SQL,
        query_type: 'SELECT',
        referenced_tables: ['orders'],
        approved_count: 9,
        distinct_submitter_count: 2,
        first_submitted_at: '2026-06-01T08:00:00Z',
        last_submitted_at: '2026-09-09T08:00:00Z',
      },
    ]),
  querySuggestionKeys: {
    all: ['query-suggestions'],
    list: (datasourceId: string) => ['query-suggestions', 'list', datasourceId, null],
  },
}));

vi.mock('@/hooks/useSchemaIntrospect', () => ({
  useSchemaIntrospect: () => ({ data: { schemas: [] }, isLoading: false }),
}));

vi.mock('@/components/editor/SchemaTree', () => ({
  // The real tree owns the datasource picker; the stub keeps a way to switch.
  SchemaTree: ({
    datasources,
    onChangeDs,
  }: {
    datasources: Datasource[];
    onChangeDs: (id: string) => void;
  }) => (
    <div data-testid="schema-tree-stub">
      {datasources.map((d) => (
        <button key={d.id} type="button" onClick={() => onChangeDs(d.id)}>
          {`use ${d.id}`}
        </button>
      ))}
    </div>
  ),
}));

vi.mock('@/components/editor/ReviewPlanPreview', () => ({
  ReviewPlanPreview: () => <div data-testid="review-plan-stub" />,
}));

vi.mock('@/components/editor/SqlEditor', () => ({
  SqlEditor: ({
    value,
    onChange,
  }: {
    value: string;
    onChange: (next: string) => void;
  }) => (
    <textarea
      aria-label="sql-editor"
      value={value}
      onChange={(e) => onChange(e.target.value)}
    />
  ),
}));

const navigateMock = vi.fn();
vi.mock('react-router-dom', async () => {
  const actual = await vi.importActual<typeof import('react-router-dom')>('react-router-dom');
  return {
    ...actual,
    useNavigate: () => {
      const navigate = actual.useNavigate();
      return useCallback(
        (to: string, options?: NavigateOptions) => {
          // The page takes a preset out of the history entry; the rest is only recorded.
          if (to === '.') void navigate(to, options);
          else if (options) navigateMock(to, options);
          else navigateMock(to);
        },
        [navigate],
      );
    },
  };
});

const { QueryEditorPage } = await import('./QueryEditorPage');

const TABS_KEY = 'af-editor-tabs:u-editor';

/** Leaves `tab-1`, `tab-2`, … behind, the first one active, as an earlier visit would. */
function keepTabs(...tabs: Partial<EditorTab>[]) {
  sessionStorage.setItem(
    TABS_KEY,
    JSON.stringify({
      version: 1,
      activeId: 'tab-1',
      tabs: tabs.map((tab, i) => ({
        id: `tab-${i + 1}`,
        title: null,
        datasourceId: null,
        sql: '',
        justification: '',
        ...tab,
      })),
    }),
  );
}
const keptTabs = () =>
  (JSON.parse(sessionStorage.getItem(TABS_KEY) ?? '{"tabs":[]}') as { tabs: EditorTab[] }).tabs;
const tabNames = () => screen
    .getAllByRole('tab')
    .map((tab) => tab.querySelector('.af-editor-tab-title')?.textContent);
const goToTab = (name: string) => fireEvent.click(screen.getByRole('tab', { name: new RegExp(name) }));

beforeEach(() => {
  recordUseMock.mockReset();
  breakGlassSubmitMock.mockReset();
  breakGlassEligibilityMock.mockReset().mockResolvedValue({ eligible_datasources: [] });
});

const baseDatasource: Datasource = {
  id: 'ds-ai-on',
  organization_id: 'org-1',
  name: 'Production',
  db_type: 'POSTGRESQL',
  host: 'db.internal',
  port: 5432,
  database_name: 'app',
  username: 'svc',
  ssl_mode: 'REQUIRE',
  connection_pool_size: 10,
  max_rows_per_query: 1000,
  review_plan_id: 'rp-1',
  ai_analysis_enabled: true,
  ai_config_id: 'aic-1',
  text_to_sql_enabled: false,
  custom_driver_id: null,
  connector_id: null,
  jdbc_url_override: null,
  read_replicas: [],
  result_cache_enabled: false,
  result_cache_ttl_seconds: null,
  local_datacenter: null,
  active: true,
  created_at: '2026-05-01T00:00:00Z',
};

const sampleAnalysis: AiAnalysis = {
  risk_level: 'LOW',
  risk_score: 12,
  summary: 'Looks fine.',
  issues: [],
  affects_rows: 1,
  prompt_tokens: 200,
  completion_tokens: 80,
};

const INDEX_DDL = 'CREATE INDEX idx_users_email ON users(email)';
const analysisWithOptimization: AiAnalysis = {
  ...sampleAnalysis,
  optimizations: [
    {
      type: 'INDEX',
      title: 'Add index on users(email)',
      rationale: 'The WHERE clause filters on email.',
      sql: INDEX_DDL,
    },
  ],
};

function page(content: Datasource[]): PaginatedResponse<Datasource> {
  return {
    content,
    page: 0,
    size: 20,
    total_elements: content.length,
    total_pages: content.length ? 1 : 0,
    last: true,
  };
}

function wrap(
  node: ReactNode,
  client = new QueryClient({ defaultOptions: { queries: { retry: false } } }),
) {
  return (
    <QueryClientProvider client={client}>
      <MemoryRouter>
        <App>
          <ShortcutProvider>{node}</ShortcutProvider>
        </App>
      </MemoryRouter>
    </QueryClientProvider>
  );
}

// Accessible name on AntD buttons includes the icon's aria-label (e.g. "thunderbolt"),
// so we match on the visible text fragment rather than the full accessible name.
async function findAnalyzeButton() {
  return await screen.findByRole('button', { name: /Analyze/i });
}

function findSubmitButton() {
  return screen.getByRole('button', { name: /Submit for review/i });
}


const switchedOffAnalyst: AuthUser = {
  id: 'u-switched-off',
  email: 'analyst@example.com',
  display_name: 'Analyst',
  role: 'ANALYST',
  role_id: null,
  permissions: ['QUERY_SUBMIT_SELECT'],
  auth_provider: 'LOCAL',
  totp_enabled: false,
  platform_admin: false,
  preferred_language: null,
  offers_access_requests: false,
};

describe('QueryEditorPage — AI analyze as explicit step (AF-164)', () => {
  beforeEach(() => {
    listDatasourcesMock.mockReset();
    analyzeOnlyMock.mockReset();
    submitQueryMock.mockReset();
    navigateMock.mockReset();
    evaluateSqlReviewMock.mockReset();
    evaluateSqlReviewMock.mockResolvedValue({ applicable: true, findings: [] });
  });

  it('renders Analyze button and gates Submit until analysis runs for AI-enabled datasources', async () => {
    listDatasourcesMock.mockResolvedValue(page([baseDatasource]));

    render(wrap(<QueryEditorPage />));

    const analyzeBtn = await findAnalyzeButton();
    expect(analyzeBtn).toBeDisabled(); // empty SQL → can't analyze

    fireEvent.change(screen.getByLabelText('sql-editor'), {
      target: { value: 'select 1' },
    });

    expect(analyzeBtn).not.toBeDisabled();
    expect(findSubmitButton()).toBeDisabled(); // hard gate until analyze
  });

  it('marks analysis stale on edit, keeps it visible, and re-disables Submit', async () => {
    listDatasourcesMock.mockResolvedValue(page([baseDatasource]));
    analyzeOnlyMock.mockResolvedValue(sampleAnalysis);

    render(wrap(<QueryEditorPage />));

    await findAnalyzeButton();
    const editor = screen.getByLabelText('sql-editor');
    fireEvent.change(editor, { target: { value: 'select 1' } });

    await act(async () => {
      fireEvent.click(await findAnalyzeButton());
    });

    await waitFor(() => {
      expect(analyzeOnlyMock).toHaveBeenCalledWith({
        datasource_id: baseDatasource.id,
        sql: 'select 1',
      });
    });
    await waitFor(() => {
      expect(findSubmitButton()).not.toBeDisabled();
    });
    expect(screen.getByText('Looks fine.')).toBeInTheDocument();

    fireEvent.change(editor, { target: { value: 'select 1 from t' } });

    await waitFor(() => {
      expect(findSubmitButton()).toBeDisabled();
    });
    // The analysis stays on screen (still readable) but is flagged stale.
    expect(screen.getByText('Looks fine.')).toBeInTheDocument();
    expect(screen.getByText('stale')).toBeInTheDocument();
  });

  it('reads the dashboard numbers again on submit, so the way back shows no old ones (#1470)', async () => {
    listDatasourcesMock.mockResolvedValue(page([{ ...baseDatasource, ai_analysis_enabled: false }]));
    submitQueryMock.mockResolvedValue({ id: 'qr-98', status: 'PENDING_AI' });
    const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
    // As a visit to the dashboard leaves it: in the cache, with nobody watching.
    const readSummary = vi.fn().mockResolvedValue('new');
    await client.query({ queryKey: ['dashboard', 'summary'], queryFn: readSummary });
    render(wrap(<QueryEditorPage />, client));
    await screen.findByRole('button', { name: /Submit for review/i });
    fireEvent.change(screen.getByLabelText('sql-editor'), { target: { value: 'select 1' } });
    await waitFor(() => expect(findSubmitButton()).not.toBeDisabled());
    expect(readSummary).toHaveBeenCalledTimes(1);
    await act(async () => {
      fireEvent.click(findSubmitButton());
    });
    await waitFor(() => expect(readSummary).toHaveBeenCalledTimes(2));
  });

  it('submits the query and navigates to the detail page on success', async () => {
    listDatasourcesMock.mockResolvedValue(page([baseDatasource]));
    analyzeOnlyMock.mockResolvedValue(sampleAnalysis);
    submitQueryMock.mockResolvedValue({
      id: 'qr-99',
      status: 'PENDING_AI',
      ai_analysis: null,
      review_plan: null,
      estimated_review_completion: null,
    });

    render(wrap(<QueryEditorPage />));

    await findAnalyzeButton();
    fireEvent.change(screen.getByLabelText('sql-editor'), {
      target: { value: 'select 1' },
    });

    await act(async () => {
      fireEvent.click(await findAnalyzeButton());
    });
    await waitFor(() => expect(findSubmitButton()).not.toBeDisabled());

    await act(async () => {
      fireEvent.click(findSubmitButton());
    });

    await waitFor(() => {
      expect(submitQueryMock).toHaveBeenCalled();
    });
    expect(navigateMock).toHaveBeenCalledWith('/queries/qr-99');
  });

  it('hides Analyze and allows Submit directly for datasources without AI', async () => {
    const aiOffDs: Datasource = {
      ...baseDatasource,
      id: 'ds-ai-off',
      ai_analysis_enabled: false,
      ai_config_id: null,
    };
    listDatasourcesMock.mockResolvedValue(page([aiOffDs]));

    render(wrap(<QueryEditorPage />));

    // Wait for datasources to load (Submit button is the canonical signal)
    await screen.findByRole('button', { name: /Submit for review/i });
    expect(screen.queryByRole('button', { name: /Analyze/i })).toBeNull();

    fireEvent.change(screen.getByLabelText('sql-editor'), {
      target: { value: 'select 1' },
    });

    expect(findSubmitButton()).not.toBeDisabled();
  });

  it('applies an optimization suggestion into the editor and submits as AI_SUGGESTION', async () => {
    listDatasourcesMock.mockResolvedValue(page([baseDatasource]));
    analyzeOnlyMock.mockResolvedValue(analysisWithOptimization);
    submitQueryMock.mockResolvedValue({
      id: 'qr-100',
      status: 'PENDING_AI',
      ai_analysis: null,
      review_plan: null,
      estimated_review_completion: null,
    });

    render(wrap(<QueryEditorPage />));

    await findAnalyzeButton();
    const editor = screen.getByLabelText('sql-editor');
    fireEvent.change(editor, { target: { value: 'select * from users where email = $1' } });

    await act(async () => {
      fireEvent.click(await findAnalyzeButton());
    });
    await waitFor(() => expect(findSubmitButton()).not.toBeDisabled());

    // Expand the optimization card, then apply it.
    fireEvent.click(screen.getByText('Add index on users(email)'));
    await act(async () => {
      fireEvent.click(await screen.findByRole('button', { name: /Apply as draft/i }));
    });

    // Editor is pre-filled with the suggestion; submit re-gates until re-analysis.
    expect((editor as HTMLTextAreaElement).value).toBe(INDEX_DDL);
    await waitFor(() => expect(findSubmitButton()).toBeDisabled());
    // The analysis is kept on screen (marked stale) so the user can still see the risks and the
    // remaining suggestions to work on them — it is NOT wiped.
    expect(screen.getByText('Add index on users(email)')).toBeInTheDocument();
    expect(screen.getByText('stale')).toBeInTheDocument();

    // Re-analyze the applied draft, then submit.
    await act(async () => {
      fireEvent.click(await findAnalyzeButton());
    });
    await waitFor(() => expect(findSubmitButton()).not.toBeDisabled());
    await act(async () => {
      fireEvent.click(findSubmitButton());
    });

    await waitFor(() => expect(submitQueryMock).toHaveBeenCalled());
    expect(submitQueryMock).toHaveBeenCalledWith(
      expect.objectContaining({ sql: INDEX_DDL, submission_reason: 'AI_SUGGESTION' }),
    );
  });

  it('submits a history suggestion as HISTORY_SUGGESTION, not AI_SUGGESTION', async () => {
    listDatasourcesMock.mockResolvedValue(page([baseDatasource]));
    analyzeOnlyMock.mockResolvedValue(analysisWithOptimization);
    submitQueryMock.mockResolvedValue({
      id: 'qr-776',
      status: 'PENDING_AI',
      ai_analysis: null,
      review_plan: null,
      estimated_review_completion: null,
    });

    render(wrap(<QueryEditorPage />));

    await findAnalyzeButton();
    const editor = screen.getByLabelText('sql-editor');

    // Open the suggestions rail and apply the mined draft.
    fireEvent.click(within(screen.getByLabelText('Insight panel')).getByText('Suggestions'));
    await act(async () => {
      fireEvent.click(await screen.findByRole('button', { name: /Apply as draft/i }));
    });
    expect((editor as HTMLTextAreaElement).value).toBe(HISTORY_SUGGESTION_SQL);

    // Still gated on a fresh analysis — provenance grants a suggestion nothing.
    await waitFor(() => expect(findSubmitButton()).toBeDisabled());
    await act(async () => {
      fireEvent.click(await findAnalyzeButton());
    });
    await waitFor(() => expect(findSubmitButton()).not.toBeDisabled());
    await act(async () => {
      fireEvent.click(findSubmitButton());
    });

    await waitFor(() => expect(submitQueryMock).toHaveBeenCalled());
    expect(submitQueryMock).toHaveBeenCalledWith(
      expect.objectContaining({
        sql: HISTORY_SUGGESTION_SQL,
        submission_reason: 'HISTORY_SUGGESTION',
      }),
    );
  });

  it('resets the AI_SUGGESTION flag to USER_SUBMITTED after a manual edit', async () => {
    listDatasourcesMock.mockResolvedValue(page([baseDatasource]));
    analyzeOnlyMock.mockResolvedValue(analysisWithOptimization);
    submitQueryMock.mockResolvedValue({
      id: 'qr-101',
      status: 'PENDING_AI',
      ai_analysis: null,
      review_plan: null,
      estimated_review_completion: null,
    });

    render(wrap(<QueryEditorPage />));

    await findAnalyzeButton();
    const editor = screen.getByLabelText('sql-editor');
    fireEvent.change(editor, { target: { value: 'select 1' } });
    await act(async () => {
      fireEvent.click(await findAnalyzeButton());
    });
    await waitFor(() => expect(findSubmitButton()).not.toBeDisabled());

    fireEvent.click(screen.getByText('Add index on users(email)'));
    await act(async () => {
      fireEvent.click(await screen.findByRole('button', { name: /Apply as draft/i }));
    });

    // A manual edit after applying clears the AI origin.
    fireEvent.change(editor, { target: { value: INDEX_DDL + ' -- tweaked' } });
    await act(async () => {
      fireEvent.click(await findAnalyzeButton());
    });
    await waitFor(() => expect(findSubmitButton()).not.toBeDisabled());
    await act(async () => {
      fireEvent.click(findSubmitButton());
    });

    await waitFor(() => expect(submitQueryMock).toHaveBeenCalled());
    expect(submitQueryMock).toHaveBeenCalledWith(
      expect.objectContaining({ submission_reason: 'USER_SUBMITTED' }),
    );
  });

  it('treats ai_config_id=null as "AI not supported" even when ai_analysis_enabled=true', async () => {
    const unconfiguredDs: Datasource = {
      ...baseDatasource,
      id: 'ds-ai-no-config',
      ai_analysis_enabled: true,
      ai_config_id: null,
    };
    listDatasourcesMock.mockResolvedValue(page([unconfiguredDs]));

    render(wrap(<QueryEditorPage />));

    await screen.findByRole('button', { name: /Submit for review/i });
    expect(screen.queryByRole('button', { name: /Analyze/i })).toBeNull();

    fireEvent.change(screen.getByLabelText('sql-editor'), {
      target: { value: 'select 1' },
    });
    expect(findSubmitButton()).not.toBeDisabled();
  });

  it('keeps Submit enabled on a blocking SQL review finding and explains it in the tooltip (#865)', async () => {
    const aiOffDs: Datasource = {
      ...baseDatasource,
      id: 'ds-ai-off',
      ai_analysis_enabled: false,
      ai_config_id: null,
    };
    listDatasourcesMock.mockResolvedValue(page([aiOffDs]));
    evaluateSqlReviewMock.mockResolvedValue({
      applicable: true,
      findings: [
        { rule_id: 'select_star', severity: 'BLOCK', statement_index: 0, line_number: 1, message: 'Star' },
        { rule_id: 'missing_limit_on_select', severity: 'WARN', statement_index: 0, line_number: 1, message: 'Limit' },
      ],
    });

    render(wrap(<QueryEditorPage />));
    await screen.findByRole('button', { name: /Submit for review/i });

    fireEvent.change(screen.getByLabelText('sql-editor'), {
      target: { value: 'select * from users' },
    });

    // The finding appears without pressing any button (after the 400 ms typing pause) …
    const count = await screen.findByTestId('sql-review-blocking-count', {}, { timeout: 3_000 });
    expect(count).toHaveTextContent('1 blocking');
    // … and blocking never disables submission — it escalates to a human.
    const submit = findSubmitButton();
    expect(submit).not.toBeDisabled();
    fireEvent.mouseOver(submit);
    expect(
      await screen.findByText('1 blocking rule finding — this query will require human approval.'),
    ).toBeInTheDocument();
  });
});

describe('QueryEditorPage — drafts, shortcuts and states', () => {
  const aiOffDs: Datasource = {
    ...baseDatasource,
    id: 'ds-ai-off',
    ai_analysis_enabled: false,
    ai_config_id: null,
  };

  beforeEach(async () => {
    listDatasourcesMock.mockReset();
    analyzeOnlyMock.mockReset();
    submitQueryMock.mockReset();
    navigateMock.mockReset();
    evaluateSqlReviewMock.mockReset();
    evaluateSqlReviewMock.mockResolvedValue({ applicable: true, findings: [] });
    sessionStorage.clear();
    const { useAuthStore } = await import('@/store/authStore');
    useAuthStore.setState({
      user: {
        id: 'u-editor',
        email: 'editor@example.com',
        display_name: 'Ed',
        role: 'ANALYST',
        role_id: null,
        permissions: ['QUERY_SUBMIT_SELECT', 'QUERY_SUBMIT_DML'],
        auth_provider: 'LOCAL',
        totp_enabled: false,
        platform_admin: false,
        preferred_language: 'en',
      },
      accessToken: 'token',
    });
  });

  it('keeps the draft while typing and clears it after a successful submit', async () => {
    listDatasourcesMock.mockResolvedValue(page([aiOffDs]));
    submitQueryMock.mockResolvedValue({ id: 'q-1' });
    render(wrap(<QueryEditorPage />));
    await screen.findByRole('button', { name: /Submit for review/i });

    fireEvent.change(screen.getByLabelText('sql-editor'), { target: { value: 'select 42' } });
    expect(JSON.parse(sessionStorage.getItem(TABS_KEY) as string)).toMatchObject({
      version: 1,
      tabs: [{ datasourceId: 'ds-ai-off', sql: 'select 42' }],
    });
    // SQL can carry literal data, so none of it outlives the browser tab.
    expect(JSON.stringify({ ...localStorage })).not.toContain('select 42');

    fireEvent.keyDown(window, { key: 'Enter', ctrlKey: true });
    await waitFor(() => expect(submitQueryMock).toHaveBeenCalled());
    await waitFor(() => expect(navigateMock).toHaveBeenCalledWith('/queries/q-1'));
    expect(recordUseMock).toHaveBeenCalledExactlyOnceWith('ds-ai-off');
    expect(sessionStorage.getItem(TABS_KEY)).toBeNull();
    // Closed in storage only, so the editor does not go blank before the page is left.
    expect(screen.getByLabelText('sql-editor')).toHaveValue('select 42');
  });

  it('restores the kept tabs, says how many held a query, and closes the notice', async () => {
    keepTabs(
      { title: 'Orders', datasourceId: 'ds-ai-off', sql: 'select kept', justification: 'because' },
      { sql: 'select other' },
      {},
    );
    listDatasourcesMock.mockResolvedValue(page([baseDatasource, aiOffDs]));
    render(wrap(<QueryEditorPage />));

    const notice = await screen.findByText('2 queries restored from your last visit.');
    expect(tabNames()).toEqual(['Orders', 'Query 2', 'Query 3']);
    expect(screen.getByLabelText('sql-editor')).toHaveValue('select kept');
    // The tab's datasource (no AI) was restored too, so there is no Analyze button.
    expect(screen.queryByRole('button', { name: /Analyze/i })).toBeNull();

    const alert = notice.closest<HTMLElement>('[role="alert"]') ?? notice.parentElement!.parentElement!;
    fireEvent.click(within(alert).getByRole('button', { name: 'Close' }));
    await waitFor(() => expect(screen.queryByText(/restored from your last visit/)).toBeNull());
    expect(screen.getByLabelText('sql-editor')).toHaveValue('select kept');
  });

  it('restores the draft of the previous build and removes its key (#1497)', async () => {
    sessionStorage.setItem(
      'af-editor-draft:u-editor',
      JSON.stringify({ datasourceId: 'ds-ai-off', sql: 'select old', justification: 'because' }),
    );
    listDatasourcesMock.mockResolvedValue(page([baseDatasource, aiOffDs]));
    render(wrap(<QueryEditorPage />));

    expect(await screen.findByText('1 query restored from your last visit.')).toBeInTheDocument();
    expect(screen.getByLabelText('sql-editor')).toHaveValue('select old');
    expect(screen.queryByRole('button', { name: /Analyze/i })).toBeNull();
    expect(sessionStorage.getItem('af-editor-draft:u-editor')).toBeNull();
    expect(sessionStorage.getItem(TABS_KEY)).toContain('select old');
  });

  it('clears the draft after a break-glass run', async () => {
    listDatasourcesMock.mockResolvedValue(page([aiOffDs]));
    breakGlassEligibilityMock.mockResolvedValue({
      eligible_datasources: [{ datasource_id: 'ds-ai-off', datasource_name: 'Production' }],
    });
    breakGlassSubmitMock.mockResolvedValue({ id: 'q-bg' });
    keepTabs({ datasourceId: 'ds-ai-off', sql: 'select 911', justification: '' });
    render(wrap(<QueryEditorPage />));

    fireEvent.click(await screen.findByTestId('break-glass-button'));
    const confirm = await screen.findByTestId('break-glass-confirm');
    fireEvent.change(screen.getByTestId('break-glass-justification'), { target: { value: 'outage' } });
    fireEvent.click(confirm);

    await waitFor(() => expect(navigateMock).toHaveBeenCalledWith('/queries/q-bg'));
    expect(breakGlassSubmitMock).toHaveBeenCalledWith({
      datasource_id: 'ds-ai-off',
      sql: 'select 911',
      justification: 'outage',
    });
    expect(recordUseMock).toHaveBeenCalledExactlyOnceWith('ds-ai-off');
    expect(sessionStorage.getItem(TABS_KEY)).toBeNull();
  });

  it('falls back to the first datasource when the remembered one is gone', async () => {
    keepTabs({ datasourceId: 'deleted', sql: 'select 1', justification: '' });
    listDatasourcesMock.mockResolvedValue(page([baseDatasource]));
    render(wrap(<QueryEditorPage />));
    expect(await findAnalyzeButton()).toBeInTheDocument();
  });

  it('does not submit from the shortcut while Submit is gated, and says why inline', async () => {
    listDatasourcesMock.mockResolvedValue(page([baseDatasource]));
    analyzeOnlyMock.mockResolvedValue(sampleAnalysis);
    render(wrap(<QueryEditorPage />));
    await findAnalyzeButton();
    fireEvent.change(screen.getByLabelText('sql-editor'), { target: { value: 'select 1' } });

    expect(document.querySelector('.af-editor-submit-hint')).toHaveTextContent(/analy/i);
    // fireEvent returns false once the default is prevented: the gated chord is still taken, or
    // CodeMirror's own Mod-Enter would add a blank line to the statement (#1478).
    expect(fireEvent.keyDown(window, { key: 'Enter', metaKey: true })).toBe(false);
    expect(submitQueryMock).not.toHaveBeenCalled();

    fireEvent.keyDown(window, { key: 'Enter', metaKey: true, shiftKey: true });
    await waitFor(() => expect(analyzeOnlyMock).toHaveBeenCalled());
    // SqlEditor binds the formatter itself, so the registry only lists it.
    expect(fireEvent.keyDown(window, { key: 'f', ctrlKey: true, shiftKey: true })).toBe(true);
    // Plain Enter and other keys are left alone.
    fireEvent.keyDown(window, { key: 'Enter' });
    fireEvent.keyDown(window, { key: 'x', metaKey: true });
    expect(submitQueryMock).not.toHaveBeenCalled();
  });

  it.each([
    ['with AI', baseDatasource, ['editor-analyze', 'editor-submit', 'editor-sql', 'editor-justification', 'editor-rail']],
    ['without AI', aiOffDs, ['editor-submit', 'editor-sql', 'editor-justification', 'editor-rail']],
  ])('marks what the tour points at on a datasource %s (#1472)', async (_case, ds, anchors) => {
    listDatasourcesMock.mockResolvedValue(page([ds]));
    const { container } = render(wrap(<QueryEditorPage />));
    await screen.findByLabelText('sql-editor');
    // The schema column is a stub here; `SchemaTree.test.tsx` has its anchor.
    const found = [...container.querySelectorAll('[data-tour]')].map((el) => el.getAttribute('data-tour'));
    expect(found).toEqual(anchors);
    expect(container.querySelector('button[data-tour="editor-submit"]')).toHaveTextContent(/Submit for review/);
  });

  it('points a user with no datasource at the access request form', async () => {
    listDatasourcesMock.mockResolvedValue(page([]));
    render(wrap(<QueryEditorPage />));
    expect(await screen.findByText('No datasource to query')).toBeInTheDocument();
    expect(document.querySelector('[data-tour]')).toBeNull();
    expect(screen.getByText(/You do not have access to any datasource yet/)).toBeInTheDocument();
    expect(screen.queryByText(/add one to get started/)).not.toBeInTheDocument();

    fireEvent.click(screen.getByRole('button', { name: 'Request access' }));
    expect(navigateMock).toHaveBeenCalledWith('/access-requests');
  });

  it('offers no access request when the organization switched Request access off', async () => {
    const { useAuthStore } = await import('@/store/authStore');
    const user = useAuthStore.getState().user;
    // A complete user of its own, so the test does not depend on what an earlier one left behind.
    useAuthStore.setState({ user: switchedOffAnalyst });
    try {
      listDatasourcesMock.mockResolvedValue(page([]));
      render(wrap(<QueryEditorPage />));
      expect(await screen.findByText('No datasource to query')).toBeInTheDocument();
      expect(screen.getByText(/Ask an administrator for access to start querying/)).toBeInTheDocument();
      expect(screen.queryByText(/Request access to one/)).not.toBeInTheDocument();
      expect(screen.queryByRole('button', { name: 'Request access' })).not.toBeInTheDocument();
    } finally {
      useAuthStore.setState({ user });
    }
  });

  it('points a user who can create datasources at the create wizard', async () => {
    const { useAuthStore } = await import('@/store/authStore');
    const user = useAuthStore.getState().user!;
    // The describe's beforeEach puts the analyst back before the next test.
    useAuthStore.setState({ user: { ...user, permissions: ['DATASOURCE_MANAGE'] } });
    listDatasourcesMock.mockResolvedValue(page([]));
    render(wrap(<QueryEditorPage />));

    expect(await screen.findByText(/add one to get started/)).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Request access' })).not.toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: 'Add datasource' }));
    expect(navigateMock).toHaveBeenCalledWith('/datasources/new');
  });

  it('does not claim the user has no datasource when the list failed to load', async () => {
    listDatasourcesMock.mockRejectedValueOnce(new Error('boom'));
    render(wrap(<QueryEditorPage />));

    expect(await screen.findByText('Failed to load datasources')).toBeInTheDocument();
    expect(screen.queryByText(/You do not have access to any datasource yet/)).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Request access' })).not.toBeInTheDocument();

    listDatasourcesMock.mockResolvedValue(page([aiOffDs]));
    fireEvent.click(screen.getByRole('button', { name: 'Retry' }));
    expect(await screen.findByLabelText('sql-editor')).toBeInTheDocument();
  });
});

describe('QueryEditorPage — refused submission (#1450)', () => {
  const ds: Datasource = {
    ...baseDatasource,
    id: 'ds-refused',
    ai_analysis_enabled: false,
    ai_config_id: null,
  };
  const other: Datasource = { ...ds, id: 'ds-other', name: 'Staging' };

  function refusal(overrides: Record<string, unknown> = {}): AxiosError {
    const response = {
      data: {
        title: 'Forbidden',
        status: 403,
        detail: 'Query references tables that are not in the allow-list: public.users',
        error: 'DATASOURCE_ACCESS_DENIED',
        reason: 'TABLE_NOT_ALLOWED',
        datasource_id: ds.id,
        capability: 'READ',
        objects: ['public.users'],
        requestable: true,
        ...overrides,
      },
      status: 403,
      statusText: '',
      headers: {},
      config: {} as never,
    } as AxiosResponse;
    return new AxiosError('Request failed', undefined, undefined, undefined, response);
  }

  async function submit(sql = 'SELECT * FROM public.users') {
    render(wrap(<QueryEditorPage />));
    const editor = await screen.findByLabelText('sql-editor');
    fireEvent.change(editor, { target: { value: sql } });
    fireEvent.click(findSubmitButton());
    return editor;
  }

  beforeEach(async () => {
    listDatasourcesMock.mockReset();
    submitQueryMock.mockReset();
    navigateMock.mockReset();
    evaluateSqlReviewMock.mockReset();
    evaluateSqlReviewMock.mockResolvedValue({ applicable: true, findings: [] });
    sessionStorage.clear();
    listDatasourcesMock.mockResolvedValue(page([ds, other]));
    // A plain analyst: no test before this one may leave its own permissions behind.
    const { useAuthStore } = await import('@/store/authStore');
    const user = useAuthStore.getState().user;
    if (user) useAuthStore.setState({ user: { ...user, permissions: ['QUERY_SUBMIT_SELECT'] } });
  });

  it('shows the refusal inline with one click to a prefilled request', async () => {
    submitQueryMock.mockRejectedValue(refusal());
    await submit();

    const alert = await screen.findByTestId('access-denied-alert');
    expect(alert).toHaveTextContent('not in the allow-list: public.users');
    fireEvent.click(within(alert).getByRole('button', { name: 'Request access' }));

    expect(navigateMock).toHaveBeenCalledWith(
      `/access-requests?datasource_id=${ds.id}&capabilities=read&tables=public.users&reason=denied`,
    );
    // Nothing the user typed travels in the link.
    expect(String(navigateMock.mock.calls[0]?.[0])).not.toMatch(/select/i);
    // A refused query is not a use of the datasource (#1499).
    expect(recordUseMock).not.toHaveBeenCalled();
  });

  it('asks for the missing capability without naming tables', async () => {
    submitQueryMock.mockRejectedValue(
      refusal({ reason: 'MISSING_CAPABILITY', capability: 'WRITE', objects: [] }),
    );
    await submit('DELETE FROM public.users');

    const alert = await screen.findByTestId('access-denied-alert');
    fireEvent.click(within(alert).getByRole('button', { name: 'Request access' }));
    expect(navigateMock).toHaveBeenCalledWith(
      `/access-requests?datasource_id=${ds.id}&capabilities=write&reason=denied`,
    );
  });

  it('offers no button when a request cannot cure the refusal', async () => {
    submitQueryMock.mockRejectedValue(refusal({ reason: 'TABLE_DENIED', requestable: false }));
    await submit();

    const alert = await screen.findByTestId('access-denied-alert');
    expect(alert).toHaveTextContent('Ask an administrator');
    expect(within(alert).queryByRole('button', { name: 'Request access' })).not.toBeInTheDocument();
  });

  it('sends the user to an administrator when Request access is switched off', async () => {
    const { useAuthStore } = await import('@/store/authStore');
    const user = useAuthStore.getState().user;
    // A complete user of its own, so the test does not depend on what an earlier one left behind.
    useAuthStore.setState({ user: switchedOffAnalyst });
    try {
      submitQueryMock.mockRejectedValue(refusal());
      await submit();

      const alert = await screen.findByTestId('access-denied-alert');
      expect(alert).toHaveTextContent('Ask an administrator for access.');
      // A request would cure this refusal; the organization just does not offer the form.
      expect(alert).not.toHaveTextContent('An access request cannot fix this');
      expect(within(alert).queryByRole('button', { name: 'Request access' })).not.toBeInTheDocument();
    } finally {
      useAuthStore.setState({ user });
    }
  });

  it('clears the notice when the statement changes', async () => {
    submitQueryMock.mockRejectedValue(refusal());
    const editor = await submit();
    await screen.findByTestId('access-denied-alert');

    fireEvent.change(editor, { target: { value: 'SELECT * FROM public.orders' } });
    expect(screen.queryByTestId('access-denied-alert')).not.toBeInTheDocument();
  });

  it('clears the notice when another datasource is picked, and brings it back with the first', async () => {
    submitQueryMock.mockRejectedValue(refusal());
    await submit();
    await screen.findByTestId('access-denied-alert');

    fireEvent.click(screen.getByRole('button', { name: `use ${other.id}` }));
    expect(screen.queryByTestId('access-denied-alert')).not.toBeInTheDocument();

    // Same statement, same datasource: the refusal is still the answer to it.
    fireEvent.click(screen.getByRole('button', { name: `use ${ds.id}` }));
    expect(screen.getByTestId('access-denied-alert')).toBeInTheDocument();
  });

  it('keeps any other submission error on screen until the statement changes (#1512)', async () => {
    submitQueryMock.mockRejectedValue(
      problemError('Failed to parse SQL', 422, { error: 'INVALID_SQL', traceId: 'trace-7' }),
    );
    // Before the notice appears, so that a timer of its own would be a fake one too.
    vi.useFakeTimers({ shouldAdvanceTime: true });
    onTestFinished(() => void vi.useRealTimers());
    const editor = await submit('SELEC 1');
    const notice = await screen.findByTestId('submit-error-notice');
    expect(notice).toHaveTextContent('Failed to parse SQL');
    expect(notice).toHaveTextContent('trace-7');
    expect(screen.queryByTestId('access-denied-alert')).not.toBeInTheDocument();
    // Said once: no toast beside the notice.
    expect(screen.getAllByText('Failed to parse SQL')).toHaveLength(1);

    act(() => vi.advanceTimersByTime(10_000));
    expect(screen.getByTestId('submit-error-notice')).toBeInTheDocument();
    fireEvent.change(editor, { target: { value: 'SELECT 1' } });
    expect(screen.queryByTestId('submit-error-notice')).not.toBeInTheDocument();
  });

  it('says it in a toast when the query was edited before the answer came', async () => {
    let fail = (_: Error) => {};
    submitQueryMock.mockReturnValue(new Promise((_, reject) => { fail = reject; }));
    const editor = await submit('SELECT 1');
    await waitFor(() => expect(submitQueryMock).toHaveBeenCalled());
    fireEvent.change(editor, { target: { value: 'SELECT 12' } });
    await act(async () => fail(problemError('Datasource is switched off')));

    expect(await screen.findByText('Datasource is switched off')).toBeInTheDocument();
    expect(screen.queryByTestId('submit-error-notice')).not.toBeInTheDocument();
  });

  it('clears the notice when the justification changes, which is part of what was sent', async () => {
    submitQueryMock.mockRejectedValue(problemError('A ticket number is required', 422));
    await submit('SELECT 1');
    await screen.findByTestId('submit-error-notice');
    fireEvent.change(screen.getByPlaceholderText('Why are you running this query?'), {
      target: { value: 'OPS-1' },
    });
    expect(screen.queryByTestId('submit-error-notice')).not.toBeInTheDocument();
  });

  it('can be dismissed, and sends the same query again after a lost connection', async () => {
    submitQueryMock.mockRejectedValue(networkError());
    await submit('SELECT 1');
    const notice = await screen.findByTestId('submit-error-notice');
    expect(notice).toHaveTextContent('Could not reach the AccessFlow server');
    fireEvent.click(within(notice).getByRole('button', { name: 'Retry' }));
    await waitFor(() => expect(submitQueryMock).toHaveBeenCalledTimes(2));

    const again = await screen.findByTestId('submit-error-notice');
    fireEvent.click(within(again).getByRole('button', { name: 'Close' }));
    await waitFor(() => expect(screen.queryByTestId('submit-error-notice')).not.toBeInTheDocument());
  });

  it('shows a break-glass failure in the dialog, which stays open', async () => {
    breakGlassEligibilityMock.mockResolvedValue({
      eligible_datasources: [{ datasource_id: ds.id, datasource_name: 'Production' }],
    });
    breakGlassSubmitMock.mockRejectedValue(problemError('Target refused the connection', 422));
    render(wrap(<QueryEditorPage />));
    fireEvent.change(await screen.findByLabelText('sql-editor'), { target: { value: 'select 911' } });
    fireEvent.click(await screen.findByTestId('break-glass-button'));
    fireEvent.change(await screen.findByTestId('break-glass-justification'), {
      target: { value: 'outage' },
    });
    fireEvent.click(screen.getByTestId('break-glass-confirm'));

    const dialog = screen.getByRole('dialog');
    expect(await within(dialog).findByTestId('break-glass-error-notice')).toHaveTextContent(
      'Target refused the connection',
    );
    expect(screen.getAllByText('Target refused the connection')).toHaveLength(1);

    fireEvent.click(within(dialog).getByRole('button', { name: 'Cancel' }));
    fireEvent.click(screen.getByTestId('break-glass-button'));
    expect(screen.queryByTestId('break-glass-error-notice')).not.toBeInTheDocument();
  });

  it('never shows a break-glass failure for another statement', async () => {
    breakGlassEligibilityMock.mockResolvedValue({
      eligible_datasources: [{ datasource_id: ds.id, datasource_name: 'Production' }],
    });
    let fail = (_: Error) => {};
    breakGlassSubmitMock.mockReset();
    breakGlassSubmitMock.mockReturnValue(new Promise((_, reject) => { fail = reject; }));
    render(wrap(<QueryEditorPage />));
    const editor = await screen.findByLabelText('sql-editor');
    fireEvent.change(editor, { target: { value: 'select 911' } });
    fireEvent.click(await screen.findByTestId('break-glass-button'));
    fireEvent.change(await screen.findByTestId('break-glass-justification'), {
      target: { value: 'outage' },
    });
    fireEvent.click(screen.getByTestId('break-glass-confirm'));
    await waitFor(() => expect(breakGlassSubmitMock).toHaveBeenCalled());
    fireEvent.click(within(screen.getByRole('dialog')).getByRole('button', { name: 'Cancel' }));
    await act(async () => fail(problemError('Target refused the connection', 422)));
    expect(await screen.findByText('Target refused the connection')).toBeInTheDocument();

    fireEvent.change(editor, { target: { value: 'select 912' } });
    fireEvent.click(screen.getByTestId('break-glass-button'));
    expect(screen.queryByTestId('break-glass-error-notice')).not.toBeInTheDocument();
  });
});

describe('QueryEditorPage — edit and resubmit (#1458)', () => {
  const first: Datasource = { ...baseDatasource, ai_analysis_enabled: false, ai_config_id: null };
  const target: Datasource = { ...first, id: 'ds-target', name: 'Ledger' };
  const original = {
    id: 'q-old',
    datasource: { id: 'ds-target', name: 'Ledger' },
    submitted_by: { id: 'u-editor', email: 'editor@example.com', display_name: 'Ed' },
    sql_text: 'select * from ledger',
    justification: 'ticket-42',
    status: 'REJECTED',
    recurring_parent_id: null,
    review_decisions: [
      {
        id: 'd-1',
        reviewer: { id: 'u-2', email: 'rev@example.com', display_name: 'Rita' },
        decision: 'REJECTED',
        comment: 'narrow the WHERE clause',
        stage: 1,
        decided_at: '2026-05-01T10:05:00Z',
      },
    ],
  } as unknown as QueryDetail;

  const LocationProbe = () => {
    const { search, state } = useLocation();
    return <output data-testid="location">{`${search}|${JSON.stringify(state)}`}</output>;
  };
  const expectConsumed = () =>
    waitFor(() => expect(screen.getByTestId('location')).toHaveTextContent('|null'));
  const newClient = () => new QueryClient({ defaultOptions: { queries: { staleTime: 30_000 } } });
  const open = (
    entry: string | { pathname: string; search?: string; state?: unknown },
    client = newClient(),
  ) =>
    render(
      <QueryClientProvider client={client}>
        <MemoryRouter initialEntries={[entry]}>
          <ConfigProvider theme={{ token: { motion: false } }}><App>
            <QueryEditorPage />
            <Link to="/editor">blank</Link>
            <Link to="/editor?resubmit=q-old">resubmit</Link>
            <Link to="/editor" state={{ datasourceId: 'ds-target' }}>on target</Link>
            <Link to="/editor" state={{ presetSql: 'select tpl' }}>template</Link>
            <LocationProbe />
          </App></ConfigProvider>
        </MemoryRouter>
      </QueryClientProvider>,
    );
  const sql = () => screen.findByLabelText('sql-editor');
  const submitted = async () => {
    fireEvent.click(findSubmitButton());
    await waitFor(() => expect(submitQueryMock).toHaveBeenCalled());
    return submitQueryMock.mock.calls[0]![0] as Record<string, unknown>;
  };

  beforeEach(async () => {
    listDatasourcesMock.mockReset().mockResolvedValue(page([first, target]));
    getQueryMock.mockReset().mockResolvedValue(original);
    submitQueryMock.mockReset().mockResolvedValue({ id: 'q-new' });
    navigateMock.mockReset();
    evaluateSqlReviewMock.mockReset().mockResolvedValue({ applicable: true, findings: [] });
    sessionStorage.clear();
    const { useAuthStore } = await import('@/store/authStore');
    useAuthStore.setState({
      user: { id: 'u-editor', permissions: ['QUERY_SUBMIT_SELECT'] } as never,
      accessToken: 'token',
    });
  });

  it('opens the query in a tab of its own beside a kept one, and links the new query to the old one', async () => {
    keepTabs({ datasourceId: first.id, sql: 'select kept', justification: 'draft' });
    open('/editor?resubmit=q-old');
    expect(await sql()).toHaveValue('select * from ledger');
    const banner = screen.getByTestId('resubmission-banner');
    expect(banner).toHaveTextContent('Rejected · Rita');
    expect(banner).toHaveTextContent('narrow the WHERE clause');
    expect(tabNames()).toEqual(['Query 1', 'Query 2']);
    expect(keptTabs().map((tab) => tab.sql)).toEqual(['select kept', 'select * from ledger']);

    fireEvent.change(await sql(), { target: { value: 'select id from ledger' } });
    expect(await submitted()).toMatchObject({
      datasource_id: 'ds-target',
      sql: 'select id from ledger',
      justification: 'ticket-42',
      resubmission_of: 'q-old',
      submission_reason: 'USER_SUBMITTED',
    });
  });

  it('reads the original again after the submission, as it now names its replacement', async () => {
    open('/editor?resubmit=q-old');
    await sql();
    expect(getQueryMock).toHaveBeenCalledOnce();
    await submitted();
    await waitFor(() => expect(getQueryMock).toHaveBeenCalledTimes(2));
  });

  it('drops the link, and only the link, when the banner is dismissed', async () => {
    open('/editor?resubmit=q-old');
    await sql();
    fireEvent.click(screen.getByLabelText('Remove the link to the original'));
    expect(screen.queryByTestId('resubmission-banner')).toBeNull();
    const input = await submitted();
    expect(input).toMatchObject({ sql: 'select * from ledger', justification: 'ticket-42' });
    expect(input).not.toHaveProperty('resubmission_of');
  });

  it('reads the query again when the cached copy is still in review (Cancel and edit)', async () => {
    const client = newClient();
    client.setQueryData(['queries', 'detail', 'q-old'], { ...original, status: 'PENDING_REVIEW' });
    getQueryMock.mockResolvedValue({ ...original, status: 'CANCELLED' });
    open('/editor?resubmit=q-old', client);
    expect(await sql()).toHaveValue('select * from ledger');
    expect(screen.getByTestId('resubmission-banner')).toHaveTextContent('Cancelled');
  });

  it('takes the parameter out of the address, and goes to the tab it opened when followed again', async () => {
    open('/editor?resubmit=q-old');
    fireEvent.change(await sql(), { target: { value: 'select narrowed' } });
    await expectConsumed();
    fireEvent.click(screen.getByTestId('editor-tab-add'));
    expect(screen.queryByTestId('resubmission-banner')).toBeNull();

    fireEvent.click(screen.getByText('resubmit'));
    await waitFor(async () => expect(await sql()).toHaveValue('select narrowed'));
    expect(screen.getByTestId('resubmission-banner')).toBeInTheDocument();
    expect(tabNames()).toHaveLength(2);
  });

  it('keeps the edits, the banner and the link over a reload', async () => {
    const first = open('/editor?resubmit=q-old');
    fireEvent.change(await sql(), { target: { value: 'select narrowed' } });
    first.unmount();

    open('/editor');
    expect(await sql()).toHaveValue('select narrowed');
    expect(await screen.findByTestId('resubmission-banner')).toHaveTextContent('Rejected · Rita');
    expect(await submitted()).toMatchObject({ resubmission_of: 'q-old' });
  });

  it('sends no link once the kept original can no longer be resubmitted', async () => {
    keepTabs({ datasourceId: 'ds-target', sql: 'select narrowed', resubmissionOf: 'q-old' });
    getQueryMock.mockRejectedValue(new Error('404'));
    open('/editor');
    expect(await sql()).toHaveValue('select narrowed');
    expect(await screen.findByTestId('resubmission-unavailable')).toBeInTheDocument();
    expect(await submitted()).not.toHaveProperty('resubmission_of');
  });

  it('says so when the original datasource is no longer available', async () => {
    listDatasourcesMock.mockResolvedValue(page([first]));
    open('/editor?resubmit=q-old');
    expect(await sql()).toHaveValue('select * from ledger');
    expect(screen.getByTestId('resubmission-banner')).toHaveTextContent(
      'The original datasource, Ledger, is no longer available to you',
    );
    expect(await submitted()).toMatchObject({ datasource_id: first.id });
  });

  it("shows the server's reason and an empty editor when the query cannot be read", async () => {
    getQueryMock.mockRejectedValue(
      new AxiosError('Request failed', undefined, undefined, undefined, {
        status: 404,
        data: { detail: 'Query request not found' },
      } as AxiosResponse),
    );
    open('/editor?resubmit=q-old');
    expect(await sql()).toHaveValue('');
    expect(screen.getByTestId('resubmission-unavailable')).toHaveTextContent(
      'Query request not found',
    );
    expect(getQueryMock).toHaveBeenCalledOnce();
  });

  it.each<[string, Partial<QueryDetail>]>([
    [
      "someone else's query",
      { submitted_by: { id: 'u-other', email: 'o@example.com', display_name: 'O' } },
    ],
    ['a query still in review', { status: 'PENDING_REVIEW' }],
    ['a run of a recurring series', { status: 'FAILED', recurring_parent_id: 'q-series' }],
  ])('fills nothing in for %s', async (_name, overrides) => {
    getQueryMock.mockResolvedValue({ ...original, ...overrides });
    open('/editor?resubmit=q-old');
    expect(await sql()).toHaveValue('');
    expect(screen.getByTestId('resubmission-unavailable')).toBeInTheDocument();
    expect(screen.queryByTestId('resubmission-banner')).toBeNull();
    fireEvent.change(await sql(), { target: { value: 'select 1' } });
    expect(await submitted()).not.toHaveProperty('resubmission_of');
  });

  it('keeps the text and the notice when the original is read again and fails', async () => {
    const client = newClient();
    open('/editor?resubmit=q-old', client);
    fireEvent.change(await sql(), { target: { value: 'select typed' } });
    getQueryMock.mockRejectedValue(new Error('Network Error'));
    await act(() => client.invalidateQueries({ queryKey: ['queries', 'detail', 'q-old'] }));
    expect(getQueryMock).toHaveBeenCalledTimes(2);
    expect(await sql()).toHaveValue('select typed');
    expect(screen.getByTestId('resubmission-banner')).toBeInTheDocument();
    expect(screen.queryByTestId('resubmission-unavailable')).toBeNull();
  });

  it('takes a query that arrives while it is open into a blank tab, else into a new one (#1479)', async () => {
    open('/editor');
    await sql();
    fireEvent.click(screen.getByText('on target'));
    // Consumed, so a reload or the way back does not open it once more.
    await expectConsumed();
    expect(tabNames()).toEqual(['Query 1']);
    fireEvent.change(await sql(), { target: { value: 'select typed' } });

    fireEvent.click(screen.getByText('template'));
    await waitFor(async () => expect(await sql()).toHaveValue('select tpl'));
    expect(tabNames()).toHaveLength(2);
    // A template that names no datasource stays on the selected one, not on the first.
    expect(keptTabs()).toMatchObject([
      { datasourceId: 'ds-target', sql: 'select typed' },
      { datasourceId: 'ds-target', sql: 'select tpl' },
    ]);

    // No preset: the editor stays as it is.
    fireEvent.click(screen.getByText('blank'));
    expect(await sql()).toHaveValue('select tpl');
    expect(tabNames()).toHaveLength(2);
  });

  it('drops the resubmission when the user follows a plain link while it is being read', async () => {
    let answer = (_: QueryDetail) => {};
    getQueryMock.mockReturnValue(new Promise((resolve) => { answer = resolve; }));
    open('/editor?resubmit=q-old');
    await waitFor(() => expect(getQueryMock).toHaveBeenCalled());
    fireEvent.click(screen.getByText('blank'));
    expect(await sql()).toHaveValue('');
    await act(async () => answer(original));
    expect(await sql()).toHaveValue('');
    expect(tabNames()).toHaveLength(1);
  });

  it('keeps a closed notice closed over a switch of tabs', async () => {
    getQueryMock.mockResolvedValue({ ...original, status: 'PENDING_REVIEW' });
    open('/editor?resubmit=q-old');
    const notice = await screen.findByTestId('resubmission-unavailable');
    fireEvent.click(within(notice).getByRole('button', { name: 'Close' }));
    fireEvent.click(screen.getByTestId('editor-tab-add'));
    goToTab('Query 1');
    expect(screen.queryByTestId('resubmission-unavailable')).toBeNull();
  });

  it('drops a lost link for good when its notice is closed', async () => {
    keepTabs({ datasourceId: 'ds-target', sql: 'select narrowed', resubmissionOf: 'q-old' });
    getQueryMock.mockRejectedValue(new Error('404'));
    open('/editor');
    const notice = await screen.findByTestId('resubmission-unavailable');
    fireEvent.click(within(notice).getByRole('button', { name: 'Close' }));
    await waitFor(() => expect(keptTabs()[0]).toMatchObject({ resubmissionOf: null }));
    expect(await sql()).toHaveValue('select narrowed');
  });

  it('warns about a lost datasource that is not the one of the original', async () => {
    keepTabs({ datasourceId: 'ds-gone', sql: 'select narrowed', resubmissionOf: 'q-old' });
    getDatasourceMock.mockReset().mockRejectedValue(new Error('404'));
    open('/editor');
    expect(await screen.findByTestId('resubmission-banner')).not.toHaveTextContent(
      'no longer available',
    );
    expect(
      screen.getByText(new RegExp(`not available to you, so ${first.name} is selected instead`)),
    ).toBeInTheDocument();
  });

  it('asks before a query takes the place of another when all tabs are in use', async () => {
    keepTabs(
      { datasourceId: 'ds-target', sql: 'select 1', justification: 'mine' },
      ...Array.from({ length: 9 }, (_, i) => ({ sql: `select ${i + 2}` })),
    );
    open('/editor');
    await sql();
    const ask = async () => {
      fireEvent.click(screen.getByText('template'));
      return screen.findByRole('dialog');
    };

    let dialog = await ask();
    expect(dialog).toHaveTextContent('Replace the query in this tab?');
    fireEvent.click(within(dialog).getByRole('button', { name: 'Cancel' }));
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
    expect(await sql()).toHaveValue('select 1');
    await expectConsumed();

    dialog = await ask();
    fireEvent.click(within(dialog).getByRole('button', { name: 'Replace' }));
    await waitFor(async () => expect(await sql()).toHaveValue('select tpl'));
    expect(keptTabs()).toHaveLength(10);
    expect(keptTabs()[0]).toMatchObject({
      datasourceId: 'ds-target',
      sql: 'select tpl',
      justification: '',
    });
  });

  it('opens a template that names no datasource on the one of the kept tab', async () => {
    keepTabs({ datasourceId: 'ds-target', sql: 'select kept' });
    open({ pathname: '/editor', state: { presetSql: 'select tpl' } });
    expect(await sql()).toHaveValue('select tpl');
    expect(await submitted()).toMatchObject({ datasource_id: 'ds-target', sql: 'select tpl' });
  });

  it.each([
    ['cannot be read', () => getDatasourceMock.mockRejectedValue(new Error('404'))],
    ['is inactive', () => getDatasourceMock.mockResolvedValue({ ...target, active: false })],
  ])('says so when the preset datasource %s', async (_case, arrange) => {
    listDatasourcesMock.mockResolvedValue(page([first]));
    getDatasourceMock.mockReset();
    arrange();
    open({ pathname: '/editor', state: { presetSql: 'select 1', datasourceId: 'ds-target' } });
    expect(await sql()).toHaveValue('select 1');
    expect(
      screen.getByText(new RegExp(`not available to you, so ${first.name} is selected instead`)),
    ).toBeInTheDocument();
  });

  it('reads a preset datasource the first page does not list, instead of using another', async () => {
    listDatasourcesMock.mockResolvedValue(page([first]));
    getDatasourceMock.mockReset().mockResolvedValue(target);
    open({ pathname: '/editor', state: { presetSql: 'select 1', datasourceId: 'ds-target' } });
    expect(await sql()).toHaveValue('select 1');
    expect(getDatasourceMock.mock.calls[0]![0]).toBe('ds-target');
    expect(await submitted()).toMatchObject({ datasource_id: 'ds-target' });
  });

  it('leaves the Duplicate preset as it was', async () => {
    open({
      pathname: '/editor',
      state: { presetSql: 'select dup', datasourceId: 'ds-target' },
    });
    expect(await sql()).toHaveValue('select dup');
    expect(getQueryMock).not.toHaveBeenCalled();
    const input = await submitted();
    expect(input).toMatchObject({ datasource_id: 'ds-target', sql: 'select dup' });
    expect(input).not.toHaveProperty('resubmission_of');
  });
});

describe('QueryEditorPage — tabs (#1498)', () => {
  const noAi: Datasource = {
    ...baseDatasource,
    id: 'ds-plain',
    name: 'Ledger',
    ai_analysis_enabled: false,
    ai_config_id: null,
  };
  const sql = () => screen.getByLabelText('sql-editor');
  const reason = () => screen.getByPlaceholderText('Why are you running this query?');
  const open = async () => {
    const view = render(wrap(<QueryEditorPage />));
    await screen.findByLabelText('sql-editor');
    return view;
  };
  const deferred = <T,>() => {
    let resolve!: (value: T) => void;
    const promise = new Promise<T>((done) => { resolve = done; });
    return { promise, resolve };
  };

  beforeEach(async () => {
    listDatasourcesMock.mockReset().mockResolvedValue(page([baseDatasource, noAi]));
    analyzeOnlyMock.mockReset().mockResolvedValue(sampleAnalysis);
    submitQueryMock.mockReset().mockResolvedValue({ id: 'q-new' });
    evaluateSqlReviewMock.mockReset().mockResolvedValue({ applicable: true, findings: [] });
    navigateMock.mockReset();
    sessionStorage.clear();
    const { useAuthStore } = await import('@/store/authStore');
    useAuthStore.setState({
      user: { id: 'u-editor', permissions: ['QUERY_SUBMIT_SELECT'] } as never,
      accessToken: 'token',
    });
  });

  it('keeps datasource, statement and justification per tab, over a reload too', async () => {
    const view = await open();
    fireEvent.change(sql(), { target: { value: 'select a' } });
    fireEvent.change(reason(), { target: { value: 'for a' } });
    fireEvent.click(screen.getByTestId('editor-tab-add'));
    expect(sql()).toHaveValue('');
    expect(reason()).toHaveValue('');
    fireEvent.click(screen.getByRole('button', { name: 'use ds-plain' }));
    fireEvent.change(sql(), { target: { value: 'select b' } });

    goToTab('Query 1');
    expect(sql()).toHaveValue('select a');
    expect(reason()).toHaveValue('for a');
    expect(screen.getByRole('button', { name: /Analyze/i })).toBeInTheDocument();
    expect(screen.getByRole('tabpanel')).toHaveAccessibleName(/Query 1/);

    view.unmount();
    await open();
    expect(screen.getByRole('tab', { selected: true })).toHaveTextContent('Query 1');
    goToTab('Query 2');
    expect(sql()).toHaveValue('select b');
    expect(screen.queryByRole('button', { name: /Analyze/i })).toBeNull();
    expect(JSON.stringify({ ...localStorage })).not.toContain('select b');
  });

  it('opens a new tab on the datasource of the current one', async () => {
    await open();
    fireEvent.click(screen.getByRole('button', { name: 'use ds-plain' }));
    fireEvent.click(screen.getByTestId('editor-tab-add'));
    expect(screen.queryByRole('button', { name: /Analyze/i })).toBeNull();
  });

  it('closes the last tab into an empty one on the same datasource', async () => {
    keepTabs({ datasourceId: 'ds-plain', sql: 'select a' });
    await open();
    fireEvent.click(screen.getByRole('button', { name: 'Close Query 1' }));
    fireEvent.click(
      within(await screen.findByRole('dialog')).getByRole('button', { name: 'Close tab' }),
    );
    await waitFor(() => expect(sql()).toHaveValue(''));
    expect(tabNames()).toEqual(['Query 1']);
    expect(screen.queryByRole('button', { name: /Analyze/i })).toBeNull();
    expect(sessionStorage.getItem(TABS_KEY)).toBeNull();
  });

  it('keeps an analysis per tab, without a second call, and stores none', async () => {
    await open();
    fireEvent.change(sql(), { target: { value: 'select a' } });
    fireEvent.click(await findAnalyzeButton());
    await waitFor(() => expect(findSubmitButton()).toBeEnabled());
    fireEvent.click(screen.getByTestId('editor-tab-add'));
    fireEvent.change(sql(), { target: { value: 'select b' } });
    expect(screen.queryByText('Looks fine.')).toBeNull();
    expect(findSubmitButton()).toBeDisabled();

    goToTab('Query 1');
    expect(screen.getByText('Looks fine.')).toBeInTheDocument();
    expect(findSubmitButton()).toBeEnabled();
    expect(analyzeOnlyMock).toHaveBeenCalledOnce();
    expect(JSON.stringify({ ...sessionStorage })).not.toContain('Looks fine.');
  });

  it('gives an analysis that ends after the switch to the tab that asked for it', async () => {
    const answer = deferred<AiAnalysis>();
    analyzeOnlyMock.mockReturnValue(answer.promise);
    await open();
    fireEvent.change(sql(), { target: { value: 'select a' } });
    fireEvent.click(await findAnalyzeButton());
    await waitFor(() => expect(analyzeOnlyMock).toHaveBeenCalled());
    fireEvent.click(screen.getByTestId('editor-tab-add'));
    fireEvent.change(sql(), { target: { value: 'select b' } });
    await act(async () => answer.resolve(sampleAnalysis));
    expect(screen.queryByText('Looks fine.')).toBeNull();

    goToTab('Query 1');
    expect(await screen.findByText('Looks fine.')).toBeInTheDocument();
    expect(findSubmitButton()).toBeEnabled();
    expect(analyzeOnlyMock).toHaveBeenCalledOnce();
  });

  it('submits the active tab and closes only that one', async () => {
    keepTabs({ datasourceId: 'ds-plain', sql: 'select a' }, { datasourceId: 'ds-plain', sql: 'select b' });
    await open();
    fireEvent.keyDown(window, { key: 'Enter', ctrlKey: true });
    await waitFor(() => expect(navigateMock).toHaveBeenCalledWith('/queries/q-new'));
    expect(submitQueryMock).toHaveBeenCalledOnce();
    expect(submitQueryMock.mock.calls[0]![0]).toMatchObject({ sql: 'select a' });
    expect(keptTabs().map((tab) => tab.sql)).toEqual(['select b']);
  });

  it('cannot send a query twice, and closes its tab without leaving the one in use', async () => {
    const answer = deferred<{ id: string }>();
    submitQueryMock.mockReturnValue(answer.promise);
    keepTabs({ datasourceId: 'ds-plain', sql: 'select a' }, { datasourceId: 'ds-plain', sql: 'select b' });
    await open();
    fireEvent.click(findSubmitButton());
    await waitFor(() => expect(submitQueryMock).toHaveBeenCalled());
    goToTab('Query 2');
    expect(findSubmitButton()).toBeEnabled();
    goToTab('Query 1');
    expect(screen.getByRole('button', { name: /Submitting/i })).toBeDisabled();
    fireEvent.keyDown(window, { key: 'Enter', ctrlKey: true });
    goToTab('Query 2');
    fireEvent.change(sql(), { target: { value: 'select b2' } });

    await act(async () => answer.resolve({ id: 'q-late' }));
    await waitFor(() => expect(tabNames()).toEqual(['Query 1']));
    expect(sql()).toHaveValue('select b2');
    expect(submitQueryMock).toHaveBeenCalledOnce();
    expect(navigateMock).not.toHaveBeenCalled();
    expect(keptTabs().map((tab) => tab.sql)).toEqual(['select b2']);
  });

  it('closes a submitted tab on the page the user came back to, and is not sent again there', async () => {
    const answer = deferred<{ id: string }>();
    submitQueryMock.mockReturnValue(answer.promise);
    keepTabs({ datasourceId: 'ds-plain', sql: 'select a' }, { datasourceId: 'ds-plain', sql: 'select b' });
    const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
    const first = render(wrap(<QueryEditorPage />, client));
    await screen.findByLabelText('sql-editor');
    fireEvent.click(findSubmitButton());
    await waitFor(() => expect(submitQueryMock).toHaveBeenCalled());
    first.unmount();

    render(wrap(<QueryEditorPage />, client));
    await screen.findByLabelText('sql-editor');
    expect(screen.getByRole('button', { name: /Submitting/i })).toBeDisabled();
    goToTab('Query 2');
    await act(async () => answer.resolve({ id: 'q-late' }));
    await waitFor(() => expect(tabNames()).toEqual(['Query 1']));
    fireEvent.change(sql(), { target: { value: 'select b2' } });
    expect(keptTabs().map((tab) => tab.sql)).toEqual(['select b2']);
    expect(submitQueryMock).toHaveBeenCalledOnce();
    expect(navigateMock).not.toHaveBeenCalled();
  });

  it('does not pull the user back when the answer comes after they left the editor', async () => {
    const answer = deferred<{ id: string }>();
    submitQueryMock.mockReturnValue(answer.promise);
    keepTabs({ datasourceId: 'ds-plain', sql: 'select a' });
    const view = await open();
    fireEvent.click(findSubmitButton());
    await waitFor(() => expect(submitQueryMock).toHaveBeenCalled());
    view.unmount();
    await act(async () => answer.resolve({ id: 'q-late' }));
    await waitFor(() => expect(sessionStorage.getItem(TABS_KEY)).toBeNull());
    expect(navigateMock).not.toHaveBeenCalled();
  });

  it('records the datasource that was submitted, not the one picked meanwhile (#1499)', async () => {
    const answer = deferred<{ id: string }>();
    submitQueryMock.mockReturnValue(answer.promise);
    keepTabs({ datasourceId: 'ds-plain', sql: 'select a' });
    await open();
    fireEvent.click(findSubmitButton());
    await waitFor(() => expect(submitQueryMock).toHaveBeenCalled());
    fireEvent.click(screen.getByRole('button', { name: `use ${baseDatasource.id}` }));
    await waitFor(() => expect(keptTabs()[0]?.datasourceId).toBe(baseDatasource.id));

    await act(async () => answer.resolve({ id: 'q-late' }));
    await waitFor(() => expect(recordUseMock).toHaveBeenCalledExactlyOnceWith('ds-plain'));
  });

  it('tells a user who went on to another tab, and keeps the reason on the tab it is about (#1512)', async () => {
    let fail = (_: Error) => {};
    submitQueryMock.mockReturnValue(new Promise((_, reject) => { fail = reject; }));
    keepTabs({ datasourceId: 'ds-plain', sql: 'select a' }, { datasourceId: 'ds-plain', sql: 'select b' });
    await open();
    fireEvent.click(findSubmitButton());
    await waitFor(() => expect(submitQueryMock).toHaveBeenCalled());
    goToTab('Query 2');
    await act(async () => fail(problemError('Datasource is switched off')));

    expect(await screen.findByText('Datasource is switched off')).toBeInTheDocument();
    expect(screen.queryByTestId('submit-error-notice')).not.toBeInTheDocument();
    goToTab('Query 1');
    expect(screen.getByTestId('submit-error-notice')).toHaveTextContent('Datasource is switched off');
  });

  it('shows in the AI panel why an analysis failed, and when it can run again (#1512)', async () => {
    analyzeOnlyMock.mockRejectedValue(
      problemError('Too many AI requests', 429, { retryAfterSeconds: 30 }),
    );
    await open();
    fireEvent.change(sql(), { target: { value: 'select a' } });
    fireEvent.click(await findAnalyzeButton());
    const notice = await screen.findByTestId('analyze-error-notice');
    expect(notice).toHaveTextContent('Too many AI requests');
    expect(notice).toHaveTextContent(/Try again in \d+ s/);
    expect(within(notice).getByRole('button', { name: 'Retry' })).toBeDisabled();
    fireEvent.change(sql(), { target: { value: 'select b' } });
    expect(screen.queryByTestId('analyze-error-notice')).not.toBeInTheDocument();
  });

  it('can send a refused query again', async () => {
    submitQueryMock.mockRejectedValueOnce(new Error('boom'));
    keepTabs({ datasourceId: 'ds-plain', sql: 'select a' });
    await open();
    fireEvent.click(findSubmitButton());
    await waitFor(() => expect(submitQueryMock).toHaveBeenCalledOnce());
    await waitFor(() => expect(findSubmitButton()).toBeEnabled());
    fireEvent.click(findSubmitButton());
    await waitFor(() => expect(navigateMock).toHaveBeenCalledWith('/queries/q-new'));
  });

  it('remembers over a switch that a statement came from a suggestion', async () => {
    await open();
    fireEvent.click(screen.getByRole('button', { name: 'use ds-plain' }));
    fireEvent.click(within(screen.getByLabelText('Insight panel')).getByText('Suggestions'));
    fireEvent.click(await screen.findByRole('button', { name: /Apply as draft/i }));
    fireEvent.click(screen.getByTestId('editor-tab-add'));
    fireEvent.change(sql(), { target: { value: 'select b' } });
    goToTab('Query 1');
    fireEvent.click(findSubmitButton());
    await waitFor(() => expect(submitQueryMock).toHaveBeenCalled());
    expect(submitQueryMock.mock.calls[0]![0]).toMatchObject({
      sql: HISTORY_SUGGESTION_SQL,
      submission_reason: 'HISTORY_SUGGESTION',
    });
  });

  it('keeps the schedule of a tab to itself', async () => {
    keepTabs({ datasourceId: 'ds-plain', sql: 'select a' }, { datasourceId: 'ds-plain', sql: 'select b' });
    await open();
    const scheduled = () => document.querySelector<HTMLInputElement>('.ant-picker input')!;
    fireEvent.mouseDown(scheduled());
    fireEvent.focus(scheduled());
    fireEvent.change(scheduled(), { target: { value: '2099-01-02 03:04:00' } });
    fireEvent.keyDown(scheduled(), { key: 'Enter', code: 'Enter' });
    await waitFor(() => expect(scheduled().value).toContain('2099'));

    goToTab('Query 2');
    expect(scheduled().value).toBe('');
    fireEvent.click(findSubmitButton());
    await waitFor(() => expect(submitQueryMock).toHaveBeenCalled());
    expect(submitQueryMock.mock.calls[0]![0]).toMatchObject({ sql: 'select b', scheduled_for: null });
    goToTab('Query 1');
    expect(scheduled().value).toContain('2099');
  });
});
