import { describe, expect, it } from 'vitest';
import { AxiosError, type AxiosResponse } from 'axios';
import {
  adminErrorMessage,
  apiErrorMessage,
  apiErrorTraceId,
  authErrorMessage,
  collaborationErrorMessage,
  connectionTestFailure,
  connectorErrorMessage,
  customDriverErrorMessage,
  datasourceCreateErrorMessage,
  datasourceGrantErrorMessage,
  isInvalidSqlError,
  isTotpInvalidError,
  isTotpRequiredError,
  profileErrorMessage,
  resetPasswordErrorMessage,
  reviewErrorMessage,
  queryCancelErrorMessage,
  reviewPlanErrorMessage,
  organizationErrorMessage,
  setupErrorMessage,
  sqlReviewRuleErrorMessage,
  sqlReviewRulesetErrorMessage,
  textToSqlErrorMessage,
} from '../apiErrors';

const buildAxiosError = (status: number, data: unknown): AxiosError => {
  const response = {
    data,
    status,
    statusText: '',
    headers: {},
    config: {} as never,
  } as AxiosResponse;
  const err = new AxiosError('Request failed', undefined, undefined, undefined, response);
  return err;
};

describe('collaborationErrorMessage', () => {
  it('maps COLLABORATION_FORBIDDEN to the forbidden message', () => {
    expect(collaborationErrorMessage(buildAxiosError(403, { error: 'COLLABORATION_FORBIDDEN' })))
      .toBe("You can't collaborate on this query.");
  });

  it('maps QUERY_COMMENT_NOT_FOUND to the not-found message', () => {
    expect(collaborationErrorMessage(buildAxiosError(404, { error: 'QUERY_COMMENT_NOT_FOUND' })))
      .toBe('Comment not found.');
  });

  it('falls back to the problem title when present', () => {
    expect(collaborationErrorMessage(buildAxiosError(400, { title: 'Bad input' })))
      .toBe('Bad input');
  });

  it('returns the generic message for a non-axios error without a message', () => {
    expect(collaborationErrorMessage(new Error(''))).toBe('Something went wrong with the comment.');
  });

  it('uses an Error message when available', () => {
    expect(collaborationErrorMessage(new Error('boom'))).toBe('boom');
  });
});

describe('textToSqlErrorMessage', () => {
  it('surfaces the specific reason on a 422 AI_RESPONSE_INVALID', () => {
    const msg = textToSqlErrorMessage(
      buildAxiosError(422, {
        error: 'AI_RESPONSE_INVALID',
        reason: "Generated query did not parse for MONGODB: unsupported operation 'mapReduce'",
      }),
    );
    expect(msg).toContain("unsupported operation 'mapReduce'");
    expect(msg).toMatch(/could not generate a query/i);
  });

  it('falls back to the localized backend detail when there is no reason', () => {
    expect(
      textToSqlErrorMessage(
        buildAxiosError(409, {
          error: 'TEXT_TO_SQL_DISABLED',
          detail: 'Text-to-SQL generation is disabled for this datasource',
        }),
      ),
    ).toBe('Text-to-SQL generation is disabled for this datasource');
  });

  it('uses the generic message for a non-axios error without a message', () => {
    expect(textToSqlErrorMessage(new Error(''))).toMatch(/could not generate a query/i);
  });

  it('uses an Error message when available', () => {
    expect(textToSqlErrorMessage(new Error('boom'))).toBe('boom');
  });
});

describe('authErrorMessage', () => {
  it('returns the canonical message on 401', () => {
    expect(authErrorMessage(buildAxiosError(401, { title: 'whatever' })))
      .toBe('Invalid email or password.');
  });

  it('maps SERVICE_ACCOUNT_SIGN_IN_BLOCKED ahead of the generic 401 message', () => {
    expect(authErrorMessage(buildAxiosError(401, { error: 'SERVICE_ACCOUNT_SIGN_IN_BLOCKED' })))
      .toBe('Service accounts authenticate with API keys only and cannot sign in interactively.');
  });

  it('uses ProblemDetail.title when present and not 401', () => {
    expect(authErrorMessage(buildAxiosError(500, { title: 'Server exploded' })))
      .toBe('Server exploded');
  });

  it('falls back to detail when title is missing', () => {
    expect(authErrorMessage(buildAxiosError(500, { detail: 'Boom' })))
      .toBe('Boom');
  });

  it('falls back to the axios error message', () => {
    const err = new AxiosError('Network Error');
    expect(authErrorMessage(err)).toBe('Network Error');
  });

  it('handles non-axios errors', () => {
    expect(authErrorMessage(new Error('boom'))).toBe('boom');
  });

  it('returns a generic fallback for unknown values', () => {
    expect(authErrorMessage(undefined)).toBe('Sign in failed. Please try again.');
    expect(authErrorMessage('weird')).toBe('Sign in failed. Please try again.');
  });
});

