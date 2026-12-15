import { describe, expect, it, vi, beforeEach } from 'vitest';
import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { App as AntdApp } from 'antd';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import '@/i18n';
import type { ApiConnector } from '@/types/api';

const rotateApiConnectorCredentials = vi.fn();
vi.mock('@/api/apiConnectors', () => ({
  rotateApiConnectorCredentials: (...args: unknown[]) => rotateApiConnectorCredentials(...args),
  apiConnectorKeys: {
    lists: () => ['api-connectors', 'list'] as const,
    detail: (id: string) => ['api-connectors', 'detail', id] as const,
  },
}));
vi.mock('@/hooks/useApiConnectorSecretProviders', () => ({
  useApiConnectorSecretProviders: () => [],
}));

const { RotateCredentialsModal, toRotateInput } = await import('./RotateCredentialsModal');

const connector = {
  id: 'conn-1',
  auth_method: 'BEARER_TOKEN',
  oauth2_grant_type: 'CLIENT_CREDENTIALS',
} as Pick<ApiConnector, 'id' | 'auth_method' | 'oauth2_grant_type'> as ApiConnector;

function renderModal(c: ApiConnector, onClose = vi.fn()) {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  const invalidate = vi.spyOn(client, 'invalidateQueries');
  render(
    <QueryClientProvider client={client}>
      <AntdApp>
        <RotateCredentialsModal connector={c} open onClose={onClose} />
      </AntdApp>
    </QueryClientProvider>,
  );
  return { invalidate, onClose };
}

describe('toRotateInput', () => {
  it('keeps only typed secrets', () => {
    expect(
      toRotateInput(
        { auth_method: 'OAUTH2_CLIENT_CREDENTIALS' },
        { oauth2_client_secret: 's', oauth2_refresh_token: ' ', oauth2_password: undefined },
      ),
    ).toEqual({ oauth2_client_secret: 's' });
    expect(toRotateInput({ auth_method: 'API_KEY' }, { credentials: { 'header-name': 'X' } })).toEqual(
      {},
    );
    expect(
      toRotateInput({ auth_method: 'MTLS' }, { mtls_client_cert_pem: 'c', mtls_client_key: 'k' }),
    ).toEqual({ mtls_client_cert_pem: 'c', mtls_client_key: 'k' });
  });
});

describe('RotateCredentialsModal', () => {
  beforeEach(() => {
    rotateApiConnectorCredentials.mockReset();
  });

  it('submits only the secret fields and invalidates the connector', async () => {
    rotateApiConnectorCredentials.mockResolvedValue({ id: 'conn-1' });
    const { invalidate, onClose } = renderModal(connector);

    fireEvent.change(screen.getByLabelText('Bearer token'), { target: { value: 'new-token' } });
    fireEvent.click(screen.getByRole('button', { name: 'Rotate' }));

    await waitFor(() =>
      expect(rotateApiConnectorCredentials).toHaveBeenCalledWith('conn-1', {
        credentials: { token: 'new-token' },
      }),
    );
    await waitFor(() =>
      expect(invalidate).toHaveBeenCalledWith({ queryKey: ['api-connectors', 'detail', 'conn-1'] }),
    );
    expect(invalidate).toHaveBeenCalledWith({ queryKey: ['api-connectors', 'list'] });
    expect(onClose).toHaveBeenCalled();
  });

  it('renders only the OAuth2 secrets for an OAuth2 connector and warns when empty', async () => {
    renderModal({
      ...connector,
      auth_method: 'OAUTH2_CLIENT_CREDENTIALS',
      oauth2_grant_type: 'PASSWORD',
    });
    expect(screen.getByLabelText('Client secret')).toBeInTheDocument();
    expect(screen.getByLabelText('Password')).toBeInTheDocument();
    expect(screen.queryByLabelText('Token endpoint URL')).not.toBeInTheDocument();
    expect(screen.queryByLabelText('Username')).not.toBeInTheDocument();

    fireEvent.click(screen.getByRole('button', { name: 'Rotate' }));
    expect(await screen.findByText('Enter at least one new secret.')).toBeInTheDocument();
    expect(rotateApiConnectorCredentials).not.toHaveBeenCalled();
  });

  it('shows the server error detail on failure', async () => {
    rotateApiConnectorCredentials.mockRejectedValue({
      isAxiosError: true,
      response: { status: 422, data: { detail: 'Certificate and key do not match' } },
    });
    const { onClose } = renderModal(connector);
    fireEvent.change(screen.getByLabelText('Bearer token'), { target: { value: 'x' } });
    fireEvent.click(screen.getByRole('button', { name: 'Rotate' }));
    expect(await screen.findByText(/Certificate and key do not match/)).toBeInTheDocument();
    expect(onClose).not.toHaveBeenCalled();
  });

  it('closes on cancel when untouched', () => {
    const { onClose } = renderModal(connector);
    fireEvent.click(screen.getByRole('button', { name: /Cancel/i }));
    expect(onClose).toHaveBeenCalled();
  });
});
