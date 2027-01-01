import axios, { AxiosError } from 'axios';
import i18n from '../i18n';
import type {
  ApiLimitKind,
  ApiQuotaExceededBody,
  ConnectionFailureReason,
  ConnectionTestFailure,
  Datasource,
  DatasourceAccessCapability,
  DatasourceAccessDenial,
  DatasourceAccessDenialReason,
} from '@/types/api';
import { CONNECTION_FAILURE_REASONS } from './enumLabels';

interface ProblemDetail {
  title?: string;
  detail?: string;
  error?: string;
  reason?: string;
  dbType?: string;
  traceId?: string;
  driverClass?: string;
  expectedSha256?: string;
  actualSha256?: string;
  maxBytes?: number;
  referencedBy?: string[];
  existingDriverId?: string;
  missing_tables?: string[];
  /** SERVICE_ACCOUNT_BOOTSTRAP_MANAGED — the declared field that cannot change from the UI. */
  field?: string;
  /** SERVICE_ACCOUNT_UNKNOWN_MCP_TOOL — the offending tool name. */
  tool?: string;
}

export function apiErrorTraceId(err: unknown): string | undefined {
  if (axios.isAxiosError(err)) {
    return (err as AxiosError<ProblemDetail>).response?.data?.traceId;
  }
  return undefined;
}

/**
 * Shared generic extractor for call sites that have no dedicated domain handler.
 * Prefers the backend-localized, occurrence-specific `detail` over the `title`
 * (which is only the HTTP reason phrase, e.g. "Forbidden"), then the axios/Error
 * message, and finally the caller's generic fallback. Use this — routed through
 * `showApiError` — instead of a static toast that discards `err`.
 */
export function apiErrorMessage(err: unknown, fallback: () => string): string {
  if (axios.isAxiosError(err)) {
    const body = (err as AxiosError<ProblemDetail>).response?.data;
    if (body?.detail) return body.detail;
    if (body?.title) return body.title;
    if (err.message) return err.message;
  }
  if (err instanceof Error && err.message) return err.message;
  return fallback();
}

/**
 * The 429 a connector rate limit returns on execute (#972) — the request is queued for retry,
 * not failed. Returns the ProblemDetail body for that code, otherwise null.
 */
export function apiQuotaExceededBody(err: unknown): ApiQuotaExceededBody | null {
  if (!axios.isAxiosError(err)) return null;
  const body = (err as AxiosError<Partial<ApiQuotaExceededBody>>).response?.data;
  if (body?.error !== 'API_CONNECTOR_QUOTA_EXCEEDED') return null;
  return body as ApiQuotaExceededBody;
}

const DENIAL_CAPABILITIES: readonly DatasourceAccessCapability[] = ['READ', 'WRITE', 'DDL'];
const DENIAL_REASONS: readonly DatasourceAccessDenialReason[] = [
  'NO_ACTIVE_GRANT',
  'GRANT_EXPIRED',
  'MISSING_CAPABILITY',
  'TABLE_NOT_ALLOWED',
  'TABLE_DENIED',
  'COLUMN_DENIED',
  'SHAPE_DENIED',
];

/**
 * The 403 a query submission returns when the caller's permission does not cover the statement
 * (#1447). Returns the ProblemDetail body for that code, otherwise null. `requestable` is the
 * server's verdict on whether an access request could cure it — never infer it client-side.
 */
export function datasourceAccessDenial(err: unknown): DatasourceAccessDenial | null {
  if (!axios.isAxiosError(err)) return null;
  const body = (err as AxiosError<Partial<DatasourceAccessDenial>>).response?.data;
  if (body?.error !== 'DATASOURCE_ACCESS_DENIED' || !body.datasource_id) return null;
  const capability = DENIAL_CAPABILITIES.find((c) => c === body.capability);
  if (!capability) return null;
  return {
    error: 'DATASOURCE_ACCESS_DENIED',
    detail: body.detail,
    reason: DENIAL_REASONS.find((r) => r === body.reason),
    datasource_id: body.datasource_id,
    capability,
    objects: Array.isArray(body.objects) ? body.objects.filter((o) => typeof o === 'string') : [],
    requestable: body.requestable === true,
  };
}

/** Execute-error text: the localized quota `detail` (or a queued fallback), else the generic path. */
export function apiRequestExecuteErrorMessage(err: unknown, fallback: () => string): string {
  const quota = apiQuotaExceededBody(err);
  if (quota) return quota.detail ?? i18n.t('apiGov.requests.throttledWarning');
  return apiErrorMessage(err, fallback);
}

/**
 * The warning text for a quota 429 — the server detail plus the limit that was hit — or null when
 * `err` is not one. Both execute call sites use it, so the tone and refetch stay identical.
 */
