import type { TFunction } from 'i18next';
import { describe, expect, it } from 'vitest';
import {
  accessItem,
  apiRequestItem,
  deploymentItem,
  groupItem,
  minutesAgo,
  queryItem,
} from '@/mocks/myRequests';
import type { AccessGrantStatus, QueryStatus, RequestGroupStatus } from '@/types/api';
import {
  accessRequestToRow,
  accessStatusGroup,
  apiRequestToRow,
  deploymentToRow,
  filterMyRequests,
  mergeMyRequests,
  myRequestRowKey,
  parseMyRequestFilters,
  queryStatusGroup,
  queryToRow,
  requestGroupStatusGroup,
  requestGroupToRow,
  withMyRequestFilters,
  MY_REQUEST_KINDS,
  type MyRequestStatusGroup,
} from './myRequests';

const t = ((key: string, options?: { count?: number; defaultValue?: string }) =>
  options?.count === undefined ? (options?.defaultValue ?? key) : `${key}:${options.count}`) as unknown as TFunction;

const query = (id: string, createdAt: string) => queryToRow(queryItem({ id, created_at: createdAt }), t);
const api = (id: string, createdAt: string) =>
  apiRequestToRow(apiRequestItem({ id, created_at: createdAt }));
const ids = (rows: { id: string }[]) => rows.map((row) => row.id);

describe('status groups', () => {
  it('maps every query status', () => {
    const expected: Record<QueryStatus, MyRequestStatusGroup> = {
      PENDING_AI: 'in_review',
      PENDING_REVIEW: 'in_review',
      APPROVED: 'approved',
      EXECUTED: 'done',
      REJECTED: 'declined',
      TIMED_OUT: 'declined',
      FAILED: 'declined',
      CANCELLED: 'cancelled',
    };
    for (const [status, group] of Object.entries(expected)) {
      expect(queryStatusGroup(status as QueryStatus), status).toBe(group);
    }
  });

  it('maps every request-group status', () => {
    const expected: Record<RequestGroupStatus, MyRequestStatusGroup> = {
      DRAFT: 'draft',
      PENDING_AI: 'in_review',
      PENDING_REVIEW: 'in_review',
      APPROVED: 'approved',
      EXECUTING: 'approved',
      EXECUTED: 'done',
      PARTIALLY_EXECUTED: 'declined',
      REJECTED: 'declined',
      TIMED_OUT: 'declined',
      FAILED: 'declined',
      CANCELLED: 'cancelled',
    };
    for (const [status, group] of Object.entries(expected)) {
      expect(requestGroupStatusGroup(status as RequestGroupStatus), status).toBe(group);
    }
  });

  it('maps every access-request status', () => {
    const expected: Record<AccessGrantStatus, MyRequestStatusGroup> = {
      PENDING: 'in_review',
      APPROVED: 'approved',
      EXPIRED: 'done',
      REVOKED: 'done',
      REJECTED: 'declined',
      CANCELLED: 'cancelled',
    };
    for (const [status, group] of Object.entries(expected)) {
      expect(accessStatusGroup(status as AccessGrantStatus), status).toBe(group);
    }
  });
});

