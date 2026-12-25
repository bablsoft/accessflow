import { describe, expect, it } from 'vitest';
import { PENDING_AI_POLL_MS, pendingAiPoll } from './pendingAiPoll';

describe('pendingAiPoll', () => {
  it('polls only while the request waits for its analysis', () => {
    expect(pendingAiPoll('PENDING_AI')).toBe(PENDING_AI_POLL_MS);
    expect(pendingAiPoll('PENDING_REVIEW')).toBe(false);
    expect(pendingAiPoll(undefined)).toBe(false);
  });
});
