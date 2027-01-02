import { useState, type ReactNode } from 'react';
import { Button, Drawer, Segmented } from 'antd';
import { ExperimentOutlined, InfoCircleOutlined, WarningOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import type { QueryDryRunResult } from '@/types/api';
import { fmtNum } from '@/utils/dateFormat';
import { queryTypeLabel } from '@/utils/enumLabels';
import { formatBytes } from '@/utils/queryPlan';
import { PlanTable } from './PlanTable';
import { PlanTree } from './PlanTree';

interface DryRunPanelProps {
  running: boolean;
  result: QueryDryRunResult | null;
  stale?: boolean;
  /** Why the last run failed, in place of the empty text. */
  failure?: ReactNode;
  onRun?: () => void;
}

/** Right-rail panel showing the dry-run execution plan + estimated impact (AF-445). */
export function DryRunPanel({ running, result, stale = false, failure, onRun }: DryRunPanelProps) {
  const { t } = useTranslation();
  const [view, setView] = useState<'tree' | 'table'>('tree');
  const [tableExpanded, setTableExpanded] = useState(false);
  const showStale = stale && !!result && !running;
  const planTable = result?.plan_table && result.plan_table.rows.length > 0 ? result.plan_table : null;
  const showTable = !!planTable && (view === 'table' || !result?.plan);
  // With a tree or a table on screen the engine's raw output stays one click away.
  const rawPlanDisclosure = result?.raw_plan ? (
    <details className="u-mt-4">
      <summary className="muted u-text-xs u-pointer">{t('dry_run_panel.raw_plan_label')}</summary>
      <pre className="mono u-m-0 u-mt-1 u-p-2 u-text-2xs u-bg-elev u-border u-rounded-sm u-pre-wrap u-break-word">
        <code>{result.raw_plan}</code>
      </pre>
    </details>
  ) : null;
  return (
    <div
      className="u-flex u-col u-bg-sunken u-overflow-auto u-min-h-0"
    >
      <div
        className="u-flex u-items-center u-gap-2 u-py-3 u-px-4 u-border-b"
      >
        <ExperimentOutlined className="u-fg-accent" />
        <span className="u-fw-600 u-text-sm">{t('dry_run_panel.title')}</span>
        {showStale && (
          <span
            className="mono u-inline-flex u-items-center u-gap-1 u-ml-auto u-text-2xs u-rounded-pill u-fg-risk-med"
            style={{ padding: '2px 6px', background: 'var(--risk-med-bg)', border: '1px solid var(--risk-med-border)' }}
          >
            <WarningOutlined className="u-text-2xs" />
            {t('dry_run_panel.stale_badge')}
          </span>
        )}
      </div>
      <div className="u-flex-1 u-p-4 u-overflow-auto">
        {running ? (
          <div className="u-flex u-col u-gap-2">
            <div className="skeleton" style={{ height: 14, width: '50%' }} />
            <div className="skeleton u-w-full" style={{ height: 40 }} />
            <div className="skeleton" style={{ height: 40, width: '90%' }} />
            <div className="skeleton" style={{ height: 40, width: '95%' }} />
          </div>
        ) : !result && failure ? (
          failure
        ) : !result ? (
          <div className="muted u-text-xs u-text-center u-py-10 u-px-0">
            {t('dry_run_panel.empty_prompt')}
          </div>
        ) : !result.supported ? (
          <div
            role="status"
            className="af-box u-flex u-items-start u-p-3 u-text-xs u-leading-normal u-gap-2"
          >
            <InfoCircleOutlined className="u-fg-faint u-shrink-0 u-mt-1" />
            <span>{result.unsupported_reason ?? t('dry_run_panel.unsupported')}</span>
          </div>
        ) : (
          <>
            <div
              className="af-box u-flex u-col u-p-3 u-mb-4 u-text-xs u-mono u-gap-2"
            >
              <div
                className="muted u-text-2xs u-fw-500 u-uppercase u-tracking-wide u-mb-1"
                style={{ fontFamily: 'inherit' }}
              >
                {t('dry_run_panel.estimated_impact_label')}
              </div>
              {result.query_type && (
                <div className="u-flex u-justify-between">
                  <span className="muted">{t('dry_run_panel.query_type_label')}</span>
                  <span>{queryTypeLabel(t, result.query_type)}</span>
                </div>
              )}
              <div className="u-flex u-justify-between">
                <span className="muted">{t('dry_run_panel.est_rows_label')}</span>
                <span>
                  {result.estimated_rows === null || result.estimated_rows === undefined
                    ? '—'
                    : fmtNum(result.estimated_rows)}
                </span>
              </div>
              {result.estimated_bytes_scanned !== null &&
                result.estimated_bytes_scanned !== undefined && (
                  <div className="u-flex u-justify-between">
                    <span className="muted">{t('dry_run_panel.est_bytes_label')}</span>
                    <span>{formatBytes(result.estimated_bytes_scanned)}</span>
                  </div>
                )}
            </div>

            {planTable && result.plan && (
              <Segmented<'tree' | 'table'>
                size="small"
                block
                className="u-mb-4"
                aria-label={t('dry_run_panel.view_switch_label')}
                value={view}
                onChange={(next) => setView(next)}
                options={[
                  { value: 'tree', label: t('dry_run_panel.view_tree') },
                  { value: 'table', label: t('dry_run_panel.view_table') },
                ]}
              />
            )}
            {showTable && planTable ? (
              <>
                <div className="u-flex u-justify-end">
                  <Button type="link" size="small" onClick={() => setTableExpanded(true)}>
                    {t('dry_run_panel.expand_table_button')}
                  </Button>
                </div>
                <PlanTable table={planTable} />
                <Drawer
                  open={tableExpanded}
                  title={t('dry_run_panel.table_label')}
                  placement="bottom"
                  onClose={() => setTableExpanded(false)}
                >
                  <PlanTable table={planTable} />
                </Drawer>
                {rawPlanDisclosure}
              </>
            ) : result.plan ? (
              <>
                <PlanTree plan={result.plan} />
                {rawPlanDisclosure}
              </>
            ) : result.raw_plan ? (
              <pre
                className="mono u-m-0 u-p-2 u-text-2xs u-bg-elev u-border u-rounded-sm u-pre-wrap u-break-word"
              >
                <code>{result.raw_plan}</code>
              </pre>
            ) : (
              <div className="muted u-text-xs">
                {t('dry_run_panel.no_plan')}
              </div>
            )}
          </>
        )}
      </div>
      {onRun && !running && (
        <div className="u-p-3 u-border-t">
          <Button size="small" icon={<ExperimentOutlined />} onClick={onRun} block>
            {t('dry_run_panel.rerun_button')}
          </Button>
        </div>
      )}
    </div>
  );
}
