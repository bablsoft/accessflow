// Screenshot capture script for AccessFlow website docs.
//
// Drives the running e2e stack (http://localhost:5173 frontend,
// http://localhost:8080 backend) and writes the website docs screenshots as
// lossless WebP into ../website/images/docs/ — every existing screen
// (re-captured against the current build) plus, most recently, the v2.4
// deployment-governance captures (AF-682): the deployment list and detail, the
// reviewer queue and its rollback worklist, the pipeline list, and the
// environments / freeze-windows / CI-setup settings tabs.
//
// Needs a fresh stack started with screenshots/docker-compose.screenshots.yml on top of the e2e
// file; the names below are fixed, so a second full seed on the same stack fails. The commands,
// and how to show a released version number, are in e2e/README.md → "Website screenshots".
//
// One-off, deliberately top-down. Not a Playwright test — it would not gain
// from parallelism, and the data seeding wants strict ordering.

import { chromium, request as pwRequest, type Page } from '@playwright/test';
import {
  apiBase,
  loginViaApi,
  listAiConfigsViaApi,
  createPostgresDatasource,
  createReviewPlanViaApi,
  submitQueryViaApi,
  waitForQueryStatus,
  inviteUserViaApi,
  createClassificationTagViaApi,
  approveQueryViaApi,
  waitForInviteToken,
  purgeMailcrab,
  createAttestationCampaignViaApi,
  openAttestationCampaignViaApi,
  createRetentionPolicyViaApi,
} from '../helpers/datasources';
import {
  createApiConnectorViaApi,
  submitApiRequestViaApi,
  waitForApiRequestStatus,
  executeApiRequestViaApi,
  waitForApiConnectorProbed,
} from '../helpers/apiConnectors';
import { ALL_GOVERNANCE_DOMAINS_ON, setGovernanceDomainsViaApi } from '../helpers/governanceDomains';
import {
  createDeploymentPipelineViaApi,
  createDeploymentEnvironmentViaApi,
  grantDeploymentPermissionViaApi,
  triggerDeploymentViaApi,
  waitForDeploymentStatus,
  approveDeploymentViaApi,
  confirmDeploymentExecutionViaApi,
  reportDeploymentOutcomeViaApi,
} from '../helpers/deployments';
import { dismissWelcomeViaApi } from '../helpers/preferences';
import { seedDashboard } from './dashboardSeed';
import { createShopDatabase, SHOP_DB } from './shopDatabase';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { mkdirSync } from 'node:fs';
import sharp from 'sharp';

const __filename = fileURLToPath(import.meta.url);
const __dirname = path.dirname(__filename);
const OUT_DIR = path.resolve(__dirname, '../../website/images/docs');
mkdirSync(OUT_DIR, { recursive: true });

const BASE = process.env.E2E_BASE_URL ?? 'http://localhost:5173';
const ADMIN_EMAIL = 'maya.chen@acme.example';
const ADMIN_PASSWORD = 'E2ePassword!123';
// The CI run number the seeded deployments start from.
const CI_RUN = 18_422_907_310;
const REVIEWER_EMAIL = 'priya.nair@acme.example';
const REVIEWER_NAME = 'Priya Nair';
const REVIEWER_PASSWORD = 'ReviewerPassword!123';

const VIEWPORT = { width: 1440, height: 900 };

// WireMock (the mock-ai service) is reachable from the backend container only. It serves the
// inventory schema, the GET /items call and its own /__admin/health — see
// fixtures/mock-ai/mappings/inventory-api.json.
const MOCK_BASE = 'http://mock-ai:8080';
// The same service under the name docker-compose.screenshots.yml gives it, for what is on screen.
const INVENTORY_BASE = 'http://inventory.acme.example:8080';

// #1022: the canary environment checks a release for two minutes after it ships. Both checks pass
// against WireMock, so the deployment page shows a PASSED verification with its samples.
const CANARY_VERIFICATION = {
  window: 'PT2M',
  sample_interval: 'PT30S',
  failure_threshold: 2,
  checks: [
    {
      kind: 'HTTP_HEALTH',
      name: 'health',
      url: `${INVENTORY_BASE}/__admin/health`,
      expected_status: 200,
      body_contains: 'healthy',
    },
    {
      kind: 'HTTP_HEALTH',
      name: 'inventory',
      url: `${INVENTORY_BASE}/items`,
      expected_status: 200,
      body_contains: 'SKU-1001',
    },
  ],
};