export function apiQuotaWarning(err: unknown, limitKindLabel: (kind: ApiLimitKind) => string): string | null {
  const quota = apiQuotaExceededBody(err);
  if (!quota) return null;
  const text = apiRequestExecuteErrorMessage(err, () => i18n.t('apiGov.error'));
  return quota.limitKind ? `${text} (${limitKindLabel(quota.limitKind)})` : text;
}

export function authErrorMessage(err: unknown): string {
  if (axios.isAxiosError(err)) {
    const ax = err as AxiosError<ProblemDetail>;
    const code = ax.response?.data?.error;
    if (code === 'TOTP_INVALID') return i18n.t('errors.totp_invalid');
    if (code === 'TOTP_REQUIRED') return i18n.t('errors.totp_required');
    if (code === 'SERVICE_ACCOUNT_SIGN_IN_BLOCKED') {
      return i18n.t('errors.service_account_sign_in_blocked');
    }
    if (ax.response?.status === 401) return i18n.t('errors.auth_invalid');
    const body = ax.response?.data;
    if (body?.title) return body.title;
    if (body?.detail) return body.detail;
    if (ax.message) return ax.message;
  }
  if (err instanceof Error && err.message) return err.message;
  return i18n.t('errors.auth_generic');
}

/**
 * The 422 a datasource save returns when it would send a saved secret somewhere new without
 * that secret being entered again. `namePath` is the form field to enter it in.
 */
export function datasourceSecretRequired(
  err: unknown,
): { namePath: ['password'] | ['read_replicas', number, 'password']; detail: string } | null {
  if (!axios.isAxiosError(err)) return null;
  const body = (err as AxiosError<ProblemDetail>).response?.data;
  if (body?.error !== 'DATASOURCE_SECRET_REQUIRED' || !body.field || !body.detail) return null;
  const replica = /^read_replicas\[(\d+)\]\.password$/.exec(body.field);
  if (replica) {
    return { namePath: ['read_replicas', Number(replica[1]), 'password'], detail: body.detail };
  }
  // The settings form has no API key box, so that one stays a toast.
  return body.field === 'password' ? { namePath: ['password'], detail: body.detail } : null;
}

/** The server's message when a system SMTP save needs the saved password entered again. */
export function systemSmtpSecretRequired(err: unknown): string | null {
  if (!axios.isAxiosError(err)) return null;
  const body = (err as AxiosError<ProblemDetail>).response?.data;
  return body?.error === 'SYSTEM_SMTP_SECRET_REQUIRED' && body.detail ? body.detail : null;
}

const INVITATION_EMAIL_CONFLICTS = [
  'INVITATION_EMAIL_ALREADY_MEMBER',
  'DUPLICATE_PENDING_INVITATION',
];

const conflictDetail = (err: unknown, codes: readonly string[]): string | null => {
  if (!axios.isAxiosError(err)) return null;
  const body = (err as AxiosError<ProblemDetail>).response?.data;
  return body?.error && codes.includes(body.error) && body.detail ? body.detail : null;
};

/** The server's message when an invitation is refused because of its email address (#1491). */
export const invitationEmailConflict = (err: unknown): string | null =>
  conflictDetail(err, INVITATION_EMAIL_CONFLICTS);

/** Invitations need the system SMTP server, and none is set up yet. */
export const isInviteSmtpMissing = (err: unknown): boolean =>
  axios.isAxiosError(err) &&
  (err as AxiosError<ProblemDetail>).response?.data?.error ===
    'SYSTEM_SMTP_NOT_CONFIGURED_FOR_INVITE';

/** The server's message when a SCIM-managed group cannot be a default group (#1490). */
export const groupDefaultConflict = (err: unknown): string | null =>
  conflictDetail(err, ['USER_GROUP_DEFAULT_SCIM_MANAGED']);

export function isTotpRequiredError(err: unknown): boolean {
  if (!axios.isAxiosError(err)) return false;
  const ax = err as AxiosError<ProblemDetail>;
  return ax.response?.data?.error === 'TOTP_REQUIRED';
}

export function isTotpInvalidError(err: unknown): boolean {
  if (!axios.isAxiosError(err)) return false;
  const ax = err as AxiosError<ProblemDetail>;
  return ax.response?.data?.error === 'TOTP_INVALID';
}

