import type { APIRequestContext } from '@playwright/test';
import { apiBase } from './datasources';

export interface RequestGroupViaApi {
  id: string;
  status: string;
}

/** Creates a DRAFT group of ordered database-query steps, one per SQL statement. */
export async function createQueryGroupViaApi(
  request: APIRequestContext,
  token: string,
  opts: { name: string; datasourceId: string; sql: string[] },
): Promise<RequestGroupViaApi> {
  const res = await request.post(`${apiBase()}/api/v1/request-groups`, {
    headers: { Authorization: `Bearer ${token}` },
    data: {
      name: opts.name,
      continue_on_error: false,
      items: opts.sql.map((sqlText) => ({
        target_kind: 'QUERY',
        datasource_id: opts.datasourceId,
        sql_text: sqlText,
      })),
    },
  });
  if (!res.ok()) {
    throw new Error(`Create group failed: ${res.status()} ${await res.text()}`);
  }
  return (await res.json()) as RequestGroupViaApi;
}

export async function submitGroupViaApi(
  request: APIRequestContext,
  token: string,
  groupId: string,
): Promise<void> {
  const res = await request.post(`${apiBase()}/api/v1/request-groups/${groupId}/submit`, {
    headers: { Authorization: `Bearer ${token}` },
    data: { break_glass: false },
  });
  if (!res.ok()) {
    throw new Error(`Submit group failed: ${res.status()} ${await res.text()}`);
  }
}

/** Approve the group through a reviewer token that is NOT the submitter (self-approval is blocked). */
export async function approveGroupViaApi(
  request: APIRequestContext,
  reviewerToken: string,
  groupId: string,
): Promise<void> {
  const res = await request.post(`${apiBase()}/api/v1/request-groups/${groupId}/approve`, {
    headers: { Authorization: `Bearer ${reviewerToken}` },
    data: { comment: 'e2e approve' },
  });
  if (!res.ok()) {
    throw new Error(`Approve group failed: ${res.status()} ${await res.text()}`);
  }
}

export async function getGroupViaApi(
  request: APIRequestContext,
  token: string,
  groupId: string,
): Promise<RequestGroupViaApi> {
  const res = await request.get(`${apiBase()}/api/v1/request-groups/${groupId}`, {
    headers: { Authorization: `Bearer ${token}` },
  });
  if (!res.ok()) {
    throw new Error(`Get group failed: ${res.status()} ${await res.text()}`);
  }
  return (await res.json()) as RequestGroupViaApi;
}

export async function waitForGroupStatus(
  request: APIRequestContext,
  token: string,
  groupId: string,
  expected: string,
  timeoutMs = 20_000,
): Promise<void> {
  const deadline = Date.now() + timeoutMs;
  let last = '';
  while (Date.now() < deadline) {
    const body = await getGroupViaApi(request, token, groupId);
    last = body.status;
    if (body.status === expected) return;
    await new Promise((r) => setTimeout(r, 250));
  }
  throw new Error(`Group ${groupId} did not reach ${expected} within ${timeoutMs}ms (last: ${last})`);
}
