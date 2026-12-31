import type { APIRequestContext, BrowserContext } from '@playwright/test';
import { apiBase } from './datasources';

/**
 * The per-user UI preference document (#1504): theme, sidebar, dashboard layout and setup checklist
 * follow the user from one browser context to the next.
 */
export async function getPreferencesViaApi(
  request: APIRequestContext,
  token: string,
): Promise<Record<string, unknown>> {
  const res = await request.get(`${apiBase()}/api/v1/me/preferences`, {
    headers: { Authorization: `Bearer ${token}` },
  });
  if (!res.ok()) {
    throw new Error(`GET me/preferences failed: ${res.status()} ${await res.text()}`);
  }
  return ((await res.json()) as { preferences: Record<string, unknown> }).preferences;
}

/** Puts the token's owner back on the defaults, for a spec that asserts them. */
export async function resetPreferencesViaApi(
  request: APIRequestContext,
  token: string,
): Promise<void> {
  const res = await request.put(`${apiBase()}/api/v1/me/preferences`, {
    headers: { Authorization: `Bearer ${token}` },
    data: { preferences: {} },
  });
  if (!res.ok()) {
    throw new Error(`PUT me/preferences failed: ${res.status()} ${await res.text()}`);
  }
}

/**
 * Dismisses the dashboard's welcome card (#1470), as the button on it does. The release notes count
 * as read too (#1473): a build with a real version, as for the website's screenshots, would announce
 * them in the card's place and put a dot on the Help button.
 */
export async function dismissWelcomeViaApi(
  request: APIRequestContext,
  token: string,
): Promise<void> {
  const res = await request.patch(`${apiBase()}/api/v1/me/preferences`, {
    headers: { Authorization: `Bearer ${token}` },
    data: {
      preferences: {
        'onboarding.state': { welcome_dismissed: true, whats_new_seen: '999.0.0' },
      },
    },
  });
  if (!res.ok()) {
    throw new Error(`PATCH me/preferences failed: ${res.status()} ${await res.text()}`);
  }
}

/**
 * Keeps this browser context's preferences to itself: the server's document reads as empty and a
 * write is accepted and dropped. `login` does this for the shared admin, see there.
 */
export async function isolatePreferences(context: BrowserContext): Promise<void> {
  await context.route('**/api/v1/me/preferences', (route) =>
    route.fulfill({ json: { preferences: {} } }),
  );
}
