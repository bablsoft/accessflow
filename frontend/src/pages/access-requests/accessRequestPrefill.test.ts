import { describe, expect, it } from 'vitest';
import i18n from '@/i18n';
import type { DatasourceAccessDenial, MyDatasourceAccessDetail } from '@/types/api';
import {
  MAX_OPERATIONS,
  MAX_SCHEMAS,
  MAX_TABLES,
  buildRequestAccessUrl,
  durationCovering,
  justificationStub,
  mergeWithCurrentGrant,
  parsePrefill,
  prefillFormValues,
  prefillFromDenial,
  prefillResourceKind,
  type AccessRequestPrefill,
} from './accessRequestPrefill';

const DS = '3b1c2d4e-0000-4000-8000-000000000001';
const CONN = '3b1c2d4e-0000-4000-8000-000000000002';
const t = i18n.t.bind(i18n);
const NOW = Date.parse('2026-12-29T12:00:00Z');

function parseUrl(url: string): AccessRequestPrefill {
  return parsePrefill(new URLSearchParams(url.split('?')[1] ?? ''));
}

function detail(overrides: Partial<MyDatasourceAccessDetail>): MyDatasourceAccessDetail {
  return {
    datasource_id: DS,
    name: 'prod-orders',
    db_type: 'POSTGRESQL',
    can_read: true,
    can_write: false,
    can_ddl: false,
    can_break_glass: false,
    jit_requestable: true,
    sources: [],
    allowed_schemas: { unrestricted: true, entries: [] },
    allowed_tables: { unrestricted: true, entries: [] },
    denied_schemas: [],
    denied_tables: [],
    denied_columns: [],
    restricted_columns: [],
    denied_shapes: [],
    table_row_limits: [],
    masked_columns: [],
    row_filtered_tables: [],
    ...overrides,
  };
}

const directSource = {
  kind: 'DIRECT' as const,
  can_read: true,
  can_write: false,
  can_ddl: false,
  can_break_glass: false,
};
const groupSource = { ...directSource, kind: 'GROUP' as const, group_name: 'analysts' };

describe('parsePrefill / buildRequestAccessUrl', () => {
  it('round-trips a datasource prefill', () => {
    const prefill: AccessRequestPrefill = {
      datasource_id: DS,
      capabilities: ['read', 'write'],
      schemas: ['crm'],
      tables: ['public.orders', 'public.users'],
      reason: 'denied',
    };
    const url = buildRequestAccessUrl(prefill);
    expect(url.startsWith('/access-requests?datasource_id=')).toBe(true);
    expect(parseUrl(url)).toEqual(prefill);
  });

  it('round-trips a connector prefill with operations', () => {
    const prefill: AccessRequestPrefill = {
      connector_id: CONN,
      capabilities: ['read'],
      operations: ['GET /pets/{id}', 'listPets'],
      reason: 'browse',
    };
    expect(parseUrl(buildRequestAccessUrl(prefill))).toEqual(prefill);
    expect(prefillResourceKind(prefill)).toBe('API_CONNECTOR');
  });

  it('keeps a name that contains a comma, a space or an ampersand', () => {
    const tables = ['public."a,b"', 'my table', 'x&y=z'];
    const url = buildRequestAccessUrl({ datasource_id: DS, tables });
    expect(parseUrl(url).tables).toEqual(tables);
  });

  it('builds the bare path for an empty prefill', () => {
    expect(buildRequestAccessUrl()).toBe('/access-requests');
    expect(buildRequestAccessUrl({ capabilities: [], tables: ['  '] })).toBe('/access-requests');
    expect(parseUrl('/access-requests')).toEqual({});
    expect(prefillResourceKind({})).toBe('DATASOURCE');
  });

  it('drops ids that are not UUIDs and unknown capabilities and reasons', () => {
    const prefill = parsePrefill(
      new URLSearchParams({
        datasource_id: 'not-a-uuid',
        capabilities: 'read,admin,read,ddl',
        reason: 'because',
        tables: 'orders',
      }),
    );
    // Scope without a datasource means nothing, so it goes too.
    expect(prefill).toEqual({ capabilities: ['read', 'ddl'] });
  });

  it('keeps a known capability that follows several unknown ones', () => {
    expect(parsePrefill(new URLSearchParams({ capabilities: 'a,b,c,read' })).capabilities).toEqual([
      'read',
    ]);
  });

  it('prefers the datasource when both ids are present', () => {
    const prefill = parsePrefill(
      new URLSearchParams({ datasource_id: DS, connector_id: CONN, operations: 'listPets' }),
    );
    expect(prefill).toEqual({ datasource_id: DS });
    expect(buildRequestAccessUrl({ datasource_id: DS, connector_id: CONN })).not.toContain(
      'connector_id',
    );
  });

  it('drops DDL, schemas and tables from a connector prefill', () => {
    const prefill = parsePrefill(
      new URLSearchParams({
        connector_id: CONN,
        capabilities: 'ddl,write',
        schemas: 'crm',
        tables: 'orders',
      }),
    );
    expect(prefill).toEqual({ connector_id: CONN, capabilities: ['write'] });
  });

  it('caps the lists at the limits the API accepts', () => {
    const many = (n: number) => Array.from({ length: n }, (_, i) => `n${i}`).join(',');
    const ds = parsePrefill(
      new URLSearchParams({ datasource_id: DS, schemas: many(60), tables: many(250) }),
    );
    expect(ds.schemas).toHaveLength(MAX_SCHEMAS);
    expect(ds.tables).toHaveLength(MAX_TABLES);
    const conn = parsePrefill(new URLSearchParams({ connector_id: CONN, operations: many(250) }));
    expect(conn.operations).toHaveLength(MAX_OPERATIONS);
  });

  it('skips blank and malformed list items', () => {
    const prefill = parsePrefill(
      new URLSearchParams(`datasource_id=${DS}&tables=orders,,%2520,%25E0%25A4%25A,users`),
    );
    expect(prefill.tables).toEqual(['orders', 'users']);
  });
});

