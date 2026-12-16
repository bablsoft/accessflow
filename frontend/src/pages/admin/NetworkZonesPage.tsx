import { useEffect } from 'react';
import { Alert, App, Button, Descriptions, Form, Input, Select, Skeleton, Space, Switch, Tag } from 'antd';
import { CheckOutlined, DeleteOutlined, PlusOutlined } from '@ant-design/icons';
import axios from 'axios';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { FormActions, Page, PageBody, Section, UnsavedChangesGuard, useDirtyState } from '@/components/layout';
import { PageHeader } from '@/components/common/PageHeader';
import { EmptyState } from '@/components/common/EmptyState';
import {
  getMyNetworkZone,
  getNetworkZoneSettings,
  networkZoneKeys,
  updateNetworkZoneSettings,
} from '@/api/networkZones';
import { DATASOURCE_ENVIRONMENTS, datasourceEnvironmentLabel } from '@/utils/enumLabels';
import { adminErrorMessage } from '@/utils/apiErrors';
import { showApiError } from '@/utils/showApiError';
import { isAddressOrCidr } from './routingPolicyForm';
import type { NetworkZoneEnvironment, NetworkZoneSettings } from '@/types/api';

// Mirror the server's request constraints (UpdateNetworkZoneSettingsRequest).
const MAX_ZONES = 50;
const MAX_PROXIES = 50;
const MAX_CIDRS = 100;
const MAX_ENTRY = 64;
const MAX_NAME = 64;

const ENVIRONMENTS: readonly NetworkZoneEnvironment[] = [...DATASOURCE_ENVIRONMENTS, 'UNSET'];

const REASON_KEYS: Record<string, string> = {
  INVALID_CIDR: 'admin.network_zones.error_invalid_cidr',
  UNKNOWN_ENVIRONMENT: 'admin.network_zones.error_unknown_environment',
  INVALID_ZONE_NAME: 'admin.network_zones.error_invalid_zone_name',
  DUPLICATE_ZONE_NAME: 'admin.network_zones.error_duplicate_zone_name',
};

export function NetworkZonesPage() {
  const { t } = useTranslation();
  const { message } = App.useApp();
  const queryClient = useQueryClient();
  const [form] = Form.useForm<NetworkZoneSettings>();
  const { dirty, markDirty, markClean } = useDirtyState();

  const settingsQuery = useQuery({
    queryKey: networkZoneKeys.settings(),
    queryFn: getNetworkZoneSettings,
  });
  const meQuery = useQuery({ queryKey: networkZoneKeys.me(), queryFn: getMyNetworkZone });

  useEffect(() => {
    if (settingsQuery.data) form.setFieldsValue(settingsQuery.data);
  }, [settingsQuery.data, form]);

  const environmentLabel = (env: NetworkZoneEnvironment) =>
    env === 'UNSET' ? t('admin.network_zones.env_unset') : datasourceEnvironmentLabel(t, env);
  const environmentOptions = ENVIRONMENTS.map((env) => ({ value: env, label: environmentLabel(env) }));

  const errorText = (err: unknown): string => {
    if (axios.isAxiosError(err)) {
      const body = err.response?.data as { error?: string; reason?: string; value?: string } | undefined;
      if (body?.error === 'NETWORK_ZONE_SETTINGS_INVALID' && body.reason) {
        const key = REASON_KEYS[body.reason];
        if (key) return t(key, { value: body.value ?? '' });
      }
      if (err.response?.status === 422) return t('admin.network_zones.error_generic');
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
    onError: (err) => showApiError(message, err, errorText),
  });

  if (settingsQuery.isError) {
    return (
      <EmptyState
        title={t('admin.network_zones.load_error')}
        description={adminErrorMessage(settingsQuery.error)}
      />
    );
  }
  if (settingsQuery.isLoading || !settingsQuery.data) {
    return (
      <div className="u-p-gutter">
        <Skeleton active paragraph={{ rows: 6 }} />
      </div>
    );
  }

  const cidrRule = {
    validator: (_: unknown, values: string[] | undefined) =>
      (values ?? []).every((v) => v.trim().length <= MAX_ENTRY && isAddressOrCidr(v))
        ? Promise.resolve()
        : Promise.reject(new Error(t('admin.network_zones.rule_cidr_invalid'))),
  };
  const maxItems = (max: number) => ({
    validator: (_: unknown, values: unknown[] | undefined) =>
      (values ?? []).length <= max
        ? Promise.resolve()
        : Promise.reject(new Error(t('admin.network_zones.rule_too_many'))),
  });

  const me = meQuery.data;

  return (
    <Page>
      <PageHeader title={t('admin.network_zones.title')} subtitle={t('admin.network_zones.subtitle')} />
      <PageBody width="form">
        <p className="muted u-max-w-text">{t('admin.network_zones.description')}</p>

        {me && (
          <Section title={t('admin.network_zones.current_title')}>
            <Descriptions column={1} size="small" data-testid="network-zone-current">
              <Descriptions.Item label={t('admin.network_zones.current_client_ip')}>
                {me.client_ip}
              </Descriptions.Item>
              <Descriptions.Item label={t('admin.network_zones.current_remote')}>
                {me.remote_address}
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
            {me.client_ip === me.remote_address && (
              <Alert type="info" showIcon title={t('admin.network_zones.current_proxy_hint')} />
            )}
          </Section>
        )}

        <Form<NetworkZoneSettings>
          form={form}
          layout="vertical"
          initialValues={settingsQuery.data}
          onValuesChange={markDirty}
          onFinish={(values) =>
            saveMutation.mutate({
              enabled: values.enabled,
              restrict_admins: values.restrict_admins,
              trusted_proxies: values.trusted_proxies ?? [],
              zones: values.zones ?? [],
              unmatched_environments: values.unmatched_environments ?? [],
            })
          }
        >
          <Section title={t('admin.network_zones.title')}>
            <Form.Item
              name="enabled"
              valuePropName="checked"
              label={t('admin.network_zones.label_enabled')}
              extra={t('admin.network_zones.help_enabled')}
            >
              <Switch aria-label={t('admin.network_zones.label_enabled')} />
            </Form.Item>
            <Form.Item
              name="restrict_admins"
              valuePropName="checked"
              label={t('admin.network_zones.label_restrict_admins')}
              extra={t('admin.network_zones.help_restrict_admins')}
            >
              <Switch aria-label={t('admin.network_zones.label_restrict_admins')} />
            </Form.Item>
            <Form.Item
              name="trusted_proxies"
              label={t('admin.network_zones.label_trusted_proxies')}
              extra={t('admin.network_zones.help_trusted_proxies')}
              rules={[cidrRule, maxItems(MAX_PROXIES)]}
            >
              <Select
                mode="tags"
                tokenSeparators={[',', ' ']}
                open={false}
                placeholder={t('admin.network_zones.placeholder_proxies')}
                aria-label={t('admin.network_zones.label_trusted_proxies')}
              />
            </Form.Item>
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
                        rules={[{ required: true, message: t('admin.network_zones.rule_required') }]}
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
