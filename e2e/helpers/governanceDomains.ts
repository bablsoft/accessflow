import type { APIRequestContext } from '@playwright/test';
import { apiBase } from './datasources';

export interface GovernanceDomains {
  governs_apis: boolean;
  governs_deployments: boolean;
  /** The self-service JIT Request access surface. */
  offers_access_requests: boolean;
  /** The self-service Request erasure surface. */
  offers_erasure_requests: boolean;
}

/** Every flag on — the suite baseline `global-setup.ts` leaves and every toggling spec restores. */
export const ALL_GOVERNANCE_DOMAINS_ON: GovernanceDomains = {
  governs_apis: true,
  governs_deployments: true,
  offers_access_requests: true,
  offers_erasure_requests: true,
};

/**
 * The organization's two governance-domain switches (#926) and two self-service surface switches
 * — a visibility signal over the sidebar entries, the review-hub tabs and the dashboard widgets.
 *
 * Both calls need a Bearer token: the endpoint is gated on `PERM_SETUP_PROGRESS_VIEW` and the
 * backend authenticates only from the `Authorization` header. `page.context().request` shares the
 * browser's cookie jar, but the refresh cookie is scoped to `/api/v1/auth` and is never sent here,
 * so a context request without this header is a silent 401.
 */
export async function getGovernanceDomainsViaApi(
  request: APIRequestContext,
  token: string,
): Promise<GovernanceDomains> {
  const res = await request.get(`${apiBase()}/api/v1/admin/governance-domains`, {
    headers: { Authorization: `Bearer ${token}` },
  });
  if (!res.ok()) {
    throw new Error(`GET governance-domains failed: ${res.status()} ${await res.text()}`);
  }
  return (await res.json()) as GovernanceDomains;
}

/**
 * How many requests wait in a reviewer queue (`size=1`, read from `total_elements`). A switched-off
 * self-service surface still lists its queue in the navigation while that queue holds work.
 */
export async function pendingQueueTotalViaApi(
  request: APIRequestContext,
  token: string,
  path: '/api/v1/admin/access-requests' | '/api/v1/lifecycle/erasure-reviews',
): Promise<number> {
  const res = await request.get(`${apiBase()}${path}?size=1`, {
    headers: { Authorization: `Bearer ${token}` },
  });
  if (!res.ok()) {
    throw new Error(`GET ${path} failed: ${res.status()} ${await res.text()}`);
  }
  return ((await res.json()) as { total_elements: number }).total_elements;
}

/**
 * Replaces the flags. The endpoint requires the two `governs_*` booleans and treats an omitted
 * `offers_*` as unchanged; this helper always sends all four so a spec never inherits a stale one.
 */
export async function setGovernanceDomainsViaApi(
  request: APIRequestContext,
  token: string,
  domains: GovernanceDomains,
): Promise<void> {
  const res = await request.put(`${apiBase()}/api/v1/admin/governance-domains`, {
    headers: { Authorization: `Bearer ${token}` },
    data: domains,
  });
  if (!res.ok()) {
    throw new Error(`PUT governance-domains failed: ${res.status()} ${await res.text()}`);
  }
}

/**
 * Restore the suite baseline: every flag on, as `global-setup.ts` leaves them. Safe to call after
 * a failure, and the only correct way for a spec that toggles a flag to clean up — leaving one off
 * would strip the navigation, review tabs and dashboard widgets that later specs
 * (review-hub.spec.ts, dashboard.spec.ts, access-requests.spec.ts) assert on.
 */
export async function resetGovernanceDomainsToBaseline(
  request: APIRequestContext,
  token: string,
): Promise<void> {
  await setGovernanceDomainsViaApi(request, token, ALL_GOVERNANCE_DOMAINS_ON);
}
