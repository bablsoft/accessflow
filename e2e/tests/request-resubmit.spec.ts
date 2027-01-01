import { randomUUID } from 'node:crypto';
import { expect, test, type APIRequestContext } from '@playwright/test';
import {
  createApiConnectorViaApi,
  deleteApiConnectorViaApi,
  grantApiConnectorPermissionViaApi,
  rejectApiReviewViaApi,
  submitApiRequestViaApi,
  waitForApiRequestStatus,
} from '../helpers/apiConnectors';
import {
  acceptInvitationViaApi,
  cancelQueryViaApi,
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
import { ADMIN_EMAIL, ADMIN_PASSWORD, login } from '../helpers/login';
import { findRowAcrossPages } from '../helpers/ui';

const ANALYST_PASSWORD = 'Analyst-Pwd!123';

// Edit and resubmit (#1458). An invited analyst submits, the seeded admin declines, and the
// analyst sends a corrected request from the editor. Every name carries the run id.
test.describe.configure({ timeout: 120_000 });

test.describe('edit and resubmit (#1458)', () => {
  const run = randomUUID().slice(0, 8);
  const analystEmail = `af1458-${run}@e2e.local`;
  const datasourceName = `E2E AF1458 ledger ${run}`;
  const connectorName = `E2E AF1458 billing ${run}`;
  const cleanup: Array<(request: APIRequestContext) => Promise<void>> = [];
  let adminToken = '';
  let analystToken = '';
  let datasourceId = '';
  let connectorId = '';

  test.beforeAll(async ({ request }) => {
    adminToken = await loginViaApi(request, ADMIN_EMAIL, ADMIN_PASSWORD);
    await inviteUserViaApi(request, adminToken, analystEmail, 'AF-1458 analyst', 'ANALYST');
    const invite = await waitForInviteToken(request, analystEmail);
    await acceptInvitationViaApi(request, invite, ANALYST_PASSWORD, 'AF-1458 analyst');
    const { id: analystId } = await findUserByEmailViaApi(request, adminToken, analystEmail);
    analystToken = await loginViaApi(request, analystEmail, ANALYST_PASSWORD);

    const plan = await createReviewPlanViaApi(request, adminToken, {
      name: `E2E AF1458 plan ${run}`,
    });
    cleanup.push((api) => deleteReviewPlanViaApi(api, adminToken, plan.id));
    const datasource = await createPostgresDatasource(request, adminToken, {
      name: datasourceName,
      reviewPlanId: plan.id,
    });
    datasourceId = datasource.id;
    cleanup.push((api) => deleteDatasource(api, adminToken, datasourceId));
    const connector = await createApiConnectorViaApi(request, adminToken, {
      name: connectorName,
      aiAnalysisEnabled: false,
      reviewPlanId: plan.id,
    });
    connectorId = connector.id;
    cleanup.push((api) => deleteApiConnectorViaApi(api, adminToken, connectorId));
    await grantPermissionViaApi(request, adminToken, datasourceId, analystId);
    await grantApiConnectorPermissionViaApi(request, adminToken, connectorId, analystId, {
      canRead: true,
      canWrite: true,
    });
  });

  test.afterAll(async ({ request }) => {
    // Newest first: a datasource or connector goes before the review plan it uses.
    const failures: unknown[] = [];
    for (const remove of cleanup.reverse()) {
      await remove(request).catch((error: unknown) => failures.push(error));
    }
    expect(failures).toEqual([]);
  });

  test('a rejected query comes back into the editor, and both queries link to each other', async ({
    browser,
    page,
    request,
  }) => {
    const comment = `Read one account only (${run})`;
    const submitted = await submitQueryViaApi(
      request,
      analystToken,
      datasourceId,
      'SELECT 101',
      `Month-end check ${run}`,
    );
    await waitForQueryStatus(request, analystToken, submitted.id, 'PENDING_REVIEW');

    const reviewerContext = await browser.newContext();
    try {
      const reviewerPage = await reviewerContext.newPage();
      await login(reviewerPage);
      await reviewerPage.goto('/reviews');
      const row = reviewerPage.getByRole('row').filter({ hasText: submitted.id });
      await findRowAcrossPages(reviewerPage, row);
      await row.getByRole('button', { name: 'Reject' }).click();
      const modal = reviewerPage.getByRole('dialog');
      await modal.getByPlaceholder(/Explain why this query is being rejected/).fill(comment);
      await modal.getByRole('button', { name: 'Reject' }).click();
      await expect(reviewerPage.getByText('Rejected · submitter notified')).toBeVisible({
        timeout: 10_000,
      });
    } finally {
      await reviewerContext.close();
    }

    await login(page, analystEmail, ANALYST_PASSWORD);
    await page.goto(`/queries/${submitted.id}`);
    await page.getByRole('button', { name: 'Edit and resubmit' }).click();
    // The query is in a tab of its own, and the parameter that brought it is gone again (#1498).
    await expect(page).toHaveURL(/\/editor$/);

    const banner = page.getByTestId('resubmission-banner');
    const editor = page.locator('.cm-content');
    const expectFilledIn = async () => {
      await expect(banner).toContainText(comment, { timeout: 15_000 });
      await expect(banner).toContainText('Rejected');
      await expect(editor).toContainText('SELECT 101');
      await expect(page.locator('.ant-select').first()).toContainText(datasourceName);
      await expect(page.getByText(`Month-end check ${run}`)).toBeVisible();
    };
    await expectFilledIn();
    await page.reload();
    await expectFilledIn();

    await editor.click();
    await page.keyboard.press('ControlOrMeta+a');
    await page.keyboard.insertText('SELECT 102');
    await page.getByRole('button', { name: 'Submit for review' }).click();
    await page.waitForURL(/\/queries\/[0-9a-f-]{36}$/, { timeout: 15_000 });
    const resubmittedId = page.url().split('/').pop() ?? '';
    expect(resubmittedId).not.toBe(submitted.id);

    await page.getByTestId('resubmission-link-of').getByRole('link').click();
    await expect(page).toHaveURL(new RegExp(`/queries/${submitted.id}$`));
    await page.getByTestId('resubmission-link-as').getByRole('link').click();
    await expect(page).toHaveURL(new RegExp(`/queries/${resubmittedId}$`));

    // Both are listed under My requests; only the declined one is marked as replaced.
    await page.goto('/my-requests?kind=query');
    const rows = page.getByRole('row').filter({ hasText: datasourceName });
    await expect(rows).toHaveCount(2, { timeout: 15_000 });
    await expect(rows.nth(1)).toContainText('Resubmitted');
    await expect(rows.nth(0)).not.toContainText('Resubmitted');

    // Withdrawn again, so that no pending row is left in the shared review queue.
    await cancelQueryViaApi(request, analystToken, resubmittedId);
  });

  test('a rejected API request comes back with its headers', async ({ page, request }) => {
    const comment = `Use the staging tenant (${run})`;
    const submitted = await submitApiRequestViaApi(request, analystToken, {
      connectorId,
      verb: 'POST',
      requestPath: `/af1458/${run}`,
      headers: { 'X-Tenant': `tenant-${run}` },
      justification: `Refund ${run}`,
    });
    await waitForApiRequestStatus(request, analystToken, submitted.id, 'PENDING_REVIEW');
    await rejectApiReviewViaApi(request, adminToken, submitted.id, comment);

    await login(page, analystEmail, ANALYST_PASSWORD);
    await page.goto(`/api-requests/${submitted.id}`);
    await page.getByRole('button', { name: 'Edit and resubmit' }).click();
    await expect(page).toHaveURL(new RegExp(`/api-editor\\?resubmit=${submitted.id}$`));
    await expect(page.getByTestId('resubmission-banner')).toContainText(comment, {
      timeout: 15_000,
    });
    await expect(page.getByLabel('Path', { exact: true })).toHaveValue(`/af1458/${run}`);
    await page.getByRole('tab', { name: 'Headers' }).click();
    const headers = page.getByRole('tabpanel').filter({ visible: true });
    await expect(headers.getByLabel('Key', { exact: true })).toHaveValue('X-Tenant');
    await expect(headers.getByLabel('Value', { exact: true })).toHaveValue(`tenant-${run}`);

    await page.getByRole('button', { name: 'Submit for review' }).click();
    await page.waitForURL(/\/api-requests\/[0-9a-f-]{36}$/, { timeout: 15_000 });
    await expect(page.getByTestId('resubmission-link-of')).toContainText(
      submitted.id.slice(0, 8),
    );
    const resubmittedId = page.url().split('/').pop() ?? '';
    await rejectApiReviewViaApi(request, adminToken, resubmittedId, 'e2e clean-up');
  });
});
