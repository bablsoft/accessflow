import { Descriptions, Form, Input, Space, Typography } from 'antd';
import { useTranslation } from 'react-i18next';
import { StatusTag } from '@/components/layout';
import { useApiConnectorSecretProviders } from '@/hooks/useApiConnectorSecretProviders';
import { fmtDate } from '@/utils/dateFormat';
import {
  CREDENTIAL_FIELDS,
  certExpiryTone,
  isPemOrReference,
  isStaticCredentialMethod,
  looksLikePem,
} from '@/utils/connectorCredentials';
import { secretReferenceHelp, secretReferenceRule } from '@/utils/secretReference';
import type { ApiAuthMethod, ApiConnector, SecretProvider } from '@/types/api';

/** `edit`: create/settings form (blank keeps a stored secret). `rotate`: secrets only, required. */
export type CredentialFieldsMode = 'edit' | 'rotate';

const LABEL_KEYS: Record<string, string> = {
  'header-name': 'apiGov.connectors.credentialFields.headerName',
  'api-key': 'apiGov.connectors.credentialFields.apiKey',
  token: 'apiGov.connectors.credentialFields.token',
  username: 'apiGov.connectors.credentialFields.username',
  password: 'apiGov.connectors.credentialFields.password',
  'header-value': 'apiGov.connectors.credentialFields.headerValue',
};

/** The server-side `header-name` defaults (`ApiConnectorAuthApplier`). */
const HEADER_DEFAULTS: Partial<Record<ApiAuthMethod, string>> = {
  API_KEY: 'X-API-Key',
  CUSTOM_HEADER: 'X-Auth',
};

interface SecretFieldExtraProps {
  mode: CredentialFieldsMode;
  configured?: boolean;
  providers: readonly SecretProvider[];
}

/**
 * `Form.Item extra` for a write-only secret: a "Configured" tag (or the leave-blank hint) in edit
 * mode, plus the secret-reference syntax for each enabled secret store.
 */
export function SecretFieldExtra({ mode, configured, providers }: SecretFieldExtraProps) {
  const { t } = useTranslation();
  const help = secretReferenceHelp(providers, t);
  // `configured` is undefined on create, where there is nothing stored to keep.
  const state =
    mode === 'rotate' || configured === undefined ? null : configured ? (
      <StatusTag tone="success">{t('apiGov.connectors.oauth2Configured')}</StatusTag>
    ) : (
      <span>{t('apiGov.connectors.oauth2SecretHint')}</span>
    );
  if (!state && !help) return null;
  return (
    <Space orientation="vertical" size={2}>
      {state}
      {help && <span>{help}</span>}
    </Space>
  );
}

interface ConnectorCredentialFieldsProps {
  authMethod?: ApiAuthMethod;
  mode?: CredentialFieldsMode;
  /** `has_credentials` — a credential map is already stored. */
  configured?: boolean;
  /** The stored connector, for the read-only mTLS certificate summary. */
  connector?: Pick<
    ApiConnector,
    'mtls_configured' | 'mtls_cert_subject' | 'mtls_cert_fingerprint_sha256' | 'mtls_cert_not_after'
  >;
}

/**
 * Credential inputs for the static auth methods (API key, bearer, basic, custom header) and mTLS.
 * Static fields bind under `credentials.<key>`, with the exact keys the backend reads; the mTLS
 * pair binds to `mtls_client_cert_pem` / `mtls_client_key`. Secrets are write-only.
 */
