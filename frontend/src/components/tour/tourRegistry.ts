import type { TourProps } from 'antd';
import type { TFunction } from 'i18next';
import type { AuthUser } from '@/api/auth';
import type { TourId } from '@/types/api';
import { homePathForUser } from '@/utils/homePath';
import { navEntryVisible } from '@/utils/personas';

export interface TourStepDef {
  /** The `tourAnchor` of the element the step points at. */
  anchor: string;
  titleKey: string;
  bodyKey: string;
  placement?: TourProps['placement'];
}

export interface TourDef {
  id: TourId;
  /** The one page the tour runs on. */
  route: string;
  /** The sidebar entry of that page. */
  navId: string;
  steps: readonly TourStepDef[];
}

/** The guided tours (#1471). They are data: `TourProvider` runs them. */
export const TOURS: Partial<Record<TourId, TourDef>> = {
  dashboard: {
    id: 'dashboard',
    route: '/dashboard',
    navId: 'dashboard',
    steps: [
      {
        anchor: 'dashboard-tiles',
        titleKey: 'tour.dashboard.dashboard_tiles.title',
        bodyKey: 'tour.dashboard.dashboard_tiles.body',
        placement: 'bottom',
      },
      {
        anchor: 'dashboard-widgets',
        titleKey: 'tour.dashboard.dashboard_widgets.title',
        bodyKey: 'tour.dashboard.dashboard_widgets.body',
        placement: 'top',
      },
      {
        anchor: 'dashboard-customize',
        titleKey: 'tour.dashboard.dashboard_customize.title',
        bodyKey: 'tour.dashboard.dashboard_customize.body',
        placement: 'bottomRight',
      },
      {
        anchor: 'nav-sidebar',
        titleKey: 'tour.dashboard.nav_sidebar.title',
        bodyKey: 'tour.dashboard.nav_sidebar.body',
        placement: 'right',
      },
      {
        anchor: 'topbar-search',
        titleKey: 'tour.dashboard.topbar_search.title',
        bodyKey: 'tour.dashboard.topbar_search.body',
        placement: 'bottom',
      },
      {
        anchor: 'topbar-notifications',
        titleKey: 'tour.dashboard.topbar_notifications.title',
        bodyKey: 'tour.dashboard.topbar_notifications.body',
        placement: 'bottomRight',
      },
      {
        anchor: 'topbar-help',
        titleKey: 'tour.dashboard.topbar_help.title',
        bodyKey: 'tour.dashboard.topbar_help.body',
        placement: 'bottomRight',
      },
    ],
  },
};

/** The element to point at, or null while it is not on screen: a hidden one is as good as absent. */
export function findAnchor(anchor: string, root: ParentNode = document): HTMLElement | null {
  const element = root.querySelector<HTMLElement>(`[data-tour="${anchor}"]`);
  if (!element) return null;
  const { width, height } = element.getBoundingClientRect();
  return width > 0 && height > 0 ? element : null;
}

/** The steps this user can be shown right now. */
export function resolveSteps(def: TourDef, root: ParentNode = document): TourStepDef[] {
  return def.steps.filter(({ anchor }) => findAnchor(anchor, root) !== null);
}

/**
 * The tours of the pages this user has. The page they land on counts also when the sidebar does not
 * list it, as for a role that only reviews: the welcome card there offers the tour as well.
 */
export function toursFor(user: AuthUser, t: TFunction): TourDef[] {
  return Object.values(TOURS).filter(
    ({ navId, route }) => navEntryVisible(user, t, navId) || homePathForUser(user) === route,
  );
}
