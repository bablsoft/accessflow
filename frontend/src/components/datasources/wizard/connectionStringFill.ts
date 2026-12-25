import type { TFunction } from 'i18next';
import type { DatasourceTypeOption } from '@/types/api';
import {
  isBlockingIssue,
  parseConnectionString,
  type ConnectionStringIssue,
  type ParsedConnectionString,
} from '@/utils/connectionString';
import { connectionFieldLabel } from './connectionFailure';
import type { ConnectionFormValues } from './connectionPayload';
import { engineFlags } from './engineFlags';

/** The connection fields a pasted string can fill. */
export type ConnectionStringField = keyof Pick<
  ConnectionFormValues,
  | 'host'
  | 'port'
  | 'database_name'
  | 'jdbc_url'
  | 'snowflake_url_override'
  | 'neo4j_bolt_uri'
  | 'username'
  | 'password'
  | 'ssl_mode'
>;

/** What happened to a pasted string. Holds names only, never a value taken from it. */
export type ConnectionStringOutcome =
  | {
      kind: 'applied';
      type: DatasourceTypeOption;
      fields: ConnectionStringField[];
      ignored: string[];
      issues: ConnectionStringIssue[];
    }
  | { kind: 'unsupported'; type: DatasourceTypeOption; issues: ConnectionStringIssue[] }
  | { kind: 'mismatch'; detected: DatasourceTypeOption; selected: DatasourceTypeOption }
  | { kind: 'unavailable'; type: DatasourceTypeOption }
  | { kind: 'unrecognised' };

export interface ConnectionStringFill {
  type: DatasourceTypeOption;
  values: Partial<ConnectionFormValues>;
}

type FilledValues = Partial<Pick<ConnectionFormValues, ConnectionStringField>>;

function toFormValues(parsed: ParsedConnectionString): FilledValues {
  const flags = engineFlags(parsed.type);
  const values: FilledValues = {};
  if (flags.isDynamic) {
    values.jdbc_url = parsed.sanitizedUrl;
  } else {
    if (parsed.host) values.host = parsed.host;
    // A string without a port means the engine's default one.
    if (!flags.isSnowflake) values.port = parsed.port ?? parsed.type.default_port;
    if (parsed.database) values.database_name = parsed.database;
  }
  if (flags.isSnowflake) values.snowflake_url_override = parsed.sanitizedUrl;
  if (flags.isNeo4j && parsed.carriesUrl) values.neo4j_bolt_uri = parsed.sanitizedUrl;
  if (parsed.username) values.username = parsed.username;
  if (parsed.password) values.password = parsed.password;
  if (parsed.sslMode) values.ssl_mode = parsed.sslMode;
  return values;
}

/**
 * The values that undo what an earlier string filled, so that its password or its disabled TLS
 * never reaches the next server.
 */
export function clearedValues(
  type: DatasourceTypeOption,
  filled: readonly ConnectionStringField[],
): Partial<ConnectionFormValues> {
  const values: Partial<ConnectionFormValues> = {};
  for (const field of filled) {
    if (field === 'port') values.port = type.default_port;
    else if (field === 'ssl_mode') values.ssl_mode = type.default_ssl_mode;
    else values[field] = '';
  }
  return values;
}

/** Values the string does not name but that have to change with it. */
function impliedValues(
  parsed: ParsedConnectionString,
  previous: readonly ConnectionStringField[],
): Partial<ConnectionFormValues> {
  const flags = engineFlags(parsed.type);
  const values = clearedValues(parsed.type, previous);
  // A leftover URI would override the host and port just filled.
  if (flags.isNeo4j) values.neo4j_bolt_uri = '';
  // With an API key chosen, the username and password would be hidden and not sent.
  if (flags.isSearchEngine && (parsed.username || parsed.password)) values.auth_method = 'basic';
  return values;
}

/**
 * Decides what a pasted string does to the wizard: the form values to set, if any, and the outcome
 * to show. Without `selected` (the type step) the string picks the type; with it, a string for
 * another engine is refused. `previous` names the fields the last applied string filled.
 */
export function resolveConnectionString(
  raw: string,
  types: DatasourceTypeOption[],
  selected?: DatasourceTypeOption | null,
  previous: readonly ConnectionStringField[] = [],
): { outcome: ConnectionStringOutcome; fill?: ConnectionStringFill } {
  const parsed = parseConnectionString(raw, types, selected);
  if (!parsed) return { outcome: { kind: 'unrecognised' } };
  const { type, issues, ignored } = parsed;
  if (selected && type !== selected) {
    return { outcome: { kind: 'mismatch', detected: type, selected } };
  }
  if (issues.some(isBlockingIssue)) return { outcome: { kind: 'unsupported', type, issues } };
  if (!selected && type.driver_status === 'UNAVAILABLE') {
    return { outcome: { kind: 'unavailable', type } };
  }
  const values = toFormValues(parsed);
  return {
    outcome: {
      kind: 'applied',
      type,
      fields: Object.keys(values) as ConnectionStringField[],
      ignored,
      issues,
    },
    fill: { type, values: { ...impliedValues(parsed, previous), ...values } },
  };
}

export function connectionStringFieldLabel(
  t: TFunction,
  field: ConnectionStringField,
  type: DatasourceTypeOption,
): string {
  return field === 'port'
    ? t('datasources.create.field_port')
    : connectionFieldLabel(t, field, engineFlags(type));
}
