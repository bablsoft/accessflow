import type { TFunction } from 'i18next';
import { describe, expect, it } from 'vitest';
import { CHANGELOG_URL } from '@/config/docs';
import i18n from '@/i18n';
import type {
  ConfigurationCheckCode,
  ConfigurationCheckResult,
  ConfigurationCheckup,
  ConfigurationFinding,
} from '@/types/api';
import { fmtDate } from '@/utils/dateFormat';
import {
  CHECK_TEXT,
  checkExplanation,
  checkTitle,
  failedChecks,
  findingDetail,
  fixTarget,
  summarise,
} from '../configurationCheckup';

const t = i18n.t.bind(i18n) as TFunction;
const codes = Object.keys(CHECK_TEXT) as ConfigurationCheckCode[];
const unknown = 'A_NEWER_CHECK' as ConfigurationCheckCode;

const finding = (
  args: Record<string, string> = {},
  subject: Partial<ConfigurationFinding> = {},
): ConfigurationFinding => ({ args, ...subject });

const check = (over: Partial<ConfigurationCheckResult>): ConfigurationCheckResult => ({
  code: 'SCIM_ENABLED_WITHOUT_TOKEN',
  area: 'SCIM',
  severity: 'WARNING',
  status: 'PASSED',
  finding_count: 0,
  findings: [],
  ...over,
});

const checkup = (
  checks: ConfigurationCheckResult[],
  summary = { critical: 0, warning: 0, info: 0 },
): ConfigurationCheckup => ({ evaluated_at: '2026-12-29T09:14:00Z', summary, areas: [], checks });

describe('check texts', () => {
  it.each(codes)('describes %s', (code) => {
    expect(checkTitle(t, code)).not.toContain('admin.checkup');
    expect(checkExplanation(t, code)).toMatch(/\.$/);
    expect(checkExplanation(t, code)).not.toContain('admin.checkup');
  });

  it('gives every check its own title', () => {
    expect(new Set(codes.map((c) => checkTitle(t, c))).size).toBe(codes.length);
  });

  it('shows the code of a check it does not know, without an explanation', () => {
    expect(checkTitle(t, unknown)).toBe('A_NEWER_CHECK');
    expect(checkExplanation(t, unknown)).toBeUndefined();
    expect(findingDetail(t, unknown, finding())).toBeUndefined();
    expect(fixTarget(unknown, finding())).toBeNull();
  });
});

describe('findingDetail', () => {
  const EXPIRY = '2027-01-15T10:00:00Z';
  const stage = { stage: '2', required: '2', eligible: '1' };

  it.each<[ConfigurationCheckCode, Record<string, string>, string | undefined]>([
    ['REVIEW_STAGE_APPROVER_SHORTFALL', stage, 'Stage 2: 1 eligible, 2 required'],
    [
      'REVIEW_STAGE_SELF_APPROVAL_GAP',
      { ...stage, datasource_name: 'Orders' },
      'Stage 2 for datasource Orders: 1 eligible, 2 required',
    ],
    ['REVIEW_STAGE_SERVICE_ACCOUNTS_ONLY', stage, 'Stage 2: 1 eligible, 2 required'],
    ['DATASOURCE_ENGINE_UNAVAILABLE', { connector: 'mongodb' }, 'Connector: mongodb'],
    ['DATASOURCE_HIGH_ERROR_RATE', { queries: '20', errors: '15' }, 'Failed requests: 15 of 20'],
    ['DATASOURCE_REPLICA_DOWN', { replica: 'eu-1' }, 'Replica: eu-1'],
    ['NOTIFICATION_DELIVERY_FAILING', { failures: '4' }, 'Failed deliveries: 4'],
    ['AUDIT_SINK_FAILING', { consecutive_failures: '3' }, 'Failed deliveries in a row: 3'],
    ['SAML_IDP_CERTIFICATE_EXPIRED', {}, 'The certificate cannot be read.'],
    ['SAML_SP_CERTIFICATE_EXPIRED', { expires_at: EXPIRY }, `Expired on ${fmtDate(EXPIRY)}`],
    ['SAML_IDP_CERTIFICATE_EXPIRING', { expires_at: EXPIRY }, `Expires on ${fmtDate(EXPIRY)}`],
    ['SAML_SP_CERTIFICATE_EXPIRING', {}, undefined],
    ['AI_ANALYSIS_FAILING', { analyses: '10', failures: '6' }, 'Failed analyses: 6 of 10'],
    [
      'UPDATE_AVAILABLE',
      { current_version: '1.0.0', latest_version: '1.1.0' },
      'Installed: 1.0.0. Latest: 1.1.0.',
    ],
    ['DATASOURCE_NO_REVIEW_PLAN', {}, undefined],
  ])('%s with %o', (code, args, expected) => {
    expect(findingDetail(t, code, finding(args))).toBe(expected);
  });
});

