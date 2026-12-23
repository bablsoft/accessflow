import { expect, test } from '@playwright/test';
import { apiBase, loginViaApi } from '../helpers/datasources';
import {
  createApiConnectorViaApi,
  deleteApiConnectorViaApi,
  getApiRequestViaApi,
} from '../helpers/apiConnectors';
import { ADMIN_EMAIL, ADMIN_PASSWORD, login } from '../helpers/login';

/** #981: a call saved in the API editor comes back from the templates page and can be submitted. */

test.describe.configure({ timeout: 60_000 });

test('a call saved as a template is reused, compared, restored and deleted', async ({
  page,
  request,
}) => {
  const token = await loginViaApi(request, ADMIN_EMAIL, ADMIN_PASSWORD);
  const suffix = Date.now();
  const templateName = `Weekly export ${suffix}`;
  const connector = await createApiConnectorViaApi(request, token, {
    name: `Templates API ${suffix}`,
    baseUrl: 'http://mock-ai:8080',
    aiAnalysisEnabled: false,
  });

  try {
    await login(page);
    await page.goto('/api-editor');
    await page.getByRole('combobox').first().fill(connector.name);
    await page.locator('.ant-select-item-option', { hasText: connector.name }).click();
    await page.getByLabel('Path', { exact: true }).fill('/recurring/ping');

    await page.getByRole('button', { name: 'Save as template' }).click();
    const dialog = page.getByRole('dialog').filter({ hasText: 'Save as template' });
    await dialog.getByLabel('Name', { exact: true }).fill(templateName);
    const [created] = await Promise.all([
      page.waitForResponse(
        (r) => r.request().method() === 'POST' && r.url().endsWith('/api/v1/api-call-templates'),
      ),
      dialog.getByRole('button', { name: 'Save', exact: true }).click(),
    ]);
    expect(created.status()).toBe(201);
    const template = (await created.json()) as { id: string };
    await expect(dialog).toBeHidden();

    // A second version, so the history has something to compare and restore.
    const updated = await request.put(`${apiBase()}/api/v1/api-call-templates/${template.id}`, {
      headers: { Authorization: `Bearer ${token}` },
      data: {
        name: templateName,
        tags: [],
        visibility: 'PRIVATE',
        connector_id: connector.id,
        verb: 'GET',
        request_path: '/paged/items',
      },
    });
    expect(updated.ok()).toBeTruthy();

    await page.goto('/api-call-templates');
    await page.getByPlaceholder('Search by name or description…').fill(templateName);
    const row = page.locator('.ant-table-row', { hasText: templateName });
    await expect(row).toHaveCount(1);
    await expect(row).toContainText('GET /paged/items');

    await row.getByRole('button', { name: 'History' }).click();
    const drawer = page.getByRole('dialog').filter({ hasText: 'Version history' });
    await expect(drawer.getByTestId('api-call-template-diff')).toContainText('/recurring/ping');
    await drawer.getByRole('button', { name: 'Restore' }).click();
    const confirm = page.locator('.ant-popover').filter({ hasText: 'Restore version 1?' });
    await confirm.getByRole('button', { name: 'Restore' }).click();
    await expect(page.getByText('Version restored')).toBeVisible();
    // Escape goes to the topmost layer, which is the confirmation until it has closed.
    await expect(confirm).toBeHidden();
    await page.keyboard.press('Escape');
    await expect(drawer).toBeHidden();
    await expect(row).toContainText('GET /recurring/ping');

    await row.getByRole('button', { name: 'Use template' }).click();
    await page.waitForURL(`**/api-editor?template=${template.id}`);
    // The link alone must be enough, since people bookmark and share it.
    await page.reload();
    await expect(page.getByText(`Loaded from template “${templateName}”`)).toBeVisible();
    await expect(page.getByLabel('Path', { exact: true })).toHaveValue('/recurring/ping');

    await page.getByRole('button', { name: 'Submit for review' }).click();
    await page.waitForURL(/\/api-requests\/[0-9a-f-]{36}$/, { timeout: 15_000 });
    const requestId = page.url().split('/').pop() as string;
    expect((await getApiRequestViaApi(request, token, requestId)).request_path).toBe(
      '/recurring/ping',
    );

    await page.goto('/api-call-templates');
    await page.getByPlaceholder('Search by name or description…').fill(templateName);
    await row.getByRole('button', { name: 'Delete' }).click();
    await page
      .locator('.ant-popover')
      .filter({ hasText: `Delete “${templateName}”?` })
      .getByRole('button', { name: 'Delete' })
      .click();
    await expect(row).toHaveCount(0);
  } finally {
    await deleteApiConnectorViaApi(request, token, connector.id);
  }
});
