import type { ReactNode } from 'react';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { act, configure, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { App as AntdApp } from 'antd';
import { createMemoryRouter, RouterProvider, useLocation } from 'react-router-dom';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import '@/i18n';
import type { Datasource, DatasourceTypeOption } from '@/types/api';

configure({ asyncUtilTimeout: 5000 });

const getDatasource = vi.fn();
const getDatasourceTypes = vi.fn();
const listDatasources = vi.fn();
const createDatasource = vi.fn();
const updateDatasource = vi.fn();
const testConnection = vi.fn();

vi.mock('@/api/datasources', () => ({
  getDatasource: (...args: unknown[]) => getDatasource(...args),
  getDatasourceTypes: () => getDatasourceTypes(),
  listDatasources: (...args: unknown[]) => listDatasources(...args),
  createDatasource: (...args: unknown[]) => createDatasource(...args),
  updateDatasource: (...args: unknown[]) => updateDatasource(...args),
  testConnection: (...args: unknown[]) => testConnection(...args),
  getSecretProviders: () => Promise.resolve({ providers: [] }),
  listPermissions: () => Promise.resolve([]),
  listGroupPermissions: () => Promise.resolve([]),
  datasourceKeys: {
    all: ['datasources'] as const,
    lists: () => ['datasources', 'list'] as const,
    list: (filters: unknown) => ['datasources', 'list', filters] as const,
    detail: (id: string) => ['datasources', 'detail', id] as const,
    types: () => ['datasources', 'types'] as const,
    permissions: (id: string) => ['datasources', 'detail', id, 'permissions'] as const,
    groupPermissions: (id: string) =>
      ['datasources', 'detail', id, 'permissions', 'groups'] as const,
    secretProviders: () => ['datasources', 'secret-providers'] as const,
  },
}));

vi.mock('@/api/admin', () => ({
  listAiConfigs: () => Promise.resolve([{ id: 'ai-1', name: 'Main AI', provider: 'OPENAI' }]),
  aiConfigKeys: { lists: () => ['aiConfig', 'list'] as const },
  setupProgressKeys: { current: () => ['setupProgress', 'current'] as const },
}));

vi.mock('@/api/reviewPlans', () => ({
  listReviewPlans: () => Promise.resolve([{ id: 'plan-1', name: 'Two approvers' }]),
  reviewPlanKeys: { lists: () => ['reviewPlans', 'list'] as const },
}));

const { default: DatasourceCreateWizardPage } = await import('../DatasourceCreateWizardPage');

const PG: DatasourceTypeOption = {
  code: 'POSTGRESQL',
  category: 'RELATIONAL',
  display_name: 'PostgreSQL',
  icon_url: '',
  default_port: 5432,
  default_ssl_mode: 'VERIFY_FULL',
  jdbc_url_template: 'jdbc:postgresql://{host}:{port}/{database_name}',
  driver_status: 'READY',
  bundled: true,
  source: 'bundled',
  custom_driver_id: null,
  vendor_name: null,
  driver_class: null,
  connector_id: null,
  description: null,
  documentation_url: null,
};
const BIGQUERY: DatasourceTypeOption = { ...PG, code: 'BIGQUERY', display_name: 'BigQuery' };
const UPLOADED: DatasourceTypeOption = {
  ...PG,
  code: 'CUSTOM',
  display_name: 'Vendor driver',
  source: 'uploaded',
  custom_driver_id: 'drv-1',
  jdbc_url_template: '',
};

const SOURCE: Datasource = {
  id: 'ds-src',
  organization_id: 'org-1',
  name: 'Prod',
  db_type: 'POSTGRESQL',
  host: 'prod.internal',
  port: 6432,
  database_name: 'appdb',
  username: 'svc',
  ssl_mode: 'REQUIRE',
  connection_pool_size: 33,
  max_rows_per_query: 777,
  require_review_reads: true,
  require_review_writes: false,
  review_plan_id: 'plan-1',
  ai_analysis_enabled: true,
  ai_config_id: 'ai-1',
  text_to_sql_enabled: false,
  custom_driver_id: null,
  connector_id: null,
  jdbc_url_override: null,
  read_replicas: [],
  local_datacenter: null,
  active: true,
  created_at: '2026-05-01T00:00:00Z',
  result_cache_enabled: true,
  result_cache_ttl_seconds: 120,
  environment: 'PRODUCTION',
};

/** The row the first save creates: the API's defaults, none of the source's settings. */
const CREATED: Datasource = {
  ...SOURCE,
  id: 'ds-new',
  name: 'Prod (copy)',
  connection_pool_size: 10,
  max_rows_per_query: 1000,
  require_review_reads: false,
  require_review_writes: true,
  review_plan_id: null,
  ai_analysis_enabled: false,
  ai_config_id: null,
  result_cache_enabled: false,
  result_cache_ttl_seconds: null,
  environment: null,
};

function httpError(status: number) {
  return Object.assign(new Error(`HTTP ${status}`), {
    isAxiosError: true,
    response: { status, data: { detail: `The server said ${status}.` } },
  });
}

function Location() {
  const { pathname, search } = useLocation();
  return <output data-testid="location">{pathname + search}</output>;
}

/** Under a data router, as in `main.tsx`: without one the unsaved-changes guard does nothing. */
function renderWizard(
  url = '/datasources/new?from=ds-src',
  client = new QueryClient({ defaultOptions: { queries: { retry: false } } }),
) {
  const page = (node: ReactNode) => (
    <AntdApp>
      {node}
      <Location />
    </AntdApp>
  );
  const router = createMemoryRouter(
    [
      { path: '/datasources/new', element: page(<DatasourceCreateWizardPage />) },
      { path: '*', element: page(null) },
    ],
    { initialEntries: ['/datasources', url] },
  );
  render(
    <QueryClientProvider client={client}>
      <RouterProvider router={router} />
    </QueryClientProvider>,
  );
  return { client, router };
}

const click = (name: string | RegExp) => fireEvent.click(screen.getByRole('button', { name }));
const stepItem = (title: string) =>
  [...document.querySelectorAll('.ant-steps-item')].find(
    (node) => node.querySelector('.ant-steps-item-title')?.firstChild?.textContent === title,
  );

async function saveConnection(created: Datasource = CREATED) {
  createDatasource.mockResolvedValueOnce(created);
  fireEvent.change(await screen.findByLabelText('Password'), { target: { value: 'typed-now' } });
  click('Save and test');
  await screen.findByRole('button', { name: /Test connection/ });
}

describe('DatasourceCreateWizardPage — duplicate (#1444)', () => {
  beforeEach(() => {
    for (const mock of [
      getDatasource,
      getDatasourceTypes,
      listDatasources,
      createDatasource,
      updateDatasource,
      testConnection,
    ]) {
      mock.mockReset();
    }
    getDatasource.mockResolvedValue(SOURCE);
    getDatasourceTypes.mockResolvedValue({ types: [PG, BIGQUERY, UPLOADED] });
    listDatasources.mockResolvedValue({ content: [SOURCE], total_elements: 1 });
  });

  it('opens on the connection step, filled in from the source', async () => {
    renderWizard();
    expect(await screen.findByLabelText('Name')).toHaveValue('Prod (copy)');
    expect(screen.getByLabelText('Host')).toHaveValue('prod.internal');
    expect(screen.getByLabelText('Port')).toHaveValue('6432');
    expect(screen.getByLabelText('Database name')).toHaveValue('appdb');
    expect(screen.getByLabelText('Username')).toHaveValue('svc');
    expect(screen.getByText('Require')).toBeInTheDocument();
    expect(screen.getByText('Copy of Prod')).toBeInTheDocument();
    await waitFor(() =>
      expect(screen.getByTestId('location')).toHaveTextContent(
        '/datasources/new?from=ds-src&step=connection',
      ),
    );
    // The type is the source's, so that step is closed and there is nothing to go back to.
    expect(stepItem('Database type')).not.toHaveAttribute('role', 'button');
    expect(screen.queryByRole('button', { name: /Back/ })).toBeNull();
  });

  it('does not save without a password', async () => {
    renderWizard();
    expect(await screen.findByLabelText('Password')).toHaveValue('');
    click('Save and test');
    await waitFor(() =>
      expect(document.querySelector('#password_help')?.textContent).toMatch(/password.* is required/i),
    );
    expect(createDatasource).not.toHaveBeenCalled();
  });

  it('creates the copy with the typed password only', async () => {
    renderWizard();
    await saveConnection();
    const body = createDatasource.mock.calls[0]![0];
    expect(body).toMatchObject({
      name: 'Prod (copy)',
      db_type: 'POSTGRESQL',
      host: 'prod.internal',
      port: 6432,
      password: 'typed-now',
    });
    expect(body).not.toHaveProperty('read_replicas');
  });

  it('refuses a URL whose credential the API masked', async () => {
    getDatasource.mockResolvedValue({
      ...SOURCE,
      db_type: 'CUSTOM',
      custom_driver_id: 'drv-1',
      host: null,
      port: null,
      database_name: null,
      jdbc_url_override: 'jdbc:vendor://h/db?password=<redacted>',
    });
    renderWizard();
    fireEvent.change(await screen.findByLabelText('Password'), { target: { value: 'pw' } });
    // Nothing to move: the masked value is not a credential.
    expect(screen.queryByRole('button', { name: 'Move to the credential fields' })).toBeNull();
    click('Save and test');
    expect(await screen.findByText(/Don't put a password, token/)).toBeInTheDocument();
    expect(createDatasource).not.toHaveBeenCalled();
  });

  it('carries the settings and the review policy over, and keeps Access closed until then', async () => {
    renderWizard();
    await saveConnection();
    // Finishing on Access now would leave the copy with the default configuration.
    expect(stepItem('Configuration')).toHaveAttribute('role', 'button');
    expect(stepItem('Access')).not.toHaveAttribute('role', 'button');

    click(/Skip/);
    expect(await screen.findByLabelText('Connection pool size')).toHaveValue('33');
    expect(screen.getByLabelText('Max rows per query')).toHaveValue('777');
    expect(screen.getByText('Production')).toBeInTheDocument();
    updateDatasource.mockResolvedValueOnce({ ...CREATED, connection_pool_size: 33 });
    click('Save and continue');

    expect(await screen.findByText('Two approvers')).toBeInTheDocument();
    // The copied review policy is not on the new datasource yet.
    expect(screen.getByText('Unsaved changes')).toBeInTheDocument();
    expect(updateDatasource).toHaveBeenLastCalledWith('ds-new', {
      connection_pool_size: 33,
      max_rows_per_query: 777,
      environment: 'PRODUCTION',
      ai_analysis_enabled: true,
      text_to_sql_enabled: false,
      ai_config_id: 'ai-1',
      result_cache_enabled: true,
      result_cache_ttl_seconds: 120,
    });

    updateDatasource.mockResolvedValueOnce(CREATED);
    click('Save and finish');
    await waitFor(() =>
      expect(updateDatasource).toHaveBeenLastCalledWith('ds-new', {
        review_plan_id: 'plan-1',
        require_review_reads: true,
        require_review_writes: false,
      }),
    );
    await waitFor(() =>
      expect(screen.getByTestId('location')).toHaveTextContent('/datasources/ds-new/settings'),
    );
  });

  it('copies the bytes cap of a warehouse and leaves an unset cache lifetime out', async () => {
    const warehouse: Datasource = {
      ...SOURCE,
      db_type: 'BIGQUERY',
      username: '',
      database_name: 'project.data',
      result_cache_enabled: false,
      result_cache_ttl_seconds: null,
      max_bytes_scanned_per_query: 5_000_000_000,
      bytes_cap_missing_estimate: 'REJECT',
    };
    getDatasource.mockResolvedValue(warehouse);
    renderWizard();
    createDatasource.mockResolvedValueOnce({ ...CREATED, db_type: 'BIGQUERY' });
    fireEvent.change(await screen.findByLabelText('Service account key (JSON)'), {
      target: { value: '{}' },
    });
    click('Save and test');
    await screen.findByRole('button', { name: /Test connection/ });
    click(/Skip/);
    await screen.findByLabelText('Connection pool size');
    updateDatasource.mockResolvedValueOnce(CREATED);
    click('Save and continue');
    await waitFor(() => expect(updateDatasource).toHaveBeenCalled());
    const body = updateDatasource.mock.calls[0]![1];
    expect(body).toMatchObject({
      max_bytes_scanned_per_query: 5_000_000_000,
      bytes_cap_missing_estimate: 'REJECT',
      result_cache_enabled: false,
    });
    expect(body).not.toHaveProperty('result_cache_ttl_seconds');
  });

  it('asks before a prefilled wizard is left', async () => {
    renderWizard();
    await screen.findByLabelText('Name');
    expect(screen.getByText('Unsaved changes')).toBeInTheDocument();
    click('Cancel');
    expect((await screen.findAllByText('Discard unsaved changes?')).length).toBeGreaterThan(0);
    expect(screen.getByTestId('location')).toHaveTextContent('/datasources/new');
  });

  it('keeps what was typed when the source is read again without its type', async () => {
    const { client } = renderWizard();
    fireEvent.change(await screen.findByLabelText('Host'), { target: { value: 'staging' } });
    getDatasourceTypes.mockResolvedValue({ types: [] });
    await client.refetchQueries();
    expect(screen.getByLabelText('Host')).toHaveValue('staging');
  });

  describe('with the source already in the cache', () => {
    function cached() {
      const client = new QueryClient({
        defaultOptions: { queries: { retry: false, staleTime: 30_000 } },
      });
      client.setQueryData(['datasources', 'detail', 'ds-src'], SOURCE);
      client.setQueryData(['datasources', 'types'], { types: [PG] });
      return client;
    }

    it('copies what the server has now', async () => {
      getDatasource.mockResolvedValue({ ...SOURCE, host: 'moved.internal' });
      renderWizard(undefined, cached());
      expect(await screen.findByLabelText('Host')).toHaveValue('moved.internal');
    });

    it('notices that the source was deleted', async () => {
      getDatasource.mockRejectedValue(httpError(404));
      renderWizard(undefined, cached());
      expect(
        await screen.findByText('The datasource to copy was not found'),
      ).toBeInTheDocument();
      expect(screen.queryByLabelText('Host')).toBeNull();
    });
  });

  it.each([404, 400])('says a source answered with %d is not there', async (status) => {
    getDatasource.mockRejectedValue(httpError(status));
    renderWizard();
    expect(
      await screen.findByText('The datasource to copy was not found'),
    ).toBeInTheDocument();
    click('Start with an empty wizard');
    expect((await screen.findAllByText('BigQuery')).length).toBeGreaterThan(0);
    expect(screen.getByTestId('location')).toHaveTextContent(/^\/datasources\/new$/);
  });

  it('says when the driver of the source is gone', async () => {
    getDatasource.mockResolvedValue({ ...SOURCE, custom_driver_id: 'removed' });
    renderWizard();
    expect(await screen.findByText('This datasource cannot be copied')).toBeInTheDocument();
    expect(screen.getByText(/connector that Prod uses/)).toBeInTheDocument();
    click('Start with an empty wizard');
    expect((await screen.findAllByText('BigQuery')).length).toBeGreaterThan(0);
  });

  it('offers a retry when the source cannot be loaded', async () => {
    getDatasource.mockRejectedValueOnce(httpError(500));
    renderWizard();
    expect(await screen.findByText('Failed to load datasource')).toBeInTheDocument();
    expect(screen.getByText('The server said 500.')).toBeInTheDocument();
    click('Retry');
    expect(await screen.findByLabelText('Host')).toHaveValue('prod.internal');
  });

  it('offers a retry when the database types cannot be loaded', async () => {
    getDatasourceTypes.mockRejectedValueOnce(httpError(503));
    renderWizard();
    expect(await screen.findByText('Could not load database types')).toBeInTheDocument();
    click('Retry');
    expect(await screen.findByLabelText('Host')).toHaveValue('prod.internal');
  });

  it('can be cancelled while nothing is loaded', async () => {
    getDatasource.mockReturnValue(new Promise(() => undefined));
    renderWizard();
    expect(document.querySelector('.ant-skeleton')).not.toBeNull();
    click('Cancel');
    await waitFor(() =>
      expect(screen.getByTestId('location')).toHaveTextContent(/^\/datasources$/),
    );
  });

  describe('from the type step', () => {
    const pickSource = async () => {
      fireEvent.mouseDown(await screen.findByLabelText('Copy an existing datasource'));
      await waitFor(() =>
        expect(document.querySelector('.ant-select-item-option')).not.toBeNull(),
      );
      fireEvent.click(document.querySelector('.ant-select-item-option')!);
    };

    it('starts from the chosen datasource', async () => {
      renderWizard('/datasources/new');
      await pickSource();
      expect(await screen.findByLabelText('Host')).toHaveValue('prod.internal');
      expect(getDatasource).toHaveBeenCalledWith('ds-src');
    });

    const discard = () => screen.findByRole('button', { name: 'Discard changes' });

    it('asks first when something was typed', async () => {
      renderWizard('/datasources/new');
      fireEvent.click(await screen.findByText('PostgreSQL'));
      fireEvent.change(await screen.findByLabelText('Host'), { target: { value: 'mine' } });
      click(/Back/);
      await pickSource();
      const confirm = await discard();
      expect(getDatasource).not.toHaveBeenCalled();
      fireEvent.click(confirm);
      expect(await screen.findByLabelText('Host')).toHaveValue('prod.internal');
    });

    it('asks before the browser goes back from the copy to the empty wizard', async () => {
      const { router } = renderWizard('/datasources/new');
      await pickSource();
      fireEvent.change(await screen.findByLabelText('Host'), { target: { value: 'staging' } });
      await act(() => router.navigate(-1));
      const confirm = await discard();
      expect(screen.getByLabelText('Host')).toHaveValue('staging');
      fireEvent.click(confirm);
      expect(await screen.findByLabelText('Copy an existing datasource')).toBeInTheDocument();
    });
  });
});
