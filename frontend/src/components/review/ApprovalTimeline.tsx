import { useCallback, useId, useState } from 'react';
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

/**
 * A reviewer's comment under their row. It is clamped to three lines by CSS; the toggle appears
 * only when the text really overflows that clamp at the current width, so it never does nothing.
 */
function ApproverComment({ comment }: { comment: string }) {
  const { t } = useTranslation();
  const [expanded, setExpanded] = useState(false);
  const [overflowing, setOverflowing] = useState(false);
  const measured = useCallback((el: HTMLDivElement | null) => {
    if (!el) return undefined;
    const measure = () => {
      // Expanded text never overflows; keep the last clamped answer so "Show less" stays.
      if (el.classList.contains('is-clamped')) {
        setOverflowing(el.scrollHeight > el.clientHeight + 1);
      }
    };
    measure();
    const observer = new ResizeObserver(measure);
    observer.observe(el);
    return () => observer.disconnect();
  }, []);
  const textId = useId();
  return (
    <div className="af-timeline-approver-comment u-fg-muted">
      <div
        id={textId}
        ref={measured}
        className={
          expanded
            ? 'af-timeline-approver-comment-text'
            : 'af-timeline-approver-comment-text is-clamped'
        }
      >
        {`"${comment}"`}
      </div>
      {(overflowing || expanded) && (
        <button
          type="button"
          className="af-timeline-approver-comment-toggle u-text-xs"
          aria-expanded={expanded}
          aria-controls={textId}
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
