import { randomUUID } from 'node:crypto';
import { expect, test, type APIRequestContext } from '@playwright/test';
import {
  acceptInvitationViaApi,
  acknowledgeBreakGlassEventViaApi,
  addDatasourceReviewerViaApi,
  approveErasureViaApi,
  breakGlassViaApi,
  cancelQueryViaApi,
  createAttestationCampaignViaApi,
  createPostgresDatasource,
  createReviewPlanViaApi,
  createRoleViaApi,
  deleteDatasource,
  deleteRoleViaApi,
  findUserByEmailViaApi,
  grantPermissionViaApi,
  inviteUserViaApi,
  loginViaApi,
  openAttestationCampaignViaApi,
  submitErasureViaApi,
  submitQueryViaApi,
  waitForErasureStatusViaApi,
  waitForInviteToken,
  waitForNotificationViaApi,
  waitForQueryStatus,
  type CreatedDatasource,
  type CreatedReviewPlan,
  type RoleSummary,
} from '../helpers/datasources';
import { login } from '../helpers/login';

const ADMIN_EMAIL = 'e2e@accessflow.test';
const ADMIN_PASSWORD = 'E2ePassword!123';
const REVIEWER_PASSWORD = 'Reviewer-Pwd!123';
const SUBMITTER_PASSWORD = 'BreakGlass-Pwd!123';

// Provisioning the reviewer via Mailcrab (invite → wait → accept) plus seeding
// queries costs a few seconds; give the same headroom ws-realtime.spec.ts uses.
test.describe.configure({ timeout: 90_000 });

