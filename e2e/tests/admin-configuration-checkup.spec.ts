import { randomUUID } from 'node:crypto';
import { test, expect, type Page } from '@playwright/test';
import { createPostgresDatasource, deleteDatasource, loginViaApi } from '../helpers/datasources';
import { ADMIN_EMAIL, ADMIN_PASSWORD, login } from '../helpers/login';

// The configuration checkup at /admin/checkup (#1466). The stack runs with the published demo
// ENCRYPTION_KEY, so that problem is always there. Other specs change the shared organization
// meanwhile, so nothing here counts findings.

const problem = (page: Page, code: string) => page.getByTestId(`checkup-${code}`);

test.describe('configuration checkup (#1466)', () => {
  test.describe.configure({ timeout: 60_000 });

  test('an admin reaches it from the dashboard and reads what is wrong', async ({ page }) => {
    await login(page);
    const widget = page.getByTestId('dashboard-widget-configurationHealth');
    await widget.getByRole('link', { name: 'Demo encryption key in use' }).click();
    await page.waitForURL('**/admin/checkup', { timeout: 15_000 });
    await expect(
      page.getByRole('heading', { name: 'Configuration checkup', exact: true }),
    ).toBeVisible();
    await expect(page.getByRole('link', { name: /^View docs/ })).toHaveAttribute(
      'href',
      'https://accessflow.io/docs/configuration/users-roles/#cfg-configuration-checkup',
    );

    const demoKey = problem(page, 'ENCRYPTION_KEY_DEMO');
    await expect(demoKey).toContainText('Critical');
    await expect(demoKey).toContainText('Set your own ENCRYPTION_KEY');
    // It is an environment variable: there is no page to send the admin to.
    await expect(demoKey.getByRole('link')).toHaveCount(0);
  });

  test('a new problem appears after "Run again" and links to its fix', async ({
    page,
    request,
  }) => {
    const token = await loginViaApi(request, ADMIN_EMAIL, ADMIN_PASSWORD);
    // The server lists the first 25 datasources by name, and other specs leave many without a
    // review plan, so the name has to sort first.
    const name = `000-checkup-${randomUUID()}`;
    await login(page);
    await page.goto('/admin/checkup');
    await expect(problem(page, 'ENCRYPTION_KEY_DEMO')).toBeVisible({ timeout: 15_000 });
    await expect(page.getByText(name)).toHaveCount(0);

    const datasource = await createPostgresDatasource(request, token, { name });
    try {
      await page.getByRole('button', { name: 'Run again' }).click();
      const noPlan = problem(page, 'DATASOURCE_NO_REVIEW_PLAN');
      await expect(noPlan).toContainText(name, { timeout: 15_000 });
      await noPlan.getByRole('link', { name: `Open datasource settings: ${name}` }).click();
      await page.waitForURL(`**/datasources/${datasource.id}/settings`, { timeout: 15_000 });
      await expect(page.getByRole('heading', { name })).toBeVisible();
    } finally {
      await deleteDatasource(request, token, datasource.id);
    }
  });

  test('the settings hub links to it', async ({ page }) => {
    await login(page);
    await page.goto('/admin');
    await page.getByRole('link', { name: 'Open the configuration checkup' }).click();
    await page.waitForURL('**/admin/checkup', { timeout: 15_000 });
    await expect(problem(page, 'ENCRYPTION_KEY_DEMO')).toBeVisible({ timeout: 15_000 });
  });
});
