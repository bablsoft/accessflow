import { useMemo } from 'react';
import { useQuery } from '@tanstack/react-query';
import type { AuthUser } from '@/api/auth';
import { accessRequestKeys, listPendingAccessRequests } from '@/api/accessRequests';
import { lifecycleKeys, listErasureQueue, listMyErasures } from '@/api/lifecycle';
import { hasAnyPermission } from '@/utils/permissions';
import { governanceDomainsOf, type GovernanceDomain } from '@/hooks/useGovernanceDomains';

/** Work that still reaches a switched-off self-service surface. */
export interface SwitchedOffSurfaceWork {
  /** A reviewer queue of a switched-off surface that holds pending requests. */
  reviewQueues: Partial<Record<GovernanceDomain, boolean>>;
  /** A switched-off surface the user still has requests of their own on. */
  ownRequests: Partial<Record<GovernanceDomain, boolean>>;
}

/** No work reaches any switched-off surface. */
export const NO_SWITCHED_OFF_WORK: SwitchedOffSurfaceWork = { reviewQueues: {}, ownRequests: {} };

const COUNT_FILTERS = { size: 1 } as const;
const REFETCH_INTERVAL_MS = 30_000;

/**
 * A switched-off self-service surface hides its entries, but requests can still reach it: one left
 * pending when the switch flipped, or one filed through the API. This tells the nav which entries
 * to offer anyway (`NavItem.showWhile`):
 *
 * - a reviewer queue that holds pending requests, re-checked every 30 s while the app is open;
 * - *Request erasure* while the user has erasure requests of their own — that page is the only one
 *   that lists and cancels them (access requests have *My requests* instead).
 *
 * A check that fails counts as "there is work": hiding an entry because the check could not run
 * would strand exactly what this exists for. A check still loading counts as none. Nothing is
 * probed for a surface that is on, or that the user could not act on.
 */
export function useSwitchedOffSurfaceWork(user: AuthUser | null | undefined): SwitchedOffSurfaceWork {
  const domains = governanceDomainsOf(user);

  const accessQueue = useQuery({
    queryKey: accessRequestKeys.queueFor(COUNT_FILTERS),
    queryFn: () => listPendingAccessRequests(COUNT_FILTERS),
    enabled: !domains.accessRequests && hasAnyPermission(user, ['ACCESS_REQUEST_REVIEW']),
    refetchInterval: REFETCH_INTERVAL_MS,
  });
  const erasureQueue = useQuery({
    queryKey: lifecycleKeys.erasureQueue(COUNT_FILTERS),
    queryFn: () => listErasureQueue(COUNT_FILTERS),
    enabled: !domains.erasureRequests && hasAnyPermission(user, ['ERASURE_REVIEW']),
    refetchInterval: REFETCH_INTERVAL_MS,
  });
  const myErasures = useQuery({
    queryKey: lifecycleKeys.erasureMine(COUNT_FILTERS),
    queryFn: () => listMyErasures(COUNT_FILTERS),
    enabled: !domains.erasureRequests && hasAnyPermission(user, ['QUERY_SUBMIT_SELECT']),
  });

  const hasWork = (q: { isError: boolean; data?: { total_elements: number } }) =>
    q.isError || (q.data?.total_elements ?? 0) > 0;
  const accessPending = hasWork(accessQueue);
  const erasurePending = hasWork(erasureQueue);
  const ownErasures = hasWork(myErasures);
  return useMemo(
    () => ({
      reviewQueues: { accessRequests: accessPending, erasureRequests: erasurePending },
      ownRequests: { erasureRequests: ownErasures },
    }),
    [accessPending, erasurePending, ownErasures],
  );
}