export function profileErrorMessage(err: unknown): string {
  if (axios.isAxiosError(err)) {
    const ax = err as AxiosError<ProblemDetail>;
    const code = ax.response?.data?.error;
    if (code === 'PASSWORD_INCORRECT') return i18n.t('errors.password_incorrect');
    if (code === 'PASSWORD_CHANGE_NOT_ALLOWED') return i18n.t('errors.password_change_not_allowed');
    if (code === 'TOTP_NOT_ENABLED') return i18n.t('errors.totp_not_enabled');
    if (code === 'TOTP_ALREADY_ENABLED') return i18n.t('errors.totp_already_enabled');
    if (code === 'TOTP_INVALID_CODE') return i18n.t('errors.totp_invalid_code');
    const body = ax.response?.data;
    if (body?.title) return body.title;
    if (body?.detail) return body.detail;
    if (ax.message) return ax.message;
  }
  if (err instanceof Error && err.message) return err.message;
  return i18n.t('errors.profile_generic');
}

export function resetPasswordErrorMessage(err: unknown): string {
  if (axios.isAxiosError(err)) {
    const ax = err as AxiosError<ProblemDetail>;
    const code = ax.response?.data?.error;
    if (code === 'PASSWORD_RESET_NOT_FOUND') return i18n.t('errors.password_reset_not_found');
    if (code === 'PASSWORD_RESET_EXPIRED') return i18n.t('errors.password_reset_expired');
    if (code === 'PASSWORD_RESET_ALREADY_USED') return i18n.t('errors.password_reset_already_used');
    if (code === 'PASSWORD_RESET_REVOKED') return i18n.t('errors.password_reset_revoked');
    const body = ax.response?.data;
    if (body?.title) return body.title;
    if (body?.detail) return body.detail;
    if (ax.message) return ax.message;
  }
  if (err instanceof Error && err.message) return err.message;
  return i18n.t('errors.password_reset_generic');
}

export function setupErrorMessage(err: unknown): string {
  if (axios.isAxiosError(err)) {
    const ax = err as AxiosError<ProblemDetail>;
    const body = ax.response?.data;
    if (body?.error === 'SETUP_ALREADY_COMPLETED') {
      return i18n.t('errors.setup_already_complete');
    }
    if (body?.error === 'EMAIL_ALREADY_EXISTS') {
      return i18n.t('errors.email_already_exists');
    }
    if (body?.title) return body.title;
    if (body?.detail) return body.detail;
    if (ax.message) return ax.message;
  }
  if (err instanceof Error && err.message) return err.message;
  return i18n.t('errors.setup_generic');
}

export function reviewErrorMessage(err: unknown): string {
  if (axios.isAxiosError(err)) {
    const ax = err as AxiosError<ProblemDetail>;
    const body = ax.response?.data;
    const code = body?.error;
    if (code === 'FORBIDDEN' && ax.response?.status === 403) {
      return i18n.t('errors.review_self_forbidden');
    }
    if (code === 'REVIEWER_NOT_ELIGIBLE') {
      return i18n.t('errors.reviewer_not_eligible');
    }
    if (code === 'QUERY_NOT_PENDING_REVIEW' || code === 'ILLEGAL_STATUS_TRANSITION') {
      return i18n.t('errors.review_query_not_pending');
    }
    if (code === 'QUERY_REQUEST_NOT_FOUND') {
      return i18n.t('errors.review_query_not_found');
    }
    if (body?.title) return body.title;
    if (body?.detail) return body.detail;
    if (ax.message) return ax.message;
  }
  if (err instanceof Error && err.message) return err.message;
  return i18n.t('errors.review_generic');
}

export function collaborationErrorMessage(err: unknown): string {
  if (axios.isAxiosError(err)) {
    const ax = err as AxiosError<ProblemDetail>;
    const body = ax.response?.data;
    const code = body?.error;
    if (code === 'COLLABORATION_FORBIDDEN') {
      return i18n.t('errors.collaboration_forbidden');
    }
    if (code === 'QUERY_COMMENT_NOT_FOUND') {
      return i18n.t('errors.comment_not_found');
    }
    if (body?.title) return body.title;
    if (body?.detail) return body.detail;
    if (ax.message) return ax.message;
  }
  if (err instanceof Error && err.message) return err.message;
  return i18n.t('errors.collaboration_generic');
}

