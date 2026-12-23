import { randomUUID } from 'node:crypto';
import { expect, test } from '@playwright/test';
import {
  acceptInvitationViaApi,
  inviteUserViaApi,
  loginViaApi,
  waitForInviteToken,
} from '../helpers/datasources';
import {
  createApiConnectorViaApi,
  deleteApiConnectorViaApi,
  getApiRequestViaApi,
  getCurrentUserIdViaApi,
  grantApiConnectorPermissionViaApi,
  submitApiRequestViaApi,
  waitForApiRequestStatus,
  waitForExecutedApiOccurrences,
  type CreatedApiConnector,
} from '../helpers/apiConnectors';
import { ADMIN_EMAIL, ADMIN_PASSWORD, login } from '../helpers/login';
import { findRowAcrossPages } from '../helpers/ui';

/**
 * #981: one approval runs a recurring API request until a reviewer stops it.
 *
 * The stack ticks the recurring job every second and allows a PT1S interval
 * (docker-compose.e2e.yml). The picker's shortest preset is 15 minutes, so the series is submitted
 * through the API; what the picker sends is covered by the editor's component test.
 */

const SUBMITTER_PASSWORD = 'Submitter-Pwd!123';

test.describe.configure({ timeout: 120_000 });

test.describe.serial('recurring API requests (#981)', () => {
  let adminToken = '';
  let submitterToken = '';
  let connector: CreatedApiConnector | null = null;

  test.beforeAll(async ({ request }) => {
    adminToken = await loginViaApi(request, ADMIN_EMAIL, ADMIN_PASSWORD);
    connector = await createApiConnectorViaApi(request, adminToken, {
      name: `Recurring API ${Date.now()}`,
      baseUrl: 'http://mock-ai:8080',
      aiAnalysisEnabled: false,
      requireReviewReads: true,
    });

    const email = `rec-api-${randomUUID()}@e2e.local`;
    await inviteUserViaApi(request, adminToken, email, '981 Submitter', 'ANALYST');
    const invite = await waitForInviteToken(request, email);
    await acceptInvitationViaApi(request, invite, SUBMITTER_PASSWORD, '981 Submitter');
    submitterToken = await loginViaApi(request, email, SUBMITTER_PASSWORD);
    const submitterId = await getCurrentUserIdViaApi(request, submitterToken);
    await grantApiConnectorPermissionViaApi(request, adminToken, connector.id, submitterId, {
      canRead: true,
    });
  });

  test.afterAll(async ({ request }) => {
    if (connector) await deleteApiConnectorViaApi(request, adminToken, connector.id);
  });

  test('a reviewer sees the recurrence, approves once, watches the runs and stops the series', async ({
    page,
    request,
  }) => {
    if (!connector) throw new Error('connector not created in beforeAll');
    const series = await submitApiRequestViaApi(request, submitterToken, {
      connectorId: connector.id,
      verb: 'GET',
      requestPath: '/recurring/ping',
      recurrence: { rule: 'PT2S', until: new Date(Date.now() + 600_000).toISOString() },
    });
    await waitForApiRequestStatus(request, adminToken, series.id, 'PENDING_REVIEW');

    await login(page);
    await page.goto('/reviews?tab=api');
    // The queue is shared by every spec and paged on the server, and its search box only narrows
    // the page on screen.
    const row = page.locator('.ant-table-row', { hasText: connector.name });
    await findRowAcrossPages(page, row);
    await expect(row.getByText('Recurring', { exact: true })).toBeVisible();
    await row.getByRole('button', { name: 'Approve' }).click();
    const decision = page.getByRole('dialog');
    await expect(decision.getByText(/Approving it approves every run/)).toBeVisible();
    await decision.getByRole('button', { name: 'OK' }).click();

    await waitForExecutedApiOccurrences(request, adminToken, series.id, 2);

    await page.goto(`/api-requests/${series.id}`);
    const banner = page.getByTestId('recurrence-banner');
    await expect(banner).toContainText('Recurring series active');
    await expect(page.getByRole('button', { name: 'Execute' })).toHaveCount(0);
    const runs = page.getByTestId('api-occurrences-card').locator('tr.ant-table-row');
    await expect(runs.filter({ hasText: 'Executed' }).first()).toBeVisible();

    await runs.filter({ hasText: 'Executed' }).first().getByRole('link').click();
    await page.getByTestId('occurrence-banner').getByRole('link', { name: 'View series' }).click();
    await page.waitForURL(`**/api-requests/${series.id}`);

    await page.getByRole('button', { name: 'Cancel series' }).click();
    await page
      .getByRole('dialog')
      .filter({ hasText: 'Cancel this recurring series?' })
      .getByRole('button', { name: 'Cancel series' })
      .click();
    await expect(banner).toContainText('Recurring series cancelled', { timeout: 15_000 });

    const cancelled = await getApiRequestViaApi(request, adminToken, series.id);
    expect(cancelled.status).toBe('CANCELLED');
    expect(cancelled.recurrence_next_run_at ?? null).toBeNull();
  });
});
