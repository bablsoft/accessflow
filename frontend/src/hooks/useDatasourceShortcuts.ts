import { useCallback } from 'react';
import { App } from 'antd';
import { useTranslation } from 'react-i18next';
import { usePreferenceValue } from '@/hooks/usePreferenceValue';
import { apiErrorMessage } from '@/utils/apiErrors';
import { showApiError } from '@/utils/showApiError';

/** Two keys, so that a star and a recent use never overwrite each other. Ids only, never names. */
export const FAVORITES_KEY = 'datasources.favorites';
export const RECENT_KEY = 'datasources.recent';
export const MAX_FAVORITES = 50;
export const MAX_RECENT = 5;

const NONE: string[] = [];

/** Anything but a list of strings counts as empty. */
const asIds = (stored: unknown): string[] =>
  Array.isArray(stored) && stored.every((id) => typeof id === 'string') ? stored : NONE;

// A change can be applied again on top of its own result, so each one says what must be true
// afterwards: none of them toggles.
const add = (id: string) => (ids: string[]) => (ids.includes(id) ? ids : [...ids, id]);
const remove = (id: string) => (ids: string[]) =>
  ids.includes(id) ? ids.filter((other) => other !== id) : ids;
const moveToFront = (id: string) => (ids: string[]) =>
  ids[0] === id ? ids : [id, ...ids.filter((other) => other !== id)].slice(0, MAX_RECENT);

export interface DatasourceShortcuts {
  /** False until the preferences have been read, also when that failed. Offer no star until then. */
  ready: boolean;
  favorites: string[];
  /** Newest first. */
  recent: string[];
  isFavorite: (id: string) => boolean;
  toggleFavorite: (id: string) => void;
  /** Fire and forget: a failure is silent. */
  recordUse: (id: string) => void;
}

/**
 * The user's favourite and recently used datasources (#1499), the same on every device. They only
 * order a list. The ids may name datasources the user can no longer see: intersect them with the
 * list at hand (`groupDatasources`) before showing anything.
 */
export function useDatasourceShortcuts(): DatasourceShortcuts {
  const { t } = useTranslation();
  const { message } = App.useApp();
  const {
    value: favorites,
    ready,
    write: writeFavorites,
  } = usePreferenceValue(FAVORITES_KEY, asIds, (error) =>
    showApiError(message, error, (e) =>
      apiErrorMessage(e, () => t('datasources.favorites.save_error')),
    ),
  );
  const { value: recent, write: writeRecent } = usePreferenceValue(RECENT_KEY, asIds);

  const isFavorite = useCallback((id: string) => favorites.includes(id), [favorites]);

  const toggleFavorite = (id: string) => {
    if (favorites.includes(id)) {
      writeFavorites(remove(id));
    } else if (favorites.length >= MAX_FAVORITES) {
      message.warning(t('datasources.favorites.limit_reached', { max: MAX_FAVORITES }));
    } else {
      writeFavorites(add(id));
    }
  };

  const recordUse = useCallback((id: string) => writeRecent(moveToFront(id)), [writeRecent]);

  return { ready, favorites, recent, isFavorite, toggleFavorite, recordUse };
}
