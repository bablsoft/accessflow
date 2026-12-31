// Seeds what the personalized dashboard (/dashboard) shows for the admin the capture runs as:
// approvals waiting on them, their own queries / API requests / deployments in a mix of states and
// risk levels, attestation items, access requests, request groups, AI suggestions, anomalies, and
// a month of history behind the trend chart. Everything goes through the API except the two things
// it cannot express — earlier timestamps and anomaly rows — which sql.ts handles.
//
// Risk levels and optimization suggestions come from the mock AI: fixtures/mock-ai/mappings/
// capture-risk-variants.json answers by a word in the statement — a column alias (recent_orders,
// open_orders, low_stock: low risk, on tables that exist, so those can run) or a table name (shipment_events,
// invoice_lines, payment_attempts, ledger_entries, customer_pii). None of those tables exists in
// the shop database, so they are for statements that are never executed. The markers must not
// be real table names: the prompt carries the datasource's schema, and every analysis would match.
import type { APIRequestContext } from '@playwright/test';
import {
  apiBase,
  approveQueryViaApi,
  breakGlassViaApi,
  cancelQueryViaApi,
  createAttestationCampaignViaApi,
  createPostgresDatasource,
  createReviewPlanViaApi,
  executeQueryViaApi,
  grantPermissionViaApi,
  openAttestationCampaignViaApi,
  rejectQueryViaApi,
  submitQueryViaApi,
} from '../helpers/datasources';
import {
  executeApiRequestViaApi,
  grantApiConnectorPermissionViaApi,
  submitApiRequestViaApi,
  waitForApiRequestStatus,
} from '../helpers/apiConnectors';
import {
  approveDeploymentViaApi,
  confirmDeploymentExecutionViaApi,
  reportDeploymentOutcomeViaApi,
  triggerDeploymentViaApi,
  waitForDeploymentStatus,
} from '../helpers/deployments';
import { SHOP_DB } from './shopDatabase';
import { backdateApiRequests, backdateQueries, insertAnomalies, type Backdate, runSql } from './sql';

export interface DashboardSeedContext {
  api: APIRequestContext;
  adminToken: string;
  reviewerToken: string;
  reviewerId: string;
  /** The capture's first datasource (reviewed by the REVIEWER role, so the admin's queries land on the reviewer). */
  datasourceId: string;
  mockAiConfigId: string;
  inventoryConnectorId: string | null;
  deploymentPipelineId: string | null;
  /** CI run number the seeded deployments count up from. */
  ciRun: number;
}

// The AI guardrail allows 30 analyses a minute per organization; past it an analysis is recorded
// as failed and the query shows no risk level. Stay well under, counting from the first call.
const AI_CALLS_PER_MINUTE = 22;
const aiCallTimes: number[] = [];

async function aiSlot(): Promise<void> {
  for (;;) {
    const now = Date.now();
    while (aiCallTimes.length > 0 && now - (aiCallTimes[0] ?? 0) > 60_000) aiCallTimes.shift();
    if (aiCallTimes.length < AI_CALLS_PER_MINUTE) {
      aiCallTimes.push(now);
      return;
    }
    await new Promise((r) => setTimeout(r, 60_000 - (now - (aiCallTimes[0] ?? now)) + 250));
  }
}

async function step(label: string, run: () => Promise<void>): Promise<void> {
  try {
    await run();
    console.log(`[seed:dashboard] ${label}`);
  } catch (e) {
    console.warn(`  [warn] dashboard seed — ${label}: ${(e as Error).message}`);
  }
}

