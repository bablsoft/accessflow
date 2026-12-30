import { randomUUID } from 'node:crypto';
import { expect, test, type APIRequestContext, type Page } from '@playwright/test';
import {
  createApiConnectorViaApi,
  deleteApiConnectorViaApi,
  grantApiConnectorPermissionViaApi,
  submitApiRequestViaApi,
  waitForApiRequestStatus,
} from '../helpers/apiConnectors';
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
  submitQueryViaApi,
  waitForInviteToken,
  waitForQueryStatus,
} from '../helpers/datasources';
import {
  createDeploymentEnvironmentViaApi,
  createDeploymentPipelineViaApi,
  deleteDeploymentPipelineViaApi,
  grantDeploymentPermissionViaApi,
  triggerDeploymentViaApi,
  waitForDeploymentStatus,
} from '../helpers/deployments';
import { ADMIN_EMAIL, ADMIN_PASSWORD, login } from '../helpers/login';
import {
  createQueryGroupViaApi,
  submitGroupViaApi,
  waitForGroupStatus,
} from '../helpers/requestGroups';
import { findRowAcrossPages, pickSelectOption } from '../helpers/ui';

const ANALYST_PASSWORD = 'Analyst-Pwd!123';

// The unified "My requests" page (#1457). One invited analyst submits a query, an API request, a
// deployment and a request group; the seeded admin submits one query of their own. The admin may
// read the whole organization's lists, so the second test is the one that proves the page asks for
// the caller's own rows. Every name carries the run id.
test.describe.configure({ timeout: 120_000 });

