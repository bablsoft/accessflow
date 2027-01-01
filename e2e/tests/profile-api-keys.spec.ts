import { test, expect, type APIRequestContext } from '@playwright/test';
import { loginViaApi } from '../helpers/datasources';
import { login } from '../helpers/login';

// Bootstrap admin reconciled by the backend on every startup via
// ACCESSFLOW_BOOTSTRAP_ADMIN_* (see e2e/docker-compose.e2e.yml:120-122).
const ADMIN_EMAIL = 'e2e@accessflow.test';
const ADMIN_PASSWORD = 'E2ePassword!123';

const DEFAULT_API_BASE = 'http://localhost:8080';

function apiBase(): string {
  return process.env.E2E_API_BASE ?? DEFAULT_API_BASE;
}

// Best-effort cleanup: delete any leftover api keys whose name starts with the
// AF-286 prefix. Tolerates 404 (already revoked) and logs non-2xx as warnings.
// Revoked keys are NOT returned by GET /me/api-keys after a successful DELETE,
// so the list-based pass only catches rows the suite created and failed to
// revoke. Mirrors the shape of restoreAdminState in
// profile-display-and-password.spec.ts:32-90.
async function cleanupApiKeys(request: APIRequestContext, prefix: string): Promise<void> {
  let token: string;
  try {
    token = await loginViaApi(request, ADMIN_EMAIL, ADMIN_PASSWORD);
  } catch (err) {
    // eslint-disable-next-line no-console
    console.warn(`cleanupApiKeys: could not log in admin: ${err}`);
    return;
  }

  const listRes = await request.get(`${apiBase()}/api/v1/me/api-keys`, {
    headers: { Authorization: `Bearer ${token}` },
  });
  if (!listRes.ok()) {
    // eslint-disable-next-line no-console
    console.warn(
      `cleanupApiKeys: list returned ${listRes.status()}: ${await listRes.text()}`,
    );
    return;
  }
  const rows = (await listRes.json()) as Array<{ id: string; name: string }>;
  for (const row of rows) {
    if (!row.name.startsWith(prefix)) continue;
    const del = await request.delete(`${apiBase()}/api/v1/me/api-keys/${row.id}`, {
      headers: { Authorization: `Bearer ${token}` },
    });
    if (!del.ok() && del.status() !== 404) {
      // eslint-disable-next-line no-console
      console.warn(
        `cleanupApiKeys: DELETE ${row.id} returned ${del.status()}: ${await del.text()}`,
      );
    }
  }
}

