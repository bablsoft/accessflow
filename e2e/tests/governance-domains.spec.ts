import { test, expect, request as pwRequest, type Page } from '@playwright/test';
import { login, ADMIN_EMAIL, ADMIN_PASSWORD } from '../helpers/login';
import { randomUUID } from 'node:crypto';
import {
  apiBase,
  createPostgresDatasource,
  createUserViaApi,
  deleteDatasource,
  grantPermissionViaApi,
  loginViaApi,
  submitErasureViaApi,
  waitForErasureStatusViaApi,
} from '../helpers/datasources';
import { expandNavSection } from '../helpers/nav';
import {
  ALL_GOVERNANCE_DOMAINS_ON,
  pendingQueueTotalViaApi,
  resetGovernanceDomainsToBaseline,
  setGovernanceDomainsViaApi,
} from '../helpers/governanceDomains';

// #926 — the two governance-domain flags as a visibility signal. Turning a domain off stops the
// app *offering* its sidebar sub-sections, review-hub tabs and dashboard widgets, while its
// routes stay reachable, so a deep link into the de-emphasised domain still works.
//
// The two self-service surface flags (Request access / Request erasure) follow the same contract
// at the level of single sidebar entries.
//
// The suite's baseline is every flag ON (global-setup.ts). This spec switches one off
// to prove the effect, and restores the baseline in an unconditional `afterAll`: `describe.serial`
// abandons the remaining tests once one fails, so a restore at the end of a test body would be
// skipped exactly when it is needed most — and every later spec would lose its navigation.
//
// SERIAL: while a domain is on, the admin onboarding checklist and the whole navigation change
// for every other spec.

const SETTINGS = '/admin/governance-domains';

/** `afterAll` has no `page`, and this must run even after a failure. */
async function withAdminRequest<T>(fn: (ctx: Awaited<ReturnType<typeof pwRequest.newContext>>, token: string) => Promise<T>): Promise<T> {
  const context = await pwRequest.newContext();
  try {
    const token = await loginViaApi(context, ADMIN_EMAIL, ADMIN_PASSWORD);
    return await fn(context, token);
  } finally {
    await context.dispose();
  }
}

async function setDomains(page: Page, apis: boolean, deployments: boolean): Promise<void> {
  const token = await loginViaApi(page.request, ADMIN_EMAIL, ADMIN_PASSWORD);
  await setGovernanceDomainsViaApi(page.request, token, {
    ...ALL_GOVERNANCE_DOMAINS_ON,
    governs_apis: apis,
    governs_deployments: deployments,
  });
}

/** Open the two sidebar sub-sections holding the four self-service entries. */
async function expandSelfServiceSections(page: Page): Promise<void> {
  await expandNavSection(page, 'Workflow', 'Access & lifecycle');
  await expandNavSection(page, 'Identity & access', 'Access control');
}

/** A sidebar link by its route — the `sidebar-nav.spec.ts` selector. */
function navLink(page: Page, href: string) {
  return page.locator(`a.af-sidebar-item[href="${href}"]`);
}

