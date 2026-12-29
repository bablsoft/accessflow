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
  attentionItems,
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
  type MyRequestRow,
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

describe('readyToRun', () => {
  const approved = { status: 'APPROVED' as const };

  it('is set for an approved query, API request and request group nothing else will run', () => {
    expect(queryToRow(queryItem(approved), t).readyToRun).toBe(true);
    expect(apiRequestToRow(apiRequestItem(approved)).readyToRun).toBe(true);
    expect(requestGroupToRow(groupItem(approved), t).readyToRun).toBe(true);
  });

  it('is not set for what is scheduled, recurring or retried by the server', () => {
    const scheduled = { ...approved, scheduled_for: minutesAgo(-60) };
    const rows: Record<string, MyRequestRow> = {
      'scheduled query': queryToRow(queryItem(scheduled), t),
      'query series': queryToRow(queryItem({ ...approved, recurring: true }), t),
      'query occurrence': queryToRow(queryItem({ ...approved, recurring_parent_id: 'q-s' }), t),
      'scheduled API request': apiRequestToRow(apiRequestItem(scheduled)),
      'API series': apiRequestToRow(apiRequestItem({ ...approved, recurrence_rule: 'P1D' })),
      'API occurrence': apiRequestToRow(
        apiRequestItem({ ...approved, recurring_parent_id: 'a-s' }),
      ),
      'throttled API request': apiRequestToRow(
        apiRequestItem({ ...approved, throttled_until: minutesAgo(-1) }),
      ),
      'scheduled group': requestGroupToRow(groupItem(scheduled), t),
      'running group': requestGroupToRow(groupItem({ status: 'EXECUTING' }), t),
      deployment: deploymentToRow(deploymentItem(approved)),
      'access grant': accessRequestToRow(accessItem(approved), t),
    };
    for (const [name, row] of Object.entries(rows)) expect(row.readyToRun, name).toBe(false);
  });

  it('is not set in any other status', () => {
    for (const status of ['PENDING_REVIEW', 'EXECUTED', 'REJECTED'] as const) {
      expect(queryToRow(queryItem({ status }), t).readyToRun, status).toBe(false);
      expect(apiRequestToRow(apiRequestItem({ status })).readyToRun, status).toBe(false);
      expect(requestGroupToRow(groupItem({ status }), t).readyToRun, status).toBe(false);
    }
  });
});

describe('attentionItems (#1459)', () => {
  const now = Date.parse(minutesAgo(0));
  const HOURS = 60;
  const DAYS = 24 * HOURS;

  it('lists every declined kind and status of the last seven days, newest first', () => {
    const { declined } = attentionItems(
      [
        queryToRow(queryItem({ id: 'rejected', status: 'REJECTED', created_at: minutesAgo(9) }), t),
        apiRequestToRow(
          apiRequestItem({ id: 'timed-out', status: 'TIMED_OUT', created_at: minutesAgo(7) }),
        ),
        deploymentToRow(
          deploymentItem({ id: 'failed', status: 'FAILED', created_at: minutesAgo(8) }),
        ),
        requestGroupToRow(
          groupItem({ id: 'partly', status: 'PARTIALLY_EXECUTED', created_at: minutesAgo(5) }),
          t,
        ),
        accessRequestToRow(
          accessItem({ id: 'access', status: 'REJECTED', created_at: minutesAgo(6) }),
          t,
        ),
        queryToRow(queryItem({ id: 'cancelled', status: 'CANCELLED' }), t),
        accessRequestToRow(accessItem({ id: 'revoked', status: 'REVOKED' }), t),
      ],
      now,
    );
    expect(ids(declined)).toEqual(['partly', 'access', 'timed-out', 'failed', 'rejected']);
  });

  it('drops a declined row once it is more than seven days old', () => {
    const rejected = (id: string, minutes: number) =>
      queryToRow(queryItem({ id, status: 'REJECTED', created_at: minutesAgo(minutes) }), t);
    const { declined } = attentionItems(
      [rejected('edge', 7 * DAYS), rejected('old', 7 * DAYS + 1)],
      now,
    );
    expect(ids(declined)).toEqual(['edge']);
  });

  it('drops a declined row that a newer one replaces, but keeps the newer one if declined too', () => {
    const { declined } = attentionItems(
      [
        queryToRow(
          queryItem({ id: 'second', status: 'REJECTED', resubmission_of_id: 'first' }),
          t,
        ),
        queryToRow(
          queryItem({ id: 'first', status: 'REJECTED', created_at: minutesAgo(30) }),
          t,
        ),
      ],
      now,
    );
    expect(ids(declined)).toEqual(['second']);
  });

  it('leaves out the failed runs of a recurring series', () => {
    const run = { status: 'FAILED' as const, recurring_parent_id: 'series' };
    const { declined } = attentionItems(
      [
        queryToRow(queryItem({ id: 'q-run', ...run }), t),
        apiRequestToRow(apiRequestItem({ id: 'a-run', ...run })),
        queryToRow(queryItem({ id: 'q-own', status: 'FAILED' }), t),
      ],
      now,
    );
    expect(ids(declined)).toEqual(['q-own']);
  });

  it('lists what is ready to run whatever its age', () => {
    const { readyToRun } = attentionItems(
      [
        queryToRow(
          queryItem({ id: 'old', status: 'APPROVED', created_at: minutesAgo(90 * DAYS) }),
          t,
        ),
        requestGroupToRow(groupItem({ id: 'new', status: 'APPROVED' }), t),
        deploymentToRow(deploymentItem({ status: 'APPROVED' })),
      ],
      now,
    );
    expect(ids(readyToRun)).toEqual(['new', 'old']);
  });

  it('lists a query, API request or deployment in review for more than 24 hours', () => {
    const pending = (id: string, minutes: number) => ({
      id,
      status: 'PENDING_REVIEW' as const,
      created_at: minutesAgo(minutes),
    });
    const { waitingLong } = attentionItems(
      [
        queryToRow(queryItem(pending('q-23h', 23 * HOURS)), t),
        queryToRow(queryItem(pending('q-24h', 24 * HOURS)), t),
        queryToRow(queryItem(pending('q-25h', 25 * HOURS)), t),
        apiRequestToRow(apiRequestItem(pending('a-26h', 26 * HOURS))),
        deploymentToRow(deploymentItem(pending('d-27h', 27 * HOURS))),
        requestGroupToRow(groupItem(pending('g-28h', 28 * HOURS)), t),
        accessRequestToRow(accessItem({ status: 'PENDING', created_at: minutesAgo(2 * DAYS) }), t),
        queryToRow(
          queryItem({ id: 'ai', status: 'PENDING_AI', created_at: minutesAgo(2 * DAYS) }),
          t,
        ),
      ],
      now,
    );
    expect(ids(waitingLong)).toEqual(['q-25h', 'a-26h', 'd-27h']);
  });

  it('finds nothing in no rows', () => {
    expect(attentionItems([], now)).toEqual({ declined: [], readyToRun: [], waitingLong: [] });
  });
});
