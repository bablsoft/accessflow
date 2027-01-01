import { describe, expect, it } from 'vitest';
import {
  cellCopyText,
  cellText,
  clampColumnWidth,
  columnOrder,
  columnToText,
  compareCells,
  EMPTY_GRID_VIEW,
  matchesFilter,
  rowToTsv,
  visibleRows,
  withoutKey,
  type SortOrder,
} from './resultGrid';

const sorted = (values: unknown[], order: SortOrder) =>
  [...values].sort((a, b) => compareCells(a, b, order));

describe('cellText and cellCopyText', () => {
  it('shows NULL but copies an empty string', () => {
    expect([cellText(null), cellText(undefined)]).toEqual(['NULL', 'NULL']);
    expect([cellCopyText(null), cellCopyText(undefined)]).toEqual(['', '']);
  });

  it('renders objects as JSON and everything else as text', () => {
    for (const format of [cellText, cellCopyText]) {
      expect(format({ a: [1] })).toBe('{"a":[1]}');
      expect(format(0)).toBe('0');
      expect(format(false)).toBe('false');
      expect(format('***')).toBe('***');
    }
  });
});

describe('compareCells', () => {
  it('orders numbers by value, negative ones included', () => {
    expect(sorted([10, 9, -5, -10], 'ascend')).toEqual([-10, -5, 9, 10]);
    expect(sorted([10, 9, -5, -10], 'descend')).toEqual([10, 9, -5, -10]);
  });

  it('orders text by its digits, not character by character', () => {
    expect(sorted(['item10', 'item9', 'item1'], 'ascend')).toEqual(['item1', 'item9', 'item10']);
  });

  it('compares mixed types, non-finite numbers and objects as text', () => {
    expect(sorted(['b', 2, 'a', 1], 'ascend')).toEqual([1, 2, 'a', 'b']);
    expect(compareCells(NaN, 1)).toBeGreaterThan(0);
    expect(sorted([{ a: 2 }, { a: 1 }], 'ascend')).toEqual([{ a: 1 }, { a: 2 }]);
  });

  it('keeps nulls last in both directions', () => {
    expect(sorted([null, 2, null, 1], 'ascend')).toEqual([1, 2, null, null]);
    expect(sorted([null, 2, null, 1], 'descend')).toEqual([2, 1, null, null]);
    expect(compareCells(null, undefined)).toBe(0);
  });
});

describe('matchesFilter', () => {
  it('finds a substring whatever its case', () => {
    expect(matchesFilter('Alice Smith', 'SMITH')).toBe(true);
    expect(matchesFilter('Alice Smith', 'bob')).toBe(false);
  });

  it('sees what the cell shows: NULL and masked values', () => {
    expect(matchesFilter(null, 'null')).toBe(true);
    expect(matchesFilter('***', '**')).toBe(true);
    expect(matchesFilter({ city: 'Yerevan' }, 'yerevan')).toBe(true);
  });
});

describe('copied text', () => {
  it('joins a row with tabs in the given column order', () => {
    expect(rowToTsv(['a', null, 3], [2, 0, 1])).toBe('3\ta\t');
  });

  it('turns tabs and line breaks inside a value into one space each', () => {
    expect(rowToTsv(['a\tb', 'c\r\nd', 'e\nf\rg'], [0, 1, 2])).toBe('a b\tc d\te f g');
    expect(columnToText([['x\ny'], [null], ['z']], 0)).toBe('x y\n\nz');
  });
});

describe('clampColumnWidth', () => {
  it('rounds and keeps the width between 60 and 800', () => {
    expect([10, 59.6, 120.4, 5000].map(clampColumnWidth)).toEqual([60, 60, 120, 800]);
  });
});

describe('visibleRows', () => {
  const rows = [
    ['b', 2],
    ['a', 1],
    ['ab', 1],
  ];

  it('returns the page as it is without a view', () => {
    expect(visibleRows(rows, EMPTY_GRID_VIEW).map((r) => r.key)).toEqual([0, 1, 2]);
  });

  it('requires every filter and sorts what is left, without touching the input', () => {
    const view = {
      ...EMPTY_GRID_VIEW,
      filters: { 0: 'b' },
      sort: { column: 0, order: 'ascend' as const },
    };
    expect(visibleRows(rows, view).map((r) => r.cells[0])).toEqual(['ab', 'b']);
    expect(visibleRows(rows, { ...view, filters: { 0: 'b', 1: '2' } })).toHaveLength(1);
    expect(rows.map((r) => r[0])).toEqual(['b', 'a', 'ab']);
  });

  it('keeps the result order of equal rows', () => {
    const view = { ...EMPTY_GRID_VIEW, sort: { column: 1, order: 'descend' as const } };
    expect(visibleRows(rows, view).map((r) => r.key)).toEqual([0, 1, 2]);
  });
});

describe('columnOrder', () => {
  it('puts pinned columns first and keeps the result order within each group', () => {
    expect(columnOrder(4, [3, 1])).toEqual([1, 3, 0, 2]);
    expect(columnOrder(2, [])).toEqual([0, 1]);
  });

  it('removes a key without touching the original', () => {
    const widths = { 0: 100, 1: 200 };
    expect(withoutKey(widths, 0)).toEqual({ 1: 200 });
    expect(widths).toEqual({ 0: 100, 1: 200 });
  });
});
