import type { ParseKeys, TFunction } from 'i18next';
import { CHANGELOG_URL } from '@/config/docs';
import type {
  ConfigurationCheckCode,
  ConfigurationCheckResult,
  ConfigurationCheckup,
  ConfigurationFinding,
  ConfigurationSeverity,
} from '@/types/api';
import { fmtDate } from '@/utils/dateFormat';

interface CheckText {
  title: ParseKeys;
  explanation: ParseKeys;
}

const text = <C extends ConfigurationCheckCode>(code: C) =>
  ({
    title: `admin.checkup.checks.${code}.title`,
    explanation: `admin.checkup.checks.${code}.explanation`,
  }) as const;

/** The wording of every check. Exhaustive, so a new backend code is a type error until described. */
export const CHECK_TEXT: Readonly<Record<ConfigurationCheckCode, CheckText>> = {
  ENCRYPTION_KEY_DEMO: text('ENCRYPTION_KEY_DEMO'),
  JWT_KEY_DEMO: text('JWT_KEY_DEMO'),
  DATASOURCE_FOREIGN_REVIEW_PLAN: text('DATASOURCE_FOREIGN_REVIEW_PLAN'),
  REVIEW_PLAN_NO_APPROVER_RULES: text('REVIEW_PLAN_NO_APPROVER_RULES'),
  REVIEW_STAGE_APPROVER_SHORTFALL: text('REVIEW_STAGE_APPROVER_SHORTFALL'),
  DATASOURCE_ENGINE_UNAVAILABLE: text('DATASOURCE_ENGINE_UNAVAILABLE'),
  SAML_ACTIVE_WITHOUT_CERTIFICATE: text('SAML_ACTIVE_WITHOUT_CERTIFICATE'),
  SAML_IDP_CERTIFICATE_EXPIRED: text('SAML_IDP_CERTIFICATE_EXPIRED'),
  SAML_SP_CERTIFICATE_EXPIRED: text('SAML_SP_CERTIFICATE_EXPIRED'),
  DATASOURCE_NO_REVIEW_PLAN: text('DATASOURCE_NO_REVIEW_PLAN'),
  REVIEW_STAGE_SELF_APPROVAL_GAP: text('REVIEW_STAGE_SELF_APPROVAL_GAP'),
  REVIEW_STAGE_SERVICE_ACCOUNTS_ONLY: text('REVIEW_STAGE_SERVICE_ACCOUNTS_ONLY'),
  DATASOURCE_HIGH_ERROR_RATE: text('DATASOURCE_HIGH_ERROR_RATE'),
  DATASOURCE_REPLICA_DOWN: text('DATASOURCE_REPLICA_DOWN'),
  NOTIFICATION_NO_ACTIVE_CHANNEL: text('NOTIFICATION_NO_ACTIVE_CHANNEL'),
  NOTIFICATION_DELIVERY_FAILING: text('NOTIFICATION_DELIVERY_FAILING'),
  AUDIT_SINK_FAILING: text('AUDIT_SINK_FAILING'),
  SAML_IDP_CERTIFICATE_EXPIRING: text('SAML_IDP_CERTIFICATE_EXPIRING'),
  SAML_SP_CERTIFICATE_EXPIRING: text('SAML_SP_CERTIFICATE_EXPIRING'),
  SCIM_ENABLED_WITHOUT_TOKEN: text('SCIM_ENABLED_WITHOUT_TOKEN'),
  AI_CONFIG_UNUSABLE: text('AI_CONFIG_UNUSABLE'),
  AI_ANALYSIS_FAILING: text('AI_ANALYSIS_FAILING'),
  UPDATE_AVAILABLE: text('UPDATE_AVAILABLE'),
};

/**
 * A check's title. During an upgrade a cached app can meet a newer server, so a code it has no
 * text for shows as is instead of breaking the page.
 */
export function checkTitle(t: TFunction, code: ConfigurationCheckCode): string {
  const known = CHECK_TEXT[code] as CheckText | undefined;
  return known ? t(known.title) : code;
}

export function checkExplanation(t: TFunction, code: ConfigurationCheckCode): string | undefined {
  const known = CHECK_TEXT[code] as CheckText | undefined;
  return known && t(known.explanation);
}

/** What one finding adds to its check's explanation, or `undefined` when there is nothing. */
export function findingDetail(
  t: TFunction,
  code: ConfigurationCheckCode,
  { args }: ConfigurationFinding,
): string | undefined {
  switch (code) {
    case 'REVIEW_STAGE_APPROVER_SHORTFALL':
    case 'REVIEW_STAGE_SELF_APPROVAL_GAP':
    case 'REVIEW_STAGE_SERVICE_ACCOUNTS_ONLY':
      return args.datasource_name === undefined
        ? t('admin.checkup.details.stage', args)
        : t('admin.checkup.details.stage_datasource', args);
    case 'DATASOURCE_ENGINE_UNAVAILABLE':
      return t('admin.checkup.details.connector', args);
    case 'DATASOURCE_HIGH_ERROR_RATE':
      return t('admin.checkup.details.failed_requests', args);
    case 'DATASOURCE_REPLICA_DOWN':
      return t('admin.checkup.details.replica', args);
    case 'NOTIFICATION_DELIVERY_FAILING':
      return t('admin.checkup.details.failed_deliveries', args);
    case 'AUDIT_SINK_FAILING':
      return t('admin.checkup.details.failed_in_a_row', args);
    case 'SAML_IDP_CERTIFICATE_EXPIRED':
    case 'SAML_SP_CERTIFICATE_EXPIRED':
      // The server leaves the date out when it cannot read the certificate at all.
      return args.expires_at === undefined
        ? t('admin.checkup.details.certificate_unreadable')
        : t('admin.checkup.details.expired', { date: fmtDate(args.expires_at) });
    case 'SAML_IDP_CERTIFICATE_EXPIRING':
    case 'SAML_SP_CERTIFICATE_EXPIRING':
      return args.expires_at === undefined
        ? undefined
        : t('admin.checkup.details.expires', { date: fmtDate(args.expires_at) });
    case 'AI_ANALYSIS_FAILING':
      return t('admin.checkup.details.failed_analyses', args);
    case 'UPDATE_AVAILABLE':
      return t('admin.checkup.details.versions', args);
    default:
      return undefined;
  }
}

