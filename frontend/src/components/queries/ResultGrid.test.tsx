import { useState } from 'react';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { act, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { App as AntApp } from 'antd';
import '@/i18n';
import { EMPTY_GRID_VIEW } from '@/utils/resultGrid';
import { ResultGrid } from './ResultGrid';

const { copyTextMock } = vi.hoisted(() => ({ copyTextMock: vi.fn() }));
vi.mock('@/utils/clipboard', () => ({ copyText: copyTextMock }));

const COLUMNS = [
  { name: 'name', type: 'text' },
  { name: 'qty', type: 'int4' },
  { name: 'email', type: 'text', restricted: true },
];
const ROWS: unknown[][] = [
  ['pear', 10, '***'],
  ['apple', 9, '***'],
  ['plum', null, '***'],
];

const onPageChange = vi.fn();

function Harness({ canBulkCopy, rows }: { canBulkCopy: boolean; rows: unknown[][] }) {
  const [view, setView] = useState(EMPTY_GRID_VIEW);
  return (
    <AntApp>
      <ResultGrid
        columns={COLUMNS}
        rows={rows}
        canBulkCopy={canBulkCopy}
        view={view}
        onViewChange={setView}
        pagination={{ current: 2, pageSize: 50, total: 120, onChange: onPageChange }}
        footer={() => null}
      />
    </AntApp>
  );
}

const renderGrid = (canBulkCopy = true, rows = ROWS) =>
  render(<Harness canBulkCopy={canBulkCopy} rows={rows} />);

const header = (name: string) => screen.getByRole('columnheader', { name });
const button = (name: string | RegExp) => screen.getByRole('button', { name });
const bodyRows = () => [...document.querySelectorAll<HTMLElement>('tr.ant-table-row')];
const cells = (row: HTMLElement) => [...row.querySelectorAll<HTMLElement>('td[data-grid-cell]')];
const firstColumn = () => bodyRows().map((row) => cells(row)[0]?.textContent);
const cell = (text: string) => screen.getByRole('cell', { name: text });
const notice = () => screen.getByRole('status');

async function filter(column: string, value: string) {
  fireEvent.click(button(`Filter ${column}`));
  const input = await screen.findByRole('textbox', { name: `Filter ${column}` });
  fireEvent.change(input, { target: { value } });
  fireEvent.click(button('Apply'));
}

async function columnMenu(column: string, item: string) {
  fireEvent.click(button(`Options for column ${column}`));
  fireEvent.click(await screen.findByRole('menuitem', { name: new RegExp(item) }));
}

describe('ResultGrid', () => {
  beforeEach(() => {
    copyTextMock.mockReset().mockResolvedValue(true);
    onPageChange.mockReset();
  });

  it('shows values as text, NULL included, and keeps the lock of a masked column', () => {
    renderGrid();
    expect(cells(bodyRows()[2]!).map((td) => td.textContent)).toEqual(['plum', 'NULL', '***']);
    expect(within(header('email')).getByLabelText('Column masked by access policy')).toBeVisible();
    expect(notice()).toBeEmptyDOMElement();
  });

  it('sorts on a header click, both ways and back, with nulls last', () => {
    renderGrid();
    fireEvent.click(header('qty'));
    expect(firstColumn()).toEqual(['apple', 'pear', 'plum']);
    expect(header('qty')).toHaveAttribute('aria-sort', 'ascending');
    expect(notice()).toHaveTextContent('apply to the 3 of 3 rows on this page');
    fireEvent.click(header('qty'));
    expect(firstColumn()).toEqual(['pear', 'apple', 'plum']);
    fireEvent.click(header('qty'));
    expect(firstColumn()).toEqual(['pear', 'apple', 'plum']);
    expect(notice()).toBeEmptyDOMElement();
  });

  it('filters, says how many rows are left, stays on the page and clears', async () => {
    renderGrid();
    await filter('name', 'P');
    expect(bodyRows()).toHaveLength(3);
    await waitFor(() => expect(button('Filter name (active: P)')).toHaveFocus());
    fireEvent.click(button('Filter name (active: P)'));
    const input = await screen.findByRole('textbox', { name: 'Filter name' });
    expect(input).toHaveValue('P');
    fireEvent.change(input, { target: { value: 'pl' } });
    fireEvent.keyDown(input, { key: 'Enter', keyCode: 13 });
    expect(firstColumn()).toEqual(['apple', 'plum']);
    expect(notice()).toHaveTextContent('apply to the 2 of 3 rows on this page');
    // Enter reached neither the sortable header nor Ant Design's own filter, which resets the page.
    expect(header('name')).not.toHaveAttribute('aria-sort');
    expect(onPageChange).not.toHaveBeenCalled();
    fireEvent.click(button('Clear'));
    expect(bodyRows()).toHaveLength(3);
    expect(notice()).toBeEmptyDOMElement();
    // The button is gone, so the focus moves on to the grid.
    await waitFor(() => expect(document.activeElement).toHaveAttribute('data-grid-cell'));
  });

  it('says so when no row matches, and Reset takes the filter off', async () => {
    renderGrid();
    await filter('email', 'alice@');
    expect(bodyRows()).toHaveLength(0);
    expect(screen.getByText('No row on this page matches the filters')).toBeInTheDocument();
    fireEvent.click(button(/Filter email \(active/));
    fireEvent.click(await screen.findByRole('button', { name: 'Reset' }));
    expect(bodyRows()).toHaveLength(3);
  });

  it('closes the filter on Escape without applying it', async () => {
    renderGrid();
    fireEvent.click(button('Filter name'));
    const input = await screen.findByRole('textbox', { name: 'Filter name' });
    fireEvent.change(input, { target: { value: 'zzz' } });
    fireEvent.keyDown(input, { key: 'Escape' });
    expect(button('Filter name')).toHaveAttribute('aria-expanded', 'false');
    expect(button('Filter name')).toHaveFocus();
    expect(bodyRows()).toHaveLength(3);
  });

  it('moves the focus into the column menu, and back out of it on Escape', async () => {
    renderGrid();
    const trigger = button('Options for column name');
    trigger.focus();
    fireEvent.click(trigger);
    const pin = await screen.findByRole('menuitem', { name: /Pin to the left/ });
    await waitFor(() => expect(pin).toHaveFocus());
    fireEvent.keyDown(document.activeElement!, { key: 'Escape', keyCode: 27 });
    await waitFor(() => expect(trigger).toHaveAttribute('aria-expanded', 'false'));
    await waitFor(() => expect(trigger).toHaveFocus());
    expect(header('name')).not.toHaveAttribute('aria-sort');
  });

  it('pins a column to the left and unpins it', async () => {
    renderGrid();
    await columnMenu('qty', 'Pin to the left');
    expect(header('qty')).toHaveClass('ant-table-cell-fix');
    expect(firstColumn()).toEqual(['10', '9', 'NULL']);
    await waitFor(() => expect(button('Options for column qty')).toHaveFocus());
    await columnMenu('qty', 'Unpin');
    expect(header('qty')).not.toHaveClass('ant-table-cell-fix');
    expect(firstColumn()).toEqual(['pear', 'apple', 'plum']);
  });

  it('resizes from the keyboard, and resets from the menu and by double-click', async () => {
    renderGrid();
    const handle = screen.getByRole('separator', { name: 'Resize column name' });
    fireEvent.focus(handle);
    fireEvent.keyDown(handle, { key: 'End' });
    const column = 'var(--af-grid-col-0)';
    expect(header('name').style).toMatchObject({ width: column, minWidth: column, maxWidth: column });
    expect(cell('pear').style).toMatchObject({ width: column, minWidth: column, maxWidth: column });
    const width = () =>
      screen.getByRole('grid').closest<HTMLElement>('[style*="--af-grid-col"]')
        ?.style.getPropertyValue('--af-grid-col-0');
    expect(width()).toBe('800px');
    expect(handle).toHaveAttribute('aria-valuenow', '800');
    fireEvent.keyDown(handle, { key: 'ArrowLeft' });
    expect(width()).toBe('784px');
    expect(header('name')).not.toHaveAttribute('aria-sort');
    await columnMenu('name', 'Reset width');
    expect(width()).toBeUndefined();
    fireEvent.keyDown(handle, { key: 'Home' });
    expect(width()).toBe('60px');
    fireEvent.doubleClick(handle);
    expect(width()).toBeUndefined();
  });

  it('keeps the other columns as wide as they were, until no width is left', () => {
    const offsetWidth = vi.spyOn(HTMLElement.prototype, 'offsetWidth', 'get').mockReturnValue(300);
    renderGrid();
    const width = (column: number) =>
      screen
        .getByRole('grid')
        .closest<HTMLElement>('[style*="--af-grid-col"]')
        ?.style.getPropertyValue(`--af-grid-col-${column}`);
    const name = screen.getByRole('separator', { name: 'Resize column name' });
    const qty = screen.getByRole('separator', { name: 'Resize column qty' });
    fireEvent.keyDown(name, { key: 'Home' });
    expect([0, 1, 2].map(width)).toEqual(['60px', '300px', '300px']);
    offsetWidth.mockReturnValue(999);
    fireEvent.keyDown(qty, { key: 'End' });
    expect([0, 1, 2].map(width)).toEqual(['60px', '800px', '300px']);
    fireEvent.doubleClick(name);
    expect([0, 1, 2].map(width)).toEqual(['', '800px', '300px']);
    fireEvent.doubleClick(qty);
    expect([0, 1, 2].map(width)).toEqual([undefined, undefined, undefined]);
    offsetWidth.mockRestore();
  });

  it('copies a cell with the shortcut, NULL as an empty string', async () => {
    renderGrid(false);
    fireEvent.keyDown(cell('pear'), { key: 'c', ctrlKey: true });
    expect(copyTextMock).toHaveBeenLastCalledWith('pear');
    expect(await screen.findByText('Copied')).toBeInTheDocument();
    fireEvent.keyDown(cell('NULL'), { key: 'C', metaKey: true });
    expect(copyTextMock).toHaveBeenLastCalledWith('');
    fireEvent.keyDown(cell('pear'), { key: 'c' });
    expect(copyTextMock).toHaveBeenCalledTimes(2);
  });

  it('takes the shortcut by the place of the key on a keyboard with another script', () => {
    renderGrid(false);
    fireEvent.keyDown(cell('pear'), { key: 'j', code: 'KeyC', ctrlKey: true });
    expect(copyTextMock).not.toHaveBeenCalled();
    fireEvent.keyDown(cell('pear'), { key: 'с', code: 'KeyC', ctrlKey: true });
    expect(copyTextMock).toHaveBeenLastCalledWith('pear');
  });

  it('leaves the shortcut to the browser while text is selected', () => {
    renderGrid();
    const selection = vi
      .spyOn(window, 'getSelection')
      .mockReturnValue({ toString: () => 'pe' } as Selection);
    expect(fireEvent.keyDown(cell('pear'), { key: 'c', ctrlKey: true })).toBe(true);
    expect(copyTextMock).not.toHaveBeenCalled();
    selection.mockRestore();
  });

  it('reports a copy the browser refused', async () => {
    copyTextMock.mockResolvedValue(false);
    renderGrid();
    fireEvent.keyDown(cell('pear'), { key: 'c', ctrlKey: true });
    expect(await screen.findByText('Could not copy to the clipboard')).toBeInTheDocument();
  });

  it('copies a cell, a row and a column from the right-click menu', async () => {
    renderGrid();
    for (const [item, text] of [
      ['Copy cell', '9'],
      ['Copy row', 'apple\t9\t***'],
      ['Copy column', '10\n9\n'],
    ] as const) {
      fireEvent.contextMenu(cell('9'), { clientX: 40, clientY: 50 });
      fireEvent.click(await screen.findByRole('menuitem', { name: item }));
      expect(copyTextMock).toHaveBeenLastCalledWith(text);
      expect(cell('9')).toHaveFocus();
    }
  });

  it('copies rows and columns as shown: filtered, sorted, masked and in column order', async () => {
    renderGrid();
    await filter('name', 'pl');
    fireEvent.click(header('name'));
    fireEvent.click(header('name'));
    await columnMenu('email', 'Pin to the left');
    fireEvent.click(screen.getAllByRole('button', { name: 'Copy row' })[0]!);
    expect(copyTextMock).toHaveBeenLastCalledWith('***\tplum\t');
    await columnMenu('name', 'Copy column');
    expect(copyTextMock).toHaveBeenLastCalledWith('plum\napple');
  });

  it('offers no row or column copy without the permission to export', async () => {
    renderGrid(false);
    expect(screen.queryByRole('button', { name: 'Copy row' })).not.toBeInTheDocument();
    fireEvent.click(button('Options for column name'));
    await screen.findByRole('menuitem', { name: /Pin to the left/ });
    expect(screen.queryByRole('menuitem', { name: /Copy column/ })).not.toBeInTheDocument();
    fireEvent.contextMenu(cell('pear'));
    expect(await screen.findByRole('menuitem', { name: 'Copy cell' })).toBeInTheDocument();
    expect(screen.queryByRole('menuitem', { name: /Copy (row|column)/ })).not.toBeInTheDocument();
  });

  it('has one tab stop, moved with the arrow keys, Home and End', () => {
    renderGrid();
    const stops = () => [
      ...document.querySelectorAll<HTMLElement>('tbody [data-grid-cell][tabindex="0"]'),
    ];
    const press = (key: string, init = {}) =>
      fireEvent.keyDown(document.activeElement!, { key, ...init });
    expect(stops()).toHaveLength(1);
    act(() => stops()[0]!.focus());
    expect(document.activeElement).toHaveAccessibleName('Copy row');
    press('ArrowRight');
    expect(cell('pear')).toHaveFocus();
    press('ArrowDown');
    expect(cell('apple')).toHaveFocus();
    press('End');
    press('Home');
    press('ArrowLeft');
    expect(document.activeElement).toHaveAccessibleName('Copy row');
    press('ArrowRight');
    press('ArrowUp');
    press('ArrowUp');
    expect(cell('pear')).toHaveFocus();
    press('ArrowRight', { shiftKey: true });
    press('x');
    expect(cell('pear')).toHaveFocus();
    expect(stops()).toEqual([cell('pear')]);
  });

  it('gives the tab stop to another cell when its row is filtered out', async () => {
    renderGrid(false);
    act(() => cell('pear').focus());
    await filter('name', 'plum');
    expect(cell('plum')).toHaveAttribute('tabindex', '0');
  });

  it('scrolls a focused cell out from under the pinned columns', () => {
    renderGrid();
    const scroller = document.querySelector('.ant-table-content')!;
    scroller.scrollLeft = 100;
    const [pear, ten] = cells(bodyRows()[0]!);
    ten!.getBoundingClientRect = () => ({ left: 10 }) as DOMRect;
    bodyRows()[0]!.querySelector('td')!.getBoundingClientRect = () => ({ right: 40 }) as DOMRect;
    act(() => pear!.focus());
    fireEvent.keyDown(pear!, { key: 'ArrowRight' });
    expect(ten).toHaveFocus();
    expect(scroller.scrollLeft).toBe(70);
  });
});
