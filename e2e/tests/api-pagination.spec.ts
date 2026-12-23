import { expect, test } from '@playwright/test';
import { loginViaApi } from '../helpers/datasources';
import {
  createApiConnectorViaApi,
  createApiRoutingPolicyViaApi,
  deleteApiConnectorViaApi,
  deleteApiRoutingPolicyViaApi,
  getApiRequestViaApi,
  uploadApiSchemaViaApi,
} from '../helpers/apiConnectors';
import { ADMIN_EMAIL, ADMIN_PASSWORD, login } from '../helpers/login';
import { activeTabPanel } from '../helpers/ui';

/**
 * #981: pagination set on the connector's Operations tab makes one approved call fetch every page.
 * The upstream is fixtures/mock-ai/mappings/api-pagination.json: two pages linked by `meta.next`.
 */

const OPENAPI_DOC = JSON.stringify({
  openapi: '3.0.0',
  info: { title: 'Paged', version: '1.0.0' },
  paths: {
    '/paged/items': {
      get: { operationId: 'listPagedItems', responses: { '200': { description: 'ok' } } },
    },
  },
});

test.describe.configure({ timeout: 60_000 });

test('a cursor config collects two pages into one response', async ({ page, request }) => {
  const token = await loginViaApi(request, ADMIN_EMAIL, ADMIN_PASSWORD);
  const suffix = Date.now();
  const connector = await createApiConnectorViaApi(request, token, {
    name: `Paged API ${suffix}`,
    baseUrl: 'http://mock-ai:8080',
    aiAnalysisEnabled: false,
  });
  await uploadApiSchemaViaApi(request, token, connector.id, { rawContent: OPENAPI_DOC });
  // Nobody can approve their own request, so a policy approves it and one admin drives the test.
  const policy = await createApiRoutingPolicyViaApi(request, token, {
    connectorId: connector.id,
    name: `Approve paged ${suffix}`,
    action: 'AUTO_APPROVE',
  });

  try {
    await login(page);
    await page.goto(`/api-connectors/${connector.id}/settings?tab=operations`);
    const operations = activeTabPanel(page);
    await operations
      .getByRole('button', { name: 'Configure pagination for listPagedItems' })
      .click();

    const dialog = page.getByRole('dialog').filter({ hasText: 'Operation pagination' });
    await dialog.getByLabel('Strategy').click();
    await page.locator('.ant-select-item-option', { hasText: 'Cursor' }).click();
    await dialog.getByLabel('Cursor path').fill('meta.next');
    await dialog.getByLabel('Cursor parameter').fill('cursor');
    await dialog.getByLabel('Items path').fill('data');
    await dialog.getByRole('button', { name: 'Save', exact: true }).click();
    await expect(dialog).toBeHidden();
    await expect(operations.getByText('Own setting')).toBeVisible();

    await page.goto('/api-editor');
    await page.getByRole('combobox').first().fill(connector.name);
    await page.locator('.ant-select-item-option', { hasText: connector.name }).click();
    await page.getByRole('combobox', { name: 'Operation' }).click();
    await page.locator('.ant-select-item-option', { hasText: 'GET /paged/items' }).click();
    await expect(page.getByLabel('Path', { exact: true })).toHaveValue('/paged/items');
    await page.getByRole('button', { name: 'Submit for review' }).click();
    await page.waitForURL(/\/api-requests\/[0-9a-f-]{36}$/, { timeout: 15_000 });
    const requestId = page.url().split('/').pop() as string;

    // Routing runs after the submit response, so the page may have loaded before the approval.
    await expect
      .poll(async () => (await getApiRequestViaApi(request, token, requestId)).status, {
        timeout: 15_000,
      })
      .toBe('APPROVED');
    await page.reload();
    await page.getByRole('button', { name: 'Execute' }).click();
    await expect(page.getByTestId('api-request-pages')).toHaveText('2 · No further page', {
      timeout: 15_000,
    });

    const executed = await getApiRequestViaApi(request, token, requestId);
    expect(executed.status).toBe('EXECUTED');
    expect(executed.pages_fetched).toBe(2);
    expect(executed.pagination_stop_reason).toBe('END');
    for (const name of ['alpha', 'beta', 'gamma']) {
      expect(executed.response_snapshot).toContain(name);
    }
  } finally {
    await deleteApiRoutingPolicyViaApi(request, token, policy.id);
    await deleteApiConnectorViaApi(request, token, connector.id);
  }
});
