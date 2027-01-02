import { beforeEach, describe, expect, it, vi } from 'vitest';
import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { App as AntdApp } from 'antd';
import { AxiosError, AxiosHeaders, type AxiosResponse } from 'axios';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import '@/i18n';
import type { ChangeLedgerSettings } from '@/types/api';

const { getSettings, updateSettings, listRecorded } = vi.hoisted(() => ({
  listRecorded: vi.fn(),
  getSettings: vi.fn(),
  updateSettings: vi.fn(),
}));

vi.mock('@/api/changeLedger', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@/api/changeLedger')>()),
  getChangeLedgerSettings: getSettings,
  updateChangeLedgerSettings: updateSettings,
  listRecordedValues: listRecorded,
}));

const { ChangeLedgerTab } = await import('./ChangeLedgerTab');

const off: ChangeLedgerSettings = {
  datasource_id: 'ds-1',
  supported: true,
  enabled: false,
  max_rows: 10_000,
  retention_days: 365,
  reject_unrecordable: true,
};
const on: ChangeLedgerSettings = { ...off, enabled: true, version: 3 };

function problem(status: number, detail: string) {
  const headers = new AxiosHeaders();
  const response = { status, data: { detail }, headers, config: { headers }, statusText: '' };
  return new AxiosError('failed', 'ERR', { headers }, null, response as AxiosResponse);
}

function renderTab() {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  return render(
    <QueryClientProvider client={client}>
      <AntdApp>
        <ChangeLedgerTab dsId="ds-1" />
      </AntdApp>
    </QueryClientProvider>,
  );
}

const save = () => fireEvent.click(screen.getByRole('button', { name: /Save changes/ }));

