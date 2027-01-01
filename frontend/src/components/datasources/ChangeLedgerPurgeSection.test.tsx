import { beforeEach, describe, expect, it, vi } from 'vitest';
import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { App as AntdApp, ConfigProvider } from 'antd';
import { AxiosError, AxiosHeaders, type AxiosResponse } from 'axios';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import '@/i18n';
import type { RecordedValuesFilter, RecordedValuesTable } from '@/types/api';

const { listRecorded, purge } = vi.hoisted(() => ({ listRecorded: vi.fn(), purge: vi.fn() }));

vi.mock('@/api/changeLedger', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@/api/changeLedger')>()),
  listRecordedValues: listRecorded,
  purgeRecordedValues: purge,
}));

const { ChangeLedgerPurgeSection } = await import('./ChangeLedgerPurgeSection');
const { changeLedgerKeys } = await import('@/api/changeLedger');

const QUERY_ID = '3f2b8c1e-0a4d-4c55-9a53-1f0d6f3c2b11';
const captured = { first_captured_at: '2026-12-01T00:00:00Z', last_captured_at: '2026-12-02T00:00:00Z' };
const users: RecordedValuesTable = { table_name: 'users', entries: 2, rows: 1500, ...captured };
const orders: RecordedValuesTable = { table_name: 'orders', entries: 1, rows: 5, ...captured };

function problem(detail: string) {
  const headers = new AxiosHeaders();
  const response = { status: 500, data: { detail }, headers, config: { headers }, statusText: '' };
  return new AxiosError('failed', 'ERR', { headers }, null, response as AxiosResponse);
}

function renderSection() {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  const { unmount } = render(
    <QueryClientProvider client={client}>
      {/* An animation never ends in jsdom, so a closing dialog would never be gone. */}
      <ConfigProvider theme={{ token: { motion: false } }}>
        <AntdApp>
          <ChangeLedgerPurgeSection dsId="ds-1" />
        </AntdApp>
      </ConfigProvider>
    </QueryClientProvider>,
  );
  return { client, unmount };
}

const type = async (label: string, value: string) =>
  fireEvent.change(await screen.findByLabelText(label), { target: { value } });
/** Types a date and leaves the field, without confirming it. */
const typeDate = async (label: string, value: string) => {
  const input = await screen.findByLabelText(label);
  fireEvent.mouseDown(input);
  fireEvent.focus(input);
  fireEvent.change(input, { target: { value } });
  fireEvent.mouseDown(document.body);
  fireEvent.blur(input);
};
const submit = () => fireEvent.click(screen.getByRole('button', { name: /Delete values/ }));
const confirm = async () => {
  await screen.findByText(/cannot be undone/);
  const buttons = screen.getAllByRole('button', { name: /Delete values/ });
  fireEvent.click(buttons[buttons.length - 1]!);
};