/**
 * Where a problem is fixed. `subject` is the affected object's own page, so each finding has its
 * own; `page` and `external` are the same for every finding of the check.
 */
export type FixTarget =
  | { kind: 'subject'; to: string }
  | { kind: 'page'; to: string }
  | { kind: 'external'; href: string };

/** `null` for the demo keys and AccessFlow's own SAML certificate: only the server environment sets them. */
const FIX: Readonly<
  Record<ConfigurationCheckCode, 'datasource-settings' | 'changelog' | `/admin/${string}` | null>
> = {
  ENCRYPTION_KEY_DEMO: null,
  JWT_KEY_DEMO: null,
  DATASOURCE_FOREIGN_REVIEW_PLAN: 'datasource-settings',
  REVIEW_PLAN_NO_APPROVER_RULES: '/admin/review-plans',
  REVIEW_STAGE_APPROVER_SHORTFALL: '/admin/review-plans',
  DATASOURCE_ENGINE_UNAVAILABLE: '/admin/connectors',
  SAML_ACTIVE_WITHOUT_CERTIFICATE: '/admin/saml',
  SAML_IDP_CERTIFICATE_EXPIRED: '/admin/saml',
  SAML_SP_CERTIFICATE_EXPIRED: null,
  DATASOURCE_NO_REVIEW_PLAN: 'datasource-settings',
  REVIEW_STAGE_SELF_APPROVAL_GAP: '/admin/review-plans',
  REVIEW_STAGE_SERVICE_ACCOUNTS_ONLY: '/admin/review-plans',
  DATASOURCE_HIGH_ERROR_RATE: 'datasource-settings',
  DATASOURCE_REPLICA_DOWN: 'datasource-settings',
  NOTIFICATION_NO_ACTIVE_CHANNEL: '/admin/notifications',
  NOTIFICATION_DELIVERY_FAILING: '/admin/notifications',
  AUDIT_SINK_FAILING: '/admin/audit-sinks',
  SAML_IDP_CERTIFICATE_EXPIRING: '/admin/saml',
  SAML_SP_CERTIFICATE_EXPIRING: null,
  SCIM_ENABLED_WITHOUT_TOKEN: '/admin/scim',
  AI_CONFIG_UNUSABLE: '/admin/ai-configs',
  AI_ANALYSIS_FAILING: '/admin/ai-configs',
  UPDATE_AVAILABLE: 'changelog',
};

/** The caller still has to ask whether the user can open an internal target. */
export function fixTarget(
  code: ConfigurationCheckCode,
  finding: ConfigurationFinding,
): FixTarget | null {
  const fix = FIX[code] ?? null;
  if (fix === null) return null;
  if (fix === 'changelog') {
    return { kind: 'external', href: finding.args.changelog_url ?? CHANGELOG_URL };
  }
  if (fix === 'datasource-settings') {
    return finding.subject_id
      ? { kind: 'subject', to: `/datasources/${finding.subject_id}/settings` }
      : null;
  }
  return { kind: 'page', to: fix };
}

const SEVERITY_ORDER: readonly ConfigurationSeverity[] = ['CRITICAL', 'WARNING', 'INFO'];

// A cached app can meet a newer server. A severity or status it does not know must not read as
// "no problem": such a failed check comes last, and such a result counts as not checked.
const severityRank = (severity: ConfigurationSeverity): number => {
  const rank = SEVERITY_ORDER.indexOf(severity);
  return rank === -1 ? SEVERITY_ORDER.length : rank;
};

/** The failed checks, most severe first, in the server's order within one severity. */
export function failedChecks({ checks }: ConfigurationCheckup): ConfigurationCheckResult[] {
  return checks
    .filter((c) => c.status === 'FAILED')
    .sort((a, b) => severityRank(a.severity) - severityRank(b.severity));
}

/** The checks without a usable result. */
export function uncheckedChecks({ checks }: ConfigurationCheckup): ConfigurationCheckResult[] {
  return checks.filter((c) => c.status !== 'FAILED' && c.status !== 'PASSED');
}

export interface CheckupSummary {
  /** Findings per severity; a severity without any is left out. */
  findings: { severity: ConfigurationSeverity; count: number }[];
  /** Checks that could not run, about which nothing is known. */
  errors: number;
  /** Nothing to report: no finding, and every check ran. */
  clear: boolean;
}

export function summarise(checkup: ConfigurationCheckup): CheckupSummary {
  const { summary, checks } = checkup;
  const counts: Record<ConfigurationSeverity, number> = {
    CRITICAL: summary.critical,
    WARNING: summary.warning,
    INFO: summary.info,
  };
  const findings = SEVERITY_ORDER.map((severity) => ({ severity, count: counts[severity] })).filter(
    (f) => f.count > 0,
  );
  return {
    findings,
    errors: uncheckedChecks(checkup).length,
    clear: checks.every((c) => c.status === 'PASSED'),
  };
}
