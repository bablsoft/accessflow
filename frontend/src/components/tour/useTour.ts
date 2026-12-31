import { useContext, useMemo } from 'react';
import { useTranslation } from 'react-i18next';
import { useMediaQuery } from '@/hooks/useMediaQuery';
import { useAuthStore } from '@/store/authStore';
import { TourContext, type TourState } from './tourContext';
import { toursFor, type TourDef } from './tourRegistry';

/** Where the sidebar is a drawer, so that a tour has little left to point at. */
export const TOO_NARROW_FOR_TOURS = '(max-width: 720px)';

export function useTour(): TourState {
  return useContext(TourContext);
}

/**
 * Whether a tour is on screen. A page that acts on single keys switches them off meanwhile: a key
 * pressed at a tour must never decide anything.
 */
export function useTourOpen(): boolean {
  return useTour().activeTourId !== null;
}

/** The tours to offer to the signed-in user. Every entry point asks this. */
export function useAvailableTours(): TourDef[] {
  const { t } = useTranslation();
  const user = useAuthStore((s) => s.user);
  const tooNarrow = useMediaQuery(TOO_NARROW_FOR_TOURS);
  return useMemo(() => (user && !tooNarrow ? toursFor(user, t) : []), [user, tooNarrow, t]);
}
