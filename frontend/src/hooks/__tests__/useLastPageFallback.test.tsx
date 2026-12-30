import { describe, expect, it, vi } from 'vitest';
import { renderHook } from '@testing-library/react';
import { useLastPageFallback } from '../useLastPageFallback';

const run = (page: number, totalPages: number | undefined) => {
  const setPage = vi.fn();
  const { result } = renderHook(() => useLastPageFallback(page, totalPages, setPage));
  return { pastEnd: result.current, setPage };
};

describe('useLastPageFallback', () => {
  it('leaves a page that exists, and one whose total is not known yet', () => {
    for (const [page, total] of [[0, 0], [0, 3], [2, 3], [9, undefined]] as const) {
      const { pastEnd, setPage } = run(page, total);
      expect(pastEnd).toBe(false);
      expect(setPage).not.toHaveBeenCalled();
    }
  });

  it('moves a page past the end to the last one, or to the first of an empty list', () => {
    const beyond = run(99, 3);
    expect(beyond.pastEnd).toBe(true);
    expect(beyond.setPage).toHaveBeenCalledWith(2);
    expect(run(1, 0).setPage).toHaveBeenCalledWith(0);
  });
});
