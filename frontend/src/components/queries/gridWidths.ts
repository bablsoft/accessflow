import { createContext, type CSSProperties } from 'react';

interface GridWidths {
  /** Widths the user chose, by column index. */
  widths: Readonly<Record<number, number>>;
  onResize: (column: number, width: number) => void;
  onReset: (column: number) => void;
}

/**
 * Read by the header alone. The cells take their width from a CSS variable, so a drag does not build
 * the table again on every move. Ant Design still renders its rows once the column has a new size.
 */
export const GridWidthsContext = createContext<GridWidths>({
  widths: {},
  onResize: () => {},
  onReset: () => {},
});

const variable = (column: number | string) => `--af-grid-col-${column}`;

/** Sets the variables, on an element around the table. */
export const widthVariables = (widths: GridWidths['widths']) =>
  Object.fromEntries(
    Object.entries(widths).map(([column, width]) => [variable(column), `${width}px`]),
  ) as CSSProperties;

/**
 * The same for every width; a variable that is not set leaves the column to size itself. The table
 * layout is `auto`, where `width` alone cannot make a column narrower than its content.
 */
export const cellWidth = (column: number): CSSProperties => {
  const width = `var(${variable(column)})`;
  return { width, minWidth: width, maxWidth: width };
};

/** The widths on screen, by column index. */
export const columnWidths = (root: HTMLElement | null): Record<number, number> =>
  Object.fromEntries(
    [...(root?.querySelectorAll<HTMLElement>('thead [data-column-menu]') ?? [])].map((button) => [
      button.dataset.columnMenu,
      button.closest('th')?.offsetWidth,
    ]),
  );