describe('ChangeLedgerTab', () => {
  beforeEach(() => {
    listRecorded.mockReset().mockResolvedValue([]);
    getSettings.mockReset().mockResolvedValue(off);
    updateSettings.mockReset().mockResolvedValue({ ...on, version: 0 });
  });

  it('asks before it starts recording, then saves without a version', async () => {
    renderTab();
    fireEvent.click(await screen.findByLabelText('Record changed values'));
    expect(screen.getByRole('status')).toBeInTheDocument();
    save();

    const start = await screen.findByRole('button', { name: 'Start recording' });
    expect(updateSettings).not.toHaveBeenCalled();
    fireEvent.click(start);

    await waitFor(() =>
      expect(updateSettings).toHaveBeenCalledWith('ds-1', {
        enabled: true,
        max_rows: 10_000,
        retention_days: 365,
        reject_unrecordable: true,
        version: null,
      }),
    );
    expect(await screen.findByText('Change ledger settings saved')).toBeInTheDocument();
    expect(screen.queryByRole('status')).not.toBeInTheDocument();
  });

  it('asks before it stops recording, and does nothing on cancel', async () => {
    getSettings.mockResolvedValue(on);
    renderTab();
    fireEvent.click(await screen.findByLabelText('Record changed values'));
    save();

    await screen.findByRole('button', { name: 'Stop recording' });
    fireEvent.click(screen.getByRole('button', { name: 'Cancel' }));
    expect(updateSettings).not.toHaveBeenCalled();
  });

  it('saves other fields without asking, with the version it read', async () => {
    getSettings.mockResolvedValue(on);
    renderTab();
    fireEvent.change(await screen.findByLabelText('Row limit per query'), { target: { value: '50' } });
    save();

    await waitFor(() =>
      expect(updateSettings).toHaveBeenCalledWith(
        'ds-1',
        expect.objectContaining({ max_rows: 50, version: 3 }),
      ),
    );
  });

  it.each([
    ['Row limit per query', '0'],
    ['Row limit per query', '100001'],
    ['Keep records for (days)', '3651'],
    ['Keep records for (days)', ''],
  ])('rejects %s = "%s" before it reaches the server', async (label, value) => {
    getSettings.mockResolvedValue(on);
    renderTab();
    fireEvent.change(await screen.findByLabelText(label), { target: { value } });
    save();

    await waitFor(() => expect(screen.getByLabelText(label)).toHaveAttribute('aria-invalid', 'true'));
    expect(updateSettings).not.toHaveBeenCalled();
  });

  it('shows the server’s message and the other version after a conflict', async () => {
    getSettings.mockResolvedValueOnce(on).mockResolvedValue({ ...on, max_rows: 77, version: 4 });
    updateSettings.mockRejectedValue(problem(409, 'Changed by someone else.'));
    renderTab();
    fireEvent.change(await screen.findByLabelText('Row limit per query'), { target: { value: '50' } });
    save();

    expect(await screen.findByText('Changed by someone else.')).toBeInTheDocument();
    expect(await screen.findByText(/Someone else saved these settings first/)).toBeInTheDocument();
    await waitFor(() => expect(screen.getByLabelText('Row limit per query')).toHaveValue('77'));
  });

  it('claims no other version when the reload after a conflict fails, until Retry brings it', async () => {
    getSettings
      .mockResolvedValueOnce(on)
      .mockRejectedValueOnce(problem(503, 'Not reachable.'))
      .mockResolvedValue({ ...on, max_rows: 77, version: 4 });
    updateSettings.mockRejectedValue(problem(409, 'Changed by someone else.'));
    renderTab();
    fireEvent.change(await screen.findByLabelText('Row limit per query'), { target: { value: '50' } });
    save();

    expect(await screen.findByText('Changed by someone else.')).toBeInTheDocument();
    expect(await screen.findByText('Not reachable.')).toBeInTheDocument();
    expect(screen.queryByText(/Someone else saved these settings first/)).not.toBeInTheDocument();
    expect(screen.getByLabelText('Row limit per query')).toHaveValue('50');
    expect(screen.getByText('Unsaved changes')).toBeInTheDocument();

    fireEvent.click(screen.getByRole('button', { name: 'Retry' }));
    expect(await screen.findByText(/Someone else saved these settings first/)).toBeInTheDocument();
    await waitFor(() => expect(screen.getByLabelText('Row limit per query')).toHaveValue('77'));
    expect(screen.queryByText('Not reachable.')).not.toBeInTheDocument();
    expect(screen.queryByText('Unsaved changes')).not.toBeInTheDocument();
  });

  it('keeps what was typed when Retry brings the version the form already has', async () => {
    getSettings
      .mockResolvedValueOnce(on)
      .mockRejectedValueOnce(problem(503, 'Not reachable.'))
      .mockResolvedValue(on);
    updateSettings.mockRejectedValue(problem(409, 'Changed by someone else.'));
    renderTab();
    fireEvent.change(await screen.findByLabelText('Row limit per query'), { target: { value: '50' } });
    save();

    await screen.findByText('Not reachable.');
    fireEvent.click(screen.getByRole('button', { name: 'Retry' }));
    await waitFor(() => expect(screen.queryByText('Not reachable.')).not.toBeInTheDocument());
    expect(screen.getByLabelText('Row limit per query')).toHaveValue('50');
    expect(screen.getByText('Unsaved changes')).toBeInTheDocument();
    expect(screen.queryByText(/Someone else saved these settings first/)).not.toBeInTheDocument();
  });

  it('keeps what was typed when saving fails for another reason', async () => {
    getSettings.mockResolvedValue(on);
    updateSettings.mockRejectedValue(problem(422, 'Not on this engine.'));
    renderTab();
    fireEvent.change(await screen.findByLabelText('Row limit per query'), { target: { value: '50' } });
    save();

    expect(await screen.findByText('Not on this engine.')).toBeInTheDocument();
    expect(screen.getByLabelText('Row limit per query')).toHaveValue('50');
    expect(getSettings).toHaveBeenCalledTimes(1);
  });

  it('offers no form on an engine it cannot record', async () => {
    getSettings.mockResolvedValue({ ...off, supported: false });
    renderTab();

    expect(await screen.findByText(/PostgreSQL, MySQL and MariaDB datasources only/)).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /Save changes/ })).not.toBeInTheDocument();
    expect(listRecorded).not.toHaveBeenCalled();
  });

  it('offers to delete what is already recorded, also while recording is off', async () => {
    renderTab();

    expect(await screen.findByText('Delete recorded values early')).toBeInTheDocument();
    expect(await screen.findByText(/No recorded values are kept/)).toBeInTheDocument();
  });

  it('says why the settings could not be loaded, and loads them again on Retry', async () => {
    getSettings.mockRejectedValueOnce(problem(503, 'Not reachable.'));
    renderTab();

    expect(await screen.findByText('Not reachable.')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: 'Retry' }));
    expect(await screen.findByLabelText('Record changed values')).toBeInTheDocument();
    expect(screen.queryByText('Not reachable.')).not.toBeInTheDocument();
  });
});
