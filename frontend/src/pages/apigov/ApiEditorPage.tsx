import { useEffect, useMemo, useState, type ReactNode } from 'react';
import { Alert, App, Button, DatePicker, Input, Select, Space } from 'antd';
import dayjs, { type Dayjs } from 'dayjs';
import { useLocation, useNavigate, useSearchParams, type Location } from 'react-router-dom';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { useDocumentTitle } from '@/hooks/useDocumentTitle';
import { Page } from '@/components/layout';
import { PageHeader } from '@/components/common/PageHeader';
import { apiConnectorKeys, listApiConnectors } from '@/api/apiConnectors';
import { apiCallTemplateKeys, getApiCallTemplate } from '@/api/apiCallTemplates';
import {
  apiRequestKeys,
  getApiRequest,
  getApiRequestComposition,
  submitApiRequest,
} from '@/api/apiRequests';
import { apiErrorMessage } from '@/utils/apiErrors';
import { showApiError } from '@/utils/showApiError';
import { useMountedRef } from '@/hooks/useMountedRef';
import { ApiErrorNotice } from '@/components/common/ApiErrorNotice';
import { ApiAuthoringPanel } from '@/components/apigov/ApiAuthoringPanel';
import {
  apiConnectorVariableKeys,
  listApiConnectorVariableSummaries,
} from '@/api/apiConnectorVariables';
import { useApiAuthoring, type ApiAuthoringValue } from '@/components/apigov/useApiAuthoring';
import { SaveApiCallTemplateModal } from '@/components/apigov/SaveApiCallTemplateModal';
import { RecurrencePicker } from '@/components/editor/RecurrencePicker';
import {
  ResubmissionBanner,
  ResubmissionUnavailable,
} from '@/components/review/ResubmissionBanner';
import { useAuthStore } from '@/store/authStore';
import {
  compositionFromSaved,
  compositionToSubmit,
  newComposition,
} from '@/utils/apiRequestComposition';
import { isRecurrenceInvalid, type RecurrenceMode } from '@/utils/recurrence';
import { isResubmittable } from '@/utils/resubmission';
import { usePresetKey } from '@/hooks/usePresetKey';
import type {
  ApiCallTemplate,
  ApiConnector,
  ApiRequest,
  StoredApiRequestComposition,
  SubmitApiRequestInput,
} from '@/types/api';

const connectorIdOf = ({ state }: Location) =>
  (state as { connectorId?: string } | null)?.connectorId;
const hasConnectorPreset = (location: Location) => !!connectorIdOf(location);

/**
 * Resolves what the editor starts from: `?resubmit=` (#1458), else `?template=`, else the connector
 * named by the navigation state (search, #1479), else nothing.
 */
export default function ApiEditorPage() {
  const { t } = useTranslation();
  // Also while there is nothing but a message to show, and so no `PageHeader`.
  useDocumentTitle(t('apiGov.editor.title'));
  const [searchParams] = useSearchParams();
  const resubmitId = searchParams.get('resubmit');
  const templateId = resubmitId ? null : searchParams.get('template');
  const presetConnectorId = connectorIdOf(useLocation());
  const { key: presetKey } = usePresetKey(hasConnectorPreset);

  const connectorsQuery = useQuery({
    queryKey: apiConnectorKeys.list({ size: 100 }),
    queryFn: () => listApiConnectors({ size: 100 }),
  });
  // A cached copy may predate a restore, and the editor reads the template only once.
  const templateQuery = useQuery({
    queryKey: apiCallTemplateKeys.detail(templateId ?? ''),
    queryFn: () => getApiCallTemplate(templateId as string),
    enabled: !!templateId,
    staleTime: 0,
  });

  if (connectorsQuery.isLoading) {
    return <EditorNotice text={t('apiGov.editor.loading')} />;
  }
  const connectors = connectorsQuery.data?.content ?? [];
  if (connectors.length === 0) {
    return <EditorNotice text={t('apiGov.editor.noConnectors')} />;
  }
  if (resubmitId) {
    return <ResubmitApiEditor key={resubmitId} requestId={resubmitId} connectors={connectors} />;
  }
  if (templateId && !templateQuery.isFetchedAfterMount) {
    return <EditorNotice text={t('apiGov.editor.loadingTemplate')} />;
  }
  return (
    <ApiEditor
      key={templateId ?? 'blank'}
      presetConnectorId={presetConnectorId}
      presetKey={presetKey}
      resubmission={null}
      connectors={connectors}
      template={templateId && !templateQuery.isError ? (templateQuery.data ?? null) : null}
      templateFailed={!!templateId && templateQuery.isError}
    />
  );
}

