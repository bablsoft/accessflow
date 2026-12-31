import { createContext, useContext } from 'react';
import type { WhatsNew } from '@/hooks/useWhatsNew';

export interface WhatsNewPanel extends Omit<WhatsNew, 'ready'> {
  /** Call it from a click handler only: nothing may open the panel that the user did not ask for. */
  openWhatsNew: () => void;
}

/** Without the provider there is no news and no panel. */
export const WhatsNewContext = createContext<WhatsNewPanel>({
  unseen: [],
  releases: [],
  markSeen: () => undefined,
  openWhatsNew: () => undefined,
});

export function useWhatsNewPanel(): WhatsNewPanel {
  return useContext(WhatsNewContext);
}
