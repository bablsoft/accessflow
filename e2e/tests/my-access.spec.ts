import { randomUUID } from 'node:crypto';
import { expect, test } from '@playwright/test';
import {
  acceptInvitationViaApi,
  createPostgresDatasource,
  deleteDatasource,
  findUserByEmailViaApi,
  grantPermissionViaApi,
  inviteUserViaApi,
  loginViaApi,
  waitForInviteToken,
  type CreatedDatasource,
} from '../helpers/datasources';
import { ADMIN_EMAIL, ADMIN_PASSWORD, login } from '../helpers/login';
import { expandNavSection } from '../helpers/nav';

const ANALYST_PASSWORD = 'Analyst-Pwd!123';
const GRANTED_TABLE = 'public.datasources';

// The self-service "My access" page (#1451). One invited analyst holding a standing grant — the
// kind that never shows on /access-requests — and one temporary grant, plus a datasource they hold
// nothing on. The requestable list is shared by the whole organization, so it is always asserted
// through the name filter.
test.describe.configure({ timeout: 120_000 });

test.describe('my access (#1451)', () => {
  const run = randomUUID();
  const analystEmail = `af1451-${run}@e2e.local`;
  let adminAccessToken = '';
  let standing: CreatedDatasource | null = null;
  let temporary: CreatedDatasource | null = null;
  let requestable: CreatedDatasource | null = null;

  test.beforeAll(async ({ request }) => {
    adminAccessToken = await loginViaApi(request, ADMIN_EMAIL, ADMIN_PASSWORD);
    await inviteUserViaApi(request, adminAccessToken, analystEmail, 'AF-1451 analyst', 'ANALYST');
    const token = await waitForInviteToken(request, analystEmail);
    await acceptInvitationViaApi(request, token, ANALYST_PASSWORD, 'AF-1451 analyst');
    const { id: analystId } = await findUserByEmailViaApi(request, adminAccessToken, analystEmail);

    standing = await createPostgresDatasource(request, adminAccessToken, {
      name: `E2E AF1451 standing ${run}`,
    });
    await grantPermissionViaApi(request, adminAccessToken, standing.id, analystId, {
      allowedTables: [GRANTED_TABLE],
    });
    temporary = await createPostgresDatasource(request, adminAccessToken, {
      name: `E2E AF1451 temporary ${run}`,
    });
    await grantPermissionViaApi(request, adminAccessToken, temporary.id, analystId, {
      expiresAt: new Date(Date.now() + 24 * 60 * 60 * 1000).toISOString(),
    });
    requestable = await createPostgresDatasource(request, adminAccessToken, {
      name: `E2E AF1451 requestable ${run}`,
    });
  });

  test.afterAll(async ({ request }) => {
    for (const ds of [standing, temporary, requestable]) {
      if (ds) await deleteDatasource(request, adminAccessToken, ds.id);
    }
  });

  test('shows what the analyst holds and leads to a request for what they do not', async ({
    page,
  }) => {
    if (!standing || !temporary || !requestable) throw new Error('beforeAll did not seed');

    await login(page, analystEmail, ANALYST_PASSWORD);
    await expandNavSection(page, 'Workflow', 'Access & lifecycle');
    await page.locator('a.af-sidebar-item[href="/my-access"]').click();
    await expect(page.getByRole('heading', { name: 'My access', exact: true })).toBeVisible();

    const held = page.getByRole('region', { name: 'Your access' });
    const standingRow = held.getByRole('row').filter({ hasText: standing.name });
    await expect(standingRow).toBeVisible({ timeout: 15_000 });
    await expect(standingRow).toContainText('Read');
    await expect(standingRow).toContainText('Direct');
    await expect(standingRow).toContainText('No expiry');
    // No request can be approved next to a grant without expiry, so none is offered.
    await expect(standingRow.getByRole('button', { name: /^Request more/ })).toHaveCount(0);

    const temporaryRow = held.getByRole('row').filter({ hasText: temporary.name });
    await expect(temporaryRow).toContainText(/\d+h.* left|1d left/);
    await expect(temporaryRow.getByRole('button', { name: /^Request more/ })).toBeVisible();

    await standingRow.getByRole('button', { name: /^Details/ }).click();
    const drawer = page.getByRole('dialog');
    await expect(drawer).toContainText(GRANTED_TABLE, { timeout: 15_000 });
    await expect(drawer.getByText('Every table')).toHaveCount(0);
    await drawer.getByRole('button', { name: 'Close' }).click();
    await expect(drawer).toBeHidden();

    const available = page.getByRole('region', { name: 'Available to request' });
    const filter = available.getByRole('textbox', { name: 'Filter by name' });
    await filter.fill(standing.name);
    await expect(available.getByText('No datasource matches this name')).toBeVisible();
    await filter.fill(requestable.name);
    const requestableRow = available.getByRole('row').filter({ hasText: requestable.name });
    await expect(requestableRow).toBeVisible();
    await requestableRow.getByRole('button', { name: /^Request access/ }).click();

    await expect(page.getByRole('heading', { name: 'Request access', exact: true })).toBeVisible();
    const form = page.locator('form#access-request');
    await expect(form).toContainText(requestable.name, { timeout: 15_000 });
    await expect(form.getByRole('checkbox', { name: 'Read' })).toBeChecked();
    await form.getByRole('button', { name: 'Submit request' }).click();
    await expect(page.getByText('Access request submitted')).toBeVisible({ timeout: 15_000 });

    // Back through the header link: the datasource now carries the pending tag.
    await page.getByRole('link', { name: 'See my access' }).click();
    await expect(page.getByRole('heading', { name: 'My access', exact: true })).toBeVisible();
    await filter.fill(requestable.name);
    await expect(requestableRow).toContainText('Request pending', { timeout: 15_000 });
  });
});
