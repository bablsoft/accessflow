import { describe, expect, it } from 'vitest';
import type { TFunction } from 'i18next';
import { buildGroupTimelineStages } from './buildGroupTimelineStages';
import type { GroupReviewDecision, RequestGroup, ReviewProgress } from '@/types/api';

// Echoes the key plus its interpolation, so tests assert the shape without pinning English copy.
const t = ((key: string, options?: Record<string, unknown>) =>
  options
    ? `${key}:${Object.entries(options)
        .map(([k, v]) => `${k}=${String(v)}`)
        .join(',')}`
    : key) as unknown as TFunction;

function decision(
  id: string,
  d: GroupReviewDecision['decision'],
  overrides: Partial<GroupReviewDecision> = {},
): GroupReviewDecision {
  return {
    id,
    reviewer_id: `u-${id}`,
    reviewer: { id: `u-${id}`, email: `${id}@example.com`, display_name: `User ${id}`, role: 'REVIEWER' },
    decision: d,
    stage: 1,
    decided_at: '2026-08-20T11:00:00Z',
    ...overrides,
  };
}

function progress(granted: number, required: number): ReviewProgress {
  return {
    current_stage: 1,
    required_approvals: required,
    stages: [
      {
        stage: 1,
        approvals_granted: granted,
        state: 'CURRENT',
        pending_approvers: [
          { user: { id: 'u-c', email: 'c@example.com', display_name: 'Carol', role: 'ADMIN' } },
          { role: 'REVIEWER' },
        ],
      },
    ],
  };
}

function makeGroup(overrides: Partial<RequestGroup>): RequestGroup {
  return {
    id: 'g-1',
    organization_id: 'org-1',
    submitted_by_user_id: 'u-1',
    submitted_by_display_name: 'Dana',
    name: 'nightly bundle',
    description: null,
    status: 'PENDING_REVIEW',
    continue_on_error: false,
    scheduled_for: null,
    ai_risk_level: null,
    ai_risk_score: null,
    required_approvals: 2,
    current_review_stage: 1,
    error_message: null,
    execution_started_at: null,
    execution_completed_at: null,
    created_at: '2026-08-20T10:00:00Z',
    updated_at: '2026-08-20T10:00:00Z',
    items: [],
    ...overrides,
  };
}

