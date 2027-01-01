import { randomUUID } from 'node:crypto';
import { expect, test, type APIRequestContext, type Page } from '@playwright/test';
import {
  acceptInvitationViaApi,
  cancelQueryViaApi,
  createPostgresDatasource,
  createReviewPlanViaApi,
  deleteDatasource,
  deleteReviewPlanViaApi,
  findUserByEmailViaApi,
  grantPermissionViaApi,
  inviteUserViaApi,
  loginViaApi,
  waitForInviteToken,
} from '../helpers/datasources';
import { ADMIN_EMAIL, ADMIN_PASSWORD, login } from '../helpers/login';
import { openEditorOnDatasource, pickSelectOption } from '../helpers/ui';

const ANALYST_PASSWORD = 'Analyst-Pwd!123';

// Query tabs in the editor (#1498), as an invited analyst with two datasources of their own.
test.describe.configure({ timeout: 120_000 });

test.describe('editor tabs (#1498)', () => {
  const run = randomUUID().slice(0, 8);
  const analystEmail = `af1498-${run}@e2e.local`;
  const ledger = `E2E AF1498 ledger ${run}`;
  const orders = `E2E AF1498 orders ${run}`;
  const cleanup: Array<(request: APIRequestContext) => Promise<void>> = [];
  let analystToken = '';

  test.beforeAll(async ({ request }) => {
    const adminToken = await loginViaApi(request, ADMIN_EMAIL, ADMIN_PASSWORD);
    await inviteUserViaApi(request, adminToken, analystEmail, 'AF-1498 analyst', 'ANALYST');
    const invite = await waitForInviteToken(request, analystEmail);
    await acceptInvitationViaApi(request, invite, ANALYST_PASSWORD, 'AF-1498 analyst');
    const { id: analystId } = await findUserByEmailViaApi(request, adminToken, analystEmail);
    analystToken = await loginViaApi(request, analystEmail, ANALYST_PASSWORD);

    const plan = await createReviewPlanViaApi(request, adminToken, {
      name: `E2E AF1498 plan ${run}`,
    });
    cleanup.push((api) => deleteReviewPlanViaApi(api, adminToken, plan.id));
    for (const name of [ledger, orders]) {
      const { id } = await createPostgresDatasource(request, adminToken, {
        name,
        reviewPlanId: plan.id,
      });
      cleanup.push((api) => deleteDatasource(api, adminToken, id));
      await grantPermissionViaApi(request, adminToken, id, analystId);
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

  const tab = (page: Page, name: string | RegExp) => page.getByRole('tab', { name });
  const editor = (page: Page) => page.locator('.cm-content');
  const datasource = (page: Page) => page.locator('.ant-select').first();
  const typeSql = async (page: Page, sql: string) => {
    await editor(page).click();
    await page.keyboard.insertText(sql);
    await expect(editor(page)).toHaveText(sql);
  };

  test('keeps two queries apart, over a reload, and submits one of them', async ({
    page,
    request,
  }) => {
    await login(page, analystEmail, ANALYST_PASSWORD);
    await openEditorOnDatasource(page, ledger);
    await typeSql(page, 'SELECT 201');
    await page.getByPlaceholder('Why are you running this query?').fill(`Ledger ${run}`);

    // A new tab starts on the same datasource and is otherwise empty.
    await page.getByTestId('editor-tab-add').click();
    await expect(datasource(page)).toContainText(ledger);
    await pickSelectOption(page, page.getByRole('combobox').first(), orders);
    await typeSql(page, 'SELECT 202');

    await tab(page, /^Query 1/).click();
    await expect(editor(page)).toHaveText('SELECT 201');
    await expect(datasource(page)).toContainText(ledger);

    await tab(page, /^Query 1/).press('F2');
    await page.getByRole('textbox', { name: 'Tab name' }).fill('Month end');
    await page.keyboard.press('Enter');
    await expect(tab(page, /^Month end/)).toBeFocused();

    await page.reload();
    await expect(page.getByText('2 queries restored from your last visit.')).toBeVisible();
    await expect(tab(page, /^Month end/)).toHaveAttribute('aria-selected', 'true');
    await expect(editor(page)).toHaveText('SELECT 201');
    await expect(page.getByPlaceholder('Why are you running this query?')).toHaveValue(
      `Ledger ${run}`,
    );

    await page.getByRole('button', { name: 'Submit for review' }).click();
    await page.waitForURL(/\/queries\/[0-9a-f-]{36}$/, { timeout: 15_000 });
    const queryId = page.url().split('/').pop() ?? '';

    // Only the submitted tab is gone.
    await page.goto('/editor');
    await expect(page.getByRole('tab')).toHaveCount(1);
    await expect(editor(page)).toHaveText('SELECT 202');
    await expect(datasource(page)).toContainText(orders);

    // A duplicate opens beside the query in progress, and a reload does not open it twice.
    await page.goto(`/queries/${queryId}`);
    await page.getByRole('button', { name: 'Duplicate' }).click();
    await expect(editor(page)).toHaveText('SELECT 201');
    await expect(page.getByRole('tab')).toHaveCount(2);
    await page.reload();
    await expect(editor(page)).toHaveText('SELECT 201');
    await expect(page.getByRole('tab')).toHaveCount(2);

    // Withdrawn again, so that no pending row is left in the shared review queue.
    await cancelQueryViaApi(request, analystToken, queryId);
  });

  test('closes tabs with the keyboard, and asks when one holds a query', async ({ page }) => {
    await login(page, analystEmail, ANALYST_PASSWORD);
    await openEditorOnDatasource(page, orders);
    await typeSql(page, 'SELECT 203');
    await page.getByTestId('editor-tab-add').press('Enter');
    await expect(tab(page, 'Query 2')).toHaveAttribute('aria-selected', 'true');

    // An empty one closes at once.
    await tab(page, 'Query 2').press('Delete');
    await expect(page.getByRole('tab')).toHaveCount(1);
    await expect(tab(page, /^Query 1/)).toBeFocused();

    await page.keyboard.press('Delete');
    const dialog = page.getByRole('dialog');
    await dialog.getByRole('button', { name: 'Cancel' }).click();
    await expect(dialog).toBeHidden();
    await expect(editor(page)).toHaveText('SELECT 203');

    await page.getByRole('button', { name: 'Close Query 1' }).click();
    await dialog.getByRole('button', { name: 'Close tab' }).click();
    await expect(editor(page)).not.toContainText('SELECT 203');
    await expect(datasource(page)).toContainText(orders);
  });
});
