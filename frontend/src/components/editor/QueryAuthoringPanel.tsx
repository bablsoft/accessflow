import type { CSSProperties, ReactNode } from 'react';
import { Button, Segmented } from 'antd';
import { ThunderboltOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import { ResizeHandle } from '@/components/layout';
import { ApiErrorNotice } from '@/components/common/ApiErrorNotice';
import { RiskPill } from '@/components/common/RiskPill';
import { DatasourceSelect } from '@/components/datasources/DatasourceSelect';
import { SqlEditor } from '@/components/editor/SqlEditor';
import { SqlReviewFindingsStrip } from '@/components/editor/SqlReviewFindingsStrip';
import { AiHintPanel } from '@/components/editor/AiHintPanel';
import { DryRunPanel } from '@/components/editor/DryRunPanel';
import { SuggestionsPanel } from '@/components/editor/SuggestionsPanel';
import { TextToSqlBar } from '@/components/editor/TextToSqlBar';
import { SchemaTree } from '@/components/editor/SchemaTree';
import { QueryTemplatesDrawer } from '@/components/editor/QueryTemplatesDrawer';
import { SaveTemplateModal } from '@/components/editor/SaveTemplateModal';
import { LoadTemplateModal } from '@/components/editor/LoadTemplateModal';
import { tourAnchor } from '@/components/tour/tourAnchor';
import { useSchemaIntrospect } from '@/hooks/useSchemaIntrospect';
import { useMediaQuery } from '@/hooks/useMediaQuery';
import { useGovernanceDomains } from '@/hooks/useGovernanceDomains';
import {
  EDITOR_PANEL_LIMITS,
  usePreferencesStore,
  type EditorPanelId,
} from '@/store/preferencesStore';
import { shortcutHint } from '@/shortcuts/definitions';
import type { Datasource } from '@/types/api';
import type { QueryAuthoring, RightPanel } from './useQueryAuthoring';
import '@/pages/editor/editor.css';

const EMPTY_SCHEMA = { schemas: [] };

interface QueryAuthoringPanelProps {
  authoring: QueryAuthoring;
  /** The selected datasource — hosts guard the no-datasource case before rendering the panel. */
  ds: Datasource;
  /** Active-only list for the SchemaTree selector (hosts filter). */
  datasources: Datasource[];
  onChangeDs: (id: string) => void;
  sql: string;
  /** 'drawer' narrows the grid for the group-member edit drawer (#559). */
  variant?: 'page' | 'drawer';
  editorHeight?: number;
  /** Rendered under the editor — the page puts justification/schedule here, the drawer options. */
  footer?: ReactNode;
}

/**
 * The shared query-authoring surface (#559): schema tree + selector, toolbar (syntax toggle,
 * format), text-to-SQL, the CodeMirror editor with schema autocomplete + lint diagnostics (AI issues
 * and live SQL review findings, #865), the findings strip, the AI/plan right rail, and the
 * query-template drawer/modals. Rendered by both the standalone
 * Query Editor page and the group-builder member drawer so the two never drift.
 */
export function QueryAuthoringPanel({
  authoring,
  ds,
  datasources,
  onChangeDs,
  sql,
  variant = 'page',
  editorHeight = 300,
  footer,
}: QueryAuthoringPanelProps) {
  const { t } = useTranslation();
  const { accessRequests } = useGovernanceDomains();
  const schemaQuery = useSchemaIntrospect(ds.id);
  const narrow = useMediaQuery('(max-width: 900px)');
  const schema = schemaQuery.data ?? EMPTY_SCHEMA;
  const lineCount = (sql.match(/\n/g) ?? []).length + 1;
  const resizable = variant === 'page';
  const panelWidths = usePreferencesStore((s) => s.editorPanelWidths);
  const setPanelWidth = usePreferencesStore((s) => s.setEditorPanelWidth);
  // The drawer keeps its own fixed tracks; only the page reads the stored widths.
  const gridStyle = resizable
    ? ({
        '--af-editor-schema-w': `${panelWidths.schema}px`,
        '--af-editor-rail-w': `${panelWidths.rail}px`,
      } as CSSProperties)
    : undefined;
  const handleProps = (panel: EditorPanelId) => ({
    ...EDITOR_PANEL_LIMITS[panel],
    value: panelWidths[panel],
    onChange: (width: number) => setPanelWidth(panel, width),
  });

  return (
    <div
      className={`af-editor-grid${variant === 'drawer' ? ' af-editor-grid--drawer' : ''}`}
      style={gridStyle}
    >
      <SchemaTree
        ds={ds}
        datasources={datasources}
        onChangeDs={onChangeDs}
        // The group builder's drawer holds an unsaved draft that the link would abandon.
        showRequestAccess={variant !== 'drawer' && accessRequests}
      />
      <div className="af-editor-center">
        <div className="af-editor-toolbar">
          {narrow && variant !== 'drawer' && (
            // Below 900px the schema column, and with it the datasource picker, is hidden.
            <DatasourceSelect
              size="small"
              className="af-editor-toolbar-ds"
              aria-label={t('editor.datasource_label')}
              value={ds.id}
              onChange={onChangeDs}
              datasources={datasources}
            />
          )}
          <span className="mono muted u-text-2xs">
            {ds.database_name}
          </span>
          <span className="u-fg-faint">·</span>
          <span className="mono muted u-text-2xs">
            {t('editor.lines_count', { count: lineCount })}
          </span>
          <span className="u-fg-faint">·</span>
          <span className="mono muted u-text-2xs">
            {t('editor.chars_count', { count: sql.length })}
          </span>
          <div className="u-flex-1" />
          {authoring.analysis && !authoring.analyzing ? (
            <RiskPill
              level={authoring.analysis.risk_level}
              score={authoring.analysis.risk_score}
              size="sm"
            />
          ) : null}
          {authoring.mode.syntaxes.length > 1 && (
            <Segmented<string>
              size="small"
              value={authoring.effectiveSyntax}
              onChange={authoring.setSyntax}
              aria-label={t('editor.syntax_label')}
              options={authoring.mode.syntaxes.map((s) => ({
                label: t(s.labelKey),
                value: s.value,
              }))}
            />
          )}
          {authoring.canFormat && (
            <Button size="small" icon={<ThunderboltOutlined />} onClick={authoring.format}>
              {t('editor.format_button')}{' '}
              <span className="kbd u-ml-1">{shortcutHint('editor.format')}</span>
            </Button>
          )}
        </div>
        <div className="af-editor-body">
          <div {...tourAnchor('editor-sql')} className="af-editor-query">
            {authoring.textToSqlSupported && (
              <TextToSqlBar datasourceId={ds.id} onGenerated={authoring.applyGenerated} />
            )}
            <SqlEditor
              ariaLabel={t('editor.sql_label')}
              showTabHint
              value={sql}
              onChange={authoring.handleSqlChange}
              schema={schema}
              dbType={ds.db_type}
              syntax={authoring.effectiveSyntax}
              issues={authoring.hasFreshAnalysis ? authoring.analysis?.issues : undefined}
              findings={authoring.sqlReview.findings}
              height={editorHeight}
            />
          </div>
          <SqlReviewFindingsStrip state={authoring.sqlReview} hasSql={sql.trim().length > 0} />
          {footer}
        </div>
      </div>
      <div {...tourAnchor('editor-rail')} className="af-editor-rail">
        <div
          className="u-p-2 u-border-b u-bg-sunken"
        >
          <Segmented<RightPanel>
            size="small"
            block
            value={authoring.rightPanel}
            onChange={authoring.setRightPanel}
            aria-label={t('editor.panel_toggle_label')}
            options={[
              { label: t('editor.panel_ai'), value: 'ai' },
              { label: t('editor.panel_plan'), value: 'plan' },
              { label: t('editor.panel_suggestions'), value: 'suggestions' },
            ]}
          />
        </div>
        {authoring.rightPanel === 'ai' && (
          <AiHintPanel
            analyzing={authoring.analyzing}
            analysis={authoring.analysis}
            stale={authoring.analysisStale}
            aiEnabled={ds.ai_analysis_enabled && !!ds.ai_config_id}
            onApplySuggestion={authoring.applySuggestion}
            onReanalyze={authoring.canAnalyze ? authoring.analyze : undefined}
            failure={
              authoring.analyzeFailure && (
                <ApiErrorNotice
                  error={authoring.analyzeFailure.error}
                  failedAt={authoring.analyzeFailure.at}
                  fallback={t('editor.analyze_error')}
                  onRetry={authoring.analyze}
                  onDismiss={authoring.dismissAnalyzeFailure}
                  testId="analyze-error-notice"
                />
              )
            }
          />
        )}
        {authoring.rightPanel === 'plan' && (
          <DryRunPanel
            running={authoring.dryRunning}
            result={authoring.dryRunResult}
            stale={authoring.dryRunStale}
            onRun={authoring.canDryRun ? authoring.dryRun : undefined}
            failure={
              authoring.dryRunFailure && (
                <ApiErrorNotice
                  error={authoring.dryRunFailure.error}
                  failedAt={authoring.dryRunFailure.at}
                  fallback={t('editor.dry_run_error')}
                  onRetry={authoring.dryRun}
                  onDismiss={authoring.dismissDryRunFailure}
                  testId="dry-run-error-notice"
                />
              )
            }
          />
        )}
        {authoring.rightPanel === 'suggestions' && (
          <SuggestionsPanel datasourceId={ds.id} onApply={authoring.applyHistorySuggestion} />
        )}
      </div>
      {resizable && (
        <>
          <ResizeHandle
            {...handleProps('schema')}
            side="start"
            className="af-editor-schema-handle"
            label={t('editor.resize_schema_panel')}
          />
          <ResizeHandle
            {...handleProps('rail')}
            side="end"
            className="af-editor-rail-handle"
            label={t('editor.resize_rail_panel')}
          />
        </>
      )}
      <QueryTemplatesDrawer
        open={authoring.templatesOpen}
        onClose={authoring.closeTemplates}
        currentDatasourceId={ds.id}
        dbType={ds.db_type}
        onOpen={authoring.setPendingTemplate}
      />
      <SaveTemplateModal
        open={authoring.saveTemplateOpen}
        sql={sql}
        datasourceId={ds.id}
        onClose={authoring.closeSaveTemplate}
      />
      <LoadTemplateModal
        template={authoring.pendingTemplate}
        onCancel={() => authoring.setPendingTemplate(null)}
        onConfirm={authoring.applyTemplate}
      />
    </div>
  );
}
