import { describe, expect, it, vi, beforeEach } from 'vitest';
import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { App as AntdApp, Button, Form } from 'antd';
import '@/i18n';
import type { ApiAuthMethod, SecretProvider } from '@/types/api';

let providers: SecretProvider[] = [];
vi.mock('@/hooks/useApiConnectorSecretProviders', () => ({
  useApiConnectorSecretProviders: () => providers,
}));

const { ConnectorCredentialFields, SecretFieldExtra } = await import('./ConnectorCredentialFields');
type Props = Parameters<typeof ConnectorCredentialFields>[0];

const CERT = '-----BEGIN CERTIFICATE-----\nMIIB\n-----END CERTIFICATE-----';
const KEY = '-----BEGIN PRIVATE KEY-----\nMIIE\n-----END PRIVATE KEY-----';

function Harness({ onFinish, ...props }: Props & { onFinish: (v: unknown) => void }) {
  const [form] = Form.useForm();
  return (
    <AntdApp>
      <Form form={form} layout="vertical" onFinish={onFinish}>
        <ConnectorCredentialFields {...props} />
        <Button htmlType="submit">submit</Button>
      </Form>
    </AntdApp>
  );
}

function setup(props: Props) {
  const onFinish = vi.fn();
  render(<Harness {...props} onFinish={onFinish} />);
  return onFinish;
}

const submit = () => fireEvent.click(screen.getByRole('button', { name: 'submit' }));
const type = (label: string, value: string) =>
  fireEvent.change(screen.getByLabelText(label), { target: { value } });

describe('ConnectorCredentialFields — static methods', () => {
  beforeEach(() => {
    providers = [];
  });

  it.each<[ApiAuthMethod, string[]]>([
    ['API_KEY', ['Header name', 'API key']],
    ['BEARER_TOKEN', ['Bearer token']],
    ['BASIC', ['Username', 'Password']],
    ['CUSTOM_HEADER', ['Header name', 'Header value']],
  ])('renders the %s fields', (method, labels) => {
    setup({ authMethod: method });
    for (const label of labels) expect(screen.getByLabelText(label)).toBeInTheDocument();
  });

  it('renders nothing for NONE and OAuth2', () => {
    const { container } = render(
      <Form>
        <ConnectorCredentialFields authMethod="NONE" />
        <ConnectorCredentialFields authMethod="OAUTH2_CLIENT_CREDENTIALS" />
        <ConnectorCredentialFields />
      </Form>,
    );
    expect(container.querySelectorAll('input')).toHaveLength(0);
  });

  it.each<[ApiAuthMethod, Record<string, string>]>([
    ['API_KEY', { 'header-name': 'X-Key', 'api-key': 'k' }],
    ['BEARER_TOKEN', { token: 't' }],
    ['BASIC', { username: 'u', password: 'p' }],
    ['CUSTOM_HEADER', { 'header-name': 'X-Auth', 'header-value': 'v' }],
  ])('submits %s under the exact backend keys', async (method, values) => {
    const onFinish = setup({ authMethod: method });
    const labelFor: Record<string, string> = {
      'header-name': 'Header name',
      'api-key': 'API key',
      token: 'Bearer token',
      username: 'Username',
      password: 'Password',
      'header-value': 'Header value',
    };
    for (const [key, value] of Object.entries(values)) type(labelFor[key] ?? key, value);
    submit();
    await waitFor(() => expect(onFinish).toHaveBeenCalledWith({ credentials: values }));
  });

  it('shows the server default header name as placeholder', () => {
    setup({ authMethod: 'API_KEY' });
    expect(screen.getByLabelText('Header name')).toHaveAttribute('placeholder', 'Default: X-API-Key');
  });

  it('requires the secret when a header name is typed alone', async () => {
    const onFinish = setup({ authMethod: 'API_KEY', configured: true });
    type('Header name', 'X-Key');
    submit();
    expect(
      await screen.findByText('Enter the secret too — it is saved together with the header name or username.'),
    ).toBeInTheDocument();
    expect(onFinish).not.toHaveBeenCalled();
  });

  it('requires the username when only a new password is typed', async () => {
    const onFinish = setup({ authMethod: 'BASIC', configured: true });
    type('Password', 'new-pw');
    submit();
    expect(
      await screen.findByText('Re-enter this too: the credential is replaced as a whole.'),
    ).toBeInTheDocument();
    expect(onFinish).not.toHaveBeenCalled();
  });

  it('requires every field of the credential in rotate mode', async () => {
    const onFinish = setup({ authMethod: 'API_KEY', mode: 'rotate' });
    type('API key', 'k2');
    submit();
    expect(
      await screen.findByText('Re-enter this too: the credential is replaced as a whole.'),
    ).toBeInTheDocument();
    expect(onFinish).not.toHaveBeenCalled();
  });

  it('accepts an untouched form (blank keeps the stored secret)', async () => {
    const onFinish = setup({ authMethod: 'BASIC', configured: true });
    expect(screen.getByText('Configured')).toBeInTheDocument();
    submit();
    await waitFor(() => expect(onFinish).toHaveBeenCalled());
  });

  it('shows the leave-blank hint when nothing is stored yet', () => {
    setup({ authMethod: 'BEARER_TOKEN', configured: false });
    expect(screen.getByText('Leave blank to keep the stored value')).toBeInTheDocument();
  });

  it('requires the secret in rotate mode', async () => {
    const onFinish = setup({ authMethod: 'BEARER_TOKEN', mode: 'rotate' });
    submit();
    expect(await screen.findByText('Enter a value.')).toBeInTheDocument();
    expect(onFinish).not.toHaveBeenCalled();
  });

  it('rejects a reference to a disabled secret store', async () => {
    const onFinish = setup({ authMethod: 'BEARER_TOKEN' });
    type('Bearer token', 'vault:secret/app#token');
    submit();
    expect(
      await screen.findByText('The vault secret store is not enabled in this deployment.'),
    ).toBeInTheDocument();
    expect(onFinish).not.toHaveBeenCalled();
  });

  it('accepts a reference to an enabled secret store and shows its syntax', async () => {
    providers = ['vault'];
    const onFinish = setup({ authMethod: 'BEARER_TOKEN' });
    expect(screen.getByText(/HashiCorp Vault: vault:/)).toBeInTheDocument();
    type('Bearer token', 'vault:secret/app#token');
    submit();
    await waitFor(() =>
      expect(onFinish).toHaveBeenCalledWith({ credentials: { token: 'vault:secret/app#token' } }),
    );
  });
});

