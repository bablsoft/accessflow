import type { TFunction } from 'i18next';
import type {
  DeploymentVerificationConfig,
  DeploymentVerificationConfigInput,
  VerificationCheckInput,
  VerificationCheckKind,
  VerificationComparator,
  VerificationCredentialType,
} from '@/types/api';

/**
 * Client-side mirror of the backend's verification rules: Bean Validation on
 * DeploymentVerificationConfigRequest / DeploymentVerificationCheckRequest (#1023) plus the
 * semantic checks of #1024 that need no network (window / interval ranges, threshold reachable in
 * the window, unique names, http(s) URLs). Host policy (resolvability, restricted addresses, the
 * allow-list) is only decidable server-side and surfaces as 422 DEPLOYMENT_VERIFICATION_INVALID.
 */
export const VERIFICATION_LIMITS = {
  maxChecks: 10,
  nameMax: 64,
  urlMax: 2048,
  bodyContainsMax: 1024,
  queryMax: 4096,
  thresholdMin: 1,
  thresholdMax: 20,
  windowMinMinutes: 1,
  windowMaxMinutes: 1440,
  intervalMinMinutes: 0.5,
  expectedStatusMin: 100,
  expectedStatusMax: 599,
  headerNameMax: 128,
  secretMax: 4096,
} as const;

/** `NONE` is form-only: the check carries no credential (#1333). */
export type VerificationCredentialChoice = 'NONE' | VerificationCredentialType;

export const VERIFICATION_CREDENTIAL_CHOICES: readonly VerificationCredentialChoice[] = [
  'NONE',
  'BEARER',
  'HEADER',
] as const;

export interface VerificationCheckFormValues {
  kind: VerificationCheckKind;
  name: string;
  url?: string | null;
  expected_status?: number | null;
  body_contains?: string | null;
  prometheus_url?: string | null;
  query?: string | null;
  comparator?: VerificationComparator | null;
  threshold?: number | null;
  no_data_is_failure?: boolean;
  /** #1333 — the secret is write-only, so the form tracks whether one is stored. */
  credential_type?: VerificationCredentialChoice;
  header_name?: string | null;
  secret?: string | null;
  /** A secret is stored for the check named `original_name`, targeting `original_url`. */
  secret_configured?: boolean;
  original_name?: string | null;
  original_url?: string | null;
  /** The admin pressed *Replace*: a new secret is required. */
  secret_replacing?: boolean;
}

export interface VerificationFormValues {
  enabled: boolean;
  window_minutes: number | null;
  interval_minutes: number | null;
  failure_threshold: number | null;
  /** Optional — blank means pipeline-pushed samples use `failure_threshold` (#1331). */
  pipeline_failure_threshold?: number | null;
  checks: VerificationCheckFormValues[];
}

export function defaultCheckValues(
  kind: VerificationCheckKind = 'HTTP_HEALTH',
): VerificationCheckFormValues {
  return {
    kind,
    name: '',
    url: null,
    expected_status: 200,
    body_contains: null,
    prometheus_url: null,
    query: null,
    comparator: 'LT',
    threshold: null,
    no_data_is_failure: true,
    credential_type: 'NONE',
    header_name: null,
    secret: null,
    secret_configured: false,
    original_name: null,
    original_url: null,
    secret_replacing: false,
  };
}

export function defaultVerificationValues(): VerificationFormValues {
  return {
    enabled: false,
    window_minutes: 15,
    interval_minutes: 1,
    failure_threshold: 3,
    pipeline_failure_threshold: null,
    checks: [defaultCheckValues()],
  };
}

const ISO_DURATION = /^PT(?:(\d+(?:\.\d+)?)H)?(?:(\d+(?:\.\d+)?)M)?(?:(\d+(?:\.\d+)?)S)?$/;

/** Seconds in an ISO-8601 time-only duration (`PT1H30M`, `PT30S`); null when unparseable. */
export function isoDurationSeconds(value: string | null | undefined): number | null {
  if (!value) return null;
  const match = ISO_DURATION.exec(value);
  if (!match || value === 'PT') return null;
  const [, h, m, s] = match;
  return Number(h ?? 0) * 3600 + Number(m ?? 0) * 60 + Number(s ?? 0);
}

/** Minutes ⇄ ISO-8601: whole minutes stay `PTnM`, anything finer goes out in seconds. */
export function minutesToIso(minutes: number): string {
  const seconds = Math.round(minutes * 60);
  return seconds % 60 === 0 ? `PT${seconds / 60}M` : `PT${seconds}S`;
}

function isoToMinutes(value: string | null | undefined): number | null {
  const seconds = isoDurationSeconds(value);
  return seconds == null ? null : seconds / 60;
}

