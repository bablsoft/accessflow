import { createHash } from 'node:crypto';
import { readFile } from 'node:fs/promises';
import type { APIRequestContext } from '@playwright/test';

const DEFAULT_API_BASE = 'http://localhost:8080';
const DEFAULT_MAILCRAB_BASE = 'http://localhost:1080';
const INVITE_URL_REGEX = /\/invite\/([A-Za-z0-9_-]+)/;

// Resolve the backend URL the helpers should hit. Mirrors the convention used
// by tests/auth-totp-login.spec.ts so the same E2E_API_BASE override drives
// both call sites.
export function apiBase(): string {
  return process.env.E2E_API_BASE ?? DEFAULT_API_BASE;
}

// Resolve the Mailcrab HTTP/JSON API. The compose files publish it on port 1080; set
// E2E_MAILCRAB_BASE when your stack maps it elsewhere. Never hardcode the address in a
// spec: port 1080 may belong to another stack, and purgeMailcrab would empty its mailbox.
export function mailcrabBase(): string {
  return process.env.E2E_MAILCRAB_BASE ?? DEFAULT_MAILCRAB_BASE;
}

// Minimal shape returned by `POST /api/v1/datasources` — kept local so the
// e2e package doesn't import from frontend/. Only the fields specs actually
// use are listed; ignore the rest.
export interface CreatedDatasource {
  id: string;
  name: string;
}

export interface CreatePostgresDatasourceOptions {
  /**
   * Override the generated name. Default: `Postgres E2E ${Date.now()}`. A
   * unique suffix is required because the backend enforces a
   * (organization_id, name) uniqueness constraint and the suite runs against
   * a long-lived database between `npm run stack:up` cycles.
   */
  name?: string;
  /**
   * Hostname the backend uses to reach the customer Postgres. Defaults to
   * `postgres` — the service name of the same Postgres container the control
   * plane uses, reachable over the e2e-network bridge.
   */
  host?: string;
  /**
   * Database name. Defaults to `accessflow` (owned by the `accessflow` user
   * after Flyway provisioning).
   */
  databaseName?: string;
  /** JDBC username. Defaults to `accessflow`. */
  username?: string;
  /** JDBC password. Defaults to `accessflow`. */
  password?: string;
  /**
   * Optional review plan id to attach to the datasource. When omitted the
   * datasource has no plan — submitted queries reach PENDING_REVIEW but no
   * reviewer can approve them (DefaultReviewService:189-192 requires a plan
   * for actionability). Specs that drive approval MUST set this.
   */
  reviewPlanId?: string;
  /**
   * Enable AI analysis on the datasource. Defaults to false because the
   * stack does not normally have an AI provider wired in. AF-347 enables
   * this in concert with `aiConfigId` to run the AI listener against the
   * mock-ai WireMock container.
   */
  aiAnalysisEnabled?: boolean;
  /**
   * Optional ai_config UUID to bind. Required when `aiAnalysisEnabled` is true.
   */
  aiConfigId?: string;
  /**
   * Enable text-to-SQL generation (AF-335) on the datasource. Defaults to
   * false. Requires `aiConfigId` to be set — the editor only renders the
   * "Describe your query" bar when both the flag and a bound AI config are
   * present. Used by the screenshot seed to showcase the feature.
   */
  textToSqlEnabled?: boolean;
  /**
   * Optional datasource environment (#861) — DEVELOPMENT | TEST | STAGING | PRODUCTION.
   * Selects which SQL review ruleset applies to the datasource's queries (#865); omitted
   * resolves to the organization default ruleset, or to no rules.
   */
  environment?: string;
}

// POST /api/v1/auth/login → returns the access token. Mirrors the inline
// login helper at tests/auth-totp-login.spec.ts:12-22 so future specs can
// reach for one shared implementation.
export async function loginViaApi(
  request: APIRequestContext,
  email: string,
  password: string,
): Promise<string> {
  const res = await request.post(`${apiBase()}/api/v1/auth/login`, {
    data: { email, password },
  });
  if (!res.ok()) {
    throw new Error(`Login failed: ${res.status()} ${await res.text()}`);
  }
  const json = (await res.json()) as { access_token?: string };
  if (!json.access_token) {
    throw new Error(`Login response missing access_token: ${JSON.stringify(json)}`);
  }
  return json.access_token;
}

// SHA-256 of a file on disk, hex-encoded. Used by the AF-274 custom-driver
// upload spec to compute the `expected_sha256` form field at runtime so the
// committed fixture JAR can be regenerated without touching test constants.
export async function sha256OfFile(path: string): Promise<string> {
  const bytes = await readFile(path);
  return createHash('sha256').update(bytes).digest('hex');
}

export interface CreatedCustomDriver {
  id: string;
  jar_sha256: string;
  vendor_name: string;
}

export interface UploadCustomDriverOptions {
  jarPath: string;
  vendorName: string;
  driverClass: string;
  targetDbType?: 'POSTGRESQL' | 'MYSQL' | 'MARIADB' | 'ORACLE' | 'MSSQL' | 'CUSTOM';
  /**
   * Override the SHA-256 that gets sent as `expected_sha256`. Default: the
   * real SHA of the JAR file, so the backend accepts the upload. The AF-274
   * spec only needs the override for the invalid-JAR path (which it drives
   * through the UI), so this knob is here for symmetry rather than current
   * use.
   */
  expectedSha256?: string;
}

// POST /api/v1/datasources/drivers (multipart). Mirrors the
// CustomJdbcDriverController contract: jar + vendor_name + target_db_type +
// driver_class + expected_sha256. The spec calls this for arrangement (the
// in-use guard test) so it can skip the upload modal and go straight to the
// delete-while-bound assertion.
export async function uploadCustomDriverViaApi(
  request: APIRequestContext,
  accessToken: string,
  opts: UploadCustomDriverOptions,
): Promise<CreatedCustomDriver> {
  const jarBytes = await readFile(opts.jarPath);
  const sha = opts.expectedSha256 ?? createHash('sha256').update(jarBytes).digest('hex');
  const filename = opts.jarPath.split('/').pop() ?? 'driver.jar';
  const res = await request.post(`${apiBase()}/api/v1/datasources/drivers`, {
    headers: { Authorization: `Bearer ${accessToken}` },
    multipart: {
      jar: {
        name: filename,
        mimeType: 'application/java-archive',
        buffer: jarBytes,
      },
      vendor_name: opts.vendorName,
      target_db_type: opts.targetDbType ?? 'CUSTOM',
      driver_class: opts.driverClass,
      expected_sha256: sha,
    },
  });
  if (!res.ok()) {
    throw new Error(
      `Upload custom driver failed: ${res.status()} ${await res.text()}`,
    );
  }
  return (await res.json()) as CreatedCustomDriver;
}

// DELETE /api/v1/datasources/drivers/{id} — best-effort `afterAll` cleanup,
// same shape as deleteDatasource(). Logs a warning on non-204 so a stack
// that was already torn down (or a driver a previous run never created)
// doesn't fail the suite. 409 is treated as a real failure (something else
// kept the driver bound) and is logged loudly.
export async function deleteCustomDriverViaApi(
  request: APIRequestContext,
  accessToken: string,
  id: string,
): Promise<void> {
  const res = await request.delete(
    `${apiBase()}/api/v1/datasources/drivers/${id}`,
    { headers: { Authorization: `Bearer ${accessToken}` } },
  );
  if (!res.ok() && res.status() !== 404) {
    // eslint-disable-next-line no-console
    console.warn(
      `Custom driver cleanup (${id}) returned ${res.status()}: ${await res.text()}`,
    );
  }
}

export interface CreateCustomDatasourceOptions {
  /** Override the generated name. Required by uniqueness constraint on reruns. */
  name?: string;
  /** UUID of an uploaded custom driver, returned by uploadCustomDriverViaApi. */
  customDriverId: string;
  /**
   * JDBC URL. `validateDriverChoice` requires non-blank and the shape
   * `^jdbc:[a-zA-Z][a-zA-Z0-9+\-.]*:.+$`. POST /api/v1/datasources does NOT
   * test connectivity at create time for CUSTOM drivers, so the URL can be
   * a sentinel; the default `jdbc:stub:e2e-af274` is intentionally
   * unroutable.
   */
  jdbcUrlOverride?: string;
}

