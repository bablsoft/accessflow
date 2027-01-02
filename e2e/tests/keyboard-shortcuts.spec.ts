import { expect, test } from '@playwright/test';
import {
  createPostgresDatasource,
  createUserViaApi,
  deleteDatasource,
  loginViaApi,
} from '../helpers/datasources';
import { ADMIN_EMAIL, ADMIN_PASSWORD, login } from '../helpers/login';
import { openEditorOnDatasource } from '../helpers/ui';

test.describe('keyboard shortcuts (#1478)', () => {
  test('? opens the cheat sheet, Escape closes it, and g q opens the query history', async ({ page }) => {
    await login(page);
    const sheet = page.getByRole('dialog', { name: 'Keyboard shortcuts' });
    await expect(page.getByRole('heading', { level: 1 })).toBeVisible();

    await page.keyboard.press('?');
    await expect(sheet).toBeVisible();
    await expect(sheet.getByText('Go to datasources')).toBeVisible();
    // The review keys belong to the review queues.
    await expect(sheet.getByText('Next request')).toHaveCount(0);
    await page.keyboard.press('Escape');
    await expect(sheet).toBeHidden();
    // Plain keys are ignored until the wrapper of the closing modal is gone too.
    await expect(page.locator('.ant-modal-wrap:not([style*="display: none"])')).toHaveCount(0);

    await page.keyboard.press('g');
    await page.keyboard.press('q');
    await expect(page).toHaveURL(/\/queries$/);
    await expect(page.getByRole('heading', { level: 1, name: 'Query history' })).toBeVisible();
  });

  test('single-key shortcuts can be turned off, for good, and on again', async ({ page, request }) => {
    // A user of its own: the choice is kept on the server and would reach the other specs.
    const token = await loginViaApi(request, ADMIN_EMAIL, ADMIN_PASSWORD);
    const email = `shortcuts-${Date.now()}@accessflow.test`;
    const password = 'ShortcutsPass!123';
    await createUserViaApi(request, token, { email, password, display_name: 'Shortcuts', role: 'ANALYST' });
    const sheet = page.getByRole('dialog', { name: 'Keyboard shortcuts' });
    const toggle = sheet.getByRole('switch', { name: 'Single-key shortcuts' });
    const openFromMenu = async () => {
      await page.getByRole('button', { name: 'Help and tours' }).click();
      await page.getByRole('menuitem', { name: 'Keyboard shortcuts' }).click();
      await expect(toggle).toBeVisible();
    };

    await login(page, email, password);
    await openFromMenu();
    await expect(sheet.getByText('Go to the query history')).toBeVisible();
    const saved = page.waitForResponse(
      (r) => r.url().endsWith('/me/preferences') && r.request().method() === 'PATCH',
    );
    await toggle.click();
    await expect(toggle).not.toBeChecked();
    await expect(sheet.getByText('Go to the query history')).toHaveCount(0);
    await expect(sheet.getByText('Open or close search')).toBeVisible();
    expect((await saved).ok()).toBe(true);

    await page.reload();
    await expect(page.getByRole('heading', { level: 1 })).toBeVisible();
    const before = page.url();
    for (const key of ['?', '/', 'g', 'q']) await page.keyboard.press(key);
    await expect(page.getByRole('dialog')).toHaveCount(0);
    expect(page.url()).toBe(before);

    await openFromMenu();
    await expect(toggle).not.toBeChecked();
    await toggle.click();
    await page.keyboard.press('Escape');
    await expect(page.locator('.ant-modal-wrap:not([style*="display: none"])')).toHaveCount(0);
    await page.keyboard.press('?');
    await expect(sheet).toBeVisible();
  });

  test('? typed in the SQL editor is text, and the sheet lists the editor keys', async ({
    page,
    request,
  }) => {
    const token = await loginViaApi(request, ADMIN_EMAIL, ADMIN_PASSWORD);
    const datasource = await createPostgresDatasource(request, token, {
      name: `Shortcuts E2E ${Date.now()}`,
    });
    try {
      await login(page);
      await openEditorOnDatasource(page, datasource.name);
      const sheet = page.getByRole('dialog', { name: 'Keyboard shortcuts' });
      const editor = page.locator('.cm-content');

      await editor.click();
      await page.keyboard.type('SELECT ?');
      await expect(editor).toContainText('SELECT ?');
      await expect(sheet).toHaveCount(0);

      // CodeMirror binds the formatter itself; the registry must let the key through to it.
      await page.keyboard.press('ControlOrMeta+a');
      await page.keyboard.type('select 1');
      // Upper case, as a keyboard sends it: off macOS CodeMirror reads a lower-case f as Ctrl+F.
      await page.keyboard.press('ControlOrMeta+Shift+F');
      await expect(editor).toContainText('SELECT');

      await page.getByRole('button', { name: 'Help and tours' }).click();
      await page.getByRole('menuitem', { name: 'Keyboard shortcuts' }).click();
      await expect(sheet.getByText('Run a dry run')).toBeVisible();
      await expect(sheet.getByText('Format the SQL while editing it')).toBeVisible();
      // This datasource has no AI, so there is no analysis to run.
      await expect(sheet.getByText('Run the AI analysis')).toHaveCount(0);
    } finally {
      await deleteDatasource(request, token, datasource.id);
    }
  });
});
