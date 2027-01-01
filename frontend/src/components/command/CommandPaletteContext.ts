import { createContext, useContext } from 'react';

/** Opens the command palette, which `AppLayout` owns. */
export const CommandPaletteContext = createContext<() => void>(() => undefined);

export function useOpenCommandPalette(): () => void {
  return useContext(CommandPaletteContext);
}