describe('ConnectorCredentialFields — mTLS', () => {
  beforeEach(() => {
    providers = [];
  });

  it('submits the certificate and key together', async () => {
    const onFinish = setup({ authMethod: 'MTLS' });
    type('Client certificate (PEM)', CERT);
    type('Private key (PEM)', KEY);
    submit();
    await waitFor(() =>
      expect(onFinish).toHaveBeenCalledWith({ mtls_client_cert_pem: CERT, mtls_client_key: KEY }),
    );
  });

  it('refuses a half pair', async () => {
    const onFinish = setup({ authMethod: 'MTLS' });
    type('Client certificate (PEM)', CERT);
    submit();
    expect(
      await screen.findAllByText('Provide both the certificate and the key, or neither.'),
    ).not.toHaveLength(0);
    expect(onFinish).not.toHaveBeenCalled();
  });

  it('refuses values without a PEM marker', async () => {
    const onFinish = setup({ authMethod: 'MTLS' });
    type('Client certificate (PEM)', 'not a cert');
    type('Private key (PEM)', 'not a key');
    submit();
    expect(
      await screen.findByText('Paste a PEM certificate (it starts with -----BEGIN).'),
    ).toBeInTheDocument();
    expect(screen.getByText('Paste a PEM private key or a secret reference.')).toBeInTheDocument();
    expect(onFinish).not.toHaveBeenCalled();
  });

  it('accepts a referenced key from an enabled store', async () => {
    providers = ['aws'];
    const onFinish = setup({ authMethod: 'MTLS' });
    type('Client certificate (PEM)', CERT);
    type('Private key (PEM)', 'aws:client-key');
    submit();
    await waitFor(() =>
      expect(onFinish).toHaveBeenCalledWith({
        mtls_client_cert_pem: CERT,
        mtls_client_key: 'aws:client-key',
      }),
    );
  });

  it('requires both in rotate mode', async () => {
    const onFinish = setup({ authMethod: 'MTLS', mode: 'rotate' });
    submit();
    // Wait for both: findAllByText resolves on the first message, and AntD can render the
    // second field's error a tick later on a slow runner.
    await waitFor(() => expect(screen.getAllByText('Enter a value.')).toHaveLength(2));
    expect(onFinish).not.toHaveBeenCalled();
  });

  it('shows the stored certificate summary with an expiry warning', () => {
    setup({
      authMethod: 'MTLS',
      connector: {
        mtls_configured: true,
        mtls_cert_subject: 'CN=accessflow-e2e',
        mtls_cert_fingerprint_sha256: 'AB:CD',
        mtls_cert_not_after: new Date(Date.now() + 5 * 86_400_000).toISOString(),
      },
    });
    expect(screen.getByText('CN=accessflow-e2e')).toBeInTheDocument();
    expect(screen.getByText('AB:CD')).toBeInTheDocument();
    expect(screen.getByText('Expires soon')).toBeInTheDocument();
    expect(screen.getByText('Configured')).toBeInTheDocument();
  });

  it('marks an expired certificate and tolerates missing summary fields', () => {
    setup({
      authMethod: 'MTLS',
      connector: {
        mtls_configured: true,
        mtls_cert_not_after: new Date(Date.now() - 86_400_000).toISOString(),
      },
    });
    expect(screen.getByText('Expired')).toBeInTheDocument();
  });

  it('shows dashes when the certificate has no expiry', () => {
    setup({ authMethod: 'MTLS', connector: { mtls_configured: true } });
    expect(screen.getAllByText('—').length).toBeGreaterThanOrEqual(2);
  });
});

describe('SecretFieldExtra', () => {
  it('renders nothing in rotate mode without providers', () => {
    const { container } = render(<SecretFieldExtra mode="rotate" providers={[]} />);
    expect(container).toBeEmptyDOMElement();
  });

  it('renders only the reference help in rotate mode', () => {
    render(<SecretFieldExtra mode="rotate" configured providers={['azure']} />);
    expect(screen.queryByText('Configured')).not.toBeInTheDocument();
    expect(screen.getByText(/Azure Key Vault/)).toBeInTheDocument();
  });
});
