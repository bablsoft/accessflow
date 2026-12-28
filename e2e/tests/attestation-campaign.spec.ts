// AF-384 — access recertification / attestation campaigns end-to-end.
//
// NOTE (repo memory: e2e port 5173 collision): the main e2e stack binds the
// frontend on host port 5173, which collides with a locally running dev app.
// Free the port (or set E2E_BASE_URL / E2E_API_BASE) before running locally.
import { randomUUID } from 'node:crypto';
import { expect, test } from '@playwright/test';
import {
  acceptInvitationViaApi,
  createAttestationCampaignViaApi,
  createPostgresDatasource,
  deleteDatasource,
  exportAttestationEvidenceCsvViaApi,
  findUserByEmailViaApi,
  grantPermissionViaApi,
  inviteUserViaApi,
  listAttestationItemsViaApi,
  listPermissionsViaApi,
  loginViaApi,
  openAttestationCampaignViaApi,
  waitForInviteToken,
  type CreatedAttestationCampaign,
  type CreatedDatasource,
} from '../helpers/datasources';
import { login } from '../helpers/login';
import {
  createApiConnectorViaApi,
  deleteApiConnectorViaApi,
  grantApiConnectorPermissionViaApi,
  listApiConnectorPermissionsViaApi,
  uploadApiSchemaViaApi,
  type CreatedApiConnector,
} from '../helpers/apiConnectors';

const ADMIN_EMAIL = 'e2e@accessflow.test';
const ADMIN_PASSWORD = 'E2ePassword!123';
const ANALYST_PASSWORD = 'Analyst-Pwd!123';

// Two-user setup + UI table interactions; give the suite a generous budget.
test.describe.configure({ timeout: 90_000 });

