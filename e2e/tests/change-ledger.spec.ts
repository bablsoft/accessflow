import { randomUUID } from 'node:crypto';
import { expect, test, type APIRequestContext } from '@playwright/test';
import {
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
import { clickTab } from '../helpers/ui';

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
    await run(request, `DROP TABLE ${TABLE}`);
    await deleteDatasource(request, adminToken, datasource.id);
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
});
