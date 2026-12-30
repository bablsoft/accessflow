import { randomUUID } from 'node:crypto';
import { test, expect, type APIRequestContext, type Page } from '@playwright/test';
import {
  acceptInvitationViaApi,
  createPostgresDatasource,
  createReviewPlanViaApi,
  deleteDatasource,
  deleteReviewPlanViaApi,
  findUserByEmailViaApi,
  grantPermissionViaApi,
  inviteUserViaApi,
  loginViaApi,
  rejectQueryViaApi,
  submitQueryViaApi,
  waitForInviteToken,
  waitForQueryStatus,
} from '../helpers/datasources';
import { ADMIN_EMAIL, ADMIN_PASSWORD, login } from '../helpers/login';
import { resetPreferencesViaApi } from '../helpers/preferences';

// AF-498 — personalized dashboard. Covers the default post-login landing, the self-scoped widgets
// rendering (incl. the redesign's attestation/access-request/request-group widgets), widget
// visibility + reset-layout customization persisting across reloads, clickable stat tiles, the
// trends range control, and the signed weekly-summary export download. #926 adds the
// deployment-governance widgets and stat tiles. Those are only *offered* while the organization
// governs deployments (#926); global-setup.ts turns both optional domains on for the suite.
// #1459 adds the submitter's "Needs your attention" widget.

async function waitForSummary(page: Page): Promise<void> {
  await page.waitForResponse(
    (r) =>
      r.request().method() === 'GET' &&
      /\/api\/v1\/dashboard\/summary$/.test(r.url()) &&
      r.ok(),
    { timeout: 15_000 },
  );
}

const loginSynced = (page: Page) =>
  login(page, ADMIN_EMAIL, ADMIN_PASSWORD, { syncPreferences: true });

test.describe.serial('/dashboard personalized home', () => {
  // The layout is stored on the server (#1504), so an earlier test's, or an earlier attempt's,
  // would still be there. Safe for the shared admin only because this file runs in `serial`.
  test.beforeEach(async ({ request }) => {
    await resetPreferencesViaApi(request, await loginViaApi(request, ADMIN_EMAIL, ADMIN_PASSWORD));
  });

  test('is the default landing and renders the core widgets', async ({ page }) => {
    await loginSynced(page);
    await waitForSummary(page);

    await expect(page.getByRole('heading', { name: 'Dashboard' })).toBeVisible();
    await expect(page.getByTestId('dashboard-stat-pending')).toBeVisible();
    await expect(page.getByTestId('dashboard-widget-needsAttention')).toBeVisible();
    await expect(page.getByTestId('dashboard-widget-pendingApprovals')).toBeVisible();
    await expect(page.getByTestId('dashboard-widget-recentQueries')).toBeVisible();
    await expect(page.getByTestId('dashboard-widget-configurationHealth')).toBeVisible();
    await expect(page.getByTestId('dashboard-widget-trends')).toBeVisible();
    await expect(page.getByTestId('dashboard-widget-suggestions')).toBeVisible();
    await expect(page.getByTestId('dashboard-widget-anomalies')).toBeVisible();
    // API Access Governance widgets + stat cards (AF-500).
    await expect(page.getByTestId('dashboard-stat-openApiRequests')).toBeVisible();
    await expect(page.getByTestId('dashboard-widget-recentApiRequests')).toBeVisible();
    await expect(page.getByTestId('dashboard-widget-apiRequestTrends')).toBeVisible();
    await expect(page.getByTestId('dashboard-widget-pendingApiApprovals')).toBeVisible();
    // Redesign additions: attestation worklist, JIT access requests, request groups.
    await expect(page.getByTestId('dashboard-widget-attestationsDue')).toBeVisible();
    await expect(page.getByTestId('dashboard-widget-myAccessRequests')).toBeVisible();
    await expect(page.getByTestId('dashboard-widget-myRequestGroups')).toBeVisible();
    // Deployment approval governance widgets + stat cards (#926).
    await expect(page.getByTestId('dashboard-stat-openDeployments')).toBeVisible();
    await expect(page.getByTestId('dashboard-stat-pendingDeploymentApprovals')).toBeVisible();
    await expect(page.getByTestId('dashboard-widget-pendingDeploymentApprovals')).toBeVisible();
    await expect(page.getByTestId('dashboard-widget-myDeployments')).toBeVisible();
    await expect(page.getByTestId('dashboard-widget-deploymentVersions')).toBeVisible();
    // Bklit chart widgets: risk mix ring + 90-day activity heatmap.
    await expect(page.getByTestId('dashboard-widget-riskMix')).toBeVisible();
    await expect(page.getByTestId('dashboard-widget-activityHeatmap')).toBeVisible();
  });

  test('the deployment stat tile opens the deployment list', async ({ page }) => {
    await loginSynced(page);
    await waitForSummary(page);

    await page.getByTestId('dashboard-stat-openDeployments').click();
    await page.waitForURL('**/deployments', { timeout: 15_000 });
    await expect(page).toHaveURL(/\/deployments$/);
  });

  test('shows the metric and range controls on the trends widget', async ({ page }) => {
    await loginSynced(page);
    await waitForSummary(page);

    const trends = page.getByTestId('dashboard-widget-trends');
    // exact: true — the chart title "Queries by status" also contains "by status".
    await expect(trends.getByText('By status', { exact: true })).toBeVisible();
    await expect(trends.getByText('30d', { exact: true })).toBeVisible();
    // Register the waiter before the click so a fast localhost response can't slip past it.
    await Promise.all([
      page.waitForResponse(
        (r) => /\/api\/v1\/dashboard\/my-query-trends/.test(r.url()) && r.ok(),
        { timeout: 15_000 },
      ),
      trends.getByText('7d', { exact: true }).click(),
    ]);
  });

  test('stat tiles navigate to the matching list page', async ({ page }) => {
    await loginSynced(page);
    await waitForSummary(page);

    await page.getByTestId('dashboard-stat-pending').click();
    await page.waitForURL('**/reviews', { timeout: 15_000 });
    await expect(page).toHaveURL(/\/reviews$/);
  });

  test('hiding a widget persists across reloads', async ({ page }) => {
    await loginSynced(page);
    await waitForSummary(page);

    await expect(page.getByTestId('dashboard-widget-trends')).toBeVisible();
    await page.getByRole('button', { name: 'Customize' }).click();
    // The whole menu row is the toggle target (the checkbox inside is presentational).
    await page.getByRole('menuitem', { name: 'Query trends' }).click();
    await expect(page.getByTestId('dashboard-widget-trends')).toBeHidden();

    await page.reload();
    await waitForSummary(page);
    await expect(page.getByTestId('dashboard-widget-trends')).toBeHidden();

    // Restore so the serial suite leaves a clean layout. The menu stays open across toggles.
    await page.getByRole('button', { name: 'Customize' }).click();
    await page.getByRole('menuitem', { name: 'Query trends' }).click();
    await expect(page.getByTestId('dashboard-widget-trends')).toBeVisible();
    await page.keyboard.press('Escape');
  });

  test('reset layout restores hidden widgets', async ({ page }) => {
    await loginSynced(page);
    await waitForSummary(page);

    await page.getByRole('button', { name: 'Customize' }).click();
    await page.getByRole('menuitem', { name: 'Anomaly alerts' }).click();
    await expect(page.getByTestId('dashboard-widget-anomalies')).toBeHidden();

    // Reset closes the menu and restores the default layout.
    await page.getByRole('menuitem', { name: 'Reset layout' }).click();
    await expect(page.getByTestId('dashboard-widget-anomalies')).toBeVisible();
  });

  test('exports the weekly summary as a signed PDF', async ({ page }) => {
    await loginSynced(page);
    await waitForSummary(page);

    await page.getByRole('button', { name: 'Export this week' }).click();
    const [download] = await Promise.all([
      page.waitForEvent('download', { timeout: 15_000 }),
      page.getByText('Export as PDF').click(),
    ]);
    expect(download.suggestedFilename()).toMatch(/dashboard-summary.*\.pdf/);
  });
});

