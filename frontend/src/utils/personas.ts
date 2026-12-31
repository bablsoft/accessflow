import type { TFunction } from 'i18next';
import type { AuthUser } from '@/api/auth';
import { flattenNav, visibleNavGroups, type NavItem } from '@/components/common/navModel';
import { buildNavGroups } from '@/components/common/Sidebar';
import { NO_SWITCHED_OFF_WORK } from '@/hooks/useSwitchedOffSurfaceWork';
import { hasPermission } from '@/utils/permissions';

/** What a user does here. They add up: an administrator is usually all three. */
export interface Personas {
  requester: boolean;
  reviewer: boolean;
  admin: boolean;
}

const visibleNavItems = (user: AuthUser, t: TFunction): NavItem[] =>
  flattenNav(visibleNavGroups(buildNavGroups(t), user, NO_SWITCHED_OFF_WORK)).map(
    ({ item }) => item,
  );

/** The sidebar entry with this id, or undefined when the user is not offered it. */
export function visibleNavItem(user: AuthUser, t: TFunction, id: string): NavItem | undefined {
  return visibleNavItems(user, t).find((item) => item.id === id);
}

/**
 * Whether the sidebar offers the user the entry with this id. An entry of a switched-off surface
 * that is shown only for the work left on it (`NavItem.showWhile`) counts as not offered.
 */
export function navEntryVisible(user: AuthUser, t: TFunction, id: string): boolean {
  return visibleNavItem(user, t, id) !== undefined;
}

/**
 * Follows what the sidebar shows (#1469), never a role name, so custom roles and switched-off
 * governance domains count without a second permission list.
 */
export function resolvePersonas(user: AuthUser, t: TFunction): Personas {
  const visible = new Set(visibleNavItems(user, t).map(({ id }) => id));
  return {
    requester: visible.has('editor') || visible.has('request-access'),
    reviewer: visible.has('reviews'),
    admin: hasPermission(user, 'SETUP_PROGRESS_VIEW'),
  };
}
