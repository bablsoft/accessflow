import { describe, expect, it, vi } from 'vitest';
import { fireEvent, render, screen } from '@testing-library/react';
import { AxiosError, type AxiosResponse } from 'axios';
import { MemoryRouter, useLocation } from 'react-router-dom';
import type { ReactNode } from 'react';
import '@/i18n';
import type { LoadFailure } from '@/hooks/useLoadFailure';
import { DetailLoadError, DetailLoadErrorPage } from '../DetailLoadError';

function Location() {
  return <output data-testid="location">{useLocation().pathname}</output>;
}

const show = (element: ReactNode) =>
  render(
    <MemoryRouter initialEntries={['/things/1']}>
      <Location />
      {element}
    </MemoryRouter>,
  );

const failure = (status: number, detail?: string): LoadFailure => ({
  error: new AxiosError('failed', 'ERR', undefined, undefined, {
    status,
    data: { detail },
  } as AxiosResponse),
  retrying: false,
  retry: vi.fn(),
  loaded: false,
});

describe('DetailLoadError', () => {
  it('words a 404 the same whatever the server wrote', () => {
    show(<DetailLoadError failure={failure(404, 'Belongs to another team')} backTo="/things" />);
    expect(screen.getByRole('heading', { name: 'Not found' })).toBeInTheDocument();
    expect(screen.queryByText('Belongs to another team')).toBeNull();
    expect(screen.queryByText('Retry')).toBeNull();
  });

  it.each([403, 500])('shows the server detail of a %s and retries', (status) => {
    const f = failure(status, 'The server said this');
    show(<DetailLoadError failure={f} backTo="/things" />);
    expect(screen.getByText('The server said this')).toBeInTheDocument();
    expect(screen.queryByText('Not found')).toBeNull();
    fireEvent.click(screen.getByRole('button', { name: 'Retry' }));
    expect(f.retry).toHaveBeenCalledTimes(1);
  });

  it('adds the header of the section, with a way back', () => {
    show(<DetailLoadErrorPage title="Things" failure={failure(500)} backTo="/things" />);
    expect(screen.getByRole('heading', { level: 1, name: 'Things' })).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: 'Back' }));
    expect(screen.getByTestId('location')).toHaveTextContent('/things');
  });
});