// POST /api/v1/datasources with db_type=CUSTOM. Bound to the driver passed
// in opts; intentionally points at an unreachable JDBC URL because the
// AF-274 spec only needs the *binding* to exist (so deleting the driver
// returns 409 CUSTOM_DRIVER_IN_USE). validateDriverChoice (server side)
// also requires host/port/database_name to be null for CUSTOM.
export async function createCustomDatasource(
  request: APIRequestContext,
  accessToken: string,
  opts: CreateCustomDatasourceOptions,
): Promise<CreatedDatasource> {
  const body = {
    name: opts.name ?? `Custom E2E ${Date.now()}`,
    db_type: 'CUSTOM',
    host: null,
    port: null,
    database_name: null,
    username: 'e2e',
    password: 'e2e',
    ssl_mode: 'DISABLE',
    ai_analysis_enabled: false,
    ai_config_id: null,
    custom_driver_id: opts.customDriverId,
    jdbc_url_override: opts.jdbcUrlOverride ?? 'jdbc:stub:e2e-af274',
    review_plan_id: null,
  };
  const res = await request.post(`${apiBase()}/api/v1/datasources`, {
    headers: { Authorization: `Bearer ${accessToken}` },
    data: body,
  });
  if (!res.ok()) {
    throw new Error(
      `Create custom datasource failed: ${res.status()} ${await res.text()}`,
    );
  }
  return (await res.json()) as CreatedDatasource;
}

// POST /api/v1/datasources targeting the compose Postgres. The wizard spec
// (tests/datasource-create-wizard.spec.ts) covers the UI flow; this helper
// exists so specs that just need *a* datasource can skip the wizard.
//
// Defaults match the wizard spec's connection details, including the
// ssl_mode = DISABLE override required by the bare postgres:18 container.
// ai_analysis_enabled defaults to false; AF-347 toggles it on (together with
// aiConfigId) so the AI listener writes real ai_analyses rows against the
// in-stack mock-ai WireMock container.
export async function createPostgresDatasource(
  request: APIRequestContext,
  accessToken: string,
  opts: CreatePostgresDatasourceOptions = {},
): Promise<CreatedDatasource> {
  const body = {
    name: opts.name ?? `Postgres E2E ${Date.now()}`,
    db_type: 'POSTGRESQL',
    host: opts.host ?? 'postgres',
    port: 5432,
    database_name: opts.databaseName ?? 'accessflow',
    username: opts.username ?? 'accessflow',
    password: opts.password ?? 'accessflow',
    ssl_mode: 'DISABLE',
    ai_analysis_enabled: opts.aiAnalysisEnabled ?? false,
    ai_config_id: opts.aiConfigId ?? null,
    text_to_sql_enabled: opts.textToSqlEnabled ?? false,
    custom_driver_id: null,
    review_plan_id: opts.reviewPlanId ?? null,
    ...(opts.environment === undefined ? {} : { environment: opts.environment }),
  };
  const res = await request.post(`${apiBase()}/api/v1/datasources`, {
    headers: { Authorization: `Bearer ${accessToken}` },
    data: body,
  });
  if (!res.ok()) {
    throw new Error(
      `Create datasource failed: ${res.status()} ${await res.text()}`,
    );
  }
  return (await res.json()) as CreatedDatasource;
}

// GET /api/v1/admin/ai-configs — returns the bootstrap-seeded list (plus
// anything earlier specs created). Used by AF-347 to look up the
// `e2e-mock-openai` config id at runtime without hardcoding UUIDs.
export interface AiConfigSummary {
  id: string;
  name: string;
  provider: string;
}

export async function listAiConfigsViaApi(
  request: APIRequestContext,
  accessToken: string,
): Promise<AiConfigSummary[]> {
  const res = await request.get(`${apiBase()}/api/v1/admin/ai-configs`, {
    headers: { Authorization: `Bearer ${accessToken}` },
  });
  if (!res.ok()) {
    throw new Error(`List AI configs failed: ${res.status()} ${await res.text()}`);
  }
  return (await res.json()) as AiConfigSummary[];
}

// DELETE /api/v1/datasources/{id} — best-effort `afterAll` cleanup. Logs but
// does not throw on a non-204 so a stack that has already been torn down (or
// a datasource a previous run never created) doesn't fail the entire suite.
export async function deleteDatasource(
  request: APIRequestContext,
  accessToken: string,
  id: string,
): Promise<void> {
  const res = await request.delete(`${apiBase()}/api/v1/datasources/${id}`, {
    headers: { Authorization: `Bearer ${accessToken}` },
  });
  if (!res.ok() && res.status() !== 404) {
    // eslint-disable-next-line no-console
    console.warn(
      `Datasource cleanup (${id}) returned ${res.status()}: ${await res.text()}`,
    );
  }
}

export interface SubmittedQuery {
  id: string;
  status: string;
}

// POST /api/v1/queries — keep the body shape in sync with QueryEditorPage's
// SubmitQueryRequest (datasource_id + sql + optional justification). Used by
// specs that need a query in PENDING_REVIEW without driving the editor UI.
export async function submitQueryViaApi(
  request: APIRequestContext,
  accessToken: string,
  datasourceId: string,
  sql: string,
  justification = 'e2e: helper-submitted query',
  scheduledFor?: string,
  recurrence?: { rule: string; until: string },
): Promise<SubmittedQuery> {
  const body: Record<string, unknown> = {
    datasource_id: datasourceId,
    sql,
    justification,
  };
  if (scheduledFor) body.scheduled_for = scheduledFor;
  if (recurrence) {
    body.recurrence_rule = recurrence.rule;
    body.recurrence_until = recurrence.until;
  }
  const res = await request.post(`${apiBase()}/api/v1/queries`, {
    headers: { Authorization: `Bearer ${accessToken}` },
    data: body,
  });
  if (!res.ok()) {
    throw new Error(`Submit query failed: ${res.status()} ${await res.text()}`);
  }
  return (await res.json()) as SubmittedQuery;
}

// Submit returns PENDING_AI immediately; the AF-307 skip listener flips status
// to PENDING_REVIEW asynchronously when ai_analysis_enabled=false on the
// datasource. Poll GET /api/v1/queries/{id} until the status matches `expected`.
export async function waitForQueryStatus(
  request: APIRequestContext,
  accessToken: string,
  id: string,
  expected: string,
  timeoutMs = 15_000,
): Promise<void> {
  const deadline = Date.now() + timeoutMs;
  let last = '';
  while (Date.now() < deadline) {
    const res = await request.get(`${apiBase()}/api/v1/queries/${id}`, {
      headers: { Authorization: `Bearer ${accessToken}` },
    });
    if (res.ok()) {
      const body = (await res.json()) as { status: string };
      last = body.status;
      if (body.status === expected) return;
    }
    await new Promise((r) => setTimeout(r, 200));
  }
  throw new Error(
    `Query ${id} did not reach status ${expected} within ${timeoutMs}ms (last seen: ${last || '<no response>'})`,
  );
}

/** The advisory approval-outcome prediction block on GET /queries/{id} (AF-645). */
export interface ApprovalPredictionBlock {
  id: string;
  probability?: number | null;
  skipped: boolean;
  skipped_reason?: string | null;
  failed: boolean;
  created_at: string;
}

/**
 * Scoring runs in an after-commit async listener, so the row lands shortly after the query reaches
 * PENDING_REVIEW. Poll rather than racing the UI.
 *
 * The block is access-controlled — it is served only to a caller holding QUERY_REVIEW who is not
 * the submitter — so passing a submitter's token here will always time out. That is deliberate:
 * the timeout message reports the last HTTP status so an authorization failure does not read like
 * "scoring never ran".
 */
export async function waitForApprovalPrediction(
  request: APIRequestContext,
  accessToken: string,
  queryId: string,
  timeoutMs = 20_000,
): Promise<ApprovalPredictionBlock> {
  const deadline = Date.now() + timeoutMs;
  let last = '';
  while (Date.now() < deadline) {
    const res = await request.get(`${apiBase()}/api/v1/queries/${queryId}`, {
      headers: { Authorization: `Bearer ${accessToken}` },
    });
    last = `HTTP ${res.status()}`;
    if (res.ok()) {
      const body = (await res.json()) as {
        approval_prediction?: ApprovalPredictionBlock | null;
      };
      if (body.approval_prediction) return body.approval_prediction;
      last = 'HTTP 200, no approval_prediction block';
    }
    await new Promise((r) => setTimeout(r, 500));
  }
  throw new Error(
    `No approval_prediction on query ${queryId} within ${timeoutMs}ms (last seen: ${last || '<no response>'})`,
  );
}

