import {
  buildRequestAccessUrl,
  prefillFromDenial,
} from '@/pages/access-requests/accessRequestPrefill';
import { apiRetryAfterSeconds, datasourceAccessDenial, isNetworkError } from './apiErrors';

export type ErrorNextStep =
  | { key: 'request_access'; to: string }
  /** Send the same request again, after `waitSeconds` when the server asked for a pause. */
  | { key: 'retry'; waitSeconds: number };

interface ErrorNextStepsContext {
  /** Whether the organization offers access requests. */
  accessRequests: boolean;
}

/** What the user can do about a failed request; empty when the message itself is the instruction. */
export function errorNextSteps(
  err: unknown,
  { accessRequests }: ErrorNextStepsContext,
): ErrorNextStep[] {
  const denial = datasourceAccessDenial(err);
  if (denial) {
    // Only the server knows whether a request can cure the refusal: a denied table is a 403 too.
    return denial.requestable && accessRequests
      ? [{ key: 'request_access', to: buildRequestAccessUrl(prefillFromDenial(denial)) }]
      : [];
  }
  if (isNetworkError(err)) return [{ key: 'retry', waitSeconds: 0 }];
  const waitSeconds = apiRetryAfterSeconds(err);
  return waitSeconds === null ? [] : [{ key: 'retry', waitSeconds }];
}
