import { useEffect, useRef } from 'react';
import { Alert, App, Button, Form, Select, Skeleton, Space, Switch, TimePicker, Tooltip } from 'antd';
import type { TimePickerProps } from 'antd';
import type { ColumnsType } from 'antd/es/table';
import { LockOutlined } from '@ant-design/icons';
import { isAxiosError } from 'axios';
import dayjs, { type Dayjs } from 'dayjs';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import {
  getNotificationPreferences,
  notificationPreferenceKeys,
  updateNotificationPreferences,
} from '@/api/notificationPreferences';
import { LoadError } from '@/components/common/LoadError';
import { DataTable, Section, UnsavedChangesGuard, useDirtyState } from '@/components/layout';
import { PushApprovalsToggle } from '@/components/review/PushApprovalsToggle';
import { useDigestSubscription } from '@/hooks/useDigestSubscription';
import type { NotificationCategoryPreference, NotificationPreferences } from '@/types/api';
import { apiErrorMessage } from '@/utils/apiErrors';
import { notificationCategoryLabel, notificationEmailModeLabel } from '@/utils/enumLabels';
import { isPushSupported } from '@/utils/push';
import { showApiError } from '@/utils/showApiError';
import { browserTimezone, timezoneOptions } from '@/utils/timezones';
import {
  emailModesFor,
  hasDeliveryPath,
  hasDigestCategory,
  toFormValues,
  toUpdateInput,
  type NotificationPreferencesFormValues,
} from './notificationPreferencesForm';

// Mirrors the server's constraint (UpdateNotificationPreferencesRequest).
const MAX_TIMEZONE = 64;

const CONFLICT_NOTICE_SECONDS = 10;

const DIGEST_HOURS = Array.from({ length: 24 }, (_, hour) => ({
  value: hour,
  label: `${String(hour).padStart(2, '0')}:00`,
}));

// The form keeps `HH:mm` strings; only the picker works with Dayjs.
const timeField = {
  getValueProps: (value: string | null | undefined) => ({
    value: value ? dayjs(`2000-01-01T${value}`) : null,
  }),
  normalize: (value: Dayjs | null) => value?.format('HH:mm') ?? null,
};

const timePickerProps: TimePickerProps = {
  format: 'HH:mm',
  minuteStep: 15,
  needConfirm: false,
  // Enter confirms the time. Without this it also submits the form, with the other time still unset.
  onKeyDown: (event) => {
    if (event.key === 'Enter') event.preventDefault();
  },
};

export function NotificationPreferencesSection() {
  const { t } = useTranslation();
  const query = useQuery({
    queryKey: notificationPreferenceKeys.current(),
    queryFn: getNotificationPreferences,
  });

  return (
    <Space orientation="vertical" size="middle" className="u-w-full">
      <Alert type="info" showIcon title={t('profile.notifications.scope_note')} />
      {query.data ? (
        <PreferencesForm
          preferences={query.data}
          reload={async () => {
            const { data, isSuccess } = await query.refetch();
            return isSuccess ? data : undefined;
          }}
        />
      ) : query.isError ? (
        <LoadError
          title={t('profile.notifications.load_error')}
          error={query.error}
          onRetry={() => void query.refetch()}
          retrying={query.isFetching}
        />
      ) : (
        <Skeleton active />
      )}
      <RelatedSwitches />
    </Space>
  );
}

interface PreferencesFormProps {
  preferences: NotificationPreferences;
  /** Reads the settings again; undefined when that fails. */
  reload: () => Promise<NotificationPreferences | undefined>;
}

