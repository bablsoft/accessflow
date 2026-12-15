import { describe, expect, it, vi } from 'vitest';
import { renderHook, waitFor } from '@testing-library/react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import type { ReactNode } from 'react';

const getApiConnectorSecretProviders = vi.fn();
vi.mock('@/api/apiConnectors', () => ({
  getApiConnectorSecretProviders: () => getApiConnectorSecretProviders(),
  apiConnectorKeys: { secretProviders: () => ['api-connectors', 'secret-providers'] as const },
}));

const { useApiConnectorSecretProviders } = await import('../useApiConnectorSecretProviders');

function wrapper({ children }: { children: ReactNode }) {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  return <QueryClientProvider client={client}>{children}</QueryClientProvider>;
}

describe('useApiConnectorSecretProviders (#1020)', () => {
  it('returns an empty list until loaded, then the enabled providers', async () => {
    getApiConnectorSecretProviders.mockResolvedValue({ providers: ['vault', 'aws'] });
    const { result } = renderHook(() => useApiConnectorSecretProviders(), { wrapper });
    expect(result.current).toEqual([]);
    await waitFor(() => expect(result.current).toEqual(['vault', 'aws']));
  });
});
