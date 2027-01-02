import { use, useRef, useState, type KeyboardEvent, type SyntheticEvent, type ThHTMLAttributes } from 'react';
import { Button, Dropdown, Input, Popover, Tooltip, type InputRef } from 'antd';
import {
  CopyOutlined,
  FilterFilled,
  FilterOutlined,
  LockOutlined,
  MoreOutlined,
  PushpinOutlined,
  UndoOutlined,
} from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import { ResizeHandle } from '@/components/layout';
import type { QueryResultColumn } from '@/types/api';
import { MAX_COLUMN_WIDTH, MIN_COLUMN_WIDTH } from '@/utils/resultGrid';
import { GridWidthsContext } from './gridWidths';

/** The header cell sorts on click and on Enter; the controls inside it must not. */
const stopClick = (event: SyntheticEvent) => event.stopPropagation();
/** Only Enter: an open menu listens for Escape and Tab on the window. */
const stopEnter = (event: KeyboardEvent) => {
  if (event.key === 'Enter') event.stopPropagation();
};

interface ColumnFilterProps {
  column: string;
  value: string;
  onChange: (value: string) => void;
}

/**
 * Not Ant Design's `filterDropdown`: confirming that one also calls `pagination.onChange(1)`, which
 * would fetch another page, and its trigger has no name and cannot be reached from the keyboard.
 */
function ColumnFilter({ column, value, onChange }: ColumnFilterProps) {
  const { t } = useTranslation();
  const [open, setOpen] = useState(false);
  const [draft, setDraft] = useState(value);
  const input = useRef<InputRef>(null);
  const button = useRef<HTMLButtonElement>(null);

  const close = () => {
    setOpen(false);
    button.current?.focus();
  };
  const apply = (next: string) => {
    onChange(next);
    close();
  };
  const onOpenChange = (next: boolean) => {
    if (next) setDraft(value);
    setOpen(next);
  };
  const onKeyDown = (event: KeyboardEvent) => {
    if (event.key === 'Escape') close();
  };

  return (
    <Popover
      trigger="click"
      placement="bottom"
      open={open}
      onOpenChange={onOpenChange}
      afterOpenChange={(shown) => shown && input.current?.focus()}
      destroyOnHidden
      content={
        <div
          role="group"
          aria-label={t('queries.detail.grid.filter_column', { column })}
          className="af-result-grid-filter"
          onKeyDown={onKeyDown}
        >
          <Input
            ref={input}
            size="small"
            value={draft}
            aria-label={t('queries.detail.grid.filter_column', { column })}
            placeholder={t('queries.detail.grid.filter_placeholder')}
            onChange={(e) => setDraft(e.target.value)}
            onPressEnter={() => apply(draft)}
          />
          <div className="u-flex u-justify-between u-gap-2">
            <Button size="small" type="text" onClick={() => apply('')}>
              {t('queries.detail.grid.filter_reset')}
            </Button>
            <Button size="small" type="primary" onClick={() => apply(draft)}>
              {t('queries.detail.grid.filter_apply')}
            </Button>
          </div>
        </div>
      }
    >
      {/* The popover describes its trigger with the whole panel. The span keeps that off the button. */}
      <span>
        <Button
          ref={button}
          type="text"
          size="small"
          className={value ? 'u-fg-accent' : undefined}
          icon={value ? <FilterFilled /> : <FilterOutlined />}
          aria-expanded={open}
          aria-label={
            value
              ? t('queries.detail.grid.filter_column_active', { column, value })
              : t('queries.detail.grid.filter_column', { column })
          }
        />
      </span>
    </Popover>
  );
}

interface ResultGridTitleProps {
  column: QueryResultColumn;
  index: number;
  filter: string;
  pinned: boolean;
  onFilter: (value: string) => void;
  onTogglePin: () => void;
  /** Absent when the export decision does not allow bulk copy. */
  onCopyColumn?: () => void;
  /** Whenever the column menu closes: a choice, Escape or a click elsewhere. */
  onMenuClose: () => void;
}

