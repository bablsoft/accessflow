import { useState } from 'react';
import { App } from 'antd';
import { useMutation } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { analyzeOnly, dryRunQuery } from '@/api/queries';
import { useMountedRef } from '@/hooks/useMountedRef';
import { formatSql } from '@/utils/sqlFormat';
import { apiErrorMessage } from '@/utils/apiErrors';
import { showApiError } from '@/utils/showApiError';
import { activeSyntax, engineMode, syntaxForQuery, type EngineMode } from '@/utils/engineModes';
import { useSqlReviewLint, type SqlReviewLintState } from '@/hooks/useSqlReviewLint';
import type { AiAnalysis, Datasource, QueryDryRunResult, QueryTemplate } from '@/types/api';

/** Which panel the editor's right rail is showing. */
export type RightPanel = 'ai' | 'plan' | 'suggestions';

/**
 * Where an SQL change came from, so hosts can keep their own semantics on top. The standalone
 * editor maps the two suggestion sources onto their own submission reasons — 'ai_suggestion' onto
 * AI_SUGGESTION and 'history_suggestion' onto HISTORY_SUGGESTION — and everything else back to
 * USER_SUBMITTED.
 */
export type SqlChangeSource =
  | 'user'
  | 'ai_suggestion'
  | 'history_suggestion'
  | 'template'
  | 'generated';

/** A failed request, kept with what it was sent for: it says nothing about any other statement. */
export interface StatementFailure {
  error: unknown;
  sql: string;
  datasourceId: string;
  /** Epoch ms. */
  at: number;
}

/** What the hook remembers besides the SQL. */
export interface AuthoringState {
  analyzing: boolean;
  analysis: AiAnalysis | null;
  /** The SQL `analysis` ran against. */
  analyzedSql: string | null;
  analyzeFailure: StatementFailure | null;
  dryRunning: boolean;
  dryRunResult: QueryDryRunResult | null;
  /** The SQL `dryRunResult` ran against. */
  dryRunSql: string | null;
  dryRunFailure: StatementFailure | null;
  syntax: string | undefined;
  rightPanel: RightPanel;
}

type SentStatement = Pick<StatementFailure, 'sql' | 'datasourceId'>;

export const EMPTY_AUTHORING_STATE: AuthoringState = {
  analyzing: false,
  analysis: null,
  analyzedSql: null,
  analyzeFailure: null,
  dryRunning: false,
  dryRunResult: null,
  dryRunSql: null,
  dryRunFailure: null,
  syntax: undefined,
  rightPanel: 'ai',
};

/**
 * Keeps the state for a host that unmounts the hook and mounts it again. `update` is also called
 * with the answer to a run that was started before the unmount, so it must stay usable after it.
 * For memory only: an analysis is server data and must not be written to storage.
 */
export interface AuthoringHost {
  state: AuthoringState;
  update: (patch: Partial<AuthoringState>) => void;
}

export interface UseQueryAuthoringArgs {
  ds: Datasource | null;
  sql: string;
  onSqlChange: (next: string, source: SqlChangeSource) => void;
  /** Without one the state lives and dies with the hook. */
  host?: AuthoringHost;
}

/**
 * Transient authoring state shared by the standalone Query Editor and the group-builder member
 * drawer (#559): engine mode + syntax toggle, AI analysis + staleness, dry-run + staleness, the
 * AI/plan rail toggle, formatting, and the template drawer/modal choreography. The host stays in
 * charge of the SQL value, target selection, and submission concerns.
 */
