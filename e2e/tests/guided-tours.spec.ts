import { randomUUID } from 'node:crypto';
import { expect, test, type Locator, type Page } from '@playwright/test';
import {
  acceptInvitationViaApi,
  inviteUserViaApi,
  loginViaApi,
  waitForInviteToken,
} from '../helpers/datasources';
import { ADMIN_EMAIL, ADMIN_PASSWORD, login } from '../helpers/login';

// #1471: the guided tour of the dashboard. It covers the page, so it opens from a click and from
// nothing else. A user of its own, because finishing a tour is remembered on the server.

const PASSWORD = 'Tour-Pwd!12345';
const email = `af1471-tour-${randomUUID()}@e2e.local`;

const TITLES = [
  'Your numbers at a glance',
  'Your widgets',
  'Choose what you see',
  'Find your way around',
  'Jump anywhere',
  'Notifications',
  'Help is always here',
];

const overlay = (page: Page) => page.locator('.ant-tour, .ant-tour-mask');
const panel = (page: Page) => page.locator('.ant-tour');
const helpButton = (page: Page) => page.getByRole('button', { name: 'Help and tours' });
const card = (page: Page) => page.getByRole('region', { name: 'Getting started' });

const tourStored = (page: Page) =>
  page.waitForResponse(
    (r) =>
      r.url().endsWith('/api/v1/me/preferences') &&
      r.request().method() === 'PATCH' &&
      (r.request().postData() ?? '').includes('tours_seen') &&
      r.ok(),
    { timeout: 15_000 },
  );

async function expectStep(page: Page, index: number): Promise<void> {
  await expect(panel(page).getByText(TITLES[index]!, { exact: true })).toBeVisible();
  await expect(panel(page).getByText(`Step ${index + 1} of ${TITLES.length}`)).toBeVisible();
}

async function startFromHelpMenu(page: Page, entry: string): Promise<void> {
  await helpButton(page).click();
  await page.getByRole('menuitem', { name: entry, exact: true }).click();
  await expect(panel(page)).toBeVisible({ timeout: 10_000 });
}

/** Everything that could wrongly open a tour has been read and rendered. */
async function expectNoTour(page: Page): Promise<void> {
  await expect(page.getByTestId('dashboard-stat-open')).toBeVisible({ timeout: 15_000 });
  await page.waitForLoadState('networkidle');
  await expect(overlay(page)).toHaveCount(0);
}

test.describe.configure({ timeout: 90_000 });

