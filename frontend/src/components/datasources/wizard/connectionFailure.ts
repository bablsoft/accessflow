import type { TFunction } from 'i18next';
import type { ConnectionFailureReason } from '@/types/api';
import type { ConnectionFormValues } from './connectionPayload';
import type { engineFlags } from './engineFlags';

type EngineFlags = ReturnType<typeof engineFlags>;

/** The connection fields a failed test can point at. */
export type ConnectionFailureField = keyof Pick<
  ConnectionFormValues,
  | 'host'
  | 'database_name'
  | 'jdbc_url'
  | 'dynamodb_endpoint'
  | 'neo4j_bolt_uri'
  | 'snowflake_url_override'
  | 'bigquery_endpoint'
  | 'databricks_http_path'
  | 'api_key'
  | 'username'
  | 'password'
  | 'ssl_mode'
>;

/** A full URL names its own host, so the backend contacts that one instead of the host field. */
const namesHost = (url: string | undefined): boolean => !!url?.includes('://');

function addressField(
  flags: EngineFlags,
  values: Partial<ConnectionFormValues>,
): ConnectionFailureField {
  if (flags.isDynamic) return 'jdbc_url';
  if (flags.isBigQuery) return 'bigquery_endpoint';
  // Without a custom endpoint the host name is built from the AWS region.
  if (flags.isDynamoDb) {
    return values.dynamodb_endpoint?.trim() ? 'dynamodb_endpoint' : 'database_name';
  }
  if (flags.isNeo4j && values.neo4j_bolt_uri?.trim()) return 'neo4j_bolt_uri';
  if (flags.isSnowflake && namesHost(values.snowflake_url_override)) {
    return 'snowflake_url_override';
  }
  if (flags.isDatabricks && namesHost(values.databricks_http_path)) return 'databricks_http_path';
  return 'host';
}

function sslField(
  flags: EngineFlags,
  values: Partial<ConnectionFormValues>,
): ConnectionFailureField | null {
  const address = addressField(flags, values);
  // A URL carries its own TLS settings: the backend then never reads the SSL mode.
  if (address !== 'host' && address !== 'database_name') return address;
  // These always use the vendor's TLS and ignore the SSL mode, so no field can fix it.
  if (flags.isSnowflake || flags.isDatabricks || flags.isDynamoDb) return null;
  return 'ssl_mode';
}

/**
 * The field to correct after a failed connection test, or null when the cause names none. Only
 * returns a field `ConnectionStep` renders for that engine.
 */
export function failureField(
  reason: ConnectionFailureReason,
  flags: EngineFlags,
  values: Partial<ConnectionFormValues>,
): ConnectionFailureField | null {
  switch (reason) {
    case 'SSL':
      return sslField(flags, values);
    case 'AUTHENTICATION':
      if (flags.isSearchEngine && values.auth_method === 'api_key') return 'api_key';
      return flags.isBigQuery || flags.isDatabricks ? 'password' : 'username';
    case 'HOST_NOT_FOUND':
    case 'HOST_UNREACHABLE':
    case 'TIMEOUT':
      return addressField(flags, values);
    case 'DATABASE_NOT_FOUND':
      return flags.isDynamic ? 'jdbc_url' : 'database_name';
    case 'UNKNOWN':
      return null;
  }
}

/** The label a connection field carries for this engine, shared by the form and "Fix …". */
export function connectionFieldLabel(
  t: TFunction,
  field: ConnectionFailureField,
  flags: EngineFlags,
): string {
  switch (field) {
    case 'host':
      if (flags.isSnowflake) return t('datasources.create.field_account_host');
      if (flags.isDatabricks) return t('datasources.create.field_workspace_host');
      return t('datasources.create.field_host');
    case 'database_name':
      if (flags.isDynamoDb) return t('datasources.create.field_region');
      if (flags.isBigQuery) return t('datasources.create.field_gcp_project');
      if (flags.isDatabricks) return t('datasources.create.field_catalog');
      return t('datasources.create.field_database');
    case 'username':
      return flags.isDynamoDb
        ? t('datasources.create.field_access_key_id')
        : t('datasources.create.field_username');
    case 'password':
      if (flags.isDynamoDb) return t('datasources.create.field_secret_access_key');
      if (flags.isBigQuery) return t('datasources.create.field_service_account_json');
      if (flags.isDatabricks) return t('datasources.create.field_access_token');
      if (flags.isSnowflake) return t('datasources.create.field_password_or_key');
      return t('datasources.create.field_password');
    case 'api_key':
      return t('datasources.create.field_api_key');
    case 'ssl_mode':
      return t('datasources.create.field_ssl_mode');
    case 'jdbc_url':
      return t('datasources.create.field_jdbc_url');
    case 'dynamodb_endpoint':
      return t('datasources.create.field_dynamodb_endpoint');
    case 'neo4j_bolt_uri':
      return t('datasources.create.field_neo4j_bolt_uri');
    case 'snowflake_url_override':
      return t('datasources.create.field_snowflake_url_override');
    case 'bigquery_endpoint':
      return t('datasources.create.field_bigquery_endpoint');
    case 'databricks_http_path':
      return t('datasources.create.field_databricks_http_path');
  }
}
