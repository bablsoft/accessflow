import { useCallback, useMemo, useRef, useState, type ReactNode } from 'react';
import { createPortal } from 'react-dom';
import { App, Button, Dropdown } from 'antd';
import type { TableProps } from 'antd';
import { useTranslation } from 'react-i18next';
import type { QueryResultColumn } from '@/types/api';
import { copyText } from '@/utils/clipboard';
import {
  cellCopyText,
  clampColumnWidth,
  columnOrder,
  columnToText,
  rowToTsv,
  visibleRows,
  withoutKey,
  type GridRow,
  type ResultGridView,
} from '@/utils/resultGrid';
import { columnWidths, GridWidthsContext, widthVariables } from './gridWidths';
import { ResultGridTable, type CellMenu } from './ResultGridTable';
import { useRovingCells } from './useRovingCells';
import './result-grid.css';

interface ResultGridProps {
  columns: QueryResultColumn[];
  /** The rows of the page on screen. The grid never asks for more. */
  rows: unknown[][];
  pagination: TableProps<GridRow>['pagination'];
  footer: () => ReactNode;
  /** Whether rows and columns may be copied. A single cell always can. */
  canBulkCopy: boolean;
  view: ResultGridView;
  onViewChange: (update: (view: ResultGridView) => ResultGridView) => void;
}

/**
 * The rows of one result page as a grid: sort, filter, pin, resize and copy (#1500). Everything works
 * on the values that were returned, masked ones included; the owner keeps the view state.
 */
export function ResultGrid({
  columns,
  rows,
  pagination,
  footer,
  canBulkCopy,
  view,
  onViewChange,
}: ResultGridProps) {
  const { t } = useTranslation();
  const { message } = App.useApp();
  const root = useRef<HTMLDivElement>(null);
  const roving = useRovingCells(root);
  const [menu, setMenu] = useState<CellMenu | null>(null);
  const [menuOpen, setMenuOpen] = useState(false);

  const { sort, filters, pinned } = view;
  const shown = useMemo(() => visibleRows(rows, { sort, filters }), [rows, sort, filters]);
  const order = useMemo(() => columnOrder(columns.length, pinned), [columns.length, pinned]);
  const narrowed = sort !== null || Object.keys(filters).length > 0;

  const copy = useCallback(
    async (text: string) => {
      if (await copyText(text)) message.success(t('queries.detail.grid.copied'));
      else message.error(t('queries.detail.grid.copy_failed'));
    },
    [message, t],
  );
  const copyCell = useCallback(
    (row: GridRow, column: number) => void copy(cellCopyText(row.cells[column])),
    [copy],
  );
  const copyRow = useCallback((row: GridRow) => void copy(rowToTsv(row.cells, order)), [copy, order]);
  const copyColumn = useCallback(
    (column: number) =>
      void copy(
        columnToText(
          shown.map((row) => row.cells),
          column,
        ),
      ),
    [copy, shown],
  );

  const resized = Object.keys(view.widths).length > 0;
  const widths = useMemo(
    () => ({
      widths: view.widths,
      onResize: (column: number, width: number) => {
        const onScreen = resized ? undefined : columnWidths(root.current);
        onViewChange((v) => ({
          ...v,
          widths: { ...v.widths, [column]: clampColumnWidth(width) },
          heldWidths: onScreen ?? v.heldWidths,
        }));
      },
      onReset: (column: number) =>
        onViewChange((v) => {
          const left = withoutKey(v.widths, column);
          const none = Object.keys(left).length === 0;
          return { ...v, widths: left, heldWidths: none ? {} : withoutKey(v.heldWidths, column) };
        }),
    }),
    [view.widths, resized, onViewChange],
  );

  // Ant Design builds the header again when a column is pinned, so the button that opened the menu is
  // gone by then. The next frame has the new one. A click elsewhere has moved the focus already.
  const focusColumnMenu = useCallback((column: number) => {
    requestAnimationFrame(() => {
      const active = document.activeElement;
      if (active && active !== document.body && !active.closest('[role="menu"]')) return;
      root.current?.querySelector<HTMLElement>(`thead [data-column-menu="${column}"]`)?.focus();
    });
  }, []);

  const clear = () => {
    onViewChange((v) => ({ ...v, sort: null, filters: {} }));
    // The button goes away with the notice. The first cell is right below it; the one used last may be
    // far down the page by now.
    requestAnimationFrame(() =>
      root.current?.querySelector<HTMLElement>('[data-grid-cell]')?.focus({ preventScroll: true }),
    );
  };

  const openMenu = useCallback((next: CellMenu) => {
    setMenu(next);
    setMenuOpen(true);
  }, []);
  const closeMenu = () => {
    setMenuOpen(false);
    menu?.cell.focus({ preventScroll: true });
  };

  return (
    <div className="af-result-grid">
      <div role="status" className="af-result-grid-notice u-text-xs u-fg-muted">
        {narrowed ? (
          <>
            <span>
              {t('queries.detail.grid.page_scope_notice', {
                shown: shown.length,
                total: rows.length,
              })}
            </span>
            <Button
              type="link"
              size="small"
              onClick={clear}
            >
              {t('queries.detail.grid.clear')}
            </Button>
          </>
        ) : null}
      </div>
      <div
        ref={root}
        className={resized ? 'af-result-grid-sized' : undefined}
        style={widthVariables({ ...view.heldWidths, ...view.widths })}
        onFocus={roving.onFocus}
        onKeyDown={roving.onKeyDown}
      >
        <GridWidthsContext value={widths}>
          <ResultGridTable
            columns={columns}
            order={order}
            rows={shown}
            sort={sort}
            filters={filters}
            pinned={pinned}
            emptyTitle={
              narrowed && rows.length > 0 ? t('queries.detail.grid.no_matches') : undefined
            }
            pagination={pagination}
            footer={footer}
            canBulkCopy={canBulkCopy}
            onViewChange={onViewChange}
            onOpenMenu={openMenu}
            onColumnMenuClose={focusColumnMenu}
            copyCell={copyCell}
            copyRow={copyRow}
            copyColumn={copyColumn}
          />
        </GridWidthsContext>
      </div>
      {/* One menu for all cells, opened where the pointer is. */}
      {menu &&
        createPortal(
          <Dropdown
            key={`${menu.x}:${menu.y}`}
            open={menuOpen}
            trigger={['click']}
            autoFocus
            onOpenChange={(open) => !open && closeMenu()}
            menu={{
              onClick: closeMenu,
              items: [
                {
                  key: 'cell',
                  label: t('queries.detail.grid.copy_cell'),
                  onClick: () => copyCell(menu.row, menu.column),
                },
                ...(canBulkCopy
                  ? [
                      {
                        key: 'row',
                        label: t('queries.detail.grid.copy_row'),
                        onClick: () => copyRow(menu.row),
                      },
                      {
                        key: 'column',
                        label: t('queries.detail.grid.copy_column'),
                        onClick: () => copyColumn(menu.column),
                      },
                    ]
                  : []),
              ],
            }}
          >
            <span
              aria-hidden="true"
              className="af-result-grid-anchor"
              style={{ left: menu.x, top: menu.y }}
            />
          </Dropdown>,
          document.body,
        )}
    </div>
  );
}
