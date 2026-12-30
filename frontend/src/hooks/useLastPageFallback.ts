import { useEffect } from 'react';

/**
 * Moves a list to its last page when the current one is past the end: its last row was removed, or
 * the link is older than the data. Returns whether that is about to happen, so the caller can go on
 * showing its loading state. `totalPages` is `undefined` while the page loads.
 */
export function useLastPageFallback(
  page: number,
  totalPages: number | undefined,
  setPage: (page: number) => void,
): boolean {
  const lastPage = Math.max(0, (totalPages ?? 0) - 1);
  const pastEnd = totalPages !== undefined && page > lastPage;
  useEffect(() => {
    if (pastEnd) setPage(lastPage);
  }, [pastEnd, lastPage, setPage]);
  return pastEnd;
}
