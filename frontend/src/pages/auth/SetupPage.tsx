import { AuthLayout } from '@/components/auth/AuthLayout';
import { useState } from 'react';
import { Alert, Button, Form, Input, InputNumber, Switch } from 'antd';
import { ArrowRightOutlined, LoadingOutlined } from '@ant-design/icons';
import { useNavigate } from 'react-router-dom';
import { useTranslation } from 'react-i18next';
import { submitSetup, type SetupRequest } from '@/api/setup';
import { updateSystemSmtp } from '@/api/admin';
import { useSetupStore } from '@/store/setupStore';
import { useAuthStore } from '@/store/authStore';
import { apiErrorTraceId, setupErrorMessage } from '@/utils/apiErrors';
import { TraceIdFooter } from '@/components/common/TraceIdFooter';
import { docsUrl } from '@/config/docs';
import { SetupPresetStep } from './SetupPresetStep';
import type { UpdateSystemSmtpInput } from '@/types/api';

interface SetupFormValues {
  organization_name: string;
  email: string;
  display_name?: string;
  password: string;
  confirm_password: string;
}

interface SmtpFormValues {
  host: string;
  port: number;
  username?: string;
  smtp_password?: string;
  tls: boolean;
  from_address: string;
  from_name?: string;
}

type Step = 'account' | 'domains' | 'preset' | 'smtp';

const STEP_TITLE_KEY = {
  account: 'auth.setup.title',
  domains: 'auth.setup.domains.title',
  preset: 'auth.setup.preset.title',
  smtp: 'auth.setup.smtp.title',
} as const;

const STEP_SUBTITLE_KEY = {
  account: 'auth.setup.subtitle',
  domains: 'auth.setup.domains.subtitle',
  preset: 'auth.setup.preset.subtitle',
  smtp: 'auth.setup.smtp.subtitle',
} as const;

/** Governance domains the org opts into (AF-898). Database governance is always on. */
interface DomainsFormValues {
  governs_apis: boolean;
  governs_deployments: boolean;
}

