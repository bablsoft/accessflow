import { useState } from 'react';
import { useTranslation } from 'react-i18next';
import { fmtDate, timeAgo } from '@/utils/dateFormat';
import { riskColor } from '@/utils/riskColors';
import type { RiskLevel } from '@/types/api';

export type TimelineApproverTone = 'approved' | 'rejected' | 'changes' | 'pending';

/**
 * One approver row under a stage: "Name (Role) — Status". A decided row also carries when the
 * decision was made and the comment left with it (#1367); a pending row has neither.
 */
export interface TimelineApprover {
  key: string;
  name: string;
  role?: string | null;
  status: string;
  tone: TimelineApproverTone;
  time?: string | null;
  comment?: string | null;
}

/** Comments past this length (or line count) are clamped behind a "Show more" toggle. */
const COMMENT_CLAMP_CHARS = 160;
// Keep in step with the line clamp on `.af-timeline-approver-comment-text.is-clamped`.
const COMMENT_CLAMP_LINES = 3;

function isLongComment(comment: string): boolean {
  return comment.length > COMMENT_CLAMP_CHARS || comment.split('\n').length > COMMENT_CLAMP_LINES;
}

function ApproverComment({ comment }: { comment: string }) {
  const { t } = useTranslation();
  const [expanded, setExpanded] = useState(false);
  const long = isLongComment(comment);
  const clamped = long && !expanded;
  return (
    <div className="af-timeline-approver-comment u-fg-muted">
      <div
        className={
          clamped
            ? 'af-timeline-approver-comment-text is-clamped'
            : 'af-timeline-approver-comment-text'
        }
      >
        {`"${comment}"`}
      </div>
      {long && (
        <button
          type="button"
          className="af-timeline-approver-comment-toggle u-text-xs"
          aria-expanded={expanded}
          onClick={() => setExpanded((v) => !v)}
        >
          {expanded ? t('timeline.comment_show_less') : t('timeline.comment_show_more')}
        </button>
      )}
    </div>
  );
}

const APPROVER_TONE_COLOR: Record<TimelineApproverTone, string> = {
  approved: 'var(--risk-low)',
  rejected: 'var(--risk-crit)',
  changes: 'var(--risk-med)',
  pending: 'var(--fg-muted)',
};

export interface TimelineStage {
  label: string;
  who: string;
  time?: string | null;
  done?: boolean;
  active?: boolean;
  rejected?: boolean;
  failed?: boolean;
  cancelled?: boolean;
  skipped?: boolean;
  detail?: string | null;
  riskLevel?: RiskLevel | null;
  approvers?: TimelineApprover[];
}

export function ApprovalTimeline({ stages }: { stages: TimelineStage[] }) {
  const { t } = useTranslation();
  return (
    <div
      className="af-box u-p-4"
    >
      <div className="u-fw-600 u-text-sm u-mb-4">{t('timeline.title')}</div>
      <div className="u-flex u-col u-relative">
        {stages.map((s, i) => {
          const last = i === stages.length - 1;
          const isDanger = !!(s.rejected || s.failed);
          const riskFg = s.riskLevel ? riskColor(s.riskLevel).fg : null;
          const dotColor = isDanger
            ? 'var(--risk-crit)'
            : riskFg && (s.done || s.active)
              ? riskFg
              : s.done
                ? 'var(--risk-low)'
                : s.active
                  ? 'var(--accent)'
                  : s.cancelled || s.skipped
                    ? 'var(--fg-muted)'
                    : 'var(--border-strong)';
          return (
            <div
              key={i}
              className="u-relative" style={{ paddingLeft: 24, paddingBottom: last ? 0 : 18 }}
            >
              {!last && (
                <div
                  style={{
                    position: 'absolute',
                    left: 7,
                    top: 16,
                    bottom: 0,
                    width: 1,
                    background: 'var(--border)',
                  }}
                />
              )}
              <div
                className="af-timeline-dot u-flex u-items-center u-justify-center u-rounded-full u-bg-elev" style={{ position: 'absolute', left: 0, top: 4, width: 14, height: 14, border: `2px solid ${dotColor}` }}
              >
                {(s.done || s.active) && (
                  <span
                    className={s.active ? 'pulse' : undefined}
                    style={{
                      width: 6,
                      height: 6,
                      borderRadius: '50%',
                      background: dotColor,
                    }}
                  />
                )}
              </div>
              <div
                className="u-text-sm u-fw-600" style={{ color: isDanger ? 'var(--risk-crit)' : undefined }}
              >
                {s.label}
              </div>
              <div
                className={isDanger ? undefined : 'muted'}
                style={{
                  fontSize: 12,
                  marginTop: 2,
                  color: isDanger ? 'var(--risk-crit)' : undefined,
                }}
              >
                {s.who}
                {s.time && <> · {timeAgo(s.time)}</>}
              </div>
              {s.detail && (
                <div
                  className="u-text-xs u-mt-1 u-fg-muted" style={{ fontStyle: s.detail.startsWith('"') ? 'italic' : 'normal' }}
                >
                  {s.detail}
                </div>
              )}
              {s.approvers && s.approvers.length > 0 && (
                <ul
                  className="af-timeline-approvers u-text-xs u-mt-1"
                  style={{ listStyle: 'none', margin: 0, padding: 0 }}
                >
                  {s.approvers.map((a) => (
                    <li key={a.key} style={{ marginTop: 2 }}>
                      <span>{a.name}</span>
                      {a.role && <span className="muted"> ({a.role})</span>}
                      <span className="muted"> — </span>
                      <span className="u-fw-600" style={{ color: APPROVER_TONE_COLOR[a.tone] }}>
                        {a.status}
                      </span>
                      {a.time && (
                        <span className="muted">
                          {' · '}
                          <time dateTime={a.time} title={fmtDate(a.time)} className="u-nowrap">
                            {timeAgo(a.time)}
                          </time>
                        </span>
                      )}
                      {a.comment && <ApproverComment comment={a.comment} />}
                    </li>
                  ))}
                </ul>
              )}
            </div>
          );
        })}
      </div>
    </div>
  );
}
