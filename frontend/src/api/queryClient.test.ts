import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { AxiosError, type AxiosResponse } from 'axios';
import { MutationObserver, onlineManager } from '@tanstack/react-query';
import { createQueryClient } from './queryClient';

const answer = (status: number) =>
  new AxiosError('failed', 'ERR', undefined, undefined, { status, data: {} } as AxiosResponse);

async function callsUntilFailed(error: Error): Promise<number> {
  const read = vi.fn().mockRejectedValue(error);
  // query() turns retries off unless the client sets them, so this reads the shared default.
  const done = createQueryClient()
    .query({ queryKey: ['item'], queryFn: read })
    .catch((e: unknown) => e);
  await vi.runAllTimersAsync();
  expect(await done).toBe(error);
  return read.mock.calls.length;
}

describe('createQueryClient', () => {
  beforeEach(() => void vi.useFakeTimers());
  afterEach(() => void vi.useRealTimers());

  it('reads a 404 once', async () => {
    expect(await callsUntilFailed(answer(404))).toBe(1);
  });

  it('retries any other failure three times', async () => {
    expect(await callsUntilFailed(answer(500))).toBe(4);
    expect(await callsUntilFailed(answer(403))).toBe(4);
    expect(await callsUntilFailed(new AxiosError('Network Error', 'ERR_NETWORK'))).toBe(4);
  });

  it('fails a mutation at once while offline, rather than send it later (#1512)', async () => {
    const error = new AxiosError('Network Error', 'ERR_NETWORK');
    const mutation = new MutationObserver(createQueryClient(), {
      mutationFn: () => Promise.reject(error),
    });
    onlineManager.setOnline(false);
    try {
      await expect(mutation.mutate()).rejects.toBe(error);
    } finally {
      onlineManager.setOnline(true);
    }
  });
});