test.describe.serial('notification bell — delete all (#611)', () => {
  let adminAccessToken = '';
  let reviewerEmail = '';
  let reviewerRole: RoleSummary | null = null;
  let reviewPlan: CreatedReviewPlan | null = null;
  let datasource: CreatedDatasource | null = null;
  const seededQueryIds: string[] = [];

  test.beforeAll(async ({ request }) => {
    adminAccessToken = await loginViaApi(request, ADMIN_EMAIL, ADMIN_PASSWORD);

    // The bell under test belongs to a reviewer this spec owns outright, not to
    // the seeded admin. The spec asserts the inbox is EMPTY after "delete all",
    // and under the parallel project the admin's inbox never is: every
    // concurrent spec's role-ADMIN plan notifies it on submission, and the
    // AI_HIGH_RISK / escalation / break-glass / anomaly events fan out to every
    // org admin. A system REVIEWER would not do either — API_REQUEST_SUBMITTED
    // and plan-less deployment submissions notify every REVIEWER + ADMIN in
    // the org. So the reviewer holds a run-unique CUSTOM role with QUERY_REVIEW
    // (no role-scoped fan-out can name it) and is the plan's only approver by
    // user id: the two queries seeded below are the only things that can ever
    // land in this inbox.
    const suffix = randomUUID();
    reviewerRole = await createRoleViaApi(
      request,
      adminAccessToken,
      `AF-611 bell reviewer ${suffix}`,
      ['QUERY_REVIEW'],
      'notifications-bell.spec.ts — isolated inbox owner',
    );
    reviewerEmail = `notif-bell-reviewer-${suffix}@e2e.local`;
    await inviteUserViaApi(
      request,
      adminAccessToken,
      reviewerEmail,
      'AF-611 Bell Reviewer',
      null,
      reviewerRole.id,
    );
    const token = await waitForInviteToken(request, reviewerEmail);
    await acceptInvitationViaApi(request, token, REVIEWER_PASSWORD, 'AF-611 Bell Reviewer');
    const reviewer = await findUserByEmailViaApi(request, adminAccessToken, reviewerEmail);

    reviewPlan = await createReviewPlanViaApi(request, adminAccessToken, {
      name: `E2E Review Plan AF611 ${Date.now()}`,
      approvers: [{ userId: reviewer.id, stage: 1 }],
      minApprovalsRequired: 1,
    });

    // The admin submits: QUERY_SUBMITTED is reviewer-targeted and excludes the
    // submitter, so the admin's own queries are exactly what fills the
    // reviewer's inbox. ADMINs have implicit datasource access — no grant.
    datasource = await createPostgresDatasource(request, adminAccessToken, {
      name: `Postgres E2E AF611 ${Date.now()}`,
      reviewPlanId: reviewPlan.id,
    });
  });

  test.afterAll(async ({ request }) => {
    // Leave the shared review queue as we found it. The seeded queries sit in
    // PENDING_REVIEW forever otherwise, and specs that approve a row on
    // /reviews (query-execute) match every Approve button on the page — extra
    // pending rows there turn their locator into a strict-mode violation.
    for (const id of seededQueryIds) {
      await cancelQueryViaApi(request, adminAccessToken, id);
    }
    if (datasource) {
      await deleteDatasource(request, adminAccessToken, datasource.id);
    }
    // Best-effort: the role stays assigned to the reviewer (users are never
    // hard-deleted), so this 409s and the helper only logs it.
    if (reviewerRole) {
      await deleteRoleViaApi(request, adminAccessToken, reviewerRole.id);
    }
  });

  test('reviewer clears a populated inbox in one action and sees the empty state', async ({
    page,
    request,
  }) => {
    if (!datasource) throw new Error('datasource not created in beforeAll');

    // Two queries → two reviewer notifications, so "delete all" is doing
    // strictly more than the single-row delete already covered by unit tests.
    for (const sql of ['SELECT 1', 'SELECT 2']) {
      const submitted = await submitQueryViaApi(
        request,
        adminAccessToken,
        datasource.id,
        sql,
        'AF-611 bell seed',
      );
      await waitForQueryStatus(request, adminAccessToken, submitted.id, 'PENDING_REVIEW');
      seededQueryIds.push(submitted.id);
    }

    await login(page, reviewerEmail, REVIEWER_PASSWORD);

    const bell = page.getByLabel('Notifications', { exact: true });
    // The badge is the unread count. The inbox is isolated (see beforeAll), so
    // it is exactly the two seeds — not merely "non-zero".
    await expect(page.locator('.ant-badge-count')).toHaveText('2', { timeout: 15_000 });

    await bell.click();
    const rows = page.locator('.af-notif-row');
    await expect(rows).toHaveCount(2, { timeout: 15_000 });
    await expect(rows.filter({ hasText: /E2E Admin submitted a query/ })).toHaveCount(2);

    // Trigger opens the Popconfirm; the mutation must not fire until confirmed.
    await page.getByRole('button', { name: 'Delete all' }).click();
    const popconfirm = page.locator('.ant-popconfirm');
    await expect(popconfirm).toBeVisible();
    await expect(
      popconfirm.getByText('Delete all notifications? This cannot be undone.'),
    ).toBeVisible();

    const deleteAllRequest = page.waitForResponse(
      (r) =>
        r.request().method() === 'DELETE' &&
        /\/api\/v1\/notifications$/.test(new URL(r.url()).pathname) &&
        r.status() === 204,
    );
    await popconfirm.getByRole('button', { name: 'Delete all' }).click();
    await deleteAllRequest;

    // Acceptance criteria: empty state + badge gone, with no manual refresh.
    await expect(page.getByText('No notifications yet.')).toBeVisible({ timeout: 15_000 });
    await expect(page.locator('.ant-badge-count')).toBeHidden();
    await expect(page.getByRole('button', { name: 'Delete all' })).toBeHidden();

    // The clear is durable, not just an optimistic cache edit.
    await page.reload();
    await page.getByLabel('Notifications', { exact: true }).click();
    await expect(page.getByText('No notifications yet.')).toBeVisible({ timeout: 15_000 });
  });
});

