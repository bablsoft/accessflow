import { describe, expect, it } from 'vitest';
import type { DbType } from '@/types/api';
import { lifecycleActionsFor, supportsSoftDelete } from '@/utils/lifecycleActions';

const RELATIONAL: DbType[] = ['POSTGRESQL', 'MYSQL', 'MARIADB', 'ORACLE', 'MSSQL', 'CUSTOM'];
const ENGINES: DbType[] = [
  'MONGODB',
  'COUCHBASE',
  'REDIS',
  'CASSANDRA',
  'SCYLLADB',
  'ELASTICSEARCH',
  'OPENSEARCH',
  'DYNAMODB',
  'NEO4J',
  'SNOWFLAKE',
  'BIGQUERY',
  'DATABRICKS',
];

describe('lifecycleActions', () => {
  it.each(RELATIONAL)('offers soft delete on %s', (dbType) => {
    expect(supportsSoftDelete(dbType)).toBe(true);
    expect(lifecycleActionsFor(dbType)).toEqual(['HARD_DELETE', 'SOFT_DELETE', 'PSEUDONYMIZE']);
  });

  it.each(ENGINES)('leaves soft delete out on %s', (dbType) => {
    expect(supportsSoftDelete(dbType)).toBe(false);
    expect(lifecycleActionsFor(dbType)).toEqual(['HARD_DELETE', 'PSEUDONYMIZE']);
  });

  it('rules nothing out before a datasource is chosen', () => {
    expect(supportsSoftDelete(undefined)).toBe(true);
    expect(lifecycleActionsFor(undefined)).toContain('SOFT_DELETE');
  });
});
