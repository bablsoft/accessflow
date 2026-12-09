import { describe, expect, it } from 'vitest';
import { render, screen } from '@testing-library/react';
import '@/i18n';
import { StatusBreakdown } from './StatusBreakdown';

describe('StatusBreakdown', () => {
  it('draws one bar segment per status, largest first, sized by its count', () => {
    render(
      <StatusBreakdown
        counts={[
          { status: 'REJECTED', count: 2 },
          { status: 'EXECUTED', count: 40 },
          { status: 'PENDING_REVIEW', count: 5 },
          { status: 'CANCELLED', count: 0 },
        ]}
      />,
    );
    const bar = screen.getByRole('img', { name: 'Your queries by status' });
    const segments = [...bar.children] as HTMLElement[];
    expect(segments.map((s) => s.title)).toEqual([
      'Executed: 40',
      'Pending review: 5',
      'Rejected: 2',
    ]);
    expect(segments.map((s) => s.style.flexGrow)).toEqual(['40', '5', '2']);
  });

  it('labels only the largest statuses in the legend', () => {
    render(
      <StatusBreakdown
        legendSize={2}
        counts={[
          { status: 'EXECUTED', count: 1200 },
          { status: 'PENDING_REVIEW', count: 5 },
          { status: 'REJECTED', count: 2 },
        ]}
      />,
    );
    expect(screen.getByText('Executed')).toBeInTheDocument();
    expect(screen.getByText('1,200')).toBeInTheDocument();
    expect(screen.getByText('Pending review')).toBeInTheDocument();
    expect(screen.queryByText('Rejected')).not.toBeInTheDocument();
  });

  it('renders nothing when every count is zero', () => {
    const { container } = render(<StatusBreakdown counts={[{ status: 'EXECUTED', count: 0 }]} />);
    expect(container).toBeEmptyDOMElement();
  });
});
