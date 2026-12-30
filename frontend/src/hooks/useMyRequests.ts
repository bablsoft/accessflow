import { useMemo } from 'react';
import { useInfiniteQuery, type QueryKey } from '@tanstack/react-query';
import type { TFunction } from 'i18next';
import { useTranslation } from 'react-i18next';
import { accessRequestKeys, listMyAccessRequests } from '@/api/accessRequests';
import { apiRequestKeys, listApiRequests } from '@/api/apiRequests';
import { deploymentKeys, listDeploymentRequests } from '@/api/deploymentRequests';
import { listQueries, queryKeys } from '@/api/queries';
import { listRequestGroups, requestGroupKeys } from '@/api/requestGroups';
import { useGovernanceDomains } from '@/hooks/useGovernanceDomains';
import { useAuthStore } from '@/store/authStore';
import type { PageEnvelope } from '@/types/api';
import {
  accessRequestToRow,
  apiRequestToRow,
  deploymentToRow,
  mergeMyRequests,
  MY_REQUEST_KINDS,
  queryToRow,
  requestGroupToRow,
  type MyRequestKind,
  type MyRequestRow,
} from '@/utils/myRequests';

export const MY_REQUESTS_FETCH_SIZE = 50;

export interface MyRequestKindError {
  kind: MyRequestKind;
  error: unknown;
  /** The kind is being read again; its error stays listed until that read succeeds. */
  retrying: boolean;
  /**
   * Whether `recentRows` lacks this kind or may show it out of date. Not so when only *Load older*
   * failed, nor while a kind that has its newest page is read again: opening another page after a
   * failed *Load older* does exactly that, and forgets that the failure was an older page's.
   */
  affectsRecentRows: boolean;
  retry: () => void;
}

export interface MyRequests {
  rows: MyRequestRow[];
  /**
   * The newest page of each kind, in no order across kinds. Unlike `rows` it is not cut at the
   * watermark, so one kind's long history never hides another kind's row, and *Load older* does
   * not change it.
   */
  recentRows: MyRequestRow[];
  /**
   * The kinds offered as a filter: those this organization governs, plus access requests while the
   * user has any even though the organization no longer offers the surface.
   */
  kinds: MyRequestKind[];
  /** True until every kind has answered once, successfully or not. */
  loading: boolean;
  hasMore: boolean;
  loadingOlder: boolean;
  loadOlder: () => void;
  errors: MyRequestKindError[];
}

interface KindSource<T> {
  enabled: boolean;
  queryKey: QueryKey;
  fetchPage: (page: number) => Promise<PageEnvelope<T>>;
  toRow: (item: T, t: TFunction) => MyRequestRow;
}

function useKind<T>({ enabled, queryKey, fetchPage, toRow }: KindSource<T>) {
  const { t } = useTranslation();
  const query = useInfiniteQuery({
    queryKey,
    queryFn: ({ pageParam }) => fetchPage(pageParam),
    initialPageParam: 0,
    getNextPageParam: (last) => (last.page + 1 < last.total_pages ? last.page + 1 : undefined),
    enabled,
  });
  const { data } = query;
  const rows = useMemo(
    () => (data?.pages ?? []).flatMap((page) => page.content.map((item) => toRow(item, t))),
    [data, toRow, t],
  );
  // A disabled query still returns what an earlier visit left in the cache.
  return {
    query,
    enabled,
    rows: enabled ? rows : [],
    recentRows: enabled ? rows.slice(0, data?.pages[0]?.content.length ?? 0) : [],
    hasNextPage: enabled && query.hasNextPage,
  };
}

/**
 * Everything the signed-in user submitted, across the five request kinds (#1457). There is no
 * aggregate endpoint: this reads the five existing lists under their own key prefixes, so every
 * invalidation that refreshes those lists refreshes this too.
 *
 * No `sort` is sent. Each list already answers newest first with `id` as the tie-breaker, and an
 * explicit `createdAt,desc` on `GET /queries` would replace that order and lose the tie-breaker.
 */
export function useMyRequests(): MyRequests {
  const userId = useAuthStore((s) => s.user?.id);
  const domains = useGovernanceDomains();
  const signedIn = userId !== undefined;
  // Without `submitted_by` an admin gets the whole organization from these four lists.
  const mine = { submitted_by: userId, size: MY_REQUESTS_FETCH_SIZE };
  // The runs of a frequent series would fill the page; the API request list never has them.
  const myQueries = { ...mine, exclude_occurrences: true };
  const size = MY_REQUESTS_FETCH_SIZE;

  const slices = {
    query: useKind({
      enabled: signedIn,
      queryKey: queryKeys.infiniteList(myQueries),
      fetchPage: (page) => listQueries({ ...myQueries, page }),
      toRow: queryToRow,
    }),
    api: useKind({
      enabled: signedIn && domains.apis,
      queryKey: apiRequestKeys.infiniteList(mine),
      fetchPage: (page) => listApiRequests({ ...mine, page }),
      toRow: apiRequestToRow,
    }),
    deployment: useKind({
      enabled: signedIn && domains.deployments,
      queryKey: deploymentKeys.infiniteList(mine),
      fetchPage: (page) => listDeploymentRequests({ ...mine, page }),
      toRow: deploymentToRow,
    }),
    group: useKind({
      enabled: signedIn,
      queryKey: requestGroupKeys.infiniteList(mine),
      fetchPage: (page) => listRequestGroups({ ...mine, page }),
      toRow: requestGroupToRow,
    }),
    // Fetched even with the Request access surface switched off: a request the user already filed
    // stays in their list until it is decided.
    access: useKind({
      enabled: signedIn,
      queryKey: accessRequestKeys.infiniteMine({ size }),
      fetchPage: (page) => listMyAccessRequests({ size, page }),
      toRow: accessRequestToRow,
    }),
  } satisfies Record<MyRequestKind, unknown>;

  const fetched = MY_REQUEST_KINDS.filter((kind) => slices[kind].enabled);
  const active = fetched.map((kind) => ({ kind, ...slices[kind] }));
  // A switched-off surface is offered as a filter only while the user has requests of that kind.
  const kinds = fetched.filter(
    (kind) => kind !== 'access' || domains.accessRequests || slices.access.recentRows.length > 0,
  );
  const { rows, hasMore } = mergeMyRequests(active);

  return {
    rows,
    recentRows: active.flatMap(({ recentRows }) => recentRows),
    kinds,
    loading: !signedIn || active.some(({ query }) => !query.isFetched),
    hasMore,
    loadingOlder: active.some(({ query }) => query.isFetchingNextPage),
    loadOlder: () => {
      for (const { query, hasNextPage } of active) {
        if (hasNextPage) void query.fetchNextPage();
      }
    },
    errors: active
      // Reading a kind again that has no data resets it to `pending` and clears its error. Until
      // that settles it is still a kind the page could not read, not one with nothing in it.
      .filter(({ query }) => query.isError || (query.isPending && query.isFetched))
      .map(({ kind, query }) => ({
        kind,
        error: query.error ?? query.failureReason,
        retrying: query.isFetching,
        affectsRecentRows: !query.data || !(query.isFetchNextPageError || query.isFetching),
        retry: () => void (query.isFetchNextPageError ? query.fetchNextPage() : query.refetch()),
      })),
  };
}
