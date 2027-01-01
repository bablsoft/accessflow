import { describe, expect, it, vi, beforeEach } from 'vitest';
import { act, renderHook, waitFor } from '@testing-library/react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { App } from 'antd';
import type { ReactNode } from 'react';
import type { Datasource, QueryTemplate } from '@/types/api';
import { problemError } from '@/mocks/problemError';
import '@/i18n';

const { analyzeOnlyMock, dryRunQueryMock, evaluateSqlReviewMock } = vi.hoisted(() => ({
  analyzeOnlyMock: vi.fn(),
  dryRunQueryMock: vi.fn(),
  evaluateSqlReviewMock: vi.fn(),
}));

vi.mock('@/api/queries', () => ({
  analyzeOnly: analyzeOnlyMock,
  dryRunQuery: dryRunQueryMock,
}));

vi.mock('@/api/sqlReview', async () => {
  const actual = await vi.importActual<typeof import('@/api/sqlReview')>('@/api/sqlReview');
  return { ...actual, evaluateSqlReview: evaluateSqlReviewMock };
});

const { EMPTY_AUTHORING_STATE, useQueryAuthoring } = await import('./useQueryAuthoring');
type SqlChangeSource = import('./useQueryAuthoring').SqlChangeSource;
type AuthoringState = import('./useQueryAuthoring').AuthoringState;

