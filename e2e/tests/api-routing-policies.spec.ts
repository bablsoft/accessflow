import { randomUUID } from 'node:crypto';
import { expect, test } from '@playwright/test';
import type { APIRequestContext, Locator, Page } from '@playwright/test';
import {
  acceptInvitationViaApi,
  inviteUserViaApi,
  loginViaApi,
  waitForInviteToken,
} from '../helpers/datasources';
import {
  createApiConnectorViaApi,
  createApiRoutingPolicyViaApi,
  deleteApiConnectorViaApi,
  deleteApiRoutingPolicyViaApi,
  executeApiRequestViaApi,
  getCurrentUserIdViaApi,
  grantApiConnectorPermissionViaApi,
  listApiRoutingPoliciesViaApi,
  submitApiRequestViaApi,
  waitForApiRequestStatus,
  type CreatedApiConnector,
} from '../helpers/apiConnectors';
import { login } from '../helpers/login';
import { activeTabPanel } from '../helpers/ui';

const ADMIN_EMAIL = 'e2e@accessflow.test';
const ADMIN_PASSWORD = 'E2ePassword!123';
const SUBMITTER_PASSWORD = 'Submitter-Pwd!123';

// Provisioning the submitter (invite → Mailcrab → accept) takes a few seconds, and most tests
// wait on a real submit → route → status round trip.
test.describe.configure({ timeout: 120_000 });

/**
 * API routing policies (#1330) end to end.
 *
 * ApiConnectorRoutingPoliciesTab.test.tsx mocks `@/api/apiRoutingPolicies`, so it proves the
 * payload the modal builds and nothing past it. Only a live stack shows that the payload is
 * accepted, that the simulator and the live pipeline agree on it, and that a budget condition
 * turns a connector's spent monthly budget into a hard stop (#970, sharp edge 4).
 *
 * Every policy here is scoped to the spec's own connector: an organization-wide one would route
 * the API calls of every spec running beside this one.
 */
