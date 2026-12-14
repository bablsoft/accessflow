import type { TFunction } from 'i18next';
import { describe, expect, it } from 'vitest';
import { buildTimelineStages } from './buildTimelineStages';
import type {
  AiAnalysisDetail,
  QueryDetail,
  QueryStatus,
  ReviewDecisionDetail,
  ReviewDecisionType,
} from '@/types/api';

// Echoes the key plus its interpolation, so tests assert the shape without pinning English copy.
const t = ((key: string, options?: Record<string, unknown>) =>
  options
    ? `${key}:${Object.entries(options).map(([k, v]) => `${k}=${String(v)}`).join(',')}`
    : key) as unknown as TFunction;

function reviewer(id: string, displayName: string | null, email: string) {
  return { id, email, display_name: displayName as string };
}

function decision(
  reviewerOverride: ReturnType<typeof reviewer>,
  d: ReviewDecisionType,
  decidedAt = '2026-05-01T10:00:00Z',
): ReviewDecisionDetail {
  return {
    id: `dec-${reviewerOverride.id}-${d}`,
    reviewer: reviewerOverride,
    decision: d,
    comment: null,
    stage: 1,
    decided_at: decidedAt,
  };
}

function makeQuery(overrides: Partial<QueryDetail>): QueryDetail {
  return {
    id: 'q1',
    datasource: { id: 'ds1', name: 'Prod PG' },
    db_type: 'POSTGRESQL',
    submitted_by: { id: 'u1', email: 'sub@example.com', display_name: 'Sub' },
    sql_text: 'SELECT 1',
    query_type: 'SELECT',
    status: 'PENDING_AI' as QueryStatus,
    justification: '',
    ai_analysis: null,
    cost_estimate: null,
    rows_affected: null,
    duration_ms: null,
    error_message: null,
    previous_run_id: null,
    review_plan_name: null,
    approval_timeout_hours: null,
    matched_policy: null,
    approved_by_grant: null,
    review_decisions: [],
    linked_tickets: [],
    scheduled_for: null,
    recurrence_rule: null,
    recurrence_until: null,
    recurrence_next_run_at: null,
    recurrence_halted_reason: null,
    recurring_parent_id: null,
    created_at: '2026-05-01T09:00:00Z',
    updated_at: '2026-05-01T09:00:00Z',
    ...overrides,
  };
}

