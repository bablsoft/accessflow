import { beforeEach, describe, expect, it, vi } from 'vitest';
import { renderHook, waitFor } from '@testing-library/react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import type { ReactNode } from 'react';
import type { AuthUser } from '@/api/auth';

const mocks = vi.hoisted(() => ({
  accessQueue: vi.fn(),
  erasureQueue: vi.fn(),
  myErasures: vi.fn(),
}));

vi.mock('@/api/accessRequests', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@/api/accessRequests')>()),
  listPendingAccessRequests: mocks.accessQueue,
}));
vi.mock('@/api/lifecycle', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@/api/lifecycle')>()),
  listErasureQueue: mocks.erasureQueue,
  listMyErasures: mocks.myErasures,
}));

const { useSwitchedOffSurfaceWork } = await import('../useSwitchedOffSurfaceWork');

const page = (total: number) => ({
  content: [],
  page: 0,
  size: 1,
  total_elements: total,
  total_pages: total > 0 ? 1 : 0,
});

const user = (overrides: Partial<AuthUser> = {}) =>
  ({
    id: 'u-1',
    permissions: ['ACCESS_REQUEST_REVIEW', 'ERASURE_REVIEW', 'QUERY_SUBMIT_SELECT'],
    ...overrides,
  }) as AuthUser;

function setup(u: AuthUser | null) {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  const wrapper = ({ children }: { children: ReactNode }) => (
    <QueryClientProvider client={client}>{children}</QueryClientProvider>
  );
  return renderHook(() => useSwitchedOffSurfaceWork(u), { wrapper });
}

const settle = () => new Promise((r) => setTimeout(r, 0));

describe('useSwitchedOffSurfaceWork', () => {
  beforeEach(() => {
    mocks.accessQueue.mockReset().mockResolvedValue(page(0));
    mocks.erasureQueue.mockReset().mockResolvedValue(page(0));
    mocks.myErasures.mockReset().mockResolvedValue(page(0));
  });

  it('probes nothing while both surfaces are offered', async () => {
    const { result } = setup(user());
    await settle();

    expect(result.current.reviewQueues).toEqual({ accessRequests: false, erasureRequests: false });
    expect(result.current.ownRequests).toEqual({ erasureRequests: false });
    expect(mocks.accessQueue).not.toHaveBeenCalled();
    expect(mocks.erasureQueue).not.toHaveBeenCalled();
    expect(mocks.myErasures).not.toHaveBeenCalled();
  });

  it('reports a switched-off queue holding pending requests, and the user’s own erasures', async () => {
    mocks.erasureQueue.mockResolvedValue(page(2));
    mocks.myErasures.mockResolvedValue(page(1));
    const { result } = setup(user({ offers_access_requests: false, offers_erasure_requests: false }));

    await waitFor(() => expect(result.current.reviewQueues.erasureRequests).toBe(true));
    await waitFor(() => expect(result.current.ownRequests.erasureRequests).toBe(true));
    expect(result.current.reviewQueues.accessRequests).toBe(false);
    expect(mocks.accessQueue).toHaveBeenCalledWith({ size: 1 });
    expect(mocks.myErasures).toHaveBeenCalledWith({ size: 1 });
  });

  it('counts a check that fails as work, so the entry is not hidden', async () => {
    mocks.accessQueue.mockRejectedValue(new Error('down'));
    const { result } = setup(user({ offers_access_requests: false }));

    await waitFor(() => expect(result.current.reviewQueues.accessRequests).toBe(true));
  });

  it('never probes what the user could not act on', async () => {
    mocks.accessQueue.mockResolvedValue(page(3));
    const { result } = setup(
      user({
        offers_access_requests: false,
        offers_erasure_requests: false,
        permissions: ['ERASURE_REVIEW'],
      }),
    );
    await settle();

    expect(mocks.accessQueue).not.toHaveBeenCalled();
    expect(mocks.myErasures).not.toHaveBeenCalled();
    expect(result.current.reviewQueues.accessRequests).toBe(false);
  });

  it('probes nothing without a user', async () => {
    setup(null);
    await settle();

    expect(mocks.accessQueue).not.toHaveBeenCalled();
    expect(mocks.erasureQueue).not.toHaveBeenCalled();
    expect(mocks.myErasures).not.toHaveBeenCalled();
  });
});
