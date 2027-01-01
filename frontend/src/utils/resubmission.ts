import type { QueryStatus, ReviewDecisionType } from '@/types/api';

const RESUBMITTABLE: ReadonlySet<QueryStatus> = new Set([
  'REJECTED',
  'TIMED_OUT',
  'FAILED',
  'CANCELLED',
]);

/**
 * Whether the server accepts this request as the source of a resubmission (#1456). One run of a
 * recurring series is refused whatever its status: the series itself is what can be resubmitted.
 * Only the submitter may do it, which the caller checks.
 */
export function isResubmittable(request: {
  status: QueryStatus;
  recurring_parent_id?: string | null;
}): boolean {
  return RESUBMITTABLE.has(request.status) && !request.recurring_parent_id;
}

/** The same for a query read from the server, which reviewers and administrators can read too. */
export function isOwnResubmittable(
  query: Parameters<typeof isResubmittable>[0] & { submitted_by: { id: string } },
  userId: string | undefined,
): boolean {
  return query.submitted_by.id === userId && isResubmittable(query);
}

/** The newest decision that says what to change. Decisions arrive oldest first. */
export function latestFeedback<T extends { decision: ReviewDecisionType }>(
  decisions: readonly T[] | null | undefined,
): T | null {
  return (
    decisions?.findLast(
      ({ decision }) => decision === 'REJECTED' || decision === 'REQUESTED_CHANGES',
    ) ?? null
  );
}
