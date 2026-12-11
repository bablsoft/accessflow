import { randomUUID } from 'node:crypto';
import { expect, test } from '@playwright/test';
import {
  acceptInvitationViaApi,
  createPostgresDatasource,
  createReviewPlanViaApi,
  deleteDatasource,
  deleteReviewPlanViaApi,
  findUserByEmailViaApi,
  inviteUserViaApi,
  loginViaApi,
  waitForInviteToken,
  type CreatedDatasource,
  type CreatedReviewPlan,
} from '../helpers/datasources';
import {
  approveGroupViaApi,
  createQueryGroupViaApi,
  getGroupViaApi,
  submitGroupViaApi,
  waitForGroupStatus,
} from '../helpers/requestGroups';
import { login } from '../helpers/login';

const ADMIN_EMAIL = 'e2e@accessflow.test';
const ADMIN_PASSWORD = 'E2ePassword!123';
const USER_PASSWORD = 'Approver-Pwd!123';

// Two invited users (Mailcrab → accept) before the first assertion.
test.describe.configure({ timeout: 120_000 });

test.describe.serial('approver identity on the request group timeline (AF-1362)', () => {
  let adminToken = '';
  let approverAToken = '';
  let approverBToken = '';
  let datasource: CreatedDatasource | null = null;
  let plan: CreatedReviewPlan | null = null;
  // Invited users carry no display name here, so the page falls back to the email.
  const approverAEmail = `af1362-a-${randomUUID()}@e2e.local`;
  const approverBEmail = `af1362-b-${randomUUID()}@e2e.local`;

  async function invite(
    request: Parameters<typeof loginViaApi>[0],
    email: string,
  ): Promise<string> {
    await inviteUserViaApi(request, adminToken, email, 'AF-1362 User', 'REVIEWER');
    const token = await waitForInviteToken(request, email);
    await acceptInvitationViaApi(request, token, USER_PASSWORD, 'AF-1362 User');
    return (await findUserByEmailViaApi(request, adminToken, email)).id;
  }

  test.beforeAll(async ({ request }) => {
    adminToken = await loginViaApi(request, ADMIN_EMAIL, ADMIN_PASSWORD);

    // REVIEWERs, named by the plan's user_id rules below.
    const approverIds = [await invite(request, approverAEmail), await invite(request, approverBEmail)];
    approverAToken = await loginViaApi(request, approverAEmail, USER_PASSWORD);
    approverBToken = await loginViaApi(request, approverBEmail, USER_PASSWORD);

    plan = await createReviewPlanViaApi(request, adminToken, {
      name: `E2E Review Plan AF1362 ${Date.now()}`,
      approvers: approverIds.map((userId) => ({ userId, stage: 1 })),
      minApprovalsRequired: 2,
    });
    // AI is off by default, so the group lands deterministically in PENDING_REVIEW.
    datasource = await createPostgresDatasource(request, adminToken, {
      name: `E2E Group Timeline DS ${Date.now()}`,
      reviewPlanId: plan.id,
    });
  });

  test.afterAll(async ({ request }) => {
    if (datasource) {
      try {
        await deleteDatasource(request, adminToken, datasource.id);
      } catch (err) {
        // The group created by the test references the datasource; unique names keep reruns safe.
        // eslint-disable-next-line no-console
        console.warn(`datasource cleanup skipped: ${String(err)}`);
      }
    }
    if (plan) {
      try {
        await deleteReviewPlanViaApi(request, adminToken, plan.id);
      } catch (err) {
        // eslint-disable-next-line no-console
        console.warn(`review plan cleanup skipped: ${String(err)}`);
      }
    }
  });

  test('names awaited approvers, then the one who approved', async ({ page, request, browser }) => {
    if (!datasource) throw new Error('datasource not created in beforeAll');
    // The admin submits the bundle and watches it.
    const group = await createQueryGroupViaApi(request, adminToken, {
      name: `E2E timeline group ${Date.now()}`,
      datasourceId: datasource.id,
      sql: ['SELECT 1', 'SELECT 2'],
    });
    await submitGroupViaApi(request, adminToken, group.id);
    await waitForGroupStatus(request, adminToken, group.id, 'PENDING_REVIEW');

    // A reviewer the group is waiting on can read it, though they did not submit it.
    expect((await getGroupViaApi(request, approverBToken, group.id)).status).toBe('PENDING_REVIEW');

    await login(page, ADMIN_EMAIL, ADMIN_PASSWORD);
    await page.goto(`/request-groups/${group.id}`);

    const rows = page.locator('.af-timeline-approvers li');
    const rowA = rows.filter({ hasText: approverAEmail });
    const rowB = rows.filter({ hasText: approverBEmail });
    const reviewStep = page.locator('.af-timeline-approvers').locator('xpath=..');
    await expect(rowA).toContainText('(Reviewer) — Pending', { timeout: 15_000 });
    await expect(rowB).toContainText('(Reviewer) — Pending');
    await expect(reviewStep).toContainText('0 of 2 approvals');

    // An awaited reviewer opens the same page: the timeline and the review actions, but not the
    // submitter's Cancel.
    const reviewerContext = await browser.newContext();
    const reviewerPage = await reviewerContext.newPage();
    await login(reviewerPage, approverBEmail, USER_PASSWORD);
    await reviewerPage.goto(`/request-groups/${group.id}`);
    await expect(
      reviewerPage.locator('.af-timeline-approvers li').filter({ hasText: approverBEmail }),
    ).toContainText('(Reviewer) — Pending', { timeout: 15_000 });
    await expect(reviewerPage.getByRole('button', { name: 'Approve' })).toBeVisible();
    await expect(reviewerPage.getByRole('button', { name: 'Reject' })).toBeVisible();
    await expect(reviewerPage.getByRole('button', { name: 'Cancel' })).toHaveCount(0);
    await reviewerContext.close();

    await approveGroupViaApi(request, approverAToken, group.id);
    // An approval that leaves the group in review pushes no realtime event; reload to see it.
    await page.reload();

    await expect(rowA).toContainText('(Reviewer) — Approved', { timeout: 15_000 });
    await expect(rowB).toContainText('(Reviewer) — Pending');
    await expect(reviewStep).toContainText('1 of 2 approvals');

    // The second approval ends the review; the timeline keeps both decisions and no pending row.
    await approveGroupViaApi(request, approverBToken, group.id);
    await waitForGroupStatus(request, adminToken, group.id, 'APPROVED');
    await page.reload();

    await expect(rowA).toContainText('(Reviewer) — Approved', { timeout: 15_000 });
    await expect(rowB).toContainText('(Reviewer) — Approved');
    await expect(reviewStep).toContainText('Approvals: 2');
    await expect(rows.filter({ hasText: 'Pending' })).toHaveCount(0);
  });
});