// POST /api/v1/queries/{id}/execute — manually triggers execution of an
// APPROVED query. Returns the post-execution body (status: 'EXECUTED' on
// success, 'FAILED' on a customer-DB error).
export async function executeQueryViaApi(
  request: APIRequestContext,
  accessToken: string,
  queryId: string,
): Promise<{ status: string; rows_affected: number | null; duration_ms: number | null }> {
  const res = await request.post(
    `${apiBase()}/api/v1/queries/${queryId}/execute`,
    {
      headers: { Authorization: `Bearer ${accessToken}` },
    },
  );
  if (!res.ok()) {
    throw new Error(`Execute query failed: ${res.status()} ${await res.text()}`);
  }
  return (await res.json()) as {
    status: string;
    rows_affected: number | null;
    duration_ms: number | null;
  };
}

// POST /api/v1/reviews/{queryId}/approve — the comment field is optional on
// the backend (ReviewDecisionRequest), so callers can pass it through or omit.
// The backend enforces that the approver is NOT the submitter (403) so callers
// must hand in a token that belongs to a different user.
export async function approveQueryViaApi(
  request: APIRequestContext,
  accessToken: string,
  queryId: string,
  comment?: string,
): Promise<void> {
  const res = await request.post(
    `${apiBase()}/api/v1/reviews/${queryId}/approve`,
    {
      headers: { Authorization: `Bearer ${accessToken}` },
      data: comment ? { comment } : {},
    },
  );
  if (!res.ok()) {
    throw new Error(`Approve query failed: ${res.status()} ${await res.text()}`);
  }
}

// POST /api/v1/reviews/{queryId}/reject — the reviewer-side counterpart of
// approveQueryViaApi (PENDING_REVIEW → REJECTED). Same self-review ban: the
// token must belong to someone other than the submitter.
export async function rejectQueryViaApi(
  request: APIRequestContext,
  accessToken: string,
  queryId: string,
  comment?: string,
): Promise<void> {
  const res = await request.post(`${apiBase()}/api/v1/reviews/${queryId}/reject`, {
    headers: { Authorization: `Bearer ${accessToken}` },
    data: comment ? { comment } : {},
  });
  if (!res.ok()) {
    throw new Error(`Reject query failed: ${res.status()} ${await res.text()}`);
  }
}

// POST /api/v1/queries/{id}/cancel — submitter-only, PENDING_REVIEW → CANCELLED.
// Specs that seed queries they never approve should call this in afterAll:
// rows left in PENDING_REVIEW pile up in the shared /reviews queue and break
// other specs' Approve locators.
export async function cancelQueryViaApi(
  request: APIRequestContext,
  submitterAccessToken: string,
  queryId: string,
): Promise<void> {
  const res = await request.post(`${apiBase()}/api/v1/queries/${queryId}/cancel`, {
    headers: { Authorization: `Bearer ${submitterAccessToken}` },
  });
  if (!res.ok()) {
    throw new Error(`Cancel query failed: ${res.status()} ${await res.text()}`);
  }
}

export interface GrantedPermission {
  id: string;
  user_id: string;
  user_email: string;
}

// POST /api/v1/datasources/{id}/permissions — grants a user access to a
// datasource. Requires an ADMIN token. Specs that need a non-admin submitter to
// query a datasource must grant at least can_read first. Returns the created
// permission so callers can assert on it later (e.g. attestation revoke).
export async function grantPermissionViaApi(
  request: APIRequestContext,
  adminAccessToken: string,
  datasourceId: string,
  userId: string,
  opts: {
    canRead?: boolean;
    canWrite?: boolean;
    canDdl?: boolean;
    canBreakGlass?: boolean;
    // #935 — `table.column` / `schema.table.column` entries the grantee may never query.
    deniedColumns?: string[];
    // #939 — schema/table deny-lists; a denial always beats the allow-list.
    allowedSchemas?: string[];
    // Table allow-list; with it set, a query on any other table is refused.
    allowedTables?: string[];
    deniedSchemas?: string[];
    deniedTables?: string[];
    // #940 — QueryShape names the grantee may never use (JOIN, UNION, SUBQUERY, …).
    deniedShapes?: string[];
    // #933 — per-grant row cap; enforcement clamps it to the datasource cap.
    rowLimitOverride?: number;
    // ISO-8601 instant. A grant that expires is one an approved access request replaces (#1450).
    expiresAt?: string;
  } = {},
): Promise<GrantedPermission> {
  const res = await request.post(
    `${apiBase()}/api/v1/datasources/${datasourceId}/permissions`,
    {
      headers: { Authorization: `Bearer ${adminAccessToken}` },
      data: {
        user_id: userId,
        can_read: opts.canRead ?? true,
        can_write: opts.canWrite ?? false,
        can_ddl: opts.canDdl ?? false,
        can_break_glass: opts.canBreakGlass ?? false,
        denied_columns: opts.deniedColumns ?? null,
        allowed_schemas: opts.allowedSchemas ?? null,
        allowed_tables: opts.allowedTables ?? null,
        denied_schemas: opts.deniedSchemas ?? null,
        denied_tables: opts.deniedTables ?? null,
        denied_shapes: opts.deniedShapes ?? null,
        row_limit_override: opts.rowLimitOverride ?? null,
        expires_at: opts.expiresAt ?? null,
      },
    },
  );
  if (!res.ok()) {
    throw new Error(`Grant permission failed: ${res.status()} ${await res.text()}`);
  }
  return (await res.json()) as GrantedPermission;
}

// POST /api/v1/datasources/{id}/query-suggestions/recompute — #776. The scheduled
// aggregation runs every six hours, so a spec that has just seeded approved history
// has to ask for the rebuild rather than wait for it. 202 on accept, 409 when the
// job (or another replica) already holds the datasource lock.
export async function recomputeQuerySuggestionsViaApi(
  request: APIRequestContext,
  accessToken: string,
  datasourceId: string,
): Promise<void> {
  const deadline = Date.now() + 30_000;
  let last = '';
  while (Date.now() < deadline) {
    const res = await request.post(
      `${apiBase()}/api/v1/datasources/${datasourceId}/query-suggestions/recompute`,
      { headers: { Authorization: `Bearer ${accessToken}` } },
    );
    if (res.status() === 202) return;
    // 409 means the scheduled pass (or another replica) holds this datasource's lock, so the
    // rebuild we asked for did NOT happen. Swallowing it would surface later as a confusing
    // "saw 0 suggestions" timeout, so wait for the lock instead.
    last = `${res.status()} ${await res.text()}`;
    if (res.status() !== 409) {
      throw new Error(`Recompute query suggestions failed: ${last}`);
    }
    await new Promise((r) => setTimeout(r, 500));
  }
  throw new Error(`Timed out waiting for the recompute lock: ${last}`);
}

// GET /api/v1/datasources/{id}/query-suggestions — polls until the aggregation has
// produced at least `min` rows, so the UI assertions never race the async rebuild.
export async function waitForQuerySuggestions(
  request: APIRequestContext,
  accessToken: string,
  datasourceId: string,
  min = 1,
  timeoutMs = 20_000,
): Promise<Array<{ id: string; sql: string; approved_count: number }>> {
  const deadline = Date.now() + timeoutMs;
  let last: Array<{ id: string; sql: string; approved_count: number }> = [];
  while (Date.now() < deadline) {
    const res = await request.get(
      `${apiBase()}/api/v1/datasources/${datasourceId}/query-suggestions`,
      { headers: { Authorization: `Bearer ${accessToken}` } },
    );
    if (res.ok()) {
      const body = (await res.json()) as {
        suggestions: Array<{ id: string; sql: string; approved_count: number }>;
      };
      last = body.suggestions;
      if (last.length >= min) return last;
    }
    await new Promise((r) => setTimeout(r, 300));
  }
  throw new Error(
    `Timed out waiting for ${min} query suggestion(s); saw ${last.length}`,
  );
}