describe('prefillFromDenial', () => {
  const denial: DatasourceAccessDenial = {
    error: 'DATASOURCE_ACCESS_DENIED',
    reason: 'TABLE_NOT_ALLOWED',
    datasource_id: DS,
    capability: 'READ',
    objects: ['public.orders', '*'],
    requestable: true,
  };

  it('asks for the refused tables, leaving out the unnamed-data marker', () => {
    expect(prefillFromDenial(denial)).toEqual({
      datasource_id: DS,
      capabilities: ['read'],
      tables: ['public.orders'],
      reason: 'denied',
    });
  });

  it('names no tables for a refusal that is not about the allow-list', () => {
    const prefill = prefillFromDenial({
      ...denial,
      reason: 'MISSING_CAPABILITY',
      capability: 'DDL',
      objects: [],
    });
    expect(prefill.capabilities).toEqual(['ddl']);
    expect(prefill.tables).toEqual([]);
    expect(prefillFromDenial({ ...denial, capability: 'WRITE' }).capabilities).toEqual(['write']);
  });

  it('names no tables when the reason is unknown', () => {
    expect(prefillFromDenial({ ...denial, reason: undefined }).tables).toEqual([]);
  });
});

describe('mergeWithCurrentGrant', () => {
  const asked: AccessRequestPrefill = {
    datasource_id: DS,
    capabilities: ['write'],
    tables: ['public.users'],
  };

  it('leaves the prefill alone when there is no access or no detail', () => {
    expect(mergeWithCurrentGrant(asked, null)).toEqual({
      prefill: asked,
      replacesCurrent: false,
      currentUnrestricted: false,
      carriedCapabilities: [],
    });
    expect(mergeWithCurrentGrant(asked, undefined).replacesCurrent).toBe(false);
  });

  it('leaves the prefill alone for a group-only grant', () => {
    const merged = mergeWithCurrentGrant(
      asked,
      detail({
        sources: [{ ...groupSource, expires_at: '2027-01-01T00:00:00Z' }],
        allowed_tables: {
          unrestricted: false,
          entries: [{ value: 'public.orders', source_indexes: [0] }],
        },
      }),
    );
    expect(merged.prefill).toEqual(asked);
    expect(merged.replacesCurrent).toBe(false);
  });

  it('leaves the prefill alone for a standing direct grant', () => {
    const merged = mergeWithCurrentGrant(
      asked,
      detail({ jit_requestable: false, sources: [directSource] }),
    );
    expect(merged.replacesCurrent).toBe(false);
  });

  it('carries the capabilities and scope of a time-boxed direct grant', () => {
    const merged = mergeWithCurrentGrant(
      asked,
      detail({
        sources: [
          { ...directSource, can_ddl: true, expires_at: '2027-01-01T00:00:00Z' },
          groupSource,
        ],
        allowed_schemas: {
          unrestricted: false,
          entries: [
            { value: 'crm', source_indexes: [0] },
            { value: 'hr', source_indexes: [1] },
          ],
        },
        allowed_tables: {
          unrestricted: false,
          entries: [
            { value: 'public.orders', source_indexes: [0, 1] },
            { value: 'public.users', source_indexes: [0] },
            { value: 'public.audit', source_indexes: [1] },
          ],
        },
      }),
    );
    expect(merged.replacesCurrent).toBe(true);
    expect(merged.currentUnrestricted).toBe(false);
    expect(merged.currentExpiresAt).toBe('2027-01-01T00:00:00Z');
    // Write was asked for; Read and DDL come from the grant.
    expect(merged.carriedCapabilities).toEqual(['read', 'ddl']);
    expect(merged.prefill).toEqual({
      datasource_id: DS,
      capabilities: ['read', 'write', 'ddl'],
      schemas: ['crm'],
      tables: ['public.orders', 'public.users'],
    });
  });

  it('finds the direct grant when it is not the first source', () => {
    const merged = mergeWithCurrentGrant(
      { datasource_id: DS },
      detail({
        sources: [groupSource, { ...directSource, can_write: true, expires_at: '2027-01-01T00:00:00Z' }],
        allowed_tables: {
          unrestricted: false,
          entries: [{ value: 'public.orders', source_indexes: [1] }],
        },
      }),
    );
    expect(merged.prefill.capabilities).toEqual(['read', 'write']);
    expect(merged.prefill.tables).toEqual(['public.orders']);
  });

  it('stays unrestricted when the grant it replaces covers every table', () => {
    const merged = mergeWithCurrentGrant(
      asked,
      detail({ sources: [{ ...directSource, expires_at: '2027-01-01T00:00:00Z' }] }),
    );
    expect(merged.replacesCurrent).toBe(true);
    expect(merged.currentUnrestricted).toBe(true);
    expect(merged.prefill.capabilities).toEqual(['read', 'write']);
    expect(merged.prefill.schemas).toEqual([]);
    expect(merged.prefill.tables).toEqual([]);
  });

  it('stays unrestricted when it cannot tell which grant leaves the lists open', () => {
    // Enforcement empties a list for every grant as soon as one grant leaves it open, so this
    // response fits an open direct grant beside a restricted group and the reverse alike. Naming
    // a table would narrow the first case from every table to one.
    const merged = mergeWithCurrentGrant(
      asked,
      detail({
        sources: [{ ...directSource, expires_at: '2027-01-01T00:00:00Z' }, groupSource],
      }),
    );
    expect(merged.currentUnrestricted).toBe(true);
    expect(merged.prefill.tables).toEqual([]);
  });

  it('carries the one list the direct grant restricts when the other is open', () => {
    const merged = mergeWithCurrentGrant(
      asked,
      detail({
        sources: [{ ...directSource, expires_at: '2027-01-01T00:00:00Z' }, groupSource],
        allowed_tables: {
          unrestricted: false,
          entries: [
            { value: 'public.orders', source_indexes: [0] },
            { value: 'public.audit', source_indexes: [1] },
          ],
        },
      }),
    );
    expect(merged.currentUnrestricted).toBe(false);
    expect(merged.prefill.schemas).toEqual([]);
    expect(merged.prefill.tables).toEqual(['public.orders', 'public.users']);
  });
});

