import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { act, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { App } from 'antd';
import { AxiosError, type AxiosResponse } from 'axios';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import '@/i18n';

const mocks = vi.hoisted(() => ({ query: vi.fn(), api: vi.fn(), deployment: vi.fn() }));

vi.mock('@/api/queries', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@/api/queries')>()),
  nudgeQuery: mocks.query,
}));
vi.mock('@/api/apiRequests', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@/api/apiRequests')>()),
  nudgeApiRequest: mocks.api,
}));
vi.mock('@/api/deploymentRequests', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@/api/deploymentRequests')>()),
  nudgeDeploymentRequest: mocks.deployment,
}));

const { NudgeReviewersButton } = await import('./NudgeReviewersButton');
type Props = Parameters<typeof NudgeReviewersButton>[0];

const PAST = '2026-01-01T00:00:00Z';
const inMs = (ms: number) => new Date(Date.now() + ms).toISOString();

function setup(props: Partial<Props> = {}) {
  const client = new QueryClient();
  const invalidate = vi.spyOn(client, 'invalidateQueries');
  const node = (overrides: Partial<Props> = {}) => (
    <QueryClientProvider client={client}>
      <App>
        <NudgeReviewersButton kind="query" id="q-1" availableAt={PAST} {...props} {...overrides} />
      </App>
    </QueryClientProvider>
  );
  const view = render(node());
  return { invalidate, update: (overrides: Partial<Props>) => view.rerender(node(overrides)) };
}

const button = () => screen.getByRole('button');

function refusal(status: number, error: string, detail: string) {
  return new AxiosError('Request failed', undefined, undefined, undefined, {
    status,
    data: { error, detail },
    statusText: '',
    headers: {},
    config: {} as never,
  } as AxiosResponse);
}

describe('NudgeReviewersButton (#1458)', () => {
  beforeEach(() => {
    for (const mock of Object.values(mocks)) mock.mockReset().mockResolvedValue(undefined);
  });
  afterEach(() => {
    vi.useRealTimers();
  });

  it.each([undefined, null])('renders nothing when the server offers no nudge (%s)', (value) => {
    setup({ availableAt: value });
    expect(screen.queryByRole('button')).toBeNull();
  });

  it.each([
    ['query', mocks.query, ['queries', 'detail', 'x-1']],
    ['api', mocks.api, ['api-requests', 'detail', 'x-1']],
    ['deployment', mocks.deployment, ['deployments', 'detail', 'x-1']],
  ] as const)('nudges a %s and reads its detail again', async (kind, call, queryKey) => {
    const { invalidate } = setup({ kind, id: 'x-1' });
    fireEvent.click(button());
    expect(await screen.findByText('The reviewers have been reminded')).toBeInTheDocument();
    expect(call.mock.calls).toEqual([['x-1']]);
    expect(invalidate).toHaveBeenCalledWith({ queryKey });
  });

  it('is disabled until the server allows it, says when, and then enables itself', async () => {
    vi.useFakeTimers({ shouldAdvanceTime: true });
    setup({ availableAt: inMs(2 * 60_000 + 500) });
    expect(button()).toBeDisabled();
    fireEvent.mouseEnter(button().parentElement!);
    expect(await screen.findByText('Available in 2m')).toBeInTheDocument();
    fireEvent.click(button());
    expect(mocks.query).not.toHaveBeenCalled();

    await act(() => vi.advanceTimersByTimeAsync(60_000));
    expect(screen.getByText('Available in 1m')).toBeInTheDocument();
    await act(() => vi.advanceTimersByTimeAsync(60_000));
    await act(() => vi.advanceTimersByTimeAsync(1_000));
    expect(button()).toBeEnabled();
  });

  it('measures a new cooldown from now, not from when the button first appeared', async () => {
    vi.useFakeTimers({ shouldAdvanceTime: true });
    const { update } = setup();
    expect(button()).toBeEnabled();
    await act(() => vi.advanceTimersByTimeAsync(3_600_000));
    update({ availableAt: inMs(10 * 60_000 + 500) });
    expect(button()).toBeDisabled();
    fireEvent.mouseEnter(button().parentElement!);
    expect(await screen.findByText('Available in 10m')).toBeInTheDocument();
  });

  it.each([
    [429, 'REVIEW_NUDGE_TOO_SOON', 'Reviewers were reminded recently'],
    [409, 'REVIEW_NUDGE_NOT_PENDING', 'The request is no longer in review'],
  ])('shows why the server refused (%s) and refreshes the request', async (status, code, detail) => {
    mocks.query.mockRejectedValue(refusal(status, code, detail));
    const { invalidate } = setup();
    fireEvent.click(button());
    expect(await screen.findByText(detail)).toBeInTheDocument();
    await waitFor(() =>
      expect(invalidate).toHaveBeenCalledWith({ queryKey: ['queries', 'detail', 'q-1'] }),
    );
    expect(screen.queryByText('The reviewers have been reminded')).toBeNull();
  });

  it('names the request for assistive technology when asked to', () => {
    setup({ requestName: 'orders-db' });
    expect(button()).toHaveAttribute('aria-label', 'Nudge reviewers: orders-db');
    expect(button()).toHaveTextContent('Nudge reviewers');
  });
});
