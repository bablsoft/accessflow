import { randomUUID } from 'node:crypto';
import { expect, test, type APIRequestContext, type Page } from '@playwright/test';
import {
  acceptInvitationViaApi,
  createPostgresDatasource,
  createRoleViaApi,
  deleteDatasource,
  findUserByEmailViaApi,
  grantPermissionViaApi,
  inviteUserViaApi,
  loginViaApi,
  waitForInviteToken,
} from '../helpers/datasources';
import { ADMIN_EMAIL, ADMIN_PASSWORD, login } from '../helpers/login';

// #1470: the welcome card on the dashboard. A new user sees their first steps, the steps tick
// themselves from real data, and dismissing the card is remembered on the server.

const PASSWORD = 'Welcome-Pwd!123';
const RUN = randomUUID();
const requesterEmail = `af1470-requester-${RUN}@e2e.local`;
const reviewerEmail = `af1470-reviewer-${RUN}@e2e.local`;

const card = (page: Page) => page.getByRole('region', { name: 'Getting started' });
const step = (page: Page, name: string) => card(page).getByRole('listitem').filter({ hasText: name });

/** Resolves once a PATCH of the onboarding state was accepted. */
const stateStored = (page: Page) =>
  page.waitForResponse(
    (r) =>
      r.url().endsWith('/api/v1/me/preferences') &&
      r.request().method() === 'PATCH' &&
      (r.request().postData() ?? '').includes('onboarding.state') &&
      r.ok(),
    { timeout: 15_000 },
  );

/** For asserting that the card is absent: resolves when everything it waits for has been read. */
async function openDashboard(page: Page, open: () => Promise<unknown>): Promise<void> {
  const read = (path: string) =>
    page.waitForResponse(
      (r) => r.request().method() === 'GET' && new URL(r.url()).pathname === path && r.ok(),
      { timeout: 15_000 },
    );
  await Promise.all([read('/api/v1/me/preferences'), read('/api/v1/dashboard/summary'), open()]);
  await expect(page.getByRole('heading', { level: 1, name: 'Dashboard' })).toBeVisible();
  await page.waitForLoadState('networkidle');
}

async function acceptInvitation(request: APIRequestContext, email: string): Promise<void> {
  await acceptInvitationViaApi(request, await waitForInviteToken(request, email), PASSWORD);
}

test.describe.configure({ timeout: 90_000 });

