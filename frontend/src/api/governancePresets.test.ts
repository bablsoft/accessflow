import { beforeEach, describe, expect, it, vi } from 'vitest';

const { get, post } = vi.hoisted(() => ({ get: vi.fn(), post: vi.fn() }));

vi.mock('./client', () => ({ apiClient: { get, post } }));

import {
  applyGovernancePreset,
  governancePresetKeys,
  listGovernancePresets,
} from './governancePresets';

describe('api/governancePresets (#1436)', () => {
  beforeEach(() => {
    get.mockReset();
    post.mockReset();
  });

  it('nests the list key under the domain key', () => {
    expect(governancePresetKeys.list().slice(0, 1)).toEqual([...governancePresetKeys.all]);
  });

  it('reads the preview', async () => {
    const list = { has_datasources: false, presets: [] };
    get.mockResolvedValue({ data: list });
    await expect(listGovernancePresets()).resolves.toBe(list);
    expect(get).toHaveBeenCalledWith('/api/v1/admin/governance-presets');
  });

  it('applies by key alone, with no request body', async () => {
    const result = { key: 'SMALL_TEAM', items: [] };
    post.mockResolvedValue({ data: result });
    await expect(applyGovernancePreset('SMALL_TEAM')).resolves.toBe(result);
    expect(post.mock.calls).toEqual([['/api/v1/admin/governance-presets/SMALL_TEAM/apply']]);
  });
});