async function seedData() {
  console.log('[seed] starting API seeding');
  const api = await pwRequest.newContext();
  const adminToken = await loginViaApi(api, ADMIN_EMAIL, ADMIN_PASSWORD).catch((e: Error) => {
    throw new Error(
      `${e.message}\nIs the stack up with screenshots/docker-compose.screenshots.yml? See e2e/README.md → "Website screenshots".`,
    );
  });

  // 1. Find the mock AI config seeded by the bootstrap reconciler.
  const configs = await listAiConfigsViaApi(api, adminToken);
  const mockAi = configs.find((c) => c.name === 'OpenAI');
  if (!mockAi) throw new Error('Bootstrap AI config not found — start the stack with docker-compose.screenshots.yml');

  // The bootstrap row cannot reach the mock as seeded: it arrives without its API key (the compose
  // file's ..._API_KEY variable does not bind to the `apiKey` property), and the OpenAI client
  // posts to `<endpoint>/chat/completions` while the mock's mappings live under `/v1`. Either one
  // fails every analysis — queries would show no risk level and the dashboard no risk mix or
  // suggestions. The mock ignores the key's value; it only has to be present.
  {
    const res = await api.put(`${apiBase()}/api/v1/admin/ai-configs/${mockAi.id}`, {
      headers: { Authorization: `Bearer ${adminToken}` },
      data: { api_key: 'dummy-key-for-mock', endpoint: `${MOCK_BASE}/v1` },
    });
    if (!res.ok()) console.warn(`  [warn] mock AI config: ${res.status()} ${await res.text()}`);
  }

  createShopDatabase();

  // 2. Provision a reviewer (needed to approve admin's own queries — the
  //    workflow forbids self-approval).
  await purgeMailcrab(api).catch(() => {});
  await inviteUserViaApi(api, adminToken, REVIEWER_EMAIL, REVIEWER_NAME, 'REVIEWER');
  const reviewerToken = await waitForInviteToken(api, REVIEWER_EMAIL).then(async (token) => {
    // Not acceptInvitationViaApi: it sends the name in camelCase, which the API ignores, and the
    // reviewer would be shown as an email address.
    const res = await api.post(`${apiBase()}/api/v1/auth/invitations/${token}/accept`, {
      data: { password: REVIEWER_PASSWORD, display_name: REVIEWER_NAME },
    });
    if (!res.ok()) throw new Error(`Accept invitation failed: ${res.status()} ${await res.text()}`);
    return loginViaApi(api, REVIEWER_EMAIL, REVIEWER_PASSWORD);
  });
  // inviteUserViaApi returns the *invitation*; its id is not the user id that
  // group-membership and deployment-permission grants want. Resolve the real one
  // from the reviewer's own profile.
  const reviewerId = await api
    .get(`${apiBase()}/api/v1/me`, { headers: { Authorization: `Bearer ${reviewerToken}` } })
    .then(async (r) => {
      if (!r.ok()) throw new Error(`Resolve reviewer id failed: ${r.status()}`);
      return ((await r.json()) as { id: string }).id;
    });

  // More people, so the user list looks like a team.
  const analystIds: string[] = [];
  for (const [email, display_name, role] of [
    ['leo.martin@acme.example', 'Leo Martin', 'ANALYST'],
    ['nina.berg@acme.example', 'Nina Berg', 'ANALYST'],
  ]) {
    const res = await api.post(`${apiBase()}/api/v1/admin/users`, {
      headers: { Authorization: `Bearer ${adminToken}` },
      data: { email, display_name, role, password: REVIEWER_PASSWORD },
    });
    if (res.ok()) analystIds.push(((await res.json()) as { id: string }).id);
    else console.warn(`  [warn] create ${email}: ${res.status()} ${await res.text()}`);
  }

  // 3. Create a review plan with a REVIEWER-role approver so the seeded
  //    reviewer is eligible to approve queries.
  const plan = await createReviewPlanViaApi(api, adminToken, {
    name: 'Standard review',
    description: 'One reviewer approves each query',
    approvers: [{ role: 'REVIEWER', stage: 1 }],
    minApprovalsRequired: 1,
  });
  console.log(`[seed] review plan ${plan.id}`);

  // 4. Create datasource (the shop database from shopDatabase.ts).
  const ds = await createPostgresDatasource(api, adminToken, {
    ...SHOP_DB,
    name: 'Shop analytics',
    aiAnalysisEnabled: true,
    aiConfigId: mockAi.id,
    textToSqlEnabled: true,
    reviewPlanId: plan.id,
  });
  console.log(`[seed] datasource ${ds.id}`);

  // 4. Submit a mix of queries.
  const sqls = [
    'SELECT id, full_name, city FROM customers LIMIT 10',
    'SELECT * FROM orders ORDER BY created_at DESC LIMIT 20',
    'SELECT status, COUNT(*) FROM orders GROUP BY status',
    'SELECT method, status, COUNT(*) FROM payments GROUP BY method, status',
    'SELECT sku, name, stock FROM products ORDER BY stock LIMIT 25',
  ];
  const submitted: { id: string; status: string }[] = [];
  for (const sql of sqls) {
    const q = await submitQueryViaApi(api, adminToken, ds.id, sql);
    await waitForQueryStatus(api, adminToken, q.id, 'PENDING_REVIEW', 20_000);
    submitted.push(q);
  }
  console.log(`[seed] ${submitted.length} queries reached PENDING_REVIEW`);

  // 5. Approve the first two via the reviewer (gives queries-list a mix of
  //    statuses; leaves the rest in PENDING_REVIEW for the queue + bulk shot).
  for (let i = 0; i < 2; i++) {
    await approveQueryViaApi(api, reviewerToken, submitted[i].id, 'Looks good.');
  }
  console.log('[seed] 2 queries approved by reviewer');

  // 6. Schedule one query a couple of days out.
  const future = new Date(Date.now() + 2 * 86400_000).toISOString();
  await submitQueryViaApi(
    api,
    adminToken,
    ds.id,
    'SELECT city, COUNT(*) AS customers FROM customers GROUP BY city',
    'Weekly customer report',
    future,
  );
  console.log('[seed] scheduled query submitted');

  // 7. Seed user groups (AF-353) so /admin/groups renders a populated table,
  //    with the seeded reviewer as a member of the first group.
  const apiB = apiBase();
  const adminHeaders = { Authorization: `Bearer ${adminToken}` };
  const groupSpecs = [
    {
      name: 'Data Platform Reviewers',
      description: 'Reviewers for production analytics datasources',
    },
    {
      name: 'Analytics Team',
      description: 'Read-only analysts, synced from the IdP',
    },
  ];
  const groupIds: string[] = [];
  for (const g of groupSpecs) {
    const res = await api.post(`${apiB}/api/v1/admin/groups`, { headers: adminHeaders, data: g });
    if (res.ok()) groupIds.push(((await res.json()) as { id: string }).id);
    else console.warn(`  [warn] create group failed: ${res.status()} ${await res.text()}`);
  }
  if (groupIds[0]) {
    const res = await api.post(`${apiB}/api/v1/admin/groups/${groupIds[0]}/members`, {
      headers: adminHeaders,
      data: { user_id: reviewerId },
    });
    if (!res.ok()) console.warn(`  [warn] add group member failed: ${res.status()}`);
  }
  if (groupIds[1]) {
    for (const user_id of analystIds) {
      const res = await api.post(`${apiB}/api/v1/admin/groups/${groupIds[1]}/members`, {
        headers: adminHeaders,
        data: { user_id },
      });
      if (!res.ok()) console.warn(`  [warn] add group member failed: ${res.status()}`);
    }
  }
  console.log(`[seed] ${groupIds.length} groups`);

  // 7b. Two grants for the reviewer with different row-limit overrides — direct 5000, and 200
  //     through the first group — so the Effective access tab (#946) has a row cap to explain.
  const directGrant = await api.post(`${apiB}/api/v1/datasources/${ds.id}/permissions`, {
    headers: adminHeaders,
    data: {
      user_id: reviewerId,
      can_read: true,
      can_write: false,
      can_ddl: false,
      can_break_glass: false,
      row_limit_override: 5000,
    },
  });
  if (!directGrant.ok()) console.warn(`  [warn] reviewer grant failed: ${directGrant.status()}`);
  if (groupIds[0]) {
    const groupGrant = await api.post(`${apiB}/api/v1/datasources/${ds.id}/permissions/groups`, {
      headers: adminHeaders,
      data: {
        group_id: groupIds[0],
        can_read: true,
        can_write: false,
        can_ddl: false,
        can_break_glass: false,
        row_limit_override: 200,
        allowed_schemas: ['public'],
        expires_at: new Date(Date.now() + 7 * 86400_000).toISOString(),
      },
    });
    if (!groupGrant.ok()) console.warn(`  [warn] group grant failed: ${groupGrant.status()}`);
  }

  // 8. Seed query templates (AF-364) so the editor Templates drawer lists rows.
  const templateSpecs = [
    {
      name: 'Active customers (last 30 days)',
      body: 'SELECT customer_id, MAX(occurred_at) AS last_seen\nFROM login_events\nWHERE occurred_at > now() - :days * interval \'1 day\'\nGROUP BY customer_id\nORDER BY last_seen DESC',
      description: 'Customers who signed in recently',
      tags: ['customers', 'reporting'],
      visibility: 'TEAM',
      datasource_id: ds.id,
    },
    {
      name: 'Orders by status',
      body: 'SELECT status, COUNT(*) AS total\nFROM orders\nGROUP BY status\nORDER BY total DESC',
      description: 'Daily check for the operations team',
      tags: ['ops'],
      visibility: 'PRIVATE',
      datasource_id: ds.id,
    },
  ];
  let tmplCount = 0;
  for (const tpl of templateSpecs) {
    const res = await api.post(`${apiB}/api/v1/query-templates`, { headers: adminHeaders, data: tpl });
    if (res.ok()) tmplCount++;
    else console.warn(`  [warn] create template failed: ${res.status()} ${await res.text()}`);
  }
  console.log(`[seed] ${tmplCount} query templates`);

  // 9. Seed v1.3 entities so the new admin pages render populated.
  //    Routing policies (AF-379) — ordered auto-decision rules. Created last so
  //    they can't retroactively re-route the queries submitted above.
  const routingSpecs = [
    {
      name: 'Auto-approve safe reads',
      description: 'SELECT with a WHERE clause skips human review',
      datasource_id: ds.id,
      priority: 10,
      enabled: true,
      condition: {
        type: 'and',
        children: [
          { type: 'query_type', any_of: ['SELECT'] },
          { type: 'has_where', expected: true },
        ],
      },
      action: 'AUTO_APPROVE',
    },
    {
      name: 'Escalate high-risk writes',
      description: 'High / critical AI risk forces an extra approver',
      datasource_id: ds.id,
      priority: 20,
      enabled: true,
      condition: {
        type: 'and',
        children: [
          { type: 'query_type', any_of: ['INSERT', 'UPDATE', 'DELETE'] },
          { type: 'risk_level', any_of: ['HIGH', 'CRITICAL'] },
        ],
      },
      action: 'ESCALATE',
      required_approvals: 1,
    },
  ];
  let routingCount = 0;
  for (const rp of routingSpecs) {
    const res = await api.post(`${apiB}/api/v1/admin/routing-policies`, { headers: adminHeaders, data: rp });
    if (res.ok()) routingCount++;
    else console.warn(`  [warn] create routing policy failed: ${res.status()} ${await res.text()}`);
  }
  console.log(`[seed] ${routingCount} routing policies`);

  // Dynamic data masking policy (AF-381) on the datasource — emails masked,
  // revealed only to ADMIN.
  {
    const res = await api.post(`${apiB}/api/v1/datasources/${ds.id}/masking-policies`, {
      headers: adminHeaders,
      data: {
        column_ref: 'public.customers.email',
        strategy: 'EMAIL',
        reveal_to_roles: ['ADMIN'],
        enabled: true,
      },
    });
    if (res.ok()) console.log('[seed] masking policy');
    else console.warn(`  [warn] create masking policy failed: ${res.status()} ${await res.text()}`);
  }

  // Row-level security policy (AF-380) — people only see the customers they manage.
  {
    const res = await api.post(`${apiB}/api/v1/datasources/${ds.id}/row-security-policies`, {
      headers: adminHeaders,
      data: {
        table_name: 'public.customers',
        column_name: 'account_manager',
        operator: 'EQUALS',
        value_type: 'VARIABLE',
        value_expression: ':user.email',
        applies_to_roles: [],
        applies_to_group_ids: [],
        applies_to_user_ids: [],
        enabled: true,
      },
    });
    if (res.ok()) console.log('[seed] row-security policy');
    else console.warn(`  [warn] create row-security policy failed: ${res.status()} ${await res.text()}`);
  }

  // JIT access request (AF-378) raised by the reviewer (a non-admin) so the
  // admin queue at /admin/access-requests shows a populated, pending row (the
  // requester can't self-approve, so it stays PENDING).
  {
    const res = await api.post(`${apiB}/api/v1/access-requests`, {
      headers: { Authorization: `Bearer ${reviewerToken}` },
      data: {
        datasource_id: ds.id,
        can_read: true,
        can_write: false,
        can_ddl: false,
        allowed_tables: ['public.orders', 'public.payments', 'public.shipments'],
        requested_duration: 'PT4H',
        justification: 'Temporary read access to analytics for incident triage',
      },
    });
    if (res.ok()) console.log('[seed] access request (pending)');
    else console.warn(`  [warn] create access request failed: ${res.status()} ${await res.text()}`);
  }

  // 10. v2.1 entities so the new pages render populated. Each is best-effort —
  //     a failed seed leaves the page on its empty state, never aborts capture.
  // API connector (AF-500) for /api-connectors.
  try {
    const conn = await createApiConnectorViaApi(api, adminToken, {
      name: 'Payments API (sandbox)',
      baseUrl: 'https://api.stripe.com',
    });
    console.log(`[seed] api connector ${conn.id}`);
  } catch (e) {
    console.warn(`  [warn] api connector: ${(e as Error).message}`);
  }

  // v2.9 (epics #890, #970): a connector whose schema is loaded from a URL that changes between
  // fetches — inventory-api.json serves v1 once, then v2 — so a refresh opens real drift findings.
  // A health interval and limits/price/budget make the health badge and the Limits & budget tab
  // render populated, and five executed calls fill the usage panel. Re-running the full seed
  // against the same stack needs `docker compose restart mock-ai` first, or v1 is never served.
  let apiConnectorId: string | null = null;
  try {
    const created = await api.post(`${apiB}/api/v1/api-connectors`, {
      headers: adminHeaders,
      data: {
        name: 'Inventory API',
        protocol: 'REST',
        base_url: INVENTORY_BASE,
        auth_method: 'NONE',
        ai_analysis_enabled: false,
        health_check_interval_minutes: 1,
        calls_per_minute: 60,
        calls_per_day: 5000,
        per_user_share_percent: 25,
        cost_per_call_micros: 2_000_000,
        monthly_budget_micros: 50_000_000,
      },
    });
    if (!created.ok()) throw new Error(`create: ${created.status()} ${await created.text()}`);
    const connId = ((await created.json()) as { id: string }).id;

    const schema = await api.post(`${apiB}/api/v1/api-connectors/${connId}/schemas`, {
      headers: adminHeaders,
      data: {
        schema_type: 'OPENAPI',
        source_url: `${INVENTORY_BASE}/specs/inventory.json`,
        refresh_interval_minutes: 60,
      },
    });
    if (!schema.ok()) throw new Error(`schema: ${schema.status()} ${await schema.text()}`);
    const schemaId = ((await schema.json()) as { id: string }).id;

    // A grant that names deleteItem, so the drift finding for its removal counts one grant.
    const grant = await api.post(`${apiB}/api/v1/api-connectors/${connId}/permissions`, {
      headers: adminHeaders,
      data: {
        user_id: reviewerId,
        can_read: true,
        can_write: true,
        can_break_glass: false,
        allowed_operations: ['listItems', 'getItem', 'deleteItem'],
      },
    });
    if (!grant.ok()) console.warn(`  [warn] inventory grant: ${grant.status()} ${await grant.text()}`);

    try {
      for (let i = 0; i < 5; i++) {
        const call = await submitApiRequestViaApi(api, reviewerToken, {
          connectorId: connId,
          verb: 'GET',
          requestPath: '/items',
          operationId: 'listItems',
          justification: 'Nightly stock reconciliation',
        });
        await waitForApiRequestStatus(api, reviewerToken, call.id, 'APPROVED', 20_000);
        await executeApiRequestViaApi(api, reviewerToken, call.id);
      }
      console.log('[seed] inventory API: 5 executed calls');
    } catch (e) {
      console.warn(`  [warn] inventory calls: ${(e as Error).message}`);
    }

    const refresh = await api.post(
      `${apiB}/api/v1/api-connectors/${connId}/schemas/${schemaId}/refresh`,
      { headers: adminHeaders },
    );
    console.log(`[seed] inventory API ${connId}, refresh ${refresh.status()} ${await refresh.text()}`);
    apiConnectorId = connId;
  } catch (e) {
    console.warn(`  [warn] inventory api connector: ${(e as Error).message}`);
  }

  // Retention policy (AF-499) for /admin/lifecycle/policies. Targets a real
  // table of the shop database.
  try {
    const rp = await createRetentionPolicyViaApi(api, adminToken, ds.id, {
      name: 'Delete old sign-in records',
      targetTable: 'login_events',
      timestampColumn: 'occurred_at',
      retentionWindow: 'P365D',
      action: 'HARD_DELETE',
    });
    console.log(`[seed] retention policy ${rp.id}`);
  } catch (e) {
    console.warn(`  [warn] retention policy: ${(e as Error).message}`);
  }

  // Attestation campaign (AF-384) — created + opened so /admin/attestation
  // lists a populated OPEN campaign row.
  try {
    const campaign = await createAttestationCampaignViaApi(api, adminToken, {
      name: 'Quarterly access review',
      scope: 'ORGANIZATION',
      pendingDefault: 'KEEP',
    });
    await openAttestationCampaignViaApi(api, adminToken, campaign.id).catch(() => {});
    console.log(`[seed] attestation campaign ${campaign.id}`);
  } catch (e) {
    console.warn(`  [warn] attestation campaign: ${(e as Error).message}`);
  }

  // 11. v2.4 deploygov entities (AF-682) so the deployment pages, the reviewer
  //     queue and the pipeline settings tabs all render populated. Best-effort,
  //     exactly like the v2.1 block above.
  //
  //     The pipeline deliberately carries NO review plan: eligibility then falls
  //     back to every REVIEWER/ADMIN holder, so the admin the capture runs as is
  //     an eligible approver and the review hub's Deployments tab is non-empty. The seeded
  //     reviewer submits the requests the admin reviews — the self-approval ban
  //     covers deployments too, so an admin-submitted request would never show
  //     up in the admin's own queue.
  const deploy: {
    pipelineId: string | null;
    requestId: string | null;
    verificationRequestId: string | null;
    linkedRequestId: string | null;
  } = {
    pipelineId: null,
    requestId: null,
    verificationRequestId: null,
    linkedRequestId: null,
  };
  try {
    const pipeline = await createDeploymentPipelineViaApi(api, adminToken, {
      name: 'Checkout service',
      provider: 'GITHUB_ACTIONS',
      repositoryUrl: 'https://github.com/acme/checkout-service',
    });
    deploy.pipelineId = pipeline.id;
    console.log(`[seed] deployment pipeline ${pipeline.id}`);

    // Tags (#741) are what the version matrix filters on, so seed them: the Environments and
    // Versions figures both show the column, and an empty one would illustrate nothing.
    for (const [name, tags] of [
      ['staging', ['staging', 'eu-west']],
      ['canary', ['prod', 'canary', 'eu-west']],
      ['production', ['prod', 'eu-west']],
    ] as const) {
      await createDeploymentEnvironmentViaApi(api, adminToken, pipeline.id, {
        name,
        tags: [...tags],
        requiredApprovals: 1,
        requireReview: true,
        // #990: show the change-ticket column with a value, and the detail page's ticket card.
        changeTicketRequired: name === 'production',
        // #1022: canary verifies each release after it ships.
        ...(name === 'canary' ? { verification: CANARY_VERIFICATION } : {}),
      });
    }

    // The reviewer is not an admin, so it needs an explicit can_trigger grant.
    await grantDeploymentPermissionViaApi(api, adminToken, pipeline.id, reviewerId, {
      canTrigger: true,
    });

    // Two pending requests — one is the detail shot, both populate the queue.
    const versions = ['v4.12.0', 'v4.11.3'];
    for (let i = 0; i < versions.length; i++) {
      const req = await triggerDeploymentViaApi(api, reviewerToken, {
        pipelineId: pipeline.id,
        environment: i === 0 ? 'production' : 'staging',
        version: versions[i],
        externalRunId: String(CI_RUN + i),
        commitSha: i === 0 ? '9f2c1ab4d7e83b5619ac0f2d4e7b81c3a5d69e07' : '3b7e5d1c9a24f80e6b1d3c5a7f9e2b4d6c8a0f13',
        justification:
          i === 0
            ? 'Release the checkout hotfix — payment retry timeout raised to 30s.'
            : 'Promote the nightly build to staging for QA sign-off.',
      });
      await waitForDeploymentStatus(api, reviewerToken, req.id, 'PENDING_REVIEW', 20_000).catch(
        () => {},
      );
      if (i === 0) deploy.requestId = req.id;
    }
    console.log(`[seed] 2 deployment requests pending review`);

    // A future one-off freeze window so the Freeze windows tab is populated.
    // Deliberately in the future: an active window would hold the gate and the
    // rollback chain below could never confirm execution.
    const freezeStart = new Date(Date.now() + 7 * 86400_000).toISOString();
    const freezeEnd = new Date(Date.now() + 9 * 86400_000).toISOString();
    const fw = await api.post(`${apiB}/api/v1/deployment-freeze-windows`, {
      headers: adminHeaders,
      data: {
        pipeline_id: pipeline.id,
        starts_at: freezeStart,
        ends_at: freezeEnd,
        behavior: 'HOLD',
        reason: 'Quarter-end change freeze',
        enabled: true,
      },
    });
    if (fw.ok()) console.log('[seed] deployment freeze window');
    else console.warn(`  [warn] freeze window failed: ${fw.status()} ${await fw.text()}`);

    // A rolled-back deployment so the review hub's Rollbacks tab (/reviews?tab=rollbacks) is populated:
    // reviewer triggers -> admin approves -> confirm execution -> report ROLLED_BACK.
    // Staging, not production: production requires a change ticket and no ticketing channel is
    // seeded, so its gate stays closed and confirm-execution would 409.
    const rolled = await triggerDeploymentViaApi(api, reviewerToken, {
      pipelineId: pipeline.id,
      environment: 'staging',
      version: 'v4.11.2',
      externalRunId: String(CI_RUN - 4),
      justification: 'Ship the search relevance rebuild.',
    });
    await waitForDeploymentStatus(api, reviewerToken, rolled.id, 'PENDING_REVIEW', 20_000).catch(
      () => {},
    );
    await approveDeploymentViaApi(api, adminToken, rolled.id, 'Approved for the release window.');
    await confirmDeploymentExecutionViaApi(api, reviewerToken, rolled.id);
    const outcome = await reportDeploymentOutcomeViaApi(api, reviewerToken, rolled.id, 'ROLLED_BACK', {
      detail: 'Error rate tripled within 4 minutes; rolled back to v4.11.1.',
    });
    if (outcome.ok) console.log('[seed] rolled-back deployment + follow-up review');
    else console.warn(`  [warn] rollback outcome failed: ${outcome.status} ${outcome.error}`);
  } catch (e) {
    console.warn(`  [warn] deploygov seed: ${(e as Error).message}`);
  }

  // #1022: a canary release that reports success, so its verification window opens and the
  // deployment page shows the Verification card filling with samples. The canary has no change
  // ticket and no active freeze window, so its gate opens once the admin approves.
  if (deploy.pipelineId) {
    try {
      const canary = await triggerDeploymentViaApi(api, reviewerToken, {
        pipelineId: deploy.pipelineId,
        environment: 'canary',
        version: 'v4.12.0',
        externalRunId: String(CI_RUN + 2),
        commitSha: '9f2c1ab4d7e83b5619ac0f2d4e7b81c3a5d69e07',
        justification: 'Canary the checkout hotfix before it reaches production.',
      });
      await waitForDeploymentStatus(api, reviewerToken, canary.id, 'PENDING_REVIEW', 20_000).catch(
        () => {},
      );
      await approveDeploymentViaApi(api, adminToken, canary.id, 'Approved for the canary pool.');
      await confirmDeploymentExecutionViaApi(api, reviewerToken, canary.id);
      const reported = await reportDeploymentOutcomeViaApi(api, reviewerToken, canary.id, 'SUCCEEDED', {
        detail: 'Rolled out to the canary pool.',
      });
      if (!reported.ok) throw new Error(`outcome ${reported.status} ${reported.error}`);
      deploy.verificationRequestId = canary.id;
      console.log(`[seed] canary deployment ${canary.id} verifying`);
    } catch (e) {
      console.warn(`  [warn] canary verification seed: ${(e as Error).message}`);
    }
  }

  // #1029 — a deployment that ships its migrations, for the Linked changes card. Its own pipeline,
  // so the environment's datasource binding never shows up in the checkout pipeline's figures. Its
  // rows do appear org-wide: the three migrations in the queries list (the pending one in the
  // reviewer's queue too), and the deployment and pipeline in the deployment lists.
  // The admin submits the queries and triggers the deployment (a link must be visible to the
  // triggering key); the reviewer approves two, so the card reads "2 of 3 ready". Never executed.
  try {
    const orders = await createDeploymentPipelineViaApi(api, adminToken, {
      name: 'Orders service',
      provider: 'GITHUB_ACTIONS',
      repositoryUrl: 'https://github.com/acme/orders-service',
    });
    await createDeploymentEnvironmentViaApi(api, adminToken, orders.id, {
      name: 'production',
      tags: ['prod', 'eu-west'],
      requiredApprovals: 1,
      requireReview: true,
      datasourceId: ds.id,
    });
    const migrations = [
      'ALTER TABLE orders ADD COLUMN retry_count INTEGER NOT NULL DEFAULT 0',
      'CREATE INDEX idx_orders_retry_count ON orders (retry_count)',
      "UPDATE orders SET retry_count = 1 WHERE status = 'PAYMENT_RETRY'",
    ];
    const linkedIds: string[] = [];
    for (const sql of migrations) {
      const q = await submitQueryViaApi(api, adminToken, ds.id, sql, 'Migration for orders v2.3.0');
      await waitForQueryStatus(api, adminToken, q.id, 'PENDING_REVIEW', 20_000);
      linkedIds.push(q.id);
    }
    for (const id of linkedIds.slice(0, 2)) {
      await approveQueryViaApi(api, reviewerToken, id, 'Migration reviewed.');
    }
    const linked = await triggerDeploymentViaApi(api, adminToken, {
      pipelineId: orders.id,
      environment: 'production',
      version: 'v2.3.0',
      externalRunId: String(CI_RUN + 3),
      commitSha: '5d8e2a17c4b93f06e1a7d2c58b4f90e3a6c17d24',
      justification: 'Payment retries: ship the retry counter with its migrations.',
      queryRequestIds: linkedIds,
    });
    await waitForDeploymentStatus(api, adminToken, linked.id, 'PENDING_REVIEW', 20_000).catch(
      () => {},
    );
    deploy.linkedRequestId = linked.id;
    console.log(`[seed] deployment ${linked.id} with ${linkedIds.length} linked queries`);
  } catch (e) {
    console.warn(`  [warn] linked-changes seed: ${(e as Error).message}`);
  }

  // The personalized dashboard: everything the admin's own home page shows.
  await seedDashboard({
    api,
    adminToken,
    reviewerToken,
    reviewerId,
    datasourceId: ds.id,
    mockAiConfigId: mockAi.id,
    inventoryConnectorId: apiConnectorId,
    deploymentPipelineId: deploy.pipelineId,
    ciRun: CI_RUN + 10,
  });

  // #926 — the stack's baseline is database-only, which hides the API and Deployments nav
  // sub-sections, the review-hub tabs and the dashboard widgets. The published screenshots must
  // show the full product, so switch both domains on (and keep both self-service surfaces on). Deliberately last: the connector and the
  // pipeline seeded above satisfy the two onboarding steps the domains add, so the admin
  // setup-progress banner stays hidden instead of appearing across every capture.
  try {
    await setGovernanceDomainsViaApi(api, adminToken, ALL_GOVERNANCE_DOMAINS_ON);
    console.log('[seed] governance domains: API + deployments on, self-service surfaces on');
  } catch (e) {
    console.warn(`  [warn] governance domains: ${(e as Error).message}`);
  }

  // Classified columns, so the compliance report has something to report on. Last: the report
  // reads the tags as they are now, and a tag raises the risk of every query after it.
  await createClassificationTagViaApi(api, adminToken, ds.id, {
    tableName: 'public.customers',
    columnName: 'email',
    classifications: ['PII'],
  });
  await createClassificationTagViaApi(api, adminToken, ds.id, {
    tableName: 'public.payments',
    classifications: ['FINANCIAL'],
  });

  // #1470 — the welcome card would push the dashboard down in every capture that shows it.
  // A release older than the card has no such endpoint.
  await dismissWelcomeViaApi(api, adminToken).catch((e: Error) => {
    console.warn(`  [warn] welcome card: ${e.message}`);
  });

  // Read notifications, so the bell does not show a "99+" badge in every capture. They are written
  // asynchronously; give the last ones a moment to arrive.
  await new Promise((r) => setTimeout(r, 5_000));
  for (const token of [adminToken, reviewerToken]) {
    const res = await api.post(`${apiB}/api/v1/notifications/read-all`, {
      headers: { Authorization: `Bearer ${token}` },
    });
    if (!res.ok()) console.warn(`  [warn] mark notifications read: ${res.status()}`);
  }

  await api.dispose();
  return {
    datasourceId: ds.id,
    deploymentPipelineId: deploy.pipelineId,
    deploymentRequestId: deploy.requestId,
    verificationRequestId: deploy.verificationRequestId,
    linkedRequestId: deploy.linkedRequestId,
    apiConnectorId,
  };
}

