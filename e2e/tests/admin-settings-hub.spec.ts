import { test, expect, type APIRequestContext, type Page } from '@playwright/test';
import {
  acceptInvitationViaApi,
  inviteUserViaApi,
  loginViaApi,
  waitForInviteToken,
} from '../helpers/datasources';
import { ADMIN_EMAIL, ADMIN_PASSWORD, login } from '../helpers/login';

// The settings hub at /admin (#1465): cards for every configuration page the user's own sidebar
// offers. Status pills are only checked for presence: which one a card shows depends on what
// concurrent specs have configured in the shared organization.

const PASSWORD = 'SettingsHub!123';

const settingsLink = (page: Page) => page.locator('a.af-sidebar-item[href="/admin"]');
const card = (page: Page, href: string) =>
  page.locator('.af-hub-card', { has: page.locator(`a[href="${href}"]`) });

async function provisionUser(
  request: APIRequestContext,
  role: 'REVIEWER' | 'ANALYST',
): Promise<string> {
  const adminToken = await loginViaApi(request, ADMIN_EMAIL, ADMIN_PASSWORD);
  const email = `hub-${role.toLowerCase()}-${Date.now()}@e2e.local`;
  const displayName = `Hub ${role}`;
  await inviteUserViaApi(request, adminToken, email, displayName, role);
  const token = await waitForInviteToken(request, email);
  await acceptInvitationViaApi(request, token, PASSWORD, displayName);
  return email;
}

test.describe('settings hub (#1465)', () => {
  test.describe.configure({ timeout: 60_000 });

  test('an admin opens it from the sidebar, filters, and follows a card', async ({ page }) => {
    await login(page);
    await settingsLink(page).click();
    await page.waitForURL('**/admin', { timeout: 15_000 });
    await expect(page.getByRole('heading', { name: 'Settings', exact: true })).toBeVisible();
    await expect(settingsLink(page)).toHaveClass(/active/);
    await expect(page.getByRole('link', { name: /^View docs/ })).toHaveAttribute(
      'href',
      'https://accessflow.io/docs/configuration/users-roles/#cfg-settings-hub',
    );

    await expect(card(page, '/admin/languages')).toBeVisible();
    await expect(card(page, '/admin/review-plans')).toContainText(
      /Configured|Not configured|Needs attention/,
    );

    await page.getByRole('textbox', { name: 'Search settings' }).fill('review');
    await expect(card(page, '/admin/languages')).toHaveCount(0);
    // The middle of the card, not its title: the link is stretched over the whole card.
    await card(page, '/admin/review-plans').click();
    await page.waitForURL('**/admin/review-plans', { timeout: 15_000 });
    await expect(page.getByRole('heading', { name: 'Review plans', exact: true })).toBeVisible();
  });

  test('a reviewer sees only the card their role allows, without statuses', async ({
    page,
    request,
  }) => {
    const email = await provisionUser(request, 'REVIEWER');
    let checkupRequests = 0;
    page.on('request', (r) => {
      if (r.url().includes('/admin/configuration-checkup')) checkupRequests += 1;
    });
    await login(page, email, PASSWORD);
    await settingsLink(page).click();
    await expect(card(page, '/admin/access-requests')).toBeVisible();
    await expect(page.locator('.af-hub-card')).toHaveCount(1);
    expect(checkupRequests).toBe(0);
  });

  test('an analyst has no Settings link', async ({ page, request }) => {
    const email = await provisionUser(request, 'ANALYST');
    await login(page, email, PASSWORD);
    await expect(page.locator('a.af-sidebar-item[href="/dashboard"]')).toBeVisible();
    await expect(settingsLink(page)).toHaveCount(0);
  });
});