describe('setupErrorMessage', () => {
  it('maps SETUP_ALREADY_COMPLETED to a friendly hint', () => {
    expect(setupErrorMessage(buildAxiosError(409, { error: 'SETUP_ALREADY_COMPLETED' })))
      .toBe('Setup is already complete — please sign in.');
  });

  it('maps EMAIL_ALREADY_EXISTS to a duplicate-email message', () => {
    expect(setupErrorMessage(buildAxiosError(409, { error: 'EMAIL_ALREADY_EXISTS' })))
      .toBe('A user with that email already exists.');
  });

  it('falls back to ProblemDetail.title for unknown errors', () => {
    expect(setupErrorMessage(buildAxiosError(500, { title: 'Server exploded' })))
      .toBe('Server exploded');
  });

  it('returns a generic fallback for unknown values', () => {
    expect(setupErrorMessage(undefined)).toBe('Could not complete setup. Please try again.');
  });
});

describe('reviewErrorMessage', () => {
  it('maps 403 FORBIDDEN to the self-approval message', () => {
    expect(reviewErrorMessage(buildAxiosError(403, { error: 'FORBIDDEN' })))
      .toBe('You cannot review a query you submitted yourself.');
  });

  it('maps REVIEWER_NOT_ELIGIBLE', () => {
    expect(reviewErrorMessage(buildAxiosError(403, { error: 'REVIEWER_NOT_ELIGIBLE' })))
      .toBe('You are not an approver at this stage.');
  });

  it('maps QUERY_NOT_PENDING_REVIEW', () => {
    expect(reviewErrorMessage(buildAxiosError(409, { error: 'QUERY_NOT_PENDING_REVIEW' })))
      .toBe('This query is no longer pending review.');
  });

  it('falls back to ProblemDetail.title', () => {
    expect(reviewErrorMessage(buildAxiosError(500, { title: 'Boom' }))).toBe('Boom');
  });

  it('returns a generic fallback for unknown values', () => {
    expect(reviewErrorMessage(undefined))
      .toBe('Could not record the review decision. Please try again.');
  });
});

describe('adminErrorMessage', () => {
  it('maps EMAIL_ALREADY_EXISTS', () => {
    expect(adminErrorMessage(buildAxiosError(409, { error: 'EMAIL_ALREADY_EXISTS' })))
      .toBe('A user with that email already exists.');
  });

  it('maps USER_NOT_FOUND', () => {
    expect(adminErrorMessage(buildAxiosError(404, { error: 'USER_NOT_FOUND' })))
      .toBe('User not found.');
  });

  it('maps ILLEGAL_USER_OPERATION', () => {
    expect(adminErrorMessage(buildAxiosError(422, { error: 'ILLEGAL_USER_OPERATION' })))
      .toBe('This user change is not permitted (admins cannot demote or deactivate themselves).');
  });

  it('surfaces the localised detail for USER_IS_SERVICE_ACCOUNT', () => {
    expect(
      adminErrorMessage(
        buildAxiosError(409, {
          error: 'USER_IS_SERVICE_ACCOUNT',
          title: 'Conflict',
          detail: 'This user is a service account. Manage it on the Service accounts page instead.',
        }),
      ),
    ).toBe('This user is a service account. Manage it on the Service accounts page instead.');
  });

  it('falls back to the title for USER_IS_SERVICE_ACCOUNT without a detail', () => {
    expect(
      adminErrorMessage(buildAxiosError(409, { error: 'USER_IS_SERVICE_ACCOUNT', title: 'Conflict' })),
    ).toBe('Conflict');
  });

  it('maps NOTIFICATION_CHANNEL_CONFIG_INVALID', () => {
    expect(
      adminErrorMessage(buildAxiosError(422, { error: 'NOTIFICATION_CHANNEL_CONFIG_INVALID' })),
    ).toBe('Channel configuration is missing required fields.');
  });

  it('maps NOTIFICATION_CHANNEL_NOT_FOUND', () => {
    expect(
      adminErrorMessage(buildAxiosError(404, { error: 'NOTIFICATION_CHANNEL_NOT_FOUND' })),
    ).toBe('Notification channel not found.');
  });

  it('maps NOTIFICATION_DELIVERY_FAILED', () => {
    expect(
      adminErrorMessage(buildAxiosError(502, { error: 'NOTIFICATION_DELIVERY_FAILED' })),
    ).toBe('Test notification could not be delivered.');
  });

  it('maps BAD_AUDIT_QUERY', () => {
    expect(adminErrorMessage(buildAxiosError(400, { error: 'BAD_AUDIT_QUERY' })))
      .toBe('Audit log filter is invalid (page size or resource type).');
  });

  it('maps AI_CONFIG_NAME_ALREADY_EXISTS', () => {
    expect(adminErrorMessage(buildAxiosError(409, { error: 'AI_CONFIG_NAME_ALREADY_EXISTS' })))
      .toBe('An AI configuration with that name already exists. Pick a different name.');
  });

  it('maps AI_CONFIG_IN_USE', () => {
    expect(adminErrorMessage(buildAxiosError(409, { error: 'AI_CONFIG_IN_USE' })))
      .toBe('This AI configuration is bound to one or more datasources and cannot be deleted.');
  });

  it('falls back to ProblemDetail.title', () => {
    expect(adminErrorMessage(buildAxiosError(500, { title: 'Boom' }))).toBe('Boom');
  });

  it('falls back to ProblemDetail.detail', () => {
    expect(adminErrorMessage(buildAxiosError(500, { detail: 'why' }))).toBe('why');
  });

  it('falls back to the axios error message', () => {
    const err = new AxiosError('Network Error');
    expect(adminErrorMessage(err)).toBe('Network Error');
  });

  it('handles non-axios errors', () => {
    expect(adminErrorMessage(new Error('boom'))).toBe('boom');
  });

  it('returns a generic fallback for unknown values', () => {
    expect(adminErrorMessage(undefined)).toBe('Could not complete the request. Please try again.');
  });
});

