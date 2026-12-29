import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { act, renderHook } from '@testing-library/react';
import { QueryClient, QueryClientProvider, focusManager } from '@tanstack/react-query';
import { AxiosError, AxiosHeaders } from 'axios';
import type { ReactNode } from 'react';
import type { AuthUser } from '@/api/auth';
import type { MePreferences } from '@/types/api';

const { getMyPreferencesMock, patchMyPreferencesMock } = vi.hoisted(() => ({
  getMyPreferencesMock: vi.fn(),
  patchMyPreferencesMock: vi.fn(),
}));

vi.mock('@/api/preferences', async () => {
  const actual = await vi.importActual<typeof import('@/api/preferences')>('@/api/preferences');
  return {
    ...actual,
    getMyPreferences: getMyPreferencesMock,
    patchMyPreferences: patchMyPreferencesMock,
  };
});

const { useAuthStore } = await import('@/store/authStore');
const { usePreferencesStore } = await import('@/store/preferencesStore');
const { FLUSH_DELAY_MS, usePreferencesSync } = await import('../usePreferencesSync');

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

const prefs = () => usePreferencesStore.getState();
const wait = (ms: number) => act(() => vi.advanceTimersByTimeAsync(ms));
const settleRequests = () => wait(0);
const pastDebounce = () => wait(FLUSH_DELAY_MS);

function deferred<T>() {
  let resolve!: (value: T) => void;
  let reject!: (error: unknown) => void;
  const promise = new Promise<T>((res, rej) => {
    resolve = res;
    reject = rej;
  });
  return { promise, resolve, reject };
}

function httpError(status: number, data: unknown = {}): AxiosError {
  const config = { headers: new AxiosHeaders() };
  return new AxiosError('failed', undefined, config, undefined, {
    status,
    data,
    statusText: '',
    headers: {},
    config,
  });
}

function mount(reactStrictMode = false) {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  const wrapper = ({ children }: { children: ReactNode }) => (
    <QueryClientProvider client={client}>{children}</QueryClientProvider>
  );
  return renderHook(() => usePreferencesSync(), { wrapper, reactStrictMode });
}

/** Mounts for a user whose browser and document are already in step. */
async function mountSynced() {
  usePreferencesStore.setState({ syncOwner: 'u-1', syncAdopted: true, syncDirty: [] });
  const view = mount();
  await settleRequests();
  return view;
}

async function refocus() {
  act(() => {
    focusManager.setFocused(false);
    focusManager.setFocused(true);
  });
  await settleRequests();
}