// GET /api/v1/datasources/{id}/permissions — returns the live permission grants
// on a datasource. Used by the attestation spec to assert a revoked grant is
// gone after a reviewer revokes the corresponding item.
export async function listPermissionsViaApi(
  request: APIRequestContext,
  adminAccessToken: string,
  datasourceId: string,
): Promise<GrantedPermission[]> {
  const res = await request.get(
    `${apiBase()}/api/v1/datasources/${datasourceId}/permissions`,
    { headers: { Authorization: `Bearer ${adminAccessToken}` } },
  );
  if (!res.ok()) {
    throw new Error(`List permissions failed: ${res.status()} ${await res.text()}`);
  }
  const body = (await res.json()) as { content: GrantedPermission[] };
  return body.content;
}

export interface CreatedMaskingPolicy {
  id: string;
  column_ref: string;
  strategy: string;
}

// POST /api/v1/datasources/{id}/masking-policies (AF-381) — creates a per-column
// dynamic masking policy. Requires an ADMIN token. `revealToUserIds` lists the
// users who see the unmasked value; everyone else gets the strategy output.
export async function createMaskingPolicyViaApi(
  request: APIRequestContext,
  adminAccessToken: string,
  datasourceId: string,
  opts: {
    columnRef: string;
    strategy: string;
    strategyParams?: Record<string, string>;
    revealToRoles?: string[];
    revealToGroupIds?: string[];
    revealToUserIds?: string[];
    enabled?: boolean;
  },
): Promise<CreatedMaskingPolicy> {
  const res = await request.post(
    `${apiBase()}/api/v1/datasources/${datasourceId}/masking-policies`,
    {
      headers: { Authorization: `Bearer ${adminAccessToken}` },
      data: {
        column_ref: opts.columnRef,
        strategy: opts.strategy,
        strategy_params: opts.strategyParams ?? {},
        reveal_to_roles: opts.revealToRoles ?? [],
        reveal_to_group_ids: opts.revealToGroupIds ?? [],
        reveal_to_user_ids: opts.revealToUserIds ?? [],
        enabled: opts.enabled ?? true,
      },
    },
  );
  if (!res.ok()) {
    throw new Error(`Create masking policy failed: ${res.status()} ${await res.text()}`);
  }
  return (await res.json()) as CreatedMaskingPolicy;
}

export interface CreatedExportPolicy {
  id: string;
  mode: string;
  row_cap: number | null;
}

// POST /api/v1/datasources/{id}/export-policies (#626) — creates a result-export
// governance policy. Requires an ADMIN token. Every boolean is sent explicitly
// (Jackson 3 rejects an absent primitive boolean with a 500).
export async function createExportPolicyViaApi(
  request: APIRequestContext,
  adminAccessToken: string,
  datasourceId: string,
  opts: {
    mode: string;
    rowCap?: number;
    denyClassifications?: string[];
    appliesToRoles?: string[];
    appliesToGroupIds?: string[];
    appliesToUserIds?: string[];
    enabled?: boolean;
  },
): Promise<CreatedExportPolicy> {
  const res = await request.post(
    `${apiBase()}/api/v1/datasources/${datasourceId}/export-policies`,
    {
      headers: { Authorization: `Bearer ${adminAccessToken}` },
      data: {
        mode: opts.mode,
        row_cap: opts.rowCap ?? null,
        deny_classifications: opts.denyClassifications ?? [],
        applies_to_roles: opts.appliesToRoles ?? [],
        applies_to_group_ids: opts.appliesToGroupIds ?? [],
        applies_to_user_ids: opts.appliesToUserIds ?? [],
        enabled: opts.enabled ?? true,
      },
    },
  );
  if (!res.ok()) {
    throw new Error(`Create export policy failed: ${res.status()} ${await res.text()}`);
  }
  return (await res.json()) as CreatedExportPolicy;
}

// POST /api/v1/datasources/{id}/classification-tags (AF-447) — tags a table or
// column with data classifications. apply_masking=false keeps the tag from
// auto-deriving a masking policy, so classification tests see raw values.
export async function createClassificationTagViaApi(
  request: APIRequestContext,
  adminAccessToken: string,
  datasourceId: string,
  opts: {
    tableName: string;
    columnName?: string;
    classifications: string[];
    applyMasking?: boolean;
  },
): Promise<void> {
  const res = await request.post(
    `${apiBase()}/api/v1/datasources/${datasourceId}/classification-tags`,
    {
      headers: { Authorization: `Bearer ${adminAccessToken}` },
      data: {
        table_name: opts.tableName,
        column_name: opts.columnName ?? null,
        classifications: opts.classifications,
        apply_masking: opts.applyMasking ?? false,
      },
    },
  );
  if (!res.ok()) {
    throw new Error(`Create classification tag failed: ${res.status()} ${await res.text()}`);
  }
}

export interface CreatedRowSecurityPolicy {
  id: string;
  table_name: string;
  column_name: string;
}

// POST /api/v1/datasources/{id}/row-security-policies (AF-380) — creates a
// per-table row-level security predicate. Requires an ADMIN token. The proxy
// injects `<column> <operator> <value>` into matching queries; a VARIABLE value
// (e.g. `:user.region`) resolves per submitter from built-ins or user attributes.
export async function createRowSecurityPolicyViaApi(
  request: APIRequestContext,
  adminAccessToken: string,
  datasourceId: string,
  opts: {
    tableName: string;
    columnName: string;
    operator: string;
    valueType: 'VARIABLE' | 'LITERAL';
    valueExpression: string;
    appliesToRoles?: string[];
    appliesToGroupIds?: string[];
    appliesToUserIds?: string[];
    enabled?: boolean;
  },
): Promise<CreatedRowSecurityPolicy> {
  const res = await request.post(
    `${apiBase()}/api/v1/datasources/${datasourceId}/row-security-policies`,
    {
      headers: { Authorization: `Bearer ${adminAccessToken}` },
      data: {
        table_name: opts.tableName,
        column_name: opts.columnName,
        operator: opts.operator,
        value_type: opts.valueType,
        value_expression: opts.valueExpression,
        applies_to_roles: opts.appliesToRoles ?? [],
        applies_to_group_ids: opts.appliesToGroupIds ?? [],
        applies_to_user_ids: opts.appliesToUserIds ?? [],
        enabled: opts.enabled ?? true,
      },
    },
  );
  if (!res.ok()) {
    throw new Error(`Create row security policy failed: ${res.status()} ${await res.text()}`);
  }
  return (await res.json()) as CreatedRowSecurityPolicy;
}

export interface CreatedRowLimitPolicy {
  id: string;
  schema_name?: string | null;
  table_name: string;
  max_rows: number;
}

// POST /api/v1/datasources/{id}/row-limit-policies (#934) — caps the rows a SELECT may
// return when it references the table. Requires an ADMIN token. Empty applies-to lists
// apply the policy to everyone; the lowest matching cap wins.
export async function createRowLimitPolicyViaApi(
  request: APIRequestContext,
  adminAccessToken: string,
  datasourceId: string,
  opts: {
    schemaName?: string;
    tableName: string;
    maxRows: number;
    appliesToRoles?: string[];
    appliesToGroupIds?: string[];
    appliesToUserIds?: string[];
    enabled?: boolean;
  },
): Promise<CreatedRowLimitPolicy> {
  const res = await request.post(
    `${apiBase()}/api/v1/datasources/${datasourceId}/row-limit-policies`,
    {
      headers: { Authorization: `Bearer ${adminAccessToken}` },
      data: {
        schema_name: opts.schemaName ?? null,
        table_name: opts.tableName,
        max_rows: opts.maxRows,
        applies_to_roles: opts.appliesToRoles ?? [],
        applies_to_group_ids: opts.appliesToGroupIds ?? [],
        applies_to_user_ids: opts.appliesToUserIds ?? [],
        enabled: opts.enabled ?? true,
      },
    },
  );
  if (!res.ok()) {
    throw new Error(`Create row limit policy failed: ${res.status()} ${await res.text()}`);
  }
  return (await res.json()) as CreatedRowLimitPolicy;
}

export interface CreatedDataBudget {
  id: string;
  name: string;
  max_rows?: number | null;
  max_bytes?: number | null;
  window_minutes: number;
  breach_action: 'REJECT' | 'REQUIRE_REVIEW';
}

