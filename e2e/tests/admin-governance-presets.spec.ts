import { expect, test, type Locator, type Page } from '@playwright/test';
import { loginViaApi } from '../helpers/datasources';
import { deletePresetObjectsViaApi } from '../helpers/governancePresets';
import { ADMIN_EMAIL, ADMIN_PASSWORD, login } from '../helpers/login';
import { findRowAcrossPages } from '../helpers/ui';

// #1436 — the governance presets page. Runs in the `serial` project: applying SMALL_TEAM creates
// organization-wide routing policies (one auto-approves reads) and the organization's default SQL
// review ruleset, which would change the outcome of every concurrent spec's queries. The hooks
// remove all of it before and after.

const PLAN = 'Quick start — small team';
const POLICIES = [
  'Quick start — reject UPDATE / DELETE without WHERE',
  'Quick start — auto-approve reads',
];

const smallTeamCard = (page: Page): Locator =>
  page.locator('section').filter({ has: page.getByRole('heading', { name: 'Small team' }) });

test.describe.configure({ timeout: 90_000 });

test.describe.serial('/admin/governance-presets (#1436)', () => {
  let token = '';

  test.beforeAll(async ({ request }) => {
    token = await loginViaApi(request, ADMIN_EMAIL, ADMIN_PASSWORD);
    await deletePresetObjectsViaApi(request, token);
  });

  test.afterAll(async ({ request }) => {
    await deletePresetObjectsViaApi(request, token);
  });

  test('previews the small-team preset, applies it, and the objects exist', async ({ page }) => {
    await login(page, ADMIN_EMAIL, ADMIN_PASSWORD);
    await page.goto('/admin/governance-presets');
    await expect(page.getByRole('link', { name: /^View docs/ })).toHaveAttribute(
      'href',
      'https://accessflow.io/docs/configuration/review-workflows/#cfg-governance-presets',
    );

    const card = smallTeamCard(page);
    await expect(card.getByText('Will be created')).toHaveCount(4, { timeout: 15_000 });
    await expect(card.getByText(PLAN)).toHaveCount(2); // the plan and the ruleset share a name
    for (const policy of POLICIES) await expect(card.getByText(policy)).toBeVisible();

    await card.getByRole('button', { name: /Apply preset/ }).click();
    const dialog = page.getByRole('dialog').filter({ hasText: 'Apply the “Small team” preset?' });
    await expect(dialog.getByRole('listitem')).toHaveCount(4);
    await dialog.getByRole('button', { name: 'Apply preset' }).click();
    await expect(card.getByText('“Small team” applied')).toBeVisible({ timeout: 15_000 });

    await card.getByRole('alert').getByRole('link', { name: 'Review plans' }).click();
    await expect(page).toHaveURL(/\/admin\/review-plans$/);
    await findRowAcrossPages(page, page.getByRole('row').filter({ hasText: PLAN }));

    await page.goto('/admin/routing-policies');
    for (const policy of POLICIES) {
      await expect(page.getByRole('row').filter({ hasText: policy })).toBeVisible();
    }

    await page.goto('/admin/sql-review');
    await expect(
      page.getByRole('row').filter({ hasText: PLAN }).filter({ hasText: 'Organization default' }),
    ).toBeVisible();
  });

  test('a second visit shows every item skipped and Apply disabled', async ({ page }) => {
    await login(page, ADMIN_EMAIL, ADMIN_PASSWORD);
    await page.goto('/admin/governance-presets');
    const card = smallTeamCard(page);
    await expect(card.getByText('Already exists — skipped')).toHaveCount(4, { timeout: 15_000 });
    await expect(card.getByRole('button', { name: /Apply preset/ })).toBeDisabled();

    // The skipped plan links straight to the object in the way.
    await card.getByRole('link', { name: 'View it' }).first().click();
    await expect(page.getByRole('dialog').getByRole('textbox', { name: /Name/ })).toHaveValue(PLAN);
  });
});
