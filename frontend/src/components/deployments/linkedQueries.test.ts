import { describe, expect, it } from 'vitest';
import type { DeploymentLinkedQuery } from '@/types/api';
import { isLinkedQueryDeadEnd, isLinkedQueryReady } from './linkedQueries';

const link = (status: DeploymentLinkedQuery['status']): DeploymentLinkedQuery => ({
  query_request_id: 'q-1',
  sequence_order: 0,
  status,
});

describe('isLinkedQueryReady', () => {
  it('applies the gate rule', () => {
    expect(isLinkedQueryReady(link('APPROVED'))).toBe(true);
    expect(isLinkedQueryReady(link('EXECUTED'))).toBe(true);
    expect(isLinkedQueryReady(link('FAILED'))).toBe(false);
    expect(isLinkedQueryReady(link('PENDING_REVIEW'))).toBe(false);
    expect(isLinkedQueryReady(link(null))).toBe(false);
    expect(isLinkedQueryReady(link(undefined))).toBe(false);
  });

  it('treats terminal statuses and deleted queries as dead ends', () => {
    for (const status of ['REJECTED', 'CANCELLED', 'TIMED_OUT', 'FAILED'] as const) {
      expect(isLinkedQueryDeadEnd(link(status))).toBe(true);
    }
    expect(isLinkedQueryDeadEnd(link(null))).toBe(true);
    expect(isLinkedQueryDeadEnd(link(undefined))).toBe(true);
    expect(isLinkedQueryDeadEnd(link('PENDING_REVIEW'))).toBe(false);
    expect(isLinkedQueryDeadEnd(link('APPROVED'))).toBe(false);
  });
});
