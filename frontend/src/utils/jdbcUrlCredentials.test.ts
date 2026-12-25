import { describe, expect, it } from 'vitest';
import {
  REDACTED,
  isSecretParameter,
  noUrlCredentialsRule,
  redactUrlCredentials,
  urlContainsCredentials,
} from './jdbcUrlCredentials';

describe('jdbcUrlCredentials', () => {
  it.each([
    ['jdbc:vendor://user:s3cret@host/db', 'jdbc:vendor://user:<redacted>@host/db'],
    ['neo4j+s://neo4j:s3cret@x.io', 'neo4j+s://neo4j:<redacted>@x.io'],
    ['jdbc:oracle:thin:scott/tiger@//db:1521/svc', 'jdbc:oracle:thin:scott/<redacted>@//db:1521/svc'],
    ['jdbc:postgresql://h/db?user=u&password=s&ssl=true', 'jdbc:postgresql://h/db?user=u&password=<redacted>&ssl=true'],
    ['jdbc:sqlserver://h;Password={a;b};encrypt=true', 'jdbc:sqlserver://h;Password=<redacted>;encrypt=true'],
    ['jdbc:snowflake://a/?token=x', 'jdbc:snowflake://a/?token=<redacted>'],
    ['jdbc:oracle:thin:@(DESCRIPTION=(PASSWORD=x)(HOST=h))', 'jdbc:oracle:thin:@(DESCRIPTION=(PASSWORD=<redacted>)(HOST=h))'],
    ['jdbc:mysql://u:p@ss@h/db', 'jdbc:mysql://u:<redacted>@h/db'],
    ['jdbc:vendor://h/db?pass_word=x&x-api-key=y', 'jdbc:vendor://h/db?pass_word=<redacted>&x-api-key=<redacted>'],
  ])('masks %s', (url, expected) => {
    expect(urlContainsCredentials(url)).toBe(true);
    expect(redactUrlCredentials(url)).toBe(expected);
    expect(urlContainsCredentials(expected)).toBe(true);
  });

  it.each([
    'jdbc:postgresql://db:5432/app?sslmode=require',
    'jdbc:vendor://user@host/db',
    'jdbc:sqlserver://h:1433;databaseName=d;user=a@example.com',
    '/sql/1.0/warehouses/abc',
    'jdbc:snowflake://a/?private_key_file=/k.p8',
    'jdbc:postgresql://h/db?password=',
    'jdbc:mysql://h/db?passwordCharacterEncoding=UTF-8',
    'jdbc:sqlserver://h;useDefaultGSSCredential=true;accessTokenCallbackClass=com.acme.T',
  ])('leaves %s untouched', (url) => {
    expect(urlContainsCredentials(url)).toBe(false);
    expect(redactUrlCredentials(url)).toBe(url);
  });

  it('treats empty values as credential-free', () => {
    expect(urlContainsCredentials(null)).toBe(false);
    expect(urlContainsCredentials(undefined)).toBe(false);
    expect(urlContainsCredentials('  ')).toBe(false);
    expect(redactUrlCredentials(' ')).toBe(' ');
  });

  it('rule rejects a credential but accepts the unchanged masked value', async () => {
    const masked = `jdbc:x://h/db?password=${REDACTED}`;
    const validate = (value: unknown, unchanged?: string) =>
      noUrlCredentialsRule('no', unchanged).validator?.({}, value, () => undefined);
    await expect(validate('jdbc:x://h/db?password=s')).rejects.toThrow('no');
    await expect(validate(masked, masked)).resolves.toBeUndefined();
    await expect(validate('jdbc:x://h/db')).resolves.toBeUndefined();
    await expect(validate(undefined)).resolves.toBeUndefined();
  });

  it('tells a secret parameter from a setting about one', () => {
    expect(isSecretParameter('x-api-key', 'k')).toBe(true);
    expect(isSecretParameter('private_key_file', '/k.p8')).toBe(false);
    expect(isSecretParameter('password', '')).toBe(false);
  });
});
