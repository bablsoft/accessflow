/** Pure logic of the results grid (#1500). It only ever sees the page that is already on screen. */

export type SortOrder = 'ascend' | 'descend';

/** What the user did to the grid. Columns are identified by their index in the result. */
export interface ResultGridView {
  sort: { column: number; order: SortOrder } | null;
  filters: Readonly<Record<number, string>>;
  pinned: readonly number[];
  /** Widths somebody chose, by column index. */
  widths: Readonly<Record<number, number>>;
  /** What the columns measured when the first width was chosen, so that the others stay as they were. */
  heldWidths: Readonly<Record<number, number>>;
}

export const EMPTY_GRID_VIEW: ResultGridView = {
  sort: null,
  filters: {},
  pinned: [],
  widths: {},
  heldWidths: {},
};

export const MIN_COLUMN_WIDTH = 60;
export const MAX_COLUMN_WIDTH = 800;

const collator = new Intl.Collator(undefined, { numeric: true });

const isNull = (value: unknown): value is null | undefined => value === null || value === undefined;

/** The text a cell shows. */
export function cellText(value: unknown): string {
  if (isNull(value)) return 'NULL';
  if (typeof value === 'object') return JSON.stringify(value);
  return String(value);
}

/** The text a cell copies: what it shows, except that NULL is an empty string. */
export function cellCopyText(value: unknown): string {
  return isNull(value) ? '' : cellText(value);
}

/** Orders two cells for a sort in `order`. NULL comes last in both directions. */
export function compareCells(a: unknown, b: unknown, order: SortOrder = 'ascend'): number {
  if (isNull(a) || isNull(b)) return Number(isNull(a)) - Number(isNull(b));
  const ascending =
    typeof a === 'number' && typeof b === 'number' && Number.isFinite(a) && Number.isFinite(b)
      ? a - b
      : collator.compare(cellText(a), cellText(b));
  return order === 'ascend' ? ascending : -ascending;
}

export function matchesFilter(value: unknown, needle: string): boolean {
  return cellText(value).toLowerCase().includes(needle.toLowerCase());
}

/** Keeps a value inside its cell when it is pasted into a spreadsheet. */
const singleLine = (value: unknown) => cellCopyText(value).replace(/\r\n|[\t\r\n]/g, ' ');

export function rowToTsv(row: readonly unknown[], columnOrder: readonly number[]): string {
  return columnOrder.map((index) => singleLine(row[index])).join('\t');
}

export function columnToText(rows: readonly (readonly unknown[])[], columnIndex: number): string {
  return rows.map((row) => singleLine(row[columnIndex])).join('\n');
}

export function clampColumnWidth(px: number): number {
  return Math.min(MAX_COLUMN_WIDTH, Math.max(MIN_COLUMN_WIDTH, Math.round(px)));
}

/** A row of the page, with its position in it as a stable key. */
export interface GridRow {
  key: number;
  cells: readonly unknown[];
}

/** The rows to show, filtered and sorted. Copying reads the same list, so it matches the screen. */
export function visibleRows(rows: readonly (readonly unknown[])[], view: Pick<ResultGridView, 'sort' | 'filters'>): GridRow[] {
  const filters = Object.entries(view.filters);
  const shown = rows
    .map((cells, key) => ({ key, cells }))
    .filter(({ cells }) =>
      filters.every(([column, needle]) => matchesFilter(cells[Number(column)], needle)),
    );
  const { sort } = view;
  if (!sort) return shown;
  return shown.sort((a, b) => compareCells(a.cells[sort.column], b.cells[sort.column], sort.order));
}

/** Column indexes in the order they are shown: pinned ones first, each group in result order. */
export function columnOrder(count: number, pinned: readonly number[]): number[] {
  const all = Array.from({ length: count }, (_, index) => index);
  return [...all.filter((i) => pinned.includes(i)), ...all.filter((i) => !pinned.includes(i))];
}

/** Without `key` in the record. */
export function withoutKey<T>(record: Readonly<Record<number, T>>, key: number): Record<number, T> {
  const next = { ...record };
  delete next[key];
  return next;
}
