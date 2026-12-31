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
  /** The anchor that is on screen once the page is ready. By default that of the first step. */
  waitFor?: string;
  steps: readonly TourStepDef[];
}

/** The guided tours (#1471). They are data: `TourProvider` runs them. */
export const TOURS: Record<TourId, TourDef> = {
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
  editor: {
    id: 'editor',
    route: '/editor',
    navId: 'editor',
    // The schema column is hidden below 900 px.
    waitFor: 'editor-sql',
    steps: [
      {
        anchor: 'editor-schema',
        titleKey: 'tour.editor.editor_schema.title',
        bodyKey: 'tour.editor.editor_schema.body',
        placement: 'right',
      },
      {
        anchor: 'editor-sql',
        titleKey: 'tour.editor.editor_sql.title',
        bodyKey: 'tour.editor.editor_sql.body',
        placement: 'bottom',
      },
      {
        anchor: 'editor-rail',
        titleKey: 'tour.editor.editor_rail.title',
        bodyKey: 'tour.editor.editor_rail.body',
        // Not beside it: a narrow window stacks it under the editor, over the full width.
        placement: 'top',
      },
      {
        anchor: 'editor-analyze',
        titleKey: 'tour.editor.editor_analyze.title',
        bodyKey: 'tour.editor.editor_analyze.body',
        placement: 'bottomRight',
      },
      {
        anchor: 'editor-justification',
        titleKey: 'tour.editor.editor_justification.title',
        bodyKey: 'tour.editor.editor_justification.body',
        placement: 'top',
      },
      {
        anchor: 'editor-submit',
        titleKey: 'tour.editor.editor_submit.title',
        bodyKey: 'tour.editor.editor_submit.body',
        placement: 'bottomRight',
      },
    ],
  },
  reviews: {
    id: 'reviews',
    route: '/reviews',
    navId: 'reviews',
    // The tabs are there before the queue is.
    waitFor: 'reviews-list',
    steps: [
      {
        anchor: 'reviews-tabs',
        titleKey: 'tour.reviews.reviews_tabs.title',
        bodyKey: 'tour.reviews.reviews_tabs.body',
        placement: 'bottomLeft',
      },
      {
        anchor: 'reviews-list',
        titleKey: 'tour.reviews.reviews_list.title',
        bodyKey: 'tour.reviews.reviews_list.body',
        placement: 'top',
      },
      {
        anchor: 'reviews-preview',
        titleKey: 'tour.reviews.reviews_preview.title',
        bodyKey: 'tour.reviews.reviews_preview.body',
        placement: 'left',
      },
      {
        anchor: 'reviews-shortcuts',
        titleKey: 'tour.reviews.reviews_shortcuts.title',
        bodyKey: 'tour.reviews.reviews_shortcuts.body',
        placement: 'bottomRight',
      },
      {
        anchor: 'reviews-push',
        titleKey: 'tour.reviews.reviews_push.title',
        bodyKey: 'tour.reviews.reviews_push.body',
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

/** Whether the page shows what the tour waits for, and shows it loaded. */
export function pageReady({ waitFor, steps }: TourDef, root: ParentNode = document): boolean {
  const anchor = waitFor ?? steps[0]?.anchor;
  const element = anchor === undefined ? null : findAnchor(anchor, root);
  return element !== null && element.querySelector('.ant-skeleton') === null;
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
