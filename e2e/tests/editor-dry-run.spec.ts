import { test, expect, type Page } from '@playwright/test';
import {
  createPostgresDatasource,
  deleteDatasource,
  loginViaApi,
  type CreatedDatasource,
} from '../helpers/datasources';
import { login } from '../helpers/login';

const ADMIN_EMAIL = 'e2e@accessflow.test';
const ADMIN_PASSWORD = 'E2ePassword!123';

let datasource: CreatedDatasource | null = null;
let adminAccessToken = '';

async function typeInEditor(page: Page, sql: string): Promise<void> {
  const content = page.locator('.cm-content');
  await content.click();
  await page.keyboard.type(sql, { delay: 20 });
  await page.keyboard.press('Escape');
}

async function selectDatasource(page: Page): Promise<void> {
  await page.goto('/editor');
  const dsSelect = page.getByRole('combobox').first();
  await dsSelect.click();
  // Register the schema wait BEFORE the option click — the fetch can complete
  // before a later-registered listener attaches (localhost round-trips).
  const schemaResponse = page.waitForResponse(
    (r) => r.url().includes(`/api/v1/datasources/${datasource!.id}/schema`) && r.ok(),
    { timeout: 15_000 },
  );
  await page.locator('.ant-select-item-option').filter({ hasText: datasource!.name }).click();
  await schemaResponse;
}

test.describe.serial('query dry-run from /editor (AF-445)', () => {
  test.beforeAll(async ({ request }) => {
    adminAccessToken = await loginViaApi(request, ADMIN_EMAIL, ADMIN_PASSWORD);
    datasource = await createPostgresDatasource(request, adminAccessToken);
  });

  test.afterAll(async ({ request }) => {
    if (datasource) {
      await deleteDatasource(request, adminAccessToken, datasource.id);
    }
  });

  test('admin dry-runs a SELECT and sees a non-committing execution plan', async ({ page }) => {
    if (!datasource) throw new Error('datasource not created in beforeAll');

    await login(page);
    await selectDatasource(page);

    await typeInEditor(page, 'SELECT 1');

    // The Dry run header button is available regardless of AI being enabled.
    const dryRunButton = page.getByRole('button', { name: 'Dry run' });
    await expect(dryRunButton).toBeEnabled();

    const dryRunResponse = page.waitForResponse(
      (r) =>
        r.request().method() === 'POST' && r.url().endsWith('/api/v1/queries/dry-run'),
      { timeout: 15_000 },
    );
    await dryRunButton.click();

    const response = await dryRunResponse;
    expect(response.status()).toBe(200);
    const body = (await response.json()) as { supported?: boolean };
    expect(body.supported).toBe(true);

    // The right rail switches to the Plan tab and renders the estimated-impact
    // header plus the execution plan tree.
    await expect(page.getByText('Estimated impact')).toBeVisible({ timeout: 10_000 });
    await expect(page.getByRole('tree', { name: 'Execution plan' })).toBeVisible();
    // PostgreSQL EXPLAIN of `SELECT 1` yields a single "Result" plan node.
    const rootNode = page.getByRole('treeitem').first();
    await expect(rootNode).toBeVisible();

    // Each node lists the engine's native plan fields (#1341) — PostgreSQL reports a startup
    // cost and a row width for every node — and the reader can fold them away.
    await expect(rootNode.getByText('Startup Cost')).toBeVisible();
    await expect(rootNode.getByText('Plan Width')).toBeVisible();
    await page.getByRole('button', { name: 'Hide details' }).click();
    await expect(rootNode.getByText('Startup Cost')).toHaveCount(0);
    await expect(page.getByRole('button', { name: 'Show details' })).toBeVisible();

    // No query_request was created — we never left /editor.
    expect(new URL(page.url()).pathname).toBe('/editor');
  });

  test('Dry run is disabled when SQL is empty', async ({ page }) => {
    if (!datasource) throw new Error('datasource not created in beforeAll');

    await login(page);
    await selectDatasource(page);

    const dryRunButton = page.getByRole('button', { name: 'Dry run' });
    await expect(dryRunButton).toBeDisabled();

    await typeInEditor(page, 'SELECT 1');
    await expect(dryRunButton).toBeEnabled();
  });
});
