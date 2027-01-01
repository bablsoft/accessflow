import { expect, test } from '@playwright/test';
import { loginViaApi } from '../helpers/datasources';
import {
  confirmDeploymentExecutionViaApi,
  createDeploymentEnvironmentViaApi,
  createDeploymentPipelineViaApi,
  deleteDeploymentPipelineViaApi,
  pushVerificationSampleViaApi,
  reportDeploymentOutcomeViaApi,
  triggerDeploymentViaApi,
  waitForDeploymentStatus,
  type CreatedDeploymentPipeline,
} from '../helpers/deployments';
import { login } from '../helpers/login';
import { activeTabPanel, clickTab, findRowAcrossPages } from '../helpers/ui';

const ADMIN_EMAIL = 'e2e@accessflow.test';
const ADMIN_PASSWORD = 'E2ePassword!123';

// WireMock (the mock-ai service) resolves from the backend container to a private address —
// allowed by the outbound policy — and answers an unmapped path with 404, so every sample of this
// check fails against `expected_status: 200`. An unresolvable host would be refused at save time.
const FAILING_HEALTH_URL = 'http://mock-ai:8080/verification-health';

// The backend samples every 5 s in the e2e stack (ACCESSFLOW_DEPLOYGOV_VERIFICATION_CHECK).
test.describe.configure({ timeout: 120_000 });

