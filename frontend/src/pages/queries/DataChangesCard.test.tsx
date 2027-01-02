import { beforeEach, describe, expect, it, vi } from 'vitest';
import { fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import '@/i18n';
import type { DataChangeEntry, DataChangeRowsPage } from '@/types/api';
import { problemError } from '@/mocks/problemError';

const { listChanges, getRows } = vi.hoisted(() => ({ listChanges: vi.fn(), getRows: vi.fn() }));

vi.mock('@/api/changeLedger', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@/api/changeLedger')>()),
  listDataChanges: listChanges,
  getDataChangeRows: getRows,
}));

const { DataChangesCard } = await import('./DataChangesCard');

const update: DataChangeEntry = {
  id: 'e1',
  statement_index: 0,
  table_name: 'accounts',
  operation: 'UPDATE',
  row_count: 2,
  primary_key_columns: ['id'],
  after_state: 'RECORDED',
  state: 'COMMITTED',
  captured_at: '2026-12-15T00:00:00Z',
  expires_at: '2027-12-15T00:00:00Z',
};

const rows: DataChangeRowsPage = {
  entry: update,
  columns: [
    { name: 'id', primary_key: true, masked: false },
    { name: 'email', primary_key: false, masked: true },
    { name: 'balance', primary_key: false, masked: false },
    { name: 'region', primary_key: false, masked: false },
  ],
  rows: [
    {
      before: ['1', '***', '100', null],
      after: ['1', '***', '0', null],
      changed: [false, false, true, false],
    },
    {
      before: ['2', '***', null, 'NULL'],
      after: ['2', '***', '', 'NULL'],
      changed: [false, false, true, false],
    },
  ],
  readable_rows: 2,
  cut_by_budget: false,
  page: 0,
  size: 20,
};

function renderCard() {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  return render(
    <QueryClientProvider client={client}>
      <DataChangesCard queryId="q1" />
    </QueryClientProvider>,
  );
}

const showRows = async () => fireEvent.click(await screen.findByRole('button', { name: 'Show rows of statement 1' }));
const retry = () => screen.getByRole('button', { name: /Retry/ });
/** An answer that stays out until `send` is called. */
function heldAnswer() {
  let send: (value: unknown) => void = () => undefined;
  const answer = new Promise<unknown>((resolve) => {
    send = resolve;
  });
  return { answer, send };
}
const header = (name: string) => screen.queryByRole('columnheader', { name: new RegExp(`^${name}`) });

