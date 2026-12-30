import { randomUUID } from 'node:crypto';
import { expect, test, type APIRequestContext, type Page } from '@playwright/test';
import {
  acceptInvitationViaApi,
  cancelQueryViaApi,
  createPostgresDatasource,
  createReviewPlanViaApi,
  createRoleViaApi,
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
import { createSavedViewViaApi } from '../helpers/savedViews';

// #1507: named views of the queries list, the audit log and the query review queue. Views and hidden
// columns belong to a user, so each test signs in as one of its own.

const PASSWORD = 'Views-Pwd!123';

test.describe.configure({ timeout: 90_000 });

/** A new user holding a role of their own with exactly `permissions`. */
async function provisionUser(
  request: APIRequestContext,
  adminToken: string,
  permissions: string[],
): Promise<{ id: string; email: string }> {
  const suffix = randomUUID();
  const email = `af1507-${suffix}@e2e.local`;
  const role = await createRoleViaApi(request, adminToken, `AF-1507 ${suffix}`, permissions);
  await inviteUserViaApi(request, adminToken, email, 'AF-1507 user', null, role.id);
  const invite = await waitForInviteToken(request, email);
  await acceptInvitationViaApi(request, invite, PASSWORD, 'AF-1507 user');
  const { id } = await findUserByEmailViaApi(request, adminToken, email);
  return { id, email };
}

const picker = (page: Page) => page.locator('.af-saved-views .ant-select');

async function choose(page: Page, combobox: string, option: string): Promise<void> {
  await page.getByRole('combobox', { name: combobox, exact: true }).click();
  await page
    .locator('.ant-select-dropdown:not(.ant-select-dropdown-hidden) .ant-select-item-option')
    .filter({ hasText: new RegExp(`^${option}`) })
    .click();
}

/** Opens the list of views and waits for `option`, which shows only once the server has answered. */
async function seeView(page: Page, option: RegExp): Promise<void> {
  await page.getByRole('combobox', { name: 'Saved views' }).click();
  await expect(
    page.locator('.ant-select-dropdown .ant-select-item-option').filter({ hasText: option }),
  ).toBeVisible();
  await page.keyboard.press('Escape');
}

async function viewAction(page: Page, name: string): Promise<void> {
  await page.getByRole('button', { name: 'View actions' }).click();
  await page.getByRole('menuitem', { name }).click();
}

async function saveAs(page: Page, name: string): Promise<void> {
  await viewAction(page, 'Save as new view');
  const dialog = page.getByRole('dialog').filter({ hasText: 'Save as new view' });
  await dialog.getByLabel('Name').fill(name);
  await dialog.getByRole('button', { name: 'Save' }).click();
  await expect(dialog).toBeHidden();
  await expect(picker(page)).toHaveText(name);
}

test('queries list: save, apply, change and default a view; "All" outlives Back', async ({
  page,
  request,
}) => {
  const adminToken = await loginViaApi(request, ADMIN_EMAIL, ADMIN_PASSWORD);
  const user = await provisionUser(request, adminToken, ['QUERY_SUBMIT_SELECT']);
  const datasource = await createPostgresDatasource(request, adminToken, {
    name: `Postgres E2E AF1507 ${Date.now()}`,
  });
  await grantPermissionViaApi(request, adminToken, datasource.id, user.id, { canRead: true });
  const token = await loginViaApi(request, user.email, PASSWORD);
  const { id } = await submitQueryViaApi(request, token, datasource.id, 'SELECT 1');
  try {
    await waitForQueryStatus(request, token, id, 'PENDING_REVIEW');

    await login(page, user.email, PASSWORD);
    await page.goto('/queries');
    const row = page.locator('tr.ant-table-row').filter({ hasText: id.slice(0, 8) });
    const submitter = page.getByRole('columnheader', { name: 'Submitter' });
    await expect(row).toBeVisible({ timeout: 15_000 });

    await choose(page, 'Status', 'Pending review');
    await choose(page, 'Type', 'Select');
    await page.getByRole('button', { name: /Columns/ }).click();
    await page.getByRole('checkbox', { name: 'Submitter' }).uncheck();
    await page.keyboard.press('Escape');
    await saveAs(page, 'My pending reads');

    await choose(page, 'Saved views', 'All');
    await expect(page).toHaveURL(/\/queries$/);
    await expect(submitter).toBeVisible();
    await page.reload();
    await expect(row).toBeVisible({ timeout: 15_000 });
    await choose(page, 'Saved views', 'My pending reads');
    await expect(page).toHaveURL(/\?status=PENDING_REVIEW&query_type=SELECT$/);
    await expect(submitter).toHaveCount(0);

    await choose(page, 'Type', 'All types');
    await expect(picker(page)).toContainText('Modified');
    await viewAction(page, 'Update “My pending reads”');
    await expect(picker(page)).toHaveText('My pending reads');

    await viewAction(page, 'Set as default');
    await seeView(page, /^My pending reads\s*Default$/);
    await page.goto('/dashboard');
    await page.goto('/queries');
    await expect(page).toHaveURL(/\?status=PENDING_REVIEW$/);
    await expect(picker(page)).toHaveText('My pending reads');

    await choose(page, 'Saved views', 'All');
    await expect(page).toHaveURL(/\/queries$/);
    await row.click();
    await page.waitForURL(`**/queries/${id}`);
    await page.goBack();
    await expect(row).toBeVisible();
    await expect(page).toHaveURL(/\/queries$/);
    await expect(picker(page)).toHaveText('All');

    await choose(page, 'Saved views', 'My pending reads');
    await expect(picker(page)).toHaveText('My pending reads');
    await viewAction(page, 'Rename view');
    const rename = page.getByRole('dialog').filter({ hasText: 'Rename view' });
    await rename.getByLabel('Name').fill('Waiting');
    await rename.getByRole('button', { name: 'Save' }).click();
    await expect(picker(page)).toHaveText('Waiting');
    await viewAction(page, 'Delete');
    const confirm = page.getByRole('dialog').filter({ hasText: 'Delete this view?' });
    await confirm.getByRole('button', { name: 'Delete' }).click();
    await expect(picker(page)).toHaveText('Saved views');
    await expect(page).toHaveURL(/\?status=PENDING_REVIEW$/);
  } finally {
    // A query left pending would show up in the review queues of other specs.
    await cancelQueryViaApi(request, token, id);
    await deleteDatasource(request, adminToken, datasource.id);
  }
});

test('audit log: a link to one actor wins over the default view', async ({ page, request }) => {
  const adminToken = await loginViaApi(request, ADMIN_EMAIL, ADMIN_PASSWORD);
  const auditor = await provisionUser(request, adminToken, ['AUDIT_LOG_VIEW']);
  const token = await loginViaApi(request, auditor.email, PASSWORD);
  await createSavedViewViaApi(request, token, {
    list: 'audit_log',
    name: 'Sign-ins',
    isDefault: true,
    state: { v: 1, filters: { action: 'USER_LOGIN' }, sort: 'createdAt,asc', hidden_columns: [] },
  });

  await login(page, auditor.email, PASSWORD);
  await page.goto('/admin/audit-log');
  await expect(page).toHaveURL(/\?action=USER_LOGIN&sort=createdAt(,|%2C)asc$/);
  await expect(picker(page)).toHaveText('Sign-ins');

  await page.goto(`/admin/audit-log?actor_id=${auditor.id}`);
  await expect(page.getByLabel('Actor user id')).toHaveValue(auditor.id);
  await seeView(page, /^Sign-ins/);
  await expect(picker(page)).toHaveText('Saved views');
  await expect(page).toHaveURL(new RegExp(`\\?actor_id=${auditor.id}$`));
});

test('review queue: "oldest first" is saved and applied again', async ({ page, request }) => {
  const adminToken = await loginViaApi(request, ADMIN_EMAIL, ADMIN_PASSWORD);
  const reviewer = await provisionUser(request, adminToken, ['QUERY_REVIEW']);
  const plan = await createReviewPlanViaApi(request, adminToken, {
    name: `E2E Review Plan AF1507 ${Date.now()}`,
    approvers: [{ userId: reviewer.id, stage: 1 }],
  });
  const datasource = await createPostgresDatasource(request, adminToken, {
    name: `Postgres E2E AF1507 review ${Date.now()}`,
    reviewPlanId: plan.id,
  });
  const { id } = await submitQueryViaApi(request, adminToken, datasource.id, 'SELECT 1');
  try {
    await waitForQueryStatus(request, adminToken, id, 'PENDING_REVIEW');
    await login(page, reviewer.email, PASSWORD);
    await page.goto('/reviews?tab=queries');
    const created = page.getByRole('columnheader', { name: /^Created/ });
    await created.click({ timeout: 15_000 });
    await expect(created).toHaveAttribute('aria-sort', 'ascending');
    await saveAs(page, 'Oldest first');

    await choose(page, 'Saved views', 'All');
    await expect(created).toHaveAttribute('aria-sort', 'descending');
    await page.reload();
    await choose(page, 'Saved views', 'Oldest first');
    await expect(created).toHaveAttribute('aria-sort', 'ascending');
    await expect(page).toHaveURL(/\?tab=queries&sort=createdAt(,|%2C)asc$/);
    await expect(page.getByText(id.slice(0, 8), { exact: true })).toBeVisible();
  } finally {
    await cancelQueryViaApi(request, adminToken, id);
    await deleteDatasource(request, adminToken, datasource.id);
    await deleteReviewPlanViaApi(request, adminToken, plan.id);
  }
});
