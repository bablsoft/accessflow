import { beforeEach, describe, expect, it, vi } from 'vitest';
import { act, renderHook, waitFor } from '@testing-library/react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import type { ReactNode } from 'react';
import '@/i18n';
import type { AuthUser } from '@/api/auth';
import { SYSTEM_ROLE_PERMISSIONS } from '@/mocks/systemRolePermissions';
import type { OnboardingState } from '@/types/api';

const { datasourcesMock, accessMock, summaryMock } = vi.hoisted(() => ({
  datasourcesMock: vi.fn(),
  accessMock: vi.fn(),
  summaryMock: vi.fn(),
}));

vi.mock('@/api/datasources', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@/api/datasources')>()),
  listDatasources: datasourcesMock,
}));
vi.mock('@/api/accessRequests', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@/api/accessRequests')>()),
  listMyAccessRequests: accessMock,
}));
vi.mock('@/api/dashboard', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@/api/dashboard')>()),
  fetchDashboardSummary: summaryMock,
}));

const { preferenceKeys } = await import('@/api/preferences');
const { useAuthStore } = await import('@/store/authStore');
const { ONBOARDING_KEY } = await import('../useOnboardingState');
const { useGettingStarted } = await import('../useGettingStarted');

const signIn = (permissions: string[], overrides: Partial<AuthUser> = {}) =>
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
      ...overrides,
    },
  });

const page = (total: number) => ({ content: [], page: 0, size: 1, total_elements: total, total_pages: total });
const summary = (count: number) => ({ status_counts: count ? [{ status: 'REJECTED', count }] : [] });

/** `stored: null` stands for preferences that were not, or could not be, read. */
function setup(stored: OnboardingState | null = {}, options?: { fetch?: boolean }) {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  if (stored) client.setQueryData(preferenceKeys.me(), { preferences: { [ONBOARDING_KEY]: stored } });
  const wrapper = ({ children }: { children: ReactNode }) => (
    <QueryClientProvider client={client}>{children}</QueryClientProvider>
  );
  return renderHook(() => useGettingStarted(options), { wrapper }).result;
}

const flush = () =>
  act(async () => {
    for (let tick = 0; tick < 4; tick += 1) await new Promise((r) => setTimeout(r, 0));
  });

const done = (result: { current: ReturnType<typeof useGettingStarted> }) =>
  Object.fromEntries(result.current.steps.map((step) => [step.id, step.done]));

