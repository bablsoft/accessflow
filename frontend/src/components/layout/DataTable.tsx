import type { KeyboardEvent, MouseEvent, ReactNode } from 'react';
import { Table } from 'antd';
import type { TableProps } from 'antd';
import { ListEmpty, ListState } from '@/components/common/ListState';
import type { LoadFailure } from '@/hooks/useLoadFailure';
import './layout.css';

const INTERACTIVE = 'a, button, input, select, textarea, label, [role="button"], [role="menuitem"]';

export interface DataTableProps<T> extends TableProps<T> {
  /** Shows a skeleton instead of the table while the first page loads. */
  skeleton?: boolean;
  /**
   * The failed read, from `useLoadFailure(query)`: shows the server's message and **Retry**, above
   * the rows already loaded or, without any, in place of the table.
   */
  failure?: LoadFailure | null;
  /** Names what failed to load; without it the wording is generic. */
  errorTitle?: string;
  /** Title of the empty state; without it Ant Design's default placeholder is used. */
  emptyTitle?: string;
  emptyDescription?: string;
  /** The next step from an empty list. Pass it only for a user who may take it. */
  emptyAction?: ReactNode;
  /** A filter differs from its default: no rows then says "no match", not `emptyTitle`. */
  filtered?: boolean;
  /** Resets every filter and the page; offered as **Clear filters** on "no match". */
  onClearFilters?: () => void;
  /** Makes rows activatable by click and by Enter. */
  onRowActivate?: (record: T) => void;
  /**
   * Server pagination with a zero-based `page`. When set it replaces `pagination`; when omitted
   * the `pagination` prop is passed through unchanged.
   */
  page?: number;
  pageSize?: number;
  total?: number;
  onPageChange?: (page: number) => void;
}

/**
 * Ant Design `Table` with the app's defaults: size, pager, list states, keyboard rows. Horizontal
 * scrolling is not a default — `scroll={{ x }}` makes Ant Design render a second, measuring header,
 * so a table opts in.
 */
export function DataTable<T>({
  skeleton = false,
  failure,
  errorTitle,
  emptyTitle,
  emptyDescription,
  emptyAction,
  filtered = false,
  onClearFilters,
  onRowActivate,
  page,
  pageSize = 20,
  total,
  onPageChange,
  pagination: paginationProp,
  className,
  locale,
  onRow,
  ...rest
}: DataTableProps<T>) {
  const pagination: TableProps<T>['pagination'] =
    page === undefined
      ? paginationProp
      : {
          current: page + 1,
          pageSize,
          total,
          showSizeChanger: false,
          onChange: (next) => onPageChange?.(next - 1),
        };

  // The table shows its own empty state, which keeps the header. Only a failed read replaces it,
  // unless there are rows, or a filter may be hiding them.
  return (
    <ListState
      loading={skeleton}
      failure={failure}
      errorTitle={errorTitle}
      empty={!!failure && !rest.dataSource?.length && !filtered}
    >
      <Table<T>
        size="middle"
        {...rest}
        className={['af-data-table', className].filter(Boolean).join(' ')}
        pagination={pagination}
        locale={
          emptyTitle || filtered
            ? {
                ...locale,
                emptyText: (
                  <ListEmpty
                    size="sm"
                    filtered={filtered}
                    onClearFilters={onClearFilters}
                    emptyTitle={emptyTitle}
                    emptyDescription={emptyDescription}
                    emptyAction={emptyAction}
                  />
                ),
              }
            : locale
        }
        onRow={(record, index) => {
          const base = onRow?.(record, index) ?? {};
          if (!onRowActivate) return base;
          return {
            ...base,
            tabIndex: 0,
            className: ['af-row-clickable', base.className].filter(Boolean).join(' '),
            onClick: (event: MouseEvent<HTMLElement>) => {
              base.onClick?.(event);
              const target = event.target as HTMLElement;
              if (target.closest(INTERACTIVE)) return;
              onRowActivate(record);
            },
            onKeyDown: (event: KeyboardEvent<HTMLElement>) => {
              base.onKeyDown?.(event);
              if (event.key === 'Enter' && event.target === event.currentTarget) {
                onRowActivate(record);
              }
            },
          };
        }}
      />
    </ListState>
  );
}
