import { beforeEach, describe, expect, it, vi } from 'vitest';
import { fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { MemoryRouter, Route, Routes, useLocation } from 'react-router-dom';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { App as AntdApp } from 'antd';
import '@/i18n';
import type { ApiCallTemplate, ApiCallTemplateVersion } from '@/types/api';
import { problemError } from '@/mocks/problemError';

const mocks = vi.hoisted(() => ({
  listApiCallTemplates: vi.fn(),
  deleteApiCallTemplate: vi.fn(),
  listApiCallTemplateVersions: vi.fn(),
  restoreApiCallTemplateVersion: vi.fn(),
}));
const { listApiConnectors } = vi.hoisted(() => ({ listApiConnectors: vi.fn() }));

vi.mock('@/api/apiCallTemplates', async () => {
  const actual = await vi.importActual<typeof import('@/api/apiCallTemplates')>('@/api/apiCallTemplates');
  return { ...actual, ...mocks };
});
vi.mock('@/api/apiConnectors', async () => {
  const actual = await vi.importActual<typeof import('@/api/apiConnectors')>('@/api/apiConnectors');
  return { ...actual, listApiConnectors };
});
vi.mock('@/components/editor/MergeDiffView', () => ({
  MergeDiffView: ({ oldValue, newValue }: { oldValue: string; newValue: string }) => (
    <div data-testid="diff">
      <pre data-testid="diff-old">{oldValue}</pre>
      <pre data-testid="diff-new">{newValue}</pre>
    </div>
  ),
}));

const { default: ApiCallTemplatesPage } = await import('./ApiCallTemplatesPage');

function template(overrides: Partial<ApiCallTemplate> = {}): ApiCallTemplate {
  return {
    id: 't-1',
    organization_id: 'o-1',
    owner_id: 'u-1',
    owner_display_name: 'Ada',
    connector_id: 'c-1',
    name: 'List users',
    description: 'All of them',
    tags: ['ops'],
    visibility: 'PRIVATE',
    operation_id: 'listUsers',
    verb: 'GET',
    request_path: '/users',
    version_number: 2,
    editable: true,
    created_at: '2026-12-01T10:00:00Z',
    updated_at: '2026-12-02T10:00:00Z',
    ...overrides,
  };
}

function version(n: number, overrides: Partial<ApiCallTemplateVersion> = {}): ApiCallTemplateVersion {
  return {
    id: `v-${n}`,
    template_id: 't-1',
    version_number: n,
    change_type: n === 1 ? 'CREATED' : 'UPDATED',
    author_display_name: 'Ada',
    name: 'List users',
    tags: [],
    visibility: 'PRIVATE',
    verb: 'GET',
    request_path: `/users/v${n}`,
    created_at: `2026-12-0${n}T10:00:00Z`,
    ...overrides,
  };
}

const page = <T,>(content: T[], total = content.length) => ({
  content,
  page: 0,
  size: 20,
  total_elements: total,
  total_pages: 1,
});

function LocationProbe() {
  const { pathname, search } = useLocation();
  return <div data-testid="location">{pathname + search}</div>;
}

function renderPage() {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  render(
    <QueryClientProvider client={client}>
      <MemoryRouter initialEntries={['/api-call-templates']}>
        <AntdApp>
          <Routes>
            <Route path="/api-call-templates" element={<ApiCallTemplatesPage />} />
            <Route path="*" element={<LocationProbe />} />
          </Routes>
        </AntdApp>
      </MemoryRouter>
    </QueryClientProvider>,
  );
}

describe('ApiCallTemplatesPage (#981)', () => {
  beforeEach(() => {
    for (const mock of Object.values(mocks)) mock.mockReset();
    mocks.listApiCallTemplates.mockResolvedValue(page([template()]));
    mocks.listApiCallTemplateVersions.mockResolvedValue(page([version(2), version(1)]));
    listApiConnectors.mockReset().mockResolvedValue(page([{ id: 'c-1', name: 'Petstore' }]));
  });

  it('lists templates with their call, connector and owner', async () => {
    renderPage();
    expect(await screen.findByText('List users')).toBeInTheDocument();
    expect(screen.getByText('GET /users')).toBeInTheDocument();
    expect(await screen.findByText('Petstore')).toBeInTheDocument();
    expect(screen.getByText('Ada')).toBeInTheDocument();
    expect(screen.getByText('1 total')).toBeInTheDocument();
  });

  it('says so when the pinned connector is not visible to the reader', async () => {
    mocks.listApiCallTemplates.mockResolvedValue(page([template({ connector_id: 'c-9' })]));
    renderPage();
    expect(await screen.findByText('Not available to you')).toBeInTheDocument();
  });

  it('filters by text and visibility on the server', async () => {
    renderPage();
    await screen.findByText('List users');
    fireEvent.change(screen.getByPlaceholderText('Search by name or description…'), {
      target: { value: 'invoice' },
    });
    await waitFor(() =>
      expect(mocks.listApiCallTemplates).toHaveBeenLastCalledWith(
        expect.objectContaining({ q: 'invoice', page: 0 }),
      ),
    );
    fireEvent.click(screen.getByText('Team'));
    await waitFor(() =>
      expect(mocks.listApiCallTemplates).toHaveBeenLastCalledWith(
        expect.objectContaining({ q: 'invoice', visibility: 'TEAM' }),
      ),
    );
  });

  it('tells an empty library from an empty search', async () => {
    mocks.listApiCallTemplates.mockResolvedValue(page([]));
    renderPage();
    expect(await screen.findByText('No call templates yet')).toBeInTheDocument();
    fireEvent.click(screen.getByText('Team'));
    expect(await screen.findByText('No templates match these filters')).toBeInTheDocument();
  });

  it('reports a failed load without a false total, and retries', async () => {
    mocks.listApiCallTemplates.mockRejectedValueOnce(problemError('boom'));
    renderPage();
    expect(await screen.findByText('The templates could not be loaded')).toBeInTheDocument();
    expect(screen.queryByText('0 total')).toBeNull();
    fireEvent.click(screen.getByText('Retry'));
    expect(await screen.findByText('List users')).toBeInTheDocument();
  });

  it('opens the editor with the chosen template', async () => {
    renderPage();
    fireEvent.click(await screen.findByText('Use template'));
    expect(screen.getByTestId('location')).toHaveTextContent('/api-editor?template=t-1');
  });

  it('deletes after a confirmation', async () => {
    mocks.deleteApiCallTemplate.mockResolvedValue(undefined);
    renderPage();
    fireEvent.click(await screen.findByText('Delete'));
    const popup = (await screen.findByText('Delete “List users”?')).closest('.ant-popover') as HTMLElement;
    fireEvent.click(within(popup).getByText('Delete'));
    await waitFor(() => expect(mocks.deleteApiCallTemplate).toHaveBeenCalledWith('t-1'));
    expect(await screen.findByText('Template deleted')).toBeInTheDocument();
    // The click inside the popup must not count as a click on the row behind it.
    expect(screen.queryByText('Version history')).toBeNull();
  });

  it('offers neither delete nor restore on a template of someone else', async () => {
    mocks.listApiCallTemplates.mockResolvedValue(
      page([template({ editable: false, visibility: 'TEAM' })]),
    );
    renderPage();
    fireEvent.click(await screen.findByText('History'));
    expect(await screen.findByTestId('diff')).toBeInTheDocument();
    expect(screen.queryByText('Delete')).toBeNull();
    expect(screen.queryByText('Restore')).toBeNull();
  });

  it('opens the details from a row click', async () => {
    renderPage();
    fireEvent.click(await screen.findByText('GET /users'));
    expect(await screen.findByTestId('api-call-template-text')).toHaveTextContent('"operation_id": "listUsers"');
  });

  it('compares the two newest versions and restores an older one', async () => {
    mocks.restoreApiCallTemplateVersion.mockResolvedValue(template({ version_number: 3 }));
    renderPage();
    fireEvent.click(await screen.findByText('History'));
    expect(await screen.findByTestId('diff-old')).toHaveTextContent('/users/v1');
    expect(screen.getByTestId('diff-new')).toHaveTextContent('/users/v2');

    // Only the older version can be restored.
    fireEvent.click(screen.getByText('Restore'));
    const popup = (await screen.findByText('Restore version 1?')).closest('.ant-popover') as HTMLElement;
    expect(within(popup).getByText(/adds a new version/)).toBeInTheDocument();
    fireEvent.click(within(popup).getByText('Restore'));
    await waitFor(() =>
      expect(mocks.restoreApiCallTemplateVersion).toHaveBeenCalledWith('t-1', 'v-1'),
    );
    expect(await screen.findByText('Version restored')).toBeInTheDocument();
    await waitFor(() => expect(mocks.listApiCallTemplateVersions).toHaveBeenCalledTimes(2));
  });

  it('warns when restoring would share a private template again', async () => {
    mocks.listApiCallTemplateVersions.mockResolvedValue(
      page([version(2), version(1, { visibility: 'TEAM' })]),
    );
    renderPage();
    fireEvent.click(await screen.findByText('History'));
    fireEvent.click(await screen.findByText('Restore'));
    expect(await screen.findByText(/shares this template with everyone/)).toBeInTheDocument();
  });

  it('reports a failed restore and a failed history', async () => {
    mocks.restoreApiCallTemplateVersion.mockRejectedValue(problemError('Too late'));
    renderPage();
    fireEvent.click(await screen.findByText('History'));
    fireEvent.click(await screen.findByText('Restore'));
    const popup = (await screen.findByText('Restore version 1?')).closest('.ant-popover') as HTMLElement;
    fireEvent.click(within(popup).getByText('Restore'));
    expect(await screen.findByText('Too late')).toBeInTheDocument();
  });

  it('reports a history that cannot be loaded', async () => {
    mocks.listApiCallTemplateVersions.mockRejectedValue(problemError('boom'));
    renderPage();
    fireEvent.click(await screen.findByText('History'));
    expect(await screen.findByText('The version history could not be loaded')).toBeInTheDocument();
  });
});
