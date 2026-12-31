import type { APIRequestContext } from '@playwright/test';
import { apiBase } from './datasources';

export interface CreatedApiConnector {
  id: string;
  name: string;
}

/** Creates a minimal REST connector (no schema, no auth) for API-call group members (#559). */
export async function createApiConnectorViaApi(
  request: APIRequestContext,
  token: string,
  options: {
    name: string;
    baseUrl?: string;
    aiAnalysisEnabled?: boolean;
    reviewPlanId?: string;
    /** Omitted → the backend default: only writes need a review. */
    requireReviewReads?: boolean;
  },
): Promise<CreatedApiConnector> {
  const res = await request.post(`${apiBase()}/api/v1/api-connectors`, {
    headers: { Authorization: `Bearer ${token}` },
    data: {
      name: options.name,
      protocol: 'REST',
      base_url: options.baseUrl ?? 'http://backend:8080',
      auth_method: 'NONE',
      // Omitted → backend defaults to true. Pass false when a spec drives the
      // settings form of a connector that has no AI config assigned (AF-579).
      ...(options.aiAnalysisEnabled === undefined
        ? {}
        : { ai_analysis_enabled: options.aiAnalysisEnabled }),
      // Routes connector reviews — and JIT access requests (AF-567) — through the plan.
      ...(options.reviewPlanId === undefined ? {} : { review_plan_id: options.reviewPlanId }),
      ...(options.requireReviewReads === undefined
        ? {}
        : { require_review_reads: options.requireReviewReads }),
    },
  });
  if (!res.ok()) {
    throw new Error(`Create API connector failed: ${res.status()} ${await res.text()}`);
  }
  const body = (await res.json()) as { id: string; name: string };
  return { id: body.id, name: body.name };
}

/** Uploads an inline schema document so the connector exposes an operation catalog (AF-567). */
export async function uploadApiSchemaViaApi(
  request: APIRequestContext,
  token: string,
  connectorId: string,
  options: { schemaType?: string; rawContent: string },
): Promise<void> {
  const res = await request.post(`${apiBase()}/api/v1/api-connectors/${connectorId}/schemas`, {
    headers: { Authorization: `Bearer ${token}` },
    data: {
      schema_type: options.schemaType ?? 'OPENAPI',
      raw_content: options.rawContent,
    },
  });
  if (!res.ok()) {
    throw new Error(`Upload API schema failed: ${res.status()} ${await res.text()}`);
  }
}

export interface ApiSchemaSummary {
  id: string;
  operation_count: number;
  total_operation_count: number;
  operation_filter: Record<string, unknown> | null;
}

/** Lists the connector's uploaded schemas, newest first, as the backend serializes them (AF-614). */
export async function listApiSchemasViaApi(
  request: APIRequestContext,
  token: string,
  connectorId: string,
): Promise<ApiSchemaSummary[]> {
  const res = await request.get(`${apiBase()}/api/v1/api-connectors/${connectorId}/schemas`, {
    headers: { Authorization: `Bearer ${token}` },
  });
  if (!res.ok()) {
    throw new Error(`List API schemas failed: ${res.status()} ${await res.text()}`);
  }
  return (await res.json()) as ApiSchemaSummary[];
}

export async function deleteApiConnectorViaApi(
  request: APIRequestContext,
  token: string,
  connectorId: string,
): Promise<void> {
  const res = await request.delete(`${apiBase()}/api/v1/api-connectors/${connectorId}`, {
    headers: { Authorization: `Bearer ${token}` },
  });
  if (!res.ok() && res.status() !== 404) {
    throw new Error(`Delete API connector failed: ${res.status()} ${await res.text()}`);
  }
}

/** Resolves the caller's own user id from their token via GET /api/v1/me (#567). */
export async function getCurrentUserIdViaApi(
  request: APIRequestContext,
  token: string,
): Promise<string> {
  const res = await request.get(`${apiBase()}/api/v1/me`, {
    headers: { Authorization: `Bearer ${token}` },
  });
  if (!res.ok()) {
    throw new Error(`Get current user failed: ${res.status()} ${await res.text()}`);
  }
  const body = (await res.json()) as { id: string };
  return body.id;
}