/**
 * Name, type and controls of one column. Ant Design renders every title a second time in a hidden
 * row that measures the columns, so what is open is state of the instance, never of the grid.
 */
export function ResultGridTitle({
  column,
  index,
  filter,
  pinned,
  onFilter,
  onTogglePin,
  onCopyColumn,
  onMenuClose,
}: ResultGridTitleProps) {
  const { t } = useTranslation();
  const { widths, onReset } = use(GridWidthsContext);
  const [menuOpen, setMenuOpen] = useState(false);
  return (
    <span className="af-result-grid-title">
      <span className="af-result-grid-name u-mono u-text-2xs" title={`${column.name} ${column.type}`}>
        {column.name} <span className="muted">{column.type}</span>
      </span>
      {column.restricted ? (
        <Tooltip title={t('queries.detail.column_masked_tooltip')}>
          <LockOutlined
            aria-label={t('queries.detail.column_masked_tooltip')}
            className="u-fg-warning"
          />
        </Tooltip>
      ) : null}
      {/* React events of the popover and the menu pass through here as well. */}
      <span
        role="presentation"
        className="af-result-grid-controls"
        onClick={stopClick}
        onKeyDown={stopEnter}
      >
        <ColumnFilter column={column.name} value={filter} onChange={onFilter} />
        <Dropdown
          trigger={['click']}
          autoFocus
          open={menuOpen}
          onOpenChange={(open) => {
            setMenuOpen(open);
            if (!open) onMenuClose();
          }}
          menu={{
            items: [
              {
                key: 'pin',
                icon: <PushpinOutlined />,
                label: pinned ? t('queries.detail.grid.unpin') : t('queries.detail.grid.pin_left'),
                onClick: onTogglePin,
              },
              ...(onCopyColumn
                ? [
                    {
                      key: 'copy',
                      icon: <CopyOutlined />,
                      label: t('queries.detail.grid.copy_column'),
                      onClick: onCopyColumn,
                    },
                  ]
                : []),
              {
                key: 'reset-width',
                icon: <UndoOutlined />,
                label: t('queries.detail.grid.reset_width'),
                disabled: widths[index] === undefined,
                onClick: () => onReset(index),
              },
            ],
          }}
        >
          <Button
            data-column-menu={index}
            type="text"
            size="small"
            icon={<MoreOutlined />}
            aria-haspopup="menu"
            aria-expanded={menuOpen}
            aria-label={t('queries.detail.grid.column_menu', { column: column.name })}
          />
        </Dropdown>
      </span>
    </span>
  );
}

export interface GridHeaderCellProps extends ThHTMLAttributes<HTMLTableCellElement> {
  /** Absent on the column that holds the copy buttons. */
  grid?: { index: number; name: string };
}

/** The `th` of the grid: Ant Design's sortable header plus an accessible name and a resize handle. */
export function GridHeaderCell({ grid, children, ...rest }: GridHeaderCellProps) {
  const { t } = useTranslation();
  const { widths, onResize, onReset } = use(GridWidthsContext);
  const cell = useRef<HTMLTableCellElement>(null);
  // A column nobody resized has no stored width, so the handle reports the one on screen.
  const [measured, setMeasured] = useState(MIN_COLUMN_WIDTH);
  if (!grid) return <th {...rest}>{children}</th>;
  return (
    <th {...rest} ref={cell} aria-label={grid.name}>
      {children}
      <span
        role="presentation"
        className="af-result-grid-resize"
        onFocus={() => setMeasured(cell.current?.offsetWidth ?? MIN_COLUMN_WIDTH)}
        onClick={stopClick}
        onKeyDown={stopEnter}
      >
        <ResizeHandle
          value={widths[grid.index] ?? measured}
          min={MIN_COLUMN_WIDTH}
          max={MAX_COLUMN_WIDTH}
          initial={measured}
          side="start"
          onChange={(width) => onResize(grid.index, width)}
          onReset={() => onReset(grid.index)}
          label={t('queries.detail.grid.resize_column', { column: grid.name })}
        />
      </span>
    </th>
  );
}
