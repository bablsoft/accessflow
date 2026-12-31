import { beforeEach, describe, expect, it, vi } from 'vitest';
import { act, renderHook, waitFor } from '@testing-library/react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import type { ReactNode } from 'react';
import '@/i18n';
import { SYSTEM_ROLE_PERMISSIONS } from '@/mocks/systemRolePermissions';
import type { OnboardingState } from '@/types/api';

const { build, every, datasourcesMock, summaryMock, patchMock } = vi.hoisted(() => ({
  build: { version: '2.12.0' },
  /** Items without a page, for everyone. */
  every: { items: [] as { id: string }[] },
  datasourcesMock: vi.fn(),
  summaryMock: vi.fn(),
  patchMock: vi.fn(),
}));

vi.mock('@/config/version', () => ({
  get APP_VERSION() {
    return build.version;
  },
}));
vi.mock('@/config/whatsNew', () => ({
  WHATS_NEW: [
    { version: '2.13.0', items: [{ id: 'future' }] },
    { version: '2.12.0', items: [{ id: 'users', navId: 'users' }, { id: 'editor', navId: 'editor' }] },
    { version: '2.11.0', items: [{ id: 'tours', navId: 'dashboard' }] },
    { version: '2.10.0', items: every.items },
  ],
}));
vi.mock('@/api/datasources', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@/api/datasources')>()),
  listDatasources: datasourcesMock,
}));
vi.mock('@/api/dashboard', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@/api/dashboard')>()),
  fetchDashboardSummary: summaryMock,
}));
vi.mock('@/api/preferences', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@/api/preferences')>()),
  patchMyPreferences: patchMock,
}));

const { preferenceKeys } = await import('@/api/preferences');
const { datasourceKeys } = await import('@/api/datasources');
const { dashboardKeys } = await import('@/api/dashboard');
const { useAuthStore } = await import('@/store/authStore');
const { ONBOARDING_KEY } = await import('../useOnboardingState');
const { useWhatsNew } = await import('../useWhatsNew');

function signIn(permissions: string[]) {
  useAuthStore.setState({
    user: {
      id: 'u-1',
      email: 'dana@example.com',
      display_name: 'Dana',
      role: 'Custom',
      role_id: null,
      permissions,
      auth_provider: 'LOCAL',
      totp_enabled: false,
      platform_admin: false,
      preferred_language: null,
    },
  });
}

/** What the dashboard has read: someone at their first steps, someone long at work, or nothing. */
type Dashboard = 'new' | 'established' | 'unread';

/** `stored: null` stands for preferences that were not, or could not be, read. */
function setup(stored: OnboardingState | null, dashboard: Dashboard = 'established') {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  if (stored) client.setQueryData(preferenceKeys.me(), { preferences: { [ONBOARDING_KEY]: stored } });
  const read = () => {
    const isNew = dashboard === 'new';
    client.setQueryData(datasourceKeys.list({ size: 1 }), { total_elements: isNew ? 0 : 1 });
    client.setQueryData(dashboardKeys.summary(), {
      status_counts: isNew ? [] : [{ status: 'EXECUTED', count: 4 }],
    });
  };
  if (dashboard !== 'unread') read();
  const wrapper = ({ children }: { children: ReactNode }) => (
    <QueryClientProvider client={client}>{children}</QueryClientProvider>
  );
  const { result } = renderHook(() => useWhatsNew(), { wrapper });
  return { client, result };
}

const versions = (releases: readonly { version: string }[]) => releases.map(({ version }) => version);

const flush = () =>
  act(async () => {
    for (let tick = 0; tick < 4; tick += 1) await new Promise((r) => setTimeout(r, 0));
  });

const stamped = (value: OnboardingState) =>
  expect(patchMock).toHaveBeenCalledExactlyOnceWith({ [ONBOARDING_KEY]: value });