let currentTheme: 'light' | 'dark' = 'light';

async function setTheme(page: Page, theme: 'light' | 'dark') {
  currentTheme = theme;
  await page.evaluate((t) => {
    const k = 'af-preferences';
    const raw = localStorage.getItem(k);
    const stored = raw ? JSON.parse(raw) : { state: {}, version: 0 };
    stored.state = {
      ...(stored.state ?? {}),
      theme: t,
      // Collapse and skip the SetupProgress banner so it does not clutter
      // every screenshot.
      setupProgressCollapsed: true,
      setupProgressSkipped: [
        'review_plans',
        'datasources',
        'ai_provider',
        'api_connectors',
        'deployment_pipelines',
      ],
      // Keep the help chat drawer shut; the fixed launcher itself is hidden by
      // the /help-chat/availability stub below (AF-906).
      helpChatOpen: false,
      activeHelpSessionId: null,
      // Marked as changed here, or the server's values would replace them on the reload (#1504).
      syncDirty: ['ui.theme', 'onboarding.setup'],
    };
    localStorage.setItem(k, JSON.stringify(stored));
  }, theme);
  await page.reload({ waitUntil: 'networkidle' });
  // Give Ant Design's <ConfigProvider> a tick to swap algorithm + tokens.
  await page.waitForTimeout(500);
}

