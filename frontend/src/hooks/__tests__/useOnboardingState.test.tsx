import { beforeEach, describe, expect, it, vi } from 'vitest';
import { act, renderHook, waitFor } from '@testing-library/react';
import { focusManager, QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { message } from 'antd';
import type { ReactNode } from 'react';
import type { AuthUser } from '@/api/auth';
import type { MePreferences, OnboardingStepId, TourId } from '@/types/api';

const { getMock, patchMock } = vi.hoisted(() => ({ getMock: vi.fn(), patchMock: vi.fn() }));

vi.mock('@/api/preferences', async () => {
  const actual = await vi.importActual<typeof import('@/api/preferences')>('@/api/preferences');
  return { ...actual, getMyPreferences: getMock, patchMyPreferences: patchMock };
});

const { preferenceKeys } = await import('@/api/preferences');
const { useAuthStore } = await import('@/store/authStore');
const { ONBOARDING_KEY, useOnboardingState } = await import('../useOnboardingState');
const { usePreferencesSync } = await import('../usePreferencesSync');

const user = (id: string): AuthUser => ({
  id,
  email: `${id}@example.com`,
  display_name: id,
  role: 'ANALYST',
  role_id: null,
  permissions: [],
  auth_provider: 'LOCAL',
  totp_enabled: false,
  platform_admin: false,
  preferred_language: null,
});

function deferred<T = void>() {
  let resolve!: (value: T) => void;
  let reject!: (error: unknown) => void;
  const promise = new Promise<T>((res, rej) => {
    resolve = res;
    reject = rej;
  });
  return { promise, resolve, reject };
}

const documentWith = (value?: unknown, others: Record<string, unknown> = {}): MePreferences => ({
  preferences: value === undefined ? others : { ...others, [ONBOARDING_KEY]: value },
});

function setup(document?: MePreferences) {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  if (document) client.setQueryData(preferenceKeys.me(), document);
  const wrapper = ({ children }: { children: ReactNode }) => (
    <QueryClientProvider client={client}>{children}</QueryClientProvider>
  );
  const { result } = renderHook(() => useOnboardingState(), { wrapper });
  return {
    client,
    wrapper,
    result,
    cached: () => client.getQueryData<MePreferences>(preferenceKeys.me())?.preferences,
  };
}

const sent = () => patchMock.mock.calls.map(([changes]) => (changes as Record<string, unknown>)[ONBOARDING_KEY]);
/** One tick for the answers, and one for the render, which TanStack Query schedules after them. */
const flush = () =>
  act(async () => {
    for (let tick = 0; tick < 2; tick += 1) await new Promise((r) => setTimeout(r, 0));
  });

describe('useOnboardingState', () => {
  beforeEach(() => {
    getMock.mockReset();
    patchMock.mockReset();
    patchMock.mockResolvedValue(documentWith());
    useAuthStore.setState({ user: user('u-1') });
  });

  it('gives the defaults to a user who never wrote it', () => {
    const { result } = setup(documentWith());
    expect(result.current.ready).toBe(true);
    expect(result.current.state).toEqual({ steps: [], tours_seen: [] });
  });

  it('tells a restored welcome from one that was never dismissed', () => {
    const { result } = setup(documentWith({ welcome_dismissed: false, whats_new_seen: '2.11.0' }));
    expect(result.current.state).toEqual({
      welcome_dismissed: false,
      whats_new_seen: '2.11.0',
      steps: [],
      tours_seen: [],
    });
  });

  it.each([
    ['a list', ['x']],
    ['null', null],
    ['text', 'x'],
    ['wrong field types', { welcome_dismissed: 'yes', steps: 'review_queue', tours_seen: 3, whats_new_seen: 2 }],
  ])('ignores a stored value that is %s', (_name, value) => {
    const { result } = setup(documentWith(value));
    expect(result.current.ready).toBe(true);
    expect(result.current.state).toEqual({ steps: [], tours_seen: [] });
  });

  it('drops unknown ids from the state but keeps what a newer version stored', async () => {
    const { result } = setup(
      documentWith({ steps: ['later_step', 'review_queue'], tours_seen: ['later_tour'], later: 1 }),
    );
    expect(result.current.state).toEqual({ steps: ['review_queue'], tours_seen: [] });

    act(() => result.current.markTourSeen('editor'));
    await flush();
    expect(sent()).toEqual([
      { steps: ['later_step', 'review_queue'], tours_seen: ['later_tour', 'editor'], later: 1 },
    ]);
    expect(result.current.state.tours_seen).toEqual(['editor']);
  });

  it.each([
    ['dismissWelcome', undefined, { welcome_dismissed: true }],
    ['restoreWelcome', undefined, { welcome_dismissed: false }],
    ['markStep', 'review_queue', { steps: ['review_queue'] }],
    ['markTourSeen', 'reviews', { tours_seen: ['dashboard', 'reviews'] }],
    ['markWhatsNewSeen', '2.12.0', { whats_new_seen: '2.12.0' }],
  ] as const)('%s writes the merged value, ahead of the answer', async (name, arg, change) => {
    const { result, cached } = setup(
      documentWith({ tours_seen: ['dashboard'] }, { 'ui.theme': 'dark' }),
    );
    const call = result.current[name] as (value?: string) => void;
    const write = deferred<MePreferences>();
    patchMock.mockReturnValueOnce(write.promise);
    act(() => call(arg));
    const expected = { tours_seen: ['dashboard'], ...change };
    await flush();
    expect(result.current.state).toEqual({ steps: [], ...expected });

    write.resolve(documentWith());
    await flush();
    expect(result.current.state).toEqual({ steps: [], ...expected });
    expect(cached()).toEqual({ 'ui.theme': 'dark', [ONBOARDING_KEY]: expected });
    expect(patchMock).toHaveBeenCalledExactlyOnceWith({ [ONBOARDING_KEY]: expected });
  });

  it('sends one request for the same mark twice, and none for a stored value', async () => {
    const { result } = setup(documentWith({ steps: ['review_queue'], whats_new_seen: '2.11.0' }));
    act(() => {
      result.current.markTourSeen('editor');
      result.current.markTourSeen('editor');
      result.current.markStep('review_queue');
      result.current.markWhatsNewSeen('2.11.0');
    });
    await flush();
    act(() => result.current.markTourSeen('editor'));
    await flush();
    expect(patchMock).toHaveBeenCalledTimes(1);
  });

  it('takes a failed write back without a toast', async () => {
    const toast = vi.spyOn(message, 'error');
    const write = deferred<MePreferences>();
    patchMock.mockReturnValueOnce(write.promise);
    const { result, cached } = setup(documentWith({ tours_seen: ['editor'] }));
    act(() => result.current.dismissWelcome());
    await flush();
    expect(result.current.state.welcome_dismissed).toBe(true);
    write.reject(new Error('down'));
    await flush();
    expect(cached()).toEqual({ [ONBOARDING_KEY]: { tours_seen: ['editor'] } });
    expect(result.current.state).toEqual({ steps: [], tours_seen: ['editor'] });
    expect(toast).not.toHaveBeenCalled();
    toast.mockRestore();
  });

  it('sends one write at a time, and a failed one does not lose the next', async () => {
    const first = deferred<MePreferences>();
    patchMock.mockReturnValueOnce(first.promise);
    const { result } = setup(documentWith());
    act(() => result.current.markTourSeen('editor'));
    await flush();
    act(() => result.current.markTourSeen('reviews'));
    await flush();
    expect(patchMock).toHaveBeenCalledTimes(1);

    first.reject(new Error('down'));
    await flush();
    expect(sent()).toEqual([{ tours_seen: ['editor'] }, { tours_seen: ['reviews'] }]);
    expect(result.current.state.tours_seen).toEqual(['reviews']);
  });

  it('goes back to what is stored when both of two writes fail', async () => {
    const first = deferred<MePreferences>();
    patchMock.mockReturnValueOnce(first.promise).mockRejectedValueOnce(new Error('down'));
    const { result } = setup(documentWith());
    act(() => result.current.markTourSeen('editor'));
    await flush();
    act(() => result.current.markTourSeen('reviews'));
    first.reject(new Error('down'));
    await flush();
    expect(patchMock).toHaveBeenCalledTimes(2);
    expect(result.current.state.tours_seen).toEqual([]);
  });

  it('does not send a waiting write as the next user', async () => {
    const first = deferred<MePreferences>();
    patchMock.mockReturnValueOnce(first.promise);
    const { result } = setup(documentWith());
    act(() => result.current.markTourSeen('editor'));
    await flush();
    act(() => result.current.markTourSeen('reviews'));
    act(() => useAuthStore.setState({ user: user('u-2') }));
    first.resolve(documentWith());
    await flush();
    expect(patchMock).toHaveBeenCalledTimes(1);
  });

  describe('beside usePreferencesSync', () => {
    function mountBoth() {
      const view = setup();
      renderHook(() => usePreferencesSync(), { wrapper: view.wrapper });
      return view;
    }

    it('adds no request, and is ready once the document is there', async () => {
      const read = deferred<MePreferences>();
      getMock.mockReturnValue(read.promise);
      const { result } = mountBoth();
      expect(result.current.ready).toBe(false);
      act(() => result.current.markStep('review_queue' satisfies OnboardingStepId));
      read.resolve(documentWith({ tours_seen: ['editor'] satisfies TourId[] }));
      await waitFor(() => expect(result.current.ready).toBe(true));
      expect(result.current.state).toEqual({ steps: [], tours_seen: ['editor'] });
      expect(getMock).toHaveBeenCalledTimes(1);
      // Before the document is known, a write could replace what it holds.
      expect(patchMock).not.toHaveBeenCalled();
    });

    it('stays not ready after a failed read, without a toast', async () => {
      const toast = vi.spyOn(message, 'error');
      getMock.mockRejectedValue(new Error('down'));
      const { client, result } = mountBoth();
      await waitFor(() => expect(client.getQueryState(preferenceKeys.me())?.status).toBe('error'));
      expect(result.current.ready).toBe(false);
      act(() => result.current.dismissWelcome());
      await flush();
      expect(patchMock).not.toHaveBeenCalled();
      expect(toast).not.toHaveBeenCalled();
      toast.mockRestore();
    });

    it.each(['before', 'after'])(
      'is not undone by a read that started before the write and ends %s it',
      async (order) => {
        getMock.mockResolvedValueOnce(documentWith());
        const { result } = mountBoth();
        await waitFor(() => expect(result.current.ready).toBe(true));

        const stale = deferred<MePreferences>();
        const write = deferred<MePreferences>();
        getMock.mockReturnValueOnce(stale.promise);
        patchMock.mockReturnValueOnce(write.promise);
        act(() => {
          focusManager.setFocused(false);
          focusManager.setFocused(true);
        });
        await waitFor(() => expect(getMock).toHaveBeenCalledTimes(2));

        act(() => result.current.dismissWelcome());
        const answers = [() => stale.resolve(documentWith()), () => write.resolve(documentWith())];
        if (order === 'after') answers.reverse();
        for (const answer of answers) {
          answer();
          await flush();
        }
        expect(result.current.state.welcome_dismissed).toBe(true);
      },
    );

    describe('when a read lands while a write is on its way', () => {
      async function readDuringWrite() {
        getMock.mockResolvedValueOnce(documentWith());
        const view = mountBoth();
        await waitFor(() => expect(view.result.current.ready).toBe(true));
        const write = deferred<MePreferences>();
        patchMock.mockReturnValueOnce(write.promise);
        act(() => view.result.current.dismissWelcome());
        await flush();
        // Another device has seen a tour in the meantime.
        getMock.mockResolvedValueOnce(documentWith({ tours_seen: ['dashboard'] }));
        act(() => {
          focusManager.setFocused(false);
          focusManager.setFocused(true);
        });
        await waitFor(() => expect(view.result.current.state.tours_seen).toEqual(['dashboard']));
        return { ...view, write };
      }

      it('shows both, before and after the answer', async () => {
        const { result, write } = await readDuringWrite();
        expect(result.current.state.welcome_dismissed).toBe(true);
        write.resolve(documentWith());
        await flush();
        expect(result.current.state).toEqual({
          welcome_dismissed: true,
          steps: [],
          tours_seen: ['dashboard'],
        });
      });

      it('keeps what it brought when the write fails, also in the next write', async () => {
        const { result, write } = await readDuringWrite();
        write.reject(new Error('down'));
        await flush();
        expect(result.current.state).toEqual({ steps: [], tours_seen: ['dashboard'] });
        act(() => result.current.markTourSeen('editor'));
        await flush();
        expect(sent().at(-1)).toEqual({ tours_seen: ['dashboard', 'editor'] });
      });
    });
  });
});
