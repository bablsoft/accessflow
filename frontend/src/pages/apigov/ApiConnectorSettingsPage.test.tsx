import { describe, expect, it, vi, beforeEach } from 'vitest';
import { fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { App as AntdApp } from 'antd';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import type { ReactNode } from 'react';
import '@/i18n';
import type { ApiConnector } from '@/types/api';

const getApiConnector = vi.fn();
const updateApiConnector = vi.fn();
const listReviewPlans = vi.fn();
const listApiSchemas = vi.fn();
const listApiOperations = vi.fn().mockResolvedValue([]);
const uploadApiSchema = vi.fn();
const previewApiSchemaFilter = vi.fn();
const updateApiSchemaFilter = vi.fn();
const updateApiSchemaRefreshPolicy = vi.fn();
const rotateApiConnectorCredentials = vi.fn();

vi.mock('@/api/apiConnectors', () => ({
  getApiConnector: (...args: unknown[]) => getApiConnector(...args),
  updateApiConnector: (...args: unknown[]) => updateApiConnector(...args),
  listApiSchemas: (...args: unknown[]) => listApiSchemas(...args),
  listApiOperations: (...args: unknown[]) => listApiOperations(...args),
  putOperationPagination: vi.fn(),
  deleteOperationPagination: vi.fn(),
  uploadApiSchema: (...args: unknown[]) => uploadApiSchema(...args),
  previewApiSchemaFilter: (...args: unknown[]) => previewApiSchemaFilter(...args),
  updateApiSchemaFilter: (...args: unknown[]) => updateApiSchemaFilter(...args),
  updateApiSchemaRefreshPolicy: (...args: unknown[]) => updateApiSchemaRefreshPolicy(...args),
  deleteApiSchema: vi.fn(),
  rotateApiConnectorCredentials: (...args: unknown[]) => rotateApiConnectorCredentials(...args),
  apiConnectorKeys: {
    health: (id: string) => ['api-connectors', 'detail', id, 'health'] as const,
    all: ['api-connectors'] as const,
    lists: () => ['api-connectors', 'list'] as const,
    detail: (id: string) => ['api-connectors', 'detail', id] as const,
    schemas: (id: string) => ['api-connectors', 'detail', id, 'schemas'] as const,
    operations: (id: string) => ['api-connectors', 'detail', id, 'operations'] as const,
  },
}));

vi.mock('@/api/admin', () => ({
  listAiConfigs: () => Promise.resolve([]),
  aiConfigKeys: { all: ['aiConfig'] as const, lists: () => ['aiConfig', 'list'] as const },
}));

vi.mock('@/api/reviewPlans', () => ({
  listReviewPlans: (...args: unknown[]) => listReviewPlans(...args),
  reviewPlanKeys: { all: ['reviewPlans'] as const, lists: () => ['reviewPlans', 'list'] as const },
}));

vi.mock('@/components/apigov/ApiConnectorMaskingTab', () => ({
  ApiConnectorMaskingTab: () => null,
}));
vi.mock('@/components/apigov/ApiConnectorClassificationTab', () => ({
  ApiConnectorClassificationTab: () => null,
}));
vi.mock('@/components/apigov/ApiConnectorPermissionsTab', () => ({
  ApiConnectorPermissionsTab: () => null,
}));
vi.mock('@/components/apigov/ApiConnectorHealthBadge', () => ({
  ApiConnectorHealthBadge: ({ connectorId }: { connectorId: string }) => (
    <span>health badge for {connectorId}</span>
  ),
}));
vi.mock('@/components/apigov/ApiConnectorDriftTab', () => ({
  ApiConnectorDriftTab: ({
    connectorId,
    onOpenPermissions,
  }: {
    connectorId: string;
    onOpenPermissions: () => void;
  }) => (
    <div>
      drift tab for {connectorId}
      <button type="button" onClick={onOpenPermissions}>
        open permissions
      </button>
    </div>
  ),
}));
vi.mock('@/components/apigov/ApiConnectorLimitsTab', () => ({
  ApiConnectorLimitsTab: ({ connectorId }: { connectorId: string }) => (
    <span>limits tab for {connectorId}</span>
  ),
}));
vi.mock('@/components/apigov/ApiConnectorRoutingPoliciesTab', () => ({
  ApiConnectorRoutingPoliciesTab: ({
    connectorId,
    onOpenSimulate,
  }: {
    connectorId: string;
    onOpenSimulate: () => void;
  }) => (
    <div>
      routing tab for {connectorId}
      <button type="button" onClick={onOpenSimulate}>
        open simulate
      </button>
    </div>
  ),
}));
vi.mock('@/components/apigov/ApiConnectorSimulateTab', () => ({
  ApiConnectorSimulateTab: ({ connectorId }: { connectorId: string }) => (
    <div>simulate tab for {connectorId}</div>
  ),
}));

vi.mock('@/hooks/useApiConnectorSecretProviders', () => ({
  useApiConnectorSecretProviders: () => [],
}));

const ApiConnectorSettingsPage = (await import('./ApiConnectorSettingsPage')).default;

const baseConnector: ApiConnector = {
  id: 'conn-1',
  name: 'Petstore',
  protocol: 'REST',
  base_url: 'https://petstore.example.com',
  default_headers: {},
  trace_header_mapping: {},
  timeout_ms: 30000,
  tls_verify: true,
  auth_method: 'NONE',
  has_credentials: false,
  oauth2_token_uri: null,
  oauth2_client_id: null,
  oauth2_scopes: null,
  oauth2_audience: null,
  oauth2_username: null,
  oauth2_grant_type: 'CLIENT_CREDENTIALS',
  oauth2_client_auth: 'CLIENT_SECRET_BASIC',
  oauth2_client_secret_configured: false,
  oauth2_refresh_token_configured: false,
  oauth2_password_configured: false,
  review_plan_id: null,
  ai_analysis_enabled: false,
  ai_config_id: null,
  text_to_api_enabled: false,
  require_review_reads: true,
  require_review_writes: true,
  max_response_bytes: 10485760,
  active: true,
  schema_present: false,
  mtls_configured: false,
  credentials_stale: false,
  created_at: '2026-05-01T00:00:00Z',
};

function wrap(node: ReactNode, url = '/api-connectors/conn-1/settings') {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  return (
    <QueryClientProvider client={client}>
      <MemoryRouter initialEntries={[url]}>
        <AntdApp>
          <Routes>
            <Route path="/api-connectors/:id/settings" element={node} />
          </Routes>
        </AntdApp>
      </MemoryRouter>
    </QueryClientProvider>
  );
}

describe('ApiConnectorSettingsPage — review plan (AF-579)', () => {
  beforeEach(() => {
    getApiConnector.mockReset();
    updateApiConnector.mockReset();
    listReviewPlans.mockReset();
    listReviewPlans.mockResolvedValue([{ id: 'plan-1', name: 'Two approvals' }]);
    listApiSchemas.mockReset();
    listApiSchemas.mockResolvedValue([]);
  });

  it('shows the assigned review plan in the config form', async () => {
    getApiConnector.mockResolvedValue({ ...baseConnector, review_plan_id: 'plan-1' });

    render(wrap(<ApiConnectorSettingsPage />));

    expect(await screen.findByLabelText('Review plan')).toBeInTheDocument();
    expect(await screen.findByText('Two approvals')).toBeInTheDocument();
  });

  it('submits the assigned plan without the clear flag', async () => {
    getApiConnector.mockResolvedValue({ ...baseConnector, review_plan_id: 'plan-1' });
    updateApiConnector.mockResolvedValue({ ...baseConnector, review_plan_id: 'plan-1' });

    render(wrap(<ApiConnectorSettingsPage />));
    await screen.findByLabelText('Review plan');

    fireEvent.click(screen.getByRole('button', { name: 'Save' }));

    await waitFor(() =>
      expect(updateApiConnector).toHaveBeenCalledWith(
        'conn-1',
        expect.objectContaining({ review_plan_id: 'plan-1', clear_review_plan: false }),
      ),
    );
  });

  it('sends clear_review_plan when the plan is cleared', async () => {
    getApiConnector.mockResolvedValue({ ...baseConnector, review_plan_id: 'plan-1' });
    updateApiConnector.mockResolvedValue(baseConnector);

    const { container } = render(wrap(<ApiConnectorSettingsPage />));
    await screen.findByLabelText('Review plan');
    await screen.findByText('Two approvals');

    // The review plan select is the only one holding a value, so its clear
    // affordance is the only .ant-select-clear in the tree.
    const clearIcon = container.querySelector('.ant-select-clear');
    expect(clearIcon).not.toBeNull();
    fireEvent.mouseDown(clearIcon!);
    fireEvent.click(clearIcon!);

    fireEvent.click(screen.getByRole('button', { name: 'Save' }));

    await waitFor(() =>
      expect(updateApiConnector).toHaveBeenCalledWith(
        'conn-1',
        expect.objectContaining({ clear_review_plan: true }),
      ),
    );
  });
});

describe('ApiConnectorSettingsPage — schema import filter (AF-614)', () => {
  beforeEach(() => {
    getApiConnector.mockReset();
    getApiConnector.mockResolvedValue(baseConnector);
    listReviewPlans.mockReset();
    listReviewPlans.mockResolvedValue([]);
    listApiSchemas.mockReset();
    listApiSchemas.mockResolvedValue([]);
    uploadApiSchema.mockReset();
    previewApiSchemaFilter.mockReset();
    updateApiSchemaFilter.mockReset();
  });

  /** Activates the Schema tab and pastes a document into the textarea. */
  async function openSchemaTabWithContent() {
    render(wrap(<ApiConnectorSettingsPage />));
    fireEvent.click(await screen.findByRole('tab', { name: 'Schema' }));
    const textarea = await screen.findByPlaceholderText('Schema document');
    fireEvent.change(textarea, { target: { value: 'openapi: 3.0.0' } });
    return textarea;
  }

  it('uploads with a null filter when none is configured', async () => {
    uploadApiSchema.mockResolvedValue({
      id: 's1',
      schema_type: 'OPENAPI',
      source_url: null,
      operation_count: 3,
      total_operation_count: 3,
      operation_filter: null,
      created_at: '2026-05-01T00:00:00Z',
    });

    await openSchemaTabWithContent();
    fireEvent.click(screen.getByRole('button', { name: 'Upload schema' }));

    await waitFor(() =>
      expect(uploadApiSchema).toHaveBeenCalledWith(
        'conn-1',
        expect.objectContaining({
          schema_type: 'OPENAPI',
          raw_content: 'openapi: 3.0.0',
          filter: null,
        }),
      ),
    );
  });

  it('reports the post-filter imported count after upload', async () => {
    uploadApiSchema.mockResolvedValue({
      id: 's1',
      schema_type: 'OPENAPI',
      source_url: null,
      operation_count: 2,
      total_operation_count: 5,
      operation_filter: { exclude_paths: ['/internal/**'] },
      created_at: '2026-05-01T00:00:00Z',
    });

    await openSchemaTabWithContent();
    fireEvent.click(screen.getByRole('button', { name: 'Upload schema' }));

    expect(await screen.findByText('2 of 5 operations imported')).toBeInTheDocument();
  });

  it('previews which operations a filter drops without uploading', async () => {
    previewApiSchemaFilter.mockResolvedValue({
      total_count: 2,
      kept_count: 1,
      excluded: [
        {
          operation_id: 'internalSync',
          verb: 'POST',
          path: '/internal/sync',
          summary: null,
          write: true,
        },
      ],
    });

    await openSchemaTabWithContent();
    fireEvent.click(screen.getByRole('button', { name: 'Preview' }));

    await waitFor(() => expect(previewApiSchemaFilter).toHaveBeenCalled());
    expect(await screen.findByText('Keeps 1 of 2 operations')).toBeInTheDocument();
    expect(await screen.findByText('internalSync')).toBeInTheDocument();
    expect(uploadApiSchema).not.toHaveBeenCalled();
  });

  it('threads a configured exclude-path glob into the upload payload', async () => {
    uploadApiSchema.mockResolvedValue({
      id: 's1',
      schema_type: 'OPENAPI',
      source_url: null,
      operation_count: 1,
      total_operation_count: 2,
      operation_filter: { exclude_paths: ['/internal/**'] },
      created_at: '2026-05-01T00:00:00Z',
    });

    await openSchemaTabWithContent();
    fireEvent.click(screen.getByText('Import filter (optional)'));

    const excludePathsInput = await screen.findByLabelText('Exclude paths');
    fireEvent.change(excludePathsInput, { target: { value: '/internal/**' } });
    fireEvent.keyDown(excludePathsInput, { key: 'Enter', keyCode: 13 });

    fireEvent.click(screen.getByRole('button', { name: 'Upload schema' }));

    await waitFor(() =>
      expect(uploadApiSchema).toHaveBeenCalledWith(
        'conn-1',
        expect.objectContaining({
          filter: expect.objectContaining({ exclude_paths: ['/internal/**'] }),
        }),
      ),
    );
  });

  it('edits an existing schema filter without re-uploading', async () => {
    listApiSchemas.mockResolvedValue([
      {
        id: 's1',
        schema_type: 'OPENAPI',
        source_url: null,
        operation_count: 1,
        total_operation_count: 2,
        operation_filter: { exclude_paths: ['/internal/**'], exclude_deprecated: false },
        created_at: '2026-05-01T00:00:00Z',
      },
    ]);
    updateApiSchemaFilter.mockResolvedValue({});

    render(wrap(<ApiConnectorSettingsPage />));
    fireEvent.click(await screen.findByRole('tab', { name: 'Schema' }));

    // Text queries + a dialog-scoped subtree keep this off the whole-page role scan
    // (AntD keeps every tab panel mounted, and the Config tab has its own "Save").
    fireEvent.click(await screen.findByText('Edit filter'));
    const dialog = await screen.findByRole('dialog');
    fireEvent.click(within(dialog).getByRole('checkbox'));
    fireEvent.click(within(dialog).getByText('Save'));

    await waitFor(() =>
      expect(updateApiSchemaFilter).toHaveBeenCalledWith(
        'conn-1',
        's1',
        expect.objectContaining({
          exclude_paths: ['/internal/**'],
          exclude_deprecated: true,
        }),
      ),
    );
  });
});

describe('ApiConnectorSettingsPage — Postman collection import (AF-612)', () => {
  beforeEach(() => {
    getApiConnector.mockReset();
    getApiConnector.mockResolvedValue(baseConnector);
    listReviewPlans.mockReset();
    listReviewPlans.mockResolvedValue([]);
    listApiSchemas.mockReset();
    listApiSchemas.mockResolvedValue([]);
    uploadApiSchema.mockReset();
    previewApiSchemaFilter.mockReset();
    updateApiSchemaFilter.mockReset();
  });

  /** Activates the Schema tab and picks a schema type from the type Select. */
  async function openSchemaTabWithType(label: string) {
    render(wrap(<ApiConnectorSettingsPage />));
    fireEvent.click(await screen.findByRole('tab', { name: 'Schema' }));
    // AntD keeps inactive panes mounted (aria-hidden), so scope to the active one. Matching by
    // role rather than AntD's internal class survives rc-tabs DOM renames.
    const panel = await screen.findByRole('tabpanel');
    fireEvent.mouseDown(within(panel).getByRole('combobox', { name: 'Schema type' }));
    fireEvent.click(await screen.findByTitle(label));
    return panel;
  }

  it('offers Postman Collection as a schema type', async () => {
    await openSchemaTabWithType('Postman Collection');

    expect(await screen.findByText(/Postman collections describe examples/)).toBeInTheDocument();
  });

  it('warns that schemas are inferred and export credentials are ignored', async () => {
    await openSchemaTabWithType('Postman Collection');

    expect(
      await screen.findByText(/inferred from the saved example bodies/),
    ).toBeInTheDocument();
    expect(await screen.findByText(/credentials in your export are ignored/)).toBeInTheDocument();
  });

  it('does not show the Postman caveat for other schema types', async () => {
    render(wrap(<ApiConnectorSettingsPage />));
    fireEvent.click(await screen.findByRole('tab', { name: 'Schema' }));

    await screen.findByPlaceholderText('Schema document');
    expect(screen.queryByText(/Postman collections describe examples/)).not.toBeInTheDocument();
  });

  it('uploads a pasted collection with schema_type POSTMAN_COLLECTION', async () => {
    uploadApiSchema.mockResolvedValue({
      id: 's1',
      schema_type: 'POSTMAN_COLLECTION',
      source_url: null,
      operation_count: 2,
      total_operation_count: 2,
      operation_filter: null,
      detected_auth_method: 'BEARER_TOKEN',
      created_at: '2026-05-01T00:00:00Z',
    });
    const panel = await openSchemaTabWithType('Postman Collection');
    fireEvent.change(within(panel).getByPlaceholderText('Schema document'), {
      target: { value: '{"info":{"schema":"v2.1.0"}}' },
    });

    fireEvent.click(within(panel).getByText('Upload schema'));

    await waitFor(() =>
      expect(uploadApiSchema).toHaveBeenCalledWith(
        'conn-1',
        expect.objectContaining({ schema_type: 'POSTMAN_COLLECTION' }),
      ),
    );
  });

  it('shows the detected auth type on an uploaded schema row', async () => {
    listApiSchemas.mockResolvedValue([
      {
        id: 's1',
        schema_type: 'POSTMAN_COLLECTION',
        source_url: null,
        operation_count: 2,
        total_operation_count: 2,
        operation_filter: null,
        detected_auth_method: 'BEARER_TOKEN',
        created_at: '2026-05-01T00:00:00Z',
      },
    ]);

    render(wrap(<ApiConnectorSettingsPage />));
    fireEvent.click(await screen.findByRole('tab', { name: 'Schema' }));

    expect(await screen.findByText('Bearer Token')).toBeInTheDocument();
  });

  it('falls back to "None declared" when the document declared no auth', async () => {
    listApiSchemas.mockResolvedValue([
      {
        id: 's1',
        schema_type: 'OPENAPI',
        source_url: null,
        operation_count: 1,
        total_operation_count: 1,
        operation_filter: null,
        detected_auth_method: null,
        created_at: '2026-05-01T00:00:00Z',
      },
    ]);

    render(wrap(<ApiConnectorSettingsPage />));
    fireEvent.click(await screen.findByRole('tab', { name: 'Schema' }));

    expect(await screen.findByText('None declared')).toBeInTheDocument();
  });
});

describe('ApiConnectorSettingsPage — Simulate tab (#1066)', () => {
  beforeEach(() => {
    getApiConnector.mockReset();
    getApiConnector.mockResolvedValue(baseConnector);
    listReviewPlans.mockReset();
    listReviewPlans.mockResolvedValue([]);
    listApiSchemas.mockReset();
    listApiSchemas.mockResolvedValue([]);
  });

  it('adds a Routing policies tab after Classification that can jump to Simulate (#1330)', async () => {
    render(wrap(<ApiConnectorSettingsPage />));

    const tabs = await screen.findAllByRole('tab');
    const names = tabs.map((tab) => tab.textContent);
    expect(names.indexOf('Routing policies')).toBe(names.indexOf('Classification') + 1);

    fireEvent.click(screen.getByRole('tab', { name: 'Routing policies' }));
    await waitFor(() =>
      expect(screen.getByRole('tab', { name: 'Routing policies' })).toHaveAttribute(
        'aria-selected',
        'true',
      ),
    );
    const panel = screen.getByRole('tabpanel');
    expect(within(panel).getByText(/routing tab for conn-1/)).toBeInTheDocument();

    fireEvent.click(within(panel).getByRole('button', { name: 'open simulate' }));
    await waitFor(() =>
      expect(screen.getByRole('tab', { name: 'Simulate' })).toHaveAttribute('aria-selected', 'true'),
    );
  });

  it('adds a Simulate tab after Routing policies that renders the trace for this connector', async () => {
    render(wrap(<ApiConnectorSettingsPage />));

    const tabs = await screen.findAllByRole('tab');
    const names = tabs.map((tab) => tab.textContent);
    expect(names.indexOf('Simulate')).toBe(names.indexOf('Routing policies') + 1);

    fireEvent.click(screen.getByRole('tab', { name: 'Simulate' }));
    await waitFor(() =>
      expect(screen.getByRole('tab', { name: 'Simulate' })).toHaveAttribute('aria-selected', 'true'),
    );
    // Inactive panels stay mounted but hidden; the one visible tabpanel is the active one.
    const panel = screen.getByRole('tabpanel');
    expect(within(panel).getByText('simulate tab for conn-1')).toBeInTheDocument();
  });

  it('adds a Limits & budget tab last that renders the limits for this connector (#974)', async () => {
    render(wrap(<ApiConnectorSettingsPage />));

    const tabs = await screen.findAllByRole('tab');
    const names = tabs.map((tab) => tab.textContent);
    expect(names[names.length - 1]).toBe('Limits & budget');

    fireEvent.click(screen.getByRole('tab', { name: 'Limits & budget' }));
    await waitFor(() =>
      expect(screen.getByRole('tab', { name: 'Limits & budget' })).toHaveAttribute(
        'aria-selected',
        'true',
      ),
    );
    const panel = screen.getByRole('tabpanel');
    expect(within(panel).getByText('limits tab for conn-1')).toBeInTheDocument();
  });
});

describe('ApiConnectorSettingsPage — drift tab and health (#896)', () => {
  beforeEach(() => {
    getApiConnector.mockReset();
    getApiConnector.mockResolvedValue(baseConnector);
    updateApiConnector.mockReset();
    listReviewPlans.mockReset();
    listReviewPlans.mockResolvedValue([]);
    listApiSchemas.mockReset();
    listApiSchemas.mockResolvedValue([]);
    uploadApiSchema.mockReset();
    updateApiSchemaRefreshPolicy.mockReset();
  });

  const urlSchema = {
    id: 's1',
    schema_type: 'OPENAPI' as const,
    source_url: 'https://specs.example.com/openapi.json',
    operation_count: 2,
    total_operation_count: 2,
    operation_filter: null,
    detected_auth_method: null,
    refresh_interval_minutes: 30,
    last_refresh_at: '2026-05-02T00:00:00Z',
    last_refresh_error: 'HTTP 503 from upstream',
    created_at: '2026-05-01T00:00:00Z',
  };

  it('places a Drift tab after Operations and renders the health badge in the header', async () => {
    render(wrap(<ApiConnectorSettingsPage />));

    const tabs = await screen.findAllByRole('tab');
    const names = tabs.map((tab) => tab.textContent);
    expect(names.indexOf('Drift')).toBe(names.indexOf('Operations') + 1);
    expect(screen.getByText('health badge for conn-1')).toBeInTheDocument();
  });

  it('selects the tab named by ?tab=drift', async () => {
    render(wrap(<ApiConnectorSettingsPage />, '/api-connectors/conn-1/settings?tab=drift'));

    await waitFor(() =>
      expect(screen.getByRole('tab', { name: 'Drift' })).toHaveAttribute('aria-selected', 'true'),
    );
    expect(within(screen.getByRole('tabpanel')).getByText(/drift tab for conn-1/)).toBeInTheDocument();
  });

  it('falls back to Configuration for an unknown ?tab=', async () => {
    render(wrap(<ApiConnectorSettingsPage />, '/api-connectors/conn-1/settings?tab=bogus'));

    await waitFor(() =>
      expect(screen.getByRole('tab', { name: 'Configuration' })).toHaveAttribute(
        'aria-selected',
        'true',
      ),
    );
  });

  it('switches to the Permissions tab from a drift grant link', async () => {
    render(wrap(<ApiConnectorSettingsPage />, '/api-connectors/conn-1/settings?tab=drift'));

    fireEvent.click(await screen.findByRole('button', { name: 'open permissions' }));

    await waitFor(() =>
      expect(screen.getByRole('tab', { name: 'Permissions' })).toHaveAttribute(
        'aria-selected',
        'true',
      ),
    );
  });

  it('sends clear_health_check when the health interval is empty', async () => {
    updateApiConnector.mockResolvedValue(baseConnector);
    render(wrap(<ApiConnectorSettingsPage />));
    await screen.findByLabelText('Health check interval (minutes)');

    fireEvent.click(screen.getByRole('button', { name: 'Save' }));

    await waitFor(() => expect(updateApiConnector).toHaveBeenCalled());
    const input = updateApiConnector.mock.calls[0]![1] as Record<string, unknown>;
    expect(input.clear_health_check).toBe(true);
  });

  it('keeps a configured health interval and does not clear it', async () => {
    getApiConnector.mockResolvedValue({ ...baseConnector, health_check_interval_minutes: 5 });
    updateApiConnector.mockResolvedValue(baseConnector);
    render(wrap(<ApiConnectorSettingsPage />));
    await screen.findByLabelText('Health check interval (minutes)');

    fireEvent.click(screen.getByRole('button', { name: 'Save' }));

    await waitFor(() => expect(updateApiConnector).toHaveBeenCalled());
    const input = updateApiConnector.mock.calls[0]![1] as Record<string, unknown>;
    expect(input.health_check_interval_minutes).toBe(5);
    expect(input.clear_health_check).toBe(false);
  });

  it('rejects a health interval below one minute', async () => {
    render(wrap(<ApiConnectorSettingsPage />));
    const field = await screen.findByLabelText('Health check interval (minutes)');
    fireEvent.change(field, { target: { value: '0' } });
    fireEvent.blur(field);
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));

    expect(await screen.findByText('The interval must be at least 1 minute')).toBeInTheDocument();
    expect(updateApiConnector).not.toHaveBeenCalled();
  });

  it('hides the refresh interval for pasted and uploaded schemas', async () => {
    render(wrap(<ApiConnectorSettingsPage />));
    fireEvent.click(await screen.findByRole('tab', { name: 'Schema' }));
    await screen.findByPlaceholderText('Schema document');

    expect(screen.queryByLabelText('Auto-refresh interval (minutes)')).not.toBeInTheDocument();
    fireEvent.click(screen.getByText('Upload file'));
    expect(screen.queryByLabelText('Auto-refresh interval (minutes)')).not.toBeInTheDocument();
  });

  it('sends the refresh interval with a URL upload', async () => {
    uploadApiSchema.mockResolvedValue(urlSchema);
    render(wrap(<ApiConnectorSettingsPage />));
    fireEvent.click(await screen.findByRole('tab', { name: 'Schema' }));
    fireEvent.click(await screen.findByText('From URL'));
    fireEvent.change(screen.getByLabelText('Schema URL'), {
      target: { value: 'https://specs.example.com/openapi.json' },
    });
    fireEvent.change(screen.getByLabelText('Auto-refresh interval (minutes)'), {
      target: { value: '30' },
    });
    fireEvent.click(screen.getByRole('button', { name: 'Upload schema' }));

    await waitFor(() => expect(uploadApiSchema).toHaveBeenCalled());
    const [connectorId, input] = uploadApiSchema.mock.calls[0]! as [string, Record<string, unknown>];
    expect(connectorId).toBe('conn-1');
    expect(input.source_url).toBe('https://specs.example.com/openapi.json');
    expect(input.refresh_interval_minutes).toBe(30);
  });

  it('never sends a refresh interval with a pasted document', async () => {
    uploadApiSchema.mockResolvedValue({ ...urlSchema, source_url: null });
    render(wrap(<ApiConnectorSettingsPage />));
    fireEvent.click(await screen.findByRole('tab', { name: 'Schema' }));
    fireEvent.change(await screen.findByPlaceholderText('Schema document'), {
      target: { value: 'openapi: 3.0.0' },
    });
    fireEvent.click(screen.getByRole('button', { name: 'Upload schema' }));

    await waitFor(() => expect(uploadApiSchema).toHaveBeenCalled());
    const input = uploadApiSchema.mock.calls[0]![1] as Record<string, unknown>;
    expect('refresh_interval_minutes' in input).toBe(false);
  });

  it('shows the auto-refresh state and last error on a URL-sourced schema row', async () => {
    listApiSchemas.mockResolvedValue([urlSchema]);
    render(wrap(<ApiConnectorSettingsPage />));
    fireEvent.click(await screen.findByRole('tab', { name: 'Schema' }));

    expect(await screen.findByText(/Every 30 min · last refreshed/)).toBeInTheDocument();
    expect(screen.getByText('HTTP 503 from upstream')).toBeInTheDocument();
  });

  it('edits the refresh policy of a URL-sourced schema', async () => {
    listApiSchemas.mockResolvedValue([urlSchema]);
    updateApiSchemaRefreshPolicy.mockResolvedValue({ ...urlSchema, refresh_interval_minutes: 60 });
    render(wrap(<ApiConnectorSettingsPage />));
    fireEvent.click(await screen.findByRole('tab', { name: 'Schema' }));
    // Text queries, not getByRole: role queries over this deep AntD tree crawl in jsdom.
    fireEvent.click((await screen.findByText('Edit auto-refresh')).closest('button')!);

    const field = await screen.findByLabelText('Auto-refresh interval (minutes)');
    const dialog = field.closest('.ant-modal') as HTMLElement;
    fireEvent.change(field, { target: { value: '60' } });
    fireEvent.click(within(dialog).getByText('Save').closest('button')!);

    await waitFor(() => expect(updateApiSchemaRefreshPolicy).toHaveBeenCalled());
    expect(updateApiSchemaRefreshPolicy.mock.calls[0]).toEqual(['conn-1', 's1', 60, false]);
  }, 30_000);

  it('turns on auto-accept of additions with the grant-widening warning', async () => {
    listApiSchemas.mockResolvedValue([urlSchema]);
    updateApiSchemaRefreshPolicy.mockResolvedValue({ ...urlSchema, auto_accept_additions: true });
    render(wrap(<ApiConnectorSettingsPage />));
    fireEvent.click(await screen.findByRole('tab', { name: 'Schema' }));
    fireEvent.click((await screen.findByText('Edit auto-refresh')).closest('button')!);

    const checkbox = await screen.findByText('Auto-accept added read operations');
    const dialog = checkbox.closest('.ant-modal') as HTMLElement;
    expect(within(dialog).queryByText(/Grants with no operation list/)).not.toBeInTheDocument();
    fireEvent.click(checkbox);
    expect(await within(dialog).findByText(/Grants with no operation list/)).toBeInTheDocument();
    fireEvent.click(within(dialog).getByText('Save').closest('button')!);

    await waitFor(() => expect(updateApiSchemaRefreshPolicy).toHaveBeenCalled());
    expect(updateApiSchemaRefreshPolicy.mock.calls[0]).toEqual(['conn-1', 's1', 30, true]);
  }, 30_000);

  it('marks a schema that auto-accepts additions in its auto-refresh summary', async () => {
    listApiSchemas.mockResolvedValue([{ ...urlSchema, auto_accept_additions: true }]);
    render(wrap(<ApiConnectorSettingsPage />));
    fireEvent.click(await screen.findByRole('tab', { name: 'Schema' }));

    expect(await screen.findByText(/Every 30 min · auto-accepts additions · last refreshed/)).toBeInTheDocument();
  });
});


