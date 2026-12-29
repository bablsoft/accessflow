import { useQueries, type QueryKey } from '@tanstack/react-query';
import { apiRequestKeys, getApiRequest } from '@/api/apiRequests';
import { deploymentKeys, getDeploymentRequest } from '@/api/deploymentRequests';
import { getQuery, queryKeys } from '@/api/queries';
import { getRequestGroup, requestGroupKeys } from '@/api/requestGroups';
import type {
  ApiRequest,
  DeploymentRequest,
  QueryDetail,
  RequestGroup,
  ReviewProgress,
} from '@/types/api';
import { myRequestRowKey, type MyRequestKind, type MyRequestRow } from '@/utils/myRequests';
import { isChangesRequested } from '@/utils/reviewApprovers';

type ReviewedKind = Exclude<MyRequestKind, 'access'>;
type ReviewDetail = QueryDetail | ApiRequest | DeploymentRequest | RequestGroup;

export type MyRequestReview =
  | { state: 'loading' }
  | { state: 'error' }
  | {
      state: 'ready';
      progress: ReviewProgress | null;
      changesRequested: boolean;
      /** When the submitter may next nudge; null where there is no nudge (request groups). */
      nudgeAvailableAt: string | null;
    };

function detailQuery(
  kind: ReviewedKind,
  id: string,
): { queryKey: QueryKey; queryFn: () => Promise<ReviewDetail> } {
  switch (kind) {
    case 'query':
      return { queryKey: queryKeys.detail(id), queryFn: () => getQuery(id) };
    case 'api':
      return { queryKey: apiRequestKeys.detail(id), queryFn: () => getApiRequest(id) };
    case 'deployment':
      return { queryKey: deploymentKeys.detail(id), queryFn: () => getDeploymentRequest(id) };
    case 'group':
      return { queryKey: requestGroupKeys.detail(id), queryFn: () => getRequestGroup(id) };
  }
}

/**
 * Who each request is waiting on, by `myRequestRowKey`. `review_progress` is only on the detail
 * reads, so pass the rows that are on screen: every `PENDING_REVIEW` row costs one request (shared
 * with the detail page's cache entry) and no other row costs any.
 */
export function useMyRequestReviews(
  visibleRows: readonly MyRequestRow[],
): ReadonlyMap<string, MyRequestReview> {
  const pending = visibleRows.flatMap((row) =>
    row.kind !== 'access' && row.status === 'PENDING_REVIEW'
      ? [{ key: myRequestRowKey(row), kind: row.kind, id: row.id }]
      : [],
  );
  return useQueries({
    queries: pending.map(({ kind, id }) => detailQuery(kind, id)),
    combine: (results) =>
      new Map(
        pending.flatMap(({ key }, i): [string, MyRequestReview][] => {
          const result = results[i];
          if (!result?.data) return [[key, { state: result?.isError ? 'error' : 'loading' }]];
          // Decided since the list was read: it waits on nobody.
          if (result.data.status !== 'PENDING_REVIEW') return [];
          return [
            [
              key,
              {
                state: 'ready',
                progress: result.data.review_progress ?? null,
                changesRequested:
                  'review_decisions' in result.data && isChangesRequested(result.data),
                nudgeAvailableAt:
                  ('nudge_available_at' in result.data && result.data.nudge_available_at) || null,
              },
            ],
          ];
        }),
      ),
  });
}