export interface QueryAuthoring {
  mode: EngineMode;
  effectiveSyntax: string;
  setSyntax: (syntax: string) => void;
  aiSupported: boolean;
  textToSqlSupported: boolean;
  // AI analysis
  analyzing: boolean;
  analysis: AiAnalysis | null;
  analysisStale: boolean;
  hasFreshAnalysis: boolean;
  canAnalyze: boolean;
  analyze: () => void;
  /** Why the last run failed; null once the SQL or the datasource is another one. */
  analyzeFailure: StatementFailure | null;
  dismissAnalyzeFailure: () => void;
  // dry-run
  dryRunning: boolean;
  dryRunResult: QueryDryRunResult | null;
  dryRunStale: boolean;
  canDryRun: boolean;
  dryRun: () => void;
  dryRunFailure: StatementFailure | null;
  dismissDryRunFailure: () => void;
  // live deterministic SQL review (#865) — debounced, read-only, never gates submission
  sqlReview: SqlReviewLintState;
  // right rail
  rightPanel: RightPanel;
  setRightPanel: (panel: RightPanel) => void;
  // formatting
  canFormat: boolean;
  format: () => void;
  // templates (open state is owned here; the panel renders the drawer/modals)
  templatesOpen: boolean;
  openTemplates: () => void;
  closeTemplates: () => void;
  saveTemplateOpen: boolean;
  openSaveTemplate: () => void;
  closeSaveTemplate: () => void;
  pendingTemplate: QueryTemplate | null;
  setPendingTemplate: (template: QueryTemplate | null) => void;
  applyTemplate: (renderedSql: string) => void;
  // change funnel (resets failed mutations, tags the source)
  handleSqlChange: (next: string, source?: SqlChangeSource) => void;
  applySuggestion: (suggestionSql: string) => void;
  /** Loads a draft mined from the org's approved history (#776); provenance HISTORY_SUGGESTION. */
  applyHistorySuggestion: (suggestionSql: string) => void;
  applyGenerated: (generatedSql: string, generatedSyntax?: string) => void;
}

