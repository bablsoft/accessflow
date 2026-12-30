import { createContext } from 'react';
import { createShortcutStore, type ShortcutStore } from './shortcutStore';

/** The default store has no key listener, so a page rendered without the provider has no shortcuts. */
export const ShortcutStoreContext = createContext<ShortcutStore>(createShortcutStore());

export interface ShortcutSheetState {
  open: boolean;
  setOpen: (open: boolean) => void;
}

export const ShortcutSheetContext = createContext<ShortcutSheetState>({
  open: false,
  setOpen: () => undefined,
});