async function loginUi(page: Page, email = ADMIN_EMAIL, password = ADMIN_PASSWORD) {
  // Clear any prior session so the auth interceptor doesn't auto-skip /login.
  await page.context().clearCookies();
  await page.goto(`${BASE}/login`, { waitUntil: 'domcontentloaded' });
  await page.evaluate(() => {
    localStorage.removeItem('af-auth');
  }).catch(() => {});
  await page.goto(`${BASE}/login`, { waitUntil: 'domcontentloaded' });
  await page.locator('#login-email').waitFor({ state: 'visible', timeout: 30_000 });
  await page.locator('#login-email').fill(email);
  await page.locator('#login-password').fill(password);
  await page.locator('button[type=submit]').click();
  // Post-login home is /dashboard for non-auditor roles (AF-498); older builds
  // landed on /editor. Accept either so login settles regardless of default.
  await page.waitForURL((url) => /\/(dashboard|editor)(\/|\?|$)/.test(url.pathname), {
    timeout: 30_000,
  });
}

// The website serves lossless WebP, not PNG — 70% smaller at identical pixels
// (see website/README.md → "Docs screenshots"). Playwright can only emit PNG or
// JPEG, so encode the buffer through sharp instead of writing a file directly.
// Keep this as the ONLY writer: a PNG left behind here would be referenced by
// nothing and a stale WebP would be served forever.
async function shoot(page: Page, file: string) {
  if (!file.endsWith('.webp')) throw new Error(`shoot() expects a .webp name, got ${file}`);
  const png = await page.screenshot({ fullPage: false });
  await sharp(png).webp({ lossless: true, effort: 6 }).toFile(path.join(OUT_DIR, file));
  console.log(`  -> ${file}`);
}

