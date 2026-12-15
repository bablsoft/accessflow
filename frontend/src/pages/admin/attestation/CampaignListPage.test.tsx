import { describe, expect, it, vi, beforeEach } from 'vitest';
import { render, screen, waitFor, fireEvent, within } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { App } from 'antd';
import type { ReactNode } from 'react';
import '@/i18n';
import dayjs from 'dayjs';
import type {
  AttestationCampaign,
  AttestationCampaignPage,
  DatasourcePage,
} from '@/types/api';

const { listCampaignsMock, createCampaignMock, listDatasourcesMock, listApiConnectorsMock } =
  vi.hoisted(() => ({
    listCampaignsMock: vi.fn(),
    createCampaignMock: vi.fn(),
    listDatasourcesMock: vi.fn(),
    listApiConnectorsMock: vi.fn(),
  }));

vi.mock('@/api/apiConnectors', async () => {
  const actual = await vi.importActual<typeof import('@/api/apiConnectors')>('@/api/apiConnectors');
  return {
    ...actual,
    listApiConnectors: listApiConnectorsMock,
  };
});

vi.mock('@/api/attestation', async () => {
  const actual = await vi.importActual<typeof import('@/api/attestation')>('@/api/attestation');
  return {
    ...actual,
    listCampaigns: listCampaignsMock,
    createCampaign: createCampaignMock,
  };
});

vi.mock('@/api/datasources', async () => {
  const actual = await vi.importActual<typeof import('@/api/datasources')>('@/api/datasources');
  return {
    ...actual,
    listDatasources: listDatasourcesMock,
  };
});

const { default: CampaignListPage, toCreateCampaignRequest } = await import('./CampaignListPage');

function campaign(overrides: Partial<AttestationCampaign> = {}): AttestationCampaign {
  return {
    id: 'camp-1',
    name: 'Q3 Access Review',
    description: 'Quarterly recertification',
    scope: 'ORGANIZATION',
    datasource_id: null,
    datasource_name: null,
    status: 'SCHEDULED',
    pending_default: 'KEEP',
    scheduled_open_at: '2026-07-01T00:00:00Z',
    due_at: '2026-07-15T00:00:00Z',
    opened_at: null,
    closed_at: null,
    total_items: 12,
    pending_items: 12,
    certified_items: 0,
    revoked_items: 0,
    created_by: 'admin-1',
    created_at: '2026-06-20T00:00:00Z',
    ...overrides,
  };
}

function pageOf(content: AttestationCampaign[]): AttestationCampaignPage {
  return {
    content,
    page: 0,
    size: 20,
    total_elements: content.length,
    total_pages: content.length === 0 ? 0 : 1,
  };
}

function datasourcesPage(): DatasourcePage {
  return {
    content: [
      {
        id: 'ds-1',
        name: 'Prod Postgres',
        db_type: 'POSTGRESQL',
        host: 'db',
        port: 5432,
        database_name: 'app',
        username: 'app',
        ssl_mode: 'DISABLE',
        active: true,
        ai_analysis_enabled: false,
        ai_config_id: null,
        text_to_sql_enabled: false,
        custom_driver_id: null,
        jdbc_url_override: null,
        review_plan_id: null,
        created_at: '2026-06-01T00:00:00Z',
        updated_at: '2026-06-01T00:00:00Z',
      } as unknown as DatasourcePage['content'][number],
    ],
    page: 0,
    size: 100,
    total_elements: 1,
    total_pages: 1,
    last: true,
  };
}

function wrap(node: ReactNode) {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  return (
    <QueryClientProvider client={client}>
      <MemoryRouter>
        <App>{node}</App>
      </MemoryRouter>
    </QueryClientProvider>
  );
}

