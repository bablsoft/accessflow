import { randomUUID } from 'node:crypto';
import { expect, test, type APIRequestContext, type Page } from '@playwright/test';
import {
  apiBase,
  createPostgresDatasource,
  createReviewPlanViaApi,
  createUserViaApi,
  deleteDatasource,
  deleteReviewPlanViaApi,
  loginViaApi,
  submitQueryViaApi,
  waitForQueryStatus,
  type CreatedDatasource,
  type CreatedReviewPlan,
} from '../helpers/datasources';
import { createGroupViaApi, deleteGroupViaApi } from '../helpers/groups';
import { ADMIN_EMAIL, ADMIN_PASSWORD, login } from '../helpers/login';
import { activeTabPanel, pickSelectOption } from '../helpers/ui';

const PASSWORD = 'Reviewer-Pwd!123';
const SUFFIX = randomUUID().slice(0, 8);
const GROUP_NAME = `Reviewers tab group ${SUFFIX}`;

interface Reviewer {
  id: string;
  name: string;
  email: string;
  token: string;
}

async function createReviewer(
  request: APIRequestContext,
  adminToken: string,
  label: string,
): Promise<Reviewer> {
  const name = `Reviewer ${label} ${SUFFIX}`;
  const email = `reviewer-${label.toLowerCase()}-${SUFFIX}@e2e.local`;
  const { id } = await createUserViaApi(request, adminToken, {
    email,
    password: PASSWORD,
    display_name: name,
    role: 'REVIEWER',
  });
  return { id, name, email, token: await loginViaApi(request, email, PASSWORD) };
}

/** Whether `queryId` is in the reviewer's own queue: the server's answer, not the tab's. */
async function canReview(
  request: APIRequestContext,
  reviewer: Reviewer,
  queryId: string,
): Promise<boolean> {
  const res = await request.get(`${apiBase()}/api/v1/reviews/pending?size=100`, {
    headers: { Authorization: `Bearer ${reviewer.token}` },
  });
  if (!res.ok()) throw new Error(`Pending reviews failed: ${res.status()} ${await res.text()}`);
  return (await res.text()).includes(queryId);
}

async function openReviewersTab(page: Page, datasourceId: string): Promise<void> {
  await login(page);
  await page.goto(`/datasources/${datasourceId}/settings?tab=reviewers`);
  await expect(page.getByRole('button', { name: 'Add reviewer' }).first()).toBeVisible({
    timeout: 15_000,
  });
}

test.describe.configure({ timeout: 90_000 });

test.describe.serial('datasource settings — Reviewers tab', () => {
  let adminToken = '';
  let plan: CreatedReviewPlan | null = null;
  let datasource: CreatedDatasource | null = null;
  let groupId = '';
  let queryId = '';
  let anna: Reviewer;
  let boris: Reviewer;

  test.beforeAll(async ({ request }) => {
    adminToken = await loginViaApi(request, ADMIN_EMAIL, ADMIN_PASSWORD);
    anna = await createReviewer(request, adminToken, 'Anna');
    boris = await createReviewer(request, adminToken, 'Boris');
    groupId = await createGroupViaApi(request, adminToken, GROUP_NAME, [boris.id]);
    // Both are approvers in the plan, so only the assignment can tell them apart.
    plan = await createReviewPlanViaApi(request, adminToken, {
      name: `E2E Reviewers tab plan ${SUFFIX}`,
      approvers: [
        { userId: anna.id, stage: 1 },
        { userId: boris.id, stage: 1 },
      ],
    });
    datasource = await createPostgresDatasource(request, adminToken, {
      name: `Postgres E2E Reviewers ${SUFFIX}`,
      reviewPlanId: plan.id,
    });
    const query = await submitQueryViaApi(
      request,
      adminToken,
      datasource.id,
      'SELECT 1',
      'Reviewers tab e2e',
    );
    queryId = query.id;
    await waitForQueryStatus(request, adminToken, queryId, 'PENDING_REVIEW');
  });

  test.afterAll(async ({ request }) => {
    if (datasource) await deleteDatasource(request, adminToken, datasource.id);
    if (plan) await deleteReviewPlanViaApi(request, adminToken, plan.id);
    if (groupId) await deleteGroupViaApi(request, adminToken, groupId);
  });

  test('assigning a user limits review to that user', async ({ page, request }) => {
    expect(await canReview(request, anna, queryId)).toBe(true);
    expect(await canReview(request, boris, queryId)).toBe(true);

    await openReviewersTab(page, datasource!.id);
    await expect(page.getByText('No assigned reviewers')).toBeVisible();

    await page.getByRole('button', { name: 'Add reviewer' }).first().click();
    const dialog = page.getByRole('dialog', { name: 'Add reviewer' });
    await pickSelectOption(page, dialog.getByRole('combobox'), `${anna.name} (${anna.email})`);
    await dialog.getByRole('button', { name: 'Add', exact: true }).click();

    await expect(page.getByText('Reviewer added')).toBeVisible();
    await expect(dialog).toBeHidden();
    await expect(activeTabPanel(page).getByRole('row', { name: anna.name })).toBeVisible();
    await expect(page.getByRole('tab', { name: 'Reviewers · 1' })).toBeVisible();

    expect(await canReview(request, anna, queryId)).toBe(true);
    expect(await canReview(request, boris, queryId)).toBe(false);
  });

  test('adding a group lets its members review again', async ({ page, request }) => {
    await openReviewersTab(page, datasource!.id);
    await page.getByRole('button', { name: 'Add reviewer' }).first().click();
    const dialog = page.getByRole('dialog', { name: 'Add reviewer' });
    // AntD Segmented hides its radio, so click the label.
    await dialog.locator('.ant-segmented-item-label', { hasText: 'Group' }).click();
    await pickSelectOption(page, dialog.getByRole('combobox'), GROUP_NAME);
    await dialog.getByRole('button', { name: 'Add', exact: true }).click();

    await expect(dialog).toBeHidden();
    await expect(activeTabPanel(page).getByRole('row', { name: GROUP_NAME })).toBeVisible();
    await expect(page.getByRole('tab', { name: 'Reviewers · 2' })).toBeVisible();
    expect(await canReview(request, boris, queryId)).toBe(true);
  });

  test('removing reviewers hands review back to the plan', async ({ page, request }) => {
    await openReviewersTab(page, datasource!.id);

    await page.getByRole('button', { name: `Remove ${GROUP_NAME}` }).click();
    let confirm = page.getByRole('dialog', { name: `Remove ${GROUP_NAME} from the reviewers?` });
    await expect(confirm).toContainText('only by the remaining reviewers');
    await confirm.getByRole('button', { name: 'Remove' }).click();
    await expect(activeTabPanel(page).getByRole('row', { name: GROUP_NAME })).toHaveCount(0);
    expect(await canReview(request, boris, queryId)).toBe(false);

    await page.getByRole('button', { name: `Remove ${anna.name}` }).click();
    confirm = page.getByRole('dialog', { name: `Remove ${anna.name} from the reviewers?` });
    await expect(confirm).toContainText('This is the last assigned reviewer');
    await confirm.getByRole('button', { name: 'Remove' }).click();

    await expect(page.getByText('No assigned reviewers')).toBeVisible();
    expect(await canReview(request, boris, queryId)).toBe(true);
  });
});
