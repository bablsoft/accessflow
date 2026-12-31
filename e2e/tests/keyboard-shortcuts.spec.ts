import { expect, test } from '@playwright/test';
import { createPostgresDatasource, deleteDatasource, loginViaApi } from '../helpers/datasources';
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
