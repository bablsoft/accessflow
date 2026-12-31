import { randomUUID } from 'node:crypto';
import { expect, test, type APIRequestContext, type Page } from '@playwright/test';
import {
  acceptInvitationViaApi,
  approveQueryViaApi,
  createPostgresDatasource,
  createReviewPlanViaApi,
  createRoleViaApi,
  deleteDatasource,
  deleteReviewPlanViaApi,
  findUserByEmailViaApi,
  grantPermissionViaApi,
  inviteUserViaApi,
  listMailBodies,
  loginViaApi,
  submitQueryViaApi,
  waitForInviteToken,
  waitForNotificationViaApi,
  waitForQueryStatus,
} from '../helpers/datasources';
import { ADMIN_EMAIL, ADMIN_PASSWORD, login } from '../helpers/login';
import { pickSelectOption } from '../helpers/ui';

const PASSWORD = 'Submitter-Pwd!123';

// Personal notification settings (#1487). The settings belong to one user, so the spec uses a
// run-unique submitter: nothing here changes what another spec's user receives.
test.describe.configure({ mode: 'serial', timeout: 120_000 });

test.describe('notification settings on the profile page (#1487)', () => {
  const run = randomUUID().slice(0, 8);
  const email = `af1487-submitter-${run}@e2e.local`;
  const datasourceName = `E2E AF1487 ${run}`;
  let adminToken = '';
  let userToken = '';
  let datasourceId = '';
  let planId = '';

  test.beforeAll(async ({ request }) => {
    adminToken = await loginViaApi(request, ADMIN_EMAIL, ADMIN_PASSWORD);
    const role = await createRoleViaApi(
      request,
      adminToken,
      `AF-1487 submitter ${run}`,
      ['QUERY_SUBMIT_SELECT'],
      'profile-notification-preferences.spec.ts — isolated inbox owner',
    );
    await inviteUserViaApi(request, adminToken, email, 'AF-1487 Submitter', null, role.id);
    const invite = await waitForInviteToken(request, email);
    await acceptInvitationViaApi(request, invite, PASSWORD, 'AF-1487 Submitter');
    userToken = await loginViaApi(request, email, PASSWORD);
    const user = await findUserByEmailViaApi(request, adminToken, email);
    planId = (
      await createReviewPlanViaApi(request, adminToken, { name: `E2E AF1487 plan ${run}` })
    ).id;
    datasourceId = (
      await createPostgresDatasource(request, adminToken, {
        name: datasourceName,
        reviewPlanId: planId,
      })
    ).id;
    await grantPermissionViaApi(request, adminToken, datasourceId, user.id);
  });

  test.afterAll(async ({ request }) => {
    if (datasourceId) await deleteDatasource(request, adminToken, datasourceId);
    if (planId) await deleteReviewPlanViaApi(request, adminToken, planId);
  });

  async function openSettings(page: Page) {
    await login(page, email, PASSWORD);
    await page.goto('/profile');
    await expect(page.getByRole('switch', { name: 'My requests: In-app' })).toBeVisible({
      timeout: 15_000,
    });
  }

  async function setMyRequestsEmail(page: Page, mode: string) {
    await pickSelectOption(page, page.getByRole('combobox', { name: 'My requests: Email' }), mode);
    // Scoped: the display-name form on the same page has a Save button too.
    await page
      .locator('form#notification-preferences')
      .getByRole('button', { name: 'Save', exact: true })
      .click();
    await expect(page.getByText('Notification settings saved')).toBeVisible();
  }

  /** The value a combobox shows: AntD renders it next to the input, inside the form item. */
  const shownEmailMode = (page: Page) =>
    page.locator('.ant-form-item').filter({
      has: page.getByRole('combobox', { name: 'My requests: Email' }),
    });

  /** Submits as the user, approves as the admin, and waits for the in-app row. */
  async function approvedQuery(request: APIRequestContext, sql: string): Promise<string> {
    const { id } = await submitQueryViaApi(request, userToken, datasourceId, sql);
    await waitForQueryStatus(request, adminToken, id, 'PENDING_REVIEW');
    await approveQueryViaApi(request, adminToken, id);
    await waitForNotificationViaApi(
      request,
      userToken,
      (n) => n.event_type === 'QUERY_APPROVED' && JSON.stringify(n.payload).includes(id),
    );
    return id;
  }

  test('a new user gets everything, and security alerts cannot be switched off', async ({
    page,
  }) => {
    await openSettings(page);
    for (const category of [
      'Review requests',
      'Review reminders',
      'My requests',
      'Access and limits',
      'Operational alerts',
      'Security alerts',
    ]) {
      await expect(page.getByRole('switch', { name: `${category}: In-app` })).toBeChecked();
    }
    await expect(page.getByRole('switch', { name: 'Security alerts: In-app' })).toBeDisabled();
    await expect(page.getByRole('combobox', { name: 'Security alerts: Email' })).toBeDisabled();
    await expect(page.getByRole('switch', { name: 'My requests: In-app' })).toBeEnabled();
    await expect(shownEmailMode(page)).toContainText('Immediately');
  });

  test('switching off email stops the email but not the bell', async ({ page, request }) => {
    await openSettings(page);
    await setMyRequestsEmail(page, 'Off');
    await page.reload();
    await expect(shownEmailMode(page)).toContainText('Off', { timeout: 15_000 });

    const muted = await approvedQuery(request, `SELECT 'muted-${run}'`);
    await page.getByLabel('Notifications', { exact: true }).click();
    await expect(
      page
        .locator('.af-notif-row')
        .filter({ hasText: `Your query on ${datasourceName} was approved` }),
    ).toHaveCount(1, { timeout: 15_000 });
    await page.keyboard.press('Escape');

    await setMyRequestsEmail(page, 'Immediately');
    const mailed = await approvedQuery(request, `SELECT 'mailed-${run}'`);

    // Wait for the second email first. Looking for a missing one straight after the approval would
    // pass however slowly it was sent.
    await expect
      .poll(
        async () => (await listMailBodies(request, email)).some((body) => body.includes(mailed)),
        { timeout: 30_000 },
      )
      .toBe(true);
    const bodies = await listMailBodies(request, email);
    expect(bodies.filter((body) => body.includes(muted))).toEqual([]);
  });
});