describe('fixTarget', () => {
  it.each<[ConfigurationCheckCode, string]>([
    ['REVIEW_PLAN_NO_APPROVER_RULES', '/admin/review-plans'],
    ['REVIEW_STAGE_APPROVER_SHORTFALL', '/admin/review-plans'],
    ['REVIEW_STAGE_SELF_APPROVAL_GAP', '/admin/review-plans'],
    ['REVIEW_STAGE_SERVICE_ACCOUNTS_ONLY', '/admin/review-plans'],
    ['DATASOURCE_ENGINE_UNAVAILABLE', '/admin/connectors'],
    ['NOTIFICATION_NO_ACTIVE_CHANNEL', '/admin/notifications'],
    ['NOTIFICATION_DELIVERY_FAILING', '/admin/notifications'],
    ['AUDIT_SINK_FAILING', '/admin/audit-sinks'],
    ['SAML_ACTIVE_WITHOUT_CERTIFICATE', '/admin/saml'],
    ['SAML_IDP_CERTIFICATE_EXPIRED', '/admin/saml'],
    ['SAML_SP_CERTIFICATE_EXPIRED', '/admin/saml'],
    ['SAML_IDP_CERTIFICATE_EXPIRING', '/admin/saml'],
    ['SAML_SP_CERTIFICATE_EXPIRING', '/admin/saml'],
    ['SCIM_ENABLED_WITHOUT_TOKEN', '/admin/scim'],
    ['AI_CONFIG_UNUSABLE', '/admin/ai-configs'],
    ['AI_ANALYSIS_FAILING', '/admin/ai-configs'],
  ])('sends %s to %s', (code, to) => {
    expect(fixTarget(code, finding())).toEqual({ kind: 'page', to });
  });

  it.each<ConfigurationCheckCode>([
    'DATASOURCE_NO_REVIEW_PLAN',
    'DATASOURCE_FOREIGN_REVIEW_PLAN',
    'DATASOURCE_HIGH_ERROR_RATE',
    'DATASOURCE_REPLICA_DOWN',
  ])('sends %s to the settings of its datasource', (code) => {
    expect(fixTarget(code, finding({}, { subject_id: 'ds-1' }))).toEqual({
      kind: 'subject',
      to: '/datasources/ds-1/settings',
    });
    expect(fixTarget(code, finding())).toBeNull();
  });

  it('has no page for the demo keys', () => {
    expect(fixTarget('ENCRYPTION_KEY_DEMO', finding())).toBeNull();
    expect(fixTarget('JWT_KEY_DEMO', finding())).toBeNull();
  });

  it('opens the release notes the server names, else the changelog', () => {
    const href = 'https://example.com/changelog';
    expect(fixTarget('UPDATE_AVAILABLE', finding({ changelog_url: href }))).toEqual({
      kind: 'external',
      href,
    });
    expect(fixTarget('UPDATE_AVAILABLE', finding())).toEqual({
      kind: 'external',
      href: CHANGELOG_URL,
    });
  });
});

describe('failedChecks', () => {
  it('puts the most severe first and keeps the server order within a severity', () => {
    const report = checkup([
      check({ code: 'UPDATE_AVAILABLE', severity: 'INFO', status: 'FAILED' }),
      check({ code: 'AUDIT_SINK_FAILING', status: 'FAILED' }),
      check({ code: 'AI_CONFIG_UNUSABLE', status: 'FAILED' }),
      check({ code: 'JWT_KEY_DEMO', severity: 'CRITICAL', status: 'FAILED' }),
      check({ code: 'ENCRYPTION_KEY_DEMO', severity: 'CRITICAL', status: 'PASSED' }),
      check({ code: 'SAML_ACTIVE_WITHOUT_CERTIFICATE', severity: 'CRITICAL', status: 'ERROR' }),
    ]);
    expect(failedChecks(report).map((c) => c.code)).toEqual([
      'JWT_KEY_DEMO',
      'AUDIT_SINK_FAILING',
      'AI_CONFIG_UNUSABLE',
      'UPDATE_AVAILABLE',
    ]);
  });
});

describe('summarise', () => {
  it('takes the finding counts from the server and leaves out the zeros', () => {
    const report = checkup([check({ status: 'FAILED', finding_count: 40 })], {
      critical: 0,
      warning: 40,
      info: 1,
    });
    expect(summarise(report)).toEqual({
      findings: [
        { severity: 'WARNING', count: 40 },
        { severity: 'INFO', count: 1 },
      ],
      errors: 0,
      clear: false,
    });
  });

  it('is clear only when every check ran', () => {
    expect(summarise(checkup([check({})]))).toEqual({ findings: [], errors: 0, clear: true });
    expect(summarise(checkup([check({}), check({ status: 'ERROR' })]))).toEqual({
      findings: [],
      errors: 1,
      clear: false,
    });
  });
});
