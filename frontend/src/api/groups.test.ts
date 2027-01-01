import { beforeEach, describe, expect, it, vi } from 'vitest';

const { get, post, put } = vi.hoisted(() => ({ get: vi.fn(), post: vi.fn(), put: vi.fn() }));
vi.mock('./client', () => ({ apiClient: { get, post, put } }));

import { createGroup, groupKeys, listGroups, updateGroup } from './groups';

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

  it('sends the default-group flag on create and update', async () => {
    post.mockResolvedValue({ data: {} });
    put.mockResolvedValue({ data: {} });
    await createGroup({ name: 'Everyone', default_for_new_users: true });
    await updateGroup('g-1', { default_for_new_users: false });
    expect(post).toHaveBeenCalledWith('/api/v1/admin/groups', {
      name: 'Everyone',
      default_for_new_users: true,
    });
    expect(put).toHaveBeenCalledWith('/api/v1/admin/groups/g-1', { default_for_new_users: false });
  });

  it('keys the list by its filters', () => {
    expect(groupKeys.list({ q: 'data' })).toEqual(['groups', 'list', { q: 'data' }]);
  });
});