// POST /api/v1/datasources/{id}/data-budgets (#942) — bounds the rows / result bytes each
// targeted user may read from the datasource over a rolling window. Requires an ADMIN token.
// Empty applies-to lists apply the budget to every user of the datasource.
export async function createDataBudgetViaApi(
  request: APIRequestContext,
  adminAccessToken: string,
  datasourceId: string,
  opts: {
    name: string;
    maxRows?: number;
    maxBytes?: number;
    windowMinutes?: number;
    breachAction?: 'REJECT' | 'REQUIRE_REVIEW';
    appliesToUserIds?: string[];
  },
): Promise<CreatedDataBudget> {
  const res = await request.post(`${apiBase()}/api/v1/datasources/${datasourceId}/data-budgets`, {
    headers: { Authorization: `Bearer ${adminAccessToken}` },
    data: {
      name: opts.name,
      max_rows: opts.maxRows ?? null,
      max_bytes: opts.maxBytes ?? null,
      window_minutes: opts.windowMinutes ?? 1440,
      breach_action: opts.breachAction ?? 'REQUIRE_REVIEW',
      warn_threshold_percent: null,
      applies_to_roles: [],
      applies_to_group_ids: [],
      applies_to_user_ids: opts.appliesToUserIds ?? [],
      enabled: true,
    },
  });
  if (!res.ok()) {
    throw new Error(`Create data budget failed: ${res.status()} ${await res.text()}`);
  }
  return (await res.json()) as CreatedDataBudget;
}

// PUT /api/v1/admin/users/{id} (AF-380) — sets the admin-editable attribute map
// resolvable in row-security predicates as `:user.<key>`. Requires an ADMIN token.
export async function setUserAttributesViaApi(
  request: APIRequestContext,
  adminAccessToken: string,
  userId: string,
  attributes: Record<string, string>,
): Promise<void> {
  const res = await request.put(`${apiBase()}/api/v1/admin/users/${userId}`, {
    headers: { Authorization: `Bearer ${adminAccessToken}` },
    data: { attributes },
  });
  if (!res.ok()) {
    throw new Error(`Set user attributes failed: ${res.status()} ${await res.text()}`);
  }
}

// POST /api/v1/admin/users — an active user with a known password, in one call. The way to get a
// second user on a stack without Mailcrab, where an invitation could never be accepted.
export async function createUserViaApi(
  request: APIRequestContext,
  accessToken: string,
  payload: { email: string; password: string; display_name?: string; role: string },
): Promise<{ id: string }> {
  const res = await request.post(`${apiBase()}/api/v1/admin/users`, {
    headers: { Authorization: `Bearer ${accessToken}` },
    data: payload,
  });
  if (!res.ok()) {
    throw new Error(`Create user via API failed: ${res.status()} ${await res.text()}`);
  }
  return (await res.json()) as { id: string };
}

export interface InvitedUser {
  id: string;
  email: string;
  role: string;
}

// POST /api/v1/admin/users/invitations — requires an ADMIN token. The
// invitation token itself is NOT returned in the response (the backend emails
// it via Mailcrab), so callers chain this with waitForInviteToken to extract
// the token, then acceptInvitationViaApi to provision the user.
export async function inviteUserViaApi(
  request: APIRequestContext,
  adminAccessToken: string,
  email: string,
  displayName: string,
  // A system-role enum name, or (AF-522) any role via roleId below.
  role: 'ADMIN' | 'REVIEWER' | 'ANALYST' | null,
  roleId?: string,
): Promise<InvitedUser> {
  const res = await request.post(
    `${apiBase()}/api/v1/admin/users/invitations`,
    {
      headers: { Authorization: `Bearer ${adminAccessToken}` },
      data: roleId
        ? { email, display_name: displayName, role_id: roleId }
        : { email, displayName, role },
    },
  );
  if (!res.ok()) {
    throw new Error(`Invite user failed: ${res.status()} ${await res.text()}`);
  }
  return (await res.json()) as InvitedUser;
}

// --- Custom roles (AF-522) ------------------------------------------------

export interface RoleSummary {
  id: string;
  name: string;
  system: boolean;
  permissions: string[];
  assigned_user_count: number;
}

// POST /api/v1/admin/roles — creates a custom role composed from permission
// catalog names. Requires an ADMIN (ROLE_MANAGE) token.
export async function createRoleViaApi(
  request: APIRequestContext,
  adminAccessToken: string,
  name: string,
  permissions: string[],
  description?: string,
): Promise<RoleSummary> {
  const res = await request.post(`${apiBase()}/api/v1/admin/roles`, {
    headers: { Authorization: `Bearer ${adminAccessToken}` },
    data: { name, description: description ?? null, permissions },
  });
  if (!res.ok()) {
    throw new Error(`Create role failed: ${res.status()} ${await res.text()}`);
  }
  return (await res.json()) as RoleSummary;
}

// GET /api/v1/admin/roles — lists system + custom roles for the org.
export async function listRolesViaApi(
  request: APIRequestContext,
  adminAccessToken: string,
): Promise<RoleSummary[]> {
  const res = await request.get(`${apiBase()}/api/v1/admin/roles`, {
    headers: { Authorization: `Bearer ${adminAccessToken}` },
  });
  if (!res.ok()) {
    throw new Error(`List roles failed: ${res.status()} ${await res.text()}`);
  }
  return ((await res.json()) as { roles: RoleSummary[] }).roles;
}

// DELETE /api/v1/admin/roles/{id} — best-effort cleanup (swallows 404/409).
export async function deleteRoleViaApi(
  request: APIRequestContext,
  adminAccessToken: string,
  id: string,
): Promise<void> {
  const res = await request.delete(`${apiBase()}/api/v1/admin/roles/${id}`, {
    headers: { Authorization: `Bearer ${adminAccessToken}` },
  });
  if (!res.ok() && res.status() !== 404 && res.status() !== 409) {
    // eslint-disable-next-line no-console
    console.warn(`Role cleanup (${id}) returned ${res.status()}: ${await res.text()}`);
  }
}

// GET /api/v1/admin/users — finds a provisioned user by email so callers can
// resolve the UUID needed for permission grants after invite + accept. Requires
// an ADMIN token. Mirrors the inline `userLookup` in row-security-policies.spec.
export async function findUserByEmailViaApi(
  request: APIRequestContext,
  adminAccessToken: string,
  email: string,
): Promise<InvitedUser> {
  // The endpoint has no email filter and caps `size` at 100, so page through:
  // the long-lived parallel-suite database accumulates well over one page of
  // invited users between stack:down cycles.
  for (let pageNo = 0; pageNo < 50; pageNo++) {
    const res = await request.get(
      `${apiBase()}/api/v1/admin/users?size=100&page=${pageNo}`,
      { headers: { Authorization: `Bearer ${adminAccessToken}` } },
    );
    if (!res.ok()) {
      throw new Error(`List users failed: ${res.status()} ${await res.text()}`);
    }
    const body = (await res.json()) as { content: InvitedUser[] };
    const found = body.content.find((u) => u.email === email);
    if (found) return found;
    if (body.content.length < 100) break;
  }
  throw new Error(`User ${email} not found after invitation`);
}

// POST /api/v1/auth/invitations/{token}/accept — public endpoint, no auth. The
// backend creates the user with the password as their LOCAL credential.
export async function acceptInvitationViaApi(
  request: APIRequestContext,
  token: string,
  password: string,
  displayName?: string,
): Promise<void> {
  const res = await request.post(
    `${apiBase()}/api/v1/auth/invitations/${token}/accept`,
    {
      data: displayName ? { password, displayName } : { password },
    },
  );
  if (!res.ok()) {
    throw new Error(`Accept invitation failed: ${res.status()} ${await res.text()}`);
  }
}

export interface ReviewPlanApprover {
  /** A system role name or a custom role's name (AF-522). */
  role?: string;
  userId?: string;
  stage: number;
}

export interface CreatedReviewPlan {
  id: string;
  name: string;
}

// POST /api/v1/review-plans — required by approval flows. Without a plan
// attached to the datasource, only a REVIEW_OVERRIDE holder (ADMIN) can see
// and decide the query (#1517), and never their own submission. Default
// approver is a single ADMIN at stage 1 with min_approvals_required=1; the
// timeout default mirrors the server-side default for clarity.
export async function createReviewPlanViaApi(
  request: APIRequestContext,
  adminAccessToken: string,
  opts: {
    name?: string;
    description?: string;
    approvers?: ReviewPlanApprover[];
    requiresHumanApproval?: boolean;
    minApprovalsRequired?: number;
    approvalTimeoutHours?: number;
  } = {},
): Promise<CreatedReviewPlan> {
  const body = {
    name: opts.name ?? `E2E Review Plan ${Date.now()}`,
    description: opts.description ?? 'created by helpers/datasources.ts for e2e',
    requires_ai_review: false,
    requires_human_approval: opts.requiresHumanApproval ?? true,
    min_approvals_required: opts.minApprovalsRequired ?? 1,
    approval_timeout_hours: opts.approvalTimeoutHours ?? 24,
    auto_approve_reads: false,
    notify_channels: [],
    approvers: (opts.approvers ?? [{ role: 'ADMIN', stage: 1 }]).map((a) => ({
      user_id: a.userId ?? null,
      role: a.role ?? null,
      stage: a.stage,
    })),
  };
  const res = await request.post(`${apiBase()}/api/v1/review-plans`, {
    headers: { Authorization: `Bearer ${adminAccessToken}` },
    data: body,
  });
  if (!res.ok()) {
    throw new Error(`Create review plan failed: ${res.status()} ${await res.text()}`);
  }
  return (await res.json()) as CreatedReviewPlan;
}

