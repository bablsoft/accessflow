import { beforeEach, describe, expect, it, vi } from 'vitest';
import { render } from '@testing-library/react';
import { App as AntdApp, Form } from 'antd';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import i18n from '@/i18n';
import type { ConnectionFailureReason, DatasourceTypeOption, DbType } from '@/types/api';
import { CONNECTION_FAILURE_REASONS } from '@/utils/enumLabels';
import { connectionFieldLabel, failureField } from '../connectionFailure';
import type { ConnectionFormValues } from '../connectionPayload';
import { ConnectionStep } from '../ConnectionStep';
import { engineFlags } from '../engineFlags';

vi.mock('@/api/datasources', () => ({
  getSecretProviders: () => Promise.resolve({ providers: [] }),
  datasourceKeys: { secretProviders: () => ['datasources', 'secret-providers'] as const },
}));

type Values = Partial<ConnectionFormValues>;

const option = (
  code: DbType,
  source: DatasourceTypeOption['source'] = 'bundled',
): DatasourceTypeOption => ({
  code,
  category: 'RELATIONAL',
  display_name: code,
  icon_url: '',
  default_port: 1234,
  default_ssl_mode: 'REQUIRE',
  jdbc_url_template: '',
  driver_status: 'READY',
  bundled: true,
  source,
  custom_driver_id: null,
  connector_id: null,
  description: null,
  documentation_url: null,
  vendor_name: null,
  driver_class: null,
});

interface Case {
  name: string;
  type: DatasourceTypeOption;
  values?: Values;
  ssl: string | null;
  auth: string;
  address: string;
  database: string;
}

const PLAIN = { ssl: 'ssl_mode', auth: 'username', address: 'host', database: 'database_name' };
const plainEngines: DbType[] = [
  'POSTGRESQL',
  'MYSQL',
  'MARIADB',
  'ORACLE',
  'MSSQL',
  'MONGODB',
  'COUCHBASE',
  'REDIS',
  'CASSANDRA',
  'SCYLLADB',
  'NEO4J',
  'ELASTICSEARCH',
  'OPENSEARCH',
];

const CASES: Case[] = [
  ...plainEngines.map((code) => ({ name: code, type: option(code), ...PLAIN })),
  { name: 'SNOWFLAKE', type: option('SNOWFLAKE'), ...PLAIN, ssl: null },
  { name: 'CUSTOM from a connector', type: option('CUSTOM', 'connector'), ...PLAIN },
  {
    name: 'CUSTOM with a free-form URL',
    type: option('CUSTOM', 'uploaded'),
    ssl: 'jdbc_url',
    auth: 'username',
    address: 'jdbc_url',
    database: 'jdbc_url',
  },
  ...(['ELASTICSEARCH', 'OPENSEARCH'] as const).map((code) => ({
    name: `${code} with an API key`,
    type: option(code),
    values: { auth_method: 'api_key' } satisfies Values,
    ...PLAIN,
    auth: 'api_key',
  })),
  {
    name: 'NEO4J with a bolt URI',
    type: option('NEO4J'),
    values: { neo4j_bolt_uri: 'neo4j+s://x.databases.neo4j.io' },
    ...PLAIN,
    ssl: 'neo4j_bolt_uri',
    address: 'neo4j_bolt_uri',
  },
  {
    name: 'SNOWFLAKE with a URL override',
    type: option('SNOWFLAKE'),
    values: { snowflake_url_override: 'jdbc:snowflake://x/?warehouse=W' },
    ...PLAIN,
    ssl: 'snowflake_url_override',
    address: 'snowflake_url_override',
  },
  {
    name: 'DATABRICKS',
    type: option('DATABRICKS'),
    values: { databricks_http_path: '/sql/1.0/warehouses/abc' },
    ...PLAIN,
    ssl: null,
    auth: 'password',
  },
  {
    name: 'DATABRICKS with a full warehouse URL',
    type: option('DATABRICKS'),
    values: { databricks_http_path: 'https://h/sql/1.0/warehouses/abc' },
    ...PLAIN,
    auth: 'password',
    ssl: 'databricks_http_path',
    address: 'databricks_http_path',
  },
  {
    name: 'BIGQUERY',
    type: option('BIGQUERY'),
    ssl: 'bigquery_endpoint',
    auth: 'password',
    address: 'bigquery_endpoint',
    database: 'database_name',
  },
  { name: 'DYNAMODB', type: option('DYNAMODB'), ...PLAIN, ssl: null, address: 'database_name' },
  {
    name: 'DYNAMODB with an endpoint',
    type: option('DYNAMODB'),
    values: { dynamodb_endpoint: 'http://localhost:8000' },
    ...PLAIN,
    ssl: 'dynamodb_endpoint',
    address: 'dynamodb_endpoint',
  },
];

function SeededStep({ type, values }: { type: DatasourceTypeOption; values: Values }) {
  const [form] = Form.useForm<ConnectionFormValues>();
  form.setFieldsValue(values);
  return (
    <ConnectionStep
      form={form}
      formId="f"
      selectedType={type}
      onFinish={() => {}}
      onValuesChange={() => {}}
    />
  );
}

describe('failureField', () => {
  beforeEach(() => i18n.changeLanguage('en'));

  it.each(CASES)('points at the responsible field: $name', (c) => {
    const flags = engineFlags(c.type);
    const expected: Record<ConnectionFailureReason, string | null> = {
      SSL: c.ssl,
      AUTHENTICATION: c.auth,
      HOST_NOT_FOUND: c.address,
      HOST_UNREACHABLE: c.address,
      TIMEOUT: c.address,
      DATABASE_NOT_FOUND: c.database,
      UNKNOWN: null,
    };
    for (const reason of CONNECTION_FAILURE_REASONS) {
      expect([reason, failureField(reason, flags, c.values ?? {})]).toEqual([
        reason,
        expected[reason],
      ]);
    }
  });

  it.each(CASES)('only names fields the form shows, by the label it shows: $name', (c) => {
    const client = new QueryClient();
    const { container } = render(
      <QueryClientProvider client={client}>
        <AntdApp>
          <SeededStep type={c.type} values={c.values ?? {}} />
        </AntdApp>
      </QueryClientProvider>,
    );
    const flags = engineFlags(c.type);
    for (const reason of CONNECTION_FAILURE_REASONS) {
      const field = failureField(reason, flags, c.values ?? {});
      if (!field) continue;
      expect(container.querySelector(`#${field}`), field).not.toBeNull();
      expect(container.querySelector(`label[for="${field}"]`)?.textContent).toBe(
        connectionFieldLabel(i18n.t, field, flags),
      );
    }
  });
});
