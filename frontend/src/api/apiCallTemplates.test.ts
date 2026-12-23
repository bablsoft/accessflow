import { beforeEach, describe, expect, it, vi } from 'vitest';

const { get, post, put, del } = vi.hoisted(() => ({
  get: vi.fn(),
  post: vi.fn(),
  put: vi.fn(),
  del: vi.fn(),
}));

vi.mock('./client', () => ({ apiClient: { get, post, put, delete: del } }));

import * as api from './apiCallTemplates';
import type { ApiCallTemplateInput } from '@/types/api';

const BASE = '/api/v1/api-call-templates';
const input: ApiCallTemplateInput = {
  name: 'List users',
  tags: [],
  visibility: 'PRIVATE',
  verb: 'GET',
  request_path: '/users',
};

describe('api/apiCallTemplates', () => {
  beforeEach(() => {
    for (const mock of [get, post, put, del]) mock.mockReset();
  });

  it('sends the documented snake_case filters', async () => {
    get.mockResolvedValue({ data: { content: [] } });
    await api.listApiCallTemplates({
      page: 1,
      size: 20,
      connectorId: 'c-1',
      tag: 'ops',
      visibility: 'TEAM',
      q: 'users',
    });
    expect(get).toHaveBeenCalledWith(BASE, {
      params: { page: 1, size: 20, connector_id: 'c-1', tag: 'ops', visibility: 'TEAM', q: 'users' },
    });
  });

  it('omits unset filters', async () => {
    get.mockResolvedValue({ data: { content: [] } });
    await api.listApiCallTemplates();
    expect(get).toHaveBeenCalledWith(BASE, { params: {} });
  });

  it('reads, creates, replaces and deletes a template', async () => {
    get.mockResolvedValue({ data: { id: 't-1' } });
    post.mockResolvedValue({ data: { id: 't-2' } });
    put.mockResolvedValue({ data: { id: 't-1' } });
    del.mockResolvedValue({ data: undefined });

    expect((await api.getApiCallTemplate('t-1')).id).toBe('t-1');
    expect((await api.createApiCallTemplate(input)).id).toBe('t-2');
    expect((await api.updateApiCallTemplate('t-1', input)).id).toBe('t-1');
    await api.deleteApiCallTemplate('t-1');

    expect(get).toHaveBeenCalledWith(`${BASE}/t-1`);
    expect(post).toHaveBeenCalledWith(BASE, input);
    expect(put).toHaveBeenCalledWith(`${BASE}/t-1`, input);
    expect(del).toHaveBeenCalledWith(`${BASE}/t-1`);
  });

  it('lists, reads and restores versions', async () => {
    get.mockResolvedValue({ data: { id: 'v-1', content: [] } });
    post.mockResolvedValue({ data: { id: 't-1' } });

    await api.listApiCallTemplateVersions('t-1');
    expect(get).toHaveBeenLastCalledWith(`${BASE}/t-1/versions`, { params: {} });
    await api.listApiCallTemplateVersions('t-1', { page: 2, size: 10 });
    expect(get).toHaveBeenLastCalledWith(`${BASE}/t-1/versions`, { params: { page: 2, size: 10 } });
    expect((await api.getApiCallTemplateVersion('t-1', 'v-1')).id).toBe('v-1');
    expect(get).toHaveBeenLastCalledWith(`${BASE}/t-1/versions/v-1`);
    expect((await api.restoreApiCallTemplateVersion('t-1', 'v-1')).id).toBe('t-1');
    expect(post).toHaveBeenCalledWith(`${BASE}/t-1/versions/v-1/restore`);
  });

  it('nests version keys under the template detail', () => {
    expect(api.apiCallTemplateKeys.version('t-1', 'v-1').slice(0, 3)).toEqual(
      api.apiCallTemplateKeys.detail('t-1'),
    );
    expect(api.apiCallTemplateKeys.list({ q: 'x' }).slice(0, 2)).toEqual(
      api.apiCallTemplateKeys.lists(),
    );
  });
});
