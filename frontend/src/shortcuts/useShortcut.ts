import { useContext, useEffect, useRef, useSyncExternalStore } from 'react';
import type { ShortcutId } from './definitions';
import { ShortcutSheetContext, ShortcutStoreContext, type ShortcutSheetState } from './shortcutContext';
import type { ShortcutHandler } from './shortcutStore';

interface ShortcutOptions {
  /** When false the shortcut is not in use: its keys keep their ordinary meaning. */
  enabled?: boolean;
  /** When false the keys are still taken, but the cheat sheet leaves the shortcut out. */
  listed?: boolean;
}

/** Runs `handler` for a shortcut from `definitions.ts` while the calling component is mounted. */
export function useShortcut(
  id: ShortcutId,
  handler: ShortcutHandler,
  { enabled = true, listed = true }: ShortcutOptions = {},
): void {
  const store = useContext(ShortcutStoreContext);
  const ref = useRef(handler);
  useEffect(() => {
    ref.current = handler;
  });
  useEffect(() => {
    if (!enabled) return;
    return store.register(id, (event) => ref.current(event), listed);
  }, [store, id, enabled, listed]);
}

/** The shortcuts that work right now. */
export function useRegisteredShortcuts(): ReadonlySet<ShortcutId> {
  const store = useContext(ShortcutStoreContext);
  return useSyncExternalStore(store.subscribe, store.listedIds);
}

export function useShortcutSheet(): ShortcutSheetState {
  return useContext(ShortcutSheetContext);
}
