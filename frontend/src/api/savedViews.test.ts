import { beforeEach, describe, expect, it, vi } from 'vitest';

const client = vi.hoisted(() => ({ get: vi.fn(), post: vi.fn(), put: vi.fn(), delete: vi.fn() }));

vi.mock('./client', () => ({ apiClient: client }));

import {
  createSavedView,
  deleteSavedView,
  listSavedViews,
  savedViewKeys,
  updateSavedView,
} from './savedViews';

const input = { name: 'Failed', is_default: false, state: { v: 1, filters: {}, hidden_columns: [] } };

describe('api/savedViews', () => {
  beforeEach(() => {
    Object.values(client).forEach((fn) => fn.mockReset().mockResolvedValue({ data: 'answer' }));
  });

  it('keeps each list under its own key', () => {
    expect(savedViewKeys.list('queries')).toEqual(['saved-views', 'queries']);
    expect(savedViewKeys.list('queries').slice(0, 1)).toEqual(savedViewKeys.all);
  });

  it('lists the views of one list', async () => {
    expect(await listSavedViews('audit_log')).toBe('answer');
    expect(client.get).toHaveBeenCalledWith('/api/v1/me/saved-views', { params: { list: 'audit_log' } });
  });

  it('creates a view with the list and the default flag in the body', async () => {
    await createSavedView('queries', input);
    expect(client.post).toHaveBeenCalledWith('/api/v1/me/saved-views', { list: 'queries', ...input });
  });

  it('replaces and deletes a view by id', async () => {
    await updateSavedView('v-1', input);
    expect(client.put).toHaveBeenCalledWith('/api/v1/me/saved-views/v-1', input);
    await deleteSavedView('v-1');
    expect(client.delete).toHaveBeenCalledWith('/api/v1/me/saved-views/v-1');
  });
});