describe('buildTimelineStages — reviewer names on the Human review stage', () => {
  it('shows a single approver display name on an APPROVED query', () => {
    const alice = reviewer('r1', 'Alice', 'alice@example.com');
    const q = makeQuery({
      status: 'APPROVED',
      review_decisions: [decision(alice, 'APPROVED')],
    });
    const stages = buildTimelineStages(q, false, t);
    const review = stages.find((s) => s.label === 'queries.detail.timeline_review_label');
    expect(review).toBeDefined();
    expect(review!.who).toBe('queries.detail.timeline_approvals_count:count=1');
    expect(review!.approvers!.map((a) => a.name)).toEqual(['Alice']);
    expect(review!.done).toBe(true);
  });

  it('lists every approver on an EXECUTED query, in decision order', () => {
    const alice = reviewer('r1', 'Alice', 'alice@example.com');
    const bob = reviewer('r2', 'Bob', 'bob@example.com');
    const q = makeQuery({
      status: 'EXECUTED',
      duration_ms: 50,
      review_decisions: [
        decision(alice, 'APPROVED', '2026-05-01T10:00:00Z'),
        decision(bob, 'APPROVED', '2026-05-01T10:05:00Z'),
      ],
    });
    const stages = buildTimelineStages(q, false, t);
    const review = stages.find((s) => s.label === 'queries.detail.timeline_review_label');
    expect(review!.who).toBe('queries.detail.timeline_approvals_count:count=2');
    expect(review!.approvers!.map((a) => a.name)).toEqual(['Alice', 'Bob']);
  });

  it('falls back to email when approver has no display name', () => {
    const carol = reviewer('r3', null, 'carol@example.com');
    const q = makeQuery({
      status: 'APPROVED',
      review_decisions: [decision(carol, 'APPROVED')],
    });
    const stages = buildTimelineStages(q, false, t);
    const review = stages.find((s) => s.label === 'queries.detail.timeline_review_label');
    expect(review!.approvers![0]!.name).toBe('carol@example.com');
  });

  it('still shows the rejecter name on a REJECTED query (regression guard)', () => {
    const dave = reviewer('r4', 'Dave', 'dave@example.com');
    const q = makeQuery({
      status: 'REJECTED',
      review_decisions: [{ ...decision(dave, 'REJECTED'), comment: 'No way' }],
    });
    const stages = buildTimelineStages(q, false, t);
    const rejected = stages.find((s) => s.label === 'queries.detail.timeline_rejected_label');
    expect(rejected).toBeDefined();
    expect(rejected!.who).toBe('Dave');
    expect(rejected!.detail).toBe('"No way"');
    // A lone rejection is the stage's own line; repeating it as a row would be noise.
    expect(rejected!.approvers).toEqual([]);
  });

  it('emits "awaiting reviewer" on PENDING_REVIEW with no decisions', () => {
    const q = makeQuery({ status: 'PENDING_REVIEW' });
    const stages = buildTimelineStages(q, false, t);
    const review = stages.find((s) => s.label === 'queries.detail.timeline_review_label');
    expect(review!.who).toBe('queries.detail.timeline_awaiting_reviewer');
    expect(review!.approvers).toEqual([]);
    expect(review!.active).toBe(true);
  });

  it('emits — on TIMED_OUT (done, but no approvers)', () => {
    const q = makeQuery({ status: 'TIMED_OUT' });
    const stages = buildTimelineStages(q, false, t);
    const timed = stages.find((s) => s.label === 'queries.detail.timeline_timed_out');
    expect(timed!.who).toBe('—');
    expect(timed!.rejected).toBe(true);
  });
});

describe('buildTimelineStages — Scheduled run stage', () => {
  it('emits a Scheduled run stage between Human review and Execute on an APPROVED scheduled query', () => {
    const q = makeQuery({
      status: 'APPROVED',
      scheduled_for: '2026-05-30T14:00:00Z',
      review_decisions: [
        decision(reviewer('r1', 'Alice', 'alice@example.com'), 'APPROVED'),
      ],
    });
    const stages = buildTimelineStages(q, false, t);
    const labels = stages.map((s) => s.label);
    const reviewIdx = labels.indexOf('queries.detail.timeline_review_label');
    const scheduledIdx = labels.indexOf('queries.detail.timeline_scheduled_label');
    const executeIdx = labels.indexOf('queries.detail.timeline_execute_label');
    expect(scheduledIdx).toBeGreaterThan(-1);
    expect(scheduledIdx).toBeGreaterThan(reviewIdx);
    expect(scheduledIdx).toBeLessThan(executeIdx);
    const scheduled = stages[scheduledIdx]!;
    expect(scheduled.active).toBe(true);
    expect(scheduled.done).toBe(false);
  });

  it('emits no Scheduled run stage on a REJECTED scheduled query', () => {
    const q = makeQuery({
      status: 'REJECTED',
      scheduled_for: '2026-05-30T14:00:00Z',
      review_decisions: [decision(reviewer('r1', 'Dave', 'd@e.com'), 'REJECTED')],
    });
    const stages = buildTimelineStages(q, false, t);
    expect(stages.find((s) => s.label === 'queries.detail.timeline_scheduled_label'))
      .toBeUndefined();
  });

  it('emits no Scheduled run stage on a TIMED_OUT scheduled query', () => {
    const q = makeQuery({
      status: 'TIMED_OUT',
      scheduled_for: '2026-05-30T14:00:00Z',
    });
    const stages = buildTimelineStages(q, false, t);
    expect(stages.find((s) => s.label === 'queries.detail.timeline_scheduled_label'))
      .toBeUndefined();
  });

  it('marks the Scheduled run stage as cancelled on a CANCELLED scheduled query', () => {
    const q = makeQuery({
      status: 'CANCELLED',
      scheduled_for: '2026-05-30T14:00:00Z',
    });
    const stages = buildTimelineStages(q, false, t);
    const scheduled = stages.find(
      (s) => s.label === 'queries.detail.timeline_scheduled_label',
    );
    expect(scheduled!.cancelled).toBe(true);
    expect(scheduled!.done).toBe(false);
    expect(scheduled!.active).toBe(false);
  });

  it('marks the Scheduled run stage as done on an EXECUTED scheduled query', () => {
    const q = makeQuery({
      status: 'EXECUTED',
      scheduled_for: '2026-05-30T14:00:00Z',
      duration_ms: 12,
      review_decisions: [
        decision(reviewer('r1', 'Alice', 'alice@example.com'), 'APPROVED'),
      ],
    });
    const stages = buildTimelineStages(q, false, t);
    const scheduled = stages.find(
      (s) => s.label === 'queries.detail.timeline_scheduled_label',
    );
    expect(scheduled!.done).toBe(true);
  });

  it('marks the Scheduled run stage as failed on a FAILED scheduled query', () => {
    const q = makeQuery({
      status: 'FAILED',
      scheduled_for: '2026-05-30T14:00:00Z',
    });
    const stages = buildTimelineStages(q, false, t);
    const scheduled = stages.find(
      (s) => s.label === 'queries.detail.timeline_scheduled_label',
    );
    expect(scheduled!.failed).toBe(true);
  });
});