describe('DataChangesCard', () => {
  beforeEach(() => {
    listChanges.mockReset().mockResolvedValue({ values_readable: true, entries: [update] });
    getRows.mockReset().mockResolvedValue(rows);
  });

  it('is absent when nothing was recorded', async () => {
    listChanges.mockResolvedValue({ values_readable: true, entries: [] });
    const { container } = renderCard();

    await waitFor(() => expect(listChanges).toHaveBeenCalled());
    expect(container).toBeEmptyDOMElement();
  });

  it('loads the values only when asked, and shows the changed columns next to the key', async () => {
    renderCard();
    expect(await screen.findByText('accounts')).toBeInTheDocument();
    expect(screen.getByText('Rows: 2')).toBeInTheDocument();
    expect(getRows).not.toHaveBeenCalled();

    await showRows();
    expect((await screen.findAllByRole('deletion'))[0]).toHaveTextContent('Before: 100');
    expect(screen.getAllByRole('insertion')[0]).toHaveTextContent('After: 0');
    expect(header('id')).toBeInTheDocument();
    expect(header('region')).not.toBeInTheDocument();

    fireEvent.click(screen.getByRole('switch', { name: 'Show changed columns only' }));
    expect(header('region')).toBeInTheDocument();
    expect(within(header('email')!).getByText('masked')).toBeInTheDocument();

    fireEvent.click(screen.getByRole('button', { name: 'Hide rows' }));
    expect(screen.queryByRole('table')).not.toBeInTheDocument();
  });

  it('tells a missing and an empty value from text', async () => {
    renderCard();
    await showRows();

    expect((await screen.findAllByRole('deletion'))[1]).toHaveTextContent('Before: NULL (no value)');
    expect(screen.getAllByRole('insertion')[1]).toHaveTextContent('After: empty text');
    fireEvent.click(screen.getByRole('switch', { name: 'Show changed columns only' }));
    expect(screen.getByText('NULL')).toBeInTheDocument();
  });

  it('says in text that a row was not found again, and hides none of its columns', async () => {
    getRows.mockResolvedValue({
      ...rows,
      rows: [rows.rows[0], { before: ['2', '***', '200', 'kr'], changed: [false, false, false, false] }],
    });
    renderCard();
    await showRows();

    expect(await screen.findByText('This row was not found again after the change')).toBeInTheDocument();
    expect(header('region')).toBeInTheDocument();
    expect(screen.queryByRole('switch')).not.toBeInTheDocument();
  });

  it('gives the reason for a statement that was not recorded', async () => {
    listChanges.mockResolvedValue({
      values_readable: true,
      entries: [{ ...update, after_state: null, unrecorded_reason: 'UPSERT' }],
    });
    renderCard();

    expect(await screen.findByText('Not recorded')).toBeInTheDocument();
    expect(screen.getByText(/REPLACE and MERGE cannot be recorded/)).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /^Show rows/ })).not.toBeInTheDocument();
  });

  it('stops at the rows the caller may read and says so', async () => {
    listChanges.mockResolvedValue({ values_readable: true, entries: [{ ...update, row_count: 450 }] });
    getRows.mockResolvedValue({ ...rows, readable_rows: 30 });
    renderCard();
    await showRows();

    expect(await screen.findByText(/lets you see the first 30 rows/)).toBeInTheDocument();
    expect(screen.getByText('2', { selector: '.ant-pagination-item a' })).toBeInTheDocument();
    expect(screen.queryByText('3', { selector: '.ant-pagination-item a' })).not.toBeInTheDocument();
  });

  it('does not load the same page twice', async () => {
    renderCard();
    await showRows();
    await screen.findByRole('table');
    fireEvent.click(screen.getByRole('button', { name: 'Hide rows' }));
    await showRows();
    await screen.findByRole('table');
    fireEvent.focus(window);

    expect(getRows).toHaveBeenCalledTimes(1);
  });

  it('shows every column of deleted rows', async () => {
    const deleted = { ...update, operation: 'DELETE', after_state: 'DELETED' } as const;
    listChanges.mockResolvedValue({ values_readable: true, entries: [deleted] });
    getRows.mockResolvedValue({
      ...rows,
      rows: [{ before: ['2', '***', '200', 'kr'], changed: [false, false, false, false] }],
    });
    renderCard();
    expect(await screen.findByText('Deleted rows')).toBeInTheDocument();

    await showRows();
    expect(await screen.findByText('kr')).toBeInTheDocument();
    expect(screen.queryByRole('switch')).not.toBeInTheDocument();
    expect(screen.queryByText(/not found again/)).not.toBeInTheDocument();
  });

  it('pages on the server', async () => {
    listChanges.mockResolvedValue({ values_readable: true, entries: [{ ...update, row_count: 45 }] });
    getRows.mockResolvedValue({ ...rows, readable_rows: 45 });
    renderCard();
    await showRows();
    fireEvent.click(await screen.findByText('3', { selector: '.ant-pagination-item a' }));

    await waitFor(() => expect(getRows).toHaveBeenLastCalledWith('q1', 'e1', 2, 20));
  });

  it('keeps the loaded page when a later one fails, and tries again when asked', async () => {
    listChanges.mockResolvedValue({ values_readable: true, entries: [{ ...update, row_count: 45 }] });
    getRows.mockResolvedValueOnce({ ...rows, readable_rows: 45 });
    getRows.mockRejectedValueOnce(problemError('Budget used up.'));
    renderCard();
    await showRows();
    const pageTwo = () => screen.findByText('2', { selector: '.ant-pagination-item a' });
    fireEvent.click(await pageTwo());

    expect(await screen.findByRole('alert')).toHaveTextContent('Budget used up.');
    expect(screen.getAllByRole('deletion')[0]).toHaveTextContent('Before: 100');
    expect(document.querySelector('.ant-pagination-item-active')).toHaveTextContent('1');

    getRows.mockResolvedValueOnce({
      ...rows,
      readable_rows: 45,
      page: 1,
      rows: [{ before: ['3', '***', '7', null], after: ['3', '***', '8', null], changed: [false, false, true, false] }],
    });
    fireEvent.click(await pageTwo());
    expect(await screen.findByText('8')).toBeInTheDocument();
    expect(screen.queryByRole('alert')).not.toBeInTheDocument();
    expect(getRows).toHaveBeenCalledTimes(3);
  });

  it('says that the budget cut a page', async () => {
    getRows.mockResolvedValue({ ...rows, rows: rows.rows.slice(0, 1), cut_by_budget: true });
    renderCard();
    await showRows();

    expect(await screen.findByText(/data budget does not cover the rest/)).toBeInTheDocument();
  });

  it('tells values apart that differ in spaces only, and keeps long ones whole in the title', async () => {
    const long = 'x'.repeat(500);
    getRows.mockResolvedValue({
      ...rows,
      rows: [
        { before: ['1', '***', '  ', long], after: ['1', '***', 'a  b', long], changed: [false, false, true, false] },
      ],
    });
    renderCard();
    await showRows();

    expect(await screen.findByRole('deletion')).toHaveTextContent('Before: blank characters: 2');
    const after = within(screen.getByRole('insertion')).getByTitle('a  b', { normalizer: (s) => s });
    expect(after.textContent).toBe('a  b');
    expect(after).toHaveClass('u-value-cut');
    fireEvent.click(screen.getByRole('switch', { name: 'Show changed columns only' }));
    expect(screen.getByTitle(long)).toHaveTextContent(long);
  });

  it('marks a change whose commit was not confirmed', async () => {
    listChanges.mockResolvedValue({
      values_readable: true,
      entries: [{ ...update, state: 'PENDING', after_state: 'NO_PRIMARY_KEY' }],
    });
    renderCard();

    expect(await screen.findByText('Not confirmed')).toBeInTheDocument();
    expect(screen.getByText(/the table has no primary key/)).toBeInTheDocument();
  });

  it('keeps a change whose values were deleted early, and offers no rows', async () => {
    listChanges.mockResolvedValue({
      values_readable: true,
      entries: [{ ...update, purged_at: '2027-01-01T00:00:00Z' }],
    });
    renderCard();

    expect(await screen.findByText(/Values deleted on/)).toBeInTheDocument();
    expect(screen.getByText('Rows: 2')).toBeInTheDocument();
    expect(screen.queryByText(/Kept until/)).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /Show rows/ })).not.toBeInTheDocument();
  });

  it('says so when the values were deleted after the list was loaded', async () => {
    getRows.mockResolvedValue({
      ...rows,
      entry: { ...update, purged_at: '2027-01-01T00:00:00Z' },
      rows: [],
      readable_rows: 0,
    });
    renderCard();
    await showRows();

    expect(await screen.findByText(/Values deleted on/)).toBeInTheDocument();
    expect(screen.queryByText(/Your row limit/)).not.toBeInTheDocument();
  });

  it('offers no values to someone who may not read them', async () => {
    listChanges.mockResolvedValue({ values_readable: false, entries: [update] });
    renderCard();

    expect(await screen.findByText(/visible to the submitter/)).toBeInTheDocument();
    expect(screen.getByText('accounts')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /^Show rows/ })).not.toBeInTheDocument();
  });

  it('says why the records could not be loaded, and loads them again on Retry', async () => {
    listChanges.mockReset().mockRejectedValueOnce(problemError('Not reachable.'));
    const { answer, send } = heldAnswer();
    listChanges.mockReturnValueOnce(answer);
    renderCard();
    expect(await screen.findByRole('alert')).toHaveTextContent('Not reachable.');

    fireEvent.click(retry());
    await waitFor(() => expect(retry()).toHaveClass('ant-btn-loading'));
    expect(screen.getByRole('alert')).toHaveTextContent('Not reachable.');

    send({ values_readable: true, entries: [update] });
    expect(await screen.findByText('accounts')).toBeInTheDocument();
    expect(screen.queryByRole('alert')).not.toBeInTheDocument();
    expect(listChanges).toHaveBeenCalledTimes(2);
  });

  it('says why the rows could not be loaded, and loads them again on Retry', async () => {
    getRows.mockRejectedValueOnce(problemError('This record is gone.'));
    renderCard();
    await showRows();
    expect(await screen.findByRole('alert')).toHaveTextContent('This record is gone.');

    const { answer, send } = heldAnswer();
    getRows.mockReturnValueOnce(answer);
    fireEvent.click(retry());
    await waitFor(() => expect(retry()).toHaveClass('ant-btn-loading'));
    expect(screen.getByRole('alert')).toHaveTextContent('This record is gone.');

    send(rows);
    expect(await screen.findByRole('table')).toBeInTheDocument();
    expect(screen.queryByRole('alert')).not.toBeInTheDocument();
    expect(getRows).toHaveBeenCalledTimes(2);
    expect(listChanges).toHaveBeenCalledTimes(1);
  });

  it('reads only the failed page again on Retry', async () => {
    listChanges.mockResolvedValue({ values_readable: true, entries: [{ ...update, row_count: 45 }] });
    getRows.mockResolvedValueOnce({ ...rows, readable_rows: 45 });
    getRows.mockRejectedValueOnce(problemError('Not reachable.'));
    const { answer, send } = heldAnswer();
    getRows.mockReturnValueOnce(answer);
    renderCard();
    await showRows();
    fireEvent.click(await screen.findByText('2', { selector: '.ant-pagination-item a' }));
    expect(await screen.findByRole('alert')).toHaveTextContent('Not reachable.');
    expect(screen.getAllByRole('deletion')).toHaveLength(2);

    fireEvent.click(retry());
    await waitFor(() => expect(retry()).toHaveClass('ant-btn-loading'));
    expect(screen.getByRole('alert')).toHaveTextContent('Not reachable.');
    expect(screen.getAllByRole('deletion')).toHaveLength(2);

    send({ ...rows, readable_rows: 45, page: 1, rows: rows.rows.slice(1) });
    await waitFor(() => expect(screen.getAllByRole('deletion')).toHaveLength(1));
    expect(screen.queryByRole('alert')).not.toBeInTheDocument();
    expect(document.querySelector('.ant-pagination-item-active')).toHaveTextContent('2');
    expect(getRows.mock.calls.map((call) => call[2])).toEqual([0, 1, 1]);
  });
});