describe('useWhatsNew', () => {
  beforeEach(() => {
    build.version = '2.12.0';
    every.items.length = 0;
    datasourcesMock.mockReset();
    summaryMock.mockReset();
    patchMock.mockReset().mockResolvedValue({ preferences: {} });
    signIn(SYSTEM_ROLE_PERMISSIONS.ANALYST);
  });

  it('announces every bundled release to an established user with nothing stored', async () => {
    const { result } = setup({});
    expect(versions(result.current.unseen)).toEqual(['2.12.0', '2.11.0']);
    // Not one that this build does not have yet.
    expect(versions(result.current.releases)).toEqual(['2.12.0', '2.11.0']);
    await flush();
    expect(patchMock).not.toHaveBeenCalled();
  });

  it('announces only what is newer than the stored version', async () => {
    const { result } = setup({ whats_new_seen: '2.11.3' });
    expect(versions(result.current.unseen)).toEqual(['2.12.0']);
    expect(versions(result.current.releases)).toEqual(['2.12.0', '2.11.0']);
    await flush();
    expect(patchMock).not.toHaveBeenCalled();
  });

  it('says nothing once the running version is stored', async () => {
    const { result } = setup({ whats_new_seen: '2.12.0' });
    expect(result.current.unseen).toEqual([]);
    act(() => result.current.markSeen());
    await flush();
    expect(patchMock).not.toHaveBeenCalled();
  });

  it('leaves out what the sidebar does not offer', () => {
    const { result } = setup({});
    expect(result.current.releases[0]?.items).toEqual([{ id: 'editor', navId: 'editor' }]);
  });

  it('stamps silently when nothing in the new release concerns the user', async () => {
    signIn(SYSTEM_ROLE_PERMISSIONS.READONLY);
    const { result } = setup({ whats_new_seen: '2.11.0' });
    expect(versions(result.current.releases)).toEqual(['2.11.0']);
    expect(result.current.unseen).toEqual([]);
    await waitFor(() => stamped({ whats_new_seen: '2.12.0' }));
  });

  it('stamps silently when no release at all concerns the user', async () => {
    signIn(['AUDIT_LOG_VIEW']);
    const { result } = setup({}, 'unread');
    expect(result.current.releases).toEqual([]);
    await waitFor(() => stamped({ whats_new_seen: '2.12.0' }));
  });

  it('lists an item without a page for everyone, also for someone with no first steps', async () => {
    every.items.push({ id: 'help_menu' });
    signIn(['AUDIT_LOG_VIEW']);
    const { result } = setup({}, 'unread');
    expect(result.current.unseen).toEqual([{ version: '2.10.0', items: [{ id: 'help_menu' }] }]);
    await flush();
    expect(patchMock).not.toHaveBeenCalled();
  });

  it('goes by the welcome card, also for a reviewer who has long been at work', async () => {
    signIn(SYSTEM_ROLE_PERMISSIONS.REVIEWER);
    const { result } = setup({});
    expect(result.current.unseen).toEqual([]);
    await waitFor(() => stamped({ whats_new_seen: '2.12.0' }));
  });

  it('announces to a reviewer who has opened the queue', () => {
    signIn(SYSTEM_ROLE_PERMISSIONS.REVIEWER);
    const { result } = setup({ steps: ['review_queue'] });
    expect(versions(result.current.unseen)).toContain('2.11.0');
  });

  it('stamps a new user, who gets the welcome card instead', async () => {
    signIn(['QUERY_REVIEW']);
    const reviewer = setup({}, 'unread');
    // This role sees no item. The next one does.
    expect(reviewer.result.current.unseen).toEqual([]);
    await flush();
    patchMock.mockClear();

    signIn(['QUERY_SUBMIT_SELECT', 'QUERY_REVIEW', 'QUERY_ADMIN']);
    const { result } = setup({}, 'unread');
    expect(versions(result.current.releases)).toEqual(['2.11.0']);
    expect(result.current.unseen).toEqual([]);
    await waitFor(() => stamped({ whats_new_seen: '2.12.0' }));
    await flush();
    expect(result.current.unseen).toEqual([]);
  });

  it('waits for the answer to who is new, and sends no request for it', async () => {
    const { client, result } = setup({}, 'unread');
    expect(result.current.unseen).toEqual([]);
    await flush();
    expect(patchMock).not.toHaveBeenCalled();
    expect(datasourcesMock).not.toHaveBeenCalled();
    expect(summaryMock).not.toHaveBeenCalled();

    // The dashboard reads both for its own card.
    act(() => {
      client.setQueryData(datasourceKeys.list({ size: 1 }), { total_elements: 2 });
      client.setQueryData(dashboardKeys.summary(), { status_counts: [{ status: 'EXECUTED', count: 1 }] });
    });
    await waitFor(() => expect(versions(result.current.unseen)).toEqual(['2.12.0', '2.11.0']));
  });

  it.each([
    ['dismissed', true],
    ['brought back', false],
  ])('does not take the user of a %s welcome card for a new one', async (_what, dismissed) => {
    const { result } = setup({ welcome_dismissed: dismissed }, 'unread');
    expect(versions(result.current.unseen)).toEqual(['2.12.0', '2.11.0']);
    await flush();
    expect(patchMock).not.toHaveBeenCalled();
  });

  it('stores the version without its suffix', async () => {
    build.version = '2.12.1-beta.2';
    const { result } = setup({ steps: ['review_queue'] });
    expect(versions(result.current.unseen)).toEqual(['2.12.0', '2.11.0']);
    act(() => result.current.markSeen());
    await waitFor(() => stamped({ steps: ['review_queue'], whats_new_seen: '2.12.1' }));
    expect(result.current.unseen).toEqual([]);
  });

  it('keeps the newer version after a rollback', async () => {
    build.version = '2.11.0';
    const { result } = setup({ whats_new_seen: '2.12.0' });
    expect(versions(result.current.releases)).toEqual(['2.11.0']);
    expect(result.current.unseen).toEqual([]);
    act(() => result.current.markSeen());
    await flush();
    expect(patchMock).not.toHaveBeenCalled();
  });

  it('treats a stored value it cannot read as none', () => {
    const { result } = setup({ whats_new_seen: 'latest' });
    expect(versions(result.current.unseen)).toEqual(['2.12.0', '2.11.0']);
  });

  it('tries a failed stamp once, not over and over', async () => {
    patchMock.mockRejectedValue(new Error('down'));
    signIn(SYSTEM_ROLE_PERMISSIONS.READONLY);
    setup({ whats_new_seen: '2.11.0' });
    await waitFor(() => expect(patchMock).toHaveBeenCalled());
    await flush();
    await flush();
    expect(patchMock).toHaveBeenCalledTimes(1);
  });

  it.each([
    ['a build older than every release', '0.1.0', {}],
    ['a build without a version', 'dev', {}],
    ['preferences that were not read', '2.12.0', null],
  ])('has nothing to say and writes nothing: %s', async (_what, version, stored) => {
    build.version = version;
    const { result } = setup(stored);
    expect(result.current.unseen).toEqual([]);
    expect(result.current.releases).toEqual([]);
    act(() => result.current.markSeen());
    await flush();
    expect(patchMock).not.toHaveBeenCalled();
  });
});
