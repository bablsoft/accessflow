import type { APIRequestContext } from '@playwright/test';
import { apiBase } from './datasources';

// POST /api/v1/admin/groups, plus one POST …/members per user.
export async function createGroupViaApi(
  request: APIRequestContext,
  adminAccessToken: string,
  name: string,
  memberIds: string[] = [],
): Promise<string> {
  const headers = { Authorization: `Bearer ${adminAccessToken}` };
  const res = await request.post(`${apiBase()}/api/v1/admin/groups`, { headers, data: { name } });
  if (!res.ok()) {
    throw new Error(`Create group failed: ${res.status()} ${await res.text()}`);
  }
  const { id } = (await res.json()) as { id: string };
  for (const userId of memberIds) {
    const added = await request.post(`${apiBase()}/api/v1/admin/groups/${id}/members`, {
      headers,
      data: { user_id: userId },
    });
    if (!added.ok()) {
      throw new Error(`Add group member failed: ${added.status()} ${await added.text()}`);
    }
  }
  return id;
}

// DELETE /api/v1/admin/groups/{id} — best-effort `afterAll` cleanup, like deleteDatasource().
export async function deleteGroupViaApi(
  request: APIRequestContext,
  adminAccessToken: string,
  id: string,
): Promise<void> {
  const res = await request.delete(`${apiBase()}/api/v1/admin/groups/${id}`, {
    headers: { Authorization: `Bearer ${adminAccessToken}` },
  });
  if (!res.ok() && res.status() !== 404) {
    // eslint-disable-next-line no-console
    console.warn(`Group cleanup (${id}) returned ${res.status()}: ${await res.text()}`);
  }
}
