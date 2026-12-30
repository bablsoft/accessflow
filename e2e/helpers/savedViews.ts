import type { APIRequestContext } from '@playwright/test';
import { apiBase } from './datasources';

export interface SavedViewInput {
  list: 'queries' | 'audit_log' | 'reviews_queries';
  name: string;
  isDefault?: boolean;
  /** `{ v, filters, sort, hidden_columns }`; the server stores it as it is. */
  state: Record<string, unknown>;
}

/** Saves a view of a list for the token's owner (#1505). */
export async function createSavedViewViaApi(
  request: APIRequestContext,
  token: string,
  { list, name, isDefault = false, state }: SavedViewInput,
): Promise<{ id: string }> {
  const res = await request.post(`${apiBase()}/api/v1/me/saved-views`, {
    headers: { Authorization: `Bearer ${token}` },
    data: { list, name, is_default: isDefault, state },
  });
  if (!res.ok()) {
    throw new Error(`Create saved view failed: ${res.status()} ${await res.text()}`);
  }
  return (await res.json()) as { id: string };
}