export function adminErrorMessage(err: unknown): string {
  if (axios.isAxiosError(err)) {
    const ax = err as AxiosError<ProblemDetail>;
    const body = ax.response?.data;
    const code = body?.error;
    if (code === 'EMAIL_ALREADY_EXISTS') return i18n.t('errors.email_already_exists');
    if (code === 'USER_NOT_FOUND') return i18n.t('errors.user_not_found');
    if (code === 'ILLEGAL_USER_OPERATION') return i18n.t('errors.illegal_user_operation_admin');
    // Localised server-side and names the Service accounts page (#1130).
    if (code === 'USER_IS_SERVICE_ACCOUNT' && body?.detail) return body.detail;
    if (code === 'AI_CONFIG_NAME_ALREADY_EXISTS') {
      return i18n.t('errors.ai_config_name_already_exists');
    }
    if (code === 'AI_CONFIG_IN_USE') return i18n.t('errors.ai_config_in_use');
    if (code === 'NOTIFICATION_CHANNEL_CONFIG_INVALID') {
      return i18n.t('errors.notification_channel_config_invalid');
    }
    if (code === 'NOTIFICATION_CHANNEL_NOT_FOUND') {
      return i18n.t('errors.notification_channel_not_found');
    }
    if (code === 'NOTIFICATION_DELIVERY_FAILED') {
      return i18n.t('errors.notification_delivery_failed');
    }
    if (code === 'BAD_AUDIT_QUERY') return i18n.t('errors.bad_audit_query');
    if (code === 'INVALID_ERASURE_CONFIG') {
      // The backend localises a reason-specific detail; prefer it over the generic
      // ProblemDetail title ("Unprocessable Content").
      if (body?.detail) return body.detail;
      return i18n.t('errors.invalid_erasure_config');
    }
    // "The address changed, enter the saved secret again": the server says which secret and why,
    // where the ProblemDetail title is only "Unprocessable Content".
    if (code?.endsWith('_SECRET_REQUIRED') && body?.detail) return body.detail;
    if (body?.title) return body.title;
    if (body?.detail) return body.detail;
    if (ax.message) return ax.message;
  }
  if (err instanceof Error && err.message) return err.message;
  return i18n.t('errors.admin_generic');
}

// External audit sinks (#628). Config/test failures carry a backend-localized,
// occurrence-specific `detail` — prefer it over the static fallback.
export function auditSinkErrorMessage(err: unknown): string {
  if (axios.isAxiosError(err)) {
    const ax = err as AxiosError<ProblemDetail>;
    const body = ax.response?.data;
    const code = body?.error;
    if (code === 'AUDIT_SINK_NAME_EXISTS') {
      return i18n.t('errors.audit_sink_name_exists');
    }
    if (code === 'AUDIT_SINK_NOT_FOUND') {
      return i18n.t('errors.audit_sink_not_found');
    }
    if (code === 'AUDIT_SINK_CONFIG_INVALID') {
      if (body?.detail) return body.detail;
      return i18n.t('errors.audit_sink_config_invalid');
    }
    if (code === 'AUDIT_SINK_TEST_FAILED') {
      if (body?.detail) return body.detail;
      return i18n.t('errors.audit_sink_test_failed');
    }
    if (body?.detail) return body.detail;
    if (body?.title) return body.title;
    if (ax.message) return ax.message;
  }
  if (err instanceof Error && err.message) return err.message;
  return i18n.t('errors.audit_sink_generic');
}

export function datasourceGrantErrorMessage(err: unknown): string {
  if (axios.isAxiosError(err)) {
    const ax = err as AxiosError<ProblemDetail>;
    const body = ax.response?.data;
    const code = body?.error;
    if (code === 'DATASOURCE_PERMISSION_ALREADY_EXISTS') {
      return i18n.t('errors.datasource_permission_already_exists');
    }
    if (code === 'ILLEGAL_DATASOURCE_PERMISSION') {
      return i18n.t('errors.illegal_datasource_permission');
    }
    // The server's localized detail names the engine (#935); the title is a bare "422".
    if (code === 'DENIED_COLUMNS_NOT_SUPPORTED' && body?.detail) return body.detail;
    if (code === 'DENIED_SHAPES_NOT_SUPPORTED' && body?.detail) return body.detail;
    if (code === 'BYTES_SCANNED_CAP_NOT_SUPPORTED' && body?.detail) return body.detail;
    if (body?.title) return body.title;
    if (body?.detail) return body.detail;
    if (ax.message) return ax.message;
  }
  if (err instanceof Error && err.message) return err.message;
  return i18n.t('errors.datasource_grant_generic');
}

export function datasourceCreateErrorMessage(err: unknown): string | null {
  if (axios.isAxiosError(err)) {
    const ax = err as AxiosError<ProblemDetail>;
    const body = ax.response?.data;
    if (body?.error === 'DATASOURCE_NAME_ALREADY_EXISTS') {
      return i18n.t('errors.datasource_name_already_exists');
    }
    if (body?.error === 'DATASOURCE_DRIVER_UNAVAILABLE') {
      const dbType = body.dbType ?? '';
      switch (body.reason) {
        case 'OFFLINE_CACHE_MISS':
          return i18n.t('errors.driver_unavailable.offline_cache_miss', {
            dbType,
            detail: body.detail ?? '',
          });
        case 'CACHE_NOT_WRITABLE':
          return i18n.t('errors.driver_unavailable.cache_not_writable', {
            dbType,
            detail: body.detail ?? '',
          });
        case 'DOWNLOAD_FAILED':
          return i18n.t('errors.driver_unavailable.download_failed', {
            dbType,
            detail: body.detail ?? '',
          });
        case 'CHECKSUM_MISMATCH':
          return i18n.t('errors.driver_unavailable.checksum_mismatch', {
            dbType,
            detail: body.detail ?? '',
          });
        default:
          return i18n.t('errors.driver_unavailable.unavailable', {
            dbType,
            detail: body.detail ?? '',
          });
      }
    }
    if (body?.detail) return body.detail;
    if (body?.title) return body.title;
    if (ax.message) return ax.message;
  }
  if (err instanceof Error && err.message) return err.message;
  return null;
}