/** Grants a user read/write access on a connector so they can submit governed API calls (#567). */
export async function grantApiConnectorPermissionViaApi(
  request: APIRequestContext,
  token: string,
  connectorId: string,
  userId: string,
  options: { canRead?: boolean; canWrite?: boolean; allowedOperations?: string[] },
): Promise<void> {
  const res = await request.post(`${apiBase()}/api/v1/api-connectors/${connectorId}/permissions`, {
    headers: { Authorization: `Bearer ${token}` },
    // can_break_glass is a primitive boolean on the backend DTO; omitting it
    // deserializes as null and fails (FAIL_ON_NULL_FOR_PRIMITIVES), so send all three.
    data: {
      user_id: userId,
      can_read: options.canRead ?? false,
      can_write: options.canWrite ?? false,
      can_break_glass: false,
      ...(options.allowedOperations === undefined
        ? {}
        : { allowed_operations: options.allowedOperations }),
    },
  });
  if (!res.ok()) {
    throw new Error(`Grant API connector permission failed: ${res.status()} ${await res.text()}`);
  }
}

/** Lists a connector's direct user grants as the backend serializes them (#1328). */
export async function listApiConnectorPermissionsViaApi(
  request: APIRequestContext,
  token: string,
  connectorId: string,
): Promise<Array<{ id: string; user_id: string; allowed_operations: string[] | null }>> {
  const res = await request.get(`${apiBase()}/api/v1/api-connectors/${connectorId}/permissions`, {
    headers: { Authorization: `Bearer ${token}` },
  });
  if (!res.ok()) {
    throw new Error(`List API connector permissions failed: ${res.status()} ${await res.text()}`);
  }
  return (await res.json()) as Array<{
    id: string;
    user_id: string;
    allowed_operations: string[] | null;
  }>;
}

export interface SubmittedApiRequest {
  id: string;
  status: string;
}

/** Submits a governed API call; a write op against a default connector lands in PENDING_REVIEW (#567). */
export async function submitApiRequestViaApi(
  request: APIRequestContext,
  token: string,
  options: {
    connectorId: string;
    verb: string;
    requestPath: string;
    /** The catalog operation this call is. A call that names none always goes to review. */
    operationId?: string;
    justification?: string;
    headers?: Record<string, string>;
    /** Repeats the call until the end time (#979); the server refuses it together with a schedule. */
    recurrence?: { rule: string; until: string };
  },
): Promise<SubmittedApiRequest> {
  const res = await request.post(`${apiBase()}/api/v1/api-requests`, {
    headers: { Authorization: `Bearer ${token}` },
    data: {
      connector_id: options.connectorId,
      verb: options.verb,
      request_path: options.requestPath,
      justification: options.justification ?? null,
      ...(options.operationId === undefined ? {} : { operation_id: options.operationId }),
      ...(options.headers === undefined ? {} : { request_headers: options.headers }),
      ...(options.recurrence === undefined
        ? {}
        : {
            recurrence_rule: options.recurrence.rule,
            recurrence_until: options.recurrence.until,
          }),
    },
  });
  if (!res.ok()) {
    throw new Error(`Submit API request failed: ${res.status()} ${await res.text()}`);
  }
  const body = (await res.json()) as { id: string; status: string };
  return { id: body.id, status: body.status };
}

/** Polls GET /api/v1/api-requests/{id} until it reaches the wanted status (routing is async, #567). */
export async function waitForApiRequestStatus(
  request: APIRequestContext,
  token: string,
  requestId: string,
  wanted: string,
  timeoutMs = 15_000,
): Promise<void> {
  const deadline = Date.now() + timeoutMs;
  let last = '';
  while (Date.now() < deadline) {
    const res = await request.get(`${apiBase()}/api/v1/api-requests/${requestId}`, {
      headers: { Authorization: `Bearer ${token}` },
    });
    if (res.ok()) {
      last = ((await res.json()) as { status: string }).status;
      if (last === wanted) return;
    }
    await new Promise((r) => setTimeout(r, 400));
  }
  throw new Error(`API request ${requestId} never reached ${wanted} (last=${last})`);
}

