import { useState } from 'react';
import { Alert, App, Button, DatePicker, Input, Modal, Tooltip } from 'antd';
import dayjs from 'dayjs';
import {
  ThunderboltOutlined,
  PlayCircleOutlined,
  LoadingOutlined,
  FolderOpenOutlined,
  BookOutlined,
  SaveOutlined,
  ExperimentOutlined,
  WarningOutlined,
} from '@ant-design/icons';
import { useNavigate } from 'react-router-dom';
import { useMutation, useMutationState, useQuery, useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { ApiErrorNotice } from '@/components/common/ApiErrorNotice';
import { PageHeader } from '@/components/common/PageHeader';
import { useAuthStore } from '@/store/authStore';
import { tourAnchor } from '@/components/tour/tourAnchor';
import { useMountedRef } from '@/hooks/useMountedRef';
import { useDatasourceShortcuts } from '@/hooks/useDatasourceShortcuts';
import { QueryAuthoringPanel } from '@/components/editor/QueryAuthoringPanel';
import { RecurrencePicker } from '@/components/editor/RecurrencePicker';
import { isRecurrenceInvalid } from '@/utils/recurrence';
import { useQueryAuthoring, type SqlChangeSource } from '@/components/editor/useQueryAuthoring';
import { DataBudgetIndicator } from '@/components/editor/DataBudgetIndicator';
import { ReviewPlanPreview } from '@/components/editor/ReviewPlanPreview';
import {
  ResubmissionBanner,
  ResubmissionUnavailable,
} from '@/components/review/ResubmissionBanner';
import { dashboardKeys } from '@/api/dashboard';
import {
  breakGlassSubmit,
  getQuery,
  queryKeys,
  submitQuery,
  type SubmitQueryInput,
} from '@/api/queries';
import { getBreakGlassEligibility, meKeys } from '@/api/me';
import { apiErrorMessage, datasourceAccessDenial } from '@/utils/apiErrors';
import { showApiError } from '@/utils/showApiError';
import { shortcutHint } from '@/shortcuts/definitions';
import { useShortcut } from '@/shortcuts/useShortcut';
import { isOwnResubmittable } from '@/utils/resubmission';
import type { BreakGlassSubmitInput, Datasource, SubmissionReason } from '@/types/api';
import type { EditorTab, EditorTabContent } from './editorTabs';
import { failedSubmission, type EditorTabMemory } from './editorTabMemory';

const SUBMISSION_REASON_BY_SOURCE: Partial<Record<SqlChangeSource, SubmissionReason>> = {
  ai_suggestion: 'AI_SUGGESTION',
  history_suggestion: 'HISTORY_SUGGESTION',
};

const sameRequest = (a: unknown, b: unknown) => JSON.stringify(a) === JSON.stringify(b);

interface EditorTabPaneProps {
  tab: EditorTab;
  memory: EditorTabMemory;
  /** What the tab runs against: its own datasource, or the first listed one when that is gone. */
  ds: Datasource;
  datasources: Datasource[];
  /** This and `onMemory` are also called with an answer that arrives after the tab was left. */
  onChange: (patch: Partial<EditorTabContent>) => void;
  onMemory: (patch: Partial<EditorTabMemory>) => void;
  onSubmitted: (queryId: string) => void;
  /** How many queries the editor restored; 0 once the notice was closed. */
  restoredCount: number;
  onRestoredSeen: () => void;
}

/**
 * One query of the editor: everything that belongs to it, from its text to its submission. Only the
 * active tab has a pane, mounted under the tab's id, so what must outlive a switch is in `tab` and
 * `memory`, never in state of its own.
 */
export function EditorTabPane({
  tab,
  memory,
  ds,
  datasources,
  onChange,
  onMemory,
  onSubmitted,
  restoredCount,
  onRestoredSeen,
}: EditorTabPaneProps) {
  const { t } = useTranslation();
  const { message } = App.useApp();
  const navigate = useNavigate();
  const queryClient = useQueryClient();
  const mounted = useMountedRef();
  const { recordUse } = useDatasourceShortcuts();
  const userId = useAuthStore((s) => s.user?.id);
  const [breakGlassOpen, setBreakGlassOpen] = useState(false);
  const [breakGlassJustification, setBreakGlassJustification] = useState('');
  const { sql, justification, resubmissionOf } = tab;
  const {
    scheduledFor,
    recurrenceMode,
    recurrenceRule,
    recurrenceUntil,
    submissionReason,
    submitFailure,
    resubmitProblem,
  } = memory;

  // From the first edit on the tab stays on the datasource it was written for.
  const edit = (patch: Partial<EditorTabContent>) =>
    onChange(tab.datasourceId === null ? { datasourceId: ds.id, ...patch } : patch);

  const originalQuery = useQuery({
    queryKey: queryKeys.detail(resubmissionOf ?? ''),
    queryFn: () => getQuery(resubmissionOf as string),
    enabled: !!resubmissionOf,
    // A request that is gone or not visible stays so; say it at once.
    retry: false,
  });
  const readOriginal = resubmissionOf ? originalQuery.data : undefined;
  const original =
    readOriginal && isOwnResubmittable(readOriginal, userId) ? readOriginal : null;
  // The tab was restored, and the query it replaces can no longer be read or resubmitted.
  const originalLost =
    !!resubmissionOf && !original && (originalQuery.isError || !!readOriginal);
  const unavailable = resubmitProblem ?? (originalLost ? { error: originalQuery.error } : null);
  // Said out loud, because the statement now points at another database than it was meant for. The
  // resubmission banner says it itself when it is the original's datasource that is gone.
  const datasourceUnavailable =
    tab.datasourceId !== null &&
    tab.datasourceId !== ds.id &&
    tab.datasourceId !== original?.datasource.id;

  const authoring = useQueryAuthoring({
    ds,
    sql,
    host: { state: memory, update: onMemory },
    onSqlChange: (next, source) => {
      edit({ sql: next });
      // Provenance follows the draft's origin and survives the required re-analysis. A manual edit,
      // a template or a text-to-SQL draft is the analyst's own work; the two suggestion sources stay
      // distinct so AI-suggestion adoption (#451/#498) and history-suggestion adoption (#776) can
      // be told apart in the audit trail.
      onMemory({ submissionReason: SUBMISSION_REASON_BY_SOURCE[source] ?? 'USER_SUBMITTED' });
    },
  });

  const refreshAfterSubmission = () => {
    void queryClient.invalidateQueries({ queryKey: queryKeys.lists() });
    // Read again now, not on the way back: the dashboard would first show its old numbers, and
    // *Submit your first query* as still to do (#1470).
    void queryClient.invalidateQueries({ queryKey: dashboardKeys.summary(), refetchType: 'all' });
  };

  // Read from the mutation cache, which outlives the page too. A success counts: the tab is about to
  // close, and until then nobody sends it twice.
  const mutationKey = ['editor', 'submit', tab.id];
  const submitting = useMutationState({
    filters: { mutationKey },
    select: (mutation) => mutation.state.status,
  }).some((status) => status === 'pending' || status === 'success');

  // What Submit sends now. Passed as the variables, because the editor may have moved on by the time
  // the answer arrives.
  const request: SubmitQueryInput = {
    datasource_id: ds.id,
    sql,
    justification,
    scheduled_for: scheduledFor ? scheduledFor.toISOString() : null,
    submission_reason: submissionReason,
    recurrence_rule: recurrenceMode !== 'none' && recurrenceRule ? recurrenceRule : null,
    recurrence_until:
      recurrenceMode !== 'none' && recurrenceUntil ? recurrenceUntil.toISOString() : null,
    ...(resubmissionOf && !originalLost ? { resubmission_of: resubmissionOf } : {}),
  };
  const submitMutation = useMutation({
    mutationKey,
    mutationFn: (sent: SubmitQueryInput) => submitQuery(sent),
    onMutate: () => onMemory({ submitFailure: null }),
    onSuccess: (created, sent) => {
      refreshAfterSubmission();
      recordUse(sent.datasource_id);
      // The original now names the query that replaced it.
      if (resubmissionOf) {
        void queryClient.invalidateQueries({
          queryKey: queryKeys.detail(resubmissionOf),
          exact: true,
        });
      }
      message.success({
        content: t('editor.submit_success', { id: created.id }),
        duration: 2.5,
      });
      onSubmitted(created.id);
    },
    onError: (error, sent) => {
      onMemory({ submitFailure: failedSubmission(error, sent) });
      // The notice is on this pane, for this request: say it here when the user has gone on.
      if (!mounted.current || !sameRequest(sent, request)) {
        showApiError(message, error, (e) => apiErrorMessage(e, () => t('editor.submit_error')));
      }
    },
  });
  // Shown only for the request it answers, so an edit or a switch of the datasource clears it.
  const currentFailure =
    submitFailure && sameRequest(submitFailure.request, request) ? submitFailure : null;

  const breakGlassEligibilityQuery = useQuery({
    queryKey: meKeys.breakGlass,
    queryFn: getBreakGlassEligibility,
  });
  const breakGlassEligible = (breakGlassEligibilityQuery.data?.eligible_datasources ?? []).some(
    (e) => e.datasource_id === ds.id,
  );

  const breakGlassRequest: BreakGlassSubmitInput = {
    datasource_id: ds.id,
    sql,
    justification: breakGlassJustification,
  };
  const breakGlassMutation = useMutation({
    mutationKey,
    mutationFn: (sent: BreakGlassSubmitInput) => breakGlassSubmit(sent),
    onSuccess: (result, sent) => {
      refreshAfterSubmission();
      recordUse(sent.datasource_id);
      message.success({ content: t('editor.break_glass_success'), duration: 2.5 });
      setBreakGlassOpen(false);
      setBreakGlassJustification('');
      onSubmitted(result.id);
    },
    onError: (err, sent) => {
      // The notice is in the dialog, which the user may have closed meanwhile.
      if (!mounted.current || !breakGlassOpen || !sameRequest(sent, breakGlassRequest)) {
        showApiError(message, err, (e) => apiErrorMessage(e, () => t('editor.break_glass_error')));
      }
    },
  });
  const breakGlassFailed =
    breakGlassMutation.isError && sameRequest(breakGlassMutation.variables, breakGlassRequest);
  const closeBreakGlass = () => {
    setBreakGlassOpen(false);
    if (breakGlassMutation.isError) breakGlassMutation.reset();
  };

  const sqlNonEmpty = sql.trim().length > 0;
  const submitGatedByAnalysis = authoring.aiSupported && !authoring.hasFreshAnalysis;
  const blockingFindings = authoring.sqlReview.blockingCount;
  const scheduleInPast = !!scheduledFor && !scheduledFor.isAfter(dayjs());
  // #627: a recurring submission needs a rule and a future end time; mirror the backend rules.
  const recurring = recurrenceMode !== 'none';
  const recurrenceInvalid = isRecurrenceInvalid(recurrenceMode, recurrenceRule, recurrenceUntil);
  const canSubmit =
    sqlNonEmpty &&
    !submitting &&
    !submitGatedByAnalysis &&
    !scheduleInPast &&
    !recurrenceInvalid;

  // The guards are inside the handlers, not in `enabled`: a gated chord must still be taken, or
  // CodeMirror's own Mod-Enter would add a blank line to the statement.
  useShortcut('editor.submit', () => { if (canSubmit) submitMutation.mutate(request); });
  useShortcut(
    'editor.analyze',
    () => { if (authoring.aiSupported && authoring.canAnalyze) authoring.analyze(); },
    { listed: authoring.aiSupported },
  );
  useShortcut('editor.dry_run', () => { if (authoring.canDryRun) authoring.dryRun(); });
  // Listed only: `SqlEditor` binds the key itself and formats with the cursor in the text.
  useShortcut('editor.format', () => false, { enabled: authoring.canFormat });

  return (
    <>
      <PageHeader
        title={t('editor.title')}
        subtitle={t('editor.subtitle')}
        actions={
          <>
            <Button icon={<FolderOpenOutlined />} onClick={() => navigate('/queries')}>
              {t('editor.history_button')}
            </Button>
            <Button icon={<BookOutlined />} onClick={authoring.openTemplates}>
              {t('editor.templates_button')}
            </Button>
            <Button
              icon={<SaveOutlined />}
              disabled={!sqlNonEmpty}
              onClick={authoring.openSaveTemplate}
            >
              {t('editor.save_template_button')}
            </Button>
            <Button
              icon={authoring.dryRunning ? <LoadingOutlined /> : <ExperimentOutlined />}
              disabled={!authoring.canDryRun}
              onClick={authoring.dryRun}
            >
              {authoring.dryRunning ? t('editor.dry_running_button') : t('editor.dry_run_button')}
              <span className="kbd af-editor-kbd" aria-hidden>{shortcutHint('editor.dry_run')}</span>
            </Button>
            {authoring.aiSupported && (
              <Button
                {...tourAnchor('editor-analyze')}
                icon={authoring.analyzing ? <LoadingOutlined /> : <ThunderboltOutlined />}
                disabled={!authoring.canAnalyze}
                onClick={authoring.analyze}
              >
                {authoring.analyzing ? t('editor.analyzing_button') : t('editor.analyze_button')}
                <span className="kbd af-editor-kbd" aria-hidden>{shortcutHint('editor.analyze')}</span>
              </Button>
            )}
            {breakGlassEligible && (
              <Button
                danger
                icon={<WarningOutlined />}
                disabled={!sqlNonEmpty || submitting}
                onClick={() => setBreakGlassOpen(true)}
                data-testid="break-glass-button"
              >
                {t('editor.break_glass_button')}
              </Button>
            )}
            <Tooltip
              title={
                submitGatedByAnalysis && sqlNonEmpty
                  ? t('editor.submit_disabled_needs_analysis_tooltip')
                  : // A BLOCK finding never disables Submit — it escalates to a human (#865).
                    blockingFindings > 0
                    ? t('editor.submit_blocking_findings_tooltip', { count: blockingFindings })
                    : ''
              }
            >
              <Button
                {...tourAnchor('editor-submit')}
                type="primary"
                icon={
                  submitting ? <LoadingOutlined /> : <PlayCircleOutlined />
                }
                disabled={!canSubmit}
                onClick={() => submitMutation.mutate(request)}
              >
                {submitting
                  ? t('editor.submitting_button')
                  : t('editor.submit_button')}
                <span className="kbd af-editor-kbd" aria-hidden>{shortcutHint('editor.submit')}</span>
              </Button>
            </Tooltip>
          </>
        }
      />
      {(unavailable || original) && (
        <div className="u-px-gutter u-py-3">
          {unavailable && (
            <ResubmissionUnavailable
              error={unavailable.error}
              onClose={() => {
                onMemory({ resubmitProblem: null });
                if (originalLost) onChange({ resubmissionOf: null });
              }}
            />
          )}
          {original && (
            <ResubmissionBanner
              source={original}
              decisions={original.review_decisions}
              originalPath={`/queries/${original.id}`}
              warning={
                datasources.some((d) => d.id === original.datasource.id)
                  ? undefined
                  : t('resubmission.datasource_unavailable', { name: original.datasource.name })
              }
              // Dismissing the banner keeps the text and drops the link to the original.
              onDismiss={() => onChange({ resubmissionOf: null })}
            />
          )}
        </div>
      )}
      <QueryAuthoringPanel
        authoring={authoring}
        ds={ds}
        datasources={datasources}
        onChangeDs={(id) => onChange({ datasourceId: id })}
        sql={sql}
        footer={
          <>
            {datasourceUnavailable && (
              <Alert
                type="warning"
                showIcon
                title={t('editor.preset_datasource_unavailable', { name: ds.name })}
              />
            )}
            {restoredCount > 0 && (
              <Alert
                type="info"
                showIcon
                closable={{ onClose: onRestoredSeen, 'aria-label': t('common.close') }}
                title={t('editor.tabs.restored', { count: restoredCount })}
              />
            )}
            {currentFailure && (
              <ApiErrorNotice
                error={currentFailure.error}
                failedAt={currentFailure.at}
                fallback={t('editor.submit_error')}
                onRetry={canSubmit ? () => submitMutation.mutate(request) : undefined}
                onDismiss={() => onMemory({ submitFailure: null })}
                testId={
                  datasourceAccessDenial(currentFailure.error)
                    ? 'access-denied-alert'
                    : 'submit-error-notice'
                }
              />
            )}
            {submitGatedByAnalysis && sqlNonEmpty && (
              <div className="af-editor-submit-hint" role="status">
                {t('editor.submit_disabled_needs_analysis_tooltip')}
              </div>
            )}
            <div {...tourAnchor('editor-justification')}>
              <label
                className="muted u-block u-text-xs u-fw-500 u-mb-1"
              >
                {t('editor.justification_label')}{' '}
                <span className="muted u-fw-400">
                  {t('editor.justification_required_note')}
                </span>
              </label>
              <Input.TextArea
                value={justification}
                onChange={(e) => edit({ justification: e.target.value })}
                placeholder={t('editor.justification_placeholder')}
                rows={3}
              />
            </div>
            <div>
              <label
                className="muted u-block u-text-xs u-fw-500 u-mb-1"
              >
                {t('editor.schedule_label')}{' '}
                <span className="muted u-fw-400">
                  {t('editor.schedule_optional_note')}
                </span>
              </label>
              <DatePicker
                showTime
                value={scheduledFor}
                onChange={(value) => {
                  // One-time scheduling and recurrence are mutually exclusive (#627).
                  onMemory({
                    scheduledFor: value,
                    ...(value
                      ? { recurrenceMode: 'none', recurrenceRule: '', recurrenceUntil: null }
                      : {}),
                  });
                }}
                placeholder={t('editor.schedule_placeholder')}
                disabledDate={(d) => !!d && d.isBefore(dayjs().startOf('day'))}
                className="u-w-xl"
              />
              <div className="muted u-text-2xs u-mt-1">
                {scheduleInPast
                  ? t('editor.schedule_in_past_error')
                  : recurring
                    ? t('editor.recurrence_exclusive_note')
                    : t('editor.schedule_help')}
              </div>
            </div>
            <RecurrencePicker
              mode={recurrenceMode}
              onModeChange={(mode) => {
                onMemory({
                  recurrenceMode: mode,
                  ...(mode !== 'none' ? { scheduledFor: null } : {}),
                });
              }}
              rule={recurrenceRule}
              onRuleChange={(rule) => onMemory({ recurrenceRule: rule })}
              until={recurrenceUntil}
              onUntilChange={(until) => onMemory({ recurrenceUntil: until })}
            />
            <DataBudgetIndicator dsId={ds.id} />
            <ReviewPlanPreview ds={ds} />
          </>
        }
      />
      <Modal
        open={breakGlassOpen}
        title={t('editor.break_glass_modal_title')}
        okText={t('editor.break_glass_confirm')}
        cancelText={t('common.cancel')}
        okButtonProps={{
          danger: true,
          disabled: !breakGlassJustification.trim(),
          'data-testid': 'break-glass-confirm',
        }}
        confirmLoading={breakGlassMutation.isPending}
        onCancel={closeBreakGlass}
        onOk={() => breakGlassMutation.mutate(breakGlassRequest)}
      >
        <Alert
          type="error"
          showIcon
          title={t('editor.break_glass_modal_warning_title')}
          description={t('editor.break_glass_modal_warning_body')}
          className="u-mb-3"
        />
        <label
          className="muted u-block u-text-xs u-fw-500 u-mb-1"
        >
          {t('editor.justification_label')}{' '}
          <span className="muted u-fw-400">
            {t('editor.justification_required_note')}
          </span>
        </label>
        <Input.TextArea
          value={breakGlassJustification}
          onChange={(e) => setBreakGlassJustification(e.target.value)}
          placeholder={t('editor.break_glass_justification_placeholder')}
          maxLength={4000}
          rows={3}
          data-testid="break-glass-justification"
        />
        {breakGlassFailed && (
          <div className="u-mt-3">
            <ApiErrorNotice
              error={breakGlassMutation.error}
              fallback={t('editor.break_glass_error')}
              onDismiss={breakGlassMutation.reset}
              testId="break-glass-error-notice"
            />
          </div>
        )}
      </Modal>
    </>
  );
}