// Capture both theme variants of a target. `prep` runs before each capture so
// closing drawers / theme flips don't leave residual state.
async function capture(page: Page, baseName: string, prep: (p: Page) => Promise<void>) {
  await setTheme(page, 'light');
  await prep(page);
  await shoot(page, `${baseName}-light.webp`);
  await setTheme(page, 'dark');
  await prep(page);
  await shoot(page, `${baseName}-dark.webp`);
}

async function dismissEverything(page: Page) {
  // Close any open Ant Design overlay so the next prep step starts clean.
  await page.keyboard.press('Escape').catch(() => {});
  await page.keyboard.press('Escape').catch(() => {});
}

async function gotoAndSettle(page: Page, route: string) {
  await page.goto(`${BASE}${route}`, { waitUntil: 'networkidle' });
  await page.waitForTimeout(300);
}

// ----------------------- per-page preps -----------------------

async function prepUsersInvite(page: Page) {
  await gotoAndSettle(page, '/admin/users');
  // The header has a `Dropdown.Button` whose main click is "Invite via email"
  // (UsersPage.tsx:224). The split-arrow opens "Create with password".
  await page.getByRole('button', { name: /^Invite via email$/i }).first().click();
  await page.locator('.ant-modal, .ant-drawer').first().waitFor({ state: 'visible' });
  await page.waitForTimeout(300);
}

async function prepUsersCreate(page: Page) {
  await gotoAndSettle(page, '/admin/users');
  await page.locator('.ant-dropdown-trigger', { has: page.locator('.anticon-plus') }).first().click();
  await page.getByRole('menuitem', { name: /password/i }).first().click();
  await page.locator('.ant-modal, .ant-drawer').first().waitFor({ state: 'visible' });
  await page.waitForTimeout(500);
}

async function prepDatasourcesCreate(page: Page) {
  await gotoAndSettle(page, '/datasources/new');
  await page.waitForTimeout(500);
}

async function prepReviewPlansCreate(page: Page) {
  await gotoAndSettle(page, '/admin/review-plans');
  // The "Add review plan" button opens an EMPTY drawer (or a templates dropdown
  // exists separately). We want the drawer.
  await page.getByRole('button', { name: 'Add review plan' }).first().click();
  await page.locator('.ant-modal, .ant-drawer').first().waitFor({ state: 'visible' });
  await page.waitForTimeout(300);
}

async function prepReviewPlansTemplates(page: Page) {
  await gotoAndSettle(page, '/admin/review-plans');
  // Aria-label is the templates dropdown trigger (the icon button next to Add).
  await page
    .locator('[aria-label*="template" i], button[aria-label*="Create from template" i]')
    .first()
    .click();
  await page.locator('.ant-dropdown-menu').first().waitFor({ state: 'visible' });
  await page.waitForTimeout(300);
}

async function prepAiConfigsCreate(page: Page) {
  await gotoAndSettle(page, '/admin/ai-configs/new');
  await page.waitForTimeout(500);
}

async function prepNotificationsCreate(page: Page) {
  await gotoAndSettle(page, '/admin/notifications');
  await page.getByRole('button', { name: 'Add channel' }).first().click();
  await page.locator('.ant-modal, .ant-drawer').first().waitFor({ state: 'visible' });
  await page.waitForTimeout(300);
}

async function prepSystemSmtpEdit(page: Page) {
  // SystemSmtpCard renders inline on /admin/notifications as a plain <div>
  // (not an antd Card). Find the title text "System SMTP" then click the
  // sibling Edit button to open the modal containing the editable form.
  await gotoAndSettle(page, '/admin/notifications');
  const title = page.getByText('System SMTP', { exact: true }).first();
  await title.waitFor({ state: 'visible', timeout: 10_000 });
  await title.scrollIntoViewIfNeeded();
  // By text: the button's accessible name also carries its icon's label ("edit Edit").
  await page.locator('button', { hasText: /^Edit$/ }).first().click();
  await page.locator('.ant-modal').first().waitFor({ state: 'visible' });
  await page.waitForTimeout(300);
}

async function prepOAuth2Google(page: Page) {
  await gotoAndSettle(page, '/admin/oauth2');
  // Click the "Google" tab if tabs exist.
  const tab = page.getByRole('tab', { name: /Google/i });
  if (await tab.count()) await tab.first().click();
  // Click "Edit" to enter form mode if the page renders read-only by default.
  const editBtn = page.getByRole('button', { name: /Edit/i });
  if ((await editBtn.count()) > 0) await editBtn.first().click();
  await page.waitForTimeout(500);
}

async function prepSamlConfig(page: Page) {
  await gotoAndSettle(page, '/admin/saml');
  const editBtn = page.getByRole('button', { name: /Edit/i });
  if ((await editBtn.count()) > 0) await editBtn.first().click();
  await page.waitForTimeout(500);
}

const EDITOR_SQL = `SELECT c.id, c.full_name, COUNT(o.id) AS order_count
FROM customers c
LEFT JOIN orders o ON o.customer_id = c.id
GROUP BY c.id, c.full_name
ORDER BY order_count DESC
LIMIT 25;`;

async function prepEditor(page: Page) {
  // The editor restores an unsent draft from this tab's sessionStorage and saves it again on the
  // way out, so drop it after leaving the page and before opening it.
  await gotoAndSettle(page, '/queries');
  await page.evaluate(() => {
    for (const k of Object.keys(sessionStorage)) {
      if (k.startsWith('af-editor-tabs:')) sessionStorage.removeItem(k);
    }
  });
  await gotoAndSettle(page, '/editor');
  await page.locator('.ant-select').first().click();
  await page.locator('.ant-select-item-option').filter({ hasText: 'Shop analytics' }).first().click();
  // The schema tree is the last thing to arrive; the editor is rebuilt with its completions then.
  await page.getByText('login_events').first().waitFor({ state: 'visible', timeout: 15_000 });
  await page.waitForTimeout(500);
  const cm = page.locator('.cm-content').first();
  await cm.click();
  // insertText, not typing: keystrokes trigger auto-indent and bracket completion.
  await page.keyboard.insertText(EDITOR_SQL);
  const shown = (await page.locator('.cm-line').allTextContents()).join('\n');
  if (shown.trim() !== EDITOR_SQL) throw new Error(`the editor shows something else:\n${shown}`);
  await page.waitForTimeout(1_200);
}

async function prepEditorAnalyzed(page: Page) {
  await prepEditor(page);
  await page.getByRole('button', { name: /Analyze/ }).first().click();
  await page.getByText(/Click Analyze to run/).waitFor({ state: 'hidden', timeout: 20_000 });
  await page.waitForTimeout(1_500);
}

async function prepEditorSchedule(page: Page) {
  await prepEditor(page);
  // Click the schedule date picker to open the calendar.
  const picker = page.locator('.ant-picker').first();
  if (await picker.count()) {
    await picker.click();
    await page.waitForTimeout(400);
  }
}

async function prepQueriesList(page: Page) {
  await gotoAndSettle(page, '/queries');
  await page.waitForTimeout(800);
}

let currentUser: 'admin' | 'reviewer' = 'admin';

async function ensureAdminSession(page: Page) {
  if (currentUser === 'admin') return;
  await loginUi(page, ADMIN_EMAIL, ADMIN_PASSWORD);
  currentUser = 'admin';
}

async function ensureReviewerSession(page: Page) {
  // Switch session if the current user isn't the reviewer. The reviews queue
  // filters to queries the current user can approve — for the bootstrap admin
  // (ADMIN role) on a plan with REVIEWER-role approvers, the queue is empty.
  // Logging in as the reviewer surfaces the seeded queries. Defaults to the
  // reviewer seedData() provisioned this run; env vars override for SKIP_SEED.
  const reviewerEmail = process.env.REVIEWER_EMAIL ?? REVIEWER_EMAIL;
  const reviewerPassword = process.env.REVIEWER_PASSWORD ?? REVIEWER_PASSWORD;
  if (currentUser === 'reviewer') return;
  await loginUi(page, reviewerEmail, reviewerPassword);
  currentUser = 'reviewer';
}