describe('datasourceGrantErrorMessage', () => {
  it('maps DATASOURCE_PERMISSION_ALREADY_EXISTS', () => {
    expect(
      datasourceGrantErrorMessage(
        buildAxiosError(409, { error: 'DATASOURCE_PERMISSION_ALREADY_EXISTS' }),
      ),
    ).toBe('This user already has a permission row for this datasource.');
  });

  it('maps ILLEGAL_DATASOURCE_PERMISSION', () => {
    expect(
      datasourceGrantErrorMessage(
        buildAxiosError(422, { error: 'ILLEGAL_DATASOURCE_PERMISSION' }),
      ),
    ).toBe('That user is not part of your organization.');
  });

  it('surfaces the server detail for DENIED_COLUMNS_NOT_SUPPORTED', () => {
    expect(
      datasourceGrantErrorMessage(
        buildAxiosError(422, {
          error: 'DENIED_COLUMNS_NOT_SUPPORTED',
          title: 'Unprocessable Content',
          detail: 'Denied columns are not supported for MONGODB datasources',
        }),
      ),
    ).toBe('Denied columns are not supported for MONGODB datasources');
  });

  it('falls back to ProblemDetail.title', () => {
    expect(datasourceGrantErrorMessage(buildAxiosError(500, { title: 'Boom' }))).toBe('Boom');
  });

  it('falls back to ProblemDetail.detail', () => {
    expect(datasourceGrantErrorMessage(buildAxiosError(500, { detail: 'why' }))).toBe('why');
  });

  it('falls back to the axios error message', () => {
    const err = new AxiosError('Network Error');
    expect(datasourceGrantErrorMessage(err)).toBe('Network Error');
  });

  it('handles non-axios errors', () => {
    expect(datasourceGrantErrorMessage(new Error('boom'))).toBe('boom');
  });

  it('returns a generic fallback for unknown values', () => {
    expect(datasourceGrantErrorMessage(undefined))
      .toBe('Failed to grant access. Please try again.');
  });
});

describe('isTotpRequiredError / isTotpInvalidError', () => {
  it('detects TOTP_REQUIRED', () => {
    expect(isTotpRequiredError(buildAxiosError(401, { error: 'TOTP_REQUIRED' }))).toBe(true);
    expect(isTotpRequiredError(buildAxiosError(401, { error: 'OTHER' }))).toBe(false);
    expect(isTotpRequiredError(new Error('not axios'))).toBe(false);
  });

  it('detects TOTP_INVALID', () => {
    expect(isTotpInvalidError(buildAxiosError(401, { error: 'TOTP_INVALID' }))).toBe(true);
    expect(isTotpInvalidError(buildAxiosError(401, { error: 'OTHER' }))).toBe(false);
    expect(isTotpInvalidError(new Error('not axios'))).toBe(false);
  });
});

describe('authErrorMessage TOTP branches', () => {
  it('maps TOTP_REQUIRED', () => {
    expect(authErrorMessage(buildAxiosError(401, { error: 'TOTP_REQUIRED' })))
      .toBe('Enter the code from your authenticator app to continue.');
  });

  it('maps TOTP_INVALID', () => {
    expect(authErrorMessage(buildAxiosError(401, { error: 'TOTP_INVALID' })))
      .toBe('That verification code is not valid. Please try again.');
  });
});

