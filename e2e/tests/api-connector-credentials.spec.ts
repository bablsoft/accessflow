import { readFileSync } from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { expect, test, type Page } from '@playwright/test';
import { ADMIN_EMAIL, ADMIN_PASSWORD, login } from '../helpers/login';

// #1020: the connector form sets static credentials and mTLS material, validates secret-store
// references against the enabled providers, and rotates credentials in one step. Secrets are
// write-only: they surface only as a "Configured" tag, never the value.

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const CERT = readFileSync(path.join(__dirname, '../fixtures/mtls/client.crt'), 'utf8');
const KEY = readFileSync(path.join(__dirname, '../fixtures/mtls/client.key'), 'utf8');

const BASE_URL = 'http://mock-ai:8080';

async function openCreateModal(page: Page, name: string, method: string) {
  await page.goto('/api-connectors');
  await page.waitForResponse(
    (r) => r.request().method() === 'GET' && r.url().includes('/api/v1/api-connectors') && r.ok(),
  );
  await page.getByRole('button', { name: /New connector/i }).first().click();
  await page.getByLabel('Name', { exact: true }).fill(name);
  await page.getByLabel('Base URL').fill(BASE_URL);
  // AI analysis defaults to on, which requires an AI config — not what this spec is about.
  await page.getByRole('switch', { name: 'AI analysis' }).click();
  await page.getByLabel('Auth method').click();
  await page.getByTitle(method, { exact: true }).click();
}

async function save(page: Page) {
  const created = page.waitForResponse(
    (r) => r.request().method() === 'POST' && r.url().endsWith('/api/v1/api-connectors') && r.ok(),
  );
  await page.getByRole('button', { name: 'Save' }).click();
  const response = await created;
  await page.waitForURL('**/api-connectors/*/settings', { timeout: 15_000 });
  return (await response.json()) as { credentials_rotated_at?: string; has_credentials: boolean };
}

test.beforeEach(async ({ page }) => {
  await login(page, ADMIN_EMAIL, ADMIN_PASSWORD);
});

test('admin creates an API key connector from the UI, then rotates its credentials', async ({
  page,
}) => {
  await openCreateModal(page, `API key ${Date.now()}`, 'API Key');
  await page.getByLabel('Header name').fill('X-E2E-Key');
  await page.getByLabel('API key', { exact: true }).fill('e2e-api-key-1');
  const created = await save(page);
  expect(created.has_credentials).toBe(true);

  // Settings: the stored key is "Configured", never echoed back.
  await expect(page.getByText('Configured', { exact: true }).first()).toBeVisible();
  await expect(page.getByText('e2e-api-key-1')).toHaveCount(0);
  await expect(page.getByTestId('credentials-rotated-at')).not.toHaveText(/never/);

  // Rotate restamps the age. The credential is replaced as a whole, so the form refuses a new
  // key without its header name — otherwise the custom header would revert to X-API-Key.
  await page.getByRole('button', { name: 'Rotate credentials' }).click();
  const dialog = page.getByRole('dialog');
  await dialog.getByLabel('API key', { exact: true }).fill('e2e-api-key-2');
  await dialog.getByRole('button', { name: 'Rotate' }).click();
  await expect(
    dialog.getByText('Re-enter this too: the credential is replaced as a whole.'),
  ).toBeVisible();
  await dialog.getByLabel('Header name').fill('X-E2E-Key');
  const rotated = page.waitForResponse(
    (r) =>
      r.request().method() === 'POST' && r.url().endsWith('/rotate-credentials') && r.ok(),
  );
  await dialog.getByRole('button', { name: 'Rotate' }).click();
  const body = (await (await rotated).json()) as { credentials_rotated_at: string };
  expect(Date.parse(body.credentials_rotated_at)).toBeGreaterThanOrEqual(
    Date.parse(created.credentials_rotated_at ?? '1970-01-01T00:00:00Z'),
  );
  await expect(page.getByText('Credentials rotated')).toBeVisible();
  await expect(dialog).toBeHidden();
  await expect(page.getByText('e2e-api-key-2')).toHaveCount(0);
});

test('admin pastes a client certificate for an mTLS connector and sees its subject', async ({
  page,
}) => {
  await openCreateModal(page, `mTLS ${Date.now()}`, 'mTLS');
  await page.getByLabel('Client certificate (PEM)').fill(CERT);
  await page.getByLabel('Private key (PEM)').fill(KEY);
  await save(page);

  await expect(page.getByText(/CN=accessflow-e2e-client/)).toBeVisible();
  await expect(page.getByText('Configured', { exact: true }).first()).toBeVisible();
});

test('a secret reference is refused when no secret store is enabled', async ({ page }) => {
  await openCreateModal(page, `Ref ${Date.now()}`, 'Bearer Token');
  await page.getByLabel('Bearer token', { exact: true }).fill('vault:secret/billing#token');
  await page.getByRole('button', { name: 'Save' }).click();
  await expect(
    page.getByText('The vault secret store is not enabled in this deployment.'),
  ).toBeVisible();
  // The modal stays open: nothing was posted.
  await expect(page.getByRole('dialog')).toBeVisible();
});
