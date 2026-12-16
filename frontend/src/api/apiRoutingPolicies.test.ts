import { describe, expect, it, vi, beforeEach } from 'vitest';

const { get, post, put, del } = vi.hoisted(() => ({
  get: vi.fn(),
  post: vi.fn(),
  put: vi.fn(),
  del: vi.fn(),
}));

vi.mock('./client', () => ({
  apiClient: { get, post, put, delete: del },
}));

import * as api from './apiRoutingPolicies';
import { apiRoutingPolicyKeys } from './apiRoutingPolicies';

const BASE = '/api/v1/admin/api-routing-policies';

const policy = {
  id: 'pol-1',
  connector_id: 'conn-1',
  name: 'Stop on budget',
  conditions: { verbs: [], operations: [], budget_exhausted: true },
  unknown_condition_keys: [],
  action: 'AUTO_REJECT',
  priority: 10,
  enabled: true,
  created_at: '2026-12-01T10:00:00Z',
  updated_at: '2026-12-01T10:00:00Z',
  version: 2,
};

const input = {
  connector_id: 'conn-1',
  name: 'Stop on budget',
  conditions: { verbs: [], operations: [], budget_exhausted: true },
  action: 'AUTO_REJECT' as const,
  required_approvals: null,
  priority: 10,
  enabled: true,
};

describe('api/apiRoutingPolicies', () => {
  beforeEach(() => {
    get.mockReset();
    post.mockReset();
    put.mockReset();
    del.mockReset();
  });

  it('lists the policies routing evaluates for a connector', async () => {
    get.mockResolvedValue({ data: [policy] });

    await expect(api.listApiRoutingPolicies('conn-1')).resolves.toEqual([policy]);

    expect(get).toHaveBeenCalledWith(BASE, { params: { connector_id: 'conn-1' } });
  });

  it('creates a policy', async () => {
    post.mockResolvedValue({ data: policy });

    await expect(api.createApiRoutingPolicy(input)).resolves.toEqual(policy);

    expect(post).toHaveBeenCalledWith(BASE, input);
  });

  it('replaces a policy, sending the version last read', async () => {
    put.mockResolvedValue({ data: policy });

    await expect(api.updateApiRoutingPolicy('pol-1', { ...input, version: 2 })).resolves.toEqual(policy);

    expect(put).toHaveBeenCalledWith(`${BASE}/pol-1`, { ...input, version: 2 });
  });

  it('deletes a policy', async () => {
    del.mockResolvedValue({});

    await api.deleteApiRoutingPolicy('pol-1');

    expect(del).toHaveBeenCalledWith(`${BASE}/pol-1`);
  });

  it('nests the per-connector key under the family key', () => {
    expect(apiRoutingPolicyKeys.forConnector('conn-1').slice(0, 1)).toEqual([...apiRoutingPolicyKeys.all]);
    expect(apiRoutingPolicyKeys.forConnector('conn-1')).not.toEqual(
      apiRoutingPolicyKeys.forConnector('conn-2'),
    );
  });
});
