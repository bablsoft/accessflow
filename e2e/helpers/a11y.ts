import AxeBuilder from '@axe-core/playwright';
import { randomUUID } from 'node:crypto';
import { expect, type APIRequestContext, type Locator, type Page } from '@playwright/test';
import {
  createPostgresDatasource,
  createReviewPlanViaApi,
  createUserViaApi,
  loginViaApi,
  submitQueryViaApi,
  waitForQueryStatus,
  type CreatedDatasource,
} from './datasources';
import { ADMIN_EMAIL, ADMIN_PASSWORD } from './login';

export type Theme = 'light' | 'dark';

/** WCAG 2.2 level AA. axe's `best-practice` rules are deliberately not enforced. */
const WCAG_TAGS = ['wcag2a', 'wcag2aa', 'wcag21a', 'wcag21aa', 'wcag22aa'];

export interface A11yExclusion {
  /** The axe rule id, e.g. `color-contrast`. */
  rule: string;
  /** Matches the reported element itself. Other rules still check it. */
  selector: string;
  /** One line. For Ant Design's own markup, link the upstream issue. */
  reason: string;
}

/**
 * The only place for known violations. Acceptable reasons: a defect in Ant Design's own markup that
 * app code cannot reach, or the vendored charts (`frontend/src/components/charts`). See
 * `e2e/README.md` → "Accessibility checks".
 */
export const A11Y_EXCLUSIONS: readonly A11yExclusion[] = [
  {
    rule: 'aria-required-children',
    selector: '.af-editor-tabs [role="tablist"]',
    reason:
      'Ant Design puts the close button of an editable tab inside the tablist: https://github.com/react-component/tabs/issues/1025',
  },
];

const ICON_NAME_RULE = 'icon-button-name';

/**
 * Icon-only buttons and links without an `aria-label`. axe accepts them: an Ant Design icon is an
 * image with an English name, so the button for the dark theme would be called "moon".
 */
async function namedByIconOnly(
  page: Page,
  include = 'body',
  excluded: string[] = [],
): Promise<string[]> {
  return page.locator(include).evaluateAll(
    (roots, skip) =>
      roots
        .flatMap((root) => [...root.querySelectorAll('button, a[href], [role="button"]')])
        .filter(
          (el) =>
            el.checkVisibility({ visibilityProperty: true }) &&
            !el.hasAttribute('aria-label') &&
            !el.hasAttribute('aria-labelledby') &&
            !el.textContent?.trim() &&
            el.querySelector('.anticon[aria-label]:not([aria-hidden="true"])') &&
            !skip.some((selector) => el.matches(selector)),
        )
        .map((el) => el.outerHTML.replace(/<svg.*?<\/svg>/gs, '').slice(0, 200)),
    excluded,
  );
}

/** Scans the page with axe and fails with one line per offending element. */
export async function expectNoA11yViolations(
  page: Page,
  {
    include,
    extraExclusions = [],
  }: { include?: string; extraExclusions?: readonly A11yExclusion[] } = {},
): Promise<void> {
  let builder = new AxeBuilder({ page }).withTags(WCAG_TAGS);
  if (include) builder = builder.include(include);
  const { violations } = await builder.analyze();

  const exclusions = [...A11Y_EXCLUSIONS, ...extraExclusions];
  const lines: string[] = [];
  const selectorsFor = (id: string) =>
    exclusions.filter(({ rule }) => rule === id).map(({ selector }) => selector);
  for (const html of await namedByIconOnly(page, include, selectorsFor(ICON_NAME_RULE))) {
    lines.push(`${ICON_NAME_RULE} — Buttons and links need a name of their own — ${html}`);
  }
  for (const { id, help, nodes } of violations) {
    const selectors = selectorsFor(id);
    for (const { target, failureSummary } of nodes) {
      const element = target.flat().join(' ');
      // Filtered here, not with axe's `exclude()`, which would hide the element from every rule.
      if (
        selectors.length > 0 &&
        (await page.locator(element).first().evaluate((el, all) => el.matches(all), selectors.join(', ')))
      ) {
        continue;
      }
      const detail = failureSummary?.split('\n').slice(1).map((line) => line.trim()).join('; ');
      lines.push(`${id} — ${help} — ${element}${detail ? `\n    ${detail}` : ''}`);
    }
  }
  expect(lines.length, `Accessibility violations on ${page.url()}:\n${lines.join('\n')}`).toBe(0);
}

