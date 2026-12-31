import type { ReactNode } from 'react';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { act, renderHook, waitFor } from '@testing-library/react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { App } from 'antd';
import '@/i18n';
import { useDigestSubscription } from '../useDigestSubscription';

const { fetchMock, setMock } = vi.hoisted(() => ({ fetchMock: vi.fn(), setMock: vi.fn() }));

vi.mock('@/api/dashboard', async () => ({
  ...(await vi.importActual<object>('@/api/dashboard')),
  fetchDigestSubscription: fetchMock,
  setDigestSubscription: setMock,
}));

function renderDigest() {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  const wrapper = ({ children }: { children: ReactNode }) => (
    <QueryClientProvider client={client}>
      <App>{children}</App>
    </QueryClientProvider>
  );
  return renderHook(() => useDigestSubscription(), { wrapper });
}

describe('useDigestSubscription', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    fetchMock.mockResolvedValue({ enabled: false, last_sent_at: null });
  });

  it('shows the saved choice at once, without a second read', async () => {
    setMock.mockResolvedValue({ enabled: true, last_sent_at: null });
    const { result } = renderDigest();
    await waitFor(() => expect(result.current.query.data?.enabled).toBe(false));
    act(() => result.current.mutation.mutate(true));
    await waitFor(() => expect(result.current.query.data?.enabled).toBe(true));
    expect(setMock.mock.calls[0]![0]).toBe(true);
    expect(fetchMock).toHaveBeenCalledTimes(1);
  });

  it('keeps the old choice when the change fails', async () => {
    setMock.mockRejectedValue(new Error('No connection'));
    const { result } = renderDigest();
    await waitFor(() => expect(result.current.query.data).toBeDefined());
    act(() => result.current.mutation.mutate(true));
    await waitFor(() => expect(result.current.mutation.isError).toBe(true));
    expect(result.current.query.data?.enabled).toBe(false);
  });
});