describe('buildTimelineStages — execution failure detail (AF-408)', () => {
  it('surfaces error_message as the detail of the Execution failed stage', () => {
    const q = makeQuery({
      status: 'FAILED',
      error_message:
        'ERROR: invalid input value for enum query_status: "PENDING"',
    });
    const stages = buildTimelineStages(q, false, t);
    const exec = stages.find((s) => s.label === 'queries.detail.timeline_execution_failed_label');
    expect(exec).toBeDefined();
    expect(exec!.failed).toBe(true);
    expect(exec!.detail).toBe(
      'ERROR: invalid input value for enum query_status: "PENDING"',
    );
  });

  it('leaves the Execution failed stage detail null when no error_message', () => {
    const q = makeQuery({ status: 'FAILED', error_message: null });
    const stages = buildTimelineStages(q, false, t);
    const exec = stages.find((s) => s.label === 'queries.detail.timeline_execution_failed_label');
    expect(exec!.detail).toBeNull();
  });
});

describe('buildTimelineStages — AI skipped path', () => {
  it('renders a skipped AI stage when aiSkipped=true', () => {
    const q = makeQuery({ status: 'PENDING_REVIEW' });
    const stages = buildTimelineStages(q, true, t);
    const ai = stages.find((s) => s.label === 'queries.detail.timeline_ai_skipped_label');
    expect(ai).toBeDefined();
    expect(ai!.skipped).toBe(true);
  });

  it('renders the regular AI stage when aiSkipped=false and ai_analysis is null', () => {
    const q = makeQuery({ status: 'PENDING_AI' });
    const stages = buildTimelineStages(q, false, t);
    const ai = stages.find((s) => s.label === 'queries.detail.timeline_ai_label');
    expect(ai).toBeDefined();
    expect(ai!.who).toBe('queries.detail.timeline_ai_pending_who');
    expect(ai!.detail).toBe('queries.detail.timeline_ai_analyzing');
    expect(ai!.active).toBe(true);
  });
});

describe('buildTimelineStages — execute stage', () => {
  it('shows rows + duration detail on an EXECUTED query', () => {
    const q = makeQuery({
      status: 'EXECUTED',
      duration_ms: 42,
      rows_affected: 7,
    });
    const stages = buildTimelineStages(q, false, t);
    const exec = stages.find((s) => s.label === 'queries.detail.timeline_execute_label');
    expect(exec!.done).toBe(true);
    expect(exec!.who).toBe('queries.detail.timeline_execute_who:datasource=Prod PG');
    expect(exec!.detail).toBe('queries.detail.timeline_execute_detail:rows=7,duration=42');
  });
});

