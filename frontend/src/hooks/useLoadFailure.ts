import { useState } from 'react';
import type { UseQueryResult } from '@tanstack/react-query';

export interface LoadFailure {
  error: Error | null;
  /** The read is running again; the failure stands until it settles. */
  retrying: boolean;
  retry: () => void;
  /** What was read before is still there, if only no row of it: the failure is a failed refresh. */
  loaded: boolean;
}

/**
 * The failure of a query that its page must show, or `null`. Reading `isError` is not enough: a
 * query without data goes back to `pending` (or to its placeholder data) and drops its error as
 * soon as it is read again, so every invalidation would swap the error for a skeleton while it
 * retries. This keeps the last error until a read succeeds. A query key the page has not read yet
 * starts without a failure.
 */
export function useLoadFailure(query: UseQueryResult<unknown, Error>): LoadFailure | null {
  const [lastError, setLastError] = useState<Error | null>(null);
  if (query.error && query.error !== lastError) setLastError(query.error);

  const readingAgain = query.isFetchedAfterMount && (query.isPending || query.isPlaceholderData);
  if (!query.isError && !readingAgain) return null;
  return {
    error: query.error ?? lastError,
    retrying: query.isFetching,
    retry: () => void query.refetch(),
    loaded: query.data !== undefined && !query.isPlaceholderData,
  };
}

/**
 * One failure for a list built from several reads: the first speaks for all, and **Retry** repeats
 * every failed one. The list keeps its rows only if all of them were read before.
 */
export function combineLoadFailures(failures: (LoadFailure | null)[]): LoadFailure | null {
  const failed = failures.filter((failure) => failure !== null);
  const [first] = failed;
  if (!first) return null;
  return {
    error: first.error,
    retrying: failed.some((failure) => failure.retrying),
    retry: () => failed.forEach((failure) => failure.retry()),
    loaded: failed.every((failure) => failure.loaded),
  };
}