describe('usePreferencesSync', () => {
  beforeEach(() => {
    vi.useFakeTimers();
    getMyPreferencesMock.mockReset().mockResolvedValue({ preferences: {} });
    patchMyPreferencesMock.mockReset().mockResolvedValue({ preferences: {} });
    usePreferencesStore.setState({ ...usePreferencesStore.getInitialState(), theme: 'light' });
    useAuthStore.setState({ user: null, accessToken: null });
    useAuthStore.setState({ user: user('u-1'), accessToken: 'jwt' });
  });

  afterEach(() => {
    focusManager.setFocused(undefined);
    vi.useRealTimers();
    vi.restoreAllMocks();
  });

  it('applies the server values without marking or sending anything', async () => {
    getMyPreferencesMock.mockResolvedValue({
      preferences: { 'ui.theme': 'dark', 'dashboard.trends_range': '7d' },
    });
    await mountSynced();
    expect(prefs()).toMatchObject({ theme: 'dark', dashboardTrendsRange: '7d', syncDirty: [] });
    await pastDebounce();
    expect(patchMyPreferencesMock).not.toHaveBeenCalled();
  });

  it('does nothing while nobody is signed in', async () => {
    useAuthStore.setState({ user: null, accessToken: null });
    mount();
    await pastDebounce();
    expect(getMyPreferencesMock).not.toHaveBeenCalled();
  });

  it('uploads the setup of a browser that never synced, once', async () => {
    usePreferencesStore.setState({ navPinned: ['audit'], dashboardTrendsRange: '7d' });
    mount();
    await settleRequests();
    expect(patchMyPreferencesMock).toHaveBeenCalledTimes(1);
    expect(patchMyPreferencesMock.mock.calls[0]![0]).toEqual({
      'nav.sidebar': { collapsed: false, expanded: [], pinned: ['audit'] },
      'dashboard.trends_range': '7d',
    });
    expect(prefs()).toMatchObject({ syncOwner: 'u-1', syncDirty: [] });
    await refocus();
    await pastDebounce();
    expect(patchMyPreferencesMock).toHaveBeenCalledTimes(1);
  });

  it('sends one debounced PATCH with only the changed keys', async () => {
    await mountSynced();
    act(() => prefs().setTheme('dark'));
    await wait(FLUSH_DELAY_MS / 2);
    act(() => prefs().toggleSidebar());
    act(() => prefs().toggleNavPinned('audit'));
    await wait(FLUSH_DELAY_MS - 1);
    expect(patchMyPreferencesMock).not.toHaveBeenCalled();
    expect(prefs().syncDirty).toEqual(['ui.theme', 'nav.sidebar']);
    await wait(1);
    expect(patchMyPreferencesMock).toHaveBeenCalledTimes(1);
    expect(patchMyPreferencesMock.mock.calls[0]![0]).toEqual({
      'ui.theme': 'dark',
      'nav.sidebar': { collapsed: true, expanded: [], pinned: ['audit'] },
    });
    expect(prefs().syncDirty).toEqual([]);
  });

  it('never sends the fields that stay in this browser', async () => {
    await mountSynced();
    act(() => {
      prefs().recordNavVisit('audit');
      prefs().setEditorPanelWidth('rail', 400);
      prefs().setHelpChatOpen(true);
      prefs().setLanguage('de');
    });
    await pastDebounce();
    expect(prefs().syncDirty).toEqual([]);
    expect(patchMyPreferencesMock).not.toHaveBeenCalled();
    act(() => prefs().setLanguage('en'));
  });

  it('sends a value that changed while the previous one was on its way', async () => {
    await mountSynced();
    const first = deferred<MePreferences>();
    patchMyPreferencesMock.mockReturnValueOnce(first.promise);
    act(() => prefs().setDashboardTrendsRange('7d'));
    await pastDebounce();
    act(() => prefs().setDashboardTrendsRange('90d'));
    await pastDebounce();
    expect(patchMyPreferencesMock).toHaveBeenCalledTimes(1);

    first.resolve({ preferences: {} });
    await settleRequests();
    expect(prefs().syncDirty).toEqual(['dashboard.trends_range']);
    await pastDebounce();
    expect(patchMyPreferencesMock.mock.calls[1]![0]).toEqual({ 'dashboard.trends_range': '90d' });
    expect(prefs().syncDirty).toEqual([]);
  });

  it('keeps a failed change and retries it when the connection returns', async () => {
    await mountSynced();
    patchMyPreferencesMock.mockRejectedValueOnce(new AxiosError('Network Error'));
    act(() => prefs().setTheme('dark'));
    await pastDebounce();
    await wait(60_000);
    expect(patchMyPreferencesMock).toHaveBeenCalledTimes(1);
    expect(prefs()).toMatchObject({ theme: 'dark', syncDirty: ['ui.theme'] });

    window.dispatchEvent(new Event('online'));
    await settleRequests();
    expect(patchMyPreferencesMock).toHaveBeenCalledTimes(2);
    expect(prefs().syncDirty).toEqual([]);
  });

  it('retries a failed change on the next fetch, and does not let that fetch undo it', async () => {
    await mountSynced();
    patchMyPreferencesMock.mockRejectedValueOnce(httpError(503));
    act(() => prefs().setTheme('dark'));
    await pastDebounce();
    getMyPreferencesMock.mockResolvedValue({ preferences: { 'ui.theme': 'light' } });
    await refocus();
    expect(patchMyPreferencesMock).toHaveBeenCalledTimes(2);
    expect(prefs()).toMatchObject({ theme: 'dark', syncDirty: [] });
  });

  it('sends a change made during a failed PATCH without waiting for a new trigger', async () => {
    await mountSynced();
    const first = deferred<MePreferences>();
    patchMyPreferencesMock.mockReturnValueOnce(first.promise);
    act(() => prefs().setTheme('dark'));
    await pastDebounce();
    act(() => prefs().toggleSidebar());
    await pastDebounce();
    first.reject(httpError(500));
    await settleRequests();
    await pastDebounce();
    expect(Object.keys(patchMyPreferencesMock.mock.calls[1]![0] as object)).toEqual([
      'ui.theme',
      'nav.sidebar',
    ]);
  });

  it('drops the key a 400 names, logs it once and still sends the others', async () => {
    const warn = vi.spyOn(console, 'warn').mockImplementation(() => undefined);
    await mountSynced();
    patchMyPreferencesMock.mockRejectedValueOnce(
      httpError(400, { error: 'USER_PREFERENCE_INVALID', reason: 'value_too_large', key: 'nav.sidebar' }),
    );
    act(() => prefs().setTheme('dark'));
    act(() => prefs().toggleSidebar());
    await pastDebounce();
    expect(prefs()).toMatchObject({ syncDirty: ['ui.theme'], sidebarCollapsed: true });
    await wait(60_000);
    expect(patchMyPreferencesMock).toHaveBeenCalledTimes(2);
    expect(patchMyPreferencesMock.mock.calls[1]![0]).toEqual({ 'ui.theme': 'dark' });
    expect(warn).toHaveBeenCalledTimes(1);
  });

  it('drops every sent key when a 400 names none', async () => {
    const warn = vi.spyOn(console, 'warn').mockImplementation(() => undefined);
    await mountSynced();
    patchMyPreferencesMock.mockRejectedValue(
      httpError(400, { error: 'USER_PREFERENCE_INVALID', reason: 'document_too_large' }),
    );
    act(() => prefs().setTheme('dark'));
    act(() => prefs().toggleSidebar());
    await pastDebounce();
    await wait(60_000);
    expect(patchMyPreferencesMock).toHaveBeenCalledTimes(1);
    expect(prefs()).toMatchObject({ theme: 'dark', sidebarCollapsed: true, syncDirty: [] });
    expect(warn).toHaveBeenCalledTimes(1);
  });

  it('reads the document again on focus, however recent the last read', async () => {
    await mountSynced();
    getMyPreferencesMock.mockResolvedValue({ preferences: { 'ui.theme': 'dark' } });
    await refocus();
    expect(prefs().theme).toBe('dark');
  });

  it('ignores the old value in a document requested before the change was stored', async () => {
    await mountSynced();
    const slow = deferred<MePreferences>();
    getMyPreferencesMock.mockReturnValueOnce(slow.promise);
    await refocus();
    act(() => prefs().setTheme('dark'));
    await pastDebounce();
    expect(prefs().syncDirty).toEqual([]);

    slow.resolve({ preferences: { 'ui.theme': 'light', 'dashboard.trends_range': '7d' } });
    await settleRequests();
    expect(prefs()).toMatchObject({ theme: 'dark', dashboardTrendsRange: '7d' });

    // The next document was requested after it, so its value counts again.
    getMyPreferencesMock.mockResolvedValue({ preferences: { 'ui.theme': 'light' } });
    await refocus();
    expect(prefs().theme).toBe('light');
  });

  it('sends nothing while the store is stamped with someone else', async () => {
    getMyPreferencesMock.mockRejectedValue(httpError(503));
    mount();
    await settleRequests();
    act(() => usePreferencesStore.setState({ syncOwner: 'u-2' }));
    act(() => prefs().setTheme('dark'));
    await pastDebounce();
    window.dispatchEvent(new Event('online'));
    await settleRequests();
    expect(patchMyPreferencesMock).not.toHaveBeenCalled();
  });

  it('keeps a change from a first session that never reached the server away from the next user', async () => {
    getMyPreferencesMock.mockRejectedValue(httpError(503));
    patchMyPreferencesMock.mockRejectedValue(httpError(503));
    const view = mount();
    await settleRequests();
    act(() => prefs().setTheme('dark'));
    await pastDebounce();
    expect(prefs()).toMatchObject({ syncOwner: 'u-1', syncDirty: ['ui.theme'] });
    view.unmount();
    patchMyPreferencesMock.mockClear();

    act(() => useAuthStore.setState({ user: null, accessToken: null }));
    act(() => useAuthStore.setState({ user: user('u-2'), accessToken: 'jwt-2' }));
    getMyPreferencesMock.mockResolvedValue({ preferences: { 'ui.theme': 'light' } });
    mount();
    await settleRequests();
    await pastDebounce();
    expect(prefs()).toMatchObject({ syncOwner: 'u-2', theme: 'light', syncDirty: [] });
    expect(patchMyPreferencesMock).not.toHaveBeenCalled();
  });

  it('sends a change once under StrictMode, which starts the session twice', async () => {
    usePreferencesStore.setState({ syncAdopted: true });
    mount(true);
    await settleRequests();
    act(() => prefs().setTheme('dark'));
    await pastDebounce();
    expect(patchMyPreferencesMock).toHaveBeenCalledTimes(1);
    expect(prefs().syncDirty).toEqual([]);
  });

  it('neither shows nor uploads the previous user\'s setup when another one takes over', async () => {
    await mountSynced();
    const slowRead = deferred<MePreferences>();
    getMyPreferencesMock.mockReturnValueOnce(slowRead.promise);
    await refocus();
    act(() => prefs().toggleNavPinned('audit'));
    getMyPreferencesMock.mockRejectedValue(httpError(503));

    act(() => useAuthStore.setState({ user: user('u-2'), accessToken: 'jwt-2' }));
    expect(prefs()).toMatchObject({ syncOwner: 'u-2', syncDirty: [], navPinned: [] });

    slowRead.resolve({ preferences: { 'nav.sidebar': { collapsed: true, expanded: [], pinned: [] } } });
    await settleRequests();
    await pastDebounce();
    expect(prefs()).toMatchObject({ syncOwner: 'u-2', syncDirty: [], sidebarCollapsed: false });
    expect(patchMyPreferencesMock).not.toHaveBeenCalled();
  });

  it.each([
    ['success', (request: ReturnType<typeof deferred<MePreferences>>) => request.resolve({ preferences: {} })],
    ['refusal', (request: ReturnType<typeof deferred<MePreferences>>) => request.reject(httpError(400))],
  ])('ignores the late %s of a PATCH once the user has changed', async (_case, answer) => {
    const warn = vi.spyOn(console, 'warn').mockImplementation(() => undefined);
    await mountSynced();
    const request = deferred<MePreferences>();
    patchMyPreferencesMock.mockReturnValueOnce(request.promise);
    act(() => prefs().setTheme('dark'));
    await pastDebounce();
    act(() => useAuthStore.setState({ user: user('u-2'), accessToken: 'jwt-2' }));
    usePreferencesStore.setState({ syncDirty: ['ui.theme'] });
    answer(request);
    await settleRequests();
    expect(prefs()).toMatchObject({ syncOwner: 'u-2', syncDirty: ['ui.theme'] });
    expect(warn).not.toHaveBeenCalled();
  });

  it('stops listening and sending when the signed-in shell goes away', async () => {
    const { unmount } = await mountSynced();
    act(() => prefs().setTheme('dark'));
    unmount();
    await pastDebounce();
    window.dispatchEvent(new Event('online'));
    act(() => prefs().toggleSidebar());
    await pastDebounce();
    // The change is not lost: it stays marked and goes out after the next sign-in.
    expect(prefs().syncDirty).toEqual(['ui.theme']);
    expect(patchMyPreferencesMock).not.toHaveBeenCalled();
  });
});