// AF-383 — a behavioural anomaly notifies every org admin, and its bell entry must say who was
// flagged and open the anomalies list. The detector needs several hours of audit history before
// it flags anyone (see admin-anomalies.spec.ts), so no real ANOMALY_DETECTED row can exist in a
// CI run. The list GET is stubbed instead, as query-list.spec.ts does for its empty state.
// Everything past the stub is real: the row is rendered from the shipped locale bundle, and the
// click goes through the router and the /admin/anomalies permission guard.
//
// The seeded admin is used because the guard needs ANOMALY_MANAGE. Counting that admin's rows is
// safe here ONLY because the stub replaces the whole list; without it the count is whatever the
// concurrent specs have sent, which is why the suite above provisions its own inbox owner.
test.describe('notification bell — behavioural anomaly entry (AF-383)', () => {
  test('admin opens an anomaly notification and lands on the anomalies page', async ({ page }) => {
    // Built once, so a refetch (any concurrent spec's notification invalidates the list) returns
    // the same row instead of remounting it under the click.
    const now = new Date().toISOString();
    const inbox = JSON.stringify({
      content: [
        {
          id: randomUUID(),
          event_type: 'ANOMALY_DETECTED',
          payload: {
            datasource: 'orders-prod',
            submitter: 'ana.flagged@e2e.local',
            submitter_name: 'Ana Flagged',
          },
          // Already read, so the click sends no mark-read for an id the backend never issued.
          read: true,
          created_at: now,
          read_at: now,
        },
      ],
      page: 0,
      size: 20,
      total_elements: 1,
      total_pages: 1,
    });
    await page.route('**/api/v1/notifications**', async (route) => {
      const req = route.request();
      // Only the list: the unread count and every mutation fall through to the real backend.
      if (req.method() !== 'GET' || !/\/api\/v1\/notifications(\?|$)/.test(req.url())) {
        return route.fallback();
      }
      await route.fulfill({ status: 200, contentType: 'application/json', body: inbox });
    });

    await login(page);
    await page.getByLabel('Notifications', { exact: true }).click();

    const rows = page.locator('.af-notif-row');
    await expect(rows).toHaveCount(1, { timeout: 15_000 });
    await expect(rows).toHaveText(/Behavioral anomaly detected for Ana Flagged on orders-prod/);
    // The whole row opens it, not only its text: this is the strip above the delete button.
    // The layout width, because the panel is still scaling in and a measured box may be empty;
    // the click itself waits for that animation to settle.
    const width = await rows.evaluate((row) => (row as HTMLElement).offsetWidth);
    await rows.click({ position: { x: width - 6, y: 4 } });

    // The heading, not the URL, is what proves the anomalies page rendered.
    await expect(page.getByRole('heading', { name: 'Anomalies', exact: true })).toBeVisible({
      timeout: 15_000,
    });
    await expect(page).toHaveURL(/\/admin\/anomalies$/);
  });
});

