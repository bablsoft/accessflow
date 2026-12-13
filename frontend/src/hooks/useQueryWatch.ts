import { useEffect } from 'react';
import { websocketManager } from '@/realtime/websocketManager';

/**
 * Keeps a per-query realtime watch open while the calling page is mounted, so a reader who is
 * neither the submitter nor a plan reviewer still sees decisions and status changes live. The
 * manager's default invalidations do the refetching; this only tells the server who is looking.
 */
export function useQueryWatch(queryId: string | undefined): void {
  useEffect(() => {
    if (!queryId) return;
    return websocketManager.watchQuery(queryId);
  }, [queryId]);
}