test.describe.serial('guided tours (#1471)', () => {
  test.beforeAll(async ({ request }) => {
    const adminToken = await loginViaApi(request, ADMIN_EMAIL, ADMIN_PASSWORD);
    await inviteUserViaApi(request, adminToken, email, 'Tomi Tour', 'ANALYST');
    await acceptInvitationViaApi(request, await waitForInviteToken(request, email), PASSWORD);
  });

  test('starts from the welcome card and is walked with the keyboard', async ({ page }) => {
    await login(page, email, PASSWORD);
    await expect(card(page)).toBeVisible({ timeout: 15_000 });
    await expectNoTour(page);

    await card(page).getByRole('button', { name: 'Take the tour' }).focus();
    await page.keyboard.press('Enter');
    await expectStep(page, 0);
    await expect(panel(page).getByRole('button', { name: 'Next' })).toBeFocused();
    await page.keyboard.press('Enter');
    await expectStep(page, 1);
    await page.keyboard.press('ArrowRight');
    await expectStep(page, 2);
    await page.keyboard.press('ArrowLeft');
    await expectStep(page, 1);

    const stored = tourStored(page);
    await page.keyboard.press('Escape');
    await expect(overlay(page)).toHaveCount(0);
    await stored;
    // Its button is gone: the card offers a tour until it is seen, the Help menu always.
    await expect(card(page)).toBeFocused();
    await expect(card(page).getByRole('button', { name: 'Take the tour' })).toHaveCount(0);
  });

  test('runs from the Help menu to Finish, does not come back by itself, and can be replayed', async ({
    page,
  }) => {
    await login(page, email, PASSWORD);
    await expectNoTour(page);
    await startFromHelpMenu(page, 'Tour this page');
    for (const [index] of TITLES.entries()) {
      await expectStep(page, index);
      const last = index === TITLES.length - 1;
      await panel(page).getByRole('button', { name: last ? 'Finish' : 'Next' }).click();
    }
    await expect(overlay(page)).toHaveCount(0);
    await expect(helpButton(page)).toBeFocused();

    await page.reload();
    await expectNoTour(page);
    await page.goto('/dashboard?tour=dashboard');
    await expectNoTour(page);

    await startFromHelpMenu(page, 'Tour this page');
    await expectStep(page, 0);
    await panel(page).getByRole('button', { name: 'Close' }).click();
    await expect(overlay(page)).toHaveCount(0);
  });

  test('brings its target clear of the page header, and keeps Tab in the panel', async ({ page }) => {
    // Low enough for the page to scroll.
    await page.setViewportSize({ width: 1280, height: 720 });
    await login(page, email, PASSWORD);
    await expectNoTour(page);
    const tiles = page.locator('[data-tour="dashboard-tiles"]');
    const scroller = page.locator('.af-page-body');
    // The tiles are then half under the header, and still inside the window.
    await tiles.evaluate((element) => {
      const body = element.closest('.af-page-body')!;
      const top = element.getBoundingClientRect().top - body.getBoundingClientRect().top;
      body.scrollTop += top + element.getBoundingClientRect().height / 2;
    });
    await startFromHelpMenu(page, 'Tour this page');
    await expectStep(page, 0);
    const top = async (locator: Locator) => (await locator.boundingBox())?.y ?? Number.NaN;
    expect(await top(tiles)).toBeGreaterThanOrEqual(await top(scroller));

    await expect(panel(page).getByRole('button', { name: 'Next' })).toBeFocused();
    // The menu that started the tour fades out, and can be reached with Tab until then.
    await expect(page.getByRole('menu')).toHaveCount(0);
    const behindTheMask = () =>
      page.evaluate(() => {
        const element = document.activeElement;
        return !element || element === document.body || element.closest('.ant-tour')
          ? null
          : element.outerHTML.slice(0, 200);
      });
    for (let press = 0; press < 6; press++) {
      await page.keyboard.press('Tab');
      expect(await behindTheMask()).toBeNull();
    }
    await page.keyboard.press('Escape');
    await expect(helpButton(page)).toBeFocused();
  });

  test('opens the dashboard first, and leaves the screen with it', async ({ page }) => {
    await login(page, email, PASSWORD);
    await page.goto('/queries');
    await expect(page.getByRole('heading', { level: 1, name: 'Query history' })).toBeVisible();
    await startFromHelpMenu(page, 'Dashboard');
    await expect(page).toHaveURL(/\/dashboard$/);
    await expectStep(page, 0);

    await page.goBack();
    await expect(page.getByRole('heading', { level: 1, name: 'Query history' })).toBeVisible();
    await expect(overlay(page)).toHaveCount(0);
    await page.goForward();
    await expectNoTour(page);
  });

  test('the menu and the panel open on the screen with reduced motion', async ({ page }) => {
    await page.emulateMedia({ reducedMotion: 'reduce' });
    await login(page, email, PASSWORD);
    await expectNoTour(page);
    await helpButton(page).click();
    const entry = page.getByRole('menuitem', { name: 'Tour this page', exact: true });
    await expect(entry).toBeInViewport();
    await entry.click();
    await expectStep(page, 0);
    await expect(panel(page)).toBeInViewport({ ratio: 1 });

    // The panel moves along: the last one ends where its target does, a little margin aside.
    for (let index = 1; index < TITLES.length; index++) {
      await page.keyboard.press('ArrowRight');
      await expectStep(page, index);
    }
    // By its anchor: the page is inert, so it has no roles.
    const target = page.locator('[data-tour="topbar-help"]');
    const rightEdge = async (locator: Locator) => {
      const box = await locator.boundingBox();
      return box ? box.x + box.width : Number.NaN;
    };
    await expect
      .poll(async () => Math.abs((await rightEdge(panel(page))) - (await rightEdge(target))))
      .toBeLessThan(12);
  });

  test('is not offered on a phone', async ({ page }) => {
    await page.setViewportSize({ width: 700, height: 900 });
    await login(page, email, PASSWORD);
    await helpButton(page).click();
    await expect(page.getByRole('menuitem', { name: 'Documentation' })).toBeVisible();
    await expect(page.getByRole('menuitem', { name: 'Tour this page' })).toHaveCount(0);
  });
});
