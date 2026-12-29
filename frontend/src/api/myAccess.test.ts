import { describe, expect, it, vi, beforeEach } from 'vitest';

const { get } = vi.hoisted(() => ({ get: vi.fn() }));

vi.mock('./client', () => ({
  apiClient: { get },
}));

import * as api from './myAccess';

describe('api/myAccess', () => {
  beforeEach(() => {
    get.mockReset();
  });

  it('getMyDatasourceAccess reads the caller\'s own access on one datasource', async () => {
    get.mockResolvedValueOnce({ data: { datasource_id: 'ds-1', jit_requestable: true } });
    const result = await api.getMyDatasourceAccess('ds-1');
    expect(get).toHaveBeenCalledWith('/api/v1/me/access/datasources/ds-1');
    expect(result.jit_requestable).toBe(true);
  });

  it('keys one datasource under the shared prefix', () => {
    expect(api.myAccessKeys.all).toEqual(['my-access']);
    expect(api.myAccessKeys.datasource('ds-1')).toEqual(['my-access', 'datasource', 'ds-1']);
  });
});
