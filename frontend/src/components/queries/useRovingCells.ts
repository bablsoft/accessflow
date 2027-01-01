import { useLayoutEffect, type FocusEvent, type KeyboardEvent, type RefObject } from 'react';

const CELL = '[data-grid-cell]';

/** Class of the cells that stay in place while the table scrolls sideways. */
export const PINNED_CELL = 'af-result-grid-pinned';

/** The focusable part of a table cell: the cell itself, or the button it holds. */
const gridCell = (td: Element | null | undefined) =>
  td?.matches(CELL) ? (td as HTMLElement) : td?.querySelector<HTMLElement>(CELL);

/** Scrolls a focused cell out from under the pinned columns, which the browser does not know about. */
function revealBesidePinned(td: HTMLElement) {
  if (td.classList.contains(PINNED_CELL)) return;
  const pinned = td.parentElement?.querySelectorAll<HTMLElement>(`td.${PINNED_CELL}`);
  const last = pinned?.[pinned.length - 1];
  const scroller = td.closest('.ant-table-content');
  if (!last || !scroller) return;
  const hidden = last.getBoundingClientRect().right - td.getBoundingClientRect().left;
  if (hidden > 0) scroller.scrollLeft -= hidden;
}

/**
 * Gives a table one tab stop and moves it with the arrow keys, Home and End. A page can hold
 * thousands of cells, so the stop is moved on the elements: nothing renders again. Every element
 * marked `data-grid-cell` must be rendered with a constant `tabIndex={-1}`.
 */
export function useRovingCells(root: RefObject<HTMLElement | null>) {
  // Runs after every render, because paging, sorting and filtering can remove the cell that held it.
  useLayoutEffect(() => {
    if (root.current?.querySelector(`${CELL}[tabindex="0"]`)) return;
    root.current?.querySelector(CELL)?.setAttribute('tabindex', '0');
  });

  const onFocus = (event: FocusEvent) => {
    const cell = event.target.closest(CELL);
    if (!cell) return;
    root.current
      ?.querySelectorAll(`${CELL}[tabindex="0"]`)
      .forEach((other) => other.setAttribute('tabindex', '-1'));
    cell.setAttribute('tabindex', '0');
  };

  const onKeyDown = (event: KeyboardEvent) => {
    if (event.ctrlKey || event.metaKey || event.altKey || event.shiftKey) return;
    const td = (event.target as Element).closest(CELL)?.closest('td');
    const row = td?.parentElement;
    if (!td || !row) return;
    let next: Element | null | undefined;
    if (event.key === 'ArrowRight') next = td.nextElementSibling;
    else if (event.key === 'ArrowLeft') next = td.previousElementSibling;
    else if (event.key === 'ArrowDown') next = row.nextElementSibling?.children[td.cellIndex];
    else if (event.key === 'ArrowUp') next = row.previousElementSibling?.children[td.cellIndex];
    else if (event.key === 'Home') next = row.firstElementChild;
    else if (event.key === 'End') next = row.lastElementChild;
    else return;
    event.preventDefault();
    const cell = gridCell(next);
    if (!cell) return;
    cell.focus();
    revealBesidePinned(cell.closest('td')!);
  };

  return { onFocus, onKeyDown };
}