function isConnectionFailureReason(value: string | undefined): value is ConnectionFailureReason {
  return CONNECTION_FAILURE_REASONS.some((reason) => reason === value);
}

/** Turns the error of a datasource or replica connection test into what the UI shows for it. */
export function connectionTestFailure(
  err: unknown,
  datasource?: Pick<Datasource, 'custom_driver_id'> | null,
): ConnectionTestFailure {
  const body = axios.isAxiosError<ProblemDetail>(err) ? err.response?.data : undefined;
  const traceId = apiErrorTraceId(err) ?? null;
  // Not apiErrorMessage: without a server sentence it would show axios's own English text.
  const detail =
    body?.detail || body?.title || i18n.t('datasources.create.test_failure_unknown');
  if (body?.error === 'DATASOURCE_CONNECTION_TEST_FAILED') {
    return {
      kind: 'CONNECTION',
      reason: isConnectionFailureReason(body.reason) ? body.reason : 'UNKNOWN',
      detail,
      traceId,
    };
  }
  if (body?.error === 'DATASOURCE_DRIVER_UNAVAILABLE') {
    // An uploaded driver has no connector or download: only the server's sentence applies.
    if (datasource?.custom_driver_id) {
      return { kind: 'UPLOADED_DRIVER', reason: null, detail, traceId };
    }
    return {
      kind: 'DRIVER',
      reason: null,
      detail: datasourceCreateErrorMessage(err) ?? detail,
      traceId,
    };
  }
  return { kind: 'OTHER', reason: null, detail, traceId };
}

export function customDriverErrorMessage(err: unknown): string {
  if (axios.isAxiosError(err)) {
    const ax = err as AxiosError<ProblemDetail>;
    const body = ax.response?.data;
    const code = body?.error;
    if (code === 'CUSTOM_DRIVER_DUPLICATE') {
      return i18n.t('errors.custom_driver_duplicate');
    }
    if (code === 'CUSTOM_DRIVER_IN_USE') {
      const count = body?.referencedBy?.length ?? 0;
      return i18n.t('errors.custom_driver_in_use', { count });
    }
    if (code === 'CUSTOM_DRIVER_CHECKSUM_MISMATCH') {
      return i18n.t('errors.custom_driver_checksum_mismatch');
    }
    if (code === 'CUSTOM_DRIVER_INVALID_JAR') {
      return i18n.t('errors.custom_driver_invalid_jar', {
        driverClass: body?.driverClass ?? '',
      });
    }
    if (code === 'CUSTOM_DRIVER_TOO_LARGE') {
      return i18n.t('errors.custom_driver_too_large', {
        maxMb: body?.maxBytes ? Math.round(body.maxBytes / 1024 / 1024) : 50,
      });
    }
    if (code === 'CUSTOM_DRIVER_NOT_FOUND') {
      return i18n.t('errors.custom_driver_not_found');
    }
    if (code === 'VALIDATION_ERROR') {
      return i18n.t('errors.custom_driver_validation');
    }
    if (body?.title) return body.title;
    if (body?.detail) return body.detail;
    if (ax.message) return ax.message;
  }
  if (err instanceof Error && err.message) return err.message;
  return i18n.t('errors.custom_driver_generic');
}

export function connectorErrorMessage(err: unknown): string {
  if (axios.isAxiosError(err)) {
    const ax = err as AxiosError<ProblemDetail>;
    const body = ax.response?.data;
    const code = body?.error;
    if (code === 'CONNECTOR_NOT_FOUND') {
      return i18n.t('errors.connector_not_found');
    }
    if (code === 'DATASOURCE_DRIVER_UNAVAILABLE') {
      return body?.detail ?? i18n.t('errors.connector_install_failed');
    }
    if (body?.title) return body.title;
    if (body?.detail) return body.detail;
    if (ax.message) return ax.message;
  }
  if (err instanceof Error && err.message) return err.message;
  return i18n.t('errors.connector_generic');
}