function PreferencesForm({ preferences, reload }: PreferencesFormProps) {
  const { t } = useTranslation();
  const { message } = App.useApp();
  const queryClient = useQueryClient();
  const [form] = Form.useForm<NotificationPreferencesFormValues>();
  const { dirty, markDirty, markClean } = useDirtyState();
  const categories = Form.useWatch('categories', { form, preserve: true });
  const quietHoursEnabled = Form.useWatch('quiet_hours_enabled', form);

  // The copy the form was filled with. A newer one that arrives while there are unsaved edits is
  // held back, so nothing typed is lost; saving then answers 409 instead of overwriting it.
  const appliedRef = useRef(preferences);
  const apply = (next: NotificationPreferences) => {
    appliedRef.current = next;
    form.setFieldsValue(toFormValues(next, browserTimezone()));
    markClean();
  };
  useEffect(() => {
    if (dirty || preferences === appliedRef.current) return;
    appliedRef.current = preferences;
    form.setFieldsValue(toFormValues(preferences, browserTimezone()));
  }, [preferences, dirty, form]);

  const saveMutation = useMutation({
    mutationFn: updateNotificationPreferences,
    onSuccess: async (saved) => {
      // A read that started before the save would otherwise land later and show the old settings.
      await queryClient.cancelQueries({ queryKey: notificationPreferenceKeys.current() });
      apply(saved);
      queryClient.setQueryData(notificationPreferenceKeys.current(), saved);
      message.success(t('profile.notifications.saved'));
    },
    onError: async (err) => {
      if (isAxiosError(err) && err.response?.status === 409) {
        const latest = await reload();
        if (latest) {
          apply(latest);
          // Longer than the default 3 s: it is the only sign that the edits are gone.
          message.warning(t('profile.notifications.reloaded_after_conflict'), CONFLICT_NOTICE_SECONDS);
          return;
        }
      }
      showApiError(message, err, (e) =>
        apiErrorMessage(e, () => t('profile.notifications.save_error')),
      );
    },
  });
  const saving = saveMutation.isPending;

  const cellLabel = (row: NotificationCategoryPreference, path: string) =>
    t('profile.notifications.cell_label', {
      category: notificationCategoryLabel(t, row.category),
      path,
    });

  const columns: ColumnsType<NotificationCategoryPreference> = [
    {
      title: t('profile.notifications.col_category'),
      key: 'category',
      // Narrow enough that the first switches stay in view on a phone, so the table reads as scrollable.
      minWidth: 150,
      render: (_, row) => (
        <>
          <div className="u-fw-500">
            {notificationCategoryLabel(t, row.category)}
            {row.locked && (
              <Tooltip title={t('profile.notifications.locked')}>
                <LockOutlined className="u-ml-1" aria-hidden />
              </Tooltip>
            )}
          </div>
          <div className="muted u-text-xs">
            {t(`profile.notifications.category_description.${row.category}`)}
            {row.locked && ` ${t('profile.notifications.locked')}`}
          </div>
        </>
      ),
    },
    {
      title: t('profile.notifications.col_in_app'),
      key: 'in_app',
      render: (_, row) => (
        <Form.Item
          name={['categories', row.category, 'in_app']}
          valuePropName="checked"
          className="u-mb-0"
        >
          <Switch
            disabled={saving || row.locked || categories?.[row.category]?.email_mode === 'OFF'}
            aria-label={cellLabel(row, t('profile.notifications.col_in_app'))}
          />
        </Form.Item>
      ),
    },
    {
      title: t('profile.notifications.col_email'),
      key: 'email',
      minWidth: 130,
      render: (_, row) => (
        <Form.Item
          name={['categories', row.category, 'email_mode']}
          className="u-mb-0"
          dependencies={[['categories', row.category, 'in_app']]}
          rules={[
            { required: true },
            ({ getFieldValue }) => ({
              validator: () =>
                hasDeliveryPath(getFieldValue(['categories', row.category]))
                  ? Promise.resolve()
                  : Promise.reject(new Error(t('profile.notifications.no_delivery_path'))),
            }),
          ]}
        >
          <Select
            className="u-w-full"
            // The longest option is wider than the control in some languages.
            popupMatchSelectWidth={false}
            disabled={saving || row.locked}
            aria-label={cellLabel(row, t('profile.notifications.col_email'))}
            options={emailModesFor(row.digestible).map((mode) => ({
              value: mode,
              label: notificationEmailModeLabel(t, mode),
              disabled: mode === 'OFF' && categories?.[row.category]?.in_app === false,
            }))}
          />
        </Form.Item>
      ),
    },
    {
      title: t('profile.notifications.col_push'),
      key: 'push',
      render: (_, row) =>
        row.push_supported ? (
          <Form.Item
            name={['categories', row.category, 'push']}
            valuePropName="checked"
            className="u-mb-0"
          >
            <Switch
              disabled={saving || row.locked}
              aria-label={cellLabel(row, t('profile.notifications.col_push'))}
            />
          </Form.Item>
        ) : (
          <>
            <span aria-hidden>—</span>
            <span className="u-sr-only">{t('profile.notifications.push_unsupported')}</span>
          </>
        ),
    },
  ];
  // A locked category can still add Slack messages: they are optional everywhere.
  if (preferences.slack_dm_available) {
    columns.push({
      title: t('profile.notifications.col_slack_dm'),
      key: 'slack_dm',
      render: (_, row) => (
        <Form.Item
          name={['categories', row.category, 'slack_dm']}
          valuePropName="checked"
          className="u-mb-0"
        >
          <Switch
            disabled={saving}
            aria-label={cellLabel(row, t('profile.notifications.col_slack_dm'))}
          />
        </Form.Item>
      ),
    });
  }

  return (
    <Form<NotificationPreferencesFormValues>
      form={form}
      name="notification-preferences"
      layout="vertical"
      initialValues={toFormValues(preferences, browserTimezone())}
      onValuesChange={markDirty}
      // Not onFinish's own argument: it leaves out a field whose control has just gone, such as a
      // Slack switch changed before its column disappeared.
      onFinish={() =>
        saveMutation.mutate(toUpdateInput(appliedRef.current, form.getFieldsValue(true)))
      }
    >
      <div className="u-overflow-auto">
        <DataTable<NotificationCategoryPreference>
          rowKey="category"
          size="small"
          pagination={false}
          columns={columns}
          dataSource={preferences.categories}
        />
      </div>
      <p className="muted u-text-xs u-mt-2">{t('profile.notifications.delivery_note')}</p>
      <p className="muted u-text-xs">
        {preferences.slack_dm_available
          ? t('profile.notifications.slack_note')
          : t('profile.notifications.slack_unavailable')}
      </p>

      <Section title={t('profile.notifications.timing_title')}>
        <Form.Item
          name="timezone"
          label={t('profile.notifications.label_timezone')}
          extra={t('profile.notifications.help_timezone')}
          rules={[{ required: true }, { max: MAX_TIMEZONE }]}
        >
          <Select
            showSearch
            disabled={saving}
            options={timezoneOptions(preferences.timezone).map((zone) => ({
              value: zone,
              label: zone,
            }))}
          />
        </Form.Item>
        <Form.Item
          name="quiet_hours_enabled"
          label={t('profile.notifications.label_quiet_hours')}
          valuePropName="checked"
          extra={t('profile.notifications.help_quiet_hours')}
        >
          <Switch disabled={saving} />
        </Form.Item>
        {quietHoursEnabled && (
          <Space size="middle" wrap align="start">
            <Form.Item
              name="quiet_start"
              label={t('profile.notifications.label_quiet_start')}
              rules={[{ required: true }]}
              {...timeField}
            >
              <TimePicker {...timePickerProps} disabled={saving} />
            </Form.Item>
            <Form.Item
              name="quiet_end"
              label={t('profile.notifications.label_quiet_end')}
              dependencies={['quiet_start']}
              rules={[
                { required: true },
                ({ getFieldValue }) => ({
                  validator: (_rule, value: string | null) =>
                    value && value === getFieldValue('quiet_start')
                      ? Promise.reject(new Error(t('profile.notifications.quiet_hours_empty')))
                      : Promise.resolve(),
                }),
              ]}
              {...timeField}
            >
              <TimePicker {...timePickerProps} disabled={saving} />
            </Form.Item>
          </Space>
        )}
        <Form.Item
          name="digest_hour"
          label={t('profile.notifications.label_digest_hour')}
          extra={t('profile.notifications.help_digest_hour')}
          rules={[{ required: true, type: 'number', min: 0, max: 23 }]}
        >
          <Select disabled={saving || !hasDigestCategory(categories)} options={DIGEST_HOURS} />
        </Form.Item>
      </Section>

      <UnsavedChangesGuard when={dirty} />
      <Space wrap>
        <Button type="primary" htmlType="submit" disabled={!dirty} loading={saving}>
          {t('common.save')}
        </Button>
        {dirty && (
          <span className="muted u-text-xs" role="status">
            {t('common.unsaved_hint')}
          </span>
        )}
      </Space>
    </Form>
  );
}

