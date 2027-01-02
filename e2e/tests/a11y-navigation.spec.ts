import { expect, test, type Page } from '@playwright/test';
import { createPostgresDatasource, deleteDatasource, loginViaApi } from '../helpers/datasources';
import { ADMIN_EMAIL, ADMIN_PASSWORD, login } from '../helpers/login';
import { expandNavSection } from '../helpers/nav';
import { clickTab, openEditorOnDatasource } from '../helpers/ui';

const main = (page: Page) => page.locator('#main-content');
const announcer = (page: Page) => page.getByTestId('route-announcer');

test.describe('page titles and focus after navigation (#1513)', () => {
  test('a menu entry names the tab, moves the focus into the page and is announced', async ({ page }) => {
    await page.goto('/login');
    await expect(page).toHaveTitle('Sign in to your workspace · AccessFlow');
    await login(page);
    await expect(page).toHaveTitle('Dashboard · AccessFlow');

    await expandNavSection(page, 'Workflow', 'Database');
    await page.locator('a.af-sidebar-item[href="/queries"]').click();
    await expect(page.getByRole('heading', { level: 1, name: 'Query history' })).toBeVisible();
    await expect(page).toHaveTitle('Query history · AccessFlow');
    await expect(main(page)).toBeFocused();
    await expect(announcer(page)).toHaveText('Query history');
  });

  test('a jump from the command palette lands in the page', async ({ page }) => {
    await login(page);
    await expect(page.getByRole('heading', { level: 1 })).toBeVisible();
    // Opened from its button: closing the palette must not hand the focus back to it.
    await page.getByRole('button', { name: /^Search/ }).click();
    const palette = page.getByRole('dialog', { name: 'Command palette' });
    await palette.getByRole('combobox').fill('Query history');
    await palette.getByRole('option', { name: /Query history/ }).first().click();
    await expect(page).toHaveURL(/\/queries$/);
    await expect(palette).toHaveCount(0);
    await expect(page).toHaveTitle('Query history · AccessFlow');
    await expect(main(page)).toBeFocused();
  });

  test('a tab in the page keeps the focus, although it changes the address', async ({ page }) => {
    await login(page);
    await page.goto('/reviews');
    const tab = page.getByRole('tab', { name: /API requests/ });
    await tab.focus();
    await clickTab(page, /API requests/);
    await expect(page).toHaveURL(/tab=/);
    await expect(tab).toBeFocused();
    await expect(announcer(page)).toHaveText('');
  });
});

test.describe('the SQL editor with the keyboard (#1513)', () => {
  test('has a name, and Escape then Tab leaves it', async ({ page, request }) => {
    const token = await loginViaApi(request, ADMIN_EMAIL, ADMIN_PASSWORD);
    const datasource = await createPostgresDatasource(request, token, { name: `A11y E2E ${Date.now()}` });
    try {
      await login(page);
      await openEditorOnDatasource(page, datasource.name);
      await expect(page.getByText('Tab indents. Press Esc, then Tab, to leave the editor.')).toBeVisible();
      const editor = page.getByRole('textbox', { name: 'SQL query' });
      await editor.click();
      // The Escape also closes the list of suggestions, when typing has opened it.
      await page.keyboard.type('SELECT 1');
      await page.keyboard.press('Escape');
      await page.keyboard.press('Tab');
      await expect(editor).not.toBeFocused();
      await expect(editor).toHaveText('SELECT 1');
      // Without Escape, Tab stays what it is in a code editor.
      await editor.focus();
      await page.keyboard.press('Home');
      await page.keyboard.press('Tab');
      await expect(editor).toBeFocused();
      await expect(editor.locator('.cm-line')).toHaveText(/^\s+SELECT 1$/);
    } finally {
      await deleteDatasource(request, token, datasource.id);
    }
  });

  test('Escape then Tab leaves an editor in a drawer without closing the drawer', async ({ page }) => {
    await login(page);
    await page.goto('/admin/sql-review?tab=rules');
    await page.getByRole('button', { name: 'Create rule' }).first().click();
    const drawer = page.getByRole('dialog');
    const editor = drawer.getByRole('textbox', { name: 'SQL', exact: true });
    await editor.click();
    await page.keyboard.press('Escape');
    await page.keyboard.press('Tab');
    await expect(editor).not.toBeFocused();
    await expect(drawer).toBeVisible();
    await editor.focus();
    await page.keyboard.press('Escape');
    await page.keyboard.press('Escape');
    await expect(drawer).toBeHidden();
  });
});