export function queryCancelErrorMessage(err: unknown): string {
  if (axios.isAxiosError(err)) {
    const ax = err as AxiosError<ProblemDetail>;
    const body = ax.response?.data;
    const code = body?.error;
    if (code === 'QUERY_NOT_CANCELLABLE') {
      return i18n.t('errors.query_not_cancellable');
    }
    if (body?.title) return body.title;
    if (body?.detail) return body.detail;
    if (ax.message) return ax.message;
  }
  if (err instanceof Error && err.message) return err.message;
  return i18n.t('errors.query_cancel_generic');
}

export function queryReplayErrorMessage(err: unknown): string {
  if (axios.isAxiosError(err)) {
    const ax = err as AxiosError<ProblemDetail>;
    const body = ax.response?.data;
    const code = body?.error;
    if (code === 'QUERY_SNAPSHOT_NOT_FOUND') {
      return i18n.t('errors.query_snapshot_not_found');
    }
    if (code === 'REPLAY_SCHEMA_INCOMPATIBLE') {
      const missing = body?.missing_tables;
      if (missing && missing.length > 0) {
        return i18n.t('errors.replay_schema_incompatible_tables', {
          tables: missing.join(', '),
        });
      }
      if (body?.detail) return body.detail;
      return i18n.t('errors.replay_schema_incompatible');
    }
    if (body?.title) return body.title;
    if (body?.detail) return body.detail;
    if (ax.message) return ax.message;
  }
  if (err instanceof Error && err.message) return err.message;
  return i18n.t('errors.query_replay_generic');
}

export function apiReplayErrorMessage(err: unknown): string {
  if (axios.isAxiosError(err)) {
    const ax = err as AxiosError<ProblemDetail>;
    const body = ax.response?.data;
    const code = body?.error;
    if (code === 'API_REPLAY_OPERATION_UNAVAILABLE') {
      return i18n.t('errors.api_replay_operation_unavailable');
    }
    if (code === 'API_REQUEST_INVALID_STATE') return i18n.t('errors.api_replay_invalid_state');
    if (code === 'API_REQUEST_PERMISSION_DENIED') {
      return i18n.t('errors.api_replay_permission_denied');
    }
    if (body?.detail) return body.detail;
    if (body?.title) return body.title;
    if (ax.message) return ax.message;
  }
  if (err instanceof Error && err.message) return err.message;
  return i18n.t('errors.api_replay_generic');
}

export function textToSqlErrorMessage(err: unknown): string {
  if (axios.isAxiosError(err)) {
    const ax = err as AxiosError<ProblemDetail>;
    const body = ax.response?.data;
    // The backend surfaces the specific parse/validation cause as `reason` on a 422
    // AI_RESPONSE_INVALID — show it so the user can tell what was wrong with the draft.
    if (body?.error === 'AI_RESPONSE_INVALID' && body?.reason) {
      return i18n.t('editor.text_to_sql.error_with_reason', { reason: body.reason });
    }
    // TEXT_TO_SQL_DISABLED / TEXT_TO_SQL_NOT_CONFIGURED / AI_PROVIDER_UNAVAILABLE already carry a
    // localized `detail` from the backend.
    if (body?.detail) return body.detail;
    if (body?.title) return body.title;
    if (ax.message) return ax.message;
  }
  if (err instanceof Error && err.message) return err.message;
  return i18n.t('editor.text_to_sql.error');
}

export function reviewPlanErrorMessage(err: unknown): string {
  if (axios.isAxiosError(err)) {
    const ax = err as AxiosError<ProblemDetail>;
    const body = ax.response?.data;
    const code = body?.error;
    if (code === 'REVIEW_PLAN_IN_USE') {
      return i18n.t('errors.review_plan_in_use');
    }
    if (code === 'REVIEW_PLAN_NOT_FOUND') {
      return i18n.t('errors.review_plan_not_found');
    }
    if (code === 'REVIEW_PLAN_NAME_ALREADY_EXISTS') {
      return i18n.t('errors.review_plan_name_already_exists');
    }
    if (code === 'ILLEGAL_REVIEW_PLAN') {
      return i18n.t('errors.illegal_review_plan');
    }
    if (body?.title) return body.title;
    if (body?.detail) return body.detail;
    if (ax.message) return ax.message;
  }
  if (err instanceof Error && err.message) return err.message;
  return i18n.t('errors.review_plan_generic');
}

