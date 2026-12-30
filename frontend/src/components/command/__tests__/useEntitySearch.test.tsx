import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { act, renderHook } from '@testing-library/react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import type { ReactNode } from 'react';
import type { NavEntry } from '@/components/common/navModel';

const { get } = vi.hoisted(() => ({ get: vi.fn() }));
vi.mock('@/api/client', () => ({ apiClient: { get } }));

const { SEARCH_DELAY_MS, useEntitySearch } = await import('../useEntitySearch');

const PATHS = {
  queries: '/api/v1/queries',
  datasources: '/api/v1/datasources',
  templates: '/api/v1/query-templates',
  connectors: '/api/v1/api-connectors',
  pipelines: '/api/v1/deployment-pipelines',
  users: '/api/v1/admin/users',
  groups: '/api/v1/admin/groups',
  requestable: '/api/v1/access-requests/datasources',
} as const;
const ALL_NAV = [
  'queries', 'editor', 'datasources', 'api-editor', 'api-connectors', 'deployment-pipelines',
  'users', 'groups', 'request-access',
];
const entriesOf = (ids: string[]) => ids.map((id) => ({ item: { id } }) as NavEntry);
const requested = () => get.mock.calls.map((call) => call[0] as string).sort();
const paramsOf = (path: string) => get.mock.calls.filter((c) => c[0] === path).map((c) => c[1].params);

function renderSearch(text: string, { open = true, nav = ALL_NAV } = {}) {
  const client = new QueryClient();
  const wrapper = ({ children }: { children: ReactNode }) => (
    <QueryClientProvider client={client}>{children}</QueryClientProvider>
  );
  return renderHook(
    (props: { text: string; open: boolean }) =>
      useEntitySearch(props.text, props.open, entriesOf(nav)),
    { wrapper, initialProps: { text, open } },
  );
}
/** The debounce lands in the first step; the request it starts answers in the second. */
const settle = async () => {
  await act(() => vi.advanceTimersByTimeAsync(SEARCH_DELAY_MS + 10));
  await act(() => vi.advanceTimersByTimeAsync(10));
};

