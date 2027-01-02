import { useShortcut } from '@/shortcuts/useShortcut';

export interface TriageKeyHandlers {
  /** Ids of the rows on screen, in order. */
  ids: string[];
  activeId: string | null;
  onActiveChange: (id: string) => void;
  onOpen?: (id: string) => void;
  onApprove?: (id: string) => void;
  onReject?: (id: string) => void;
  enabled?: boolean;
}

/** Has its own Enter: a sortable header (#1506), a button or link inside a row (#1514). */
const OWN_ENTER = '.ant-table-column-has-sorters, a[href], button, [role="button"]';

/**
 * Keyboard triage for a review queue: `J`/`K` (or the arrow keys) move, `Enter` opens, `A`
 * approves, `R` rejects. When the keys are left alone is decided by `ShortcutProvider`;
 * callers also turn them off while a guided tour is open.
 */
export function useTriageKeys({
  ids,
  activeId,
  onActiveChange,
  onOpen,
  onApprove,
  onReject,
  enabled = true,
}: TriageKeyHandlers): void {
  const index = activeId === null ? -1 : ids.indexOf(activeId);
  const move = (delta: number) => {
    if (ids.length === 0) return;
    const next = index < 0 ? 0 : Math.min(Math.max(index + delta, 0), ids.length - 1);
    onActiveChange(ids[next] as string);
  };
  const act = (action: ((id: string) => void) | undefined) => {
    if (index < 0 || !action) return false;
    action(activeId as string);
  };

  useShortcut('review.next', () => move(1), { enabled });
  useShortcut('review.previous', () => move(-1), { enabled });
  useShortcut(
    'review.open',
    (event) =>
      (event.target as HTMLElement | null)?.closest?.(OWN_ENTER) ? false : act(onOpen),
    { enabled: enabled && onOpen !== undefined },
  );
  useShortcut('review.approve', () => act(onApprove), {
    enabled: enabled && onApprove !== undefined,
  });
  useShortcut('review.reject', () => act(onReject), {
    enabled: enabled && onReject !== undefined,
  });
}

/** The row to select once `removedId` leaves the list: the one after it, else the one before. */
export function nextActiveId(ids: string[], removedId: string): string | null {
  const index = ids.indexOf(removedId);
  if (index < 0) return null;
  return ids[index + 1] ?? ids[index - 1] ?? null;
}
