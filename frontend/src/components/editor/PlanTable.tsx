import { useTranslation } from 'react-i18next';
import type { QueryPlanTable } from '@/types/api';

interface PlanTableProps {
  table: QueryPlanTable;
}

/**
 * The engine's native tabular plan (#1341) — for MySQL / MariaDB the classic EXPLAIN grid. Column
 * names are the engine's own identifiers and are shown verbatim; the grid scrolls sideways rather
 * than wrapping, so a row reads the way it does in the database's own client.
 */
export function PlanTable({ table }: PlanTableProps) {
  const { t } = useTranslation();
  return (
    <div
      className="u-bg-elev u-border u-rounded-sm"
      style={{ overflowX: 'auto' }}
      // Focusable so the grid can be scrolled sideways from the keyboard.
      tabIndex={0}
    >
      <table
        aria-label={t('dry_run_panel.table_label')}
        className="mono u-text-2xs u-nowrap"
        style={{ borderCollapse: 'collapse', width: '100%' }}
      >
        <thead>
          <tr>
            {table.columns.map((column, columnIndex) => (
              <th
                key={columnIndex}
                scope="col"
                className="muted u-fw-500"
                style={{
                  textAlign: 'left',
                  padding: '6px 10px',
                  borderBottom: '1px solid var(--border)',
                }}
              >
                {column}
              </th>
            ))}
          </tr>
        </thead>
        <tbody>
          {table.rows.map((row, rowIndex) => (
            <tr key={rowIndex}>
              {table.columns.map((_, columnIndex) => {
                const cell = row[columnIndex];
                return (
                  <td
                    key={columnIndex}
                    style={{ padding: '6px 10px', borderTop: '1px solid var(--border)' }}
                  >
                    {cell === null || cell === undefined ? (
                      <span className="u-fg-faint">{t('dry_run_panel.null_cell')}</span>
                    ) : (
                      cell
                    )}
                  </td>
                );
              })}
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  );
}