describe('row mappers', () => {
  it('describes a query by datasource and type', () => {
    expect(queryToRow(queryItem({ resubmission_of_id: 'q-0' }), t)).toMatchObject({
      kind: 'query',
      title: 'orders-db',
      statusGroup: 'done',
      detailPath: '/queries/q-1',
      resubmissionOfId: 'q-0',
      canResubmit: false,
    });
    expect(queryToRow(queryItem({ status: 'REJECTED' }), t).canResubmit).toBe(true);
    expect(
      queryToRow(queryItem({ status: 'FAILED', recurring_parent_id: 'q-s' }), t).canResubmit,
    ).toBe(false);
    expect(queryToRow(queryItem(), t).resubmissionOfId).toBeNull();
  });

  it('describes an API request by verb and path, with or without a connector name', () => {
    expect(apiRequestToRow(apiRequestItem({ resubmission_of_id: 'a-0' }))).toMatchObject({
      kind: 'api',
      title: 'POST /refunds',
      subtitle: 'Billing API',
      detailPath: '/api-requests/a-1',
      resubmissionOfId: 'a-0',
      canResubmit: false,
    });
    expect(apiRequestToRow(apiRequestItem({ status: 'TIMED_OUT' })).canResubmit).toBe(true);
    expect(apiRequestToRow(apiRequestItem({ connector_name: null })).subtitle).toBe('');
  });

  it('describes a deployment by pipeline, version and environment', () => {
    expect(deploymentToRow(deploymentItem())).toMatchObject({
      kind: 'deployment',
      title: 'payments',
      subtitle: '2.4.1 → production',
      detailPath: '/deployments/d-1',
    });
    expect(
      deploymentToRow(deploymentItem({ pipeline_name: null, environment_name: null })),
    ).toMatchObject({ title: 'p-1', subtitle: '2.4.1' });
  });

  it('describes a request group by name and size', () => {
    expect(requestGroupToRow(groupItem(), t)).toMatchObject({
      kind: 'group',
      title: 'Month-end close',
      subtitle: 'dashboard.request_groups.item_count:2',
      detailPath: '/request-groups/g-1',
    });
  });

  it('describes an access request by resource and capabilities, linking to the list', () => {
    expect(accessRequestToRow(accessItem(), t)).toMatchObject({
      kind: 'access',
      title: 'warehouse',
      subtitle: 'access.request.can_read, access.request.can_write',
      detailPath: '/access-requests',
    });
    const connector = accessItem({
      datasource_name: null,
      connector_name: 'Billing API',
      can_write: false,
      can_ddl: true,
    });
    expect(accessRequestToRow(connector, t)).toMatchObject({
      title: 'Billing API',
      subtitle: 'access.request.can_read, access.request.can_ddl',
    });
    expect(accessRequestToRow(accessItem({ datasource_name: null }), t).title).toBe('—');
  });
});

describe('mergeMyRequests', () => {
  it('interleaves the kinds newest first', () => {
    const { rows, hasMore } = mergeMyRequests([
      { rows: [query('q1', minutesAgo(1)), query('q2', minutesAgo(30))], hasNextPage: false },
      { rows: [api('a1', minutesAgo(10)), api('a2', minutesAgo(50))], hasNextPage: false },
    ]);
    expect(ids(rows)).toEqual(['q1', 'a1', 'q2', 'a2']);
    expect(hasMore).toBe(false);
  });

  it('hides rows older than the unloaded tail of a kind, and releases them once it is read', () => {
    const queries = [query('q1', minutesAgo(1)), query('q2', minutesAgo(20))];
    const apis = [api('a1', minutesAgo(10)), api('a2', minutesAgo(50))];
    const before = mergeMyRequests([
      { rows: queries, hasNextPage: true },
      { rows: apis, hasNextPage: false },
    ]);
    // q2 is the oldest loaded query and itself still shown; a2 may have newer queries above it.
    expect(ids(before.rows)).toEqual(['q1', 'a1', 'q2']);
    expect(before.hasMore).toBe(true);

    const after = mergeMyRequests([
      { rows: [...queries, query('q3', minutesAgo(40))], hasNextPage: false },
      { rows: apis, hasNextPage: false },
    ]);
    expect(ids(after.rows)).toEqual(['q1', 'a1', 'q2', 'q3', 'a2']);
    expect(after.hasMore).toBe(false);
  });

  it('takes the newest watermark when several kinds have more pages', () => {
    const { rows } = mergeMyRequests([
      { rows: [query('q1', minutesAgo(1)), query('q2', minutesAgo(60))], hasNextPage: true },
      { rows: [api('a1', minutesAgo(5)), api('a2', minutesAgo(15))], hasNextPage: true },
    ]);
    expect(ids(rows)).toEqual(['q1', 'a1', 'a2']);
  });

  it('breaks ties by kind, then id, whatever the input order', () => {
    const at = minutesAgo(5);
    const slices = [
      { rows: [api('b', at), api('a', at)], hasNextPage: false },
      { rows: [query('z', at)], hasNextPage: false },
    ];
    expect(ids(mergeMyRequests(slices).rows)).toEqual(['z', 'a', 'b']);
    expect(ids(mergeMyRequests([...slices].reverse()).rows)).toEqual(['z', 'a', 'b']);
  });

  it('orders by instant when the fraction of a second varies in length', () => {
    // As text, "…00Z" sorts after "…00.500Z".
    const { rows } = mergeMyRequests([
      {
        rows: [
          query('whole', '2026-12-29T10:00:00Z'),
          query('half', '2026-12-29T10:00:00.500Z'),
          query('micro', '2026-12-29T10:00:00.750123Z'),
        ],
        hasNextPage: false,
      },
    ]);
    expect(ids(rows)).toEqual(['micro', 'half', 'whole']);
  });

  it('keeps one copy of a row two pages repeat, but not of equal ids across kinds', () => {
    const { rows } = mergeMyRequests([
      { rows: [query('1', minutesAgo(1)), query('1', minutesAgo(1))], hasNextPage: false },
      { rows: [api('1', minutesAgo(2))], hasNextPage: false },
    ]);
    expect(rows.map(myRequestRowKey)).toEqual(['query:1', 'api:1']);
  });

  it('handles kinds with nothing in them', () => {
    expect(mergeMyRequests([])).toEqual({ rows: [], hasMore: false });
    expect(mergeMyRequests([{ rows: [], hasNextPage: false }])).toEqual({ rows: [], hasMore: false });
  });
});

