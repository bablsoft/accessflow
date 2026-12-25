import { randomUUID } from 'node:crypto';
import { expect, test, type APIRequestContext, type Page } from '@playwright/test';
import {
  apiBase,
  createPostgresDatasource,
  createReviewPlanViaApi,
  createUserViaApi,
  listAiConfigsViaApi,
  loginViaApi,
  type CreatedDatasource,
} from '../helpers/datasources';
import { login } from '../helpers/login';
import { openEditorOnDatasource } from '../helpers/ui';

// #580: the query lifecycle on an installation without any AI configuration.
//
// Runs on the setup-variant stack (docker-compose.e2e.setup.yml), the only one that has none.
// auth-setup-wizard.spec.ts runs first and creates the admin; when this file runs alone it
// completes the first-run setup itself.

const ADMIN_EMAIL = 'setup-admin@e2e.local';
const ADMIN_PASSWORD = 'SetupAdmin!123';
const REVIEWER_PASSWORD = 'Reviewer-Pwd!123';

// Changes nothing, and is an UPDATE on purpose: the wizard spec leaves a preset behind that
// auto-approves reads and rejects writes without a WHERE.
const SQL = 'UPDATE organizations SET name = name WHERE 1 = 0';

test.describe.configure({ timeout: 90_000 });

async function ensureAdmin(request: APIRequestContext): Promise<void> {
  const status = await request.get(`${apiBase()}/api/v1/auth/setup-status`);
  const { setup_required: required } = (await status.json()) as { setup_required: boolean };
  if (!required) return;
  const res = await request.post(`${apiBase()}/api/v1/auth/setup`, {
    data: {
      organization_name: 'No AI Org',
      email: ADMIN_EMAIL,
      display_name: 'Setup Admin',
      password: ADMIN_PASSWORD,
      governs_apis: false,
      governs_deployments: false,
    },
  });
  expect(res.ok(), await res.text()).toBe(true);
}

/** Collects failures on the way, so a page that recovers is caught too. A 4xx outside AI is normal. */
function collectProblems(page: Page): string[] {
  const problems: string[] = [];
  page.on('response', (res) => {
    if (res.status() >= 500 || (res.status() >= 400 && /analy|generate/.test(res.url()))) {
      problems.push(`${res.status()} ${res.request().method()} ${res.url()}`);
    }
  });
  page.on('pageerror', (err) => problems.push(`page error: ${err.message}`));
  return problems;
}

test.describe.serial('query lifecycle without AI (#580)', () => {
  let adminToken = '';
  let reviewerEmail = '';
  let datasource: CreatedDatasource;

  test.beforeAll(async ({ request }) => {
    await ensureAdmin(request);
    adminToken = await loginViaApi(request, ADMIN_EMAIL, ADMIN_PASSWORD);
    expect(await listAiConfigsViaApi(request, adminToken)).toEqual([]);

    reviewerEmail = `no-ai-reviewer-${randomUUID()}@e2e.local`;
    const reviewer = await createUserViaApi(request, adminToken, {
      email: reviewerEmail,
      password: REVIEWER_PASSWORD,
      display_name: 'No AI Reviewer',
      role: 'REVIEWER',
    });
    const plan = await createReviewPlanViaApi(request, adminToken, {
      name: `No AI plan ${Date.now()}`,
      approvers: [{ userId: reviewer.id, stage: 1 }],
    });
    datasource = await createPostgresDatasource(request, adminToken, {
      name: `No AI ${Date.now()}`,
      reviewPlanId: plan.id,
    });
  });

  test('submit, review, approve and execute', async ({ browser }) => {
    const submitterCtx = await browser.newContext();
    const reviewerCtx = await browser.newContext();
    try {
      // ── The editor offers no AI analysis and explains why ──────────────────
      const submitter = await submitterCtx.newPage();
      const submitterProblems = collectProblems(submitter);
      await login(submitter, ADMIN_EMAIL, ADMIN_PASSWORD);
      await openEditorOnDatasource(submitter, datasource.name);
      await expect(submitter.getByText(/AI analysis is not available for this datasource/)).toBeVisible();
      await expect(submitter.getByRole('button', { name: /Analyze/ })).toHaveCount(0);

      await submitter.locator('.cm-content').click();
      await submitter.keyboard.type(SQL, { delay: 20 });
      await submitter.keyboard.press('Escape');
      await submitter
        .getByPlaceholder('Why are you running this query?')
        .fill('#580 lifecycle without AI');
      await submitter.getByRole('button', { name: 'Submit for review' }).click();
      await submitter.waitForURL(/\/queries\/[0-9a-f-]{36}$/, { timeout: 15_000 });
      const queryId = submitter.url().split('/').pop()!;

      // ── The query reaches review, with the analysis marked as skipped ──────
      const heading = submitter.getByRole('heading', { level: 1 });
      await expect(heading.getByText('Pending review')).toBeVisible({ timeout: 15_000 });
      await expect(submitter.getByText('AI analysis (skipped)')).toBeVisible();
      await expect(submitter.getByText('Awaiting analysis…')).toHaveCount(0);

      // ── The reviewer sees no made-up risk level, and approves ──────────────
      const reviewer = await reviewerCtx.newPage();
      const reviewerProblems = collectProblems(reviewer);
      await login(reviewer, reviewerEmail, REVIEWER_PASSWORD);
      await expect(reviewer.getByText('AI N/A').first()).toBeVisible({ timeout: 15_000 });
      await reviewer.goto('/reviews');
      const row = reviewer.getByRole('row').filter({ hasText: queryId });
      await row.getByRole('button', { name: 'Approve' }).click();
      await expect(reviewer.getByText('Approved · forwarded to execution')).toBeVisible();

      // ── The submitter executes ─────────────────────────────────────────────
      await submitter.reload();
      await expect(heading.getByText('Approved')).toBeVisible({ timeout: 15_000 });
      await submitter.getByRole('button', { name: 'Execute now' }).click();
      await expect(heading.getByText('Executed')).toBeVisible({ timeout: 15_000 });

      expect(submitterProblems).toEqual([]);
      expect(reviewerProblems).toEqual([]);
    } finally {
      await submitterCtx.close();
      await reviewerCtx.close();
    }
  });

  test('the analyze endpoint names the reason instead of failing', async ({ request }) => {
    const res = await request.post(`${apiBase()}/api/v1/queries/analyze`, {
      headers: { Authorization: `Bearer ${adminToken}` },
      data: { datasource_id: datasource.id, sql: SQL },
    });

    expect(res.status()).toBe(409);
    expect(((await res.json()) as { error: string }).error).toBe('AI_ANALYSIS_DISABLED');
  });
});