const baseDs: Datasource = {
  id: 'ds-1',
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

const mongoDs: Datasource = {
  ...baseDs,
  id: 'ds-mongo',
  db_type: 'MONGODB',
  text_to_sql_enabled: true,
};

function wrapper({ children }: { children: ReactNode }) {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  return (
    <QueryClientProvider client={client}>
      <App>{children}</App>
    </QueryClientProvider>
  );
}

function setup(ds: Datasource | null, initialSql = '') {
  const onSqlChange = vi.fn<(next: string, source: SqlChangeSource) => void>();
  const utils = renderHook(({ sql }) => useQueryAuthoring({ ds, sql, onSqlChange }), {
    initialProps: { sql: initialSql },
    wrapper,
  });
  return { ...utils, onSqlChange };
}

describe('useQueryAuthoring', () => {
  beforeEach(() => {
    analyzeOnlyMock.mockReset();
    dryRunQueryMock.mockReset();
    evaluateSqlReviewMock.mockReset();
    evaluateSqlReviewMock.mockResolvedValue({ applicable: true, findings: [] });
  });

  it('exposes the live SQL review state and evaluates the draft on a pause (#865)', async () => {
    evaluateSqlReviewMock.mockResolvedValue({
      applicable: true,
      findings: [
        { rule_id: 'select_star', severity: 'BLOCK', statement_index: 0, line_number: 1, message: 'Star' },
      ],
    });
    const { result } = setup(baseDs, 'select *');
    expect(result.current.sqlReview.supported).toBe(true);
    await waitFor(() => expect(result.current.sqlReview.findings).toHaveLength(1));
    expect(result.current.sqlReview.blockingCount).toBe(1);
    expect(evaluateSqlReviewMock).toHaveBeenCalledWith({ datasource_id: 'ds-1', sql: 'select *' });
  });

  it('keeps the SQL review surface off for engines the catalog does not cover', () => {
    const { result } = setup(mongoDs, 'db.users.find()');
    expect(result.current.sqlReview.supported).toBe(false);
    expect(evaluateSqlReviewMock).not.toHaveBeenCalled();
  });

  it('derives capability flags from the datasource', () => {
    const { result } = setup(baseDs, 'select 1');
    expect(result.current.aiSupported).toBe(true);
    expect(result.current.textToSqlSupported).toBe(false); // SQL engines have no text-to-SQL mode gate off
    expect(result.current.canFormat).toBe(true);
    expect(result.current.canAnalyze).toBe(true);

    const off = setup({ ...baseDs, ai_config_id: null }, 'select 1');
    expect(off.result.current.aiSupported).toBe(false);
    expect(off.result.current.canAnalyze).toBe(false);
  });

  it('runs analysis, reports freshness, and marks it stale when the SQL diverges', async () => {
    analyzeOnlyMock.mockResolvedValue({
      risk_level: 'LOW',
      risk_score: 10,
      summary: 'ok',
      issues: [],
    });
    const { result, rerender } = setup(baseDs, 'select 1');

    act(() => result.current.analyze());
    await waitFor(() => expect(result.current.hasFreshAnalysis).toBe(true));
    expect(analyzeOnlyMock).toHaveBeenCalledWith({ datasource_id: 'ds-1', sql: 'select 1' });
    expect(result.current.analysisStale).toBe(false);

    rerender({ sql: 'select 2' });
    expect(result.current.analysis).not.toBeNull(); // stays readable
    expect(result.current.analysisStale).toBe(true);
    expect(result.current.hasFreshAnalysis).toBe(false);
  });

  it('dry-runs the SQL, switches the rail to the plan panel, and tracks staleness', async () => {
    dryRunQueryMock.mockResolvedValue({ supported: true, engine_id: 'pg', duration_ms: 3 });
    const { result, rerender } = setup(baseDs, 'select 1');
    expect(result.current.rightPanel).toBe('ai');

    act(() => result.current.dryRun());
    expect(result.current.rightPanel).toBe('plan');
    await waitFor(() => expect(result.current.dryRunResult).not.toBeNull());
    expect(result.current.dryRunStale).toBe(false);

    rerender({ sql: 'select 2' });
    expect(result.current.dryRunStale).toBe(true);
  });

  it('applies a history suggestion with its own provenance source', () => {
    const { result, onSqlChange } = setup(baseDs, 'select 1');

    act(() => result.current.applyHistorySuggestion('select id from orders'));

    expect(onSqlChange).toHaveBeenCalledTimes(1);
    const [applied, source] = onSqlChange.mock.calls[0]!;
    expect(applied).toBe('select id from orders');
    // Distinct from 'ai_suggestion' so the audit trail can tell the two provenances apart (#776).
    expect(source).toBe('history_suggestion');
  });

  it('lets the rail switch to the suggestions panel', () => {
    const { result } = setup(baseDs, 'select 1');

    act(() => result.current.setRightPanel('suggestions'));

    expect(result.current.rightPanel).toBe('suggestions');
  });

  it('formats via the change funnel with the user source', () => {
    const { result, onSqlChange } = setup(baseDs, 'select id from users');
    act(() => result.current.format());
    expect(onSqlChange).toHaveBeenCalledTimes(1);
    const [formatted, source] = onSqlChange.mock.calls[0]!;
    expect(formatted).toContain('SELECT');
    expect(source).toBe('user');
  });

  it('tags applied suggestions and switches syntax to match the draft', () => {
    const { result, onSqlChange } = setup(mongoDs, '');
    expect(result.current.effectiveSyntax).toBe('shell');

    act(() => result.current.applySuggestion('{"find": "users"}'));
    expect(onSqlChange).toHaveBeenCalledWith('{"find": "users"}', 'ai_suggestion');
    expect(result.current.effectiveSyntax).toBe('json');
  });

  it('applies generated drafts, honouring only syntax hints valid for the engine', () => {
    const { result, onSqlChange } = setup(mongoDs, '');

    act(() => result.current.applyGenerated('db.users.find({})', 'shell'));
    expect(onSqlChange).toHaveBeenCalledWith('db.users.find({})', 'generated');
    expect(result.current.effectiveSyntax).toBe('shell');

    act(() => result.current.applyGenerated('whatever', 'cypher'));
    expect(result.current.effectiveSyntax).toBe('shell'); // invalid hint ignored
  });

  it('owns the template drawer/modal choreography and applies rendered templates', () => {
    const { result, onSqlChange } = setup(baseDs, '');
    act(() => result.current.openTemplates());
    expect(result.current.templatesOpen).toBe(true);
    act(() => result.current.openSaveTemplate());
    expect(result.current.saveTemplateOpen).toBe(true);
    act(() => result.current.closeSaveTemplate());
    expect(result.current.saveTemplateOpen).toBe(false);

    const template = { id: 'tpl-1' } as QueryTemplate;
    act(() => result.current.setPendingTemplate(template));
    expect(result.current.pendingTemplate).toBe(template);

    act(() => result.current.applyTemplate('select * from t'));
    expect(onSqlChange).toHaveBeenCalledWith('select * from t', 'template');
    expect(result.current.pendingTemplate).toBeNull();
    expect(result.current.templatesOpen).toBe(false);
  });

  it('keeps why a run failed for the SQL and datasource it was about, and brings its panel up', async () => {
    const error = problemError('AI is down', 503);
    analyzeOnlyMock.mockRejectedValue(error);
    dryRunQueryMock.mockRejectedValue(problemError('No plan', 422));
    const { result, rerender } = setup(baseDs, ' select 1 ');

    act(() => result.current.dryRun());
    await waitFor(() => expect(result.current.dryRunFailure).not.toBeNull());
    expect(result.current.rightPanel).toBe('plan');
    act(() => result.current.analyze());
    await waitFor(() => expect(result.current.analyzeFailure?.error).toBe(error));
    expect(result.current.rightPanel).toBe('ai');
    expect(result.current.analyzeFailure).toMatchObject({ sql: 'select 1', datasourceId: 'ds-1' });

    rerender({ sql: 'select 2' });
    expect(result.current.analyzeFailure).toBeNull();
    expect(result.current.dryRunFailure).toBeNull();
    rerender({ sql: 'select 1' });
    act(() => result.current.dismissAnalyzeFailure());
    act(() => result.current.dismissDryRunFailure());
    expect(result.current.analyzeFailure).toBeNull();
    expect(result.current.dryRunFailure).toBeNull();
  });

  it('says it in a toast, and leaves the rail alone, when the SQL changed during the run', async () => {
    let fail = (_: Error) => {};
    const pending = () => new Promise((_, reject) => { fail = reject; });
    analyzeOnlyMock.mockImplementation(pending);
    dryRunQueryMock.mockImplementation(pending);
    const error = vi.fn();
    vi.spyOn(App, 'useApp').mockReturnValue({ message: { error } } as never);
    try {
      const { result, rerender } = setup(baseDs, 'select 1');
      act(() => result.current.analyze());
      await waitFor(() => expect(analyzeOnlyMock).toHaveBeenCalledOnce());
      act(() => result.current.setRightPanel('suggestions'));
      rerender({ sql: 'select 2' });
      await act(async () => fail(problemError('AI is down', 503)));
      await waitFor(() => expect(error).toHaveBeenCalledExactlyOnceWith('AI is down'));
      expect(result.current.rightPanel).toBe('suggestions');

      act(() => result.current.dryRun());
      await waitFor(() => expect(dryRunQueryMock).toHaveBeenCalledOnce());
      act(() => result.current.setRightPanel('suggestions'));
      rerender({ sql: 'select 3' });
      await act(async () => fail(problemError('No plan', 422)));
      await waitFor(() => expect(error).toHaveBeenLastCalledWith('No plan'));
      expect(result.current.rightPanel).toBe('suggestions');
      expect(result.current.dryRunFailure).toBeNull();
    } finally {
      vi.restoreAllMocks();
    }
  });

  it('says it in a toast when the host is gone by the time a run fails', async () => {
    let fail = (_: Error) => {};
    analyzeOnlyMock.mockImplementation(() => new Promise((_, reject) => { fail = reject; }));
    const error = vi.fn();
    vi.spyOn(App, 'useApp').mockReturnValue({ message: { error } } as never);
    try {
      const first = setup(baseDs, 'select 1');
      act(() => first.result.current.analyze());
      await waitFor(() => expect(analyzeOnlyMock).toHaveBeenCalledOnce());
      await act(async () => fail(problemError('AI is down', 503)));
      await waitFor(() => expect(first.result.current.analyzeFailure).not.toBeNull());
      expect(error).not.toHaveBeenCalled();

      act(() => first.result.current.analyze());
      await waitFor(() => expect(analyzeOnlyMock).toHaveBeenCalledTimes(2));
      first.unmount();
      await act(async () => fail(problemError('AI is down', 503)));
      await waitFor(() => expect(error).toHaveBeenCalledExactlyOnceWith('AI is down'));
    } finally {
      vi.restoreAllMocks();
    }
  });

  it('clears a failed analysis on the next edit so the empty prompt returns', async () => {
    analyzeOnlyMock.mockRejectedValue(new Error('boom'));
    dryRunQueryMock.mockRejectedValue(new Error('boom'));
    const { result } = setup(baseDs, 'select 1');

    act(() => result.current.analyze());
    act(() => result.current.dryRun());
    await waitFor(() => expect(result.current.analyzing).toBe(false));
    await waitFor(() => expect(result.current.dryRunning).toBe(false));

    act(() => result.current.handleSqlChange('select 2'));
    await waitFor(() => expect(result.current.analysis).toBeNull());
    expect(result.current.dryRunResult).toBeNull();
  });

  describe('state kept by the host (#1498)', () => {
    const analysis = { risk_level: 'LOW', risk_score: 10, summary: 'ok', issues: [] };
    const dryRun = { supported: true, engine_id: 'pg', duration_ms: 3 };
    const kept = {
      analyzing: false,
      analysis,
      analyzedSql: 'select 1',
      analyzeFailure: null,
      dryRunning: false,
      dryRunResult: dryRun,
      dryRunSql: 'select 1',
      dryRunFailure: null,
      syntax: 'json',
      rightPanel: 'plan',
    } as unknown as AuthoringState;

    /** A host that outlives the hook, as the editor page outlives the pane of a tab. */
    function hosted(ds: Datasource, initial: AuthoringState = EMPTY_AUTHORING_STATE) {
      let state = initial;
      const mount = (initialSql = 'select 1') => {
        const view = renderHook(
          ({ sql }) =>
            useQueryAuthoring({
              ds,
              sql,
              onSqlChange: vi.fn(),
              host: {
                state,
                update: (patch) => {
                  state = { ...state, ...patch };
                },
              },
            }),
          { initialProps: { sql: initialSql }, wrapper },
        );
        return { ...view, refresh: (sql = initialSql) => view.rerender({ sql }) };
      };
      return { mount, state: () => state };
    }

    it('starts from what the host kept, without running anything again', () => {
      const { result, refresh } = hosted(mongoDs, kept).mount();
      expect(result.current.hasFreshAnalysis).toBe(true);
      expect(result.current.dryRunResult).toBe(dryRun);
      expect(result.current.dryRunStale).toBe(false);
      expect(result.current.effectiveSyntax).toBe('json');
      expect(result.current.rightPanel).toBe('plan');
      expect(analyzeOnlyMock).not.toHaveBeenCalled();
      expect(dryRunQueryMock).not.toHaveBeenCalled();

      refresh('select 2');
      expect(result.current.analysisStale).toBe(true);
      expect(result.current.hasFreshAnalysis).toBe(false);
      expect(result.current.dryRunStale).toBe(true);
    });

    it('hands the host the latest analysis, dry run, syntax and rail', async () => {
      analyzeOnlyMock.mockResolvedValue(analysis);
      dryRunQueryMock.mockResolvedValue(dryRun);
      const host = hosted(mongoDs);
      const { result } = host.mount();

      act(() => result.current.analyze());
      await waitFor(() => expect(host.state().analysis).toEqual(analysis));
      act(() => result.current.dryRun());
      await waitFor(() => expect(host.state().dryRunResult).toEqual(dryRun));
      act(() => result.current.setSyntax('json'));
      expect(host.state()).toEqual(kept);
      act(() => result.current.setRightPanel('suggestions'));
      expect(host.state().rightPanel).toBe('suggestions');
    });

    it('delivers a result that arrives after the unmount, and shows the run as going on until then', async () => {
      let answer = (_: unknown) => {};
      analyzeOnlyMock.mockReturnValue(new Promise((resolve) => { answer = resolve; }));
      const host = hosted(baseDs);
      const first = host.mount();
      act(() => first.result.current.analyze());
      await waitFor(() => expect(analyzeOnlyMock).toHaveBeenCalled());
      first.unmount();

      const second = host.mount();
      expect(second.result.current.analyzing).toBe(true);
      expect(second.result.current.canAnalyze).toBe(false);

      await act(async () => answer(analysis));
      await waitFor(() => expect(host.state().analyzing).toBe(false));
      second.refresh();
      expect(second.result.current.hasFreshAnalysis).toBe(true);
      expect(analyzeOnlyMock).toHaveBeenCalledOnce();
    });
  });

  it('drops the old result as soon as a new run starts, and a failed run brings none back', async () => {
    analyzeOnlyMock.mockResolvedValue({ risk_level: 'LOW', risk_score: 1, summary: 's', issues: [] });
    dryRunQueryMock.mockResolvedValue({ supported: true, engine_id: 'pg', duration_ms: 3 });
    const { result } = setup(baseDs, 'select 1');
    act(() => {
      result.current.analyze();
      result.current.dryRun();
    });
    await waitFor(() => expect(result.current.hasFreshAnalysis && !!result.current.dryRunResult).toBe(true));

    let failAnalysis = (_: Error) => {};
    let failDryRun = (_: Error) => {};
    analyzeOnlyMock.mockReturnValue(new Promise((_, reject) => { failAnalysis = reject; }));
    dryRunQueryMock.mockReturnValue(new Promise((_, reject) => { failDryRun = reject; }));
    act(() => {
      result.current.analyze();
      result.current.dryRun();
    });
    await waitFor(() => expect(result.current.analyzing && result.current.dryRunning).toBe(true));
    expect(result.current.hasFreshAnalysis).toBe(false);
    expect(result.current.dryRunResult).toBeNull();

    await waitFor(() => expect(dryRunQueryMock).toHaveBeenCalledTimes(2));
    failAnalysis(new Error('boom'));
    failDryRun(new Error('boom'));
    await waitFor(() => expect(result.current.analyzing || result.current.dryRunning).toBe(false));
    expect(result.current.analysis).toBeNull();
    expect(result.current.dryRunResult).toBeNull();
  });
});