export function toVerificationFormValues(
  config: DeploymentVerificationConfig | null | undefined,
): VerificationFormValues {
  if (!config) return defaultVerificationValues();
  return {
    enabled: true,
    window_minutes: isoToMinutes(config.window),
    interval_minutes: isoToMinutes(config.sample_interval),
    failure_threshold: config.failure_threshold,
    pipeline_failure_threshold: config.pipeline_failure_threshold ?? null,
    checks: config.checks.map((check) => ({
      ...defaultCheckValues(check.kind),
      name: check.name,
      url: check.url ?? null,
      expected_status: check.expected_status ?? 200,
      body_contains: check.body_contains ?? null,
      prometheus_url: check.prometheus_url ?? null,
      query: check.query ?? null,
      comparator: check.comparator ?? 'LT',
      threshold: check.threshold ?? null,
      no_data_is_failure: check.no_data_is_failure ?? true,
      credential_type: check.credential?.type ?? 'NONE',
      header_name: check.credential?.header_name ?? null,
      secret: null,
      secret_configured: check.credential?.secret_configured ?? false,
      original_name: check.name,
      original_url: (check.kind === 'PROMQL_THRESHOLD' ? check.prometheus_url : check.url) ?? null,
      secret_replacing: false,
    })),
  };
}

function blankToNull(value: string | null | undefined): string | null {
  return value == null || value.trim() === '' ? null : value.trim();
}

function targetUrl(check: VerificationCheckFormValues): string | null | undefined {
  return check.kind === 'PROMQL_THRESHOLD' ? check.prometheus_url : check.url;
}

/** `scheme://host:port`, the server's same-origin key; null when the URL does not parse. */
export function urlOrigin(value: string | null | undefined): string | null {
  const trimmed = (value ?? '').trim();
  if (trimmed === '') return null;
  try {
    const url = new URL(trimmed);
    const scheme = url.protocol.replace(':', '').toLowerCase();
    const port = url.port !== '' ? url.port : scheme === 'https' ? '443' : '80';
    return `${scheme}://${url.hostname.toLowerCase()}:${port}`;
  } catch {
    return null;
  }
}

/**
 * The stored secret can be kept: one is stored, the check still has the name it is stored under
 * and still targets the same origin (the server refuses to move a secret to another host), and the
 * admin has not asked to replace it (#1333).
 */
export function keepsStoredSecret(check: VerificationCheckFormValues | undefined): boolean {
  if (!check?.secret_configured || check.secret_replacing) return false;
  if ((check.original_name ?? '') !== (check.name ?? '').trim()) return false;
  const original = urlOrigin(check.original_url);
  return original !== null && original === urlOrigin(targetUrl(check));
}

/**
 * The credential half of a wire check (#1333). `NONE` clears whatever the server stores under this
 * name — the stored credential, or one left by a deleted or renamed check of the same name. A typed
 * secret replaces the stored one; no secret keeps it under the chosen type / header name.
 */
function credentialWire(
  check: VerificationCheckFormValues,
): Pick<VerificationCheckInput, 'credential' | 'clear_credential'> {
  const type = check.credential_type ?? 'NONE';
  if (type === 'NONE') {
    const untouchedRow =
      !check.secret_configured && (check.original_name ?? null) === (check.name ?? '').trim();
    return untouchedRow ? {} : { clear_credential: true };
  }
  // The field is hidden while the stored secret is kept; a value left in the store is not sent.
  const secret = keepsStoredSecret(check) ? '' : (check.secret ?? '');
  return {
    credential: {
      type,
      header_name: type === 'HEADER' ? (check.header_name ?? '').trim() : null,
      ...(secret !== '' ? { secret } : {}),
    },
  };
}

function toWireCheck(check: VerificationCheckFormValues): VerificationCheckInput {
  if (check.kind === 'HTTP_HEALTH') {
    return {
      kind: 'HTTP_HEALTH',
      name: check.name.trim(),
      url: (check.url ?? '').trim(),
      expected_status: check.expected_status ?? null,
      body_contains: blankToNull(check.body_contains),
      ...credentialWire(check),
    };
  }
  return {
    kind: 'PROMQL_THRESHOLD',
    name: check.name.trim(),
    prometheus_url: (check.prometheus_url ?? '').trim(),
    query: (check.query ?? '').trim(),
    comparator: check.comparator ?? 'LT',
    threshold: check.threshold ?? 0,
    no_data_is_failure: check.no_data_is_failure ?? true,
    ...credentialWire(check),
  };
}

