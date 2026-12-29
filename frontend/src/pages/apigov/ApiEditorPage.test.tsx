import { describe, expect, it, vi, beforeEach } from 'vitest';
import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import dayjs, { type Dayjs } from 'dayjs';
import { MemoryRouter } from 'react-router-dom';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { App } from 'antd';
import type { ReactNode } from 'react';
import type { ApiCallTemplate, ApiConnector, PaginatedResponse } from '@/types/api';
import '@/i18n';

const { listApiConnectorsMock, submitApiRequestMock, getApiCallTemplateMock } = vi.hoisted(() => ({
  listApiConnectorsMock: vi.fn(),
  submitApiRequestMock: vi.fn(),
  getApiCallTemplateMock: vi.fn(),
}));

vi.mock('@/api/apiConnectors', () => ({
  listApiConnectors: listApiConnectorsMock,
  listApiOperations: vi.fn(),
  apiConnectorKeys: {
    list: (filters: unknown) => ['api-connectors', 'list', filters] as const,
    operations: (id: string) => ['api-connectors', 'detail', id, 'operations'] as const,
  },
}));

vi.mock('@/api/apiRequests', () => ({
  analyzeApiCall: vi.fn(),
  generateApiCall: vi.fn(),
  submitApiRequest: submitApiRequestMock,
  apiRequestKeys: { lists: () => ['api-requests', 'list'] as const },
}));

vi.mock('@/api/apiCallTemplates', async () => {
  const actual = await vi.importActual<typeof import('@/api/apiCallTemplates')>('@/api/apiCallTemplates');
  return { ...actual, getApiCallTemplate: getApiCallTemplateMock };
});

vi.mock('@/api/apiConnectorVariables', async () => {
  const actual =
    await vi.importActual<typeof import('@/api/apiConnectorVariables')>('@/api/apiConnectorVariables');
  return { ...actual, listApiConnectorVariableSummaries: vi.fn().mockResolvedValue([]) };
});

vi.mock('@/components/apigov/SaveApiCallTemplateModal', () => ({
  SaveApiCallTemplateModal: ({ open }: { open: boolean }) =>
    open ? <div data-testid="save-modal" /> : null,
}));

vi.mock('@/components/editor/RecurrencePicker', () => ({
  RecurrencePicker: ({
    mode,
    onModeChange,
    onRuleChange,
    onUntilChange,
  }: {
    mode: string;
    onModeChange: (mode: 'interval') => void;
    onRuleChange: (rule: string) => void;
    onUntilChange: (until: Dayjs) => void;
  }) => (
    <div>
      <span data-testid="recurrence-mode">{mode}</span>
      <button type="button" onClick={() => onModeChange('interval')}>repeat</button>
      <button type="button" onClick={() => { onRuleChange('PT1H'); onUntilChange(dayjs('2099-01-01T00:00:00Z')); }}>
        complete rule
      </button>
    </div>
  ),
}));

vi.mock('@/components/apigov/ApiRequestComposer', () => ({
  ApiRequestComposer: () => <div data-testid="composer-stub" />,
}));

const navigateMock = vi.fn();
vi.mock('react-router-dom', async () => {
  const actual = await vi.importActual<typeof import('react-router-dom')>('react-router-dom');
  return { ...actual, useNavigate: () => navigateMock };
});

const ApiEditorPage = (await import('./ApiEditorPage')).default;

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

function pageOf(content: ApiConnector[]): PaginatedResponse<ApiConnector> {
  return {
    content,
    page: 0,
    size: 100,
    total_elements: content.length,
    total_pages: content.length ? 1 : 0,
    last: true,
  };
}

function newClient() {
  return new QueryClient({ defaultOptions: { queries: { retry: false } } });
}

function wrap(node: ReactNode, url = '/api-editor', client = newClient()) {
  return (
    <QueryClientProvider client={client}>
      <MemoryRouter initialEntries={[url]}>
        <App>{node}</App>
      </MemoryRouter>
    </QueryClientProvider>
  );
}

describe('ApiEditorPage — empty-state guard (FE-557)', () => {
  beforeEach(() => {
    listApiConnectorsMock.mockReset();
    navigateMock.mockReset();
  });

  it('renders a loading message while the connectors query is pending', () => {
    // Never-resolving promise keeps the query in the loading state.
    listApiConnectorsMock.mockReturnValue(new Promise<never>(() => {}));

    render(wrap(<ApiEditorPage />));

    expect(screen.getByText('Loading connectors…')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /Submit for review/i })).toBeNull();
  });

  it('shows the empty-state (not the form) when no connectors are accessible', async () => {
    listApiConnectorsMock.mockResolvedValue(pageOf([]));

    render(wrap(<ApiEditorPage />));

    expect(
      await screen.findByText(
        'No API connectors assigned — ask an administrator to grant you access.',
      ),
    ).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /Submit for review/i })).toBeNull();
  });

  it('renders the editor unchanged when at least one connector exists', async () => {
    listApiConnectorsMock.mockResolvedValue(pageOf([baseConnector]));

    render(wrap(<ApiEditorPage />));

    // Editor form renders — Submit button is the canonical signal.
    expect(await screen.findByRole('button', { name: /Submit for review/i })).toBeInTheDocument();
    expect(
      screen.queryByText('No API connectors assigned — ask an administrator to grant you access.'),
    ).toBeNull();
  });
});

