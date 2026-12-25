import { describe, expect, it } from 'vitest';
import type { DatasourceTypeOption, DbType, SslMode } from '@/types/api';
import {
  acceptsConnectionString,
  extractUrlCredentials,
  isBlockingIssue,
  movableCredentials,
  parseConnectionString,
} from './connectionString';

const TEMPLATES: Partial<Record<DbType, string>> = {
  POSTGRESQL: 'jdbc:postgresql://{host}:{port}/{database_name}',
  MYSQL: 'jdbc:mysql://{host}:{port}/{database_name}',
  MARIADB: 'jdbc:mariadb://{host}:{port}/{database_name}',
  ORACLE: 'jdbc:oracle:thin:@//{host}:{port}/{database_name}',
  MSSQL: 'jdbc:sqlserver://{host}:{port};databaseName={database_name}',
};

function type(code: DbType, over: Partial<DatasourceTypeOption> = {}): DatasourceTypeOption {
  return {
    code,
    category: 'RELATIONAL',
    display_name: code,
    icon_url: '',
    default_port: 1,
    default_ssl_mode: 'REQUIRE',
    jdbc_url_template: TEMPLATES[code] ?? '',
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

const CLICKHOUSE = type('CUSTOM', {
  source: 'connector',
  connector_id: 'clickhouse',
  jdbc_url_template: 'jdbc:ch://{host}:{port}/{database_name}',
});
const FREE_FORM = type('CUSTOM', { source: 'uploaded', custom_driver_id: 'd1' });
const ES = type('ELASTICSEARCH');
const TYPES = [
  ...(
    [
      'POSTGRESQL',
      'MYSQL',
      'MARIADB',
      'ORACLE',
      'MSSQL',
      'MONGODB',
      'REDIS',
      'NEO4J',
      'COUCHBASE',
      'SNOWFLAKE',
      'DATABRICKS',
      'BIGQUERY',
      'DYNAMODB',
    ] as DbType[]
  ).map((code) => type(code)),
  ES,
  CLICKHOUSE,
  FREE_FORM,
];

const parse = (raw: string, selected?: DatasourceTypeOption) =>
  parseConnectionString(raw, TYPES, selected);

const PW = 'S3cretPw';

describe('parseConnectionString', () => {
  it.each<[string, DbType, Record<string, unknown>]>([
    [
      `postgres://svc:${PW}@db.internal:5432/app?sslmode=require`,
      'POSTGRESQL',
      { host: 'db.internal', port: 5432, database: 'app', sslMode: 'REQUIRE' },
    ],
    [`postgresql://svc:${PW}@db/app`, 'POSTGRESQL', { host: 'db', port: undefined }],
    [
      `jdbc:postgresql://db:5433/app?user=svc&password=${PW}`,
      'POSTGRESQL',
      { host: 'db', port: 5433, database: 'app' },
    ],
    [`mysql://svc:${PW}@db:3306/app`, 'MYSQL', { port: 3306, database: 'app' }],
    [`jdbc:mysql://db:3306/app?username=svc&password=${PW}`, 'MYSQL', { database: 'app' }],
    [`mariadb://svc:${PW}@db:3306/app`, 'MARIADB', { database: 'app' }],
    [
      `jdbc:sqlserver://db:1433;databaseName=app;user=svc;password=${PW};encrypt=true`,
      'MSSQL',
      { host: 'db', port: 1433, database: 'app', sslMode: 'VERIFY_FULL' },
    ],
    [
      `sqlserver://svc:${PW}@db:1433?database=app&encrypt=false`,
      'MSSQL',
      { host: 'db', database: 'app', sslMode: 'DISABLE' },
    ],
    [`mssql://svc:${PW}@db\\inst:1433/app`, 'MSSQL', { host: 'db\\inst', database: 'app' }],
    [
      `jdbc:oracle:thin:svc/${PW}@//db:1521/ORCL`,
      'ORACLE',
      { host: 'db', port: 1521, database: 'ORCL' },
    ],
    [`jdbc:oracle:thin:svc/${PW}@db:1521/ORCL`, 'ORACLE', { host: 'db', database: 'ORCL' }],
    [`mongodb://svc:${PW}@db:27017/app?authSource=admin`, 'MONGODB', { port: 27017, database: 'app' }],
    [`redis://svc:${PW}@db:6379/3`, 'REDIS', { database: '3', sslMode: 'DISABLE' }],
    [`bolt://svc:${PW}@db:7687`, 'NEO4J', { port: 7687, database: undefined }],
    [`couchbase://svc:${PW}@db/bucket`, 'COUCHBASE', { host: 'db', database: 'bucket' }],
    [
      `jdbc:snowflake://acct.snowflakecomputing.com/?db=DW&warehouse=WH&user=svc&password=${PW}`,
      'SNOWFLAKE',
      { host: 'acct.snowflakecomputing.com', database: 'DW' },
    ],
    [`jdbc:ch://svc:${PW}@db:8123/app`, 'CUSTOM', { host: 'db', port: 8123, database: 'app' }],
  ])('reads %s', (raw, code, expected) => {
    const parsed = parse(raw);
    expect(parsed?.type.code).toBe(code);
    expect(parsed).toMatchObject({ username: 'svc', password: PW, issues: [], ...expected });
    expect(JSON.stringify({ ...parsed, password: undefined })).not.toContain(PW);
  });

  // Each row is what DefaultJdbcCoordinatesFactory writes for the mode on the right.
  it.each<[string, SslMode]>([
    ['jdbc:postgresql://h:1/d?sslmode=disable', 'DISABLE'],
    ['jdbc:postgresql://h:1/d?sslmode=require', 'REQUIRE'],
    ['jdbc:postgresql://h:1/d?sslmode=verify-ca', 'VERIFY_CA'],
    ['jdbc:postgresql://h:1/d?sslmode=verify-full', 'VERIFY_FULL'],
    ['jdbc:mysql://h:1/d?useSSL=false&allowPublicKeyRetrieval=true', 'DISABLE'],
    ['jdbc:mysql://h:1/d?useSSL=true&requireSSL=true', 'REQUIRE'],
    ['jdbc:mysql://h:1/d?useSSL=true&verifyServerCertificate=true', 'VERIFY_FULL'],
    ['jdbc:mariadb://h:1/d?useSsl=false', 'DISABLE'],
    ['jdbc:mariadb://h:1/d?useSsl=true&trustServerCertificate=true', 'REQUIRE'],
    ['jdbc:mariadb://h:1/d?useSsl=true&trustServerCertificate=false', 'VERIFY_FULL'],
    ['jdbc:sqlserver://h:1;databaseName=d;encrypt=false', 'DISABLE'],
    ['jdbc:sqlserver://h:1;databaseName=d;encrypt=true;trustServerCertificate=true', 'REQUIRE'],
    [
      'jdbc:sqlserver://h:1;databaseName=d;encrypt=true;trustServerCertificate=false',
      'VERIFY_FULL',
    ],
    ['mysql://h/d?ssl-mode=REQUIRED', 'REQUIRE'],
    ['jdbc:mysql://h/d?sslMode=VERIFY_IDENTITY', 'VERIFY_FULL'],
    ['jdbc:mysql://h/d?sslMode=DISABLED&allowPublicKeyRetrieval=true', 'DISABLE'],
    ['jdbc:mariadb://h/d?sslMode=trust', 'REQUIRE'],
    ['mongodb://h/d?tls=false', 'DISABLE'],
    ['mongodb://h/d?ssl=true', 'VERIFY_FULL'],
    ['mongodb://h/d?tls=true&tlsAllowInvalidCertificates=true', 'REQUIRE'],
    ['rediss://h/0', 'VERIFY_FULL'],
    ['couchbases://h', 'VERIFY_FULL'],
    ['neo4j://h', 'DISABLE'],
    ['neo4j+s://h', 'VERIFY_FULL'],
    ['bolt+ssc://h', 'REQUIRE'],
  ])('maps the TLS settings of %s to %s', (raw, mode) => {
    expect(parse(raw)).toMatchObject({ sslMode: mode, ignored: [] });
  });

  it.each([
    ['postgres://h/d?sslmode=prefer&application_name=x', ['sslmode', 'application_name']],
    ['jdbc:mysql://h/d?useSSL=true', ['useSSL']],
    ['jdbc:mysql://h/d?sslMode=PREFERRED&useSSL=false', ['sslMode', 'useSSL']],
    ['jdbc:sqlserver://h:1;databaseName=d;encrypt=strict', ['encrypt']],
    ['jdbc:mariadb://h/d?trustServerCertificate=true', ['trustServerCertificate']],
    ['mongodb://h/d?authSource=app&replicaSet=rs0', ['authSource', 'replicaSet']],
    ['jdbc:ch://h/d?ssl=true', ['ssl']],
    ['jdbc:oracle:thin:@//h:1/s?oracle.net.x=1', ['oracle.net.x']],
  ])('leaves the SSL mode unset for %s and names what it ignored', (raw, ignored) => {
    const parsed = parse(raw);
    expect(parsed?.sslMode).toBeUndefined();
    expect(parsed?.ignored).toEqual(ignored);
  });

  it('decodes percent-encoded credentials and database names', () => {
    expect(parse('postgres://a%40b:p%40ss%2F@h/my%20db')).toMatchObject({
      username: 'a@b',
      password: 'p@ss/',
      database: 'my db',
    });
    // Not valid percent-encoding, so it is taken as typed.
    expect(parse('postgres://svc:100%@h/d')?.password).toBe('100%');
  });

  it.each([
    ['postgres://svc:p@ss@h/d', 'p@ss'],
    ['postgres://svc:p;x@h/d', 'p;x'],
    ['jdbc:sqlserver://h:1;databaseName=d;user=svc;password={a;b}}c}', 'a;b}c'],
    ['jdbc:sqlserver://h:1;databaseName=d;user=svc;password=a@b/c?d', 'a@b/c?d'],
    ['jdbc:oracle:thin:svc/p@ss@//h:1/s', 'p@ss'],
    ['postgres://h/d?user=svc&password=a;b', 'a;b'],
  ])('keeps the whole password of %s', (raw, password) => {
    const parsed = parse(raw);
    expect(parsed).toMatchObject({ host: 'h', username: 'svc', password });
    expect(parsed!.sanitizedUrl).not.toContain(password);
  });

  it('keeps an @ inside a user parameter', () => {
    expect(parse('jdbc:sqlserver://h:1;databaseName=d;user=a@b.com;password=x')).toMatchObject({
      host: 'h',
      username: 'a@b.com',
    });
  });

  it('reads a password without a username, as Redis allows', () => {
    const parsed = parse('redis://:pw@h:6379');
    expect(parsed).toMatchObject({ host: 'h', password: 'pw', database: undefined });
    expect(parsed?.username).toBeUndefined();
  });

  it.each([
    ['couchbases://h', 11207],
    ['couchbases://h:11999', 11999],
    ['couchbase://h', undefined],
    ['rediss://h', undefined],
  ])('reads the port of %s as %s', (raw, port) => {
    expect(parse(raw)?.port).toBe(port);
  });

  it.each([
    ['mongodb://u:p@h/app', ['MONGODB_AUTH_SOURCE']],
    ['mongodb://u:p@h/app?authSource=users', ['MONGODB_AUTH_SOURCE']],
    ['mongodb://u:p@h/app?authSource=admin', []],
    ['mongodb://u:p@h/', []],
    ['mongodb://h/app', []],
  ])('says when %s signs in against another database than admin', (raw, issues) => {
    expect(parse(raw)).toMatchObject({ issues, ignored: [] });
  });

  // Splitting at the delimiter would show or store the rest of the password.
  it.each([
    'jdbc:postgresql://h/d?user=u&password=abc&S3cretPw',
    'jdbc:sqlserver://h:1;databaseName=d;user=u;password=abc;S3cretPw;encrypt=true',
    'jdbc:snowflake://h/?user=u&password=abc&S3cretPw&warehouse=W',
    'jdbc:snowflake://h/?token=abc&S3cretPw',
  ])('refuses %s, where part of a password looks like a parameter', (raw) => {
    const parsed = parse(raw);
    expect(parsed?.issues).toEqual(['CREDENTIAL_NOT_REMOVED']);
    expect(JSON.stringify(parsed)).not.toMatch(/S3cretPw|abc/);
  });

  it.each([
    'postgres://svc:P@ss?S3cretPw=1@h:5432/app',
    'postgres://svc:P@ss?a&S3cretPw=1@h/app',
    'postgres://svc:P@ss?S3cretPw=1@h/app?appName=@x@',
    'postgres://svc:P@ss?S3cretPw=1@a@h/app',
    'postgres://svc:pw@h/app password: S3cretPw',
    'postgres://svc:pw@h/app\nPGPASSWORD=S3cretPw',
    'jdbc:mysql://h/app:password=S3cretPw',
    'jdbc:postgresql://h:5432/app;ssl=true',
    'postgres://svc:pw@h/app"',
    'postgres://%2Fvar%2Frun/app',
    'jdbc:sqlserver://h;databaseName=d password: S3cretPw',
  ])('does not read %j, where a field would get more than its value', (raw) => {
    expect(parse(raw)).toBeNull();
  });

  it.each([
    ['mongodb://acct:a2V5==@h:10255/?ssl=true&authSource=admin&appName=@acct@', 'a2V5=='],
    ['jdbc:sqlserver://h:1;databaseName=d;user=acct;password=p;applicationName=ops@corp', 'p'],
  ])('reads %s, where an @ cannot belong to the password', (raw, password) => {
    expect(parse(raw)).toMatchObject({ host: 'h', username: 'acct', password });
  });

  it('keeps a Redis username whose password is empty', () => {
    expect(parse('redis://svc:@h')).toMatchObject({ username: 'svc', password: undefined });
  });

  it('takes the single userinfo part of a Redis address as the password', () => {
    const parsed = parse('redis://S3cretPw@h:6379/0');
    expect(parsed).toMatchObject({ password: 'S3cretPw', database: '0' });
    expect(parsed?.username).toBeUndefined();
  });

  it('reads the server, port and database from parameters', () => {
    expect(
      parse('jdbc:sqlserver://;serverName=h;portNumber=1444;databaseName=d;user=u;password=p'),
    ).toMatchObject({ host: 'h', port: 1444, database: 'd', ignored: [] });
    expect(parse('postgresql:///app?host=h&port=6432')).toMatchObject({
      host: 'h',
      port: 6432,
      database: 'app',
      ignored: [],
    });
    expect(parse('postgresql:///app?host=/var/run/postgresql')).toBeNull();
    expect(parse('postgresql:///app?host=h&port=x')).toBeNull();
  });

  it('reads the path of a SQL Server address as the instance when a database is named', () => {
    expect(parse('sqlserver://u:p@h/SQLEXPRESS?database=app')?.issues).toEqual(['NAMED_INSTANCE']);
    expect(parse('sqlserver://u:p@h:1433/SQLEXPRESS?database=app')).toMatchObject({
      host: 'h',
      port: 1433,
      database: 'app',
    });
  });

  it('takes no password from a masked URL', () => {
    const parsed = parse('postgres://svc:<redacted>@h/d');
    expect(parsed).toMatchObject({ host: 'h', username: 'svc' });
    expect(parsed?.password).toBeUndefined();
  });

  // Any password must be read whole or the string refused, never split over several fields.
  it.each<[string, (password: string) => string, DatasourceTypeOption | undefined, RegExp | null]>([
    ['postgres', (pw) => `postgres://svc:${pw}@db.internal:5432/app?x=1`, undefined, null],
    ['mssql', (pw) => `sqlserver://svc:${pw}@db.internal:1433?database=app`, undefined, null],
    ['neo4j', (pw) => `neo4j+s://svc:${pw}@db.internal`, undefined, null],
    ['snowflake', (pw) => `jdbc:snowflake://svc:${pw}@db.internal/?db=app`, undefined, null],
    ['redis', (pw) => `redis://:${pw}@db.internal:6379/0`, undefined, null],
    ['uploaded', (pw) => `jdbc:vendor://svc:${pw}@db.internal/app`, FREE_FORM, null],
    // `password=a&b=1` is a valid string with the password `a`, so `=` is left out here.
    ['query', (pw) => `jdbc:postgresql://db.internal/app?user=svc&password=${pw}`, undefined, /=/g],
    [
      'semicolon',
      (pw) => `jdbc:sqlserver://db.internal:1;databaseName=app;user=svc;password=${pw}`,
      undefined,
      /=/g,
    ],
  ])('never splits a random password in a %s string', (_shape, build, selected, strip) => {
    const alphabet = 'ab1@:/?#&;=,.\\{}[]()\'"<>$!+-_ ';
    let seed = 1442;
    const next = (below: number) => {
      seed = (seed * 48271) % 2147483647;
      return seed % below;
    };
    let read = 0;
    for (let run = 0; run < 4000; run += 1) {
      const chars = Array.from({ length: 1 + next(9) }, () => alphabet[next(alphabet.length)]);
      const password = `Q${chars.join('')}Q`.replace(strip ?? /$^/g, '');
      const parsed = parseConnectionString(build(password), TYPES, selected);
      if (!parsed || parsed.issues.some(isBlockingIssue)) continue;
      read += 1;
      expect(parsed.password).toBe(password);
      expect(JSON.stringify({ ...parsed, type: null, password: null })).not.toContain('Q');
      if (!selected) expect(parsed.host).toBe('db.internal');
    }
    expect(read).toBeGreaterThan(200);
  });

  it('keeps the brackets of an IPv6 host', () => {
    expect(parse('postgres://u:p@[2001:db8::1]:5432/d')).toMatchObject({
      host: '[2001:db8::1]',
      port: 5432,
    });
    expect(parse('postgres://[::1]/d')).toMatchObject({ host: '[::1]', port: undefined });
  });

  it.each([
    ['mongodb+srv://svc:S3cretPw@cluster.example.com/app', 'MONGODB_SRV'],
    ['mongodb://svc:S3cretPw@a:27017,b:27017/app', 'MULTIPLE_HOSTS'],
    ['jdbc:mysql:loadbalance://a:1,b:2/d?password=S3cretPw', 'MULTIPLE_HOSTS'],
    ['jdbc:oracle:thin:svc/S3cretPw@(DESCRIPTION=(ADDRESS=(HOST=h)))', 'ORACLE_DESCRIPTOR'],
    ['jdbc:oracle:thin:svc/S3cretPw@tnsalias', 'ORACLE_DESCRIPTOR'],
    ['jdbc:oracle:thin:@tcps://h:2484/svc', 'ORACLE_DESCRIPTOR'],
    ['jdbc:sqlserver://h\\inst;user=svc;password=S3cretPw', 'NAMED_INSTANCE'],
    ['jdbc:sqlserver://h;instanceName=inst', 'NAMED_INSTANCE'],
    ['jdbc:databricks://h:443;PWD=S3cretPw', 'NO_CONNECTION_STRING'],
    ['jdbc:bigquery://https://www.googleapis.com', 'NO_CONNECTION_STRING'],
  ] as const)('refuses %s with %s and fills nothing', (raw, issue) => {
    const parsed = parse(raw);
    expect(parsed?.issues).toEqual([issue]);
    expect(isBlockingIssue(issue)).toBe(true);
    expect(parsed).toMatchObject({ sanitizedUrl: '', ignored: [] });
    for (const key of ['host', 'port', 'database', 'username', 'password', 'sslMode']) {
      expect(parsed).not.toHaveProperty(key);
    }
  });

  it('fills everything but the database of an Oracle SID address', () => {
    const parsed = parse('jdbc:oracle:thin:svc/pw@h:1521:ORCL');
    expect(parsed).toMatchObject({
      host: 'h',
      port: 1521,
      username: 'svc',
      password: 'pw',
      issues: ['ORACLE_SID'],
    });
    expect(parsed?.database).toBeUndefined();
    expect(isBlockingIssue('ORACLE_SID')).toBe(false);
  });

  it.each([
    '',
    'hunter2',
    'not a url',
    'ftp://h/d',
    'postgres:h/d',
    'jdbc:unknown://h/d',
    'jdbc:postgresql:app',
    'jdbc:oracle:oci:@h',
    'jdbc:oracle:thin:@//h:99999/s',
    'jdbc:oracle:thin:@h:0:SID',
    'jdbc:sqlserver://h:1433/app',
    'postgres://h:0/d',
    'postgres://h:70000/d',
    'postgres://h/d/e',
    'postgres://h/d?a b=1',
    'postgres://',
    'postgres://u:p@',
    'https://h:9200',
    // A password with an unencoded delimiter must not end up in another field.
    'postgres://u:pa/ss@h/d',
    'postgres://u:12/ss@h/d',
    'postgres://u:12?ss@h/d',
    'postgres://u:12#ss@h/d',
    'postgres://u:p@x/y@h/d',
  ])('returns null for %j', (raw) => {
    expect(parse(raw)).toBeNull();
  });

  describe('picking the type', () => {
    const uploaded = type('POSTGRESQL', { source: 'uploaded', custom_driver_id: 'pg' });

    it('prefers the bundled type over an uploaded driver', () => {
      const bundled = type('POSTGRESQL');
      expect(parseConnectionString('postgres://h/d', [uploaded, bundled])?.type).toBe(bundled);
    });

    it('falls back to the uploaded driver when the bundled one is unavailable', () => {
      const bundled = type('POSTGRESQL', { driver_status: 'UNAVAILABLE' });
      expect(parseConnectionString('postgres://h/d', [bundled, uploaded])?.type).toBe(uploaded);
      expect(parseConnectionString('postgres://h/d', [bundled])?.type).toBe(bundled);
    });

    it('keeps the selected type when it matches', () => {
      expect(parseConnectionString('postgres://h/d', TYPES, uploaded)?.type).toBe(uploaded);
    });

    it('reports the detected type when the selected one does not match', () => {
      expect(parse('mysql://h/d', type('POSTGRESQL'))?.type.code).toBe('MYSQL');
    });
  });

  it('reads an http(s) address only for a selected search engine', () => {
    expect(parse('https://svc:pw@h:9200', ES)).toMatchObject({
      host: 'h',
      port: 9200,
      sslMode: 'VERIFY_FULL',
      issues: [],
    });
    expect(parse('https://h', ES)?.port).toBe(443);
    expect(parse('http://h', ES)?.port).toBe(80);
    const withPath = parse('http://h:9200/prefix/x', ES);
    expect(withPath).toMatchObject({ sslMode: 'DISABLE', issues: ['PATH_NOT_SUPPORTED'] });
    expect(withPath?.database).toBeUndefined();
    expect(parse('https://h:9200', type('POSTGRESQL'))).toBeNull();
  });

  it('keeps the parameters of a URL the engine takes itself', () => {
    expect(
      parse('jdbc:snowflake://a.b.com/?user=u&password=p&warehouse=WH&token=T0k&role=R'),
    ).toMatchObject({
      carriesUrl: true,
      sanitizedUrl: 'jdbc:snowflake://a.b.com/?warehouse=WH&role=R',
      ignored: ['token'],
    });
    expect(parse('neo4j+s://u:p@x.databases.neo4j.io')).toMatchObject({
      carriesUrl: true,
      sanitizedUrl: 'neo4j+s://x.databases.neo4j.io',
    });
    expect(parse('bolt://u:p@h')?.carriesUrl).toBe(false);
  });

  describe('for an uploaded driver', () => {
    it('separates the credentials from any jdbc URL', () => {
      expect(parse('jdbc:vendor:mode://u:p@h/d?x=1&password=z', FREE_FORM)).toMatchObject({
        type: FREE_FORM,
        username: 'u',
        password: 'p',
        sanitizedUrl: 'jdbc:vendor:mode://h/d?x=1',
        ignored: [],
      });
    });

    it.each([
      'jdbc:oracle:thin:@(DESCRIPTION=(PASSWORD=S3cretPw)(HOST=h))',
      'jdbc:vendor://u:12/S3cretPw@h/d',
      'jdbc:vendor://u:p@x/S3cretPw@h/d',
      'jdbc:vendor://h/d?a=b;password=S3cretPw',
      'jdbc:vendor://svc:P@ss?x=S3cretPw@h/d',
      'jdbc:vendor://svc:P@ss;x=S3cretPw@h/d',
      'jdbc:vendor://h/d?user=svc&password=x&S3cretPw',
      'jdbc:db2://h:50000/SAMPLE:password=S3cretPw;user=svc;',
      'jdbc:db2://h:50000/SAMPLE:user=svc;password=S3cretPw;',
      'jdbc:teradata://h/DATABASE=d,USER=svc,PASSWORD=S3cretPw',
      'jdbc:vendor://h/d password: S3cretPw',
      'jdbc:vendor://h;password={x;S3cretPw=1',
    ])('refuses %s, where a credential would stay behind', (raw) => {
      const parsed = parse(raw, FREE_FORM);
      expect(parsed?.issues).toEqual(['CREDENTIAL_NOT_REMOVED']);
      expect(JSON.stringify(parsed)).not.toContain('S3cretPw');
    });

    it('is not matched by a bare scheme', () => {
      expect(parse('postgres://h/d', FREE_FORM)?.type.code).toBe('POSTGRESQL');
    });
  });
});

describe('acceptsConnectionString', () => {
  it('is true exactly for the types a string can be read for', () => {
    const none = (
      ['DYNAMODB', 'BIGQUERY', 'DATABRICKS', 'CASSANDRA', 'SCYLLADB'] as DbType[]
    ).map((code) => type(code));
    expect(none.filter(acceptsConnectionString)).toEqual([]);
    const refused = TYPES.filter((offered) => !acceptsConnectionString(offered));
    expect(refused.map((offered) => offered.code)).toEqual(['DATABRICKS', 'BIGQUERY', 'DYNAMODB']);
  });
});

describe('extractUrlCredentials', () => {
  it.each([
    ['jdbc:x://h/d?password=p', 'jdbc:x://h/d'],
    ['jdbc:x://h/d?password=p&a=1&b=2', 'jdbc:x://h/d?a=1&b=2'],
    ['jdbc:x://h/d?a=1&pwd=p&b=2', 'jdbc:x://h/d?a=1&b=2'],
    ['jdbc:x://h/d?pass=p&b=2', 'jdbc:x://h/d?b=2'],
    ['jdbc:h2:mem:x;USER=sa;PASSWORD=p;MODE=y', 'jdbc:h2:mem:x;MODE=y'],
    ['jdbc:oracle:thin:u/p@//h:1/s', 'jdbc:oracle:thin:@//h:1/s'],
    ['jdbc:x://h/d?useDefaultGSSCredential=true', 'jdbc:x://h/d?useDefaultGSSCredential=true'],
  ])('cleans %s', (raw, url) => {
    expect(extractUrlCredentials(raw).url).toBe(url);
  });
});

describe('movableCredentials', () => {
  it('returns the credentials of a URL that can be cleaned', () => {
    expect(movableCredentials('jdbc:x://u:p@h/d')).toMatchObject({
      url: 'jdbc:x://h/d',
      username: 'u',
      password: 'p',
    });
  });

  it.each([
    undefined,
    null,
    '  ',
    'jdbc:x://h/d',
    'jdbc:x://u@h/d',
    'jdbc:x://h/d?token=t',
    'jdbc:x://h/d?password=p&token=t',
    'jdbc:x://u:p@h/d;(PASSWORD=z)',
    'jdbc:x://h/d?password=p&rest',
    'jdbc:x://u:P@ss?x=1@h/d',
    'jdbc:x://u:<redacted>@h/d',
  ])('returns null for %j', (url) => {
    expect(movableCredentials(url)).toBeNull();
  });
});
