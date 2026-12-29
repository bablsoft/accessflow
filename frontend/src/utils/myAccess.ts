import type { MyAccessEntry, MyDatasourceAccess, MyDatasourceAccessDetail } from '@/types/api';

/** The capabilities the page shows. */
const CAPABILITY_FLAGS = ['can_read', 'can_write', 'can_ddl'] as const;

/** An absent or unreadable expiry counts as "never". */
function endOf(expiresAt: string | undefined): number {
  const end = expiresAt ? Date.parse(expiresAt) : NaN;
  return Number.isNaN(end) ? Infinity : end;
}

/**
 * True when a capability ends before the row's own `expires_at`, which is the latest expiry of any
 * source: write access from a temporary grant can end days before read access from a group.
 */
export function someAccessEndsSooner(access: MyDatasourceAccess): boolean {
  const rowEnd = endOf(access.expires_at);
  return CAPABILITY_FLAGS.some((flag) => {
    const ends = access.sources.filter((s) => s[flag]).map((s) => endOf(s.expires_at));
    return ends.length > 0 && Math.max(...ends) < rowEnd;
  });
}

export interface TableScope {
  /** Every table is allowed. */
  everything: boolean;
  schemas: MyAccessEntry[];
  tables: MyAccessEntry[];
}

/**
 * The two allow-lists read together, as enforcement does. `unrestricted` on one list means only
 * that this list is empty, so every table is allowed only when both are.
 */
export function tableScope(
  detail: Pick<MyDatasourceAccessDetail, 'allowed_schemas' | 'allowed_tables'>,
): TableScope {
  return {
    everything: detail.allowed_schemas.unrestricted && detail.allowed_tables.unrestricted,
    schemas: detail.allowed_schemas.entries,
    tables: detail.allowed_tables.entries,
  };
}
