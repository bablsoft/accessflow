import { QueryClient } from '@tanstack/react-query';

/** The app's TanStack Query defaults, in one place because the app creates more than one client. */
export function createQueryClient(): QueryClient {
  return new QueryClient({
    defaultOptions: {
      queries: { staleTime: 30_000, refetchOnWindowFocus: false },
    },
  });
}