describe('profileErrorMessage', () => {
  it('maps PASSWORD_INCORRECT', () => {
    expect(profileErrorMessage(buildAxiosError(422, { error: 'PASSWORD_INCORRECT' })))
      .toBe('The current password is incorrect.');
  });

  it('maps PASSWORD_CHANGE_NOT_ALLOWED', () => {
    expect(profileErrorMessage(buildAxiosError(422, { error: 'PASSWORD_CHANGE_NOT_ALLOWED' })))
      .toBe('Password change is not allowed for this account.');
  });

  it('maps TOTP_NOT_ENABLED, TOTP_ALREADY_ENABLED, TOTP_INVALID_CODE', () => {
    expect(profileErrorMessage(buildAxiosError(422, { error: 'TOTP_NOT_ENABLED' })))
      .toBe('Two-factor authentication is not enabled.');
    expect(profileErrorMessage(buildAxiosError(422, { error: 'TOTP_ALREADY_ENABLED' })))
      .toBe('Two-factor authentication is already enabled.');
    expect(profileErrorMessage(buildAxiosError(422, { error: 'TOTP_INVALID_CODE' })))
      .toBe('That verification code is not valid.');
  });

  it('falls back to ProblemDetail.title or .detail or message', () => {
    expect(profileErrorMessage(buildAxiosError(500, { title: 'T' }))).toBe('T');
    expect(profileErrorMessage(buildAxiosError(500, { detail: 'D' }))).toBe('D');
    expect(profileErrorMessage(new AxiosError('Net'))).toBe('Net');
  });

  it('handles non-axios errors', () => {
    expect(profileErrorMessage(new Error('boom'))).toBe('boom');
  });

  it('returns a generic fallback for unknown values', () => {
    expect(profileErrorMessage(undefined)).toBe('Could not update your profile. Please try again.');
  });
});

describe('datasourceCreateErrorMessage', () => {
  it('maps CACHE_NOT_WRITABLE with admin-actionable copy mentioning ACCESSFLOW_DRIVER_CACHE', () => {
    const msg = datasourceCreateErrorMessage(buildAxiosError(422, {
      error: 'DATASOURCE_DRIVER_UNAVAILABLE',
      reason: 'CACHE_NOT_WRITABLE',
      dbType: 'MYSQL',
      detail: 'path: /var/lib/accessflow/drivers',
    }));
    expect(msg).toContain('ACCESSFLOW_DRIVER_CACHE');
    expect(msg).toContain('path: /var/lib/accessflow/drivers');
  });

  it('maps OFFLINE_CACHE_MISS with hint about offline mode', () => {
    const msg = datasourceCreateErrorMessage(buildAxiosError(422, {
      error: 'DATASOURCE_DRIVER_UNAVAILABLE',
      reason: 'OFFLINE_CACHE_MISS',
      dbType: 'MYSQL',
      detail: 'expected file: mysql-connector-j-9.7.0.jar',
    }));
    expect(msg).toContain('ACCESSFLOW_DRIVERS_OFFLINE');
    expect(msg).toContain('MYSQL');
  });

  it('maps DOWNLOAD_FAILED with hint about Maven mirror', () => {
    const msg = datasourceCreateErrorMessage(buildAxiosError(422, {
      error: 'DATASOURCE_DRIVER_UNAVAILABLE',
      reason: 'DOWNLOAD_FAILED',
      dbType: 'ORACLE',
      detail: 'HTTP status 403',
    }));
    expect(msg).toContain('ACCESSFLOW_DRIVERS_REPOSITORY_URL');
    expect(msg).toContain('ORACLE');
    expect(msg).toContain('engine plugin');
    expect(msg).not.toContain('Maven Central');
  });

  it('maps CHECKSUM_MISMATCH with integrity message', () => {
    const msg = datasourceCreateErrorMessage(buildAxiosError(422, {
      error: 'DATASOURCE_DRIVER_UNAVAILABLE',
      reason: 'CHECKSUM_MISMATCH',
      dbType: 'MSSQL',
      detail: 'expected abc got def',
    }));
    expect(msg).toContain('integrity');
    expect(msg).toContain('MSSQL');
  });

  it('falls back to UNAVAILABLE for unknown reasons', () => {
    const msg = datasourceCreateErrorMessage(buildAxiosError(422, {
      error: 'DATASOURCE_DRIVER_UNAVAILABLE',
      reason: 'UNAVAILABLE',
      dbType: 'MARIADB',
      detail: 'unknown',
    }));
    expect(msg).toContain('MARIADB');
    expect(msg).toContain('cannot be loaded');
  });

  it('returns null for unrelated errors so caller can fall through', () => {
    expect(datasourceCreateErrorMessage(undefined)).toBeNull();
  });

  it('maps DATASOURCE_NAME_ALREADY_EXISTS to a friendly duplicate message', () => {
    expect(datasourceCreateErrorMessage(buildAxiosError(409, {
      error: 'DATASOURCE_NAME_ALREADY_EXISTS',
      title: 'Conflict',
      detail: 'A datasource with that name already exists',
    }))).toBe(
      'A datasource with that name already exists in your organization. Pick a different name.',
    );
  });

  it('prefers ProblemDetail.detail over .title for non-driver 4xx fallbacks', () => {
    expect(datasourceCreateErrorMessage(buildAxiosError(409, {
      title: 'Conflict',
      detail: 'Something more specific',
    }))).toBe('Something more specific');
  });
});

