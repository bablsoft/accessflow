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
  approveDeploymentViaApi,
  createDeploymentEnvironmentViaApi,
  createDeploymentPipelineViaApi,
  deleteDeploymentPipelineViaApi,
  triggerDeploymentViaApi,
  waitForDeploymentStatus,
  type CreatedDeploymentPipeline,
} from '../helpers/deployments';
import { login } from '../helpers/login';

const ADMIN_EMAIL = 'e2e@accessflow.test';
const ADMIN_PASSWORD = 'E2ePassword!123';
const USER_PASSWORD = 'Approver-Pwd!123';

// Two invited users (Mailcrab → accept) before the first assertion.
test.describe.configure({ timeout: 120_000 });

test.describe.serial('approver identity on the deployment timeline (AF-1361)', () => {
  let adminToken = '';
  let approverAToken = '';
  let pipeline: CreatedDeploymentPipeline | null = null;
  let plan: CreatedReviewPlan | null = null;
  // Invited users carry no display name here, so the page falls back to the email.
  const approverAEmail = `af1361-a-${randomUUID()}@e2e.local`;
  const approverBEmail = `af1361-b-${randomUUID()}@e2e.local`;

  async function invite(
    request: Parameters<typeof loginViaApi>[0],
    email: string,
  ): Promise<string> {
    await inviteUserViaApi(request, adminToken, email, 'AF-1361 User', 'REVIEWER');
    const token = await waitForInviteToken(request, email);
    await acceptInvitationViaApi(request, token, USER_PASSWORD, 'AF-1361 User');
    return (await findUserByEmailViaApi(request, adminToken, email)).id;
  }

  test.beforeAll(async ({ request }) => {
    adminToken = await loginViaApi(request, ADMIN_EMAIL, ADMIN_PASSWORD);

    // REVIEWERs, named by the plan's user_id rules below.
    const approverIds = [await invite(request, approverAEmail), await invite(request, approverBEmail)];
    approverAToken = await loginViaApi(request, approverAEmail, USER_PASSWORD);

    plan = await createReviewPlanViaApi(request, adminToken, {
      name: `E2E Review Plan AF1361 ${Date.now()}`,
      approvers: approverIds.map((userId) => ({ userId, stage: 1 })),
      minApprovalsRequired: 2,
    });
    // AI disabled so the trigger lands deterministically in PENDING_REVIEW.
    pipeline = await createDeploymentPipelineViaApi(request, adminToken, {
      name: `e2e-deploy-1361-${Date.now()}`,
      provider: 'GITHUB_ACTIONS',
      aiAnalysisEnabled: false,
    });
    // The plan sits on the environment — the override the review service resolves first.
    await createDeploymentEnvironmentViaApi(request, adminToken, pipeline.id, {
      name: 'production',
      requiredApprovals: 2,
      reviewPlanId: plan.id,
    });
  });

  test.afterAll(async ({ request }) => {
    if (pipeline) {
      try {
        await deleteDeploymentPipelineViaApi(request, adminToken, pipeline.id);
      } catch (err) {
        // Requests created by the test may reference the pipeline; unique names keep reruns safe.
        // eslint-disable-next-line no-console
        console.warn(`deployment pipeline cleanup skipped: ${String(err)}`);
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

  test('names awaited approvers, then the one who approved', async ({ page, request }) => {
    if (!pipeline) throw new Error('pipeline not created in beforeAll');
    // The admin submits (admins need no can_trigger grant) and watches the request.
    const triggered = await triggerDeploymentViaApi(request, adminToken, {
      pipelineId: pipeline.id,
      environment: 'production',
      version: `3.1.0-${Date.now()}`,
      externalRunId: `run-${Date.now()}`,
      justification: 'AF-1361 approver timeline',
    });
    await waitForDeploymentStatus(request, adminToken, triggered.id, 'PENDING_REVIEW');

    await login(page, ADMIN_EMAIL, ADMIN_PASSWORD);
    await page.goto(`/deployments/${triggered.id}`);

    const rows = page.locator('.af-timeline-approvers li');
    const rowA = rows.filter({ hasText: approverAEmail });
    const rowB = rows.filter({ hasText: approverBEmail });
    // The approvals card prints the same count, so read it from the timeline's review step.
    const reviewStep = page.locator('.af-timeline-approvers').locator('xpath=..');
    await expect(rowA).toContainText('(Reviewer) — Pending', { timeout: 15_000 });
    await expect(rowB).toContainText('(Reviewer) — Pending');
    await expect(reviewStep).toContainText('0 of 2 approvals');

    const approved = await approveDeploymentViaApi(request, approverAToken, triggered.id, 'lgtm');
    expect(approved.ok).toBe(true);
    // An approval that leaves the request in review pushes no realtime event; reload to see it.
    await page.reload();

    await expect(rowA).toContainText('(Reviewer) — Approved', { timeout: 15_000 });
    await expect(rowB).toContainText('(Reviewer) — Pending');
    await expect(reviewStep).toContainText('1 of 2 approvals');
    // The decisions table names the reviewer with their role too.
    await expect(
      page.getByRole('row').filter({ hasText: approverAEmail }).getByText('(Reviewer)'),
    ).toBeVisible();
  });
});
