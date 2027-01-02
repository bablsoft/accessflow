import { randomUUID } from 'node:crypto';
import { expect, test, type Page } from '@playwright/test';
import {
  A11Y_PASSWORD,
  expectNoA11yViolations,
  seedA11yScene,
  setTheme,
  submitPendingQuery,
  waitForSettled,
  type A11yScene,
  type Theme,
} from '../helpers/a11y';
import {
  apiBase,
  createUserViaApi,
  deleteDatasource,
  listAiConfigsViaApi,
  loginViaApi,
} from '../helpers/datasources';
import { ADMIN_EMAIL, ADMIN_PASSWORD, login } from '../helpers/login';
import { muteRealtime, openEditorOnDatasource } from '../helpers/ui';

// #1514 — axe over the main screens, in both themes. A new route or dialog adds a row to SCREENS.
// How to read a failure, and when an exclusion is acceptable: e2e/README.md → "Accessibility checks".

interface Seed extends A11yScene {
  queryId: string;
  analystEmail: string;
}

interface Screen {
  name: string;
  /** `null` scans signed out. */
  as: 'admin' | 'reviewer' | 'analyst' | null;
  /** Opens the screen and waits for what only its loaded state shows. */
  open: (page: Page, seed: Seed) => Promise<void>;
}

const heading = (page: Page, name: string) => page.getByRole('heading', { level: 1, name });

const openEditorWithSql = async (page: Page, seed: Seed) => {
  await openEditorOnDatasource(page, seed.datasource.name);
  await page.getByRole('textbox', { name: 'SQL query' }).click();
  await page.keyboard.type('SELECT 1', { delay: 20 });
  await page.keyboard.press('Escape');
};

const openReviewQueue = async (page: Page, seed: Seed) => {
  await page.goto('/reviews');
  const row = page.getByRole('row').filter({ hasText: seed.queryId });
  await expect(row).toBeVisible({ timeout: 15_000 });
  return row;
};

const SCREENS: Screen[] = [
  {
    name: '/login',
    as: null,
    open: async (page) => {
      await page.goto('/login');
      await expect(page.locator('#login-password')).toBeVisible();
    },
  },
  {
    name: '/dashboard',
    as: 'admin',
    open: async (page) => {
      await page.goto('/dashboard');
      await expect(page.getByRole('heading', { level: 1 })).toBeVisible();
    },
  },
  {
    name: '/editor with an AI analysis',
    as: 'admin',
    open: async (page, seed) => {
      await openEditorWithSql(page, seed);
      await page.getByRole('button', { name: /Analyze/ }).click();
      await expect(page.getByText('mock performance issue').first()).toBeVisible({ timeout: 15_000 });
    },
  },
  {
    name: '/queries',
    as: 'admin',
    open: async (page) => {
      await page.goto('/queries');
      await expect(page.locator('tr.af-row-clickable').first()).toBeVisible({ timeout: 15_000 });
    },
  },
  {
    name: '/queries/:id with the decision panel',
    as: 'reviewer',
    open: async (page, seed) => {
      await page.goto(`/queries/${seed.queryId}`);
      await expect(page.getByRole('button', { name: 'Approve' })).toBeVisible({ timeout: 15_000 });
    },
  },
  {
    name: '/reviews',
    as: 'reviewer',
    open: async (page, seed) => {
      await openReviewQueue(page, seed);
    },
  },
  {
    name: '/access-requests',
    as: 'analyst',
    open: async (page, seed) => {
      await page.goto('/access-requests');
      await expect(page.getByRole('button', { name: 'Submit request' })).toBeVisible();
      await expect(page.getByRole('row').filter({ hasText: seed.datasource.name })).toBeVisible();
    },
  },
  {
    name: '/datasources/new, type step',
    as: 'admin',
    open: async (page) => {
      await page.goto('/datasources/new');
      await expect(page.getByRole('radio', { name: /PostgreSQL/ })).toBeVisible();
    },
  },
  {
    name: '/datasources/new, connection step',
    as: 'admin',
    open: async (page) => {
      await page.goto('/datasources/new');
      await page.getByRole('radio', { name: /PostgreSQL/ }).click();
      await expect(page.getByRole('spinbutton', { name: /Port/ })).toHaveValue('5432');
    },
  },
  {
    name: '/profile',
    as: 'reviewer',
    open: async (page) => {
      await page.goto('/profile');
      await expect(page.getByText('API keys', { exact: true }).first()).toBeVisible();
    },
  },
  {
    name: 'an unknown path',
    as: 'analyst',
    open: async (page) => {
      await page.goto('/no/such/page');
      await expect(heading(page, 'Page not found')).toBeVisible();
    },
  },
  {
    name: 'a page without access',
    as: 'analyst',
    open: async (page) => {
      await page.goto('/admin/users');
      await expect(heading(page, "You don't have access to this page")).toBeVisible();
    },
  },
  {
    name: 'the templates drawer',
    as: 'admin',
    open: async (page, seed) => {
      await openEditorOnDatasource(page, seed.datasource.name);
      await page.getByRole('button', { name: 'book Templates' }).click();
      await expect(page.getByRole('dialog').filter({ hasText: 'Query templates' })).toBeVisible();
    },
  },
  {
    name: 'the reject dialog',
    as: 'reviewer',
    open: async (page, seed) => {
      const row = await openReviewQueue(page, seed);
      await row.getByRole('button', { name: 'Reject' }).click();
      const dialog = page.getByRole('dialog');
      await expect(dialog.getByText('Reject query')).toBeVisible();
      // axe skips a disabled control, and Reject is disabled until there is a reason.
      await dialog.getByPlaceholder(/Explain why this query is being rejected/).fill('a11y');
      await expect(dialog.getByRole('button', { name: 'Reject' })).toBeEnabled();
    },
  },
];

