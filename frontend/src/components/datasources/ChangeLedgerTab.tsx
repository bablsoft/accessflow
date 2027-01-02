import { Alert, App, Button, Form, InputNumber, Skeleton, Switch } from 'antd';
import { CheckOutlined } from '@ant-design/icons';
import axios from 'axios';
import {
  useMutation,
  useQuery,
  useQueryClient,
  type UseQueryResult,
} from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { FormActions, UnsavedChangesGuard, useDirtyState } from '@/components/layout';
import { LoadError } from '@/components/common/LoadError';
import { useLoadFailure, type LoadFailure } from '@/hooks/useLoadFailure';
import { ChangeLedgerPurgeSection } from './ChangeLedgerPurgeSection';
import {
  changeLedgerKeys,
  getChangeLedgerSettings,
  updateChangeLedgerSettings,
} from '@/api/changeLedger';
import { apiErrorMessage } from '@/utils/apiErrors';
import { showApiError } from '@/utils/showApiError';
import type { ChangeLedgerSettings, UpdateChangeLedgerSettingsInput } from '@/types/api';

// Mirror the server's request constraints (UpdateChangeLedgerSettingsRequest).
const MAX_ROWS = 100_000;
const MAX_RETENTION_DAYS = 3650;

type FormValues = Omit<UpdateChangeLedgerSettingsInput, 'version'>;

export function ChangeLedgerTab({ dsId }: { dsId: string }) {
  const { t } = useTranslation();
  const settingsQuery = useQuery({
    queryKey: changeLedgerKeys.settings(dsId),
    queryFn: () => getChangeLedgerSettings(dsId),
    // The form keeps the version it was opened with; a refetch must not swap it mid-edit.
    refetchOnWindowFocus: false,
    refetchOnReconnect: false,
  });
  const failure = useLoadFailure(settingsQuery);
  const settings = settingsQuery.data;

  return (
    <div className="u-p-gutter">
      <div className="u-mb-4">
        <div className="u-fw-600">{t('datasources.settings.change_ledger.title')}</div>
        <div className="muted u-text-xs u-max-w-text">
          {t('datasources.settings.change_ledger.description')}
        </div>
      </div>
      {failure && !settings ? (
        <LoadError
          title={t('datasources.settings.change_ledger.load_error')}
          error={failure.error}
          onRetry={failure.retry}
          retrying={failure.retrying}
        />
      ) : !settings ? (
        <Skeleton active paragraph={{ rows: 5 }} />
      ) : !settings.supported && !settings.enabled ? (
        <Alert type="info" showIcon title={t('datasources.settings.change_ledger.unsupported')} />
      ) : (
        // Keyed by version, so a saved or reloaded copy starts a fresh, clean form.
        <SettingsForm
          key={settings.version ?? 'new'}
          dsId={dsId}
          settings={settings}
          failure={failure}
          refetch={settingsQuery.refetch}
        />
      )}
      {(settings?.supported || settings?.enabled) && <ChangeLedgerPurgeSection dsId={dsId} />}
    </div>
  );
}

function SettingsForm({
  dsId,
  settings,
  failure,
  refetch,
}: {
  dsId: string;
  settings: ChangeLedgerSettings;
  failure: LoadFailure | null;
  refetch: UseQueryResult<ChangeLedgerSettings>['refetch'];
}) {
  const { t } = useTranslation();
  const { message, modal } = App.useApp();
  const queryClient = useQueryClient();
  const [form] = Form.useForm<FormValues>();
  const { dirty, markDirty, markClean } = useDirtyState();

  /** Their version replaces what was typed, so say so. When the read fails, what was typed stays. */
  const reload = async () => {
    const latest = await refetch();
    if (!latest.isSuccess || latest.data.version === settings.version) return;
    markClean();
    message.warning(t('datasources.settings.change_ledger.reloaded_after_conflict'));
  };

  const saveMutation = useMutation({
    mutationFn: (input: UpdateChangeLedgerSettingsInput) => updateChangeLedgerSettings(dsId, input),
    onSuccess: (saved) => {
      markClean();
      queryClient.setQueryData(changeLedgerKeys.settings(dsId), saved);
      message.success(t('datasources.settings.change_ledger.save_success'));
    },
    onError: (err) => {
      showApiError(message, err, (e) =>
        apiErrorMessage(e, () => t('datasources.settings.change_ledger.save_error')),
      );
      if (axios.isAxiosError(err) && err.response?.status === 409) {
        // Someone else saved first.
        void reload();
      }
    },
  });

  const onFinish = (values: FormValues) => {
    const input = { ...values, version: settings.version ?? null };
    if (values.enabled === settings.enabled) {
      saveMutation.mutate(input);
      return;
    }
    const action = values.enabled ? 'enable' : 'disable';
    modal.confirm({
      title: t(`datasources.settings.change_ledger.confirm_${action}_title` as const),
      content: t(`datasources.settings.change_ledger.confirm_${action}_body` as const),
      okText: t(`datasources.settings.change_ledger.confirm_${action}_ok` as const),
      okButtonProps: { danger: !values.enabled },
      cancelText: t('common.cancel'),
      // Close on failure too: after a 409 the dialog holds a stale version. onError has reported it.
      onOk: () => saveMutation.mutateAsync(input).catch(() => undefined),
    });
  };

  return (
    <Form<FormValues>
      form={form}
      layout="vertical"
      initialValues={{
        enabled: settings.enabled,
        max_rows: settings.max_rows,
        retention_days: settings.retention_days,
        reject_unrecordable: settings.reject_unrecordable,
      }}
      onValuesChange={markDirty}
      onFinish={onFinish}
      className="u-max-w-text"
    >
      <UnsavedChangesGuard when={dirty} tabs />
      {failure && (
        <div className="u-mb-4">
          <LoadError
            title={t('datasources.settings.change_ledger.load_error')}
            error={failure.error}
            onRetry={() => void reload()}
            retrying={failure.retrying}
          />
        </div>
      )}
      <Form.Item
        name="enabled"
        valuePropName="checked"
        label={t('datasources.settings.change_ledger.label_enabled')}
        extra={t('datasources.settings.change_ledger.help_enabled')}
      >
        <Switch />
      </Form.Item>
      <Form.Item
        name="reject_unrecordable"
        valuePropName="checked"
        label={t('datasources.settings.change_ledger.label_reject_unrecordable')}
        extra={t('datasources.settings.change_ledger.help_reject_unrecordable')}
      >
        <Switch />
      </Form.Item>
      <Form.Item
        name="max_rows"
        label={t('datasources.settings.change_ledger.label_max_rows')}
        extra={t('datasources.settings.change_ledger.help_max_rows')}
        rules={[{ required: true, type: 'number', min: 1, max: MAX_ROWS }]}
      >
        <InputNumber precision={0} />
      </Form.Item>
      <Form.Item
        name="retention_days"
        label={t('datasources.settings.change_ledger.label_retention_days')}
        extra={t('datasources.settings.change_ledger.help_retention_days')}
        rules={[{ required: true, type: 'number', min: 1, max: MAX_RETENTION_DAYS }]}
      >
        <InputNumber precision={0} />
      </Form.Item>
      <FormActions dirty={dirty}>
        <Button
          type="primary"
          icon={<CheckOutlined />}
          htmlType="submit"
          loading={saveMutation.isPending}
        >
          {t('common.save_changes')}
        </Button>
      </FormActions>
    </Form>
  );
}
