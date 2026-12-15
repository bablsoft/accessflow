import { describe, expect, it, vi, beforeEach } from 'vitest';
import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { App as AntdApp } from 'antd';
import { MemoryRouter } from 'react-router-dom';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import type { ReactNode } from 'react';
import '@/i18n';

const listApiConnectors = vi.fn();
const createApiConnector = vi.fn();
const listReviewPlans = vi.fn();

vi.mock('@/api/apiConnectors', () => ({
  listApiConnectors: (...args: unknown[]) => listApiConnectors(...args),
  createApiConnector: (...args: unknown[]) => createApiConnector(...args),
  deleteApiConnector: vi.fn(),
  testApiConnector: vi.fn(),
  apiConnectorKeys: {
    all: ['api-connectors'] as const,
    lists: () => ['api-connectors', 'list'] as const,
    list: (filters: unknown) => ['api-connectors', 'list', filters] as const,
    detail: (id: string) => ['api-connectors', 'detail', id] as const,
  },
}));

vi.mock('@/api/admin', () => ({
  listAiConfigs: () => Promise.resolve([]),
  aiConfigKeys: { all: ['aiConfig'] as const, lists: () => ['aiConfig', 'list'] as const },
  setupProgressKeys: {
    all: ['setupProgress'] as const,
    current: () => ['setupProgress', 'current'] as const,
  },
}));

vi.mock('@/api/reviewPlans', () => ({
  listReviewPlans: (...args: unknown[]) => listReviewPlans(...args),
  reviewPlanKeys: { all: ['reviewPlans'] as const, lists: () => ['reviewPlans', 'list'] as const },
}));

vi.mock('@/hooks/useApiConnectorSecretProviders', () => ({
  useApiConnectorSecretProviders: () => [],
}));

const ApiConnectorsListPage = (await import('./ApiConnectorsListPage')).default;

function wrap(node: ReactNode) {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  return (
    <QueryClientProvider client={client}>
      <MemoryRouter>
        <AntdApp>{node}</AntdApp>
      </MemoryRouter>
    </QueryClientProvider>
  );
}

describe('ApiConnectorsListPage — create modal review plan (AF-579)', () => {
  beforeEach(() => {
    listApiConnectors.mockReset();
    createApiConnector.mockReset();
    listReviewPlans.mockReset();
    listApiConnectors.mockResolvedValue({
      content: [],
      page: 0,
      size: 100,
      total_elements: 0,
      total_pages: 0,
    });
    listReviewPlans.mockResolvedValue([{ id: 'plan-1', name: 'Two approvals' }]);
  });

  it('offers a review plan selector in the create modal', async () => {
    render(wrap(<ApiConnectorsListPage />));

    fireEvent.click(screen.getByRole('button', { name: /New connector/i }));

    expect(await screen.findByLabelText('Review plan')).toBeInTheDocument();
    expect(
      screen.getByText('Without a plan, requests routed to review need a single approval'),
    ).toBeInTheDocument();
  });

  it('submits the selected review plan in the create payload', async () => {
    createApiConnector.mockResolvedValue({ id: 'conn-1' });

    render(wrap(<ApiConnectorsListPage />));
    fireEvent.click(screen.getByRole('button', { name: /New connector/i }));

    fireEvent.change(await screen.findByLabelText('Name'), { target: { value: 'Petstore' } });
    fireEvent.change(screen.getByLabelText('Base URL'), {
      target: { value: 'https://petstore.example.com' },
    });

    // AI analysis defaults to on, which makes the AI config select required —
    // switch it off so the submit passes validation without an AI config.
    fireEvent.click(screen.getByRole('switch', { name: 'AI analysis' }));

    fireEvent.mouseDown(screen.getByLabelText('Review plan'));
    fireEvent.click(await screen.findByTitle('Two approvals'));

    fireEvent.click(screen.getByRole('button', { name: 'Save' }));

    // TanStack Query invokes mutationFn with (variables, context) — match both.
    await waitFor(() =>
      expect(createApiConnector).toHaveBeenCalledWith(
        expect.objectContaining({
          name: 'Petstore',
          base_url: 'https://petstore.example.com',
          review_plan_id: 'plan-1',
        }),
        expect.anything(),
      ),
    );
  });
});

