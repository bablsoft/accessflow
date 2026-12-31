import { createContext } from 'react';
import type { TourId } from '@/types/api';

export interface TourState {
  /** The tour on screen. Null while one is still waiting for its page. */
  activeTourId: TourId | null;
  /**
   * Call it from a click handler only: nothing may open a tour that the user did not ask for.
   * `returnFocusTo` gets the focus when the user closes the tour, by default what has it now.
   */
  startTour: (id: TourId, returnFocusTo?: HTMLElement | null) => void;
  /** Takes the tour off the screen for something else. The user has not seen it to the end. */
  closeTour: () => void;
}

/** Without the provider no tour ever opens. */
export const TourContext = createContext<TourState>({
  activeTourId: null,
  startTour: () => undefined,
  closeTour: () => undefined,
});
