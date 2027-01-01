import { beforeEach, describe, expect, it, vi } from 'vitest';
import { act, renderHook, screen, waitFor } from '@testing-library/react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { AxiosError, type AxiosResponse } from 'axios';
import { App } from 'antd';
import type { ReactNode } from 'react';
import type { MePreferences } from '@/types/api';
import '@/i18n';

const { patchMock } = vi.hoisted(() => ({ patchMock: vi.fn() }));
vi.mock('@/api/preferences', async () => {
  const actual = await vi.importActual<typeof import('@/api/preferences')>('@/api/preferences');
  return { ...actual, patchMyPreferences: patchMock };
});

const { preferenceKeys } = await import('@/api/preferences');
const { FAVORITES_KEY, MAX_FAVORITES, RECENT_KEY, useDatasourceShortcuts } = await import(
  '../useDatasourceShortcuts'
);

function setup(preferences?: Record<string, unknown>) {
  const client = new QueryClient();
  if (preferences) client.setQueryData(preferenceKeys.me(), { preferences });
  const wrapper = ({ children }: { children: ReactNode }) => (
    <QueryClientProvider client={client}>
      <App>{children}</App>
    </QueryClientProvider>
  );
  const { result } = renderHook(() => useDatasourceShortcuts(), { wrapper });
  return {
    result,
    stored: () => client.getQueryData<MePreferences>(preferenceKeys.me())?.preferences,
  };
}

describe('useDatasourceShortcuts (#1499)', () => {
  beforeEach(() => {
    patchMock.mockReset().mockResolvedValue({ preferences: {} });
  });

  it('is not ready and writes nothing until the preferences were read', () => {
    const { result } = setup();
    expect(result.current).toMatchObject({ ready: false, favorites: [], recent: [] });
    act(() => {
      result.current.toggleFavorite('a');
      result.current.recordUse('a');
    });
    expect(patchMock).not.toHaveBeenCalled();
  });

  it.each([
    ['an object', { a: true }],
    ['text', 'a'],
    ['a list with something else in it', ['a', 3]],
    ['null', null],
  ])('reads %s as empty', (_name, value) => {
    const { result } = setup({ [FAVORITES_KEY]: value, [RECENT_KEY]: value });
    expect(result.current).toMatchObject({ ready: true, favorites: [], recent: [] });
  });

  it('adds and removes a favourite, ahead of the answer, without touching the recents', async () => {
    let answer!: (value: MePreferences) => void;
    patchMock.mockReturnValueOnce(new Promise((resolve) => (answer = resolve)));
    const { result, stored } = setup({ [FAVORITES_KEY]: ['a'], [RECENT_KEY]: ['r'] });

    act(() => result.current.toggleFavorite('b'));
    await waitFor(() => expect(result.current.isFavorite('b')).toBe(true));
    expect(stored()![FAVORITES_KEY]).toEqual(['a']);
    await act(async () => answer({ preferences: {} }));
    await waitFor(() => expect(stored()![FAVORITES_KEY]).toEqual(['a', 'b']));

    act(() => result.current.toggleFavorite('a'));
    await waitFor(() => expect(stored()![FAVORITES_KEY]).toEqual(['b']));
    expect(result.current.isFavorite('a')).toBe(false);
    expect(patchMock.mock.calls).toEqual([
      [{ [FAVORITES_KEY]: ['a', 'b'] }],
      [{ [FAVORITES_KEY]: ['b'] }],
    ]);
  });

  it('takes a failed star back and shows what the server said', async () => {
    patchMock.mockRejectedValueOnce(
      new AxiosError('bad', undefined, undefined, undefined, {
        status: 400,
        data: { detail: 'Preferences are too large' },
      } as AxiosResponse),
    );
    const { result } = setup({});
    act(() => result.current.toggleFavorite('a'));
    expect(await screen.findByText('Preferences are too large')).toBeInTheDocument();
    await waitFor(() => expect(result.current.isFavorite('a')).toBe(false));
  });

  it('refuses one favourite too many, and still removes one', async () => {
    const full = Array.from({ length: MAX_FAVORITES }, (_, i) => `ds-${i}`);
    const { result } = setup({ [FAVORITES_KEY]: full });
    act(() => result.current.toggleFavorite('extra'));
    expect(await screen.findByText(/at most 50 favourite datasources/)).toBeInTheDocument();
    expect(patchMock).not.toHaveBeenCalled();

    act(() => result.current.toggleFavorite('ds-0'));
    await waitFor(() => expect(patchMock).toHaveBeenCalledTimes(1));
  });

  it.each([
    ['puts a new one first', ['a', 'b'], 'c', ['c', 'a', 'b']],
    ['moves a known one to the front', ['a', 'b', 'c'], 'c', ['c', 'a', 'b']],
    ['keeps five', ['a', 'b', 'c', 'd', 'e'], 'f', ['f', 'a', 'b', 'c', 'd']],
  ])('recordUse %s', async (_name, before, id, after) => {
    const { result } = setup({ [RECENT_KEY]: before });
    act(() => result.current.recordUse(id));
    await waitFor(() => expect(result.current.recent).toEqual(after));
    expect(patchMock).toHaveBeenCalledExactlyOnceWith({ [RECENT_KEY]: after });
  });

  it('recordUse sends nothing for the newest one, and a failure is silent', async () => {
    patchMock.mockRejectedValueOnce(new Error('down'));
    const { result } = setup({ [RECENT_KEY]: ['a'] });
    act(() => result.current.recordUse('a'));
    expect(patchMock).not.toHaveBeenCalled();

    act(() => result.current.recordUse('b'));
    await waitFor(() => expect(patchMock).toHaveBeenCalledTimes(1));
    await waitFor(() => expect(result.current.recent).toEqual(['a']));
    expect(document.querySelector('.ant-message-notice')).toBeNull();
  });
});
