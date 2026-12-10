import { useTranslation } from 'react-i18next';
import { queryStatusLabel } from '@/utils/enumLabels';
import { statusColor } from '@/utils/statusColors';
import { fmtNum } from '@/utils/dateFormat';
import type { DashboardStatusCount } from '@/types/api';

interface StatusBreakdownProps {
  counts: DashboardStatusCount[];
  /** How many of the largest statuses get a labelled legend entry under the bar. */
  legendSize?: number;
}

/**
 * A one-line proportional bar of the viewer's queries by status, with a legend for the largest
 * few. Colours come from the status tokens; each segment names itself on hover, and the legend
 * is the text equivalent.
 */
export function StatusBreakdown({ counts, legendSize = 3 }: StatusBreakdownProps) {
  const { t } = useTranslation();
  const present = counts.filter((c) => c.count > 0).sort((a, b) => b.count - a.count);
  if (present.length === 0) return null;
  return (
    <div className="af-stat-breakdown">
      <div className="af-stat-bar" role="img" aria-label={t('dashboard.tile.status_breakdown')}>
        {present.map((c) => (
          <span
            key={c.status}
            className="af-stat-bar-seg"
            title={t('dashboard.tile.status_count', {
              status: queryStatusLabel(t, c.status),
              count: fmtNum(c.count),
            })}
            style={{ flexGrow: c.count, background: statusColor(c.status).fg }}
          />
        ))}
      </div>
      <div className="af-stat-legend">
        {present.slice(0, legendSize).map((c) => (
          <span
            key={c.status}
            className="af-stat-legend-item"
            title={`${queryStatusLabel(t, c.status)} · ${fmtNum(c.count)}`}
          >
            <span
              aria-hidden
              className="af-stat-dot"
              style={{ background: statusColor(c.status).fg }}
            />
            <span className="af-stat-legend-label">{queryStatusLabel(t, c.status)}</span>
            <span className="mono">{fmtNum(c.count)}</span>
          </span>
        ))}
      </div>
    </div>
  );
}
