import { randomUUID } from 'node:crypto';
import { expect, test } from '@playwright/test';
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
  type CreatedDatasource,
  type CreatedReviewPlan,
} from '../helpers/datasources';
import { ADMIN_EMAIL, ADMIN_PASSWORD, login } from '../helpers/login';

const ANALYST_PASSWORD = 'Analyst-Pwd!123';

// "Why this outcome" on the query detail page (#1452): a submitter reads one sentence for why the
// query is in review, and another once a reviewer rejected it. The automatic outcomes are covered
// by admin-routing-policies.spec.ts and, rule by rule, by queryOutcome.test.ts.
test.describe.configure({ timeout: 120_000 });

test.describe.serial('query outcome explanation (#1452)', () => {
  const run = randomUUID();
  const analystEmail = `af1452-${run}@e2e.local`;
  const planName = `E2E AF1452 plan ${run}`;
  let adminToken = '';
  let analystToken = '';
  let plan: CreatedReviewPlan | null = null;
  let datasource: CreatedDatasource | null = null;
  let queryId = '';

  test.beforeAll(async ({ request }) => {
    adminToken = await loginViaApi(request, ADMIN_EMAIL, ADMIN_PASSWORD);
    await inviteUserViaApi(request, adminToken, analystEmail, 'AF-1452 analyst', 'ANALYST');
    const token = await waitForInviteToken(request, analystEmail);
    await acceptInvitationViaApi(request, token, ANALYST_PASSWORD, 'AF-1452 analyst');
    const { id: analystId } = await findUserByEmailViaApi(request, adminToken, analystEmail);

    plan = await createReviewPlanViaApi(request, adminToken, { name: planName });
    datasource = await createPostgresDatasource(request, adminToken, {
      name: `E2E AF1452 ${run}`,
      reviewPlanId: plan.id,
    });
    await grantPermissionViaApi(request, adminToken, datasource.id, analystId);
    analystToken = await loginViaApi(request, analystEmail, ANALYST_PASSWORD);
    queryId = (await submitQueryViaApi(request, analystToken, datasource.id, 'SELECT 1')).id;
    await waitForQueryStatus(request, analystToken, queryId, 'PENDING_REVIEW');
  });

  test.afterAll(async ({ request }) => {
    if (datasource) await deleteDatasource(request, adminToken, datasource.id);
    if (plan) await deleteReviewPlanViaApi(request, adminToken, plan.id);
  });

  test('tells the submitter that the review plan requires approval', async ({ page }) => {
    await login(page, analystEmail, ANALYST_PASSWORD);
    await page.goto(`/queries/${queryId}`);
    await expect(page.getByTestId('query-outcome')).toContainText(
      `The review plan "${planName}" requires a reviewer's approval for this query.`,
      { timeout: 15_000 },
    );
  });

  test('tells the submitter that a reviewer rejected the query', async ({ page, request }) => {
    await rejectQueryViaApi(request, adminToken, queryId, 'Not this one');
    await waitForQueryStatus(request, analystToken, queryId, 'REJECTED');

    await login(page, analystEmail, ANALYST_PASSWORD);
    await page.goto(`/queries/${queryId}`);
    const outcome = page.getByTestId('query-outcome');
    await expect(outcome).toContainText('A reviewer rejected this query.', { timeout: 15_000 });
    // Who decided, and what they wrote, stays in the timeline.
    await expect(outcome).not.toContainText('Not this one');
    await expect(page.getByText('"Not this one"')).toBeVisible();
  });
});
