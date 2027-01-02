import { randomUUID } from 'node:crypto';
import { expect, test } from '@playwright/test';
import {
  acceptInvitationViaApi,
  cancelQueryViaApi,
  createPostgresDatasource,
  createReviewPlanViaApi,
  createRoleViaApi,
  deleteDatasource,
  deleteReviewPlanViaApi,
  findUserByEmailViaApi,
  inviteUserViaApi,
  loginViaApi,
  submitQueryViaApi,
  waitForInviteToken,
  waitForQueryStatus,
} from '../helpers/datasources';
import { ADMIN_EMAIL, ADMIN_PASSWORD, login } from '../helpers/login';
import { notificationBell } from '../helpers/ui';

const REVIEWER_PASSWORD = 'Reviewer-Pwd!123';

// Nudge reviewers (#1458). The reviewer holds a run-unique custom role and is the plan's only
// approver by user id, so no other spec's notification can reach their inbox. The stack lowers
// the cooldown to five seconds (ACCESSFLOW_CORE_MANUAL_NUDGE_COOLDOWN).
test.describe.configure({ timeout: 120_000 });

test.describe('nudge reviewers (#1458)', () => {
  const run = randomUUID().slice(0, 8);
  const reviewerEmail = `af1458-reviewer-${run}@e2e.local`;
  const datasourceName = `E2E AF1458 nudge ${run}`;
  let adminToken = '';
  let datasourceId = '';
  let planId = '';
  let queryId = '';

  test.beforeAll(async ({ request }) => {
    adminToken = await loginViaApi(request, ADMIN_EMAIL, ADMIN_PASSWORD);
    const role = await createRoleViaApi(
      request,
      adminToken,
      `AF-1458 reviewer ${run}`,
      // QUERY_VIEW_ALL lets them open the query itself, which QUERY_REVIEW alone does not.
      ['QUERY_REVIEW', 'QUERY_VIEW_ALL'],
      'request-nudge.spec.ts — isolated inbox owner',
    );
    await inviteUserViaApi(request, adminToken, reviewerEmail, 'AF-1458 Reviewer', null, role.id);
    const invite = await waitForInviteToken(request, reviewerEmail);
    await acceptInvitationViaApi(request, invite, REVIEWER_PASSWORD, 'AF-1458 Reviewer');
    const reviewer = await findUserByEmailViaApi(request, adminToken, reviewerEmail);
    const plan = await createReviewPlanViaApi(request, adminToken, {
      name: `E2E AF1458 nudge plan ${run}`,
      approvers: [{ userId: reviewer.id, stage: 1 }],
      minApprovalsRequired: 1,
    });
    planId = plan.id;
    const datasource = await createPostgresDatasource(request, adminToken, {
      name: datasourceName,
      reviewPlanId: planId,
    });
    datasourceId = datasource.id;
  });

  test.afterAll(async ({ request }) => {
    if (queryId) await cancelQueryViaApi(request, adminToken, queryId);
    if (datasourceId) await deleteDatasource(request, adminToken, datasourceId);
    if (planId) await deleteReviewPlanViaApi(request, adminToken, planId);
  });

  test('the submitter reminds the reviewer once per cooldown', async ({
    browser,
    page,
    request,
  }) => {
    await login(page);
    const submitted = await submitQueryViaApi(request, adminToken, datasourceId, 'SELECT 1');
    queryId = submitted.id;
    await waitForQueryStatus(request, adminToken, queryId, 'PENDING_REVIEW');

    await page.goto(`/queries/${queryId}`);
    const nudge = page.getByRole('button', { name: 'Nudge reviewers' });
    // Disabled for the first seconds after the submission, then enabled without a reload.
    await expect(nudge).toBeEnabled({ timeout: 15_000 });
    await nudge.click();
    await expect(page.getByText('The reviewers have been reminded')).toBeVisible({
      timeout: 10_000,
    });
    await expect(nudge).toBeDisabled();
    await expect(nudge).toBeEnabled({ timeout: 15_000 });

    const reviewerContext = await browser.newContext();
    try {
      const reviewerPage = await reviewerContext.newPage();
      await login(reviewerPage, reviewerEmail, REVIEWER_PASSWORD);
      await notificationBell(reviewerPage).click();
      await expect(
        reviewerPage
          .locator('.af-notif-row')
          .filter({ hasText: `Reminder: a query on ${datasourceName} awaits your review` }),
      ).toHaveCount(1, { timeout: 15_000 });
      // The reviewer is not the submitter: the same page offers them no nudge.
      await reviewerPage.goto(`/queries/${queryId}`);
      await expect(reviewerPage.getByTestId('query-summary')).toBeVisible({ timeout: 15_000 });
      await expect(reviewerPage.getByRole('button', { name: 'Nudge reviewers' })).toHaveCount(0);
    } finally {
      await reviewerContext.close();
    }
  });
});
