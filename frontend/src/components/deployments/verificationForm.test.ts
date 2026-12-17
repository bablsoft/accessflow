import { describe, expect, it } from 'vitest';
import {
  defaultCheckValues,
  defaultVerificationValues,
  isDuplicateCheckName,
  isoDurationSeconds,
  maxSamplesInWindow,
  minutesToIso,
  toVerificationFormValues,
  toVerificationWire,
  verificationCheckCount,
  verificationInvalidMessage,
  verificationUrlProblem,
  VERIFICATION_INVALID_REASONS,
  credentialNeedsHttps,
  hasControlCharacter,
  isAllowedCredentialHeader,
  keepsStoredSecret,
  urlOrigin,
} from './verificationForm';
import type { TFunction } from 'i18next';
import type { DeploymentVerificationConfig } from '@/types/api';

const config: DeploymentVerificationConfig = {
  window: 'PT15M',
  sample_interval: 'PT30S',
  failure_threshold: 3,
  pipeline_failure_threshold: null,
  checks: [
    { kind: 'HTTP_HEALTH', name: 'health', url: 'https://svc.example.com/healthz', expected_status: 204 },
    {
      kind: 'PROMQL_THRESHOLD',
      name: 'error-rate',
      prometheus_url: 'https://prom.example.com',
      query: 'sum(rate(errors[5m]))',
      comparator: 'GTE',
      threshold: 0.05,
      no_data_is_failure: false,
    },
  ],
};

