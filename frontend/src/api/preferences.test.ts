import { beforeEach, describe, expect, it, vi } from 'vitest';

const { get, patch, put } = vi.hoisted(() => ({ get: vi.fn(), patch: vi.fn(), put: vi.fn() }));

vi.mock('./client', () => ({
  apiClient: { get, patch, put },
}));

import * as api from './preferences';

const URL = '/api/v1/me/preferences';
const document = { preferences: { 'ui.theme': 'dark' }, updated_at: '2026-12-29T12:00:00Z' };

describe('api/preferences', () => {
  beforeEach(() => {
    [get, patch, put].forEach((mock) => mock.mockReset().mockResolvedValue({ data: document }));
  });

  it('getMyPreferences reads the document', async () => {
    await expect(api.getMyPreferences()).resolves.toEqual(document);
    expect(get).toHaveBeenCalledWith(URL);
  });

  it('patchMyPreferences sends only the named keys, null included', async () => {
    await expect(
      api.patchMyPreferences({ 'ui.theme': 'dark', 'nav.sidebar': null }),
    ).resolves.toEqual(document);
    expect(patch).toHaveBeenCalledWith(URL, {
      preferences: { 'ui.theme': 'dark', 'nav.sidebar': null },
    });
  });

  it('replaceMyPreferences sends the whole document', async () => {
    await expect(api.replaceMyPreferences({})).resolves.toEqual(document);
    expect(put).toHaveBeenCalledWith(URL, { preferences: {} });
  });

  it('keys the document under the shared prefix', () => {
    expect(api.preferenceKeys.all).toEqual(['preferences']);
    expect(api.preferenceKeys.me()).toEqual(['preferences', 'me']);
  });
});
