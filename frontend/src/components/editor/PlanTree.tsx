import { useState } from 'react';
import { Button } from 'antd';
import { useTranslation } from 'react-i18next';
import type { QueryPlanNode } from '@/types/api';
import {
  flattenPlan,
  formatCost,
  formatEstimatedRows,
  planAttributes,
  planHasAttributes,
} from '@/utils/queryPlan';

interface PlanTreeProps {
  plan: QueryPlanNode;
}

/**
 * Renders a dry-run execution plan as an indented, read-only tree (AF-445). Each node lists the
 * engine's native plan fields — index choice, partitions, cost components — beneath it (#1341);
 * the names are the engine's own identifiers, so they are shown verbatim, not translated.
 */
export function PlanTree({ plan }: PlanTreeProps) {
  const { t } = useTranslation();
  const [showAttributes, setShowAttributes] = useState(true);
  const rows = flattenPlan(plan);
  const hasAttributes = planHasAttributes(plan);
  return (
    <div className="u-flex u-col u-gap-1">
      {hasAttributes && (
        <div className="u-flex u-justify-end">
          <Button
            type="link"
            size="small"
            aria-expanded={showAttributes}
            onClick={() => setShowAttributes((shown) => !shown)}
          >
            {showAttributes
              ? t('dry_run_panel.hide_details_button')
              : t('dry_run_panel.show_details_button')}
          </Button>
        </div>
      )}
      <div role="tree" aria-label={t('dry_run_panel.plan_label')} className="u-flex u-col u-gap-1">
        {rows.map(({ node, depth, key }) => {
          const rowsLabel = formatEstimatedRows(node.estimated_rows);
          const costLabel = formatCost(node.estimated_cost);
          const attributes = showAttributes ? planAttributes(node) : [];
          return (
            <div
              key={key}
              role="treeitem"
              aria-level={depth + 1}
              className="u-bg-elev u-border u-rounded-sm u-py-2 u-px-2"
              style={{ marginLeft: depth * 14 }}
            >
              <div className="u-flex u-items-baseline u-gap-2 u-wrap">
                <span className="mono u-text-xs u-fw-600">{node.operation}</span>
                {node.target && <span className="mono muted u-text-2xs">{node.target}</span>}
                <div className="u-flex-1" />
                {rowsLabel && (
                  <span className="mono muted u-text-2xs">
                    {t('dry_run_panel.rows_badge', { value: rowsLabel })}
                  </span>
                )}
                {costLabel && (
                  <span className="mono muted u-text-2xs">
                    {t('dry_run_panel.cost_badge', { value: costLabel })}
                  </span>
                )}
              </div>
              {node.detail && (
                <div className="mono muted u-text-2xs u-mt-1 u-break-word">{node.detail}</div>
              )}
              {attributes.length > 0 && (
                <dl
                  className="mono u-text-2xs u-mt-1 u-m-0"
                  style={{
                    display: 'grid',
                    gridTemplateColumns: 'max-content minmax(0, 1fr)',
                    columnGap: 12,
                    rowGap: 2,
                  }}
                >
                  {attributes.map(([name, value]) => (
                    <div key={name} style={{ display: 'contents' }}>
                      <dt className="muted">{name}</dt>
                      <dd className="u-m-0 u-break-word">{value}</dd>
                    </div>
                  ))}
                </dl>
              )}
            </div>
          );
        })}
      </div>
    </div>
  );
}
