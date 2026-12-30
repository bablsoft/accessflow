import { expect, test, type Page } from '@playwright/test';
import {
  createPostgresDatasource,
  createUserViaApi,
  deleteDatasource,
  loginViaApi,
  submitQueryViaApi,
} from '../helpers/datasources';
import { ADMIN_EMAIL, ADMIN_PASSWORD, login } from '../helpers/login';

async function search(page: Page, text: string) {
  await expect(page.getByRole('heading', { level: 1 })).toBeVisible();
  await page.keyboard.press('ControlOrMeta+k');
  const palette = page.getByRole('dialog', { name: 'Command palette' });
  await palette.getByPlaceholder('Search pages, queries, datasources…').fill(text);
  return palette;
}

test.describe('command palette entity search (#1479)', () => {
  let token = '';
  let datasource: { id: string; name: string };
  const stamp = Date.now();

  test.beforeAll(async ({ request }) => {
    token = await loginViaApi(request, ADMIN_EMAIL, ADMIN_PASSWORD);
    datasource = await createPostgresDatasource(request, token, { name: `Palette E2E ${stamp}` });
  });

  test.afterAll(async ({ request }) => {
    await deleteDatasource(request, token, datasource.id);
  });

  test('finds a datasource and starts a query on it, also from the editor', async ({ page }) => {
    await login(page);
    let palette = await search(page, datasource.name);
    const newQuery = `New query on ${datasource.name}`;
    await palette.getByRole('option', { name: newQuery }).click();
    await expect(page).toHaveURL(/\/editor$/);
    const picker = page.locator('.ant-select').first();
    await expect(picker).toContainText(datasource.name);

    // The settings page is the datasource's own row.
    palette = await search(page, datasource.name);
    await expect(palette.getByRole('option', { name: newQuery })).toBeVisible();
    await page.keyboard.press('Enter');
    await expect(page).toHaveURL(new RegExp(`/datasources/${datasource.id}/settings`));
  });

  test('finds a submitted query by a piece of its SQL', async ({ page, request }) => {
    const query = await submitQueryViaApi(
      request,
      token,
      datasource.id,
      `SELECT id AS palette_${stamp} FROM users`,
    );
    await login(page);
    const palette = await search(page, `palette_${stamp}`);
    await palette.getByRole('option', { name: query.id.slice(0, 8) }).click();
    await expect(page).toHaveURL(new RegExp(`/queries/${query.id}`));
  });

  test('opens one person in the users list, and offers no users to an analyst', async ({
    page,
    browser,
    request,
  }) => {
    const analyst = {
      email: `palette-${stamp}@example.com`,
      password: `Palette!${stamp}`,
      display_name: `Palette Analyst ${stamp}`,
      role: 'ANALYST',
    };
    await createUserViaApi(request, token, analyst);

    await login(page);
    const palette = await search(page, analyst.email);
    await palette.getByRole('option', { name: analyst.display_name }).click();
    await expect(page.getByRole('row').filter({ hasText: analyst.email })).toBeVisible();
    await expect(page.getByRole('textbox', { name: 'Search name or email…' })).toHaveValue(
      analyst.email,
    );

    const context = await browser.newContext();
    try {
      const other = await context.newPage();
      const forbidden: string[] = [];
      other.on('response', (r) => {
        if (r.status() === 403) forbidden.push(r.url());
      });
      await login(other, analyst.email, analyst.password);
      const own = await search(other, analyst.email);
      // Shown once every list the analyst may search has answered.
      await expect(own.getByText('No results')).toBeVisible();
      await expect(own.getByText('Users', { exact: true })).toHaveCount(0);
      expect(forbidden).toEqual([]);
    } finally {
      await context.close();
    }
  });
});