async function prepReviewsQueue(page: Page) {
  await gotoAndSettle(page, '/reviews');
  await page.waitForTimeout(800);
}

async function prepReviewsBulk(page: Page) {
  await prepReviewsQueue(page);
  // Use the header "select all" checkbox to select every visible row in one
  // click — avoids the row click hijacking that misroutes per-row clicks to
  // the row's navigation handler.
  const selectAll = page
    .locator('.ant-table-thead .ant-table-selection-column input[type="checkbox"]')
    .first();
  if (await selectAll.count()) {
    await selectAll.check({ force: true }).catch(() => {});
  } else {
    // Fall back: tick the first two row checkboxes by their cell.
    const rowChecks = page.locator(
      '.ant-table-tbody .ant-table-selection-column input[type="checkbox"]',
    );
    const n = await rowChecks.count();
    for (let i = 0; i < Math.min(2, n); i++) {
      await rowChecks.nth(i).check({ force: true }).catch(() => {});
    }
  }
  // Wait for the bulk action bar to appear.
  await page.waitForTimeout(800);
}

async function prepAuditLog(page: Page) {
  await gotoAndSettle(page, '/admin/audit-log');
  await page.waitForTimeout(800);
}

async function prepAiAnalyses(page: Page) {
  await gotoAndSettle(page, '/admin/ai-analyses');
  await page.waitForTimeout(1500); // charts need a beat to render
}

async function prepDriversList(page: Page) {
  await gotoAndSettle(page, '/admin/drivers');
  await page.waitForTimeout(500);
}

async function prepDatasourcesErDiagram(page: Page, datasourceId: string) {
  await gotoAndSettle(page, `/datasources/${datasourceId}/settings`);
  // Wait for the page to load tabs.
  await page.waitForTimeout(500);
  const tab = page.getByRole('tab', { name: /ER Diagram|Entity|Diagram/i }).first();
  if (await tab.count()) {
    await tab.click();
  }
  // Wait for xyflow nodes to appear.
  await page.locator('.react-flow__node, .react-flow').first().waitFor({ state: 'visible', timeout: 10_000 }).catch(() => {});
  await page.waitForTimeout(2000);
}

async function prepDatasourceHealth(page: Page) {
  await gotoAndSettle(page, '/admin/datasource-health');
  await page.waitForTimeout(1500); // pool rings + 24h aggregate need a beat
}

async function prepSlackConfig(page: Page) {
  await gotoAndSettle(page, '/admin/slack');
  await page.waitForTimeout(500);
}

async function prepGroupsList(page: Page) {
  await gotoAndSettle(page, '/admin/groups');
  await page.waitForTimeout(500);
}

async function prepEditorTemplates(page: Page) {
  await prepEditor(page);
  // The editor actions slot exposes a "Templates" button (editor.templates_button)
  // next to "Save as template"; open the drawer listing the seeded templates.
  // Non-exact match: AntD prepends the BookOutlined icon's aria-label to the
  // button's accessible name, and "Save as template" (singular) never matches
  // the plural /Templates/.
  const btn = page.getByRole('button', { name: /Templates/ }).first();
  if (await btn.count()) {
    await btn.click();
    await page.locator('.ant-drawer-content').first().waitFor({ state: 'visible', timeout: 5000 }).catch(() => {});
    await page.waitForTimeout(800);
  }
}

async function prepRoutingPolicies(page: Page) {
  await gotoAndSettle(page, '/admin/routing-policies');
  await page.waitForTimeout(800);
}

async function prepAccessRequestsQueue(page: Page) {
  await gotoAndSettle(page, '/admin/access-requests');
  await page.waitForTimeout(800);
}

async function prepDatasourcesMasking(page: Page, datasourceId: string) {
  await gotoAndSettle(page, `/datasources/${datasourceId}/settings`);
  await page.waitForTimeout(500);
  const tab = page.getByRole('tab', { name: /Masking/i }).first();
  if (await tab.count()) await tab.click();
  await page.waitForTimeout(800);
}

// ----------------------- v2.4 deploygov (AF-682) -----------------------

async function prepDeploymentsList(page: Page) {
  await gotoAndSettle(page, '/deployments');
  await page.waitForTimeout(600);
}

async function prepDeploymentDetail(page: Page, requestId: string) {
  await gotoAndSettle(page, `/deployments/${requestId}`);
  await page.waitForTimeout(800);
}

async function prepDeploymentReviewsQueue(page: Page) {
  // Since #772 the deployment queue is the Deployments tab of the unified /reviews hub.
  await gotoAndSettle(page, '/reviews?tab=deployments');
  await page.waitForTimeout(600);
}

async function prepDeploymentRollbackReviews(page: Page) {
  // The review-hub tab IS url-driven (ReviewHubPage.tsx), unlike the pipeline
  // settings tabs below.
  await gotoAndSettle(page, '/reviews?tab=rollbacks');
  await page.waitForTimeout(600);
}

async function prepDeploymentPipelinesList(page: Page) {
  await gotoAndSettle(page, '/admin/deployment-pipelines');
  await page.waitForTimeout(600);
}

// The pipeline settings tabs are plain AntD Tabs with no URL sync, so each of
// these has to click its tab by accessible name after landing on the page.
async function prepPipelineTab(page: Page, pipelineId: string, name: RegExp) {
  await gotoAndSettle(page, `/admin/deployment-pipelines/${pipelineId}`);
  await page.waitForTimeout(500);
  const tab = page.getByRole('tab', { name }).first();
  if (await tab.count()) await tab.click();
  await page.waitForTimeout(800);
}

async function prepDatasourcesRowSecurity(page: Page, datasourceId: string) {
  await gotoAndSettle(page, `/datasources/${datasourceId}/settings`);
  await page.waitForTimeout(500);
  const tab = page.getByRole('tab', { name: /Row security/i }).first();
  if (await tab.count()) await tab.click();
  await page.waitForTimeout(800);
}

async function prepDatasourcesEffectiveAccess(page: Page, datasourceId: string) {
  await gotoAndSettle(page, `/datasources/${datasourceId}/settings`);
  await page.getByRole('tab', { name: 'Effective access' }).click();
  const reviewerEmail = process.env.REVIEWER_EMAIL ?? REVIEWER_EMAIL;
  const picker = page.getByRole('combobox', { name: 'User' });
  await picker.click();
  await picker.fill(reviewerEmail);
  await page.locator('.ant-select-item-option').filter({ hasText: reviewerEmail }).first().click();
  await page.getByTestId('explorer-row-cap').waitFor();
  await page.keyboard.press('Escape');
  await page.waitForTimeout(500);
}

// ----------------------- v2.9 (epics #890, #970, #1022) -----------------------

async function waitUntil(label: string, timeoutMs: number, check: () => Promise<boolean>) {
  const deadline = Date.now() + timeoutMs;
  while (Date.now() < deadline) {
    if (await check()) return;
    await new Promise((r) => setTimeout(r, 3_000));
  }
  console.warn(`  [warn] ${label} not reached after ${timeoutMs / 1000}s — capturing anyway`);
}

async function prepApiConnectorDrift(page: Page, connectorId: string) {
  // The health badge reads "Not monitored" until the scheduled probe has run once.
  const api = await pwRequest.newContext();
  try {
    const token = await loginViaApi(api, ADMIN_EMAIL, ADMIN_PASSWORD);
    await waitForApiConnectorProbed(api, token, connectorId).catch(() => {});
  } finally {
    await api.dispose();
  }
  await gotoAndSettle(page, `/api-connectors/${connectorId}/settings?tab=drift`);
  await page.waitForTimeout(800);
}

async function prepApiConnectorLimits(page: Page, connectorId: string) {
  await gotoAndSettle(page, `/api-connectors/${connectorId}/settings?tab=limits`);
  // The usage panel is the last card, under the limits form: scrolling its title up lands at the
  // bottom of the page, where the budget fields and the whole panel share the frame.
  const usage = page.locator('.ant-card-head-title', { hasText: /^Usage$/ }).first();
  await usage.waitFor({ state: 'visible', timeout: 15_000 });
  await usage.evaluate((el) => el.scrollIntoView({ block: 'start' }));
  // The usage chart draws itself in; let the animation finish.
  await page.waitForTimeout(6_000);
}

async function prepDeploymentLinkedChanges(page: Page, requestId: string) {
  await gotoAndSettle(page, `/deployments/${requestId}`);
  const title = page.locator('.af-surface-title', { hasText: /^Linked changes$/ }).first();
  await title.waitFor({ state: 'visible', timeout: 15_000 });
  // Scroll the nearest ancestor that actually scrolls (overflow auto/scroll), leaving room for
  // the sticky page header, so the whole card is in frame.
  await title.evaluate((el) => {
    let box: HTMLElement | null = el.parentElement;
    while (box) {
      const { overflowY } = getComputedStyle(box);
      if ((overflowY === 'auto' || overflowY === 'scroll') && box.scrollHeight > box.clientHeight) {
        break;
      }
      box = box.parentElement;
    }
    const scroller = box ?? document.scrollingElement ?? document.documentElement;
    const delta = el.getBoundingClientRect().top - scroller.getBoundingClientRect().top;
    scroller.scrollBy(0, delta - 180);
  });
  await page.waitForTimeout(400);
}