describe('buildTimelineStages — recurring series stage (#627)', () => {
  const recurringBase = {
    status: 'APPROVED' as const,
    recurrence_rule: 'PT6H',
    recurrence_until: '2026-09-01T00:00:00Z',
  };

  it('replaces the Execute stage with an active Recurring stage carrying the next run', () => {
    const q = makeQuery({
      ...recurringBase,
      recurrence_next_run_at: '2026-08-11T18:00:00Z',
    });
    const stages = buildTimelineStages(q, false, t);
    expect(stages.find((s) => s.label === 'queries.detail.timeline_execute_label')).toBeUndefined();
    const recurring = stages.find(
      (s) => s.label === 'queries.detail.timeline_recurring_label',
    );
    expect(recurring).toBeDefined();
    expect(recurring!.active).toBe(true);
    expect(recurring!.done).toBe(false);
    expect(recurring!.who).toBe('PT6H');
    expect(recurring!.detail).toContain('queries.detail.timeline_recurring_next_prefix');
  });

  it('marks the stage done once the series completed (cursor cleared, no halt reason)', () => {
    const q = makeQuery({ ...recurringBase, recurrence_next_run_at: null });
    const stages = buildTimelineStages(q, false, t);
    const recurring = stages.find(
      (s) => s.label === 'queries.detail.timeline_recurring_completed_label',
    );
    expect(recurring).toBeDefined();
    expect(recurring!.done).toBe(true);
    expect(recurring!.active).toBe(false);
  });

  it('marks the stage failed with the halt reason when the series was halted', () => {
    const q = makeQuery({
      ...recurringBase,
      recurrence_next_run_at: null,
      recurrence_halted_reason: 'permission revoked',
    });
    const stages = buildTimelineStages(q, false, t);
    const recurring = stages.find(
      (s) => s.label === 'queries.detail.timeline_recurring_halted_label',
    );
    expect(recurring).toBeDefined();
    expect(recurring!.failed).toBe(true);
    expect(recurring!.detail).toBe('permission revoked');
  });

  it('marks the stage cancelled when the series was cancelled', () => {
    const q = makeQuery({
      ...recurringBase,
      status: 'CANCELLED',
      recurrence_next_run_at: null,
    });
    const stages = buildTimelineStages(q, false, t);
    const recurring = stages.find(
      (s) => s.label === 'queries.detail.timeline_recurring_label',
    );
    expect(recurring).toBeDefined();
    expect(recurring!.cancelled).toBe(true);
    expect(recurring!.done).toBe(false);
  });
});

