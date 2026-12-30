import { beforeEach, describe, expect, it, vi } from 'vitest';
import { renderHook, waitFor } from '@testing-library/react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import type { ReactNode } from 'react';
import type { AuthUser } from '@/api/auth';

const mocks = vi.hoisted(() => ({
  accessQueue: vi.fn(),
  erasureQueue: vi.fn(),
}));

vi.mock('@/api/accessRequests', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@/api/accessRequests')>()),
  listPendingAccessRequests: mocks.accessQueue,
}));
vi.mock('@/api/lifecycle', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@/api/lifecycle')>()),
  listErasureQueue: mocks.erasureQueue,
}));

const { useAuthStore } = await import('@/store/authStore');
const { usePendingSwitchedOffQueues } = await import('../useSwitchedOffQueues');

const page = (total: number) => ({
  content: [],
  page: 0,
  size: 1,
  total_elements: total,
  total_pages: total > 0 ? 1 : 0,
});

const signIn = (overrides: Partial<AuthUser>) =>
  useAuthStore.setState({
    user: { id: 'u-1', permissions: ['ACCESS_REQUEST_REVIEW', 'ERASURE_REVIEW'], ...overrides } as AuthUser,
    accessToken: 't',
  });

function setup() {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  const wrapper = ({ children }: { children: ReactNode }) => (
    <QueryClientProvider client={client}>{children}</QueryClientProvider>
  );
  return renderHook(() => usePendingSwitchedOffQueues(), { wrapper });
}

describe('usePendingSwitchedOffQueues', () => {
  beforeEach(() => {
    mocks.accessQueue.mockReset().mockResolvedValue(page(0));
    mocks.erasureQueue.mockReset().mockResolvedValue(page(0));
  });

  it('probes nothing while both surfaces are offered', async () => {
    signIn({});
    const { result } = setup();

    expect(result.current).toEqual({ accessRequests: false, erasureRequests: false });
    await new Promise((r) => setTimeout(r, 0));
    expect(mocks.accessQueue).not.toHaveBeenCalled();
    expect(mocks.erasureQueue).not.toHaveBeenCalled();
  });

  it('reports a switched-off queue that still holds pending work', async () => {
    mocks.erasureQueue.mockResolvedValue(page(2));
    signIn({ offers_access_requests: false, offers_erasure_requests: false });
    const { result } = setup();

    await waitFor(() => expect(result.current.erasureRequests).toBe(true));
    expect(result.current.accessRequests).toBe(false);
    expect(mocks.accessQueue).toHaveBeenCalledWith({ size: 1 });
    expect(mocks.erasureQueue).toHaveBeenCalledWith({ size: 1 });
  });

  it('never probes a queue the user may not review', async () => {
    mocks.accessQueue.mockResolvedValue(page(3));
    signIn({ offers_access_requests: false, permissions: ['ERASURE_REVIEW'] });
    const { result } = setup();

    await new Promise((r) => setTimeout(r, 0));
    expect(mocks.accessQueue).not.toHaveBeenCalled();
    expect(result.current.accessRequests).toBe(false);
  });
});
