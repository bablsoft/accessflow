import type { TFunction } from 'i18next';
import type {
  AccessGrantStatus,
  AccessRequest,
  ApiRequest,
  DeploymentRequest,
  QueryListItem,
  QueryStatus,
  RequestGroup,
  RequestGroupStatus,
} from '@/types/api';
import { queryTypeLabel } from '@/utils/enumLabels';
import { canExecuteManually } from '@/utils/recurrence';
import { isResubmittable } from '@/utils/resubmission';

export const MY_REQUEST_KINDS = ['query', 'api', 'deployment', 'group', 'access'] as const;
export type MyRequestKind = (typeof MY_REQUEST_KINDS)[number];

export const MY_REQUEST_STATUS_GROUPS = [
  'in_review',
  'approved',
  'done',
  'declined',
  'cancelled',
  'draft',
] as const;
export type MyRequestStatusGroup = (typeof MY_REQUEST_STATUS_GROUPS)[number];

interface MyRequestRowBase {
  id: string;
  title: string;
  subtitle: string;
  statusGroup: MyRequestStatusGroup;
  createdAt: string;
  detailPath: string;
  /** The declined request this one replaces (#1456); only queries and API requests have one. */
  resubmissionOfId: string | null;
  /** Whether *Edit and resubmit* applies (#1458); only queries and API requests have it. */
  canResubmit: boolean;
  /** Approved and waiting for the submitter's own *Execute*: nothing else is going to run it. */
  readyToRun: boolean;
  /** One run of a recurring series. `GET /queries` lists them; the API request list does not. */
  occurrence: boolean;
}

/** One submitted request of any kind. `kind` decides which status vocabulary `status` uses. */
export type MyRequestRow = MyRequestRowBase &
  (
    | { kind: 'query' | 'api' | 'deployment'; status: QueryStatus }
    | { kind: 'group'; status: RequestGroupStatus }
    | { kind: 'access'; status: AccessGrantStatus }
  );

/** Unique across kinds, unlike `id`. */
export const myRequestRowKey = (row: Pick<MyRequestRow, 'kind' | 'id'>): string =>
  `${row.kind}:${row.id}`;

// The three switches have no `default` on purpose: a new status must fail the typecheck here.

export function queryStatusGroup(status: QueryStatus): MyRequestStatusGroup {
  switch (status) {
    case 'PENDING_AI':
    case 'PENDING_REVIEW':
      return 'in_review';
    case 'APPROVED':
      return 'approved';
    case 'EXECUTED':
      return 'done';
    case 'REJECTED':
    case 'TIMED_OUT':
    case 'FAILED':
      return 'declined';
    case 'CANCELLED':
      return 'cancelled';
  }
}

export function requestGroupStatusGroup(status: RequestGroupStatus): MyRequestStatusGroup {
  switch (status) {
    case 'DRAFT':
      return 'draft';
    case 'PENDING_AI':
    case 'PENDING_REVIEW':
      return 'in_review';
    case 'APPROVED':
    case 'EXECUTING':
      return 'approved';
    case 'EXECUTED':
      return 'done';
    case 'REJECTED':
    case 'TIMED_OUT':
    case 'FAILED':
    case 'PARTIALLY_EXECUTED':
      return 'declined';
    case 'CANCELLED':
      return 'cancelled';
  }
}

export function accessStatusGroup(status: AccessGrantStatus): MyRequestStatusGroup {
  switch (status) {
    case 'PENDING':
      return 'in_review';
    case 'APPROVED':
      return 'approved';
    case 'EXPIRED':
    case 'REVOKED':
      return 'done';
    case 'REJECTED':
      return 'declined';
    case 'CANCELLED':
      return 'cancelled';
  }
}