describe('verificationForm', () => {
  it('parses ISO-8601 time durations to seconds', () => {
    expect(isoDurationSeconds('PT15M')).toBe(900);
    expect(isoDurationSeconds('PT30S')).toBe(30);
    expect(isoDurationSeconds('PT1H30M')).toBe(5400);
    expect(isoDurationSeconds('PT1.5S')).toBe(1.5);
    expect(isoDurationSeconds('P1D')).toBeNull();
    expect(isoDurationSeconds('PT')).toBeNull();
    expect(isoDurationSeconds(null)).toBeNull();
    expect(isoDurationSeconds('')).toBeNull();
  });

  it('formats minutes as whole minutes or seconds', () => {
    expect(minutesToIso(15)).toBe('PT15M');
    expect(minutesToIso(0.5)).toBe('PT30S');
    expect(minutesToIso(1.25)).toBe('PT75S');
  });

  it('defaults to off with one HTTP check', () => {
    const values = defaultVerificationValues();
    expect(values.enabled).toBe(false);
    expect(values.checks).toEqual([defaultCheckValues()]);
    expect(defaultCheckValues('PROMQL_THRESHOLD').kind).toBe('PROMQL_THRESHOLD');
  });

  it('maps a stored config into form values', () => {
    const values = toVerificationFormValues(config);
    expect(values.enabled).toBe(true);
    expect(values.window_minutes).toBe(15);
    expect(values.interval_minutes).toBe(0.5);
    expect(values.failure_threshold).toBe(3);
    expect(values.checks[0]).toMatchObject({ kind: 'HTTP_HEALTH', url: 'https://svc.example.com/healthz', expected_status: 204 });
    expect(values.checks[1]).toMatchObject({
      kind: 'PROMQL_THRESHOLD',
      comparator: 'GTE',
      threshold: 0.05,
      no_data_is_failure: false,
    });
  });

  it('falls back to defaults for absent config and omitted check fields', () => {
    expect(toVerificationFormValues(null).enabled).toBe(false);
    expect(toVerificationFormValues(undefined).enabled).toBe(false);
    const values = toVerificationFormValues({
      window: 'bogus',
      sample_interval: 'PT1M',
      failure_threshold: 1,
      pipeline_failure_threshold: null,
      checks: [{ kind: 'PROMQL_THRESHOLD', name: 'p' }],
    });
    expect(values.window_minutes).toBeNull();
    expect(values.checks[0]).toMatchObject({ comparator: 'LT', no_data_is_failure: true, expected_status: 200 });
  });

  it('round-trips form values back to the wire, dropping the other kind’s fields', () => {
    const wire = toVerificationWire(toVerificationFormValues(config));
    expect(wire).toEqual({
      window: 'PT15M',
      sample_interval: 'PT30S',
      failure_threshold: 3,
      pipeline_failure_threshold: null,
      checks: [
        {
          kind: 'HTTP_HEALTH',
          name: 'health',
          url: 'https://svc.example.com/healthz',
          expected_status: 204,
          body_contains: null,
        },
        {
          kind: 'PROMQL_THRESHOLD',
          name: 'error-rate',
          prometheus_url: 'https://prom.example.com',
          query: 'sum(rate(errors[5m]))',
          comparator: 'GTE',
          threshold: 0.05,
          no_data_is_failure: false,
        },
      ],
    });
  });

  it('carries the pipeline failure threshold both ways, blank meaning "use the threshold"', () => {
    const values = toVerificationFormValues({ ...config, pipeline_failure_threshold: 2 });
    expect(values.pipeline_failure_threshold).toBe(2);
    expect(toVerificationWire(values)?.pipeline_failure_threshold).toBe(2);

    // A config stored before #1331 carries no pipeline threshold at all.
    expect(toVerificationFormValues(config).pipeline_failure_threshold).toBeNull();
    expect(
      toVerificationWire({ ...values, pipeline_failure_threshold: undefined })
        ?.pipeline_failure_threshold,
    ).toBeNull();
    expect(defaultVerificationValues().pipeline_failure_threshold).toBeNull();
    expect(VERIFICATION_INVALID_REASONS).toContain('pipeline_failure_threshold_out_of_range');
  });

  it('returns null when verification is off', () => {
    expect(toVerificationWire(defaultVerificationValues())).toBeNull();
    expect(toVerificationWire(undefined)).toBeNull();
  });

  it('trims text and fills defaults for unset fields', () => {
    const wire = toVerificationWire({
      enabled: true,
      window_minutes: null,
      interval_minutes: null,
      failure_threshold: null,
      checks: [
        { ...defaultCheckValues(), name: ' h ', url: ' https://x.example ', body_contains: '  ', expected_status: null },
        { ...defaultCheckValues('PROMQL_THRESHOLD'), name: 'p', comparator: null, threshold: null, no_data_is_failure: undefined },
      ],
    });
    expect(wire?.window).toBe('PT0M');
    expect(wire?.failure_threshold).toBe(0);
    expect(wire?.checks[0]).toEqual({
      kind: 'HTTP_HEALTH',
      name: 'h',
      url: 'https://x.example',
      expected_status: null,
      body_contains: null,
      clear_credential: true,
    });
    expect(wire?.checks[1]).toMatchObject({ comparator: 'LT', threshold: 0, no_data_is_failure: true, prometheus_url: '', query: '' });
  });

  it('mirrors the network-free URL rules', () => {
    const http = { prometheus: false };
    const prom = { prometheus: true };
    expect(verificationUrlProblem('https://svc.example.com/h?probe=1', http)).toBeNull();
    expect(verificationUrlProblem('HTTP://svc', http)).toBeNull();
    expect(verificationUrlProblem('', http)).toBeNull();
    expect(verificationUrlProblem(null, http)).toBeNull();
    expect(verificationUrlProblem('ftp://svc', http)).toBe('scheme');
    expect(verificationUrlProblem('svc.example.com', http)).toBe('scheme');
    expect(verificationUrlProblem('https://', http)).toBe('invalid');
    expect(verificationUrlProblem('https://exa mple.com', http)).toBe('invalid');
    expect(verificationUrlProblem('https://u:p@svc.example.com', http)).toBe('userinfo');
    expect(verificationUrlProblem('https://u@svc.example.com', prom)).toBe('userinfo');
    expect(verificationUrlProblem('https://prom:9090/?x=1', prom)).toBe('query');
    expect(verificationUrlProblem('https://prom:9090/#a', prom)).toBe('query');
    expect(verificationUrlProblem('https://prom:9090/prefix', prom)).toBeNull();
  });

  it('names the rule a 422 DEPLOYMENT_VERIFICATION_INVALID reports', () => {
    const t = ((key: string, opts?: Record<string, unknown>) =>
      opts ? `${key}|${String(opts.check)}` : key) as unknown as TFunction;
    for (const reason of VERIFICATION_INVALID_REASONS) {
      expect(
        verificationInvalidMessage(t, {
          error: 'DEPLOYMENT_VERIFICATION_INVALID',
          reason,
          checkName: 'health',
        }),
      ).toBe(`deploygov.settings.verificationInvalid.${reason}|health`);
    }
    expect(
      verificationInvalidMessage(t, {
        error: 'DEPLOYMENT_VERIFICATION_INVALID',
        reason: 'window_out_of_range',
      }),
    ).toBe('deploygov.settings.verificationInvalid.window_out_of_range|—');
    expect(
      verificationInvalidMessage(t, {
        error: 'DEPLOYMENT_VERIFICATION_INVALID',
        reason: 'duplicate_check_name',
        check_name: 'h',
      }),
    ).toBe('deploygov.settings.verificationInvalid.duplicate_check_name|h');
    expect(
      verificationInvalidMessage(t, { error: 'DEPLOYMENT_VERIFICATION_INVALID', reason: 'new' }),
    ).toBeNull();
    expect(verificationInvalidMessage(t, { error: 'OTHER', reason: 'host_missing' })).toBeNull();
    expect(verificationInvalidMessage(t, null)).toBeNull();
    expect(verificationInvalidMessage(t, 'text')).toBeNull();
  });

  it('computes how many samples fit in the window', () => {
    expect(maxSamplesInWindow(15, 1)).toBe(15);
    expect(maxSamplesInWindow(1, 0.5)).toBe(2);
    expect(maxSamplesInWindow(5, 2)).toBe(2);
    expect(maxSamplesInWindow(null, 1)).toBeNull();
    expect(maxSamplesInWindow(5, 0)).toBeNull();
  });

  it('detects duplicate check names, ignoring blanks and the row itself', () => {
    const checks = [
      { ...defaultCheckValues(), name: 'health' },
      { ...defaultCheckValues(), name: ' health ' },
      { ...defaultCheckValues(), name: '' },
    ];
    expect(isDuplicateCheckName(checks, 0, 'health')).toBe(true);
    expect(isDuplicateCheckName(checks, 0, 'other')).toBe(false);
    expect(isDuplicateCheckName(checks, 2, '')).toBe(false);
    expect(isDuplicateCheckName(undefined, 0, 'x')).toBe(false);
    expect(isDuplicateCheckName([undefined], 1, 'x')).toBe(false);
  });

  it('counts checks for the table summary', () => {
    expect(verificationCheckCount(config)).toBe(2);
    expect(verificationCheckCount(null)).toBeNull();
  });

  describe('check credentials (#1333)', () => {
    const stored: DeploymentVerificationConfig = {
      ...config,
      checks: [
        {
          ...config.checks[0]!,
          credential: { type: 'BEARER', header_name: null, secret_configured: true },
        },
      ],
    };

    it('maps a stored credential into the form without a secret', () => {
      expect(toVerificationFormValues(stored).checks[0]).toMatchObject({
        credential_type: 'BEARER',
        secret: null,
        secret_configured: true,
        original_name: 'health',
        secret_replacing: false,
      });
      expect(toVerificationFormValues(config).checks[0]).toMatchObject({
        credential_type: 'NONE',
        secret_configured: false,
      });
    });

    it('keeps the stored secret only for the same name and without Replace', () => {
      const check = toVerificationFormValues(stored).checks[0]!;
      expect(keepsStoredSecret(check)).toBe(true);
      expect(keepsStoredSecret({ ...check, name: 'renamed' })).toBe(false);
      expect(keepsStoredSecret({ ...check, secret_replacing: true })).toBe(false);
      expect(keepsStoredSecret({ ...check, secret_configured: false })).toBe(false);
      expect(keepsStoredSecret(undefined)).toBe(false);
      expect(keepsStoredSecret({ ...defaultCheckValues(), secret_configured: true })).toBe(false);
      expect(keepsStoredSecret({ ...check, url: 'https://SVC.example.com:443/readyz' })).toBe(true);
      expect(keepsStoredSecret({ ...check, url: 'https://evil.example.com/healthz' })).toBe(false);
      expect(keepsStoredSecret({ ...check, url: 'http://svc.example.com/healthz' })).toBe(false);
      expect(keepsStoredSecret({ ...check, url: 'not a url' })).toBe(false);
    });

    it('sends no credential fields for an untouched check without one', () => {
      const wire = toVerificationWire(toVerificationFormValues(config))!;
      expect(wire.checks[0]).not.toHaveProperty('credential');
      expect(wire.checks[0]).not.toHaveProperty('clear_credential');
    });

    it('omits the secret to keep the stored one', () => {
      const wire = toVerificationWire(toVerificationFormValues(stored))!;
      expect(wire.checks[0]!.credential).toEqual({ type: 'BEARER', header_name: null });
    });

    it('sends a typed secret and a trimmed header name', () => {
      const values = toVerificationFormValues(stored);
      values.checks[0] = {
        ...values.checks[0]!,
        credential_type: 'HEADER',
        header_name: ' X-Api-Key ',
        secret: 'k',
        secret_replacing: true,
      };
      expect(toVerificationWire(values)!.checks[0]!.credential).toEqual({
        type: 'HEADER',
        header_name: 'X-Api-Key',
        secret: 'k',
      });
    });

    it('switches the type of a kept credential without sending a secret', () => {
      const values = toVerificationFormValues(stored);
      values.checks[0] = {
        ...values.checks[0]!,
        credential_type: 'HEADER',
        header_name: 'X-Token',
        // Left in the store by a field that is hidden again — never sent while the secret is kept.
        secret: 'stale',
      };
      expect(toVerificationWire(values)!.checks[0]!.credential).toEqual({
        type: 'HEADER',
        header_name: 'X-Token',
      });
    });

    it('asks for a new secret when the check moves to another origin', () => {
      const values = toVerificationFormValues(stored);
      values.checks[0] = { ...values.checks[0]!, url: 'https://other.example.com/healthz', secret: 'n' };
      expect(toVerificationWire(values)!.checks[0]!.credential).toEqual({
        type: 'BEARER',
        header_name: null,
        secret: 'n',
      });
    });

    it('clears whatever is stored under the name of a new or renamed row set to None', () => {
      const added = { ...defaultCheckValues(), name: 'health', url: 'https://svc' };
      expect(toVerificationWire({ ...defaultVerificationValues(), enabled: true, checks: [added] })!
        .checks[0]).toMatchObject({ clear_credential: true });
      const renamed = { ...toVerificationFormValues(config).checks[0]!, name: 'health-2' };
      expect(toVerificationWire({ ...defaultVerificationValues(), enabled: true, checks: [renamed] })!
        .checks[0]).toMatchObject({ clear_credential: true });
    });

    it('origin keys', () => {
      expect(urlOrigin('https://a.example')).toBe('https://a.example:443');
      expect(urlOrigin('http://A.example:8080/x')).toBe('http://a.example:8080');
      expect(urlOrigin(' ')).toBeNull();
      expect(urlOrigin(null)).toBeNull();
      expect(urlOrigin('nope')).toBeNull();
    });

    it('clears a stored credential when set to None', () => {
      const values = toVerificationFormValues(stored);
      values.checks[0] = { ...values.checks[0]!, credential_type: 'NONE' };
      expect(toVerificationWire(values)!.checks[0]).toMatchObject({ clear_credential: true });
      values.checks[0] = { ...values.checks[0]!, credential_type: undefined };
      expect(toVerificationWire(values)!.checks[0]).toMatchObject({ clear_credential: true });
    });

    it('carries the credential on a PromQL check too', () => {
      const values = toVerificationFormValues(config);
      values.checks[1] = { ...values.checks[1]!, credential_type: 'BEARER', secret: 't' };
      expect(toVerificationWire(values)!.checks[1]!.credential).toEqual({
        type: 'BEARER',
        header_name: null,
        secret: 't',
      });
    });

    it('mirrors the server header-name rule', () => {
      expect(isAllowedCredentialHeader('X-Api-Key')).toBe(true);
      expect(isAllowedCredentialHeader('Authorization')).toBe(true);
      expect(isAllowedCredentialHeader(' X-Scope-OrgID ')).toBe(true);
      for (const bad of ['', null, undefined, 'X Api', 'a:b', 'Host', 'accept', 'Proxy-Authorization', 'x'.repeat(129)]) {
        expect(isAllowedCredentialHeader(bad)).toBe(false);
      }
    });

    it('detects control characters', () => {
      expect(hasControlCharacter('plain-token')).toBe(false);
      expect(hasControlCharacter('a\nb')).toBe(true);
      expect(hasControlCharacter('a\u007fb')).toBe(true);
    });

    it('requires https only when a credential is set and a URL is typed', () => {
      const http = { ...defaultCheckValues(), url: 'http://svc' };
      expect(credentialNeedsHttps(http)).toBe(false);
      expect(credentialNeedsHttps({ ...http, credential_type: 'BEARER' })).toBe(true);
      expect(credentialNeedsHttps({ ...http, credential_type: 'BEARER', url: 'HTTPS://svc' })).toBe(false);
      expect(credentialNeedsHttps({ ...http, credential_type: 'BEARER', url: ' ' })).toBe(false);
      expect(
        credentialNeedsHttps({
          ...defaultCheckValues('PROMQL_THRESHOLD'),
          credential_type: 'HEADER',
          prometheus_url: 'http://prom',
        }),
      ).toBe(true);
      expect(credentialNeedsHttps({ ...defaultCheckValues('PROMQL_THRESHOLD'), credential_type: 'BEARER' })).toBe(false);
      expect(credentialNeedsHttps(undefined)).toBe(false);
    });

    it('knows the credential reasons of a 422', () => {
      expect(VERIFICATION_INVALID_REASONS).toEqual(
        expect.arrayContaining([
          'credential_secret_required',
          'credential_requires_https',
          'invalid_credential_header',
          'invalid_credential_secret',
        ]),
      );
    });
  });
});
