import { beforeEach, describe, expect, it, vi } from 'vitest';

const { get, put } = vi.hoisted(() => ({ get: vi.fn(), put: vi.fn() }));

vi.mock('./client', () => ({ apiClient: { get, put } }));

import * as api from './changeLedger';

describe('api/changeLedger', () => {
  beforeEach(() => {
    get.mockReset().mockResolvedValue({ data: 'answer' });
    put.mockReset().mockResolvedValue({ data: 'saved' });
  });

  it('reads and replaces a datasource’s settings', async () => {
    const input = {
      enabled: true,
      max_rows: 5,
      retention_days: 30,
      reject_unrecordable: false,
      version: 2,
    };
    expect(await api.getChangeLedgerSettings('ds-1')).toBe('answer');
    expect(await api.updateChangeLedgerSettings('ds-1', input)).toBe('saved');

    expect(get).toHaveBeenCalledWith('/api/v1/datasources/ds-1/change-ledger');
    expect(put).toHaveBeenCalledWith('/api/v1/datasources/ds-1/change-ledger', input);
  });

  it('reads what was recorded for a query, and one page of its rows', async () => {
    await api.listDataChanges('q-1');
    await api.getDataChangeRows('q-1', 'e-1', 2, 20);

    expect(get).toHaveBeenNthCalledWith(1, '/api/v1/queries/q-1/data-changes');
    expect(get).toHaveBeenNthCalledWith(2, '/api/v1/queries/q-1/data-changes/e-1', {
      params: { page: 2, size: 20 },
    });
  });

  it('keys everything a query recorded under one prefix', () => {
    const changes = api.changeLedgerKeys.changes('q-1');
    expect(api.changeLedgerKeys.rows('q-1', 'e-1', 0, 20).slice(0, changes.length)).toEqual(changes);
    expect(api.changeLedgerKeys.settings('ds-1')).not.toEqual(api.changeLedgerKeys.settings('ds-2'));
  });
});
