import { test, expect } from '@playwright/test';
import {
  apiBase,
  createPostgresDatasource,
  deleteDatasource,
  loginViaApi,
} from '../helpers/datasources';
import { ADMIN_EMAIL, ADMIN_PASSWORD, login } from '../helpers/login';
import { pickSelectOption } from '../helpers/ui';

// Duplicate (#1444): the create wizard, filled in from an existing datasource but never with its
// credentials. The source and its copy point at the stack's own Postgres container.
const TARGET_PASSWORD = 'accessflow';

const created: string[] = [];

test.afterAll(async ({ request }) => {
  const token = await loginViaApi(request, ADMIN_EMAIL, ADMIN_PASSWORD);
  for (const id of created) await deleteDatasource(request, token, id);
});

test('admin duplicates a datasource and enters the credentials again', async ({
  page,
  request,
}) => {
  const token = await loginViaApi(request, ADMIN_EMAIL, ADMIN_PASSWORD);
  const headers = { Authorization: `Bearer ${token}` };
  const sourceName = `Duplicate Source ${Date.now()}`;
  const source = await createPostgresDatasource(request, token, { name: sourceName });
  created.push(source.id);
  // Something the copy could only have from the source: not the API's default.
  const tuned = await request.put(`${apiBase()}/api/v1/datasources/${source.id}`, {
    headers,
    data: { connection_pool_size: 7, max_rows_per_query: 321, environment: 'STAGING' },
  });
  expect(tuned.status()).toBe(200);

  await login(page);
  await page.goto(`/datasources/${source.id}/settings`);
  await page.getByRole('button', { name: 'Duplicate' }).click();
  await page.waitForURL(`**/datasources/new?from=${source.id}*`, { timeout: 10_000 });

  // ── Connection: filled in, without a credential, and says what is missing ───────
  await expect(page.locator('#name')).toHaveValue(`${sourceName} (copy)`);
  await expect(page.locator('#host')).toHaveValue('postgres');
  await expect(page.locator('#database_name')).toHaveValue('accessflow');
  await expect(page.locator('#username')).toHaveValue('accessflow');
  await expect(page.locator('#password')).toHaveValue('');
  await expect(page.locator('.ant-form-item').filter({ hasText: 'SSL mode' })).toContainText(
    'Disable',
  );
  await expect(page.getByText(`Copy of ${sourceName}`)).toBeVisible();

  const posts: string[] = [];
  page.on('request', (r) => {
    if (r.method() === 'POST' && r.url().endsWith('/api/v1/datasources')) {
      posts.push(r.postData() ?? '');
    }
  });
  await page.getByRole('button', { name: 'Save and test' }).click();
  await expect(page.locator('#password_help')).toBeVisible();
  expect(posts).toEqual([]);

  await page.locator('#password').fill(TARGET_PASSWORD);
  const [createResponse] = await Promise.all([
    page.waitForResponse(
      (r) => r.request().method() === 'POST' && r.url().endsWith('/api/v1/datasources'),
      { timeout: 15_000 },
    ),
    page.getByRole('button', { name: 'Save and test' }).click(),
  ]);
  expect(createResponse.status()).toBe(201);
  const copy = (await createResponse.json()) as { id: string };
  created.push(copy.id);

  await page.getByRole('button', { name: 'Test connection' }).click();
  await expect(page.getByText(/Connected · \d+ ms/)).toBeVisible({ timeout: 15_000 });
  await page.getByRole('button', { name: 'Next' }).click();

  // ── Configuration and Access: the source's values, saved on the copy ────────────
  await expect(page.locator('#connection_pool_size')).toHaveValue('7');
  await expect(page.locator('#max_rows_per_query')).toHaveValue('321');
  await page.getByRole('button', { name: 'Save and continue' }).click();
  await page.getByRole('button', { name: 'Save and finish' }).click();
  await page.waitForURL(`**/datasources/${copy.id}/settings`, { timeout: 15_000 });

  const saved = await request.get(`${apiBase()}/api/v1/datasources/${copy.id}`, { headers });
  expect(await saved.json()).toMatchObject({
    name: `${sourceName} (copy)`,
    connection_pool_size: 7,
    max_rows_per_query: 321,
    environment: 'STAGING',
  });
});

test('the wizard can start from a datasource picked on its first step', async ({
  page,
  request,
}) => {
  const token = await loginViaApi(request, ADMIN_EMAIL, ADMIN_PASSWORD);
  const sourceName = `Duplicate Picked ${Date.now()}`;
  const source = await createPostgresDatasource(request, token, { name: sourceName });
  created.push(source.id);

  await login(page);
  await page.goto('/datasources/new');
  const picker = page.getByRole('combobox', { name: 'Copy an existing datasource' });
  await picker.fill(sourceName);
  await pickSelectOption(page, picker, `${sourceName} · PostgreSQL`);

  await expect(page.locator('#name')).toHaveValue(`${sourceName} (copy)`);
  await expect(page.locator('#password')).toHaveValue('');
  expect(new URL(page.url()).searchParams.get('from')).toBe(source.id);

  // Going back would drop the copy, so the browser's Back asks first.
  await page.goBack();
  await page.getByRole('button', { name: 'Keep editing' }).click();
  await expect(page.locator('#name')).toHaveValue(`${sourceName} (copy)`);
});

test('a source that does not exist leads to an empty wizard', async ({ page }) => {
  await login(page);
  await page.goto('/datasources/new?from=00000000-0000-4000-8000-000000000000');
  await expect(page.getByText('The datasource to copy was not found')).toBeVisible();
  await page.getByRole('button', { name: 'Start with an empty wizard' }).click();
  await expect(page.getByRole('radio', { name: /PostgreSQL/i })).toBeVisible();
  expect(new URL(page.url()).search).toBe('');
});
