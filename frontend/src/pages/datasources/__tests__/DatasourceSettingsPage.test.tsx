import { describe, expect, it, vi, beforeEach } from 'vitest';
import { fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { App as AntdApp } from 'antd';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import type { ReactNode } from 'react';
import '@/i18n';
import { useAuthStore } from '@/store/authStore';
import type { Datasource, DatasourcePermission, User } from '@/types/api';

const getDatasource = vi.fn();
const updateDatasource = vi.fn();
const testConnection = vi.fn();
const testReplicaConnection = vi.fn();
const listPermissions = vi.fn();
const listGroupPermissions = vi.fn();
const deleteDatasource = vi.fn();
const grantPermission = vi.fn();
const grantGroupPermission = vi.fn();
const getDatasourceSchema = vi.fn();
const listUsers = vi.fn();
const listAllGroups = vi.fn();

vi.mock('@/api/datasources', () => ({
  getDatasource: (...args: unknown[]) => getDatasource(...args),
  updateDatasource: (...args: unknown[]) => updateDatasource(...args),
  testConnection: (...args: unknown[]) => testConnection(...args),
  testReplicaConnection: (...args: unknown[]) => testReplicaConnection(...args),
  listPermissions: (...args: unknown[]) => listPermissions(...args),
  listGroupPermissions: (...args: unknown[]) => listGroupPermissions(...args),
  deleteDatasource: (...args: unknown[]) => deleteDatasource(...args),
  grantPermission: (...args: unknown[]) => grantPermission(...args),
  grantGroupPermission: (...args: unknown[]) => grantGroupPermission(...args),
  revokePermission: vi.fn(),
  revokeGroupPermission: vi.fn(),
  getDatasourceSchema: (...args: unknown[]) => getDatasourceSchema(...args),
  getSecretProviders: () => Promise.resolve({ providers: [] }),
  datasourceKeys: {
    all: ['datasources'] as const,
    lists: () => ['datasources', 'list'] as const,
    details: () => ['datasources', 'detail'] as const,
    detail: (id: string) => ['datasources', 'detail', id] as const,
    schema: (id: string) => ['datasources', 'detail', id, 'schema'] as const,
    permissions: (id: string) => ['datasources', 'detail', id, 'permissions'] as const,
    groupPermissions: (id: string) =>
      ['datasources', 'detail', id, 'permissions', 'groups'] as const,
    types: () => ['datasources', 'types'] as const,
    secretProviders: () => ['datasources', 'secret-providers'] as const,
  },
}));

vi.mock('@/api/changeLedger', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@/api/changeLedger')>()),
  getChangeLedgerSettings: () =>
    Promise.resolve({
      datasource_id: 'ds-1',
      supported: true,
      enabled: false,
      max_rows: 10_000,
      retention_days: 365,
      reject_unrecordable: true,
    }),
}));

vi.mock('@/api/groups', () => ({
  listAllGroups: (...args: unknown[]) => listAllGroups(...args),
  groupKeys: {
    all: ['groups'] as const,
    lists: () => ['groups', 'list'] as const,
  },
}));

vi.mock('@/api/admin', () => ({
  listAiConfigs: () => Promise.resolve([]),
  listUsers: (...args: unknown[]) => listUsers(...args),
  aiConfigKeys: { all: ['aiConfig'] as const, lists: () => ['aiConfig', 'list'] as const },
  userKeys: { all: ['users'] as const, list: (_f: unknown) => ['users', 'list'] as const },
}));

vi.mock('@/api/queries', () => ({
  listQueries: () => Promise.resolve({ content: [], page: 0, size: 20, total_elements: 0, total_pages: 0 }),
  queryKeys: { all: ['queries'] as const, list: (_f: unknown) => ['queries', 'list'] as const },
}));

vi.mock('@/api/reviewPlans', () => ({
  listReviewPlans: () => Promise.resolve([]),
  reviewPlanKeys: { all: ['reviewPlans'] as const, lists: () => ['reviewPlans', 'list'] as const },
}));

vi.mock('@/hooks/useSchemaIntrospect', () => ({
  useSchemaIntrospect: () => ({ data: undefined, isLoading: false, isError: false }),
}));

const { DatasourceSettingsPage } = await import('../DatasourceSettingsPage');

const baseDs: Datasource = {
  id: 'ds-1',
  organization_id: 'org-1',
  name: 'Prod',
  db_type: 'POSTGRESQL',
  host: 'db.internal',
  port: 5432,
  database_name: 'app',
  username: 'svc',
  ssl_mode: 'REQUIRE',
  connection_pool_size: 10,
  max_rows_per_query: 1000,
  require_review_reads: false,
  require_review_writes: true,
  review_plan_id: null,
  ai_analysis_enabled: false,
  ai_config_id: null,
  text_to_sql_enabled: false,
  custom_driver_id: null,
  connector_id: null,
  jdbc_url_override: null,
  read_replicas: [],
  local_datacenter: null,
  active: true,
  created_at: '2026-05-01T00:00:00Z',
  result_cache_enabled: false,
  result_cache_ttl_seconds: null,
};

function wrap(node: ReactNode) {
  const client = new QueryClient({
    defaultOptions: { queries: { retry: false } },
  });
  return (
    <QueryClientProvider client={client}>
      <MemoryRouter initialEntries={['/datasources/ds-1/settings']}>
        <AntdApp>
          <Routes>
            <Route path="/datasources/:id/settings" element={node} />
          </Routes>
        </AntdApp>
      </MemoryRouter>
    </QueryClientProvider>
  );
}

function connectionFailure(reason: string) {
  return Object.assign(new Error('failed'), {
    isAxiosError: true,
    response: {
      status: 422,
      data: {
        error: 'DATASOURCE_CONNECTION_TEST_FAILED',
        reason,
        detail: 'The server sentence.',
        traceId: 'trace-1',
      },
    },
  });
}

describe('DatasourceSettingsPage — header connection test', () => {
  beforeEach(() => {
    getDatasource.mockReset();
    getDatasource.mockResolvedValue(baseDs);
    testConnection.mockReset();
    listPermissions.mockResolvedValue([]);
    listGroupPermissions.mockResolvedValue([]);
    listAllGroups.mockResolvedValue([]);
  });

  it('leaves a failure on the page until it is closed', async () => {
    testConnection.mockRejectedValueOnce(connectionFailure('AUTHENTICATION'));
    render(wrap(<DatasourceSettingsPage />));
    fireEvent.click(await screen.findByRole('button', { name: /Test connection/ }));

    const alert = await screen.findByRole('alert');
    expect(alert).toHaveTextContent('The database refused the credentials');
    expect(alert).toHaveTextContent('The server sentence.');
    expect(alert).toHaveTextContent('trace-1');

    fireEvent.click(alert.querySelector('.ant-alert-close-icon')!);
    await waitFor(() => expect(screen.queryByText('The server sentence.')).toBeNull());
  });

  it('sends a missing uploaded driver to the custom drivers page', async () => {
    getDatasource.mockResolvedValue({ ...baseDs, custom_driver_id: 'drv-1' });
    const err = connectionFailure('UNAVAILABLE');
    err.response.data.error = 'DATASOURCE_DRIVER_UNAVAILABLE';
    testConnection.mockRejectedValueOnce(err);
    render(wrap(<DatasourceSettingsPage />));
    fireEvent.click(await screen.findByRole('button', { name: /Test connection/ }));

    const alert = await screen.findByRole('alert');
    expect(alert).toHaveTextContent('The server sentence.');
    expect(alert.querySelector('a')).toHaveAttribute('href', '/admin/drivers');
  });

  it('drops the failure once the configuration it describes is replaced', async () => {
    testConnection.mockRejectedValueOnce(connectionFailure('AUTHENTICATION'));
    updateDatasource.mockResolvedValue(baseDs);
    render(wrap(<DatasourceSettingsPage />));
    fireEvent.click(await screen.findByRole('button', { name: /Test connection/ }));
    await screen.findByText('The server sentence.');

    fireEvent.click(screen.getByRole('button', { name: /Save changes/ }));
    await waitFor(() => expect(updateDatasource).toHaveBeenCalled());
    await waitFor(() => expect(screen.queryByText('The server sentence.')).toBeNull());
  });

  it('shows an unsuccessful result the same way and clears it on the next success', async () => {
    testConnection.mockResolvedValueOnce({ ok: false, latency_ms: 0, message: 'refused' });
    testConnection.mockResolvedValueOnce({ ok: true, latency_ms: 7, message: null });
    render(wrap(<DatasourceSettingsPage />));
    fireEvent.click(await screen.findByRole('button', { name: /Test connection/ }));
    expect(await screen.findByRole('alert')).toHaveTextContent('refused');

    fireEvent.click(screen.getByRole('button', { name: /Test connection/ }));
    await waitFor(() => expect(screen.queryByText('refused')).toBeNull());
    expect((await screen.findAllByText(/Connected · 7/)).length).toBeGreaterThan(0);
  });
});

