import { expect, test } from '@playwright/test';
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

const ADMIN_EMAIL = 'e2e@accessflow.test';
const ADMIN_PASSWORD = 'E2ePassword!123';

const SQL =
  "SELECT * FROM (VALUES (10, 'pear'), (9, 'apple'), (100, 'plum')) AS fruit(qty, name)";

test.describe.configure({ timeout: 60_000 });

test.describe.serial('results grid (#1500)', () => {
  let adminToken = '';
  let datasource: CreatedDatasource | null = null;
  let queryId = '';

  test.beforeAll(async ({ request }) => {
    adminToken = await loginViaApi(request, ADMIN_EMAIL, ADMIN_PASSWORD);
    // No human approval, so the query needs no second user: reviewing is not the subject here.
    const plan = await createReviewPlanViaApi(request, adminToken, {
      name: `E2E Grid Plan ${Date.now()}`,
      requiresHumanApproval: false,
    });
    datasource = await createPostgresDatasource(request, adminToken, {
      name: `Postgres E2E Grid ${Date.now()}`,
      reviewPlanId: plan.id,
    });
    const submitted = await submitQueryViaApi(request, adminToken, datasource.id, SQL);
    await waitForQueryStatus(request, adminToken, submitted.id, 'APPROVED');
    const outcome = await executeQueryViaApi(request, adminToken, submitted.id);
    expect(outcome.status).toBe('EXECUTED');
    queryId = submitted.id;
  });

  test.afterAll(async ({ request }) => {
    if (datasource) await deleteDatasource(request, adminToken, datasource.id);
  });

  test('sorts, filters, pins and copies the page on screen without another request', async ({
    page,
    context,
  }) => {
    await context.grantPermissions(['clipboard-read', 'clipboard-write']);
    let resultRequests = 0;
    page.on('request', (r) => {
      if (/\/results\?/.test(r.url())) resultRequests += 1;
    });
    const clipboard = () => page.evaluate(() => navigator.clipboard.readText());

    await login(page, ADMIN_EMAIL, ADMIN_PASSWORD);
    await page.goto(`/queries/${queryId}`);

    const rows = page.locator('.af-result-grid tr.ant-table-row');
    const firstRow = rows.first().locator('td[data-grid-cell]');
    await expect(rows).toHaveCount(3, { timeout: 15_000 });
    await expect(firstRow).toHaveText(['10', 'pear']);

    // Numbers are ordered by value, not as text.
    await page.getByRole('columnheader', { name: 'qty' }).click();
    await expect(firstRow).toHaveText(['9', 'apple']);
    const notice = page.getByText(/apply to the \d+ of \d+ rows on this page/);
    await expect(notice).toContainText('3 of 3');

    await page.getByRole('button', { name: 'Filter name' }).click();
    await page.getByRole('textbox', { name: 'Filter name' }).fill('pl');
    await page.keyboard.press('Enter');
    await expect(rows).toHaveCount(2);
    await expect(notice).toContainText('2 of 3');

    await page.getByRole('button', { name: 'Options for column name' }).click();
    await page.getByRole('menuitem', { name: 'Pin to the left' }).click();
    await expect(page.getByRole('columnheader', { name: 'name' })).toHaveCSS('position', 'sticky');
    await expect(page.getByRole('button', { name: 'Options for column name' })).toBeFocused();
    await expect(firstRow).toHaveText(['apple', '9']);

    // Copy a cell with the keyboard only: one step right of the focused cell.
    await firstRow.first().click();
    await page.keyboard.press('ArrowRight');
    await page.keyboard.press('ControlOrMeta+c');
    await expect(page.getByText('Copied', { exact: true }).first()).toBeVisible();
    expect(await clipboard()).toBe('9');

    // A row is copied in the order on screen.
    await rows.nth(1).getByRole('button', { name: 'Copy row' }).click();
    await expect.poll(clipboard).toBe('plum\t100');

    await firstRow.first().click({ button: 'right' });
    await page.getByRole('menuitem', { name: 'Copy column' }).click();
    await expect.poll(clipboard).toBe('apple\nplum');

    await page.getByRole('button', { name: 'Clear', exact: true }).click();
    await expect(rows).toHaveCount(3);
    await expect(notice).toHaveCount(0);
    expect(resultRequests).toBe(1);
  });

  test('resizes a column by dragging and resets it on a double-click', async ({ page }) => {
    await login(page, ADMIN_EMAIL, ADMIN_PASSWORD);
    await page.goto(`/queries/${queryId}`);
    const header = page.getByRole('columnheader', { name: 'qty' });
    await expect(header).toBeVisible({ timeout: 15_000 });
    const width = async () => Math.round((await header.boundingBox())!.width);
    const original = await width();
    const other = page.getByRole('columnheader', { name: 'name' });
    const otherWidth = (await other.boundingBox())!.width;

    const handle = page.getByRole('separator', { name: 'Resize column qty' });
    const drag = async (by: number) => {
      const box = (await handle.boundingBox())!;
      const x = box.x + box.width / 2;
      const y = box.y + box.height / 2;
      await page.mouse.move(x, y);
      await page.mouse.down();
      await page.mouse.move(x + by, y, { steps: 5 });
      await page.mouse.up();
    };
    // The width on screen, not only the stored one: a table that fills its container ignores it.
    for (const by of [-60, 120]) {
      const wanted = Math.min(800, (await width()) + by);
      await drag(by);
      await expect.poll(async () => Math.abs((await width()) - wanted)).toBeLessThanOrEqual(1);
      await expect(handle).toHaveAttribute('aria-valuenow', String(await width()));
    }
    // The other column stays as it was, so nothing moves under the pointer.
    expect(Math.abs((await other.boundingBox())!.width - otherWidth)).toBeLessThanOrEqual(1);
    // The click that ends a drag must not sort the column.
    await expect(header).not.toHaveAttribute('aria-sort', /.+/);

    await handle.dblclick();
    await expect.poll(width).toBe(original);
  });

  test('works the column menu from the keyboard', async ({ page }) => {
    await login(page, ADMIN_EMAIL, ADMIN_PASSWORD);
    await page.goto(`/queries/${queryId}`);
    const menuButton = page.getByRole('button', { name: 'Options for column qty' });
    await menuButton.focus();
    await page.keyboard.press('Enter');
    await expect(page.getByRole('menuitem', { name: 'Pin to the left' })).toBeFocused();
    await page.keyboard.press('Escape');
    await expect(menuButton).toHaveAttribute('aria-expanded', 'false');
    await expect(menuButton).toBeFocused();

    await page.keyboard.press('Enter');
    await expect(page.getByRole('menuitem', { name: 'Pin to the left' })).toBeFocused();
    await page.keyboard.press('Enter');
    await expect(page.getByRole('columnheader', { name: 'qty' })).toHaveCSS('position', 'sticky');
    await expect(menuButton).toBeFocused();
    await expect(page.locator('.af-result-grid [aria-sort]')).toHaveCount(0);
  });
});