const READS_LOW = [
  "SELECT COUNT(*) AS recent_orders FROM orders WHERE created_at > now() - interval '1 day'",
  "SELECT COUNT(*) AS open_orders, SUM(total) FROM orders WHERE status = 'PROCESSING'",
  'SELECT sku, name, stock AS low_stock FROM products WHERE stock < 10 ORDER BY stock LIMIT 25',
];
const READS_MEDIUM = [
  'SELECT status, COUNT(*) FROM orders GROUP BY status',
  'SELECT carrier, COUNT(*) FROM shipments GROUP BY carrier ORDER BY 2 DESC',
  'SELECT id, full_name, city FROM customers ORDER BY created_at DESC LIMIT 25',
  'SELECT product_id, SUM(quantity) FROM order_items GROUP BY product_id ORDER BY 2 DESC LIMIT 15',
  'SELECT method, status, COUNT(*) FROM payments GROUP BY method, status',
];
const REJECTED = [
  "DELETE FROM ledger_entries WHERE posted_at < now() - interval '7 years'",
  "UPDATE customer_pii SET phone = NULL WHERE consent_withdrawn_at IS NOT NULL",
  "UPDATE ledger_entries SET account_id = 4410 WHERE account_id = 4401",
  "DELETE FROM customer_pii WHERE last_seen_at < now() - interval '5 years'",
];

type Settled = { id: string; status: 'PENDING_REVIEW' | 'APPROVED' };

/**
 * Submits one statement and waits for the AI pass to route it: to review, or straight to APPROVED
 * where one of the capture's routing policies auto-approves it (reads with a WHERE clause on the
 * first datasource).
 */
async function submitAndSettle(
  ctx: DashboardSeedContext,
  token: string,
  datasourceId: string,
  sql: string,
  justification: string,
): Promise<Settled> {
  await aiSlot();
  const q = await submitQueryViaApi(ctx.api, token, datasourceId, sql, justification);
  const deadline = Date.now() + 30_000;
  let last = '';
  while (Date.now() < deadline) {
    const res = await ctx.api.get(`${apiBase()}/api/v1/queries/${q.id}`, {
      headers: { Authorization: `Bearer ${token}` },
    });
    if (res.ok()) {
      last = ((await res.json()) as { status: string }).status;
      if (last === 'PENDING_REVIEW' || last === 'APPROVED') return { id: q.id, status: last };
    }
    await new Promise((r) => setTimeout(r, 200));
  }
  throw new Error(`Query ${q.id} was not routed within 30s (last seen: ${last || '<no response>'})`);
}

/** Approves a query on the reviewer's behalf unless routing already did. */
async function approve(ctx: DashboardSeedContext, q: Settled, comment: string): Promise<void> {
  if (q.status === 'PENDING_REVIEW') await approveQueryViaApi(ctx.api, ctx.reviewerToken, q.id, comment);
}

/**
 * Days-ago for `count` history rows: denser on weekdays and in the most recent fortnight, with a
 * thin tail out to 80 days so the 90-day heatmap is not blank on its left two thirds.
 */
function historyDays(count: number): Backdate[] {
  const out: Omit<Backdate, 'id'>[] = [];
  const today = new Date();
  for (let i = 0; out.length < count; i += 1) {
    // A fixed low-discrepancy walk rather than Math.random: the same seed gives the same chart.
    const u = (i * 0.618_033_988_75) % 1;
    const daysAgo = i % 5 === 4 ? 30 + Math.floor(u * 50) : 1 + Math.floor(u * u * 29);
    const day = new Date(today.getTime() - daysAgo * 86_400_000).getUTCDay();
    const weekend = day === 0 || day === 6;
    if (weekend && i % 3 !== 0) continue;
    out.push({ daysAgo, hour: 8 + ((i * 7) % 10) });
  }
  return out.map((d) => ({ ...d, id: '' }));
}

