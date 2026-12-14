import { randomUUID } from 'node:crypto';
import { expect, test } from '@playwright/test';
import {
  acceptInvitationViaApi,
  approveQueryViaApi,
  createPostgresDatasource,
  createReviewPlanViaApi,
  deleteDatasource,
  findUserByEmailViaApi,
  inviteUserViaApi,
  loginViaApi,
  submitQueryViaApi,
  waitForInviteToken,
  waitForQueryStatus,
  type CreatedDatasource,
} from '../helpers/datasources';
import { login } from '../helpers/login';
import { findRowAcrossPages } from '../helpers/ui';

const ADMIN_EMAIL = 'e2e@accessflow.test';
const ADMIN_PASSWORD = 'E2ePassword!123';
const APPROVER_PASSWORD = 'Approver-Pwd!123';

// Two invited approvers (Mailcrab → accept) before the first assertion.
test.describe.configure({ timeout: 90_000 });

test.describe.serial('approver identity in the approval timeline (AF-1312)', () => {
  let adminToken = '';
  let approverAToken = '';
  let datasource: CreatedDatasource | null = null;
  // Invited users carry no display name here, so the timeline falls back to the email.
  const approverAEmail = `af1312-a-${randomUUID()}@e2e.local`;
  const approverBEmail = `af1312-b-${randomUUID()}@e2e.local`;

  test.beforeAll(async ({ request }) => {
    adminToken = await loginViaApi(request, ADMIN_EMAIL, ADMIN_PASSWORD);

    const ids: string[] = [];
    for (const email of [approverAEmail, approverBEmail]) {
      // REVIEWER, eligible only through the plan's user_id rules below.
      await inviteUserViaApi(request, adminToken, email, 'AF-1312 Approver', 'REVIEWER');
      const invite = await waitForInviteToken(request, email);
      await acceptInvitationViaApi(request, invite, APPROVER_PASSWORD, 'AF-1312 Approver');
      ids.push((await findUserByEmailViaApi(request, adminToken, email)).id);
    }
    approverAToken = await loginViaApi(request, approverAEmail, APPROVER_PASSWORD);

    const plan = await createReviewPlanViaApi(request, adminToken, {
      name: `E2E Review Plan AF1312 ${Date.now()}`,
      approvers: ids.map((userId) => ({ userId, stage: 1 })),
      minApprovalsRequired: 2,
    });
    datasource = await createPostgresDatasource(request, adminToken, {
      name: `Postgres E2E AF1312 ${Date.now()}`,
      reviewPlanId: plan.id,
    });
  });

  test.afterAll(async ({ request }) => {
    if (datasource) await deleteDatasource(request, adminToken, datasource.id);
  });

  test('submitter sees each approver and the first approval land without a reload', async ({
    page,
    request,
  }) => {
    if (!datasource) throw new Error('datasource not created in beforeAll');
    const query = await submitQueryViaApi(
      request,
      adminToken,
      datasource.id,
      'SELECT 1',
      'AF-1312 approver timeline',
    );
    await waitForQueryStatus(request, adminToken, query.id, 'PENDING_REVIEW');

    await login(page, ADMIN_EMAIL, ADMIN_PASSWORD);
    await page.goto(`/queries/${query.id}`);

    const rows = page.locator('.af-timeline-approvers li');
    const rowA = rows.filter({ hasText: approverAEmail });
    const rowB = rows.filter({ hasText: approverBEmail });

    await expect(page.getByText('0 of 2 approvals')).toBeVisible({ timeout: 15_000 });
    await expect(rowA).toContainText(`(Reviewer) — Pending`);
    await expect(rowB).toContainText(`(Reviewer) — Pending`);

    // First of two approvals: the query stays in review, but the timeline must
    // show it at once — pushed over the WebSocket, no reload.
    const approvalComment = `AF-1367 scoped read, fine by me ${randomUUID()}`;
    await approveQueryViaApi(request, approverAToken, query.id, approvalComment);

    await expect(page.getByText('1 of 2 approvals')).toBeVisible({ timeout: 15_000 });
    await expect(rowA).toContainText(`(Reviewer) — Approved`);
    await expect(rowB).toContainText(`(Reviewer) — Pending`);
    // The decided row says when and carries the approval's comment (AF-1367): a relative time
    // with the exact one on hover. The pending row has neither.
    await expect(rowA.locator('time')).toHaveText('just now');
    await expect(rowA.locator('time')).toHaveAttribute('title', /\d{4}/);
    await expect(rowA.getByText(`"${approvalComment}"`)).toBeVisible();
    await expect(rowB.locator('time')).toHaveCount(0);
    await expect(rowB.locator('.af-timeline-approver-comment')).toHaveCount(0);
    await expect(
      page.getByRole('heading', { level: 1 }).getByText('Pending review'),
    ).toBeVisible();
  });

  test('the second approver sees the progress and who approved on the queue row (AF-1363)', async ({
    page,
    request,
  }) => {
    if (!datasource) throw new Error('datasource not created in beforeAll');
    const query = await submitQueryViaApi(
      request,
      adminToken,
      datasource.id,
      'SELECT 1',
      'AF-1363 queue progress',
    );
    await waitForQueryStatus(request, adminToken, query.id, 'PENDING_REVIEW');

    await login(page, approverBEmail, APPROVER_PASSWORD);
    await page.goto('/reviews');

    // The row renders the full UUID, which keeps the locator off the first test's query.
    const row = page.getByRole('row').filter({ hasText: query.id });
    await findRowAcrossPages(page, row);
    await expect(row.getByTestId('review-progress')).toHaveText('0 of 2 approvals', {
      timeout: 15_000,
    });

    await approveQueryViaApi(request, approverAToken, query.id);
    // Reload rather than wait on a push: the assertion is about the row's payload.
    await page.reload();

    await expect(row.getByTestId('review-progress')).toContainText('1 of 2 approvals', {
      timeout: 15_000,
    });
    await expect(row.getByTestId('review-progress-approvers')).toHaveText(
      `Approved by ${approverAEmail}`,
    );
  });

  test('a read-all viewer outside the plan sees the approval land without a reload (AF-1366)', async ({
    page,
    request,
  }) => {
    if (!datasource) throw new Error('datasource not created in beforeAll');
    // REVIEWER holds QUERY_VIEW_ALL, but neither submitted this query nor is named by the
    // plan — the open detail page's per-query watch is the only thing that can reach them.
    const viewerEmail = `af1366-viewer-${randomUUID()}@e2e.local`;
    await inviteUserViaApi(request, adminToken, viewerEmail, 'AF-1366 Viewer', 'REVIEWER');
    const invite = await waitForInviteToken(request, viewerEmail);
    await acceptInvitationViaApi(request, invite, APPROVER_PASSWORD, 'AF-1366 Viewer');

    const query = await submitQueryViaApi(
      request,
      adminToken,
      datasource.id,
      'SELECT 1',
      'AF-1366 read-all viewer',
    );
    await waitForQueryStatus(request, adminToken, query.id, 'PENDING_REVIEW');

    await login(page, viewerEmail, APPROVER_PASSWORD);
    await page.goto(`/queries/${query.id}`);
    await expect(page.getByText('0 of 2 approvals')).toBeVisible({ timeout: 15_000 });
    // The watch frame is sent once the socket opens; wait for that before deciding. The
    // protocol has no ack, so this proves the frame left, not that the server registered it —
    // the approval's own HTTP round trip is what orders the two.
    await page.waitForFunction(
      () =>
        (
          window as unknown as { __websocketManager?: { getStatus: () => string } }
        ).__websocketManager?.getStatus() === 'open',
    );

    await approveQueryViaApi(request, approverAToken, query.id);

    await expect(page.getByText('1 of 2 approvals')).toBeVisible({ timeout: 15_000 });
    await expect(
      page.locator('.af-timeline-approvers li').filter({ hasText: approverAEmail }),
    ).toContainText('(Reviewer) — Approved');
  });
});