export function organizationErrorMessage(err: unknown): string {
  if (axios.isAxiosError(err)) {
    const ax = err as AxiosError<ProblemDetail>;
    const body = ax.response?.data;
    const code = body?.error;
    if (code === 'ORGANIZATION_NOT_FOUND') {
      return i18n.t('errors.organization_not_found');
    }
    if (code === 'QUOTA_EXCEEDED') {
      // The backend already localises the quota detail with the limit interpolated.
      if (body?.detail) return body.detail;
      return i18n.t('errors.quota_exceeded');
    }
    if (body?.title) return body.title;
    if (body?.detail) return body.detail;
    if (ax.message) return ax.message;
  }
  if (err instanceof Error && err.message) return err.message;
  return i18n.t('errors.organization_generic');
}

// Custom roles admin errors (AF-522).
export function rolesErrorMessage(err: unknown): string {
  if (axios.isAxiosError(err)) {
    const ax = err as AxiosError<ProblemDetail>;
    const body = ax.response?.data;
    const code = body?.error;
    if (code === 'ROLE_IN_USE') {
      return i18n.t('errors.role_in_use');
    }
    if (code === 'ROLE_SYSTEM_IMMUTABLE') {
      return i18n.t('errors.role_system_immutable');
    }
    if (code === 'ROLE_NAME_ALREADY_EXISTS') {
      return i18n.t('errors.role_name_already_exists');
    }
    if (code === 'ROLE_NOT_FOUND') {
      return i18n.t('errors.role_not_found');
    }
    if (body?.detail) return body.detail;
    if (body?.title) return body.title;
    if (ax.message) return ax.message;
  }
  if (err instanceof Error && err.message) return err.message;
  return i18n.t('errors.roles_generic');
}

const SERVICE_ACCOUNT_ERROR_KEYS: Record<string, string> = {
  SERVICE_ACCOUNT_NOT_FOUND: 'errors.service_account_not_found',
  SERVICE_ACCOUNT_KEY_NOT_FOUND: 'errors.service_account_key_not_found',
  SERVICE_ACCOUNT_KEY_BOOTSTRAP_DECLARED: 'errors.service_account_key_bootstrap_declared',
  SERVICE_ACCOUNT_KEY_REVOKED: 'errors.service_account_key_revoked',
  SERVICE_ACCOUNT_KEY_NAME_CONFLICT: 'errors.service_account_key_name_conflict',
  SERVICE_ACCOUNT_OWNER_INVALID: 'errors.service_account_owner_invalid',
  SERVICE_ACCOUNT_DELEGATION_NOT_FOUND: 'errors.service_account_delegation_not_found',
  SERVICE_ACCOUNT_DELEGATION_EXISTS: 'errors.service_account_delegation_exists',
  SERVICE_ACCOUNT_DELEGATION_PRINCIPAL_INVALID: 'errors.service_account_delegation_principal_invalid',
  SERVICE_ACCOUNT_DELEGATION_INVALID: 'errors.service_account_delegation_invalid',
  EMAIL_ALREADY_EXISTS: 'errors.service_account_email_exists',
};

/** Service-account admin errors (#871–#875) — the `field` / `tool` properties ride into the copy. */
export function serviceAccountErrorMessage(err: unknown): string {
  if (axios.isAxiosError(err)) {
    const ax = err as AxiosError<ProblemDetail>;
    const body = ax.response?.data;
    const code = body?.error;
    if (code === 'SERVICE_ACCOUNT_BOOTSTRAP_MANAGED') {
      return i18n.t('errors.service_account_bootstrap_managed', { field: body?.field ?? '' });
    }
    if (code === 'SERVICE_ACCOUNT_UNKNOWN_MCP_TOOL') {
      return i18n.t('errors.service_account_unknown_mcp_tool', { tool: body?.tool ?? '' });
    }
    const key = code ? SERVICE_ACCOUNT_ERROR_KEYS[code] : undefined;
    if (key) return i18n.t(key);
    if (body?.detail) return body.detail;
    if (body?.title) return body.title;
    if (ax.message) return ax.message;
  }
  if (err instanceof Error && err.message) return err.message;
  return i18n.t('errors.service_account_generic');
}

export function routingPolicyErrorMessage(err: unknown): string {
  if (axios.isAxiosError(err)) {
    const ax = err as AxiosError<ProblemDetail>;
    const body = ax.response?.data;
    const code = body?.error;
    if (code === 'ROUTING_POLICY_NOT_FOUND') {
      return i18n.t('errors.routing_policy_not_found');
    }
    if (code === 'ROUTING_POLICY_PRIORITY_CONFLICT') {
      return i18n.t('errors.routing_policy_priority_conflict');
    }
    if (code === 'ROUTING_POLICY_INVALID') {
      if (body?.detail) return body.detail;
      return i18n.t('errors.routing_policy_invalid');
    }
    if (body?.title) return body.title;
    if (body?.detail) return body.detail;
    if (ax.message) return ax.message;
  }
  if (err instanceof Error && err.message) return err.message;
  return i18n.t('errors.routing_policy_generic');
}

