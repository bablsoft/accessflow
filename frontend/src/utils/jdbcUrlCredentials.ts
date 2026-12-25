import type { RuleObject } from 'antd/es/form';

/**
 * Mirrors the backend's `core.api.JdbcUrlCredentials` (#1520): a datasource connection URL must
 * not carry a credential, and reads return any stored one masked as `<redacted>`.
 */
export const REDACTED = '<redacted>';

const USERINFO = /(:\/\/[^/?#@\s:;]*:)([^/?#\s;]+)(@)/g;
const ORACLE_USER_SLASH_PASSWORD = /^(jdbc:oracle:[a-z0-9]+:[^/@:\s]+\/)(\S+)(@)/gi;
const PARAMETER = /([?&;(]\s*)([A-Za-z0-9_.-]+)(\s*=\s*)(\{[^}]*\}|[^&;()]*)/g;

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
];
// A key ending in one of these names a setting about a secret, not the secret itself.
const SETTING_SUFFIXES = [
  'file',
  'path',
  'url',
  'uri',
  'type',
  'class',
  'callback',
  'encoding',
  'charset',
  'provider',
  'mode',
  'method',
  'plugin',
];

function isSecretKey(key: string): boolean {
  const normalized = key.toLowerCase().replace(/[_.-]/g, '');
  if (SETTING_SUFFIXES.some((suffix) => normalized.endsWith(suffix))) {
    return false;
  }
  return SECRET_TERMS.some((term) => normalized.includes(term));
}

// A flag (useDefaultGSSCredential=true) is a setting, not a secret.
function isSecretValue(value: string): boolean {
  const v = value.trim().toLowerCase();
  return v !== '' && v !== 'true' && v !== 'false';
}

/** Whether a URL parameter carries a secret rather than a setting about one. */
export function isSecretParameter(key: string, value: string): boolean {
  return isSecretKey(key) && isSecretValue(value);
}

export function redactUrlCredentials(url: string): string {
  if (!url.trim()) {
    return url;
  }
  return url
    .replace(ORACLE_USER_SLASH_PASSWORD, (_m, head: string, _pw: string, at: string) => head + REDACTED + at)
    .replace(USERINFO, (_m, head: string, _pw: string, at: string) => head + REDACTED + at)
    .replace(PARAMETER, (match, sep: string, key: string, eq: string, value: string) =>
      isSecretParameter(key, value) ? sep + key + eq + REDACTED : match,
    );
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