describe('DatasourceSettingsPage — read replica section', () => {
  beforeEach(() => {
    getDatasource.mockReset();
    updateDatasource.mockReset();
    testReplicaConnection.mockReset();
    listPermissions.mockReset();
    listPermissions.mockResolvedValue([]);
    listGroupPermissions.mockReset();
    listGroupPermissions.mockResolvedValue([]);
    listAllGroups.mockReset();
    listAllGroups.mockResolvedValue([]);
  });

  it('renders no endpoint rows and an add button when datasource has no replicas', async () => {
    getDatasource.mockResolvedValue(baseDs);

    render(wrap(<DatasourceSettingsPage />));

    await waitFor(() =>
      expect(screen.getByRole('button', { name: /Add replica endpoint/i })).toBeInTheDocument(),
    );
    expect(screen.queryByLabelText('Replica JDBC URL')).not.toBeInTheDocument();
  });

  it('pre-fills one row per configured endpoint', async () => {
    getDatasource.mockResolvedValue({
      ...baseDs,
      read_replicas: [
        { id: 'rep-1', jdbc_url: 'jdbc:postgresql://replica-a:5432/app', username: 'ua' },
        { id: 'rep-2', jdbc_url: 'jdbc:postgresql://replica-b:5432/app', username: 'ub' },
      ],
    });

    render(wrap(<DatasourceSettingsPage />));

    await waitFor(() =>
      expect(screen.getAllByLabelText('Replica JDBC URL')).toHaveLength(2),
    );
    const urls = screen.getAllByLabelText('Replica JDBC URL') as HTMLInputElement[];
    expect(urls[0]!.value).toBe('jdbc:postgresql://replica-a:5432/app');
    expect(urls[1]!.value).toBe('jdbc:postgresql://replica-b:5432/app');
  });

  it('adds an endpoint row and tests it with live values', async () => {
    getDatasource.mockResolvedValue(baseDs);
    testReplicaConnection.mockResolvedValue({ ok: true, latency_ms: 8, message: null });

    render(wrap(<DatasourceSettingsPage />));

    await waitFor(() =>
      expect(screen.getByRole('button', { name: /Add replica endpoint/i })).toBeInTheDocument(),
    );
    fireEvent.click(screen.getByRole('button', { name: /Add replica endpoint/i }));

    await waitFor(() => expect(screen.getByLabelText('Replica JDBC URL')).toBeInTheDocument());
    fireEvent.change(screen.getByLabelText('Replica JDBC URL'), {
      target: { value: 'jdbc:postgresql://r:5432/db' },
    });
    fireEvent.change(screen.getByLabelText('Replica username'), {
      target: { value: 'ru' },
    });
    fireEvent.change(screen.getByLabelText('Replica password'), {
      target: { value: 'rpw' },
    });

    fireEvent.click(screen.getByRole('button', { name: /Test replica/i }));

    await waitFor(() =>
      expect(testReplicaConnection).toHaveBeenCalledWith('ds-1', {
        jdbc_url: 'jdbc:postgresql://r:5432/db',
        username: 'ru',
        password: 'rpw',
        replica_id: undefined,
      }),
    );
  });

  it('names the cause of a failed replica test', async () => {
    getDatasource.mockResolvedValue({
      ...baseDs,
      read_replicas: [
        { id: 'rep-1', jdbc_url: 'jdbc:postgresql://replica:5432/app', username: 'ru' },
      ],
    });
    testReplicaConnection.mockRejectedValueOnce(connectionFailure('HOST_NOT_FOUND'));
    render(wrap(<DatasourceSettingsPage />));
    fireEvent.click(await screen.findByRole('button', { name: /Test replica/i }));
    expect(await screen.findByText('The host name was not found')).toBeInTheDocument();
    expect(screen.getByText('trace-1')).toBeInTheDocument();
  });

  it('falls back to the persisted password via replica_id when none is typed', async () => {
    getDatasource.mockResolvedValue({
      ...baseDs,
      read_replicas: [
        { id: 'rep-1', jdbc_url: 'jdbc:postgresql://replica:5432/app', username: 'replica-user' },
      ],
    });
    testReplicaConnection.mockResolvedValue({ ok: true, latency_ms: 5, message: null });

    render(wrap(<DatasourceSettingsPage />));

    await waitFor(() => expect(screen.getByLabelText('Replica JDBC URL')).toBeInTheDocument());

    fireEvent.click(screen.getByRole('button', { name: /Test replica/i }));

    await waitFor(() =>
      expect(testReplicaConnection).toHaveBeenCalledWith('ds-1', {
        jdbc_url: 'jdbc:postgresql://replica:5432/app',
        username: 'replica-user',
        password: undefined,
        replica_id: 'rep-1',
      }),
    );
  });

  it('submits the endpoint list on save, keeping the stored password when blank', async () => {
    getDatasource.mockResolvedValue({
      ...baseDs,
      read_replicas: [
        { id: 'rep-1', jdbc_url: 'jdbc:postgresql://replica:5432/app', username: 'ru' },
      ],
    });
    updateDatasource.mockResolvedValue(baseDs);

    render(wrap(<DatasourceSettingsPage />));

    await waitFor(() => expect(screen.getByLabelText('Replica JDBC URL')).toBeInTheDocument());
    fireEvent.change(screen.getByLabelText('Replica JDBC URL'), {
      target: { value: 'jdbc:postgresql://replica-new:5432/app' },
    });

    fireEvent.click(screen.getByRole('button', { name: /Save changes/i }));

    await waitFor(() => expect(updateDatasource).toHaveBeenCalled());
    const body = updateDatasource.mock.calls[0]![1] as {
      read_replicas: { id?: string; jdbc_url: string; username?: string; password?: string }[];
    };
    expect(body.read_replicas).toHaveLength(1);
    expect(body.read_replicas[0]!.id).toBe('rep-1');
    expect(body.read_replicas[0]!.jdbc_url).toBe('jdbc:postgresql://replica-new:5432/app');
    expect(body.read_replicas[0]!.username).toBe('ru');
    expect(body.read_replicas[0]!.password).toBeUndefined();
  });

  it('puts the "enter it again" refusal on the password box the server names', async () => {
    getDatasource.mockResolvedValue({
      ...baseDs,
      read_replicas: [
        { id: 'rep-1', jdbc_url: 'jdbc:postgresql://replica:5432/app', username: 'ru' },
      ],
    });
    const refusal = (field: string, detail: string) =>
      Object.assign(new Error('failed'), {
        isAxiosError: true,
        response: { status: 422, data: { error: 'DATASOURCE_SECRET_REQUIRED', field, detail } },
      });
    updateDatasource.mockRejectedValueOnce(refusal('password', 'Enter the password again.'));
    updateDatasource.mockRejectedValueOnce(
      refusal('read_replicas[0].password', 'Enter that replica password.'),
    );

    render(wrap(<DatasourceSettingsPage />));
    await waitFor(() => expect(screen.getByLabelText('Replica JDBC URL')).toBeInTheDocument());

    fireEvent.click(screen.getByRole('button', { name: /Save changes/i }));
    const password = screen.getByLabelText('Password').closest('.ant-form-item') as HTMLElement;
    await waitFor(() => expect(password).toHaveTextContent('Enter the password again.'));

    fireEvent.click(screen.getByRole('button', { name: /Save changes/i }));
    const replica = screen.getByLabelText('Replica password').closest('.ant-form-item') as HTMLElement;
    await waitFor(() => expect(replica).toHaveTextContent('Enter that replica password.'));
  });

  it('saves a stored replica URL echoed back in its masked form (#1520)', async () => {
    const masked = 'jdbc:postgresql://replica:5432/app?password=<redacted>';
    getDatasource.mockResolvedValue({
      ...baseDs,
      read_replicas: [{ id: 'rep-1', jdbc_url: masked, username: 'ru' }],
    });
    updateDatasource.mockResolvedValue(baseDs);

    render(wrap(<DatasourceSettingsPage />));

    await waitFor(() => expect(screen.getByLabelText('Replica JDBC URL')).toBeInTheDocument());
    fireEvent.click(screen.getByRole('button', { name: /Save changes/i }));

    await waitFor(() => expect(updateDatasource).toHaveBeenCalled());
    const body = updateDatasource.mock.calls[0]![1] as { read_replicas: { jdbc_url: string }[] };
    expect(body.read_replicas[0]!.jdbc_url).toBe(masked);
  });

  it('blocks saving a replica URL that carries a credential (#1520)', async () => {
    getDatasource.mockResolvedValue({
      ...baseDs,
      read_replicas: [
        { id: 'rep-1', jdbc_url: 'jdbc:postgresql://replica:5432/app', username: 'ru' },
      ],
    });
    updateDatasource.mockResolvedValue(baseDs);

    render(wrap(<DatasourceSettingsPage />));

    await waitFor(() => expect(screen.getByLabelText('Replica JDBC URL')).toBeInTheDocument());
    fireEvent.change(screen.getByLabelText('Replica JDBC URL'), {
      target: { value: 'jdbc:postgresql://replica:5432/app?password=s3cret' },
    });
    fireEvent.click(screen.getByRole('button', { name: /Save changes/i }));

    expect(
      await screen.findByText(/Don't put a password, token or other secret in the URL/i),
    ).toBeInTheDocument();
    expect(updateDatasource).not.toHaveBeenCalled();
  });

  it('names the saved endpoint when testing a masked replica URL with a typed password (#1520)', async () => {
    const masked = 'jdbc:postgresql://replica:5432/app?password=<redacted>';
    getDatasource.mockResolvedValue({
      ...baseDs,
      read_replicas: [{ id: 'rep-1', jdbc_url: masked, username: 'ru' }],
    });
    testReplicaConnection.mockResolvedValue({ ok: true, latency_ms: 5, message: null });

    render(wrap(<DatasourceSettingsPage />));

    await waitFor(() => expect(screen.getByLabelText('Replica JDBC URL')).toBeInTheDocument());
    fireEvent.change(screen.getByLabelText('Replica password'), { target: { value: 'typed' } });
    fireEvent.click(screen.getByRole('button', { name: /Test replica/i }));

    await waitFor(() =>
      expect(testReplicaConnection).toHaveBeenCalledWith('ds-1', {
        jdbc_url: masked,
        username: 'ru',
        password: 'typed',
        replica_id: 'rep-1',
      }),
    );
  });

  it('submits an empty endpoint list after removing the last replica', async () => {
    getDatasource.mockResolvedValue({
      ...baseDs,
      read_replicas: [
        { id: 'rep-1', jdbc_url: 'jdbc:postgresql://replica:5432/app', username: 'ru' },
      ],
    });
    updateDatasource.mockResolvedValue(baseDs);

    render(wrap(<DatasourceSettingsPage />));

    await waitFor(() => expect(screen.getByLabelText('Replica JDBC URL')).toBeInTheDocument());
    fireEvent.click(screen.getByRole('button', { name: /Remove/i }));
    await waitFor(() =>
      expect(screen.queryByLabelText('Replica JDBC URL')).not.toBeInTheDocument(),
    );

    fireEvent.click(screen.getByRole('button', { name: /Save changes/i }));

    await waitFor(() => expect(updateDatasource).toHaveBeenCalled());
    const body = updateDatasource.mock.calls[0]![1] as { read_replicas: unknown[] };
    expect(body.read_replicas).toEqual([]);
  });
});

describe('DatasourceSettingsPage — performance card', () => {
  beforeEach(() => {
    getDatasource.mockReset();
    updateDatasource.mockReset();
    listPermissions.mockReset();
    listPermissions.mockResolvedValue([]);
    listGroupPermissions.mockReset();
    listGroupPermissions.mockResolvedValue([]);
    listAllGroups.mockReset();
    listAllGroups.mockResolvedValue([]);
  });

  it('submits cache opt-in and TTL on save', async () => {
    getDatasource.mockResolvedValue(baseDs);
    updateDatasource.mockResolvedValue(baseDs);

    render(wrap(<DatasourceSettingsPage />));

    await waitFor(() =>
      expect(screen.getByLabelText('Cache SELECT results')).toBeInTheDocument(),
    );
    // TTL is disabled until the cache is enabled.
    expect(screen.getByLabelText('Cache TTL (seconds)')).toBeDisabled();

    fireEvent.click(screen.getByLabelText('Cache SELECT results'));
    await waitFor(() =>
      expect(screen.getByLabelText('Cache TTL (seconds)')).not.toBeDisabled(),
    );
    fireEvent.change(screen.getByLabelText('Cache TTL (seconds)'), {
      target: { value: '120' },
    });

    fireEvent.click(screen.getByRole('button', { name: /Save changes/i }));

    await waitFor(() => expect(updateDatasource).toHaveBeenCalled());
    const body = updateDatasource.mock.calls[0]![1] as Record<string, unknown>;
    expect(body.result_cache_enabled).toBe(true);
    expect(body.result_cache_ttl_seconds).toBe(120);
  });

  it('clears the environment explicitly when the form is saved as "not set" (#865)', async () => {
    getDatasource.mockResolvedValue({ ...baseDs, environment: 'STAGING' });
    updateDatasource.mockResolvedValue(baseDs);

    render(wrap(<DatasourceSettingsPage />));

    const select = await screen.findByRole('combobox', { name: 'Environment' });
    // The stored environment round-trips into the select.
    expect(screen.getByText('Staging')).toBeInTheDocument();

    fireEvent.mouseDown(select);
    await waitFor(() =>
      expect([...document.querySelectorAll('.ant-select-item-option-content')].length).toBeGreaterThan(0),
    );
    const notSet = [...document.querySelectorAll('.ant-select-item-option-content')].find((o) =>
      o.textContent?.startsWith('Not set'),
    );
    fireEvent.click(notSet!);

    fireEvent.click(screen.getByRole('button', { name: /Save changes/i }));

    await waitFor(() => expect(updateDatasource).toHaveBeenCalled());
    const body = updateDatasource.mock.calls[0]![1] as Record<string, unknown>;
    expect(body.environment).toBeNull();
    expect(body.clear_environment).toBe(true);
  });

  it('sends the chosen environment on save (#865)', async () => {
    getDatasource.mockResolvedValue(baseDs);
    updateDatasource.mockResolvedValue(baseDs);

    render(wrap(<DatasourceSettingsPage />));

    const select = await screen.findByRole('combobox', { name: 'Environment' });
    fireEvent.mouseDown(select);
    await waitFor(() =>
      expect([...document.querySelectorAll('.ant-select-item-option-content')].length).toBeGreaterThan(0),
    );
    const production = [...document.querySelectorAll('.ant-select-item-option-content')].find(
      (o) => o.textContent === 'Production',
    );
    fireEvent.click(production!);

    fireEvent.click(screen.getByRole('button', { name: /Save changes/i }));

    await waitFor(() => expect(updateDatasource).toHaveBeenCalled());
    const body = updateDatasource.mock.calls[0]![1] as Record<string, unknown>;
    expect(body.environment).toBe('PRODUCTION');
    expect(body).not.toHaveProperty('clear_environment');
  });
});

describe('DatasourceSettingsPage — Snowflake credential rotation', () => {
  const snowflakeDs: Datasource = {
    ...baseDs,
    db_type: 'SNOWFLAKE',
    host: 'xy1.eu-central-1.snowflakecomputing.com',
    port: null,
    database_name: 'ANALYTICS',
  };

  beforeEach(() => {
    getDatasource.mockReset();
    updateDatasource.mockReset();
    listPermissions.mockReset();
    listPermissions.mockResolvedValue([]);
    listGroupPermissions.mockReset();
    listGroupPermissions.mockResolvedValue([]);
    listAllGroups.mockReset();
    listAllGroups.mockResolvedValue([]);
  });

  it('offers the key passphrase and hides the unused port field', async () => {
    getDatasource.mockResolvedValue(snowflakeDs);
    updateDatasource.mockResolvedValue(snowflakeDs);

    render(wrap(<DatasourceSettingsPage />));

    await waitFor(() =>
      expect(screen.getByLabelText('Private key passphrase')).toBeInTheDocument(),
    );
    // Snowflake stores no port (always 443); a required port field would block every save.
    expect(screen.queryByLabelText('Port')).toBeNull();
    expect(screen.getByLabelText('Password or private key (PEM)')).toBeInTheDocument();
  });

  it('rotates the passphrase and omits it when left blank', async () => {
    getDatasource.mockResolvedValue(snowflakeDs);
    updateDatasource.mockResolvedValue(snowflakeDs);

    render(wrap(<DatasourceSettingsPage />));
    await waitFor(() =>
      expect(screen.getByLabelText('Private key passphrase')).toBeInTheDocument(),
    );

    fireEvent.click(screen.getByRole('button', { name: /Save changes/i }));
    await waitFor(() => expect(updateDatasource).toHaveBeenCalled());
    // Blank keeps the stored passphrase — it must not be sent as an empty string, which the
    // backend would read as "clear it".
    expect(updateDatasource.mock.calls[0]![1] as Record<string, unknown>)
      .not.toHaveProperty('private_key_passphrase');

    updateDatasource.mockClear();
    fireEvent.change(screen.getByLabelText('Private key passphrase'), {
      target: { value: 'rotated' },
    });
    fireEvent.click(screen.getByRole('button', { name: /Save changes/i }));

    await waitFor(() => expect(updateDatasource).toHaveBeenCalled());
    const body = updateDatasource.mock.calls[0]![1] as Record<string, unknown>;
    expect(body.private_key_passphrase).toBe('rotated');
  });
});

describe('DatasourceSettingsPage — cloud-credential connection fields', () => {
  beforeEach(() => {
    getDatasource.mockReset();
    updateDatasource.mockReset();
    listPermissions.mockReset();
    listPermissions.mockResolvedValue([]);
    listGroupPermissions.mockReset();
    listGroupPermissions.mockResolvedValue([]);
    listAllGroups.mockReset();
    listAllGroups.mockResolvedValue([]);
  });

  /**
   * The body as it reaches the wire: a rendered-but-blank field still occupies a key with an
   * `undefined` value, and it is `JSON.stringify` that drops it — which is what lets the
   * backend's `command.x() != null` keep the stored value.
   */
  function wireBody(call: number): Record<string, unknown> {
    return JSON.parse(JSON.stringify(updateDatasource.mock.calls[call]![1])) as Record<
      string,
      unknown
    >;
  }

  /** Renders the config tab for `ds` and saves it, returning the body sent to the API. */
  async function renderAndSave(ds: Datasource): Promise<Record<string, unknown>> {
    getDatasource.mockResolvedValue(ds);
    updateDatasource.mockResolvedValue(ds);

    render(wrap(<DatasourceSettingsPage />));
    await waitFor(() => expect(screen.getByLabelText('Name')).toBeInTheDocument());

    fireEvent.click(screen.getByRole('button', { name: /Save changes/i }));
    await waitFor(() => expect(updateDatasource).toHaveBeenCalled());
    return wireBody(0);
  }

  const bigQueryDs: Datasource = {
    ...baseDs,
    db_type: 'BIGQUERY',
    // The wizard sends no host and no port, and blanks the username (the credential is a
    // service-account JSON). database_name is the GCP project.
    host: null,
    port: null,
    database_name: 'my-project.analytics',
    username: '',
  };

  const databricksDs: Datasource = {
    ...baseDs,
    db_type: 'DATABRICKS',
    host: 'adb-1234567890.1.azuredatabricks.net',
    port: null,
    database_name: null,
    username: '',
  };

  const dynamoDbDs: Datasource = {
    ...baseDs,
    db_type: 'DYNAMODB',
    host: null,
    port: null,
    // database_name is the AWS region and username is the access key id — both are sent.
    database_name: 'us-east-1',
    username: 'AKIAEXAMPLE',
  };

  const openSearchDs: Datasource = {
    ...baseDs,
    db_type: 'OPENSEARCH',
    host: 'search.internal',
    port: 9200,
    // API-key auth: no index pattern, no username.
    database_name: null,
    username: '',
  };

  it('hides host, port and username for BigQuery and still saves', async () => {
    const body = await renderAndSave(bigQueryDs);

    expect(screen.queryByLabelText('Host')).toBeNull();
    expect(screen.queryByLabelText('Port')).toBeNull();
    expect(screen.queryByLabelText('Username')).toBeNull();
    // Untouched keys must drop out entirely — the backend keeps the stored value when the field
    // is null, and rejects an empty string outright.
    expect(body).not.toHaveProperty('host');
    expect(body).not.toHaveProperty('port');
    expect(body).not.toHaveProperty('username');
    expect(body.database_name).toBe('my-project.analytics');
  });

  it('keeps the workspace host but hides port and username for Databricks', async () => {
    const body = await renderAndSave(databricksDs);

    expect(screen.getByLabelText('Host')).toBeInTheDocument();
    expect(screen.queryByLabelText('Port')).toBeNull();
    expect(screen.queryByLabelText('Username')).toBeNull();
    expect(body.host).toBe('adb-1234567890.1.azuredatabricks.net');
    expect(body).not.toHaveProperty('port');
    expect(body).not.toHaveProperty('username');
    // The catalog is optional for Databricks, so a blank one must not block the save.
    expect(body).not.toHaveProperty('database_name');
  });

  it('hides host and port but keeps the access key id for DynamoDB', async () => {
    const body = await renderAndSave(dynamoDbDs);

    expect(screen.queryByLabelText('Host')).toBeNull();
    expect(screen.queryByLabelText('Port')).toBeNull();
    expect(screen.getByLabelText('Username')).toHaveValue('AKIAEXAMPLE');
    expect(body).not.toHaveProperty('host');
    expect(body).not.toHaveProperty('port');
    expect(body.username).toBe('AKIAEXAMPLE');
    expect(body.database_name).toBe('us-east-1');
  });

  it('keeps host and port but relaxes username for an API-key search engine', async () => {
    const body = await renderAndSave(openSearchDs);

    // Basic auth still edits a username here, so the field stays — only the required rule goes.
    expect(screen.getByLabelText('Username')).toHaveValue('');
    expect(body.host).toBe('search.internal');
    expect(body.port).toBe(9200);
    expect(body).not.toHaveProperty('username');
    expect(body).not.toHaveProperty('database_name');
  });

  it('drops a username the operator emptied rather than sending a blank one', async () => {
    getDatasource.mockResolvedValue({ ...baseDs, db_type: 'OPENSEARCH' });
    updateDatasource.mockResolvedValue(baseDs);

    render(wrap(<DatasourceSettingsPage />));
    await waitFor(() => expect(screen.getByLabelText('Username')).toHaveValue('svc'));

    fireEvent.change(screen.getByLabelText('Username'), { target: { value: '  ' } });
    fireEvent.click(screen.getByRole('button', { name: /Save changes/i }));

    await waitFor(() => expect(updateDatasource).toHaveBeenCalled());
    expect(wireBody(0)).not.toHaveProperty('username');
  });

  it('still requires host, port and username for a relational datasource', async () => {
    getDatasource.mockResolvedValue(baseDs);
    updateDatasource.mockResolvedValue(baseDs);

    render(wrap(<DatasourceSettingsPage />));
    await waitFor(() => expect(screen.getByLabelText('Host')).toBeInTheDocument());
    expect(screen.getByLabelText('Port')).toBeInTheDocument();

    fireEvent.change(screen.getByLabelText('Host'), { target: { value: '' } });
    fireEvent.click(screen.getByRole('button', { name: /Save changes/i }));

    await waitFor(() => expect(updateDatasource).not.toHaveBeenCalled());
  });
});

const analystUser: User = {
  id: 'u-analyst',
  email: 'analyst@example.com',
  display_name: 'Analyst',
  role: 'ANALYST',
  role_id: null,
  role_name: 'ANALYST',
  auth_provider: 'LOCAL',
  active: true,
  totp_enabled: false,
  last_login_at: null,
  preferred_language: null,
  created_at: '2026-05-01T00:00:00Z',
};

function basePermission(over: Partial<DatasourcePermission>): DatasourcePermission {
  return {
    id: 'perm-1',
    datasource_id: 'ds-1',
    user_id: 'u-analyst',
    user_email: 'analyst@example.com',
    user_display_name: 'Analyst',
    can_read: false,
    can_write: false,
    can_ddl: false,
    can_break_glass: false,
    row_limit_override: null,
    allowed_schemas: null,
    allowed_tables: null,
    restricted_columns: null,
    denied_columns: null,
    expires_at: null,
    created_by: 'admin',
    created_at: '2026-05-01T00:00:00Z',
    ...over,
  };
}

async function openGrantModal() {
  await waitFor(() => expect(screen.getByRole('tab', { name: /Permissions/ })).toBeInTheDocument());
  fireEvent.click(screen.getByRole('tab', { name: /Permissions/ }));
  // Page-level "Grant access" button carries a + icon, so its accessible name
  // is "plus Grant access" — match by regex.
  await waitFor(() =>
    expect(screen.getByRole('button', { name: /Grant access/ })).toBeInTheDocument(),
  );
  fireEvent.click(screen.getByRole('button', { name: /Grant access/ }));
  const dialog = await screen.findByRole('dialog');
  return dialog;
}

async function selectAnalyst(dialog: HTMLElement) {
  const combobox = within(dialog).getByRole('combobox', { name: 'User' });
  fireEvent.mouseDown(combobox);
  fireEvent.click(await screen.findByText('Analyst (analyst@example.com)'));
}

describe('DatasourceSettingsPage — break-glass permission grant', () => {
  beforeEach(() => {
    getDatasource.mockReset();
    getDatasource.mockResolvedValue(baseDs);
    listPermissions.mockReset();
    listPermissions.mockResolvedValue([]);
    listGroupPermissions.mockReset();
    listGroupPermissions.mockResolvedValue([]);
    listAllGroups.mockReset();
    listAllGroups.mockResolvedValue([]);
    grantPermission.mockReset();
    grantPermission.mockResolvedValue(basePermission({ can_read: true, can_break_glass: true }));
    getDatasourceSchema.mockReset();
    getDatasourceSchema.mockResolvedValue({ schemas: [] });
    listUsers.mockReset();
    listUsers.mockResolvedValue({
      content: [analystUser],
      page: 0,
      size: 100,
      total_elements: 1,
      total_pages: 1,
    });
  });

  it('defaults the break-glass switch off', async () => {
    render(wrap(<DatasourceSettingsPage />));
    const dialog = await openGrantModal();

    const switches = within(dialog).getAllByRole('switch');
    // Order: read, write, ddl, break-glass.
    expect(switches).toHaveLength(4);
    expect(switches[3]).toHaveAttribute('aria-checked', 'false');
  });

  it('sends can_break_glass: true when the toggle is on', async () => {
    render(wrap(<DatasourceSettingsPage />));
    const dialog = await openGrantModal();

    await selectAnalyst(dialog);
    // read defaults on; turn break-glass on.
    fireEvent.click(within(dialog).getAllByRole('switch')[3]!);
    fireEvent.click(within(dialog).getByRole('button', { name: /Grant access/ }));

    await waitFor(() => expect(grantPermission).toHaveBeenCalled());
    const input = grantPermission.mock.calls[0]![1] as Record<string, unknown>;
    expect(input.can_break_glass).toBe(true);
    expect(input.can_read).toBe(true);
    expect(input.user_id).toBe('u-analyst');
  });

  it('blocks a break-glass-only grant (read/write/DDL all off)', async () => {
    render(wrap(<DatasourceSettingsPage />));
    const dialog = await openGrantModal();

    await selectAnalyst(dialog);
    const switches = within(dialog).getAllByRole('switch');
    fireEvent.click(switches[0]!); // read off (default was on)
    fireEvent.click(switches[3]!); // break-glass on
    fireEvent.click(within(dialog).getByRole('button', { name: /Grant access/ }));

    await screen.findByText('Grant at least one of read, write, or DDL.');
    expect(grantPermission).not.toHaveBeenCalled();
  });

  it('renders the break-glass column as enabled for a break-glass permission', async () => {
    listPermissions.mockResolvedValue([basePermission({ can_break_glass: true })]);
    render(wrap(<DatasourceSettingsPage />));

    await waitFor(() => expect(screen.getByRole('tab', { name: /Permissions/ })).toBeInTheDocument());
    fireEvent.click(screen.getByRole('tab', { name: /Permissions/ }));

    // Column header present (AntD renders a duplicate measure header with
    // scroll={{ x }}, so there are 2 matches).
    expect((await screen.findAllByText('Break-glass')).length).toBeGreaterThanOrEqual(1);
    // The analyst row has exactly one "on" cell — the break-glass column —
    // since read/write/DDL are all off. PermCell renders a check icon when on.
    const emailCell = await screen.findByText('analyst@example.com');
    const row = emailCell.closest('tr')!;
    expect(within(row).getAllByRole('img', { name: 'check' })).toHaveLength(1);
  });
});

describe('DatasourceSettingsPage — denied columns (#935)', () => {
  beforeEach(() => {
    getDatasource.mockReset();
    getDatasource.mockResolvedValue(baseDs);
    listPermissions.mockReset();
    listPermissions.mockResolvedValue([]);
    listGroupPermissions.mockReset();
    listGroupPermissions.mockResolvedValue([]);
    listAllGroups.mockReset();
    listAllGroups.mockResolvedValue([]);
    grantPermission.mockReset();
    grantPermission.mockResolvedValue(basePermission({ can_read: true }));
    getDatasourceSchema.mockReset();
    getDatasourceSchema.mockResolvedValue({ schemas: [] });
    listUsers.mockReset();
    listUsers.mockResolvedValue({
      content: [analystUser],
      page: 0,
      size: 100,
      total_elements: 1,
      total_pages: 1,
    });
  });

  function typeDeniedColumn(dialog: HTMLElement, value: string) {
    const input = within(dialog).getByLabelText('Denied columns');
    fireEvent.change(input, { target: { value } });
    fireEvent.keyDown(input, { key: 'Enter', code: 'Enter', keyCode: 13 });
  }

  it('sends the denied columns typed into the grant form', async () => {
    render(wrap(<DatasourceSettingsPage />));
    const dialog = await openGrantModal();

    await selectAnalyst(dialog);
    typeDeniedColumn(dialog, 'public.customer.national_id');
    fireEvent.click(within(dialog).getByRole('button', { name: /Grant access/ }));

    await waitFor(() => expect(grantPermission).toHaveBeenCalled());
    const input = grantPermission.mock.calls[0]![1] as Record<string, unknown>;
    expect(input.denied_columns).toEqual(['public.customer.national_id']);
  });

  it('sends null when no column is denied', async () => {
    render(wrap(<DatasourceSettingsPage />));
    const dialog = await openGrantModal();

    await selectAnalyst(dialog);
    fireEvent.click(within(dialog).getByRole('button', { name: /Grant access/ }));

    await waitFor(() => expect(grantPermission).toHaveBeenCalled());
    const input = grantPermission.mock.calls[0]![1] as Record<string, unknown>;
    expect(input.denied_columns).toBeNull();
  });

  it('refuses an unqualified denied column before calling the API', async () => {
    render(wrap(<DatasourceSettingsPage />));
    const dialog = await openGrantModal();

    await selectAnalyst(dialog);
    typeDeniedColumn(dialog, 'national_id');
    fireEvent.click(within(dialog).getByRole('button', { name: /Grant access/ }));

    expect(
      await within(dialog).findByText('Use table.column or schema.table.column'),
    ).toBeInTheDocument();
    expect(grantPermission).not.toHaveBeenCalled();
  });

  it('hides the field for an engine without column-level blocking', async () => {
    getDatasource.mockResolvedValue({ ...baseDs, db_type: 'MONGODB' });
    render(wrap(<DatasourceSettingsPage />));
    const dialog = await openGrantModal();

    expect(within(dialog).getByText('Restricted columns')).toBeInTheDocument();
    expect(within(dialog).queryByText('Denied columns')).not.toBeInTheDocument();
  });

  it('sends the denied columns on a group grant', async () => {
    listAllGroups.mockResolvedValue([
      {
        id: 'g-1',
        organization_id: 'org-1',
        name: 'Analysts',
        description: null,
        member_count: 3,
        created_at: '2026-05-01T00:00:00Z',
        updated_at: '2026-05-01T00:00:00Z',
      },
    ]);
    grantGroupPermission.mockReset();
    grantGroupPermission.mockResolvedValue({});
    render(wrap(<DatasourceSettingsPage />));
    const dialog = await openGrantModal();

    fireEvent.click(within(dialog).getByText('Group'));
    const groupSelect = await within(dialog).findByRole('combobox', { name: 'Group' });
    fireEvent.mouseDown(groupSelect);
    fireEvent.click(await screen.findByText('Analysts'));
    typeDeniedColumn(dialog, 'customer.ssn');
    fireEvent.click(within(dialog).getByRole('button', { name: /Grant access/ }));

    await waitFor(() => expect(grantGroupPermission).toHaveBeenCalled());
    const input = grantGroupPermission.mock.calls[0]![1] as Record<string, unknown>;
    expect(input.group_id).toBe('g-1');
    expect(input.denied_columns).toEqual(['customer.ssn']);
  });

  it('shows the denied-column count on a group permission row', async () => {
    listGroupPermissions.mockResolvedValue([
      {
        id: 'gp-1',
        datasource_id: 'ds-1',
        group_id: 'g-1',
        group_name: 'Analysts',
        member_count: 3,
        can_read: true,
        can_write: false,
        can_ddl: false,
        can_break_glass: false,
        row_limit_override: null,
        allowed_schemas: null,
        allowed_tables: null,
        restricted_columns: null,
        denied_columns: ['public.customer.ssn'],
        expires_at: null,
        created_by: 'admin',
        created_at: '2026-05-01T00:00:00Z',
      },
    ]);
    render(wrap(<DatasourceSettingsPage />));

    await waitFor(() => expect(screen.getByRole('tab', { name: /Permissions/ })).toBeInTheDocument());
    fireEvent.click(screen.getByRole('tab', { name: /Permissions/ }));

    const groupCell = await screen.findByText('Analysts');
    const row = groupCell.closest('tr')!;
    expect(within(row).getByText('1 column')).toBeInTheDocument();
  });

  it('shows the denied-column count on the permission row', async () => {
    listPermissions.mockResolvedValue([
      basePermission({
        can_read: true,
        denied_columns: ['public.customer.national_id', 'public.customer.ssn'],
      }),
    ]);
    render(wrap(<DatasourceSettingsPage />));

    await waitFor(() => expect(screen.getByRole('tab', { name: /Permissions/ })).toBeInTheDocument());
    fireEvent.click(screen.getByRole('tab', { name: /Permissions/ }));

    const emailCell = await screen.findByText('analyst@example.com');
    const row = emailCell.closest('tr')!;
    expect(within(row).getByText('2 columns')).toBeInTheDocument();
  });
});

describe('DatasourceSettingsPage — denied tables (#939)', () => {
  beforeEach(() => {
    getDatasource.mockReset();
    getDatasource.mockResolvedValue(baseDs);
    listPermissions.mockReset();
    listPermissions.mockResolvedValue([]);
    listGroupPermissions.mockReset();
    listGroupPermissions.mockResolvedValue([]);
    listAllGroups.mockReset();
    listAllGroups.mockResolvedValue([]);
    grantPermission.mockReset();
    grantPermission.mockResolvedValue(basePermission({ can_read: true }));
    getDatasourceSchema.mockReset();
    getDatasourceSchema.mockResolvedValue({
      schemas: [
        { name: 'crm', tables: [{ name: 'salary', columns: [], foreign_keys: [] }] },
      ],
    });
    listUsers.mockReset();
    listUsers.mockResolvedValue({
      content: [analystUser],
      page: 0,
      size: 100,
      total_elements: 1,
      total_pages: 1,
    });
  });

  function typeTag(dialog: HTMLElement, label: string, value: string) {
    const input = within(dialog).getByLabelText(label);
    fireEvent.change(input, { target: { value } });
    fireEvent.keyDown(input, { key: 'Enter', code: 'Enter', keyCode: 13 });
  }

  it('sends the denied schemas and tables typed into the grant form', async () => {
    render(wrap(<DatasourceSettingsPage />));
    const dialog = await openGrantModal();

    await selectAnalyst(dialog);
    typeTag(dialog, 'Denied schemas', 'hr');
    typeTag(dialog, 'Denied tables', 'crm.salary');
    fireEvent.click(within(dialog).getByRole('button', { name: /Grant access/ }));

    await waitFor(() => expect(grantPermission).toHaveBeenCalled());
    const input = grantPermission.mock.calls[0]![1] as Record<string, unknown>;
    expect(input.denied_schemas).toEqual(['hr']);
    expect(input.denied_tables).toEqual(['crm.salary']);
  });

  it('sends null when nothing is denied', async () => {
    render(wrap(<DatasourceSettingsPage />));
    const dialog = await openGrantModal();

    await selectAnalyst(dialog);
    fireEvent.click(within(dialog).getByRole('button', { name: /Grant access/ }));

    await waitFor(() => expect(grantPermission).toHaveBeenCalled());
    const input = grantPermission.mock.calls[0]![1] as Record<string, unknown>;
    expect(input.denied_schemas).toBeNull();
    expect(input.denied_tables).toBeNull();
  });

  it('offers schema-qualified table names for the denied tables field', async () => {
    render(wrap(<DatasourceSettingsPage />));
    const dialog = await openGrantModal();

    await waitFor(() => expect(getDatasourceSchema).toHaveBeenCalled());
    fireEvent.mouseDown(within(dialog).getByLabelText('Denied tables'));
    expect((await screen.findAllByText('crm.salary')).length).toBeGreaterThan(0);
  });

  it('shows the field for engine-managed datasources too', async () => {
    getDatasource.mockResolvedValue({ ...baseDs, db_type: 'MONGODB' });
    render(wrap(<DatasourceSettingsPage />));
    const dialog = await openGrantModal();

    expect(within(dialog).getByText('Denied tables')).toBeInTheDocument();
    expect(within(dialog).getByText('Denied schemas')).toBeInTheDocument();
  });

  it('shows the denied-table count with schemas as schema.* on the permission row', async () => {
    listPermissions.mockResolvedValue([
      basePermission({ can_read: true, denied_schemas: ['hr'], denied_tables: ['crm.salary'] }),
    ]);
    render(wrap(<DatasourceSettingsPage />));

    await waitFor(() => expect(screen.getByRole('tab', { name: /Permissions/ })).toBeInTheDocument());
    fireEvent.click(screen.getByRole('tab', { name: /Permissions/ }));

    const emailCell = await screen.findByText('analyst@example.com');
    const row = emailCell.closest('tr')!;
    const tag = within(row).getByText('2 entries');
    fireEvent.mouseEnter(tag);
    expect(await screen.findByText('hr.*, crm.salary')).toBeInTheDocument();
  });

  it('refuses a denied table that could never match before calling the API', async () => {
    render(wrap(<DatasourceSettingsPage />));
    const dialog = await openGrantModal();

    await selectAnalyst(dialog);
    typeTag(dialog, 'Denied tables', 'sal*');
    fireEvent.click(within(dialog).getByRole('button', { name: /Grant access/ }));

    expect(
      await within(dialog).findByText('Use table, schema.table or schema.*'),
    ).toBeInTheDocument();
    expect(grantPermission).not.toHaveBeenCalled();
  });

  it('refuses a dotted denied schema before calling the API', async () => {
    render(wrap(<DatasourceSettingsPage />));
    const dialog = await openGrantModal();

    await selectAnalyst(dialog);
    typeTag(dialog, 'Denied schemas', 'analytics.hr');
    fireEvent.click(within(dialog).getByRole('button', { name: /Grant access/ }));

    expect(
      await within(dialog).findByText('Use a single schema name, without dots or wildcards'),
    ).toBeInTheDocument();
    expect(grantPermission).not.toHaveBeenCalled();
  });

  it('refuses more denied schemas than the backend accepts', async () => {
    render(wrap(<DatasourceSettingsPage />));
    const dialog = await openGrantModal();

    await selectAnalyst(dialog);
    const input = within(dialog).getByLabelText('Denied schemas');
    const entries = Array.from({ length: 51 }, (_v, i) => `s${i}`).join(',');
    fireEvent.change(input, { target: { value: `${entries},` } });
    fireEvent.click(within(dialog).getByRole('button', { name: /Grant access/ }));

    expect(await within(dialog).findByText('List at most 50 denied schemas')).toBeInTheDocument();
    expect(grantPermission).not.toHaveBeenCalled();
  });

  it('shows a dash when a permission row denies no table', async () => {
    listPermissions.mockResolvedValue([basePermission({ can_read: true })]);
    render(wrap(<DatasourceSettingsPage />));

    await waitFor(() => expect(screen.getByRole('tab', { name: /Permissions/ })).toBeInTheDocument());
    fireEvent.click(screen.getByRole('tab', { name: /Permissions/ }));

    const emailCell = await screen.findByText('analyst@example.com');
    const row = emailCell.closest('tr')!;
    expect(screen.getAllByText('Denied tables').length).toBeGreaterThan(0);
    expect(screen.getAllByText('Denied columns').length).toBeGreaterThan(0);
    expect(within(row).getAllByText('—').length).toBeGreaterThanOrEqual(2);
  });

  it('shows the denied-table count on a group permission row', async () => {
    listGroupPermissions.mockResolvedValue([
      {
        id: 'gp-1',
        datasource_id: 'ds-1',
        group_id: 'g-1',
        group_name: 'Analysts',
        member_count: 3,
        can_read: true,
        can_write: false,
        can_ddl: false,
        can_break_glass: false,
        row_limit_override: null,
        allowed_schemas: null,
        allowed_tables: null,
        restricted_columns: null,
        denied_columns: null,
        denied_schemas: null,
        denied_tables: ['crm.salary'],
        expires_at: null,
        created_by: 'admin',
        created_at: '2026-05-01T00:00:00Z',
      },
    ]);
    render(wrap(<DatasourceSettingsPage />));

    await waitFor(() => expect(screen.getByRole('tab', { name: /Permissions/ })).toBeInTheDocument());
    fireEvent.click(screen.getByRole('tab', { name: /Permissions/ }));

    const groupCell = await screen.findByText('Analysts');
    const row = groupCell.closest('tr')!;
    expect(within(row).getByText('1 entry')).toBeInTheDocument();
  });
});

describe('DatasourceSettingsPage — denied query shapes (#940)', () => {
  beforeEach(() => {
    getDatasource.mockReset();
    getDatasource.mockResolvedValue(baseDs);
    listPermissions.mockReset();
    listPermissions.mockResolvedValue([]);
    listGroupPermissions.mockReset();
    listGroupPermissions.mockResolvedValue([]);
    listAllGroups.mockReset();
    listAllGroups.mockResolvedValue([]);
    grantPermission.mockReset();
    grantPermission.mockResolvedValue(basePermission({ can_read: true }));
    getDatasourceSchema.mockReset();
    getDatasourceSchema.mockResolvedValue({ schemas: [] });
    listUsers.mockReset();
    listUsers.mockResolvedValue({
      content: [analystUser],
      page: 0,
      size: 100,
      total_elements: 1,
      total_pages: 1,
    });
  });

  it('sends the denied shapes picked in the grant form', async () => {
    render(wrap(<DatasourceSettingsPage />));
    const dialog = await openGrantModal();

    await selectAnalyst(dialog);
    fireEvent.mouseDown(within(dialog).getByLabelText('Denied query shapes'));
    fireEvent.click(await screen.findByText('Subquery'));
    fireEvent.click(within(dialog).getByRole('button', { name: /Grant access/ }));

    await waitFor(() => expect(grantPermission).toHaveBeenCalled());
    const input = grantPermission.mock.calls[0]![1] as Record<string, unknown>;
    expect(input.denied_shapes).toEqual(['SUBQUERY']);
  });

  it('sends null when no shape is denied', async () => {
    render(wrap(<DatasourceSettingsPage />));
    const dialog = await openGrantModal();

    await selectAnalyst(dialog);
    fireEvent.click(within(dialog).getByRole('button', { name: /Grant access/ }));

    await waitFor(() => expect(grantPermission).toHaveBeenCalled());
    const input = grantPermission.mock.calls[0]![1] as Record<string, unknown>;
    expect(input.denied_shapes).toBeNull();
  });

  it('hides the field for engine-managed datasources', async () => {
    getDatasource.mockResolvedValue({ ...baseDs, db_type: 'MONGODB' });
    render(wrap(<DatasourceSettingsPage />));
    const dialog = await openGrantModal();

    expect(within(dialog).getByText('Denied tables')).toBeInTheDocument();
    expect(within(dialog).queryByText('Denied query shapes')).not.toBeInTheDocument();
  });

  it('shows the denied-shape count with labelled shapes on the permission row', async () => {
    listPermissions.mockResolvedValue([
      basePermission({ can_read: true, denied_shapes: ['JOIN', 'GROUP_BY'] }),
    ]);
    render(wrap(<DatasourceSettingsPage />));

    await waitFor(() => expect(screen.getByRole('tab', { name: /Permissions/ })).toBeInTheDocument());
    fireEvent.click(screen.getByRole('tab', { name: /Permissions/ }));

    const emailCell = await screen.findByText('analyst@example.com');
    const row = emailCell.closest('tr')!;
    const tag = within(row).getByText('2 shapes');
    fireEvent.mouseEnter(tag);
    expect(await screen.findByText('Join, GROUP BY')).toBeInTheDocument();
  });

  it('shows the denied-shape count on a group permission row', async () => {
    listGroupPermissions.mockResolvedValue([
      {
        id: 'gp-1',
        datasource_id: 'ds-1',
        group_id: 'g-1',
        group_name: 'Analysts',
        member_count: 3,
        can_read: true,
        can_write: false,
        can_ddl: false,
        can_break_glass: false,
        row_limit_override: null,
        allowed_schemas: null,
        allowed_tables: null,
        restricted_columns: null,
        denied_columns: null,
        denied_schemas: null,
        denied_tables: null,
        denied_shapes: ['WINDOW_FUNCTION'],
        expires_at: null,
        created_by: 'admin',
        created_at: '2026-05-01T00:00:00Z',
      },
    ]);
    render(wrap(<DatasourceSettingsPage />));

    await waitFor(() => expect(screen.getByRole('tab', { name: /Permissions/ })).toBeInTheDocument());
    fireEvent.click(screen.getByRole('tab', { name: /Permissions/ }));

    const groupCell = await screen.findByText('Analysts');
    const row = groupCell.closest('tr')!;
    expect(within(row).getByText('1 shape')).toBeInTheDocument();
  });
});

describe('DatasourceSettingsPage — bytes-scanned cap (#941)', () => {
  const warehouse: Datasource = {
    ...baseDs,
    db_type: 'BIGQUERY',
    host: null,
    port: null,
    database_name: 'my-project',
    username: '',
  };

  beforeEach(() => {
    getDatasource.mockReset();
    updateDatasource.mockReset();
    listPermissions.mockReset();
    listPermissions.mockResolvedValue([]);
    listGroupPermissions.mockReset();
    listGroupPermissions.mockResolvedValue([]);
    listAllGroups.mockReset();
    listAllGroups.mockResolvedValue([]);
    grantPermission.mockReset();
    grantPermission.mockResolvedValue(basePermission({ can_read: true }));
    getDatasourceSchema.mockReset();
    getDatasourceSchema.mockResolvedValue({ schemas: [] });
    listUsers.mockReset();
    listUsers.mockResolvedValue({
      content: [analystUser],
      page: 0,
      size: 100,
      total_elements: 1,
      total_pages: 1,
    });
  });

  function sentBody(): Record<string, unknown> {
    return JSON.parse(JSON.stringify(updateDatasource.mock.calls[0]![1])) as Record<
      string,
      unknown
    >;
  }

  it('offers the cap on a warehouse and sends it in bytes', async () => {
    getDatasource.mockResolvedValue(warehouse);
    updateDatasource.mockResolvedValue(warehouse);
    render(wrap(<DatasourceSettingsPage />));

    const input = await screen.findByLabelText('Max bytes scanned per query');
    fireEvent.change(input, { target: { value: '2' } });
    fireEvent.click(screen.getByRole('button', { name: /Save changes/i }));

    await waitFor(() => expect(updateDatasource).toHaveBeenCalled());
    const body = sentBody();
    expect(body.max_bytes_scanned_per_query).toBe(2_000_000_000);
    expect(body.bytes_cap_missing_estimate).toBe('REQUIRE_REVIEW');
    expect(body).not.toHaveProperty('clear_max_bytes_scanned_per_query');
  });

  it('clears a stored cap explicitly when the field is emptied', async () => {
    const capped = { ...warehouse, max_bytes_scanned_per_query: 1_000_000_000_000 };
    getDatasource.mockResolvedValue(capped);
    updateDatasource.mockResolvedValue(capped);
    render(wrap(<DatasourceSettingsPage />));

    const input = await screen.findByLabelText('Max bytes scanned per query');
    expect(input).toHaveValue('1');
    fireEvent.change(input, { target: { value: '' } });
    fireEvent.click(screen.getByRole('button', { name: /Save changes/i }));

    await waitFor(() => expect(updateDatasource).toHaveBeenCalled());
    const body = sentBody();
    expect(body.clear_max_bytes_scanned_per_query).toBe(true);
    expect(body).not.toHaveProperty('max_bytes_scanned_per_query');
  });

  it('never offers or sends the cap on an engine without a bytes estimate', async () => {
    getDatasource.mockResolvedValue(baseDs);
    updateDatasource.mockResolvedValue(baseDs);
    render(wrap(<DatasourceSettingsPage />));

    await waitFor(() => expect(screen.getByLabelText('Name')).toBeInTheDocument());
    expect(screen.queryByLabelText('Max bytes scanned per query')).toBeNull();
    fireEvent.click(screen.getByRole('button', { name: /Save changes/i }));

    await waitFor(() => expect(updateDatasource).toHaveBeenCalled());
    const body = sentBody();
    expect(body).not.toHaveProperty('max_bytes_scanned_per_query');
    expect(body).not.toHaveProperty('bytes_cap_missing_estimate');
  });

  it('sends a grant-level cap on a warehouse and null when left empty', async () => {
    getDatasource.mockResolvedValue(warehouse);
    render(wrap(<DatasourceSettingsPage />));
    const dialog = await openGrantModal();

    await selectAnalyst(dialog);
    fireEvent.change(within(dialog).getByLabelText('Bytes-scanned cap'), {
      target: { value: '500' },
    });
    fireEvent.click(within(dialog).getByRole('button', { name: /Grant access/ }));

    await waitFor(() => expect(grantPermission).toHaveBeenCalled());
    const input = grantPermission.mock.calls[0]![1] as Record<string, unknown>;
    expect(input.bytes_scanned_limit_override).toBe(500_000_000_000);
  });

  it('hides the grant-level cap on a relational datasource', async () => {
    getDatasource.mockResolvedValue(baseDs);
    render(wrap(<DatasourceSettingsPage />));
    const dialog = await openGrantModal();

    expect(within(dialog).queryByLabelText('Bytes-scanned cap')).toBeNull();
  });

  it('shows a grant cap in the permissions table of a warehouse', async () => {
    getDatasource.mockResolvedValue(warehouse);
    listPermissions.mockResolvedValue([
      basePermission({ can_read: true, bytes_scanned_limit_override: 3_000_000_000_000 }),
    ]);
    render(wrap(<DatasourceSettingsPage />));

    fireEvent.click(await screen.findByRole('tab', { name: /Permissions/ }));

    expect(await screen.findByText('3 TB')).toBeInTheDocument();
    expect(screen.getAllByText('Bytes cap').length).toBeGreaterThan(0);
  });
});

describe('DatasourceSettingsPage — row limits and the effective-access tab (#946)', () => {
  beforeEach(() => {
    getDatasource.mockReset();
    getDatasource.mockResolvedValue(baseDs);
    listPermissions.mockReset();
    listPermissions.mockResolvedValue([]);
    listGroupPermissions.mockReset();
    listGroupPermissions.mockResolvedValue([]);
    listAllGroups.mockReset();
    listAllGroups.mockResolvedValue([]);
    getDatasourceSchema.mockReset();
    getDatasourceSchema.mockResolvedValue({ schemas: [] });
    listUsers.mockReset();
    listUsers.mockResolvedValue({
      content: [analystUser],
      page: 0,
      size: 100,
      total_elements: 1,
      total_pages: 1,
    });
    useAuthStore.setState({ user: null, accessToken: null });
  });

  it('warns, without blocking, when the override is at or above the datasource cap', async () => {
    render(wrap(<DatasourceSettingsPage />));
    const dialog = await openGrantModal();
    const input = within(dialog).getByLabelText('Row limit override');

    fireEvent.change(input, { target: { value: '5' } });
    expect(within(dialog).queryByTestId('grant-row-limit-no-effect')).not.toBeInTheDocument();

    fireEvent.change(input, { target: { value: '1000' } });
    expect(await within(dialog).findByTestId('grant-row-limit-no-effect')).toHaveTextContent(
      'Has no effect — the datasource already caps queries at 1,000 rows.',
    );
    expect(within(dialog).getByText(/only lower the datasource cap/)).toBeInTheDocument();
  });

  it('marks an override above the datasource cap as clamped on both permission tables', async () => {
    listPermissions.mockResolvedValue([
      basePermission({ can_read: true, row_limit_override: 5000 }),
      basePermission({ id: 'perm-2', user_id: 'u-2', user_email: 'b@example.com', row_limit_override: 20 }),
      basePermission({ id: 'perm-3', user_id: 'u-3', user_email: 'c@example.com' }),
    ]);
    listGroupPermissions.mockResolvedValue([
      {
        id: 'gp-1',
        datasource_id: 'ds-1',
        group_id: 'grp-1',
        group_name: 'analysts',
        member_count: 2,
        can_read: true,
        can_write: false,
        can_ddl: false,
        can_break_glass: false,
        row_limit_override: 2000,
        allowed_schemas: null,
        allowed_tables: null,
        restricted_columns: null,
        denied_columns: null,
        expires_at: null,
        created_by: 'admin',
        created_at: '2026-05-01T00:00:00Z',
      },
    ]);
    render(wrap(<DatasourceSettingsPage />));

    await waitFor(() => expect(screen.getByRole('tab', { name: /Permissions/ })).toBeInTheDocument());
    fireEvent.click(screen.getByRole('tab', { name: /Permissions/ }));

    // One on the user table (5000), one on the group table (2000); 20 is under the cap.
    await waitFor(() => expect(screen.getAllByTestId('row-limit-clamped')).toHaveLength(2));
    const markers = screen.getAllByTestId('row-limit-clamped');
    expect(markers[0]).toHaveTextContent('clamped to 1,000');
    expect(screen.getAllByText('default').length).toBeGreaterThan(0);
  });

  it('offers the effective-access tab only to a permission manager', async () => {
    const { unmount } = render(wrap(<DatasourceSettingsPage />));
    await waitFor(() => expect(screen.getByRole('tab', { name: /Permissions/ })).toBeInTheDocument());
    expect(screen.queryByRole('tab', { name: 'Effective access' })).not.toBeInTheDocument();
    unmount();

    useAuthStore.setState({
      user: {
        id: 'admin-1',
        email: 'admin@example.com',
        display_name: 'Admin',
        role: 'ADMIN',
        role_id: null,
        permissions: ['DATASOURCE_MANAGE', 'DATASOURCE_PERMISSION_MANAGE'],
        auth_provider: 'LOCAL',
        totp_enabled: false,
        platform_admin: false,
        preferred_language: null,
      },
      accessToken: 'token',
    });
    render(wrap(<DatasourceSettingsPage />));
    const tab = await screen.findByRole('tab', { name: 'Effective access' });
    fireEvent.click(tab);
    expect(await screen.findByText(/Pick a user and a datasource/)).toBeInTheDocument();
  });

  it('offers the change-ledger tab only to a retention-policy manager (#1656)', async () => {
    const signIn = (permissions: string[]) =>
      useAuthStore.setState({
        user: {
          id: 'admin-1',
          email: 'admin@example.com',
          display_name: 'Admin',
          role: 'ADMIN',
          role_id: null,
          permissions,
          auth_provider: 'LOCAL',
          totp_enabled: false,
          platform_admin: false,
          preferred_language: null,
        },
        accessToken: 'token',
      });
    signIn(['DATASOURCE_MANAGE']);
    const { unmount } = render(wrap(<DatasourceSettingsPage />));
    await waitFor(() => expect(screen.getByRole('tab', { name: /Permissions/ })).toBeInTheDocument());
    expect(screen.queryByRole('tab', { name: 'Change ledger' })).not.toBeInTheDocument();
    unmount();

    signIn(['DATASOURCE_MANAGE', 'RETENTION_POLICY_MANAGE']);
    render(wrap(<DatasourceSettingsPage />));
    fireEvent.click(await screen.findByRole('tab', { name: 'Change ledger' }));
    expect(await screen.findByLabelText('Record changed values')).toBeInTheDocument();
  });
});
