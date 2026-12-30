import { beforeEach, describe, expect, it, vi } from 'vitest';
import { renderHook, waitFor } from '@testing-library/react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import type { ReactNode } from 'react';
import type { AuthUser } from '@/api/auth';
import type { ConfigurationCheckup } from '@/types/api';
import { useAuthStore } from '@/store/authStore';
import type { Permission } from '@/utils/permissions';

const { getConfigurationCheckup } = vi.hoisted(() => ({ getConfigurationCheckup: vi.fn() }));
vi.mock('@/api/admin', async () => {
  const actual = await vi.importActual<typeof import('@/api/admin')>('@/api/admin');
  return { ...actual, getConfigurationCheckup };
});

const { useConfigurationCheckup } = await import('../useConfigurationCheckup');

const checkup: ConfigurationCheckup = {
  evaluated_at: '2026-12-29T09:14:00Z',
  summary: { critical: 0, warning: 0, info: 0 },
  areas: [],
  checks: [],
};

function signIn(permissions: Permission[]) {
  useAuthStore.setState({ user: { id: 'u', permissions } as unknown as AuthUser });
}

function wrapper() {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  return ({ children }: { children: ReactNode }) => (
    <QueryClientProvider client={client}>{children}</QueryClientProvider>
  );
}

describe('useConfigurationCheckup (#1465)', () => {
  beforeEach(() => {
    getConfigurationCheckup.mockReset();
    getConfigurationCheckup.mockResolvedValue(checkup);
  });

  it('sends no request without SETUP_PROGRESS_VIEW', () => {
    signIn(['DATASOURCE_MANAGE']);
    const { result } = renderHook(() => useConfigurationCheckup(), { wrapper: wrapper() });
    expect(result.current.fetchStatus).toBe('idle');
    expect(result.current.isLoading).toBe(false);
    expect(getConfigurationCheckup).not.toHaveBeenCalled();
  });

  it('shares one request between consumers mounted together', async () => {
    signIn(['SETUP_PROGRESS_VIEW']);
    const useBoth = () => [useConfigurationCheckup(), useConfigurationCheckup()] as const;
    const { result } = renderHook(useBoth, { wrapper: wrapper() });
    await waitFor(() => expect(result.current[1].data).toEqual(checkup));
    expect(result.current[0].data).toEqual(checkup);
    expect(getConfigurationCheckup).toHaveBeenCalledTimes(1);
  });

  it('asks again on the way back from a page, showing the last answer meanwhile', async () => {
    signIn(['SETUP_PROGRESS_VIEW']);
    const shared = wrapper();
    const first = renderHook(() => useConfigurationCheckup(), { wrapper: shared });
    await waitFor(() => expect(first.result.current.data).toEqual(checkup));
    first.unmount();

    const fixed = { ...checkup, areas: [{ area: 'SAML' as const, configured: true }] };
    getConfigurationCheckup.mockResolvedValue(fixed);
    const second = renderHook(() => useConfigurationCheckup(), { wrapper: shared });
    expect(second.result.current.data).toEqual(checkup);
    expect(second.result.current.isLoading).toBe(false);
    await waitFor(() => expect(second.result.current.data).toEqual(fixed));
  });

  it('can reuse an answer less than a minute old', async () => {
    signIn(['SETUP_PROGRESS_VIEW']);
    const shared = wrapper();
    const first = renderHook(() => useConfigurationCheckup(), { wrapper: shared });
    await waitFor(() => expect(first.result.current.data).toEqual(checkup));
    first.unmount();

    const second = renderHook(() => useConfigurationCheckup({ reuseRecent: true }), {
      wrapper: shared,
    });
    expect(second.result.current.data).toEqual(checkup);
    expect(second.result.current.fetchStatus).toBe('idle');
    expect(getConfigurationCheckup).toHaveBeenCalledTimes(1);
  });
});
