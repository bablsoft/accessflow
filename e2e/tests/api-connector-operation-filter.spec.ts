import { expect, test } from '@playwright/test';
import { loginViaApi } from '../helpers/datasources';
import {
  createApiConnectorViaApi,
  deleteApiConnectorViaApi,
  listApiSchemasViaApi,
} from '../helpers/apiConnectors';
import { activeTabPanel, clickTab } from '../helpers/ui';
import { login } from '../helpers/login';

/**
 * AF-614 — the schema operation import filter, set from the connector settings page. The SPA once
 * sent the filter in camelCase; the backend binds snake_case and ignores unknown keys, so every
 * filter was silently dropped. This drives the UI end to end and checks what the backend stored.
 */

const ADMIN_EMAIL = 'e2e@accessflow.test';
const ADMIN_PASSWORD = 'E2ePassword!123';

const OPENAPI_DOC = JSON.stringify({
  openapi: '3.0.0',
  info: { title: 'Pets', version: '1.0.0' },
  paths: {
    '/pets': {
      get: { operationId: 'listPets', responses: { '200': { description: 'ok' } } },
      post: { operationId: 'createPet', responses: { '201': { description: 'created' } } },
    },
    '/internal/health': {
      get: { operationId: 'internalHealth', responses: { '200': { description: 'ok' } } },
    },
  },
});

test('admin filters operations out of an imported schema and re-edits the filter (AF-614)', async ({
  page,
  request,
}) => {
  const token = await loginViaApi(request, ADMIN_EMAIL, ADMIN_PASSWORD);
  const connector = await createApiConnectorViaApi(request, token, {
    name: `Filtered API ${Date.now()}`,
    aiAnalysisEnabled: false,
  });

  try {
    await login(page, ADMIN_EMAIL, ADMIN_PASSWORD);
    await page.goto(`/api-connectors/${connector.id}/settings`);
    await clickTab(page, 'Schema');
    const schemaPanel = activeTabPanel(page);
    await schemaPanel.getByPlaceholder('Schema document').fill(OPENAPI_DOC);

    await schemaPanel.getByText('Import filter (optional)').click();
    const excludePaths = schemaPanel.getByRole('combobox', { name: 'Exclude paths' });
    await excludePaths.fill('/internal/**');
    await excludePaths.press('Enter');

    // Preview is a dry run: it reports what the filter drops without storing anything.
    await Promise.all([
      page.waitForResponse(
        (r) => r.request().method() === 'POST' && r.url().endsWith('/schemas/preview') && r.ok(),
      ),
      schemaPanel.getByRole('button', { name: 'Preview', exact: true }).click(),
    ]);
    await expect(schemaPanel.getByText('Keeps 2 of 3 operations')).toBeVisible();
    await expect(schemaPanel.getByRole('cell', { name: 'internalHealth' })).toBeVisible();

    await Promise.all([
      page.waitForResponse(
        (r) =>
          r.request().method() === 'POST' &&
          r.url().endsWith(`/api/v1/api-connectors/${connector.id}/schemas`) &&
          r.ok(),
      ),
      schemaPanel.getByRole('button', { name: 'Upload schema' }).click(),
    ]);
    await expect(schemaPanel.getByText('2 of 3 operations imported')).toBeVisible();
    await expect(schemaPanel.getByRole('cell', { name: 'Keeps 2 of 3 operations' })).toBeVisible();

    const [uploaded] = await listApiSchemasViaApi(request, token, connector.id);
    expect(uploaded?.operation_filter).toMatchObject({ exclude_paths: ['/internal/**'] });

    await clickTab(page, 'Operations');
    const operationsPanel = activeTabPanel(page);
    await expect(operationsPanel.getByText('listPets')).toBeVisible();
    await expect(operationsPanel.getByText('createPet')).toBeVisible();
    await expect(operationsPanel.getByText('internalHealth')).toHaveCount(0);

    // Re-editing reads the stored filter back and adds to it rather than starting empty.
    await clickTab(page, 'Schema');
    await schemaPanel.getByRole('button', { name: 'Edit filter' }).click();
    const dialog = page.getByRole('dialog').filter({ hasText: 'Edit filter' });
    await expect(dialog.getByText('/internal/**', { exact: true })).toBeVisible();
    const excludeIds = dialog.getByRole('combobox', { name: 'Exclude operation IDs' });
    await excludeIds.fill('create*');
    await excludeIds.press('Enter');
    await Promise.all([
      page.waitForResponse(
        (r) => r.request().method() === 'PUT' && r.url().endsWith(`/schemas/${uploaded?.id}/filter`) && r.ok(),
      ),
      dialog.getByRole('button', { name: 'Save' }).click(),
    ]);
    await expect(schemaPanel.getByRole('cell', { name: 'Keeps 1 of 3 operations' })).toBeVisible();

    const [edited] = await listApiSchemasViaApi(request, token, connector.id);
    expect(edited?.operation_filter).toMatchObject({
      exclude_paths: ['/internal/**'],
      exclude_operation_ids: ['create*'],
    });

    await clickTab(page, 'Operations');
    await expect(operationsPanel.getByText('listPets')).toBeVisible();
    await expect(operationsPanel.getByText('createPet')).toHaveCount(0);
  } finally {
    await deleteApiConnectorViaApi(request, token, connector.id);
  }
});