test.describe.serial('api routing policies (#1330)', () => {
  const suffix = randomUUID().slice(0, 8);
  const policyName = `e2e-api-routing-${suffix}`;
  const budgetPolicyName = `e2e-api-budget-stop-${suffix}`;

  let adminToken = '';
  let submitterEmail = '';
  let submitterToken = '';
  let connector: CreatedApiConnector | null = null;

  /** Submits a read as the submitter and returns the request id. */
  async function submitRead(request: APIRequestContext, justification: string): Promise<string> {
    const submitted = await submitApiRequestViaApi(request, submitterToken, {
      connectorId: connector!.id,
      verb: 'GET',
      requestPath: '/actuator/health',
      justification,
    });
    return submitted.id;
  }

  /** Opens the connector settings page straight on a tab and returns its panel. */
  async function openTab(page: Page, tab: string): Promise<Locator> {
    await login(page, ADMIN_EMAIL, ADMIN_PASSWORD);
    // ?tab= drives the tab strip directly — the tab strip overflows a 1280px viewport.
    await page.goto(`/api-connectors/${connector!.id}/settings?tab=${tab}`);
    return activeTabPanel(page);
  }

  /** Picks an option out of the one open AntD Select dropdown. */
  async function pickOption(page: Page, label: string): Promise<void> {
    await page
      .locator('.ant-select-dropdown:not(.ant-select-dropdown-hidden)')
      .getByTitle(label, { exact: true })
      .click();
  }

  test.beforeAll(async ({ request }) => {
    adminToken = await loginViaApi(request, ADMIN_EMAIL, ADMIN_PASSWORD);
    // No AI config and require_review_reads=false (the default): without a routing policy a GET
    // lands APPROVED, so any other outcome below is the policy's doing.
    connector = await createApiConnectorViaApi(request, adminToken, {
      name: `E2E Routing 1330 ${suffix}`,
      aiAnalysisEnabled: false,
    });

    submitterEmail = `af1330-submitter-${randomUUID()}@e2e.local`;
    await inviteUserViaApi(request, adminToken, submitterEmail, 'AF-1330 Submitter', 'ANALYST');
    const token = await waitForInviteToken(request, submitterEmail);
    await acceptInvitationViaApi(request, token, SUBMITTER_PASSWORD, 'AF-1330 Submitter');
    submitterToken = await loginViaApi(request, submitterEmail, SUBMITTER_PASSWORD);
    const submitterId = await getCurrentUserIdViaApi(request, submitterToken);
    await grantApiConnectorPermissionViaApi(request, adminToken, connector.id, submitterId, {
      canRead: true,
    });
  });

  test.afterAll(async ({ request }) => {
    if (!connector) return;
    for (const policy of await listApiRoutingPoliciesViaApi(request, adminToken, connector.id)) {
      if (policy.connector_id === connector.id) {
        await deleteApiRoutingPolicyViaApi(request, adminToken, policy.id);
      }
    }
    await deleteApiConnectorViaApi(request, adminToken, connector.id);
  });

  test('an auto-reject policy created on the tab rejects the next call', async ({ page, request }) => {
    const panel = await openTab(page, 'routing');
    // Not the empty state: an organization-wide policy left by another spec would also be listed.
    await expect(panel.locator('.ant-table-row', { hasText: policyName })).toHaveCount(0);

    await panel.getByRole('button', { name: 'Add policy' }).first().click();
    const dialog = page.getByRole('dialog');
    await dialog.locator('#api_routing_policy_name').fill(policyName);
    await dialog.locator('#api_routing_policy_action').click();
    await pickOption(page, 'Auto-reject');
    // An auto action carries no approval count.
    await expect(dialog.locator('#api_routing_policy_required_approvals')).toHaveCount(0);
    await dialog.locator('#api_routing_policy_call_kind').click();
    await pickOption(page, 'Read calls');
    await dialog.getByRole('button', { name: 'Create policy' }).click();
    await expect(page.locator('.ant-message').getByText('Policy created')).toBeVisible();

    const row = panel.locator('.ant-table-row', { hasText: policyName });
    await expect(row).toBeVisible();
    await expect(row.getByText('Auto-reject')).toBeVisible();
    await expect(row.getByText('read calls')).toBeVisible();
    // Scoped to this connector, so it carries no Global tag.
    await expect(row.getByText('Global')).toHaveCount(0);

    const rejected = await submitRead(request, 'AF-1330 rejected by policy');
    await waitForApiRequestStatus(request, adminToken, rejected, 'REJECTED');
  });

  test('the Simulate tab names the same policy as the one that decides', async ({ page }) => {
    const panel = await openTab(page, 'routing');
    await expect(panel.locator('.ant-table-row', { hasText: policyName })).toBeVisible();
    await panel.getByRole('button', { name: 'Check a policy on the Simulate tab' }).click();
    await expect(page).toHaveURL(/tab=simulate/);

    const simulate = activeTabPanel(page);
    const user = simulate.getByLabel('Simulated user');
    await user.click();
    await user.fill(submitterEmail);
    await page.locator('.ant-select-item-option:visible').filter({ hasText: submitterEmail }).first().click();
    await simulate.getByLabel('Verb').fill('GET');

    const traced = page.waitForResponse(
      (r) => r.request().method() === 'POST' && r.url().endsWith('/api/v1/admin/api-call-simulations'),
      { timeout: 15_000 },
    );
    await simulate.getByRole('button', { name: 'Simulate' }).click();
    expect((await traced).status()).toBe(200);

    await expect(simulate.getByTestId('decision-trace-status')).toHaveText('Rejected');
    const routing = simulate.getByTestId('trace-step-ROUTING_POLICIES');
    const row = routing.getByRole('row').filter({ hasText: policyName });
    await expect(row).toBeVisible();
    // Matched and decisive both render "Yes".
    await expect(row.getByText('Yes')).toHaveCount(2);
  });

  test('editing the policy to require approvals sends the next call to review', async ({
    page,
    request,
  }) => {
    const panel = await openTab(page, 'routing');
    const row = panel.locator('.ant-table-row', { hasText: policyName });
    await row.getByRole('button', { name: 'Edit' }).click();

    const dialog = page.getByRole('dialog');
    // Prefill comes from the real wire payload, which the mocked unit test never sees.
    await expect(dialog.locator('#api_routing_policy_name')).toHaveValue(policyName);
    await expect(dialog.locator('#api_routing_policy_scoped')).toHaveAttribute('aria-checked', 'true');
    await dialog.locator('#api_routing_policy_action').click();
    await pickOption(page, 'Require approvals');
    await dialog.locator('#api_routing_policy_required_approvals').fill('1');
    await dialog.getByRole('button', { name: 'Save policy' }).click();
    await expect(page.locator('.ant-message').getByText('Policy updated')).toBeVisible();
    await expect(row.getByText('Require approvals')).toBeVisible();
    await expect(row.getByText('×1')).toBeVisible();

    // Reads on this connector need no review, so only the policy can have held this one.
    const held = await submitRead(request, 'AF-1330 held for review by policy');
    await waitForApiRequestStatus(request, adminToken, held, 'PENDING_REVIEW');
  });

  test('deleting the policy on the tab lets calls through again', async ({ page, request }) => {
    const panel = await openTab(page, 'routing');
    const row = panel.locator('.ant-table-row', { hasText: policyName });
    await row.getByRole('button', { name: 'Delete' }).click();
    await page
      .locator('.ant-popover:not(.ant-popover-hidden)')
      .getByRole('button', { name: 'Delete' })
      .click();
    await expect(page.locator('.ant-message').getByText('Policy deleted')).toBeVisible();
    await expect(row).toHaveCount(0);

    const policies = await listApiRoutingPoliciesViaApi(request, adminToken, connector!.id);
    expect(policies.filter((p) => p.connector_id === connector!.id)).toHaveLength(0);

    const approved = await submitRead(request, 'AF-1330 approved with no policy');
    await waitForApiRequestStatus(request, adminToken, approved, 'APPROVED');
  });

  test('a budget policy turns a spent monthly budget into a hard stop', async ({ page, request }) => {
    // One priced call uses the whole budget.
    const limits = await openTab(page, 'limits');
    await limits.getByLabel('Cost per call (units)').fill('1');
    await limits.getByLabel('Monthly budget (units)').fill('1');
    await limits.getByRole('button', { name: 'Save limits' }).click();
    await expect(page.locator('.ant-message').getByText('Limits saved')).toBeVisible();

    await createApiRoutingPolicyViaApi(request, adminToken, {
      connectorId: connector!.id,
      name: budgetPolicyName,
      action: 'AUTO_REJECT',
      conditions: { budget_exhausted: true },
    });

    // Under budget: the policy does not match, the call is approved and runs.
    const first = await submitRead(request, 'AF-1330 call inside the budget');
    await waitForApiRequestStatus(request, adminToken, first, 'APPROVED');
    expect(await executeApiRequestViaApi(request, submitterToken, first)).toBe('EXECUTED');

    // The executed call spent the budget, so the next submission is rejected at routing.
    const second = await submitRead(request, 'AF-1330 call past the budget');
    await waitForApiRequestStatus(request, adminToken, second, 'REJECTED');

    await page.goto(`/api-connectors/${connector!.id}/settings?tab=routing`);
    const row = activeTabPanel(page).locator('.ant-table-row', { hasText: budgetPolicyName });
    await expect(row.getByText('budget used up')).toBeVisible();
  });
});
