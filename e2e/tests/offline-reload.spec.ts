import { expect, test } from '@playwright/test';
import { login } from '../helpers/login';

// AF-444: with the service worker in control, a reload without a network must still start the app,
// which then says that the server cannot be reached. Nothing that can go stale may be cached.

test.describe.configure({ timeout: 60_000 });

test('an offline reload reaches the server-unreachable screen and recovers', async ({
  page,
  context,
}) => {
  await login(page);
  const signedIn = page.getByRole('navigation').first();
  await expect(signedIn).toBeVisible({ timeout: 15_000 });
  // The worker takes control once its install has filled the cache.
  await page.waitForFunction(() => navigator.serviceWorker.controller !== null, undefined, {
    timeout: 30_000,
  });

  await context.setOffline(true);
  await page.reload();
  const unreachable = page.getByRole('alert').filter({ hasText: 'Could not reach the AccessFlow server' });
  await expect(unreachable).toBeVisible({ timeout: 15_000 });

  const cachedPaths = await page.evaluate(async () => {
    const paths: string[] = [];
    for (const name of await caches.keys()) {
      const requests = await (await caches.open(name)).keys();
      paths.push(...requests.map((request) => new URL(request.url).pathname));
    }
    return paths;
  });
  expect(cachedPaths).toContain('/');
  expect(cachedPaths).toContainEqual(expect.stringMatching(/^\/assets\/index-.*\.js$/));
  expect(cachedPaths.filter((path) => path !== '/' && !path.startsWith('/assets/'))).toEqual([]);

  await context.setOffline(false);
  await unreachable.getByRole('button', { name: 'Retry' }).click();
  await expect(signedIn).toBeVisible({ timeout: 15_000 });
});
