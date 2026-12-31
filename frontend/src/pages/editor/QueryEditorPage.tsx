import { useEffect, useMemo, useState, type ReactNode } from 'react';
import { Alert, App, Button, DatePicker, Input, Modal, Tooltip } from 'antd';
import dayjs, { type Dayjs } from 'dayjs';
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
import { useLocation, useNavigate, useSearchParams, type Location } from 'react-router-dom';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { Page } from '@/components/layout';
import { PageHeader } from '@/components/common/PageHeader';
import { EmptyState } from '@/components/common/EmptyState';
import { RouteFallback } from '@/components/layout/RouteFallback';
import { useAuthStore } from '@/store/authStore';
import { tourAnchor } from '@/components/tour/tourAnchor';
import { useGovernanceDomains } from '@/hooks/useGovernanceDomains';
import { usePresetKey } from '@/hooks/usePresetKey';
import {
  activeTab,
  clearEditorTabs,
  closeTab,
  emptyTabsState,
  isTabBlank,
  loadEditorTabs,
  saveEditorTabs,
  updateTab,
  type EditorTabContent,
} from './editorTabs';
import { QueryAuthoringPanel } from '@/components/editor/QueryAuthoringPanel';
import { RecurrencePicker } from '@/components/editor/RecurrencePicker';
import { isRecurrenceInvalid, type RecurrenceMode } from '@/utils/recurrence';
import { useQueryAuthoring } from '@/components/editor/useQueryAuthoring';
import { DataBudgetIndicator } from '@/components/editor/DataBudgetIndicator';
import { ReviewPlanPreview } from '@/components/editor/ReviewPlanPreview';
import {
  ResubmissionBanner,
  ResubmissionUnavailable,
} from '@/components/review/ResubmissionBanner';
import { datasourceKeys, getDatasource, listDatasources } from '@/api/datasources';
import { dashboardKeys } from '@/api/dashboard';
import { breakGlassSubmit, getQuery, queryKeys, submitQuery } from '@/api/queries';
import { getBreakGlassEligibility, meKeys } from '@/api/me';
import { apiErrorMessage, datasourceAccessDenial } from '@/utils/apiErrors';
import { showApiError } from '@/utils/showApiError';
import { usePermission } from '@/utils/permissions';
import { shortcutHint } from '@/shortcuts/definitions';
import { useShortcut } from '@/shortcuts/useShortcut';
import { isResubmittable } from '@/utils/resubmission';
import { buildRequestAccessUrl, prefillFromDenial } from '@/pages/access-requests/accessRequestPrefill';
import type { DatasourceAccessDenial, QueryDetail, SubmissionReason } from '@/types/api';
import type { SqlChangeSource } from '@/components/editor/useQueryAuthoring';
import './editor.css';

const SUBMISSION_REASON_BY_SOURCE: Partial<Record<SqlChangeSource, SubmissionReason>> = {
  ai_suggestion: 'AI_SUGGESTION',
  history_suggestion: 'HISTORY_SUGGESTION',
};

/** What a link into the editor may start it from: a dashboard suggestion, *Duplicate*, search. */
interface EditorPreset {
  presetSql?: string;
  datasourceId?: string;
}

const hasEditorPreset = ({ state }: Location) => {
  const preset = state as EditorPreset | null;
  return !!preset?.presetSql || !!preset?.datasourceId;
};

/** Resolves the optional `?resubmit=` before the editor takes its state (#1458). */
export function QueryEditorPage() {
  const [searchParams] = useSearchParams();
  const resubmitId = searchParams.get('resubmit');
  const { key: presetKey } = usePresetKey(hasEditorPreset);
  const userId = useAuthStore((s) => s.user?.id);
  const originalQuery = useQuery({
    queryKey: queryKeys.detail(resubmitId ?? ''),
    queryFn: () => getQuery(resubmitId as string),
    enabled: !!resubmitId,
    // Always read again: *Cancel and edit* arrives here with a cached copy still in review.
    staleTime: 0,
    // A request that is gone or not visible stays so; say it at once.
    retry: false,
  });

  if (resubmitId && !originalQuery.isFetchedAfterMount) {
    return <RouteFallback />;
  }
  const loaded = resubmitId && !originalQuery.isError ? originalQuery.data : undefined;
  // Reviewers and admins can read the query too, but only its submitter may resubmit it.
  const original =
    loaded && loaded.submitted_by.id === userId && isResubmittable(loaded) ? loaded : null;
  return (
    <QueryEditor
      key={resubmitId ?? 'blank'}
      presetKey={presetKey}
      original={original}
      resubmitProblem={
        resubmitId && !original ? <ResubmissionUnavailable error={originalQuery.error} /> : null
      }
    />
  );
}