test.describe.serial('AF-286 — /profile API keys CRUD', () => {
  // Per-suite uniqueness keeps reruns deterministic against the long-lived db.
  const SUFFIX = `af286-${Date.now()}`;
  const KEY_NAME_PREFIX = 'e2e-test-key-';
  const KEY_NAME = `${KEY_NAME_PREFIX}${SUFFIX}`;
  const KEY_NAME_DUP = `${KEY_NAME_PREFIX}dup-${SUFFIX}`;
  const KEY_NAME_EXP = `${KEY_NAME_PREFIX}exp-${SUFFIX}`;

  test.beforeEach(async ({ page }) => {
    await login(page, ADMIN_EMAIL, ADMIN_PASSWORD);
    await page.goto('/profile');
    await expect(page.getByRole('heading', { name: 'Profile settings' })).toBeVisible({
      timeout: 10_000,
    });
  });

  test('creates a key, reveals raw value once, copies it, then revokes', async ({
    page,
    context,
  }) => {
    // ApiKeysSection uses Typography.Paragraph copyable, which calls
    // navigator.clipboard.writeText() — the readText() assertion below requires
    // explicit permission grants in Chromium. Mirrors
    // admin-oauth2-config.spec.ts:231.
    await context.grantPermissions(['clipboard-read', 'clipboard-write']);

    // Open create modal.
    await page.getByRole('button', { name: 'Create API key', exact: true }).first().click();

    const createDialog = page.getByRole('dialog', { name: 'Create a new API key' });
    await expect(createDialog).toBeVisible({ timeout: 5_000 });
    await createDialog.getByLabel('Key name', { exact: true }).fill(KEY_NAME);

    // Wait for the POST and read the raw key from the response.
    const createResponsePromise = page.waitForResponse(
      (r) =>
        r.request().method() === 'POST' &&
        /\/api\/v1\/me\/api-keys$/.test(r.url()) &&
        r.status() === 201,
      { timeout: 10_000 },
    );
    await createDialog.getByRole('button', { name: 'Create API key', exact: true }).click();
    const createResponse = await createResponsePromise;
    const created = (await createResponse.json()) as {
      api_key: { id: string; name: string; key_prefix: string };
      raw_key: string;
    };
    expect(created.raw_key).toMatch(/^af_/);
    expect(created.api_key.name).toBe(KEY_NAME);
    expect(created.api_key.key_prefix).toMatch(/^af_/);

    // Issued-key dialog: warning, raw key visible, copy works.
    const issuedDialog = page.getByRole('dialog', { name: 'Copy your new API key' });
    await expect(issuedDialog).toBeVisible({ timeout: 5_000 });
    await expect(
      issuedDialog.getByText('This is the only time the key is shown.', { exact: false }),
    ).toBeVisible();
    await expect(issuedDialog.getByText(created.raw_key, { exact: false })).toBeVisible();

    await issuedDialog.locator('.ant-typography-copy').first().click();
    const clipboardText = await page.evaluate(() => navigator.clipboard.readText());
    expect(clipboardText).toBe(created.raw_key);

    // Close the issued-key dialog (destroyOnHidden) — the modal must be gone.
    // The dialog has two "Close"s: the AntD icon (aria-label="Close") and the
    // footer button; scope to the footer to avoid the strict-mode collision.
    await issuedDialog
      .locator('.ant-modal-footer')
      .getByRole('button', { name: 'Close', exact: true })
      .click();
    await expect(issuedDialog).toBeHidden({ timeout: 5_000 });

    // The keys table now contains the new row with the af_… prefix and a
    // Revoke action — locate the row by its key name then assert the prefix
    // cell renders the af_ prefix.
    const table = page.getByRole('table', { name: 'API keys' });
    await expect(table).toBeVisible({ timeout: 10_000 });
    const row = table.locator('tr').filter({ hasText: KEY_NAME });
    await expect(row).toBeVisible({ timeout: 10_000 });
    await expect(row).toContainText(created.api_key.key_prefix);

    // Revoke via the link button's aria-label (stable across copy changes).
    const revokeBtn = row.getByRole('button', {
      name: `Revoke API key ${KEY_NAME}`,
      exact: true,
    });
    await revokeBtn.click();

    const popover = page
      .locator('.ant-popover')
      .filter({ hasText: `Revoke API key "${KEY_NAME}"` });
    await expect(popover).toBeVisible({ timeout: 5_000 });

    const deleteResponsePromise = page.waitForResponse(
      (r) =>
        r.request().method() === 'DELETE' &&
        new RegExp(`/api/v1/me/api-keys/${created.api_key.id}$`).test(r.url()) &&
        r.status() === 204,
      { timeout: 10_000 },
    );
    await popover.getByRole('button', { name: 'Revoke', exact: true }).click();
    await deleteResponsePromise;

    await expect(page.getByText('API key revoked.', { exact: true })).toBeVisible({
      timeout: 10_000,
    });

    // The row stays in the table (revoked keys are still listed) but the
    // status switches to "Revoked" and the Revoke button disappears.
    await expect(row).toContainText('Revoked', { timeout: 10_000 });
    await expect(
      row.getByRole('button', { name: `Revoke API key ${KEY_NAME}`, exact: true }),
    ).toHaveCount(0);
  });

  test('records an application name on the key and shows it in the table (#938)', async ({
    page,
  }) => {
    const keyName = `${KEY_NAME_PREFIX}app-${SUFFIX}`;
    const appName = `reporting-${SUFFIX}`;
    await page.getByRole('button', { name: 'Create API key', exact: true }).first().click();
    const createDialog = page.getByRole('dialog', { name: 'Create a new API key' });
    await expect(createDialog).toBeVisible({ timeout: 5_000 });
    await createDialog.getByLabel('Key name', { exact: true }).fill(keyName);
    await createDialog.getByLabel('Application name', { exact: true }).fill(`  ${appName}  `);

    const createResponsePromise = page.waitForResponse(
      (r) =>
        r.request().method() === 'POST' &&
        /\/api\/v1\/me\/api-keys$/.test(r.url()) &&
        r.status() === 201,
      { timeout: 10_000 },
    );
    await createDialog.getByRole('button', { name: 'Create API key', exact: true }).click();
    const created = (await (await createResponsePromise).json()) as {
      api_key: { application_name?: string };
    };
    expect(created.api_key.application_name).toBe(appName);

    const issuedDialog = page.getByRole('dialog', { name: 'Copy your new API key' });
    await issuedDialog
      .locator('.ant-modal-footer')
      .getByRole('button', { name: 'Close', exact: true })
      .click();
    await expect(issuedDialog).toBeHidden({ timeout: 5_000 });

    const table = page.getByRole('table', { name: 'API keys' });
    await expect(table.getByRole('columnheader', { name: 'Application' })).toBeVisible();
    await expect(table.locator('tr').filter({ hasText: keyName })).toContainText(appName, {
      timeout: 10_000,
    });
  });

  test('blocks create when name is empty', async ({ page }) => {
    await page.getByRole('button', { name: 'Create API key', exact: true }).first().click();
    const createDialog = page.getByRole('dialog', { name: 'Create a new API key' });
    await expect(createDialog).toBeVisible({ timeout: 5_000 });

    // Collect any matching POSTs that fire to prove the request never went
    // out — antd Form.Item validation should reject before the mutation runs.
    const postsObserved: string[] = [];
    const listener = (req: import('@playwright/test').Request) => {
      if (
        req.method() === 'POST' &&
        /\/api\/v1\/me\/api-keys$/.test(req.url())
      ) {
        postsObserved.push(req.url());
      }
    };
    page.on('request', listener);

    await createDialog.getByRole('button', { name: 'Create API key', exact: true }).click();
    await expect(createDialog.getByText('Name is required.', { exact: true })).toBeVisible({
      timeout: 5_000,
    });

    // Give any in-flight request a beat to surface, then assert none fired.
    await page.waitForTimeout(500);
    page.off('request', listener);
    expect(postsObserved).toEqual([]);

    // No issued-key dialog, modal still open.
    await expect(
      page.getByRole('dialog', { name: 'Copy your new API key' }),
    ).toHaveCount(0);
    await expect(createDialog).toBeVisible();

    // Cancel to leave a clean state for the next test.
    await createDialog.getByRole('button', { name: 'Cancel', exact: true }).click();
    await expect(createDialog).toBeHidden({ timeout: 5_000 });
  });

  test('shows an error alert when creating a duplicate name', async ({ page }) => {
    // Seed a key with the duplicate name via the UI; the create succeeds and
    // the issued-key dialog opens, which we close immediately.
    await page.getByRole('button', { name: 'Create API key', exact: true }).first().click();
    let createDialog = page.getByRole('dialog', { name: 'Create a new API key' });
    await expect(createDialog).toBeVisible({ timeout: 5_000 });
    await createDialog.getByLabel('Key name', { exact: true }).fill(KEY_NAME_DUP);

    const seedResponsePromise = page.waitForResponse(
      (r) =>
        r.request().method() === 'POST' &&
        /\/api\/v1\/me\/api-keys$/.test(r.url()) &&
        r.status() === 201,
      { timeout: 10_000 },
    );
    await createDialog.getByRole('button', { name: 'Create API key', exact: true }).click();
    await seedResponsePromise;

    const issuedDialog = page.getByRole('dialog', { name: 'Copy your new API key' });
    await expect(issuedDialog).toBeVisible({ timeout: 5_000 });
    await issuedDialog
      .locator('.ant-modal-footer')
      .getByRole('button', { name: 'Close', exact: true })
      .click();
    await expect(issuedDialog).toBeHidden({ timeout: 5_000 });

    // Now attempt a duplicate — backend rejects with 409 API_KEY_DUPLICATE_NAME.
    await page.getByRole('button', { name: 'Create API key', exact: true }).first().click();
    createDialog = page.getByRole('dialog', { name: 'Create a new API key' });
    await expect(createDialog).toBeVisible({ timeout: 5_000 });
    await createDialog.getByLabel('Key name', { exact: true }).fill(KEY_NAME_DUP);

    const dupResponsePromise = page.waitForResponse(
      (r) =>
        r.request().method() === 'POST' &&
        /\/api\/v1\/me\/api-keys$/.test(r.url()) &&
        r.status() === 409,
      { timeout: 10_000 },
    );
    await createDialog.getByRole('button', { name: 'Create API key', exact: true }).click();
    await dupResponsePromise;

    // ApiKeysSection closes its create modal on success only; on error it stays
    // open and surfaces the message via the section-level Alert. Only require a
    // non-empty alert — the exact wording flows through profileErrorMessage →
    // ProblemDetail.detail, so we avoid coupling the spec to the i18n string.
    //
    // Scoped to the API-keys card, not the page: the out-of-office delegation card
    // (#622) renders an unconditional info Alert, which AntD gives role="alert", so a
    // page-wide .first() would resolve to that and pass whether or not this error
    // ever rendered.
    const apiKeysCard = page
      .locator('.ant-card')
      .filter({ has: page.getByRole('button', { name: 'Create API key', exact: true }) })
      .first();
    const alert = apiKeysCard.getByRole('alert').filter({ hasText: /\S/ });
    await expect(alert.first()).toBeVisible({ timeout: 5_000 });

    // No second issued-key dialog appeared.
    await expect(
      page.getByRole('dialog', { name: 'Copy your new API key' }),
    ).toHaveCount(0);

    // Close the create modal so afterAll can clean up.
    await createDialog.getByRole('button', { name: 'Cancel', exact: true }).click();
    await expect(createDialog).toBeHidden({ timeout: 5_000 });
  });

  test('creates a key with an expiry and shows it in the Expires column (#824)', async ({
    page,
  }) => {
    await page.getByRole('button', { name: 'Create API key', exact: true }).first().click();
    const createDialog = page.getByRole('dialog', { name: 'Create a new API key' });
    await expect(createDialog).toBeVisible({ timeout: 5_000 });
    await createDialog.getByLabel('Key name', { exact: true }).fill(KEY_NAME_EXP);

    // Optional expiry: type into the DatePicker and commit with Enter. 30 days
    // out at 09:00 local keeps the value clear of "today", so disabledTime
    // never applies.
    const target = new Date();
    target.setDate(target.getDate() + 30);
    const pad = (n: number) => String(n).padStart(2, '0');
    const typed =
      `${target.getFullYear()}-${pad(target.getMonth() + 1)}-${pad(target.getDate())} 09:00:00`;
    const expiryInput = createDialog.getByLabel('Expires', { exact: true });
    await expiryInput.click();

    // The guard the picker exists to provide: yesterday is not selectable.
    const panel = page.locator('.ant-picker-dropdown:not(.ant-picker-dropdown-hidden)');
    await expect(panel).toBeVisible({ timeout: 5_000 });
    const yesterday = new Date();
    yesterday.setDate(yesterday.getDate() - 1);
    const ymd =
      `${yesterday.getFullYear()}-${pad(yesterday.getMonth() + 1)}-${pad(yesterday.getDate())}`;
    await expect(panel.locator(`td[title="${ymd}"]`)).toHaveClass(/ant-picker-cell-disabled/);

    await expiryInput.fill(typed);
    await expiryInput.press('Enter');
    await expect(expiryInput).toHaveValue(typed);

    const createResponsePromise = page.waitForResponse(
      (r) =>
        r.request().method() === 'POST' &&
        /\/api\/v1\/me\/api-keys$/.test(r.url()) &&
        r.status() === 201,
      { timeout: 10_000 },
    );
    await createDialog.getByRole('button', { name: 'Create API key', exact: true }).click();
    const createResponse = await createResponsePromise;

    // The request body carried the picked instant, and the server persisted it.
    const sentBody = createResponse.request().postDataJSON() as {
      name: string;
      expires_at?: string | null;
    };
    expect(sentBody.expires_at).toBe(new Date(typed.replace(' ', 'T')).toISOString());

    const created = (await createResponse.json()) as {
      api_key: { id: string; name: string; expires_at: string | null };
      raw_key: string;
    };
    expect(created.api_key.expires_at).not.toBeNull();
    expect(new Date(created.api_key.expires_at!).getTime()).toBeGreaterThan(Date.now());

    const issuedDialog = page.getByRole('dialog', { name: 'Copy your new API key' });
    await expect(issuedDialog).toBeVisible({ timeout: 5_000 });
    await issuedDialog
      .locator('.ant-modal-footer')
      .getByRole('button', { name: 'Close', exact: true })
      .click();
    await expect(issuedDialog).toBeHidden({ timeout: 5_000 });

    // Columns: Name, Application, Prefix, Created, Last used, Expires, Status, actions. Assert
    // the header index before using it, so a column reorder fails loudly here
    // rather than silently moving the cell assertion onto the wrong column.
    const table = page.getByRole('table', { name: 'API keys' });
    await expect(table.locator('thead th').nth(5)).toHaveText('Expires');
    const row = table.locator('tr').filter({ hasText: KEY_NAME_EXP });
    await expect(row).toBeVisible({ timeout: 10_000 });
    // The Expires cell renders through Intl.DateTimeFormat, whose exact wording
    // is locale-dependent — assert the year and day-of-month it must contain
    // rather than the placeholder it must not be.
    const expiresCell = row.locator('td').nth(5);
    await expect(expiresCell).toContainText(String(target.getFullYear()));
    await expect(expiresCell).toContainText(String(target.getDate()));

    // Still Active: the expiry is 30 days out, not passed.
    await expect(row.locator('td').nth(6)).toHaveText('Active');
  });

  test.afterAll(async ({ request }) => {
    await cleanupApiKeys(request, KEY_NAME_PREFIX);
  });
});
