import { randomUUID } from 'node:crypto';
import { expect, test } from '@playwright/test';
import {
  acceptInvitationViaApi,
  approveQueryViaApi,
  cancelQueryViaApi,
  createPostgresDatasource,
  createReviewPlanViaApi,
  createRoleViaApi,
  deleteDatasource,
  deleteRoleViaApi,
  findUserByEmailViaApi,
  inviteUserViaApi,
  loginViaApi,
  submitQueryViaApi,
  waitForInviteToken,
  waitForQueryStatus,
  type CreatedDatasource,
  type RoleSummary,
} from '../helpers/datasources';
import { login } from '../helpers/login';
import { notificationBell } from '../helpers/ui';

const ADMIN_EMAIL = 'e2e@accessflow.test';
const ADMIN_PASSWORD = 'E2ePassword!123';
const APPROVER_PASSWORD = 'Approver-Pwd!123';

// Two invited approvers (Mailcrab → accept) before the first assertion.
test.describe.configure({ timeout: 90_000 });

test.describe.serial('stage hand-over tells the next stage (AF-1365)', () => {
  let adminToken = '';
  let stageOneToken = '';
  let datasource: CreatedDatasource | null = null;
  let datasourceName = '';
  let stageTwoRole: RoleSummary | null = null;
  let queryId = '';
  const stageOneEmail = `af1365-one-${randomUUID()}@e2e.local`;
  const stageTwoEmail = `af1365-two-${randomUUID()}@e2e.local`;

  test.beforeAll(async ({ request }) => {
    adminToken = await loginViaApi(request, ADMIN_EMAIL, ADMIN_PASSWORD);

    // The stage-two approver's inbox is asserted empty and then exactly one, so it must be
    // isolated: a custom QUERY_REVIEW role keeps it out of every system-role fan-out other
    // specs trigger in parallel (API requests notify all REVIEWERs). Stage one is never asserted.
    stageTwoRole = await createRoleViaApi(
      request,
      adminToken,
      `AF-1365 stage two ${randomUUID()}`,
      ['QUERY_REVIEW'],
      'reviews-stage-handover.spec.ts — isolated inbox owner',
    );
    const ids: string[] = [];
    for (const email of [stageOneEmail, stageTwoEmail]) {
      if (email === stageTwoEmail) {
        await inviteUserViaApi(request, adminToken, email, 'AF-1365 Approver', null, stageTwoRole.id);
      } else {
        await inviteUserViaApi(request, adminToken, email, 'AF-1365 Approver', 'REVIEWER');
      }
      const invite = await waitForInviteToken(request, email);
      await acceptInvitationViaApi(request, invite, APPROVER_PASSWORD, 'AF-1365 Approver');
      ids.push((await findUserByEmailViaApi(request, adminToken, email)).id);
    }
    stageOneToken = await loginViaApi(request, stageOneEmail, APPROVER_PASSWORD);

    const plan = await createReviewPlanViaApi(request, adminToken, {
      name: `E2E Review Plan AF1365 ${Date.now()}`,
      approvers: ids.map((userId, index) => ({ userId, stage: index + 1 })),
      minApprovalsRequired: 1,
    });
    datasourceName = `Postgres E2E AF1365 ${Date.now()}`;
    datasource = await createPostgresDatasource(request, adminToken, {
      name: datasourceName,
      reviewPlanId: plan.id,
    });
  });

  test.afterAll(async ({ request }) => {
    // Leave the shared review queue as we found it — the query is still PENDING_REVIEW.
    if (queryId) await cancelQueryViaApi(request, adminToken, queryId);
    if (datasource) await deleteDatasource(request, adminToken, datasource.id);
    if (stageTwoRole) await deleteRoleViaApi(request, adminToken, stageTwoRole.id).catch(() => {});
  });

  test('the stage-two approver is notified once stage one approves', async ({ page, request }) => {
    if (!datasource) throw new Error('datasource not created in beforeAll');
    const query = await submitQueryViaApi(
      request,
      adminToken,
      datasource.id,
      'SELECT 1',
      'AF-1365 stage hand-over',
    );
    queryId = query.id;
    await waitForQueryStatus(request, adminToken, query.id, 'PENDING_REVIEW');

    await login(page, stageTwoEmail, APPROVER_PASSWORD);
    const handOver = page.getByText(`A query on ${datasourceName} has reached your review stage`);

    // Stage one is still open: nothing has been sent to stage two yet.
    const bell = notificationBell(page);
    await bell.click();
    await expect(page.getByText('No notifications yet.')).toBeVisible({ timeout: 15_000 });
    await page.keyboard.press('Escape');

    await approveQueryViaApi(request, stageOneToken, query.id);

    // Delivered after commit and pushed over the WebSocket — no reload. The badge proves the
    // push landed before the panel is reopened.
    await expect(page.locator('.ant-badge-count')).toHaveText('1', { timeout: 20_000 });
    await bell.click();
    await expect(handOver).toBeVisible({ timeout: 20_000 });

    // The row leads to the queue, where the request is now this approver's to decide.
    await handOver.click();
    await expect(page).toHaveURL(/\/reviews\?tab=queries/);
    // Named by user id on a run-unique plan, so this queue holds only this row.
    await expect(page.getByText(query.id, { exact: true })).toBeVisible({ timeout: 15_000 });
  });
});
