import { useCallback, useEffect, useState } from 'react';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { preferenceKeys } from '@/api/preferences';
import { listSavedViews, savedViewKeys } from '@/api/savedViews';
import type { ListUrlState } from '@/hooks/useListUrlState';
import { usePreferencesStore } from '@/store/preferencesStore';
import type { ListKey } from '@/types/api';
import type { ListUrlSpec } from '@/utils/listUrlParams';
import { parseViewState } from '@/utils/savedViewState';

/** The user's saved views of one list (#1507). */
export function useSavedViews(listKey: ListKey) {
  return useQuery({
    queryKey: savedViewKeys.list(listKey),
    queryFn: () => listSavedViews(listKey),
  });
}

/**
 * Hides exactly the given columns. Every write is sent to the server, so the same columns are not
 * written again. The exception is before the stored preferences have arrived: only a written value
 * wins over them, and they may hold other columns.
 */
export function useReplaceHiddenColumns(listKey: ListKey): (keys: string[]) => void {
  const queryClient = useQueryClient();
  return useCallback(
    (keys) => {
      const { listColumns, setHiddenColumns } = usePreferencesStore.getState();
      const hidden = listColumns[listKey] ?? [];
      const same = hidden.length === keys.length && keys.every((key) => hidden.includes(key));
      const synced = queryClient.getQueryData(preferenceKeys.me()) !== undefined;
      if (!same || !synced) setHiddenColumns(listKey, keys);
    },
    [listKey, queryClient],
  );
}

/**
 * Applies a stored state to the controls of the list: its filters, sort and hidden columns. A date
 * range is not part of a view and stays.
 */
export function useApplyView<S extends ListUrlSpec>(
  listKey: ListKey,
  { spec, set }: ListUrlState<S>,
): (state: unknown) => void {
  const replaceHiddenColumns = useReplaceHiddenColumns(listKey);
  return useCallback(
    (state) => {
      const { params, hiddenColumns } = parseViewState(state, spec);
      set(params);
      replaceHiddenColumns(hiddenColumns);
    },
    [replaceHiddenColumns, spec, set],
  );
}

/**
 * Opens the list with the user's default view on a fresh visit (see `freshEntry`). Returns whether
 * the list may load: it waits until the default is known, or it would load twice.
 *
 * The first failed attempt already lets it load. TanStack Query retries for several seconds, and the
 * list does not need the views. A default that arrives later is not applied over what the user sees.
 */
export function useDefaultView<S extends ListUrlSpec>(
  listKey: ListKey,
  listState: ListUrlState<S>,
): boolean {
  const { data, failureCount, fetchStatus } = useSavedViews(listKey);
  const apply = useApplyView(listKey, listState);
  const { freshEntry } = listState;
  const [openedEntry, setOpenedEntry] = useState<string | null>(null);

  const waiting = freshEntry !== null && freshEntry !== openedEntry;
  const settled = data !== undefined || failureCount > 0 || fetchStatus === 'paused';
  const defaultState = data?.find((view) => view.is_default)?.state;
  const opens = waiting && settled && !defaultState;
  if (opens) setOpenedEntry(freshEntry);

  // Applying it writes to the entry, which is then no longer fresh.
  const toApply = waiting ? defaultState : undefined;
  useEffect(() => {
    if (toApply) apply(toApply);
  }, [toApply, apply]);

  return !waiting || opens;
}
