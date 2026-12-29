import type { MyAccessEntry, MyDatasourceAccess, MyDatasourceAccessDetail } from '@/types/api';

/** An absent or unreadable expiry counts as "never". */
function endOf(expiresAt: string | undefined): number {
  const end = expiresAt ? Date.parse(expiresAt) : NaN;
  return Number.isNaN(end) ? Infinity : end;
}

/**
 * True when any source ends before the row's own `expires_at`, which is the latest expiry of them
 * all. The overview carries no table scope, so a longer grant with the same capabilities cannot be
 * assumed to cover the tables a shorter one gives.
 */
export function someAccessEndsSooner(access: MyDatasourceAccess): boolean {
  const rowEnd = endOf(access.expires_at);
  return access.sources.some((s) => endOf(s.expires_at) < rowEnd);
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