describe('ApiConnectorSettingsPage — credentials (#1020)', () => {
  const apiKeyConnector: ApiConnector = {
    ...baseConnector,
    auth_method: 'API_KEY',
    has_credentials: true,
    credentials_rotated_at: '2026-03-01T10:00:00Z',
  };

  beforeEach(() => {
    getApiConnector.mockReset();
    updateApiConnector.mockReset();
    rotateApiConnectorCredentials.mockReset();
    listReviewPlans.mockReset();
    listReviewPlans.mockResolvedValue([]);
    listApiSchemas.mockReset();
    listApiSchemas.mockResolvedValue([]);
  });

  it('shows the stored credential as configured and omits blank secrets on save', async () => {
    getApiConnector.mockResolvedValue(apiKeyConnector);
    updateApiConnector.mockResolvedValue(apiKeyConnector);
    render(wrap(<ApiConnectorSettingsPage />));

    expect(await screen.findByLabelText('API key')).toBeInTheDocument();
    expect(screen.getByText('Configured')).toBeInTheDocument();
    expect(screen.getByTestId('credentials-rotated-at')).toHaveTextContent(/^Last rotated: /);

    fireEvent.click(screen.getByRole('button', { name: 'Save' }));
    await waitFor(() => expect(updateApiConnector).toHaveBeenCalled());
    const payload = updateApiConnector.mock.calls[0]?.[1] as Record<string, unknown>;
    expect(payload.credentials).toBeUndefined();
    expect(payload).not.toHaveProperty('mtls_client_key');
  });

  it('sends the whole credential map when a new key is typed', async () => {
    getApiConnector.mockResolvedValue(apiKeyConnector);
    updateApiConnector.mockResolvedValue(apiKeyConnector);
    render(wrap(<ApiConnectorSettingsPage />));

    fireEvent.change(await screen.findByLabelText('Header name'), { target: { value: 'X-Key' } });
    fireEvent.change(screen.getByLabelText('API key'), { target: { value: 'k2' } });
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));

    await waitFor(() =>
      expect(updateApiConnector).toHaveBeenCalledWith(
        'conn-1',
        expect.objectContaining({ credentials: { 'header-name': 'X-Key', 'api-key': 'k2' } }),
      ),
    );
  });

  it('does not claim a stored secret after switching the auth method', async () => {
    getApiConnector.mockResolvedValue({ ...apiKeyConnector, auth_method: 'BEARER_TOKEN' });
    render(wrap(<ApiConnectorSettingsPage />));
    await screen.findByLabelText('Bearer token');
    expect(screen.getByText('Configured')).toBeInTheDocument();
    fireEvent.mouseDown(screen.getByLabelText('Auth method'));
    fireEvent.click(await screen.findByTitle('Basic'));
    await screen.findByLabelText('Password');
    expect(screen.queryByText('Configured')).not.toBeInTheDocument();
    expect(screen.queryByText('Leave blank to keep the stored value')).not.toBeInTheDocument();
  });

  it('shows the stale tag in the header for stale credentials', async () => {
    getApiConnector.mockResolvedValue({ ...apiKeyConnector, credentials_stale: true });
    render(wrap(<ApiConnectorSettingsPage />));
    await screen.findByLabelText('API key');
    expect(screen.getAllByText('Stale')).toHaveLength(2);
  });

  it('shows the mTLS certificate summary and sends a new pair', async () => {
    const mtls: ApiConnector = {
      ...baseConnector,
      auth_method: 'MTLS',
      mtls_configured: true,
      mtls_cert_subject: 'CN=accessflow-e2e',
      mtls_cert_fingerprint_sha256: '01:02',
      mtls_cert_not_after: '2099-01-01T00:00:00Z',
    };
    getApiConnector.mockResolvedValue(mtls);
    updateApiConnector.mockResolvedValue(mtls);
    render(wrap(<ApiConnectorSettingsPage />));

    expect(await screen.findByText('CN=accessflow-e2e')).toBeInTheDocument();
    const cert = '-----BEGIN CERTIFICATE-----\nA\n-----END CERTIFICATE-----';
    const key = '-----BEGIN PRIVATE KEY-----\nB\n-----END PRIVATE KEY-----';
    fireEvent.change(screen.getByLabelText('Client certificate (PEM)'), { target: { value: cert } });
    fireEvent.change(screen.getByLabelText('Private key (PEM)'), { target: { value: key } });
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));

    await waitFor(() =>
      expect(updateApiConnector).toHaveBeenCalledWith(
        'conn-1',
        expect.objectContaining({ mtls_client_cert_pem: cert, mtls_client_key: key }),
      ),
    );
  });

  it('rotates the credentials and refetches the connector', async () => {
    getApiConnector.mockResolvedValue({ ...apiKeyConnector, auth_method: 'BEARER_TOKEN' });
    rotateApiConnectorCredentials.mockResolvedValue(apiKeyConnector);
    render(wrap(<ApiConnectorSettingsPage />));

    fireEvent.click(await screen.findByRole('button', { name: 'Rotate credentials' }));
    const dialog = await screen.findByRole('dialog');
    fireEvent.change(within(dialog).getByLabelText('Bearer token'), { target: { value: 'new' } });
    const callsBefore = getApiConnector.mock.calls.length;
    fireEvent.click(within(dialog).getByRole('button', { name: 'Rotate' }));

    await waitFor(() =>
      expect(rotateApiConnectorCredentials).toHaveBeenCalledWith('conn-1', {
        credentials: { token: 'new' },
      }),
    );
    await waitFor(() => expect(getApiConnector.mock.calls.length).toBeGreaterThan(callsBefore));
  });

  it('hides the rotate action for a connector without auth', async () => {
    getApiConnector.mockResolvedValue(baseConnector);
    render(wrap(<ApiConnectorSettingsPage />));
    await screen.findByLabelText('Auth method');
    expect(screen.queryByRole('button', { name: 'Rotate credentials' })).not.toBeInTheDocument();
  });

  it('says never when the credentials were never rotated', async () => {
    getApiConnector.mockResolvedValue({ ...apiKeyConnector, credentials_rotated_at: null });
    render(wrap(<ApiConnectorSettingsPage />));
    expect(await screen.findByTestId('credentials-rotated-at')).toHaveTextContent(
      'Last rotated: never',
    );
  });
});