test.describe('my requests (#1457)', () => {
  const run = randomUUID().slice(0, 8);
  const analystEmail = `af1457-${run}@e2e.local`;
  const datasourceName = `E2E AF1457 orders ${run}`;
  const adminDatasourceName = `E2E AF1457 admin ${run}`;
  const connectorName = `E2E AF1457 billing ${run}`;
  const pipelineName = `E2E AF1457 payments ${run}`;
  const groupName = `E2E AF1457 month-end ${run}`;
  const apiPath = `/af1457/${run}`;
  const cleanup: Array<(request: APIRequestContext) => Promise<void>> = [];
  let adminToken = '';

  const rowFor = (page: Page, text: string) =>
    page.getByRole('row').filter({ hasText: text });

  test.beforeAll(async ({ request }) => {
    adminToken = await loginViaApi(request, ADMIN_EMAIL, ADMIN_PASSWORD);
    await inviteUserViaApi(request, adminToken, analystEmail, 'AF-1457 analyst', 'ANALYST');
    const invite = await waitForInviteToken(request, analystEmail);
    await acceptInvitationViaApi(request, invite, ANALYST_PASSWORD, 'AF-1457 analyst');
    const { id: analystId } = await findUserByEmailViaApi(request, adminToken, analystEmail);
    const analystToken = await loginViaApi(request, analystEmail, ANALYST_PASSWORD);

    // Everything below is reviewed by any administrator, one approval.
    const plan = await createReviewPlanViaApi(request, adminToken, {
      name: `E2E AF1457 plan ${run}`,
    });
    cleanup.push((api) => deleteReviewPlanViaApi(api, adminToken, plan.id));
    const datasource = await createPostgresDatasource(request, adminToken, {
      name: datasourceName,
      reviewPlanId: plan.id,
    });
    cleanup.push((api) => deleteDatasource(api, adminToken, datasource.id));
    const adminDatasource = await createPostgresDatasource(request, adminToken, {
      name: adminDatasourceName,
      reviewPlanId: plan.id,
    });
    cleanup.push((api) => deleteDatasource(api, adminToken, adminDatasource.id));
    const connector = await createApiConnectorViaApi(request, adminToken, {
      name: connectorName,
      aiAnalysisEnabled: false,
      reviewPlanId: plan.id,
    });
    cleanup.push((api) => deleteApiConnectorViaApi(api, adminToken, connector.id));
    const pipeline = await createDeploymentPipelineViaApi(request, adminToken, {
      name: pipelineName,
      aiAnalysisEnabled: false,
      reviewPlanId: plan.id,
    });
    cleanup.push((api) => deleteDeploymentPipelineViaApi(api, adminToken, pipeline.id));
    await createDeploymentEnvironmentViaApi(request, adminToken, pipeline.id, {
      name: 'production',
    });
    await grantPermissionViaApi(request, adminToken, datasource.id, analystId);
    await grantApiConnectorPermissionViaApi(request, adminToken, connector.id, analystId, {
      canRead: true,
      canWrite: true,
    });
    await grantDeploymentPermissionViaApi(request, adminToken, pipeline.id, analystId);

    const query = await submitQueryViaApi(request, analystToken, datasource.id, 'SELECT 1');
    await waitForQueryStatus(request, analystToken, query.id, 'PENDING_REVIEW');
    const apiRequest = await submitApiRequestViaApi(request, analystToken, {
      connectorId: connector.id,
      verb: 'POST',
      requestPath: apiPath,
    });
    await waitForApiRequestStatus(request, analystToken, apiRequest.id, 'PENDING_REVIEW');
    const deployment = await triggerDeploymentViaApi(request, analystToken, {
      pipelineId: pipeline.id,
      environment: 'production',
      version: '2.4.1',
      externalRunId: `af1457-${run}`,
    });
    await waitForDeploymentStatus(request, analystToken, deployment.id, 'PENDING_REVIEW');
    const group = await createQueryGroupViaApi(request, analystToken, {
      name: groupName,
      datasourceId: datasource.id,
      sql: ['SELECT 1', 'SELECT 2'],
    });
    await submitGroupViaApi(request, analystToken, group.id);
    await waitForGroupStatus(request, analystToken, group.id, 'PENDING_REVIEW');

    await submitQueryViaApi(request, adminToken, adminDatasource.id, 'SELECT 1');
  });

  test.afterAll(async ({ request }) => {
    // Newest first: a pipeline or connector goes before the review plan it uses.
    const failures: unknown[] = [];
    for (const remove of cleanup.reverse()) {
      await remove(request).catch((error: unknown) => failures.push(error));
    }
    expect(failures).toEqual([]);
  });

  test('lists every kind, filters through the URL and opens a request', async ({ page }) => {
    await login(page, analystEmail, ANALYST_PASSWORD);
    await page.locator('a.af-sidebar-item[href="/my-requests"]').click();
    await expect(page.getByRole('heading', { name: 'My requests', exact: true })).toBeVisible();

    const queryRow = rowFor(page, datasourceName);
    const apiRow = rowFor(page, `POST ${apiPath}`);
    const deploymentRow = rowFor(page, pipelineName);
    const groupRow = rowFor(page, groupName);
    await expect(queryRow).toContainText('Pending review', { timeout: 15_000 });
    await expect(apiRow).toContainText(connectorName);
    await expect(deploymentRow).toContainText('2.4.1 → production');
    await expect(groupRow).toContainText('2 steps');
    for (const row of [queryRow, apiRow, deploymentRow, groupRow]) {
      await expect(row).toContainText('0 of 1 approvals', { timeout: 15_000 });
      await expect(row).toContainText('Any Admin');
    }
    // Submitted last, so listed first (the first row of the table is its header).
    await expect(page.getByRole('row').nth(1)).toContainText(groupName);

    await pickSelectOption(
      page,
      page.getByRole('combobox', { name: 'Filter by type' }),
      'Deployment',
    );
    await expect(page).toHaveURL(/\/my-requests\?kind=deployment$/);
    await expect(deploymentRow).toBeVisible();
    await expect(queryRow).toHaveCount(0);

    await page.reload();
    await expect(deploymentRow).toBeVisible({ timeout: 15_000 });
    await expect(queryRow).toHaveCount(0);

    await deploymentRow.click();
    await page.waitForURL(/\/deployments\/[0-9a-f-]{36}$/, { timeout: 15_000 });
    await expect(page.getByText(pipelineName).first()).toBeVisible({ timeout: 15_000 });
  });

  test("shows an administrator their own requests and nobody else's", async ({ page }) => {
    await login(page);
    await page.goto('/my-requests?kind=query,api,deployment,group');
    await expect(page.locator('tbody tr[data-row-key]').first()).toBeVisible({ timeout: 15_000 });
    // Checked on page 1, where the analyst's fresh rows would be if the list were not narrowed.
    for (const text of [datasourceName, apiPath, pipelineName, groupName]) {
      await expect(rowFor(page, text)).toHaveCount(0);
    }
    // Other specs submit as this admin too, so the row may be past page 1.
    await findRowAcrossPages(page, rowFor(page, adminDatasourceName));
  });
});