describe('CampaignListPage', () => {
  beforeEach(() => {
    listCampaignsMock.mockReset();
    createCampaignMock.mockReset();
    listDatasourcesMock.mockReset();
    listDatasourcesMock.mockResolvedValue(datasourcesPage());
    listApiConnectorsMock.mockReset();
    listApiConnectorsMock.mockResolvedValue({
      content: [{ id: 'conn-1', name: 'Billing API' }],
      page: 0,
      size: 100,
      total_elements: 1,
      total_pages: 1,
    });
  });

  it('renders the page title and a campaign row', async () => {
    listCampaignsMock.mockResolvedValue(pageOf([campaign()]));

    render(wrap(<CampaignListPage />));

    expect(screen.getByText('Attestation campaigns')).toBeInTheDocument();
    await waitFor(() => {
      expect(screen.getByText('Q3 Access Review')).toBeInTheDocument();
    });
  });

  it('shows an empty state when there are no campaigns', async () => {
    listCampaignsMock.mockResolvedValue(pageOf([]));

    render(wrap(<CampaignListPage />));

    await waitFor(() => {
      expect(screen.getByText('No attestation campaigns')).toBeInTheDocument();
    });
  });

  it('shows a validation error when the name is blank on submit', async () => {
    listCampaignsMock.mockResolvedValue(pageOf([]));

    render(wrap(<CampaignListPage />));

    await waitFor(() => expect(listCampaignsMock).toHaveBeenCalled());

    fireEvent.click(screen.getByRole('button', { name: /Create campaign/i }));

    const dialog = await screen.findByRole('dialog');
    // Submit with the name left blank.
    fireEvent.click(within(dialog).getByRole('button', { name: /Create campaign/i }));

    await waitFor(() => {
      expect(screen.getByText('Name is required')).toBeInTheDocument();
    });
    expect(createCampaignMock).not.toHaveBeenCalled();
  });

  it('requires a datasource when the scope is DATASOURCE', async () => {
    listCampaignsMock.mockResolvedValue(pageOf([]));

    render(wrap(<CampaignListPage />));

    await waitFor(() => expect(listCampaignsMock).toHaveBeenCalled());

    fireEvent.click(screen.getByRole('button', { name: /Create campaign/i }));
    const dialog = await screen.findByRole('dialog');

    // Fill a valid name so only the datasource rule blocks submission.
    fireEvent.change(within(dialog).getByLabelText('Name'), {
      target: { value: 'Datasource campaign' },
    });

    // Switch scope to Datasource — the datasource field appears.
    const scopeSelect = within(dialog).getByLabelText('Scope');
    fireEvent.mouseDown(scopeSelect);
    await waitFor(() => {
      const opts = document.querySelectorAll('.ant-select-item-option-content');
      expect([...opts].some((o) => o.textContent === 'Datasource')).toBe(true);
    });
    const datasourceOption = [...document.querySelectorAll('.ant-select-item-option-content')].find(
      (o) => o.textContent === 'Datasource',
    );
    fireEvent.click(datasourceOption!);

    // The datasource Form.Item appears only after the scope switches.
    await screen.findByLabelText('Datasource');

    fireEvent.click(within(dialog).getByRole('button', { name: /Create campaign/i }));

    await waitFor(() => {
      expect(
        screen.getByText('A datasource is required for datasource-scoped campaigns'),
      ).toBeInTheDocument();
    });
    expect(createCampaignMock).not.toHaveBeenCalled();
  });

  it('shows the connector name on a connector campaign row', async () => {
    listCampaignsMock.mockResolvedValue(
      pageOf([
        campaign({ scope: 'CONNECTOR', connector_id: 'conn-1', connector_name: 'Billing API' }),
      ]),
    );

    render(wrap(<CampaignListPage />));

    expect(await screen.findByText('Billing API')).toBeInTheDocument();
    expect(screen.getByText('API connector')).toBeInTheDocument();
  });

  it('requires a connector when the scope is CONNECTOR and lists the connectors', async () => {
    listCampaignsMock.mockResolvedValue(pageOf([]));

    render(wrap(<CampaignListPage />));

    await waitFor(() => expect(listCampaignsMock).toHaveBeenCalled());

    fireEvent.click(screen.getByRole('button', { name: /Create campaign/i }));
    const dialog = await screen.findByRole('dialog');
    fireEvent.change(within(dialog).getByLabelText('Name'), {
      target: { value: 'Connector campaign' },
    });

    fireEvent.mouseDown(within(dialog).getByLabelText('Scope'));
    await waitFor(() => {
      const opts = document.querySelectorAll('.ant-select-item-option-content');
      expect([...opts].some((o) => o.textContent === 'API connector')).toBe(true);
    });
    const connectorScope = [...document.querySelectorAll('.ant-select-item-option-content')].find(
      (o) => o.textContent === 'API connector',
    );
    fireEvent.click(connectorScope!);

    await screen.findByText('Select an API connector');
    await waitFor(() => expect(listApiConnectorsMock).toHaveBeenCalledWith({ size: 100 }));

    fireEvent.click(within(dialog).getByRole('button', { name: /Create campaign/i }));

    await waitFor(() => {
      expect(
        screen.getByText('An API connector is required for connector-scoped campaigns'),
      ).toBeInTheDocument();
    });
    expect(createCampaignMock).not.toHaveBeenCalled();

  });

  it('does not load connectors while the scope is not CONNECTOR', async () => {
    listCampaignsMock.mockResolvedValue(pageOf([]));

    render(wrap(<CampaignListPage />));

    await waitFor(() => expect(listCampaignsMock).toHaveBeenCalled());
    fireEvent.click(screen.getByRole('button', { name: /Create campaign/i }));
    await screen.findByRole('dialog');

    expect(listApiConnectorsMock).not.toHaveBeenCalled();
  });
});

describe('toCreateCampaignRequest', () => {
  const base = {
    name: '  API review  ',
    description: '   ',
    pending_default: 'KEEP' as const,
    scheduled_open_at: dayjs('2026-07-01T00:00:00Z'),
    due_at: dayjs('2026-07-08T00:00:00Z'),
    datasource_id: 'ds-1',
    connector_id: 'conn-1',
  };

  it('sends only the connector for a CONNECTOR campaign', () => {
    expect(toCreateCampaignRequest({ ...base, scope: 'CONNECTOR' })).toEqual({
      name: 'API review',
      description: null,
      scope: 'CONNECTOR',
      datasource_id: null,
      connector_id: 'conn-1',
      pending_default: 'KEEP',
      scheduled_open_at: '2026-07-01T00:00:00.000Z',
      due_at: '2026-07-08T00:00:00.000Z',
    });
  });

  it('sends only the datasource for a DATASOURCE campaign', () => {
    const body = toCreateCampaignRequest({ ...base, scope: 'DATASOURCE' });
    expect(body.datasource_id).toBe('ds-1');
    expect(body.connector_id).toBeNull();
  });

  it('sends neither target for the organization-wide scopes', () => {
    for (const scope of ['ORGANIZATION', 'ORGANIZATION_CONNECTORS'] as const) {
      const body = toCreateCampaignRequest({ ...base, scope });
      expect(body.datasource_id).toBeNull();
      expect(body.connector_id).toBeNull();
    }
  });
});