// An invited analyst submits a query and the seeded admin rejects it. The analyst has no other
// requests, so what their widget shows does not depend on the other specs.
test.describe('needs your attention (#1459)', () => {
  test.describe.configure({ timeout: 120_000 });

  const run = randomUUID().slice(0, 8);
  const analystEmail = `af1459-${run}@e2e.local`;
  const analystPassword = 'Analyst-Pwd!123';
  const datasourceName = `E2E AF1459 orders ${run}`;
  const cleanup: Array<(request: APIRequestContext) => Promise<void>> = [];
  let queryId = '';

  test.beforeAll(async ({ request }) => {
    const adminToken = await loginViaApi(request, ADMIN_EMAIL, ADMIN_PASSWORD);
    await inviteUserViaApi(request, adminToken, analystEmail, 'AF-1459 analyst', 'ANALYST');
    const invite = await waitForInviteToken(request, analystEmail);
    await acceptInvitationViaApi(request, invite, analystPassword, 'AF-1459 analyst');
    const { id: analystId } = await findUserByEmailViaApi(request, adminToken, analystEmail);
    const analystToken = await loginViaApi(request, analystEmail, analystPassword);

    const plan = await createReviewPlanViaApi(request, adminToken, {
      name: `E2E AF1459 plan ${run}`,
    });
    cleanup.push((api) => deleteReviewPlanViaApi(api, adminToken, plan.id));
    const datasource = await createPostgresDatasource(request, adminToken, {
      name: datasourceName,
      reviewPlanId: plan.id,
    });
    cleanup.push((api) => deleteDatasource(api, adminToken, datasource.id));
    await grantPermissionViaApi(request, adminToken, datasource.id, analystId);

    ({ id: queryId } = await submitQueryViaApi(request, analystToken, datasource.id, 'SELECT 1'));
    await waitForQueryStatus(request, analystToken, queryId, 'PENDING_REVIEW');
    await rejectQueryViaApi(request, adminToken, queryId, 'Name the columns you need');
    await waitForQueryStatus(request, analystToken, queryId, 'REJECTED');
  });

  test.afterAll(async ({ request }) => {
    // Newest first: a datasource goes before the review plan it uses.
    const failures: unknown[] = [];
    for (const remove of cleanup.reverse()) {
      await remove(request).catch((error: unknown) => failures.push(error));
    }
    expect(failures).toEqual([]);
  });

  test('a rejected query is listed as declined and opens from the dashboard', async ({ page }) => {
    await login(page, analystEmail, analystPassword);

    const widget = page.getByTestId('dashboard-widget-needsAttention');
    const declined = widget.getByTestId('needs-attention-declined');
    await expect(declined.getByRole('heading', { name: 'Declined or failed' })).toBeVisible({
      timeout: 15_000,
    });
    await expect(widget.getByTestId('needs-attention-readyToRun')).toHaveCount(0);
    await expect(widget.getByTestId('needs-attention-waitingLong')).toHaveCount(0);
    await expect(widget.getByRole('link', { name: 'All declined or failed' })).toHaveAttribute(
      'href',
      '/my-requests?status=declined',
    );

    await declined.getByRole('link', { name: datasourceName }).click();
    await expect(page).toHaveURL(new RegExp(`/queries/${queryId}$`));
  });
});
