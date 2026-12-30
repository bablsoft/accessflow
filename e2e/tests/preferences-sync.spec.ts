import { randomUUID } from 'node:crypto';
import { expect, test, type Page } from '@playwright/test';
import {
  acceptInvitationViaApi,
  inviteUserViaApi,
  loginViaApi,
  waitForInviteToken,
} from '../helpers/datasources';
import { ADMIN_EMAIL, ADMIN_PASSWORD, login } from '../helpers/login';
import { getPreferencesViaApi } from '../helpers/preferences';

// #1504: theme, dashboard layout and hidden list columns follow the user to another browser, and a change made
// while the server is unreachable survives a reload and reaches it later. The user is this spec's own,
// because `login` keeps the shared admin's preferences out of the server.

const PASSWORD = 'Analyst-Pwd!123';
const email = `af1504-${randomUUID()}@e2e.local`;

const html = (page: Page) => page.locator('html');

/** Resolves once a PATCH that carries `key` was accepted. */
const stored = (page: Page, key: string) =>
  page.waitForResponse(
    (r) =>
      r.url().endsWith('/api/v1/me/preferences') &&
      r.request().method() === 'PATCH' &&
      key in (r.request().postDataJSON() as { preferences: Record<string, unknown> }).preferences &&
      r.ok(),
    { timeout: 15_000 },
  );

/** Signs in and waits until the stored preferences were read. */
async function loginSynced(page: Page): Promise<void> {
  const read = page.waitForResponse(
    (r) => r.url().endsWith('/api/v1/me/preferences') && r.request().method() === 'GET' && r.ok(),
    { timeout: 15_000 },
  );
  await Promise.all([read, login(page, email, PASSWORD)]);
  await expect(page.getByTestId('dashboard-widget-trends')).toBeAttached({ timeout: 15_000 });
}

test.describe.configure({ timeout: 90_000 });

test.describe.serial('preference sync (#1504)', () => {
  test.beforeAll(async ({ request }) => {
    const adminToken = await loginViaApi(request, ADMIN_EMAIL, ADMIN_PASSWORD);
    await inviteUserViaApi(request, adminToken, email, 'AF-1504 analyst', 'ANALYST');
    const invite = await waitForInviteToken(request, email);
    await acceptInvitationViaApi(request, invite, PASSWORD, 'AF-1504 analyst');
  });

  test('theme, a hidden widget and a hidden list column appear in a second browser', async ({ page, browser }) => {
    await loginSynced(page);
    await expect(html(page)).toHaveAttribute('data-theme', 'light');

    const themeStored = stored(page, 'ui.theme');
    await page.getByRole('button', { name: 'Dark theme' }).click();
    await themeStored;

    const layoutStored = stored(page, 'dashboard.layout');
    await expect(page.getByTestId('dashboard-widget-riskMix')).toBeAttached();
    await page.getByRole('button', { name: 'Customize' }).click();
    await page.getByRole('menuitem', { name: 'Risk mix' }).click();
    await layoutStored;

    // #1506: hidden columns are stored per list.
    const columnsStored = stored(page, 'lists.queries');
    await page.goto('/queries');
    await page.getByRole('button', { name: /Columns/ }).click();
    await page.getByRole('checkbox', { name: 'Submitter' }).uncheck();
    await columnsStored;

    const other = await browser.newContext();
    try {
      const otherPage = await other.newPage();
      await loginSynced(otherPage);
      await expect(html(otherPage)).toHaveAttribute('data-theme', 'dark');
      await expect(otherPage.getByTestId('dashboard-widget-riskMix')).toHaveCount(0);
      await otherPage.goto('/queries');
      await expect(otherPage.getByRole('columnheader', { name: 'Datasource' })).toBeVisible();
      await expect(otherPage.getByRole('columnheader', { name: 'Submitter' })).toHaveCount(0);
    } finally {
      await other.close();
    }
  });

  test('a change made while the server is unreachable survives a reload and is sent afterwards', async ({
    page,
    request,
  }) => {
    await loginSynced(page);
    await expect(html(page)).toHaveAttribute('data-theme', 'dark');

    // Only the API is cut off: with no network at all a reload could not load the app's scripts.
    const api = '**/api/v1/**';
    await page.context().route(api, (route) => route.abort('internetdisconnected'));
    await page.getByRole('button', { name: 'Light theme' }).click();
    await expect(html(page)).toHaveAttribute('data-theme', 'light');

    // Without a server the app cannot resume the session: it offers a retry, in the chosen theme.
    await page.reload();
    const retry = page.getByRole('button', { name: 'Retry' });
    await expect(retry).toBeVisible({ timeout: 15_000 });
    await expect(html(page)).toHaveAttribute('data-theme', 'light');

    const token = await loginViaApi(request, email, PASSWORD);
    expect((await getPreferencesViaApi(request, token))['ui.theme']).toBe('dark');

    await page.context().unroute(api);
    await retry.click();
    await expect
      .poll(async () => (await getPreferencesViaApi(request, token))['ui.theme'], {
        timeout: 15_000,
      })
      .toBe('light');
    await expect(html(page)).toHaveAttribute('data-theme', 'light');
  });
});
