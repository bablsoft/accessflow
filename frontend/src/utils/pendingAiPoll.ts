export const PENDING_AI_POLL_MS = 3_000;

/**
 * `refetchInterval` for a request's detail page while it waits in `PENDING_AI` (#580). The WebSocket
 * push is not enough: API requests have none, and with AI off the request moves on so fast that the
 * push can arrive during the page's first load, when TanStack Query ignores an invalidation.
 */
export function pendingAiPoll(status: string | undefined): number | false {
  return status === 'PENDING_AI' ? PENDING_AI_POLL_MS : false;
}
