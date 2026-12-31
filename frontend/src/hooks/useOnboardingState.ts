import { useMemo, useSyncExternalStore } from 'react';
import {
  notifyManager,
  useMutation,
  useMutationState,
  useQueryClient,
  type QueryClient,
} from '@tanstack/react-query';
import { patchMyPreferences, preferenceKeys } from '@/api/preferences';
import { useAuthStore } from '@/store/authStore';
import type { MePreferences, OnboardingState, OnboardingStepId, TourId } from '@/types/api';

/** The key in the user's preference document. Only this file knows it. */
export const ONBOARDING_KEY = 'onboarding.state';

const STEP_IDS: readonly OnboardingStepId[] = ['review_queue'];
// A record, so that a new id does not compile until it is here: an id left out reads as not seen.
const TOUR_IDS = Object.keys({
  dashboard: true,
  editor: true,
  reviews: true,
} satisfies Record<TourId, true>) as TourId[];

type JsonObject = Record<string, unknown>;

/** Returns the same object when the stored value already says so. */
type Change = (stored: JsonObject) => JsonObject;

interface Write {
  change: Change;
  userId: string | undefined;
}

export type OnboardingProgress = OnboardingState &
  Required<Pick<OnboardingState, 'steps' | 'tours_seen'>>;

export interface OnboardingStateHandle {
  state: OnboardingProgress;
  /** False until the document has been read, also when that failed. Render nothing until then. */
  ready: boolean;
  dismissWelcome: () => void;
  restoreWelcome: () => void;
  markStep: (id: OnboardingStepId) => void;
  markTourSeen: (id: TourId) => void;
  markWhatsNewSeen: (version: string) => void;
}

const asArray = (value: unknown): unknown[] => (Array.isArray(value) ? value : []);

/** An id this version does not have, written by a newer one, is left out. */
const knownIds = <T extends string>(allowed: readonly T[], value: unknown): T[] => {
  const stored = asArray(value);
  return allowed.filter((id) => stored.includes(id));
};

function normalise(stored: JsonObject): OnboardingProgress {
  const { welcome_dismissed: dismissed, whats_new_seen: version } = stored;
  return {
    ...(typeof dismissed === 'boolean' && { welcome_dismissed: dismissed }),
    ...(typeof version === 'string' && { whats_new_seen: version }),
    steps: knownIds(STEP_IDS, stored.steps),
    tours_seen: knownIds(TOUR_IDS, stored.tours_seen),
  };
}

function storedValue(document: MePreferences | undefined): JsonObject {
  const value = document?.preferences[ONBOARDING_KEY];
  return typeof value === 'object' && value !== null && !Array.isArray(value)
    ? (value as JsonObject)
    : {};
}

// Changes start from the value as it is stored, not from the normalised one: what a newer version
// wrote on another device must survive a write from here.
const setField =
  (field: keyof OnboardingState, value: string | boolean): Change =>
  (stored) =>
    stored[field] === value ? stored : { ...stored, [field]: value };

const addTo =
  (field: 'steps' | 'tours_seen', id: string): Change =>
  (stored) => {
    const ids = asArray(stored[field]);
    return ids.includes(id) ? stored : { ...stored, [field]: [...ids, id] };
  };

const readDocument = (client: QueryClient) =>
  client.getQueryData<MePreferences>(preferenceKeys.me());

/** The writes that have no answer yet, oldest first. */
const PENDING = { mutationKey: [ONBOARDING_KEY], status: 'pending' } as const;

/**
 * The stored value with the pending writes on top. They are not in the cached document until they
 * are stored, so a read that lands during a write hides nothing, and a failed write leaves nothing
 * behind. A write sends the whole value: of two devices writing at the same time, the last one wins.
 */
const withPending = (stored: JsonObject, pending: readonly Write[]): JsonObject =>
  pending.reduce((value, { change }) => change(value), stored);

async function send(client: QueryClient, { change, userId }: Write): Promise<void> {
  // A write can wait for the one before it, or for the connection, longer than its user stays.
  if (useAuthStore.getState().user?.id !== userId) return;

  await patchMyPreferences({ [ONBOARDING_KEY]: change(storedValue(readDocument(client))) });
  // The answer of a read in flight may be from before the write.
  void client.cancelQueries({ queryKey: preferenceKeys.me() });
  client.setQueryData<MePreferences>(
    preferenceKeys.me(),
    (document) =>
      document && {
        ...document,
        preferences: { ...document.preferences, [ONBOARDING_KEY]: change(storedValue(document)) },
      },
  );
}

/**
 * What the signed-in user has seen of the onboarding (#1469), the same on every device.
 *
 * `usePreferencesSync` fetches the document. This hook reads its cache entry and never fetches. It
 * subscribes to the cache rather than calling `useQuery`, because a second observer replaces the
 * options of the query, and a retry would then run without the sync's fetcher.
 *
 * Failures are silent: onboarding must never get in the way of the page it is on.
 */
export function useOnboardingState(): OnboardingStateHandle {
  const client = useQueryClient();
  const subscribe = useMemo(
    () => (onChange: () => void) =>
      client.getQueryCache().subscribe(notifyManager.batchCalls(onChange)),
    [client],
  );
  const document = useSyncExternalStore(subscribe, () => readDocument(client));

  const pending = useMutationState<Write>({
    filters: PENDING,
    select: (mutation) => mutation.state.variables as Write,
  });

  const { mutate } = useMutation({
    mutationKey: PENDING.mutationKey,
    mutationFn: (write: Write) => send(client, write),
    // One at a time, so that an older value never arrives after a newer one.
    scope: { id: ONBOARDING_KEY },
  });

  const actions = useMemo(() => {
    const write = (change: Change) => {
      const latest = readDocument(client);
      if (!latest) return;
      const waiting = client.getMutationCache().findAll(PENDING);
      const current = withPending(
        storedValue(latest),
        waiting.map((mutation) => mutation.state.variables as Write),
      );
      if (change(current) === current) return;
      mutate({ change, userId: useAuthStore.getState().user?.id });
    };
    return {
      dismissWelcome: () => write(setField('welcome_dismissed', true)),
      restoreWelcome: () => write(setField('welcome_dismissed', false)),
      markStep: (id: OnboardingStepId) => write(addTo('steps', id)),
      markTourSeen: (id: TourId) => write(addTo('tours_seen', id)),
      markWhatsNewSeen: (version: string) => write(setField('whats_new_seen', version)),
    };
  }, [client, mutate]);

  const state = useMemo(
    () => normalise(withPending(storedValue(document), pending)),
    [document, pending],
  );

  return { state, ready: document !== undefined, ...actions };
}
