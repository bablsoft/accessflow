import { describe, expect, it } from 'vitest';
import i18n from '@/i18n';
import type { Datasource, DatasourceTypeOption, DbType } from '@/types/api';
import {
  duplicateName,
  findTypeOption,
  fromDatasource,
  toCreateInput,
  toUpdateInput,
  type ConnectionFormValues,
} from '../connectionPayload';
import { engineFlags } from '../engineFlags';

function type(code: DbType, extra: Partial<DatasourceTypeOption> = {}): DatasourceTypeOption {
  return {
    code,
    category: 'RELATIONAL',
    display_name: code,
    icon_url: '',
    default_port: 5432,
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
    ...extra,
  } as DatasourceTypeOption;
}

const values: ConnectionFormValues = {
  name: 'ds',
  host: 'h',
  port: 5432,
  database_name: 'db',
  jdbc_url: 'jdbc:x:y',
  dynamodb_endpoint: '',
  neo4j_bolt_uri: '',
  snowflake_url_override: '',
  bigquery_endpoint: '',
  databricks_http_path: '/sql/1.0/warehouses/a',
  local_datacenter: 'dc1',
  auth_method: 'basic',
  api_key: 'key',
  username: 'u',
  password: 'p',
  private_key_passphrase: '',
  ssl_mode: 'REQUIRE',
};

describe('engineFlags', () => {
  it('treats only a driver-backed CUSTOM type as free-form', () => {
    expect(engineFlags(type('CUSTOM', { source: 'uploaded' })).isDynamic).toBe(true);
    expect(engineFlags(type('CUSTOM', { source: 'connector' })).isDynamic).toBe(false);
    expect(engineFlags(type('SCYLLADB')).isCqlEngine).toBe(true);
  });
});

describe('toCreateInput', () => {
  it('sends host, port and database for a relational engine', () => {
    expect(toCreateInput(type('POSTGRESQL'), values)).toMatchObject({
      db_type: 'POSTGRESQL',
      host: 'h',
      port: 5432,
      database_name: 'db',
      username: 'u',
      password: 'p',
      ai_analysis_enabled: false,
    });
  });

  it('sends only the JDBC URL for a free-form driver', () => {
    const input = toCreateInput(type('CUSTOM', { source: 'uploaded' }), values);
    expect(input.jdbc_url_override).toBe('jdbc:x:y');
    expect(input.host).toBeUndefined();
  });

  it('sends the region and optional endpoint for DynamoDB', () => {
    const input = toCreateInput(type('DYNAMODB'), { ...values, dynamodb_endpoint: 'http://l:8000' });
    expect(input).toMatchObject({ database_name: 'db', jdbc_url_override: 'http://l:8000' });
    expect(toCreateInput(type('DYNAMODB'), values).jdbc_url_override).toBeUndefined();
  });

  it('sends the project and optional endpoint, and no username, for BigQuery', () => {
    const input = toCreateInput(type('BIGQUERY'), { ...values, bigquery_endpoint: 'http://e' });
    expect(input).toMatchObject({ username: '', jdbc_url_override: 'http://e' });
    expect(input.host).toBeUndefined();
  });

  it('sends the HTTP path for Databricks and the optional override for Snowflake', () => {
    expect(toCreateInput(type('DATABRICKS'), values)).toMatchObject({
      username: '',
      jdbc_url_override: '/sql/1.0/warehouses/a',
    });
    const snow = toCreateInput(type('SNOWFLAKE'), {
      ...values,
      snowflake_url_override: 'jdbc:snowflake://x',
      private_key_passphrase: 'pp',
    });
    expect(snow).toMatchObject({ jdbc_url_override: 'jdbc:snowflake://x', private_key_passphrase: 'pp' });
    expect(snow.port).toBeUndefined();
    expect(toCreateInput(type('SNOWFLAKE'), values).private_key_passphrase).toBeUndefined();
  });

  it('adds the datacenter for CQL engines and the bolt URI for Neo4j', () => {
    expect(toCreateInput(type('CASSANDRA'), values).local_datacenter).toBe('dc1');
    expect(
      toCreateInput(type('NEO4J'), { ...values, neo4j_bolt_uri: 'neo4j+s://x' }).jdbc_url_override,
    ).toBe('neo4j+s://x');
  });

  it('replaces basic credentials with the API key on a search engine', () => {
    const input = toCreateInput(type('ELASTICSEARCH'), { ...values, auth_method: 'api_key' });
    expect(input).toMatchObject({ username: '', password: '', api_key: 'key' });
    expect(toCreateInput(type('ELASTICSEARCH'), values).api_key).toBeUndefined();
  });
});

