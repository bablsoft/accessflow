import { afterEach, describe, expect, it, vi, beforeEach } from 'vitest';
import { act, fireEvent, render, screen, waitFor } from '@testing-library/react';
import dayjs, { type Dayjs } from 'dayjs';
import { Link, MemoryRouter } from 'react-router-dom';
import { QueryClient, QueryClientProvider, onlineManager } from '@tanstack/react-query';
import { App } from 'antd';
import type { ReactNode } from 'react';
import type {
  ApiCallTemplate,
  ApiConnector,
  ApiRequest,
  PaginatedResponse,
  StoredApiRequestComposition,
} from '@/types/api';
import { useAuthStore } from '@/store/authStore';
import '@/i18n';
import { networkError, problemError } from '@/mocks/problemError';

const {
  listApiConnectorsMock,
  submitApiRequestMock,
  getApiCallTemplateMock,
  getApiRequestMock,
  getCompositionMock,
} = vi.hoisted(() => ({
  getApiRequestMock: vi.fn(),
  getCompositionMock: vi.fn(),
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

vi.mock('@/api/apiRequests', async () => ({
  apiRequestKeys: (
    await vi.importActual<typeof import('@/api/apiRequests')>('@/api/apiRequests')
  ).apiRequestKeys,
  getApiRequest: getApiRequestMock,
  getApiRequestComposition: getCompositionMock,
  analyzeApiCall: vi.fn(),
  generateApiCall: vi.fn(),
  submitApiRequest: submitApiRequestMock,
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

function wrap(
  node: ReactNode,
  url: string | { pathname: string; state?: unknown } = '/api-editor',
  client = newClient(),
) {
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

  it('keeps why a submission failed on screen until the call changes (#1512)', async () => {
    submitApiRequestMock.mockRejectedValue(problemError('The call names another operation', 422));
    open('/api-editor?template=t-1');
    fireEvent.click(await submitButton());
    expect(await screen.findByTestId('submit-error-notice')).toHaveTextContent(
      'The call names another operation',
    );
    expect(screen.getAllByText('The call names another operation')).toHaveLength(1);
    fireEvent.change(screen.getByLabelText('Path'), { target: { value: '/pets/1' } });
    expect(screen.queryByTestId('submit-error-notice')).not.toBeInTheDocument();
  });

  it('says in a toast that a submission failed when the call was edited meanwhile (#1512)', async () => {
    let fail = (_: Error) => {};
    submitApiRequestMock.mockReturnValue(new Promise((_, reject) => { fail = reject; }));
    open('/api-editor?template=t-1');
    fireEvent.click(await submitButton());
    await waitFor(() => expect(submitApiRequestMock).toHaveBeenCalled());
    fireEvent.change(screen.getByLabelText('Path'), { target: { value: '/pets/1' } });
    await act(async () => fail(problemError('Connector is switched off')));
    expect(await screen.findByText('Connector is switched off')).toBeInTheDocument();
    expect(screen.queryByTestId('submit-error-notice')).not.toBeInTheDocument();
  });

  it('says in a toast that a submission failed after the page was left (#1512)', async () => {
    let fail = (_: Error) => {};
    submitApiRequestMock.mockReturnValue(new Promise((_, reject) => { fail = reject; }));
    const page = (shown: boolean) => wrap(shown ? <ApiEditorPage /> : <p>Elsewhere</p>, '/api-editor?template=t-1', client);
    const client = newClient();
    const view = render(page(true));
    fireEvent.click(await submitButton());
    await waitFor(() => expect(submitApiRequestMock).toHaveBeenCalled());
    view.rerender(page(false));
    await act(async () => fail(problemError('Connector is switched off')));
    expect(await screen.findByText('Connector is switched off')).toBeInTheDocument();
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
    getApiCallTemplateMock.mockRejectedValue(problemError('404'));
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

describe('ApiEditorPage — edit and resubmit (#1458)', () => {
  const original = {
    id: 'r-old',
    connector_id: 'conn-1',
    connector_name: 'Petstore',
    submitted_by: 'u-me',
    status: 'REJECTED',
    verb: 'POST',
    request_path: '/pets',
    decisions: [
      {
        id: 'd-1',
        reviewer_id: 'u-2',
        reviewer: { id: 'u-2', email: 'rev@example.com', display_name: 'Rita' },
        decision: 'REJECTED',
        comment: 'use the staging tenant',
        stage: 1,
        decided_at: '2026-12-01T10:00:00Z',
      },
    ],
  } as unknown as ApiRequest;
  const composition: StoredApiRequestComposition = {
    connector_id: 'conn-1',
    operation_id: 'createPet',
    verb: 'POST',
    request_path: '/pets',
    request_headers: { 'X-Tenant': 'acme' },
    query_params: { dry: '1' },
    body_type: 'RAW',
    request_content_type: 'application/json',
    request_body: '{"name":"Rex"}',
    form_fields: [],
    variable_overrides: { nonce: 'n-1' },
    justification: 'ticket-42',
  };
  const open = (url = '/api-editor?resubmit=r-old', client = newClient()) =>
    render(
      wrap(
        <>
          <ApiEditorPage />
          <Link to="/api-editor">blank</Link>
          <Link to="/api-editor?resubmit=r-old">resubmit</Link>
          <Link to="/api-editor?template=t-1">template</Link>
        </>,
        url,
        client,
      ),
    );
  const path = () => screen.findByLabelText('Path');
  const submitted = async () => {
    fireEvent.click(screen.getByText('Submit for review').closest('button')!);
    await waitFor(() => expect(submitApiRequestMock).toHaveBeenCalled());
    return submitApiRequestMock.mock.calls[0]![0] as Record<string, unknown>;
  };

  beforeEach(() => {
    submitApiRequestMock.mockReset().mockResolvedValue({ id: 'r-new' });
    listApiConnectorsMock.mockReset().mockResolvedValue(pageOf([baseConnector]));
    getApiRequestMock.mockReset().mockResolvedValue(original);
    getCompositionMock.mockReset().mockResolvedValue(composition);
    getApiCallTemplateMock.mockReset();
    useAuthStore.setState({ user: { id: 'u-me', permissions: [] } as never, accessToken: 't' });
  });

  it('fills the stored call in and links the new request to the old one', async () => {
    open('/api-editor?resubmit=r-old&template=t-1');
    expect(await path()).toHaveValue('/pets');
    const banner = screen.getByTestId('resubmission-banner');
    expect(banner).toHaveTextContent('Rejected · Rita');
    expect(banner).toHaveTextContent('use the staging tenant');
    expect(getApiCallTemplateMock).not.toHaveBeenCalled();
    expect(await submitted()).toMatchObject({
      connector_id: 'conn-1',
      operation_id: 'createPet',
      verb: 'POST',
      request_path: '/pets',
      request_headers: { 'X-Tenant': 'acme' },
      query_params: { dry: '1' },
      request_body: '{"name":"Rex"}',
      variable_overrides: { nonce: 'n-1' },
      justification: 'ticket-42',
      resubmission_of: 'r-old',
    });
  });

  it('marks the original as out of date after the submission: it now names its replacement', async () => {
    const client = newClient();
    open(undefined, client);
    await path();
    const isOutOfDate = () =>
      client.getQueryState(['api-requests', 'detail', 'r-old'])?.isInvalidated;
    expect(isOutOfDate()).toBe(false);
    await submitted();
    await waitFor(() => expect(isOutOfDate()).toBe(true));
    expect(getCompositionMock).toHaveBeenCalledOnce();
  });

  describe('when the connection drops and comes back', () => {
    // TanStack Query reads every active query again at that point.
    const reconnect = async (client: QueryClient) => {
      await act(async () => {
        onlineManager.setOnline(false);
        onlineManager.setOnline(true);
      });
      await waitFor(() => expect(client.isFetching()).toBe(0));
    };
    afterEach(() => onlineManager.setOnline(true));

    it('keeps what was typed after a first read that failed', async () => {
      getApiRequestMock.mockRejectedValueOnce(networkError());
      const client = newClient();
      open(undefined, client);
      fireEvent.change(await path(), { target: { value: '/typed' } });
      await reconnect(client);
      expect(await path()).toHaveValue('/typed');
      expect(screen.getByTestId('resubmission-unavailable')).toBeInTheDocument();
      expect(getCompositionMock).not.toHaveBeenCalled();
    });

    it('keeps what was typed when the connector becomes available', async () => {
      getApiRequestMock.mockResolvedValue({ ...original, connector_id: 'conn-9' });
      const client = newClient();
      open(undefined, client);
      fireEvent.change(await path(), { target: { value: '/typed' } });
      listApiConnectorsMock.mockResolvedValue(
        pageOf([baseConnector, { ...baseConnector, id: 'conn-9' }]),
      );
      await reconnect(client);
      expect(listApiConnectorsMock).toHaveBeenCalledTimes(2);
      expect(await path()).toHaveValue('/typed');
      expect(getCompositionMock).not.toHaveBeenCalled();
    });

    it('does not read the stored call again, nor report a failure', async () => {
      const client = newClient();
      open(undefined, client);
      fireEvent.change(await path(), { target: { value: '/typed' } });
      getApiRequestMock.mockRejectedValue(networkError());
      getCompositionMock.mockRejectedValue(networkError());
      await reconnect(client);
      expect(await path()).toHaveValue('/typed');
      expect(getCompositionMock).toHaveBeenCalledOnce();
      expect(screen.queryByTestId('resubmission-unavailable')).toBeNull();
      expect(await submitted()).toMatchObject({ resubmission_of: 'r-old' });
    });
  });

  it('drops the link, and only the link, when the banner is dismissed', async () => {
    open();
    await path();
    fireEvent.click(screen.getByLabelText('Remove the link to the original'));
    expect(screen.queryByTestId('resubmission-banner')).toBeNull();
    const input = await submitted();
    expect(input).toMatchObject({ request_headers: { 'X-Tenant': 'acme' } });
    expect(input).not.toHaveProperty('resubmission_of');
  });

  it('keeps the stored call out of the cache once the editor is open', async () => {
    const client = newClient();
    open(undefined, client);
    await path();
    await waitFor(() =>
      expect(
        client.getQueryCache().find({ queryKey: ['api-requests', 'detail', 'r-old', 'composition'] }),
      ).toBeUndefined(),
    );
  });

  it('fills nothing in, and says why, when the connector is no longer available', async () => {
    getApiRequestMock.mockResolvedValue({ ...original, connector_id: 'conn-9' });
    open();
    expect(await path()).toHaveValue('');
    expect(screen.getByTestId('resubmission-banner')).toHaveTextContent(
      'The original connector, Petstore, is no longer available to you, so nothing was filled in.',
    );
    expect(getCompositionMock).not.toHaveBeenCalled();
  });

  it.each<[string, Partial<ApiRequest>]>([
    ["someone else's request", { submitted_by: 'u-other' }],
    ['a request still in review', { status: 'PENDING_REVIEW' }],
    ['a run of a recurring series', { status: 'FAILED', recurring_parent_id: 'r-series' }],
  ])('neither reads nor fills in the call for %s', async (_name, overrides) => {
    getApiRequestMock.mockResolvedValue({ ...original, ...overrides });
    open();
    expect(await path()).toHaveValue('');
    expect(screen.getByTestId('resubmission-unavailable')).toBeInTheDocument();
    expect(screen.queryByTestId('resubmission-banner')).toBeNull();
    expect(getCompositionMock).not.toHaveBeenCalled();
  });

  it.each([
    ['the request', getApiRequestMock],
    ['its stored call', getCompositionMock],
  ])('opens a blank editor with the reason when %s cannot be read', async (_name, read) => {
    read.mockRejectedValue(problemError('API request not found'));
    open();
    expect(await path()).toHaveValue('');
    expect(screen.getByTestId('resubmission-unavailable')).toHaveTextContent(
      'API request not found',
    );
  });

  it('opens a resubmission or a template again on the way back from the blank editor', async () => {
    getApiCallTemplateMock.mockResolvedValue({
      id: 't-1',
      name: 'Create pet',
      connector_id: 'conn-1',
      verb: 'POST',
      request_path: '/from-template',
    });
    // The app's own default: a copy younger than this is not read again by itself.
    const client = new QueryClient({
      defaultOptions: { queries: { retry: false, staleTime: 30_000 } },
    });
    open('/api-editor?resubmit=r-old', client);
    await path();
    for (const [link, value] of [
      ['blank', ''],
      ['resubmit', '/pets'],
      ['template', '/from-template'],
      ['blank', ''],
      ['template', '/from-template'],
    ] as const) {
      fireEvent.click(screen.getByText(link));
      await waitFor(() => expect(screen.getByLabelText('Path')).toHaveValue(value));
    }
  });
});

describe('ApiEditorPage — a connector picked elsewhere (#1479)', () => {
  const billing: ApiConnector = { ...baseConnector, id: 'conn-2', name: 'Billing' };

  beforeEach(() => {
    navigateMock.mockReset();
    listApiConnectorsMock.mockReset().mockResolvedValue(pageOf([baseConnector, billing]));
  });

  it('starts on it, and takes another one while already open without losing the call', async () => {
    render(
      wrap(
        <>
          <ApiEditorPage />
          <Link to="/api-editor" state={{ connectorId: 'conn-1' }}>other</Link>
        </>,
        { pathname: '/api-editor', state: { connectorId: 'conn-2' } },
      ),
    );
    expect(await screen.findByText('Billing')).toBeInTheDocument();
    fireEvent.change(screen.getByLabelText(/Justification/), { target: { value: 'typed' } });
    fireEvent.click(screen.getByText('other'));
    expect(await screen.findByText('Petstore')).toBeInTheDocument();
    expect(screen.getByLabelText(/Justification/)).toHaveValue('typed');
    expect(screen.queryByText('Billing')).toBeNull();
  });
});