// DELETE /api/v1/review-plans/{id} — best-effort `afterAll` cleanup, same
// shape as deleteDatasource(). Tolerates 404 (already gone) and 409
// (REVIEW_PLAN_IN_USE — happens when a soft-deleted datasource still holds
// the binding row; the next `stack:down -v` clears it). Both are logged as
// warnings rather than thrown so a single bad row doesn't fail the suite.
export async function deleteReviewPlanViaApi(
  request: APIRequestContext,
  accessToken: string,
  id: string,
): Promise<void> {
  const res = await request.delete(`${apiBase()}/api/v1/review-plans/${id}`, {
    headers: { Authorization: `Bearer ${accessToken}` },
  });
  if (!res.ok() && res.status() !== 404 && res.status() !== 409) {
    // eslint-disable-next-line no-console
    console.warn(
      `Review plan cleanup (${id}) returned ${res.status()}: ${await res.text()}`,
    );
  }
}

// POST /api/v1/datasources/{id} updates not exposed today, so the spec
// triggers DATASOURCE_UNAVAILABLE by DELETEing the row between approval and
// execute. Kept here so the lifecycle helpers all live in one place.

interface MailcrabSummary {
  id: string;
  to?: Array<{ email?: string } | string>;
}

interface MailcrabMessage extends MailcrabSummary {
  text?: string;
  html?: string;
}

function recipientMatches(summary: MailcrabSummary, recipient: string): boolean {
  if (!summary.to) return false;
  return summary.to.some((entry) => {
    if (typeof entry === 'string') {
      return entry.toLowerCase().includes(recipient.toLowerCase());
    }
    return entry.email?.toLowerCase() === recipient.toLowerCase();
  });
}

// Drop every captured email. SERIAL-PROJECT ONLY: the mailbox is shared by
// the whole stack, so a purge destroys emails a concurrently-running spec is
// still polling for. Parallel-project specs don't need it — every invite
// recipient is a run-unique random address, so waitForInviteToken's recipient
// filter can never match another spec's (or a previous run's) mail.
export async function purgeMailcrab(request: APIRequestContext): Promise<void> {
  const res = await request.post(`${mailcrabBase()}/api/delete-all`);
  if (!res.ok() && res.status() !== 404) {
    throw new Error(`Mailcrab purge failed: ${res.status()} ${await res.text()}`);
  }
}

/**
 * Every email Mailcrab holds for `recipient`, HTML and text body joined. Reads only: the mailbox is
 * shared by all specs, so a parallel spec looks at its own user's mail instead of purging.
 */
export async function listMailBodies(
  request: APIRequestContext,
  recipient: string,
): Promise<string[]> {
  const listRes = await request.get(`${mailcrabBase()}/api/messages`);
  if (!listRes.ok()) {
    throw new Error(`Mailcrab list failed: ${listRes.status()} ${await listRes.text()}`);
  }
  const mine = ((await listRes.json()) as MailcrabSummary[]).filter((m) =>
    recipientMatches(m, recipient),
  );
  return Promise.all(
    mine.map(async ({ id }) => {
      const res = await request.get(`${mailcrabBase()}/api/message/${id}`);
      if (!res.ok()) {
        throw new Error(`Mailcrab message ${id} failed: ${res.status()} ${await res.text()}`);
      }
      const detail = (await res.json()) as MailcrabMessage;
      return `${detail.html ?? ''}\n${detail.text ?? ''}`;
    }),
  );
}

// Polls Mailcrab for the most recent email addressed to `recipient` and
// extracts the one-time invitation token from the `/invite/{token}` URL in
// the body.
export async function waitForInviteToken(
  request: APIRequestContext,
  recipient: string,
  timeoutMs = 15_000,
): Promise<string> {
  const deadline = Date.now() + timeoutMs;
  let lastError = '';
  while (Date.now() < deadline) {
    const listRes = await request.get(`${mailcrabBase()}/api/messages`);
    if (listRes.ok()) {
      const summaries = (await listRes.json()) as MailcrabSummary[];
      const match = [...summaries]
        .reverse()
        .find((m) => recipientMatches(m, recipient));
      if (match) {
        const detailRes = await request.get(
          `${mailcrabBase()}/api/message/${match.id}`,
        );
        if (detailRes.ok()) {
          const detail = (await detailRes.json()) as MailcrabMessage;
          const body = `${detail.text ?? ''}\n${detail.html ?? ''}`;
          const m = body.match(INVITE_URL_REGEX);
          if (m) return m[1];
          lastError = `Email found for ${recipient} but no invite token URL in body`;
        } else {
          lastError = `Mailcrab GET /api/message/${match.id} returned ${detailRes.status()}`;
        }
      } else {
        lastError = `No Mailcrab message addressed to ${recipient} yet (${summaries.length} total)`;
      }
    } else {
      lastError = `Mailcrab GET /api/messages returned ${listRes.status()}`;
    }
    await new Promise((resolve) => setTimeout(resolve, 250));
  }
  throw new Error(`Timed out waiting for invitation email: ${lastError}`);
}

// ── Attestation campaigns (AF-384) ──────────────────────────────────────────

export interface CreatedAttestationCampaign {
  id: string;
  name: string;
  status: string;
  scope: string;
  total_items: number;
}

export interface AttestationItemSummary {
  id: string;
  subject_user_email: string;
  permission_id: string;
  decision: string;
  // #1084 row-limit evidence
  row_limit_override: number | null;
  effective_row_limit: number | null;
  row_limit_source: string | null;
  // #1328 connector items
  connector_id: string | null;
  connector_name: string | null;
  allowed_operations: string[];
  removed_operations: string[];
}

// POST /api/v1/admin/attestation-campaigns — creates a SCHEDULED campaign.
// Requires an ADMIN token. Defaults to an ORGANIZATION scope; pass scope
// 'DATASOURCE' together with datasourceId to scope it to one datasource, or
// 'CONNECTOR' together with connectorId to scope it to one API connector (#1328). The
// scheduled-open / due timestamps default to now-ish / +14d so a freshly
// created campaign can be opened immediately.
export async function createAttestationCampaignViaApi(
  request: APIRequestContext,
  adminAccessToken: string,
  opts: {
    name: string;
    scope?: 'ORGANIZATION' | 'DATASOURCE' | 'CONNECTOR' | 'ORGANIZATION_CONNECTORS';
    datasourceId?: string;
    connectorId?: string;
    pendingDefault?: 'KEEP' | 'REVOKE';
    scheduledOpenAt?: string;
    dueAt?: string;
    description?: string;
  },
): Promise<CreatedAttestationCampaign> {
  const now = Date.now();
  const body = {
    name: opts.name,
    description: opts.description ?? 'created by helpers/datasources.ts for e2e',
    scope: opts.scope ?? 'ORGANIZATION',
    datasource_id: opts.scope === 'DATASOURCE' ? (opts.datasourceId ?? null) : null,
    connector_id: opts.scope === 'CONNECTOR' ? (opts.connectorId ?? null) : null,
    pending_default: opts.pendingDefault ?? 'KEEP',
    scheduled_open_at: opts.scheduledOpenAt ?? new Date(now + 60_000).toISOString(),
    due_at: opts.dueAt ?? new Date(now + 14 * 86_400_000).toISOString(),
  };
  const res = await request.post(`${apiBase()}/api/v1/admin/attestation-campaigns`, {
    headers: { Authorization: `Bearer ${adminAccessToken}` },
    data: body,
  });
  if (!res.ok()) {
    throw new Error(`Create attestation campaign failed: ${res.status()} ${await res.text()}`);
  }
  return (await res.json()) as CreatedAttestationCampaign;
}