describe('ApiConnectorsListPage — health column (#896)', () => {
  const row = {
    id: 'conn-1',
    name: 'Petstore',
    protocol: 'REST',
    base_url: 'https://petstore.example.com',
    auth_method: 'NONE',
    schema_present: true,
    active: true,
    created_at: '2026-05-01T00:00:00Z',
  };

  beforeEach(() => {
    listApiConnectors.mockReset();
    listReviewPlans.mockReset();
    listReviewPlans.mockResolvedValue([]);
  });

  function page(content: unknown[]) {
    return { content, page: 0, size: 100, total_elements: content.length, total_pages: 1 };
  }

  it('renders the probe status of a monitored connector', async () => {
    listApiConnectors.mockResolvedValue(
      page([{ ...row, health_check_interval_minutes: 5, last_probe_status: 'UNHEALTHY' }]),
    );
    render(wrap(<ApiConnectorsListPage />));

    expect(await screen.findByText('Unhealthy')).toBeInTheDocument();
    expect(screen.getByRole('columnheader', { name: 'Health' })).toBeInTheDocument();
  });

  it('renders a dash for an unmonitored or not-yet-probed connector', async () => {
    listApiConnectors.mockResolvedValue(
      page([
        { ...row, id: 'a', name: 'Unmonitored', last_probe_status: 'UNKNOWN' },
        {
          ...row,
          id: 'b',
          name: 'Pending',
          health_check_interval_minutes: 5,
          last_probe_status: 'UNKNOWN',
        },
      ]),
    );
    render(wrap(<ApiConnectorsListPage />));

    await screen.findByText('Unmonitored');
    expect(screen.queryByText('Unknown')).not.toBeInTheDocument();
    expect(screen.queryByText('Healthy')).not.toBeInTheDocument();
  });

  it('renders the limits badge for a limited connector and a dash otherwise (#974)', async () => {
    listApiConnectors.mockResolvedValue(
      page([
        { ...row, id: 'a', name: 'Limited', calls_per_minute: 60, calls_per_day: 1000 },
        { ...row, id: 'b', name: 'Budgeted', monthly_budget_micros: 5_000_000 },
        { ...row, id: 'c', name: 'Open' },
      ]),
    );
    render(wrap(<ApiConnectorsListPage />));

    expect(await screen.findByText('60 / min · 1000 / day')).toBeInTheDocument();
    expect(screen.getByText('No rate limit')).toBeInTheDocument();
    expect(screen.getAllByTestId('connector-limits-badge')).toHaveLength(2);
    expect(screen.getByRole('columnheader', { name: 'Limits' })).toBeInTheDocument();
  });
});

describe('ApiConnectorsListPage — credentials (#1020)', () => {
  beforeEach(() => {
    listApiConnectors.mockReset();
    createApiConnector.mockReset();
    listReviewPlans.mockReset();
    listReviewPlans.mockResolvedValue([]);
  });

  function page(content: unknown[]) {
    return { content, page: 0, size: 100, total_elements: content.length, total_pages: 1 };
  }

  async function openCreate(method: string) {
    render(wrap(<ApiConnectorsListPage />));
    fireEvent.click(screen.getByRole('button', { name: /New connector/i }));
    fireEvent.change(await screen.findByLabelText('Name'), { target: { value: 'Petstore' } });
    fireEvent.change(screen.getByLabelText('Base URL'), {
      target: { value: 'https://petstore.example.com' },
    });
    fireEvent.click(screen.getByRole('switch', { name: 'AI analysis' }));
    fireEvent.mouseDown(screen.getByLabelText('Auth method'));
    fireEvent.click(await screen.findByTitle(method));
  }

  it('creates an API key connector with its credential map', async () => {
    listApiConnectors.mockResolvedValue(page([]));
    createApiConnector.mockResolvedValue({ id: 'conn-1' });
    await openCreate('API Key');

    fireEvent.change(await screen.findByLabelText('Header name'), { target: { value: 'X-Key' } });
    fireEvent.change(screen.getByLabelText('API key'), { target: { value: 'secret-1' } });
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));

    await waitFor(() =>
      expect(createApiConnector).toHaveBeenCalledWith(
        expect.objectContaining({
          auth_method: 'API_KEY',
          credentials: { 'header-name': 'X-Key', 'api-key': 'secret-1' },
        }),
        expect.anything(),
      ),
    );
    const payload = createApiConnector.mock.calls[0]?.[0] as Record<string, unknown>;
    expect(payload).not.toHaveProperty('mtls_client_cert_pem');
  });

  it('refuses a secret reference when no secret store is enabled', async () => {
    listApiConnectors.mockResolvedValue(page([]));
    await openCreate('Bearer Token');

    fireEvent.change(await screen.findByLabelText('Bearer token', { selector: 'input' }), {
      target: { value: 'vault:secret/app#token' },
    });
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));

    expect(
      await screen.findByText('The vault secret store is not enabled in this deployment.'),
    ).toBeInTheDocument();
    expect(createApiConnector).not.toHaveBeenCalled();
  });

  it('creates an mTLS connector with the certificate and key', async () => {
    listApiConnectors.mockResolvedValue(page([]));
    createApiConnector.mockResolvedValue({ id: 'conn-1' });
    await openCreate('mTLS');

    const cert = '-----BEGIN CERTIFICATE-----\nA\n-----END CERTIFICATE-----';
    const key = '-----BEGIN PRIVATE KEY-----\nB\n-----END PRIVATE KEY-----';
    fireEvent.change(await screen.findByLabelText('Client certificate (PEM)'), {
      target: { value: cert },
    });
    fireEvent.change(screen.getByLabelText('Private key (PEM)'), { target: { value: key } });
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));

    await waitFor(() =>
      expect(createApiConnector).toHaveBeenCalledWith(
        expect.objectContaining({
          auth_method: 'MTLS',
          mtls_client_cert_pem: cert,
          mtls_client_key: key,
        }),
        expect.anything(),
      ),
    );
  });

  it('flags stale credentials in the auth column only for stale rows', async () => {
    const base = {
      protocol: 'REST',
      base_url: 'https://x.example.com',
      auth_method: 'API_KEY',
      schema_present: false,
      active: true,
      created_at: '2026-05-01T00:00:00Z',
    };
    listApiConnectors.mockResolvedValue(
      page([
        {
          ...base,
          id: 'a',
          name: 'Old',
          credentials_stale: true,
          credentials_rotated_at: '2026-01-01T00:00:00Z',
        },
        { ...base, id: 'b', name: 'Fresh', credentials_stale: false },
      ]),
    );
    render(wrap(<ApiConnectorsListPage />));
    await screen.findByText('Fresh');
    expect(screen.getAllByText('Stale')).toHaveLength(1);
  });
});
