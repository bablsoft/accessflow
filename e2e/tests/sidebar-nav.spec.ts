import { test, expect } from '@playwright/test';
import { login } from '../helpers/login';
import { expandNavSection } from '../helpers/nav';

// The sidebar's collapsible sub-sections (AF-837):
//   1. every section starts closed, so a fresh login shows group headings and nothing else
//   2. opening one reveals its links, and the choice survives a reload (`af-preferences`)
//   3. a deep link forces the section holding the current page open, and highlights exactly one
//      entry — `/request-groups/reviews` must not also light up its `/request-groups` sibling
test.describe('sidebar navigation', () => {
  test('every sub-section starts collapsed for a fresh session', async ({ page }) => {
    await login(page);

    const workflow = page.getByRole('group', { name: 'Workflow' });
    await expect(workflow.getByRole('button', { name: 'Expand Database section' }))
      .toHaveAttribute('aria-expanded', 'false');
    await expect(page.getByRole('link', { name: 'Query editor' })).toHaveCount(0);
    // The generic entries live outside any sub-section and stay reachable. Addressed by href:
    // AntD folds the icon's aria-label into the accessible name, and Playwright matches `name`
    // as a substring, so "Dashboard" would also pick up "dashboard Datasource health".
    await expect(page.locator('a.af-sidebar-item[href="/dashboard"]')).toBeVisible();
    // So does the settings hub (#1465), the one configuration link that needs no expanding.
    await expect(page.locator('a.af-sidebar-item[href="/admin"]')).toBeVisible();
  });

  test('expanding a sub-section reveals its links and survives a reload', async ({ page }) => {
    await login(page);
    await expandNavSection(page, 'Workflow', 'Database');
    await expect(page.getByRole('link', { name: 'Query editor' })).toBeVisible();

    await page.reload();
    await expect(page.getByRole('link', { name: 'Query editor' })).toBeVisible();
  });

  test('a deep link opens the owning sub-section and highlights only that entry', async ({
    page,
  }) => {
    await login(page);
    await page.goto('/request-groups/reviews');
    await page.waitForURL('**/request-groups/reviews', { timeout: 15_000 });

    const workflow = page.getByRole('group', { name: 'Workflow' });
    await expect(
      workflow.getByRole('button', {
        name: 'Request groups section — kept open because it contains the current page',
      }),
    ).toBeDisabled();

    await expect(page.getByRole('link', { name: 'Group Reviews' })).toHaveClass(/active/);
    await expect(page.getByRole('link', { name: 'Request Groups' })).not.toHaveClass(/active/);
  });

  test('the API sub-section leads to the call templates (#981)', async ({ page }) => {
    await login(page);
    await expandNavSection(page, 'Workflow', 'API');
    await page.locator('a.af-sidebar-item[href="/api-call-templates"]').click();
    await page.waitForURL('**/api-call-templates', { timeout: 15_000 });
    await expect(page.getByRole('heading', { name: 'API call templates' })).toBeVisible();
    await expect(page.locator('a.af-sidebar-item[href="/api-call-templates"]')).toHaveClass(/active/);
  });

  test('the Access & lifecycle sub-section leads to My access (#1451)', async ({ page }) => {
    await login(page);
    await expandNavSection(page, 'Workflow', 'Access & lifecycle');
    await page.locator('a.af-sidebar-item[href="/my-access"]').click();
    await page.waitForURL('**/my-access', { timeout: 15_000 });
    await expect(page.getByRole('heading', { name: 'My access', exact: true })).toBeVisible();
    await expect(page.locator('a.af-sidebar-item[href="/my-access"]')).toHaveClass(/active/);
    await expect(page.locator('a.af-sidebar-item[href="/access-requests"]')).not.toHaveClass(
      /active/,
    );
  });

  test('My requests sits in the top group, open without expanding anything (#1457)', async ({
    page,
  }) => {
    await login(page);
    await page.locator('a.af-sidebar-item[href="/my-requests"]').click();
    await page.waitForURL('**/my-requests', { timeout: 15_000 });
    await expect(page.getByRole('heading', { name: 'My requests', exact: true })).toBeVisible();
    await expect(page.locator('a.af-sidebar-item[href="/my-requests"]')).toHaveClass(/active/);
  });

  test('the top bar offers the Help menu (#1469)', async ({ page }) => {
    await login(page);
    await page.getByRole('button', { name: 'Help and tours' }).click();
    const link = page.getByRole('menuitem', { name: 'Documentation' }).getByRole('link');
    await expect(link).toBeVisible();
    await expect(link).toHaveAttribute('href', 'https://accessflow.io/docs/');
    // The help agent is off in this stack, so the menu does not offer it.
    await expect(page.getByRole('menuitem', { name: 'Ask the help assistant' })).toHaveCount(0);
  });

  test('the Help menu works from the keyboard and hands the focus back (#1469)', async ({ page }) => {
    await login(page);
    const button = page.getByRole('button', { name: 'Help and tours' });
    const first = page.getByRole('menuitem', { name: 'Getting started' });
    const tours = ['Tour this page', 'Query editor', 'Review queue'].map((name) =>
      page.getByRole('menuitem', { name, exact: true }),
    );
    const whatsNew = page.getByRole('menuitem', { name: "What's new", exact: true });
    // The arrow keys focus the link inside this entry, not the entry around it.
    const documentation = page.getByRole('menuitem', { name: 'Documentation' }).getByRole('link');
    const shortcuts = page.getByRole('menuitem', { name: 'Keyboard shortcuts' });
    const sheet = page.getByRole('dialog', { name: 'Keyboard shortcuts' });

    // Its first entry is offered once the preferences are read, and so is the welcome card.
    await expect(page.getByRole('region', { name: 'Getting started' })).toBeVisible();
    await button.press('Enter');
    await expect(first).toBeFocused();
    await page.keyboard.press('Escape');
    await expect(button).toBeFocused();

    await button.press('Enter');
    await expect(first).toBeFocused();
    for (const tour of tours) {
      await page.keyboard.press('ArrowDown');
      await expect(tour).toBeFocused();
    }
    await page.keyboard.press('ArrowDown');
    await expect(whatsNew).toBeFocused();
    await page.keyboard.press('ArrowDown');
    await expect(documentation).toBeFocused();
    await page.keyboard.press('ArrowDown');
    await expect(shortcuts).toBeFocused();
    await page.keyboard.press('Enter');
    // The same key press must not reach the sheet's close button.
    await expect(sheet.getByRole('button', { name: 'Close' })).toBeFocused();
    await expect(sheet.getByText('Show this list')).toBeVisible();
    await page.keyboard.press('Escape');
    await expect(sheet).toHaveCount(0);
    await expect(button).toBeFocused();

    // The menu shows the `?`, so the key works in it too, and does not leave it open over the sheet.
    await button.press('Enter');
    // It opens on the entry that was used last.
    await expect(shortcuts).toBeFocused();
    await page.keyboard.press('?');
    await expect(sheet.getByText('Show this list')).toBeVisible();
    await expect(shortcuts).toBeHidden();
    await page.keyboard.press('Escape');
    await expect(sheet).toHaveCount(0);
    await expect(button).toBeFocused();
  });
});