describe('connectionTestFailure', () => {
  const failed = (extra: Record<string, unknown>) =>
    connectionTestFailure(
      buildAxiosError(422, {
        error: 'DATASOURCE_CONNECTION_TEST_FAILED',
        detail: 'The server sentence.',
        ...extra,
      }),
    );

  it('keeps the reason, the server detail and the trace id', () => {
    expect(failed({ reason: 'AUTHENTICATION', traceId: 'trace-1' })).toEqual({
      kind: 'CONNECTION',
      reason: 'AUTHENTICATION',
      detail: 'The server sentence.',
      traceId: 'trace-1',
    });
  });

  it('reads an unrecognised or absent reason as UNKNOWN, and a missing trace id as null', () => {
    expect(failed({ reason: 'SOMETHING_NEW' })).toMatchObject({ reason: 'UNKNOWN', traceId: null });
    expect(failed({})).toMatchObject({ kind: 'CONNECTION', reason: 'UNKNOWN' });
  });

  it('reports a missing driver or engine plugin without a connection reason', () => {
    const failure = connectionTestFailure(
      buildAxiosError(422, {
        error: 'DATASOURCE_DRIVER_UNAVAILABLE',
        reason: 'OFFLINE_CACHE_MISS',
        dbType: 'MONGODB',
        detail: 'expected file: engine.jar',
        traceId: 'trace-2',
      }),
    );
    expect(failure).toMatchObject({ kind: 'DRIVER', reason: null, traceId: 'trace-2' });
    expect(failure.detail).toContain('engine plugin for MONGODB');
    expect(failure.detail).not.toContain('JDBC');
  });

  it('keeps the server sentence alone for a driver the admin uploaded', () => {
    const err = buildAxiosError(422, {
      error: 'DATASOURCE_DRIVER_UNAVAILABLE',
      reason: 'UNAVAILABLE',
      dbType: 'CUSTOM',
      detail: 'The JAR is missing. Re-upload the driver.',
      traceId: 'trace-3',
    });
    expect(connectionTestFailure(err, { custom_driver_id: 'drv-1' })).toEqual({
      kind: 'UPLOADED_DRIVER',
      reason: null,
      detail: 'The JAR is missing. Re-upload the driver.',
      traceId: 'trace-3',
    });
    expect(connectionTestFailure(err, { custom_driver_id: null }).kind).toBe('DRIVER');
  });

  it('falls back to the generic message for anything else', () => {
    expect(
      connectionTestFailure(buildAxiosError(404, { error: 'DATASOURCE_NOT_FOUND', detail: 'Gone' })),
    ).toEqual({ kind: 'OTHER', reason: null, detail: 'Gone', traceId: null });
    expect(connectionTestFailure(undefined).detail).toMatch(/could not be established/);
  });

  it('never shows the raw text of an error that has no server sentence', () => {
    for (const err of [
      new AxiosError('Network Error', 'ERR_NETWORK'),
      buildAxiosError(502, {}),
      new Error('boom'),
    ]) {
      expect(connectionTestFailure(err).detail).toMatch(/could not be established/);
    }
  });
});

describe('organizationErrorMessage', () => {
  it('maps ORGANIZATION_NOT_FOUND', () => {
    expect(organizationErrorMessage(buildAxiosError(404, { error: 'ORGANIZATION_NOT_FOUND' })))
      .toBe('Organization not found.');
  });

  it('uses the localized detail for QUOTA_EXCEEDED', () => {
    expect(
      organizationErrorMessage(
        buildAxiosError(409, { error: 'QUOTA_EXCEEDED', detail: 'limit of 5 reached' }),
      ),
    ).toBe('limit of 5 reached');
  });

  it('falls back to the generic quota message when QUOTA_EXCEEDED has no detail', () => {
    expect(organizationErrorMessage(buildAxiosError(409, { error: 'QUOTA_EXCEEDED' })))
      .toBe('This organization has reached one of its quotas.');
  });

  it('falls back to title, then detail', () => {
    expect(organizationErrorMessage(buildAxiosError(400, { title: 'Bad' }))).toBe('Bad');
    expect(organizationErrorMessage(buildAxiosError(400, { detail: 'Worse' }))).toBe('Worse');
  });

  it('returns the generic message for a non-axios error without a message', () => {
    expect(organizationErrorMessage(new Error(''))).toBe(
      'Could not save the organization. Please try again.',
    );
  });

  it('uses an Error message when available', () => {
    expect(organizationErrorMessage(new Error('boom'))).toBe('boom');
  });
});

