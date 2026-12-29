import { useState, type ReactNode } from 'react';
import { QueryClientProvider } from '@tanstack/react-query';
import { createQueryClient } from '@/api/queryClient';
import { useAuthStore } from '@/store/authStore';

interface SessionQueryProviderProps {
  children: ReactNode;
}

function OwnQueryClient({ children }: SessionQueryProviderProps) {
  const [queryClient] = useState(createQueryClient);
  return <QueryClientProvider client={queryClient}>{children}</QueryClientProvider>;
}

/**
 * Gives each signed-in user a query cache of their own. Query keys do not name the user, so a cache
 * that outlived the session would show one user's data to the next. A new client, rather than
 * `clear()` on a shared one, also covers a request of the previous user that finishes late: its
 * `onSuccess` writes to the client it started with. The key is the user id, so a token refresh or a
 * profile change keeps the cache.
 */
export function SessionQueryProvider({ children }: SessionQueryProviderProps) {
  const userId = useAuthStore((s) => s.user?.id);
  return <OwnQueryClient key={userId}>{children}</OwnQueryClient>;
}