async function prepDeploymentVerification(page: Page, requestId: string) {
  // The window is two minutes; wait for the verdict so the card shows PASSED, not RUNNING.
  const api = await pwRequest.newContext();
  try {
    const token = await loginViaApi(api, ADMIN_EMAIL, ADMIN_PASSWORD);
    await waitUntil('canary verification verdict', 240_000, async () => {
      const res = await api.get(`${apiBase()}/api/v1/deployment-requests/${requestId}`, {
        headers: { Authorization: `Bearer ${token}` },
      });
      if (!res.ok()) return false;
      const status = ((await res.json()) as { verification_status?: string }).verification_status;
      return status === 'PASSED' || status === 'FAILED';
    });
  } finally {
    await api.dispose();
  }
  await gotoAndSettle(page, `/deployments/${requestId}`);
  const title = page.locator('.af-surface-title', { hasText: /^Verification$/ }).first();
  await title.waitFor({ state: 'visible', timeout: 15_000 });
  // Bring the card to the top of whichever element scrolls, leaving room for the sticky header.
  await title.evaluate((el) => {
    el.scrollIntoView({ block: 'start' });
    let box: HTMLElement | null = el.parentElement;
    while (box && box.scrollHeight <= box.clientHeight) box = box.parentElement;
    (box ?? document.scrollingElement)?.scrollBy(0, -96);
  });
  await page.waitForTimeout(600);
}

async function prepLangfuseConfig(page: Page) {
  // LangfuseConfigPage renders the editable form inline (Connection + Features
  // sections, Save / Test connection buttons) — no Edit gate to click.
  await gotoAndSettle(page, '/admin/langfuse');
  await page
    .getByRole('button', { name: /Test connection|Save/i })
    .first()
    .waitFor({ state: 'visible', timeout: 10_000 })
    .catch(() => {});
  await page.waitForTimeout(500);
}

async function prepAiConfigsRag(page: Page) {
  await gotoAndSettle(page, '/admin/ai-configs/new');
  // Step 1 (Provider): pick a tile to advance to the Connection step. Anthropic
  // is unambiguous (the OpenAI tile's name collides with "Custom OpenAI-compatible").
  const tile = page.getByRole('button', { name: /Anthropic/i }).first();
  if (await tile.count()) await tile.click();
  await page.waitForTimeout(400);
  // Toggle "Enable RAG" — the only Switch on the Connection step — to reveal the
  // vector-store + embedding fields.
  const ragSwitch = page.getByRole('switch').first();
  if (await ragSwitch.count()) {
    await ragSwitch.click();
    await page.waitForTimeout(300);
  }
  // Best-effort: pick the in-app vector store + an embedding provider so the
  // selects render populated. Wrapped — a capture must not fail on a select.
  try {
    const storeSelect = page
      .locator('.ant-form-item', { hasText: /Vector store/i })
      .locator('.ant-select')
      .first();
    if (await storeSelect.count()) {
      await storeSelect.click();
      await page.locator('.ant-select-item-option').first().click();
      await page.waitForTimeout(200);
    }
    const embedSelect = page
      .locator('.ant-form-item', { hasText: /Embedding provider/i })
      .locator('.ant-select')
      .first();
    if (await embedSelect.count()) {
      await embedSelect.click();
      const openai = page
        .locator('.ant-select-item-option')
        .filter({ hasText: /OpenAI/i })
        .first();
      if (await openai.count()) await openai.click();
      else await page.locator('.ant-select-item-option').first().click();
      await page.waitForTimeout(200);
    }
  } catch { /* selects are decorative for the shot — ignore interaction races */ }
  // Bring the RAG section to the top of the viewport (it sits below a tall form).
  const ragHeading = page.getByText(/RAG knowledge base/i).first();
  if (await ragHeading.count()) {
    await ragHeading.evaluate((el) => el.scrollIntoView({ block: 'start' }));
  }
  await page.waitForTimeout(500);
}

async function prepEditorTextToSql(page: Page) {
  // Reuse the editor prep (selects the seeded datasource — which now has
  // text_to_sql_enabled + a bound AI config — and types sample SQL). The
  // "Describe your query" bar renders above the SQL pane for that datasource.
  await prepEditor(page);
  const nl = page.getByRole('textbox', { name: /Describe your query/i }).first();
  if (await nl.count()) {
    await nl.click();
    await page.keyboard.type('orders placed in the last 5 days with their line-item totals', {
      delay: 1,
    });
  }
  await page.waitForTimeout(500);
}

// v2.0 admin pages -------------------------------------------------

async function prepOrganizationsList(page: Page) {
  // AF-456 — platform-admin multi-tenant management. The bootstrap admin is a
  // platform admin, so the org list renders the seeded organization + quotas.
  await gotoAndSettle(page, '/admin/organizations');
  await page.waitForTimeout(800);
}

async function prepAuditorDashboard(page: Page) {
  // AF-459 — read-only AUDITOR dashboard (compliance report builder over the
  // immutable query-snapshot record).
  await gotoAndSettle(page, '/admin/auditor');
  await page.waitForTimeout(1500); // report widgets need a beat to settle
}

async function prepAnomaliesDashboard(page: Page) {
  // AF-383 — UBA anomaly review dashboard. Renders the dashboard chrome; the
  // list is populated by the detection job at runtime.
  await gotoAndSettle(page, '/admin/anomalies');
  await page.waitForTimeout(1200);
}

async function prepBreakGlassLog(page: Page) {
  // AF-385 — break-glass / emergency-access retro-review log.
  await gotoAndSettle(page, '/admin/break-glass');
  await page.waitForTimeout(800);
}

// v2.1 pages -------------------------------------------------

async function prepDashboard(page: Page) {
  // AF-498 — personalized dashboard (default post-login home). dashboardSeed.ts fills it for the
  // admin: approvals waiting on them, their own activity, suggestions, anomalies and a month of
  // history. Wait for the summary and the trend series, then for the charts' entrance animation.
  const summary = page.waitForResponse((r) => r.url().includes('/api/v1/dashboard/summary'));
  const trends = page.waitForResponse((r) => r.url().includes('/api/v1/dashboard/my-query-trends'));
  await gotoAndSettle(page, '/dashboard');
  await Promise.all([summary, trends]);
  await page.getByTestId('dashboard-stat-open').waitFor();
  await page.waitForTimeout(3000);
}

async function prepAttestationCampaigns(page: Page) {
  // AF-384 — access-recertification campaign list (seeded OPEN campaign row).
  await gotoAndSettle(page, '/admin/attestation');
  await page.waitForTimeout(800);
}

async function prepApiConnectorsList(page: Page) {
  // AF-500 — API Access Governance connector catalog (seeded connector row).
  await gotoAndSettle(page, '/api-connectors');
  await page.waitForTimeout(800);
}

async function prepLifecyclePolicies(page: Page) {
  // AF-499 — Data Lifecycle Manager retention-policy list (seeded policy row).
  await gotoAndSettle(page, '/admin/lifecycle/policies');
  await page.waitForTimeout(800);
}

async function prepRequestGroupsList(page: Page) {
  // AF-501 — request chaining & grouping list / builder entry.
  await gotoAndSettle(page, '/request-groups');
  await page.waitForTimeout(800);
}

async function prepApiRequestsList(page: Page) {
  // AF-500 — governed API-call request list (end-user).
  await gotoAndSettle(page, '/api-requests');
  await page.waitForTimeout(800);
}

// ----------------------- main flow -----------------------

