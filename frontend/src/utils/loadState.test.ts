import { describe, expect, it } from 'vitest';
import { AxiosError, type AxiosResponse } from 'axios';
import { isNotFoundError } from './loadState';

const answer = (status: number) =>
  new AxiosError('failed', 'ERR', undefined, undefined, { status, data: {} } as AxiosResponse);

describe('isNotFoundError', () => {
  it('is true for a 404 only', () => {
    expect(isNotFoundError(answer(404))).toBe(true);
    for (const status of [400, 403, 409, 410, 500, 503]) {
      expect(isNotFoundError(answer(status))).toBe(false);
    }
  });

  it('is false when no answer arrived, and for anything that is not a request failure', () => {
    expect(isNotFoundError(new AxiosError('Network Error', 'ERR_NETWORK'))).toBe(false);
    expect(isNotFoundError(new Error('404'))).toBe(false);
    expect(isNotFoundError({ response: { status: 404 } })).toBe(false);
    expect(isNotFoundError(null)).toBe(false);
  });
});
