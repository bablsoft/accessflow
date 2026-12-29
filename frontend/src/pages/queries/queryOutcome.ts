import type {
  QueryDecisionCause,
  QueryDecisionExplanation,
  QueryDecisionFactor,
  QueryDetail,
  QueryStatus,
} from '@/types/api';

/** Sentences that quote a name or follow from the status alone; the rest are cause labels. */
export type OutcomeHeadlineKey =
  | 'policy_approved_named'
  | 'policy_rejected_named'
  | 'policy_required_review_named'
  | 'policy_held_back'
  | 'policy_held_back_named'
  | 'plan_requires_review_named'
  | 'reviewer_rejected'
  | 'reviewer_approved'
  | 'rejected_automatically'
  | 'timed_out'
  | 'timed_out_hours';

export type OutcomeHeadline =
  | { cause: QueryDecisionCause }
  | { key: OutcomeHeadlineKey; args: Record<string, string | number> };

export type OutcomeLink = 'sql_review' | 'my_access';

export interface OutcomeFactor {
  factor: QueryDecisionFactor;
  link?: OutcomeLink;
}

export interface QueryOutcome {
  /** The status whose colour the card takes. */
  tone: QueryStatus;
  headline: OutcomeHeadline;
  /** The matched routing policy's own reason, when a policy decided and gave one. */
  reason: string | null;
  factors: OutcomeFactor[];
}

/**
 * Factors that may have held an automatic approval back. With one of them present, neither "the
 * plan requires approval" nor "the policy requires a reviewer" is known to be true.
 */
const HELD_BACK: ReadonlySet<QueryDecisionFactor> = new Set<QueryDecisionFactor>([
  'SQL_REVIEW_BLOCK',
  'BYTES_ESTIMATE_MISSING',
  'DATA_BUDGET_EXHAUSTED',
  'DECISION_HOOK_FAILED',
]);

/**
 * One plain answer to "why is this query in this status" (#1452), from fields already on the
 * detail response. Null when there is nothing true to say. Never carries a reviewer, a grant
 * approver or a decision hook's name: the same card is shown to every reader.
 */
export function deriveQueryOutcome(query: QueryDetail): QueryOutcome | null {
  switch (query.status) {
    case 'PENDING_AI':
    case 'CANCELLED':
      return null;
    case 'TIMED_OUT':
      return plain(
        'TIMED_OUT',
        // A datasource without a review plan has no hours to quote (#1517).
        query.approval_timeout_hours != null
          ? { key: 'timed_out_hours', args: { hours: query.approval_timeout_hours } }
          : { key: 'timed_out', args: {} },
      );
    case 'REJECTED':
      return rejected(query);
    case 'PENDING_REVIEW':
      return inReview(query);
    case 'APPROVED':
    case 'EXECUTED':
    case 'FAILED':
      return approved(query);
  }
}

function rejected(query: QueryDetail): QueryOutcome | null {
  if (hasDecision(query, 'REJECTED')) {
    return plain('REJECTED', { key: 'reviewer_rejected', args: {} });
  }
  const cause = query.decision_explanation?.cause;
  switch (cause) {
    case 'ROUTING_POLICY_REJECTED':
      return byPolicy(query, 'REJECTED', { cause }, 'policy_rejected_named');
    case 'DECISION_HOOK_REJECTED':
    case 'BYTES_SCANNED_CAP_REJECTED':
    case 'DATA_BUDGET_REJECTED':
      return plain('REJECTED', { cause });
    case undefined:
      return plain('REJECTED', { key: 'rejected_automatically', args: {} });
    default:
      // It went to review and was rejected with no reviewer's decision on record, as an external
      // ticket does. Neither "a reviewer" nor "automatically" would be true.
      return null;
  }
}

function inReview(query: QueryDetail): QueryOutcome | null {
  const explanation = query.decision_explanation;
  if (!explanation) return null;
  return {
    ...reviewHeadline(query, explanation),
    factors: explanation.factors.map((factor) => outcomeFactor(query, factor)),
  };
}

function reviewHeadline(
  query: QueryDetail,
  { cause, factors }: QueryDecisionExplanation,
): QueryOutcome {
  const heldBack = factors.some((f) => HELD_BACK.has(f));
  if (cause === 'ROUTING_POLICY_REQUIRED_REVIEW') {
    // Only a policy that approves, and whose approval was held back, comes with such a factor.
    return heldBack
      ? byPolicy(query, 'PENDING_REVIEW', { key: 'policy_held_back', args: {} }, 'policy_held_back_named')
      : byPolicy(query, 'PENDING_REVIEW', { cause }, 'policy_required_review_named');
  }
  const plan = query.review_plan_name;
  if (
    cause === 'REVIEW_PLAN_REQUIRES_REVIEW' &&
    plan &&
    !heldBack &&
    // The name is today's plan; the factor says there was none when the query was decided.
    !factors.includes('NO_REVIEW_PLAN')
  ) {
    return plain('PENDING_REVIEW', { key: 'plan_requires_review_named', args: { plan } });
  }
  return plain('PENDING_REVIEW', { cause });
}

/** How the query came to be approved. A failed run was approved too, so it keeps that tone. */
function approved(query: QueryDetail): QueryOutcome | null {
  const cause = query.decision_explanation?.cause;
  switch (cause) {
    case 'ROUTING_POLICY_APPROVED':
      return byPolicy(query, 'APPROVED', { cause }, 'policy_approved_named');
    case 'GRANT_PRE_APPROVED':
    case 'REVIEW_PLAN_APPROVED':
      return plain('APPROVED', { cause });
    default:
      return hasDecision(query, 'APPROVED')
        ? plain('APPROVED', { key: 'reviewer_approved', args: {} })
        : null;
  }
}

function plain(tone: QueryStatus, headline: OutcomeHeadline): QueryOutcome {
  return { tone, headline, reason: null, factors: [] };
}

/** Quotes the matched policy when there is one to quote: its name is gone once it is deleted. */
function byPolicy(
  query: QueryDetail,
  tone: QueryStatus,
  unnamed: OutcomeHeadline,
  named: OutcomeHeadlineKey,
): QueryOutcome {
  const policy = query.matched_policy;
  if (!policy || policy.source === 'DECISION_HOOK') return plain(tone, unnamed);
  return {
    ...plain(
      tone,
      policy.policy_name ? { key: named, args: { policy: policy.policy_name } } : unnamed,
    ),
    reason: policy.reason?.trim() || null,
  };
}

function outcomeFactor(query: QueryDetail, factor: QueryDecisionFactor): OutcomeFactor {
  if (factor === 'SQL_REVIEW_BLOCK' && (query.sql_review_findings?.length ?? 0) > 0) {
    return { factor, link: 'sql_review' };
  }
  if (factor === 'PRE_APPROVAL_NOT_COVERING') return { factor, link: 'my_access' };
  return { factor };
}

function hasDecision(query: QueryDetail, decision: 'APPROVED' | 'REJECTED'): boolean {
  return (query.review_decisions ?? []).some((d) => d.decision === decision);
}