export function queryToRow(item: QueryListItem, t: TFunction): MyRequestRow {
  return {
    kind: 'query',
    id: item.id,
    title: item.datasource.name,
    subtitle: queryTypeLabel(t, item.query_type),
    status: item.status,
    statusGroup: queryStatusGroup(item.status),
    createdAt: item.created_at,
    detailPath: `/queries/${item.id}`,
    resubmissionOfId: item.resubmission_of_id ?? null,
    canResubmit: isResubmittable(item),
    readyToRun:
      item.status === 'APPROVED' &&
      !item.scheduled_for &&
      !item.recurring &&
      !item.recurring_parent_id,
    occurrence: Boolean(item.recurring_parent_id),
  };
}

export function apiRequestToRow(item: ApiRequest): MyRequestRow {
  return {
    kind: 'api',
    id: item.id,
    title: `${item.verb} ${item.request_path}`,
    subtitle: item.connector_name ?? '',
    status: item.status,
    statusGroup: queryStatusGroup(item.status),
    createdAt: item.created_at,
    detailPath: `/api-requests/${item.id}`,
    resubmissionOfId: item.resubmission_of_id ?? null,
    canResubmit: isResubmittable(item),
    // A request held back by a rate limit is retried by the server.
    readyToRun: canExecuteManually(item) && !item.scheduled_for && !item.throttled_until,
    occurrence: Boolean(item.recurring_parent_id),
  };
}

export function deploymentToRow(item: DeploymentRequest): MyRequestRow {
  return {
    kind: 'deployment',
    id: item.id,
    title: item.pipeline_name ?? item.pipeline_id,
    subtitle: item.environment_name ? `${item.version} → ${item.environment_name}` : item.version,
    status: item.status,
    statusGroup: queryStatusGroup(item.status),
    createdAt: item.created_at,
    detailPath: `/deployments/${item.id}`,
    resubmissionOfId: null,
    canResubmit: false,
    // An approved deployment waits on its pipeline, not on the user.
    readyToRun: false,
    occurrence: false,
  };
}

export function requestGroupToRow(item: RequestGroup, t: TFunction): MyRequestRow {
  return {
    kind: 'group',
    id: item.id,
    title: item.name,
    subtitle: t('dashboard.request_groups.item_count', { count: item.items.length }),
    status: item.status,
    statusGroup: requestGroupStatusGroup(item.status),
    createdAt: item.created_at,
    detailPath: `/request-groups/${item.id}`,
    resubmissionOfId: null,
    canResubmit: false,
    readyToRun: item.status === 'APPROVED' && !item.scheduled_for,
    occurrence: false,
  };
}

export function accessRequestToRow(item: AccessRequest, t: TFunction): MyRequestRow {
  const capabilities = [
    item.can_read && t('access.request.can_read'),
    item.can_write && t('access.request.can_write'),
    item.can_ddl && t('access.request.can_ddl'),
  ].filter(Boolean);
  return {
    kind: 'access',
    id: item.id,
    title: item.datasource_name ?? item.connector_name ?? '—',
    subtitle: capabilities.join(', '),
    status: item.status,
    statusGroup: accessStatusGroup(item.status),
    createdAt: item.created_at,
    // Access requests have no detail page; the list is where they are tracked and cancelled.
    detailPath: '/access-requests',
    resubmissionOfId: null,
    canResubmit: false,
    readyToRun: false,
    occurrence: false,
  };
}

/** What is loaded of one kind so far, newest first. */
export interface MyRequestSlice {
  rows: MyRequestRow[];
  hasNextPage: boolean;
}

// Compared as instants, never as strings: the server drops trailing zeros of the fraction, so
// "…:05Z" and "…:05.120Z" do not sort as text.
const createdMs = (row: MyRequestRow): number => Date.parse(row.createdAt);

/**
 * One newest-first list over the kinds, as far as it is known to be complete.
 *
 * Each kind is paged on its own. Below the oldest loaded row of a kind that has more pages there
 * may be rows not fetched yet, so nothing older than the newest such point — the watermark — is
 * shown: *Load older* would otherwise insert rows above ones the user has already read.
 */