describe('filters', () => {
  it('round-trips through the URL and leaves other parameters alone', () => {
    const filters = { kinds: ['query' as const, 'api' as const], statusGroup: 'in_review' as const };
    const params = withMyRequestFilters(new URLSearchParams('x=1'), filters);
    expect(params.get('kind')).toBe('query,api');
    expect(params.get('status')).toBe('in_review');
    expect(params.get('x')).toBe('1');
    expect(parseMyRequestFilters(params, MY_REQUEST_KINDS)).toEqual(filters);
    expect(withMyRequestFilters(params, { kinds: [], statusGroup: null }).toString()).toBe('x=1');
  });

  it('reads unknown, repeated and not-offered values as "all"', () => {
    const parse = (search: string, offered = MY_REQUEST_KINDS as readonly (typeof MY_REQUEST_KINDS)[number][]) =>
      parseMyRequestFilters(new URLSearchParams(search), offered);
    expect(parse('kind=nope&status=nope')).toEqual({ kinds: [], statusGroup: null });
    expect(parse('kind=query,nope,query').kinds).toEqual(['query']);
    expect(parse('kind=api', ['query', 'group']).kinds).toEqual([]);
    expect(parse('')).toEqual({ kinds: [], statusGroup: null });
  });

  it('filters by kind and by status group together', () => {
    const rows = [
      queryToRow(queryItem({ id: 'q1', status: 'PENDING_REVIEW' }), t),
      queryToRow(queryItem({ id: 'q2' }), t),
      apiRequestToRow(apiRequestItem({ id: 'a1', status: 'PENDING_AI' })),
    ];
    expect(ids(filterMyRequests(rows, { kinds: [], statusGroup: null }))).toEqual(['q1', 'q2', 'a1']);
    expect(ids(filterMyRequests(rows, { kinds: ['query'], statusGroup: null }))).toEqual(['q1', 'q2']);
    expect(ids(filterMyRequests(rows, { kinds: [], statusGroup: 'in_review' }))).toEqual(['q1', 'a1']);
    expect(ids(filterMyRequests(rows, { kinds: ['query'], statusGroup: 'in_review' }))).toEqual(['q1']);
  });
});