export function ConnectorCredentialFields({
  authMethod,
  mode = 'edit',
  configured,
  connector,
}: ConnectorCredentialFieldsProps) {
  const { t } = useTranslation();
  const providers = useApiConnectorSecretProviders();
  const required = mode === 'rotate';

  if (isStaticCredentialMethod(authMethod)) {
    const fields = CREDENTIAL_FIELDS[authMethod];
    const paths = fields.map((f) => ['credentials', f.key]);
    // The server replaces the stored map as a whole and never returns it, so a credential is
    // all-or-nothing: once any of its fields is typed (or always, when rotating), every field is
    // required — otherwise a new password would be stored without its username, or a custom
    // header name would silently revert to the default.
    const groupRule = (field: (typeof fields)[number]) =>
      ({ getFieldValue }: { getFieldValue: (name: (string | number)[]) => unknown }) => ({
        validator: (_rule: unknown, value: string | undefined) => {
          if (value && value.trim()) return Promise.resolve();
          const anyTyped = paths.some((path) => {
            const v = getFieldValue(path);
            return typeof v === 'string' && v.trim() !== '';
          });
          if (!required && !anyTyped) return Promise.resolve();
          const key = field.secret
            ? required
              ? 'apiGov.connectors.credentialFields.required'
              : 'apiGov.connectors.credentialFields.secretRequired'
            : 'apiGov.connectors.credentialFields.plainRequired';
          return Promise.reject(new Error(t(key)));
        },
      });
    return (
      <>
        {fields.map((field) => {
          const label = t(LABEL_KEYS[field.key] ?? field.key);
          const dependencies = paths.filter((path) => path[1] !== field.key);
          if (!field.secret) {
            const fallback = HEADER_DEFAULTS[authMethod];
            return (
              <Form.Item
                key={field.key}
                name={['credentials', field.key]}
                label={label}
                dependencies={dependencies}
                rules={[groupRule(field)]}
              >
                <Input
                  placeholder={
                    fallback
                      ? t('apiGov.connectors.credentialFields.headerNameDefault', { value: fallback })
                      : undefined
                  }
                />
              </Form.Item>
            );
          }
          return (
            <Form.Item
              key={field.key}
              name={['credentials', field.key]}
              label={label}
              dependencies={dependencies}
              extra={<SecretFieldExtra mode={mode} configured={configured} providers={providers} />}
              rules={[groupRule(field), secretReferenceRule(providers, t)]}
            >
              <Input.Password autoComplete="new-password" />
            </Form.Item>
          );
        })}
      </>
    );
  }

  if (authMethod !== 'MTLS') return null;

  const pairRule = (other: string) =>
    ({ getFieldValue }: { getFieldValue: (name: string) => unknown }) => ({
      validator: (_rule: unknown, value: string | undefined) => {
        const mine = !!value && value.trim() !== '';
        const otherValue = getFieldValue(other);
        const theirs = typeof otherValue === 'string' && otherValue.trim() !== '';
        if (required && !mine) {
          return Promise.reject(new Error(t('apiGov.connectors.credentialFields.required')));
        }
        return mine === theirs
          ? Promise.resolve()
          : Promise.reject(new Error(t('apiGov.connectors.credentialFields.mtlsPairRequired')));
      },
    });

  const tone = certExpiryTone(connector?.mtls_cert_not_after);
  return (
    <>
      {mode === 'edit' && connector?.mtls_configured && (
        <Descriptions
          size="small"
          column={1}
          bordered
          className="u-mb-4"
          title={t('apiGov.connectors.credentialFields.mtlsSummary')}
          items={[
            {
              key: 'subject',
              label: t('apiGov.connectors.credentialFields.mtlsSubject'),
              children: connector.mtls_cert_subject ?? '—',
            },
            {
              key: 'fingerprint',
              label: t('apiGov.connectors.credentialFields.mtlsFingerprint'),
              children: (
                <Typography.Text code copyable className="u-break-all">
                  {connector.mtls_cert_fingerprint_sha256 ?? '—'}
                </Typography.Text>
              ),
            },
            {
              key: 'not-after',
              label: t('apiGov.connectors.credentialFields.mtlsNotAfter'),
              children: connector.mtls_cert_not_after ? (
                <Space size={8}>
                  <span>{fmtDate(connector.mtls_cert_not_after)}</span>
                  {tone === 'danger' && (
                    <StatusTag tone="danger">{t('apiGov.connectors.credentialFields.mtlsExpired')}</StatusTag>
                  )}
                  {tone === 'warning' && (
                    <StatusTag tone="warning">
                      {t('apiGov.connectors.credentialFields.mtlsExpiringSoon')}
                    </StatusTag>
                  )}
                </Space>
              ) : (
                '—'
              ),
            },
          ]}
        />
      )}
      <Form.Item
        name="mtls_client_cert_pem"
        label={t('apiGov.connectors.credentialFields.mtlsCert')}
        dependencies={['mtls_client_key']}
        rules={[
          { max: 65536 },
          pairRule('mtls_client_key'),
          {
            validator: (_rule: unknown, value: string | undefined) =>
              !value || !value.trim() || looksLikePem(value)
                ? Promise.resolve()
                : Promise.reject(new Error(t('apiGov.connectors.credentialFields.mtlsCertInvalid'))),
          },
        ]}
      >
        <Input.TextArea
          rows={4}
          spellCheck={false}
          className="u-mono"
          placeholder={t('apiGov.connectors.credentialFields.mtlsCertPlaceholder')}
        />
      </Form.Item>
      <Form.Item
        name="mtls_client_key"
        label={t('apiGov.connectors.credentialFields.mtlsKey')}
        dependencies={['mtls_client_cert_pem']}
        extra={
          <Space orientation="vertical" size={2}>
            <span>{t('apiGov.connectors.credentialFields.mtlsKeyHint')}</span>
            <SecretFieldExtra
              mode={mode}
              configured={connector?.mtls_configured}
              providers={providers}
            />
          </Space>
        }
        rules={[
          { max: 16384 },
          pairRule('mtls_client_cert_pem'),
          {
            validator: (_rule: unknown, value: string | undefined) =>
              !value || !value.trim() || isPemOrReference(value)
                ? Promise.resolve()
                : Promise.reject(new Error(t('apiGov.connectors.credentialFields.mtlsKeyInvalid'))),
          },
          secretReferenceRule(providers, t),
        ]}
      >
        {/* A textarea, not Input.Password: a single-line input strips the PEM's line breaks. */}
        <Input.TextArea rows={4} spellCheck={false} autoComplete="off" className="u-mono" />
      </Form.Item>
    </>
  );
}
