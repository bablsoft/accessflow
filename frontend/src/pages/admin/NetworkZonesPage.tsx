import { useEffect, useRef, useState } from 'react';
import { Alert, App, Button, Descriptions, Form, Input, Select, Skeleton, Space, Switch, Tag } from 'antd';
import { CheckOutlined, DeleteOutlined, PlusOutlined } from '@ant-design/icons';
import axios from 'axios';
import type { AxiosError } from 'axios';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { useDocumentTitle } from '@/hooks/useDocumentTitle';
import { FormActions, Page, PageBody, Section, UnsavedChangesGuard, useDirtyState } from '@/components/layout';
import { PageHeader } from '@/components/common/PageHeader';
import { LoadError } from '@/components/common/LoadError';
import {
  getMyNetworkZone,
  getNetworkZoneSettings,
  networkZoneKeys,
  updateNetworkZoneSettings,
} from '@/api/networkZones';
import { useLoadFailure } from '@/hooks/useLoadFailure';
import { DATASOURCE_ENVIRONMENTS, datasourceEnvironmentLabel } from '@/utils/enumLabels';
import { adminErrorMessage } from '@/utils/apiErrors';
import { showApiError } from '@/utils/showApiError';
import { coversEveryAddress, isAddressOrCidr, javaTrim, longestPrefixMatch } from '@/utils/ipAddress';
import { useAuthStore } from '@/store/authStore';
import type { AuthUser } from '@/api/auth';
import type { NetworkZoneEnvironment, NetworkZoneSettings } from '@/types/api';

// Mirror the server's request constraints (UpdateNetworkZoneSettingsRequest).
const MAX_ZONES = 50;
const MAX_PROXIES = 50;
const MAX_CIDRS = 100;
const MAX_ENTRY = 64;
const MAX_NAME = 64;

const ENVIRONMENTS: readonly NetworkZoneEnvironment[] = [...DATASOURCE_ENVIRONMENTS, 'UNSET'];

// The server's own rule (netzone AdminCheck): restrict_admins covers ADMIN and platform admins.
const isAdmin = (user: AuthUser | null) => user?.role === 'ADMIN' || Boolean(user?.platform_admin);

