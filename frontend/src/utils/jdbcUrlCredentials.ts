import type { RuleObject } from 'antd/es/form';

/**
 * Mirrors the backend's `core.api.JdbcUrlCredentials` (#1520): a datasource connection URL must
 * not carry a credential, and reads return any stored one masked as `<redacted>`.
 */
export const REDACTED = '<redacted>';

const USERINFO = /(:\/\/[^/?#@\s:;]*:)([^/?#\s;]+)(@)/g;
const ORACLE_USER_SLASH_PASSWORD = /^(jdbc:oracle:[a-z0-9]+:[^/@:\s]+\/)(\S+)(@)/gi;
const PARAMETER = /([?&;(]\s*)([A-Za-z0-9_.-]+)(\s*=\s*)(\{[^}]*\}|[^&;()]*)/g;
// Drivers that put parameters in the path: jdbc:teradata://h/A=1,B=2, jdbc:db2://h/db:a=1;b=2;,
// jdbc:mysql://(host=h,password=p)/db. A `?` or `;` ends that part: from there on PARAMETER
// applies, and a comma or a colon belongs to a value.
const PATH_PARAMETER = /[?;]|[:,/]\s*([A-Za-z0-9_.-]+)\s*=\s*/g;

const SECRET_TERMS = [
  'password',
  'passwd',
  'pwd',
  'secret',
  'credential',
  'apikey',
  'token',
  'privatekey',
  'accesskey',
  'passphrase',
  'passcode',
  'pvtkey',
  // In full: SQL Server's own clientKey is a file location.
  'keyvaultproviderclientkey',
];
// A key ending in one of these names a setting about a secret, not the secret itself.
const SETTING_SUFFIXES = [
  'file',
  'path',
  'url',
  'uri',
  'type',
  'class',
  'classname',
  'callback',
  'encoding',
  'charset',
  'provider',
  'mode',
  'method',
  'plugin',
];
// Flags (useDefaultGSSCredential=true) and token kinds (OIDC_TOKEN=id_token), not secrets.
const SETTING_VALUES = ['', 'true', 'false', 'on', 'off', 'access_token', 'id_token'];

function isSecretKey(key: string): boolean {
  const normalized = key.toLowerCase().replace(/[_.-]/g, '');
  if (SETTING_SUFFIXES.some((suffix) => normalized.endsWith(suffix))) {
    return false;
  }
  // Teradata's LOGDATA holds the credentials of the chosen LOGMECH (LDAP password, JWT).
  return normalized === 'logdata' || SECRET_TERMS.some((term) => normalized.includes(term));
}

function isSecretValue(value: string): boolean {
  return !SETTING_VALUES.includes(value.trim().toLowerCase());
}

// DB2 separates by `;`, the others by `,` — where a value holding a comma is single-quoted.
function pathValueEnd(url: string, separator: number, start: number): number {
  const semicolons = url[separator] === ':';
  const inParentheses = url.lastIndexOf('(', separator) > url.lastIndexOf(')', separator);
  let quoted = false;
  for (let i = start; i < url.length; i++) {
    const c = url[i];
    if (c === "'" && !semicolons) {
      quoted = !quoted;
    } else if (!quoted && (c === (semicolons ? ';' : ',') || (c === ')' && inParentheses))) {
      return i;
    }
  }
  return url.length;
}

function redactPathParameters(url: string): string {
  const pattern = new RegExp(PATH_PARAMETER);
  let out = '';
  let copied = 0;
  for (let match = pattern.exec(url); match?.[1] !== undefined; match = pattern.exec(url)) {
    const start = pattern.lastIndex;
    if (isSecretKey(match[1])) {
      const end = pathValueEnd(url, match.index, start);
      if (isSecretValue(url.slice(start, end))) {
        out += url.slice(copied, start) + REDACTED;
        copied = end;
      }
      pattern.lastIndex = end;
    }
  }
  return out + url.slice(copied);
}

// PARAMETER stops a value at a bracket, which closes it only in a descriptor: (PASSWORD=x).
// Anywhere else the bracket is part of the value (?password=(x)), which runs to the next & or ;.
function parameterValueEnd(url: string, separator: string, matchEnd: number): number {
  const next = url[matchEnd];
  if ((next !== '(' && next !== ')') || (next === ')' && separator.startsWith('('))) {
    return matchEnd;
  }
  let end = matchEnd;
  while (end < url.length && url[end] !== '&' && url[end] !== ';') {
    end++;
  }
  return end;
}

function redactParameters(url: string): string {
  const pattern = new RegExp(PARAMETER);
  let out = '';
  let copied = 0;
  for (let match = pattern.exec(url); match !== null; match = pattern.exec(url)) {
    if (isSecretKey(match[2] ?? '')) {
      const valueStart = pattern.lastIndex - (match[4] ?? '').length;
      const end = parameterValueEnd(url, match[1] ?? '', pattern.lastIndex);
      if (isSecretValue(url.slice(valueStart, end))) {
        out += url.slice(copied, valueStart) + REDACTED;
        copied = end;
        pattern.lastIndex = end;
      }
    }
  }
  return out + url.slice(copied);
}

/** Whether a URL parameter carries a secret rather than a setting about one. */
export function isSecretParameter(key: string, value: string): boolean {
  return isSecretKey(key) && isSecretValue(value);
}

export function redactUrlCredentials(url: string): string {
  if (!url.trim()) {
    return url;
  }
  const withoutUserinfo = url
    .replace(ORACLE_USER_SLASH_PASSWORD, (_m, head: string, _pw: string, at: string) => head + REDACTED + at)
    .replace(USERINFO, (_m, head: string, _pw: string, at: string) => head + REDACTED + at);
  return redactParameters(redactPathParameters(withoutUserinfo));
}

export function urlContainsCredentials(url: string | null | undefined): boolean {
  if (!url || !url.trim()) {
    return false;
  }
  return redactUrlCredentials(url) !== url || url.includes(REDACTED);
}

/**
 * Form rule refusing a URL that carries a credential. `unchanged` is the value the form was loaded
 * with: echoing a stored, masked URL back is allowed — the server keeps the stored value.
 */
export function noUrlCredentialsRule(message: string, unchanged?: string | null): RuleObject {
  return {
    validator: (_rule, value: unknown) =>
      typeof value === 'string' && value !== unchanged && urlContainsCredentials(value)
        ? Promise.reject(new Error(message))
        : Promise.resolve(),
  };
}
