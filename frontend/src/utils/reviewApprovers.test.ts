import type { TFunction } from 'i18next';
import { describe, expect, it } from 'vitest';
import type { PendingReviewProgress, QueryDetail, ReviewProgress } from '@/types/api';
import {
  currentApproverNames,
  decidedApprover,
  decisionWho,
  isChangesRequested,
  pendingApprovers,
  pendingWho,
  queueApproverNames,
  queueProgressLabel,
  withoutComment,
} from './reviewApprovers';

// Echoes the key plus its interpolation, so tests assert the shape without pinning English copy.
const t = ((key: string, options?: Record<string, unknown>) =>
  options
    ? `${key}:${Object.entries(options).map(([k, v]) => `${k}=${String(v)}`).join(',')}`
    : key) as unknown as TFunction;

const bob = { id: 'u-bob', email: 'bob@example.com', display_name: 'Bob', role: 'REVIEWER' };
const carol = { id: 'u-carol', email: 'carol@example.com', display_name: 'Carol', role: 'ADMIN' };

function progress(overrides: Partial<ReviewProgress> = {}): ReviewProgress {
  return {
    current_stage: 1,
    required_approvals: 2,
    stages: [{ stage: 1, approvals_granted: 1, state: 'CURRENT', pending_approvers: [] }],
    ...overrides,
  };
}

describe('decisionWho', () => {
  it('names the reviewer', () => {
    expect(decisionWho({ id: 'd', reviewer: bob, decision: 'APPROVED' }, t)).toBe('Bob');
  });

  it('names both parties of a delegated decision', () => {
    expect(
      decisionWho({ id: 'd', reviewer: bob, on_behalf_of: carol, decision: 'APPROVED' }, t),
    ).toBe('queries.detail.timeline_on_behalf_of:actor=Bob,delegator=Carol');
  });

  it('falls back to the reviewer id, then a dash, when the reviewer does not resolve', () => {
    expect(decisionWho({ id: 'd', reviewer_id: 'u-gone', decision: 'REJECTED' }, t)).toBe(
      'u-gone',
    );
    expect(decisionWho({ id: 'd', reviewer: null, decision: 'REJECTED' }, t)).toBe('—');
  });
});

describe('decidedApprover', () => {
  it('maps each decision type to its tone, with the role label', () => {
    expect(decidedApprover({ id: 'd1', reviewer: bob, decision: 'APPROVED' }, t)).toEqual({
      key: 'd1',
      name: 'Bob',
      role: 'enums.role.REVIEWER:defaultValue=REVIEWER',
      status: expect.stringContaining('APPROVED'),
      tone: 'approved',
      time: null,
      comment: null,
    });
    expect(decidedApprover({ id: 'd2', reviewer: bob, decision: 'REJECTED' }, t).tone).toBe(
      'rejected',
    );
    expect(
      decidedApprover({ id: 'd3', reviewer: bob, decision: 'REQUESTED_CHANGES' }, t).tone,
    ).toBe('changes');
  });

  it('carries the decision time and comment, treating a blank comment as none (#1367)', () => {
    const row = decidedApprover(
      {
        id: 'd',
        reviewer: bob,
        decision: 'APPROVED',
        decided_at: '2026-05-01T10:00:00Z',
        comment: 'looks fine',
      },
      t,
    );
    expect(row.time).toBe('2026-05-01T10:00:00Z');
    expect(row.comment).toBe('looks fine');
    expect(
      decidedApprover({ id: 'd', reviewer: bob, decision: 'APPROVED', comment: '   ' }, t).comment,
    ).toBeNull();
  });

  it('leaves the role empty when the reviewer has none or does not resolve', () => {
    expect(decidedApprover({ id: 'd', reviewer_id: 'u-gone', decision: 'APPROVED' }, t).role)
      .toBeNull();
    expect(
      decidedApprover({ id: 'd', reviewer: { ...bob, role: null }, decision: 'APPROVED' }, t)
        .role,
    ).toBeNull();
  });
});

describe('pendingWho', () => {
  it('awaits a reviewer when there is no progress', () => {
    expect(pendingWho(undefined, t)).toBe('queries.detail.timeline_awaiting_reviewer');
    expect(pendingWho(progress({ stages: [] }), t)).toBe(
      'queries.detail.timeline_awaiting_reviewer',
    );
  });

  it('summarises a single stage as granted of required', () => {
    expect(pendingWho(progress(), t)).toBe(
      'queries.detail.timeline_approvals_progress:granted=1,required=2',
    );
  });

  it('adds the stage position when there are several stages', () => {
    const multi = progress({
      current_stage: 5,
      stages: [
        { stage: 2, approvals_granted: 2, state: 'COMPLETED', pending_approvers: [] },
        { stage: 5, approvals_granted: 0, state: 'CURRENT', pending_approvers: [] },
      ],
    });
    expect(pendingWho(multi, t)).toBe(
      'queries.detail.timeline_stage_progress:granted=0,required=2,stage=2,total=2',
    );
  });

  it('reports zero granted when no stage is current', () => {
    expect(pendingWho(progress({ current_stage: 9 }), t)).toBe(
      'queries.detail.timeline_approvals_progress:granted=0,required=2',
    );
  });
});

