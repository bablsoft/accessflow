import { memo, type KeyboardEvent, type MouseEvent, type ReactNode, type TableHTMLAttributes } from 'react';
import { Button } from 'antd';
import type { TableColumnType, TableProps } from 'antd';
import { CopyOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import { DataTable } from '@/components/layout';
import type { QueryResultColumn } from '@/types/api';
import { cellText, withoutKey, type GridRow, type ResultGridView } from '@/utils/resultGrid';
import { cellWidth } from './gridWidths';
import { GridHeaderCell, ResultGridTitle, type GridHeaderCellProps } from './ResultGridHeader';
import { PINNED_CELL } from './useRovingCells';

/** A cell and the point its menu opens at. */
export interface CellMenu {
  row: GridRow;
  column: number;
  x: number;
  y: number;
  cell: HTMLElement;
}

interface ResultGridTableProps extends Pick<ResultGridView, 'sort' | 'filters' | 'pinned'> {
  columns: QueryResultColumn[];
  /** Column indexes in the order shown. */
  order: number[];
  /** The rows to show, filtered and sorted already. */
  rows: GridRow[];
  emptyTitle: string | undefined;
  pagination: TableProps<GridRow>['pagination'];
  footer: () => ReactNode;
  canBulkCopy: boolean;
  onViewChange: (update: (view: ResultGridView) => ResultGridView) => void;
  onOpenMenu: (menu: CellMenu) => void;
  onColumnMenuClose: (column: number) => void;
  copyCell: (row: GridRow, column: number) => void;
  copyRow: (row: GridRow) => void;
  copyColumn: (column: number) => void;
}

/** The cells are moved through with the arrow keys, which a screen reader only passes on in a grid. */
const GridRoot = (props: TableHTMLAttributes<HTMLTableElement>) => <table role="grid" {...props} />;

const COMPONENTS = { table: GridRoot, header: { cell: GridHeaderCell } };

/** The letter C. A keyboard with another script reports its own letter, so there the key's place counts. */
const isCopyKey = ({ key, code }: KeyboardEvent) =>
  key.toLowerCase() === 'c' || (code === 'KeyC' && !/^[a-z]$/i.test(key));

/**
 * The table of the grid. Memoised, and without the column widths among its props: a page can hold
 * thousands of cells, too many to build again for every step of a drag. Keep every prop stable.
 */
export const ResultGridTable = memo(function ResultGridTable({
  columns,
  order,
  rows,
  sort,
  filters,
  pinned,
  emptyTitle,
  pagination,
  footer,
  canBulkCopy,
  onViewChange,
  onOpenMenu,
  onColumnMenuClose,
  copyCell,
  copyRow,
  copyColumn,
}: ResultGridTableProps) {
  const { t } = useTranslation();

  const setFilter = (column: number, value: string) =>
    onViewChange((v) => ({
      ...v,
      filters: value ? { ...v.filters, [column]: value } : withoutKey(v.filters, column),
    }));
  const togglePin = (column: number) =>
    onViewChange((v) => ({
      ...v,
      pinned: v.pinned.includes(column)
        ? v.pinned.filter((other) => other !== column)
        : [...v.pinned, column],
    }));

  const onCellKeyDown = (event: KeyboardEvent, row: GridRow, column: number) => {
    if (!(event.ctrlKey || event.metaKey) || !isCopyKey(event)) return;
    if (window.getSelection()?.toString()) return;
    event.preventDefault();
    copyCell(row, column);
  };
  const openMenu = (event: MouseEvent<HTMLElement>, row: GridRow, column: number) => {
    event.preventDefault();
    const cell = event.currentTarget;
    const box = cell.getBoundingClientRect();
    // The keyboard's menu key reports no position in some browsers.
    const atPointer = event.clientX !== 0 || event.clientY !== 0;
    onOpenMenu({
      row,
      column,
      cell,
      x: atPointer ? event.clientX : box.left,
      y: atPointer ? event.clientY : box.bottom,
    });
  };

  const tableColumns = order.flatMap((index): TableColumnType<GridRow>[] => {
    const column = columns[index];
    if (!column) return [];
    const isPinned = pinned.includes(index);
    const style = cellWidth(index);
    return [
      {
        key: String(index),
        title: (
          <ResultGridTitle
            column={column}
            index={index}
            filter={filters[index] ?? ''}
            pinned={isPinned}
            onFilter={(value) => setFilter(index, value)}
            onTogglePin={() => togglePin(index)}
            onCopyColumn={canBulkCopy ? () => copyColumn(index) : undefined}
            onMenuClose={() => onColumnMenuClose(index)}
          />
        ),
        ellipsis: true,
        fixed: isPinned ? 'left' : undefined,
        className: isPinned ? PINNED_CELL : undefined,
        // The rows arrive sorted. This only asks Ant Design for the sortable header.
        sorter: true,
        sortOrder: sort?.column === index ? sort.order : null,
        onHeaderCell: (): GridHeaderCellProps => ({ style, grid: { index, name: column.name } }),
        onCell: (row) => ({
          tabIndex: -1,
          style,
          'data-grid-cell': '',
          onKeyDown: (event) => onCellKeyDown(event, row, index),
          onContextMenu: (event) => openMenu(event, row, index),
        }),
        render: (_, row) => {
          const text = cellText(row.cells[index]);
          return column.restricted ? <span className="muted mono">{text}</span> : text;
        },
      },
    ];
  });

  if (canBulkCopy) {
    tableColumns.unshift({
      key: 'copy-row',
      title: <span className="u-sr-only">{t('queries.detail.grid.copy_row')}</span>,
      fixed: 'left',
      width: 40,
      className: PINNED_CELL,
      render: (_, row) => (
        <Button
          type="text"
          size="small"
          icon={<CopyOutlined />}
          tabIndex={-1}
          data-grid-cell=""
          aria-label={t('queries.detail.grid.copy_row')}
          onClick={() => copyRow(row)}
        />
      ),
    });
  }

  return (
    <DataTable<GridRow>
      rowKey="key"
      size="small"
      scroll={{ x: 'max-content' }}
      components={COMPONENTS}
      columns={tableColumns}
      dataSource={rows}
      showSorterTooltip={{ target: 'sorter-icon' }}
      emptyTitle={emptyTitle}
      pagination={pagination}
      footer={footer}
      onChange={(_pagination, _filters, sorter, { action }) => {
        if (action !== 'sort' || Array.isArray(sorter)) return;
        const { order: next, columnKey } = sorter;
        onViewChange((v) => ({
          ...v,
          sort: next ? { column: Number(columnKey), order: next } : null,
        }));
      }}
    />
  );
});
