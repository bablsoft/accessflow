import { beforeEach, describe, expect, it, vi } from 'vitest';

const { get } = vi.hoisted(() => ({ get: vi.fn() }));
vi.mock('./client', () => ({ apiClient: { get } }));

import { groupKeys, listGroups } from './groups';

describe('api/groups', () => {
  beforeEach(() => {
    get.mockReset().mockResolvedValue({ data: { content: [] } });
  });

  it('listGroups forwards its filters', async () => {
    await listGroups({ page: 1, size: 5, sort: 'name,asc', q: 'data' });
    expect(get).toHaveBeenCalledWith('/api/v1/admin/groups', {
      params: { page: 1, size: 5, sort: 'name,asc', q: 'data' },
    });
  });

  it('listGroups omits unset filters', async () => {
    await listGroups();
    expect(get).toHaveBeenCalledWith('/api/v1/admin/groups', { params: {} });
  });

  it('keys the list by its filters', () => {
    expect(groupKeys.list({ q: 'data' })).toEqual(['groups', 'list', { q: 'data' }]);
  });
});