// POST /api/v1/admin/attestation-campaigns/{id}/open — opens a SCHEDULED
// campaign immediately, snapshotting matching grants into items. Idempotent.
export async function openAttestationCampaignViaApi(
  request: APIRequestContext,
  adminAccessToken: string,
  id: string,
): Promise<CreatedAttestationCampaign> {
  const res = await request.post(
    `${apiBase()}/api/v1/admin/attestation-campaigns/${id}/open`,
    { headers: { Authorization: `Bearer ${adminAccessToken}` } },
  );
  if (!res.ok()) {
    throw new Error(`Open attestation campaign failed: ${res.status()} ${await res.text()}`);
  }
  return (await res.json()) as CreatedAttestationCampaign;
}

// GET /api/v1/admin/attestation-campaigns/{id}/items — lists the snapshotted
// items of a campaign (ADMIN token).
export async function listAttestationItemsViaApi(
  request: APIRequestContext,
  adminAccessToken: string,
  id: string,
): Promise<AttestationItemSummary[]> {
  const res = await request.get(
    `${apiBase()}/api/v1/admin/attestation-campaigns/${id}/items?size=100`,
    { headers: { Authorization: `Bearer ${adminAccessToken}` } },
  );
  if (!res.ok()) {
    throw new Error(`List attestation items failed: ${res.status()} ${await res.text()}`);
  }
  const body = (await res.json()) as { content: AttestationItemSummary[] };
  return body.content;
}

// GET /api/v1/admin/attestation-campaigns/{id}/evidence.csv — fetches the CSV
// evidence export as text (ADMIN or AUDITOR token). Returns the raw body so the
// spec can assert it contains the subject emails.
export async function exportAttestationEvidenceCsvViaApi(
  request: APIRequestContext,
  accessToken: string,
  id: string,
): Promise<{ contentType: string; body: string }> {
  const res = await request.get(
    `${apiBase()}/api/v1/admin/attestation-campaigns/${id}/evidence.csv`,
    // Accept text/csv to match the endpoint's `produces` (the request context's default
    // Accept: application/json would otherwise fail content negotiation); browsers / curl /
    // the frontend's axios all send */* and work the same way.
    { headers: { Authorization: `Bearer ${accessToken}`, Accept: 'text/csv' } },
  );
  if (!res.ok()) {
    throw new Error(`Export attestation evidence failed: ${res.status()} ${await res.text()}`);
  }
  return {
    contentType: res.headers()['content-type'] ?? '',
    body: await res.text(),
  };
}

// ── Data Lifecycle Manager (AF-499) ──────────────────────────────────────────

export interface CreatedRetentionPolicy {
  id: string;
  name: string;
  action: string;
}

// POST /api/v1/lifecycle/policies — admin-only retention policy.
export async function createRetentionPolicyViaApi(
  request: APIRequestContext,
  adminAccessToken: string,
  datasourceId: string,
  opts: {
    name?: string;
    targetTable?: string;
    timestampColumn?: string;
    retentionWindow?: string;
    action?: 'HARD_DELETE' | 'SOFT_DELETE' | 'PSEUDONYMIZE';
  } = {},
): Promise<CreatedRetentionPolicy> {
  const res = await request.post(`${apiBase()}/api/v1/lifecycle/policies`, {
    headers: { Authorization: `Bearer ${adminAccessToken}` },
    data: {
      datasource_id: datasourceId,
      name: opts.name ?? `E2E Retention ${Date.now()}`,
      target_table: opts.targetTable ?? 'orders',
      timestamp_column: opts.timestampColumn ?? 'created_at',
      retention_window: opts.retentionWindow ?? 'P30D',
      action: opts.action ?? 'HARD_DELETE',
      enabled: true,
    },
  });
  if (!res.ok()) {
    throw new Error(`Create retention policy failed: ${res.status()} ${await res.text()}`);
  }
  return (await res.json()) as CreatedRetentionPolicy;
}

export interface CreatedErasureRequest {
  id: string;
  subject_identifier: string;
  status: string;
}

// POST /api/v1/lifecycle/erasure-requests — self-service erasure request.
export async function submitErasureViaApi(
  request: APIRequestContext,
  accessToken: string,
  datasourceId: string,
  subjectIdentifier: string,
  reason = 'GDPR right to erasure',
): Promise<CreatedErasureRequest> {
  const res = await request.post(`${apiBase()}/api/v1/lifecycle/erasure-requests`, {
    headers: { Authorization: `Bearer ${accessToken}` },
    data: {
      datasource_id: datasourceId,
      subject_type: 'EMAIL',
      subject_identifier: subjectIdentifier,
      reason,
    },
  });
  if (!res.ok()) {
    throw new Error(`Submit erasure failed: ${res.status()} ${await res.text()}`);
  }
  return (await res.json()) as CreatedErasureRequest;
}

// GET /api/v1/lifecycle/erasure-requests/{id}, polled as the submitter. Scope detection moves a
// new request to PENDING_REVIEW on another thread, and only then can it be decided.
export async function waitForErasureStatusViaApi(
  request: APIRequestContext,
  accessToken: string,
  erasureId: string,
  expected: string,
  timeoutMs = 30_000,
): Promise<void> {
  const deadline = Date.now() + timeoutMs;
  let last = '';
  while (Date.now() < deadline) {
    const res = await request.get(`${apiBase()}/api/v1/lifecycle/erasure-requests/${erasureId}`, {
      headers: { Authorization: `Bearer ${accessToken}` },
    });
    if (res.ok()) {
      last = ((await res.json()) as { status: string }).status;
      if (last === expected) return;
    } else {
      last = `HTTP ${res.status()}`;
    }
    await new Promise((resolve) => setTimeout(resolve, 250));
  }
  throw new Error(
    `Erasure request ${erasureId} did not reach ${expected} within ${timeoutMs}ms (last seen: ${last || '<no response>'})`,
  );
}

// POST /api/v1/lifecycle/erasure-reviews/{id}/approve — needs ERASURE_REVIEW and may never be the
// submitter. On a datasource with no review plan an admin is the approver.
export async function approveErasureViaApi(
  request: APIRequestContext,
  accessToken: string,
  erasureId: string,
): Promise<void> {
  const res = await request.post(
    `${apiBase()}/api/v1/lifecycle/erasure-reviews/${erasureId}/approve`,
    { headers: { Authorization: `Bearer ${accessToken}` }, data: {} },
  );
  if (!res.ok()) {
    throw new Error(`Approve erasure failed: ${res.status()} ${await res.text()}`);
  }
}

// --- Over-provisioned access report (#625) ---

export interface OverProvisionedGrantRow {
  id: string;
  resource_kind: 'DATASOURCE' | 'API_CONNECTOR';
  resource_name: string;
  user_email: string;
  granted_target_count: number | null;
  used_target_count: number;
  usage_count: number;
  days_since_last_use: number | null;
  recommendation: string;
}

export async function listOverProvisionedGrantsViaApi(
  request: APIRequestContext,
  accessToken: string,
  params: Record<string, string> = {},
): Promise<{ content: OverProvisionedGrantRow[]; total_elements: number }> {
  const query = new URLSearchParams(params).toString();
  const res = await request.get(
    `${apiBase()}/api/v1/admin/over-provisioned-access${query ? `?${query}` : ''}`,
    { headers: { Authorization: `Bearer ${accessToken}` } },
  );
  if (!res.ok()) {
    throw new Error(`List over-provisioned access failed: ${res.status()} ${await res.text()}`);
  }
  return res.json();
}

// #968 — the privileged-access report: one row per identity that can reach data with no
// permission row (QUERY_ADMIN holders, break-glass grantees). Gated on
// DATASOURCE_PERMISSION_MANAGE or ACCESS_USAGE_REPORT_VIEW — ADMIN and AUDITOR by default.
export interface PrivilegedAccessRow {
  user_id: string;
  email: string;
  role_name: string | null;
  system_role: boolean;
  bypass_kinds: string[];
  query_admin: { role_id: string | null; role_name: string | null; system_role: boolean } | null;
  break_glass_grants: Array<{
    datasource_id: string;
    datasource_name: string;
    source_kind: string;
    group_name: string | null;
    expires_at: string | null;
  }>;
  evidence: {
    submitted_query_count: number;
    last_submitted_at: string | null;
    break_glass_execution_count: number;
    last_break_glass_at: string | null;
  };
}

