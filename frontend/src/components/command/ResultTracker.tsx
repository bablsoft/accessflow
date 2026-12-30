import { useLayoutEffect, type RefObject } from 'react';
import { useCommandState } from 'cmdk';
import { useTranslation } from 'react-i18next';

interface ResultTrackerProps {
  listRef: RefObject<HTMLDivElement | null>;
  /** The user picked a row since they last typed, so the selection is theirs. */
  movedRef: RefObject<boolean>;
  onSelectFirst: (value: string) => void;
  /** The search is over, so the number of rows is final. */
  settled: boolean;
}

/**
 * Keeps the first row selected while results arrive. cmdk selects the first row it gets and stays on
 * it, and that is whichever list answered first: often one far below the visible rows. Also tells
 * screen readers how many rows there are. Must be inside the `Command`, for its row count.
 */
export function ResultTracker({ listRef, movedRef, onSelectFirst, settled }: ResultTrackerProps) {
  const { t } = useTranslation();
  const count = useCommandState((state) => state.filtered.count);

  useLayoutEffect(() => {
    if (movedRef.current) return;
    const first = listRef.current?.querySelector('[cmdk-item]')?.getAttribute('data-value');
    if (first) onSelectFirst(first);
  }, [count, listRef, movedRef, onSelectFirst]);

  // Mounted with the open palette: the next opening starts at the first row again.
  useLayoutEffect(
    () => () => {
      movedRef.current = false;
    },
    [movedRef],
  );

  return (
    <div className="af-visually-hidden" aria-live="polite">
      {settled && t('command.results_count', { count })}
    </div>
  );
}
