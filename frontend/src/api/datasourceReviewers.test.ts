import { beforeEach, describe, expect, it, vi } from 'vitest';

const { get, post, del } = vi.hoisted(() => ({
  get: vi.fn(),
  post: vi.fn(),
  del: vi.fn(),
}));

vi.mock('./client', () => ({
  apiClient: { get, post, delete: del },
}));

import {
  addReviewer,
  datasourceReviewerKeys,
  listReviewers,
  removeReviewer,
} from './datasourceReviewers';

const BASE = '/api/v1/datasources/ds-1/reviewers';

describe('api/datasourceReviewers', () => {
  beforeEach(() => {
    get.mockReset();
    post.mockReset().mockResolvedValue({ data: { id: 'rev-1' } });
    del.mockReset().mockResolvedValue({});
  });

  it('builds query keys', () => {
    expect(datasourceReviewerKeys.list('ds-1')).toEqual(['datasourceReviewers', 'list', 'ds-1']);
  });

  it('unwraps the reviewers of the list response', async () => {
    get.mockResolvedValue({ data: { reviewers: [{ id: 'rev-1' }] } });

    expect(await listReviewers('ds-1')).toEqual([{ id: 'rev-1' }]);
    expect(get).toHaveBeenCalledWith(BASE);
  });

  it('sends exactly one of user_id and group_id', async () => {
    await addReviewer('ds-1', { userId: 'u-1' });
    expect(post).toHaveBeenLastCalledWith(BASE, { user_id: 'u-1' });

    await addReviewer('ds-1', { groupId: 'g-1' });
    expect(post).toHaveBeenLastCalledWith(BASE, { group_id: 'g-1' });
  });

  it('removes one assignment', async () => {
    await removeReviewer('ds-1', 'rev-1');
    expect(del).toHaveBeenCalledWith(`${BASE}/rev-1`);
  });
});