describe('pendingApprovers', () => {
  it('is empty without progress', () => {
    expect(pendingApprovers(null, t)).toEqual([]);
  });

  it('lists a named approver and an any-role rule, skipping empty rules', () => {
    const rows = pendingApprovers(
      progress({
        stages: [
          {
            stage: 1,
            approvals_granted: 0,
            state: 'CURRENT',
            pending_approvers: [{ user: carol }, { role: 'REVIEWER' }, {}],
          },
        ],
      }),
      t,
    );
    expect(rows).toHaveLength(2);
    expect(rows[0]).toMatchObject({
      name: 'Carol',
      role: 'enums.role.ADMIN:defaultValue=ADMIN',
      status: 'queries.detail.timeline_approver_pending',
      tone: 'pending',
    });
    expect(rows[1]).toMatchObject({
      name: 'queries.detail.timeline_any_role:role=enums.role.REVIEWER:defaultValue=REVIEWER',
      role: null,
    });
  });

  it('skips completed stages and marks later stages as not yet open', () => {
    const rows = pendingApprovers(
      progress({
        stages: [
          { stage: 1, approvals_granted: 2, state: 'COMPLETED', pending_approvers: [{ user: bob }] },
          { stage: 2, approvals_granted: 0, state: 'CURRENT', pending_approvers: [{ user: bob }] },
          { stage: 4, approvals_granted: 0, state: 'UPCOMING', pending_approvers: [{ role: 'ADMIN' }] },
        ],
      }),
      t,
    );
    expect(rows.map((r) => r.status)).toEqual([
      'queries.detail.timeline_approver_pending',
      'queries.detail.timeline_approver_upcoming:stage=3',
    ]);
  });
});

function queueProgress(overrides: Partial<PendingReviewProgress> = {}): PendingReviewProgress {
  return {
    current_stage: 1,
    stage_position: 1,
    total_stages: 1,
    required_approvals: 2,
    approvals_granted: 1,
    approvers: [bob],
    ...overrides,
  };
}

describe('queueProgressLabel (#1363)', () => {
  it('reports granted of required on a single-stage plan', () => {
    expect(queueProgressLabel(queueProgress(), t)).toBe(
      'queries.detail.timeline_approvals_progress:granted=1,required=2',
    );
  });

  it('prefixes the stage position, not the plan stage number, on a multi-stage plan', () => {
    const label = queueProgressLabel(
      queueProgress({ current_stage: 5, stage_position: 2, total_stages: 3, approvals_granted: 0 }),
      t,
    );
    expect(label).toBe(
      'queries.detail.timeline_stage_progress:granted=0,required=2,stage=2,total=3',
    );
  });
});

describe('queueApproverNames (#1363)', () => {
  it('names each approver, falling back to the email', () => {
    const names = queueApproverNames(
      queueProgress({ approvers: [bob, { id: 'u-x', email: 'x@example.com', display_name: '' }] }),
      t,
    );
    expect(names).toEqual(['Bob', 'x@example.com']);
  });

  it('names both parties of a delegated approval', () => {
    const names = queueApproverNames(
      queueProgress({ approvers: [{ ...bob, on_behalf_of: carol }] }),
      t,
    );
    expect(names).toEqual(['queries.detail.timeline_on_behalf_of:actor=Bob,delegator=Carol']);
  });

  it('is empty when nobody has approved yet', () => {
    expect(queueApproverNames(queueProgress({ approvals_granted: 0, approvers: [] }), t)).toEqual([]);
  });
});

describe('withoutComment', () => {
  it('drops the comment of the named row only', () => {
    const rows = [
      decidedApprover({ id: 'a', reviewer: bob, decision: 'APPROVED', comment: 'ok' }, t),
      decidedApprover({ id: 'b', reviewer: carol, decision: 'REJECTED', comment: 'no' }, t),
    ];
    expect(withoutComment(rows, 'b').map((r) => r.comment)).toEqual(['ok', null]);
  });
});

describe('currentApproverNames (#1457)', () => {
  it('names the open stage only, never a completed or a later one', () => {
    const stage = (n: number, state: 'COMPLETED' | 'CURRENT' | 'UPCOMING', role: string) => ({
      stage: n,
      approvals_granted: 0,
      state,
      pending_approvers: [{ role }],
    });
    const names = currentApproverNames(
      progress({
        current_stage: 2,
        stages: [
          stage(1, 'COMPLETED', 'ANALYST'),
          {
            ...stage(2, 'CURRENT', 'REVIEWER'),
            pending_approvers: [{ user: bob }, { role: 'REVIEWER' }],
          },
          stage(3, 'UPCOMING', 'ADMIN'),
        ],
      }),
      t,
    );
    expect(names).toEqual(['Bob', expect.stringContaining('timeline_any_role')]);
    expect(names[1]).toContain('REVIEWER');
  });

  it('is empty without progress', () => {
    expect(currentApproverNames(null, t)).toEqual([]);
    expect(currentApproverNames(undefined, t)).toEqual([]);
  });
});

describe('isChangesRequested', () => {
  const decision = (value: 'APPROVED' | 'REQUESTED_CHANGES') =>
    ({ id: value, decision: value }) as QueryDetail['review_decisions'][number];

  it('goes by the latest decision of a query still in review', () => {
    const asked = [decision('APPROVED'), decision('REQUESTED_CHANGES')];
    expect(isChangesRequested({ status: 'PENDING_REVIEW', review_decisions: asked })).toBe(true);
    expect(isChangesRequested({ status: 'REJECTED', review_decisions: asked })).toBe(false);
    expect(
      isChangesRequested({
        status: 'PENDING_REVIEW',
        review_decisions: [decision('REQUESTED_CHANGES'), decision('APPROVED')],
      }),
    ).toBe(false);
  });

  it('is false without decisions', () => {
    expect(isChangesRequested({ status: 'PENDING_REVIEW', review_decisions: [] })).toBe(false);
  });
});
