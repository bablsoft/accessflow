import type { TimelineApprover } from '@/components/review/ApprovalTimeline';
import type {
  PendingReviewProgress,
  QueryDetail,
  ReviewDecisionType,
  ReviewProgress,
  ReviewerRef,
} from '@/types/api';
import { reviewDecisionTypeLabel, roleLabel } from '@/utils/enumLabels';
import { userDisplay } from '@/utils/userDisplay';
import type { TFunction } from 'i18next';

type Translate = TFunction;

/**
 * The part of a recorded review decision the approver rows need — satisfied by a query decision
 * (#1312) and an API request decision (#1360). `reviewer_id` is the fallback name when the
 * reviewer no longer resolves to a user.
 */
export interface ApproverDecision {
  id: string;
  reviewer?: ReviewerRef | null;
  reviewer_id?: string;
  on_behalf_of?: ReviewerRef | null;
  decision: ReviewDecisionType;
  comment?: string | null;
  decided_at?: string | null;
}

/**
 * Who a decision is attributed to. A decision taken under an out-of-office delegation (#622) names
 * both parties, so the timeline never implies the delegator acted themselves.
 */
export function decisionWho(decision: ApproverDecision, t: Translate): string {
  const actor =
    userDisplay(decision.reviewer?.display_name, decision.reviewer?.email) ||
    decision.reviewer_id ||
    '—';
  if (!decision.on_behalf_of) return actor;
  const delegator = userDisplay(
    decision.on_behalf_of.display_name,
    decision.on_behalf_of.email,
  );
  return t('queries.detail.timeline_on_behalf_of', { actor, delegator });
}

/**
 * A recorded decision as an approver row: who decided, their role and the decision (#1312), plus
 * when it was made and the comment left with it (#1367). A blank comment is no comment.
 */
export function decidedApprover(decision: ApproverDecision, t: Translate): TimelineApprover {
  return {
    key: decision.id,
    name: decisionWho(decision, t),
    role: decision.reviewer?.role ? roleLabel(t, decision.reviewer.role) : null,
    status: reviewDecisionTypeLabel(t, decision.decision),
    tone:
      decision.decision === 'APPROVED'
        ? 'approved'
        : decision.decision === 'REJECTED'
        ? 'rejected'
        : 'changes',
    time: decision.decided_at ?? null,
    comment: decision.comment?.trim() ? decision.comment : null,
  };
}

/**
 * Drops one row's comment — for the rejection whose comment the stage already shows as its own
 * detail line, so the same words are not printed twice.
 */
export function withoutComment(approvers: TimelineApprover[], key: string): TimelineApprover[] {
  return approvers.map((a) => (a.key === key ? { ...a, comment: null } : a));
}

/** "1 of 2 approvals", prefixed with the stage position when the plan has several stages. */
export function pendingWho(progress: ReviewProgress | null | undefined, t: Translate): string {
  if (progress == null || progress.stages.length === 0) {
    return t('queries.detail.timeline_awaiting_reviewer');
  }
  const index = progress.stages.findIndex((s) => s.stage === progress.current_stage);
  const granted = index >= 0 ? progress.stages[index]!.approvals_granted : 0;
  const counts = { granted, required: progress.required_approvals };
  return progress.stages.length > 1 && index >= 0
    ? t('queries.detail.timeline_stage_progress', {
        ...counts,
        stage: index + 1,
        total: progress.stages.length,
      })
    : t('queries.detail.timeline_approvals_progress', counts);
}

/**
 * A review-queue row's progress (#1363), worded exactly as the detail timeline words it:
 * "1 of 2 approvals", prefixed with the stage position when the plan has several stages.
 */
export function queueProgressLabel(progress: PendingReviewProgress, t: Translate): string {
  const counts = { granted: progress.approvals_granted, required: progress.required_approvals };
  return progress.total_stages > 1
    ? t('queries.detail.timeline_stage_progress', {
        ...counts,
        stage: progress.stage_position,
        total: progress.total_stages,
      })
    : t('queries.detail.timeline_approvals_progress', counts);
}

/** Who approved a queue row so far, a delegated approval naming both parties (#622). */
export function queueApproverNames(progress: PendingReviewProgress, t: Translate): string[] {
  return progress.approvers.map((approver) => {
    const actor = userDisplay(approver.display_name, approver.email);
    if (!approver.on_behalf_of) return actor;
    return t('queries.detail.timeline_on_behalf_of', {
      actor,
      delegator: userDisplay(approver.on_behalf_of.display_name, approver.on_behalf_of.email),
    });
  });
}

/**
 * The plan rules still waiting, at rule level: a named approver, or "Any <role>" for a role rule —
 * a role is never expanded into its members. Later stages are listed too, marked as not yet open.
 */
export function pendingApprovers(
  progress: ReviewProgress | null | undefined,
  t: Translate,
): TimelineApprover[] {
  if (progress == null) return [];
  // Ordinal position, matching the "Stage X of Y" summary — plan stage numbers may have gaps.
  const ordinal = new Map(progress.stages.map((stage, i) => [stage.stage, i + 1]));
  return progress.stages
    .filter((stage) => stage.state !== 'COMPLETED')
    .flatMap((stage) =>
      stage.pending_approvers
        .filter((pending) => pending.user != null || !!pending.role)
        .map((pending, i): TimelineApprover => {
          const user = pending.user;
          return {
            key: `pending-${stage.stage}-${i}`,
            name: user
              ? userDisplay(user.display_name, user.email)
              : t('queries.detail.timeline_any_role', { role: roleLabel(t, pending.role ?? '') }),
            role: user?.role ? roleLabel(t, user.role) : null,
            status:
              stage.state === 'CURRENT'
                ? t('queries.detail.timeline_approver_pending')
                : t('queries.detail.timeline_approver_upcoming', {
                    stage: ordinal.get(stage.stage),
                  }),
            tone: 'pending',
          };
        }),
    );
}

/** The names in the stage now open for a decision — later stages are left out. */
export function currentApproverNames(
  progress: ReviewProgress | null | undefined,
  t: Translate,
): string[] {
  if (progress == null) return [];
  const open = { ...progress, stages: progress.stages.filter((s) => s.state === 'CURRENT') };
  return pendingApprovers(open, t).map((approver) => approver.name);
}

/** The query is still in review, and the last thing a reviewer said was to change it. */
export function isChangesRequested(
  query: Pick<QueryDetail, 'status' | 'review_decisions'>,
): boolean {
  return (
    query.status === 'PENDING_REVIEW' &&
    query.review_decisions?.at(-1)?.decision === 'REQUESTED_CHANGES'
  );
}