describe('ApiEditorPage — templates and recurrence (#981)', () => {
  const template: ApiCallTemplate = {
    id: 't-1',
    organization_id: 'o-1',
    owner_id: 'u-1',
    connector_id: 'conn-1',
    name: 'Create pet',
    tags: [],
    visibility: 'PRIVATE',
    operation_id: 'createPet',
    verb: 'POST',
    request_path: '/pets',
    request_headers: { 'X-Tenant': 'acme' },
    body_type: 'RAW',
    request_body: '{"name":"Rex"}',
    version_number: 1,
    editable: true,
    created_at: '2026-12-01T10:00:00Z',
    updated_at: '2026-12-01T10:00:00Z',
  };
  const open = (url?: string) => render(wrap(<ApiEditorPage />, url));
  const submitButton = async () => (await screen.findByText('Submit for review')).closest('button')!;

  beforeEach(() => {
    navigateMock.mockReset();
    submitApiRequestMock.mockReset().mockResolvedValue({ id: 'r-1' });
    getApiCallTemplateMock.mockReset().mockResolvedValue(template);
    listApiConnectorsMock.mockReset().mockResolvedValue(pageOf([baseConnector]));
  });

  it('prefills the editor from ?template= and submits that call', async () => {
    open('/api-editor?template=t-1');
    expect(await screen.findByText('Loaded from template “Create pet”')).toBeInTheDocument();
    expect(screen.getByLabelText('Path')).toHaveValue('/pets');
    fireEvent.click(await submitButton());
    await waitFor(() => expect(submitApiRequestMock).toHaveBeenCalled());
    expect(submitApiRequestMock.mock.calls[0]![0]).toMatchObject({
      connector_id: 'conn-1',
      operation_id: 'createPet',
      verb: 'POST',
      request_path: '/pets',
      request_headers: { 'X-Tenant': 'acme' },
      request_body: '{"name":"Rex"}',
      recurrence_rule: null,
      recurrence_until: null,
    });
  });

  it('marks the API request lists stale once the call is submitted (#1457)', async () => {
    const client = newClient();
    const invalidate = vi.spyOn(client, 'invalidateQueries');
    render(wrap(<ApiEditorPage />, '/api-editor?template=t-1', client));
    await screen.findByText('Loaded from template “Create pet”');
    fireEvent.click(await submitButton());
    await waitFor(() => expect(navigateMock).toHaveBeenCalledWith('/api-requests/r-1'));
    expect(invalidate).toHaveBeenCalledWith({ queryKey: ['api-requests', 'list'] });
  });

  it('leaves the connector open when the reader cannot use the pinned one', async () => {
    getApiCallTemplateMock.mockResolvedValue({ ...template, connector_id: 'conn-9' });
    open('/api-editor?template=t-1');
    expect(
      await screen.findByText(/belongs to a connector you do not have access to/),
    ).toBeInTheDocument();
    expect(screen.getByLabelText('Path')).toHaveValue('/pets');
    expect(await submitButton()).toBeDisabled();
  });

  it('opens a blank editor with an alert when the template cannot be loaded', async () => {
    getApiCallTemplateMock.mockRejectedValue(new Error('404'));
    open('/api-editor?template=t-1');
    expect(await screen.findByText(/The template could not be loaded/)).toBeInTheDocument();
    expect(screen.getByLabelText('Path')).toHaveValue('');
  });

  it('offers Save as template only once there is a call', async () => {
    open();
    const save = (await screen.findByText('Save as template')).closest('button')!;
    expect(save).toBeDisabled();
    fireEvent.change(screen.getByLabelText('Path'), { target: { value: '/pets' } });
    expect(save).toBeEnabled();
    fireEvent.click(save);
    expect(screen.getByTestId('save-modal')).toBeInTheDocument();
  });

  it('blocks an incomplete recurrence and submits a complete one', async () => {
    open('/api-editor?template=t-1');
    const submit = await submitButton();
    fireEvent.click(screen.getByText('repeat'));
    expect(submit).toBeDisabled();
    expect(screen.getByText('Recurrence replaces one-time scheduling.')).toBeInTheDocument();
    fireEvent.click(screen.getByText('complete rule'));
    expect(submit).toBeEnabled();
    fireEvent.click(submit);
    await waitFor(() => expect(submitApiRequestMock).toHaveBeenCalled());
    expect(submitApiRequestMock.mock.calls[0]![0]).toMatchObject({
      scheduled_for: null,
      recurrence_rule: 'PT1H',
      recurrence_until: '2099-01-01T00:00:00.000Z',
    });
  });

  it('lets a schedule and a recurrence replace each other', async () => {
    open('/api-editor?template=t-1');
    const submit = await submitButton();
    const schedule = screen.getByLabelText(/Schedule for/);
    const pickSchedule = () => {
      fireEvent.mouseDown(schedule);
      fireEvent.click(schedule);
      fireEvent.change(schedule, { target: { value: '2099-01-01 10:00' } });
      fireEvent.keyDown(schedule, { key: 'Enter', code: 'Enter' });
    };

    pickSchedule();
    expect(schedule).toHaveValue('2099-01-01 10:00');
    fireEvent.click(screen.getByText('repeat'));
    expect(schedule).toHaveValue('');

    fireEvent.click(screen.getByText('complete rule'));
    pickSchedule();
    expect(screen.getByTestId('recurrence-mode')).toHaveTextContent('none');
    fireEvent.click(submit);
    await waitFor(() => expect(submitApiRequestMock).toHaveBeenCalled());
    const input = submitApiRequestMock.mock.calls[0]![0] as Record<string, unknown>;
    expect(input.scheduled_for).not.toBeNull();
    expect(input).toMatchObject({ recurrence_rule: null, recurrence_until: null });
  });

  it('links to the template library', async () => {
    open();
    fireEvent.click(await screen.findByText('Call templates'));
    expect(navigateMock).toHaveBeenCalledWith('/api-call-templates');
  });
});
