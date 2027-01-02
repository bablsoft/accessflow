import { QueryClient } from '@tanstack/react-query';
import { isNotFoundError } from '@/utils/loadState';

const MAX_RETRIES = 3;

/** The app's TanStack Query defaults, in one place because the app creates more than one client. */
export function createQueryClient(): QueryClient {
  return new QueryClient({
    defaultOptions: {
      queries: {
        staleTime: 30_000,
        refetchOnWindowFocus: false,
        // A 404 is an answer, not a hiccup: retrying it only delays the not-found state.
        retry: (failureCount, error) => failureCount < MAX_RETRIES && !isNotFoundError(error),
      },
      // Offline, a mutation must fail and say so. By default it waits without a word, and is then
      // sent when the connection is back, long after the user has given up on it.
      mutations: { networkMode: 'always' },
    },
  });
}