export function NetworkZonesPage() {
  const { t } = useTranslation();
  // Also while there is nothing but a message to show, and so no `PageHeader`.
  useDocumentTitle(t('admin.network_zones.title'));
  const { message, modal } = App.useApp();
  const queryClient = useQueryClient();
  const [form] = Form.useForm<NetworkZoneSettings>();
  const { dirty, markDirty, markClean } = useDirtyState();
  const enabled = Form.useWatch('enabled', form);
  const restrictAdmins = Form.useWatch('restrict_admins', form);
  const user = useAuthStore((st) => st.user);

  const settingsQuery = useQuery({
    queryKey: networkZoneKeys.settings(),
    queryFn: getNetworkZoneSettings,
  });
  const failure = useLoadFailure(settingsQuery);
  const meQuery = useQuery({ queryKey: networkZoneKeys.me(), queryFn: getMyNetworkZone });

  // Server data reaches the form only while it holds no unsaved edits. A newer copy that arrives
  // mid-edit (another admin saved) is held back and announced, so typed changes are never replaced
  // silently; it is applied once the form is clean again (reload, save, or a 409 reload). A save
  // meanwhile carries the applied copy's version, so it answers 409 instead of overwriting.
  const appliedRef = useRef<NetworkZoneSettings | undefined>(undefined);
  const [changedElsewhere, setChangedElsewhere] = useState(false);
  useEffect(() => {
    const data = settingsQuery.data;
    if (!data || data === appliedRef.current) return;
    if (dirty && appliedRef.current) {
      setChangedElsewhere(true);
      return;
    }
    form.setFieldsValue(data);
    appliedRef.current = data;
    setChangedElsewhere(false);
  }, [settingsQuery.data, dirty, form]);

  const environmentLabel = (env: NetworkZoneEnvironment) =>
    env === 'UNSET' ? t('admin.network_zones.env_unset') : datasourceEnvironmentLabel(t, env);
  const environmentOptions = ENVIRONMENTS.map((env) => ({ value: env, label: environmentLabel(env) }));

  // The server localises a reason-specific detail (bad CIDR, unknown environment, duplicate
  // name, concurrent update); show it rather than a client-side guess.
  const errorText = (err: unknown): string => {
    if (axios.isAxiosError(err)) {
      const detail = (err as AxiosError<{ detail?: string }>).response?.data?.detail;
      const status = err.response?.status;
      if ((status === 422 || status === 409) && detail) return detail;
      if (status === 422) return t('admin.network_zones.error_generic');
    }
    return adminErrorMessage(err);
  };

  const saveMutation = useMutation({
    mutationFn: updateNetworkZoneSettings,
    onSuccess: (saved) => {
      markClean();
      queryClient.setQueryData(networkZoneKeys.settings(), saved);
      void queryClient.invalidateQueries({ queryKey: networkZoneKeys.me() });
      message.success(t('admin.network_zones.save_success'));
    },
    onError: (err, sent) => {
      showApiError(message, err, errorText);
      if (axios.isAxiosError(err) && err.response?.status === 409) {
        // Someone else saved first: reload their version so the next save starts from it, and say
        // so, because the reload replaces what was typed.
        void settingsQuery.refetch().then(({ isSuccess, data }) => {
          if (!isSuccess || data.version === sent.version) return;
          markClean();
          message.warning(t('admin.network_zones.reloaded_after_conflict'));
        });
      }
    },
  });

  // What the caller's own address would reach under `settings`, as the server would decide it.
  const ownAccess = (settings: NetworkZoneSettings, ip: string) => {
    const zone = longestPrefixMatch(ip, settings.zones);
    return { zone: zone?.name ?? null, environments: zone ? zone.environments : settings.unmatched_environments };
  };
  const bindsCaller = (settings: NetworkZoneSettings) => settings.restrict_admins || !isAdmin(user);
  const environmentList = (environments: NetworkZoneEnvironment[]) =>
    environments.length === 0
      ? t('admin.network_zones.current_none')
      : environments.map(environmentLabel).join(', ');

  // The server classified `client_ip` under the saved trusted proxies; once those change, the
  // address the caller is judged by may be a different one and cannot be worked out here.
  const proxiesChanged = (saved: NetworkZoneSettings, next: NetworkZoneSettings): boolean => {
    const before = saved.trusted_proxies ?? [];
    const after = next.trusted_proxies ?? [];
    return before.length !== after.length || before.some((proxy) => !after.includes(proxy));
  };

  // Confirm turning zones on, and any later edit that can cut the caller off: binding
  // administrators, changing the trusted proxies, or taking an environment away from the caller's
  // own address. An address that is not known cannot be checked, so that is confirmed too.
  const lockingChange = (saved: NetworkZoneSettings, next: NetworkZoneSettings): boolean => {
    if (!next.enabled) return false;
    if (!saved.enabled) return true;
    if (!bindsCaller(next)) return false;
    if (!bindsCaller(saved)) return true;
    if (proxiesChanged(saved, next)) return true;
    const ip = meQuery.data?.client_ip;
    if (!ip) return true;
    const after = new Set(ownAccess(next, ip).environments);
    return ownAccess(saved, ip).environments.some((env) => !after.has(env));
  };

  const ownAccessText = (next: NetworkZoneSettings, saved?: NetworkZoneSettings): string => {
    if (!bindsCaller(next)) return t('admin.network_zones.confirm_you_exempt');
    const ip = meQuery.data?.client_ip;
    if (!ip || (saved?.enabled && proxiesChanged(saved, next))) {
      return t('admin.network_zones.confirm_you_unknown');
    }
    const access = ownAccess(next, ip);
    const environments = environmentList(access.environments);
    return access.zone
      ? t('admin.network_zones.confirm_you_match', { ip, zone: access.zone, environments })
      : t('admin.network_zones.confirm_you_unmatched', { ip, environments });
  };

  const save = (values: NetworkZoneSettings) => {
    // The copy the form was built on, not a newer one held back while editing: saving on top of
    // a held-back copy must answer 409 rather than overwrite another admin's change.
    const saved = appliedRef.current ?? settingsQuery.data;
    const payload: NetworkZoneSettings = {
      enabled: values.enabled,
      restrict_admins: values.restrict_admins,
      trusted_proxies: values.trusted_proxies ?? [],
      zones: (values.zones ?? []).map((zone) => ({ ...zone, environments: zone.environments ?? [] })),
      unmatched_environments: values.unmatched_environments ?? [],
      version: saved?.version ?? null,
    };
    if (saved && lockingChange(saved, payload)) {
      const turningOn = !saved.enabled;
      modal.confirm({
        title: t(turningOn ? 'admin.network_zones.confirm_enable_title' : 'admin.network_zones.confirm_change_title'),
        content: (
          <>
            <p>{t('admin.network_zones.confirm_enable_body')}</p>
            <p data-testid="network-zone-own-access">{ownAccessText(payload, saved)}</p>
          </>
        ),
        okText: t(turningOn ? 'admin.network_zones.confirm_enable_ok' : 'admin.network_zones.confirm_change_ok'),
        cancelText: t('common.cancel'),
        // Close on failure too: the payload carries the version read when the dialog opened, so
        // retrying from the same dialog after a 409 or 422 would resend a stale one. The error
        // toast (and, on 409, the reload) has already run in onError.
        onOk: () => saveMutation.mutateAsync(payload).catch(() => undefined),
      });
      return;
    }
    saveMutation.mutate(payload);
  };

  const loadError = failure && (
    <LoadError
      title={t('admin.network_zones.load_error')}
      error={failure.error}
      onRetry={failure.retry}
      retrying={failure.retrying}
    />
  );
  if (!settingsQuery.data) {
    return (
      <div className="u-p-gutter">
        {loadError || <Skeleton active paragraph={{ rows: 6 }} />}
      </div>
    );
  }

  const cidrRule = {
    validator: (_: unknown, values: string[] | undefined) =>
      (values ?? []).every((v) => javaTrim(v).length <= MAX_ENTRY && isAddressOrCidr(v))
        ? Promise.resolve()
        : Promise.reject(new Error(t('admin.network_zones.rule_cidr_invalid'))),
  };
  // The server's TRUSTED_PROXY_TOO_BROAD rule: trusted proxies that together cover every IPv4 or
  // every IPv6 address would let any client choose its own zone.
  const proxyCoverageRule = {
    validator: (_: unknown, values: string[] | undefined) =>
      coversEveryAddress(values ?? [])
        ? Promise.reject(new Error(t('admin.network_zones.rule_proxy_too_broad')))
        : Promise.resolve(),
  };
  const maxItems = (max: number) => ({
    validator: (_: unknown, values: unknown[] | undefined) =>
      (values ?? []).length <= max
        ? Promise.resolve()
        : Promise.reject(new Error(t('admin.network_zones.rule_too_many'))),
  });

  const me = meQuery.data;
  // Warnings describe the saved settings (the server computes them), so they update on save.
  const proxyWarnings = (settingsQuery.data.warnings ?? []).filter((w) => w.code === 'TRUSTED_PROXY_BROAD');

  return (
    <Page>
      <PageHeader
        title={t('admin.network_zones.title')}
        subtitle={t('admin.network_zones.subtitle')}
        docsAnchor="cfg-network-zones"
      />
      <PageBody width="form">
        <p className="muted u-max-w-text">{t('admin.network_zones.description')}</p>

        {me && (
          <Section title={t('admin.network_zones.current_title')}>
            <Descriptions column={1} size="small" data-testid="network-zone-current">
              <Descriptions.Item label={t('admin.network_zones.current_client_ip')}>
                {me.client_ip ?? t('admin.network_zones.current_unknown')}
              </Descriptions.Item>
              <Descriptions.Item label={t('admin.network_zones.current_remote')}>
                {me.remote_address ?? t('admin.network_zones.current_unknown')}
              </Descriptions.Item>
              <Descriptions.Item label={t('admin.network_zones.current_zone')}>
                {me.zone ?? t('admin.network_zones.current_no_zone')}
              </Descriptions.Item>
              <Descriptions.Item label={t('admin.network_zones.current_allowed')}>
                {me.allowed_environments.length === 0
                  ? t('admin.network_zones.current_none')
                  : me.allowed_environments.map((env) => <Tag key={env}>{environmentLabel(env)}</Tag>)}
              </Descriptions.Item>
              <Descriptions.Item label={t('admin.network_zones.current_restriction')}>
                {me.restricted ? (
                  <Tag color="warning">{t('admin.network_zones.current_restricted')}</Tag>
                ) : (
                  <Tag>{t('admin.network_zones.current_not_restricted')}</Tag>
                )}
              </Descriptions.Item>
            </Descriptions>
            {me.forwarded_for_ignored && (
              <Alert type="info" showIcon title={t('admin.network_zones.current_proxy_hint')} />
            )}
          </Section>
        )}

        {loadError && <div className="u-mb-4">{loadError}</div>}

        <Form<NetworkZoneSettings>
          form={form}
          layout="vertical"
          initialValues={settingsQuery.data}
          onValuesChange={markDirty}
          onFinish={save}
        >
          {changedElsewhere && (
            <Alert
              type="warning"
              showIcon
              className="u-mb-4"
              title={t('admin.network_zones.changed_elsewhere')}
              action={
                <Button size="small" onClick={markClean}>
                  {t('admin.network_zones.changed_elsewhere_reload')}
                </Button>
              }
            />
          )}
          <Section title={t('admin.network_zones.title')}>
            <Form.Item
              name="enabled"
              valuePropName="checked"
              label={t('admin.network_zones.label_enabled')}
              extra={t(enabled ? 'admin.network_zones.help_enabled_on' : 'admin.network_zones.help_enabled_off')}
            >
              <Switch aria-label={t('admin.network_zones.label_enabled')} />
            </Form.Item>
            <Form.Item
              name="restrict_admins"
              valuePropName="checked"
              label={t('admin.network_zones.label_restrict_admins')}
              extra={t(
                restrictAdmins
                  ? 'admin.network_zones.help_restrict_admins_on'
                  : 'admin.network_zones.help_restrict_admins_off',
              )}
            >
              <Switch aria-label={t('admin.network_zones.label_restrict_admins')} />
            </Form.Item>
            <Form.Item
              name="trusted_proxies"
              label={t('admin.network_zones.label_trusted_proxies')}
              extra={t('admin.network_zones.help_trusted_proxies')}
              rules={[cidrRule, proxyCoverageRule, maxItems(MAX_PROXIES)]}
            >
              <Select
                mode="tags"
                tokenSeparators={[',', ' ']}
                open={false}
                placeholder={t('admin.network_zones.placeholder_proxies')}
                aria-label={t('admin.network_zones.label_trusted_proxies')}
              />
            </Form.Item>
            {proxyWarnings.length > 0 && (
              <Alert
                type="warning"
                showIcon
                data-testid="network-zone-proxy-warnings"
                title={t('admin.network_zones.warnings_title')}
                description={
                  <ul className="u-m-0">
                    {proxyWarnings.map((w) => (
                      <li key={w.value}>{t('admin.network_zones.warning_trusted_proxy_broad', { value: w.value })}</li>
                    ))}
                  </ul>
                }
              />
            )}
          </Section>

          <Section title={t('admin.network_zones.zones_title')}>
            <Form.List name="zones" rules={[maxItems(MAX_ZONES)]}>
              {(fields, { add, remove }, { errors }) => (
                <>
                  {fields.map((field) => (
                    <Space key={field.key} align="start" wrap data-testid="network-zone-row">
                      <Form.Item
                        name={[field.name, 'name']}
                        label={t('admin.network_zones.label_zone_name')}
                        rules={[
                          { required: true, whitespace: true, message: t('admin.network_zones.rule_required') },
                          { max: MAX_NAME, message: t('admin.network_zones.rule_name_max') },
                        ]}
                      >
                        <Input aria-label={t('admin.network_zones.label_zone_name')} />
                      </Form.Item>
                      <Form.Item
                        name={[field.name, 'cidrs']}
                        label={t('admin.network_zones.label_zone_cidrs')}
                        rules={[
                          {
                            required: true,
                            type: 'array',
                            min: 1,
                            message: t('admin.network_zones.rule_cidrs_required'),
                          },
                          cidrRule,
                          maxItems(MAX_CIDRS),
                        ]}
                      >
                        <Select
                          mode="tags"
                          tokenSeparators={[',', ' ']}
                          open={false}
                          placeholder={t('admin.network_zones.placeholder_cidrs')}
                          aria-label={t('admin.network_zones.label_zone_cidrs')}
                          className="u-w-lg"
                        />
                      </Form.Item>
                      <Form.Item
                        name={[field.name, 'environments']}
                        label={t('admin.network_zones.label_zone_environments')}
                        extra={t('admin.network_zones.help_zone_environments')}
                      >
                        <Select
                          mode="multiple"
                          options={environmentOptions}
                          aria-label={t('admin.network_zones.label_zone_environments')}
                          className="u-w-lg"
                        />
                      </Form.Item>
                      <Form.Item label=" ">
                        <Button
                          icon={<DeleteOutlined />}
                          aria-label={t('admin.network_zones.remove_zone')}
                          onClick={() => remove(field.name)}
                        />
                      </Form.Item>
                    </Space>
                  ))}
                  <Form.ErrorList errors={errors} />
                  <Button icon={<PlusOutlined />} onClick={() => add({ name: '', cidrs: [], environments: [] })}>
                    {t('admin.network_zones.add_zone')}
                  </Button>
                </>
              )}
            </Form.List>
            <Form.Item
              className="u-mt-4"
              name="unmatched_environments"
              label={t('admin.network_zones.label_unmatched')}
              extra={t('admin.network_zones.help_unmatched')}
            >
              <Select
                mode="multiple"
                options={environmentOptions}
                aria-label={t('admin.network_zones.label_unmatched')}
              />
            </Form.Item>
          </Section>

          <UnsavedChangesGuard when={dirty} />
          <FormActions dirty={dirty}>
            <Button type="primary" icon={<CheckOutlined />} htmlType="submit" loading={saveMutation.isPending}>
              {t('admin.network_zones.save_button')}
            </Button>
          </FormActions>
        </Form>
      </PageBody>
    </Page>
  );
}

export default NetworkZonesPage;