describe('buildTimelineStages — delegated decisions (#622)', () => {
  it('attributes an own-authority decision to the reviewer alone', () => {
    const alice = reviewer('r1', 'Alice', 'alice@example.com');
    const q = makeQuery({
      status: 'APPROVED',
      review_decisions: [decision(alice, 'APPROVED')],
    });

    const review = buildTimelineStages(q, false, t).find((s) => s.label === 'queries.detail.timeline_review_label');

    expect(review!.approvers![0]!.name).toBe('Alice');
  });

  it('names both parties when a decision was taken under a delegation', () => {
    const bob = reviewer('r2', 'Bob', 'bob@example.com');
    const q = makeQuery({
      status: 'APPROVED',
      review_decisions: [
        {
          ...decision(bob, 'APPROVED'),
          on_behalf_of: reviewer('r1', 'Alice', 'alice@example.com'),
        },
      ],
    });

    const review = buildTimelineStages(q, false, t).find((s) => s.label === 'queries.detail.timeline_review_label');

    // Routed through t() so all seven locales render it — never a hardcoded English string.
    expect(review!.approvers![0]!.name).toBe(
      'queries.detail.timeline_on_behalf_of:actor=Bob,delegator=Alice',
    );
  });

  it('names both parties on a rejection too', () => {
    const bob = reviewer('r2', 'Bob', 'bob@example.com');
    const q = makeQuery({
      status: 'REJECTED',
      review_decisions: [
        {
          ...decision(bob, 'REJECTED'),
          on_behalf_of: reviewer('r1', 'Alice', 'alice@example.com'),
        },
      ],
    });

    const review = buildTimelineStages(q, false, t).find((s) => s.label === 'queries.detail.timeline_rejected_label');

    expect(review!.who).toBe('queries.detail.timeline_on_behalf_of:actor=Bob,delegator=Alice');
  });

  it('falls back to the delegator email when they have no display name', () => {
    const bob = reviewer('r2', 'Bob', 'bob@example.com');
    const q = makeQuery({
      status: 'APPROVED',
      review_decisions: [
        {
          ...decision(bob, 'APPROVED'),
          on_behalf_of: reviewer('r1', null, 'alice@example.com'),
        },
      ],
    });

    const review = buildTimelineStages(q, false, t).find((s) => s.label === 'queries.detail.timeline_review_label');

    expect(review!.approvers![0]!.name).toContain('delegator=alice@example.com');
  });
});