test.describe.serial('/admin/governance-domains (#926)', () => {
  test.afterAll(async () => {
    await withAdminRequest((ctx, token) => resetGovernanceDomainsToBaseline(ctx, token));
  });

  test('renders every switch, reflecting what the organization governs', async ({ page }) => {
    await login(page);
    await page.goto(SETTINGS);

    await expect(page.getByRole('heading', { name: 'Governance domains', exact: true })).toBeVisible();
    await expect(page.getByRole('switch', { name: 'Govern outbound API calls' })).toBeChecked();
    await expect(page.getByRole('switch', { name: 'Gate CI/CD deployments' })).toBeChecked();
    await expect(page.getByRole('switch', { name: 'Offer access requests' })).toBeChecked();
    await expect(page.getByRole('switch', { name: 'Offer erasure requests' })).toBeChecked();
  });

  test('turning deployments off hides its nav, review tab and dashboard widgets', async ({
    page,
  }) => {
    await login(page);
    await page.goto(SETTINGS);
    await page.getByRole('switch', { name: 'Gate CI/CD deployments' }).click();
    await Promise.all([
      page.waitForResponse(
        (r) => r.request().method() === 'PUT' && /governance-domains$/.test(r.url()) && r.ok(),
        { timeout: 15_000 },
      ),
      page.getByRole('button', { name: 'Save' }).click(),
    ]);

    // The nav reacts on this render — no reload, no token refresh.
    await expect(
      page.getByRole('button', { name: /(Expand|Collapse) Deployments/ }),
    ).toHaveCount(0);
    // The API sub-sections are untouched.
    await expect(page.getByRole('button', { name: /(Expand|Collapse) API/ }).first()).toBeVisible();

    await page.goto('/reviews');
    await expect(page.getByRole('tab', { name: /Deployments/ })).toHaveCount(0);
    await expect(page.getByRole('tab', { name: /Queries/ })).toBeVisible();

    await page.goto('/dashboard');
    await expect(page.getByTestId('dashboard-widget-recentQueries')).toBeVisible();
    await expect(page.getByTestId('dashboard-widget-myDeployments')).toHaveCount(0);
    await expect(page.getByTestId('dashboard-widget-deploymentVersions')).toHaveCount(0);
    await expect(page.getByTestId('dashboard-stat-openDeployments')).toHaveCount(0);
  });

  test('a deep link into a switched-off domain still works', async ({ page }) => {
    await login(page);
    await setDomains(page, true, false);
    await page.reload();

    // The route is registered and the permission untouched, so the page renders — hiding a
    // domain must never 403 anyone.
    await page.goto('/deployments');
    await expect(page.getByRole('heading', { name: 'Deployments' })).toBeVisible();

    // An explicit ?tab= into the de-emphasised queue keeps its tab.
    await page.goto('/reviews?tab=deployments');
    await expect(page).toHaveURL(/tab=deployments/);
    await expect(page.getByRole('tab', { name: /Deployments/ })).toBeVisible();
  });

  test('turning the domain back on restores the navigation', async ({ page }) => {
    await login(page);
    await setDomains(page, true, true);
    await page.goto(SETTINGS);

    await expect(page.getByRole('switch', { name: 'Gate CI/CD deployments' })).toBeChecked();
    await expect(
      page.getByRole('button', { name: /(Expand|Collapse) Deployments/ }).first(),
    ).toBeVisible();
  });

  test('turning the self-service surfaces off hides their entries, not their pages', async ({
    page,
  }) => {
    await login(page);
    await page.goto(SETTINGS);
    await page.getByRole('switch', { name: 'Offer access requests' }).click();
    await page.getByRole('switch', { name: 'Offer erasure requests' }).click();
    await Promise.all([
      page.waitForResponse(
        (r) => r.request().method() === 'PUT' && /governance-domains$/.test(r.url()) && r.ok(),
        { timeout: 15_000 },
      ),
      page.getByRole('button', { name: 'Save' }).click(),
    ]);

    // The nav reacts on this render. Open both sub-sections first: a link inside a collapsed one
    // is not in the DOM at all, so a bare "count is 0" would pass for the wrong reason.
    await expandSelfServiceSections(page);
    // Siblings in the same sub-sections stay — the request entries go.
    await expect(navLink(page, '/reviews/attestations')).toBeVisible();
    await expect(navLink(page, '/admin/review-plans')).toBeVisible();
    for (const href of ['/access-requests', '/lifecycle/erasure']) {
      await expect(navLink(page, href)).toHaveCount(0);
    }
    // A reviewer queue goes too, unless it still holds work: then it stays offered, so nothing
    // that reaches it is stranded. Earlier specs may have left requests pending, so ask the API.
    const token = await loginViaApi(page.request, ADMIN_EMAIL, ADMIN_PASSWORD);
    const queues = [
      ['/admin/access-requests', '/api/v1/admin/access-requests'],
      ['/lifecycle/erasure-reviews', '/api/v1/lifecycle/erasure-reviews'],
    ] as const;
    for (const [href, api] of queues) {
      const pending = await pendingQueueTotalViaApi(page.request, token, api);
      if (pending > 0) {
        await expect(navLink(page, href)).toBeVisible();
      } else {
        await expect(navLink(page, href)).toHaveCount(0);
      }
    }

    // Routes stay registered and permissions untouched, so every deep link still opens.
    await page.goto('/access-requests');
    await expect(page.getByRole('heading', { name: 'Request access', exact: true })).toBeVisible();
    await page.goto('/lifecycle/erasure');
    await expect(page.getByRole('heading', { name: 'Right to Erasure' })).toBeVisible();

    await page.goto('/dashboard');
    await expect(page.getByTestId('dashboard-widget-recentQueries')).toBeVisible();
    await expect(page.getByTestId('dashboard-widget-myAccessRequests')).toHaveCount(0);
  });

  test('a switched-off erasure surface keeps an in-flight request reachable', async ({
    page,
    browser,
    request,
  }) => {
    // Two sign-ins, a seeded request and its scope detection do not fit the default 30 s.
    test.setTimeout(120_000);
    // Both surfaces are still off (previous test). Seed one pending erasure request of our own
    // rather than rely on what earlier specs left behind.
    const adminToken = await loginViaApi(request, ADMIN_EMAIL, ADMIN_PASSWORD);
    const datasource = await createPostgresDatasource(request, adminToken, {
      name: `Postgres E2E self-service ${Date.now()}`,
    });
    const submitterEmail = `self-service-${randomUUID()}@e2e.local`;
    const submitterPassword = 'Analyst-Pwd!123';
    let erasureId: string | null = null;
    let submitterToken = '';
    try {
      const submitter = await createUserViaApi(request, adminToken, {
        email: submitterEmail,
        password: submitterPassword,
        display_name: 'Self-service submitter',
        role: 'ANALYST',
      });
      await grantPermissionViaApi(request, adminToken, datasource.id, submitter.id, { canRead: true });
      submitterToken = await loginViaApi(request, submitterEmail, submitterPassword);
      const erasure = await submitErasureViaApi(
        request,
        submitterToken,
        datasource.id,
        `subject-${randomUUID()}@example.com`,
      );
      erasureId = erasure.id;
      await waitForErasureStatusViaApi(request, submitterToken, erasure.id, 'PENDING_REVIEW');

      // The reviewer: the queue holds work, so its entry is back; the form's entry is not.
      await login(page);
      await page.goto('/dashboard');
      // Expanding is idempotent, and the synced nav preferences may land after the first click.
      await expect(async () => {
        await expandSelfServiceSections(page);
        await expect(navLink(page, '/lifecycle/erasure-reviews')).toBeVisible({ timeout: 2_000 });
      }).toPass({ timeout: 30_000 });
      await expect(navLink(page, '/lifecycle/erasure')).toHaveCount(0);
      // Both reviewer pages open by deep link with their surfaces off.
      await page.goto('/lifecycle/erasure-reviews');
      await expect(page.getByRole('heading', { name: 'Erasure Review Queue', exact: true })).toBeVisible();
      await page.goto('/admin/access-requests');
      await expect(page.getByRole('heading', { name: 'Access requests', exact: true })).toBeVisible();

      // The submitter keeps Request erasure: it is where they see and cancel their request.
      const ctx = await browser.newContext();
      try {
        const own = await ctx.newPage();
        await login(own, submitterEmail, submitterPassword);
        await own.goto('/dashboard');
        await expect(async () => {
          await expandNavSection(own, 'Workflow', 'Access & lifecycle');
          await expect(navLink(own, '/lifecycle/erasure')).toBeVisible({ timeout: 2_000 });
        }).toPass({ timeout: 30_000 });
        await expect(navLink(own, '/access-requests')).toHaveCount(0);
      } finally {
        await ctx.close();
      }
    } finally {
      if (erasureId) {
        await request.post(`${apiBase()}/api/v1/lifecycle/erasure-requests/${erasureId}/cancel`, {
          headers: { Authorization: `Bearer ${submitterToken}` },
        });
      }
      await deleteDatasource(request, adminToken, datasource.id);
    }
  });

  test('turning the self-service surfaces back on restores their entries', async ({ page }) => {
    await login(page);
    const token = await loginViaApi(page.request, ADMIN_EMAIL, ADMIN_PASSWORD);
    await setGovernanceDomainsViaApi(page.request, token, ALL_GOVERNANCE_DOMAINS_ON);
    await page.goto(SETTINGS);

    await expect(page.getByRole('switch', { name: 'Offer access requests' })).toBeChecked();
    await expect(page.getByRole('switch', { name: 'Offer erasure requests' })).toBeChecked();
    await expandSelfServiceSections(page);
    await expect(navLink(page, '/access-requests')).toBeVisible();
    await expect(navLink(page, '/lifecycle/erasure')).toBeVisible();

    await page.goto('/dashboard');
    await expect(page.getByTestId('dashboard-widget-myAccessRequests')).toBeVisible();
  });
});
