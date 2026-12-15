import { describe, expect, it } from 'vitest';
import {
  CREDENTIAL_FIELDS,
  buildCredentialsPayload,
  buildMtlsPayload,
  certExpiryTone,
  credentialAgeDays,
  isPemOrReference,
  isStaticCredentialMethod,
  looksLikePem,
} from './connectorCredentials';

const NOW = Date.parse('2026-12-15T12:00:00Z');
const DAY = 24 * 60 * 60 * 1000;

describe('CREDENTIAL_FIELDS', () => {
  it('uses exactly the keys the backend auth applier reads', () => {
    expect(CREDENTIAL_FIELDS.API_KEY.map((f) => f.key)).toEqual(['header-name', 'api-key']);
    expect(CREDENTIAL_FIELDS.BEARER_TOKEN.map((f) => f.key)).toEqual(['token']);
    expect(CREDENTIAL_FIELDS.BASIC.map((f) => f.key)).toEqual(['username', 'password']);
    expect(CREDENTIAL_FIELDS.CUSTOM_HEADER.map((f) => f.key)).toEqual(['header-name', 'header-value']);
  });
});

describe('isStaticCredentialMethod', () => {
  it('accepts only the map-backed methods', () => {
    expect(isStaticCredentialMethod('API_KEY')).toBe(true);
    expect(isStaticCredentialMethod('CUSTOM_HEADER')).toBe(true);
    expect(isStaticCredentialMethod('MTLS')).toBe(false);
    expect(isStaticCredentialMethod('OAUTH2_CLIENT_CREDENTIALS')).toBe(false);
    expect(isStaticCredentialMethod('NONE')).toBe(false);
    expect(isStaticCredentialMethod(undefined)).toBe(false);
    expect(isStaticCredentialMethod(null)).toBe(false);
  });
});

describe('buildCredentialsPayload', () => {
  it('keeps only the method keys and trims values', () => {
    expect(
      buildCredentialsPayload('API_KEY', {
        'header-name': ' X-Key ',
        'api-key': ' secret ',
        token: 'stray',
      }),
    ).toEqual({ 'header-name': 'X-Key', 'api-key': 'secret' });
  });

  it('drops blank non-secret fields', () => {
    expect(buildCredentialsPayload('BASIC', { username: '  ', password: 'pw' })).toEqual({
      password: 'pw',
    });
  });

  it('omits the map when no secret was typed', () => {
    expect(buildCredentialsPayload('API_KEY', { 'header-name': 'X-Key' })).toBeUndefined();
    expect(buildCredentialsPayload('BEARER_TOKEN', { token: '' })).toBeUndefined();
    expect(buildCredentialsPayload('BEARER_TOKEN', { token: 42 })).toBeUndefined();
    expect(buildCredentialsPayload('BEARER_TOKEN', {})).toBeUndefined();
    expect(buildCredentialsPayload('BEARER_TOKEN', undefined)).toBeUndefined();
    expect(buildCredentialsPayload('BEARER_TOKEN', null)).toBeUndefined();
  });

  it('omits the map for non-static methods', () => {
    expect(buildCredentialsPayload('MTLS', { token: 'x' })).toBeUndefined();
    expect(buildCredentialsPayload(undefined, { token: 'x' })).toBeUndefined();
  });
});

describe('buildMtlsPayload', () => {
  it('omits both when blank', () => {
    expect(buildMtlsPayload('', '  ')).toEqual({});
    expect(buildMtlsPayload(undefined, null)).toEqual({});
  });

  it('sends both trimmed values', () => {
    expect(buildMtlsPayload(' cert ', ' key ')).toEqual({
      mtls_client_cert_pem: 'cert',
      mtls_client_key: 'key',
    });
  });

  it('passes a half pair through so the server reports it', () => {
    expect(buildMtlsPayload('cert', '')).toEqual({
      mtls_client_cert_pem: 'cert',
      mtls_client_key: undefined,
    });
  });
});

describe('looksLikePem / isPemOrReference', () => {
  it('detects a PEM marker', () => {
    expect(looksLikePem('-----BEGIN CERTIFICATE-----\nabc')).toBe(true);
    expect(looksLikePem('abc')).toBe(false);
    expect(looksLikePem(undefined)).toBe(false);
    expect(looksLikePem(null)).toBe(false);
  });

  it('accepts a PEM or a secret reference for the key', () => {
    expect(isPemOrReference('-----BEGIN PRIVATE KEY-----')).toBe(true);
    expect(isPemOrReference(' vault:secret/app#key')).toBe(true);
    expect(isPemOrReference('aws:my-key')).toBe(true);
    expect(isPemOrReference('plain')).toBe(false);
    expect(isPemOrReference(undefined)).toBe(false);
  });
});

describe('credentialAgeDays', () => {
  it('returns whole days since rotation', () => {
    expect(credentialAgeDays(new Date(NOW - 91.5 * DAY).toISOString(), NOW)).toBe(91);
  });

  it('never goes negative', () => {
    expect(credentialAgeDays(new Date(NOW + DAY).toISOString(), NOW)).toBe(0);
  });

  it('returns null when unknown', () => {
    expect(credentialAgeDays(null, NOW)).toBeNull();
    expect(credentialAgeDays(undefined, NOW)).toBeNull();
    expect(credentialAgeDays('not-a-date', NOW)).toBeNull();
  });

  it('defaults to the current time', () => {
    expect(credentialAgeDays(new Date().toISOString())).toBe(0);
  });
});

describe('certExpiryTone', () => {
  it('is danger once expired', () => {
    expect(certExpiryTone(new Date(NOW - DAY).toISOString(), NOW)).toBe('danger');
  });

  it('is warning within 30 days', () => {
    expect(certExpiryTone(new Date(NOW + 10 * DAY).toISOString(), NOW)).toBe('warning');
  });

  it('is neutral further out or when unknown', () => {
    expect(certExpiryTone(new Date(NOW + 90 * DAY).toISOString(), NOW)).toBe('neutral');
    expect(certExpiryTone(null, NOW)).toBe('neutral');
    expect(certExpiryTone('garbage', NOW)).toBe('neutral');
    expect(certExpiryTone(new Date(Date.now() + 365 * DAY).toISOString())).toBe('neutral');
  });
});
