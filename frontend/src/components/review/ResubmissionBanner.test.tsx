import { describe, expect, it, vi } from 'vitest';
import { fireEvent, render, screen } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import '@/i18n';
import type { ApproverDecision } from '@/utils/reviewApprovers';
import { ResubmissionBanner, ResubmissionUnavailable } from './ResubmissionBanner';
import { problemError } from '@/mocks/problemError';

const rejection: ApproverDecision = {
  id: 'd-1',
  reviewer: { id: 'u-2', email: 'rev@example.com', display_name: 'Rita' },
  decision: 'REJECTED',
  comment: 'narrow the WHERE clause',
};

function setup(props: Partial<Parameters<typeof ResubmissionBanner>[0]> = {}) {
  const onDismiss = vi.fn();
  render(
    <MemoryRouter>
      <ResubmissionBanner
        source={{ id: 'q-1', status: 'REJECTED' }}
        decisions={[rejection]}
        originalPath="/queries/q-1"
        onDismiss={onDismiss}
        {...props}
      />
    </MemoryRouter>,
  );
  return { onDismiss, banner: screen.getByTestId('resubmission-banner') };
}

describe('ResubmissionBanner (#1458)', () => {
  it('shows the outcome, who gave it, their comment and a link to the original', () => {
    const { banner } = setup();
    expect(banner).toHaveTextContent('You are resubmitting an earlier request');
    expect(banner).toHaveTextContent('Rejected · Rita');
    expect(banner).toHaveTextContent('narrow the WHERE clause');
    const link = screen.getByText('View the original');
    expect(link).toHaveAttribute('href', '/queries/q-1');
    // Following it must not throw away what is typed into the editor.
    expect(link).toHaveAttribute('target', '_blank');
  });

  it('leaves the reviewer line out when nobody decided', () => {
    const { banner } = setup({ source: { id: 'q-1', status: 'CANCELLED' }, decisions: [] });
    expect(banner).toHaveTextContent('Cancelled');
    expect(banner).not.toHaveTextContent('·');
  });

  it('shows a decision without a comment', () => {
    const { banner } = setup({ decisions: [{ ...rejection, comment: '  ' }] });
    expect(banner).toHaveTextContent('Rejected · Rita');
  });

  it('says what could not be carried over', () => {
    const { banner } = setup({ warning: 'The datasource is gone' });
    expect(banner).toHaveTextContent('The datasource is gone');
    expect(banner).toHaveClass('ant-alert-warning');
  });

  it('reports a dismissal', () => {
    const { onDismiss } = setup();
    fireEvent.click(screen.getByLabelText('Remove the link to the original'));
    expect(onDismiss).toHaveBeenCalledOnce();
  });
});

describe('ResubmissionUnavailable', () => {
  it('shows the error of a failed load', () => {
    render(<ResubmissionUnavailable error={problemError('Query not found')} />);
    expect(screen.getByText('Query not found')).toBeInTheDocument();
  });

  it('falls back to a plain message when the error says nothing', () => {
    render(<ResubmissionUnavailable error={{}} />);
    expect(screen.getByText('The earlier request could not be loaded.')).toBeInTheDocument();
  });

  it('explains the rule when the request loaded but cannot be resubmitted', () => {
    render(<ResubmissionUnavailable />);
    expect(screen.getByText(/Only the person who submitted a request/)).toBeInTheDocument();
  });
});
