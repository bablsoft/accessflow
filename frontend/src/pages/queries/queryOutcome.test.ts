import { describe, expect, it } from 'vitest';
import type {
  MatchedRoutingPolicy,
  QueryDecisionCause,
  QueryDecisionFactor,
  QueryDetail,
  QueryStatus,
  ReviewDecisionDetail,
  SqlReviewFinding,
} from '@/types/api';
import { QUERY_DECISION_CAUSES, QUERY_DECISION_FACTORS } from '@/utils/enumLabels';
import { deriveQueryOutcome } from './queryOutcome';

function query(status: QueryStatus, over: Partial<QueryDetail> = {}): QueryDetail {
  return {
    id: 'q-1',
    status,
    review_plan_name: 'Prod plan',
    approval_timeout_hours: 24,
    matched_policy: null,
    approved_by_grant: null,
    review_decisions: [],
    ...over,
  } as QueryDetail;
}

function because(cause: QueryDecisionCause, ...factors: QueryDecisionFactor[]) {
  return { decision_explanation: { cause, factors } };
}

const policy: MatchedRoutingPolicy = {
  policy_id: 'p-1',
  policy_name: 'Payroll guard',
  action: 'AUTO_REJECT',
  reason: ' out-of-band change ',
  source: 'POLICY',
};

function decision(kind: ReviewDecisionDetail['decision']): ReviewDecisionDetail {
  return {
    id: `d-${kind}`,
    reviewer: { id: 'u-9', email: 'rita@example.com', display_name: 'Rita Reviewer' },
    decision: kind,
    comment: 'secret comment',
    stage: 1,
    decided_at: '2026-05-01T10:00:00Z',
  } as ReviewDecisionDetail;
}

const finding = { rule_id: 'select_star', severity: 'BLOCK' } as SqlReviewFinding;

describe('deriveQueryOutcome — rejected', () => {
  it('names the reviewer rejection even when a cause is stored', () => {
    const outcome = deriveQueryOutcome(
      query('REJECTED', {
        ...because('ROUTING_POLICY_REJECTED'),
        matched_policy: policy,
        review_decisions: [decision('APPROVED'), decision('REJECTED')],
      }),
    );
    expect(outcome).toEqual({
      tone: 'REJECTED',
      headline: { key: 'reviewer_rejected', args: {} },
      reason: null,
      factors: [],
    });
  });

  it('quotes the policy and its trimmed reason', () => {
    expect(
      deriveQueryOutcome(
        query('REJECTED', { ...because('ROUTING_POLICY_REJECTED'), matched_policy: policy }),
      ),
    ).toMatchObject({
      headline: { key: 'policy_rejected_named', args: { policy: 'Payroll guard' } },
      reason: 'out-of-band change',
    });
  });

  it('keeps the reason of a deleted policy but not a name', () => {
    expect(
      deriveQueryOutcome(
        query('REJECTED', {
          ...because('ROUTING_POLICY_REJECTED'),
          matched_policy: { ...policy, policy_name: null },
        }),
      ),
    ).toMatchObject({
      headline: { cause: 'ROUTING_POLICY_REJECTED' },
      reason: 'out-of-band change',
    });
  });

  it('has no reason line for a blank one', () => {
    expect(
      deriveQueryOutcome(
        query('REJECTED', {
          ...because('ROUTING_POLICY_REJECTED'),
          matched_policy: { ...policy, reason: '  ' },
        }),
      )?.reason,
    ).toBeNull();
  });

  it.each(['DECISION_HOOK_REJECTED', 'BYTES_SCANNED_CAP_REJECTED', 'DATA_BUDGET_REJECTED'] as const)(
    'explains %s with its own sentence',
    (cause) => {
      expect(deriveQueryOutcome(query('REJECTED', because(cause)))).toMatchObject({
        tone: 'REJECTED',
        headline: { cause },
      });
    },
  );

  it('falls back to "rejected automatically" without an explanation', () => {
    expect(deriveQueryOutcome(query('REJECTED'))?.headline).toEqual({
      key: 'rejected_automatically',
      args: {},
    });
  });

  it.each([
    'REVIEW_PLAN_REQUIRES_REVIEW',
    'ROUTING_POLICY_REQUIRED_REVIEW',
    'DECISION_HOOK_REQUIRED_REVIEW',
    'AI_ANALYSIS_FAILED',
  ] as const)('claims nothing when an external ticket ended a review (%s)', (cause) => {
    expect(deriveQueryOutcome(query('REJECTED', because(cause)))).toBeNull();
  });
});