/** Polls until routing has settled the request out of PENDING_AI and returns the status it landed on (#888). */
export async function waitForApiRequestRouted(
  request: APIRequestContext,
  token: string,
  requestId: string,
  timeoutMs = 15_000,
): Promise<string> {
  const deadline = Date.now() + timeoutMs;
  let last = '';
  while (Date.now() < deadline) {
    const res = await request.get(`${apiBase()}/api/v1/api-requests/${requestId}`, {
      headers: { Authorization: `Bearer ${token}` },
    });
    if (res.ok()) {
      last = ((await res.json()) as { status: string }).status;
      if (last !== 'PENDING_AI') return last;
    }
    await new Promise((r) => setTimeout(r, 400));
  }
  throw new Error(`API request ${requestId} never left PENDING_AI (last=${last})`);
}

/** Approves a PENDING_REVIEW API request as a reviewer who did not submit it (#888). */
export async function approveApiReviewViaApi(
  request: APIRequestContext,
  token: string,
  requestId: string,
): Promise<void> {
  const res = await request.post(`${apiBase()}/api/v1/api-reviews/${requestId}/approve`, {
    headers: { Authorization: `Bearer ${token}` },
    data: { comment: null },
  });
  if (!res.ok()) {
    throw new Error(`Approve API request failed: ${res.status()} ${await res.text()}`);
  }
}

export async function rejectApiReviewViaApi(
  request: APIRequestContext,
  token: string,
  requestId: string,
  comment: string,
): Promise<void> {
  const res = await request.post(`${apiBase()}/api/v1/api-reviews/${requestId}/reject`, {
    headers: { Authorization: `Bearer ${token}` },
    data: { comment },
  });
  if (!res.ok()) {
    throw new Error(`Reject API request failed: ${res.status()} ${await res.text()}`);
  }
}

/** Executes an APPROVED API request as its submitter and returns the post-execution status (#888). */
export async function executeApiRequestViaApi(
  request: APIRequestContext,
  token: string,
  requestId: string,
): Promise<string> {
  const res = await request.post(`${apiBase()}/api/v1/api-requests/${requestId}/execute`, {
    headers: { Authorization: `Bearer ${token}` },
  });
  if (!res.ok()) {
    throw new Error(`Execute API request failed: ${res.status()} ${await res.text()}`);
  }
  return ((await res.json()) as { status: string }).status;
}

export interface ApiConnectorHealthSnapshot {
  status: 'UNKNOWN' | 'HEALTHY' | 'UNHEALTHY';
  last_probe_at?: string;
  health_check_interval_minutes?: number;
}

/**
 * Polls GET /api/v1/api-connectors/{id}/health until the scheduled probe has moved the status off
 * UNKNOWN (#896). The health job ticks every minute, so allow a couple of ticks.
 */
export async function waitForApiConnectorProbed(
  request: APIRequestContext,
  token: string,
  connectorId: string,
  timeoutMs = 180_000,
): Promise<ApiConnectorHealthSnapshot> {
  const deadline = Date.now() + timeoutMs;
  let last: ApiConnectorHealthSnapshot | undefined;
  while (Date.now() < deadline) {
    const res = await request.get(`${apiBase()}/api/v1/api-connectors/${connectorId}/health`, {
      headers: { Authorization: `Bearer ${token}` },
    });
    if (res.ok()) {
      last = (await res.json()) as ApiConnectorHealthSnapshot;
      if (last.status !== 'UNKNOWN') return last;
    }
    await new Promise((r) => setTimeout(r, 2_000));
  }
  throw new Error(`API connector ${connectorId} was never probed (last=${last?.status})`);
}

export interface ApiRoutingPolicySummary {
  id: string;
  connector_id?: string;
  name: string;
  action: string;
  version: number;
}

