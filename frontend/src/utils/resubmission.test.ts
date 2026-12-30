import { describe, expect, it } from 'vitest';
import type { QueryStatus, ReviewDecisionType } from '@/types/api';
import { isResubmittable, latestFeedback } from './resubmission';

describe('isResubmittable', () => {
  it.each<[QueryStatus, boolean]>([
    ['PENDING_AI', false],
    ['PENDING_REVIEW', false],
    ['APPROVED', false],
    ['EXECUTED', false],
    ['REJECTED', true],
    ['TIMED_OUT', true],
    ['FAILED', true],
    ['CANCELLED', true],
  ])('%s → %s', (status, expected) => {
    expect(isResubmittable({ status })).toBe(expected);
  });

  it('refuses one run of a recurring series, as the server does', () => {
    expect(isResubmittable({ status: 'FAILED', recurring_parent_id: 'q-0' })).toBe(false);
    expect(isResubmittable({ status: 'FAILED', recurring_parent_id: null })).toBe(true);
  });
});

describe('latestFeedback', () => {
  const decision = (id: string, value: ReviewDecisionType) => ({ id, decision: value });

  it('takes the newest rejection or change request and skips approvals', () => {
    const older = decision('1', 'REQUESTED_CHANGES');
    const newer = decision('2', 'REJECTED');
    expect(latestFeedback([older, newer, decision('3', 'APPROVED')])).toBe(newer);
    expect(latestFeedback([newer, older])).toBe(older);
  });

  it('is null when nobody asked for anything', () => {
    expect(latestFeedback([decision('1', 'APPROVED')])).toBeNull();
    expect(latestFeedback([])).toBeNull();
    expect(latestFeedback(undefined)).toBeNull();
  });
});
