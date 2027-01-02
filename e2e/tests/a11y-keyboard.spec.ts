import { expect, test } from '@playwright/test';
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
import { openEditorOnDatasource } from '../helpers/ui';

// #1514 — the main flows with the keyboard alone: after the setup a test moves the focus with Tab
// only, never with `focus()` or a click. Setup is picking the datasource and putting the focus in
// the SQL editor: the schema tree before it has two Tab stops for every table.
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
    await page.keyboard.press('Tab');
    const skip = page.getByRole('link', { name: 'Skip to content' });
    await expect(skip).toBeFocused();
    await expect(skip).toBeInViewport();
    await page.keyboard.press('Enter');
    await expect(page.locator('#main-content')).toBeFocused();
  });

  test('write and submit a query', async ({ page }) => {
    await login(page);
    await openEditorOnDatasource(page, scene.datasource.name);
    const editor = page.getByRole('textbox', { name: 'SQL query' });
    await editor.focus();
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
    await login(page, scene.reviewerEmail, A11Y_PASSWORD);
    // The dot of the pending approval pulses without end when motion is allowed.
    for (const path of ['/queries', `/queries/${queryId}`]) {
      await page.goto(path);
      await expect(page.getByRole('heading', { level: 1 })).toBeVisible({ timeout: 15_000 });
      await waitForSettled(page);
      const moving = await page
        .locator('#main-content')
        .evaluate((main) => main.getAnimations({ subtree: true }).length);
      expect(moving, `animations in <main> on ${path}`).toBe(0);
    }
  });
});