/** Lists the routing policies evaluated for a connector — its own plus the org-wide ones (#1330). */
export async function listApiRoutingPoliciesViaApi(
  request: APIRequestContext,
  token: string,
  connectorId: string,
): Promise<ApiRoutingPolicySummary[]> {
  const res = await request.get(
    `${apiBase()}/api/v1/admin/api-routing-policies?connector_id=${connectorId}`,
    { headers: { Authorization: `Bearer ${token}` } },
  );
  if (!res.ok()) {
    throw new Error(`List API routing policies failed: ${res.status()} ${await res.text()}`);
  }
  return (await res.json()) as ApiRoutingPolicySummary[];
}

/**
 * Creates a connector-scoped API routing policy (#1330). Always scoped: an org-wide policy would
 * route every other spec's API calls while it exists.
 */
export async function createApiRoutingPolicyViaApi(
  request: APIRequestContext,
  token: string,
  options: {
    connectorId: string;
    name: string;
    action: 'AUTO_APPROVE' | 'AUTO_REJECT' | 'REQUIRE_APPROVALS' | 'ESCALATE';
    requiredApprovals?: number;
    priority?: number;
    conditions?: Record<string, unknown>;
  },
): Promise<ApiRoutingPolicySummary> {
  const res = await request.post(`${apiBase()}/api/v1/admin/api-routing-policies`, {
    headers: { Authorization: `Bearer ${token}` },
    data: {
      connector_id: options.connectorId,
      name: options.name,
      action: options.action,
      required_approvals: options.requiredApprovals ?? null,
      priority: options.priority ?? 100,
      enabled: true,
      conditions: options.conditions ?? {},
    },
  });
  if (!res.ok()) {
    throw new Error(`Create API routing policy failed: ${res.status()} ${await res.text()}`);
  }
  return (await res.json()) as ApiRoutingPolicySummary;
}

export async function deleteApiRoutingPolicyViaApi(
  request: APIRequestContext,
  token: string,
  policyId: string,
): Promise<void> {
  const res = await request.delete(`${apiBase()}/api/v1/admin/api-routing-policies/${policyId}`, {
    headers: { Authorization: `Bearer ${token}` },
  });
  if (!res.ok() && res.status() !== 404) {
    throw new Error(`Delete API routing policy failed: ${res.status()} ${await res.text()}`);
  }
}

export interface ApiRequestSnapshot {
  id: string;
  status: string;
  recurrence_next_run_at?: string;
  recurrence_halted_reason?: string;
  pages_fetched?: number;
  pagination_stop_reason?: string;
  response_snapshot?: string;
  request_path: string;
}

export async function getApiRequestViaApi(
  request: APIRequestContext,
  token: string,
  requestId: string,
): Promise<ApiRequestSnapshot> {
  const res = await request.get(`${apiBase()}/api/v1/api-requests/${requestId}`, {
    headers: { Authorization: `Bearer ${token}` },
  });
  if (!res.ok()) {
    throw new Error(`Get API request failed: ${res.status()} ${await res.text()}`);
  }
  return (await res.json()) as ApiRequestSnapshot;
}

/** Polls a recurring series until it has produced `minCount` EXECUTED occurrences (#981). */
export async function waitForExecutedApiOccurrences(
  request: APIRequestContext,
  token: string,
  seriesId: string,
  minCount: number,
  timeoutMs = 40_000,
): Promise<void> {
  const deadline = Date.now() + timeoutMs;
  let last: string[] = [];
  while (Date.now() < deadline) {
    const res = await request.get(
      `${apiBase()}/api/v1/api-requests/${seriesId}/occurrences?page=0&size=50`,
      { headers: { Authorization: `Bearer ${token}` } },
    );
    if (res.ok()) {
      last = ((await res.json()) as { content: { status: string }[] }).content.map((o) => o.status);
      if (last.filter((status) => status === 'EXECUTED').length >= minCount) return;
    }
    await new Promise((r) => setTimeout(r, 500));
  }
  throw new Error(`Series ${seriesId} never ran ${minCount} times (occurrences=${last.join(',')})`);
}
