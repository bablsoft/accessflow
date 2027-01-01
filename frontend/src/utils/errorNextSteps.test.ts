import { describe, expect, it } from 'vitest';
import { networkError, problemError } from '@/mocks/problemError';
import { errorNextSteps } from './errorNextSteps';

const DS = '11111111-1111-4111-8111-111111111111';
const offered = { accessRequests: true };

const denial = (requestable: boolean) =>
  problemError('Not allowed: public.users', 403, {
    error: 'DATASOURCE_ACCESS_DENIED',
    datasource_id: DS,
    capability: 'READ',
    reason: 'TABLE_NOT_ALLOWED',
    objects: ['public.users'],
    requestable,
  });

describe('errorNextSteps', () => {
  it('offers the prefilled access request when the server says it can help', () => {
    const [step, ...rest] = errorNextSteps(denial(true), offered);
    expect(rest).toEqual([]);
    expect(step).toMatchObject({ key: 'request_access' });
    const to = step?.key === 'request_access' ? step.to : '';
    expect(to).toContain(`datasource_id=${DS}`);
    expect(to).toContain('capabilities=read');
  });

  it('offers no access request that would not help, or that the organization does not take', () => {
    expect(errorNextSteps(denial(false), offered)).toEqual([]);
    expect(errorNextSteps(denial(true), { accessRequests: false })).toEqual([]);
  });

  it('does not guess for a 403 that is no such refusal', () => {
    expect(errorNextSteps(problemError('Access denied', 403, { error: 'FORBIDDEN' }), offered)).toEqual([]);
  });

  it('offers Retry at once without an answer, and after the wait for a 429', () => {
    expect(errorNextSteps(networkError(), offered)).toEqual([{ key: 'retry', waitSeconds: 0 }]);
    expect(
      errorNextSteps(problemError('Slow down', 429, { retryAfterSeconds: 30 }), offered),
    ).toEqual([{ key: 'retry', waitSeconds: 30 }]);
  });

  it('offers nothing when the message is the instruction, or nothing is known', () => {
    for (const err of [
      problemError('Failed to parse SQL', 422, { error: 'INVALID_SQL' }),
      problemError('Budget used up', 429),
      problemError('Broken', 500),
      new Error('boom'),
    ]) {
      expect(errorNextSteps(err, offered)).toEqual([]);
    }
  });
});
