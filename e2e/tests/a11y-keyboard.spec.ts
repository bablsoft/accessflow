import { expect, test, type Page } from '@playwright/test';
import {
  A11Y_PASSWORD,
  seedA11yScene,
  submitPendingQuery,
  tabTo,
  waitForSettled,
  type A11yScene,
} from '../helpers/a11y';
import { deleteDatasource } from '../helpers/datasources';
import { login } from '../helpers/login';
import { pickSelectOption } from '../helpers/ui';

/** The first Tab stop of every page, past the sidebar and the top bar. */
async function skipToContent(page: Page): Promise<void> {
  await page.keyboard.press('Tab');
  await expect(page.getByRole('link', { name: 'Skip to content' })).toBeFocused();
  await page.keyboard.press('Enter');
  await expect(page.locator('#main-content')).toBeFocused();
}

// #1514 — the main flows with the keyboard alone: the focus moves with Tab only, never with
// `focus()` or a click.
// Leaving the SQL editor in detail, and focus after navigation: a11y-navigation.spec.ts.

test.describe('the main flows with the keyboard (#1514)', () => {
  let scene: A11yScene;

  test.beforeAll(async ({ request }) => {
    scene = await seedA11yScene(request);
  });

  test.afterAll(async ({ request }) => {
    if (scene) await deleteDatasource(request, scene.adminToken, scene.datasource.id);
  });

  test('the first Tab reaches the skip link, which leads into the page', async ({ page }) => {
    await login(page);
    await expect(page.getByRole('heading', { level: 1 })).toBeVisible();
    await skipToContent(page);
  });

  test('write and submit a query', async ({ page }) => {
    await login(page);
    await page.goto('/editor');
    const datasource = page.getByRole('combobox').first();
    await expect(datasource).toBeVisible();
    await skipToContent(page);
    await tabTo(page, datasource);
    await pickSelectOption(page, datasource, scene.datasource.name, { openWith: 'ArrowDown' });
    // Every table in the schema tree is two Tab stops, so narrow the tree before passing it.
    const filter = page.getByLabel('Filter schemas, tables, columns');
    await expect(filter).toBeVisible({ timeout: 15_000 });
    await tabTo(page, filter);
    await page.keyboard.type('no such table');
    const editor = page.getByRole('textbox', { name: 'SQL query' });
    await tabTo(page, editor);
    await page.keyboard.type('SELECT 1', { delay: 20 });
    await page.keyboard.press('Escape');
    await page.keyboard.press('Tab');
    await expect(page.getByPlaceholder('Why are you running this query?')).toBeFocused();
    await page.keyboard.type('keyboard only');
    await page.keyboard.press('ControlOrMeta+Enter');
    await expect(page).toHaveURL(/\/queries\/[0-9a-f-]{36}$/, { timeout: 15_000 });
    await expect(page.getByRole('heading', { level: 1 })).toContainText('Pending review', {
      timeout: 15_000,
    });
  });

  test('approve a query on its page', async ({ page, request }) => {
    const queryId = await submitPendingQuery(request, scene);
    await login(page, scene.reviewerEmail, A11Y_PASSWORD);
    await page.goto(`/queries/${queryId}`);
    const approve = page.getByRole('button', { name: 'Approve' });
    await expect(approve).toBeVisible({ timeout: 15_000 });
    await tabTo(page, approve);
    await page.keyboard.press('Enter');
    await expect(page.getByRole('heading', { level: 1 })).toContainText('Approved', {
      timeout: 15_000,
    });
  });

  test('reject a query in the dialog of the review queue', async ({ page, request }) => {
    const queryId = await submitPendingQuery(request, scene);
    await login(page, scene.reviewerEmail, A11Y_PASSWORD);
    await page.goto('/reviews');
    const row = page.getByRole('row').filter({ hasText: queryId });
    await expect(row).toBeVisible({ timeout: 15_000 });
    await tabTo(page, row.getByRole('button', { name: 'Reject' }));
    await page.keyboard.press('Enter');
    const dialog = page.getByRole('dialog');
    await expect(dialog.getByText('Reject query')).toBeVisible();
    await tabTo(page, dialog.getByPlaceholder(/Explain why this query is being rejected/), 10);
    await page.keyboard.type('not now');
    await tabTo(page, dialog.getByRole('button', { name: 'Reject' }), 10);
    await page.keyboard.press('Enter');
    await expect(page.getByText('Rejected · submitter notified')).toBeVisible({ timeout: 10_000 });
    await expect(row).toHaveCount(0, { timeout: 10_000 });
  });

  test('choose a database in the wizard and fill in the connection', async ({ page }) => {
    await login(page);
    await page.goto('/datasources/new');
    const postgres = page.getByRole('radio', { name: /PostgreSQL/ });
    await expect(postgres).toBeVisible();
    await tabTo(page, postgres);
    await page.keyboard.press('Enter');
    await expect(page.getByRole('spinbutton', { name: /Port/ })).toHaveValue('5432');
    const name = page.locator('#name');
    await tabTo(page, name);
    await page.keyboard.type('keyboard');
    await expect(name).toHaveValue('keyboard');
  });

  test('nothing in the page moves with reduced motion', async ({ page, request }) => {
    const queryId = await submitPendingQuery(request, scene);
    await page.emulateMedia({ reducedMotion: 'reduce' });
    // An animation that ends is over before anything can look at the page, so count the starts.
    await page.addInitScript(() => {
      const animate = Element.prototype.animate;
      const started: string[] = [];
      Object.assign(window, { started });
      Element.prototype.animate = function (this: Element, ...args) {
        started.push(this.className || this.tagName);
        return animate.apply(this, args);
      };
    });
    await login(page, scene.reviewerEmail, A11Y_PASSWORD);
    // The dot of the pending approval pulses without end when motion is allowed.
    for (const path of ['/queries', `/queries/${queryId}`]) {
      await page.goto(path);
      await expect(page.getByRole('heading', { level: 1 })).toBeVisible({ timeout: 15_000 });
      if (path !== '/queries') await expect(page.locator('#main-content .pulse')).toBeVisible();
      await waitForSettled(page);
      const started = await page.evaluate(() => (window as unknown as { started: string[] }).started);
      expect(started, `animations started on ${path}`).toEqual([]);
      const moving = await page
        .locator('#main-content')
        .evaluate((main) => main.getAnimations({ subtree: true }).length);
      expect(moving, `animations in <main> on ${path}`).toBe(0);
    }
  });
});