test.describe.serial('attestation campaigns (AF-384)', () => {
  let adminToken = '';
  let datasource: CreatedDatasource | null = null;
  let campaign: CreatedAttestationCampaign | null = null;
  let keepEmail = '';
  let revokeEmail = '';
  let revokeUserId = '';

  test.beforeAll(async ({ request }) => {
    adminToken = await loginViaApi(request, ADMIN_EMAIL, ADMIN_PASSWORD);

    datasource = await createPostgresDatasource(request, adminToken, {
      name: `Postgres E2E AF384 ${Date.now()}`,
    });

    // Two ANALYST subjects, each granted read access to the datasource.
    keepEmail = `af384-keep-${randomUUID()}@e2e.local`;
    revokeEmail = `af384-revoke-${randomUUID()}@e2e.local`;

    for (const [email, display] of [
      [keepEmail, 'AF-384 Keep'],
      [revokeEmail, 'AF-384 Revoke'],
    ]) {
      await inviteUserViaApi(request, adminToken, email, display, 'ANALYST');
      const token = await waitForInviteToken(request, email);
      await acceptInvitationViaApi(request, token, ANALYST_PASSWORD, display);
    }

    const keepUser = await findUserByEmailViaApi(request, adminToken, keepEmail);
    const revokeUser = await findUserByEmailViaApi(request, adminToken, revokeEmail);
    revokeUserId = revokeUser.id;

    // #1084: 5000 rows configured on a datasource capped at 1000 (the default) — the evidence
    // must record that 1000 is what applies.
    await grantPermissionViaApi(request, adminToken, datasource.id, keepUser.id, {
      canRead: true,
      rowLimitOverride: 5000,
    });
    await grantPermissionViaApi(request, adminToken, datasource.id, revokeUser.id, {
      canRead: true,
    });

    // Create a DATASOURCE-scoped campaign and open it (snapshots the two grants).
    campaign = await createAttestationCampaignViaApi(request, adminToken, {
      name: `AF-384 Campaign ${Date.now()}`,
      scope: 'DATASOURCE',
      datasourceId: datasource.id,
      pendingDefault: 'KEEP',
    });
    await openAttestationCampaignViaApi(request, adminToken, campaign.id);
  });

  test.afterAll(async ({ request }) => {
    if (datasource) {
      await deleteDatasource(request, adminToken, datasource.id);
    }
  });

  test('admin reviewer certifies one item and revokes another via the UI', async ({
    browser,
    request,
  }) => {
    if (!campaign || !datasource) throw new Error('setup did not complete');

    const items = await listAttestationItemsViaApi(request, adminToken, campaign.id);
    expect(items.length).toBeGreaterThanOrEqual(2);
    const keepItem = items.find((i) => i.subject_user_email === keepEmail);
    const revokeItem = items.find((i) => i.subject_user_email === revokeEmail);
    expect(keepItem).toBeTruthy();
    expect(revokeItem).toBeTruthy();
    expect(keepItem?.row_limit_override).toBe(5000);
    expect(keepItem?.effective_row_limit).toBe(1000);
    expect(keepItem?.row_limit_source).toBe('datasource_cap');

    const ctx = await browser.newContext();
    try {
      const page = await ctx.newPage();
      // The bootstrap admin is also a valid attestation reviewer (hasAnyRole
      // REVIEWER/ADMIN), and is not the subject of either item, so the
      // self-subject guard does not apply.
      await login(page, ADMIN_EMAIL, ADMIN_PASSWORD);
      await page.goto('/reviews/attestations');

      // Both subjects render as rows.
      await expect(page.getByText(keepEmail, { exact: true })).toBeVisible({ timeout: 15_000 });
      await expect(page.getByText(revokeEmail, { exact: true })).toBeVisible();

      // #1084: the keep row shows the configured limit next to the one that applies.
      await expect(
        page
          .getByRole('row', { name: new RegExp(keepEmail) })
          .getByText('Configured 5000 · applies 1000 (datasource cap)'),
      ).toBeVisible();

      // Certify the keep row. Scope to its table row so we hit the right button.
      const keepRow = page.getByRole('row', { name: new RegExp(keepEmail) });
      await keepRow.getByRole('button', { name: 'Certify' }).click();
      await expect(page.getByText('Access certified')).toBeVisible({ timeout: 10_000 });

      // Revoke the revoke row — opens the modal which requires a comment.
      const revokeRow = page.getByRole('row', { name: new RegExp(revokeEmail) });
      await revokeRow.getByRole('button', { name: 'Revoke' }).click();

      const modal = page.getByRole('dialog');
      await expect(modal.getByText('Revoke access')).toBeVisible({ timeout: 5_000 });
      const confirm = modal.getByRole('button', { name: /^Revoke$/ });
      await expect(confirm).toBeDisabled();
      await modal
        .getByPlaceholder(/Reason for revoking this access/)
        .fill('no longer needs prod access');
      await expect(confirm).toBeEnabled();
      await confirm.click();

      await expect(page.getByText('Access revoked')).toBeVisible({ timeout: 10_000 });
    } finally {
      await ctx.close();
    }

    // Backend assertion: the revoked subject's grant is gone; the certified
    // subject's grant remains. Use the request fixture (cross-origin safe).
    await expect
      .poll(
        async () => {
          const perms = await listPermissionsViaApi(request, adminToken, datasource!.id);
          return perms.some((p) => p.user_id === revokeUserId);
        },
        { timeout: 10_000 },
      )
      .toBe(false);

    const perms = await listPermissionsViaApi(request, adminToken, datasource.id);
    expect(perms.some((p) => p.user_email === keepEmail)).toBe(true);
  });

  test('evidence export returns a CSV containing both subject emails', async ({ request }) => {
    if (!campaign) throw new Error('setup did not complete');

    const { contentType, body } = await exportAttestationEvidenceCsvViaApi(
      request,
      adminToken,
      campaign.id,
    );
    expect(contentType).toContain('text/csv');
    expect(body).toContain(keepEmail);
    expect(body).toContain(revokeEmail);
    expect(body).toContain('row_limit_override,effective_row_limit,row_limit_source');
    expect(body).toContain('5000,1000,datasource_cap');
  });
});

