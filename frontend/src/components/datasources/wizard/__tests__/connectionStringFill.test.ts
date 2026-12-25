import { describe, expect, it } from 'vitest';
import i18n from '@/i18n';
import type { DatasourceTypeOption, DbType } from '@/types/api';
import { connectionStringFieldLabel, resolveConnectionString } from '../connectionStringFill';

function type(code: DbType, over: Partial<DatasourceTypeOption> = {}): DatasourceTypeOption {
  return {
    code,
    category: 'RELATIONAL',
    display_name: code,
    icon_url: '',
    default_port: 1234,
    default_ssl_mode: 'REQUIRE',
    jdbc_url_template: '',
    driver_status: 'READY',
    bundled: true,
    source: 'bundled',
    custom_driver_id: null,
    vendor_name: null,
    driver_class: null,
    connector_id: null,
    description: null,
    documentation_url: null,
    ...over,
  };
}

const PG = type('POSTGRESQL');
const MYSQL = type('MYSQL', { driver_status: 'UNAVAILABLE' });
const NEO4J = type('NEO4J');
const SNOWFLAKE = type('SNOWFLAKE');
const MONGODB = type('MONGODB');
const COUCHBASE = type('COUCHBASE');
const ES = type('ELASTICSEARCH');
const FREE_FORM = type('CUSTOM', { source: 'uploaded', custom_driver_id: 'd1' });
const TYPES = [PG, MYSQL, NEO4J, SNOWFLAKE, MONGODB, FREE_FORM];

describe('resolveConnectionString', () => {
  it('fills the connection fields and reports only their names', () => {
    const { outcome, fill } = resolveConnectionString(
      'postgres://svc:s3cret@db.internal:5432/app?sslmode=disable&application_name=etl',
      TYPES,
    );
    expect(fill).toEqual({
      type: PG,
      values: {
        host: 'db.internal',
        port: 5432,
        database_name: 'app',
        username: 'svc',
        password: 's3cret',
        ssl_mode: 'DISABLE',
      },
    });
    expect(outcome).toEqual({
      kind: 'applied',
      type: PG,
      fields: ['host', 'port', 'database_name', 'username', 'password', 'ssl_mode'],
      ignored: ['application_name'],
      issues: [],
    });
    expect(JSON.stringify(outcome)).not.toMatch(/s3cret|db\.internal|etl/);
  });

  it('fills the default port when the string has none', () => {
    const { outcome, fill } = resolveConnectionString('postgres://h/d', TYPES, PG);
    expect(fill?.values).toEqual({ host: 'h', port: 1234, database_name: 'd' });
    expect(outcome).toMatchObject({ fields: ['host', 'port', 'database_name'] });
    expect(resolveConnectionString('couchbases://h', [COUCHBASE]).fill?.values.port).toBe(11207);
  });

  it('clears what an earlier string filled and this one does not name', () => {
    const first = resolveConnectionString('postgres://u:p@a:5/x?sslmode=disable', TYPES, PG);
    const previous = first.outcome.kind === 'applied' ? first.outcome.fields : [];
    const { outcome, fill } = resolveConnectionString('postgres://b', TYPES, PG, previous);
    expect(fill?.values).toEqual({
      host: 'b',
      port: 1234,
      database_name: '',
      username: '',
      password: '',
      ssl_mode: 'REQUIRE',
    });
    expect(outcome).toMatchObject({ fields: ['host', 'port'] });
  });

  it('resets the port an earlier string filled when the next type takes none', () => {
    const { fill } = resolveConnectionString('jdbc:vendor://h/d', TYPES, FREE_FORM, ['port']);
    expect(fill?.values).toEqual({ jdbc_url: 'jdbc:vendor://h/d', port: 1234 });
  });

  it('switches a search engine to basic sign-in only for a string with credentials', () => {
    const { outcome, fill } = resolveConnectionString('https://u:p@h', [ES], ES);
    expect(fill?.values).toMatchObject({ port: 443, username: 'u', auth_method: 'basic' });
    expect(outcome).toMatchObject({ fields: ['host', 'port', 'username', 'password', 'ssl_mode'] });
    expect(resolveConnectionString('https://h', [ES], ES).fill?.values).not.toHaveProperty(
      'auth_method',
    );
  });

  it('puts a Neo4j routing or TLS address into the bolt URI, and clears it for plain bolt', () => {
    expect(resolveConnectionString('neo4j+s://u:p@h', TYPES).fill?.values).toMatchObject({
      host: 'h',
      neo4j_bolt_uri: 'neo4j+s://h',
      ssl_mode: 'VERIFY_FULL',
    });
    expect(resolveConnectionString('neo4j://h:7687', TYPES).fill?.values.neo4j_bolt_uri).toBe(
      'neo4j://h:7687',
    );
    const plain = resolveConnectionString('bolt://h:7687', TYPES);
    expect(plain.fill?.values.neo4j_bolt_uri).toBe('');
    expect(plain.outcome).toMatchObject({ fields: ['host', 'port', 'ssl_mode'] });
  });

  it('puts a cleaned Snowflake URL into the override and never sets a port', () => {
    const { fill } = resolveConnectionString(
      'jdbc:snowflake://a.b.com:443/?db=DW&warehouse=WH&user=u&password=p',
      TYPES,
    );
    expect(fill?.values).toEqual({
      host: 'a.b.com',
      database_name: 'DW',
      snowflake_url_override: 'jdbc:snowflake://a.b.com:443/?db=DW&warehouse=WH',
      username: 'u',
      password: 'p',
    });
  });

  it('fills only the URL and the credentials for an uploaded driver', () => {
    const { fill } = resolveConnectionString('jdbc:vendor://u:p@h:1/d', TYPES, FREE_FORM);
    expect(fill?.values).toEqual({ jdbc_url: 'jdbc:vendor://h:1/d', username: 'u', password: 'p' });
  });

  it.each([
    ['garbage', null, { kind: 'unrecognised' }],
    ['neo4j://h', PG, { kind: 'mismatch', detected: NEO4J, selected: PG }],
    ['mysql://u:p@h/d', null, { kind: 'unavailable', type: MYSQL }],
    [
      'mongodb+srv://u:p@h/d',
      null,
      { kind: 'unsupported', type: MONGODB, issues: ['MONGODB_SRV'] },
    ],
  ] as const)('fills nothing for %s', (raw, selected, outcome) => {
    expect(resolveConnectionString(raw, TYPES, selected)).toEqual({ outcome });
  });

  it('still fills a type that was chosen although its driver is unavailable', () => {
    expect(resolveConnectionString('mysql://h/d', TYPES, MYSQL).outcome.kind).toBe('applied');
  });
});

describe('connectionStringFieldLabel', () => {
  it('uses the label the form shows for that engine', () => {
    const t = i18n.getFixedT('en');
    expect(connectionStringFieldLabel(t, 'port', PG)).toBe('Port');
    expect(connectionStringFieldLabel(t, 'host', SNOWFLAKE)).toBe('Account host');
  });
});
