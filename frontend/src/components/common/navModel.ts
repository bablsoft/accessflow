import type { ReactNode } from 'react';
import type { AuthUser } from '@/api/auth';
import { hasAllPermissions, hasAnyPermission, type Permission } from '@/utils/permissions';
import { governanceDomainsOf, type GovernanceDomain } from '@/hooks/useGovernanceDomains';
import type { SwitchedOffSurfaceWork } from '@/hooks/useSwitchedOffSurfaceWork';

export interface NavItem {
  id: string;
  to: string;
  label: string;
  icon: ReactNode;
  /** Visible when the user holds ANY of these permissions (AF-522). */
  permissions: Permission[];
  /** When true, `permissions` is all-of: the page's endpoints refuse a user missing any of them. */
  requireAllPermissions?: boolean;
  /** When true, visible to platform admins regardless of role (AF-456). */
  platformAdmin?: boolean;
  badge?: 'pending';
  /**
   * The surface this single entry belongs to, when it differs from its sub-section's — e.g. the
   * self-service Request access / Request erasure entries. Same contract as `NavSubGroup.domain`:
   * switched off ⇒ not offered, route and permissions untouched.
   */
  domain?: GovernanceDomain;
  /**
   * Offered even with its `domain` switched off while work still reaches it: `reviewQueue` for a
   * reviewer queue holding pending requests, `ownRequests` for a page that lists the user's own
   * requests of that surface (see `useSwitchedOffSurfaceWork`).
   */
  showWhile?: 'reviewQueue' | 'ownRequests';
}

/** A collapsible sub-section inside a group (AF-837). `id` is what `preferencesStore` persists. */
export interface NavSubGroup {
  id: string;
  label: string;
  items: NavItem[];
  /**
   * The governance domain this sub-section belongs to (#926). Absent means the always-on
   * database domain. A sub-section whose domain the organization switched off is not offered —
   * but its routes stay registered and its permissions untouched, so every deep link into it
   * (a notification, a bookmark, a dashboard tile) still works.
   */
  domain?: GovernanceDomain;
}

export interface NavGroup {
  id: string;
  /** Absent ⇒ no divider heading (the top generic group). */
  label?: string;
  /** Rendered flat, directly under the group header — above any `subgroups`. */
  items?: NavItem[];
  subgroups?: NavSubGroup[];
}

export interface VisibleNavGroup extends NavGroup {
  items: NavItem[];
  subgroups: NavSubGroup[];
}

/** One destination with the headings it sits under, for breadcrumbs and the command palette. */
export interface NavEntry {
  item: NavItem;
  groupLabel?: string;
  subLabel?: string;
}

/**
 * Drops items the user cannot see or whose surface is switched off, then sub-sections left empty
 * or switched off by governance domain, then groups left with nothing. Visibility only — it
 * grants nothing.
 */
export function visibleNavGroups(
  groups: NavGroup[],
  user: AuthUser,
  switchedOffWork: SwitchedOffSurfaceWork,
): VisibleNavGroup[] {
  const domains = governanceDomainsOf(user);
  const canSee = (it: NavItem) =>
    (it.domain === undefined
      || domains[it.domain]
      || (it.showWhile === 'reviewQueue' && Boolean(switchedOffWork.reviewQueues[it.domain]))
      || (it.showWhile === 'ownRequests' && Boolean(switchedOffWork.ownRequests[it.domain])))
    && ((it.requireAllPermissions
      ? hasAllPermissions(user, it.permissions)
      : hasAnyPermission(user, it.permissions)) || Boolean(it.platformAdmin && user.platform_admin));
  return groups
    .map((g) => ({
      ...g,
      items: (g.items ?? []).filter(canSee),
      subgroups: (g.subgroups ?? [])
        .filter((s) => s.domain === undefined || domains[s.domain])
        .map((s) => ({ ...s, items: s.items.filter(canSee) }))
        .filter((s) => s.items.length > 0),
    }))
    .filter((g) => g.items.length > 0 || g.subgroups.length > 0);
}

export function flattenNav(groups: VisibleNavGroup[]): NavEntry[] {
  return groups.flatMap((g) => [
    ...g.items.map((item) => ({ item, groupLabel: g.label })),
    ...g.subgroups.flatMap((s) =>
      s.items.map((item) => ({ item, groupLabel: g.label, subLabel: s.label })),
    ),
  ]);
}

/** The settings hub (#1465): every configuration page the user may open, as cards. */
export const SETTINGS_HUB_PATH = '/admin';

/** The configuration checkup (#1466): what is broken or risky, and where to fix it. */
export const CHECKUP_PATH = '/admin/checkup';

/** What a user works in rather than configures. By exclusion, so a new group joins the hub by itself. */
const HUB_EXCLUDED_GROUPS: readonly string[] = ['general', 'workflow'];

/** The part of the visible nav tree the settings hub covers. */
export function hubGroups(groups: VisibleNavGroup[]): VisibleNavGroup[] {
  return groups.filter((g) => !HUB_EXCLUDED_GROUPS.includes(g.id));
}

/** Whether `pathname` is the hub itself — never one of the `/admin/…` pages below it. */
export function isSettingsHub(pathname: string): boolean {
  return pathname === SETTINGS_HUB_PATH || pathname === `${SETTINGS_HUB_PATH}/`;
}

/**
 * The most specific destination matching `pathname`. Nav paths nest — `/reviews` under
 * `/reviews/attestations` — and a plain prefix test would match the parent alongside the page
 * the user is actually on.
 */
export function activeNavEntry(entries: NavEntry[], pathname: string): NavEntry | null {
  const matches = (to: string) => pathname === to || (to !== '/' && pathname.startsWith(`${to}/`));
  return entries
    .filter((e) => matches(e.item.to))
    .reduce<NavEntry | null>(
      (best, e) => (best === null || e.item.to.length > best.item.to.length ? e : best),
      null,
    );
}
