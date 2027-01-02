import { AxiosError, type AxiosResponse } from 'axios';
import { describe, expect, it } from 'vitest';
import i18n from '@/i18n';
import { networkError, problemError } from '@/mocks/problemError';
import * as apiErrors from '../apiErrors';

const { apiRetryAfterSeconds, isNetworkError } = apiErrors;

type Handler = (err: unknown) => string | null;

// Every exported handler with its own generic text; null where the caller supplies it.
const HANDLERS: [name: string, handler: Handler, generic: string | null][] = [
  ['apiErrorMessage', (e) => apiErrors.apiErrorMessage(e, () => 'generic'), 'generic'],
  ['authErrorMessage', apiErrors.authErrorMessage, 'errors.auth_generic'],
  ['profileErrorMessage', apiErrors.profileErrorMessage, 'errors.profile_generic'],
  ['resetPasswordErrorMessage', apiErrors.resetPasswordErrorMessage, 'errors.password_reset_generic'],
  ['setupErrorMessage', apiErrors.setupErrorMessage, 'errors.setup_generic'],
  ['reviewErrorMessage', apiErrors.reviewErrorMessage, 'errors.review_generic'],
  ['collaborationErrorMessage', apiErrors.collaborationErrorMessage, 'errors.collaboration_generic'],
  ['adminErrorMessage', apiErrors.adminErrorMessage, 'errors.admin_generic'],
  ['auditSinkErrorMessage', apiErrors.auditSinkErrorMessage, 'errors.audit_sink_generic'],
  ['datasourceGrantErrorMessage', apiErrors.datasourceGrantErrorMessage, 'errors.datasource_grant_generic'],
  ['datasourceCreateErrorMessage', apiErrors.datasourceCreateErrorMessage, null],
  ['customDriverErrorMessage', apiErrors.customDriverErrorMessage, 'errors.custom_driver_generic'],
  ['connectorErrorMessage', apiErrors.connectorErrorMessage, 'errors.connector_generic'],
  ['queryCancelErrorMessage', apiErrors.queryCancelErrorMessage, 'errors.query_cancel_generic'],
  ['queryReplayErrorMessage', apiErrors.queryReplayErrorMessage, 'errors.query_replay_generic'],
  ['apiReplayErrorMessage', apiErrors.apiReplayErrorMessage, 'errors.api_replay_generic'],
  ['textToSqlErrorMessage', apiErrors.textToSqlErrorMessage, 'editor.text_to_sql.error'],
  ['reviewPlanErrorMessage', apiErrors.reviewPlanErrorMessage, 'errors.review_plan_generic'],
  ['organizationErrorMessage', apiErrors.organizationErrorMessage, 'errors.organization_generic'],
  ['rolesErrorMessage', apiErrors.rolesErrorMessage, 'errors.roles_generic'],
  ['serviceAccountErrorMessage', apiErrors.serviceAccountErrorMessage, 'errors.service_account_generic'],
  ['routingPolicyErrorMessage', apiErrors.routingPolicyErrorMessage, 'errors.routing_policy_generic'],
  ['sqlReviewRulesetErrorMessage', apiErrors.sqlReviewRulesetErrorMessage, 'errors.sql_review_ruleset_generic'],
  ['sqlReviewRuleErrorMessage', apiErrors.sqlReviewRuleErrorMessage, 'errors.sql_review_rule_generic'],
  ['dashboardErrorMessage', apiErrors.dashboardErrorMessage, 'errors.dashboard_generic'],
  ['decisionHookErrorMessage', apiErrors.decisionHookErrorMessage, 'errors.decision_hook_generic'],
];

const withoutDetail = (status: number, title?: string) =>
  problemError('', status, title ? { title } : {});

it('covers every handler that is exported', () => {
  const exported = Object.keys(apiErrors).filter((name) => name.endsWith('ErrorMessage'));
  // This one only adds the quota text in front of apiErrorMessage.
  const own = exported.filter((name) => name !== 'apiRequestExecuteErrorMessage');
  expect(HANDLERS.map(([name]) => name).sort()).toEqual([...own].sort());
});

describe.each(HANDLERS)('%s, for an error it has no text of its own for', (_name, handler, generic) => {
  const genericText = generic && i18n.t(generic);

  it('shows the detail of the server, never the HTTP reason phrase', () => {
    const body = { error: 'SOMETHING_NEW', title: 'Conflict' };
    expect(handler(problemError('The plan is in use.', 409, body))).toBe('The plan is in use.');
    expect(handler(problemError('Pool is full.', 503, body))).toBe('Pool is full.');
  });

  it('says that the server cannot be reached when no answer came', () => {
    expect(handler(networkError())).toBe(i18n.t('errors.server_unreachable'));
    expect(handler(new AxiosError('timeout of 5000ms exceeded', 'ECONNABORTED'))).toBe(
      i18n.t('errors.server_unreachable'),
    );
  });

  it('blames the server for a 5xx without a detail', () => {
    expect(handler(withoutDetail(502, 'Bad Gateway'))).toBe(i18n.t('errors.server_unavailable'));
  });

  it('never shows the message of the error itself', () => {
    expect(handler(new Error('boom'))).toBe(genericText);
    expect(handler(withoutDetail(400))).toBe(genericText);
    expect(handler(withoutDetail(400, 'Bad Request'))).toBe('Bad Request');
  });
});

describe('isNetworkError', () => {
  it('is true only for a request without an answer', () => {
    expect(isNetworkError(networkError())).toBe(true);
    expect(isNetworkError(problemError('No', 500))).toBe(false);
    expect(isNetworkError(new Error('Network Error'))).toBe(false);
  });
});

describe('apiRetryAfterSeconds', () => {
  const limited = (data: unknown, headers: Record<string, string> = {}, status = 429) =>
    new AxiosError('x', undefined, undefined, undefined, {
      status,
      data,
      headers,
    } as unknown as AxiosResponse);

  it('reads the body first, then the header', () => {
    expect(apiRetryAfterSeconds(limited({ retryAfterSeconds: 12 }, { 'retry-after': '40' }))).toBe(12);
    expect(apiRetryAfterSeconds(limited({}, { 'retry-after': '40' }))).toBe(40);
    expect(apiRetryAfterSeconds(limited({ retryAfterSeconds: 0.2 }))).toBe(1);
  });

  it('is null without a usable wait', () => {
    expect(apiRetryAfterSeconds(limited({}))).toBeNull();
    expect(apiRetryAfterSeconds(limited({ retryAfterSeconds: 0 }))).toBeNull();
    expect(apiRetryAfterSeconds(limited({}, { 'retry-after': 'Wed, 21 Oct 2026 07:28:00 GMT' }))).toBeNull();
    expect(apiRetryAfterSeconds(limited({ retryAfterSeconds: 12 }, {}, 503))).toBeNull();
    expect(apiRetryAfterSeconds(new Error('x'))).toBeNull();
  });
});
