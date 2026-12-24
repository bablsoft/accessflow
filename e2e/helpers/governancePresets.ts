import type { APIRequestContext, Locator, Page } from '@playwright/test';
import { apiBase, deleteReviewPlanViaApi, deleteRoutingPolicyViaApi } from './datasources';
import { deleteSqlReviewRulesetViaApi, listSqlReviewRulesetsViaApi } from './sqlReview';

/** Every object a governance preset creates is named with this prefix (#1433). */
export const PRESET_NAME_PREFIX = 'Quick start — ';

/** The Small team card on /admin/governance-presets. */
export const smallTeamCard = (page: Page): Locator =>
  page.locator('section').filter({ has: page.getByRole('heading', { name: 'Small team' }) });

async function listNamed(
  request: APIRequestContext,
  token: string,
  path: string,
): Promise<{ id: string; name: string }[]> {
  const res = await request.get(`${apiBase()}${path}`, {
    headers: { Authorization: `Bearer ${token}` },
  });
  if (!res.ok()) throw new Error(`List ${path} failed: ${res.status()} ${await res.text()}`);
  const body = (await res.json()) as { content?: { id: string; name: string }[] };
  return Array.isArray(body) ? body : (body.content ?? []);
}

/**
 * Removes everything a preset may have created. It matters beyond tidiness: the routing policies
 * are organization-wide (one auto-approves reads) and the ruleset is the organization default, so
 * left in place they change how every later spec's queries are decided.
 */
export async function deletePresetObjectsViaApi(
  request: APIRequestContext,
  token: string,
): Promise<void> {
  const fromPreset = <T extends { name: string }>(rows: T[]) =>
    rows.filter((row) => row.name.startsWith(PRESET_NAME_PREFIX));
  for (const row of fromPreset(await listNamed(request, token, '/api/v1/admin/routing-policies'))) {
    await deleteRoutingPolicyViaApi(request, token, row.id);
  }
  for (const row of fromPreset(await listSqlReviewRulesetsViaApi(request, token))) {
    await deleteSqlReviewRulesetViaApi(request, token, row.id);
  }
  for (const row of fromPreset(await listNamed(request, token, '/api/v1/review-plans'))) {
    await deleteReviewPlanViaApi(request, token, row.id);
  }
  // The shared delete helpers swallow a failure; here one would surface as unrelated red specs.
  const left = [
    ...(await listNamed(request, token, '/api/v1/admin/routing-policies')),
    ...(await listSqlReviewRulesetsViaApi(request, token)),
  ].filter((row) => row.name.startsWith(PRESET_NAME_PREFIX));
  if (left.length > 0) {
    throw new Error(`Preset cleanup left ${left.map((row) => row.name).join(', ')}`);
  }
}