async function main() {
  let seed: {
    datasourceId: string;
    deploymentPipelineId: string | null;
    deploymentRequestId: string | null;
    verificationRequestId: string | null;
    linkedRequestId: string | null;
    apiConnectorId: string | null;
  };
  if (process.env.SKIP_SEED) {
    seed = {
      datasourceId: process.env.SEEDED_DATASOURCE_ID ?? '',
      deploymentPipelineId: process.env.SEEDED_DEPLOYMENT_PIPELINE_ID ?? null,
      deploymentRequestId: process.env.SEEDED_DEPLOYMENT_REQUEST_ID ?? null,
      verificationRequestId: process.env.SEEDED_VERIFICATION_REQUEST_ID ?? null,
      linkedRequestId: process.env.SEEDED_LINKED_REQUEST_ID ?? null,
      apiConnectorId: process.env.SEEDED_API_CONNECTOR_ID ?? null,
    };
    console.log(`[seed] skipped (using SEEDED_DATASOURCE_ID=${seed.datasourceId})`);
  } else {
    seed = await seedData();
  }
  if (process.env.SEED_ONLY) {
    // Lets the captures run as several SKIP_SEED processes side by side, each with its own ONLY.
    console.log(
      [
        'export SKIP_SEED=1',
        `SEEDED_DATASOURCE_ID=${seed.datasourceId}`,
        `SEEDED_DEPLOYMENT_PIPELINE_ID=${seed.deploymentPipelineId ?? ''}`,
        `SEEDED_DEPLOYMENT_REQUEST_ID=${seed.deploymentRequestId ?? ''}`,
        `SEEDED_VERIFICATION_REQUEST_ID=${seed.verificationRequestId ?? ''}`,
        `SEEDED_LINKED_REQUEST_ID=${seed.linkedRequestId ?? ''}`,
        `SEEDED_API_CONNECTOR_ID=${seed.apiConnectorId ?? ''}`,
      ].join(' '),
    );
    return;
  }

  // CAPTURE_HOST_RULES lets a stack on other host ports still look like the default one in the
  // screenshots, e.g. "MAP localhost:5173 127.0.0.1:25173, MAP localhost:8080 127.0.0.1:28080".
  const hostRules = process.env.CAPTURE_HOST_RULES;
  const browser = await chromium.launch(
    hostRules ? { args: [`--host-resolver-rules=${hostRules}`] } : {},
  );
  const context = await browser.newContext({
    viewport: VIEWPORT,
    baseURL: BASE,
  });
  const page = await context.newPage();

  // Keep the fixed help launcher out of every screenshot (AF-906). A stack with no help-agent row
  // already reports the agent off, but a capture run against a configured install would otherwise
  // grow a floating button in the corner of all 30-odd images.
  await context.route('**/api/v1/help-chat/availability', async (route) => {
    await route.fulfill({
      status: 200,
      contentType: 'application/json',
      body: JSON.stringify({
        enabled: false,
        retrieval_active: false,
        corpus_version: '',
        chunk_count: 0,
      }),
    });
  });

  // The theme is saved on the account, so captures running side by side would switch each other's
  // images between light and dark. Read the account's preferences, with this run's own theme, and
  // write nothing back. A release older than the endpoint answers 404, which is passed on.
  await context.route('**/api/v1/me/preferences', async (route) => {
    // Sent by this script, not the browser, so CAPTURE_HOST_RULES does not apply: name the API.
    const response = await route.fetch({
      url: `${apiBase()}/api/v1/me/preferences`,
      method: 'GET',
      postData: undefined,
    });
    if (!response.ok()) return route.fulfill({ response });
    const body = (await response.json()) as { preferences: Record<string, unknown> };
    body.preferences = { ...body.preferences, 'ui.theme': currentTheme };
    return route.fulfill({ response, json: body });
  });

  await loginUi(page);
  // Prime af-preferences once. On a fresh browser the first write does not always stick — the
  // run's first capture then shows the setup-progress banner the preferences hide.
  await setTheme(page, 'light');

  type Target = {
    name: string;
    prep: (p: Page) => Promise<void>;
    role?: 'admin' | 'reviewer';
  };
  const targets: Target[] = [
    // Admin pages
    { name: 'users-invite', prep: prepUsersInvite },
    { name: 'users-create', prep: prepUsersCreate },
    { name: 'datasources-create', prep: prepDatasourcesCreate },
    { name: 'review-plans-create', prep: prepReviewPlansCreate },
    { name: 'review-plans-templates', prep: prepReviewPlansTemplates },
    { name: 'ai-configs-create', prep: prepAiConfigsCreate },
    { name: 'notification-channels-create', prep: prepNotificationsCreate },
    { name: 'system-smtp-edit', prep: prepSystemSmtpEdit },
    { name: 'oauth2-google', prep: prepOAuth2Google },
    { name: 'saml-config', prep: prepSamlConfig },

    // End-user pages
    { name: 'editor', prep: prepEditorAnalyzed },
    { name: 'queries-list', prep: prepQueriesList },
    { name: 'editor-schedule', prep: prepEditorSchedule },
    { name: 'editor-query-templates', prep: prepEditorTemplates },
    // v1.4 end-user (AF-335 text-to-SQL)
    { name: 'editor-text-to-sql', prep: prepEditorTextToSql },

    // v1.1 admin
    { name: 'audit-log', prep: prepAuditLog },
    { name: 'ai-analyses-dashboard', prep: prepAiAnalyses },
    { name: 'drivers-list', prep: prepDriversList },
    {
      name: 'datasources-er-diagram',
      prep: (p) => prepDatasourcesErDiagram(p, seed.datasourceId),
    },

    // v1.2 admin (AF-365 health, AF-362 Slack, AF-353 groups)
    { name: 'datasource-health', prep: prepDatasourceHealth },
    { name: 'slack-config', prep: prepSlackConfig },
    { name: 'groups-list', prep: prepGroupsList },

    // v1.3 admin (AF-379 routing, AF-378 access requests, AF-381 masking, AF-380 row security)
    { name: 'routing-policies', prep: prepRoutingPolicies },
    { name: 'access-requests-queue', prep: prepAccessRequestsQueue },
    {
      name: 'datasources-masking',
      prep: (p) => prepDatasourcesMasking(p, seed.datasourceId),
    },
    {
      name: 'datasources-row-security',
      prep: (p) => prepDatasourcesRowSecurity(p, seed.datasourceId),
    },
    {
      name: 'datasources-effective-access',
      prep: (p) => prepDatasourcesEffectiveAccess(p, seed.datasourceId),
    },

    // v1.4 admin (AF-333 Langfuse, AF-336 RAG knowledge base)
    { name: 'langfuse-config', prep: prepLangfuseConfig },
    { name: 'ai-configs-rag', prep: prepAiConfigsRag },

    // v2.0 admin (AF-456 orgs, AF-459 auditor, AF-383 anomalies, AF-385 break-glass)
    { name: 'organizations-list', prep: prepOrganizationsList },
    { name: 'auditor-dashboard', prep: prepAuditorDashboard },
    { name: 'anomalies-dashboard', prep: prepAnomaliesDashboard },
    { name: 'break-glass-log', prep: prepBreakGlassLog },

    // v2.1 admin (AF-498 dashboard, AF-384 attestation, AF-500 apigov, AF-499 lifecycle)
    { name: 'dashboard', prep: prepDashboard },
    { name: 'attestation-campaigns', prep: prepAttestationCampaigns },
    { name: 'api-connectors-list', prep: prepApiConnectorsList },
    { name: 'lifecycle-policies', prep: prepLifecyclePolicies },

    // v2.1 end-user
    { name: 'request-groups-list', prep: prepRequestGroupsList },
    { name: 'api-requests-list', prep: prepApiRequestsList },

    // v2.4 deploygov (AF-682). The id-dependent entries are spread in only when
    // the best-effort seed actually produced them — a failed seed drops those
    // shots rather than capturing a 404 page.
    { name: 'deployments-list', prep: prepDeploymentsList },
    { name: 'deployment-reviews-queue', prep: prepDeploymentReviewsQueue },
    { name: 'deployment-rollback-reviews', prep: prepDeploymentRollbackReviews },
    { name: 'deployment-pipelines-list', prep: prepDeploymentPipelinesList },
    ...(seed.deploymentRequestId
      ? [
          {
            name: 'deployment-detail',
            prep: (p: Page) => prepDeploymentDetail(p, seed.deploymentRequestId!),
          },
        ]
      : []),
    ...(seed.deploymentPipelineId
      ? [
          {
            name: 'deployment-pipeline-environments',
            prep: (p: Page) => prepPipelineTab(p, seed.deploymentPipelineId!, /Environments/i),
          },
          {
            name: 'deployment-pipeline-freeze-windows',
            prep: (p: Page) => prepPipelineTab(p, seed.deploymentPipelineId!, /Freeze windows/i),
          },
          {
            name: 'deployment-pipeline-ci',
            prep: (p: Page) => prepPipelineTab(p, seed.deploymentPipelineId!, /CI setup/i),
          },
        ]
      : []),

    // v2.9 — API schema drift & health (#890), connector limits & budget (#970), post-deployment
    // verification (#1022). Spread in only when the best-effort seed produced their ids.
    ...(seed.apiConnectorId
      ? [
          {
            name: 'api-connector-drift',
            prep: (p: Page) => prepApiConnectorDrift(p, seed.apiConnectorId!),
          },
          {
            name: 'api-connector-limits',
            prep: (p: Page) => prepApiConnectorLimits(p, seed.apiConnectorId!),
          },
        ]
      : []),
    ...(seed.verificationRequestId
      ? [
          {
            name: 'deployment-verification',
            prep: (p: Page) => prepDeploymentVerification(p, seed.verificationRequestId!),
          },
        ]
      : []),

    // v2.10 — linked database changes (epic #1029).
    ...(seed.linkedRequestId
      ? [
          {
            name: 'deployment-linked-changes',
            prep: (p: Page) => prepDeploymentLinkedChanges(p, seed.linkedRequestId!),
          },
        ]
      : []),

    // Reviewer-role captures run LAST so we only flip session once.
    { name: 'reviews-queue', prep: prepReviewsQueue, role: 'reviewer' },
    { name: 'reviews-queue-bulk', prep: prepReviewsBulk, role: 'reviewer' },
  ];

  const only = process.env.ONLY ? process.env.ONLY.split(',') : null;
  for (const t of targets) {
    if (only && !only.includes(t.name)) continue;
    console.log(`[capture] ${t.name}`);
    try {
      if (t.role === 'reviewer') {
        await ensureReviewerSession(page);
      } else {
        await ensureAdminSession(page);
      }
      await capture(page, t.name, t.prep);
    } catch (err) {
      console.error(`  FAIL: ${t.name}:`, (err as Error).message);
    }
    await dismissEverything(page);
  }

  await browser.close();
  console.log(`[done] screenshots in ${OUT_DIR}`);
}

main().catch((err) => {
  console.error(err);
  process.exit(1);
});
