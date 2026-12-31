import { randomUUID } from 'node:crypto';
import { expect, test, type Locator, type Page } from '@playwright/test';
import {
  acceptInvitationViaApi,
  createPostgresDatasource,
  createReviewPlanViaApi,
  createRoleViaApi,
  deleteDatasource,
  deleteReviewPlanViaApi,
  findUserByEmailViaApi,
  grantPermissionViaApi,
  inviteUserViaApi,
  loginViaApi,
  submitQueryViaApi,
  waitForInviteToken,
  waitForQueryStatus,
} from '../helpers/datasources';
import { ADMIN_EMAIL, ADMIN_PASSWORD, login } from '../helpers/login';
import { openEditorOnDatasource } from '../helpers/ui';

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

async function expectStep(page: Page, index: number, titles: string[] = TITLES): Promise<void> {
  await expect(panel(page).getByText(titles[index]!, { exact: true })).toBeVisible();
  await expect(panel(page).getByText(`Step ${index + 1} of ${titles.length}`)).toBeVisible();
}

/** Every step in order, each with its panel completely on the screen, and Finish at the end. */
async function walkTour(page: Page, titles: string[]): Promise<void> {
  for (const [index] of titles.entries()) {
    await expectStep(page, index, titles);
    await expect(panel(page)).toBeInViewport({ ratio: 1 });
    const last = index === titles.length - 1;
    await panel(page).getByRole('button', { name: last ? 'Finish' : 'Next' }).click();
  }
  await expect(overlay(page)).toHaveCount(0);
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

  // #1473. The stack's build has no release version, so nothing is announced here: the card and the
  // dot are covered by the unit tests of `components/onboarding` and `hooks/useWhatsNew`.
  test("the Help menu opens what's new, and nothing else does", async ({ page }) => {
    await login(page, email, PASSWORD);
    await expectNoTour(page);
    const drawer = page.getByRole('dialog', { name: "What's new" });
    await expect(drawer).toHaveCount(0);
    await expect(page.getByRole('region', { name: /^What's new/ })).toHaveCount(0);

    await helpButton(page).click();
    await page.getByRole('menuitem', { name: "What's new", exact: true }).click();
    await expect(drawer).toBeVisible();
    await expect(drawer.getByText('There is nothing new to show for this version.')).toBeVisible();
    await expect(drawer.getByRole('link', { name: 'Full changelog on the website' })).toHaveAttribute(
      'href',
      /^https:\/\/accessflow\.io\/changelog\/#v\d+-\d+-0$/,
    );

    // Until the menu is gone, Escape goes to the menu.
    await expect(page.getByRole('menuitem', { name: "What's new" })).toHaveCount(0);
    await page.keyboard.press('Escape');
    await expect(drawer).toHaveCount(0);
    await expect(helpButton(page)).toBeFocused();
    await page.reload();
    await expectNoTour(page);
    await expect(drawer).toHaveCount(0);
  });

  test('is not offered on a phone', async ({ page }) => {
    await page.setViewportSize({ width: 700, height: 900 });
    await login(page, email, PASSWORD);
    await helpButton(page).click();
    await expect(page.getByRole('menuitem', { name: 'Documentation' })).toBeVisible();
    await expect(page.getByRole('menuitem', { name: 'Tour this page' })).toHaveCount(0);
  });
});

// #1472: the tours of the query editor and of the review queue. The approver is
// named on the plan, so their queue holds the queries of this spec only, the newest one first.
test.describe.serial('guided tours of the editor and the review queue (#1472)', () => {
  const RUN = randomUUID();
  const authorEmail = `af1472-author-${RUN}@e2e.local`;
  const approverEmail = `af1472-approver-${RUN}@e2e.local`;
  let adminToken = '';
  let datasource: { id: string; name: string } | undefined;
  let planId: string | undefined;

  test.beforeAll(async ({ request }) => {
    adminToken = await loginViaApi(request, ADMIN_EMAIL, ADMIN_PASSWORD);
    const role = await createRoleViaApi(request, adminToken, `Tour reviewer ${RUN}`, ['QUERY_REVIEW']);
    await inviteUserViaApi(request, adminToken, authorEmail, 'Ada Author', 'ANALYST');
    await inviteUserViaApi(request, adminToken, approverEmail, 'Abe Approver', null, role.id);
    await acceptInvitationViaApi(request, await waitForInviteToken(request, authorEmail), PASSWORD);
    await acceptInvitationViaApi(request, await waitForInviteToken(request, approverEmail), PASSWORD);
    const author = await findUserByEmailViaApi(request, adminToken, authorEmail);
    const approver = await findUserByEmailViaApi(request, adminToken, approverEmail);
    const plan = await createReviewPlanViaApi(request, adminToken, {
      name: `Tour plan ${RUN}`,
      approvers: [{ userId: approver!.id, stage: 1 }],
    });
    planId = plan.id;
    datasource = await createPostgresDatasource(request, adminToken, {
      name: `Tour ${RUN}`,
      reviewPlanId: plan.id,
    });
    await grantPermissionViaApi(request, adminToken, datasource.id, author!.id, { canRead: true });
  });

  test.afterAll(async ({ request }) => {
    if (datasource) await deleteDatasource(request, adminToken, datasource.id);
    if (planId) await deleteReviewPlanViaApi(request, adminToken, planId);
  });

  test('the editor tour shows the way to a request, which then works', async ({ page }) => {
    await login(page, authorEmail, PASSWORD);
    await openEditorOnDatasource(page, datasource!.name);
    await helpButton(page).click();
    // Nobody is offered the tour of a page they do not have.
    await expect(page.getByRole('menuitem', { name: 'Dashboard', exact: true })).toBeVisible();
    await expect(page.getByRole('menuitem', { name: 'Review queue', exact: true })).toHaveCount(0);
    await page.getByRole('menuitem', { name: 'Tour this page', exact: true }).click();
    // Five steps: this datasource has no AI, so there is no Analyze button to point at.
    await walkTour(page, [
      'Choose a datasource',
      'Write your query',
      'Check it before you submit',
      'Say why you need it',
      'Submit your query',
    ]);
    await expect(helpButton(page)).toBeFocused();

    await page.locator('.cm-content').click();
    await page.keyboard.type('SELECT 1', { delay: 20 });
    await page.keyboard.press('Escape');
    await page.getByPlaceholder('Why are you running this query?').fill('After the tour');
    await page.getByRole('button', { name: 'Submit for review' }).click();
    await page.waitForURL(/\/queries\/[0-9a-f-]{36}$/, { timeout: 15_000 });
  });

  test('no key decides a request while the review tour is open', async ({ page, request }) => {
    const authorToken = await loginViaApi(request, authorEmail, PASSWORD);
    const { id: queryId } = await submitQueryViaApi(
      request,
      authorToken,
      datasource!.id,
      'SELECT 2',
      'Tour',
    );
    await waitForQueryStatus(request, authorToken, queryId, 'PENDING_REVIEW');

    // Wide enough for the preview pane.
    await page.setViewportSize({ width: 1500, height: 900 });
    await login(page, approverEmail, PASSWORD);
    const decisions: string[] = [];
    page.on('request', (r) => {
      if (r.method() === 'POST' && r.url().includes('/reviews/')) decisions.push(r.url());
    });
    // From another page, so the tour waits for the queue to load before it counts its steps.
    await card(page).getByRole('button', { name: 'Tour the queue' }).click();
    await expect(page).toHaveURL(/\/reviews$/);
    const titles = [
      'One tab for each kind of request',
      'Your queue',
      'The selected request',
      'Decide with the keyboard',
      'Get notified in your browser',
    ];
    await expectStep(page, 0, titles);
    for (const key of ['a', 'A', 'r', 'j']) await page.keyboard.press(key);
    await expectStep(page, 0, titles);
    const stored = tourStored(page);
    await walkTour(page, titles);
    await stored;
    // The step that started it is on the dashboard, so the focus goes to the page.
    await expect(page.locator('#main-content')).toBeFocused();
    await expect(page.getByRole('dialog')).toHaveCount(0);
    expect(decisions).toEqual([]);
    await waitForQueryStatus(request, authorToken, queryId, 'PENDING_REVIEW');

    // The keys were off for the tour only.
    await page.keyboard.press('a');
    await expect.poll(() => decisions.length).toBe(1);
    await waitForQueryStatus(request, authorToken, queryId, 'APPROVED');
  });
});
