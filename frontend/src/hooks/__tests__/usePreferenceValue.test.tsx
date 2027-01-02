import { beforeEach, describe, expect, it, vi } from 'vitest';
import { act, renderHook, waitFor } from '@testing-library/react';
import { onlineManager, QueryClientProvider } from '@tanstack/react-query';
import type { ReactNode } from 'react';
import { createQueryClient } from '@/api/queryClient';
import type { MePreferences } from '@/types/api';

// How writes queue, overlap with reads and end with the session is covered through
// `useOnboardingState`; this covers what its callers choose: the key, `parse` and `onError`.
const { patchMock } = vi.hoisted(() => ({ patchMock: vi.fn() }));
vi.mock('@/api/preferences', async () => {
  const actual = await vi.importActual<typeof import('@/api/preferences')>('@/api/preferences');
  return { ...actual, patchMyPreferences: patchMock };
});

const { preferenceKeys } = await import('@/api/preferences');
const { usePreferenceValue } = await import('../usePreferenceValue');

const asNumber = (stored: unknown) => (typeof stored === 'number' ? stored : 0);

function setup(preferences?: Record<string, unknown>, onError?: (error: unknown) => void) {
  const client = createQueryClient();
  if (preferences) client.setQueryData(preferenceKeys.me(), { preferences });
  const wrapper = ({ children }: { children: ReactNode }) => (
    <QueryClientProvider client={client}>{children}</QueryClientProvider>
  );
  const { result } = renderHook(
    () => ({
      a: usePreferenceValue('editor.a', asNumber, onError),
      b: usePreferenceValue('editor.b', asNumber),
    }),
    { wrapper },
  );
  const stored = () => client.getQueryData<MePreferences>(preferenceKeys.me())?.preferences;
  return { result, stored };
}

describe('usePreferenceValue', () => {
  beforeEach(() => {
    patchMock.mockReset().mockResolvedValue({ preferences: {} });
  });

  it('parses the stored value and is not ready without a document', () => {
    expect(setup().result.current.a).toMatchObject({ value: 0, ready: false });
    expect(setup({ 'editor.a': 'x' }).result.current.a).toMatchObject({ value: 0, ready: true });
    expect(setup({ 'editor.a': 4 }).result.current.a).toMatchObject({ value: 4, ready: true });
  });

  it('writes its own key only', async () => {
    const { result, stored } = setup({ 'editor.a': 1, 'editor.b': 2 });
    act(() => result.current.a.write(() => 7));
    await waitFor(() => expect(stored()).toEqual({ 'editor.a': 7, 'editor.b': 2 }));
    expect(patchMock).toHaveBeenCalledExactlyOnceWith({ 'editor.a': 7 });
    expect(result.current.b.value).toBe(2);
  });

  it('reports a failed write to its caller and takes it back', async () => {
    const onError = vi.fn();
    const failure = new Error('down');
    patchMock.mockRejectedValueOnce(failure);
    const { result, stored } = setup({ 'editor.a': 1 }, onError);
    act(() => result.current.a.write(() => 7));
    await waitFor(() => expect(onError).toHaveBeenCalledTimes(1));
    expect(onError.mock.calls[0]![0]).toBe(failure);
    await waitFor(() => expect(result.current.a.value).toBe(1));
    expect(stored()).toEqual({ 'editor.a': 1 });
  });

  it('keeps a write made offline on screen and sends it once the connection is back', async () => {
    const { result, stored } = setup({ 'editor.a': 1 });
    onlineManager.setOnline(false);
    try {
      act(() => result.current.a.write(() => 7));
      await waitFor(() => expect(result.current.a.value).toBe(7));
      expect(patchMock).not.toHaveBeenCalled();
    } finally {
      act(() => onlineManager.setOnline(true));
    }
    await waitFor(() => expect(stored()).toEqual({ 'editor.a': 7 }));
    expect(patchMock).toHaveBeenCalledOnce();
  });
});
