import { randomUUID } from 'node:crypto';
import { expect, test, type APIRequestContext, type Page } from '@playwright/test';
import {
  acceptInvitationViaApi,
  cancelQueryViaApi,
  createPostgresDatasource,
  createReviewPlanViaApi,
  deleteDatasource,
  deleteReviewPlanViaApi,
  inviteUserViaApi,
  loginViaApi,
  waitForInviteToken,
} from '../helpers/datasources';
import { ADMIN_EMAIL, ADMIN_PASSWORD, login } from '../helpers/login';
import { getPreferencesViaApi } from '../helpers/preferences';
import { openEditorOnDatasource } from '../helpers/ui';

// #1499: favourite and recently used datasources, which follow the user to another browser. The user
// is this spec's own, because `login` keeps the shared admin's preferences out of the server, and an
// admin, because only they see /datasources.

const PASSWORD = 'Favorites-Pwd!123';

test.describe.configure({ timeout: 120_000 });

test.describe('favourite and recent datasources (#1499)', () => {
  const run = randomUUID().slice(0, 8);
  const email = `af1499-${run}@e2e.local`;
  // The server lists the newest first, so without a favourite `starred` comes before `used`.
  const used = { id: '', name: `E2E AF1499 used ${run}` };
  const starred = { id: '', name: `E2E AF1499 starred ${run}` };
  const cleanup: Array<(request: APIRequestContext) => Promise<void>> = [];
  let token = '';

  test.beforeAll(async ({ request }) => {
    const adminToken = await loginViaApi(request, ADMIN_EMAIL, ADMIN_PASSWORD);
    await inviteUserViaApi(request, adminToken, email, 'AF-1499 admin', 'ADMIN');
    const invite = await waitForInviteToken(request, email);
    await acceptInvitationViaApi(request, invite, PASSWORD, 'AF-1499 admin');
    token = await loginViaApi(request, email, PASSWORD);

    const plan = await createReviewPlanViaApi(request, adminToken, {
      name: `E2E AF1499 plan ${run}`,
    });
    cleanup.push((api) => deleteReviewPlanViaApi(api, adminToken, plan.id));
    for (const ds of [used, starred]) {
      const { id } = await createPostgresDatasource(request, adminToken, {
        name: ds.name,
        reviewPlanId: plan.id,
      });
      ds.id = id;
      cleanup.push((api) => deleteDatasource(api, adminToken, id));
    }
  });

  test.afterAll(async ({ request }) => {
    // Newest first: a datasource goes before the review plan it uses.
    const failures: unknown[] = [];
    for (const remove of cleanup.reverse()) {
      await remove(request).catch((error: unknown) => failures.push(error));
    }
    expect(failures).toEqual([]);
  });

  const star = (page: Page, name: string, favorite: boolean) =>
    page.getByRole('button', {
      name: favorite ? `Remove ${name} from favourites` : `Add ${name} to favourites`,
    });

  /** The stored value, which a click reaches only after the page has shown it. */
  const expectStored = (request: APIRequestContext, key: string, ids: string[]) =>
    expect
      .poll(async () => (await getPreferencesViaApi(request, token))[key], { timeout: 15_000 })
      .toEqual(ids);

  /** Opens the editor's picker and expects its groups to start with these rows. */
  const expectPickerStarts = async (page: Page, rows: string[]) => {
    await page.goto('/editor');
    await expect(page.getByTestId('datasource-favorite-toggle')).toBeVisible({ timeout: 15_000 });
    const picker = page.getByRole('combobox').first();
    await picker.click();
    // The search narrows the list to this run's datasources, and keeps the groups they are in.
    await picker.fill(run);
    await expect(page.locator('.ant-select-dropdown:visible .ant-select-item')).toHaveText(rows);
    await page.keyboard.press('Escape');
  };

  const cardOrder = (page: Page) => page.locator('.af-ds-card-name');

  test('a star and a submitted query reorder the picker, in every browser', async ({
    page,
    browser,
    request,
  }) => {
    await login(page, email, PASSWORD);
    await openEditorOnDatasource(page, starred.name);
    await star(page, starred.name, false).click();
    await expect(star(page, starred.name, true)).toHaveAttribute('aria-pressed', 'true');
    await expectStored(request, 'datasources.favorites', [starred.id]);

    await page.reload();
    await expectPickerStarts(page, ['Favourites', starred.name, 'All datasources', used.name]);

    await openEditorOnDatasource(page, used.name);
    await page.locator('.cm-content').click();
    await page.keyboard.insertText('SELECT 1');
    await page.getByPlaceholder('Why are you running this query?').fill(`AF-1499 ${run}`);
    await page.getByRole('button', { name: 'Submit for review' }).click();
    await page.waitForURL(/\/queries\/[0-9a-f-]{36}$/, { timeout: 15_000 });
    await cancelQueryViaApi(request, token, page.url().split('/').pop() ?? '');
    await expectStored(request, 'datasources.recent', [used.id]);

    const grouped = ['Favourites', starred.name, 'Recent', used.name];
    await expectPickerStarts(page, grouped);

    const other = await browser.newContext();
    try {
      const otherPage = await other.newPage();
      await login(otherPage, email, PASSWORD);
      await expectPickerStarts(otherPage, grouped);
    } finally {
      await other.close();
    }
  });

  test('a favourite comes first on /datasources until its star is taken back', async ({
    page,
    request,
  }) => {
    await login(page, email, PASSWORD);
    await page.goto('/datasources');
    await page.getByPlaceholder('Search datasources…').fill(run);
    // Independent of the test before: only `used`, the older one, is a favourite from here on.
    await expect(cardOrder(page)).toHaveCount(2);
    await expect(page.getByTestId('datasource-favorite-toggle')).toHaveCount(2);
    if (await star(page, starred.name, true).isVisible()) {
      await star(page, starred.name, true).click();
    }
    await expect(cardOrder(page)).toHaveText([starred.name, used.name]);

    await star(page, used.name, false).click();
    await expect(cardOrder(page)).toHaveText([used.name, starred.name]);
    // The star is a target of its own, not a part of the card's link.
    await expect(page).toHaveURL(/\/datasources$/);
    await expectStored(request, 'datasources.favorites', [used.id]);

    await star(page, used.name, true).click();
    await expect(cardOrder(page)).toHaveText([starred.name, used.name]);
    await expectStored(request, 'datasources.favorites', []);
  });
});