describe('toUpdateInput', () => {
  it('sends the connection fields without the type', () => {
    const input = toUpdateInput(type('POSTGRESQL'), values);
    expect(input).toMatchObject({ name: 'ds', host: 'h', port: 5432, database_name: 'db' });
    expect(input).not.toHaveProperty('db_type');
  });

  it('clears optional overrides with a blank value', () => {
    expect(toUpdateInput(type('DYNAMODB'), values).jdbc_url_override).toBe('');
    expect(toUpdateInput(type('BIGQUERY'), values).jdbc_url_override).toBe('');
    expect(toUpdateInput(type('NEO4J'), values).jdbc_url_override).toBe('');
    expect(toUpdateInput(type('SNOWFLAKE'), values)).toMatchObject({
      jdbc_url_override: '',
      private_key_passphrase: '',
    });
    expect(toUpdateInput(type('ELASTICSEARCH'), values).api_key).toBe('');
  });

  it('keeps the engine-specific values', () => {
    expect(toUpdateInput(type('DATABRICKS'), values).jdbc_url_override).toBe('/sql/1.0/warehouses/a');
    expect(toUpdateInput(type('SCYLLADB'), values).local_datacenter).toBe('dc1');
    expect(toUpdateInput(type('CUSTOM', { source: 'uploaded' }), values).jdbc_url_override).toBe(
      'jdbc:x:y',
    );
    expect(
      toUpdateInput(type('OPENSEARCH'), { ...values, auth_method: 'api_key' }).api_key,
    ).toBe('key');
  });
});

/** A stored datasource as the API returns it: null fields are omitted, not sent. */
function stored(code: DbType, over: Partial<Datasource> = {}): Datasource {
  return {
    id: 'ds-1',
    name: 'Prod',
    db_type: code,
    username: 'svc',
    ssl_mode: 'VERIFY_CA',
    read_replicas: [],
    ...over,
  } as Datasource;
}

const HOST = { host: 'db.internal', port: 6543, database_name: 'appdb' };

const ROUND_TRIPS: [string, DatasourceTypeOption, Datasource][] = [
  ['a relational engine', type('POSTGRESQL'), stored('POSTGRESQL', HOST)],
  [
    'a connector',
    type('CUSTOM', { source: 'connector', connector_id: 'clickhouse' }),
    stored('CUSTOM', { ...HOST, connector_id: 'clickhouse' }),
  ],
  [
    'an uploaded driver',
    type('CUSTOM', { source: 'uploaded', custom_driver_id: 'drv' }),
    stored('CUSTOM', { custom_driver_id: 'drv', jdbc_url_override: 'jdbc:vendor://h/db' }),
  ],
  [
    'DynamoDB',
    type('DYNAMODB'),
    stored('DYNAMODB', { database_name: 'eu-central-1', jdbc_url_override: 'http://l:8000' }),
  ],
  [
    'BigQuery',
    type('BIGQUERY'),
    stored('BIGQUERY', { username: '', database_name: 'p.d', jdbc_url_override: 'http://e' }),
  ],
  [
    'Snowflake',
    type('SNOWFLAKE'),
    stored('SNOWFLAKE', {
      host: 'acc.snowflakecomputing.com',
      database_name: 'A',
      jdbc_url_override: 'jdbc:snowflake://acc/?warehouse=W',
    }),
  ],
  [
    'Databricks',
    type('DATABRICKS'),
    stored('DATABRICKS', {
      username: '',
      host: 'adb-1.net',
      database_name: 'main',
      jdbc_url_override: '/sql/1.0/warehouses/a',
    }),
  ],
  [
    'Neo4j',
    type('NEO4J'),
    stored('NEO4J', { ...HOST, jdbc_url_override: 'neo4j+s://x' }),
  ],
  ['Cassandra', type('CASSANDRA'), stored('CASSANDRA', { ...HOST, local_datacenter: 'dc1' })],
  ['a search engine', type('ELASTICSEARCH'), stored('ELASTICSEARCH', HOST)],
];

