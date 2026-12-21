import { test, expect, type APIRequestContext, type Page } from '@playwright/test';
import { apiBase, loginViaApi } from '../helpers/datasources';
import { login } from '../helpers/login';

const ADMIN_EMAIL = 'e2e@accessflow.test';
const ADMIN_PASSWORD = 'E2ePassword!123';
const SETTINGS_URL = /\/api\/v1\/admin\/network-zones$/;

// #1423 — the page stores the zones with enforcement left OFF throughout, so no other spec running
// against the same stack ever has its datasources hidden; afterAll resets the settings.

async function waitForSettingsLoaded(page: Page): Promise<void> {
  await page.waitForResponse(
    (r) => r.request().method() === 'GET' && SETTINGS_URL.test(r.url()) && r.status() < 500,
    { timeout: 15_000 },
  );
}

async function resetSettings(request: APIRequestContext, accessToken: string): Promise<void> {
  const headers = { Authorization: `Bearer ${accessToken}` };
  const url = `${apiBase()}/api/v1/admin/network-zones`;
  // A stored row is optimistic-locked: read its version first, or the PUT answers 409.
  const current = await request.get(url, { headers });
  expect(current.ok(), `GET network zones returned ${current.status()}`).toBeTruthy();
  const { version } = (await current.json()) as { version?: number | null };
  const res = await request.put(url, {
    headers,
    data: {
      enabled: false,
      restrict_admins: true,
      trusted_proxies: [],
      zones: [],
      unmatched_environments: [],
      version: version ?? null,
    },
  });
  expect(res.ok(), `Network zone reset returned ${res.status()}: ${await res.text()}`).toBeTruthy();
}

test.describe.serial('/admin/network-zones — settings and classification (#1423)', () => {
  let adminAccessToken = '';

  test.beforeAll(async ({ request }) => {
    adminAccessToken = await loginViaApi(request, ADMIN_EMAIL, ADMIN_PASSWORD);
    await resetSettings(request, adminAccessToken);
  });

  test.afterAll(async ({ request }) => {
    if (adminAccessToken) await resetSettings(request, adminAccessToken);
  });

  test('shows the current connection and saves a zone', async ({ page, request }) => {
    await login(page, ADMIN_EMAIL, ADMIN_PASSWORD);
    await page.goto('/admin/network-zones');
    await waitForSettingsLoaded(page);

    await expect(page.getByRole('heading', { level: 1, name: 'Network zones' })).toBeVisible();
    await expect(page.getByTestId('network-zone-current')).toContainText('Not restricted');

    // Literal on purpose — config/__tests__/docs.test.ts checks every accessflow.io/docs URL in
    // e2e/ against DOCS_ANCHOR_PAGES, so a moved section fails there rather than here.
    await expect(page.getByRole('link', { name: /view docs/i })).toHaveAttribute(
      'href',
      'https://accessflow.io/docs/configuration/users-roles/#cfg-network-zones',
    );

    await page.getByRole('button', { name: /Add zone/ }).click();
    const row = page.getByTestId('network-zone-row');
    await row.getByLabel('Name').fill('dev');
    await row.getByLabel('Client CIDR blocks').fill('10.20.0.0/16');
    await row.getByLabel('Client CIDR blocks').press('Enter');
    await row.getByLabel('Reachable environments').click();
    await page
      .locator('.ant-select-dropdown:not(.ant-select-dropdown-hidden) .ant-select-item-option')
      .filter({ hasText: /^Development$/ })
      .first()
      .click();
    await page.keyboard.press('Escape');

    const saved = page.waitForResponse(
      (r) => r.request().method() === 'PUT' && SETTINGS_URL.test(r.url()),
      { timeout: 15_000 },
    );
    await page.getByRole('button', { name: /Save/ }).click();
    expect((await saved).status()).toBe(200);
    await expect(page.getByText('Network zone settings saved')).toBeVisible();

    const res = await request.get(`${apiBase()}/api/v1/admin/network-zones`, {
      headers: { Authorization: `Bearer ${adminAccessToken}` },
    });
    const body = await res.json();
    expect(body.enabled).toBe(false);
    expect(body.zones).toEqual([{ name: 'dev', cidrs: ['10.20.0.0/16'], environments: ['DEVELOPMENT'] }]);
  });

  test('warns about a very broad trusted proxy and refuses proxies covering every address (#1539)', async ({
    page,
  }) => {
    await login(page, ADMIN_EMAIL, ADMIN_PASSWORD);
    await page.goto('/admin/network-zones');
    await waitForSettingsLoaded(page);

    const proxies = page.getByLabel('Trusted proxies');
    await proxies.fill('10.0.0.0/7');
    await proxies.press('Enter');
    const saved = page.waitForResponse(
      (r) => r.request().method() === 'PUT' && SETTINGS_URL.test(r.url()),
      { timeout: 15_000 },
    );
    await page.getByRole('button', { name: /Save/ }).click();
    expect((await saved).status()).toBe(200);
    const warnings = page.getByTestId('network-zone-proxy-warnings');
    await expect(warnings).toBeVisible();
    await expect(warnings).toContainText('10.0.0.0/7 is a very wide range');

    // With the two halves of IPv4 listed, the proxies cover every address: the form refuses it
    // without a round trip.
    let puts = 0;
    page.on('request', (r) => {
      if (r.method() === 'PUT' && SETTINGS_URL.test(r.url())) puts += 1;
    });
    for (const cidr of ['0.0.0.0/1', '128.0.0.0/1']) {
      await proxies.fill(cidr);
      await proxies.press('Enter');
    }
    await page.getByRole('button', { name: /Save/ }).click();
    await expect(
      page.getByText('Trusted proxies cannot together cover every IPv4 or every IPv6 address'),
    ).toBeVisible();
    expect(puts).toBe(0);
  });

  test('refuses trusted proxies that together cover every address with a reason code', async ({ request }) => {
    const res = await request.put(`${apiBase()}/api/v1/admin/network-zones`, {
      headers: { Authorization: `Bearer ${adminAccessToken}` },
      data: { enabled: false, restrict_admins: true, trusted_proxies: ['0.0.0.0/1', '128.0.0.0/1'] },
    });
    expect(res.status()).toBe(422);
    const body = await res.json();
    expect(body.reason).toBe('TRUSTED_PROXY_TOO_BROAD');
    expect(body.value).toBe('0.0.0.0/1, 128.0.0.0/1');
  });

  test('rejects a malformed CIDR with a reason code', async ({ request }) => {
    const res = await request.put(`${apiBase()}/api/v1/admin/network-zones`, {
      headers: { Authorization: `Bearer ${adminAccessToken}` },
      data: {
        enabled: false,
        restrict_admins: true,
        zones: [{ name: 'dev', cidrs: ['10.20.0.0/40'], environments: ['DEVELOPMENT'] }],
      },
    });
    expect(res.status()).toBe(422);
    const body = await res.json();
    expect(body.error).toBe('NETWORK_ZONE_SETTINGS_INVALID');
    expect(body.reason).toBe('INVALID_CIDR');
  });
});