describe('apiErrorTraceId', () => {
  it('returns the traceId from a ProblemDetail body', () => {
    expect(apiErrorTraceId(buildAxiosError(500, { traceId: 'abc-123' }))).toBe('abc-123');
  });

  it('returns undefined when the body has no traceId', () => {
    expect(apiErrorTraceId(buildAxiosError(500, { title: 'Boom' }))).toBeUndefined();
  });

  it('returns undefined when response is missing', () => {
    expect(apiErrorTraceId(new AxiosError('Network error'))).toBeUndefined();
  });

  it('returns undefined for non-axios errors', () => {
    expect(apiErrorTraceId(new Error('boom'))).toBeUndefined();
    expect(apiErrorTraceId(undefined)).toBeUndefined();
    expect(apiErrorTraceId('weird')).toBeUndefined();
  });
});

describe('reviewPlanErrorMessage', () => {
  it('maps REVIEW_PLAN_IN_USE', () => {
    expect(reviewPlanErrorMessage(buildAxiosError(409, { error: 'REVIEW_PLAN_IN_USE' })))
      .toBe('This review plan is attached to a datasource and cannot be deleted.');
  });

  it('maps REVIEW_PLAN_NOT_FOUND', () => {
    expect(reviewPlanErrorMessage(buildAxiosError(404, { error: 'REVIEW_PLAN_NOT_FOUND' })))
      .toBe('Review plan not found.');
  });

  it('maps ILLEGAL_REVIEW_PLAN', () => {
    expect(reviewPlanErrorMessage(buildAxiosError(422, { error: 'ILLEGAL_REVIEW_PLAN' })))
      .toBe('That review plan configuration is not allowed.');
  });

  it('maps REVIEW_PLAN_NAME_ALREADY_EXISTS', () => {
    expect(
      reviewPlanErrorMessage(buildAxiosError(409, { error: 'REVIEW_PLAN_NAME_ALREADY_EXISTS' })),
    ).toBe('A review plan with that name already exists. Pick a different name.');
  });

  it('returns a generic fallback for unknown values', () => {
    expect(reviewPlanErrorMessage(undefined))
      .toBe('Could not save the review plan. Please try again.');
  });
});

describe('queryCancelErrorMessage', () => {
  it('maps QUERY_NOT_CANCELLABLE to the friendly cancel-conflict message', () => {
    expect(
      queryCancelErrorMessage(
        buildAxiosError(409, { error: 'QUERY_NOT_CANCELLABLE', currentStatus: 'APPROVED' }),
      ),
    ).toBe('This query can no longer be cancelled (it has already advanced).');
  });

  it('falls back to ProblemDetail.title for unknown codes', () => {
    expect(queryCancelErrorMessage(buildAxiosError(500, { title: 'Boom' }))).toBe('Boom');
  });

  it('falls back to ProblemDetail.detail when title is missing', () => {
    expect(queryCancelErrorMessage(buildAxiosError(500, { detail: 'why' }))).toBe('why');
  });

  it('falls back to the axios error message', () => {
    expect(queryCancelErrorMessage(new AxiosError('Network Error'))).toBe('Network Error');
  });

  it('handles non-axios errors', () => {
    expect(queryCancelErrorMessage(new Error('boom'))).toBe('boom');
  });

  it('returns a generic fallback for unknown values', () => {
    expect(queryCancelErrorMessage(undefined))
      .toBe('Could not cancel the query. Please try again.');
  });
});

describe('customDriverErrorMessage', () => {
  it('maps CUSTOM_DRIVER_DUPLICATE', () => {
    expect(customDriverErrorMessage(buildAxiosError(409, { error: 'CUSTOM_DRIVER_DUPLICATE' })))
      .toMatch(/already registered/i);
  });

  it('maps CUSTOM_DRIVER_IN_USE with reference count', () => {
    const msg = customDriverErrorMessage(
      buildAxiosError(409, { error: 'CUSTOM_DRIVER_IN_USE', referencedBy: ['ds-1', 'ds-2'] }),
    );
    expect(msg).toMatch(/2 datasources/);
  });

  it('maps CUSTOM_DRIVER_CHECKSUM_MISMATCH', () => {
    expect(customDriverErrorMessage(
      buildAxiosError(422, { error: 'CUSTOM_DRIVER_CHECKSUM_MISMATCH' }),
    )).toMatch(/SHA-256/);
  });

  it('maps CUSTOM_DRIVER_INVALID_JAR with driver class', () => {
    expect(customDriverErrorMessage(buildAxiosError(422, {
      error: 'CUSTOM_DRIVER_INVALID_JAR',
      driverClass: 'com.acme.Driver',
    }))).toContain('com.acme.Driver');
  });

  it('maps CUSTOM_DRIVER_TOO_LARGE with default size', () => {
    expect(customDriverErrorMessage(
      buildAxiosError(413, { error: 'CUSTOM_DRIVER_TOO_LARGE' }),
    )).toMatch(/50 MB/);
  });

  it('maps CUSTOM_DRIVER_NOT_FOUND', () => {
    expect(customDriverErrorMessage(
      buildAxiosError(404, { error: 'CUSTOM_DRIVER_NOT_FOUND' }),
    )).toBe('Custom JDBC driver not found.');
  });

  it('maps VALIDATION_ERROR with a specific upload message', () => {
    expect(customDriverErrorMessage(
      buildAxiosError(400, { error: 'VALIDATION_ERROR' }),
    )).toMatch(/upload fields/);
  });

  it('returns a generic fallback for unknown values', () => {
    expect(customDriverErrorMessage(undefined))
      .toBe('Could not upload the JDBC driver. Please try again.');
  });
});