// AF-385, AF-384, AF-499 — three events a spec can raise through the real API, so these rows are
// written by the backend and a renamed payload field fails here. (A weekly digest is raised by a
// daily job, not by a request, so it has no case: its row is covered by unit tests on both sides.)
test.describe('notification bell — entries raised through the API', () => {
  let adminAccessToken = '';
  const datasources: CreatedDatasource[] = [];
  const roles: RoleSummary[] = [];
  const breakGlassEventIds: string[] = [];

  test.beforeAll(async ({ request }) => {
    adminAccessToken = await loginViaApi(request, ADMIN_EMAIL, ADMIN_PASSWORD);
  });

  test.afterAll(async ({ request }) => {
    // The retro-review would otherwise stay open for good on the shared break-glass log.
    for (const id of breakGlassEventIds) {
      await acknowledgeBreakGlassEventViaApi(request, adminAccessToken, id);
    }
    for (const ds of datasources) {
      await deleteDatasource(request, adminAccessToken, ds.id);
    }
    // Best-effort, as in the suite above: a role still assigned to a user answers 409.
    for (const role of roles) {
      await deleteRoleViaApi(request, adminAccessToken, role.id);
    }
  });

  // Provisions a user through a run-unique custom role. Invited by role id: that is the form of
  // the invite helper that stores a display name.
  async function provisionUser(
    request: APIRequestContext,
    label: string,
    permissions: string[],
    password: string,
  ): Promise<{ id: string; email: string; name: string }> {
    const suffix = randomUUID();
    const role = await createRoleViaApi(
      request,
      adminAccessToken,
      `${label} ${suffix}`,
      permissions,
      'notifications-bell.spec.ts',
    );
    roles.push(role);
    const name = `${label} ${suffix.slice(0, 8)}`;
    const email = `bell-${suffix}@e2e.local`;
    await inviteUserViaApi(request, adminAccessToken, email, name, null, role.id);
    const inviteToken = await waitForInviteToken(request, email);
    await acceptInvitationViaApi(request, inviteToken, password);
    const user = await findUserByEmailViaApi(request, adminAccessToken, email);
    return { id: user.id, email, name };
  }

  // Break-glass notifies the org admins and nobody else, so this row cannot have an inbox of its
  // own: it is read in the seeded admin's bell, which concurrent specs keep refilling. The row is
  // found by a datasource name only this run uses and nothing is counted. The bell lists the 20
  // newest rows, so the page is signed in first and the bell opened as soon as the row exists.
  test('admin opens a break-glass entry and lands on the break-glass log', async ({
    page,
    request,
  }) => {
    // A provisioned submitter, not the admin: the row names whoever broke glass, and a
    // run-unique name cannot be changed under the spec by another one.
    const submitter = await provisionUser(
      request,
      'AF-385 bell submitter',
      ['QUERY_SUBMIT_SELECT'],
      SUBMITTER_PASSWORD,
    );
    const datasource = await createPostgresDatasource(request, adminAccessToken, {
      name: `Postgres E2E bell break-glass ${randomUUID()}`,
    });
    datasources.push(datasource);
    await grantPermissionViaApi(request, adminAccessToken, datasource.id, submitter.id, {
      canRead: true,
      canBreakGlass: true,
    });
    const submitterToken = await loginViaApi(request, submitter.email, SUBMITTER_PASSWORD);

    await login(page);
    const execution = await breakGlassViaApi(
      request,
      submitterToken,
      datasource.id,
      'SELECT 1',
      'notifications-bell.spec.ts — bell entry',
    );
    breakGlassEventIds.push(execution.event_id);
    await waitForNotificationViaApi(
      request,
      adminAccessToken,
      (n) => n.event_type === 'BREAK_GLASS_EXECUTED' && n.payload.datasource === datasource.name,
    );
    await page.getByLabel('Notifications', { exact: true }).click();

    const row = page.locator('.af-notif-row').filter({ hasText: datasource.name });
    await expect(row).toHaveCount(1, { timeout: 15_000 });
    await expect(row).toContainText(
      `${submitter.name} used break-glass access on ${datasource.name}`,
    );
    await row.click();

    // The heading, not the URL, is what proves the log rendered. The row is on a query, so a
    // bell with no route for the event would have opened /queries/{id} instead.
    await expect(page.getByRole('heading', { name: 'Break-glass log', exact: true })).toBeVisible({
      timeout: 15_000,
    });
    await expect(page).toHaveURL(/\/admin\/break-glass$/);
  });

  // A campaign notifies the scoped reviewers of the datasources it covers, so this row does have
  // an inbox of its own: a reviewer in a run-unique custom role, named as the only reviewer of a
  // datasource only this run uses. Holding ATTESTATION_REVIEW and nothing else, the reviewer also
  // shows that the row's target opens for a recipient who is not an admin.
  test('reviewer opens an attestation campaign entry and lands on the worklist', async ({
    page,
    request,
  }) => {
    const reviewer = await provisionUser(
      request,
      'AF-384 bell reviewer',
      ['ATTESTATION_REVIEW'],
      REVIEWER_PASSWORD,
    );
    const datasource = await createPostgresDatasource(request, adminAccessToken, {
      name: `Postgres E2E bell campaign ${randomUUID()}`,
    });
    datasources.push(datasource);
    await addDatasourceReviewerViaApi(request, adminAccessToken, datasource.id, reviewer.id);
    // A campaign covers a datasource through the grants it snapshots; whose grant is beside the
    // point here.
    await grantPermissionViaApi(request, adminAccessToken, datasource.id, reviewer.id, {
      canRead: true,
    });

    const campaignName = `AF-384 bell ${randomUUID()}`;
    const campaign = await createAttestationCampaignViaApi(request, adminAccessToken, {
      name: campaignName,
      scope: 'DATASOURCE',
      datasourceId: datasource.id,
    });
    await openAttestationCampaignViaApi(request, adminAccessToken, campaign.id);
    const reviewerToken = await loginViaApi(request, reviewer.email, REVIEWER_PASSWORD);
    await waitForNotificationViaApi(
      request,
      reviewerToken,
      (n) => n.event_type === 'ATTESTATION_CAMPAIGN_OPENED' && n.payload.campaign === campaignName,
    );

    await login(page, reviewer.email, REVIEWER_PASSWORD);
    await page.getByLabel('Notifications', { exact: true }).click();

    // The inbox is this reviewer's alone, so the campaign row is the only one in it.
    const rows = page.locator('.af-notif-row');
    await expect(rows).toHaveCount(1, { timeout: 15_000 });
    // The deadline is written in the browser's time zone; its day and hour are not asserted.
    await expect(rows).toContainText(
      new RegExp(
        `Attestation campaign “${campaignName}” is open for review until ` +
          '[A-Z][a-z]{2} \\d{1,2}, \\d{4}, \\d{1,2}:\\d{2}\\s[AP]M',
      ),
    );
    await rows.click();

    await expect(page.getByRole('heading', { name: 'Attestation reviews', exact: true })).toBeVisible(
      { timeout: 15_000 },
    );
    await expect(page).toHaveURL(/\/reviews\/attestations$/);
  });

  // An approved erasure notifies its submitter and nobody else, so this inbox is the submitter's
  // alone. A job executes the request once it is approved. A request that names only a subject
  // covers the datasource's retention policies, and this datasource has none, so no statement is
  // sent. The subject is an address no row holds all the same: the e2e datasource is AccessFlow's
  // own database.
  test('submitter opens an erasure-approved entry and lands on their erasure requests', async ({
    page,
    request,
  }) => {
    const submitter = await provisionUser(
      request,
      'AF-499 bell submitter',
      ['QUERY_SUBMIT_SELECT'],
      SUBMITTER_PASSWORD,
    );
    const datasource = await createPostgresDatasource(request, adminAccessToken, {
      name: `Postgres E2E bell erasure ${randomUUID()}`,
    });
    datasources.push(datasource);
    const submitterToken = await loginViaApi(request, submitter.email, SUBMITTER_PASSWORD);
    const subject = `nobody-${randomUUID()}@example.com`;
    const erasure = await submitErasureViaApi(request, submitterToken, datasource.id, subject);
    await waitForErasureStatusViaApi(request, submitterToken, erasure.id, 'PENDING_REVIEW');
    await approveErasureViaApi(request, adminAccessToken, erasure.id);
    await waitForNotificationViaApi(
      request,
      submitterToken,
      (n) => n.event_type === 'ERASURE_APPROVED' && n.payload.datasource === datasource.name,
    );

    await login(page, submitter.email, SUBMITTER_PASSWORD);
    await page.getByLabel('Notifications', { exact: true }).click();

    const rows = page.locator('.af-notif-row');
    await expect(rows).toHaveCount(1, { timeout: 15_000 });
    await expect(rows).toContainText(`Your erasure request on ${datasource.name} was approved`);
    await rows.click();

    await expect(page.getByRole('heading', { name: 'Right to Erasure', exact: true })).toBeVisible({
      timeout: 15_000,
    });
    await expect(page).toHaveURL(/\/lifecycle\/erasure$/);
    // The request the row is about is listed on the page it opened.
    await expect(page.getByText(subject, { exact: true })).toBeVisible({ timeout: 15_000 });
  });
});

