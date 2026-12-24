import type { DatasourceTypeOption, DbType, SslMode } from '@/types/api';
import { SEARCH_ENGINES } from './dbTypeGroups';
import { isSecretParameter, REDACTED, urlContainsCredentials } from './jdbcUrlCredentials';

/**
 * Reads a database connection string in the browser. Nothing here logs, stores or sends the string,
 * and only `password` ever holds the password: `sanitizedUrl`, `ignored` and `issues` never do.
 */
export type ConnectionStringIssue =
  | 'MONGODB_SRV'
  | 'MULTIPLE_HOSTS'
  | 'ORACLE_DESCRIPTOR'
  | 'NAMED_INSTANCE'
  | 'NO_CONNECTION_STRING'
  | 'CREDENTIAL_NOT_REMOVED'
  | 'ORACLE_SID'
  | 'MONGODB_AUTH_SOURCE'
  | 'PATH_NOT_SUPPORTED';

/** These leave part of the string out; every other issue means none of it can be used. */
const PARTIAL_ISSUES: readonly ConnectionStringIssue[] = [
  'ORACLE_SID',
  'MONGODB_AUTH_SOURCE',
  'PATH_NOT_SUPPORTED',
];

export const isBlockingIssue = (issue: ConnectionStringIssue): boolean =>
  !PARTIAL_ISSUES.includes(issue);

export interface ParsedConnectionString {
  type: DatasourceTypeOption;
  host?: string;
  port?: number;
  database?: string;
  username?: string;
  password?: string;
  sslMode?: SslMode;
  /** The string without any credential; empty when a blocking issue was found. */
  sanitizedUrl: string;
  /** The engine takes `sanitizedUrl` itself, so its parameters are kept rather than ignored. */
  carriesUrl: boolean;
  /** Names of the parameters that were not used. */
  ignored: string[];
  issues: ConnectionStringIssue[];
}

type ParsedFields = Omit<ParsedConnectionString, 'type' | 'sanitizedUrl' | 'carriesUrl'>;

interface Param {
  raw: string;
  name: string;
  key: string;
  value: string;
}

const SCHEME_TYPES: Record<string, DbType> = {
  postgres: 'POSTGRESQL',
  postgresql: 'POSTGRESQL',
  mysql: 'MYSQL',
  mariadb: 'MARIADB',
  sqlserver: 'MSSQL',
  mssql: 'MSSQL',
  mongodb: 'MONGODB',
  'mongodb+srv': 'MONGODB',
  redis: 'REDIS',
  rediss: 'REDIS',
  bolt: 'NEO4J',
  'bolt+s': 'NEO4J',
  'bolt+ssc': 'NEO4J',
  neo4j: 'NEO4J',
  'neo4j+s': 'NEO4J',
  'neo4j+ssc': 'NEO4J',
  couchbase: 'COUCHBASE',
  couchbases: 'COUCHBASE',
};

// Engine plugins have no `jdbc_url_template` to match against.
const TEMPLATELESS_JDBC_TYPES: Record<string, DbType> = {
  snowflake: 'SNOWFLAKE',
  databricks: 'DATABRICKS',
  bigquery: 'BIGQUERY',
};

// Schemes whose own default port differs from the `default_port` of their database type.
const SCHEME_PORTS: Record<string, number> = { couchbases: 11207, http: 80, https: 443 };