/** Two opt-ins that live elsewhere too. Each one saves itself, so they stay outside the form. */
function RelatedSwitches() {
  const { t } = useTranslation();
  const { query, mutation } = useDigestSubscription();

  return (
    <Section
      title={t('profile.notifications.related_title')}
      description={t('profile.notifications.related_description')}
    >
      <Space orientation="vertical" size="middle" className="u-w-full">
        {query.isError && !query.data ? (
          <LoadError
            title={t('profile.notifications.weekly_digest_load_error')}
            error={query.error}
            onRetry={() => void query.refetch()}
            retrying={query.isFetching}
          />
        ) : (
          <div>
            <Space size="small">
              <Switch
                checked={query.data?.enabled ?? false}
                disabled={!query.data}
                loading={query.isLoading || mutation.isPending}
                onChange={(checked) => mutation.mutate(checked)}
                aria-label={t('dashboard.weekly_digest')}
              />
              <span>{t('dashboard.weekly_digest')}</span>
            </Space>
            <div className="muted u-text-xs u-mt-1">
              {t('profile.notifications.weekly_digest_help')}
            </div>
          </div>
        )}
        <div>
          <PushApprovalsToggle />
          <div className="muted u-text-xs u-mt-1">
            {isPushSupported()
              ? t('profile.notifications.push_help')
              : t('profile.notifications.push_browser_unsupported')}
          </div>
        </div>
      </Space>
    </Section>
  );
}
