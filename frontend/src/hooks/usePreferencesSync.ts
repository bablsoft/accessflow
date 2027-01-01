import { useEffect, useMemo } from 'react';
import { useQuery } from '@tanstack/react-query';
import axios from 'axios';
import { getMyPreferences, patchMyPreferences, preferenceKeys } from '@/api/preferences';
import { useAuthStore } from '@/store/authStore';
import { usePreferencesStore } from '@/store/preferencesStore';
import { changedKeys, dirtyValues, reconcile, settleKeys } from '@/store/preferencesSync';
import type { MePreferences } from '@/types/api';

export const FLUSH_DELAY_MS = 800;

/**
 * The keys a 400 is about: the one it names, or every key sent when it names none (the whole
 * document was too large). `null` for any other failure, which is worth another try.
 */
function refusedKeys(error: unknown, sent: string[]): string[] | null {
  if (!axios.isAxiosError<{ key?: string }>(error) || error.response?.status !== 400) return null;
  const key = error.response.data?.key;
  return key !== undefined && sent.includes(key) ? [key] : sent;
}

/**
 * Keeps one signed-in user's synced preferences and their document on the server in step.
 *
 * Every write to the store made here installs a new `syncDirty` array, and a user's action never
 * does. That is how the listener tells the two apart: applying a server value marks nothing dirty.
 */
function createSyncSession(userId: string) {
  const store = usePreferencesStore;
  let timer: number | undefined;
  let stopped = true;
  let sending = false;
  let askedWhileSending = false;
  let storedCount = 0;
  /** For each key, how many PATCHes had been stored when it was last among them. */
  const storedAt = new Map<string, number>();

  const isSignedIn = () => useAuthStore.getState().user?.id === userId;
  // Both halves matter: the request goes out with the current user's token, and the store holds the
  // fields of whoever it is stamped with.
  const isOwner = () => isSignedIn() && store.getState().syncOwner === userId;

  const schedule = () => {
    window.clearTimeout(timer);
    if (!stopped) timer = window.setTimeout(() => void flush(), FLUSH_DELAY_MS);
  };

  const settle = (sent: ReturnType<typeof store.getState>, keys: string[]) => {
    store.setState((state) => ({ syncDirty: settleKeys(state, sent, keys) }));
  };

  const flush = async (): Promise<void> => {
    if (stopped || !isOwner()) return;
    if (sending) {
      askedWhileSending = true;
      return;
    }
    const sent = store.getState();
    const changes = dirtyValues(sent);
    const keys = Object.keys(changes);
    if (keys.length === 0) return;

    window.clearTimeout(timer);
    sending = true;
    askedWhileSending = false;
    let tryAgain: boolean;
    try {
      await patchMyPreferences(changes);
      if (!isOwner()) return;
      storedCount += 1;
      keys.forEach((key) => storedAt.set(key, storedCount));
      settle(sent, keys);
      tryAgain = store.getState().syncDirty.length > 0;
    } catch (error) {
      if (!isOwner()) return;
      const refused = refusedKeys(error, keys);
      if (refused) {
        console.warn('[preferences] the server refused', refused.join(', '));
        settle(sent, refused);
      }
      // Any other failure waits for the connection, the next fetch or the next change.
      tryAgain = refused !== null || askedWhileSending;
    } finally {
      sending = false;
    }
    if (tryAgain) schedule();
  };

  return {
    start: () => {
      stopped = false;
      const unsubscribe = store.subscribe((state, previous) => {
        if (state.syncDirty !== previous.syncDirty) return;
        const changed = changedKeys(state, previous);
        if (changed.length === 0) return;
        store.setState({ syncDirty: [...new Set([...state.syncDirty, ...changed])] });
        schedule();
      });
      const onOnline = () => void flush();
      window.addEventListener('online', onOnline);
      return () => {
        stopped = true;
        window.clearTimeout(timer);
        unsubscribe();
        window.removeEventListener('online', onOnline);
      };
    },

    /** Fetches the document and applies it to the store, then sends what was changed here. */
    hydrate: async (): Promise<MePreferences> => {
      const storedBefore = storedCount;
      const document = await getMyPreferences();
      if (isSignedIn()) {
        const storedSince = [...storedAt].filter(([, at]) => at > storedBefore).map(([key]) => key);
        store.setState((state) => reconcile(state, document.preferences, userId, storedSince));
        void flush();
      }
      return document;
    },
  };
}

/**
 * Replicates the synced preferences to `/me/preferences` (#1504). Mounted once, in `AppLayout`.
 * Components go on reading `usePreferencesStore`. Only `usePreferenceValue` reads this query's data.
 */
export function usePreferencesSync(): void {
  const userId = useAuthStore((s) => s.user?.id);
  const session = useMemo(() => (userId ? createSyncSession(userId) : null), [userId]);

  useEffect(() => session?.start(), [session]);

  useQuery({
    queryKey: preferenceKeys.me(),
    queryFn: () => session!.hydrate(),
    enabled: session !== null,
    // A change made on another device arrives on focus, which the app's defaults rule out: they
    // turn the refetch off and call data fresh for 30 seconds.
    refetchOnWindowFocus: true,
    refetchOnReconnect: true,
    staleTime: 0,
  });
}