describe('resetPasswordErrorMessage', () => {
  it('maps PASSWORD_RESET_NOT_FOUND', () => {
    expect(resetPasswordErrorMessage(
      buildAxiosError(404, { error: 'PASSWORD_RESET_NOT_FOUND' }),
    )).toBe('This reset link is invalid.');
  });

  it('maps PASSWORD_RESET_EXPIRED', () => {
    expect(resetPasswordErrorMessage(
      buildAxiosError(422, { error: 'PASSWORD_RESET_EXPIRED' }),
    )).toBe('This reset link has expired. Request a new one.');
  });

  it('maps PASSWORD_RESET_ALREADY_USED', () => {
    expect(resetPasswordErrorMessage(
      buildAxiosError(422, { error: 'PASSWORD_RESET_ALREADY_USED' }),
    )).toBe('This reset link has already been used.');
  });

  it('maps PASSWORD_RESET_REVOKED', () => {
    expect(resetPasswordErrorMessage(
      buildAxiosError(422, { error: 'PASSWORD_RESET_REVOKED' }),
    )).toBe('This reset link is no longer valid. Request a new one.');
  });

  it('falls back to ProblemDetail.title when no known code is present', () => {
    expect(resetPasswordErrorMessage(
      buildAxiosError(500, { title: 'Server exploded' }),
    )).toBe('Server exploded');
  });

  it('returns a generic fallback for unknown values', () => {
    expect(resetPasswordErrorMessage(undefined))
      .toBe('Could not reset your password. Please try again.');
  });
});

describe('connectorErrorMessage', () => {
  it('maps CONNECTOR_NOT_FOUND', () => {
    expect(connectorErrorMessage(buildAxiosError(404, { error: 'CONNECTOR_NOT_FOUND' })))
      .toBe('Connector not found.');
  });

  it('uses the detail for DATASOURCE_DRIVER_UNAVAILABLE', () => {
    expect(
      connectorErrorMessage(
        buildAxiosError(422, { error: 'DATASOURCE_DRIVER_UNAVAILABLE', detail: 'offline' }),
      ),
    ).toBe('offline');
  });

  it('falls back to the install message when detail is absent', () => {
    expect(connectorErrorMessage(buildAxiosError(422, { error: 'DATASOURCE_DRIVER_UNAVAILABLE' })))
      .toBe('Could not install the connector driver. Check connectivity and try again.');
  });

  it('falls back to the problem title for unknown codes', () => {
    expect(connectorErrorMessage(buildAxiosError(500, { title: 'Boom' }))).toBe('Boom');
  });

  it('returns a generic fallback for non-axios values', () => {
    expect(connectorErrorMessage(undefined))
      .toBe('Something went wrong with the connector. Please try again.');
  });
});

describe('apiErrorMessage', () => {
  const fallback = () => 'generic fallback';

  it('prefers the backend detail over the title', () => {
    expect(
      apiErrorMessage(
        buildAxiosError(403, {
          title: 'Forbidden',
          detail: 'You cannot approve your own request group',
        }),
        fallback,
      ),
    ).toBe('You cannot approve your own request group');
  });

  it('falls back to the title when there is no detail', () => {
    expect(apiErrorMessage(buildAxiosError(400, { title: 'Bad Request' }), fallback))
      .toBe('Bad Request');
  });

  it('falls back to the axios message when the body is empty', () => {
    expect(apiErrorMessage(buildAxiosError(500, {}), fallback)).toBe('Request failed');
  });

  it('uses an Error message for non-axios errors', () => {
    expect(apiErrorMessage(new Error('boom'), fallback)).toBe('boom');
  });

  it('returns the fallback for non-axios values without a message', () => {
    expect(apiErrorMessage(undefined, fallback)).toBe('generic fallback');
    expect(apiErrorMessage(new Error(''), fallback)).toBe('generic fallback');
  });
});

