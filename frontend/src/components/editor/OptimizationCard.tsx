import { useId, useState } from 'react';
import { Button } from 'antd';
import { DownOutlined, UpOutlined, BulbOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import type { OptimizationSuggestion } from '@/types/api';
import { optimizationTypeLabel } from '@/utils/enumLabels';

const typeColor = (t: OptimizationSuggestion['type']) => {
  switch (t) {
    case 'INDEX':
      return { fg: 'var(--accent)', bg: 'var(--bg-elev)' };
    case 'REWRITE':
      return { fg: 'var(--risk-med)', bg: 'var(--risk-med-bg)' };
  }
};

interface OptimizationCardProps {
  optimization: OptimizationSuggestion;
  onApply?: (sql: string) => void;
}

export function OptimizationCard({ optimization, onApply }: OptimizationCardProps) {
  const { t } = useTranslation();
  const [open, setOpen] = useState(false);
  const bodyId = useId();
  const c = typeColor(optimization.type);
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
          <BulbOutlined aria-hidden className="u-text-2xs" />
        </span>
        <span className="u-flex-1 u-min-w-0">
          <span className="u-flex u-items-center u-gap-2 u-mb-1">
            <span
              className="mono u-text-2xs u-fw-600 u-uppercase"
              style={{ color: c.fg }}
            >
              {optimizationTypeLabel(t, optimization.type)}
            </span>
          </span>
          <span className="u-block u-text-xs u-leading-normal">{optimization.title}</span>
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
          className="u-text-xs u-fg-muted u-flex u-col u-border-t u-gap-2" style={{ padding: '10px 12px 12px 42px' }}
        >
          <div>
            <div className="u-fw-500 u-fg u-mb-1">
              {t('ai_panel.optimization_rationale_label')}
            </div>
            <div className="u-leading-normal">{optimization.rationale}</div>
          </div>
          <div>
            <div className="u-fw-500 u-fg u-mb-1">
              {t('ai_panel.optimization_sql_label')}
            </div>
            <pre
              className="mono u-m-0 u-p-2 u-text-xs u-bg-sunken u-border u-rounded-sm u-pre-wrap u-break-word"
            >
              <code>{optimization.sql}</code>
            </pre>
          </div>
          {onApply && (
            <div>
              <Button size="small" type="primary" onClick={() => onApply(optimization.sql)}>
                {t('ai_panel.optimization_apply')}
              </Button>
            </div>
          )}
        </div>
      )}
    </div>
  );
}
