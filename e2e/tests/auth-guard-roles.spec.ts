import { randomUUID } from 'node:crypto';
import { test, expect, type APIRequestContext } from '@playwright/test';
import {
  acceptInvitationViaApi,
  inviteUserViaApi,
  loginViaApi,
  waitForInviteToken,
} from '../helpers/datasources';
import { login } from '../helpers/login';
import { expandNavSection } from '../helpers/nav';

const ADMIN_EMAIL = 'e2e@accessflow.test';
const ADMIN_PASSWORD = 'E2ePassword!123';

const ANALYST_PASSWORD = 'AnalystPass!123';

// AF-288 — assert the React `AuthGuard` (frontend/src/components/common/AuthGuard.tsx)
// decides who sees a route (since AF-522 the guard is permission-based — `requirePermission`
// checks the permissions array from the auth payload; system roles map to the
// same effective access as before):
//   1. No session → /login.
//   2. Session but required permission missing → the no-access screen, at the same URL (#1510).
//   3. Session and permission held → render the route.
// It also covers the two other dead ends of #1510: a path with no route, and an item the server
// answers 404 for.
//
// The backend's RBAC layer also returns 403 for non-admins hitting admin
// endpoints — that's covered indirectly by admin-users-invitations.spec.ts,
// admin-users-crud.spec.ts, and reviews-self-approval-blocked.spec.ts. This
// spec is single-purpose: the React guard. Adding a redundant 403 assertion
// here would dilute that focus.
//
// Note on the invitee role: the issue body says "EDITOR-role", but the actual
// Role enum is READONLY | ANALYST | REVIEWER | ADMIN. ANALYST is the default
// invitation role (DefaultUserInvitationService) and the realistic non-admin /
// non-reviewer role.

async function provisionAnalystUser(
  request: APIRequestContext,
  adminToken: string,
  email: string,
  displayName: string,
): Promise<void> {
  await inviteUserViaApi(request, adminToken, email, displayName, 'ANALYST');
  const token = await waitForInviteToken(request, email);
  await acceptInvitationViaApi(request, token, ANALYST_PASSWORD, displayName);
}

test.describe.serial('AuthGuard by role (AF-288)', () => {
  // Unique-suffix pattern matches admin-users-invitations.spec.ts — keeps the
  // invited email unique across reruns against the long-lived e2e Postgres
  // (the stack reuses volumes between `stack:up` cycles unless teardown runs
  // with `-v`).
  const UNIQUE_SUFFIX = `af288-${Date.now()}`;
  const ANALYST_EMAIL = `analyst-${UNIQUE_SUFFIX}@e2e.local`;
  const ANALYST_DISPLAY = `AF288 Analyst ${UNIQUE_SUFFIX}`;

  test.beforeAll(async ({ request }) => {
    const adminToken = await loginViaApi(request, ADMIN_EMAIL, ADMIN_PASSWORD);
    await provisionAnalystUser(request, adminToken, ANALYST_EMAIL, ANALYST_DISPLAY);
  });

  test('anonymous visiting /editor is redirected to /login', async ({ page }) => {
    await page.goto('/editor');
    await page.waitForURL('**/login', { timeout: 10_000 });
    // Asserting the form rendered (not just the URL) catches the case where
    // the SPA navigates but the LoginPage itself fails to mount.
    await expect(page.locator('#login-email')).toBeVisible();
    await expect(page.locator('#login-password')).toBeVisible();
  });

  for (const path of ['/admin/users', '/reviews']) {
    test(`ANALYST visiting ${path} sees the no-access screen at that URL`, async ({ page }) => {
      await login(page, ANALYST_EMAIL, ANALYST_PASSWORD);

      await page.goto(path);
      await expect(
        page.getByRole('heading', { level: 1, name: "You don't have access to this page" }),
      ).toBeVisible({ timeout: 15_000 });
      await expect(page).toHaveURL(new RegExp(`${path}$`));

      // It is part of the app: the sidebar is there, and the button leads to the role home. The
      // Database sub-section starts collapsed, so open it the way a user would.
      await expandNavSection(page, 'Workflow', 'Database');
      await expect(page.getByRole('link', { name: 'Query editor' })).toBeVisible();
      await page.getByRole('button', { name: 'Go to home' }).click();
      await expect(page).toHaveURL(/\/dashboard$/);
    });
  }

  test('an unknown path shows the not-found screen at that URL, and opens the search', async ({
    page,
  }) => {
    await login(page, ANALYST_EMAIL, ANALYST_PASSWORD);

    await page.goto('/no/such/page');
    await expect(page.getByRole('heading', { level: 1, name: 'Page not found' })).toBeVisible();
    await expect(page).toHaveURL(/\/no\/such\/page$/);

    await page.getByRole('button', { name: 'Open search' }).click();
    await expect(page.getByPlaceholder('Search pages, queries, datasources…')).toBeVisible();
  });

  test('anonymous visiting an unknown path is redirected to /login', async ({ page }) => {
    await page.goto('/no/such/page');
    await expect(page.locator('#login-email')).toBeVisible();
    await expect(page).toHaveURL(/\/login$/);
  });

  test('a query that does not exist shows the shared not-found wording', async ({ page }) => {
    await login(page, ANALYST_EMAIL, ANALYST_PASSWORD);

    const path = `/queries/${randomUUID()}`;
    await page.goto(path);
    await expect(
      page.getByText('This item does not exist, or you do not have access to it.'),
    ).toBeVisible();
    await expect(page).toHaveURL(new RegExp(`${path}$`));
    await page.getByRole('button', { name: 'Back to list' }).click();
    await expect(page).toHaveURL(/\/queries$/);
  });

  test('ADMIN can access /editor, /reviews, and /admin/users', async ({ page }) => {
    await login(page, ADMIN_EMAIL, ADMIN_PASSWORD);

    // /editor — login now lands on /dashboard, so navigate explicitly and assert ADMIN can reach the
    // editor (URL + sidebar-nav). The QueryEditorPage <h1> is conditional on having a datasource
    // selected; the sidebar nav link is not — it only renders for authenticated users in the shell.
    await page.goto('/editor');
    await expect(page).toHaveURL(/\/editor$/);
    // /editor is the active route, so its Database sub-section renders open on its own.
    await expect(
      page.getByRole('link', { name: 'Query editor' }),
    ).toBeVisible();

    // /reviews — guard is requireRole=['REVIEWER','ADMIN']. PageHeader emits
    // the <h1> unconditionally on this page.
    await page.goto('/reviews');
    await expect(page).toHaveURL(/\/reviews$/);
    await expect(
      page.getByRole('heading', { level: 1, name: 'Review queue' }),
    ).toBeVisible();

    // /admin/users — guard is requireRole='ADMIN'. <h1> is unconditional.
    await page.goto('/admin/users');
    await expect(page).toHaveURL(/\/admin\/users$/);
    await expect(
      page.getByRole('heading', { level: 1, name: 'Users' }),
    ).toBeVisible();
  });
});