test.describe.serial('welcome card (#1470)', () => {
  let adminToken: string;
  let datasourceId: string | undefined;

  test.beforeAll(async ({ request }) => {
    adminToken = await loginViaApi(request, ADMIN_EMAIL, ADMIN_PASSWORD);
    const role = await createRoleViaApi(request, adminToken, `Welcome reviewer ${RUN}`, [
      'QUERY_REVIEW',
    ]);
    await inviteUserViaApi(request, adminToken, requesterEmail, 'Dana Requester', 'ANALYST');
    await inviteUserViaApi(request, adminToken, reviewerEmail, 'Robin Reviewer', null, role.id);
    await acceptInvitation(request, requesterEmail);
    await acceptInvitation(request, reviewerEmail);
  });

  test.afterAll(async ({ request }) => {
    if (datasourceId) await deleteDatasource(request, adminToken, datasourceId);
  });

  test('a new user sees their first steps, and nothing covers the page', async ({ page }) => {
    await login(page, requesterEmail, PASSWORD);
    await expect(card(page)).toBeVisible({ timeout: 15_000 });
    // This user never gave a name, which is optional: the greeting falls back to the address.
    await expect(card(page).getByRole('heading', { level: 2 })).toHaveText(
      `Welcome to AccessFlow, ${requesterEmail}`,
    );
    await expect(card(page).getByText(/This is where you work with your databases/)).toBeVisible();
    await expect(card(page).getByText(/You review other people's requests/)).toHaveCount(0);
    // No tour of the editor yet: without a datasource it is an empty page.
    await expect(card(page).getByRole('listitem')).toHaveCount(2);
    await expect(step(page, 'Get access to a datasource').getByText('Done')).toHaveCount(0);
    await expect(page.locator('.ant-modal-mask, .ant-drawer-mask, .ant-tour')).toHaveCount(0);

    await step(page, 'Get access to a datasource')
      .getByRole('button', { name: 'Request access' })
      .click();
    await expect(page).toHaveURL(/\/access-requests$/);
    await expect(page.getByRole('heading', { name: 'Request access', exact: true })).toBeVisible();
  });

  test('the datasource step ticks itself once access is granted', async ({ page, request }) => {
    const datasource = await createPostgresDatasource(request, adminToken, {
      name: `Welcome ${RUN}`,
    });
    datasourceId = datasource.id;
    const requester = await findUserByEmailViaApi(request, adminToken, requesterEmail);
    await grantPermissionViaApi(request, adminToken, datasource.id, requester!.id, {
      canRead: true,
    });

    await login(page, requesterEmail, PASSWORD);
    const access = step(page, 'Get access to a datasource');
    await expect(access.getByText('Done')).toBeVisible({ timeout: 15_000 });
    await expect(access.getByRole('button')).toHaveCount(0);
    await expect(
      step(page, 'Submit your first query').getByRole('button', { name: 'Open editor' }),
    ).toBeVisible();
    await expect(
      step(page, 'Take a tour of the query editor').getByRole('button', { name: 'Tour the editor' }),
    ).toBeVisible();
    // Only the pages of their own sidebar: this user has no review queue.
    await expect(step(page, 'Take a tour of the review queue')).toHaveCount(0);
  });

  test('dismissing it lasts, also in a second browser, until the Help menu brings it back', async ({
    page,
    browser,
  }) => {
    await login(page, requesterEmail, PASSWORD);
    await expect(card(page)).toBeVisible({ timeout: 15_000 });
    const dismissed = stateStored(page);
    await card(page).getByRole('button', { name: 'Dismiss' }).click();
    await expect(card(page)).toHaveCount(0);
    await dismissed;
    await openDashboard(page, () => page.reload());
    await expect(card(page)).toHaveCount(0);

    const other = await browser.newContext();
    try {
      const otherPage = await other.newPage();
      await openDashboard(otherPage, () => login(otherPage, requesterEmail, PASSWORD));
      await expect(card(otherPage)).toHaveCount(0);

      await otherPage.goto('/queries');
      await otherPage.getByRole('button', { name: 'Help and tours' }).click();
      const restored = stateStored(otherPage);
      await otherPage.getByRole('menuitem', { name: 'Getting started' }).click();
      await expect(otherPage).toHaveURL(/\/dashboard$/);
      await expect(card(otherPage)).toBeVisible({ timeout: 15_000 });
      await restored;
    } finally {
      await other.close();
    }

    await page.reload();
    await expect(card(page)).toBeVisible({ timeout: 15_000 });
  });

  test('a role that only reviews is done once it opened the queue, tour or no tour', async ({ page }) => {
    await login(page, reviewerEmail, PASSWORD);
    await expect(card(page)).toBeVisible({ timeout: 15_000 });
    await expect(card(page).getByText(/You review other people's requests/)).toBeVisible();
    await expect(card(page).getByText(/This is where you work/)).toHaveCount(0);
    await expect(card(page).getByRole('listitem')).toHaveCount(2);
    await expect(
      step(page, 'Take a tour of the review queue').getByRole('button', { name: 'Tour the queue' }),
    ).toBeVisible();
    await expect(step(page, 'Take a tour of the query editor')).toHaveCount(0);

    const recorded = stateStored(page);
    await card(page).getByRole('button', { name: 'Open queue' }).click();
    await expect(page.getByRole('heading', { level: 1, name: 'Review queue' })).toBeVisible();
    await recorded;
    // The tour is still open, and does not keep the card (#1472).
    await openDashboard(page, () => page.goto('/dashboard'));
    await expect(card(page)).toHaveCount(0);
  });
});