export async function seedDashboard(ctx: DashboardSeedContext): Promise<void> {
  const { api, adminToken, reviewerToken, reviewerId, ciRun } = ctx;
  const adminHeaders = { Authorization: `Bearer ${adminToken}` };
  const adminId = await api
    .get(`${apiBase()}/api/v1/me`, { headers: adminHeaders })
    .then(async (r) => ((await r.json()) as { id: string }).id);

  // 1. A second datasource reviewed by the admin personally, so what the reviewer submits there
  //    is the admin's "pending approvals".
  let ordersDatasourceId: string | null = null;
  let adminPlanId: string | null = null;
  await step('orders datasource + 6 queries awaiting the admin', async () => {
    const plan = await createReviewPlanViaApi(api, adminToken, {
      name: 'Production changes (named approver)',
      description: 'Every change to production is approved by the platform lead',
      approvers: [{ userId: adminId, stage: 1 }],
      minApprovalsRequired: 1,
    });
    adminPlanId = plan.id;
    const ds = await createPostgresDatasource(api, adminToken, {
      ...SHOP_DB,
      name: 'Shop production',
      aiAnalysisEnabled: true,
      aiConfigId: ctx.mockAiConfigId,
      reviewPlanId: plan.id,
    });
    ordersDatasourceId = ds.id;
    await grantPermissionViaApi(api, adminToken, ds.id, reviewerId, {
      canRead: true,
      canWrite: true,
      canBreakGlass: true,
    });
    const pending: Array<[string, string]> = [
      [
        "UPDATE payment_attempts SET status = 'RETRY' WHERE status = 'FAILED' AND created_at > now() - interval '1 day'",
        'Re-queue yesterday’s failed card payments after the gateway outage',
      ],
      [
        "DELETE FROM customer_pii WHERE erasure_requested_at < now() - interval '30 days'",
        'GDPR erasure batch for December',
      ],
      [
        "SELECT carrier, COUNT(*) FROM shipment_events WHERE shipped_at >= now() - interval '7 days' GROUP BY carrier",
        'Weekly carrier volume for the ops review',
      ],
      [
        "UPDATE ledger_entries SET reconciled = true WHERE batch_id = 88213",
        'Close reconciliation batch 88213',
      ],
      [
        'SELECT i.id, (SELECT SUM(amount) FROM invoice_lines l WHERE l.invoice_id = i.id) AS total FROM invoices i LIMIT 500',
        'Invoice totals for the finance export',
      ],
      [
        "SELECT COUNT(*) AS open_orders FROM orders WHERE status = 'PROCESSING'",
        'Open orders for the morning stand-up',
      ],
    ];
    for (const [sql, why] of pending) {
      await submitAndSettle(ctx, reviewerToken, ds.id, sql, why);
    }
  });

  // One emergency run, so the break-glass log has an entry waiting for its retro-review.
  await step('break-glass run by the reviewer', async () => {
    if (!ordersDatasourceId) throw new Error('no orders datasource');
    await breakGlassViaApi(
      api,
      reviewerToken,
      ordersDatasourceId,
      "SELECT id, status, total FROM orders WHERE status = 'PROCESSING' ORDER BY created_at LIMIT 50",
      'Checkout outage: find the orders stuck in processing',
    );
  });

  // 2. The admin's own history: executed, rejected and cancelled queries, later moved back in time.
  const history: string[] = [];
  await step('admin query history (executed / rejected / cancelled)', async () => {
    for (let i = 0; i < 44; i += 1) {
      const sql =
        i % 2 === 0
          ? (READS_LOW[i % READS_LOW.length] as string)
          : (READS_MEDIUM[i % READS_MEDIUM.length] as string);
      const q = await submitAndSettle(ctx, adminToken, ctx.datasourceId, sql, 'Routine reporting query');
      await approve(ctx, q, 'Looks good.');
      await executeQueryViaApi(api, adminToken, q.id);
      history.push(q.id);
    }
    for (let i = 0; i < 8; i += 1) {
      const sql = REJECTED[i % REJECTED.length] as string;
      const q = await submitAndSettle(ctx, adminToken, ctx.datasourceId, sql, 'Data clean-up');
      await rejectQueryViaApi(api, reviewerToken, q.id, 'Too broad — narrow the predicate and resubmit.');
      history.push(q.id);
    }
    for (let i = 0; i < 6; i += 1) {
      // No WHERE clause, so it waits in review — the state a submitter can still cancel from.
      const q = await submitAndSettle(
        ctx,
        adminToken,
        ctx.datasourceId,
        READS_MEDIUM[i % READS_MEDIUM.length] as string,
        'Superseded by a narrower query',
      );
      await cancelQueryViaApi(api, adminToken, q.id);
      history.push(q.id);
    }
  });

  // 3. Today's activity — the five rows the "My recent queries" widget shows, one per outcome.
  await step('today: executed, failed, rejected, approved and pending queries', async () => {
    const executed = await submitAndSettle(
      ctx,
      adminToken,
      ctx.datasourceId,
      READS_LOW[0] as string,
      'Order volume after this morning’s release',
    );
    await approve(ctx, executed, 'Looks good.');
    await executeQueryViaApi(api, adminToken, executed.id);

    // shipment_events does not exist in the shop database: approved, then fails on execution.
    const failed = await submitAndSettle(
      ctx,
      adminToken,
      ctx.datasourceId,
      "SELECT carrier, COUNT(*) FROM shipment_events WHERE shipped_at >= now() - interval '1 day' GROUP BY carrier",
      'Carrier volume for today’s stand-up',
    );
    await approve(ctx, failed, 'Looks good.');
    await executeQueryViaApi(api, adminToken, failed.id).catch(() => undefined);

    const rejected = await submitAndSettle(
      ctx,
      adminToken,
      ctx.datasourceId,
      'UPDATE customer_pii SET email = lower(email)',
      'Normalise customer emails',
    );
    await rejectQueryViaApi(api, reviewerToken, rejected.id, 'No WHERE clause — rewrites every customer.');

    const approved = await submitAndSettle(
      ctx,
      adminToken,
      ctx.datasourceId,
      'SELECT i.id, (SELECT SUM(amount) FROM invoice_lines l WHERE l.invoice_id = i.id) AS total FROM invoices i LIMIT 200',
      'Invoice totals for the month-end close',
    );
    await approve(ctx, approved, 'Approved for the close.');

    await submitAndSettle(
      ctx,
      adminToken,
      ctx.datasourceId,
      "UPDATE payment_attempts SET status = 'EXPIRED' WHERE status = 'PENDING' AND created_at < now() - interval '3 days'",
      'Expire stale pending payments',
    );
  });

  // 4. Governed API calls: the admin's own (executed + still open) and ones awaiting their review.
  const apiHistory: string[] = [];
  if (ctx.inventoryConnectorId) {
    const connectorId = ctx.inventoryConnectorId;
    await step('admin API requests on the inventory connector', async () => {
      for (let i = 0; i < 16; i += 1) {
        const call = await submitApiRequestViaApi(api, adminToken, {
          connectorId,
          verb: 'GET',
          requestPath: '/items',
          operationId: 'listItems',
          justification: 'Stock check before the replenishment run',
        });
        await waitForApiRequestStatus(api, adminToken, call.id, 'APPROVED', 20_000);
        // The last three stay approved-but-not-run: the admin's open API requests.
        if (i < 13) {
          await executeApiRequestViaApi(api, adminToken, call.id);
          if (i < 11) apiHistory.push(call.id);
        }
      }
    });
  }
  await step('API requests awaiting the admin’s review', async () => {
    const plan =
      adminPlanId ??
      (
        await createReviewPlanViaApi(api, adminToken, {
          name: 'API changes (named approver)',
          approvers: [{ userId: adminId, stage: 1 }],
        })
      ).id;
    // Created directly rather than through createApiConnectorViaApi: review is switched on per
    // capability on the connector, and the helper does not expose those two flags.
    const created = await api.post(`${apiBase()}/api/v1/api-connectors`, {
      headers: adminHeaders,
      data: {
        name: 'Billing API',
        protocol: 'REST',
        base_url: 'http://billing.acme.example:8080',
        auth_method: 'NONE',
        ai_analysis_enabled: false,
        review_plan_id: plan,
        require_review_reads: true,
        require_review_writes: true,
      },
    });
    if (!created.ok()) throw new Error(`create: ${created.status()} ${await created.text()}`);
    const billing = (await created.json()) as { id: string };
    await grantApiConnectorPermissionViaApi(api, adminToken, billing.id, reviewerId, {
      canRead: true,
      canWrite: true,
    });
    const calls: Array<[string, string, string]> = [
      ['POST', '/refunds', 'Refund order 58213 — duplicate charge'],
      ['DELETE', '/subscriptions/sub_4471', 'Cancel the churned Acme subscription'],
      ['GET', '/invoices?status=overdue', 'Overdue invoices for the dunning run'],
    ];
    for (const [verb, requestPath, justification] of calls) {
      const call = await submitApiRequestViaApi(api, reviewerToken, {
        connectorId: billing.id,
        verb,
        requestPath,
        justification,
      });
      await waitForApiRequestStatus(api, reviewerToken, call.id, 'PENDING_REVIEW', 20_000);
    }
  });

  // 5. The admin's own deployments: two waiting for approval, one shipped.
  if (ctx.deploymentPipelineId) {
    const pipelineId = ctx.deploymentPipelineId;
    await step('admin deployments (2 open, 1 succeeded)', async () => {
      const shipped = await triggerDeploymentViaApi(api, adminToken, {
        pipelineId,
        environment: 'staging',
        version: 'v4.12.1',
        externalRunId: String(ciRun),
        commitSha: '5c1e9a7d3b2f4086a1c5e7d9b3f2a4c6e8d0b1f3',
        justification: 'Promote the retry-timeout fix to staging.',
      });
      await waitForDeploymentStatus(api, adminToken, shipped.id, 'PENDING_REVIEW', 20_000);
      await approveDeploymentViaApi(api, reviewerToken, shipped.id, 'Staging is clear.');
      await confirmDeploymentExecutionViaApi(api, adminToken, shipped.id);
      await reportDeploymentOutcomeViaApi(api, adminToken, shipped.id, 'SUCCEEDED', {
        detail: 'Rolled out to staging.',
      });
      const open: Array<[string, string, string]> = [
        ['production', 'v4.12.1', 'Ship the retry-timeout fix to production.'],
        ['staging', 'v4.13.0-rc1', 'Release candidate for the January cut.'],
      ];
      for (const [i, [environment, version, justification]] of open.entries()) {
        const req = await triggerDeploymentViaApi(api, adminToken, {
          pipelineId,
          environment,
          version,
          externalRunId: String(ciRun + 1 + i),
          justification,
        });
        await waitForDeploymentStatus(api, adminToken, req.id, 'PENDING_REVIEW', 20_000);
      }
    });
  }

  // 6. A second attestation campaign, opened now that the reviewer holds a grant on both
  //    datasources, so the admin's worklist has more than one line.
  await step('attestation campaign over both datasources', async () => {
    const campaign = await createAttestationCampaignViaApi(api, adminToken, {
      name: 'Production access review',
      scope: 'ORGANIZATION',
      pendingDefault: 'KEEP',
    });
    await openAttestationCampaignViaApi(api, adminToken, campaign.id);
  });

  // 7. The admin's own access requests and request groups.
  await step('admin access requests', async () => {
    const target = ordersDatasourceId ?? ctx.datasourceId;
    for (const [duration, justification] of [
      ['PT8H', 'Write access for tonight’s ledger reconciliation'],
      ['PT2H', 'Read access to verify the refund batch'],
    ] as const) {
      const res = await api.post(`${apiBase()}/api/v1/access-requests`, {
        headers: adminHeaders,
        data: {
          datasource_id: target,
          can_read: true,
          can_write: duration === 'PT8H',
          can_ddl: false,
          requested_duration: duration,
          justification,
        },
      });
      if (!res.ok()) throw new Error(`${res.status()} ${await res.text()}`);
    }
  });
  await step('admin request groups', async () => {
    const groups: Array<[string, string[], boolean]> = [
      [
        'Month-end close',
        [READS_MEDIUM[0] as string, READS_LOW[2] as string, READS_MEDIUM[3] as string],
        true,
      ],
      ['Refund batch 58213', [READS_LOW[0] as string, READS_MEDIUM[1] as string], true],
      ['Carrier report (draft)', [READS_MEDIUM[2] as string, READS_LOW[1] as string], false],
    ];
    for (const [name, statements, submit] of groups) {
      const created = await api.post(`${apiBase()}/api/v1/request-groups`, {
        headers: adminHeaders,
        data: {
          name,
          description: 'Statements that belong together',
          continue_on_error: false,
          items: statements.map((sql) => ({
            target_kind: 'QUERY',
            datasource_id: ctx.datasourceId,
            sql_text: sql,
            transactional: false,
          })),
        },
      });
      if (!created.ok()) throw new Error(`create: ${created.status()} ${await created.text()}`);
      if (!submit) continue;
      const id = ((await created.json()) as { id: string }).id;
      for (let i = 0; i < statements.length; i += 1) await aiSlot();
      const submitted = await api.post(`${apiBase()}/api/v1/request-groups/${id}/submit`, {
        headers: adminHeaders,
        data: { break_glass: false },
      });
      if (!submitted.ok()) throw new Error(`submit: ${submitted.status()} ${await submitted.text()}`);
    }
  });

  // Durations on a laptop are 1–2 ms with one outlier, and /admin/datasource-health prints an
  // interpolated percentile unrounded ("21.299999999999997 ms"). Two plausible values instead.
  await step('query durations for the health cards', async () => {
    runSql(`
      UPDATE query_requests q SET execution_duration_ms = CASE WHEN r.n <= 3 THEN 46 ELSE 12 END
      FROM (SELECT id, row_number() OVER (PARTITION BY datasource_id ORDER BY created_at DESC) AS n
            FROM query_requests WHERE execution_duration_ms IS NOT NULL) r
      WHERE r.id = q.id;
    `);
  });

  // 8. Direct SQL: a month of history and three open anomalies (see sql.ts for why).
  await step(`backdated ${history.length} queries and ${apiHistory.length} API requests`, async () => {
    const days = historyDays(history.length);
    backdateQueries(history.map((id, i) => ({ ...(days[i] as Backdate), id })));
    const apiDays = historyDays(apiHistory.length + 3).slice(0, apiHistory.length);
    backdateApiRequests(
      apiHistory.map((id, i) => {
        const d = apiDays[i] as Backdate;
        return { id, daysAgo: Math.min(d.daysAgo, 27), hour: d.hour };
      }),
    );
  });
  await step('3 open anomalies on the admin’s activity', async () => {
    insertAnomalies(adminId, ctx.datasourceId, [
      {
        feature: 'query_count',
        score: 4.6,
        observed: 31,
        baselineMean: 6.2,
        baselineStddev: 5.4,
        summary: '31 queries in one hour — about five times this user’s usual volume.',
        hoursAgo: 3,
      },
      {
        feature: 'active_hours',
        score: 3.8,
        observed: 3,
        baselineMean: 13,
        baselineStddev: 2.6,
        summary: 'Activity at 03:00 UTC, outside the hours this user normally works.',
        hoursAgo: 9,
      },
      {
        feature: 'rows_returned',
        score: 3.1,
        observed: 48_200,
        baselineMean: 2_900,
        baselineStddev: 14_600,
        summary: 'A read returned 48,200 rows, far above the usual result size.',
        hoursAgo: 26,
      },
    ]);
  });
}