describe('ChangeLedgerPurgeSection', () => {
  beforeEach(() => {
    listRecorded.mockReset().mockResolvedValue([users, orders]);
    purge.mockReset().mockResolvedValue({ purged_entries: 3, purged_rows: 1505 });
  });

  it('offers no form when nothing is recorded', async () => {
    listRecorded.mockResolvedValue([]);
    renderSection();

    expect(await screen.findByText(/No recorded values are kept/)).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /Delete values/ })).not.toBeInTheDocument();
  });

  it('asks first, naming what it deletes, and does nothing on cancel', async () => {
    renderSection();
    expect(await screen.findByText('Matching changes: 3, rows: 1,505.')).toBeInTheDocument();
    await type('Reason', 'Erasure 17');
    submit();

    expect(await screen.findByText(/Tables: All tables\./)).toBeInTheDocument();
    expect(screen.getByText(/cannot be undone/)).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: 'Cancel' }));
    // Long enough for a mutation to reach the API function.
    await new Promise((resolve) => setTimeout(resolve, 50));
    expect(purge).not.toHaveBeenCalled();
  });

  it('deletes everything when no filter is set, and drops the values loaded earlier', async () => {
    const { client } = renderSection();
    client.setQueryData(changeLedgerKeys.rows('q', 'e', 0, 20), 'loaded values');
    await type('Reason', '  Erasure 17 ');
    submit();
    await screen.findByText(/cannot be undone/);
    listRecorded.mockResolvedValue([]);
    await confirm();

    await waitFor(() => expect(purge).toHaveBeenCalledTimes(1));
    expect(purge.mock.calls[0]).toEqual([
      'ds-1',
      { from: undefined, to: undefined, query_request_id: undefined, tables: undefined, reason: 'Erasure 17' },
    ]);
    expect(
      await screen.findByText('Recorded values deleted. Changes: 3, rows: 1,505.'),
    ).toBeInTheDocument();
    expect(client.getQueryData(changeLedgerKeys.rows('q', 'e', 0, 20))).toBeUndefined();
    expect(await screen.findByText(/No recorded values are kept/)).toBeInTheDocument();
  });

  it('counts and deletes the chosen table only', async () => {
    renderSection();
    await screen.findByText('Matching changes: 3, rows: 1,505.');
    fireEvent.mouseDown(screen.getByLabelText('Tables'));
    fireEvent.click(await screen.findByText('changes: 1, rows: 5'));

    expect(await screen.findByText('Matching changes: 1, rows: 5.')).toBeInTheDocument();
    await type('Reason', 'One table');
    submit();
    expect(await screen.findByText(/Tables: orders\./)).toBeInTheDocument();
    await confirm();
    await waitFor(() =>
      expect(purge).toHaveBeenCalledWith('ds-1', expect.objectContaining({ tables: ['orders'] })),
    );
  });

  it('narrows the count to a query, and cannot delete when nothing matches', async () => {
    listRecorded.mockImplementation((_ds: string, filter: RecordedValuesFilter) =>
      Promise.resolve(filter.query_request_id ? [] : [users]),
    );
    renderSection();
    await type('Query ID', ` ${QUERY_ID} `);

    expect(await screen.findByText('No recorded values match.')).toBeInTheDocument();
    expect(listRecorded).toHaveBeenLastCalledWith(
      'ds-1',
      expect.objectContaining({ query_request_id: QUERY_ID }),
    );
    expect(screen.getByRole('button', { name: /Delete values/ })).toBeDisabled();
  });

  it('neither counts nor deletes while the query ID is incomplete', async () => {
    renderSection();
    await type('Query ID', '3f2b');

    expect(await screen.findByText('Enter a full query ID.')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: /Delete values/ })).toBeDisabled();
    expect(listRecorded).toHaveBeenCalledTimes(1);
  });

  it('sends whole days, and names them in the question', async () => {
    renderSection();
    await type('Reason', 'December');
    await typeDate('Recorded from', '2026-12-01');
    await typeDate('Recorded until', '2026-12-31');
    const filter = {
      from: new Date(2026, 11, 1).toISOString(),
      to: new Date(2026, 11, 31, 23, 59, 59, 999).toISOString(),
    };
    await waitFor(() =>
      expect(listRecorded).toHaveBeenLastCalledWith('ds-1', expect.objectContaining(filter)),
    );
    await screen.findByText('Matching changes: 3, rows: 1,505.');
    submit();

    expect(await screen.findByText('From: Dec 1, 2026, start of day')).toBeInTheDocument();
    expect(screen.getByText('To: Dec 31, 2026, end of day')).toBeInTheDocument();
    await confirm();
    await waitFor(() =>
      expect(purge).toHaveBeenCalledWith('ds-1', expect.objectContaining(filter)),
    );
  });

  it('applies one typed date, and says that the other end has no limit', async () => {
    renderSection();
    await type('Reason', 'Since December');
    await typeDate('Recorded from', '2026-12-20');
    const from = new Date(2026, 11, 20).toISOString();
    await waitFor(() =>
      expect(listRecorded).toHaveBeenLastCalledWith(
        'ds-1',
        expect.objectContaining({ from, to: undefined }),
      ),
    );
    await screen.findByText('Matching changes: 3, rows: 1,505.');
    submit();

    expect(await screen.findByText('From: Dec 20, 2026, start of day')).toBeInTheDocument();
    expect(screen.getByText('To: no end date')).toBeInTheDocument();
    await confirm();
    await waitFor(() =>
      expect(purge).toHaveBeenCalledWith('ds-1', expect.objectContaining({ from, to: undefined })),
    );
  });

  it('applies a date as it is typed, before the field is left', async () => {
    renderSection();
    const input = await screen.findByLabelText('Recorded from');
    fireEvent.mouseDown(input);
    fireEvent.focus(input);
    fireEvent.change(input, { target: { value: '2026-12-20' } });

    await waitFor(() =>
      expect(listRecorded).toHaveBeenLastCalledWith(
        'ds-1',
        expect.objectContaining({ from: new Date(2026, 11, 20).toISOString() }),
      ),
    );
  });

  it('refuses while a date field shows something that would not be sent', async () => {
    renderSection();
    await screen.findByText('Matching changes: 3, rows: 1,505.');
    await type('Reason', 'Erasure 17');
    const input = screen.getByLabelText('Recorded until');
    fireEvent.mouseDown(input);
    fireEvent.focus(input);
    fireEvent.change(input, { target: { value: '2026-12' } });
    submit();

    expect(await screen.findByText('Enter a full date, or clear the field.')).toBeInTheDocument();
    expect(screen.queryByText(/cannot be undone/)).not.toBeInTheDocument();
  });

  it('neither counts nor deletes when the end is before the start', async () => {
    renderSection();
    await typeDate('Recorded from', '2026-12-20');
    await screen.findByText('Matching changes: 3, rows: 1,505.');
    await typeDate('Recorded until', '2026-12-19');

    expect(
      await screen.findByText('The end date must not be before the start date.'),
    ).toBeInTheDocument();
    expect(screen.getByRole('button', { name: /Delete values/ })).toBeDisabled();
    expect(listRecorded).not.toHaveBeenCalledWith(
      'ds-1',
      expect.objectContaining({ to: expect.any(String) as string }),
    );
  });

  it('deletes once however often the button is pressed, and Enter alone cancels', async () => {
    renderSection();
    await screen.findByText('Matching changes: 3, rows: 1,505.');
    await type('Reason', 'Erasure 17');
    submit();
    await screen.findByText(/cannot be undone/);
    await waitFor(() => expect(screen.getByRole('button', { name: 'Cancel' })).toHaveFocus());
    await confirm();
    await screen.findByText(/Recorded values deleted/);
    for (const button of screen.getAllByRole('button', { name: /Delete values/ }).slice(1)) {
      fireEvent.click(button);
    }
    await new Promise((resolve) => setTimeout(resolve, 50));

    expect(purge).toHaveBeenCalledTimes(1);
  });

  it('moves the focus to the section when the form goes with the last values', async () => {
    renderSection();
    await screen.findByText('Matching changes: 3, rows: 1,505.');
    await type('Reason', 'Erasure 17');
    submit();
    await screen.findByText(/cannot be undone/);
    listRecorded.mockResolvedValue([]);
    await confirm();

    await waitFor(() =>
      expect(screen.getByRole('region', { name: 'Delete recorded values early' })).toHaveFocus(),
    );
    expect(screen.queryByLabelText('Reason')).not.toBeInTheDocument();
  });

  it('does not ask once the form is gone', async () => {
    const { unmount } = renderSection();
    await screen.findByText('Matching changes: 3, rows: 1,505.');
    await type('Reason', 'Erasure 17');
    let answer: (rows: (typeof users)[]) => void = () => undefined;
    listRecorded.mockReturnValue(new Promise((resolve) => (answer = resolve)));
    const before = listRecorded.mock.calls.length;
    submit();
    await waitFor(() => expect(listRecorded).toHaveBeenCalledTimes(before + 1));
    unmount();
    answer([users]);
    await new Promise((resolve) => setTimeout(resolve, 50));

    expect(screen.queryByText(/cannot be undone/)).not.toBeInTheDocument();
  });

  it('asks with a fresh count, not the one on the page', async () => {
    renderSection();
    await screen.findByText('Matching changes: 3, rows: 1,505.');
    await type('Reason', 'Erasure 17');
    listRecorded.mockResolvedValue([{ ...users, entries: 50 }]);
    submit();

    await screen.findByText(/cannot be undone/);
    expect(screen.getAllByText('Matching changes: 50, rows: 1,500.').length).toBeGreaterThan(0);
    expect(screen.queryByText('Matching changes: 3, rows: 1,505.')).not.toBeInTheDocument();
  });

  it('does not ask when it cannot count', async () => {
    renderSection();
    await screen.findByText('Matching changes: 3, rows: 1,505.');
    await type('Reason', 'Erasure 17');
    listRecorded.mockRejectedValue(problem('Counting failed.'));
    submit();

    expect((await screen.findAllByText('Counting failed.')).length).toBeGreaterThan(0);
    expect(screen.queryByText(/cannot be undone/)).not.toBeInTheDocument();
    expect(screen.getByRole('button', { name: /Delete values/ })).toBeDisabled();
  });

  it('is not a form that Enter submits before the date picker has applied a date', async () => {
    renderSection();
    await screen.findByLabelText('Reason');

    expect(document.querySelector('form')).toBeNull();
    expect(document.querySelector('[type="submit"]')).toBeNull();
  });

  it('says so when someone else was faster', async () => {
    purge.mockResolvedValue({ purged_entries: 0, purged_rows: 0 });
    renderSection();
    await screen.findByText('Matching changes: 3, rows: 1,505.');
    await type('Reason', 'Erasure 17');
    submit();
    await confirm();

    expect(await screen.findByText('No recorded values match.')).toBeInTheDocument();
    expect(screen.queryByText(/Recorded values deleted/)).not.toBeInTheDocument();
  });

  it('needs a reason', async () => {
    renderSection();
    await screen.findByText('Matching changes: 3, rows: 1,505.');
    await type('Reason', '   ');
    submit();

    await waitFor(() => expect(screen.getByLabelText('Reason')).toHaveAttribute('aria-invalid', 'true'));
    expect(screen.queryByText(/cannot be undone/)).not.toBeInTheDocument();
  });

  it('shows the server’s message and keeps what was typed when it fails', async () => {
    purge.mockRejectedValue(problem('The audit log is not available.'));
    renderSection();
    await screen.findByText('Matching changes: 3, rows: 1,505.');
    await type('Reason', 'Erasure 17');
    submit();
    await confirm();

    expect(await screen.findByText('The audit log is not available.')).toBeInTheDocument();
    expect(screen.getByLabelText('Reason')).toHaveValue('Erasure 17');
  });

  it('says why it could not load what is recorded', async () => {
    listRecorded.mockRejectedValue(problem('Datasource not found.'));
    renderSection();

    expect(await screen.findByText('Datasource not found.')).toBeInTheDocument();
    listRecorded.mockResolvedValue([users]);
    fireEvent.click(screen.getByRole('button', { name: 'Retry' }));
    expect(await screen.findByLabelText('Reason')).toBeInTheDocument();
  });
});
