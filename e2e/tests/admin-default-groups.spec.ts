import { expect, test } from '@playwright/test';
import {
  acceptInvitationViaApi,
  inviteUserViaApi,
  loginViaApi,
  waitForInviteToken,
} from '../helpers/datasources';
import { createGroupViaApi, deleteGroupViaApi } from '../helpers/groups';
import { login } from '../helpers/login';
import { findRowAcrossPages } from '../helpers/ui';

const ADMIN_EMAIL = 'e2e@accessflow.test';
const ADMIN_PASSWORD = 'E2ePassword!123';
const SUFFIX = `fe1493-${Date.now()}`;
const GROUP_NAME = `Everyone ${SUFFIX}`;
const INVITEE_EMAIL = `e2e-default-group-${SUFFIX}@e2e.local`;

// Runs in the `serial` project: while the group is a default one, every user that another spec
// creates would join it.
test.describe('/admin/groups — default group for new users (#1493)', () => {
  let adminAccessToken = '';
  let groupId = '';

  test.beforeAll(async ({ request }) => {
    adminAccessToken = await loginViaApi(request, ADMIN_EMAIL, ADMIN_PASSWORD);
    groupId = await createGroupViaApi(request, adminAccessToken, GROUP_NAME);
  });

  test.afterAll(async ({ request }) => {
    if (groupId) await deleteGroupViaApi(request, adminAccessToken, groupId);
  });

  test('a person who accepts an invitation joins the default group', async ({ page, request }) => {
    await login(page, ADMIN_EMAIL, ADMIN_PASSWORD);
    await page.goto('/admin/groups');
    const row = page.getByRole('row').filter({ hasText: GROUP_NAME });
    await findRowAcrossPages(page, row);
    await row.getByRole('button', { name: 'Edit' }).click();

    const dialog = page.getByRole('dialog').filter({ hasText: 'Edit user group' });
    const toggle = dialog.getByRole('switch', { name: 'Default for new users' });
    await expect(toggle).not.toBeChecked();
    await toggle.click();
    await dialog.getByRole('button', { name: /Save/i }).click();
    await expect(dialog).toBeHidden({ timeout: 10_000 });
    await expect(row.getByText('Default for new users', { exact: true })).toBeVisible({
      timeout: 10_000,
    });

    // The invite form says so before anyone is invited.
    await page.goto('/admin/users?tab=invitations');
    await page.getByRole('button', { name: 'Invite via email', exact: true }).first().click();
    await expect(
      page.getByRole('dialog', { name: 'Invite a teammate' }).getByText(GROUP_NAME),
    ).toBeVisible({ timeout: 10_000 });

    await inviteUserViaApi(request, adminAccessToken, INVITEE_EMAIL, 'Newcomer', 'ANALYST');
    const token = await waitForInviteToken(request, INVITEE_EMAIL);
    await acceptInvitationViaApi(request, token, 'Invitee-Pwd!123', 'Newcomer');

    await page.goto(`/admin/groups/${groupId}`);
    await expect(page.getByRole('row').filter({ hasText: INVITEE_EMAIL })).toBeVisible({
      timeout: 10_000,
    });
  });
});