describe('durationCovering', () => {
  const inHours = (h: number) => new Date(NOW + h * 3_600_000).toISOString();

  it('keeps the chosen duration when nothing is replaced or the grant ends sooner', () => {
    expect(durationCovering(undefined, NOW, 'PT4H')).toBe('PT4H');
    expect(durationCovering(inHours(2), NOW, 'P1D')).toBe('P1D');
    expect(durationCovering(inHours(-5), NOW, 'PT1H')).toBe('PT1H');
  });

  it('picks the shortest option that outlasts the grant being replaced', () => {
    expect(durationCovering(inHours(5), NOW, 'PT4H')).toBe('PT8H');
    expect(durationCovering(inHours(24), NOW, 'PT4H')).toBe('P1D');
    expect(durationCovering(inHours(25), NOW, 'PT4H')).toBe('P3D');
  });

  it('falls back to the longest option for a grant that outlasts them all', () => {
    expect(durationCovering(inHours(24 * 30), NOW, 'PT4H')).toBe('P7D');
  });

  it('treats an unknown duration or an unreadable date as the default', () => {
    expect(durationCovering(undefined, NOW, 'P2W')).toBe('PT4H');
    expect(durationCovering(undefined, NOW, undefined)).toBe('PT4H');
    expect(durationCovering('not a date', NOW, 'PT8H')).toBe('PT8H');
  });
});

