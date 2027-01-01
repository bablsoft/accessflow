import { describe, expect, it, vi } from 'vitest';
import { act, renderHook, waitFor } from '@testing-library/react';
import {
  keepPreviousData,
  QueryClient,
  QueryClientProvider,
  useQuery,
} from '@tanstack/react-query';
import type { ReactNode } from 'react';
import { combineLoadFailures, useLoadFailure, type LoadFailure } from '../useLoadFailure';

const KEY = ['things'];

function setup(read: (page: number) => Promise<string>, options: { keepPrevious?: boolean } = {}) {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  const wrapper = ({ children }: { children: ReactNode }) => (
    <QueryClientProvider client={client}>{children}</QueryClientProvider>
  );
  const view = renderHook(
    ({ page }) => {
      const query = useQuery({
        queryKey: [...KEY, page],
        queryFn: () => read(page),
        placeholderData: options.keepPrevious ? keepPreviousData : undefined,
      });
      return { data: query.data, failure: useLoadFailure(query) };
    },
    { wrapper, initialProps: { page: 0 } },
  );
  const invalidate = () => act(() => void client.invalidateQueries({ queryKey: KEY }));
  return { ...view, invalidate };
}

const pending = () => new Promise<string>(() => undefined);

describe('useLoadFailure', () => {
  it('reports nothing while the first read runs or after it succeeded', async () => {
    const { result } = setup(vi.fn().mockResolvedValue('ok'));
    expect(result.current.failure).toBeNull();
    await waitFor(() => expect(result.current.data).toBe('ok'));
    expect(result.current.failure).toBeNull();
  });

  it('keeps the error while the failed query is read again, and until that succeeds', async () => {
    const down = new Error('down');
    let release: (value: string) => void = () => undefined;
    const read = vi
      .fn()
      .mockRejectedValueOnce(down)
      .mockReturnValueOnce(new Promise<string>((resolve) => { release = resolve; }));
    const { result, invalidate } = setup(read);
    await waitFor(() => expect(result.current.failure).toMatchObject({ error: down, retrying: false, loaded: false }));

    invalidate();
    await waitFor(() => expect(result.current.failure?.retrying).toBe(true));
    expect(result.current.failure?.error).toBe(down);

    await act(async () => release('ok'));
    await waitFor(() => expect(result.current.data).toBe('ok'));
    expect(result.current.failure).toBeNull();
  });

  it('reads the query again on retry and reports a new error', async () => {
    const read = vi
      .fn()
      .mockRejectedValueOnce(new Error('first'))
      .mockRejectedValueOnce(new Error('second'));
    const { result } = setup(read);
    await waitFor(() => expect(result.current.failure?.error?.message).toBe('first'));
    act(() => result.current.failure?.retry());
    await waitFor(() => expect(result.current.failure?.error?.message).toBe('second'));
    expect(read).toHaveBeenCalledTimes(2);
  });

  it('reports a failed refresh and keeps the data', async () => {
    const read = vi.fn().mockResolvedValueOnce('ok').mockRejectedValueOnce(new Error('down'));
    const { result, invalidate } = setup(read);
    await waitFor(() => expect(result.current.data).toBe('ok'));
    invalidate();
    await waitFor(() => expect(result.current.failure?.error?.message).toBe('down'));
    expect(result.current.data).toBe('ok');
    expect(result.current.failure?.loaded).toBe(true);
  });

  it('starts another key without the failure of the last one', async () => {
    const read = vi.fn((page: number) =>
      page === 0 ? Promise.reject(new Error('down')) : pending(),
    );
    const { result, rerender } = setup(read);
    await waitFor(() => expect(result.current.failure).not.toBeNull());
    rerender({ page: 1 });
    expect(result.current.failure).toBeNull();
  });

  it('keeps the error of a page whose placeholder is the page before it', async () => {
    const read = vi.fn((page: number) =>
      page === 0 ? Promise.resolve('page 0') : Promise.reject(new Error('down')),
    );
    const { result, rerender, invalidate } = setup(read, { keepPrevious: true });
    await waitFor(() => expect(result.current.data).toBe('page 0'));
    rerender({ page: 1 });
    expect(result.current).toEqual({ data: 'page 0', failure: null });
    await waitFor(() => expect(result.current.failure?.error?.message).toBe('down'));
    expect(result.current.failure?.loaded).toBe(false);

    read.mockImplementation(pending);
    invalidate();
    await waitFor(() => expect(result.current.failure?.retrying).toBe(true));
    expect(result.current.failure?.error?.message).toBe('down');
  });
});

const failure = (over: Partial<LoadFailure> = {}): LoadFailure => ({
  error: new Error('down'),
  retrying: false,
  retry: vi.fn(),
  loaded: false,
  ...over,
});

describe('combineLoadFailures', () => {
  it('reports nothing while every read works', () => {
    expect(combineLoadFailures([null, null])).toBeNull();
  });

  it('shows the first error and retries every failed read', () => {
    const first = failure({ error: new Error('first'), loaded: true });
    const second = failure({ error: new Error('second'), loaded: true, retrying: true });
    const combined = combineLoadFailures([null, first, second])!;

    expect(combined.error).toBe(first.error);
    expect(combined.retrying).toBe(true);
    expect(combined.loaded).toBe(true);
    combined.retry();
    expect(first.retry).toHaveBeenCalledOnce();
    expect(second.retry).toHaveBeenCalledOnce();
  });

  it('keeps no rows when one of the failed reads never worked', () => {
    expect(combineLoadFailures([failure({ loaded: true }), failure()])?.loaded).toBe(false);
  });
});
