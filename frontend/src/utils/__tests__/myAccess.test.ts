import { describe, expect, it } from 'vitest';
import type { MyAccessSource, MyDatasourceAccess } from '@/types/api';
import { someAccessEndsSooner, tableScope } from '../myAccess';

const SOON = '2026-10-01T12:00:00Z';
const LATER = '2026-10-06T00:00:00Z';

function source(overrides: Partial<MyAccessSource>): MyAccessSource {
  return {
    kind: 'DIRECT',
    can_read: true,
    can_write: false,
    can_ddl: false,
    can_break_glass: false,
    ...overrides,
  };
}

function access(expiresAt: string | undefined, sources: MyAccessSource[]): MyDatasourceAccess {
  return {
    datasource_id: 'ds-1',
    name: 'orders',
    db_type: 'POSTGRESQL',
    can_read: true,
    can_write: true,
    can_ddl: false,
    can_break_glass: false,
    expires_at: expiresAt,
    jit_requestable: true,
    sources,
  };
}

describe('someAccessEndsSooner', () => {
  it('is true when one capability ends with an earlier grant', () => {
    expect(
      someAccessEndsSooner(
        access(LATER, [
          source({ can_write: true, expires_at: SOON }),
          source({ kind: 'GROUP', group_name: 'analysts', expires_at: LATER }),
        ]),
      ),
    ).toBe(true);
  });

  it('is true when a temporary capability sits on top of access that never ends', () => {
    expect(
      someAccessEndsSooner(
        access(undefined, [
          source({ can_write: true, expires_at: SOON }),
          source({ kind: 'GROUP', group_name: 'analysts' }),
        ]),
      ),
    ).toBe(true);
  });

  it('is true when a longer grant has the same capabilities, since its tables may differ', () => {
    expect(
      someAccessEndsSooner(
        access(undefined, [
          source({ expires_at: SOON }),
          source({ kind: 'GROUP', group_name: 'analysts' }),
        ]),
      ),
    ).toBe(true);
  });

  it('is false when every grant ends together', () => {
    expect(
      someAccessEndsSooner(
        access(SOON, [
          source({ expires_at: SOON }),
          source({ kind: 'GROUP', group_name: 'analysts', expires_at: SOON }),
        ]),
      ),
    ).toBe(false);
  });

  it('is false for a single grant, with or without an expiry', () => {
    expect(someAccessEndsSooner(access(SOON, [source({ expires_at: SOON })]))).toBe(false);
    expect(someAccessEndsSooner(access(undefined, [source({})]))).toBe(false);
  });

  it('is false when there is nothing to compare', () => {
    expect(someAccessEndsSooner(access(SOON, []))).toBe(false);
  });

  it('treats an unreadable expiry as no expiry', () => {
    expect(someAccessEndsSooner(access('not-a-date', [source({ expires_at: 'nope' })]))).toBe(false);
  });
});

describe('tableScope', () => {
  const open = { unrestricted: true, entries: [] };
  const entry = { value: 'public.orders', source_indexes: [0] };

  it('covers everything only when both lists are open', () => {
    expect(tableScope({ allowed_schemas: open, allowed_tables: open }).everything).toBe(true);
  });

  it('does not report everything when only the schema list is open', () => {
    const scope = tableScope({
      allowed_schemas: open,
      allowed_tables: { unrestricted: false, entries: [entry] },
    });
    expect(scope).toEqual({ everything: false, schemas: [], tables: [entry] });
  });

  it('keeps both lists when both are set', () => {
    const schema = { value: 'sales', source_indexes: [0] };
    const scope = tableScope({
      allowed_schemas: { unrestricted: false, entries: [schema] },
      allowed_tables: { unrestricted: false, entries: [entry] },
    });
    expect(scope).toEqual({ everything: false, schemas: [schema], tables: [entry] });
  });
});
