import type { TFunction } from 'i18next';
import type { TimelineApprover, TimelineStage } from '@/components/review/ApprovalTimeline';
import type { RequestGroup } from '@/types/api';
import {
  decidedApprover,
  decisionWho,
  pendingApprovers,
  pendingWho,
  withoutComment,
} from '@/utils/reviewApprovers';

const REVIEW_PASSED_STATUSES = [
  'APPROVED',
  'EXECUTING',
  'EXECUTED',
  'PARTIALLY_EXECUTED',
  'FAILED',
] as const;

/**
 * The review step of a grouped request (#1362): every recorded decision and, while the group is
 * in review, the approvers it still awaits. A group has one review stage — the union of its
 * members' plans — so this is at most one timeline step, and none at all for a group no human
 * was ever asked about (a draft, or one approved without review). A review that ended with no
 * decision row — timed out, or rejected by the system — still shows its step.
 */
export function buildGroupTimelineStages(group: RequestGroup, t: TFunction): TimelineStage[] {
  // Jackson drops null fields, and list rows carry no decisions at all.
  const decisions = group.decisions ?? [];
  const inReview = group.status === 'PENDING_REVIEW';
  const rejected = group.status === 'REJECTED';
  const timedOut = group.status === 'TIMED_OUT';
  if (!inReview && !rejected && !timedOut && decisions.length === 0) return [];

  let approvers: TimelineApprover[] = decisions.map((d) => decidedApprover(d, t));
  let who: string;
  let detail: string | null = null;
  if (rejected) {
    const lastReject = [...decisions].reverse().find((d) => d.decision === 'REJECTED');
    who = lastReject ? decisionWho(lastReject, t) : '—';
    detail = lastReject?.comment ? `"${lastReject.comment}"` : null;
    // A lone rejection is already the step's own line; the list only adds other decisions.
    if (decisions.length === 1 && lastReject) approvers = [];
    else if (lastReject?.comment) approvers = withoutComment(approvers, lastReject.id);
  } else if (inReview) {
    who = pendingWho(group.review_progress, t);
    approvers = [...approvers, ...pendingApprovers(group.review_progress, t)];
  } else if (timedOut && decisions.length === 0) {
    who = '—';
  } else {
    // Review is over, or the group left it another way (cancelled, timed out): only what was
    // actually decided is shown — never a pending row.
    who = t('queries.detail.timeline_approvals_count', {
      count: decisions.filter((d) => d.decision === 'APPROVED').length,
    });
  }
  return [
    {
      label: rejected
        ? t('queries.detail.timeline_rejected_label')
        : timedOut
        ? t('queries.detail.timeline_timed_out')
        : t('queries.detail.timeline_review_label'),
      who,
      time: null,
      done: (REVIEW_PASSED_STATUSES as readonly string[]).includes(group.status),
      active: inReview,
      rejected: rejected || timedOut,
      cancelled: group.status === 'CANCELLED',
      detail,
      approvers,
    },
  ];
}