const USER_KEYS = ['user', 'username'];
const PASSWORD_KEYS = ['password', 'pwd', 'passwd', 'pass'];
const HOST = String.raw`\[[0-9A-Fa-f:.%]+\]|[^\s:/?#()=,@%[\]{}"'<>]*`;
const HOST_PORT = new RegExp(`^(${HOST})(?::(\\d{1,5}))?$`);
const ORACLE_SERVICE = new RegExp(`^(//)?(${HOST})(?::(\\d{1,5}))?(?:/([^/:?\\s]*))?(?:\\?(.*))?$`);
const ORACLE_SID = new RegExp(`^(${HOST}):(\\d{1,5}):[^/:?\\s]+(?:\\?(.*))?$`);
const PARAM_NAME = /^[A-Za-z0-9_.-]+$/;
const ASSIGNMENT = /([A-Za-z0-9_.-]+)\s*(?:=|:\s)\s*(?=([^&;?,:=\s]*))/g;
// A stray character here means the segment holds more than the name of a database.
const NOT_A_DATABASE = /[:;="'<>]/;

function decode(value: string): string {
  try {
    return decodeURIComponent(value);
  } catch {
    // A stray `%` means the value was never encoded.
    return value;
  }
}

function toParam(raw: string, separator: '&' | ';'): Param {
  const eq = raw.indexOf('=');
  const name = (eq < 0 ? raw : raw.slice(0, eq)).trim();
  const text = eq < 0 ? '' : raw.slice(eq + 1);
  const braced = /^\s*\{([\s\S]*)\}\s*$/.exec(text)?.[1];
  const value =
    separator === '&' ? decode(text) : braced === undefined ? text : braced.replaceAll('}}', '}');
  return { raw, name, key: name.toLowerCase(), value };
}

function splitParams(text: string, separator: '&' | ';'): Param[] {
  // SQL Server wraps a value holding a `;` in braces.
  const parts =
    separator === '&'
      ? text.split('&')
      : (text.match(/[^;={]*=\s*\{(?:[^}]|\}\})*\}[^;]*|[^;]+/g) ?? []);
  return parts.filter((part) => part.trim() !== '').map((part) => toParam(part, separator));
}

function splitUserinfo(userinfo: string): { username?: string; password?: string } {
  const colon = userinfo.indexOf(':');
  return colon < 0
    ? { username: decode(userinfo) || undefined }
    : {
        username: decode(userinfo.slice(0, colon)) || undefined,
        password: decode(userinfo.slice(colon + 1)) || undefined,
      };
}

export interface ExtractedCredentials {
  url: string;
  username?: string;
  password?: string;
  /** Names of removed secret parameters that are neither the username nor the password. */
  dropped: string[];
  /** A secret was removed, but a bare word next to it may be the rest of that secret. */
  leftover: boolean;
}

