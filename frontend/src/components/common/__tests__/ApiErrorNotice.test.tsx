import { App } from 'antd';
import { act, fireEvent, render, screen } from '@testing-library/react';
import { MemoryRouter, useLocation } from 'react-router-dom';
import { afterEach, describe, expect, it, vi } from 'vitest';
import '@/i18n';
import { networkError, problemError } from '@/mocks/problemError';
import { ApiErrorNotice } from '../ApiErrorNotice';

const Address = () => <output>{useLocation().pathname}</output>;

function show(props: Partial<Parameters<typeof ApiErrorNotice>[0]>) {
  const onDismiss = vi.fn();
  render(
    <App>
      <MemoryRouter>
        <ApiErrorNotice error={null} fallback="Could not submit" onDismiss={onDismiss} {...props} />
        <Address />
      </MemoryRouter>
    </App>,
  );
  return { onDismiss };
}

const retry = () => screen.getByRole('button', { name: 'Retry' });
const limited = problemError('Too many requests', 429, { retryAfterSeconds: 3 });

afterEach(() => vi.useRealTimers());

describe('ApiErrorNotice', () => {
  it('announces the text of the server with the trace id, and can be closed', () => {
    const { onDismiss } = show({
      error: problemError('Failed to parse SQL', 422, { error: 'INVALID_SQL', traceId: 'abc123' }),
      onRetry: vi.fn(),
    });
    const alert = screen.getByRole('alert');
    expect(alert).toHaveTextContent('Failed to parse SQL');
    expect(alert).toHaveTextContent('abc123');
    expect(screen.queryByRole('button', { name: 'Retry' })).not.toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: 'Close' }));
    expect(onDismiss).toHaveBeenCalledOnce();
  });

  it('shows the fallback when there is nothing better', () => {
    show({ error: new Error('boom') });
    expect(screen.getByRole('alert')).toHaveTextContent('Could not submit');
  });

  it('retries a request that got no answer', () => {
    const onRetry = vi.fn();
    show({ error: networkError(), onRetry });
    expect(screen.getByRole('alert')).toHaveTextContent('Could not reach the AccessFlow server');
    fireEvent.click(retry());
    expect(onRetry).toHaveBeenCalledOnce();
  });

  it('offers no Retry when the host has none', () => {
    show({ error: networkError() });
    expect(screen.queryByRole('button', { name: 'Retry' })).not.toBeInTheDocument();
  });

  it('counts a rate limit down and allows Retry at zero', () => {
    vi.useFakeTimers();
    show({ error: limited, onRetry: vi.fn() });
    expect(retry()).toBeDisabled();
    // Every tick would be read out otherwise.
    expect(screen.getByText('Try again in 3 s')).toHaveAttribute('aria-live', 'off');
    act(() => vi.advanceTimersByTime(2000));
    expect(screen.getByText('Try again in 1 s')).toBeInTheDocument();
    expect(retry()).toBeDisabled();
    act(() => vi.advanceTimersByTime(1000));
    expect(screen.queryByText(/Try again in/)).not.toBeInTheDocument();
    expect(retry()).toBeEnabled();
  });

  it('counts from the failure, not from when it is shown again', () => {
    show({ error: limited, failedAt: Date.now() - 60_000, onRetry: vi.fn() });
    expect(retry()).toBeEnabled();
  });

  it('leads a refused user to the access request form', () => {
    show({
      error: problemError('Not allowed', 403, {
        error: 'DATASOURCE_ACCESS_DENIED',
        datasource_id: '11111111-1111-4111-8111-111111111111',
        capability: 'READ',
        requestable: true,
      }),
    });
    fireEvent.click(screen.getByRole('button', { name: 'Request access' }));
    expect(screen.getByRole('status')).toHaveTextContent('/access-requests');
  });
});
