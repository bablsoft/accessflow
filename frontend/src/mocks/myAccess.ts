import type { MyAccessSource, MyDatasourceAccess, MyDatasourceAccessDetail } from '@/types/api';

/** Builders shared by the My access tests (#1451). Like the wire, they omit absent fields. */

export const hoursFromNow = (hours: number): string =>
  // Half a minute of slack keeps "2h" from reading "1h 59m" while a test runs.
  new Date(Date.now() + hours * 3_600_000 + 30_000).toISOString();

export function accessSource(overrides: Partial<MyAccessSource> = {}): MyAccessSource {
  return {
    kind: 'DIRECT',
    can_read: true,
    can_write: false,
    can_ddl: false,
    can_break_glass: false,
    ...overrides,
  };
}

export function datasourceAccess(overrides: Partial<MyDatasourceAccess> = {}): MyDatasourceAccess {
  return {
    datasource_id: 'ds-1',
    name: 'orders',
    db_type: 'POSTGRESQL',
    can_read: true,
    can_write: false,
    can_ddl: false,
    can_break_glass: false,
    jit_requestable: true,
    sources: [accessSource()],
    ...overrides,
  };
}

export function accessDetail(
  overrides: Partial<MyDatasourceAccessDetail> = {},
): MyDatasourceAccessDetail {
  return {
    ...datasourceAccess(),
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