describe('useEntitySearch (#1479)', () => {
  let answers: Record<string, unknown[] | Error>;

  beforeEach(() => {
    vi.useFakeTimers();
    vi.setSystemTime(new Date('2026-06-15T10:20:30Z'));
    answers = {};
    get.mockReset().mockImplementation((path: string) => {
      const answer = answers[path] ?? [];
      if (answer instanceof Error) return Promise.reject(answer);
      return Promise.resolve({ data: path === PATHS.requestable ? answer : { content: answer } });
    });
  });
  afterEach(() => {
    vi.useRealTimers();
  });

  it('asks nothing while closed, and nothing below the minimum length', async () => {
    const { rerender, result } = renderSearch('orders', { open: false });
    await settle();
    rerender({ text: ' o ', open: true });
    await settle();
    expect(get).not.toHaveBeenCalled();
    expect(result.current.isFetching).toBe(false);
  });

  it('searches queries from three characters and the rest from two', async () => {
    const { rerender } = renderSearch('or');
    await settle();
    expect(requested()).toEqual(
      Object.values(PATHS).filter((path) => path !== PATHS.queries).sort(),
    );
    rerender({ text: 'ord', open: true });
    await settle();
    expect(requested()).toContain(PATHS.queries);
  });

  it('sends the trimmed text, five rows a group, and a stable 90-day window for queries', async () => {
    const { rerender } = renderSearch('  orders ');
    await settle();
    expect(paramsOf(PATHS.datasources)).toEqual([{ q: 'orders', size: 5 }]);
    const [query] = paramsOf(PATHS.queries);
    expect(query).toMatchObject({ q: 'orders', size: 5 });
    const days = (Date.now() - Date.parse(query.from)) / 86_400_000;
    expect(days).toBeGreaterThanOrEqual(90);
    expect(days).toBeLessThan(91.1);

    await act(() => vi.advanceTimersByTimeAsync(5_000));
    rerender({ text: 'orders', open: true });
    await settle();
    expect(paramsOf(PATHS.queries)).toHaveLength(1);
  });

  it.each([
    ['queries', [PATHS.queries]],
    ['editor', [PATHS.datasources, PATHS.templates]],
    ['datasources', [PATHS.datasources]],
    ['api-editor', [PATHS.connectors]],
    ['api-connectors', [PATHS.connectors]],
    ['deployment-pipelines', [PATHS.pipelines]],
    ['users', [PATHS.users]],
    ['groups', [PATHS.groups]],
    ['request-access', [PATHS.requestable]],
    ['dashboard', []],
  ])('with only %s in the menu, asks only its own lists', async (nav, paths) => {
    renderSearch('orders', { nav: [nav] });
    await settle();
    expect(requested()).toEqual([...paths].sort());
  });

  it('waits for a pause in the typing and reports the wait as fetching', async () => {
    const { result, rerender } = renderSearch('', { nav: ['users'] });
    for (const text of ['al', 'ali', 'alic']) {
      rerender({ text, open: true });
      await act(() => vi.advanceTimersByTimeAsync(SEARCH_DELAY_MS - 50));
    }
    expect(get).not.toHaveBeenCalled();
    expect(result.current.isFetching).toBe(true);
    await settle();
    expect(paramsOf(PATHS.users)).toEqual([{ q: 'alic', size: 5 }]);
    expect(result.current.isFetching).toBe(false);
  });

  it('keeps the other groups when one source fails, without asking again', async () => {
    answers[PATHS.users] = new Error('boom');
    answers[PATHS.groups] = [{ id: 'g1', name: 'orders team' }];
    const { result } = renderSearch('orders', { nav: ['users', 'groups'] });
    await settle();
    await act(() => vi.advanceTimersByTimeAsync(10_000));
    expect(result.current.failedGroups).toEqual(['users']);
    expect(result.current.groups.groups).toHaveLength(1);
    expect(paramsOf(PATHS.users)).toHaveLength(1);
  });

  it('keeps only the earlier rows that still match while a new search runs', async () => {
    answers[PATHS.groups] = [{ id: 'g1', name: 'orders' }, { id: 'g2', name: 'ordinary' }];
    answers[PATHS.queries] = [{ id: 'ordabc' }, { id: 'ffff' }];
    const { result, rerender } = renderSearch('ord', { nav: ['groups', 'queries'] });
    await settle();
    expect(result.current.groups.queries).toHaveLength(2);

    rerender({ text: 'orde', open: true });
    expect(result.current.groups.groups.map((g) => g.id)).toEqual(['g1']);
    expect(result.current.groups.queries).toEqual([]);
  });

  it('drops the results when the text gets too short or the palette closes', async () => {
    answers[PATHS.groups] = [{ id: 'g1', name: 'orders' }];
    const { result, rerender } = renderSearch('orders', { nav: ['groups'] });
    await settle();
    expect(result.current.groups.groups).toHaveLength(1);
    rerender({ text: 'o', open: true });
    expect(result.current.groups.groups).toEqual([]);
    rerender({ text: 'orders', open: false });
    expect(result.current.groups.groups).toEqual([]);
  });

  it('shows five rows of a list that ignores the page size', async () => {
    answers[PATHS.connectors] = Array.from({ length: 9 }, (_, i) => ({ id: `c${i}`, name: 'x' }));
    const { result } = renderSearch('orders', { nav: ['api-editor'] });
    await settle();
    expect(result.current.groups.connectors).toHaveLength(5);
  });

  it('narrows the requestable datasources itself, to five', async () => {
    answers[PATHS.requestable] = [
      ...Array.from({ length: 7 }, (_, i) => ({ id: `d${i}`, name: `Orders ${i}` })),
      { id: 'x', name: 'billing' },
    ];
    const { result } = renderSearch('orders', { nav: ['request-access'] });
    await settle();
    expect(result.current.groups.requestable.map((d) => d.id)).toEqual(['d0', 'd1', 'd2', 'd3', 'd4']);
  });
});