// #1328 — API connector grants are attestable, and an item whose grant still names an operation the
// governed catalog no longer has carries a "removed operations" badge.
test.describe.serial('connector attestation campaigns (#1328)', () => {
  const OPENAPI_DOC = JSON.stringify({
    openapi: '3.0.0',
    info: { title: 'Billing', version: '1.0.0' },
    paths: {
      '/invoices': {
        get: {
          operationId: 'listInvoices',
          responses: { '200': { description: 'ok' } },
        },
      },
    },
  });

  let adminToken = '';
  let connector: CreatedApiConnector | null = null;
  let campaign: CreatedAttestationCampaign | null = null;
  let subjectEmail = '';
  let subjectId = '';

  test.beforeAll(async ({ request }) => {
    adminToken = await loginViaApi(request, ADMIN_EMAIL, ADMIN_PASSWORD);
    connector = await createApiConnectorViaApi(request, adminToken, {
      name: `AF-1328 Connector ${Date.now()}`,
      aiAnalysisEnabled: false,
    });
    await uploadApiSchemaViaApi(request, adminToken, connector.id, { rawContent: OPENAPI_DOC });

    subjectEmail = `af1328-subject-${randomUUID()}@e2e.local`;
    await inviteUserViaApi(request, adminToken, subjectEmail, 'AF-1328 Subject', 'ANALYST');
    const token = await waitForInviteToken(request, subjectEmail);
    await acceptInvitationViaApi(request, token, ANALYST_PASSWORD, 'AF-1328 Subject');
    subjectId = (await findUserByEmailViaApi(request, adminToken, subjectEmail)).id;

    // legacyExport is not in the uploaded catalog, so the grant can never call it.
    await grantApiConnectorPermissionViaApi(request, adminToken, connector.id, subjectId, {
      canRead: true,
      allowedOperations: ['listInvoices', 'legacyExport'],
    });

    campaign = await createAttestationCampaignViaApi(request, adminToken, {
      name: `AF-1328 Campaign ${Date.now()}`,
      scope: 'CONNECTOR',
      connectorId: connector.id,
      pendingDefault: 'KEEP',
    });
    await openAttestationCampaignViaApi(request, adminToken, campaign.id);
  });

  test.afterAll(async ({ request }) => {
    if (connector) await deleteApiConnectorViaApi(request, adminToken, connector.id);
  });

  test('snapshots the connector grant with its removed operation', async ({ request }) => {
    if (!campaign || !connector) throw new Error('setup did not complete');
    const items = await listAttestationItemsViaApi(request, adminToken, campaign.id);
    expect(items).toHaveLength(1);
    expect(items[0]?.connector_id).toBe(connector.id);
    expect(items[0]?.allowed_operations).toEqual(['listInvoices', 'legacyExport']);
    expect(items[0]?.removed_operations).toEqual(['legacyExport']);
  });

  test('admin reviewer sees the badge and revokes the connector grant via the UI', async ({
    browser,
    request,
  }) => {
    if (!connector) throw new Error('setup did not complete');
    const ctx = await browser.newContext();
    try {
      const page = await ctx.newPage();
      await login(page, ADMIN_EMAIL, ADMIN_PASSWORD);
      await page.goto('/reviews/attestations');

      const row = page.getByRole('row', { name: new RegExp(subjectEmail) });
      await expect(row).toBeVisible({ timeout: 15_000 });
      await expect(row.getByText(connector.name)).toBeVisible();
      await expect(row.getByTestId('attestation-removed-operations')).toHaveText(
        '1 removed operation',
      );

      await row.getByRole('button', { name: 'Revoke' }).click();
      const modal = page.getByRole('dialog');
      await expect(modal.getByText('Revoke access')).toBeVisible({ timeout: 5_000 });
      await modal
        .getByPlaceholder(/Reason for revoking this access/)
        .fill('grant names an operation the API removed');
      await modal.getByRole('button', { name: /^Revoke$/ }).click();
      await expect(page.getByText('Access revoked')).toBeVisible({ timeout: 10_000 });
    } finally {
      await ctx.close();
    }

    await expect
      .poll(
        async () => {
          const perms = await listApiConnectorPermissionsViaApi(request, adminToken, connector!.id);
          return perms.some((p) => p.user_id === subjectId);
        },
        { timeout: 10_000 },
      )
      .toBe(false);
  });

  test('evidence export carries the connector and removed-operation columns', async ({
    request,
  }) => {
    if (!campaign) throw new Error('setup did not complete');
    const { body } = await exportAttestationEvidenceCsvViaApi(request, adminToken, campaign.id);
    expect(body).toContain(
      'connector_name,can_override_variables,allowed_operations,removed_operations',
    );
    // The ';'-joined list is a quoted cell, so a reader that separates on ',' and ';' keeps it whole.
    expect(body).toContain('"listInvoices;legacyExport",legacyExport');
  });
});
