import { test, expect, type Page } from '@playwright/test';
import {
  createPostgresDatasource,
  deleteDatasource,
  loginViaApi,
  type CreatedDatasource,
} from '../helpers/datasources';
import { ADMIN_EMAIL, ADMIN_PASSWORD, login } from '../helpers/login';

// A table of AccessFlow's own schema whose name is longer than the schema panel's default width.
const LONG_TABLE = 'api_connector_classification_tag';

let datasource: CreatedDatasource | null = null;
let adminAccessToken = '';

async function selectDatasource(page: Page): Promise<void> {
  // Registered before navigation: the editor opens on the first datasource, and when that is
  // already ours its schema is fetched before any later listener could attach.
  const schemaResponse = page.waitForResponse(
    (r) => r.url().includes(`/api/v1/datasources/${datasource!.id}/schema`) && r.ok(),
    { timeout: 15_000 },
  );
  await page.goto('/editor');
  const dsSelect = page.getByRole('combobox').first();
  await dsSelect.click();
  await page.locator('.ant-select-item-option').filter({ hasText: datasource!.name }).click();
  await schemaResponse;
}

test.describe.serial('query editor panels stay readable and reachable', () => {
  test.beforeAll(async ({ request }) => {
    adminAccessToken = await loginViaApi(request, ADMIN_EMAIL, ADMIN_PASSWORD);
    datasource = await createPostgresDatasource(request, adminAccessToken);
  });

  test.afterAll(async ({ request }) => {
    if (datasource) {
      await deleteDatasource(request, adminAccessToken, datasource.id);
    }
  });

  test('a long table name is readable, and the schema panel can be widened and stays widened', async ({
    page,
  }) => {
    await login(page);
    await selectDatasource(page);

    // The name truncates inside the panel; its title carries it in full.
    const table = page.getByRole('button', { name: LONG_TABLE, exact: true });
    await expect(table).toHaveAttribute('title', LONG_TABLE);

    const handle = page.getByRole('separator', { name: 'Resize the schema panel' });
    const before = Number(await handle.getAttribute('aria-valuenow'));
    await handle.focus();
    await page.keyboard.press('ArrowRight');
    await page.keyboard.press('ArrowRight');
    await expect
      .poll(async () => Number(await handle.getAttribute('aria-valuenow')))
      .toBeGreaterThan(before);
    const widened = await handle.getAttribute('aria-valuenow');

    // The width is a stored preference, so it survives a reload.
    await page.reload();
    await expect(page.getByRole('separator', { name: 'Resize the schema panel' })).toHaveAttribute(
      'aria-valuenow',
      widened!,
    );
  });

  test('the analysis panel stays within the page at desktop widths and stacks when narrow', async ({
    page,
  }) => {
    await login(page);
    await selectDatasource(page);
    const aiTab = page.locator('.ant-segmented-item').filter({ hasText: 'AI analysis' });

    for (const width of [1024, 1280, 1440]) {
      await page.setViewportSize({ width, height: 800 });
      await expect(aiTab).toBeInViewport();
      const box = await aiTab.boundingBox();
      expect(box!.x + box!.width).toBeLessThanOrEqual(width);
    }

    // Below the stacking breakpoint the panel moves under the editor instead of disappearing.
    await page.setViewportSize({ width: 880, height: 800 });
    await aiTab.scrollIntoViewIfNeeded();
    await expect(aiTab).toBeInViewport();
    const narrow = await aiTab.boundingBox();
    expect(narrow!.x + narrow!.width).toBeLessThanOrEqual(880);
  });
});