interface ResubmitProps {
  requestId: string;
  connectors: ApiConnector[];
}

/**
 * Loads the original once, then opens the editor. The loader unmounts with its queries, so nothing
 * read later can replace what the user typed, and the stored call is not read again.
 */
function ResubmitApiEditor({ requestId, connectors }: ResubmitProps) {
  const [loaded, setLoaded] = useState<LoadedResubmission | null>(null);
  if (!loaded) {
    return <ResubmissionLoader requestId={requestId} connectors={connectors} onLoaded={setLoaded} />;
  }
  return (
    <ApiEditor
      resubmission={loaded.resubmission}
      resubmitProblem={
        loaded.resubmission ? null : <ResubmissionUnavailable error={loaded.error} />
      }
      connectors={connectors}
      template={null}
      templateFailed={false}
    />
  );
}

function ResubmissionLoader({
  requestId,
  connectors,
  onLoaded,
}: ResubmitProps & { onLoaded: (loaded: LoadedResubmission) => void }) {
  const { t } = useTranslation();
  const userId = useAuthStore((s) => s.user?.id);
  const originalQuery = useQuery({
    queryKey: apiRequestKeys.detail(requestId),
    queryFn: () => getApiRequest(requestId),
    staleTime: 0,
    // A request that is gone or not visible stays so; say it at once.
    retry: false,
  });
  const read =
    originalQuery.isFetchedAfterMount && !originalQuery.isError ? originalQuery.data : undefined;
  // Reviewers and admins can read the request too, but only its submitter may resubmit it.
  const original = read && read.submitted_by === userId && isResubmittable(read) ? read : null;
  // Without the connector there is nothing to compose for, so the stored call is not read at all.
  const readComposition =
    original != null && connectors.some((c) => c.id === original.connector_id);
  const compositionQuery = useQuery({
    queryKey: apiRequestKeys.composition(requestId),
    queryFn: () => getApiRequestComposition(requestId),
    enabled: readComposition,
    staleTime: 0,
    // The stored headers and body may hold credentials.
    gcTime: 0,
    retry: false,
  });

  const ready =
    originalQuery.isFetchedAfterMount && (!readComposition || compositionQuery.isFetchedAfterMount);
  const error = originalQuery.error ?? compositionQuery.error;
  const composition = readComposition ? (compositionQuery.data ?? null) : null;
  useEffect(() => {
    if (!ready) return;
    onLoaded({ resubmission: original && !error ? { original, composition } : null, error });
  }, [ready, original, composition, error, onLoaded]);

  return <EditorNotice text={t('resubmission.loading')} />;
}

function EditorNotice({ text }: { text: string }) {
  return (
    <div className="u-p-10 u-text-center">
      <div className="muted">{text}</div>
    </div>
  );
}

interface Resubmission {
  original: ApiRequest;
  /** Null when the connector is no longer available to the submitter: nothing is prefilled. */
  composition: StoredApiRequestComposition | null;
}

/** `resubmission` is null when the request could not be read or may not be resubmitted. */
interface LoadedResubmission {
  resubmission: Resubmission | null;
  error: unknown;
}

interface ApiEditorProps {
  connectors: ApiConnector[];
  resubmission: Resubmission | null;
  resubmitProblem?: ReactNode;
  presetConnectorId?: string;
  /** Changes with each new preset; the call typed so far is kept (#1479). */
  presetKey?: string;
  template: ApiCallTemplate | null;
  templateFailed: boolean;
}

