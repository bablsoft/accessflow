import { describe, expect, it, vi } from 'vitest';
import { fireEvent, render, screen } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import '@/i18n';
import { CONNECTION_FAILURE_REASONS } from '@/utils/enumLabels';
import type { ConnectionTestFailure } from '@/types/api';
import { ConnectionFailureAlert } from './ConnectionFailureAlert';

const failure: ConnectionTestFailure = {
  kind: 'CONNECTION',
  reason: 'AUTHENTICATION',
  detail: 'The server sentence.',
  traceId: null,
};

function show(props: Partial<Parameters<typeof ConnectionFailureAlert>[0]> = {}) {
  return render(
    <MemoryRouter>
      <ConnectionFailureAlert failure={failure} {...props} />
    </MemoryRouter>,
  );
}

describe('ConnectionFailureAlert', () => {
  it('gives every reason its own title over the server detail', () => {
    const titles = CONNECTION_FAILURE_REASONS.map((reason) => {
      const { container, unmount } = show({ failure: { ...failure, reason } });
      expect(screen.getByRole('alert')).toHaveTextContent('The server sentence.');
      const title = container.querySelector('.ant-alert-title')?.textContent;
      unmount();
      return title;
    });
    expect(titles).toHaveLength(7);
    expect(new Set(titles).size).toBe(7);
    expect(titles).not.toContain('Connection failed');
    expect(titles).toContain('The database refused the credentials');
  });

  it('keeps the generic title when the failure was not classified', () => {
    show({ failure: { ...failure, kind: 'OTHER', reason: null } });
    expect(screen.getByText('Connection failed')).toBeInTheDocument();
    expect(screen.queryByRole('link')).toBeNull();
  });

  it('shows the trace id only when there is one', () => {
    const { unmount } = show();
    expect(screen.queryByText(/Trace ID/)).toBeNull();
    unmount();
    show({ failure: { ...failure, traceId: 'trace-1' } });
    expect(screen.getByText('trace-1')).toBeInTheDocument();
  });

  it('links a missing driver or engine plugin to the connectors page', () => {
    show({ failure: { ...failure, kind: 'DRIVER', reason: null } });
    expect(screen.getByRole('link', { name: 'Open connectors' })).toHaveAttribute(
      'href',
      '/admin/connectors',
    );
  });

  it('links an uploaded driver to the page it is uploaded on, not to the connectors', () => {
    show({ failure: { ...failure, kind: 'UPLOADED_DRIVER', reason: null } });
    expect(screen.getByRole('link', { name: 'Open custom JDBC drivers' })).toHaveAttribute(
      'href',
      '/admin/drivers',
    );
    expect(screen.getAllByRole('link')).toHaveLength(1);
  });

  it('renders the action and can be closed only when asked to', () => {
    const onClose = vi.fn();
    const { unmount } = show({ action: <button type="button">Fix it</button> });
    expect(screen.getAllByRole('button')).toHaveLength(1);
    unmount();
    show({ onClose });
    fireEvent.click(screen.getByRole('button'));
    expect(onClose).toHaveBeenCalledTimes(1);
  });
});