/**
 * Boots every later page load in `theme`. Call it before the first navigation, and keep the
 * preferences off the server (`login(…, { syncPreferences: false })`), or the stored theme wins.
 */
export async function setTheme(page: Page, theme: Theme): Promise<void> {
  await page.addInitScript((value) => {
    const key = 'af-preferences';
    const stored = JSON.parse(localStorage.getItem(key) ?? '{"state":{},"version":3}');
    stored.state.theme = value;
    localStorage.setItem(key, JSON.stringify(stored));
  }, theme);
}

/** Waits until nothing is loading and no animation with an end is still running. */
export async function waitForSettled(page: Page): Promise<void> {
  await page.waitForFunction(() => {
    const loading = document.querySelectorAll('[aria-busy="true"], .ant-skeleton, .ant-spin-spinning');
    if ([...loading].some((el) => el.checkVisibility())) return false;
    // An endless one, like the dot of a pending approval, would never let the page settle.
    return document
      .getAnimations()
      .every(
        ({ effect, playState }) =>
          playState !== 'running' || effect?.getComputedTiming().iterations === Infinity,
      );
  });
}

/**
 * Moves the focus to `target` with the Tab key alone. An editable SQL editor on the way keeps Tab
 * for itself, so it is left the documented way: Escape, then Tab.
 */
export async function tabTo(page: Page, target: Locator, maxPresses = 80): Promise<void> {
  const isFocused = () => target.evaluate((el) => el === document.activeElement);
  for (let i = 0; i < maxPresses; i += 1) {
    if (await page.locator('.cm-content:focus').count()) await page.keyboard.press('Escape');
    await page.keyboard.press('Tab');
    if (await isFocused()) return;
  }
  throw new Error(`${target} was not reached with ${maxPresses} presses of Tab on ${page.url()}`);
}

export const A11Y_PASSWORD = 'A11y-Pwd!12345';

export interface A11yScene {
  adminToken: string;
  /** The only approver of the datasource, so nobody else's query is in this queue. */
  reviewerEmail: string;
  datasource: CreatedDatasource;
}

/** A datasource whose queries one new reviewer decides. Queries are submitted by the seeded admin. */
export async function seedA11yScene(
  request: APIRequestContext,
  ai: { aiConfigId?: string } = {},
): Promise<A11yScene> {
  const suffix = randomUUID().slice(0, 8);
  const adminToken = await loginViaApi(request, ADMIN_EMAIL, ADMIN_PASSWORD);
  const reviewerEmail = `a11y-reviewer-${suffix}@e2e.local`;
  const reviewer = await createUserViaApi(request, adminToken, {
    email: reviewerEmail,
    password: A11Y_PASSWORD,
    display_name: 'A11y Reviewer',
    role: 'REVIEWER',
  });
  const plan = await createReviewPlanViaApi(request, adminToken, {
    name: `A11y plan ${suffix}`,
    approvers: [{ userId: reviewer.id, stage: 1 }],
  });
  const datasource = await createPostgresDatasource(request, adminToken, {
    name: `A11y ${suffix}`,
    reviewPlanId: plan.id,
    aiAnalysisEnabled: ai.aiConfigId !== undefined,
    aiConfigId: ai.aiConfigId,
  });
  return { adminToken, reviewerEmail, datasource };
}

/** Submits a query to the scene's datasource and returns its id once it waits for the reviewer. */
export async function submitPendingQuery(
  request: APIRequestContext,
  { adminToken, datasource }: A11yScene,
): Promise<string> {
  const { id } = await submitQueryViaApi(request, adminToken, datasource.id, 'SELECT 1', 'a11y');
  await waitForQueryStatus(request, adminToken, id, 'PENDING_REVIEW');
  return id;
}