export function useQueryAuthoring({
  ds,
  sql,
  onSqlChange,
  host,
}: UseQueryAuthoringArgs): QueryAuthoring {
  const { t } = useTranslation();
  const { message } = App.useApp();
  const [ownState, setOwnState] = useState(EMPTY_AUTHORING_STATE);
  const {
    analyzing,
    analysis,
    analyzedSql,
    analyzeFailure,
    dryRunning,
    dryRunResult,
    dryRunSql,
    dryRunFailure,
    syntax,
    rightPanel,
  } = host?.state ?? ownState;
  const update =
    host?.update ??
    ((patch: Partial<AuthoringState>) => setOwnState((state) => ({ ...state, ...patch })));
  const mounted = useMountedRef();
  const setSyntax = (next: string) => update({ syntax: next });
  const [templatesOpen, setTemplatesOpen] = useState(false);
  const [saveTemplateOpen, setSaveTemplateOpen] = useState(false);
  const [pendingTemplate, setPendingTemplate] = useState<QueryTemplate | null>(null);
  const sqlReview = useSqlReviewLint({ datasourceId: ds?.id, dbType: ds?.db_type, sql });

  const isCurrent = (sent: SentStatement) => sent.sql === sql.trim() && sent.datasourceId === ds?.id;
  // The notice is only there for the statement it is about, and only while the host is on screen.
  // TanStack Query keeps the callbacks of a running mutation up to date, so `isCurrent` is too.
  const reportUnlessShown = (error: unknown, sent: SentStatement, fallback: string) => {
    if (mounted.current && isCurrent(sent)) return;
    showApiError(message, error, (e) => apiErrorMessage(e, () => fallback));
  };

  const analyzeMutation = useMutation({
    mutationFn: (sent: SentStatement) =>
      analyzeOnly({ datasource_id: sent.datasourceId, sql: sent.sql }),
    onSuccess: (data, sent) => {
      // Remember the exact SQL this analysis ran against so we can detect staleness later.
      update({ analyzing: false, analysis: data, analyzedSql: sent.sql });
    },
    onError: (error, sent) => {
      // The notice is in the AI panel, so that one comes to the front.
      update({
        analyzing: false,
        analyzeFailure: { error, ...sent, at: Date.now() },
        ...(isCurrent(sent) ? { rightPanel: 'ai' } : {}),
      });
      reportUnlessShown(error, sent, t('editor.analyze_error'));
    },
  });

  const dryRunMutation = useMutation({
    mutationFn: (sent: SentStatement) =>
      dryRunQuery({ datasource_id: sent.datasourceId, sql: sent.sql }),
    onSuccess: (data, sent) => {
      update({ dryRunning: false, dryRunResult: data, dryRunSql: sent.sql });
    },
    onError: (error, sent) => {
      update({
        dryRunning: false,
        dryRunFailure: { error, ...sent, at: Date.now() },
        ...(isCurrent(sent) ? { rightPanel: 'plan' } : {}),
      });
      reportUnlessShown(error, sent, t('editor.dry_run_error'));
    },
  });

  const handleSqlChange = (next: string, source: SqlChangeSource = 'user') => {
    onSqlChange(next, source);
  };

  const mode = engineMode(ds?.db_type);
  // Falls back to the mode's default when the stored value is stale (datasource switch).
  const effectiveSyntax = activeSyntax(mode, syntax).value;
  const aiSupported = !!ds && ds.ai_analysis_enabled && !!ds.ai_config_id;
  const textToSqlSupported =
    !!ds && mode.supportsTextToSql && ds.text_to_sql_enabled && !!ds.ai_config_id;
  const sqlNonEmpty = sql.trim().length > 0;

  // Stale = an analysis exists but the live SQL has diverged from what it ran against. We keep it
  // on screen (so the user can still read the risks and apply remaining suggestions) but mark it.
  const analysisStale = !!analysis && analyzedSql !== sql.trim();
  const hasFreshAnalysis = !!analysis && !analysisStale;
  const canAnalyze = aiSupported && sqlNonEmpty && !analyzing;

  const dryRunStale = !!dryRunResult && dryRunSql !== sql.trim();
  const canDryRun = sqlNonEmpty && !dryRunning;

  const ifCurrent = (failure: StatementFailure | null) =>
    failure && isCurrent(failure) ? failure : null;

  return {
    mode,
    effectiveSyntax,
    setSyntax,
    aiSupported,
    textToSqlSupported,
    analyzing,
    analysis,
    analysisStale,
    hasFreshAnalysis,
    canAnalyze,
    analyze: () => {
      // A new run replaces the old result at once, so a failed one leaves nothing to submit on.
      update({ analyzing: true, analysis: null, analyzeFailure: null });
      analyzeMutation.mutate({ sql: sql.trim(), datasourceId: ds!.id });
    },
    analyzeFailure: ifCurrent(analyzeFailure),
    dismissAnalyzeFailure: () => update({ analyzeFailure: null }),
    dryRunning,
    dryRunResult,
    dryRunStale,
    canDryRun,
    sqlReview,
    dryRun: () => {
      update({ dryRunning: true, dryRunResult: null, dryRunFailure: null, rightPanel: 'plan' });
      dryRunMutation.mutate({ sql: sql.trim(), datasourceId: ds!.id });
    },
    dryRunFailure: ifCurrent(dryRunFailure),
    dismissDryRunFailure: () => update({ dryRunFailure: null }),
    rightPanel,
    setRightPanel: (panel) => update({ rightPanel: panel }),
    canFormat: mode.canFormat,
    format: () => handleSqlChange(formatSql(sql, ds?.db_type)),
    templatesOpen,
    openTemplates: () => setTemplatesOpen(true),
    closeTemplates: () => setTemplatesOpen(false),
    saveTemplateOpen,
    openSaveTemplate: () => setSaveTemplateOpen(true),
    closeSaveTemplate: () => setSaveTemplateOpen(false),
    pendingTemplate,
    setPendingTemplate,
    applyTemplate: (renderedSql) => {
      handleSqlChange(renderedSql, 'template');
      setPendingTemplate(null);
      setTemplatesOpen(false);
    },
    handleSqlChange,
    applyHistorySuggestion: (suggestionSql) => {
      // Same choreography as an AI suggestion — seed the draft, switch the editor to the engine's
      // native mode, and leave the analysis stale so Submit re-gates. Only the provenance differs,
      // and #776 keeps it distinct so the audit trail can still tell the two apart.
      handleSqlChange(suggestionSql, 'history_suggestion');
      setSyntax(syntaxForQuery(ds?.db_type, suggestionSql));
    },
    applySuggestion: (suggestionSql) => {
      // The user must re-analyze the applied draft before submitting; mount the editor in the
      // engine's native mode for the applied draft (e.g. MongoDB shell vs JSON, CQL, Cypher …).
      handleSqlChange(suggestionSql, 'ai_suggestion');
      setSyntax(syntaxForQuery(ds?.db_type, suggestionSql));
    },
    applyGenerated: (generatedSql, generatedSyntax) => {
      // Switch the editor to the draft's syntax (e.g. MongoDB shell vs JSON) when the backend hint
      // names one valid for this engine; the CodeMirror mode follows.
      if (generatedSyntax && mode.syntaxes.some((s) => s.value === generatedSyntax)) {
        setSyntax(generatedSyntax);
      }
      handleSqlChange(generatedSql, 'generated');
    },
  };
}
