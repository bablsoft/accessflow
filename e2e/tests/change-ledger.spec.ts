import { randomUUID } from 'node:crypto';
import { expect, test, type APIRequestContext } from '@playwright/test';
import {
  apiBase,
  createPostgresDatasource,
  createReviewPlanViaApi,
  deleteDatasource,
  executeQueryViaApi,
  loginViaApi,
  submitQueryViaApi,
  waitForQueryStatus,
  type CreatedDatasource,
} from '../helpers/datasources';
import { login } from '../helpers/login';
import { createQueryGroupViaApi, getGroupViaApi } from '../helpers/requestGroups';
import { clickTab, openEditorOnDatasource, pickSelectOption } from '../helpers/ui';

const ADMIN_EMAIL = 'e2e@accessflow.test';
const ADMIN_PASSWORD = 'E2ePassword!123';

// The e2e datasource points at AccessFlow's own database, so the spec works on a table of its own.
const TABLE = `e2e_ledger_${randomUUID().slice(0, 8)}`;

test.describe.configure({ timeout: 90_000 });

test.describe.serial('data change ledger (#1656)', () => {
  let adminToken = '';
  let datasource: CreatedDatasource | null = null;

  async function run(request: APIRequestContext, sql: string): Promise<string> {
    if (!datasource) throw new Error('datasource not created in beforeAll');
    const query = await submitQueryViaApi(request, adminToken, datasource.id, sql, '#1656 ledger');
    await waitForQueryStatus(request, adminToken, query.id, 'APPROVED');
    const outcome = await executeQueryViaApi(request, adminToken, query.id);
    expect(outcome.status).toBe('EXECUTED');
    return query.id;
  }

  test.beforeAll(async ({ request }) => {
    adminToken = await loginViaApi(request, ADMIN_EMAIL, ADMIN_PASSWORD);
    const plan = await createReviewPlanViaApi(request, adminToken, {
      name: `E2E Ledger Plan ${randomUUID()}`,
      requiresHumanApproval: false,
    });
    datasource = await createPostgresDatasource(request, adminToken, {
      name: `Postgres E2E Ledger ${randomUUID()}`,
      reviewPlanId: plan.id,
    });
    await run(request, `CREATE TABLE ${TABLE} (id INT PRIMARY KEY, owner TEXT, balance INT)`);
    await run(request, `INSERT INTO ${TABLE} VALUES (1, 'Ada', 100), (2, 'Grace', 200)`);
  });

  test.afterAll(async ({ request }) => {
    if (!datasource) return;
    // The timeout configured above does not cover hooks. Leave time for the delete after a slow drop.
    test.setTimeout(90_000);
    try {
      // The setup may have failed before it created the table.
      await run(request, `DROP TABLE IF EXISTS ${TABLE}`);
    } finally {
      await deleteDatasource(request, adminToken, datasource.id);
    }
  });

  test('an admin turns the ledger on for a datasource', async ({ page }) => {
    await login(page, ADMIN_EMAIL, ADMIN_PASSWORD);
    await page.goto(`/datasources/${datasource?.id}/settings`);
    await clickTab(page, 'Change ledger');

    const enabled = page.getByRole('switch', { name: 'Record changed values' });
    await expect(enabled).not.toBeChecked();
    await enabled.click();
    await page.getByRole('button', { name: /Save changes/ }).click();
    await page.getByRole('button', { name: 'Start recording' }).click();
    await expect(page.getByText('Change ledger settings saved')).toBeVisible();

    await page.reload();
    await expect(page.getByRole('switch', { name: 'Record changed values' })).toBeChecked();
  });

  // #1683: the submitter hears it before a reviewer is asked, not after the approval.
  test('a statement the ledger cannot record is refused when it is submitted', async ({ page }) => {
    if (!datasource) throw new Error('datasource not created in beforeAll');
    await login(page, ADMIN_EMAIL, ADMIN_PASSWORD);
    await openEditorOnDatasource(page, datasource.name);
    await page.locator('.cm-content').click();
    await page.keyboard.type(`UPDATE ${TABLE} SET balance = 1 FROM pg_class c WHERE c.oid = ${TABLE}.id`, {
      delay: 10,
    });
    await page.keyboard.press('Escape');
    await page.getByPlaceholder('Why are you running this query?').fill('e2e: #1683 join');

    const responsePromise = page.waitForResponse(
      (r) => r.request().method() === 'POST' && r.url().endsWith('/api/v1/queries'),
      { timeout: 15_000 },
    );
    await page.getByRole('button', { name: 'Submit for review' }).click();
    const response = await responsePromise;
    expect(response.status()).toBe(422);
    expect(await response.json()).toMatchObject({
      error: 'DATA_CHANGE_UNRECORDABLE',
      reason: 'UNSUPPORTED_STATEMENT',
    });
    await expect(page.getByTestId('submit-error-notice')).toContainText(
      'cannot be recorded in the data change ledger',
    );
    expect(new URL(page.url()).pathname).toBe('/editor');
  });

  test('a request group that changes rows is refused when it is submitted', async ({ request }) => {
    if (!datasource) throw new Error('datasource not created in beforeAll');
    const headers = { Authorization: `Bearer ${adminToken}` };
    const group = await createQueryGroupViaApi(request, adminToken, {
      name: `E2E ledger group ${randomUUID().slice(0, 8)}`,
      datasourceId: datasource.id,
      sql: [`SELECT * FROM ${TABLE}`, `UPDATE ${TABLE} SET balance = 1 WHERE id = 1`],
    });

    const submitted = await request.post(`${apiBase()}/api/v1/request-groups/${group.id}/submit`, {
      headers,
      data: { break_glass: false },
    });
    expect(submitted.status()).toBe(422);
    expect(await submitted.json()).toMatchObject({
      error: 'DATA_CHANGE_UNRECORDABLE',
      reason: 'REQUEST_GROUP',
    });

    expect((await getGroupViaApi(request, adminToken, group.id)).status).toBe('DRAFT');
    await request.delete(`${apiBase()}/api/v1/request-groups/${group.id}`, { headers });
  });

  test('an UPDATE keeps the values before and after', async ({ page, request }) => {
    const queryId = await run(request, `UPDATE ${TABLE} SET balance = 0 WHERE id = 1`);
    await login(page, ADMIN_EMAIL, ADMIN_PASSWORD);
    await page.goto(`/queries/${queryId}`);

    const card = page.getByTestId('data-changes-card');
    await expect(card.getByText(TABLE)).toBeVisible();
    await expect(card.getByText('Rows: 1')).toBeVisible();
    await card.getByRole('button', { name: 'Show rows' }).click();
    await expect(card.getByRole('deletion')).toHaveText('Before: 100');
    await expect(card.getByRole('insertion')).toHaveText('After: 0');
    await expect(card.getByText('Ada')).toHaveCount(0);

    await card.getByRole('switch', { name: 'Show changed columns only' }).click();
    await expect(card.getByText('Ada')).toBeVisible();
  });

  test('a batch that starts with an INSERT shows what its UPDATE changed', async ({ page, request }) => {
    const queryId = await run(
      request,
      `BEGIN; INSERT INTO ${TABLE} VALUES (3, 'Edsger', 300); UPDATE ${TABLE} SET owner = '' WHERE id = 3; COMMIT;`,
    );
    await login(page, ADMIN_EMAIL, ADMIN_PASSWORD);
    await page.goto(`/queries/${queryId}`);

    const card = page.getByTestId('data-changes-card');
    await card.getByRole('button', { name: 'Show rows' }).click();
    await expect(card.getByRole('deletion')).toHaveText('Before: Edsger');
    await expect(card.getByRole('insertion')).toHaveText('After: empty text');
  });

  test('a DELETE keeps the deleted rows', async ({ page, request }) => {
    const queryId = await run(request, `DELETE FROM ${TABLE} WHERE id = 2`);
    await login(page, ADMIN_EMAIL, ADMIN_PASSWORD);
    await page.goto(`/queries/${queryId}`);

    const card = page.getByTestId('data-changes-card');
    await expect(card.getByText('Deleted rows')).toBeVisible();
    await card.getByRole('button', { name: 'Show rows' }).click();
    await expect(card.getByText('Grace')).toBeVisible();
  });

  test('an admin deletes recorded values early, and the change stays listed', async ({ page, request }) => {
    const queryId = await run(request, `UPDATE ${TABLE} SET balance = 50 WHERE id = 1`);
    await login(page, ADMIN_EMAIL, ADMIN_PASSWORD);
    await page.goto(`/datasources/${datasource?.id}/settings`);
    await clickTab(page, 'Change ledger');

    const section = page.getByRole('region', { name: 'Delete recorded values early' });
    await section.getByLabel('Query ID').fill(queryId);
    await expect(section.getByText('Matching changes: 1, rows: 1.')).toBeVisible();
    await section.getByLabel('Reason').fill('E2E erasure follow-up');
    const dialog = page.getByRole('dialog', { name: 'Delete these recorded values?' });

    // Enter confirms a date in the picker. It must not ask about the purge without that date.
    const until = section.getByLabel('Recorded until');
    await until.fill('2020-01-02');
    await until.press('Enter');
    await expect(section.getByText('No recorded values match.')).toBeVisible();
    await expect(dialog).toHaveCount(0);
    await section.locator('.ant-picker').nth(1).hover();
    await section.locator('.ant-picker-clear').click();
    await expect(section.getByText('Matching changes: 1, rows: 1.')).toBeVisible();

    // Nor may a typed date be shown and not applied when the field is left with the mouse.
    await section.getByLabel('Recorded from').fill('2020-01-01');
    await section.getByText('Delete recorded values early').click();

    await section.getByRole('button', { name: 'Delete values' }).click();
    await expect(dialog.getByText(`Query: ${queryId}`)).toBeVisible();
    await expect(dialog.getByText('From: Jan 1, 2020, start of day')).toBeVisible();
    await expect(dialog.getByText('To: no end date')).toBeVisible();
    await dialog.getByRole('button', { name: 'Delete values' }).click();
    await expect(page.getByText('Recorded values deleted. Changes: 1, rows: 1.')).toBeVisible();

    await page.goto(`/queries/${queryId}`);
    const card = page.getByTestId('data-changes-card');
    await expect(card.getByText(TABLE)).toBeVisible();
    await expect(card.getByText(/Values deleted on/)).toBeVisible();
    await expect(card.getByRole('button', { name: 'Show rows' })).toHaveCount(0);
  });

  // #1689: the earlier tests saved the settings and purged values of this datasource.
  test('the audit log filters by the change ledger actions', async ({ page }) => {
    await login(page, ADMIN_EMAIL, ADMIN_PASSWORD);
    await page.goto(`/admin/audit-log?resource_id=${datasource?.id}`);
    const rows = page.locator('tr.ant-table-row');
    await expect(rows.filter({ hasText: 'DATASOURCE_CREATED' })).toHaveCount(1);

    const filter = page.getByRole('combobox', { name: 'Action', exact: true });
    for (const action of ['CHANGE_LEDGER_SETTINGS_UPDATED', 'DATA_CHANGE_VALUES_PURGED']) {
      await pickSelectOption(page, filter, action);
      // The text first: the previous row stays on screen while the next ones load.
      await expect(rows.getByText(action, { exact: true })).toBeVisible();
      await expect(rows).toHaveCount(1);
    }
  });
});
