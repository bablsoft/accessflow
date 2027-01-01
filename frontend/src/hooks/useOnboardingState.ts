import { useMemo } from 'react';
import { usePreferenceValue, type PreferenceChange } from '@/hooks/usePreferenceValue';
import type { OnboardingState, OnboardingStepId, TourId } from '@/types/api';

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

type Change = PreferenceChange<JsonObject>;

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

const asObject = (value: unknown): JsonObject =>
  typeof value === 'object' && value !== null && !Array.isArray(value)
    ? (value as JsonObject)
    : {};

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

/**
 * What the signed-in user has seen of the onboarding (#1469), the same on every device.
 *
 * Failures are silent: onboarding must never get in the way of the page it is on.
 */
export function useOnboardingState(): OnboardingStateHandle {
  const { value, ready, write } = usePreferenceValue(ONBOARDING_KEY, asObject);

  const actions = useMemo(
    () => ({
      dismissWelcome: () => write(setField('welcome_dismissed', true)),
      restoreWelcome: () => write(setField('welcome_dismissed', false)),
      markStep: (id: OnboardingStepId) => write(addTo('steps', id)),
      markTourSeen: (id: TourId) => write(addTo('tours_seen', id)),
      markWhatsNewSeen: (version: string) => write(setField('whats_new_seen', version)),
    }),
    [write],
  );

  const state = useMemo(() => normalise(value), [value]);

  return { state, ready, ...actions };
}
