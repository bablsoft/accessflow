import { describe, expect, it, vi, beforeEach } from 'vitest';
import { configure, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { App as AntdApp } from 'antd';
import { Link, MemoryRouter } from 'react-router-dom';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import type { ReactNode } from 'react';
import '@/i18n';
import { useAuthStore } from '@/store/authStore';
import type {
  ConnectionTestResult,
  Datasource,
  DatasourceTypesResponse,
} from '@/types/api';
import { problemError } from '@/mocks/problemError';

// These tests walk several steps with async form validation in between; the default 1s wait is
// too tight on a loaded CI runner.
configure({ asyncUtilTimeout: 5000 });

const navigateMock = vi.fn();
vi.mock('react-router-dom', async () => {
  const actual =
    await vi.importActual<typeof import('react-router-dom')>('react-router-dom');
  return {
    ...actual,
    useNavigate: () => navigateMock,
  };
});

const createDatasource = vi.fn();
const updateDatasource = vi.fn();
const testConnection = vi.fn();
const getDatasourceTypes = vi.fn();
const getSecretProviders = vi.fn();
const listPermissions = vi.fn();

vi.mock('@/api/datasources', () => ({
  createDatasource: (...args: unknown[]) => createDatasource(...args),
  updateDatasource: (...args: unknown[]) => updateDatasource(...args),
  testConnection: (...args: unknown[]) => testConnection(...args),
  getDatasourceTypes: (...args: unknown[]) => getDatasourceTypes(...args),
  getSecretProviders: () => getSecretProviders(),
  listPermissions: (...args: unknown[]) => listPermissions(...args),
  listGroupPermissions: () => Promise.resolve([]),
  listDatasources: () => Promise.resolve({ content: [], total_elements: 0 }),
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
  listAiConfigs: () => Promise.resolve([]),
  aiConfigKeys: {
    all: ['aiConfig'] as const,
    lists: () => ['aiConfig', 'list'] as const,
  },
  setupProgressKeys: {
    all: ['setupProgress'] as const,
    current: () => ['setupProgress', 'current'] as const,
  },
}));

vi.mock('@/api/reviewPlans', () => ({
  listReviewPlans: () => Promise.resolve([{ id: 'plan-1', name: 'Two approvers' }]),
  reviewPlanKeys: {
    all: ['reviewPlans'] as const,
    lists: () => ['reviewPlans', 'list'] as const,
  },
}));

const { default: DatasourceCreateWizardPage } = await import(
  '../DatasourceCreateWizardPage'
);

function wrap(node: ReactNode) {
  const client = new QueryClient({
    defaultOptions: { queries: { retry: false } },
  });
  return (
    <QueryClientProvider client={client}>
      <MemoryRouter>
        <AntdApp>{node}</AntdApp>
        <Link to={{ search: 'step=access' }}>access link</Link>
      </MemoryRouter>
    </QueryClientProvider>
  );
}

const typesResponse: DatasourceTypesResponse = {
  types: [
    {
      code: 'POSTGRESQL',
      category: 'RELATIONAL',
      display_name: 'PostgreSQL',
      icon_url: '/db-icons/postgresql.svg',
      default_port: 5432,
      default_ssl_mode: 'REQUIRE',
      jdbc_url_template: 'jdbc:postgresql://{host}:{port}/{database}',
      driver_status: 'READY',
      bundled: true,
      source: 'bundled',
      custom_driver_id: null,
      connector_id: null,
      description: null,
      documentation_url: null,
      vendor_name: null,
      driver_class: null,
    },
  ],
};

const warehouseTypesResponse: DatasourceTypesResponse = {
  types: [
    {
      code: 'SNOWFLAKE',
      category: 'WAREHOUSE',
      display_name: 'Snowflake',
      icon_url: '/db-icons/snowflake.svg',
      default_port: 443,
      default_ssl_mode: 'REQUIRE',
      jdbc_url_template: '',
      driver_status: 'AVAILABLE',
      bundled: false,
      source: 'bundled',
      custom_driver_id: null,
      connector_id: null,
      description: null,
      documentation_url: null,
      vendor_name: null,
      driver_class: null,
    },
    {
      code: 'BIGQUERY',
      category: 'WAREHOUSE',
      display_name: 'Google BigQuery',
      icon_url: '/db-icons/bigquery.svg',
      default_port: 443,
      default_ssl_mode: 'REQUIRE',
      jdbc_url_template: '',
      driver_status: 'AVAILABLE',
      bundled: false,
      source: 'bundled',
      custom_driver_id: null,
      connector_id: null,
      description: null,
      documentation_url: null,
      vendor_name: null,
      driver_class: null,
    },
    {
      code: 'DATABRICKS',
      category: 'WAREHOUSE',
      display_name: 'Databricks SQL',
      icon_url: '/db-icons/databricks.svg',
      default_port: 443,
      default_ssl_mode: 'REQUIRE',
      jdbc_url_template: '',
      driver_status: 'AVAILABLE',
      bundled: false,
      source: 'bundled',
      custom_driver_id: null,
      connector_id: null,
      description: null,
      documentation_url: null,
      vendor_name: null,
      driver_class: null,
    },
  ],
};

const baseDatasource: Datasource = {
  id: 'ds-1',
  organization_id: 'org-1',
  name: 'Prod PG',
  db_type: 'POSTGRESQL',
  host: 'db.internal',
  port: 5432,
  database_name: 'appdb',
  username: 'svc',
  ssl_mode: 'REQUIRE',
  connection_pool_size: 10,
  max_rows_per_query: 10_000,
  review_plan_id: null,
  ai_analysis_enabled: false,
  ai_config_id: null,
  text_to_sql_enabled: false,
  custom_driver_id: null,
  connector_id: null,
  jdbc_url_override: null,
  read_replicas: [],
  result_cache_enabled: false,
  result_cache_ttl_seconds: null,
  local_datacenter: null,
  active: true,
  created_at: '2026-05-12T00:00:00Z',
};

async function fillConnectionAndSubmit(submitLabel: string) {
  fireEvent.change(screen.getByLabelText('Name'), {
    target: { value: 'Prod PG' },
  });
  fireEvent.change(screen.getByLabelText('Host'), {
    target: { value: 'db.internal' },
  });
  fireEvent.change(screen.getByLabelText('Database name'), {
    target: { value: 'appdb' },
  });
  fireEvent.change(screen.getByLabelText('Username'), {
    target: { value: 'svc' },
  });
  fireEvent.change(screen.getByLabelText('Password'), {
    target: { value: 'hunter2' },
  });

  fireEvent.click(screen.getByRole('button', { name: submitLabel }));
}

describe('DatasourceCreateWizardPage', () => {
  beforeEach(() => {
    createDatasource.mockReset();
    updateDatasource.mockReset();
    testConnection.mockReset();
    getDatasourceTypes.mockReset();
    navigateMock.mockReset();
    getDatasourceTypes.mockResolvedValue(typesResponse);
    getSecretProviders.mockResolvedValue({ providers: [] });
    listPermissions.mockReset();
    listPermissions.mockResolvedValue([]);
    useAuthStore.setState({ user: null, accessToken: null });
  });

  it('shows secret-reference help for enabled providers and rejects disabled ones', async () => {
    getSecretProviders.mockResolvedValue({ providers: ['vault'] });

    render(wrap(<DatasourceCreateWizardPage />));

    await screen.findByText('PostgreSQL');
    fireEvent.click(screen.getByText('PostgreSQL'));

    await screen.findByLabelText('Password');
    await screen.findByText(/HashiCorp Vault: vault:/);
    expect(screen.queryByText(/AWS Secrets Manager: aws:/)).toBeNull();

    fireEvent.change(screen.getByLabelText('Password'), {
      target: { value: 'aws:prod/db#password' },
    });
    await screen.findByText('The aws secret store is not enabled in this deployment.');
  });

  it('shows no secret-reference help when no provider is enabled', async () => {
    render(wrap(<DatasourceCreateWizardPage />));

    await screen.findByText('PostgreSQL');
    fireEvent.click(screen.getByText('PostgreSQL'));

    await screen.findByLabelText('Password');
    expect(screen.queryByText(/HashiCorp Vault/)).toBeNull();
  });

  it('POSTs once on first submit and advances to test step', async () => {
    createDatasource.mockResolvedValueOnce(baseDatasource);

    render(wrap(<DatasourceCreateWizardPage />));

    await screen.findByText('PostgreSQL');
    fireEvent.click(screen.getByText('PostgreSQL'));

    await screen.findByLabelText('Name');
    await fillConnectionAndSubmit('Save and test');

    await waitFor(() => expect(createDatasource).toHaveBeenCalledTimes(1));
    expect(createDatasource).toHaveBeenCalledWith(
      expect.objectContaining({
        name: 'Prod PG',
        host: 'db.internal',
        db_type: 'POSTGRESQL',
        ai_analysis_enabled: false,
        ai_config_id: null,
      }),
    );
    expect(updateDatasource).not.toHaveBeenCalled();

    await screen.findByRole('button', { name: /Test connection/ });
  });

  it('renders the Snowflake connection form and sends host + database + optional URL override', async () => {
    getDatasourceTypes.mockResolvedValue(warehouseTypesResponse);
    createDatasource.mockResolvedValueOnce({
      ...baseDatasource,
      db_type: 'SNOWFLAKE',
      port: null,
    });

    render(wrap(<DatasourceCreateWizardPage />));

    const cards = await screen.findAllByText('Snowflake');
    fireEvent.click(cards[0]!);

    // Account host replaces host; port is never asked for a warehouse.
    await screen.findByLabelText('Account host');
    expect(screen.queryByLabelText('Port')).toBeNull();
    expect(screen.getByLabelText('Password or private key (PEM)')).toBeInTheDocument();

    fireEvent.change(screen.getByLabelText('Name'), { target: { value: 'Wh' } });
    fireEvent.change(screen.getByLabelText('Account host'), {
      target: { value: 'xy1.eu-central-1.snowflakecomputing.com' },
    });
    fireEvent.change(screen.getByLabelText('Database name'), {
      target: { value: 'ANALYTICS' },
    });
    fireEvent.change(screen.getByLabelText('Username'), { target: { value: 'svc' } });
    fireEvent.change(screen.getByLabelText('Password or private key (PEM)'), {
      target: { value: 'hunter2' },
    });
    fireEvent.click(screen.getByRole('button', { name: 'Save and test' }));

    await waitFor(() => expect(createDatasource).toHaveBeenCalledTimes(1));
    expect(createDatasource).toHaveBeenCalledWith(
      expect.objectContaining({
        db_type: 'SNOWFLAKE',
        host: 'xy1.eu-central-1.snowflakecomputing.com',
        database_name: 'ANALYTICS',
        username: 'svc',
      }),
    );
    expect(createDatasource.mock.calls[0]?.[0]).not.toHaveProperty('port');
    expect(createDatasource.mock.calls[0]?.[0]).not.toHaveProperty('jdbc_url_override');
    // Left blank for a password credential, so it is omitted rather than sent empty.
    expect(createDatasource.mock.calls[0]?.[0]).not.toHaveProperty('private_key_passphrase');
  });

  it('refuses a Snowflake URL override that carries a credential (#1520)', async () => {
    getDatasourceTypes.mockResolvedValue(warehouseTypesResponse);

    render(wrap(<DatasourceCreateWizardPage />));

    const cards = await screen.findAllByText('Snowflake');
    fireEvent.click(cards[0]!);
    await screen.findByLabelText('Account host');

    fireEvent.change(screen.getByLabelText('Name'), { target: { value: 'Wh' } });
    fireEvent.change(screen.getByLabelText('Account host'), {
      target: { value: 'xy1.eu-central-1.snowflakecomputing.com' },
    });
    fireEvent.change(screen.getByLabelText('Database name'), {
      target: { value: 'ANALYTICS' },
    });
    fireEvent.change(screen.getByLabelText('Username'), { target: { value: 'svc' } });
    fireEvent.change(screen.getByLabelText('Password or private key (PEM)'), {
      target: { value: 'hunter2' },
    });
    fireEvent.change(screen.getByLabelText('JDBC URL override (advanced)'), {
      target: { value: 'jdbc:snowflake://xy1.snowflakecomputing.com/?token=s3cret' },
    });
    fireEvent.click(screen.getByRole('button', { name: 'Save and test' }));

    expect(
      await screen.findByText(/Don't put a password, token or other secret in the URL/i),
    ).toBeInTheDocument();
    expect(createDatasource).not.toHaveBeenCalled();
  });

  it('sends the private key passphrase for a passphrase-protected Snowflake key', async () => {
    getDatasourceTypes.mockResolvedValue(warehouseTypesResponse);
    createDatasource.mockResolvedValueOnce({
      ...baseDatasource,
      db_type: 'SNOWFLAKE',
      port: null,
    });

    render(wrap(<DatasourceCreateWizardPage />));

    const cards = await screen.findAllByText('Snowflake');
    fireEvent.click(cards[0]!);
    await screen.findByLabelText('Account host');

    fireEvent.change(screen.getByLabelText('Name'), { target: { value: 'Wh' } });
    fireEvent.change(screen.getByLabelText('Account host'), {
      target: { value: 'xy1.eu-central-1.snowflakecomputing.com' },
    });
    fireEvent.change(screen.getByLabelText('Database name'), {
      target: { value: 'ANALYTICS' },
    });
    fireEvent.change(screen.getByLabelText('Username'), { target: { value: 'svc' } });
    fireEvent.change(screen.getByLabelText('Password or private key (PEM)'), {
      target: { value: '-----BEGIN ENCRYPTED PRIVATE KEY-----\nabc\n-----END ENCRYPTED PRIVATE KEY-----' },
    });
    fireEvent.change(screen.getByLabelText('Private key passphrase'), {
      target: { value: 'hunter2' },
    });
    fireEvent.click(screen.getByRole('button', { name: 'Save and test' }));

    await waitFor(() => expect(createDatasource).toHaveBeenCalledTimes(1));
    expect(createDatasource).toHaveBeenCalledWith(
      expect.objectContaining({ private_key_passphrase: 'hunter2' }),
    );
  });

  it('does not offer a private key passphrase for a non-Snowflake warehouse', async () => {
    getDatasourceTypes.mockResolvedValue(warehouseTypesResponse);
    render(wrap(<DatasourceCreateWizardPage />));
    const cards = await screen.findAllByText('Google BigQuery');
    fireEvent.click(cards[0]!);
    await screen.findByLabelText('GCP project');
    expect(screen.queryByLabelText('Private key passphrase')).toBeNull();
  });

  it('renders the BigQuery connection form and sends project + service-account JSON only', async () => {
    getDatasourceTypes.mockResolvedValue(warehouseTypesResponse);
    createDatasource.mockResolvedValueOnce({
      ...baseDatasource,
      db_type: 'BIGQUERY',
    });

    render(wrap(<DatasourceCreateWizardPage />));

    const cards = await screen.findAllByText('Google BigQuery');
    fireEvent.click(cards[0]!);

    // Cloud-credentials model: no host/port/username fields.
    await screen.findByLabelText('GCP project');
    expect(screen.queryByLabelText('Host')).toBeNull();
    expect(screen.queryByLabelText('Port')).toBeNull();
    expect(screen.queryByLabelText('Username')).toBeNull();

    fireEvent.change(screen.getByLabelText('Name'), { target: { value: 'Bq' } });
    fireEvent.change(screen.getByLabelText('GCP project'), {
      target: { value: 'my-project.analytics' },
    });
    fireEvent.change(screen.getByLabelText('Service account key (JSON)'), {
      target: { value: '{"type":"service_account"}' },
    });
    fireEvent.click(screen.getByRole('button', { name: 'Save and test' }));

    await waitFor(() => expect(createDatasource).toHaveBeenCalledTimes(1));
    expect(createDatasource).toHaveBeenCalledWith(
      expect.objectContaining({
        db_type: 'BIGQUERY',
        database_name: 'my-project.analytics',
        username: '',
        password: '{"type":"service_account"}',
      }),
    );
    expect(createDatasource.mock.calls[0]?.[0]).not.toHaveProperty('host');
  });

  it('renders the Databricks connection form and requires the warehouse HTTP path', async () => {
    getDatasourceTypes.mockResolvedValue(warehouseTypesResponse);
    createDatasource.mockResolvedValueOnce({
      ...baseDatasource,
      db_type: 'DATABRICKS',
    });

    render(wrap(<DatasourceCreateWizardPage />));

    const cards = await screen.findAllByText('Databricks SQL');
    fireEvent.click(cards[0]!);

    await screen.findByLabelText('Workspace host');
    expect(screen.queryByLabelText('Port')).toBeNull();
    expect(screen.queryByLabelText('Username')).toBeNull();

    fireEvent.change(screen.getByLabelText('Name'), { target: { value: 'Lake' } });
    fireEvent.change(screen.getByLabelText('Workspace host'), {
      target: { value: 'adb-123.azuredatabricks.net' },
    });
    fireEvent.change(screen.getByLabelText('Personal access token'), {
      target: { value: 'dapi-token' },
    });
    // Missing warehouse HTTP path blocks submission.
    fireEvent.click(screen.getByRole('button', { name: 'Save and test' }));
    await screen.findByText(
      "The SQL warehouse HTTP path from the warehouse's connection details (/sql/1.0/warehouses/<id>).",
      { selector: '.ant-form-item-explain-error' },
    );
    expect(createDatasource).not.toHaveBeenCalled();

    fireEvent.change(screen.getByLabelText('Warehouse HTTP path'), {
      target: { value: '/sql/1.0/warehouses/abc123def456' },
    });
    fireEvent.click(screen.getByRole('button', { name: 'Save and test' }));

    await waitFor(() => expect(createDatasource).toHaveBeenCalledTimes(1));
    expect(createDatasource).toHaveBeenCalledWith(
      expect.objectContaining({
        db_type: 'DATABRICKS',
        host: 'adb-123.azuredatabricks.net',
        username: '',
        password: 'dapi-token',
        jdbc_url_override: '/sql/1.0/warehouses/abc123def456',
      }),
    );
  });

  async function reachTestStep() {
    createDatasource.mockResolvedValueOnce(baseDatasource);
    render(wrap(<DatasourceCreateWizardPage />));
    await screen.findByText('PostgreSQL');
    fireEvent.click(screen.getByText('PostgreSQL'));
    await screen.findByLabelText('Name');
    await fillConnectionAndSubmit('Save and test');
    await screen.findByRole('button', { name: /Test connection/ });
  }

  it('goes back from the test step and continues without saving when nothing changed', async () => {
    await reachTestStep();

    fireEvent.click(screen.getByRole('button', { name: /Back/ }));
    await screen.findByLabelText('Name');
    // The database type is fixed once the datasource exists.
    expect(screen.queryByRole('button', { name: /Back/ })).toBeNull();
    expect(screen.getByText('Prod PG is saved')).toBeInTheDocument();

    fireEvent.click(screen.getByRole('button', { name: 'Next' }));
    await screen.findByRole('button', { name: /Test connection/ });
    expect(updateDatasource).not.toHaveBeenCalled();
    expect(createDatasource).toHaveBeenCalledTimes(1);
  });

  it('updates the saved datasource instead of creating a second one after an edit', async () => {
    await reachTestStep();
    updateDatasource.mockResolvedValueOnce({ ...baseDatasource, host: 'db2.internal' });

    fireEvent.click(screen.getByRole('button', { name: /Back/ }));
    fireEvent.change(await screen.findByLabelText('Host'), { target: { value: 'db2.internal' } });
    expect(screen.getByText('Unsaved changes')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: 'Save changes and re-test' }));

    await waitFor(() => expect(updateDatasource).toHaveBeenCalledTimes(1));
    expect(updateDatasource.mock.calls[0]![0]).toBe('ds-1');
    expect(updateDatasource.mock.calls[0]![1]).toMatchObject({
      host: 'db2.internal',
      password: 'hunter2',
    });
    expect(createDatasource).toHaveBeenCalledTimes(1);
    await screen.findByRole('button', { name: /Test connection/ });
  });

  it('offers to edit the connection when the test fails', async () => {
    testConnection.mockResolvedValueOnce({
      ok: false,
      latency_ms: 0,
      message: 'auth failed',
    } satisfies ConnectionTestResult);
    await reachTestStep();

    fireEvent.click(screen.getByRole('button', { name: /Test connection/ }));
    fireEvent.click(await screen.findByRole('button', { name: /Edit connection/ }));
    expect(await screen.findByLabelText('Host')).toBeInTheDocument();
  });

  function connectionFailure(reason: string, detail = 'The server sentence.') {
    return Object.assign(new Error('failed'), {
      isAxiosError: true,
      response: {
        status: 422,
        data: { error: 'DATASOURCE_CONNECTION_TEST_FAILED', reason, detail, traceId: 'trace-1' },
      },
    });
  }

  it('names the cause of a failed test and takes the admin to the field to fix', async () => {
    testConnection.mockRejectedValueOnce(connectionFailure('AUTHENTICATION'));
    await reachTestStep();

    fireEvent.click(screen.getByRole('button', { name: /Test connection/ }));
    expect(await screen.findByText('The database refused the credentials')).toBeInTheDocument();
    expect(screen.getByText('The server sentence.')).toBeInTheDocument();
    expect(screen.getByText('trace-1')).toBeInTheDocument();

    fireEvent.click(screen.getByRole('button', { name: /Fix Username/ }));
    expect(await screen.findByLabelText('Username')).toHaveFocus();

    // Leaving and coming back by the ordinary route opens the form at the top again.
    fireEvent.click(screen.getByRole('button', { name: 'Next' }));
    await screen.findByRole('button', { name: /Test connection/ });
    fireEvent.click(screen.getByRole('button', { name: /Back/ }));
    expect(await screen.findByLabelText('Name')).toHaveFocus();
  });

  it('focuses the API key of a search engine that signs in with one', async () => {
    getDatasourceTypes.mockResolvedValue({
      types: [
        { ...typesResponse.types[0]!, code: 'ELASTICSEARCH', display_name: 'Elasticsearch' },
      ],
    });
    createDatasource.mockResolvedValueOnce({ ...baseDatasource, db_type: 'ELASTICSEARCH' });
    testConnection.mockRejectedValueOnce(connectionFailure('AUTHENTICATION'));
    render(wrap(<DatasourceCreateWizardPage />));
    fireEvent.click((await screen.findAllByText('Elasticsearch'))[0]!);
    fireEvent.change(await screen.findByLabelText('Name'), { target: { value: 'Es' } });
    fireEvent.change(screen.getByLabelText('Host'), { target: { value: 'es.internal' } });
    fireEvent.click(screen.getByLabelText('API key'));
    fireEvent.change(await screen.findByLabelText('API key', { selector: '#api_key' }), {
      target: { value: 'k' },
    });
    fireEvent.click(screen.getByRole('button', { name: 'Save and test' }));

    fireEvent.click(await screen.findByRole('button', { name: /Test connection/ }));
    fireEvent.click(await screen.findByRole('button', { name: /Fix API key/ }));
    expect(await screen.findByLabelText('API key', { selector: '#api_key' })).toHaveFocus();
  });

  it('keeps the plain edit button when the cause names no field', async () => {
    testConnection.mockRejectedValueOnce(connectionFailure('UNKNOWN'));
    await reachTestStep();

    fireEvent.click(screen.getByRole('button', { name: /Test connection/ }));
    expect(await screen.findByText('The cause could not be determined')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /^Fix/ })).toBeNull();
    fireEvent.click(screen.getByRole('button', { name: /Edit connection/ }));
    expect(await screen.findByLabelText('Name')).toHaveFocus();
  });

  it('sends a missing uploaded driver to the custom drivers page', async () => {
    createDatasource.mockResolvedValueOnce({ ...baseDatasource, custom_driver_id: 'drv-1' });
    const err = connectionFailure('UNAVAILABLE');
    err.response.data.error = 'DATASOURCE_DRIVER_UNAVAILABLE';
    testConnection.mockRejectedValueOnce(err);
    await reachTestStep();

    fireEvent.click(screen.getByRole('button', { name: /Test connection/ }));
    expect(await screen.findByText('Open custom JDBC drivers')).toHaveAttribute(
      'href',
      '/admin/drivers',
    );
    expect(screen.queryByText('Open connectors')).toBeNull();
  });

  it('puts a taken name on the name field and stays on the connection step', async () => {
    createDatasource.mockRejectedValueOnce(
      Object.assign(new Error('conflict'), {
        isAxiosError: true,
        response: { status: 409, data: { error: 'DATASOURCE_NAME_ALREADY_EXISTS' } },
      }),
    );
    render(wrap(<DatasourceCreateWizardPage />));
    await screen.findByText('PostgreSQL');
    fireEvent.click(screen.getByText('PostgreSQL'));
    await screen.findByLabelText('Name');
    await fillConnectionAndSubmit('Save and test');

    await waitFor(() =>
      expect(document.querySelector('.ant-form-item-explain-error')?.textContent).toMatch(
        /already exists/,
      ),
    );
    expect(screen.getByRole('button', { name: 'Save and test' })).toBeInTheDocument();
  });

  it('shows any other save failure above the form', async () => {
    createDatasource.mockRejectedValueOnce(problemError('boom'));
    render(wrap(<DatasourceCreateWizardPage />));
    await screen.findByText('PostgreSQL');
    fireEvent.click(screen.getByText('PostgreSQL'));
    await screen.findByLabelText('Name');
    await fillConnectionAndSubmit('Save and test');

    expect(await screen.findByText('boom')).toBeInTheDocument();
    expect(screen.getByRole('alert')).toBeInTheDocument();
  });

  it('cancels straight to the list when nothing was entered', async () => {
    render(wrap(<DatasourceCreateWizardPage />));
    await screen.findByText('PostgreSQL');
    fireEvent.click(screen.getByRole('button', { name: 'Cancel' }));
    expect(navigateMock).toHaveBeenCalledWith('/datasources');
  });

  it('asks before discarding typed connection details', async () => {
    render(wrap(<DatasourceCreateWizardPage />));
    await screen.findByText('PostgreSQL');
    fireEvent.click(screen.getByText('PostgreSQL'));
    fireEvent.change(await screen.findByLabelText('Name'), { target: { value: 'x' } });
    fireEvent.click(screen.getByRole('button', { name: 'Cancel' }));

    expect((await screen.findAllByText('Discard unsaved changes?')).length).toBeGreaterThan(0);
    expect(navigateMock).not.toHaveBeenCalled();
    fireEvent.click(screen.getByRole('button', { name: 'Discard changes' }));
    await waitFor(() => expect(navigateMock).toHaveBeenCalledWith('/datasources'));
  });

  it('says the datasource is kept when cancelling after it was saved', async () => {
    await reachTestStep();
    fireEvent.click(screen.getByRole('button', { name: 'Cancel' }));

    expect((await screen.findAllByText('Leave the wizard?')).length).toBeGreaterThan(0);
    expect(screen.getByText(/Prod PG is already saved/)).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: 'Leave' }));
    await waitFor(() => expect(navigateMock).toHaveBeenCalledWith('/datasources'));
  });

  it('saves the configuration, then the review policy, then opens the settings page', async () => {
    createDatasource.mockResolvedValueOnce(baseDatasource);
    const testOk: ConnectionTestResult = {
      ok: true,
      latency_ms: 42,
      message: null,
    };
    testConnection.mockResolvedValueOnce(testOk);
    updateDatasource.mockResolvedValueOnce({
      ...baseDatasource,
      connection_pool_size: 20,
    });

    render(wrap(<DatasourceCreateWizardPage />));

    await screen.findByText('PostgreSQL');
    fireEvent.click(screen.getByText('PostgreSQL'));

    await screen.findByLabelText('Name');
    await fillConnectionAndSubmit('Save and test');

    const testBtn = await screen.findByRole('button', {
      name: /Test connection/,
    });
    fireEvent.click(testBtn);

    await waitFor(() => expect(testConnection).toHaveBeenCalledWith('ds-1'));
    await waitFor(() =>
      expect(screen.getByRole('button', { name: 'Next' })).toBeEnabled(),
    );

    fireEvent.click(screen.getByRole('button', { name: 'Next' }));

    await screen.findByLabelText('Connection pool size');
    fireEvent.click(
      screen.getByRole('button', { name: 'Save and continue' }),
    );

    await waitFor(() => expect(updateDatasource).toHaveBeenCalledTimes(1));
    expect(updateDatasource).toHaveBeenCalledWith(
      'ds-1',
      expect.objectContaining({
        connection_pool_size: 10,
        max_rows_per_query: 10_000,
        ai_analysis_enabled: false,
        clear_ai_config: true,
      }),
    );
    expect(updateDatasource.mock.calls[0]?.[1]).not.toHaveProperty('review_plan_id');
    expect(navigateMock).not.toHaveBeenCalled();

    fireEvent.mouseDown(await screen.findByLabelText('Review plan'));
    fireEvent.click(await screen.findByText('Two approvers'));
    updateDatasource.mockResolvedValueOnce(baseDatasource);
    fireEvent.click(screen.getByRole('button', { name: 'Save and finish' }));

    await waitFor(() => expect(updateDatasource).toHaveBeenCalledTimes(2));
    expect(updateDatasource).toHaveBeenLastCalledWith('ds-1', { review_plan_id: 'plan-1' });
    await waitFor(() =>
      expect(navigateMock).toHaveBeenCalledWith('/datasources/ds-1/settings'),
    );
  });

  async function reachSettingsStep() {
    const testBtn = await screen.findByRole('button', { name: /Test connection/ });
    fireEvent.click(testBtn);
    await waitFor(() => expect(screen.getByRole('button', { name: 'Next' })).toBeEnabled());
    fireEvent.click(screen.getByRole('button', { name: 'Next' }));
    await screen.findByLabelText('Connection pool size');
  }

  it('offers the bytes-scanned cap on a warehouse and sends it in bytes (#941)', async () => {
    getDatasourceTypes.mockResolvedValue(warehouseTypesResponse);
    const bigQuery = { ...baseDatasource, db_type: 'BIGQUERY' as const };
    createDatasource.mockResolvedValueOnce(bigQuery);
    testConnection.mockResolvedValueOnce({ ok: true, latency_ms: 5, message: null });
    updateDatasource.mockResolvedValueOnce(bigQuery);

    render(wrap(<DatasourceCreateWizardPage />));
    const cards = await screen.findAllByText('Google BigQuery');
    fireEvent.click(cards[0]!);
    await screen.findByLabelText('GCP project');
    fireEvent.change(screen.getByLabelText('Name'), { target: { value: 'Bq' } });
    fireEvent.change(screen.getByLabelText('GCP project'), { target: { value: 'p.a' } });
    fireEvent.change(screen.getByLabelText('Service account key (JSON)'), {
      target: { value: '{"type":"service_account"}' },
    });
    fireEvent.click(screen.getByRole('button', { name: 'Save and test' }));
    await reachSettingsStep();

    fireEvent.change(screen.getByLabelText('Max bytes scanned per query'), {
      target: { value: '3' },
    });
    fireEvent.click(screen.getByRole('button', { name: 'Save and continue' }));

    await waitFor(() => expect(updateDatasource).toHaveBeenCalledTimes(1));
    expect(updateDatasource).toHaveBeenCalledWith(
      'ds-1',
      expect.objectContaining({
        max_bytes_scanned_per_query: 3_000_000_000,
        bytes_cap_missing_estimate: 'REQUIRE_REVIEW',
      }),
    );
  });

  it('never offers or sends the bytes-scanned cap on a relational datasource', async () => {
    createDatasource.mockResolvedValueOnce(baseDatasource);
    testConnection.mockResolvedValueOnce({ ok: true, latency_ms: 5, message: null });
    updateDatasource.mockResolvedValueOnce(baseDatasource);

    render(wrap(<DatasourceCreateWizardPage />));
    await screen.findByText('PostgreSQL');
    fireEvent.click(screen.getByText('PostgreSQL'));
    await screen.findByLabelText('Name');
    await fillConnectionAndSubmit('Save and test');
    await reachSettingsStep();

    expect(screen.queryByLabelText('Max bytes scanned per query')).toBeNull();
    fireEvent.click(screen.getByRole('button', { name: 'Save and continue' }));

    await waitFor(() => expect(updateDatasource).toHaveBeenCalledTimes(1));
    const body = updateDatasource.mock.calls[0]![1] as Record<string, unknown>;
    expect(body).not.toHaveProperty('max_bytes_scanned_per_query');
    expect(body).not.toHaveProperty('bytes_cap_missing_estimate');
  });

  it('disables the Next button until the test passes', async () => {
    createDatasource.mockResolvedValueOnce(baseDatasource);
    testConnection.mockResolvedValueOnce({
      ok: false,
      latency_ms: 0,
      message: 'auth failed',
    } satisfies ConnectionTestResult);

    render(wrap(<DatasourceCreateWizardPage />));

    await screen.findByText('PostgreSQL');
    fireEvent.click(screen.getByText('PostgreSQL'));

    await screen.findByLabelText('Name');
    await fillConnectionAndSubmit('Save and test');

    await screen.findByRole('button', { name: /Test connection/ });

    const nextBtn = screen.getByRole('button', { name: 'Next' });
    expect(nextBtn).toBeDisabled();
  });

  describe('the Access step (#1443)', () => {
    async function openSettings(saved: Datasource = baseDatasource) {
      createDatasource.mockResolvedValueOnce(saved);
      testConnection.mockResolvedValueOnce({ ok: true, latency_ms: 5, message: null });
      render(wrap(<DatasourceCreateWizardPage />));
      fireEvent.click(await screen.findByText('PostgreSQL'));
      await screen.findByLabelText('Name');
      await fillConnectionAndSubmit('Save and test');
      await reachSettingsStep();
    }

    async function openAccess(saved: Datasource = baseDatasource) {
      await openSettings(saved);
      updateDatasource.mockResolvedValueOnce(saved);
      fireEvent.click(screen.getByRole('button', { name: 'Save and continue' }));
      await screen.findByLabelText('Review plan');
    }

    const stepItem = (title: string) =>
      [...document.querySelectorAll('.ant-steps-item')].find(
        (node) => node.querySelector('.ant-steps-item-title')?.firstChild?.textContent === title,
      );

    it('is the fifth step', async () => {
      await openSettings();
      const titles = [...document.querySelectorAll('.ant-steps-item-title')].map(
        (node) => node.textContent,
      );
      expect(titles).toEqual([
        'Database type',
        'Connection details',
        'Connection test',
        'Configuration',
        'Access',
      ]);
    });

    it('leaves the review decision to the plan: no per-datasource review switch, none sent', async () => {
      await openSettings();
      expect(screen.queryByText(/require review/i)).toBeNull();
      updateDatasource.mockResolvedValue(baseDatasource);
      fireEvent.click(screen.getByRole('button', { name: 'Save and continue' }));
      await screen.findByLabelText('Review plan');
      expect(screen.queryByText(/require review/i)).toBeNull();
      fireEvent.click(screen.getByRole('button', { name: 'Save and finish' }));

      await waitFor(() => expect(updateDatasource).toHaveBeenCalledTimes(2));
      for (const [, sent] of updateDatasource.mock.calls) {
        expect(sent).not.toHaveProperty('require_review_reads');
        expect(sent).not.toHaveProperty('require_review_writes');
      }
    });

    it('finishes without a review plan', async () => {
      await openAccess();
      updateDatasource.mockResolvedValueOnce(baseDatasource);
      fireEvent.click(screen.getByRole('button', { name: 'Save and finish' }));

      await waitFor(() =>
        expect(navigateMock).toHaveBeenCalledWith('/datasources/ds-1/settings'),
      );
      expect(updateDatasource).toHaveBeenLastCalledWith('ds-1', { review_plan_id: null });
    });

    it('stays on the step and shows why when the save fails', async () => {
      await openAccess();
      updateDatasource.mockRejectedValueOnce(problemError('boom'));
      fireEvent.click(screen.getByRole('button', { name: 'Save and finish' }));

      expect(await screen.findByText('boom')).toBeInTheDocument();
      expect(navigateMock).not.toHaveBeenCalled();
      expect(screen.getByLabelText('Review plan')).toBeInTheDocument();
    });

    it('opens after an edited configuration is saved, and Back shows the saved values', async () => {
      await openSettings();
      fireEvent.change(screen.getByLabelText('Max rows per query'), { target: { value: '777' } });
      updateDatasource.mockResolvedValueOnce({ ...baseDatasource, max_rows_per_query: 777 });
      fireEvent.click(screen.getByRole('button', { name: 'Save and continue' }));

      await screen.findByLabelText('Review plan');
      expect(screen.queryByText('Unsaved changes')).toBeNull();
      fireEvent.click(screen.getByRole('button', { name: /Back/ }));
      expect(await screen.findByLabelText('Max rows per query')).toHaveValue('777');
    });

    it('asks before discarding an unsaved review choice', async () => {
      await openAccess();
      expect(screen.queryByText('Unsaved changes')).toBeNull();
      fireEvent.mouseDown(screen.getByLabelText('Review plan'));
      fireEvent.click(await screen.findByText('Two approvers'));
      expect(await screen.findByText('Unsaved changes')).toBeInTheDocument();
      fireEvent.click(screen.getByRole('button', { name: 'Cancel' }));
      expect((await screen.findAllByText('Leave the wizard?')).length).toBeGreaterThan(0);
      expect(navigateMock).not.toHaveBeenCalled();
    });

    it('stays closed while the configuration has unsaved edits', async () => {
      await openAccess();
      fireEvent.click(screen.getByRole('button', { name: /Back/ }));
      const access = () => stepItem('Access');
      const rows = await screen.findByLabelText('Max rows per query');
      expect(access()).toHaveAttribute('role', 'button');

      fireEvent.change(rows, { target: { value: '5' } });
      await waitFor(() => expect(access()).not.toHaveAttribute('role', 'button'));

      // The browser's Forward button can still ask for the closed step: the edits stay on screen.
      fireEvent.click(screen.getByText('access link'));
      await waitFor(() => expect(screen.getByLabelText('Max rows per query')).toHaveValue('5'));
      expect(screen.queryByLabelText('Review plan')).toBeNull();
    });

    it('closes every later step while the connection has unsaved edits', async () => {
      await openAccess();
      fireEvent.click(stepItem('Connection details')!);
      const host = await screen.findByLabelText('Host');
      for (const title of ['Connection test', 'Configuration', 'Access']) {
        expect(stepItem(title)).toHaveAttribute('role', 'button');
      }

      fireEvent.change(host, { target: { value: 'db2.internal' } });
      for (const title of ['Connection test', 'Configuration', 'Access']) {
        await waitFor(() => expect(stepItem(title)).not.toHaveAttribute('role', 'button'));
      }
      expect(screen.getByRole('button', { name: 'Save changes and re-test' })).toBeInTheDocument();
    });

    const pickEnvironment = async (label: string) => {
      fireEvent.mouseDown(screen.getByLabelText('Environment'));
      const option = await waitFor(() => {
        const found = [...document.querySelectorAll('.ant-select-item-option')].find(
          (node) => node.textContent === label,
        );
        expect(found).toBeDefined();
        return found!;
      });
      fireEvent.click(option);
    };

    it('clears an environment and a bytes cap that a first save had set', async () => {
      const stored: Datasource = {
        ...baseDatasource,
        db_type: 'BIGQUERY',
        environment: 'PRODUCTION',
        max_bytes_scanned_per_query: 2_000_000_000,
      };
      // Only the first configuration save sets them: the wizard has to remember its answer.
      await openSettings({ ...baseDatasource, db_type: 'BIGQUERY' });
      fireEvent.change(screen.getByLabelText('Max bytes scanned per query'), {
        target: { value: '2' },
      });
      await pickEnvironment('Production');
      updateDatasource.mockResolvedValueOnce(stored);
      fireEvent.click(screen.getByRole('button', { name: 'Save and continue' }));
      await screen.findByLabelText('Review plan');
      fireEvent.click(screen.getByRole('button', { name: /Back/ }));
      fireEvent.change(await screen.findByLabelText('Max bytes scanned per query'), {
        target: { value: '' },
      });
      await pickEnvironment('Not set (organization default rules)');
      updateDatasource.mockResolvedValueOnce(stored);
      fireEvent.click(screen.getByRole('button', { name: 'Save and continue' }));

      await waitFor(() => expect(updateDatasource).toHaveBeenCalledTimes(2));
      expect(updateDatasource).toHaveBeenLastCalledWith(
        'ds-1',
        expect.objectContaining({
          environment: null,
          clear_environment: true,
          clear_max_bytes_scanned_per_query: true,
        }),
      );
    });
  });

  describe('pasting a connection string (#1442)', () => {
    const pg = typesResponse.types[0]!;
    const mysql = {
      ...pg,
      code: 'MYSQL' as const,
      display_name: 'MySQL',
      default_port: 3306,
      jdbc_url_template: 'jdbc:mysql://{host}:{port}/{database_name}',
    };
    const uploaded = {
      ...pg,
      code: 'CUSTOM' as const,
      display_name: 'Vendor driver',
      default_port: 0,
      jdbc_url_template: '',
      source: 'uploaded' as const,
      custom_driver_id: 'drv-1',
    };

    const paste = async (raw: string) => {
      const input = await screen.findByLabelText('Connection string');
      fireEvent.paste(input, { clipboardData: { getData: () => raw } });
    };

    it('picks the engine, opens the connection step filled in and sends the password once', async () => {
      createDatasource.mockResolvedValueOnce(baseDatasource);
      render(wrap(<DatasourceCreateWizardPage />));

      await paste('postgres://svc:hunter2@db.internal:5433/appdb?sslmode=verify-ca&foo=bar');

      expect(await screen.findByLabelText('Host')).toHaveValue('db.internal');
      expect(screen.getByLabelText('Port')).toHaveValue('5433');
      expect(screen.getByLabelText('Database name')).toHaveValue('appdb');
      expect(screen.getByLabelText('Username')).toHaveValue('svc');
      expect(screen.getByLabelText('Password')).toHaveValue('hunter2');
      expect(screen.getByLabelText('Connection string')).toHaveValue('');
      expect(await screen.findByText('PostgreSQL connection string applied')).toBeInTheDocument();
      expect(document.body.textContent).not.toContain('hunter2');
      const holders = Array.from(document.querySelectorAll<HTMLInputElement>('input, textarea'))
        .filter((field) => field.value.includes('hunter2'))
        .map((field) => field.id);
      expect(holders).toEqual(['password']);
      expect(screen.getByText('Unsaved changes')).toBeInTheDocument();

      fireEvent.change(screen.getByLabelText('Name'), { target: { value: 'Prod PG' } });
      fireEvent.click(screen.getByRole('button', { name: 'Save and test' }));
      await waitFor(() => expect(createDatasource).toHaveBeenCalledTimes(1));
      expect(createDatasource.mock.calls[0]?.[0]).toMatchObject({
        host: 'db.internal',
        port: 5433,
        ssl_mode: 'VERIFY_CA',
        password: 'hunter2',
      });

      // The summary describes a form that is saved by now.
      await screen.findByRole('button', { name: /Test connection/ });
      fireEvent.click(screen.getByRole('button', { name: /Back/ }));
      await screen.findByLabelText('Host');
      await new Promise((resolve) => setTimeout(resolve, 200));
      expect(screen.queryByText('PostgreSQL connection string applied')).toBeNull();
    });

    it('stays on the type step when the driver is unavailable', async () => {
      getDatasourceTypes.mockResolvedValue({
        types: [pg, { ...mysql, driver_status: 'UNAVAILABLE' }],
      });
      render(wrap(<DatasourceCreateWizardPage />));

      await paste('mysql://svc:hunter2@h/d');

      await screen.findByText(/MySQL connection string, but its driver is not available/);
      expect(screen.queryByLabelText('Host')).toBeNull();
      expect(screen.queryByText('Unsaved changes')).toBeNull();
    });

    it('changes nothing for a string it does not recognise', async () => {
      render(wrap(<DatasourceCreateWizardPage />));
      await paste('hunter2');
      await screen.findByText(/not a connection string AccessFlow recognises/);
      expect(screen.queryByLabelText('Host')).toBeNull();
      expect(document.body.textContent).not.toContain('hunter2');
    });

    it('refuses a string for another engine once a type is chosen', async () => {
      getDatasourceTypes.mockResolvedValue({ types: [pg, mysql] });
      render(wrap(<DatasourceCreateWizardPage />));
      fireEvent.click(await screen.findByText('PostgreSQL'));
      await screen.findByLabelText('Host');

      await paste('mysql://svc:hunter2@h/d');

      await screen.findByText(/This is a MySQL connection string, but you chose PostgreSQL/);
      expect(screen.getByLabelText('Host')).toHaveValue('');
      expect(screen.getByLabelText('Password')).toHaveValue('');
    });

    it('does not carry a password or a TLS mode over to the next string', async () => {
      render(wrap(<DatasourceCreateWizardPage />));
      await paste('postgres://svc:hunter2@a:5433/appdb?sslmode=disable');
      await waitFor(() => expect(screen.getByLabelText('Host')).toHaveValue('a'));

      await paste('hunter3');
      await screen.findByText(/not a connection string AccessFlow recognises/);
      expect(screen.getByLabelText('Password')).toHaveValue('hunter2');

      await paste('postgres://b/other');
      await waitFor(() => expect(screen.getByLabelText('Host')).toHaveValue('b'));
      expect(screen.getByLabelText('Password')).toHaveValue('');
      expect(screen.getByLabelText('Username')).toHaveValue('');
      expect(screen.getByLabelText('Port')).toHaveValue('5432');
      expect(screen.queryByText('Disable')).toBeNull();
    });

    it('drops the pasted values when another type is chosen by hand', async () => {
      getDatasourceTypes.mockResolvedValue({ types: [pg, mysql] });
      render(wrap(<DatasourceCreateWizardPage />));
      await paste('postgres://svc:hunter2@a:5433/appdb');
      await screen.findByLabelText('Host');
      fireEvent.click(screen.getByRole('button', { name: /Back/ }));
      fireEvent.click(await screen.findByText('MySQL'));

      expect(await screen.findByLabelText('Host')).toHaveValue('');
      expect(screen.getByLabelText('Password')).toHaveValue('');
      expect(screen.getByLabelText('Port')).toHaveValue('3306');
    });

    it('forgets the summary when another type is chosen by hand', async () => {
      render(wrap(<DatasourceCreateWizardPage />));
      await paste('hunter2');
      await screen.findByText(/not a connection string AccessFlow recognises/);
      fireEvent.click(screen.getByText('PostgreSQL'));
      await screen.findByLabelText('Host');
      await waitFor(() =>
        expect(screen.queryByText(/not a connection string AccessFlow recognises/)).toBeNull(),
      );
    });

    it('offers no connection string for a type that has none', async () => {
      getDatasourceTypes.mockResolvedValue(warehouseTypesResponse);
      render(wrap(<DatasourceCreateWizardPage />));
      fireEvent.click((await screen.findAllByText('Google BigQuery'))[0]!);
      await screen.findByLabelText('GCP project');
      expect(screen.queryByLabelText('Connection string')).toBeNull();
    });

    it('sends a free-form URL without the credentials pasted with it', async () => {
      getDatasourceTypes.mockResolvedValue({ types: [uploaded] });
      createDatasource.mockResolvedValueOnce({ ...baseDatasource, db_type: 'CUSTOM' });
      render(wrap(<DatasourceCreateWizardPage />));
      fireEvent.click(await screen.findByText('Vendor driver'));

      await paste('jdbc:vendor://svc:hunter2@h:1/d');
      expect(screen.getByLabelText('JDBC URL')).toHaveValue('jdbc:vendor://h:1/d');

      fireEvent.change(screen.getByLabelText('Name'), { target: { value: 'V' } });
      fireEvent.click(screen.getByRole('button', { name: 'Save and test' }));
      await waitFor(() => expect(createDatasource).toHaveBeenCalledTimes(1));
      expect(createDatasource.mock.calls[0]?.[0]).toMatchObject({
        jdbc_url_override: 'jdbc:vendor://h:1/d',
        username: 'svc',
        password: 'hunter2',
      });
    });

    it('moves credentials typed into the free-form URL to their fields', async () => {
      getDatasourceTypes.mockResolvedValue({ types: [uploaded] });
      render(wrap(<DatasourceCreateWizardPage />));
      fireEvent.click(await screen.findByText('Vendor driver'));
      const url = await screen.findByLabelText('JDBC URL');
      expect(screen.queryByText('Move to the credential fields')).toBeNull();

      fireEvent.change(url, { target: { value: 'jdbc:vendor://h/d?user=svc&password=hunter2' } });
      fireEvent.click(await screen.findByText('Move to the credential fields'));

      await waitFor(() => expect(url).toHaveValue('jdbc:vendor://h/d'));
      expect(screen.getByLabelText('Username')).toHaveValue('svc');
      expect(screen.getByLabelText('Password')).toHaveValue('hunter2');
      expect(screen.queryByText('Move to the credential fields')).toBeNull();
    });
  });
});
