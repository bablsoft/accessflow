import { useState } from 'react';
import { Alert, App, Button, DatePicker, Input, Select, Space } from 'antd';
import dayjs, { type Dayjs } from 'dayjs';
import { useNavigate, useSearchParams } from 'react-router-dom';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { Page } from '@/components/layout';
import { PageHeader } from '@/components/common/PageHeader';
import { apiConnectorKeys, listApiConnectors } from '@/api/apiConnectors';
import { apiCallTemplateKeys, getApiCallTemplate } from '@/api/apiCallTemplates';
import { apiRequestKeys, submitApiRequest } from '@/api/apiRequests';
import { apiErrorMessage } from '@/utils/apiErrors';
import { showApiError } from '@/utils/showApiError';
import { ApiAuthoringPanel } from '@/components/apigov/ApiAuthoringPanel';
import {
  apiConnectorVariableKeys,
  listApiConnectorVariableSummaries,
} from '@/api/apiConnectorVariables';
import { useApiAuthoring, type ApiAuthoringValue } from '@/components/apigov/useApiAuthoring';
import { SaveApiCallTemplateModal } from '@/components/apigov/SaveApiCallTemplateModal';
import { RecurrencePicker } from '@/components/editor/RecurrencePicker';
import {
  compositionFromSaved,
  compositionToSubmit,
  newComposition,
} from '@/utils/apiRequestComposition';
import { isRecurrenceInvalid, type RecurrenceMode } from '@/utils/recurrence';
import type { ApiCallTemplate, ApiConnector } from '@/types/api';

/** Resolves the connector list and the optional `?template=` before the editor takes its state. */
export default function ApiEditorPage() {
  const { t } = useTranslation();
  const [searchParams] = useSearchParams();
  const templateId = searchParams.get('template');

  const connectorsQuery = useQuery({
    queryKey: apiConnectorKeys.list({ size: 100 }),
    queryFn: () => listApiConnectors({ size: 100 }),
  });
  // A cached copy may predate a restore, and the editor reads the template only once.
  const templateQuery = useQuery({
    queryKey: apiCallTemplateKeys.detail(templateId ?? ''),
    queryFn: () => getApiCallTemplate(templateId as string),
    enabled: !!templateId,
    refetchOnMount: 'always',
  });

  if (connectorsQuery.isLoading) {
    return <EditorNotice text={t('apiGov.editor.loading')} />;
  }
  const connectors = connectorsQuery.data?.content ?? [];
  if (connectors.length === 0) {
    return <EditorNotice text={t('apiGov.editor.noConnectors')} />;
  }
  if (templateId && !templateQuery.isFetchedAfterMount) {
    return <EditorNotice text={t('apiGov.editor.loadingTemplate')} />;
  }
  return (
    <ApiEditor
      key={templateId ?? 'blank'}
      connectors={connectors}
      template={templateId && !templateQuery.isError ? (templateQuery.data ?? null) : null}
      templateFailed={!!templateId && templateQuery.isError}
    />
  );
}

function EditorNotice({ text }: { text: string }) {
  return (
    <div className="u-p-10 u-text-center">
      <div className="muted">{text}</div>
    </div>
  );
}

interface ApiEditorProps {
  connectors: ApiConnector[];
  template: ApiCallTemplate | null;
  templateFailed: boolean;
}

/** The template is the *initial* state only, so a later refetch never overwrites an edit. */
function ApiEditor({ connectors, template: loaded, templateFailed: failed }: ApiEditorProps) {
  const { t } = useTranslation();
  const { message } = App.useApp();
  const navigate = useNavigate();

  const [template] = useState(loaded);
  const [templateFailed] = useState(failed);
  const pinned = connectors.find((c) => c.id === template?.connector_id);
  const [connectorId, setConnectorId] = useState<string | undefined>(pinned?.id);
  const [justification, setJustification] = useState('');
  const [scheduledFor, setScheduledFor] = useState<Dayjs | null>(null);
  // #979: a recurring series excludes a one-time schedule; setting one clears the other.
  const [recurrenceMode, setRecurrenceMode] = useState<RecurrenceMode>('none');
  const [recurrenceRule, setRecurrenceRule] = useState('');
  const [recurrenceUntil, setRecurrenceUntil] = useState<Dayjs | null>(null);
  const [saveOpen, setSaveOpen] = useState(false);
  const [value, setValue] = useState<ApiAuthoringValue>(() =>
    template
      ? {
          operationId: pinned ? (template.operation_id ?? null) : null,
          verb: template.verb,
          requestPath: template.request_path,
          composition: compositionFromSaved(template),
        }
      : { operationId: null, verb: 'GET', requestPath: '', composition: newComposition() },
  );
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
  const submitMutation = useMutation({
    mutationFn: () => {
      const parts = compositionToSubmit(value.composition);
      return submitApiRequest({
        connector_id: connectorId as string,
        operation_id: value.operationId,
        verb: value.verb,
        request_path: value.requestPath,
        justification: justification || null,
        scheduled_for: scheduledFor ? scheduledFor.toISOString() : null,
        recurrence_rule: recurring ? recurrenceRule.trim() : null,
        recurrence_until: recurring && recurrenceUntil ? recurrenceUntil.toISOString() : null,
        ...parts,
      });
    },
    onSuccess: (created) => {
      void queryClient.invalidateQueries({ queryKey: apiRequestKeys.lists() });
      message.success(t('apiGov.editor.submitted'));
      navigate(`/api-requests/${created.id}`);
    },
    onError: (err) => showApiError(message, err, (e) => apiErrorMessage(e, () => t('apiGov.error'))),
  });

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
                onClick={() => submitMutation.mutate()}
                loading={submitMutation.isPending}
                disabled={!connectorId || !hasCall || scheduleInPast || recurrenceInvalid}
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