export function mergeMyRequests(slices: readonly MyRequestSlice[]): {
  rows: MyRequestRow[];
  hasMore: boolean;
} {
  const watermark = Math.max(
    -Infinity,
    ...slices
      .filter((slice) => slice.hasNextPage && slice.rows.length > 0)
      .map((slice) => Math.min(...slice.rows.map(createdMs))),
  );
  // Keyed, because a request submitted between two page reads shifts the offsets and repeats a row.
  const byKey = new Map<string, MyRequestRow>();
  for (const slice of slices) {
    for (const row of slice.rows) {
      if (createdMs(row) >= watermark) byKey.set(myRequestRowKey(row), row);
    }
  }
  const rows = [...byKey.values()].sort(
    (a, b) =>
      createdMs(b) - createdMs(a) ||
      MY_REQUEST_KINDS.indexOf(a.kind) - MY_REQUEST_KINDS.indexOf(b.kind) ||
      (a.id < b.id ? -1 : 1),
  );
  return { rows, hasMore: slices.some((slice) => slice.hasNextPage) };
}

export interface MyRequestFilters {
  /** Empty means every kind. */
  kinds: MyRequestKind[];
  statusGroup: MyRequestStatusGroup | null;
}

/** Reads `?kind=query,api&status=in_review`. Anything unknown or not offered means "all". */
export function parseMyRequestFilters(
  params: URLSearchParams,
  offeredKinds: readonly MyRequestKind[],
): MyRequestFilters {
  const requested = (params.get('kind') ?? '').split(',');
  const status = params.get('status');
  return {
    kinds: offeredKinds.filter((kind) => requested.includes(kind)),
    statusGroup: MY_REQUEST_STATUS_GROUPS.find((group) => group === status) ?? null,
  };
}

/** `params` with the filters written into it; an unset filter leaves no parameter behind. */
export function withMyRequestFilters(
  params: URLSearchParams,
  filters: MyRequestFilters,
): URLSearchParams {
  const next = new URLSearchParams(params);
  if (filters.kinds.length > 0) next.set('kind', filters.kinds.join(','));
  else next.delete('kind');
  if (filters.statusGroup) next.set('status', filters.statusGroup);
  else next.delete('status');
  return next;
}

export function filterMyRequests(
  rows: readonly MyRequestRow[],
  { kinds, statusGroup }: MyRequestFilters,
): MyRequestRow[] {
  return rows.filter(
    (row) =>
      (kinds.length === 0 || kinds.includes(row.kind)) &&
      (statusGroup === null || row.statusGroup === statusGroup),
  );
}

/** A declined request drops out of the attention list after this many days. */
export const DECLINED_WINDOW_DAYS = 7;
/** A request in review for longer than this is listed as waiting a long time. */
export const WAITING_LONG_HOURS = 24;

const HOUR_MS = 3_600_000;

export interface AttentionItems {
  declined: MyRequestRow[];
  readyToRun: MyRequestRow[];
  waitingLong: MyRequestRow[];
}

/** The rows that need something from the submitter (#1459), each bucket newest first. */
export function attentionItems(rows: readonly MyRequestRow[], now: number): AttentionItems {
  const ageMs = (row: MyRequestRow) => now - createdMs(row);
  const replacedIds = new Set(rows.map((row) => row.resubmissionOfId));
  const newestFirst = [...rows].sort((a, b) => createdMs(b) - createdMs(a));
  return {
    // A failed run of a series cannot be resubmitted, and a frequent series would fill the bucket.
    declined: newestFirst.filter(
      (row) =>
        row.statusGroup === 'declined' &&
        !row.occurrence &&
        ageMs(row) <= DECLINED_WINDOW_DAYS * 24 * HOUR_MS &&
        !replacedIds.has(row.id),
    ),
    readyToRun: newestFirst.filter((row) => row.readyToRun),
    // Request groups never appear here: they have no reminder the submitter could send.
    waitingLong: newestFirst.filter(
      (row) =>
        row.kind !== 'group' &&
        row.status === 'PENDING_REVIEW' &&
        ageMs(row) > WAITING_LONG_HOURS * HOUR_MS,
    ),
  };
}
