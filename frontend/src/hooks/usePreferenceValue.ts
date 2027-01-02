import { useCallback, useMemo, useSyncExternalStore } from 'react';
import {
  notifyManager,
  useMutation,
  useMutationState,
  useQueryClient,
  type QueryClient,
} from '@tanstack/react-query';
import { patchMyPreferences, preferenceKeys } from '@/api/preferences';
import { useAuthStore } from '@/store/authStore';
import type { MePreferences } from '@/types/api';

/** Returns the same value when there is nothing to store. */
export type PreferenceChange<T> = (current: T) => T;

interface Write<T> {
  change: PreferenceChange<T>;
  userId: string | undefined;
}

export interface PreferenceValueHandle<T> {
  /** The stored value with the writes that have no answer yet on top. */
  value: T;
  /** False until the document has been read, also when that failed. Render nothing until then. */
  ready: boolean;
  /** Shows at once and is taken back when it fails. Does nothing before `ready`. */
  write: (change: PreferenceChange<T>) => void;
}

const readDocument = (client: QueryClient) =>
  client.getQueryData<MePreferences>(preferenceKeys.me());

/** The writes of a key that have no answer yet, oldest first. */
const pendingFilter = (key: string) => ({ mutationKey: [key], status: 'pending' }) as const;

/**
 * The stored value with the pending writes on top. They are not in the cached document until they
 * are stored, so a read that lands during a write hides nothing, and a failed write leaves nothing
 * behind. A write sends the whole value: of two devices writing at the same time, the last one wins.
 */
const withPending = <T>(stored: T, pending: readonly Write<T>[]): T =>
  pending.reduce((value, { change }) => change(value), stored);

/**
 * One key of the signed-in user's preference document (#1503) that is server state, as opposed to
 * the keys `preferencesStore` mirrors.
 *
 * `usePreferencesSync` fetches the document. This hook reads its cache entry and never fetches. It
 * subscribes to the cache rather than calling `useQuery`, because a second observer replaces the
 * options of the query, and a retry would then run without the sync's fetcher.
 *
 * `parse` turns the stored JSON, which may be of any shape, into the value. It must be a stable
 * reference. What it drops is lost on the next write.
 */
export function usePreferenceValue<T>(
  key: string,
  parse: (stored: unknown) => T,
  onError?: (error: unknown) => void,
): PreferenceValueHandle<T> {
  const client = useQueryClient();
  const subscribe = useCallback(
    (onChange: () => void) => client.getQueryCache().subscribe(notifyManager.batchCalls(onChange)),
    [client],
  );
  const document = useSyncExternalStore(subscribe, () => readDocument(client));

  const pending = useMutationState<Write<T>>({
    filters: pendingFilter(key),
    select: (mutation) => mutation.state.variables as Write<T>,
  });

  const { mutate } = useMutation({
    mutationKey: [key],
    mutationFn: async ({ change, userId }: Write<T>) => {
      // A write can wait for the one before it, or for the connection, longer than its user stays.
      if (useAuthStore.getState().user?.id !== userId) return;

      await patchMyPreferences({ [key]: change(parse(readDocument(client)?.preferences[key])) });
      // The answer of a read in flight may be from before the write.
      void client.cancelQueries({ queryKey: preferenceKeys.me() });
      client.setQueryData<MePreferences>(
        preferenceKeys.me(),
        (latest) =>
          latest && {
            ...latest,
            preferences: { ...latest.preferences, [key]: change(parse(latest.preferences[key])) },
          },
      );
    },
    // One at a time, so that an older value never arrives after a newer one.
    scope: { id: key },
    // Unlike the app's other mutations, waits for the connection: it shows at once, and most callers
    // have no way to say that it failed.
    networkMode: 'online',
    onError,
  });

  const write = useCallback(
    (change: PreferenceChange<T>) => {
      const latest = readDocument(client);
      if (!latest) return;
      const waiting = client.getMutationCache().findAll(pendingFilter(key));
      const current = withPending(
        parse(latest.preferences[key]),
        waiting.map((mutation) => mutation.state.variables as Write<T>),
      );
      if (change(current) === current) return;
      mutate({ change, userId: useAuthStore.getState().user?.id });
    },
    [client, key, mutate, parse],
  );

  const value = useMemo(
    () => withPending(parse(document?.preferences[key]), pending),
    [document, key, parse, pending],
  );

  return { value, ready: document !== undefined, write };
}
