import { describe, expect, it, vi, beforeEach, afterEach } from 'vitest';
import { render, screen, fireEvent, act, within } from '@testing-library/react';
import { ConnectionTester } from './ConnectionTester';

describe('ConnectionTester', () => {
  beforeEach(() => {
    vi.useFakeTimers();
  });
  afterEach(() => {
    vi.useRealTimers();
  });

  it('shows the regular Test connection label when idle', () => {
    render(
      <ConnectionTester
        driverStatus="READY"
        pending={false}
        result={null}
        failure={null}
        onRunTest={() => {}}
      />,
    );
    expect(screen.getByRole('button')).toHaveTextContent('Test connection');
  });

  it('flips to Resolving driver after 800ms when AVAILABLE driver is pending', () => {
    const { rerender } = render(
      <ConnectionTester
        driverStatus="AVAILABLE"
        pending={true}
        result={null}
        failure={null}
        onRunTest={() => {}}
      />,
    );

    expect(screen.getByRole('button')).toHaveTextContent('Test connection');

    act(() => {
      vi.advanceTimersByTime(800);
    });

    expect(screen.getByRole('button')).toHaveTextContent('Resolving driver');

    // Once the response lands, the button label resets even though some text was shown.
    rerender(
      <ConnectionTester
        driverStatus="AVAILABLE"
        pending={false}
        result={{ ok: true, latency_ms: 42, message: 'ok' }}
        failure={null}
        onRunTest={() => {}}
      />,
    );
    expect(screen.getByRole('button')).toHaveTextContent('Test connection');
    expect(screen.getByText(/Connected · 42 ms/)).toBeInTheDocument();
  });

  it('does not flip to Resolving when status is READY', () => {
    render(
      <ConnectionTester
        driverStatus="READY"
        pending={true}
        result={null}
        failure={null}
        onRunTest={() => {}}
      />,
    );
    act(() => {
      vi.advanceTimersByTime(2000);
    });
    expect(screen.getByRole('button')).toHaveTextContent('Test connection');
  });

  it('renders the failure with its cause and the action inside the alert', () => {
    render(
      <ConnectionTester
        driverStatus="READY"
        pending={false}
        result={null}
        failure={{
          kind: 'CONNECTION',
          reason: 'HOST_NOT_FOUND',
          detail: 'Check it for typing mistakes.',
          traceId: null,
        }}
        action={<button type="button">Fix Host</button>}
        onRunTest={() => {}}
      />,
    );
    const alert = screen.getByRole('alert');
    expect(alert).toHaveTextContent('The host name was not found');
    expect(alert).toHaveTextContent('Check it for typing mistakes.');
    expect(within(alert).getByRole('button', { name: 'Fix Host' })).toBeInTheDocument();
  });

  it('renders an unsuccessful result as an unclassified failure', () => {
    render(
      <ConnectionTester
        driverStatus="READY"
        pending={false}
        result={{ ok: false, latency_ms: 0, message: 'refused' }}
        failure={null}
        onRunTest={() => {}}
      />,
    );
    expect(screen.getByRole('alert')).toHaveTextContent('Connection failed');
    expect(screen.getByRole('alert')).toHaveTextContent('refused');
  });

  it('hides the last failure while a new test runs', () => {
    render(
      <ConnectionTester
        driverStatus="READY"
        pending
        result={null}
        failure={{ kind: 'OTHER', reason: null, detail: 'boom', traceId: null }}
        onRunTest={() => {}}
      />,
    );
    expect(screen.queryByRole('alert')).toBeNull();
  });

  it('invokes onRunTest when the button is clicked', () => {
    const onRunTest = vi.fn();
    render(
      <ConnectionTester
        driverStatus="READY"
        pending={false}
        result={null}
        failure={null}
        onRunTest={onRunTest}
      />,
    );
    fireEvent.click(screen.getByRole('button'));
    expect(onRunTest).toHaveBeenCalled();
  });
});