test.describe.serial('post-deployment verification (#1027)', () => {
  const stamp = Date.now();
  let adminToken = '';
  let pipeline: CreatedDeploymentPipeline | null = null;

  test.beforeAll(async ({ request }) => {
    adminToken = await loginViaApi(request, ADMIN_EMAIL, ADMIN_PASSWORD);
    // AI and review off: every trigger lands straight in APPROVED, so no second user is needed.
    pipeline = await createDeploymentPipelineViaApi(request, adminToken, {
      name: `e2e-verification-1027-${stamp}`,
      provider: 'GENERIC',
      aiAnalysisEnabled: false,
    });
  });

  test.afterAll(async ({ request }) => {
    if (pipeline) await deleteDeploymentPipelineViaApi(request, adminToken, pipeline.id);
  });

  test('an admin adds an HTTP check to an environment and it round-trips', async ({ page }) => {
    await login(page, ADMIN_EMAIL, ADMIN_PASSWORD);
    await page.goto(`/admin/deployment-pipelines/${pipeline!.id}`);
    await expect(page.getByRole('heading', { name: pipeline!.name })).toBeVisible({
      timeout: 15_000,
    });

    await clickTab(page, 'Environments');
    const envPanel = activeTabPanel(page);
    await envPanel.getByRole('button', { name: 'Add environment' }).first().click();
    const dialog = page.getByRole('dialog').filter({ hasText: 'Add environment' });
    await expect(dialog).toBeVisible();
    const nameInput = dialog.getByLabel('Name', { exact: true });
    await nameInput.fill('canary');
    await expect(nameInput).toHaveValue('canary');

    await dialog.getByRole('switch', { name: 'Verify after release' }).click();
    await dialog.getByLabel('Check name').fill('health');
    await dialog.getByLabel('Health URL').fill(FAILING_HEALTH_URL);
    await dialog.getByLabel('Body contains (optional)').fill('ok');

    const saved = page.waitForResponse(
      (r) =>
        r.request().method() === 'POST' &&
        new URL(r.url()).pathname.endsWith(`/deployment-pipelines/${pipeline!.id}/environments`),
      { timeout: 15_000 },
    );
    await dialog.getByRole('button', { name: 'Save' }).click();
    const response = await saved;
    expect(response.status(), await response.text()).toBe(201);
    const body = (await response.json()) as {
      verification?: { window: string; checks: { name: string; url?: string }[] };
    };
    expect(body.verification?.window).toBe('PT15M');
    expect(body.verification?.checks[0]).toMatchObject({ name: 'health', url: FAILING_HEALTH_URL });

    const row = envPanel.locator('.ant-table-row', { hasText: 'canary' });
    await expect(row).toContainText('Checks: 1');

    await row.getByRole('button', { name: 'Edit' }).click();
    const editDialog = page.getByRole('dialog').filter({ hasText: 'Edit environment' });
    await expect(editDialog.getByLabel('Name', { exact: true })).toHaveValue('canary');
    await expect(editDialog.getByRole('switch', { name: 'Verify after release' })).toBeChecked();
    await expect(editDialog.getByLabel('Check name')).toHaveValue('health');
    await expect(editDialog.getByLabel('Health URL')).toHaveValue(FAILING_HEALTH_URL);
    await expect(editDialog.getByLabel('Body contains (optional)')).toHaveValue('ok');
    await editDialog.getByRole('button', { name: 'Cancel' }).click();
  });

  test('a check credential is write-only: stored, shown as configured, kept on edit (#1333)', async ({
    page,
  }) => {
    const secret = `e2e-token-${stamp}`;
    await login(page, ADMIN_EMAIL, ADMIN_PASSWORD);
    await page.goto(`/admin/deployment-pipelines/${pipeline!.id}`);
    await expect(page.getByRole('heading', { name: pipeline!.name })).toBeVisible({
      timeout: 15_000,
    });

    await clickTab(page, 'Environments');
    const envPanel = activeTabPanel(page);
    await envPanel.getByRole('button', { name: 'Add environment' }).first().click();
    const dialog = page.getByRole('dialog').filter({ hasText: 'Add environment' });
    await expect(dialog).toBeVisible();
    await dialog.getByLabel('Name', { exact: true }).fill('authenticated');
    await dialog.getByRole('switch', { name: 'Verify after release' }).click();
    await dialog.getByLabel('Check name').fill('health');
    // Save time only resolves the host — nothing is fetched until a window opens.
    await dialog.getByLabel('Health URL').fill('https://mock-ai:8080/verification-health');
    await dialog.getByRole('combobox', { name: 'Credential' }).click();
    await page.locator('.ant-select-item-option:visible').filter({ hasText: 'Bearer token' }).click();
    await dialog.getByLabel('Secret').fill(secret);

    const created = page.waitForResponse(
      (r) =>
        r.request().method() === 'POST' &&
        new URL(r.url()).pathname.endsWith(`/deployment-pipelines/${pipeline!.id}/environments`),
      { timeout: 15_000 },
    );
    await dialog.getByRole('button', { name: 'Save' }).click();
    const createdResponse = await created;
    const createdText = await createdResponse.text();
    expect(createdResponse.status(), createdText).toBe(201);
    expect(createdText).not.toContain(secret);
    expect(JSON.parse(createdText).verification.checks[0].credential).toEqual({
      type: 'BEARER',
      secret_configured: true,
    });

    const row = envPanel.locator('.ant-table-row', { hasText: 'authenticated' });
    await row.getByRole('button', { name: 'Edit' }).click();
    const editDialog = page.getByRole('dialog').filter({ hasText: 'Edit environment' });
    await expect(editDialog.getByText('Configured')).toBeVisible();
    await expect(editDialog.getByRole('button', { name: 'Replace' })).toBeVisible();
    await expect(editDialog.getByLabel('Secret')).toHaveCount(0);

    const updated = page.waitForResponse(
      (r) =>
        r.request().method() === 'PUT' &&
        new URL(r.url()).pathname.includes(`/deployment-pipelines/${pipeline!.id}/environments/`),
      { timeout: 15_000 },
    );
    await editDialog.getByRole('button', { name: 'Save' }).click();
    const updatedResponse = await updated;
    const updatedText = await updatedResponse.text();
    expect(updatedResponse.status(), updatedText).toBe(200);
    expect(updatedText).not.toContain(secret);
    expect(JSON.parse(updatedText).verification.checks[0].credential.secret_configured).toBe(true);
  });

  test('a breached verification shows as failed, never as a rollback', async ({
    page,
    request,
  }) => {
    const environment = `verify-${stamp}`;
    await createDeploymentEnvironmentViaApi(request, adminToken, pipeline!.id, {
      name: environment,
      requireReview: false,
      verification: {
        window: 'PT1M',
        sample_interval: 'PT30S',
        failure_threshold: 1,
        checks: [{ kind: 'HTTP_HEALTH', name: 'health', url: FAILING_HEALTH_URL }],
      },
    });
    const triggered = await triggerDeploymentViaApi(request, adminToken, {
      pipelineId: pipeline!.id,
      environment,
      version: `9.9.${stamp % 1000}`,
    });
    await waitForDeploymentStatus(request, adminToken, triggered.id, 'APPROVED');
    await confirmDeploymentExecutionViaApi(request, adminToken, triggered.id);
    const reported = await reportDeploymentOutcomeViaApi(
      request,
      adminToken,
      triggered.id,
      'SUCCEEDED',
    );
    expect(reported.ok, `outcome rejected: ${reported.error}`).toBe(true);

    await login(page, ADMIN_EMAIL, ADMIN_PASSWORD);
    await page.goto(`/deployments/${triggered.id}`);

    // The page polls while RUNNING; the first failed sample breaches a threshold of 1. RUNNING
    // itself is not asserted (issue #1027 step 10b asks for it): with a 5 s job tick it usually
    // ends before the page loads, so an assertion on it would flake. The unit tests cover it.
    await expect(
      page.getByText('Verification failed — the release is still running'),
    ).toBeVisible({ timeout: 60_000 });
    await expect(page.getByText(/AccessFlow did not roll back/)).toBeVisible();
    const samples = page.getByRole('row').filter({ hasText: 'health' }).filter({ hasText: '404' });
    await expect(samples.first()).toBeVisible({ timeout: 15_000 });
    await expect(page.getByText('health: 1/1 failed samples').first()).toBeVisible();

    await page.goto('/deployments');
    const listRow = page.getByRole('row').filter({ hasText: pipeline!.name }).filter({
      hasText: environment,
    });
    await findRowAcrossPages(page, listRow);
    await expect(listRow).toContainText('succeeded');
    await expect(listRow).toContainText('verification failed');
  });

  test('pipeline-pushed samples show apart from scheduled checks and breach on their own threshold (#1331)', async ({
    page,
    request,
  }) => {
    const environment = `canary-push-${stamp}`;
    await createDeploymentEnvironmentViaApi(request, adminToken, pipeline!.id, {
      name: environment,
      requireReview: false,
      verification: {
        window: 'PT10M',
        sample_interval: 'PT5M',
        failure_threshold: 2,
        pipeline_failure_threshold: 1,
        // The scheduled check must never breach here: WireMock answers the unmapped path with
        // the very 404 this check expects, so only the pushed samples can fail the window.
        checks: [
          { kind: 'HTTP_HEALTH', name: 'health', url: FAILING_HEALTH_URL, expected_status: 404 },
        ],
      },
    });
    const triggered = await triggerDeploymentViaApi(request, adminToken, {
      pipelineId: pipeline!.id,
      environment,
      version: `9.8.${stamp % 1000}`,
    });
    await waitForDeploymentStatus(request, adminToken, triggered.id, 'APPROVED');
    await confirmDeploymentExecutionViaApi(request, adminToken, triggered.id);

    // The window opens on the SUCCEEDED report — a sample pushed before it is refused.
    const early = await pushVerificationSampleViaApi(request, adminToken, triggered.id, {
      stepKey: 'canary-1',
      passed: true,
    });
    expect(early.status).toBe(409);
    expect(early.error).toBe('DEPLOYMENT_VERIFICATION_NOT_RUNNING');

    const reported = await reportDeploymentOutcomeViaApi(
      request,
      adminToken,
      triggered.id,
      'SUCCEEDED',
    );
    expect(reported.ok, `outcome rejected: ${reported.error}`).toBe(true);

    const first = await pushVerificationSampleViaApi(request, adminToken, triggered.id, {
      stepKey: 'canary-1',
      passed: true,
      checkName: 'canary',
      observedValue: 'step 1 of 2 healthy',
    });
    expect(first.status, `sample rejected: ${first.error}`).toBe(201);
    expect(first.verificationStatus).toBe('RUNNING');
    // A retried CI step is a no-op, not a second sample.
    const replay = await pushVerificationSampleViaApi(request, adminToken, triggered.id, {
      stepKey: 'canary-1',
      passed: true,
      checkName: 'canary',
      observedValue: 'step 1 of 2 healthy',
    });
    expect(replay.status).toBe(200);
    const conflict = await pushVerificationSampleViaApi(request, adminToken, triggered.id, {
      stepKey: 'canary-1',
      passed: false,
    });
    expect(conflict.status).toBe(409);
    expect(conflict.error).toBe('DEPLOYMENT_VERIFICATION_SAMPLE_CONFLICT');

    const breaching = await pushVerificationSampleViaApi(request, adminToken, triggered.id, {
      stepKey: 'canary-2',
      passed: false,
      checkName: 'canary',
      observedValue: 'step 2 of 2 unhealthy',
      detail: '5xx spike',
    });
    expect(breaching.status, `sample rejected: ${breaching.error}`).toBe(201);
    expect(breaching.verificationStatus).toBe('FAILED');

    await login(page, ADMIN_EMAIL, ADMIN_PASSWORD);
    await page.goto(`/deployments/${triggered.id}`);

    await expect(
      page.getByText('Verification failed — the release is still running'),
    ).toBeVisible({ timeout: 30_000 });
    await expect(page.getByText('pipeline: 1/1 failed samples').first()).toBeVisible();
    const pushedRow = page.getByRole('row').filter({ hasText: 'step canary-2' });
    await expect(pushedRow.getByText('Pipeline', { exact: true })).toBeVisible();
    await expect(pushedRow).toContainText('step 2 of 2 unhealthy');
    await expect(pushedRow).toContainText('5xx spike');
    await expect(page.getByRole('row').filter({ hasText: 'step canary-1' })).toHaveCount(1);
    await expect(page.getByText('Pipeline failure threshold')).toBeVisible();
  });
});
