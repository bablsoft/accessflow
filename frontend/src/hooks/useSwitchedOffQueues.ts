import { useMemo } from 'react';
import { useQuery } from '@tanstack/react-query';
import { accessRequestKeys, listPendingAccessRequests } from '@/api/accessRequests';
import { lifecycleKeys, listErasureQueue } from '@/api/lifecycle';
import { useAuthStore } from '@/store/authStore';
import { hasAnyPermission } from '@/utils/permissions';
import { useGovernanceDomains, type GovernanceDomain } from '@/hooks/useGovernanceDomains';

/** Which switched-off surfaces still have work waiting in their reviewer queue. */
export type PendingSwitchedOffQueues = Partial<Record<GovernanceDomain, boolean>>;

const COUNT_FILTERS = { size: 1 } as const;
const REFETCH_INTERVAL_MS = 30_000;

/**
 * A switched-off self-service surface hides its reviewer queue, but requests can still reach it —
 * one left pending when the switch flipped, or one submitted through the API. While such a queue
 * holds anything, its nav entry comes back (`NavItem.showWhilePending`), so a request — an erasure
 * request especially — is never stranded until its review timeout rejects it.
 *
 * Probes only a queue whose surface is off and which the user may review; with the surface on, the
 * entry is offered anyway and nothing is fetched.
 */
export function usePendingSwitchedOffQueues(): PendingSwitchedOffQueues {
  const user = useAuthStore((s) => s.user);
  const domains = useGovernanceDomains();

  const access = useQuery({
    queryKey: accessRequestKeys.queueFor(COUNT_FILTERS),
    queryFn: () => listPendingAccessRequests(COUNT_FILTERS),
    enabled: !domains.accessRequests && hasAnyPermission(user, ['ACCESS_REQUEST_REVIEW']),
    refetchInterval: REFETCH_INTERVAL_MS,
  });
  const erasure = useQuery({
    queryKey: lifecycleKeys.erasureQueue(COUNT_FILTERS),
    queryFn: () => listErasureQueue(COUNT_FILTERS),
    enabled: !domains.erasureRequests && hasAnyPermission(user, ['ERASURE_REVIEW']),
    refetchInterval: REFETCH_INTERVAL_MS,
  });

  const accessPending = (access.data?.total_elements ?? 0) > 0;
  const erasurePending = (erasure.data?.total_elements ?? 0) > 0;
  return useMemo(
    () => ({ accessRequests: accessPending, erasureRequests: erasurePending }),
    [accessPending, erasurePending],
  );
}