// The inbox is a list of buttons that a keyboard user walks with Tab. Ant Design's Dropdown, which
// positions the panel, answers Tab by closing its popup, so before this was fixed no control in the
// panel could be reached from the keyboard at all. Only a real browser can show that it holds:
// jsdom moves no focus on Tab and presses no button on Enter or Space.
//
// The seeded admin is used for the page guards behind the two rows that are opened. The whole
// inbox is stubbed (the list, the unread count, and both deletes), so the Tab order is the same on
// every run, whatever the concurrent specs have sent that admin, and nothing this test presses can
// reach that admin's real inbox.
test.describe('notification bell — keyboard', () => {
  test('admin opens, deletes and dismisses notifications without a pointer', async ({ page }) => {
    const now = new Date().toISOString();
    // All read, so opening one sends no mark-read for an id the backend never issued.
    const stubbed = (event_type: string, payload: Record<string, string>) => ({
      id: randomUUID(),
      event_type,
      payload,
      read: true,
      created_at: now,
      read_at: now,
    });
    const flagged = { submitter: 'ana.flagged@e2e.local', submitter_name: 'Ana Flagged' };
    const toDelete = stubbed('QUERY_EXECUTED', { datasource: 'billing-prod' });
    let deleteAllRequests = 0;
    const inbox = [
      toDelete,
      stubbed('ANOMALY_DETECTED', { datasource: 'orders-prod', ...flagged }),
      stubbed('QUERY_SUBMITTED', { datasource: 'orders-prod', ...flagged }),
    ];
    const json = (body: unknown) => ({
      status: 200,
      contentType: 'application/json',
      body: JSON.stringify(body),
    });
    await page.route('**/api/v1/notifications**', async (route) => {
      const req = route.request();
      const path = new URL(req.url()).pathname;
      if (req.method() === 'GET' && path.endsWith('/notifications/unread-count')) {
        return route.fulfill(json({ count: 0 }));
      }
      if (req.method() === 'GET' && path.endsWith('/notifications')) {
        return route.fulfill(
          json({ content: inbox, page: 0, size: 20, total_elements: inbox.length, total_pages: 1 }),
        );
      }
      if (req.method() === 'DELETE' && path.endsWith(`/notifications/${toDelete.id}`)) {
        inbox.splice(inbox.indexOf(toDelete), 1);
        return route.fulfill({ status: 204 });
      }
      if (req.method() === 'DELETE' && path.endsWith('/notifications')) {
        // "Delete all" is only ever cancelled below. Should that change, it must not empty the
        // inbox other specs are reading.
        deleteAllRequests += 1;
        return route.fulfill({ status: 204 });
      }
      return route.fallback();
    });

    await login(page);
    const bell = page.getByRole('button', { name: 'Notifications', exact: true });
    const rows = page.locator('.af-notif-row');
    const executed = page.getByRole('button', {
      name: /A recurring query run completed on billing-prod/,
    });
    const anomaly = page.getByRole('button', {
      name: /Behavioral anomaly detected for Ana Flagged on orders-prod/,
    });
    const submitted = page.getByRole('button', {
      name: /Ana Flagged submitted a query on orders-prod/,
    });

    // Enter on the bell opens the panel and says so; the focus stays on the bell.
    await expect(bell).toHaveAttribute('aria-expanded', 'false');
    await bell.focus();
    await page.keyboard.press('Enter');
    await expect(bell).toHaveAttribute('aria-expanded', 'true');
    await expect(rows).toHaveCount(3, { timeout: 15_000 });
    await expect(bell).toBeFocused();

    // Tab walks the panel in reading order: the header action, then each row and its delete
    // button. The panel is still open after every press.
    await page.keyboard.press('Tab');
    const deleteAll = page.locator('.af-notif-actions > button', { hasText: 'Delete all' });
    await expect(deleteAll).toBeFocused();

    // The confirmation opens right after its button: Cancel is the next stop, and cancelling
    // returns the focus to "Delete all" with the panel still open.
    await page.keyboard.press('Enter');
    const confirmation = page.locator('.ant-popconfirm');
    await expect(confirmation).toBeVisible();
    await page.keyboard.press('Tab');
    await expect(confirmation.getByRole('button', { name: 'Cancel' })).toBeFocused();
    await page.keyboard.press('Enter');
    await expect(confirmation).toBeHidden();
    await expect(deleteAll).toBeFocused();
    await expect(bell).toHaveAttribute('aria-expanded', 'true');
    expect(deleteAllRequests).toBe(0);

    await page.keyboard.press('Tab');
    await expect(executed).toBeFocused();
    await page.keyboard.press('Tab');
    await expect(rows.first().getByRole('button', { name: /Delete notification/ })).toBeFocused();

    // Enter on the delete button removes the row and opens nothing. The focus moves to the row
    // that took its place instead of falling out of the panel. The key is held long enough to
    // repeat: the repeat lands on that next row and must not open it.
    await page.keyboard.down('Enter');
    await page.keyboard.down('Enter');
    await page.keyboard.up('Enter');
    await expect(rows).toHaveCount(2);
    await expect(anomaly).toBeFocused();
    await expect(page).toHaveURL(/\/dashboard$/);
    await expect(bell).toHaveAttribute('aria-expanded', 'true');

    // Escape closes the panel and hands the focus back to the bell.
    await page.keyboard.press('Escape');
    await expect(bell).toHaveAttribute('aria-expanded', 'false');
    await expect(rows.first()).toBeHidden();
    await expect(bell).toBeFocused();

    // Space opens it again, and Enter opens a row: the panel closes and the page changes.
    await page.keyboard.press('Space');
    await expect(bell).toHaveAttribute('aria-expanded', 'true');
    await expect(rows.first()).toBeVisible();
    await page.keyboard.press('Tab');
    await page.keyboard.press('Tab');
    await expect(anomaly).toBeFocused();
    await page.keyboard.press('Enter');
    await expect(page.getByRole('heading', { name: 'Anomalies', exact: true })).toBeVisible({
      timeout: 15_000,
    });
    await expect(bell).toHaveAttribute('aria-expanded', 'false');
    // Opening a row goes to another page, and the focus goes with it (#1513).
    await expect(page.locator('#main-content')).toBeFocused();

    // Space opens a row as well. Tabbing back out past the bell would have closed the panel;
    // Shift+Tab from the first control returns to the bell and leaves it open.
    await bell.focus();
    await page.keyboard.press('Enter');
    await expect(bell).toHaveAttribute('aria-expanded', 'true');
    await expect(rows.first()).toBeVisible();
    await page.keyboard.press('Tab');
    await page.keyboard.press('Shift+Tab');
    await expect(bell).toBeFocused();
    await expect(bell).toHaveAttribute('aria-expanded', 'true');
    for (let stop = 0; stop < 4; stop += 1) {
      await page.keyboard.press('Tab');
    }
    await expect(submitted).toBeFocused();
    await page.keyboard.press('Space');
    await expect(page.getByRole('heading', { level: 1, name: 'Review queue' })).toBeVisible({
      timeout: 15_000,
    });
    await expect(page).toHaveURL(/\/reviews\?tab=queries$/);
    await expect(bell).toHaveAttribute('aria-expanded', 'false');
  });
});