/** Takes the username, the password and every other secret out of a connection URL. */
export function extractUrlCredentials(raw: string): ExtractedCredentials {
  let url = raw.trim();
  let found: { username?: string; password?: string } = {};

  const oracle = /^(jdbc:oracle:[a-z0-9]+:)([^/@:\s]*)(?:\/(.*))?@(.*)$/i.exec(url);
  if (oracle) {
    found = { username: oracle[2] || undefined, password: oracle[3] || undefined };
    url = `${oracle[1]}@${oracle[4]}`;
  } else {
    const authority = /^([^/?#]*:\/\/)([^/?#\s]*)/.exec(url);
    if (authority) {
      const start = authority[1]!.length;
      // In `//host;user=a@b` the `@` belongs to a parameter.
      const beforeParams = authority[2]!.replace(/;\s*[A-Za-z_][^=;]*=.*$/, '');
      const at = beforeParams.lastIndexOf('@');
      if (at >= 0) {
        found = splitUserinfo(beforeParams.slice(0, at));
        url = url.slice(0, start) + url.slice(start + at + 1);
      }
    }
  }

  const dropped: string[] = [];
  let leftover = false;
  const query = url.indexOf('?');
  const semicolon = url.search(/;\s*[A-Za-z_][^=;]*=/);
  const bySemicolon = semicolon >= 0 && (query < 0 || semicolon < query);
  const paramsAt = bySemicolon ? semicolon : query;
  if (paramsAt >= 0) {
    const separator = bySemicolon ? ';' : '&';
    let removedSecret = false;
    const kept = splitParams(url.slice(paramsAt + 1), separator).filter((param) => {
      if (USER_KEYS.includes(param.key)) {
        found.username ??= param.value || undefined;
        return false;
      }
      if (PASSWORD_KEYS.includes(param.key)) {
        found.password ??= param.value || undefined;
        removedSecret = true;
        return false;
      }
      if (isSecretParameter(param.name, param.value)) {
        dropped.push(param.name);
        removedSecret = true;
        return false;
      }
      return true;
    });
    // `password=a&b` holds a password `a&b` that was not encoded; `password={a;b` lost its brace.
    leftover =
      (removedSecret && kept.some((param) => !param.raw.includes('='))) ||
      (bySemicolon && /^\{(?!.*\}$)/.test(found.password ?? ''));
    const tail = kept.map((param) => param.raw).join(separator);
    url = url.slice(0, paramsAt) + (tail ? url.charAt(paramsAt) + tail : '');
  }
  // A masked URL copied from AccessFlow has no password to take.
  if (found.password === REDACTED) found.password = undefined;
  return { url, ...found, dropped, leftover };
}

/**
 * The credentials of a free-form URL, or null when it has no password or when taking the
 * credentials out would lose another secret or leave one behind.
 */
export function movableCredentials(url: string | null | undefined): ExtractedCredentials | null {
  if (!url?.trim()) return null;
  const extracted = extractUrlCredentials(url);
  return extracted.password && extracted.dropped.length === 0 && isClean(extracted)
    ? extracted
    : null;
}

/**
 * With the credentials out, an `@` belongs to a password with an unencoded delimiter. Two cases
 * cannot: `jdbc:sqlserver:` has no userinfo, and an `@` before another one or at the very end has
 * no host behind it (Azure writes `appName=@account@`).
 */
function hasStrayAt(url: string): boolean {
  return url
    .replace(/^jdbc:oracle:[a-z0-9]+:@/i, '')
    .replace(/^(jdbc:sqlserver:[^;]*);.*$/i, '$1')
    .replace(/@[\w.-]*(?=@)/g, '')
    .replace(/@$/, '')
    .includes('@');
}

/** Whether nothing of the credentials can still be in the URL; when unsure, it is not. */
function isClean({ url, leftover }: ExtractedCredentials): boolean {
  if (leftover || urlContainsCredentials(url)) return false;
  if (hasStrayAt(url)) return false;
  // Some drivers put parameters after a `:` or a `,`, where they are not taken out.
  return ![...url.matchAll(ASSIGNMENT)].some(
    ([, name = '', value = '']) =>
      isSecretParameter(name, value) ||
      (value !== '' && [...USER_KEYS, ...PASSWORD_KEYS].includes(name.toLowerCase())),
  );
}

const isFreeForm = (type: DatasourceTypeOption) =>
  type.code === 'CUSTOM' && type.source !== 'connector';

const templateScheme = (type: DatasourceTypeOption) =>
  /^jdbc:([^:]+):/i.exec(type.jdbc_url_template ?? '')?.[1]?.toLowerCase();

function matchesType(type: DatasourceTypeOption, jdbc: boolean, scheme: string): boolean {
  if (!jdbc) return SCHEME_TYPES[scheme] === type.code;
  return templateScheme(type) === scheme || TEMPLATELESS_JDBC_TYPES[scheme] === type.code;
}

/** Whether any connection string can be read for this database type. */
export function acceptsConnectionString(type: DatasourceTypeOption): boolean {
  return (
    isFreeForm(type) ||
    type.code === 'SNOWFLAKE' ||
    SEARCH_ENGINES.includes(type.code) ||
    Object.values(SCHEME_TYPES).includes(type.code) ||
    templateScheme(type) !== undefined
  );
}

function matchesSelected(type: DatasourceTypeOption, jdbc: boolean, scheme: string): boolean {
  if (isFreeForm(type)) return jdbc;
  const http = scheme === 'http' || scheme === 'https';
  return (
    matchesType(type, jdbc, scheme) || (!jdbc && http && SEARCH_ENGINES.includes(type.code))
  );
}

const SOURCE_ORDER = { bundled: 0, connector: 1, uploaded: 2 } as const;

function detectType(
  types: DatasourceTypeOption[],
  jdbc: boolean,
  scheme: string,
): DatasourceTypeOption | undefined {
  const matches = types
    .filter((type) => matchesType(type, jdbc, scheme))
    .sort((a, b) => SOURCE_ORDER[a.source] - SOURCE_ORDER[b.source]);
  return matches.find((type) => type.driver_status !== 'UNAVAILABLE') ?? matches[0];
}

/** Removes the parameters it uses, so that what is left is what gets reported as ignored. */
class ParamBag {
  constructor(private params: Param[]) {}

  get(...keys: string[]): string | undefined {
    return this.params.findLast((param) => keys.includes(param.key))?.value;
  }

  flag(...keys: string[]): string | undefined {
    return this.get(...keys)?.trim().toLowerCase();
  }

  use(...keys: string[]): void {
    this.params = this.params.filter((param) => !keys.includes(param.key));
  }

  take(...keys: string[]): string | undefined {
    const value = this.get(...keys);
    this.use(...keys);
    return value || undefined;
  }

  has(key: string): boolean {
    return this.params.some((param) => param.key === key);
  }

  get names(): string[] {
    return this.params.map((param) => param.name);
  }
}

const NAMED_SSL_MODES: Partial<Record<DbType, Record<string, SslMode>>> = {
  POSTGRESQL: {
    disable: 'DISABLE',
    require: 'REQUIRE',
    'verify-ca': 'VERIFY_CA',
    'verify-full': 'VERIFY_FULL',
  },
  MYSQL: {
    disabled: 'DISABLE',
    required: 'REQUIRE',
    verify_ca: 'VERIFY_CA',
    verify_identity: 'VERIFY_FULL',
  },
  MARIADB: {
    disable: 'DISABLE',
    trust: 'REQUIRE',
    'verify-ca': 'VERIFY_CA',
    'verify-full': 'VERIFY_FULL',
  },
};

/** The inverse of the backend's `DefaultJdbcCoordinatesFactory` and the engines' own factories. */
function readSslMode(code: DbType, scheme: string, params: ParamBag): SslMode | undefined {
  const named = params.flag('sslmode', 'ssl-mode');
  if (named !== undefined) {
    const mode = NAMED_SSL_MODES[code]?.[named];
    if (mode) params.use('sslmode', 'ssl-mode');
    if (code === 'MYSQL' && mode === 'DISABLE') dropKeyRetrieval(params);
    return mode;
  }
  switch (code) {
    case 'MYSQL': {
      const useSsl = params.flag('usessl');
      const verify = params.flag('verifyservercertificate') === 'true';
      if (useSsl === 'false') {
        params.use('usessl', 'requiressl', 'verifyservercertificate');
        dropKeyRetrieval(params);
        return 'DISABLE';
      }
      // useSSL=true alone lets the driver fall back to plain text, which no SSL mode expresses.
      if (useSsl === 'true' && (verify || params.flag('requiressl') === 'true')) {
        params.use('usessl', 'requiressl', 'verifyservercertificate');
        return verify ? 'VERIFY_FULL' : 'REQUIRE';
      }
      return undefined;
    }
    case 'MARIADB':
      return readTrustFlags(params, 'usessl');
    case 'MSSQL':
      return readTrustFlags(params, 'encrypt');
    case 'MONGODB': {
      const tls = params.flag('tls', 'ssl');
      if (tls !== 'true' && tls !== 'false') return undefined;
      const trustAny = params.flag('tlsallowinvalidcertificates') === 'true';
      params.use('tls', 'ssl', 'tlsallowinvalidcertificates');
      if (tls === 'false') return 'DISABLE';
      return trustAny ? 'REQUIRE' : 'VERIFY_FULL';
    }
    case 'REDIS':
      return scheme === 'rediss' ? 'VERIFY_FULL' : 'DISABLE';
    case 'COUCHBASE':
      return scheme === 'couchbases' ? 'VERIFY_FULL' : 'DISABLE';
    case 'NEO4J':
      if (scheme.endsWith('+ssc')) return 'REQUIRE';
      return scheme.endsWith('+s') ? 'VERIFY_FULL' : 'DISABLE';
    case 'ELASTICSEARCH':
    case 'OPENSEARCH':
      return scheme === 'https' ? 'VERIFY_FULL' : 'DISABLE';
    default:
      return undefined;
  }
}

/** AccessFlow adds this MySQL parameter itself when TLS is off. */
function dropKeyRetrieval(params: ParamBag): void {
  if (params.flag('allowpublickeyretrieval') === 'true') params.use('allowpublickeyretrieval');
}

function readTrustFlags(params: ParamBag, tlsKey: string): SslMode | undefined {
  const tls = params.flag(tlsKey);
  if (tls !== 'true' && tls !== 'false') return undefined;
  const trustAny = params.flag('trustservercertificate') === 'true';
  params.use(tlsKey, 'trustservercertificate');
  if (tls === 'false') return 'DISABLE';
  return trustAny ? 'REQUIRE' : 'VERIFY_FULL';
}

const blocked = (issue: ConnectionStringIssue): ParsedFields => ({ ignored: [], issues: [issue] });

// Parameters that name what the address itself usually does.
const HOST_KEYS: Partial<Record<DbType, string[]>> = {
  MSSQL: ['servername', 'server'],
  POSTGRESQL: ['host'],
};
const PORT_KEYS: Partial<Record<DbType, string[]>> = {
  MSSQL: ['portnumber', 'port'],
  POSTGRESQL: ['port'],
};
const DATABASE_KEYS: Partial<Record<DbType, string[]>> = {
  MSSQL: ['databasename', 'database'],
  SNOWFLAKE: ['db', 'database'],
};

function toPort(text: string | undefined): number | undefined | null {
  if (text === undefined) return undefined;
  const port = /^\d{1,5}$/.test(text) ? Number(text) : 0;
  return port >= 1 && port <= 65535 ? port : null;
}

function parseAuthority(
  code: DbType,
  jdbc: boolean,
  scheme: string,
  rest: string,
  signedIn: boolean,
): ParsedFields | null {
  if (!rest.startsWith('//')) {
    // jdbc:mysql:loadbalance://…, jdbc:mariadb:replication://… name several servers.
    return jdbc && /^[a-z-]+:\/\//i.test(rest) ? blocked('MULTIPLE_HOSTS') : null;
  }
  const body = rest.slice(2);
  const semicolons = code === 'MSSQL' && jdbc;
  const authorityEnd = body.search(semicolons ? /[/?#;]/ : /[/?#]/);
  const authority = authorityEnd < 0 ? body : body.slice(0, authorityEnd);
  const tail = authorityEnd < 0 ? '' : body.slice(authorityEnd);
  const paramsAt = tail.indexOf(semicolons ? ';' : '?');
  const path = paramsAt < 0 ? tail : tail.slice(0, paramsAt);
  if (/[#\s]/.test(path) || (semicolons && path !== '')) return null;
  if (authority.includes(',')) return blocked('MULTIPLE_HOSTS');

  const address = HOST_PORT.exec(authority);
  if (!address) return null;
  const params = splitParams(
    paramsAt < 0 ? '' : tail.slice(paramsAt + 1),
    semicolons ? ';' : '&',
  );
  if (params.some((param) => !PARAM_NAME.test(param.name))) return null;
  const bag = new ParamBag(params);
  const host = address[1] || bag.take(...(HOST_KEYS[code] ?? []));
  const port = toPort(address[2] ?? bag.take(...(PORT_KEYS[code] ?? [])));
  if (!host || port === null || !HOST_PORT.test(host)) return null;
  const segment = path.replace(/^\//, '').replace(/\/$/, '');
  const namedDatabase = bag.take(...(DATABASE_KEYS[code] ?? []));
  // With the database in a parameter, the path of a sqlserver:// address is the instance.
  const instance =
    host.includes('\\') || bag.has('instancename') || (!!segment && !!namedDatabase);
  if (code === 'MSSQL' && port === undefined && instance) return blocked('NAMED_INSTANCE');

  const issues: ConnectionStringIssue[] = [];
  let database = namedDatabase;
  if (SEARCH_ENGINES.includes(code)) {
    if (segment) issues.push('PATH_NOT_SUPPORTED');
  } else if (segment.includes('/')) {
    return null;
  } else {
    database ??= decode(segment) || undefined;
  }
  if (NOT_A_DATABASE.test(namedDatabase ?? segment)) return null;
  if (code === 'MONGODB' && signedIn) {
    // AccessFlow always signs in against `admin`; MongoDB defaults to the database in the path.
    const authSource = bag.take('authsource') ?? database ?? 'admin';
    if (authSource !== 'admin') issues.push('MONGODB_AUTH_SOURCE');
  }
  const sslMode = readSslMode(code, scheme, bag);
  return {
    host,
    port: port ?? SCHEME_PORTS[scheme],
    database,
    sslMode,
    ignored: bag.names,
    issues,
  };
}

function parseOracle(rest: string): ParsedFields | null {
  const address = /^thin:@(.*)$/i.exec(rest)?.[1];
  if (address === undefined) return null;
  const names = (query: string | undefined) => {
    const params = splitParams(query ?? '', '&').map((param) => param.name);
    return params.every((name) => PARAM_NAME.test(name)) ? params : null;
  };

  const sid = ORACLE_SID.exec(address);
  if (sid) {
    const port = toPort(sid[2]);
    const ignored = names(sid[3]);
    if (port === null || !ignored) return null;
    return { host: sid[1] || undefined, port, ignored, issues: ['ORACLE_SID'] };
  }
  const service = ORACLE_SERVICE.exec(address);
  // A bare word is a tnsnames.ora alias.
  if (!service?.[2] || !(service[1] || service[3] || service[4])) {
    return blocked('ORACLE_DESCRIPTOR');
  }
  const port = toPort(service[3]);
  const ignored = names(service[5]);
  if (port === null || !ignored) return null;
  return { host: service[2], port, database: service[4] || undefined, ignored, issues: [] };
}

/**
 * Reads `raw` against the offered database types, or returns null when it is not a connection
 * string for any of them. Pass `selected` once a type is chosen: it wins over another match, and
 * `http(s)://` and the free-form URL of an uploaded driver mean nothing without it. The returned
 * `type` differs from `selected` when the string belongs to another engine.
 */
export function parseConnectionString(
  raw: string,
  types: DatasourceTypeOption[],
  selected?: DatasourceTypeOption | null,
): ParsedConnectionString | null {
  const head = /^(jdbc:)?([a-z][a-z0-9+.-]*):/i.exec(raw.trim());
  // Several lines are not one connection string, and the next line may hold a secret.
  if (!head || /[\r\n\t]/.test(raw.trim())) return null;
  const jdbc = !!head[1];
  const scheme = head[2]!.toLowerCase();
  const type =
    selected && matchesSelected(selected, jdbc, scheme)
      ? selected
      : detectType(types, jdbc, scheme);
  if (!type) return null;

  const { code } = type;
  const refuse = (issue: ConnectionStringIssue): ParsedConnectionString => ({
    type,
    sanitizedUrl: '',
    carriesUrl: false,
    ...blocked(issue),
  });
  if (code === 'DATABRICKS' || code === 'BIGQUERY') return refuse('NO_CONNECTION_STRING');
  if (scheme === 'mongodb+srv') return refuse('MONGODB_SRV');

  const extracted = extractUrlCredentials(raw);
  const { url, dropped } = extracted;
  let { username, password } = extracted;
  // redis://secret@host has a password and no username.
  if (code === 'REDIS' && !password && !raw.includes(':@')) [username, password] = [undefined, username];
  const freeForm = isFreeForm(type);
  if (!freeForm && code !== 'ORACLE' && hasStrayAt(url)) return null;
  let fields: ParsedFields | null;
  if (freeForm) {
    fields = { ignored: [], issues: [] };
  } else {
    const rest = url.slice(head[0].length);
    fields =
      code === 'ORACLE'
        ? parseOracle(rest)
        : parseAuthority(code, jdbc, scheme, rest, !!username);
  }
  if (!fields) return null;
  const blocking = fields.issues.find(isBlockingIssue);
  if (blocking) return refuse(blocking);
  if (!isClean(extracted)) return refuse('CREDENTIAL_NOT_REMOVED');

  // Only a plain bolt:// address is fully described by the host and port fields.
  const carriesUrl = freeForm || code === 'SNOWFLAKE' || (code === 'NEO4J' && scheme !== 'bolt');
  return {
    type,
    ...fields,
    username,
    password,
    sanitizedUrl: url,
    carriesUrl,
    ignored: carriesUrl ? dropped : [...fields.ignored, ...dropped],
  };
}
