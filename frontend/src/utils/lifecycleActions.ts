import type { DbType, LifecycleAction } from '@/types/api';
import { LIFECYCLE_ACTIONS } from '@/utils/enumLabels';

/**
 * The datasources the proxy runs over JDBC. Only there is a `DELETE` turned into a marker update,
 * so only there does the server accept a soft-delete policy (`SOFT_DELETE_UNSUPPORTED_DATASOURCE`
 * otherwise). Mirrors the backend's `LifecycleDatasourceGuard.SQL_FAMILY`.
 */
const SOFT_DELETE_DB_TYPES: ReadonlySet<DbType> = new Set<DbType>([
  'POSTGRESQL',
  'MYSQL',
  'MARIADB',
  'ORACLE',
  'MSSQL',
  'CUSTOM',
]);

/** With no datasource chosen yet nothing is ruled out. */
export function supportsSoftDelete(dbType: DbType | undefined): boolean {
  return dbType === undefined || SOFT_DELETE_DB_TYPES.has(dbType);
}

/** The actions a retention policy on a datasource of this type can take. */
export function lifecycleActionsFor(dbType: DbType | undefined): readonly LifecycleAction[] {
  return supportsSoftDelete(dbType)
    ? LIFECYCLE_ACTIONS
    : LIFECYCLE_ACTIONS.filter((action) => action !== 'SOFT_DELETE');
}