describe('ApiConnectorSettingsPage — pagination (#981)', () => {
  const stored = { strategy: 'CURSOR', cursor_path: 'next', cursor_param: 'cursor' } as const;

  beforeEach(() => {
    getApiConnector.mockReset();
    updateApiConnector.mockReset();
    updateApiConnector.mockResolvedValue(baseConnector);
    listReviewPlans.mockReset();
    listReviewPlans.mockResolvedValue([]);
    listApiSchemas.mockReset();
    listApiSchemas.mockResolvedValue([]);
    listApiOperations.mockReset();
    listApiOperations.mockResolvedValue([]);
  });

  const savedInput = async () => {
    fireEvent.click(screen.getByText('Save'));
    await waitFor(() => expect(updateApiConnector).toHaveBeenCalled());
    return updateApiConnector.mock.calls[0]![1] as Record<string, unknown>;
  };

  it('does not send an unchanged default', async () => {
    getApiConnector.mockResolvedValue({ ...baseConnector, pagination_defaults: stored });
    render(wrap(<ApiConnectorSettingsPage />));
    expect(await screen.findByLabelText('Cursor path')).toHaveValue('next');
    const input = await savedInput();
    expect(input).not.toHaveProperty('pagination_defaults');
    expect(input).not.toHaveProperty('pagination');
  });

  it('sends a changed default', async () => {
    getApiConnector.mockResolvedValue({ ...baseConnector, pagination_defaults: stored });
    render(wrap(<ApiConnectorSettingsPage />));
    fireEvent.change(await screen.findByLabelText('Cursor parameter'), { target: { value: 'after' } });
    expect((await savedInput()).pagination_defaults).toEqual({ ...stored, cursor_param: 'after' });
  });

  it('clears the default with an empty object', async () => {
    getApiConnector.mockResolvedValue({ ...baseConnector, pagination_defaults: stored });
    render(wrap(<ApiConnectorSettingsPage />));
    const item = (await screen.findByLabelText('Strategy')).closest('.ant-select') as HTMLElement;
    const clear = item.querySelector('.ant-select-clear') as HTMLElement;
    fireEvent.mouseDown(clear);
    fireEvent.click(clear);
    await waitFor(() => expect(screen.queryByLabelText('Cursor path')).toBeNull());
    expect((await savedInput()).pagination_defaults).toEqual({});
  });

  it('offers no default on a connector the server would ignore it for', async () => {
    getApiConnector.mockResolvedValue({ ...baseConnector, protocol: 'GRAPHQL' });
    render(wrap(<ApiConnectorSettingsPage />));
    await screen.findByLabelText('Review plan');
    expect(screen.queryByText('Default pagination')).toBeNull();
    expect(await savedInput()).not.toHaveProperty('pagination_defaults');
  });

  it('shows which pagination applies to each operation and opens its settings', async () => {
    getApiConnector.mockResolvedValue(baseConnector);
    listApiOperations.mockResolvedValue([
      { operation_id: 'a', verb: 'GET', path: '/a', write: false, pagination: stored, pagination_source: 'OPERATION' },
      { operation_id: 'b', verb: 'GET', path: '/b', write: false, pagination: { strategy: 'LINK_HEADER' }, pagination_source: 'CONNECTOR' },
      { operation_id: 'c', verb: 'POST', path: '/c', write: true, pagination_source: 'NONE' },
    ]);
    render(wrap(<ApiConnectorSettingsPage />, '/api-connectors/conn-1/settings?tab=operations'));
    expect(await screen.findByText('Own setting')).toBeInTheDocument();
    expect(screen.getByText('Connector default')).toBeInTheDocument();
    fireEvent.click(screen.getByLabelText('Configure pagination for a'));
    expect(await screen.findByText('Operation pagination')).toBeInTheDocument();
  });
});