describe('buildTimelineStages — incremental approvals while in review (#1312)', () => {
  const find = (q: QueryDetail) =>
    buildTimelineStages(q, false, t).find(
      (s) => s.label === 'queries.detail.timeline_review_label',
    )!;

  it('lists the decided approver with role next to the rules still pending', () => {
    const alice = { ...reviewer('r1', 'Alice', 'alice@example.com'), role: 'REVIEWER' };
    const review = find(
      makeQuery({
        status: 'PENDING_REVIEW',
        review_decisions: [decision(alice, 'APPROVED')],
        review_progress: {
          current_stage: 1,
          required_approvals: 2,
          stages: [
            {
              stage: 1,
              approvals_granted: 1,
              state: 'CURRENT',
              pending_approvers: [
                { user: { ...reviewer('r2', 'Bob', 'bob@example.com'), role: 'ADMIN' } },
                { role: 'dba-team' },
              ],
            },
          ],
        },
      }),
    );

    expect(review.who).toBe('queries.detail.timeline_approvals_progress:granted=1,required=2');
    expect(review.active).toBe(true);
    expect(review.approvers).toEqual([
      {
        key: 'dec-r1-APPROVED',
        name: 'Alice',
        role: 'enums.role.REVIEWER:defaultValue=REVIEWER',
        status: 'enums.decision_type.APPROVED',
        tone: 'approved',
        time: '2026-05-01T10:00:00Z',
        comment: null,
      },
      {
        key: 'pending-1-0',
        name: 'Bob',
        role: 'enums.role.ADMIN:defaultValue=ADMIN',
        status: 'queries.detail.timeline_approver_pending',
        tone: 'pending',
      },
      {
        key: 'pending-1-1',
        name: 'queries.detail.timeline_any_role:role=enums.role.dba-team:defaultValue=dba-team',
        role: null,
        status: 'queries.detail.timeline_approver_pending',
        tone: 'pending',
      },
    ]);
  });

  it('reports the stage position and marks later stages as not yet open', () => {
    const review = find(
      makeQuery({
        status: 'PENDING_REVIEW',
        review_decisions: [decision(reviewer('r1', 'Alice', 'alice@example.com'), 'APPROVED')],
        review_progress: {
          current_stage: 20,
          required_approvals: 1,
          stages: [
            { stage: 10, approvals_granted: 1, state: 'COMPLETED', pending_approvers: [] },
            { stage: 20, approvals_granted: 0, state: 'CURRENT', pending_approvers: [{ role: 'ADMIN' }] },
            {
              stage: 30,
              approvals_granted: 0,
              state: 'UPCOMING',
              pending_approvers: [{ user: reviewer('r9', null, 'zed@example.com') }, {}],
            },
          ],
        },
      }),
    );

    expect(review.who).toBe(
      'queries.detail.timeline_stage_progress:granted=0,required=1,stage=2,total=3',
    );
    const rows = review.approvers!;
    // The empty rule ({}) names nobody and is dropped rather than rendered as "Any ".
    expect(rows.map((a) => a.status)).toEqual([
      'enums.decision_type.APPROVED',
      'queries.detail.timeline_approver_pending',
      'queries.detail.timeline_approver_upcoming:stage=3',
    ]);
    expect(rows[0]!.role).toBeNull();
    expect(rows[2]!.name).toBe('zed@example.com');
    expect(rows[2]!.key).toBe('pending-30-0');
  });

  it('marks a changes-requested and a rejected decision with their own tone', () => {
    const alice = reviewer('r1', 'Alice', 'alice@example.com');
    const bob = reviewer('r2', 'Bob', 'bob@example.com');
    const pending = find(
      makeQuery({
        status: 'PENDING_REVIEW',
        review_decisions: [decision(alice, 'REQUESTED_CHANGES')],
      }),
    );
    expect(pending.who).toBe('queries.detail.timeline_awaiting_reviewer');
    expect(pending.approvers![0]!.tone).toBe('changes');

    const rejected = buildTimelineStages(
      makeQuery({
        status: 'REJECTED',
        review_decisions: [decision(alice, 'APPROVED'), decision(bob, 'REJECTED')],
      }),
      false,
      t,
    ).find((s) => s.label === 'queries.detail.timeline_rejected_label')!;
    expect(rejected.approvers!.map((a) => a.tone)).toEqual(['approved', 'rejected']);
  });

  it('carries each comment on its row, but not the rejection the stage already quotes (#1367)', () => {
    const alice = reviewer('r1', 'Alice', 'alice@example.com');
    const bob = reviewer('r2', 'Bob', 'bob@example.com');
    const rejected = buildTimelineStages(
      makeQuery({
        status: 'REJECTED',
        review_decisions: [
          { ...decision(alice, 'APPROVED'), comment: 'fine by me' },
          { ...decision(bob, 'REJECTED'), comment: 'too broad' },
        ],
      }),
      false,
      t,
    ).find((s) => s.label === 'queries.detail.timeline_rejected_label')!;
    expect(rejected.detail).toBe('"too broad"');
    expect(rejected.approvers!.map((a) => a.comment)).toEqual(['fine by me', null]);
    expect(rejected.approvers!.map((a) => a.time)).toEqual([
      '2026-05-01T10:00:00Z',
      '2026-05-01T10:00:00Z',
    ]);
  });

  it('keeps a lone approval on a query rejected without a rejection row', () => {
    const rejected = buildTimelineStages(
      makeQuery({
        status: 'REJECTED',
        review_decisions: [decision(reviewer('r1', 'Alice', 'alice@example.com'), 'APPROVED')],
      }),
      false,
      t,
    ).find((s) => s.label === 'queries.detail.timeline_rejected_label')!;
    expect(rejected.who).toBe('—');
    expect(rejected.approvers!.map((a) => a.name)).toEqual(['Alice']);
  });

  it('shows what was decided, never a pending row, once the query left review', () => {
    const alice = reviewer('r1', 'Alice', 'alice@example.com');
    const failed = find(makeQuery({ status: 'FAILED', review_decisions: [decision(alice, 'APPROVED')] }));
    expect(failed.who).toBe('queries.detail.timeline_approvals_count:count=1');
    expect(failed.approvers!.map((a) => a.tone)).toEqual(['approved']);

    const cancelled = find(makeQuery({ status: 'CANCELLED' }));
    expect(cancelled.who).toBe('queries.detail.timeline_awaiting_reviewer');
    expect(cancelled.approvers).toEqual([]);
  });

  it('drops the stage position when a multi-stage plan reports no current stage', () => {
    const review = find(
      makeQuery({
        status: 'PENDING_REVIEW',
        review_progress: {
          current_stage: 9,
          required_approvals: 1,
          stages: [
            { stage: 1, approvals_granted: 1, state: 'COMPLETED', pending_approvers: [] },
            { stage: 2, approvals_granted: 1, state: 'COMPLETED', pending_approvers: [] },
          ],
        },
      }),
    );
    expect(review.who).toBe('queries.detail.timeline_approvals_progress:granted=0,required=1');
  });

  it('falls back to "awaiting reviewer" for progress without stages or a stale current stage', () => {
    expect(
      find(
        makeQuery({
          status: 'PENDING_REVIEW',
          review_progress: { current_stage: 1, required_approvals: 1, stages: [] },
        }),
      ).who,
    ).toBe('queries.detail.timeline_awaiting_reviewer');
    expect(
      find(
        makeQuery({
          status: 'PENDING_REVIEW',
          review_progress: {
            current_stage: 9,
            required_approvals: 2,
            stages: [
              { stage: 1, approvals_granted: 2, state: 'COMPLETED', pending_approvers: [] },
            ],
          },
        }),
      ).who,
    ).toBe('queries.detail.timeline_approvals_progress:granted=0,required=2');
  });
});