/** Headers the server refuses as a credential header (`invalid_credential_header`, #1333). */
const DENIED_HEADERS = new Set([
  'host',
  'content-length',
  'connection',
  'expect',
  'upgrade',
  'transfer-encoding',
  'te',
  'trailer',
  'keep-alive',
  'accept',
]);
const HEADER_TOKEN = /^[A-Za-z0-9!#$%&'*+\-.^_`|~]+$/;

/** Mirror of the server's header-name rule: an HTTP token, not one AccessFlow refuses to send. */
export function isAllowedCredentialHeader(value: string | null | undefined): boolean {
  const name = (value ?? '').trim();
  if (name === '' || name.length > VERIFICATION_LIMITS.headerNameMax) return false;
  if (!HEADER_TOKEN.test(name)) return false;
  const lower = name.toLowerCase();
  return !DENIED_HEADERS.has(lower) && !lower.startsWith('proxy-');
}

/** Mirror of the server's secret rule: no control character (a line break would split a header). */
export function hasControlCharacter(value: string): boolean {
  for (let i = 0; i < value.length; i += 1) {
    const code = value.charCodeAt(i);
    if (code < 0x20 || code === 0x7f) return true;
  }
  return false;
}

/** A credential travels only over https (`credential_requires_https`, #1333). */
export function credentialNeedsHttps(check: VerificationCheckFormValues | undefined): boolean {
  if (!check || (check.credential_type ?? 'NONE') === 'NONE') return false;
  const url = (check.kind === 'PROMQL_THRESHOLD' ? check.prometheus_url : check.url) ?? '';
  return url.trim() !== '' && !/^https:\/\//i.test(url.trim());
}

/** Null when the switch is off — the caller sends `null` / `clear_verification: true`. */
export function toVerificationWire(
  values: VerificationFormValues | undefined,
): DeploymentVerificationConfigInput | null {
  if (!values?.enabled) return null;
  return {
    window: minutesToIso(values.window_minutes ?? 0),
    sample_interval: minutesToIso(values.interval_minutes ?? 0),
    failure_threshold: values.failure_threshold ?? 0,
    pipeline_failure_threshold: values.pipeline_failure_threshold ?? null,
    checks: (values.checks ?? []).map(toWireCheck),
  };
}

export type VerificationUrlProblem = 'scheme' | 'invalid' | 'userinfo' | 'query';

/**
 * The network-free half of the server's URL rules (#1024): http(s) only, an absolute URL with a
 * host, no `user:password@`, and — for a Prometheus base URL, which gets `/api/v1/query`
 * appended — no query string or fragment. Resolution and the address policy stay server-side.
 */
export function verificationUrlProblem(
  value: string | null | undefined,
  options: { prometheus: boolean },
): VerificationUrlProblem | null {
  const trimmed = (value ?? '').trim();
  if (trimmed === '') return null;
  if (!/^https?:\/\//i.test(trimmed)) return 'scheme';
  let url: URL;
  try {
    url = new URL(trimmed);
  } catch {
    return 'invalid';
  }
  if (url.hostname === '') return 'invalid';
  if (url.username !== '' || url.password !== '') return 'userinfo';
  if (options.prometheus && (trimmed.includes('?') || trimmed.includes('#'))) return 'query';
  return null;
}

/** The `reason` codes of 422 DEPLOYMENT_VERIFICATION_INVALID (docs/04-api-spec.md, #1024). */
export const VERIFICATION_INVALID_REASONS = [
  'window_out_of_range',
  'sample_interval_out_of_range',
  'failure_threshold_exceeds_samples',
  'pipeline_failure_threshold_out_of_range',
  'duplicate_check_name',
  'invalid_url',
  'scheme_not_allowed',
  'userinfo_present',
  'host_missing',
  'host_unresolvable',
  'restricted_address',
  'metadata_endpoint',
  'host_not_allowed',
  'credential_secret_required',
  'credential_requires_https',
  'invalid_credential_header',
  'invalid_credential_secret',
] as const;

export type VerificationInvalidReason = (typeof VERIFICATION_INVALID_REASONS)[number];

interface VerificationInvalidBody {
  error?: string;
  reason?: string;
  checkName?: string;
  check_name?: string;
}

/**
 * The server's `detail` for this 422 is one generic sentence; the actual rule is in `reason`
 * (and `checkName` for a per-check rule). Null when the body is not this error or the reason is
 * unknown, so the caller falls back to the generic path.
 */
export function verificationInvalidMessage(t: TFunction, body: unknown): string | null {
  if (body == null || typeof body !== 'object') return null;
  const problem = body as VerificationInvalidBody;
  if (problem.error !== 'DEPLOYMENT_VERIFICATION_INVALID') return null;
  const reason = VERIFICATION_INVALID_REASONS.find((r) => r === problem.reason);
  if (!reason) return null;
  const check = problem.checkName ?? problem.check_name ?? '—';
  return t(`deploygov.settings.verificationInvalid.${reason}`, { check });
}

/** How many samples the window can collect — the ceiling on `failure_threshold` (#1024). */
export function maxSamplesInWindow(
  windowMinutes: number | null | undefined,
  intervalMinutes: number | null | undefined,
): number | null {
  if (windowMinutes == null || intervalMinutes == null || intervalMinutes <= 0) return null;
  return Math.floor(Math.round(windowMinutes * 60) / Math.round(intervalMinutes * 60));
}

export function isDuplicateCheckName(
  checks: readonly (VerificationCheckFormValues | undefined)[] | undefined,
  index: number,
  name: string | null | undefined,
): boolean {
  const normalized = (name ?? '').trim();
  if (normalized === '') return false;
  return (checks ?? []).some(
    (check, i) => i !== index && (check?.name ?? '').trim() === normalized,
  );
}

/** "Verification: n checks" in the environments table; null when off. */
export function verificationCheckCount(config: DeploymentVerificationConfig | null | undefined) {
  return config ? config.checks.length : null;
}
