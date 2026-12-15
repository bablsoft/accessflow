import type { ApiAuthMethod } from '@/types/api';
import type { StatusTone } from '@/components/layout/StatusTag';
import { secretReferenceProvider } from './secretReference';

/** The auth methods whose credentials live in the connector's `credentials` map. */
export type StaticCredentialMethod = 'API_KEY' | 'BEARER_TOKEN' | 'BASIC' | 'CUSTOM_HEADER';

export interface CredentialField {
  /** Map key — exactly what `ApiConnectorAuthApplier` reads on the backend. */
  key: string;
  /** Write-only secret (never returned), as opposed to a plain setting such as a header name. */
  secret: boolean;
}

export const CREDENTIAL_FIELDS: Record<StaticCredentialMethod, readonly CredentialField[]> = {
  API_KEY: [
    { key: 'header-name', secret: false },
    { key: 'api-key', secret: true },
  ],
  BEARER_TOKEN: [{ key: 'token', secret: true }],
  BASIC: [
    { key: 'username', secret: false },
    { key: 'password', secret: true },
  ],
  CUSTOM_HEADER: [
    { key: 'header-name', secret: false },
    { key: 'header-value', secret: true },
  ],
};

export function isStaticCredentialMethod(
  method: ApiAuthMethod | undefined | null,
): method is StaticCredentialMethod {
  return method != null && method in CREDENTIAL_FIELDS;
}

function trimmed(value: unknown): string | undefined {
  if (typeof value !== 'string') return undefined;
  const t = value.trim();
  return t === '' ? undefined : t;
}

/**
 * The `credentials` map to send for a static method. The server replaces the stored map
 * wholesale, so this returns undefined — omit the field — unless the secret itself was typed;
 * an untouched form must never wipe the stored credentials.
 */
export function buildCredentialsPayload(
  method: ApiAuthMethod | undefined | null,
  raw: Record<string, unknown> | undefined | null,
): Record<string, string> | undefined {
  if (!isStaticCredentialMethod(method) || !raw) return undefined;
  const out: Record<string, string> = {};
  let hasSecret = false;
  for (const field of CREDENTIAL_FIELDS[method]) {
    const value = trimmed(raw[field.key]);
    if (value === undefined) continue;
    out[field.key] = value;
    if (field.secret) hasSecret = true;
  }
  return hasSecret ? out : undefined;
}

/**
 * The mTLS pair to send. The server clears the material when both are blank, so blank fields
 * are omitted (left unchanged) rather than sent as empty strings.
 */
export function buildMtlsPayload(
  cert: unknown,
  key: unknown,
): { mtls_client_cert_pem?: string; mtls_client_key?: string } {
  const c = trimmed(cert);
  const k = trimmed(key);
  if (c === undefined && k === undefined) return {};
  return { mtls_client_cert_pem: c, mtls_client_key: k };
}

/** A PEM block marker — the server does the real parsing. */
export function looksLikePem(value: string | undefined | null): boolean {
  return typeof value === 'string' && value.includes('-----BEGIN');
}

/** The mTLS key may be a PEM block or an external secret reference. */
export function isPemOrReference(value: string | undefined | null): boolean {
  return looksLikePem(value) || secretReferenceProvider(value?.trim()) !== null;
}

const DAY_MS = 24 * 60 * 60 * 1000;

/** Whole days since the credentials were last rotated, or null when unknown. */
export function credentialAgeDays(
  rotatedAt: string | null | undefined,
  now: number = Date.now(),
): number | null {
  if (!rotatedAt) return null;
  const then = new Date(rotatedAt).getTime();
  if (Number.isNaN(then)) return null;
  return Math.max(0, Math.floor((now - then) / DAY_MS));
}

/** Tone for a client certificate's expiry: past → danger, within 30 days → warning. */
export function certExpiryTone(
  notAfter: string | null | undefined,
  now: number = Date.now(),
): StatusTone {
  if (!notAfter) return 'neutral';
  const expiry = new Date(notAfter).getTime();
  if (Number.isNaN(expiry)) return 'neutral';
  if (expiry <= now) return 'danger';
  if (expiry - now <= 30 * DAY_MS) return 'warning';
  return 'neutral';
}