describe('deriveQueryOutcome — timed out', () => {
  it('quotes the approval window', () => {
    expect(deriveQueryOutcome(query('TIMED_OUT'))).toMatchObject({
      tone: 'TIMED_OUT',
      headline: { key: 'timed_out_hours', args: { hours: 24 } },
    });
  });

  it('quotes no hours when the datasource has no plan (#1517)', () => {
    expect(
      deriveQueryOutcome(
        query('TIMED_OUT', { review_plan_name: null, approval_timeout_hours: null }),
      )?.headline,
    ).toEqual({ key: 'timed_out', args: {} });
  });

  it('treats an omitted window like a null one', () => {
    const q = query('TIMED_OUT');
    delete (q as Partial<QueryDetail>).approval_timeout_hours;
    expect(deriveQueryOutcome(q)?.headline).toEqual({ key: 'timed_out', args: {} });
  });
});

describe('deriveQueryOutcome — in review', () => {
  it('names the review plan when the plan is the reason', () => {
    expect(
      deriveQueryOutcome(query('PENDING_REVIEW', because('REVIEW_PLAN_REQUIRES_REVIEW'))),
    ).toEqual({
      tone: 'PENDING_REVIEW',
      headline: { key: 'plan_requires_review_named', args: { plan: 'Prod plan' } },
      reason: null,
      factors: [],
    });
  });

  it.each(['PRE_APPROVAL_WITHHELD', 'PRE_APPROVAL_NOT_COVERING'] as const)(
    'still names the plan beside %s, which does not stand in for it',
    (factor) => {
      expect(
        deriveQueryOutcome(query('PENDING_REVIEW', because('REVIEW_PLAN_REQUIRES_REVIEW', factor)))
          ?.headline,
      ).toEqual({ key: 'plan_requires_review_named', args: { plan: 'Prod plan' } });
    },
  );

  it.each([
    'SQL_REVIEW_BLOCK',
    'BYTES_ESTIMATE_MISSING',
    'DATA_BUDGET_EXHAUSTED',
    'DECISION_HOOK_FAILED',
    'NO_REVIEW_PLAN',
  ] as const)('does not claim the plan requires approval beside %s', (factor) => {
    const outcome = deriveQueryOutcome(
      query('PENDING_REVIEW', because('REVIEW_PLAN_REQUIRES_REVIEW', factor)),
    );
    expect(outcome?.headline).toEqual({ cause: 'REVIEW_PLAN_REQUIRES_REVIEW' });
    expect(outcome?.factors).toEqual([{ factor }]);
  });

  it('uses the plain sentence when the plan has no name to quote', () => {
    expect(
      deriveQueryOutcome(
        query('PENDING_REVIEW', {
          ...because('REVIEW_PLAN_REQUIRES_REVIEW'),
          review_plan_name: null,
        }),
      )?.headline,
    ).toEqual({ cause: 'REVIEW_PLAN_REQUIRES_REVIEW' });
  });

  it('names the policy that requires review', () => {
    expect(
      deriveQueryOutcome(
        query('PENDING_REVIEW', {
          ...because('ROUTING_POLICY_REQUIRED_REVIEW'),
          matched_policy: { ...policy, action: 'ESCALATE' },
        }),
      )?.headline,
    ).toEqual({ key: 'policy_required_review_named', args: { policy: 'Payroll guard' } });
  });

  it('says an approving policy was held back, not that it required review', () => {
    const over = because('ROUTING_POLICY_REQUIRED_REVIEW', 'SQL_REVIEW_BLOCK');
    expect(
      deriveQueryOutcome(
        query('PENDING_REVIEW', {
          ...over,
          matched_policy: { ...policy, action: 'AUTO_APPROVE' },
        }),
      )?.headline,
    ).toEqual({ key: 'policy_held_back_named', args: { policy: 'Payroll guard' } });
    expect(deriveQueryOutcome(query('PENDING_REVIEW', over))?.headline).toEqual({
      key: 'policy_held_back',
      args: {},
    });
  });

  it.each(['DECISION_HOOK_REQUIRED_REVIEW', 'AI_ANALYSIS_FAILED'] as const)(
    'explains %s with its own sentence',
    (cause) => {
      expect(deriveQueryOutcome(query('PENDING_REVIEW', because(cause)))?.headline).toEqual({
        cause,
      });
    },
  );

  it('keeps every factor in order and links the two that have somewhere to go', () => {
    expect(
      deriveQueryOutcome(
        query('PENDING_REVIEW', {
          ...because('REVIEW_PLAN_REQUIRES_REVIEW', ...QUERY_DECISION_FACTORS),
          sql_review_findings: [finding],
        }),
      )?.factors,
    ).toEqual([
      { factor: 'SQL_REVIEW_BLOCK', link: 'sql_review' },
      { factor: 'BYTES_ESTIMATE_MISSING' },
      { factor: 'DATA_BUDGET_EXHAUSTED' },
      { factor: 'DECISION_HOOK_FAILED' },
      { factor: 'PRE_APPROVAL_WITHHELD' },
      { factor: 'PRE_APPROVAL_NOT_COVERING', link: 'my_access' },
      { factor: 'NO_REVIEW_PLAN' },
    ]);
  });

  it('says nothing without an explanation', () => {
    expect(deriveQueryOutcome(query('PENDING_REVIEW'))).toBeNull();
    expect(deriveQueryOutcome(query('PENDING_REVIEW', { decision_explanation: null }))).toBeNull();
  });
});

