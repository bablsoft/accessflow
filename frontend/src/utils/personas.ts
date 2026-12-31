import type { TFunction } from 'i18next';
import type { AuthUser } from '@/api/auth';
import { flattenNav, visibleNavGroups } from '@/components/common/navModel';
import { buildNavGroups } from '@/components/common/Sidebar';
import { NO_SWITCHED_OFF_WORK } from '@/hooks/useSwitchedOffSurfaceWork';
import { hasPermission } from '@/utils/permissions';

/** What a user does here. They add up: an administrator is usually all three. */
export interface Personas {
  requester: boolean;
  reviewer: boolean;
  admin: boolean;
}

const visibleNavIds = (user: AuthUser, t: TFunction): Set<string> =>
  new Set(
    flattenNav(visibleNavGroups(buildNavGroups(t), user, NO_SWITCHED_OFF_WORK)).map(
      ({ item }) => item.id,
    ),
  );

/**
 * Whether the sidebar offers the user the entry with this id. An entry of a switched-off surface
 * that is shown only for the work left on it (`NavItem.showWhile`) counts as not offered.
 */
export function navEntryVisible(user: AuthUser, t: TFunction, id: string): boolean {
  return visibleNavIds(user, t).has(id);
}

/**
 * Follows what the sidebar shows (#1469), never a role name, so custom roles and switched-off
 * governance domains count without a second permission list.
 */
export function resolvePersonas(user: AuthUser, t: TFunction): Personas {
  const visible = visibleNavIds(user, t);
  return {
    requester: visible.has('editor') || visible.has('request-access'),
    reviewer: visible.has('reviews'),
    admin: hasPermission(user, 'SETUP_PROGRESS_VIEW'),
  };
}