describe('buildTimelineStages — every label is a locale key (#1369)', () => {
  const analysis = (overrides: Partial<AiAnalysisDetail>): AiAnalysisDetail => ({
    id: 'ai-1',
    risk_level: 'LOW',
    risk_score: 0,
    summary: '',
    issues: [],
    optimizations: [],
    missing_indexes_detected: false,
    affects_row_estimate: null,
    ai_provider: 'OPENAI',
    ai_model: 'gpt-4o',
    prompt_tokens: 0,
    completion_tokens: 0,
    failed: false,
    error_message: null,
    ...overrides,
  });

  it('labels the first stage through the submitted key', () => {
    const stages = buildTimelineStages(makeQuery({ status: 'PENDING_AI' }), false, t);
    expect(stages[0]!.label).toBe('queries.detail.timeline_submitted_label');
  });

  it('renders the risk line from the translated risk level and the score', () => {
    const q = makeQuery({
      status: 'PENDING_REVIEW',
      ai_analysis: analysis({
        ai_provider: 'ANTHROPIC',
        ai_model: 'claude',
        risk_level: 'HIGH',
        risk_score: 72,
      }),
    });
    const ai = buildTimelineStages(q, false, t).find(
      (s) => s.label === 'queries.detail.timeline_ai_label',
    );
    expect(ai!.who).toBe('enums.ai_provider.ANTHROPIC / claude');
    expect(ai!.detail).toBe(
      'queries.detail.timeline_ai_risk:level=enums.risk_level.HIGH,score=72',
    );
    expect(ai!.riskLevel).toBe('HIGH');
  });

  it('labels a failed analysis and falls back to the failed key without an error message', () => {
    const failed = (errorMessage: string | null) =>
      makeQuery({
        status: 'PENDING_REVIEW',
        ai_analysis: analysis({ failed: true, error_message: errorMessage }),
      });
    const withoutMessage = buildTimelineStages(failed(null), false, t).find(
      (s) => s.label === 'queries.detail.timeline_ai_failed_label',
    );
    expect(withoutMessage!.failed).toBe(true);
    expect(withoutMessage!.detail).toBe('queries.detail.timeline_ai_failed_detail');
    expect(withoutMessage!.riskLevel).toBeNull();

    const withMessage = buildTimelineStages(failed('provider unavailable'), false, t).find(
      (s) => s.label === 'queries.detail.timeline_ai_failed_label',
    );
    expect(withMessage!.detail).toBe('provider unavailable');
  });

  it('labels the last stage Cancelled on a cancelled query', () => {
    const stages = buildTimelineStages(makeQuery({ status: 'CANCELLED' }), false, t);
    const last = stages[stages.length - 1]!;
    expect(last.label).toBe('queries.detail.timeline_cancelled_label');
    expect(last.cancelled).toBe(true);
    expect(last.who).toBe('—');
  });
});
