import { beforeEach, describe, expect, it, vi } from 'vitest';
import { act, renderHook, waitFor } from '@testing-library/react';
import { StrictMode, type ReactNode } from 'react';
import { MemoryRouter, useLocation, useNavigate } from 'react-router-dom';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { preferenceKeys } from '@/api/preferences';
import { savedViewKeys } from '@/api/savedViews';
import { useAuthStore } from '@/store/authStore';
import { usePreferencesStore } from '@/store/preferencesStore';
import type { SavedView } from '@/types/api';
import { enumParam, pageParam } from '@/utils/listUrlParams';
import { useListUrlState } from '../useListUrlState';
import { usePreferencesSync } from '../usePreferencesSync';

const { listSavedViews } = vi.hoisted(() => ({ listSavedViews: vi.fn() }));
vi.mock('@/api/savedViews', async () => ({
  ...(await vi.importActual<typeof import('@/api/savedViews')>('@/api/savedViews')),
  listSavedViews,
}));

const preferences = vi.hoisted(() => ({ getMyPreferences: vi.fn(), patchMyPreferences: vi.fn() }));
vi.mock('@/api/preferences', async () => ({
  ...(await vi.importActual<typeof import('@/api/preferences')>('@/api/preferences')),
  ...preferences,
}));

const { useDefaultView } = await import('../useSavedViews');

const SPEC = { status: enumParam(['OPEN', 'FAILED'] as const), page: pageParam() };

const view = (id: string, status: string, isDefault: boolean): SavedView => ({
  id,
  list: 'queries',
  name: id,
  is_default: isDefault,
  state: { v: 1, filters: { status }, hidden_columns: ['risk'] },
  created_at: '',
  updated_at: '',
});

function setup(entry: string, { retry = false }: { retry?: boolean } = {}) {
  const client = new QueryClient({ defaultOptions: { queries: { retry, staleTime: 30_000 } } });
  const wrapper = ({ children }: { children: ReactNode }) => (
    <StrictMode>
      <QueryClientProvider client={client}>
        <MemoryRouter initialEntries={[entry]}>{children}</MemoryRouter>
      </QueryClientProvider>
    </StrictMode>
  );
  const seen: string[] = [];
  const hook = renderHook(
    () => {
      const list = useListUrlState(SPEC);
      const ready = useDefaultView('queries', list);
      const { search } = useLocation();
      if (ready) seen.push(search);
      return { list, ready, search, navigate: useNavigate() };
    },
    { wrapper },
  );
  return { ...hook, client, seen, wrapper };
}

describe('useDefaultView', () => {
  beforeEach(() => {
    usePreferencesStore.setState({ listColumns: {} });
    listSavedViews.mockReset().mockResolvedValue([view('a', 'OPEN', false), view('b', 'FAILED', true)]);
  });

  it('applies the default to a fresh visit and is never ready before that', async () => {
    const { result, seen } = setup('/x?tab=queries');
    expect(result.current.ready).toBe(false);
    await waitFor(() => expect(result.current.ready).toBe(true));
    expect(result.current.search).toBe('?tab=queries&status=FAILED');
    expect(usePreferencesStore.getState().listColumns.queries).toEqual(['risk']);
    expect(new Set(seen)).toEqual(new Set(['?tab=queries&status=FAILED']));
  });

  it('is ready at once for a URL with a parameter of the list', () => {
    const { result } = setup('/x?page=0');
    expect(result.current.ready).toBe(true);
  });

  it('is ready after the first failed attempt, before the retries end', async () => {
    listSavedViews.mockRejectedValue(new Error('down'));
    const { result } = setup('/x', { retry: true });
    await waitFor(() => expect(result.current.ready).toBe(true), { timeout: 900 });
    expect(listSavedViews).toHaveBeenCalledTimes(1);
    expect(result.current.search).toBe('');
  });

  it('keeps a cleared list cleared, also when the user comes back to it', async () => {
    const { result } = setup('/x');
    await waitFor(() => expect(result.current.search).toBe('?status=FAILED'));
    act(() => result.current.list.reset());
    act(() => void result.current.navigate('/x?status=OPEN'));
    act(() => void result.current.navigate(-1));
    await waitFor(() => expect(result.current.ready).toBe(true));
    expect(result.current.search).toBe('');
  });

  it('applies it again to a new visit of the page that is already open', async () => {
    const { result } = setup('/x?status=OPEN');
    await waitFor(() => expect(listSavedViews).toHaveBeenCalled());
    act(() => void result.current.navigate('/x'));
    await waitFor(() => expect(result.current.search).toBe('?status=FAILED'));
  });

  it('writes columns that are hidden already only until the stored preferences are known', async () => {
    const hidden = ['risk'];
    usePreferencesStore.setState({ listColumns: { queries: hidden } });
    const { result, client } = setup('/x');
    await waitFor(() => expect(result.current.search).toBe('?status=FAILED'));
    // A new array marks the key as changed here, so that it wins over what the server still holds.
    const written = usePreferencesStore.getState().listColumns.queries;
    expect(written).toEqual(hidden);
    expect(written).not.toBe(hidden);

    client.setQueryData(preferenceKeys.me(), { preferences: {} });
    act(() => void result.current.navigate('/x'));
    await waitFor(() => expect(result.current.search).toBe('?status=FAILED'));
    expect(usePreferencesStore.getState().listColumns.queries).toBe(written);
  });

  it('keeps the columns of the default when the stored preferences arrive after it', async () => {
    useAuthStore.setState({ user: { id: 'u-1' } as ReturnType<typeof useAuthStore.getState>['user'] });
    let answer: (document: unknown) => void = () => {};
    preferences.getMyPreferences.mockReturnValue(new Promise((resolve) => (answer = resolve)));
    preferences.patchMyPreferences.mockResolvedValue(undefined);
    listSavedViews.mockResolvedValue([
      { ...view('b', 'FAILED', true), state: { filters: { status: 'FAILED' }, hidden_columns: [] } },
    ]);
    const { result, client, wrapper } = setup('/x');
    const sync = renderHook(() => usePreferencesSync(), { wrapper });
    await waitFor(() => expect(result.current.search).toBe('?status=FAILED'));

    act(() => answer({ preferences: { 'lists.queries': { hidden_columns: ['risk'] } } }));
    await waitFor(() => expect(client.getQueryData(preferenceKeys.me())).toBeDefined());
    expect(usePreferencesStore.getState().listColumns.queries).toEqual([]);
    sync.unmount();
    useAuthStore.setState({ user: null });
  });

  it('does not apply a view that becomes the default while the list is open', async () => {
    listSavedViews.mockResolvedValue([view('a', 'OPEN', false)]);
    const { result, client } = setup('/x');
    await waitFor(() => expect(result.current.ready).toBe(true));
    act(() => client.setQueryData(savedViewKeys.list('queries'), [view('a', 'OPEN', true)]));
    expect(result.current.ready).toBe(true);
    expect(result.current.search).toBe('');
  });
});
