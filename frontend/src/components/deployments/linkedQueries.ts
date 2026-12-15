import type { DeploymentLinkedQuery, QueryStatus } from '@/types/api';

/** The gate's own rule (#1032): a linked query is ready once it is approved or has run. */
const READY: ReadonlySet<QueryStatus> = new Set<QueryStatus>(['APPROVED', 'EXECUTED']);

export function isLinkedQueryReady(link: DeploymentLinkedQuery): boolean {
  return link.status != null && READY.has(link.status);
}

/** Statuses a linked query never leaves, so it can never become ready. */
const DEAD_END: ReadonlySet<QueryStatus> = new Set<QueryStatus>([
  'REJECTED',
  'CANCELLED',
  'TIMED_OUT',
  'FAILED',
]);

/** A link the gate will never accept: a terminal status, or a query that no longer exists. */
export function isLinkedQueryDeadEnd(link: DeploymentLinkedQuery): boolean {
  return link.status == null || DEAD_END.has(link.status);
}