describe.each(['APPROVED', 'EXECUTED', 'FAILED'] as const)('deriveQueryOutcome — %s', (status) => {
  it.each(['GRANT_PRE_APPROVED', 'REVIEW_PLAN_APPROVED'] as const)(
    'says how it was approved for %s, in the approved tone',
    (cause) => {
      expect(deriveQueryOutcome(query(status, because(cause)))).toMatchObject({
        tone: 'APPROVED',
        headline: { cause },
      });
    },
  );

  it('names the approving policy', () => {
    expect(
      deriveQueryOutcome(
        query(status, { ...because('ROUTING_POLICY_APPROVED'), matched_policy: policy }),
      )?.headline,
    ).toEqual({ key: 'policy_approved_named', args: { policy: 'Payroll guard' } });
  });

  it('says a reviewer approved it, whatever sent it to review', () => {
    const over = { review_decisions: [decision('APPROVED')] };
    const expected = { key: 'reviewer_approved', args: {} };
    expect(deriveQueryOutcome(query(status, over))?.headline).toEqual(expected);
    const outcome = deriveQueryOutcome(
      query(status, { ...over, ...because('AI_ANALYSIS_FAILED', 'NO_REVIEW_PLAN') }),
    );
    expect(outcome?.headline).toEqual(expected);
    expect(outcome?.factors).toEqual([]);
  });

  it('says nothing about an unexplained approval', () => {
    expect(deriveQueryOutcome(query(status))).toBeNull();
    const q = query(status);
    delete (q as Partial<QueryDetail>).review_decisions;
    expect(deriveQueryOutcome(q)).toBeNull();
  });
});

describe('deriveQueryOutcome — what it never does', () => {
  it.each(['PENDING_AI', 'CANCELLED'] as const)('says nothing for %s', (status) => {
    expect(
      deriveQueryOutcome(query(status, because('REVIEW_PLAN_REQUIRES_REVIEW'))),
    ).toBeNull();
  });

  it('does not present a decision hook as a routing policy', () => {
    const outcome = deriveQueryOutcome(
      query('REJECTED', {
        ...because('ROUTING_POLICY_REJECTED'),
        matched_policy: { ...policy, source: 'DECISION_HOOK' },
      }),
    );
    expect(outcome).toMatchObject({
      headline: { cause: 'ROUTING_POLICY_REJECTED' },
      reason: null,
    });
  });

  it('carries no reviewer, approver or hook identity for any status and cause', () => {
    const statuses: QueryStatus[] = [
      'PENDING_REVIEW',
      'APPROVED',
      'EXECUTED',
      'FAILED',
      'REJECTED',
      'TIMED_OUT',
    ];
    const recorded = [[], [decision('APPROVED'), decision('REJECTED')]];
    for (const review_decisions of recorded) {
      for (const status of statuses) {
        for (const cause of QUERY_DECISION_CAUSES) {
          const outcome = deriveQueryOutcome(
            query(status, {
              ...because(cause, ...QUERY_DECISION_FACTORS),
              matched_policy: policy,
              review_decisions,
              approved_by_grant: {
                grant_id: 'g-1',
                approver_email: 'gina@example.com',
              } as QueryDetail['approved_by_grant'],
              decision_hook: {
                decision_hook_id: 'h-1',
                decision_hook_name: 'OPA gate',
                reason: 'hook reason',
              } as QueryDetail['decision_hook'],
            }),
          );
          expect(JSON.stringify(outcome)).not.toMatch(
            /rita|reviewer@|gina|example\.com|OPA|hook reason|secret comment|g-1|p-1/i,
          );
        }
      }
    }
  });
});