/**
 * Whether the response is the proxy's 422 `INVALID_SQL` — the SQL did not parse. For the editor's
 * live lint (#865) that is an expected state mid-keystroke, rendered as a quiet hint, never a toast.
 */
export function isInvalidSqlError(err: unknown): boolean {
  if (!axios.isAxiosError(err)) return false;
  const ax = err as AxiosError<ProblemDetail>;
  return ax.response?.status === 422 && ax.response.data?.error === 'INVALID_SQL';
}

export function sqlReviewRulesetErrorMessage(err: unknown): string {
  if (axios.isAxiosError(err)) {
    const ax = err as AxiosError<ProblemDetail>;
    const body = ax.response?.data;
    const code = body?.error;
    if (code === 'SQL_REVIEW_RULESET_NOT_FOUND') {
      return i18n.t('errors.sql_review_ruleset_not_found');
    }
    if (code === 'SQL_REVIEW_RULESET_ENVIRONMENT_CONFLICT') {
      return i18n.t('errors.sql_review_ruleset_environment_conflict');
    }
    if (code === 'SQL_REVIEW_RULESET_DEFAULT_CONFLICT') {
      return i18n.t('errors.sql_review_ruleset_default_conflict');
    }
    if (code === 'SQL_REVIEW_RULESET_INVALID') {
      // The detail names the offending rule / value, localized by the backend.
      if (body?.detail) return body.detail;
      return i18n.t('errors.sql_review_ruleset_invalid');
    }
    if (body?.detail) return body.detail;
    if (body?.title) return body.title;
    if (ax.message) return ax.message;
  }
  if (err instanceof Error && err.message) return err.message;
  return i18n.t('errors.sql_review_ruleset_generic');
}

/** Custom SQL review rules (#1010): CRUD and the draft test endpoint. */
export function sqlReviewRuleErrorMessage(err: unknown): string {
  if (axios.isAxiosError(err)) {
    const ax = err as AxiosError<ProblemDetail>;
    const body = ax.response?.data;
    const code = body?.error;
    if (code === 'SQL_REVIEW_RULE_NOT_FOUND') {
      return i18n.t('errors.sql_review_rule_not_found');
    }
    if (code === 'SQL_REVIEW_RULE_CONFLICT') {
      return body?.detail || i18n.t('errors.sql_review_rule_conflict');
    }
    if (code === 'SQL_REVIEW_RULE_INVALID') {
      // The detail names the offending criterion / limit, localized by the backend.
      return body?.detail || i18n.t('errors.sql_review_rule_invalid');
    }
    if (code === 'INVALID_SQL') {
      return body?.detail || i18n.t('errors.sql_review_rule_invalid_sql');
    }
    if (body?.detail) return body.detail;
    if (body?.title) return body.title;
    if (ax.message) return ax.message;
  }
  if (err instanceof Error && err.message) return err.message;
  return i18n.t('errors.sql_review_rule_generic');
}

// Dashboard self-service errors (AF-498): suggestion dismissal + own-anomaly acknowledge/dismiss.
// Anomaly transition/not-found details come straight from the backend's localized ProblemDetail.
export function dashboardErrorMessage(err: unknown): string {
  if (axios.isAxiosError(err)) {
    const ax = err as AxiosError<ProblemDetail>;
    const body = ax.response?.data;
    if (body?.error === 'DASHBOARD_SUGGESTION_NOT_FOUND') {
      return i18n.t('errors.dashboard_suggestion_not_found');
    }
    if (body?.detail) return body.detail;
    if (body?.title) return body.title;
    if (ax.message) return ax.message;
  }
  if (err instanceof Error && err.message) return err.message;
  return i18n.t('errors.dashboard_generic');
}

export function decisionHookErrorMessage(err: unknown): string {
  if (axios.isAxiosError(err)) {
    const ax = err as AxiosError<ProblemDetail>;
    const body = ax.response?.data;
    const code = body?.error;
    if (code === 'DECISION_HOOK_NOT_FOUND') {
      return i18n.t('errors.decision_hook_not_found');
    }
    if (code === 'DECISION_HOOK_SCOPE_CONFLICT') {
      // The detail says whether the default or a datasource is taken, localized by the backend.
      if (body?.detail) return body.detail;
      return i18n.t('errors.decision_hook_scope_conflict');
    }
    if (code === 'DECISION_HOOK_INVALID') {
      if (body?.detail) return body.detail;
      return i18n.t('errors.decision_hook_invalid');
    }
    if (body?.detail) return body.detail;
    if (body?.title) return body.title;
    if (ax.message) return ax.message;
  }
  if (err instanceof Error && err.message) return err.message;
  return i18n.t('errors.decision_hook_generic');
}
