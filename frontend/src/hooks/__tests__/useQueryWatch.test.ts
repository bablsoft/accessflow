import { beforeEach, describe, expect, it, vi } from 'vitest';
import { renderHook } from '@testing-library/react';

const release = vi.fn();
const watchQuery = vi.fn((queryId: string) => {
  void queryId;
  return release;
});

vi.mock('@/realtime/websocketManager', () => ({
  websocketManager: { watchQuery },
}));

const { useQueryWatch } = await import('../useQueryWatch');

describe('useQueryWatch', () => {
  beforeEach(() => {
    watchQuery.mockClear();
    release.mockClear();
  });

  it('watches the query while mounted and releases on unmount', () => {
    const { unmount } = renderHook(() => useQueryWatch('q-1'));

    expect(watchQuery.mock.calls[0]?.[0]).toBe('q-1');
    expect(release).not.toHaveBeenCalled();

    unmount();

    expect(release).toHaveBeenCalledTimes(1);
  });

  it('moves the watch when the query id changes', () => {
    const { rerender } = renderHook(({ id }: { id: string }) => useQueryWatch(id), {
      initialProps: { id: 'q-1' },
    });

    rerender({ id: 'q-2' });

    expect(release).toHaveBeenCalledTimes(1);
    expect(watchQuery.mock.calls.map((call) => call[0])).toEqual(['q-1', 'q-2']);
  });

  it('does nothing without a query id', () => {
    renderHook(() => useQueryWatch(undefined));

    expect(watchQuery).not.toHaveBeenCalled();
  });
});
