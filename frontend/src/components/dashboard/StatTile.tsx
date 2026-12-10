import { useId, type ReactNode } from 'react';
import { useTranslation } from 'react-i18next';
import { DeltaBadge } from '@/components/common/DeltaBadge';
import { Line, LineChart } from '@/components/charts';
import { fmtNum } from '@/utils/dateFormat';

export interface StatTileTrend {
  /** Dense per-day rows (`{ date: Date, value: number }`) rendered as a mini sparkline. */
  spark: Array<Record<string, unknown>>;
  /** Second-half vs first-half comparison of the window. */
  delta: number;
  previous: number;
}

// The chart's default 40px margins are taller than the whole sparkline.
const SPARK_MARGIN = { top: 3, right: 2, bottom: 3, left: 2 };

/** `attention` marks a count that is waiting on the viewer; it only shows while non-zero. */
export type StatTileTone = 'attention' | 'neutral';

interface StatTileProps {
  label: string;
  value: number;
  testId: string;
  /** Navigating (or scrolling) the tile leads somewhere useful; the whole surface is the target. */
  onOpen: () => void;
  icon?: ReactNode;
  tone?: StatTileTone;
  /** Optional activity trend: sparkline + delta chip (Bklit line chart). */
  trend?: StatTileTrend;
  /** One muted line under the value; ignored when `children` supplies a richer footer. */
  hint?: string;
  /** Optional footer (e.g. the per-status breakdown under open queries). */
  children?: ReactNode;
}

/** A clickable, keyboard-accessible headline stat tile. Every tile has the same three rows. */
export function StatTile({
  label,
  value,
  testId,
  onOpen,
  icon,
  tone = 'neutral',
  trend,
  hint,
  children,
}: StatTileProps) {
  const { t } = useTranslation();
  const active = tone === 'attention' && value > 0;
  const detailId = useId();
  return (
    <div
      className={active ? 'af-stat-tile af-stat-tile--attention' : 'af-stat-tile'}
      data-testid={testId}
      // Button (not link) semantics: the tile activates on both Enter and Space, and the
      // suggestions tile performs an in-page action rather than a navigation.
      role="button"
      tabIndex={0}
      aria-label={t('dashboard.stat_open', { label })}
      // The label names the action; the count and the footer are its description, so a screen
      // reader still hears the number and what it means.
      aria-describedby={`${detailId}-value ${detailId}-foot`}
      onClick={onOpen}
      onKeyDown={(e) => {
        if (e.key === 'Enter' || e.key === ' ') {
          e.preventDefault();
          onOpen();
        }
      }}
    >
      <div className="af-stat-head">
        {icon && (
          <span className="af-stat-icon" aria-hidden>
            {icon}
          </span>
        )}
        <span className="af-stat-label" title={label}>{label}</span>
        {trend && (
          <span className="af-stat-delta">
            <DeltaBadge delta={trend.delta} previous={trend.previous} size="sm" positiveIsGood />
          </span>
        )}
      </div>
      <div className="af-stat-main">
        <span className="af-stat-value" id={`${detailId}-value`}>
          {fmtNum(value)}
        </span>
        {trend && trend.spark.length > 1 && (
          <div className="af-stat-spark" aria-hidden>
            <LineChart
              data={trend.spark}
              aspectRatio=""
              style={{ height: '100%' }}
              margin={SPARK_MARGIN}
              animationDuration={700}
            >
              <Line dataKey="value" strokeWidth={1.5} />
            </LineChart>
          </div>
        )}
      </div>
      <div className="af-stat-foot" id={`${detailId}-foot`}>{children ?? <span className="af-stat-hint" title={hint}>{hint}</span>}</div>
    </div>
  );
}