describe('useGettingStarted', () => {
  beforeEach(() => {
    datasourcesMock.mockReset().mockResolvedValue(page(0));
    accessMock.mockReset().mockResolvedValue(page(0));
    summaryMock.mockReset().mockResolvedValue(summary(0));
    signIn(SYSTEM_ROLE_PERMISSIONS.ANALYST);
  });

  it('gives a new requester two open steps, and no tour of an editor that is still empty', async () => {
    const result = setup();
    await waitFor(() => expect(result.current.visible).toBe(true));
    expect(result.current.personas).toEqual({ requester: true, reviewer: false, admin: false });
    expect(result.current.steps).toEqual([
      expect.objectContaining({ id: 'datasource_access', done: false, to: '/access-requests' }),
      expect.objectContaining({ id: 'first_query', done: false, to: '/editor' }),
    ]);
    expect(result.current.steps[0]).not.toHaveProperty('hintKey');
    expect(datasourcesMock).toHaveBeenCalledExactlyOnceWith({ size: 1 });
  });

  it('says so while an access request is pending, and asks for pending ones only', async () => {
    accessMock.mockResolvedValue(page(1));
    const result = setup();
    await waitFor(() => expect(result.current.visible).toBe(true));
    expect(result.current.steps[0]?.hintKey).toBe('onboarding.steps.datasource_access_pending');
    // Without the status, a declined or expired request would count as pending.
    expect(accessMock).toHaveBeenCalledExactlyOnceWith({ status: 'PENDING', size: 1 });
  });

  it('ticks the datasource step without looking for access requests', async () => {
    datasourcesMock.mockResolvedValue(page(3));
    const result = setup();
    await waitFor(() => expect(result.current.visible).toBe(true));
    expect(done(result)).toEqual({ datasource_access: true, first_query: false, editor_tour: false });
    expect(result.current.steps[2]).toMatchObject({ id: 'editor_tour', tour: 'editor' });
    expect(accessMock).not.toHaveBeenCalled();
  });

  it('counts a query in any status as the first one, and hides once only a tour is left', async () => {
    datasourcesMock.mockResolvedValue(page(1));
    summaryMock.mockResolvedValue(summary(1));
    const result = setup();
    await waitFor(() => expect(result.current.steps).toHaveLength(3));
    expect(done(result)).toEqual({ datasource_access: true, first_query: true, editor_tour: false });
    expect(result.current.visible).toBe(false);
  });

  it('leaves out the steps whose page the sidebar does not offer', async () => {
    signIn(SYSTEM_ROLE_PERMISSIONS.READONLY);
    const readonly = setup();
    await waitFor(() => expect(readonly.current.visible).toBe(true));
    expect(done(readonly)).toEqual({ datasource_access: false });
    expect(summaryMock).not.toHaveBeenCalled();

    datasourcesMock.mockClear();
    signIn(SYSTEM_ROLE_PERMISSIONS.ANALYST, { offers_access_requests: false });
    const noRequests = setup();
    await waitFor(() => expect(noRequests.current.visible).toBe(true));
    expect(done(noRequests)).toEqual({ first_query: false, editor_tour: false });
    expect(datasourcesMock).not.toHaveBeenCalled();
  });

  it('gives a role that only reviews the review steps, ticked from the stored state', async () => {
    signIn(['QUERY_REVIEW']);
    const open = setup();
    expect(open.current.visible).toBe(true);
    expect(open.current.personas).toEqual({ requester: false, reviewer: true, admin: false });
    expect(done(open)).toEqual({ review_queue: false, reviews_tour: false });

    const opened = setup({ steps: ['review_queue'] });
    expect(done(opened)).toEqual({ review_queue: true, reviews_tour: false });
    expect(opened.current.visible).toBe(false);
    await flush();
    expect(datasourcesMock).not.toHaveBeenCalled();
  });

  it('adds up the personas', async () => {
    signIn(SYSTEM_ROLE_PERMISSIONS.ADMIN);
    const result = setup();
    await waitFor(() => expect(result.current.visible).toBe(true));
    expect(result.current.personas).toEqual({ requester: true, reviewer: true, admin: true });
    expect(result.current.steps.map(({ id }) => id)).toEqual([
      'first_query',
      'editor_tour',
      'review_queue',
      'reviews_tour',
    ]);
  });

  it('ticks a tour once it is seen, each on its own', async () => {
    signIn(SYSTEM_ROLE_PERMISSIONS.ADMIN);
    const result = setup({ tours_seen: ['dashboard', 'reviews'] });
    await waitFor(() => expect(result.current.visible).toBe(true));
    expect(done(result)).toMatchObject({ editor_tour: false, reviews_tour: true });
  });

  it('has no tour step on a narrow screen', async () => {
    const media = vi.spyOn(window, 'matchMedia').mockImplementation(
      (query) =>
        ({
          matches: query === '(max-width: 720px)',
          addEventListener: () => undefined,
          removeEventListener: () => undefined,
        }) as unknown as MediaQueryList,
    );
    try {
      signIn(SYSTEM_ROLE_PERMISSIONS.ADMIN);
      const result = setup();
      await waitFor(() => expect(result.current.visible).toBe(true));
      expect(done(result)).toEqual({ first_query: false, review_queue: false });
    } finally {
      media.mockRestore();
    }
  });

  it.each(['QUERY_ADMIN', 'DATASOURCE_MANAGE'])(
    'does not send a holder of %s, who is listed every datasource, to ask for one',
    async (permission) => {
      signIn([...SYSTEM_ROLE_PERMISSIONS.ANALYST, permission]);
      const result = setup();
      await waitFor(() => expect(result.current.visible).toBe(true));
      expect(done(result)).toEqual({ first_query: false, editor_tour: false });
      expect(datasourcesMock).not.toHaveBeenCalled();
    },
  );

  it('stays away once dismissed, and asks nothing', async () => {
    const result = setup({ welcome_dismissed: true });
    await flush();
    expect(result.current.visible).toBe(false);
    expect(datasourcesMock).not.toHaveBeenCalled();
    expect(summaryMock).not.toHaveBeenCalled();
  });

  it('comes back when restored, also with only a tour left', async () => {
    datasourcesMock.mockResolvedValue(page(1));
    summaryMock.mockResolvedValue(summary(1));
    const result = setup({ welcome_dismissed: false });
    await waitFor(() => expect(result.current.visible).toBe(true));
    expect(done(result)).toEqual({ datasource_access: true, first_query: true, editor_tour: false });
  });

  it.each([
    ['the datasources', datasourcesMock],
    ['the access requests', accessMock],
    ['the summary', summaryMock],
  ])('waits for %s before it shows', async (_name, mock) => {
    let answer!: (value: unknown) => void;
    mock.mockReturnValue(new Promise((resolve) => (answer = resolve)));
    const result = setup();
    await flush();
    expect(result.current.visible).toBe(false);
    answer(mock === summaryMock ? summary(0) : page(0));
    await waitFor(() => expect(result.current.visible).toBe(true));
  });

  it('shows and asks nothing without the stored state', async () => {
    const result = setup(null);
    await flush();
    expect(result.current.visible).toBe(false);
    expect(datasourcesMock).not.toHaveBeenCalled();
  });

  it('leaves out a step that could not be checked', async () => {
    datasourcesMock.mockRejectedValue(new Error('down'));
    const result = setup();
    await waitFor(() => expect(result.current.visible).toBe(true));
    expect(done(result)).toEqual({ first_query: false, editor_tour: false });

    summaryMock.mockRejectedValue(new Error('down'));
    const nothing = setup();
    await flush();
    expect(nothing.current.visible).toBe(false);
    expect(done(nothing)).toEqual({ editor_tour: false });
  });

  it('keeps the datasource step when only the pending requests could not be read', async () => {
    accessMock.mockRejectedValue(new Error('down'));
    const result = setup();
    await waitFor(() => expect(result.current.visible).toBe(true));
    expect(result.current.steps[0]).toMatchObject({ id: 'datasource_access', done: false });
    expect(result.current.steps[0]).not.toHaveProperty('hintKey');
  });

  it('says when its answer is final (#1473)', async () => {
    const result = setup();
    expect(result.current.checked).toBe(false);
    await waitFor(() => expect(result.current.checked).toBe(true));
    expect(result.current.visible).toBe(true);
    expect(setup({ welcome_dismissed: true }).current.checked).toBe(true);
    expect(setup(null).current.checked).toBe(false);
  });

  it.each([
    ['the datasources', datasourcesMock],
    ['the summary', summaryMock],
  ])('has no final answer while %s could not be read', async (_name, mock) => {
    mock.mockRejectedValue(new Error('down'));
    const result = setup();
    await waitFor(() => expect(result.current.visible).toBe(true));
    expect(result.current.checked).toBe(false);
  });

  it('asks nothing with fetch off', async () => {
    const result = setup({}, { fetch: false });
    await flush();
    expect(result.current).toMatchObject({ visible: false, checked: false });
    expect(datasourcesMock).not.toHaveBeenCalled();
    expect(summaryMock).not.toHaveBeenCalled();
  });

  it('has nothing for a user to whom no persona applies, or without a user', () => {
    signIn(['AUDIT_LOG_VIEW']);
    expect(setup({ welcome_dismissed: false }).current.visible).toBe(false);
    useAuthStore.setState({ user: null });
    expect(setup({ welcome_dismissed: false }).current).toEqual({
      visible: false,
      checked: true,
      personas: { requester: false, reviewer: false, admin: false },
      steps: [],
    });
  });
});
