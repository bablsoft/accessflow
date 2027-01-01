import { beforeEach, describe, expect, it, vi } from 'vitest';

const { get, post, put } = vi.hoisted(() => ({ get: vi.fn(), post: vi.fn(), put: vi.fn() }));
vi.mock('./client', () => ({ apiClient: { get, post, put } }));

import { createGroup, groupKeys, listAllGroups, listGroupOptions, listGroups, updateGroup } from './groups';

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

  it('listAllGroups reads every page', async () => {
    get.mockImplementation((_url: string, { params }: { params: { page: number } }) =>
      Promise.resolve({ data: { content: [{ id: `g-${params.page}` }], total_pages: 3 } }),
    );
    expect((await listAllGroups()).map((group) => group.id)).toEqual(['g-0', 'g-1', 'g-2']);
    expect(get).toHaveBeenLastCalledWith('/api/v1/admin/groups', {
      params: { page: 2, size: 500, sort: 'name,asc' },
    });
  });

  it('listGroupOptions GETs /admin/groups/options and unwraps the groups array', async () => {
    get.mockResolvedValueOnce({ data: { groups: [{ id: 'g-1', name: 'Billing' }] } });
    expect(await listGroupOptions()).toEqual([{ id: 'g-1', name: 'Billing' }]);
    expect(get).toHaveBeenCalledWith('/api/v1/admin/groups/options');
  });

  it('listAllGroups asks once when there are none', async () => {
    get.mockResolvedValue({ data: { content: [], total_pages: 0 } });
    expect(await listAllGroups()).toEqual([]);
    expect(get).toHaveBeenCalledTimes(1);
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
    expect(groupKeys.options()).toEqual(['groups', 'options']);
  });
});
