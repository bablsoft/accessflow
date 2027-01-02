import { beforeEach, describe, expect, it, vi } from 'vitest';
import { act, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { App } from 'antd';
import { MemoryRouter, useLocation } from 'react-router-dom';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import dayjs from 'dayjs';
import { AxiosError, AxiosHeaders } from 'axios';
import '@/i18n';
import { matchMediaAt } from '@/mocks/matchMedia';
import { usePreferencesStore } from '@/store/preferencesStore';
import type { QueryListItem, SavedView } from '@/types/api';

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

const { listSavedViewsMock } = vi.hoisted(() => ({
  listSavedViewsMock: vi.fn(() => Promise.resolve([] as SavedView[])),
}));
vi.mock('@/api/savedViews', async () => ({
  ...(await vi.importActual<typeof import('@/api/savedViews')>('@/api/savedViews')),
  listSavedViews: listSavedViewsMock,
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

function mount(search = '') {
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
  return { ...view, client };
}

async function renderPage(search = '') {
  const view = mount(search);
  await screen.findByText('aaaaaaaa');
  return view;
}

function serverError(detail: string): AxiosError {
  const config = { headers: new AxiosHeaders() };
  return new AxiosError('failed', 'ERR_BAD_RESPONSE', config, null, {
    status: 500,
    statusText: '',
    headers: {},
    config,
    data: { title: 'Internal Server Error', detail },
  });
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

  it('keeps ID, status and datasource with the age on a phone, and counts the folded filters (#1515)', async () => {
    const media = vi.spyOn(window, 'matchMedia').mockImplementation(matchMediaAt(375));
    try {
      const view = await renderPage('?status=EXECUTED&from=2026-05-01T00:00:00.000Z&q=aaaa');
      expect(headers(view)).toBe('IDStatusDatasource');
      const cells = screen.getByText('aaaaaaaa').closest('tr')!.querySelectorAll('td');
      expect(cells[2]).toHaveTextContent(/^Row DBMay 1$/);
      // The search stays visible, so it is not counted.
      fireEvent.click(filterBar().getByRole('button', { name: /Filters \(2\)/ }));
      fireEvent.click(filterBar().getByRole('button', { name: /Columns/ }));
      expect(filterBar().getByRole('checkbox', { name: 'Datasource' })).toBeInTheDocument();
      expect(filterBar().queryByRole('checkbox', { name: 'Submitter' })).toBeNull();
    } finally {
      media.mockRestore();
    }
  });

  describe('when the list cannot be loaded (#1511)', () => {
    const loadError = () => screen.findByTestId('list-load-error');

    it('says so with the server detail instead of showing an empty list, and retries', async () => {
      listQueriesMock.mockRejectedValueOnce(serverError('The replica is down'));
      const view = mount();
      const block = await loadError();
      expect(block).toHaveAttribute('role', 'alert');
      expect(block).toHaveTextContent('Could not load the queries');
      expect(block).toHaveTextContent('The replica is down');
      expect(view.container.querySelector('.ant-table')).toBeNull();
      expect(filterBar().queryByText(/0 of 0/)).toBeNull();

      fireEvent.click(within(block).getByText('Retry'));
      expect(await screen.findByText('aaaaaaaa')).toBeInTheDocument();
      expect(screen.queryByTestId('list-load-error')).toBeNull();
    });

    it('keeps the error, not a skeleton, while an event reads the list again', async () => {
      listQueriesMock.mockRejectedValueOnce(serverError('The replica is down'));
      const view = mount();
      await loadError();
      listQueriesMock.mockReturnValue(new Promise(() => undefined));
      act(() => void view.client.invalidateQueries({ queryKey: ['queries', 'list'] }));
      await waitFor(() => expect(listQueriesMock).toHaveBeenCalledTimes(2));
      const block = await loadError();
      await waitFor(() => expect(block.querySelector('.ant-btn-loading')).not.toBeNull());
      expect(block).toHaveTextContent('The replica is down');
      expect(view.container.querySelector('.ant-skeleton')).toBeNull();
    });

    it('keeps the rows already loaded when a refresh fails', async () => {
      const view = await renderPage();
      listQueriesMock.mockRejectedValue(serverError('The replica is down'));
      act(() => void view.client.invalidateQueries({ queryKey: ['queries', 'list'] }));
      await loadError();
      expect(screen.getByText('aaaaaaaa')).toBeInTheDocument();
    });
  });

  describe('with a default view (#1507)', () => {
    const view = (partial: Partial<SavedView> = {}): SavedView => ({
      id: 'v-1',
      list: 'queries',
      name: 'Failed DDL',
      is_default: true,
      state: { v: 1, filters: { status: 'FAILED', query_type: 'DDL' }, hidden_columns: ['submitter'] },
      created_at: '',
      updated_at: '',
      ...partial,
    });

    beforeEach(() => {
      listSavedViewsMock.mockReset().mockResolvedValue([view()]);
    });

    it('opens a bare visit with it, and loads the list once', async () => {
      const page = await renderPage();
      expect(search()).toBe('?status=FAILED&query_type=DDL');
      expect(headers(page)).not.toContain('Submitter');
      expect(filterBar().getByText('Failed DDL')).toBeInTheDocument();
      expect(listQueriesMock.mock.calls).toEqual([
        [{ status: 'FAILED', query_type: 'DDL', page: 0, size: 20 }],
      ]);
    });

    it('leaves a link with a parameter of the list alone, even an unusable one', async () => {
      await renderPage('?status=NOPE');
      expect(listQueriesMock.mock.calls).toEqual([[{ page: 0, size: 20 }]]);
    });

    it('waits for the views before it loads, and opens unfiltered without a default', async () => {
      let settle: (views: SavedView[]) => void = () => undefined;
      listSavedViewsMock.mockReturnValue(new Promise((resolve) => (settle = resolve)));
      const page = mount();
      await waitFor(() => expect(listSavedViewsMock).toHaveBeenCalled());
      expect(page.container.querySelector('.ant-skeleton')).not.toBeNull();
      expect(listQueriesMock).not.toHaveBeenCalled();
      await act(async () => settle([view({ is_default: false })]));
      await screen.findByText('aaaaaaaa');
      expect(listQueriesMock.mock.calls).toEqual([[{ page: 0, size: 20 }]]);
    });

    it('loads unfiltered when the views cannot be loaded', async () => {
      listSavedViewsMock.mockRejectedValue(new Error('down'));
      await renderPage();
      expect(listQueriesMock.mock.calls).toEqual([[{ page: 0, size: 20 }]]);
      expect(filterBar().getByText('Your saved views could not be loaded')).toBeInTheDocument();
    });

    it('applies what it can of a view with a retired status and an unknown datasource', async () => {
      listSavedViewsMock.mockResolvedValue([
        view({ state: { filters: { status: 'RETIRED', query_type: 'DDL', datasource_id: DS_UNKNOWN } } }),
      ]);
      await renderPage();
      expect(listQueriesMock.mock.calls).toEqual([
        [{ query_type: 'DDL', datasource_id: DS_UNKNOWN, page: 0, size: 20 }],
      ]);
      expect(filterBar().getByText('33333333…')).toBeInTheDocument();
    });
  });
});