test.describe('axe (#1514)', () => {
  // The scan looks at the settled page, so nothing is gained from waiting for animations.
  test.use({ contextOptions: { reducedMotion: 'reduce' } });

  let seed: Seed;

  test.beforeAll(async ({ request }) => {
    const adminToken = await loginViaApi(request, ADMIN_EMAIL, ADMIN_PASSWORD);
    const aiConfig = (await listAiConfigsViaApi(request, adminToken)).find(
      ({ name }) => name === 'e2e-mock-openai',
    );
    if (!aiConfig) throw new Error('the bootstrap AI configuration is missing');
    const scene = await seedA11yScene(request, { aiConfigId: aiConfig.id });
    const analystEmail = `a11y-analyst-${randomUUID()}@e2e.local`;
    await createUserViaApi(request, adminToken, {
      email: analystEmail,
      password: A11Y_PASSWORD,
      display_name: 'A11y Analyst',
      role: 'ANALYST',
    });
    const analystToken = await loginViaApi(request, analystEmail, A11Y_PASSWORD);
    const access = await request.post(`${apiBase()}/api/v1/access-requests`, {
      headers: { Authorization: `Bearer ${analystToken}` },
      data: {
        datasource_id: scene.datasource.id,
        can_read: true,
        can_write: false,
        can_ddl: false,
        requested_duration: 'PT4H',
        justification: 'a11y',
      },
    });
    expect(access.ok(), await access.text()).toBe(true);
    seed = { ...scene, analystEmail, queryId: await submitPendingQuery(request, scene) };
  });

  test.afterAll(async ({ request }) => {
    if (seed) await deleteDatasource(request, seed.adminToken, seed.datasource.id);
  });

  for (const theme of ['light', 'dark'] satisfies Theme[]) {
    for (const screen of SCREENS) {
      test(`${screen.name} (${theme})`, async ({ page }) => {
        await setTheme(page, theme);
        await muteRealtime(page);
        if (screen.as === 'admin') {
          await login(page);
        } else if (screen.as) {
          const email = screen.as === 'reviewer' ? seed.reviewerEmail : seed.analystEmail;
          await login(page, email, A11Y_PASSWORD, { syncPreferences: false });
        }
        await screen.open(page, seed);
        await waitForSettled(page);
        await expect(page.locator('html')).toHaveAttribute('data-theme', theme);
        await expectNoA11yViolations(page);
      });
    }
  }
});
