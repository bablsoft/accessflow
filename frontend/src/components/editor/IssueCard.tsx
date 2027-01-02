import { useId, useState } from 'react';
import { DownOutlined, UpOutlined, WarningFilled } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import type { AiIssue } from '@/types/api';

const sevColor = (s: AiIssue['severity']) => {
  switch (s) {
    case 'CRITICAL':
      return { fg: 'var(--risk-crit)', bg: 'var(--risk-crit-bg)' };
    case 'HIGH':
      return { fg: 'var(--risk-high)', bg: 'var(--risk-high-bg)' };
    case 'MEDIUM':
      return { fg: 'var(--risk-med)', bg: 'var(--risk-med-bg)' };
    case 'LOW':
      return { fg: 'var(--risk-low)', bg: 'var(--risk-low-bg)' };
  }
};

export function IssueCard({ issue }: { issue: AiIssue }) {
  const { t } = useTranslation();
  const [open, setOpen] = useState(false);
  const bodyId = useId();
  const c = sevColor(issue.severity);
  return (
    <div
      className="af-box u-overflow-hidden"
    >
      <button
        type="button"
        aria-expanded={open}
        aria-controls={open ? bodyId : undefined}
        onClick={() => setOpen(!open)}
        className="af-disclosure u-flex u-items-start u-pointer u-py-2 u-px-3 u-gap-2"
      >
        <span
          className="u-flex u-items-center u-justify-center u-rounded-sm u-shrink-0" style={{ width: 20, height: 20, background: c.bg, color: c.fg, marginTop: 1 }}
        >
          <WarningFilled aria-hidden className="u-text-2xs" />
        </span>
        <span className="u-flex-1 u-min-w-0">
          <span className="u-flex u-items-center u-gap-2 u-mb-1">
            <span
              className="mono u-text-2xs u-fw-600 u-uppercase"
              style={{ color: c.fg }}
            >
              {issue.severity}
            </span>
            <span className="mono muted u-text-2xs">
              · {issue.category}
            </span>
          </span>
          <span className="u-block u-text-xs u-leading-normal">{issue.message}</span>
        </span>
        {open ? (
          <UpOutlined aria-hidden className="u-text-2xs u-fg-faint u-mt-1" />
        ) : (
          <DownOutlined aria-hidden className="u-text-2xs u-fg-faint u-mt-1" />
        )}
      </button>
      {open && (
        <div
          id={bodyId}
          className="u-text-xs u-fg-muted u-border-t" style={{ padding: '10px 12px 12px 42px' }}
        >
          <div className="u-fw-500 u-fg u-mb-1">
            {t('ai_panel.issue_suggestion_label')}
          </div>
          <div className="u-leading-normal">{issue.suggestion}</div>
        </div>
      )}
    </div>
  );
}
