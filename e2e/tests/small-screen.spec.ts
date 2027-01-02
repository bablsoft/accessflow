import { randomUUID } from 'node:crypto';
import { expect, test, type Page } from '@playwright/test';
import {
  A11Y_PASSWORD,
  expectNoA11yViolations,
  seedA11yScene,
  submitPendingQuery,
  waitForSettled,
  type A11yScene,
} from '../helpers/a11y';
import { cancelQueryViaApi, createUserViaApi, deleteDatasource } from '../helpers/datasources';
import { login } from '../helpers/login';
import { pickSelectOption } from '../helpers/ui';

// #1515 — what a requester does on a phone: check a query, open it, ask for access.

const PHONE = { width: 375, height: 812 };
const shortId = (id: string) => id.slice(0, 8);
const rowOf = (page: Page, id: string) => page.getByRole('row').filter({ hasText: shortId(id) });

/**
 * Nothing may scroll the page sideways. Both the document and the page's own scroller are checked:
 * the scroller clips what is too wide, so the document alone always looks fine.
 */
async function expectNoSidewaysScroll(page: Page): Promise<void> {
  const tooWide = await page.evaluate(() =>
    [document.documentElement, ...document.querySelectorAll('.af-page-body, .qd-grid, main')]
      .filter((el) => el.scrollWidth > el.clientWidth)
      .map((el) => `${el.tagName}.${el.className}: ${el.scrollWidth} > ${el.clientWidth}`),
  );
  expect(tooWide).toEqual([]);
}

test.use({ viewport: PHONE });
test.describe.configure({ timeout: 90_000 });

test.describe('requester pages on a phone (#1515)', () => {
  let scene: A11yScene;
  let pendingId = '';
  let cancelledId = '';
  const analystEmail = `small-screen-${randomUUID().slice(0, 8)}@e2e.local`;

  test.beforeAll(async ({ request }) => {
    scene = await seedA11yScene(request);
    pendingId = await submitPendingQuery(request, scene);
    cancelledId = await submitPendingQuery(request, scene);
    await cancelQueryViaApi(request, scene.adminToken, cancelledId);
    await createUserViaApi(request, scene.adminToken, {
      email: analystEmail,
      password: A11Y_PASSWORD,
      display_name: 'Small Screen Analyst',
      role: 'ANALYST',
    });
  });

  test.afterAll(async ({ request }) => {
    if (scene) await deleteDatasource(request, scene.adminToken, scene.datasource.id);
  });

  test('the dashboard fits', async ({ page }) => {
    await login(page);
    await expect(page.getByRole('heading', { level: 1 })).toBeVisible();
    await waitForSettled(page);
    await expectNoSidewaysScroll(page);
    await expectNoA11yViolations(page);
  });

  test('query history folds its filters, filters the rows and opens one', async ({ page }) => {
    await login(page);
    await page.goto(`/queries?datasource_id=${scene.datasource.id}`);
    await expect(rowOf(page, pendingId)).toBeVisible({ timeout: 15_000 });
    await waitForSettled(page);

    // The search and the Filters button; everything else is folded away.
    const bar = page.getByRole('search');
    const filters = bar.getByRole('button', { name: /^Filters/ });
    const status = page.getByRole('combobox', { name: 'Status' });
    await expect(filters).toHaveAttribute('aria-expanded', 'false');
    await expect(filters).toHaveText('Filters (1)');
    await expect(status).toBeHidden();
    expect((await bar.boundingBox())!.height).toBeLessThan(110);

    // ID, status and datasource are readable without scrolling the table.
    for (const text of [shortId(pendingId), 'Pending review', scene.datasource.name]) {
      const box = await rowOf(page, pendingId).getByText(text, { exact: true }).boundingBox();
      expect(box!.x + box!.width).toBeLessThanOrEqual(PHONE.width);
    }
    await expectNoSidewaysScroll(page);
    await expectNoA11yViolations(page);

    await filters.click();
    await expect(filters).toHaveAttribute('aria-expanded', 'true');
    await expectNoSidewaysScroll(page);
    await expectNoA11yViolations(page);

    // The date range fits the screen, with the month navigation at its top.
    await bar.getByPlaceholder('Start date').click();
    const months = page.locator('.ant-picker-dropdown .ant-picker-panels');
    await expect(months).toBeVisible();
    await waitForSettled(page);
    const popup = await months.boundingBox();
    expect(popup!.x).toBeGreaterThanOrEqual(0);
    expect(popup!.y).toBeGreaterThanOrEqual(0);
    expect(popup!.x + popup!.width).toBeLessThanOrEqual(PHONE.width);
    await page.keyboard.press('Escape');
    await expect(months).toBeHidden();

    await pickSelectOption(page, status, 'Cancelled');
    await expect(filters).toHaveText('Filters (2)');
    await expect(rowOf(page, cancelledId)).toBeVisible();
    await expect(rowOf(page, pendingId)).toHaveCount(0);

    await rowOf(page, cancelledId).click();
    await expect(page).toHaveURL(new RegExp(`/queries/${cancelledId}$`));
  });

  test('a query shows the decision before its SQL', async ({ page }) => {
    await login(page, scene.reviewerEmail, A11Y_PASSWORD);
    await page.goto(`/queries/${pendingId}`);
    const approve = page.getByRole('button', { name: 'Approve' });
    await expect(approve).toBeVisible({ timeout: 15_000 });
    await waitForSettled(page);
    await expect(approve).toBeInViewport();
    const sql = page.getByText('SQL (collaborative)', { exact: true });
    expect((await approve.boundingBox())!.y).toBeLessThan((await sql.boundingBox())!.y);
    await expectNoSidewaysScroll(page);
    await expectNoA11yViolations(page);
  });

  for (const path of ['/api-requests', '/deployments']) {
    test(`${path} fits, with its filters folded and open`, async ({ page }) => {
      await login(page);
      await page.goto(path);
      const filters = page.getByRole('search').getByRole('button', { name: /^Filters/ });
      await expect(filters).toBeVisible({ timeout: 15_000 });
      await waitForSettled(page);
      await expectNoSidewaysScroll(page);
      await filters.click();
      await expectNoSidewaysScroll(page);
    });
  }

  test('access can be requested without scrolling past the table', async ({ page }) => {
    await login(page, analystEmail, A11Y_PASSWORD);
    await page.goto('/access-requests');
    const form = page.getByRole('heading', { name: 'New access request' });
    const mine = page.getByRole('heading', { name: 'My access requests' });
    await expect(form).toBeInViewport();
    await expect(mine).toBeAttached();
    expect((await form.boundingBox())!.y).toBeLessThan((await mine.boundingBox())!.y);

    await pickSelectOption(
      page,
      page.getByRole('combobox', { name: 'Datasource' }),
      scene.datasource.name,
    );
    await page.getByPlaceholder('Why do you need this access?').fill('On call, from my phone');
    await page.getByRole('button', { name: 'Submit request' }).click();
    await expect(page.getByText('Access request submitted')).toBeVisible({ timeout: 15_000 });
    await expect(page.getByRole('row').filter({ hasText: scene.datasource.name })).toBeVisible();

    await waitForSettled(page);
    await expectNoSidewaysScroll(page);
    await expectNoA11yViolations(page);
  });
});