export async function listPrivilegedAccessViaApi(
  request: APIRequestContext,
  accessToken: string,
  params: Record<string, string> = {},
): Promise<{ content: PrivilegedAccessRow[]; total_elements: number }> {
  const query = new URLSearchParams(params).toString();
  const res = await request.get(
    `${apiBase()}/api/v1/admin/privileged-access${query ? `?${query}` : ''}`,
    { headers: { Authorization: `Bearer ${accessToken}` } },
  );
  if (!res.ok()) {
    throw new Error(`List privileged access failed: ${res.status()} ${await res.text()}`);
  }
  return res.json();
}

export async function exportOverProvisionedCsvViaApi(
  request: APIRequestContext,
  accessToken: string,
): Promise<{ contentType: string; disposition: string; truncated: string; body: string }> {
  const res = await request.get(`${apiBase()}/api/v1/admin/over-provisioned-access/export.csv`, {
    // Accept text/csv to match the endpoint's `produces` — the request context defaults to
    // application/json, which would fail content negotiation.
    headers: { Authorization: `Bearer ${accessToken}`, Accept: 'text/csv' },
  });
  if (!res.ok()) {
    throw new Error(`Export over-provisioned access failed: ${res.status()} ${await res.text()}`);
  }
  return {
    contentType: res.headers()['content-type'] ?? '',
    disposition: res.headers()['content-disposition'] ?? '',
    truncated: res.headers()['x-accessflow-export-truncated'] ?? '',
    body: await res.text(),
  };
}

/**
 * Mints a personal API key for the caller and returns the raw token (shown once).
 * CI-facing endpoints authenticate with `X-API-Key: <rawKey>`, so a spec that wants to
 * exercise the machine path rather than a bearer JWT seeds one through this.
 */
export async function createApiKeyViaApi(
  request: APIRequestContext,
  accessToken: string,
  name: string,
): Promise<{ id: string; rawKey: string }> {
  const res = await request.post(`${apiBase()}/api/v1/me/api-keys`, {
    headers: { Authorization: `Bearer ${accessToken}` },
    data: { name },
  });
  if (!res.ok()) {
    throw new Error(`Create API key failed: ${res.status()} ${await res.text()}`);
  }
  const body = (await res.json()) as { api_key: { id: string }; raw_key: string };
  return { id: body.api_key.id, rawKey: body.raw_key };
}

/** Best-effort key revocation for afterAll — a personal key has no expiry by default. */
export async function revokeApiKeyViaApi(
  request: APIRequestContext,
  accessToken: string,
  id: string,
): Promise<void> {
  const res = await request.delete(`${apiBase()}/api/v1/me/api-keys/${id}`, {
    headers: { Authorization: `Bearer ${accessToken}` },
  });
  if (!res.ok() && res.status() !== 404) {
    // eslint-disable-next-line no-console
    console.warn(`API key cleanup skipped: ${res.status()} ${await res.text()}`);
  }
}

export interface CreatedRoutingPolicy {
  id: string;
  name: string;
}

/** POST /admin/routing-policies. `body` is the raw snake_case request body. */
export async function createRoutingPolicyViaApi(
  request: APIRequestContext,
  accessToken: string,
  body: Record<string, unknown>,
): Promise<CreatedRoutingPolicy> {
  const res = await request.post(`${apiBase()}/api/v1/admin/routing-policies`, {
    headers: { Authorization: `Bearer ${accessToken}` },
    data: body,
  });
  if (!res.ok()) {
    throw new Error(`Create routing policy failed: ${res.status()} ${await res.text()}`);
  }
  return (await res.json()) as CreatedRoutingPolicy;
}

/** Best-effort cleanup — never fails the spec. */
export async function deleteRoutingPolicyViaApi(
  request: APIRequestContext,
  accessToken: string,
  id: string,
): Promise<void> {
  await request.delete(`${apiBase()}/api/v1/admin/routing-policies/${id}`, {
    headers: { Authorization: `Bearer ${accessToken}` },
  });
}

/**
 * Total query requests on a datasource (admin sees all). The list endpoint binds the filter as
 * camelCase `datasourceId` — a snake_case `datasource_id` is silently ignored and counts everything.
 */
export async function countQueriesViaApi(
  request: APIRequestContext,
  accessToken: string,
  datasourceId: string,
): Promise<number> {
  const res = await request.get(
    `${apiBase()}/api/v1/queries?${new URLSearchParams({ datasourceId, size: '1' })}`,
    { headers: { Authorization: `Bearer ${accessToken}` } },
  );
  if (!res.ok()) {
    throw new Error(`List queries failed: ${res.status()} ${await res.text()}`);
  }
  return ((await res.json()) as { total_elements: number }).total_elements;
}

export interface BreakGlassExecution {
  /** The executed query request. */
  id: string;
  /** The retro-review the execution opened. */
  event_id: string;
  status: string;
}

// POST /api/v1/queries/break-glass — submits and runs a query on the emergency path (AF-385).
// The caller needs a can_break_glass grant on the datasource, admins included.
export async function breakGlassViaApi(
  request: APIRequestContext,
  accessToken: string,
  datasourceId: string,
  sql: string,
  justification: string,
): Promise<BreakGlassExecution> {
  const res = await request.post(`${apiBase()}/api/v1/queries/break-glass`, {
    headers: { Authorization: `Bearer ${accessToken}` },
    data: { datasource_id: datasourceId, sql, justification },
  });
  if (!res.ok()) {
    throw new Error(`Break-glass execution failed: ${res.status()} ${await res.text()}`);
  }
  return (await res.json()) as BreakGlassExecution;
}

/**
 * POST /api/v1/admin/break-glass/{id}/acknowledge — closes a retro-review. Best-effort cleanup:
 * never fails the spec. The caller must not be the user who broke glass.
 */
export async function acknowledgeBreakGlassEventViaApi(
  request: APIRequestContext,
  adminAccessToken: string,
  eventId: string,
): Promise<void> {
  const res = await request.post(
    `${apiBase()}/api/v1/admin/break-glass/${eventId}/acknowledge`,
    {
      headers: { Authorization: `Bearer ${adminAccessToken}` },
      data: { comment: 'e2e cleanup' },
    },
  );
  if (!res.ok() && res.status() !== 404 && res.status() !== 409) {
    // eslint-disable-next-line no-console
    console.warn(`Break-glass cleanup (${eventId}) returned ${res.status()}: ${await res.text()}`);
  }
}

// POST /api/v1/datasources/{id}/reviewers — names a user as a datasource-scoped reviewer. Once a
// datasource has one, only its scoped reviewers may attest its grants, and they are who a
// campaign over it notifies (besides the org admins).
export async function addDatasourceReviewerViaApi(
  request: APIRequestContext,
  adminAccessToken: string,
  datasourceId: string,
  userId: string,
): Promise<void> {
  const res = await request.post(`${apiBase()}/api/v1/datasources/${datasourceId}/reviewers`, {
    headers: { Authorization: `Bearer ${adminAccessToken}` },
    data: { user_id: userId },
  });
  if (!res.ok()) {
    throw new Error(`Add datasource reviewer failed: ${res.status()} ${await res.text()}`);
  }
}

export interface InboxNotification {
  id: string;
  event_type: string;
  payload: Record<string, unknown>;
}

/**
 * Polls GET /api/v1/notifications until the caller's inbox holds a row `matches` accepts.
 * In-app rows are written by an asynchronous listener after the triggering request has already
 * answered, so a spec that opens the bell straight away may open it too early.
 */
export async function waitForNotificationViaApi(
  request: APIRequestContext,
  accessToken: string,
  matches: (notification: InboxNotification) => boolean,
  timeoutMs = 15_000,
): Promise<InboxNotification> {
  const deadline = Date.now() + timeoutMs;
  for (;;) {
    const res = await request.get(`${apiBase()}/api/v1/notifications?size=100`, {
      headers: { Authorization: `Bearer ${accessToken}` },
    });
    if (!res.ok()) {
      throw new Error(`List notifications failed: ${res.status()} ${await res.text()}`);
    }
    const found = ((await res.json()) as { content: InboxNotification[] }).content.find(matches);
    if (found) return found;
    if (Date.now() > deadline) {
      throw new Error(`No matching notification within ${timeoutMs}ms`);
    }
    await new Promise((resolve) => setTimeout(resolve, 250));
  }
}