describe('justificationStub', () => {
  it('is empty without a reason', () => {
    expect(justificationStub({ datasource_id: DS, capabilities: ['read'] }, t)).toBe('');
  });

  it('names the capability and the tables of a refusal', () => {
    const stub = justificationStub(
      { datasource_id: DS, capabilities: ['read', 'write'], tables: ['public.orders'], reason: 'denied' },
      t,
    );
    expect(stub).toContain('Read, Write');
    expect(stub).toContain('public.orders');
  });

  it('names only the capability when the refusal carries no table', () => {
    const stub = justificationStub({ capabilities: ['ddl'], reason: 'denied' }, t);
    expect(stub).toContain('DDL');
    expect(stub).not.toContain('Tables');
  });

  it('spells out at most ten tables', () => {
    const tables = Array.from({ length: 12 }, (_, i) => `t${i}`);
    const stub = justificationStub({ capabilities: ['read'], tables, reason: 'denied' }, t);
    expect(stub).toContain('t9');
    expect(stub).not.toContain('t10');
  });

  it('uses the browse text for a browse link and for a refusal with no capability', () => {
    const browse = justificationStub({ reason: 'browse' }, t);
    expect(browse).toMatch(/does not cover/);
    expect(justificationStub({ reason: 'denied' }, t)).toBe(browse);
  });
});

describe('prefillFormValues', () => {
  it('maps a datasource prefill onto the form and merges the current grant', () => {
    const values = prefillFormValues(
      { datasource_id: DS, capabilities: ['write'], tables: ['public.users'], reason: 'denied' },
      detail({
        sources: [{ ...directSource, expires_at: '2026-12-31T12:00:00Z' }],
        allowed_tables: {
          unrestricted: false,
          entries: [{ value: 'public.orders', source_indexes: [0] }],
        },
      }),
      t,
      NOW,
    );
    expect(values).toMatchObject({
      resource_kind: 'DATASOURCE',
      datasource_id: DS,
      capabilities: ['read', 'write'],
      allowed_schemas: undefined,
      allowed_tables: ['public.orders', 'public.users'],
      // The replaced grant has two days left, so the request asks for at least that.
      requested_duration: 'P3D',
    });
    // The stub describes what the link asked for, not what the merge added.
    expect(values.justification).toContain('Write');
    expect(values.justification).not.toContain('public.orders');
  });

  it('defaults to Read and leaves the justification empty for a bare id', () => {
    const values = prefillFormValues({ datasource_id: DS }, undefined, t, NOW);
    expect(values.capabilities).toEqual(['read']);
    expect(values.requested_duration).toBe('PT4H');
    expect(values.allowed_tables).toBeUndefined();
    expect(values.justification).toBeUndefined();
  });

  it('maps a connector prefill without consulting the datasource grant', () => {
    const values = prefillFormValues(
      { connector_id: CONN, capabilities: ['write'], operations: ['listPets'] },
      detail({ sources: [{ ...directSource, expires_at: '2027-01-01T00:00:00Z' }] }),
      t,
      NOW,
    );
    expect(values).toMatchObject({
      resource_kind: 'API_CONNECTOR',
      requested_duration: 'PT4H',
      connector_id: CONN,
      capabilities: ['write'],
      allowed_operations: ['listPets'],
    });
  });
});
