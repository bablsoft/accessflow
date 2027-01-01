import { randomUUID } from 'node:crypto';
import { test, expect, type Locator, type Page } from '@playwright/test';
import {
  acceptInvitationViaApi,
  findUserByEmailViaApi,
  loginViaApi,
  waitForInviteToken,
} from '../helpers/datasources';
import { createGroupViaApi, deleteGroupViaApi } from '../helpers/groups';
import { login } from '../helpers/login';

const ADMIN_EMAIL = 'e2e@accessflow.test';
const ADMIN_PASSWORD = 'E2ePassword!123';

// Every test, and every repeat of it, gets its own addresses: one that was used before is answered
// "Already invited". No mailbox is purged, because this spec runs in the parallel project, next to
// other specs that wait for their own mail.
let run = '';
const address = (name: string) => `${name}-${run}@e2e.local`;

test.beforeEach(() => {
  run = `fe1494-${randomUUID().slice(0, 8)}`;
});

async function openDrawer(page: Page): Promise<Locator> {
  await page.goto('/admin/users');
  // The arrow next to the primary invite button; its menu opens on hover.
  await page.locator('.ant-dropdown-trigger.ant-btn-primary').hover();
  await page.getByRole('menuitem', { name: 'Invite several people' }).click();
  const drawer = page.getByRole('dialog', { name: 'Invite several people' });
  await expect(drawer.getByText('Who do you want to invite?')).toBeVisible();
  return drawer;
}

/** The text of each row, top to bottom. Not innerText: the status pills are upper-cased by CSS. */
async function rows(drawer: Locator): Promise<string[]> {
  return drawer.locator('tbody tr.ant-table-row').allTextContents();
}

test.describe('/admin/users — invite several people', () => {
  test('a pasted list is checked, sent, and safe to send again', async ({ page, request }) => {
    const people = ['one', 'two', 'three'].map(address);
    await login(page, ADMIN_EMAIL, ADMIN_PASSWORD);

    let posts = 0;
    page.on('request', (sent) => {
      if (sent.method() === 'POST' && sent.url().endsWith('/admin/users/invitations/bulk')) {
        posts += 1;
      }
    });

    let drawer = await openDrawer(page);
    await drawer
      .getByRole('textbox', { name: 'Emails' })
      .fill(`E2E One <${people[0]}>\nnot-an-email\n${people[1]}; ${ADMIN_EMAIL}, ${people[2]}`);
    await drawer.getByRole('button', { name: 'Continue' }).click();

    await expect(drawer.getByTestId('bulk-invite-counts')).toContainText('Ready: 4');
    await expect(drawer.getByTestId('bulk-invite-counts')).toContainText('With problems: 1');
    await expect(drawer.getByRole('row').filter({ hasText: 'not-an-email' })).toContainText(
      'This is not a valid email address.',
    );
    await expect(drawer.getByRole('row').filter({ hasText: people[0] })).toContainText('E2E One');
    expect(posts).toBe(0);

    await drawer.getByRole('button', { name: 'Send invitations' }).click();
    await expect(drawer.getByText('Invited: 3 of 4')).toBeVisible({ timeout: 10_000 });
    const sent = await rows(drawer);
    expect(sent).toHaveLength(4);
    [people[0], people[1], ADMIN_EMAIL, people[2]].forEach((email, index) => {
      expect(sent[index]).toContain(email);
    });
    expect(sent[2]).toContain('Already a member');
    expect(posts).toBe(1);

    await drawer.getByRole('button', { name: 'View invitations' }).click();
    await expect(page).toHaveURL(/\/admin\/users\?tab=invitations$/);
    await expect(drawer).toBeHidden();
    await expect(page.getByRole('row').filter({ hasText: people[2] })).toContainText('Pending');

    drawer = await openDrawer(page);
    await drawer.getByRole('textbox', { name: 'Emails' }).fill(people.join('\n'));
    await drawer.getByRole('button', { name: 'Continue' }).click();
    await drawer.getByRole('button', { name: 'Send invitations' }).click();
    await expect(drawer.getByText('Invited: 0 of 3')).toBeVisible({ timeout: 10_000 });
    for (const row of await rows(drawer)) {
      expect(row).toContain('Already invited');
    }

    // The second attempt must not have replaced the link in the first email.
    await acceptInvitationViaApi(
      request,
      await waitForInviteToken(request, people[0]),
      'Invitee-Pwd!123',
    );
    const token = await loginViaApi(request, ADMIN_EMAIL, ADMIN_PASSWORD);
    await expect(findUserByEmailViaApi(request, token, people[0])).resolves.toMatchObject({
      email: people[0],
    });
  });

  test('a CSV file can set the role and the groups of a row', async ({ page, request }) => {
    const token = await loginViaApi(request, ADMIN_EMAIL, ADMIN_PASSWORD);
    const groupName = `Bulk ${run}`;
    const groupId = await createGroupViaApi(request, token, groupName);
    try {
      await login(page, ADMIN_EMAIL, ADMIN_PASSWORD);
      const drawer = await openDrawer(page);
      await drawer.getByRole('tab', { name: 'Upload CSV' }).click();
      await drawer.locator('input[type="file"]').setInputFiles({
        name: 'people.csv',
        mimeType: 'text/csv',
        buffer: Buffer.from(
          'email,display_name,role,groups\n' +
            `${address('csv-a')},"Doe, Jane",reviewer,${groupName}\n` +
            `${address('csv-b')},,,\n` +
            `${address('csv-c')},,,No such group ${run}\n`,
        ),
      });
      await expect(drawer.getByText('people.csv')).toBeVisible();
      await drawer.getByRole('button', { name: 'Continue' }).click();

      const own = drawer.getByRole('row').filter({ hasText: address('csv-a') });
      await expect(own).toContainText('Doe, Jane');
      await expect(own).toContainText('Reviewer');
      await expect(own).toContainText(groupName);
      await expect(
        drawer.getByRole('row').filter({ hasText: address('csv-b') }),
      ).toContainText('Analyst');
      await expect(
        drawer.getByRole('row').filter({ hasText: address('csv-c') }),
      ).toContainText(`There is no group with this name: No such group ${run}`);

      await drawer.getByRole('button', { name: 'Send invitations' }).click();
      await expect(drawer.getByText('Invited: 2 of 2')).toBeVisible({ timeout: 10_000 });

      await page.goto(`/admin/users?tab=invitations&q=${address('csv-a')}`);
      const listed = page.getByRole('row').filter({ hasText: address('csv-a') });
      await expect(listed).toContainText('Reviewer');
      await expect(listed).toContainText(groupName);
    } finally {
      await deleteGroupViaApi(request, token, groupId);
    }
  });
});