export function SetupPage() {
  const { t } = useTranslation();
  const navigate = useNavigate();
  const setSetupRequired = useSetupStore((s) => s.setSetupRequired);
  const setSession = useAuthStore((s) => s.setSession);
  const [step, setStep] = useState<Step>('account');
  const [submitting, setSubmitting] = useState(false);
  const [error, setError] = useState<{ message: string; traceId?: string } | null>(null);
  const [account, setAccount] = useState<SetupFormValues | null>(null);
  const [accountForm] = Form.useForm<SetupFormValues>();
  const [domainsForm] = Form.useForm<DomainsFormValues>();
  const [smtpForm] = Form.useForm<SmtpFormValues>();

  // The account step only collects and advances — /auth/setup is one-shot, so it fires once,
  // from the domains step, carrying the governance-domain answer with it (AF-898).
  const onAccountFinish = (values: SetupFormValues): void => {
    setError(null);
    setAccount(values);
    setStep('domains');
  };

  const createAdmin = async (domains: DomainsFormValues): Promise<void> => {
    if (!account) return;
    setError(null);
    setSubmitting(true);
    try {
      const req: SetupRequest = {
        organization_name: account.organization_name.trim(),
        email: account.email.trim(),
        password: account.password,
        governs_apis: domains.governs_apis,
        governs_deployments: domains.governs_deployments,
      };
      const displayName = account.display_name?.trim();
      if (displayName) req.display_name = displayName;
      const session = await submitSetup(req);
      setSetupRequired(false);
      setSession(session);
      setAccount(null); // drop the plaintext password from React state
      setStep('preset'); // needs the session, so it cannot come before this point
    } catch (err) {
      setError({ message: setupErrorMessage(err), traceId: apiErrorTraceId(err) });
    } finally {
      setSubmitting(false);
    }
  };

  const onDomainsSkip = (): Promise<void> =>
    createAdmin({ governs_apis: false, governs_deployments: false });

  // POST /auth/setup can reject on an account field (409 EMAIL_ALREADY_EXISTS), which lives on
  // the previous step — so the domains step must be able to go back. `account` re-seeds the
  // remounted form, so nothing typed is lost.
  const onDomainsBack = (): void => {
    setError(null);
    setStep('account');
  };

  const onSmtpFinish = async (values: SmtpFormValues): Promise<void> => {
    setError(null);
    setSubmitting(true);
    try {
      const payload: UpdateSystemSmtpInput = {
        host: values.host.trim(),
        port: values.port,
        tls: values.tls,
        from_address: values.from_address.trim(),
      };
      const username = values.username?.trim();
      if (username) payload.username = username;
      const password = values.smtp_password?.trim();
      if (password) payload.smtp_password = password;
      const fromName = values.from_name?.trim();
      if (fromName) payload.from_name = fromName;
      await updateSystemSmtp(payload);
      navigate('/queries');
    } catch (err) {
      setError({ message: setupErrorMessage(err), traceId: apiErrorTraceId(err) });
    } finally {
      setSubmitting(false);
    }
  };

  const onSmtpSkip = (): void => {
    navigate('/queries');
  };

  return (
    <AuthLayout
      title={t(STEP_TITLE_KEY[step])}
      subtitle={t(STEP_SUBTITLE_KEY[step])}
      wide
      footer={t('auth.setup.footer')}
    >
          {error && (
            <Alert
              type="error"
              title={error.message}
              description={error.traceId ? <TraceIdFooter traceId={error.traceId} /> : undefined}
              className="u-mb-4"
              showIcon
              closable={{ closeIcon: true, onClose: () => setError(null) }}
            />
          )}

          {step === 'account' ? (
            <Form<SetupFormValues>
              key="account"
              form={accountForm}
              layout="vertical"
              onFinish={onAccountFinish}
              requiredMark={false}
              initialValues={account ?? undefined}
            >
              <Form.Item
                label={t('auth.setup.org_name_label')}
                name="organization_name"
                rules={[
                  { required: true, message: t('validation.org_name_required') },
                  { max: 255, message: t('validation.field_max_255') },
                ]}
              >
                <Input
                  placeholder={t('auth.setup.org_name_placeholder')}
                  autoComplete="organization"
                />
              </Form.Item>

              <Form.Item
                label={t('auth.setup.email_label')}
                name="email"
                rules={[
                  { required: true, message: t('validation.email_required') },
                  { type: 'email', message: t('validation.email_invalid') },
                  { max: 255, message: t('validation.field_max_255') },
                ]}
              >
                <Input
                  type="email"
                  placeholder={t('auth.setup.email_placeholder')}
                  autoComplete="email"
                />
              </Form.Item>

              <Form.Item
                label={t('auth.setup.display_name_label')}
                name="display_name"
                rules={[{ max: 255, message: t('validation.field_max_255') }]}
              >
                <Input
                  placeholder={t('auth.setup.display_name_placeholder')}
                  autoComplete="name"
                />
              </Form.Item>

              <Form.Item
                label={t('auth.setup.password_label')}
                name="password"
                rules={[
                  { required: true, message: t('validation.password_required') },
                  { min: 8, max: 128, message: t('validation.password_size') },
                ]}
              >
                <Input.Password autoComplete="new-password" />
              </Form.Item>

              <Form.Item
                label={t('auth.setup.confirm_password_label')}
                name="confirm_password"
                dependencies={['password']}
                rules={[
                  { required: true, message: t('validation.confirm_password_required') },
                  ({ getFieldValue }) => ({
                    validator(_, value) {
                      if (!value || getFieldValue('password') === value) {
                        return Promise.resolve();
                      }
                      return Promise.reject(new Error(t('validation.passwords_mismatch')));
                    },
                  }),
                ]}
              >
                <Input.Password autoComplete="new-password" />
              </Form.Item>

              <Button
                type="primary"
                size="large"
                block
                htmlType="submit"
                icon={<ArrowRightOutlined />}
              >
                {t('auth.setup.next')}
              </Button>
            </Form>
          ) : step === 'domains' ? (
            <Form<DomainsFormValues>
              key="domains"
              form={domainsForm}
              layout="vertical"
              onFinish={createAdmin}
              requiredMark={false}
              disabled={submitting}
              initialValues={{ governs_apis: false, governs_deployments: false }}
            >
              <div className="muted u-text-sm u-mb-4">
                {t('auth.setup.domains.always_on')}
              </div>

              <Form.Item
                label={t('auth.setup.domains.apis_label')}
                name="governs_apis"
                valuePropName="checked"
                extra={(
                  <>
                    {t('auth.setup.domains.apis_help')}{' '}
                    <a href={docsUrl('cfg-api-connectors')} target="_blank" rel="noreferrer">
                      {t('auth.setup.domains.learn_more_apis')}
                    </a>
                  </>
                )}
              >
                <Switch />
              </Form.Item>

              <Form.Item
                label={t('auth.setup.domains.deployments_label')}
                name="governs_deployments"
                valuePropName="checked"
                extra={(
                  <>
                    {t('auth.setup.domains.deployments_help')}{' '}
                    <a href={docsUrl('cfg-deployment-pipelines')} target="_blank" rel="noreferrer">
                      {t('auth.setup.domains.learn_more_deployments')}
                    </a>
                  </>
                )}
              >
                <Switch />
              </Form.Item>

              <div className="u-flex u-gap-2 u-mt-5">
                <Button onClick={onDomainsBack} disabled={submitting}>
                  {t('auth.setup.domains.back')}
                </Button>
                <Button block onClick={() => void onDomainsSkip()} disabled={submitting}>
                  {t('auth.setup.domains.skip')}
                </Button>
                <Button
                  type="primary"
                  block
                  htmlType="submit"
                  disabled={submitting}
                  icon={submitting ? <LoadingOutlined /> : undefined}
                >
                  {submitting ? t('auth.setup.submitting') : t('auth.setup.submit')}
                </Button>
              </div>
            </Form>
          ) : step === 'preset' ? (
            <SetupPresetStep key="preset" onDone={() => setStep('smtp')} onError={setError} />
          ) : (
            <Form<SmtpFormValues>
              key="smtp"
              form={smtpForm}
              layout="vertical"
              onFinish={onSmtpFinish}
              requiredMark={false}
              disabled={submitting}
              initialValues={{ tls: true, port: 587 }}
            >
              <Form.Item
                label={t('auth.setup.smtp.host_label')}
                name="host"
                rules={[
                  { required: true, message: t('validation.system_smtp.host_required') },
                  { max: 255, message: t('validation.field_max_255') },
                ]}
              >
                <Input placeholder="smtp.example.com" />
              </Form.Item>

              <Form.Item
                label={t('auth.setup.smtp.port_label')}
                name="port"
                rules={[
                  { required: true, message: t('validation.system_smtp.port_range') },
                ]}
              >
                <InputNumber
                  min={1}
                  max={65535}
                  placeholder="587"
                  className="u-w-full"
                />
              </Form.Item>

              <Form.Item
                label={t('auth.setup.smtp.username_label')}
                name="username"
                rules={[{ max: 255, message: t('validation.field_max_255') }]}
              >
                <Input autoComplete="username" />
              </Form.Item>

              <Form.Item
                label={t('auth.setup.smtp.password_label')}
                name="smtp_password"
              >
                <Input.Password autoComplete="new-password" />
              </Form.Item>

              <Form.Item
                label={t('auth.setup.smtp.tls_label')}
                name="tls"
                valuePropName="checked"
              >
                <Switch />
              </Form.Item>

              <Form.Item
                label={t('auth.setup.smtp.from_address_label')}
                name="from_address"
                rules={[
                  {
                    required: true,
                    message: t('validation.system_smtp.from_address_required'),
                  },
                  { type: 'email', message: t('validation.system_smtp.from_address_invalid') },
                  { max: 255, message: t('validation.field_max_255') },
                ]}
              >
                <Input placeholder="no-reply@example.com" type="email" />
              </Form.Item>

              <Form.Item
                label={t('auth.setup.smtp.from_name_label')}
                name="from_name"
                rules={[{ max: 255, message: t('validation.field_max_255') }]}
              >
                <Input placeholder="AccessFlow" />
              </Form.Item>

              <div className="u-flex u-gap-2">
                <Button block onClick={onSmtpSkip} disabled={submitting}>
                  {t('auth.setup.smtp.skip')}
                </Button>
                <Button
                  type="primary"
                  block
                  htmlType="submit"
                  disabled={submitting}
                  loading={submitting}
                >
                  {t('auth.setup.smtp.save')}
                </Button>
              </div>
            </Form>
          )}
    </AuthLayout>
  );
}
