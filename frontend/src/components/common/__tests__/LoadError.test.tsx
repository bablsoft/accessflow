import { describe, expect, it, vi } from 'vitest';
import { fireEvent, render, screen } from '@testing-library/react';
import { AxiosError, AxiosHeaders } from 'axios';
import '@/i18n';
import { LoadError } from '../LoadError';

function serverError(detail: string): AxiosError {
  const config = { headers: new AxiosHeaders() };
  return new AxiosError('failed', 'ERR_BAD_RESPONSE', config, null, {
    status: 500,
    statusText: '',
    headers: {},
    config,
    data: { detail },
  });
}

describe('LoadError', () => {
  it("shows the title with the server's own detail and retries", () => {
    const onRetry = vi.fn();
    render(
      <LoadError
        title="Your queries could not be loaded."
        error={serverError('The replica is down')}
        onRetry={onRetry}
        testId="load-error"
      />,
    );
    const block = screen.getByTestId('load-error');
    expect(block).toHaveTextContent('Your queries could not be loaded.');
    expect(block).toHaveTextContent('The replica is down');
    fireEvent.click(screen.getByText('Retry'));
    expect(onRetry).toHaveBeenCalledTimes(1);
  });

  it('marks the button busy while the read runs again', () => {
    const onRetry = vi.fn();
    render(<LoadError title="Nope" error={undefined} onRetry={onRetry} retrying testId="e" />);
    const button = screen.getByText('Retry').closest('button')!;
    expect(button).toHaveClass('ant-btn-loading');
    fireEvent.click(button);
    expect(onRetry).not.toHaveBeenCalled();
  });

  it('shows the title alone when the failure carries no detail', () => {
    render(<LoadError title="Nope" error={undefined} onRetry={vi.fn()} testId="e" />);
    expect(screen.getByTestId('e').textContent).toBe('NopeRetry');
  });
});