describe('isInvalidSqlError (#865)', () => {
  it('recognises the 422 INVALID_SQL envelope', () => {
    expect(isInvalidSqlError(buildAxiosError(422, { error: 'INVALID_SQL' }))).toBe(true);
  });

  it('rejects other 422s, other statuses and non-axios errors', () => {
    expect(isInvalidSqlError(buildAxiosError(422, { error: 'SQL_REVIEW_RULESET_INVALID' }))).toBe(false);
    expect(isInvalidSqlError(buildAxiosError(404, { error: 'INVALID_SQL' }))).toBe(false);
    expect(isInvalidSqlError(new Error('boom'))).toBe(false);
  });
});

describe('sqlReviewRulesetErrorMessage (#865)', () => {
  it('maps the ruleset error codes', () => {
    expect(sqlReviewRulesetErrorMessage(buildAxiosError(404, { error: 'SQL_REVIEW_RULESET_NOT_FOUND' })))
      .toBe('SQL review ruleset not found.');
    expect(
      sqlReviewRulesetErrorMessage(
        buildAxiosError(409, { error: 'SQL_REVIEW_RULESET_ENVIRONMENT_CONFLICT' }),
      ),
    ).toBe('Another ruleset is already bound to that environment.');
    expect(
      sqlReviewRulesetErrorMessage(buildAxiosError(409, { error: 'SQL_REVIEW_RULESET_DEFAULT_CONFLICT' })),
    ).toBe('The organization already has a default ruleset.');
  });

  it('prefers the backend detail for SQL_REVIEW_RULESET_INVALID and falls back otherwise', () => {
    expect(
      sqlReviewRulesetErrorMessage(
        buildAxiosError(422, { error: 'SQL_REVIEW_RULESET_INVALID', detail: 'unknown rule x' }),
      ),
    ).toBe('unknown rule x');
    expect(sqlReviewRulesetErrorMessage(buildAxiosError(422, { error: 'SQL_REVIEW_RULESET_INVALID' })))
      .toBe('The ruleset configuration is invalid.');
  });

  it('falls through detail, title, axios message and generic', () => {
    expect(sqlReviewRulesetErrorMessage(buildAxiosError(500, { detail: 'd' }))).toBe('d');
    expect(sqlReviewRulesetErrorMessage(buildAxiosError(500, { title: 'T' }))).toBe('T');
    expect(sqlReviewRulesetErrorMessage(buildAxiosError(500, {}))).toBe('Request failed');
    expect(sqlReviewRulesetErrorMessage(new Error('plain'))).toBe('plain');
    expect(sqlReviewRulesetErrorMessage('nope')).toBe('Could not save the SQL review ruleset.');
  });
});

describe('sqlReviewRuleErrorMessage (#1011)', () => {
  it('maps the custom rule error codes, preferring the backend detail', () => {
    expect(sqlReviewRuleErrorMessage(buildAxiosError(404, { error: 'SQL_REVIEW_RULE_NOT_FOUND' })))
      .toBe('Custom SQL review rule not found.');
    expect(sqlReviewRuleErrorMessage(buildAxiosError(409, { error: 'SQL_REVIEW_RULE_CONFLICT' })))
      .toBe('A custom rule with that identifier already exists.');
    expect(
      sqlReviewRuleErrorMessage(
        buildAxiosError(409, { error: 'SQL_REVIEW_RULE_CONFLICT', detail: 'custom_x exists' }),
      ),
    ).toBe('custom_x exists');
    expect(sqlReviewRuleErrorMessage(buildAxiosError(422, { error: 'SQL_REVIEW_RULE_INVALID' })))
      .toBe('The custom rule is invalid.');
    expect(
      sqlReviewRuleErrorMessage(
        buildAxiosError(422, { error: 'SQL_REVIEW_RULE_INVALID', detail: 'depth > 5' }),
      ),
    ).toBe('depth > 5');
    expect(sqlReviewRuleErrorMessage(buildAxiosError(422, { error: 'INVALID_SQL' })))
      .toBe('The test SQL could not be parsed.');
    expect(sqlReviewRuleErrorMessage(buildAxiosError(422, { error: 'INVALID_SQL', detail: 'line 1' })))
      .toBe('line 1');
  });

  it('falls through detail, title, axios message and generic', () => {
    expect(sqlReviewRuleErrorMessage(buildAxiosError(500, { detail: 'd' }))).toBe('d');
    expect(sqlReviewRuleErrorMessage(buildAxiosError(500, { title: 'T' }))).toBe('T');
    expect(sqlReviewRuleErrorMessage(buildAxiosError(500, {}))).toBe('Request failed');
    expect(sqlReviewRuleErrorMessage(new Error('plain'))).toBe('plain');
    expect(sqlReviewRuleErrorMessage('nope')).toBe('Could not save the custom SQL review rule.');
  });
});