/** What was loaded is the *initial* state only, so a later refetch never overwrites an edit. */
function ApiEditor({
  connectors,
  resubmission: loadedResubmission,
  resubmitProblem,
  presetConnectorId,
  presetKey,
  template: loaded,
  templateFailed: failed,
}: ApiEditorProps) {
  const { t } = useTranslation();
  const { message } = App.useApp();
  const navigate = useNavigate();

  const [template] = useState(loaded);
  const [templateFailed] = useState(failed);
  const [resubmission] = useState(loadedResubmission);
  // Dismissing the banner keeps the call and drops the link to the original.
  const [resubmissionOf, setResubmissionOf] = useState(resubmission?.original.id);
  const saved = resubmission ? resubmission.composition : template;
  const pinned = connectors.find((c) => c.id === saved?.connector_id);
  const [connectorId, setConnectorId] = useState<string | undefined>(
    pinned?.id ?? connectors.find((c) => c.id === presetConnectorId)?.id,
  );
  const [justification, setJustification] = useState(resubmission?.composition?.justification ?? '');
  const [scheduledFor, setScheduledFor] = useState<Dayjs | null>(null);
  // #979: a recurring series excludes a one-time schedule; setting one clears the other.
  const [recurrenceMode, setRecurrenceMode] = useState<RecurrenceMode>('none');
  const [recurrenceRule, setRecurrenceRule] = useState('');
  const [recurrenceUntil, setRecurrenceUntil] = useState<Dayjs | null>(null);
  const [saveOpen, setSaveOpen] = useState(false);
  const mounted = useMountedRef();
  const [submitFailure, setSubmitFailure] = useState<{
    error: unknown;
    request: SubmitApiRequestInput;
    at: number;
  } | null>(null);
  const [value, setValue] = useState<ApiAuthoringValue>(() =>
    saved
      ? {
          operationId: pinned ? (saved.operation_id ?? null) : null,
          verb: saved.verb,
          requestPath: saved.request_path,
          composition: compositionFromSaved(saved),
        }
      : { operationId: null, verb: 'GET', requestPath: '', composition: newComposition() },
  );
  const [appliedPreset, setAppliedPreset] = useState(presetKey);
  if (presetKey !== appliedPreset) {
    setAppliedPreset(presetKey);
    if (connectors.some((c) => c.id === presetConnectorId)) {
      // As picking it by hand does: an operation belongs to one connector.
      setConnectorId(presetConnectorId);
      setValue((prev) => ({ ...prev, operationId: null }));
    }
  }
  const connector = connectors.find((c) => c.id === connectorId) ?? null;

  // AF-613: the submitter-safe projection, so the composer can offer per-request overrides.
  const variablesQuery = useQuery({
    queryKey: apiConnectorVariableKeys.summary(connectorId ?? ''),
    queryFn: () => listApiConnectorVariableSummaries(connectorId as string),
    enabled: !!connectorId,
  });

  const authoring = useApiAuthoring({ connector, value, onChange: setValue });

  const scheduleInPast = !!scheduledFor && !scheduledFor.isAfter(dayjs());
  const recurring = recurrenceMode !== 'none';
  const recurrenceInvalid = isRecurrenceInvalid(recurrenceMode, recurrenceRule, recurrenceUntil);
  const hasCall = !!value.verb && !!value.requestPath;

  const queryClient = useQueryClient();
  // What Submit sends now: another object after every edit of it.
  const request = useMemo<SubmitApiRequestInput>(
    () => ({
      connector_id: connectorId as string,
      operation_id: value.operationId,
      verb: value.verb,
      request_path: value.requestPath,
      justification: justification || null,
      scheduled_for: scheduledFor ? scheduledFor.toISOString() : null,
      recurrence_rule: recurring ? recurrenceRule.trim() : null,
      recurrence_until: recurring && recurrenceUntil ? recurrenceUntil.toISOString() : null,
      ...compositionToSubmit(value.composition),
      ...(resubmissionOf ? { resubmission_of: resubmissionOf } : {}),
    }),
    [
      connectorId,
      value,
      justification,
      scheduledFor,
      recurring,
      recurrenceRule,
      recurrenceUntil,
      resubmissionOf,
    ],
  );
  const submitMutation = useMutation({
    mutationFn: (sent: SubmitApiRequestInput) => submitApiRequest(sent),
    onSuccess: (created) => {
      void queryClient.invalidateQueries({ queryKey: apiRequestKeys.lists() });
      // The original now names the request that replaced it. `exact`: the stored call is a child key.
      if (resubmission) {
        void queryClient.invalidateQueries({
          queryKey: apiRequestKeys.detail(resubmission.original.id),
          exact: true,
        });
      }
      message.success(t('apiGov.editor.submitted'));
      navigate(`/api-requests/${created.id}`);
    },
    onMutate: () => setSubmitFailure(null),
    onError: (error, sent) => {
      setSubmitFailure({ error, request: sent, at: Date.now() });
      // Nothing else would say that it failed when the notice is not there.
      if (!mounted.current || sent !== request) {
        showApiError(message, error, (e) => apiErrorMessage(e, () => t('apiGov.error')));
      }
    },
  });
  // Shown only for the call it answers, so an edit clears it.
  const currentFailure = submitFailure?.request === request ? submitFailure : null;
  const canSubmit = !!connectorId && hasCall && !scheduleInPast && !recurrenceInvalid;

  const scheduleHint = () => {
    if (scheduleInPast) return t('apiGov.editor.scheduleInPast');
    return recurring ? t('editor.recurrence_exclusive_note') : t('apiGov.editor.scheduleHint');
  };

  return (
    <Page>
      <PageHeader
        title={t('apiGov.editor.title')}
        subtitle={template ? t('apiGov.editor.fromTemplate', { name: template.name }) : undefined}
        actions={
          <Button onClick={() => navigate('/api-call-templates')}>{t('nav.apiCallTemplates')}</Button>
        }
      />
      {(resubmitProblem || (resubmission && resubmissionOf)) && (
        <div className="u-px-gutter u-py-3">
          {resubmitProblem}
          {resubmission && resubmissionOf && (
            <ResubmissionBanner
              source={resubmission.original}
              decisions={resubmission.original.decisions}
              originalPath={`/api-requests/${resubmission.original.id}`}
              warning={
                resubmission.composition
                  ? undefined
                  : t('resubmission.connector_unavailable', {
                      name: resubmission.original.connector_name ?? '—',
                    })
              }
              onDismiss={() => setResubmissionOf(undefined)}
            />
          )}
        </div>
      )}
      <ApiAuthoringPanel
        authoring={authoring}
        connector={connector}
        value={value}
        onChange={setValue}
        connectorVariables={variablesQuery.data ?? []}
        header={
          <>
            {templateFailed && (
              <Alert type="error" showIcon title={t('apiGov.editor.templateFailed')} />
            )}
            {template?.connector_id && !pinned && (
              <Alert type="warning" showIcon title={t('apiGov.editor.templateConnectorUnavailable')} />
            )}
            <label>
              <div className="muted u-mb-1">{t('apiGov.editor.connector')}</div>
              <Select
                className="u-w-full"
                showSearch={{ optionFilterProp: 'label' }}
                placeholder={t('apiGov.editor.selectConnector')}
                value={connectorId}
                onChange={(v) => {
                  setConnectorId(v);
                  setValue((prev) => ({ ...prev, operationId: null }));
                }}
                options={connectors.map((c) => ({ value: c.id, label: c.name }))}
              />
            </label>
          </>
        }
        footer={
          <>
            <label>
              <div className="muted u-mb-1">{t('apiGov.editor.scheduleFor')}</div>
              <DatePicker
                showTime
                className="u-w-full"
                format="YYYY-MM-DD HH:mm"
                value={scheduledFor}
                onChange={(next) => {
                  setScheduledFor(next);
                  if (next) {
                    setRecurrenceMode('none');
                    setRecurrenceRule('');
                    setRecurrenceUntil(null);
                  }
                }}
              />
              <div className="muted u-mt-1" style={{ color: scheduleInPast ? 'var(--danger)' : undefined }}>
                {scheduleHint()}
              </div>
            </label>

            <RecurrencePicker
              mode={recurrenceMode}
              onModeChange={(mode) => {
                setRecurrenceMode(mode);
                if (mode !== 'none') setScheduledFor(null);
              }}
              rule={recurrenceRule}
              onRuleChange={setRecurrenceRule}
              until={recurrenceUntil}
              onUntilChange={setRecurrenceUntil}
              help={t('apiGov.recurrence.help')}
            />

            <label>
              <div className="muted u-mb-1">{t('apiGov.editor.justification')}</div>
              <Input.TextArea rows={2} value={justification} onChange={(e) => setJustification(e.target.value)} />
            </label>

            {currentFailure && (
              <ApiErrorNotice
                error={currentFailure.error}
                failedAt={currentFailure.at}
                fallback={t('apiGov.error')}
                onRetry={canSubmit ? () => submitMutation.mutate(request) : undefined}
                onDismiss={() => setSubmitFailure(null)}
                testId="submit-error-notice"
              />
            )}

            <Space>
              <Button
                onClick={authoring.analyze}
                loading={authoring.analyzing}
                disabled={!authoring.canAnalyze}
              >
                {t('apiGov.editor.analyze')}
              </Button>
              <Button
                type="primary"
                onClick={() => submitMutation.mutate(request)}
                loading={submitMutation.isPending}
                disabled={!canSubmit}
              >
                {t('apiGov.editor.submit')}
              </Button>
              <Button onClick={() => setSaveOpen(true)} disabled={!hasCall}>
                {t('apiGov.editor.saveAsTemplate')}
              </Button>
            </Space>
          </>
        }
      />
      <SaveApiCallTemplateModal
        open={saveOpen}
        onClose={() => setSaveOpen(false)}
        connector={connector}
        value={value}
      />
    </Page>
  );
}
