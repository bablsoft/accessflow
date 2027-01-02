import { expect, type Locator, type Page } from '@playwright/test';

/**
 * The active AntD tab panel within `scope`.
 *
 * AntD keeps inactive panes mounted (`aria-hidden` + `display: none`), so a bare page-level query
 * can match a hidden duplicate. Matching by ARIA role rather than AntD's internal class survives
 * rc-tabs DOM renames (`ant-tabs-tabpane-active` → `ant-tabs-content-active` in antd 6.5);
 * Playwright's role engine excludes aria-hidden elements, so this resolves to the visible pane only.
 */
export function activeTabPanel(scope: Page | Locator): Locator {
  return scope.getByRole('tabpanel');
}

/**
 * Activate an AntD tab reliably even when the tab bar has overflowed (#626 added a tenth tab to
 * the datasource settings page, which overflows a 1280px viewport).
 *
 * On overflow, AntD scrolls the tab list with a CSS `transform` and keeps out-of-view tabs in the
 * DOM. A physical Playwright click on a scrolled-out tab lands outside the visible strip and is
 * silently swallowed (Playwright cannot auto-scroll a transform-based container), so the tab never
 * activates and the spec times out on the panel content instead. Dispatching the click event fires
 * AntD's handler regardless of scroll position — the tab activates and AntD scrolls it into view.
 */
export async function clickTab(page: Page, name: RegExp | string): Promise<void> {
  await page.getByRole('tab', { name }).dispatchEvent('click');
}

/** The top bar's bell. Its name carries the unread count: "Notifications, 3 unread". */
export function notificationBell(page: Page): Locator {
  return page.getByRole('button', { name: /^Notifications(,|$)/ });
}

/**
 * Pick the option labelled `option` in an AntD Select, with the keyboard.
 *
 * AntD virtualises its option list, so "open, then click the option" is a race once the list is
 * longer than the popup: an option below the fold may not be in the DOM at all, and a click that
 * lands while the popup is still opening makes Playwright retry with a different scroll alignment,
 * which scrolls the list past the option and unmounts it — the click then waits until the test
 * times out. Walking the list needs no scroll position. The active option is read through the
 * combobox's own `aria-activedescendant` because closed popups linger in the DOM.
 */
export async function pickSelectOption(
  page: Page,
  combobox: Locator,
  option: string,
  /** The key that opens a combobox which already has the focus, for a test without a pointer. */
  { openWith }: { openWith?: string } = {},
): Promise<void> {
  if (openWith) await page.keyboard.press(openWith);
  else await combobox.click();
  await expect(combobox).toHaveAttribute('aria-expanded', 'true');
  const activeLabel = async (): Promise<string | null> => {
    const id = await combobox.getAttribute('aria-activedescendant');
    if (!id) return null;
    const active = page.locator(`[id="${id}"]`);
    // An option defined without a label carries its value as text instead.
    return (await active.getAttribute('aria-label')) ?? (await active.textContent());
  };
  // Only a stop for an option that is not there. The longest list, the audit log's actions, grows
  // with the backend enum and has about 270.
  for (let i = 0; i < 500 && (await activeLabel()) !== option; i += 1) {
    await combobox.press('ArrowDown');
  }
  expect(await activeLabel()).toBe(option);
  await combobox.press('Enter');
}

/**
 * Open /editor on `datasourceName` and wait until its schema tree is on screen.
 *
 * Waits on the UI, never on the schema request: the editor opens on the first datasource in the
 * list, which for an admin is the newest one. When that is already ours, its schema is fetched
 * before the pick, and picking the selected option sends nothing.
 */
export async function openEditorOnDatasource(page: Page, datasourceName: string): Promise<void> {
  await page.goto('/editor');
  await pickSelectOption(page, page.getByRole('combobox').first(), datasourceName);
  await expect(page.locator('.ant-select').first()).toContainText(datasourceName);
  // Rendered only once the selected datasource's own schema has loaded.
  await expect(page.getByLabel('Filter schemas, tables, columns')).toBeVisible({ timeout: 15_000 });
}

/**
 * Walk an AntD table's pagination until `row` is visible, and leave the table
 * on that page so follow-up interactions target the row directly.
 *
 * Under the parallel e2e project, org-shared paginated tables (users, review
 * plans, …) accumulate rows from every concurrently-running spec, so "my
 * freshly created row is on page 1" no longer holds. Few of these pages have a
 * server-side search, so paging through is the lookup that works on all of them.
 *
 * Throws if the row is not found on any page.
 */
export async function findRowAcrossPages(
  page: Page,
  row: Locator,
  {
    pageTimeoutMs = 2_000,
    totalTimeoutMs = 20_000,
  }: { pageTimeoutMs?: number; totalTimeoutMs?: number } = {},
): Promise<void> {
  const deadline = Date.now() + totalTimeoutMs;
  for (;;) {
    const found = await row
      .first()
      .waitFor({ state: 'visible', timeout: pageTimeoutMs })
      .then(() => true)
      .catch(() => false);
    if (found) return;
    if (Date.now() > deadline) {
      throw new Error(`Row not found on any table page within ${totalTimeoutMs}ms`);
    }
    // dispatchEvent rather than click: a table refresh overlays the pager
    // with an .ant-spin blur that intercepts pointer events, and a physical
    // click retries against it until the test times out (same trick as
    // clickTab above). Target the control inside the <li>: since
    // @rc-component/pagination 1.7 (antd 6.7) the handler sits on the inner
    // <button>/<a>, so an event dispatched on the <li> never reaches it.
    const next = page.locator('.ant-pagination-next:not(.ant-pagination-disabled) button');
    if (await next.count()) {
      await next.dispatchEvent('click');
    } else {
      // Sweep exhausted without a hit. The row may have landed on an earlier
      // page after we moved past it (fresh data still loading), so wrap back
      // to page 1 — or, with no pagination at all, just retry in place.
      const first = page.locator('.ant-pagination-item-1 a');
      if (await first.count()) await first.dispatchEvent('click');
    }
  }
}

// A page with no realtime channel: the socket "opens" but nothing is ever delivered. For specs
// that need a deliberately stale view — since #1312 a reviewer's open page refreshes live when a
// colleague decides, which would otherwise erase the staleness a 409 test depends on.
export async function muteRealtime(page: Page): Promise<void> {
  await page.routeWebSocket(/\/ws(\?|$)/, () => {
    // Deliberately never connected to the server.
  });
}
