import { describe, expect, it, vi, beforeEach } from 'vitest';
import { act, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { App } from 'antd';
import { AxiosError, type AxiosResponse } from 'axios';
import { useState, type ReactNode } from 'react';
import type { ApiConnector } from '@/types/api';
import { newComposition } from '@/utils/apiRequestComposition';
import '@/i18n';

const { listApiOperationsMock, analyzeApiCallMock, generateApiCallMock } = vi.hoisted(() => ({
  listApiOperationsMock: vi.fn(),
  analyzeApiCallMock: vi.fn(),
  generateApiCallMock: vi.fn(),
}));

vi.mock('@/api/apiConnectors', () => ({
  listApiOperations: listApiOperationsMock,
  apiConnectorKeys: {
    operations: (id: string) => ['api-connectors', 'detail', id, 'operations'] as const,
  },
}));

vi.mock('@/api/apiRequests', () => ({
  analyzeApiCall: analyzeApiCallMock,
  generateApiCall: generateApiCallMock,
}));

vi.mock('@/components/apigov/ApiRequestComposer', () => ({
  ApiRequestComposer: () => <div data-testid="composer-stub" />,
}));

const { ApiAuthoringPanel } = await import('./ApiAuthoringPanel');
const { useApiAuthoring } = await import('./useApiAuthoring');
type ApiAuthoringValue = import('./useApiAuthoring').ApiAuthoringValue;

const baseConnector = {
  id: 'c-1',
  name: 'CRM',
  schema_present: true,
  text_to_api_enabled: true,
  ai_analysis_enabled: true,
  ai_config_id: 'aic-1',
  default_headers: {},
} as unknown as ApiConnector;

function Harness({ connector }: { connector: ApiConnector | null }) {
  const [value, setValue] = useState<ApiAuthoringValue>({
    operationId: null,
    verb: 'GET',
    requestPath: '',
    composition: newComposition(),
  });
  const authoring = useApiAuthoring({ connector, value, onChange: setValue });
  return (
    <>
      <button onClick={authoring.analyze} disabled={!authoring.canAnalyze}>
        host-analyze
      </button>
      <div data-testid="verb-path">{`${value.verb} ${value.requestPath}`}</div>
      <div data-testid="raw-body">{value.composition.rawBody}</div>
      <ApiAuthoringPanel
        authoring={authoring}
        connector={connector}
        value={value}
        onChange={setValue}
      />
    </>
  );
}

function problem(status: number, error: string, detail: string): AxiosError {
  const response = {
    data: { status, error, detail },
    status,
    statusText: '',
    headers: {},
    config: {} as never,
  } as AxiosResponse;
  return new AxiosError('Request failed', undefined, undefined, undefined, response);
}

function wrap(node: ReactNode) {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  return (
    <QueryClientProvider client={client}>
      <App>{node}</App>
    </QueryClientProvider>
  );
}

describe('ApiAuthoringPanel', () => {
  beforeEach(() => {
    listApiOperationsMock.mockReset();
    analyzeApiCallMock.mockReset();
    generateApiCallMock.mockReset();
  });

  it('hides the operation picker and text-to-API card for schema-less connectors', () => {
    const schemaless = {
      ...baseConnector,
      schema_present: false,
      text_to_api_enabled: false,
    } as ApiConnector;
    render(wrap(<Harness connector={schemaless} />));

    expect(screen.queryByText('Operation')).toBeNull();
    expect(screen.queryByText('Text-to-API')).toBeNull();
    expect(listApiOperationsMock).not.toHaveBeenCalled();
    expect(screen.getByTestId('composer-stub')).toBeInTheDocument();
  });

  it.each([
    ['AI analysis is off', { ai_analysis_enabled: false }],
    ['no AI configuration is bound', { ai_config_id: undefined }],
  ])('explains the missing risk preview when %s (#580)', (_name, overrides) => {
    listApiOperationsMock.mockResolvedValue([]);
    render(wrap(<Harness connector={{ ...baseConnector, ...overrides } as ApiConnector} />));

    expect(screen.getByRole('button', { name: 'host-analyze' })).toBeDisabled();
    expect(screen.getByText(/AI is not set up for this connector/)).toBeInTheDocument();
  });

  it('hides text-to-API when no AI configuration is bound (#580)', () => {
    listApiOperationsMock.mockResolvedValue([]);
    const { rerender } = render(wrap(<Harness connector={baseConnector} />));
    expect(screen.getByText('Describe the call in plain English')).toBeInTheDocument();

    rerender(
      wrap(<Harness connector={{ ...baseConnector, ai_config_id: undefined } as unknown as ApiConnector} />),
    );
    expect(screen.queryByText('Describe the call in plain English')).toBeNull();
  });

  it('drops the risk preview of another connector (#580)', async () => {
    listApiOperationsMock.mockResolvedValue([]);
    analyzeApiCallMock.mockResolvedValue({ risk_score: 90, risk_level: 'HIGH', summary: 'Of CRM', issues: [] });
    const ui = (connector: ApiConnector) => (
      <QueryClientProvider client={client}>
        <App>
          <Harness connector={connector} />
        </App>
      </QueryClientProvider>
    );
    const client = new QueryClient();
    const { rerender } = render(ui(baseConnector));
    fireEvent.click(screen.getByRole('button', { name: 'host-analyze' }));
    expect(await screen.findByText('Of CRM')).toBeInTheDocument();

    rerender(ui({ ...baseConnector, id: 'c-2', ai_config_id: undefined } as unknown as ApiConnector));

    expect(screen.queryByText('Of CRM')).toBeNull();
    expect(screen.getByText(/AI is not set up for this connector/)).toBeInTheDocument();
  });

  it('asks for a connector before it talks about AI', () => {
    render(wrap(<Harness connector={null} />));

    expect(screen.queryByText(/AI is not set up/)).toBeNull();
  });

  it('auto-fills verb and path when an operation is picked', async () => {
    listApiOperationsMock.mockResolvedValue([
      { operation_id: 'createTicket', verb: 'POST', path: '/v1/tickets', write: true },
      { operation_id: 'listTickets', verb: 'GET', path: '/v1/tickets', write: false },
    ]);
    render(wrap(<Harness connector={baseConnector} />));

    const picker = await screen.findByRole('combobox');
    fireEvent.mouseDown(picker);
    await waitFor(() => {
      expect(
        [...document.querySelectorAll('.ant-select-item-option-content')].some((o) =>
          o.textContent?.includes('POST /v1/tickets'),
        ),
      ).toBe(true);
    });
    const option = [...document.querySelectorAll('.ant-select-item-option-content')].find((o) =>
      o.textContent?.includes('POST /v1/tickets'),
    );
    fireEvent.click(option!);

    await waitFor(() => {
      expect(screen.getByTestId('verb-path')).toHaveTextContent('POST /v1/tickets');
    });
  });

  it('points a GraphQL operation at the base URL, where every operation is served', async () => {
    listApiOperationsMock.mockResolvedValue([
      { operation_id: 'users', verb: 'query', path: 'users', write: false },
    ]);
    const graphQl = {
      ...baseConnector,
      protocol: 'GRAPHQL',
      base_url: 'https://api.example.com/graphql',
    } as unknown as ApiConnector;
    render(wrap(<Harness connector={graphQl} />));

    fireEvent.mouseDown(await screen.findByRole('combobox'));
    await waitFor(() => {
      expect(document.querySelector('.ant-select-item-option-content')).not.toBeNull();
    });
    fireEvent.click(document.querySelector('.ant-select-item-option-content')!);

    await waitFor(() => {
      expect(screen.getByTestId('verb-path')).toHaveTextContent(
        'query https://api.example.com/graphql',
      );
    });
  });

  it('renders the AI risk preview after analyze', async () => {
    listApiOperationsMock.mockResolvedValue([]);
    analyzeApiCallMock.mockResolvedValue({
      risk_score: 61,
      risk_level: 'HIGH',
      summary: 'Writes CRM data.',
      issues: ['Bulk write'],
    });
    render(wrap(<Harness connector={baseConnector} />));

    await act(async () => {
      fireEvent.click(screen.getByRole('button', { name: 'host-analyze' }));
    });

    await waitFor(() => {
      expect(screen.getByText('Writes CRM data.')).toBeInTheDocument();
    });
    expect(screen.getByText('Bulk write')).toBeInTheDocument();
    expect(analyzeApiCallMock).toHaveBeenCalledWith(
      expect.objectContaining({ connector_id: 'c-1', verb: 'GET' }),
    );
  });

  it('generates a draft body via text-to-API and patches the composition', async () => {
    listApiOperationsMock.mockResolvedValue([]);
    generateApiCallMock.mockResolvedValue({ draft: '{"subject":"Hi"}' });
    render(wrap(<Harness connector={baseConnector} />));

    const prompt = await screen.findByPlaceholderText(/text-to-API is enabled/i);
    fireEvent.change(prompt, { target: { value: 'create a ticket' } });
    await act(async () => {
      fireEvent.click(screen.getByRole('button', { name: /Generate/i }));
    });

    await waitFor(() => {
      expect(screen.getByTestId('raw-body')).toHaveTextContent('{"subject":"Hi"}');
    });
    expect(generateApiCallMock).toHaveBeenCalledWith({
      connector_id: 'c-1',
      prompt: 'create a ticket',
    });
  });

  // #1313: the AI preview / text-to-API failures are mapped server-side; the toast shows that detail.
  it('shows the server detail when the AI rate limit answers 429', async () => {
    listApiOperationsMock.mockResolvedValue([]);
    analyzeApiCallMock.mockRejectedValue(
      problem(429, 'AI_RATE_LIMIT_EXCEEDED', 'Too many AI analysis requests for your organization'),
    );
    render(wrap(<Harness connector={baseConnector} />));

    await act(async () => {
      fireEvent.click(screen.getByRole('button', { name: 'host-analyze' }));
    });

    expect(
      await screen.findByText('Too many AI analysis requests for your organization'),
    ).toBeInTheDocument();
  });

  it('shows the server detail when the AI provider answers 503', async () => {
    listApiOperationsMock.mockResolvedValue([]);
    generateApiCallMock.mockRejectedValue(
      problem(503, 'AI_PROVIDER_UNAVAILABLE', 'AI provider is currently unavailable'),
    );
    render(wrap(<Harness connector={baseConnector} />));

    const prompt = await screen.findByPlaceholderText(/text-to-API is enabled/i);
    fireEvent.change(prompt, { target: { value: 'create a ticket' } });
    await act(async () => {
      fireEvent.click(screen.getByRole('button', { name: /Generate/i }));
    });

    expect(await screen.findByText('AI provider is currently unavailable')).toBeInTheDocument();
  });
});
