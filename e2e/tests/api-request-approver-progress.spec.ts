import { randomUUID } from 'node:crypto';
import { expect, test } from '@playwright/test';
import {
  acceptInvitationViaApi,
  createReviewPlanViaApi,
  deleteReviewPlanViaApi,
  findUserByEmailViaApi,
  inviteUserViaApi,
  loginViaApi,
  waitForInviteToken,
  type CreatedReviewPlan,
} from '../helpers/datasources';
import {
  approveApiReviewViaApi,
  createApiConnectorViaApi,
  deleteApiConnectorViaApi,
  grantApiConnectorPermissionViaApi,
  submitApiRequestViaApi,
  waitForApiRequestStatus,
  type CreatedApiConnector,
} from '../helpers/apiConnectors';
import { login } from '../helpers/login';

const ADMIN_EMAIL = 'e2e@accessflow.test';
const ADMIN_PASSWORD = 'E2ePassword!123';
const USER_PASSWORD = 'Approver-Pwd!123';

// Three invited users (Mailcrab → accept) before the first assertion.
test.describe.configure({ timeout: 120_000 });

test.describe.serial('approver identity on the API request detail page (AF-1360)', () => {
  let adminToken = '';
  let submitterToken = '';
  let approverAToken = '';
  let connector: CreatedApiConnector | null = null;
  let plan: CreatedReviewPlan | null = null;
  // Invited users carry no display name here, so the page falls back to the email.
  const submitterEmail = `af1360-s-${randomUUID()}@e2e.local`;
  const approverAEmail = `af1360-a-${randomUUID()}@e2e.local`;
  const approverBEmail = `af1360-b-${randomUUID()}@e2e.local`;

  async function invite(
    request: Parameters<typeof loginViaApi>[0],
    email: string,
    role: 'ANALYST' | 'REVIEWER',
  ): Promise<string> {
    await inviteUserViaApi(request, adminToken, email, 'AF-1360 User', role);
    const token = await waitForInviteToken(request, email);
    await acceptInvitationViaApi(request, token, USER_PASSWORD, 'AF-1360 User');
    return (await findUserByEmailViaApi(request, adminToken, email)).id;
  }

  test.beforeAll(async ({ request }) => {
    adminToken = await loginViaApi(request, ADMIN_EMAIL, ADMIN_PASSWORD);

    // REVIEWERs, named by the plan's user_id rules below.
    const approverIds = [
      await invite(request, approverAEmail, 'REVIEWER'),
      await invite(request, approverBEmail, 'REVIEWER'),
    ];
    const submitterId = await invite(request, submitterEmail, 'ANALYST');
    submitterToken = await loginViaApi(request, submitterEmail, USER_PASSWORD);
    approverAToken = await loginViaApi(request, approverAEmail, USER_PASSWORD);

    plan = await createReviewPlanViaApi(request, adminToken, {
      name: `E2E Review Plan AF1360 ${Date.now()}`,
      approvers: approverIds.map((userId) => ({ userId, stage: 1 })),
      minApprovalsRequired: 2,
    });
    connector = await createApiConnectorViaApi(request, adminToken, {
      name: `E2E API Connector 1360 ${Date.now()}`,
      reviewPlanId: plan.id,
    });
    await grantApiConnectorPermissionViaApi(request, adminToken, connector.id, submitterId, {
      canWrite: true,
    });
  });

  test.afterAll(async ({ request }) => {
    if (connector) await deleteApiConnectorViaApi(request, adminToken, connector.id);
    if (plan) await deleteReviewPlanViaApi(request, adminToken, plan.id);
  });

  test('names awaited approvers, then the one who approved', async ({ page, request }) => {
    if (!connector) throw new Error('connector not created in beforeAll');
    const submitted = await submitApiRequestViaApi(request, submitterToken, {
      connectorId: connector.id,
      verb: 'POST',
      requestPath: '/anything',
      justification: 'AF-1360 approver progress',
    });
    await waitForApiRequestStatus(request, adminToken, submitted.id, 'PENDING_REVIEW');

    await login(page, ADMIN_EMAIL, ADMIN_PASSWORD);
    await page.goto(`/api-requests/${submitted.id}`);

    const rows = page.locator('.af-timeline-approvers li');
    const rowA = rows.filter({ hasText: approverAEmail });
    const rowB = rows.filter({ hasText: approverBEmail });
    await expect(page.getByText('0 of 2 approvals')).toBeVisible({ timeout: 15_000 });
    await expect(rowA).toContainText('(Reviewer) — Pending');
    await expect(rowB).toContainText('(Reviewer) — Pending');

    await approveApiReviewViaApi(request, approverAToken, submitted.id);
    // API requests have no realtime push to the detail page; a reload picks the decision up.
    await page.reload();

    await expect(page.getByText('1 of 2 approvals')).toBeVisible({ timeout: 15_000 });
    await expect(rowA).toContainText('(Reviewer) — Approved');
    await expect(rowB).toContainText('(Reviewer) — Pending');
    // The decisions table names the reviewer too, and one approval of two leaves it in review.
    await expect(page.locator('.ant-table').getByText(approverAEmail)).toBeVisible();
    await expect(
      page.locator('.ant-descriptions .af-pill').getByText('Pending review', { exact: true }),
    ).toBeVisible();
  });
});