describe('buildGroupTimelineStages', () => {
  it('lists decided and awaited approvers with the approvals count while in review', () => {
    const [stage] = buildGroupTimelineStages(
      makeGroup({ decisions: [decision('a', 'APPROVED')], review_progress: progress(1, 2) }),
      t,
    );

    expect(stage?.label).toBe('queries.detail.timeline_review_label');
    expect(stage?.who).toBe('queries.detail.timeline_approvals_progress:granted=1,required=2');
    expect(stage?.active).toBe(true);
    expect(stage?.done).toBe(false);
    expect(stage?.approvers?.map((a) => [a.name, a.tone])).toEqual([
      ['User a', 'approved'],
      ['Carol', 'pending'],
      ['queries.detail.timeline_any_role:role=enums.role.REVIEWER:defaultValue=REVIEWER', 'pending'],
    ]);
  });

  it('falls back to "awaiting reviewer" when a pending group carries no progress', () => {
    const [stage] = buildGroupTimelineStages(makeGroup({}), t);

    expect(stage?.who).toBe('queries.detail.timeline_awaiting_reviewer');
    expect(stage?.approvers).toEqual([]);
  });

  it('has no review step for a group nobody was asked to review', () => {
    expect(buildGroupTimelineStages(makeGroup({ status: 'DRAFT' }), t)).toEqual([]);
    expect(buildGroupTimelineStages(makeGroup({ status: 'APPROVED', decisions: [] }), t)).toEqual(
      [],
    );
  });

  it('still shows the step for a review that ended with no decision at all', () => {
    const [timedOut] = buildGroupTimelineStages(makeGroup({ status: 'TIMED_OUT' }), t);
    const [rejected] = buildGroupTimelineStages(makeGroup({ status: 'REJECTED' }), t);

    expect(timedOut?.label).toBe('queries.detail.timeline_timed_out');
    expect(timedOut?.who).toBe('—');
    expect(timedOut?.approvers).toEqual([]);
    expect(rejected?.label).toBe('queries.detail.timeline_rejected_label');
    expect(rejected?.who).toBe('—');
  });

  it('keeps the decided rows, and no pending ones, once review is over', () => {
    const [stage] = buildGroupTimelineStages(
      makeGroup({
        status: 'EXECUTED',
        decisions: [decision('a', 'APPROVED'), decision('b', 'APPROVED')],
      }),
      t,
    );

    expect(stage?.who).toBe('queries.detail.timeline_approvals_count:count=2');
    expect(stage?.done).toBe(true);
    expect(stage?.active).toBe(false);
    expect(stage?.approvers?.map((a) => a.name)).toEqual(['User a', 'User b']);
  });

  it('names the rejecter and quotes the comment on a lone rejection', () => {
    const [stage] = buildGroupTimelineStages(
      makeGroup({ status: 'REJECTED', decisions: [decision('a', 'REJECTED', { comment: 'no' })] }),
      t,
    );

    expect(stage?.label).toBe('queries.detail.timeline_rejected_label');
    expect(stage?.who).toBe('User a');
    expect(stage?.detail).toBe('"no"');
    expect(stage?.rejected).toBe(true);
    expect(stage?.approvers).toEqual([]);
  });

  it('keeps earlier approvals listed beside a rejection', () => {
    const [stage] = buildGroupTimelineStages(
      makeGroup({
        status: 'REJECTED',
        decisions: [decision('a', 'APPROVED'), decision('b', 'REJECTED')],
      }),
      t,
    );

    expect(stage?.who).toBe('User b');
    expect(stage?.detail).toBeNull();
    expect(stage?.approvers?.map((a) => a.tone)).toEqual(['approved', 'rejected']);
  });

  it('carries each comment and time on its row, but not the rejection the step quotes (#1367)', () => {
    const [stage] = buildGroupTimelineStages(
      makeGroup({
        status: 'REJECTED',
        decisions: [
          decision('a', 'APPROVED', { comment: 'fine' }),
          decision('b', 'REJECTED', { comment: 'no' }),
        ],
      }),
      t,
    );

    expect(stage?.detail).toBe('"no"');
    expect(stage?.approvers?.map((a) => a.comment)).toEqual(['fine', null]);
    expect(stage?.approvers?.[0]?.time).toBe('2026-08-20T11:00:00Z');
  });

  it('attributes a delegated decision to both parties', () => {
    const [stage] = buildGroupTimelineStages(
      makeGroup({
        status: 'APPROVED',
        decisions: [
          decision('a', 'APPROVED', {
            on_behalf_of: { id: 'u-d', email: 'd@example.com', display_name: 'Del' },
          }),
        ],
      }),
      t,
    );

    expect(stage?.approvers?.[0]?.name).toBe(
      'queries.detail.timeline_on_behalf_of:actor=User a,delegator=Del',
    );
  });

  it('marks a timed-out or cancelled review without calling it done', () => {
    const [timedOut] = buildGroupTimelineStages(
      makeGroup({ status: 'TIMED_OUT', decisions: [decision('a', 'APPROVED')] }),
      t,
    );
    const [cancelled] = buildGroupTimelineStages(
      makeGroup({ status: 'CANCELLED', decisions: [decision('a', 'APPROVED')] }),
      t,
    );

    expect(timedOut?.label).toBe('queries.detail.timeline_timed_out');
    expect(timedOut?.rejected).toBe(true);
    expect(timedOut?.done).toBe(false);
    expect(cancelled?.cancelled).toBe(true);
    expect(cancelled?.done).toBe(false);
  });
});
