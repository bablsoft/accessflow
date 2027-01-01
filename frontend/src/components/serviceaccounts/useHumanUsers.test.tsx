import type { ReactNode } from 'react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { renderHook, waitFor } from '@testing-library/react';
import { describe, expect, it, vi } from 'vitest';

vi.mock('@/api/admin', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@/api/admin')>()),
  listUserOptions: () =>
    Promise.resolve([
      { id: 'u-1', email: 'alice@example.com', display_name: 'Alice', principal_type: 'HUMAN' },
      { id: 'u-2', email: 'bot@example.com', display_name: 'Bot', principal_type: 'SERVICE_ACCOUNT' },
    ]),
}));

const { useHumanUserOptions } = await import('./useHumanUsers');

describe('useHumanUserOptions', () => {
  it('leaves service accounts out: the API refuses one as an owner or a principal', async () => {
    const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
    const wrapper = ({ children }: { children: ReactNode }) => (
      <QueryClientProvider client={client}>{children}</QueryClientProvider>
    );
    const { result } = renderHook(() => useHumanUserOptions(true), { wrapper });

    await waitFor(() =>
      expect(result.current.options).toEqual([
        { value: 'u-1', label: 'Alice (alice@example.com)', principal_type: 'HUMAN' },
      ]),
    );
  });
});
