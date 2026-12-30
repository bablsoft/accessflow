import { randomUUID } from 'node:crypto';
import { expect, test, type Page } from '@playwright/test';
import {
  acceptInvitationViaApi,
  createPostgresDatasource,
  deleteDatasource,
  findUserByEmailViaApi,
  grantPermissionViaApi,
  inviteUserViaApi,
  loginViaApi,
  waitForInviteToken,
  type CreatedDatasource,
} from '../helpers/datasources';
import { ADMIN_EMAIL, ADMIN_PASSWORD, login } from '../helpers/login';
import { openEditorOnDatasource } from '../helpers/ui';

const ANALYST_PASSWORD = 'Analyst-Pwd!123';
const GRANTED_TABLE = 'public.datasources';
const REFUSED_TABLE = 'public.users';
const DENIED_TABLE = 'public.audit_log';

// In-context access requests (#1450): the places where a user finds out they lack access lead to
// the request form, filled in from the refusal. Two invited analysts, so nothing here depends on
// the seeded admin or on another spec's grants.
test.describe.configure({ timeout: 120_000 });

async function typeInEditor(page: Page, sql: string): Promise<void> {
  await page.locator('.cm-content').click();
  await page.keyboard.type(sql, { delay: 20 });
  // Autocompletion opens while typing; close it before anything else is clicked.
  await page.keyboard.press('Escape');
}

test.describe('in-context access requests (#1450)', () => {
  let adminAccessToken = '';
  let datasource: CreatedDatasource | null = null;
  let deniedDatasource: CreatedDatasource | null = null;
  let grantedAnalyst = '';
  let newAnalyst = '';

  async function inviteAnalyst(
    request: Parameters<typeof loginViaApi>[0],
    label: string,
  ): Promise<{ email: string; id: string }> {
    const email = `af1450-${label}-${randomUUID()}@e2e.local`;
    await inviteUserViaApi(request, adminAccessToken, email, `AF-1450 ${label}`, 'ANALYST');
    const token = await waitForInviteToken(request, email);
    await acceptInvitationViaApi(request, token, ANALYST_PASSWORD, `AF-1450 ${label}`);
    const { id } = await findUserByEmailViaApi(request, adminAccessToken, email);
    return { email, id };
  }

  test.beforeAll(async ({ request }) => {
    adminAccessToken = await loginViaApi(request, ADMIN_EMAIL, ADMIN_PASSWORD);
    datasource = await createPostgresDatasource(request, adminAccessToken, {
      name: `Postgres E2E AF1450 ${Date.now()}`,
    });

    const granted = await inviteAnalyst(request, 'granted');
    grantedAnalyst = granted.email;
    // Read on one table, for a day: a query on any other table is refused, and an approved access
    // request would replace this grant rather than add to it.
    await grantPermissionViaApi(request, adminAccessToken, datasource.id, granted.id, {
      allowedTables: [GRANTED_TABLE],
      expiresAt: new Date(Date.now() + 24 * 60 * 60 * 1000).toISOString(),
    });

    // A second datasource where one table is denied: no access request can lift a denial.
    deniedDatasource = await createPostgresDatasource(request, adminAccessToken, {
      name: `Postgres E2E AF1450 denied ${Date.now()}`,
    });
    await grantPermissionViaApi(request, adminAccessToken, deniedDatasource.id, granted.id, {
      allowedSchemas: ['public'],
      deniedTables: [DENIED_TABLE],
      expiresAt: new Date(Date.now() + 24 * 60 * 60 * 1000).toISOString(),
    });

    newAnalyst = (await inviteAnalyst(request, 'new')).email;
  });

  test.afterAll(async ({ request }) => {
    for (const ds of [datasource, deniedDatasource]) {
      if (ds) await deleteDatasource(request, adminAccessToken, ds.id);
    }
  });

  test('a refused query leads to a request that already names what was refused', async ({ page }) => {
    if (!datasource) throw new Error('beforeAll did not create the datasource');

    await login(page, grantedAnalyst, ANALYST_PASSWORD);
    await openEditorOnDatasource(page, datasource.name);
    await expect(page.getByRole('link', { name: 'Missing a table? Request access' })).toBeVisible();

    await typeInEditor(page, `SELECT id FROM ${REFUSED_TABLE}`);
    await page.getByRole('button', { name: 'Submit for review' }).click();

    const refusal = page.getByTestId('access-denied-alert');
    await expect(refusal).toBeVisible({ timeout: 15_000 });
    await expect(refusal).toContainText(REFUSED_TABLE);
    await refusal.getByRole('button', { name: 'Request access' }).click();

    await expect(page.getByRole('heading', { name: 'Request access', exact: true })).toBeVisible();
    // The link carries identifiers and names, never the statement.
    expect(page.url()).toContain(`datasource_id=${datasource.id}`);
    expect(page.url()).not.toMatch(/select/i);

    const form = page.locator('form#access-request');
    await expect(form).toContainText(datasource.name, { timeout: 15_000 });
    await expect(form.getByTestId('access-replaces-current')).toBeVisible();
    await expect(form.getByRole('checkbox', { name: 'Read' })).toBeChecked();
    await expect(form.getByRole('checkbox', { name: 'Write' })).not.toBeChecked();
    // The table that was refused, and the one the current grant already covers.
    await expect(form).toContainText(REFUSED_TABLE);
    await expect(form).toContainText(GRANTED_TABLE);
    await expect(form.getByLabel('Justification')).toHaveValue(new RegExp(REFUSED_TABLE));
    // The grant being replaced has a day left, so the request does not default to four hours.
    await expect(form).toContainText('1 day');

    await form.getByRole('button', { name: 'Submit request' }).click();
    await expect(page.getByText('Access request submitted')).toBeVisible({ timeout: 15_000 });
    await expect(page.getByText('Pending', { exact: true }).first()).toBeVisible({
      timeout: 15_000,
    });
  });

  test('a refusal no request can fix says so and offers no button', async ({ page }) => {
    if (!deniedDatasource) throw new Error('beforeAll did not create the denied datasource');

    await login(page, grantedAnalyst, ANALYST_PASSWORD);
    await openEditorOnDatasource(page, deniedDatasource.name);
    await typeInEditor(page, `SELECT id FROM ${DENIED_TABLE}`);
    await page.getByRole('button', { name: 'Submit for review' }).click();

    const refusal = page.getByTestId('access-denied-alert');
    await expect(refusal).toBeVisible({ timeout: 15_000 });
    await expect(refusal).toContainText(DENIED_TABLE);
    await expect(refusal).toContainText('Ask an administrator');
    await expect(refusal.getByRole('button', { name: 'Request access' })).toHaveCount(0);
  });

  test('an analyst with no datasource is pointed at the request form', async ({ page }) => {
    await login(page, newAnalyst, ANALYST_PASSWORD);
    await page.goto('/editor');

    await expect(page.getByText('No datasource to query')).toBeVisible({ timeout: 15_000 });
    await expect(page.getByText(/You do not have access to any datasource yet/)).toBeVisible();
    await expect(page.getByText(/add one to get started/)).toHaveCount(0);

    await page.getByRole('button', { name: 'Request access' }).click();
    await expect(page.getByRole('heading', { name: 'Request access', exact: true })).toBeVisible();
    await expect(page.locator('form#access-request')).toBeVisible();
  });
});