interface QueryEditorProps {
  /** The caller's own declined query that is being resubmitted. */
  original: QueryDetail | null;
  resubmitProblem: ReactNode;
  /** Changes with each new preset in the navigation state. */
  presetKey: string;
}

/**
 * `original` and `resubmitProblem` are the *initial* state only, so a later refetch changes neither
 * text nor notices.
 */
function QueryEditor({
  original: loadedOriginal,
  resubmitProblem: loadedProblem,
  presetKey,
}: QueryEditorProps) {
  const { t } = useTranslation();
  const { accessRequests } = useGovernanceDomains();
  const [original] = useState(loadedOriginal);
  const [resubmitProblem] = useState(loadedProblem);
  // Dismissing the banner keeps the text and drops the link to the original.
  const [resubmissionOf, setResubmissionOf] = useState(original?.id);
  const location = useLocation();
  const [presetState, setPresetState] = useState(() => location.state as EditorPreset | null);
  const datasourcesQuery = useQuery({
    queryKey: datasourceKeys.list({ size: 100 }),
    queryFn: () => listDatasources({ size: 100 }),
  });
  // The list is one page, so a preset datasource beyond it is read on its own.
  const presetDsId = presetState?.datasourceId;
  const presetListed =
    !presetDsId || (datasourcesQuery.data?.content ?? []).some((d) => d.id === presetDsId);
  const presetDsQuery = useQuery({
    queryKey: datasourceKeys.detail(presetDsId ?? ''),
    queryFn: () => getDatasource(presetDsId as string),
    enabled: datasourcesQuery.isSuccess && !presetListed,
    // Gone or no longer accessible: a retry cannot change that.
    retry: false,
  });
  const presetDs = presetListed ? undefined : presetDsQuery.data;
  const datasources = useMemo(
    () =>
      [...(datasourcesQuery.data?.content ?? []), ...(presetDs ? [presetDs] : [])].filter(
        (d) => d.active,
      ),
    [datasourcesQuery.data, presetDs],
  );
  const userId = useAuthStore((s) => s.user?.id);
  // The page shows the active tab only, so for now there is one (#1498 adds the strip).
  const [tabs, setTabs] = useState(() => {
    const kept = loadEditorTabs(userId) ?? emptyTabsState();
    // A preset (resubmission, dashboard suggestion, Duplicate) wins over a kept draft. One that
    // names no datasource is for the one the user was working on.
    const presetSql = original ? original.sql_text : presetState?.presetSql;
    const datasourceId = original?.datasource.id ?? presetState?.datasourceId;
    return updateTab(kept, kept.activeId, {
      ...(original || presetSql ? { sql: presetSql, justification: original?.justification ?? '' } : {}),
      ...(datasourceId ? { datasourceId } : {}),
    });
  });
  const { id: tabId, datasourceId: selectedDsId, sql, justification } = activeTab(tabs);
  const patchActiveTab = (patch: Partial<EditorTabContent>) =>
    setTabs((state) => updateTab(state, state.activeId, patch));
  const [draftRestored, setDraftRestored] = useState(
    () => !original && !presetState?.presetSql && !isTabBlank(activeTab(tabs)),
  );
  // A remembered datasource that is gone (deleted, deactivated, access revoked) falls back to
  // the first one instead of leaving the editor without a target.
  const dsId =
    (datasources.some((d) => d.id === selectedDsId) ? selectedDsId : datasources[0]?.id) ?? null;
  const ds = datasources.find((d) => d.id === dsId) ?? null;
  const [scheduledFor, setScheduledFor] = useState<Dayjs | null>(null);
  // #627 recurring series — mutually exclusive with scheduledFor (setting one clears the other).
  const [recurrenceMode, setRecurrenceMode] = useState<RecurrenceMode>('none');
  const [recurrenceRule, setRecurrenceRule] = useState('');
  const [recurrenceUntil, setRecurrenceUntil] = useState<Dayjs | null>(null);
  const [submissionReason, setSubmissionReason] = useState<SubmissionReason>('USER_SUBMITTED');
  const [breakGlassOpen, setBreakGlassOpen] = useState(false);
  const [breakGlassJustification, setBreakGlassJustification] = useState('');
  // The last refused submission (#1450), kept with the statement it was about.
  const [refusal, setRefusal] = useState<{ denial: DatasourceAccessDenial; sql: string } | null>(
    null,
  );
  // A preset followed from the editor itself (search, #1479) changes only what it names, so the
  // justification and the schedule stay.
  const [appliedPreset, setAppliedPreset] = useState(presetKey);
  if (presetKey !== appliedPreset) {
    const next = location.state as EditorPreset | null;
    setAppliedPreset(presetKey);
    setPresetState(next);
    if (next?.datasourceId) patchActiveTab({ datasourceId: next.datasourceId });
    if (next?.presetSql) {
      patchActiveTab({ sql: next.presetSql });
      setSubmissionReason('USER_SUBMITTED');
      setDraftRestored(false);
    }
  }
  // Said out loud, because the statement now points at another database than it was meant for.
  const presetDsUnavailable = !!presetDsId && selectedDsId === presetDsId && dsId !== presetDsId;
  const canAddDatasource = usePermission('DATASOURCE_MANAGE');
  const { message } = App.useApp();
  const navigate = useNavigate();
  const queryClient = useQueryClient();

  const authoring = useQueryAuthoring({
    ds,
    sql,
    onSqlChange: (next, source) => {
      patchActiveTab({ sql: next });
      // Provenance follows the draft's origin and survives the required re-analysis. A manual edit,
      // a template or a text-to-SQL draft is the analyst's own work; the two suggestion sources stay
      // distinct so AI-suggestion adoption (#451/#498) and history-suggestion adoption (#776) can
      // be told apart in the audit trail.
      setSubmissionReason(SUBMISSION_REASON_BY_SOURCE[source] ?? 'USER_SUBMITTED');
    },
  });

  // Closed in storage only: the text stays on screen until the navigation away from it is done.
  const closeSubmittedTab = (id: string) => saveEditorTabs(userId, closeTab(tabs, id));

  const refreshAfterSubmission = () => {
    void queryClient.invalidateQueries({ queryKey: queryKeys.lists() });
    // Read again now, not on the way back: the dashboard would first show its old numbers, and
    // *Submit your first query* as still to do (#1470).
    void queryClient.invalidateQueries({ queryKey: dashboardKeys.summary(), refetchType: 'all' });
  };

  const submitMutation = useMutation({
    mutationFn: () =>
      submitQuery({
        datasource_id: ds!.id,
        sql,
        justification,
        scheduled_for: scheduledFor ? scheduledFor.toISOString() : null,
        submission_reason: submissionReason,
        recurrence_rule: recurrenceMode !== 'none' && recurrenceRule ? recurrenceRule : null,
        recurrence_until:
          recurrenceMode !== 'none' && recurrenceUntil ? recurrenceUntil.toISOString() : null,
        ...(resubmissionOf ? { resubmission_of: resubmissionOf } : {}),
      }),
    // The statement as submitted: the editor may have moved on by the time the answer arrives.
    onMutate: () => ({ sql, tabId }),
    onSuccess: (created, _variables, context) => {
      refreshAfterSubmission();
      // The original now names the query that replaced it.
      if (original) {
        void queryClient.invalidateQueries({
          queryKey: queryKeys.detail(original.id),
          exact: true,
        });
      }
      closeSubmittedTab(context.tabId);
      message.success({
        content: t('editor.submit_success', { id: created.id }),
        duration: 2.5,
      });
      navigate(`/queries/${created.id}`);
    },
    onError: (err, _variables, context) => {
      showApiError(message, err, (e) => apiErrorMessage(e, () => t('editor.submit_error')));
      const denial = datasourceAccessDenial(err);
      setRefusal(denial && context ? { denial, sql: context.sql } : null);
    },
  });
  // Shown only for the statement and datasource it answers, so an edit or a switch clears it.
  const accessDenial =
    refusal && refusal.sql === sql && refusal.denial.datasource_id === dsId
      ? refusal.denial
      : null;

  const breakGlassEligibilityQuery = useQuery({
    queryKey: meKeys.breakGlass,
    queryFn: getBreakGlassEligibility,
  });
  const breakGlassEligible = (breakGlassEligibilityQuery.data?.eligible_datasources ?? []).some(
    (e) => e.datasource_id === dsId,
  );

  const breakGlassMutation = useMutation({
    mutationFn: () =>
      breakGlassSubmit({ datasource_id: ds!.id, sql, justification: breakGlassJustification }),
    onMutate: () => ({ tabId }),
    onSuccess: (result, _variables, context) => {
      refreshAfterSubmission();
      closeSubmittedTab(context.tabId);
      message.success({ content: t('editor.break_glass_success'), duration: 2.5 });
      setBreakGlassOpen(false);
      setBreakGlassJustification('');
      navigate(`/queries/${result.id}`);
    },
    onError: (err) => {
      showApiError(message, err, (e) => apiErrorMessage(e, () => t('editor.break_glass_error')));
    },
  });

  const sqlNonEmpty = sql.trim().length > 0;
  const submitGatedByAnalysis = authoring.aiSupported && !authoring.hasFreshAnalysis;
  const blockingFindings = authoring.sqlReview.blockingCount;
  const scheduleInPast = !!scheduledFor && !scheduledFor.isAfter(dayjs());
  // #627: a recurring submission needs a rule and a future end time; mirror the backend rules.
  const recurring = recurrenceMode !== 'none';
  const recurrenceInvalid = isRecurrenceInvalid(recurrenceMode, recurrenceRule, recurrenceUntil);
  const canSubmit =
    sqlNonEmpty &&
    !submitMutation.isPending &&
    !submitGatedByAnalysis &&
    !scheduleInPast &&
    !recurrenceInvalid;

  useEffect(() => {
    saveEditorTabs(userId, updateTab(tabs, tabs.activeId, { datasourceId: dsId }));
  }, [userId, dsId, tabs]);

  // The guards are inside the handlers, not in `enabled`: a gated chord must still be taken, or
  // CodeMirror's own Mod-Enter would add a blank line to the statement.
  const editorShown = ds !== null && !datasourcesQuery.isError;
  useShortcut(
    'editor.submit',
    () => { if (canSubmit && ds) submitMutation.mutate(); },
    { enabled: editorShown },
  );
  useShortcut(
    'editor.analyze',
    () => { if (authoring.aiSupported && authoring.canAnalyze) authoring.analyze(); },
    { enabled: editorShown, listed: authoring.aiSupported },
  );
  useShortcut(
    'editor.dry_run',
    () => { if (authoring.canDryRun) authoring.dryRun(); },
    { enabled: editorShown },
  );
  // Listed only: `SqlEditor` binds the key itself and formats with the cursor in the text.
  useShortcut('editor.format', () => false, { enabled: editorShown && authoring.canFormat });

  const discardDraft = () => {
    clearEditorTabs(userId);
    patchActiveTab({ sql: '', justification: '' });
    setDraftRestored(false);
  };

  if (datasourcesQuery.isLoading || presetDsQuery.isLoading) {
    return <RouteFallback />;
  }

  if (datasourcesQuery.isError) {
    // Not "you have no datasource": the list could not be read, so nothing is known about access.
    return (
      <EmptyState
        icon={<WarningOutlined />}
        title={t('datasources.list.error')}
        action={
          <Button onClick={() => void datasourcesQuery.refetch()}>{t('common.retry')}</Button>
        }
      />
    );
  }

  if (!ds) {
    return (
      <EmptyState
        title={t('editor.no_datasource_title')}
        description={
          canAddDatasource
            ? t('datasources.list.empty')
            : accessRequests
              ? t('editor.no_datasource_description')
              : t('editor.no_datasource_description_ask_admin')
        }
        action={
          canAddDatasource ? (
            <Button type="primary" onClick={() => navigate('/datasources/new')}>
              {t('datasources.list.add_button')}
            </Button>
          ) : accessRequests ? (
            <Button type="primary" onClick={() => navigate(buildRequestAccessUrl())}>
              {t('editor.request_access')}
            </Button>
          ) : undefined
        }
      />
    );
  }

  return (
    <Page>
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
                disabled={!sqlNonEmpty}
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
                  submitMutation.isPending ? <LoadingOutlined /> : <PlayCircleOutlined />
                }
                disabled={!canSubmit}
                onClick={() => submitMutation.mutate()}
              >
                {submitMutation.isPending
                  ? t('editor.submitting_button')
                  : t('editor.submit_button')}
                <span className="kbd af-editor-kbd" aria-hidden>{shortcutHint('editor.submit')}</span>
              </Button>
            </Tooltip>
          </>
        }
      />
      {(resubmitProblem || (original && resubmissionOf)) && (
        <div className="u-px-gutter u-py-3">
          {resubmitProblem}
          {original && resubmissionOf && (
            <ResubmissionBanner
              source={original}
              decisions={original.review_decisions}
              originalPath={`/queries/${original.id}`}
              warning={
                datasources.some((d) => d.id === original.datasource.id)
                  ? undefined
                  : t('resubmission.datasource_unavailable', { name: original.datasource.name })
              }
              onDismiss={() => setResubmissionOf(undefined)}
            />
          )}
        </div>
      )}
      <QueryAuthoringPanel
        authoring={authoring}
        ds={ds}
        datasources={datasources}
        onChangeDs={(id) => patchActiveTab({ datasourceId: id })}
        sql={sql}
        footer={
          <>
            {presetDsUnavailable && (
              <Alert
                type="warning"
                showIcon
                title={t('editor.preset_datasource_unavailable', { name: ds.name })}
              />
            )}
            {draftRestored && (
              <Alert
                type="info"
                showIcon
                closable={{ onClose: () => setDraftRestored(false) }}
                title={t('editor.draft_restored')}
                action={
                  <Button size="small" onClick={discardDraft}>
                    {t('editor.draft_discard')}
                  </Button>
                }
              />
            )}
            {accessDenial && (
              <Alert
                type="warning"
                showIcon
                data-testid="access-denied-alert"
                title={accessDenial.detail ?? t('editor.submit_error')}
                description={
                  !accessDenial.requestable
                    ? t('editor.access_denied_ask_admin')
                    : accessRequests
                      ? undefined
                      : t('editor.access_denied_ask_admin_for_access')
                }
                action={
                  accessDenial.requestable && accessRequests ? (
                    <Button
                      size="small"
                      onClick={() => navigate(buildRequestAccessUrl(prefillFromDenial(accessDenial)))}
                    >
                      {t('editor.request_access')}
                    </Button>
                  ) : undefined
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
                onChange={(e) => patchActiveTab({ justification: e.target.value })}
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
                  setScheduledFor(value);
                  // One-time scheduling and recurrence are mutually exclusive (#627).
                  if (value) {
                    setRecurrenceMode('none');
                    setRecurrenceRule('');
                    setRecurrenceUntil(null);
                  }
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
                setRecurrenceMode(mode);
                if (mode !== 'none') {
                  setScheduledFor(null);
                }
              }}
              rule={recurrenceRule}
              onRuleChange={setRecurrenceRule}
              until={recurrenceUntil}
              onUntilChange={setRecurrenceUntil}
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
        onCancel={() => setBreakGlassOpen(false)}
        onOk={() => breakGlassMutation.mutate()}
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
      </Modal>
    </Page>
  );
}
