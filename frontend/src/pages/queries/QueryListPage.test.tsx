import { beforeEach, describe, expect, it, vi } from 'vitest';
import { act, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { App } from 'antd';
import { MemoryRouter, useLocation } from 'react-router-dom';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import dayjs from 'dayjs';
import '@/i18n';
import { usePreferencesStore } from '@/store/preferencesStore';
import type { QueryListItem } from '@/types/api';

const { listQueriesMock, listDatasourcesMock } = vi.hoisted(() => ({
  listQueriesMock: vi.fn(),
  listDatasourcesMock: vi.fn(),
}));

vi.mock('@/api/queries', async () => ({
  ...(await vi.importActual<typeof import('@/api/queries')>('@/api/queries')),
  listQueries: listQueriesMock,
}));
vi.mock('@/api/datasources', async () => ({
  ...(await vi.importActual<typeof import('@/api/datasources')>('@/api/datasources')),
  listDatasources: listDatasourcesMock,
}));

const { QueryListPage } = await import('./QueryListPage');

const DS_LISTED = '11111111-1111-4111-8111-111111111111';
const DS_ON_PAGE = '22222222-2222-4222-8222-222222222222';
const DS_UNKNOWN = '33333333-3333-4333-8333-333333333333';

function row(id: string, partial: Partial<QueryListItem> = {}): QueryListItem {
  return {
    id,
    datasource: { id: DS_ON_PAGE, name: 'Row DB' },
    submitted_by: { id: 'u-1', email: 'alice@example.com', display_name: 'Alice' },
    query_type: 'SELECT',
    status: 'EXECUTED',
    risk_level: 'LOW',
    risk_score: 10,
    created_at: '2026-05-01T10:00:00Z',
    ...partial,
  } as QueryListItem;
}

function Search() {
  return <output data-testid="search">{decodeURIComponent(useLocation().search)}</output>;
}

async function renderPage(search = '') {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  const view = render(
    <QueryClientProvider client={client}>
      <MemoryRouter initialEntries={[`/queries${search}`]}>
        <App>
          <QueryListPage />
          <Search />
        </App>
      </MemoryRouter>
    </QueryClientProvider>,
  );
  await screen.findByText('aaaaaaaa');
  return view;
}

const filterBar = () => within(screen.getByRole('search'));
const search = () => screen.getByTestId('search').textContent;
const headers = (view: { container: HTMLElement }) =>
  [...view.container.querySelectorAll('thead')][0]!.textContent;

describe('QueryListPage (#1506)', () => {
  beforeEach(() => {
    usePreferencesStore.setState({ listColumns: {} });
    listQueriesMock.mockReset().mockResolvedValue({
      content: [row('aaaaaaaa-1'), row('bbbbbbbb-2', { risk_level: 'HIGH' })],
      page: 0,
      size: 20,
      total_elements: 100,
      total_pages: 5,
    });
    listDatasourcesMock.mockReset().mockResolvedValue({
      content: [{ id: DS_LISTED, name: 'Listed DB' }],
      page: 0,
      size: 100,
      total_elements: 1,
      total_pages: 1,
    });
  });

  it('restores every filter from the URL and sends the ones the server knows', async () => {
    await renderPage(
      `?status=FAILED&query_type=DDL&risk=LOW&datasource_id=${DS_LISTED}&application_name=etl&q=alice` +
        '&from=2026-05-01T00:00:00.000Z&to=2026-05-02T00:00:00.000Z&page=2',
    );
    expect(listQueriesMock).toHaveBeenCalledWith({
      status: 'FAILED',
      query_type: 'DDL',
      datasource_id: DS_LISTED,
      application_name: 'etl',
      from: '2026-05-01T00:00:00.000Z',
      to: '2026-05-02T00:00:00.000Z',
      page: 2,
      size: 20,
    });
    expect(screen.queryByText('bbbbbbbb')).toBeNull();
    expect(filterBar().getByText('Failed')).toBeInTheDocument();
    expect(await filterBar().findByText('Listed DB')).toBeInTheDocument();
    expect(filterBar().getByLabelText('Filter by application')).toHaveValue('etl');
    expect(filterBar().getByDisplayValue(dayjs('2026-05-01T00:00:00Z').format('YYYY-MM-DD'))).toBeInTheDocument();
  });

  it('opens unfiltered for malformed values', async () => {
    await renderPage('?status=NOPE&query_type=x&datasource_id=1&from=soon&to=&page=-4');
    expect(listQueriesMock).toHaveBeenCalledWith({ page: 0, size: 20 });
  });

  it('labels a datasource from the rows, or by a short id when it is not known at all', async () => {
    const { unmount } = await renderPage(`?datasource_id=${DS_ON_PAGE}`);
    expect(filterBar().getByText('Row DB')).toBeInTheDocument();
    unmount();
    await renderPage(`?datasource_id=${DS_UNKNOWN}`);
    expect(filterBar().getByText('33333333…')).toBeInTheDocument();
  });

  it('still lists the queries when the datasources cannot be loaded', async () => {
    listDatasourcesMock.mockRejectedValue(new Error('down'));
    await renderPage();
    expect(screen.getByText('bbbbbbbb')).toBeInTheDocument();
  });

  it('writes a server filter to the URL and returns to the first page', async () => {
    await renderPage('?page=2');
    fireEvent.change(filterBar().getByLabelText('Filter by application'), { target: { value: 'etl' } });
    await waitFor(() => expect(search()).toBe('?application_name=etl'));
    await waitFor(() =>
      expect(listQueriesMock).toHaveBeenLastCalledWith(
        expect.objectContaining({ application_name: 'etl', page: 0 }),
      ),
    );
  });

  it('keeps the page, and asks the server nothing, for the search over the current page', async () => {
    await renderPage('?page=2');
    fireEvent.change(filterBar().getByPlaceholderText(/^Search SQL/), { target: { value: 'bbbb' } });
    await waitFor(() => expect(screen.queryByText('aaaaaaaa')).toBeNull());
    expect(search()).toBe('?page=2&q=bbbb');
    expect(listQueriesMock).toHaveBeenCalledTimes(1);
  });

  it('goes to the last page when the one in the URL is past the end', async () => {
    await renderPage('?page=99');
    expect(search()).toBe('?page=4');
    expect(listQueriesMock).toHaveBeenLastCalledWith({ page: 4, size: 20 });
  });

  it('leaves out a hidden column', async () => {
    const view = await renderPage();
    expect(headers(view)).toContain('Submitter');
    act(() => usePreferencesStore.getState().setHiddenColumns('queries', ['submitter', 'id']));
    expect(headers(view)).not.toContain('Submitter');
    expect(headers(view)).toContain('ID');
  });
});
