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
    ['jdbc:teradata://h/DATABASE=d,USER=svc,PASSWORD=secret', 'jdbc:teradata://h/DATABASE=d,USER=svc,PASSWORD=<redacted>'],
    ['jdbc:teradata://h/PASSWORD=secret,USER=svc', 'jdbc:teradata://h/PASSWORD=<redacted>,USER=svc'],
    ["jdbc:teradata://h/USER=svc,PASSWORD='a,b''c,d',DATABASE=d", 'jdbc:teradata://h/USER=svc,PASSWORD=<redacted>,DATABASE=d'],
    ["jdbc:teradata://h/USER=svc,PASSWORD='a,b", 'jdbc:teradata://h/USER=svc,PASSWORD=<redacted>'],
    ['jdbc:teradata://h/USER=svc,PASSWORD=a?b;c&d)e/f:g,DATABASE=d', 'jdbc:teradata://h/USER=svc,PASSWORD=<redacted>,DATABASE=d'],
    ["jdbc:teradata://h/USER=svc,PASSWORD=a'b,c'd,DATABASE=d", 'jdbc:teradata://h/USER=svc,PASSWORD=<redacted>,DATABASE=d'],
    ['jdbc:teradata://h/LOGMECH=LDAP,LOGDATA=authcid=svc password=secret,TMODE=ANSI', 'jdbc:teradata://h/LOGMECH=LDAP,LOGDATA=<redacted>,TMODE=ANSI'],
    ['jdbc:teradata://h/LOGMECH=JWT,LOGDATA=token=eyJ.x.y', 'jdbc:teradata://h/LOGMECH=JWT,LOGDATA=<redacted>'],
    ['jdbc:db2://h:50000/SAMPLE:password=secret;user=svc;', 'jdbc:db2://h:50000/SAMPLE:password=<redacted>;user=svc;'],
    ['jdbc:db2://h:50000/SAMPLE:user=svc;password=secret;', 'jdbc:db2://h:50000/SAMPLE:user=svc;password=<redacted>;'],
    ['jdbc:db2://h:50000/SAMPLE:password=a,b:c&d?e;user=svc;', 'jdbc:db2://h:50000/SAMPLE:password=<redacted>;user=svc;'],
    ['jdbc:db2://[2001:db8::1]:50000/SAMPLE:password=secret;', 'jdbc:db2://[2001:db8::1]:50000/SAMPLE:password=<redacted>;'],
    ['jdbc:mysql://(host=h,port=3306,user=u,password=secret)/db', 'jdbc:mysql://(host=h,port=3306,user=u,password=<redacted>)/db'],
    ['jdbc:mysql://(host=h1,password=a),(host=h2,password=b)/db?ssl=true', 'jdbc:mysql://(host=h1,password=<redacted>),(host=h2,password=<redacted>)/db?ssl=true'],
    ['jdbc:postgresql://h/db?password=a,b:c&ssl=true', 'jdbc:postgresql://h/db?password=<redacted>&ssl=true'],
    ['jdbc:postgresql://h/db?password=a,token=b&ssl=true', 'jdbc:postgresql://h/db?password=<redacted>&ssl=true'],
    ['jdbc:sqlserver://h;password=a,b;encrypt=true', 'jdbc:sqlserver://h;password=<redacted>;encrypt=true'],
    ['jdbc:postgresql://h/db?password=(Secret123)&ssl=true', 'jdbc:postgresql://h/db?password=<redacted>&ssl=true'],
    ['jdbc:postgresql://h/db?ssl=true&password=(Secret123)', 'jdbc:postgresql://h/db?ssl=true&password=<redacted>'],
    ['jdbc:sqlserver://h;password=)x(;encrypt=true', 'jdbc:sqlserver://h;password=<redacted>;encrypt=true'],
    ['jdbc:postgresql://h/db?password=true(x)&ssl=true', 'jdbc:postgresql://h/db?password=<redacted>&ssl=true'],
    ['jdbc:postgresql://h/db?password=a(b)c&ssl=true', 'jdbc:postgresql://h/db?password=<redacted>&ssl=true'],
    ['jdbc:mysql://address=(host=h)(password=(x))/db', 'jdbc:mysql://address=(host=h)(password=<redacted>'],
    ['jdbc:sqlserver://h;keyVaultProviderClientId=id;keyVaultProviderClientKey=k;encrypt=true', 'jdbc:sqlserver://h;keyVaultProviderClientId=id;keyVaultProviderClientKey=<redacted>;encrypt=true'],
    ['jdbc:snowflake://a/?user=u&passcode=123456', 'jdbc:snowflake://a/?user=u&passcode=<redacted>'],
    ['jdbc:databricks://h:443;Auth_JWT_Key_Passphrase=x;TokenCachePassPhrase=y', 'jdbc:databricks://h:443;Auth_JWT_Key_Passphrase=<redacted>;TokenCachePassPhrase=<redacted>'],
    ['jdbc:bigquery://h:443;OAuthType=0;OAuthPvtKey=abc;ProjectId=p', 'jdbc:bigquery://h:443;OAuthType=0;OAuthPvtKey=<redacted>;ProjectId=p'],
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
    'jdbc:teradata://h/DATABASE=d,USER=svc,TMODE=ANSI',
    'jdbc:teradata://h/USER=svc,useDefaultGSSCredential=true,trustStoreType=JKS,PASSWORD=',
    'jdbc:teradata://h/LOGMECH=BROWSER,OIDC_TOKEN=id_token,GETURL_CREDENTIALS=ON',
    'jdbc:teradata://h/catalogDatabase=d,logDatabase=d',
    'jdbc:db2://h:50000/SAMPLE:appTokenGenClassName=com.acme.Gen;user=svc;',
    'jdbc:db2://h:50000/SAMPLE:useDefaultGSSCredential=true;trustStoreType=JKS;',
    'jdbc:db2://h:50000/SAMPLE:trustStoreType=JKS;currentFunctionPath=A,B;',
    'jdbc:db2://[2001:db8::1]:50000/SAMPLE:user=svc;',
    'jdbc:mysql://(host=h,useDefaultGSSCredential=true)/db',
    'jdbc:mysql://h1:3306,h2:3306/db?sessionVariables=wait_timeout=1,default_password_lifetime=0',
    'jdbc:postgresql://[::1]:5432,[::2]:5432/app?options=a:b,c',
    'jdbc:sqlserver://h:1433;applicationName=a,b:c',
    'jdbc:oracle:thin:@(DESCRIPTION=(PASSWORD=)(HOST=h))',
    'jdbc:mysql://address=(host=h)(password=)/db',
    'jdbc:sqlserver://h;clientCertificate=/c.pem;clientKey=/k.pem',
    'jdbc:snowflake://a/?passcodeInPassword=true',
    'jdbc:databricks://h:443;Auth_JWT_Key_File=/k.pem',
    'jdbc:bigquery://h:443;OAuthType=0;OAuthPvtKeyPath=/k.json',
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