describe('fromDatasource', () => {
  it.each(ROUND_TRIPS)('round-trips %s through the create body', (_name, option, source) => {
    const prefill = fromDatasource(option, source);
    const input = toCreateInput(option, {
      ...prefill,
      name: source.name,
      password: 'typed',
    } as ConnectionFormValues);

    const fields = [
      'name',
      'db_type',
      'host',
      'port',
      'database_name',
      'username',
      'ssl_mode',
      'jdbc_url_override',
      'local_datacenter',
      'connector_id',
      'custom_driver_id',
    ] as const;
    for (const field of fields) {
      expect([field, input[field] ?? null]).toEqual([field, source[field] ?? null]);
    }
    expect(input.password).toBe('typed');
  });

  it.each(ROUND_TRIPS)('never sets a credential for %s', (_name, option, source) => {
    // The API never sends these; if it ever did, they must still not reach the form.
    const secrets = { password: 's3cret', api_key: 's3cret', private_key_passphrase: 's3cret' };
    const prefill = fromDatasource(option, { ...source, ...secrets });
    expect(JSON.stringify(prefill)).not.toContain('s3cret');
  });

  it('chooses the API key for a search engine stored without a username', () => {
    const byKey = fromDatasource(type('OPENSEARCH'), stored('OPENSEARCH', { ...HOST, username: '' }));
    expect(byKey.auth_method).toBe('api_key');
    expect(byKey).not.toHaveProperty('username');
    expect(fromDatasource(type('OPENSEARCH'), stored('OPENSEARCH', HOST)).auth_method).toBe('basic');
    expect(fromDatasource(type('POSTGRESQL'), stored('POSTGRESQL', HOST))).not.toHaveProperty(
      'auth_method',
    );
  });

  it('leaves out what the source does not have, so the type defaults stay', () => {
    const bolt = fromDatasource(
      type('NEO4J'),
      stored('NEO4J', { database_name: 'neo4j', jdbc_url_override: 'neo4j+s://x', port: null }),
    );
    expect(bolt).toEqual({
      ssl_mode: 'VERIFY_CA',
      database_name: 'neo4j',
      neo4j_bolt_uri: 'neo4j+s://x',
      username: 'svc',
    });
    expect(fromDatasource(type('DYNAMODB'), stored('DYNAMODB'))).not.toHaveProperty(
      'dynamodb_endpoint',
    );
  });
});

describe('findTypeOption', () => {
  const pg = type('POSTGRESQL');
  const pgUploaded = type('POSTGRESQL', { source: 'uploaded', custom_driver_id: 'pg-drv' });
  const clickhouse = type('CUSTOM', { source: 'connector', connector_id: 'clickhouse' });
  const trino = type('CUSTOM', { source: 'connector', connector_id: 'trino' });
  const uploaded = type('CUSTOM', { source: 'uploaded', custom_driver_id: 'drv' });
  const types = [pgUploaded, pg, clickhouse, trino, uploaded];

  it('tells apart the options of one database type', () => {
    expect(findTypeOption(types, stored('POSTGRESQL'))).toBe(pg);
    expect(findTypeOption(types, stored('POSTGRESQL', { custom_driver_id: 'pg-drv' }))).toBe(
      pgUploaded,
    );
    expect(findTypeOption(types, stored('CUSTOM', { connector_id: 'trino' }))).toBe(trino);
    expect(findTypeOption(types, stored('CUSTOM', { custom_driver_id: 'drv' }))).toBe(uploaded);
  });

  it('matches an option whose null ids the API left out', () => {
    const option = { ...pg } as Partial<DatasourceTypeOption> as DatasourceTypeOption;
    Reflect.deleteProperty(option, 'connector_id');
    Reflect.deleteProperty(option, 'custom_driver_id');
    expect(findTypeOption([option], stored('POSTGRESQL', { connector_id: null }))).toBe(option);
  });

  it('never guesses when the driver or connector is gone', () => {
    expect(findTypeOption(types, stored('CUSTOM', { connector_id: 'gone' }))).toBeNull();
    expect(findTypeOption(types, stored('POSTGRESQL', { custom_driver_id: 'gone' }))).toBeNull();
    expect(findTypeOption([], stored('POSTGRESQL'))).toBeNull();
  });
});

describe('duplicateName', () => {
  it('marks the copy and keeps the mark within the name limit', () => {
    expect(duplicateName(i18n.t, 'Prod')).toBe('Prod (copy)');
    const long = duplicateName(i18n.t, 'x'.repeat(255));
    expect(long).toHaveLength(255);
    expect(long.endsWith('x (copy)')).toBe(true);
    expect(duplicateName(i18n.t, `${'x'.repeat(247)}🚀 tail`)).toBe(`${'x'.repeat(247)} (copy)`);
  });
});
